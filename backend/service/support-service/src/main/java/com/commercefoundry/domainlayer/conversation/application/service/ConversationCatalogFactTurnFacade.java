package com.commercefoundry.domainlayer.conversation.application.service;

import com.commercefoundry.ai.client.AiContent.ToolResult;
import com.commercefoundry.ai.client.AiToolCall;
import com.commercefoundry.domainlayer.conversation.application.info.MessageAppendInfo;
import com.commercefoundry.domainlayer.conversation.application.service.processor.AutomaticTurnSupport;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationCatalogFactTurnProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.PublicCatalogFactToolProcessor.EvidenceComparison;
import com.commercefoundry.domainlayer.conversation.domain.model.Conversation;
import com.commercefoundry.domainlayer.guestsession.application.service.processor.GuestSessionProcessor;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** 커밋된 고객 턴의 공개 근거를 확인한다. 응답 저장과 이벤트 발행은 수행하지 않는다. */
@Slf4j
@Service
public class ConversationCatalogFactTurnFacade {

    private final GuestSessionProcessor guests;
    private final ConversationCatalogFactTurnProcessor turns;
    private final TransactionTemplate checks;

    public ConversationCatalogFactTurnFacade(GuestSessionProcessor guests, ConversationCatalogFactTurnProcessor turns,
                                            PlatformTransactionManager transactionManager) {
        this.guests = guests;
        this.turns = turns;
        this.checks = new TransactionTemplate(transactionManager);
        this.checks.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** 신뢰된 호출자가 고른 승인 상품과 신규 저장 영수증을 받는다. 공개 원천을 읽는 동안 DB 잠금을 보유하지 않는다. */
    @Transactional(propagation = Propagation.NEVER)
    public Optional<ToolResult> read(Long memberId, String guestToken, MessageAppendInfo write, ApprovedProduct approval, AiToolCall call) {
        return prepareProposal(memberId, guestToken, write, approval, call).map(Proposal::evidence);
    }

    /** 이 턴에서 확인한 근거를 내부 제안에 묶는다. */
    @Transactional(propagation = Propagation.NEVER)
    public Optional<Proposal> prepareProposal(Long memberId, String guestToken, MessageAppendInfo write, ApprovedProduct approval, AiToolCall call) {
        if (!write.inserted() || approval == null || !approval.matches(write)) {
            return Optional.empty();
        }
        try {
            var prepared = current(memberId, guestToken, write);
            if (prepared == null) {
                return Optional.empty();
            }
            var registered = turns.register(approval.productId(), prepared.locale());
            ToolResult first = registered.execute(call);
            if (first.error() || !prepared.equals(current(memberId, guestToken, write))) {
                return Optional.empty();
            }
            // 공개 출처 ID는 리비전이 아니다. 같은 승인 쿼리의 구조화된 사실도 다시 비교한다.
            ToolResult confirmed = registered.execute(call);
            if (!first.equals(confirmed) || !prepared.equals(current(memberId, guestToken, write))) {
                return Optional.empty();
            }
            return Optional.of(new Proposal(write, approval, call, confirmed));
        } catch (RuntimeException failure) {
            log.warn("Support catalog fact turn could not be verified. type={}", failure.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    /**
     * 초안 저장 전 사용할 수 있는 판정 경계를 검증한다. 반환값은 검증 시점만 나타내며
     * 바깥에서 이어지는 별도 쓰기를 인가하지 않는다.
     */
    @Transactional(propagation = Propagation.NEVER)
    public boolean validateProposal(Long memberId, String guestToken, Proposal proposal) {
        return assessReadiness(memberId, guestToken, proposal) == Readiness.READY;
    }

    /** 승인했던 근거와 현재 턴을 재확인해 답변 준비 또는 이관 검토에 쓰는 내부 판정을 반환한다. */
    @Transactional(propagation = Propagation.NEVER)
    public Readiness assessReadiness(Long memberId, String guestToken, Proposal proposal) {
        if (proposal == null) {
            return Readiness.INELIGIBLE;
        }
        try {
            var prepared = current(memberId, guestToken, proposal.write);
            if (prepared == null) {
                return Readiness.INELIGIBLE;
            }
            var registered = turns.register(proposal.approval.productId(), prepared.locale());
            var evidence = registered.compareEvidence(proposal.call, proposal.evidence);
            if (evidence == EvidenceComparison.UNVERIFIABLE) {
                return Readiness.INELIGIBLE;
            }
            // 근거가 사라졌더라도 이관 검토는 여전히 같은 소유자와 턴에만 가능하다.
            if (!prepared.equals(current(memberId, guestToken, proposal.write))) {
                return Readiness.INELIGIBLE;
            }
            return evidence == EvidenceComparison.UNCHANGED ? Readiness.READY : Readiness.NEEDS_HANDOFF_REVIEW;
        } catch (RuntimeException failure) {
            log.warn("Support catalog fact proposal could not be verified. type={}", failure.getClass().getSimpleName());
            return Readiness.INELIGIBLE;
        }
    }

    /** 근거 재조회와 턴 검증 결과만 분류한다. 이 판정은 답변이나 이관 쓰기를 인가하지 않는다. */
    public enum Readiness {
        READY,
        NEEDS_HANDOFF_REVIEW,
        INELIGIBLE
    }

    /** 공개 재조회 직후 호출할 로컬 판정이다. 소유권과 비회원 자격을 같은 호출자 트랜잭션에서 잠근다. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Conversation lockProposalTurn(Long memberId, String guestToken, Proposal proposal) {
        return lockTurn(memberId, guestToken, proposal.write);
    }

    /** 고객의 이력 조회 · 재전송과 겹친 짧은 NOWAIT 경합은 다시 확인한다. 공개 원천 조회는 반복하지 않는다. */
    private Conversation current(Long memberId, String guestToken, MessageAppendInfo write) {
        return AutomaticTurnSupport.retryBusyConversation(() -> checks.execute(tx -> lockTurn(memberId, guestToken, write)),
            GuestSessionProcessor::isLockUnavailable);
    }

    private Conversation lockTurn(Long memberId, String guestToken, MessageAppendInfo write) {
        return turns.lockCurrent(write, memberId, memberId == null ? guests.resolveForUpdate(guestToken) : null);
    }

    /** 승인된 턴과 도구 실행으로만 만들 수 있는 내부 근거 제안. */
    public static final class Proposal {

        private final MessageAppendInfo write;
        private final ApprovedProduct approval;
        private final AiToolCall call;
        private final ToolResult evidence;

        private Proposal(MessageAppendInfo write, ApprovedProduct approval, AiToolCall call, ToolResult evidence) {
            this.write = write;
            this.approval = approval;
            this.call = call;
            this.evidence = evidence;
        }

        public ToolResult evidence() {
            return evidence;
        }
    }

    /** 서버가 이 턴에 부여한 공개 상품 선택. 웹 요청이나 도구 인수에서 만들지 않는다. */
    public record ApprovedProduct(long conversationId, long sourceMessageId, long productId) {

        private boolean matches(MessageAppendInfo write) {
            return productId > 0 && conversationId > 0 && sourceMessageId > 0
                && conversationId == write.message().conversationId() && sourceMessageId == write.message().id();
        }
    }
}
