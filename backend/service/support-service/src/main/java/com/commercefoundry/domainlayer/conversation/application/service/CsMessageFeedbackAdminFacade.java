package com.commercefoundry.domainlayer.conversation.application.service;

import com.commercefoundry.domainlayer.adminaudit.application.service.processor.SupportAdminAuditProcessor;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.CsMessageFeedbackAdminResponses.CsMessageFeedbackAiAnswerPage;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.CsMessageFeedbackAdminResponses.CsMessageFeedbackCreated;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.CsMessageFeedbackAdminResponses.CsMessageFeedbackImprovementPage;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.CsMessageFeedbackAdminResponses.CsMessageFeedbackReasonSummary;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.presenter.CsMessageFeedbackAdminPresenter;
import com.commercefoundry.domainlayer.conversation.application.command.CsMessageFeedbackCreateCommand;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsException;
import com.commercefoundry.domainlayer.conversation.application.info.CsMessageFeedbackRegistrationInfo;
import com.commercefoundry.domainlayer.conversation.application.model.CsMessageFeedbackImprovementCursor;
import com.commercefoundry.domainlayer.conversation.application.port.in.CsMessageFeedbackAdminUseCase;
import com.commercefoundry.domainlayer.conversation.application.service.processor.CsMessageFeedbackAdminProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.CsMessageFeedbackProcessor;
import com.commercefoundry.domainlayer.conversation.domain.model.CsMessageFeedbackReason;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 운영자 AI 답변 피드백 어드민 API(#472).
 *
 * <p><b>트랜잭션을 열지 않는다.</b> 등록은 "귀속 확인 → 메모 정책 → 사전 조회 → 삽입" 을 Processor 의 한 트랜잭션으로 시도하고, 동시 삽입의 유일 위반으로 그 트랜잭션이
 * 롤백되면 <b>그 밖의 새 트랜잭션</b>에서 기존 행을 다시 읽어 같은 규칙으로 판정해야 한다 — Facade 에 트랜잭션을 걸면 실패한 트랜잭션 안에서 재조회하게 된다
 * ({@code architecture-guide.md} §3 Facade "유니크 키 경합") — 그래서 모든 메서드를 {@code NEVER} 로 두어 바깥 트랜잭션 안의 호출을 막는다. 읽기 셋은 저장소 장애를 503 {@code SUPPORT_504} 로 바꾸려고 커밋 실패까지 Facade 밖에서 받는다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CsMessageFeedbackAdminFacade implements CsMessageFeedbackAdminUseCase {
    static final int MAX_PERIOD_DAYS = 92;
    static final int MAX_PAGE_SIZE = 100;

    private final CsMessageFeedbackAdminProcessor processor;
    private final CsMessageFeedbackProcessor feedbacks;
    private final CsMessageFeedbackAdminPresenter presenter;
    private final SupportAdminAuditProcessor audit;

    /** 감사는 최종 결과 한 줄(재판정을 거쳐도 한 줄)이고 사유 · 메모는 싣지 않는다. 같은 내용의 재등록(200)도 성공이다. */
    @Override
    @Transactional(propagation = Propagation.NEVER)
    public CsMessageFeedbackCreated create(long conversationId, long messageId, long reviewerMemberId, CsMessageFeedbackReason reason, String memo) {
        var command = new CsMessageFeedbackCreateCommand(conversationId, messageId, reviewerMemberId, reason, memo);
        var info = audited(() -> register(command), ok -> audit.messageFeedbackCreated(reviewerMemberId, conversationId, ok));
        return presenter.toCreated(info);
    }

    @Override
    @Transactional(propagation = Propagation.NEVER)
    public CsMessageFeedbackImprovementPage readImprovements(LocalDate from, LocalDate to, int size, String cursor) {
        Window window = window(from, to);
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new ConversationException(ConversationErrorCode.INVALID_FEEDBACK_PAGE_SIZE);
        }
        CsMessageFeedbackImprovementCursor after = cursor == null ? null : CsMessageFeedbackImprovementCursor.decode(cursor);
        // 다른 기간의 커서는 이어 읽을 위치가 아니다 — 저장소 조회 모델의 SUPPORT_100 이 아니라 커서 코드로 먼저 거른다
        if (after != null && (after.createdAt().isBefore(window.from()) || !after.createdAt().isBefore(window.to()))) {
            throw new ConversationException(ConversationErrorCode.INVALID_FEEDBACK_CURSOR);
        }
        return presenter.toImprovementPage(unavailableOnStorageFailure("improvements",
            () -> processor.readImprovements(window.from(), window.to(), size, after)));
    }

    @Override
    @Transactional(propagation = Propagation.NEVER)
    public CsMessageFeedbackReasonSummary readReasonSummary(LocalDate from, LocalDate to) {
        Window window = window(from, to);
        var summary = unavailableOnStorageFailure("reason summary", () -> feedbacks.readReasonSummary(window.from(), window.to()));
        return presenter.toReasonSummary(from, to, ConversationMetricsTime.DAILY_ZONE, summary);
    }

    /** 읽기라 감사하지 않는다(개선 목록과 같다). 커서 · 크기 · 대화 없음은 Processor 가 어드민 메시지 목록과 같은 코드로 판정한다. */
    @Override
    @Transactional(propagation = Propagation.NEVER)
    public CsMessageFeedbackAiAnswerPage readAiAnswers(long conversationId, long reviewerMemberId, long cursor, int size) {
        return presenter.toAiAnswerPage(unavailableOnStorageFailure("ai answers",
            () -> processor.readAiAnswers(conversationId, reviewerMemberId, cursor, size)));
    }

    private CsMessageFeedbackRegistrationInfo register(CsMessageFeedbackCreateCommand command) {
        try {
            return processor.register(command);
        } catch (ConversationException exception) {
            if (exception.getErrorCode() != ConversationErrorCode.CS_MESSAGE_FEEDBACK_CONFLICT) {
                throw exception;
            }
            // 동시 삽입의 패자(유일 위반) — 롤백이 끝난 뒤 새 트랜잭션에서 같은 규칙으로 다시 판정한다. 사전 조회가 이미 "다름" 으로 409 를 낸 경우도
            // 같은 판정을 한 번 더 할 뿐이라(추가만 하는 표) 결과가 바뀌지 않는다
            return processor.replayAfterConflict(command);
        }
    }

    /** 서울 날짜 {@code [from, to)} → UTC 경계. 1~92일이고 두 경계가 PostgreSQL 시각 범위 안이어야 한다 — 아니면 400 {@code SUPPORT_127}. */
    private static Window window(LocalDate from, LocalDate to) {
        if (from == null || to == null || from.getYear() < 1 || to.getYear() > 9999 || !from.isBefore(to)
            || ChronoUnit.DAYS.between(from, to) > MAX_PERIOD_DAYS) {
            throw new ConversationException(ConversationErrorCode.INVALID_FEEDBACK_PERIOD);
        }
        Instant fromInstant = from.atStartOfDay(ConversationMetricsTime.DAILY_ZONE).toInstant();
        Instant toInstant = to.atStartOfDay(ConversationMetricsTime.DAILY_ZONE).toInstant();
        if (ConversationMetricsTime.outsideTimestampRange(fromInstant) || ConversationMetricsTime.outsideTimestampRange(toInstant)) {
            throw new ConversationException(ConversationErrorCode.INVALID_FEEDBACK_PERIOD);
        }
        return new Window(fromInstant, toInstant);
    }

    private static <T> T unavailableOnStorageFailure(String read, Supplier<T> work) {
        try {
            return work.get();
        } catch (DataAccessException | TransactionException exception) {
            log.warn("Support message feedback {} read failed. causeType={}", read, exception.getClass().getSimpleName());
            throw new ConversationMetricsException(ConversationMetricsErrorCode.UNAVAILABLE);
        }
    }

    private static <T> T audited(Supplier<T> work, Consumer<Boolean> record) {
        T result;
        try {
            result = work.get();
        } catch (RuntimeException exception) {
            record.accept(false);
            throw exception;
        }
        record.accept(true);
        return result;
    }

    private record Window(Instant from, Instant to) {
    }
}
