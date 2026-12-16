package com.commercefoundry.domainlayer.conversation.application.service.processor;

import com.commercefoundry.ai.masking.PiiMasker;
import com.commercefoundry.domainlayer.conversation.application.command.CsMessageFeedbackCreateCommand;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.info.CsMessageFeedbackAdminItemInfo;
import com.commercefoundry.domainlayer.conversation.application.info.CsMessageFeedbackAdminPageInfo;
import com.commercefoundry.domainlayer.conversation.application.info.CsMessageFeedbackAiAnswerInfo;
import com.commercefoundry.domainlayer.conversation.application.info.CsMessageFeedbackAiAnswerPageInfo;
import com.commercefoundry.domainlayer.conversation.application.info.CsMessageFeedbackImprovementInfo;
import com.commercefoundry.domainlayer.conversation.application.info.CsMessageFeedbackRegistrationInfo;
import com.commercefoundry.domainlayer.conversation.application.model.CsMessageFeedbackImprovementCursor;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationRepositoryPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.CsMessageFeedbackRepositoryPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.MessageRepositoryPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.CsMessageFeedbackQueryResult;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.MessageQueryResult;
import com.commercefoundry.domainlayer.conversation.domain.model.CsMessageFeedback;
import com.commercefoundry.domainlayer.conversation.domain.model.Message;
import com.commercefoundry.domainlayer.conversation.domain.model.MessageAuthorType;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 운영자 AI 답변 피드백의 어드민 등록 · 개선 목록 · 대화의 AI 답변 읽기(#472).
 *
 * <p>AI 답변 읽기는 {@code ConversationMessageProcessor#getForAdmin} 을 넓히지 않고 여기 따로 둔다 — 어드민 대화 메시지 읽기는 계속 고객 · 상담원 메시지만
 * 내고(AI 숨김), AI 저장 본문은 피드백 플래그 뒤 이 경로로만 나간다.
 *
 * <p>귀속 확인은 {@code ConversationMessageProcessor#isAiMessageInConversation} 을 부르지 않고 같은 컨텍스트의 {@link MessageRepositoryPort} 를 직접 쓴다 —
 * 그 Processor 는 클래스 전체가 {@code MANDATORY} 이고 메시지 쓰기 의존(대화 포트 · 본문 정책 · 아이디 생성)을 함께 끌고 온다. 귀속 확인 · 메모 정책 · 사전 조회 ·
 * 삽입이 한 판정이라 이 Processor 의 한 트랜잭션 안에 둔다(다른 컨텍스트를 넘지 않으므로 Processor 끼리 주입 금지 규칙과 무관하다, {@code architecture-guide.md} §3).
 */
@Component
@RequiredArgsConstructor
public class CsMessageFeedbackAdminProcessor {
    public static final int MAX_RAW_MEMO_LENGTH = 1_000;
    public static final int MAX_MASKED_MEMO_LENGTH = 500;
    /** 어드민 메시지 목록과 같은 크기 상한. */
    public static final int MAX_AI_ANSWER_PAGE_SIZE = 100;

    // 상담 메시지 저장(MessageContentPolicy)과 같은 기본 규칙 — 설정 패턴 없이 이메일 · 주민번호 · 카드 · 전화 · 계좌 · 주소를 가린다
    private final PiiMasker masker = new PiiMasker(Map.of());
    private final CsMessageFeedbackProcessor feedbackReads;
    private final CsMessageFeedbackRepositoryPort feedbacks;
    private final MessageRepositoryPort messages;
    private final ConversationRepositoryPort conversations;
    private final SnowflakeIdGenerator ids;

    /**
     * 판정 순서: ① 귀속 — 그 대화의 AI 메시지가 아니면 404 {@code SUPPORT_030}(대화 없음 · 메시지 없음 · AI 아님 · 다른 대화를 가르지 않는다)
     * ② 메모 정책 — 400 {@code SUPPORT_126} ③ 멱등 — 같은 운영자 · 메시지 행이 있으면 같은 사유 · 메모일 때 그 행(created=false), 다르면 409 {@code SUPPORT_031}
     * ④ 없으면 삽입(created=true). 동시 삽입의 패자는 유일 위반 409 {@code SUPPORT_031} 로 이 트랜잭션이 롤백된다 — 재판정은 호출자가 {@link #replayAfterConflict} 로 한다.
     */
    @Transactional
    public CsMessageFeedbackRegistrationInfo register(CsMessageFeedbackCreateCommand command) {
        if (!messages.existsByIdAndConversationIdAndAuthorType(command.messageId(), command.conversationId(), MessageAuthorType.AI)) {
            throw new ConversationException(ConversationErrorCode.CS_MESSAGE_FEEDBACK_TARGET_NOT_FOUND);
        }
        String maskedMemo = maskMemo(command.rawMemo());
        var existing = feedbacks.findByMessageIdAndReviewerMemberId(command.messageId(), command.reviewerMemberId());
        if (existing.isPresent()) {
            return replay(existing.get(), command, maskedMemo);
        }
        var stored = feedbacks.insertAndFlush(new CsMessageFeedback(ids.generateId(), command.conversationId(), command.messageId(),
            command.reviewerMemberId(), command.reason(), maskedMemo));
        return toInfo(stored, true);
    }

    /**
     * {@link #register} 가 409 {@code SUPPORT_031} 로 끝난 뒤 새 트랜잭션에서 같은 규칙으로 다시 판정한다 — 유일 위반 뒤 실패한 트랜잭션은 rollback-only 라
     * 그 안에서는 기존 행을 다시 읽을 수 없다(포트 계약). 행이 같은 사유 · 메모면 그 행(created=false), 다르거나 읽히지 않으면 409 {@code SUPPORT_031} 이다.
     */
    @Transactional(readOnly = true)
    public CsMessageFeedbackRegistrationInfo replayAfterConflict(CsMessageFeedbackCreateCommand command) {
        String maskedMemo = maskMemo(command.rawMemo());
        var existing = feedbacks.findByMessageIdAndReviewerMemberId(command.messageId(), command.reviewerMemberId())
            .orElseThrow(() -> new ConversationException(ConversationErrorCode.CS_MESSAGE_FEEDBACK_CONFLICT));
        return replay(existing, command, maskedMemo);
    }

    /**
     * 개선 목록 한 페이지와 그 페이지 AI 메시지들의 저장 본문을 한 읽기 트랜잭션에서 읽는다. 본문은 페이지의 메시지 아이디로 한 번에(in 절) 읽고,
     * 피드백의 대화와 다르거나 더 읽을 수 없는 메시지는 본문을 null 로 둔다. 기간 · 크기 · 커서 위반은 400 {@code SUPPORT_100}(호출자가 먼저 거른다).
     */
    @Transactional(readOnly = true)
    public CsMessageFeedbackAdminPageInfo readImprovements(Instant from, Instant to, int size, CsMessageFeedbackImprovementCursor after) {
        var page = feedbackReads.readImprovements(from, to, size, after);
        List<Long> messageIds = page.items().stream().map(CsMessageFeedbackImprovementInfo::messageId).distinct().toList();
        Map<Long, Message> byId = messages.findByIdsAndAuthorType(messageIds, MessageAuthorType.AI).stream()
            .collect(Collectors.toMap(Message::id, Function.identity(), (first, second) -> first));
        var items = page.items().stream().map(item -> {
            Message message = byId.get(item.messageId());
            String content = message != null && message.conversationId() == item.conversationId() ? message.content() : null;
            return new CsMessageFeedbackAdminItemInfo(item, content);
        }).toList();
        return new CsMessageFeedbackAdminPageInfo(items, page.nextCursor());
    }

    /**
     * 대화의 AI 답변 한 페이지와 요청한 운영자 본인의 피드백을 한 읽기 트랜잭션에서 읽는다. 커서 · 크기 판정은 어드민 메시지 목록
     * ({@code ConversationMessageProcessor#getForAdmin})과 같다 — 대화가 없으면 404 {@code SUPPORT_010}, 커서가 0 미만이거나 대화의 마지막 순번을 넘으면
     * 400 {@code SUPPORT_114}, 크기가 1~100 밖이면 400 {@code SUPPORT_115}. 순번 {@code (afterSeq, lastSeq]} 의 AI 메시지만 {@code size + 1} 건 읽어
     * 다음 페이지를 판정한다. 피드백은 페이지의 메시지 아이디로 한 번에(in 절) 읽고, 메시지와 다른 대화를 가리키는 행은 붙이지 않는다.
     */
    @Transactional(readOnly = true)
    public CsMessageFeedbackAiAnswerPageInfo readAiAnswers(long conversationId, long reviewerMemberId, long afterSeq, int size) {
        long lastSeq = conversations.findById(conversationId).orElseThrow(() -> new ConversationException(ConversationErrorCode.NOT_FOUND)).lastSeq();
        if (afterSeq < 0 || afterSeq > lastSeq) {
            throw new ConversationException(ConversationErrorCode.INVALID_MESSAGE_CURSOR);
        }
        if (size < 1 || size > MAX_AI_ANSWER_PAGE_SIZE) {
            throw new ConversationException(ConversationErrorCode.INVALID_MESSAGE_PAGE_SIZE);
        }
        if (afterSeq == lastSeq) {
            return new CsMessageFeedbackAiAnswerPageInfo(List.of(), false, afterSeq);
        }
        List<MessageQueryResult> found = messages.findByConversationIdAndAuthorTypeInSequenceRange(conversationId, MessageAuthorType.AI, afterSeq, lastSeq,
            size + 1);
        boolean hasNext = found.size() > size;
        List<MessageQueryResult> page = found.subList(0, Math.min(found.size(), size));
        if (page.isEmpty()) {
            return new CsMessageFeedbackAiAnswerPageInfo(List.of(), false, afterSeq);
        }
        List<Long> messageIds = page.stream().map(row -> row.message().id()).toList();
        Map<Long, CsMessageFeedbackImprovementInfo> mine = feedbacks.findByMessageIdsAndReviewerMemberId(messageIds, reviewerMemberId).stream()
            .filter(row -> row.feedback().conversationId() == conversationId)
            .collect(Collectors.toMap(row -> row.feedback().messageId(), CsMessageFeedbackAdminProcessor::toFeedbackInfo, (first, second) -> first));
        var answers = page.stream().map(row -> {
            Message message = row.message();
            return new CsMessageFeedbackAiAnswerInfo(message.id(), message.seq(), message.sourceCustomerMessageId(), message.content(), row.createdAt(),
                mine.get(message.id()));
        }).toList();
        return new CsMessageFeedbackAiAnswerPageInfo(answers, hasNext, page.getLast().message().seq());
    }

    /**
     * 요청 원문 1000자 상한 → 개인정보 마스킹(메시지 저장과 같은 {@link PiiMasker}) → 앞뒤 공백 제거. 비면 메모 없음(null)이다.
     * 마스킹 뒤 500자 초과(정규화로 늘어날 수 있다) · NUL 은 저장할 수 없어 400 {@code SUPPORT_126} 이다.
     */
    String maskMemo(String raw) {
        if (raw == null) {
            return null;
        }
        if (raw.length() > MAX_RAW_MEMO_LENGTH) {
            throw invalidMemo();
        }
        String masked = masker.mask(raw, List.of()).strip();
        if (masked.isEmpty()) {
            return null;
        }
        if (masked.length() > MAX_MASKED_MEMO_LENGTH || masked.indexOf('\u0000') >= 0) {
            throw invalidMemo();
        }
        return masked;
    }

    private static CsMessageFeedbackRegistrationInfo replay(CsMessageFeedbackQueryResult existing, CsMessageFeedbackCreateCommand command, String maskedMemo) {
        var feedback = existing.feedback();
        boolean same = feedback.conversationId() == command.conversationId() && feedback.reason() == command.reason()
            && Objects.equals(feedback.maskedMemo(), maskedMemo);
        if (!same) {
            throw new ConversationException(ConversationErrorCode.CS_MESSAGE_FEEDBACK_CONFLICT);
        }
        return toInfo(existing, false);
    }

    private static CsMessageFeedbackRegistrationInfo toInfo(CsMessageFeedbackQueryResult row, boolean created) {
        var feedback = row.feedback();
        return new CsMessageFeedbackRegistrationInfo(feedback.id(), feedback.conversationId(), feedback.messageId(), feedback.reason(),
            feedback.maskedMemo(), row.createdAt(), created);
    }

    private static CsMessageFeedbackImprovementInfo toFeedbackInfo(CsMessageFeedbackQueryResult row) {
        var feedback = row.feedback();
        return new CsMessageFeedbackImprovementInfo(feedback.id(), feedback.conversationId(), feedback.messageId(), feedback.reason(), feedback.maskedMemo(),
            row.createdAt());
    }

    private static ConversationException invalidMemo() {
        return new ConversationException(ConversationErrorCode.INVALID_FEEDBACK_MEMO);
    }
}
