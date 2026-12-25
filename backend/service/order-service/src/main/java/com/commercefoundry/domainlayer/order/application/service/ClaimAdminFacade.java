package com.commercefoundry.domainlayer.order.application.service;

import com.commercefoundry.common.exception.RedactedThrowable;
import com.commercefoundry.domainlayer.order.adapter.in.admin.dto.item.ClaimAdminItem;
import com.commercefoundry.domainlayer.order.adapter.in.admin.dto.response.ClaimAdminResponse;
import com.commercefoundry.domainlayer.order.adapter.in.admin.dto.response.ClaimOrderSettlementPreviewResponse;
import com.commercefoundry.domainlayer.order.adapter.in.admin.presenter.ClaimAdminPresenter;
import com.commercefoundry.domainlayer.order.application.command.ClaimNoRefundConfirmationCommand;
import com.commercefoundry.domainlayer.order.application.command.ClaimOrderSettlementCommand;
import com.commercefoundry.domainlayer.order.application.command.ClaimRefundConfirmationCommand;
import com.commercefoundry.domainlayer.order.application.command.ClaimReturnApprovalCommand;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.info.ClaimOrderSettlementPreviewInfo;
import com.commercefoundry.domainlayer.order.application.info.ClaimRefundConfirmationInfo;
import com.commercefoundry.domainlayer.order.application.model.ClaimAdminFilter;
import com.commercefoundry.domainlayer.order.application.port.in.ClaimAdminUseCase;
import com.commercefoundry.domainlayer.order.application.service.processor.ClaimAdminAuditProcessor;
import com.commercefoundry.domainlayer.order.application.service.processor.ClaimAdminProcessor;
import com.commercefoundry.domainlayer.order.application.service.processor.ClaimAdminRecoveryProcessor;
import com.commercefoundry.domainlayer.order.application.service.processor.ClaimCancellationRejectionProcessor;
import com.commercefoundry.domainlayer.order.application.service.processor.ClaimCancellationVoidProcessor;
import com.commercefoundry.domainlayer.order.application.service.processor.ClaimManualNoRefundProcessor;
import com.commercefoundry.domainlayer.order.application.service.processor.ClaimOrderSettlementProcessor;
import com.commercefoundry.domainlayer.order.application.service.processor.ClaimRefundConfirmationPaymentProcessor;
import com.commercefoundry.domainlayer.order.application.service.processor.ClaimReturnDecisionProcessor;
import com.commercefoundry.domainlayer.order.application.service.processor.OrderCancellationPipelineProcessor;
import com.commercefoundry.domainlayer.order.application.service.processor.OrderCancellationProcessor;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.persistence.dto.PageResponse;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 어드민 클레임 조회 · 결제 후 취소 다시 시도 · 수동 환불 확정 · 복원 생략 종결 · 반품 승인 · 거절 · 결제 후 취소 거절 (#17) · '환불 없음' 수동 확정 (#795) · 주문 정리 (#695).
 * 다시 시도 · 수동 확정 · 반품 승인은 PG 환불 · 재고 복원(원격 호출)이, 수동 확정은 그 앞에 payment 외부 확인 환불 기록(원격 호출, #693)이, 취소 거절은 payment 무환불
 * 판정(원격 호출)이, '환불 없음' 수동 확정은 payment 수동 무환불 봉인(원격 호출)이, 주문 정리는 재고 복원(원격 호출)이 이어져 <b>트랜잭션을 걸지 않는다</b> —
 * 선점 · 확정 · 승인 · 거절 · 정리는 {@link ClaimAdminRecoveryProcessor} · {@link ClaimReturnDecisionProcessor} · {@link ClaimCancellationRejectionProcessor} ·
 * {@link ClaimOrderSettlementProcessor} 의 짧은 트랜잭션, 원격 구간은 고객 취소 · 재시도 스케줄러와 같은 {@link OrderCancellationPipelineProcessor} 와 무환불 판정
 * {@link ClaimCancellationVoidProcessor} · 외부 확인 환불 기록 {@link ClaimRefundConfirmationPaymentProcessor} · 수동 무환불 봉인 {@link ClaimManualNoRefundProcessor} 다.
 * 원격이 성공한 뒤의 롤백으로 "PG 는 취소했는데 DB 는 모르는" 창을 만들지 않으려고 둘을 나눈다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.NEVER)
public class ClaimAdminFacade implements ClaimAdminUseCase {
    private final ClaimAdminProcessor processor;
    private final ClaimAdminRecoveryProcessor recoveryProcessor;
    private final OrderCancellationProcessor orderCancellationProcessor;
    private final OrderCancellationPipelineProcessor pipelineProcessor;
    private final ClaimAdminPresenter presenter;
    private final ClaimAdminAuditProcessor audit;
    private final ClaimReturnDecisionProcessor returnDecisionProcessor;
    private final ClaimCancellationRejectionProcessor cancellationRejectionProcessor;
    private final ClaimCancellationVoidProcessor cancellationVoidProcessor;
    private final ClaimRefundConfirmationPaymentProcessor refundConfirmationPaymentProcessor;
    private final ClaimOrderSettlementProcessor orderSettlementProcessor;
    private final ClaimManualNoRefundProcessor manualNoRefundProcessor;

    @Override
    public PageResponse<ClaimAdminItem> getClaims(ClaimAdminFilter filter, long adminId) {
        PageResponse<ClaimAdminItem> response = presenter.toPageResponse(processor.search(filter));
        audit.searched(adminId, filter);
        return response;
    }

    @Override
    public ClaimAdminResponse getClaim(long claimId, long adminId) {
        ClaimAdminResponse response = presenter.toResponse(processor.getDetail(claimId));
        audit.viewed(adminId, claimId);
        return response;
    }

    /**
     * 선점(tx) → 환불 · 복원(원격) → 결과 반영(tx). 원격 단계가 반영하지 못하고 끊기면 스케줄러와 같이 미확정 한 번으로 세고 그 시점의 상세를 낸다 —
     * 클레임은 대기 상태 + lease 로 남아 스케줄러가 잇는다. 확정 환불 미기록(503 {@code ORDER_036})만 그대로 전달한다.
     */
    @Override
    public ClaimAdminResponse retry(long claimId, long expectedVersion, long adminId) {
        try {
            Claim held = recoveryProcessor.prepareRetry(claimId, expectedVersion);
            progress(held);
        } catch (RuntimeException exception) {
            audit.retried(adminId, claimId, false);
            throw exception;
        }
        audit.retried(adminId, claimId, true);
        return presenter.toResponse(processor.getDetail(claimId));
    }

    /**
     * 수동 환불 확정 (#17 A3 · #693) — 자격 확인(tx1, 읽기 전용) → payment 외부 확인 환불 기록 1회(트랜잭션 밖) → 확정(tx2: 클레임 REFUNDED + 주문 정리 + ADMIN 이력) →
     * 재고 복원(원격) → 결과 반영(tx) → 현재 상세 + 이번 결제 기록 결과. <b>payment 에 먼저 기록하고 order 는 그 뒤에 커밋한다</b>(outbox 없음) — payment 가 확정을 허락한
     * {@code RECORDED} · {@code ALREADY_REFUNDED} 일 때만 tx2 를 부른다(아니면 409 {@code ORDER_062} · 503 {@code ORDER_063}). 자격을 통과한 뒤에만 payment 를 부른다 —
     * payment 는 원장에 행이 없는 클레임도 PG 검증(또는 대조 불가 결제의 운영자 근거, #879) 뒤 기록하므로 후보가 아닌 클레임으로 부르면 안 된다. PG 잔액 조회를 기다리는 원격이라 트랜잭션을 단계별 Processor 로 나눈다.
     * 확정이 커밋되면 성공이다 — 복원이 끊기면 다시 시도와 같이 미확정 한 번으로 세고(클레임은 REFUNDED + lease) 스케줄러가 잇는다.
     * 버전 대조 · 잠금 · 저장 경합은 {@link ClaimAdminRecoveryProcessor} 가 409 로 바꾼다 — 동시에 두 요청이 오면 payment 는 둘 다 같은 기록으로 답하고 tx2 에서 한쪽만 이긴다.
     */
    @Override
    public ClaimAdminResponse confirmRefund(ClaimRefundConfirmationCommand command, long adminId) {
        long claimId = command.claimId();
        ClaimRefundConfirmationInfo recorded;
        try {
            Claim eligible = recoveryProcessor.prepareRefundConfirmation(claimId, command.expectedVersion(), command.reason(), adminId);
            recorded = refundConfirmationPaymentProcessor.recordExternalRefund(eligible, command.channel(), command.evidenceBy(adminId));
            Claim refunded = confirmAfterPaymentRecord(eligible, command, adminId);
            progress(refunded);
        } catch (RuntimeException exception) {
            audit.refundConfirmed(adminId, claimId, false);
            throw exception;
        }
        audit.refundConfirmed(adminId, claimId, true);
        return presenter.toResponse(processor.getDetail(claimId), recorded);
    }

    /**
     * payment 가 기록(또는 이미 환불)을 확인한 뒤의 확정(tx2). 여기서 지면 payment 원장에는 외부 확인 환불이 있다 — 예외는 바꾸지 않고 그대로 내고,
     * 클레임을 다시 읽어 지금 상태로 로그만 가른다({@link #logUnconfirmedAfterPaymentRecord}).
     */
    private Claim confirmAfterPaymentRecord(Claim eligible, ClaimRefundConfirmationCommand command, long adminId) {
        try {
            return recoveryProcessor.confirmRefund(command.claimId(), command.expectedVersion(), command.reason(), adminId);
        } catch (RuntimeException exception) {
            logUnconfirmedAfterPaymentRecord(eligible, exception);
            throw exception;
        }
    }

    /**
     * payment 기록 뒤 확정(tx2)이 진 이유를 지금 저장된 클레임으로 가른다 — 로그에는 결제 · 클레임 아이디만 남긴다.
     * <ul>
     *   <li>환불이 기록된 상태(REFUNDED · RESTORATION_FAILED · COMPLETED) — 다른 요청이 먼저 확정했다(동시 요청의 진 쪽). 갈라짐이 아니라 info 다</li>
     *   <li>REFUND_FAILED — order 만 확정하지 못했다. 같은 동작을 다시 하면 payment 가 같은 기록({@code CLAIM_ALREADY_RECORDED})으로 답해 수렴한다(warn)</li>
     *   <li>그 밖(예: 그 사이 다른 대표의 취소 거절이 커밋된 REJECTED) · 클레임 없음 — payment 에는 외부 확인 환불이 있는데 order 는 다른 결론으로 닫혀 다시 해도
     *       맞춰지지 않는 갈라짐이다(error, 결제 관리 화면 · PG 거래와 대조 — {@code payment-guide.md} §8)</li>
     * </ul>
     * 다시 읽기가 실패해도 부르는 쪽은 원래 예외를 그대로 던진다 — 여기서는 상태를 모른다는 warn 만 남긴다.
     */
    private void logUnconfirmedAfterPaymentRecord(Claim eligible, RuntimeException failure) {
        Optional<Claim> current;
        try {
            current = recoveryProcessor.findCurrent(eligible.id());
        } catch (RuntimeException reloadFailure) {
            log.warn("refund confirmation recorded in payment but order not confirmed, claim state unknown. claimId={}, paymentId={}, error={}, reloadError={}",
                eligible.id(), eligible.paymentId(), failure.getClass().getSimpleName(), reloadFailure.getClass().getSimpleName());
            return;
        }
        if (current.isPresent() && current.get().hasRecordedRefund()) {
            log.info("refund confirmation recorded in payment, order already confirmed by another request. claimId={}, paymentId={}, status={}, error={}",
                eligible.id(), eligible.paymentId(), current.get().status(), failure.getClass().getSimpleName());
        } else if (current.isPresent() && current.get().status() == Claim.Status.REFUND_FAILED) {
            log.warn("refund confirmation recorded in payment but order not confirmed, retry the same action to converge. claimId={}, paymentId={}, error={}",
                eligible.id(), eligible.paymentId(), failure.getClass().getSimpleName());
        } else {
            log.error("refund confirmation recorded in payment but order closed otherwise, records diverged permanently. claimId={}, paymentId={}, status={}, "
                + "error={}", eligible.id(), eligible.paymentId(), current.map(Claim::status).orElse(null), failure.getClass().getSimpleName());
        }
    }

    /** 복원 생략 종결(tx) — 원격 호출 없음 (#17 A3). */
    @Override
    public ClaimAdminResponse complete(long claimId, long expectedVersion, String reason, long adminId) {
        try {
            recoveryProcessor.complete(claimId, expectedVersion, reason, adminId);
        } catch (RuntimeException exception) {
            audit.completed(adminId, claimId, false);
            throw exception;
        }
        audit.completed(adminId, claimId, true);
        return presenter.toResponse(processor.getDetail(claimId));
    }

    /**
     * 반품 승인(tx: 주문 잠금 · 판정 · 환불액 대조 · APPROVED) → 환불 · 재고 복원(원격) → 현재 상세 (#17 B2c-2). 승인이 커밋되면 성공 감사를 바로 남긴다 —
     * 이어지는 환불이 끊기면 다시 시도와 같이 미확정 한 번으로 세고(클레임은 APPROVED + lease) 스케줄러가 잇는다. 확정 환불 미기록(503 {@code ORDER_036})만 전달한다.
     */
    @Override
    public ClaimAdminResponse approveReturn(ClaimReturnApprovalCommand command, long adminId) {
        Claim approved;
        try {
            approved = returnDecisionProcessor.approve(command, adminId);
        } catch (RuntimeException exception) {
            audit.returnApproved(adminId, command.claimId(), false);
            throw exception;
        }
        audit.returnApproved(adminId, command.claimId(), true);
        progress(approved);
        return presenter.toResponse(processor.getDetail(command.claimId()));
    }

    /** 반품 거절(tx: 주문 잠금 · REJECTED · 주문 정리 · ADMIN 이력) — 원격 호출 없음 (#17 B2c-2). */
    @Override
    public ClaimAdminResponse rejectReturn(long claimId, long expectedVersion, String reason, long adminId) {
        try {
            returnDecisionProcessor.reject(claimId, expectedVersion, reason, adminId);
        } catch (RuntimeException exception) {
            audit.returnRejected(adminId, claimId, false);
            throw exception;
        }
        audit.returnRejected(adminId, claimId, true);
        return presenter.toResponse(processor.getDetail(claimId));
    }

    /**
     * 결제 후 취소 거절 (#17 A4) — 자격 확인(tx1, 읽기 전용) → payment 무환불 판정 1회(트랜잭션 밖) → 거절 기록(tx2, 주문 NOWAIT 잠금 · 재판정 · 저장) →
     * 현재 상세. 판정은 PG 잔액 조회를 기다리는 원격 호출이라 그동안 DB 커넥션 · 주문 잠금을 쥐지 않으려고 트랜잭션을 단계별 Processor 로 나눈다.
     * 자격을 통과한 뒤에만 판정을 부르고(결과 미확인 클레임이 봉인되면 다시 시도 경로가 막힌다), 무환불 확정이 아니면 tx2 를 부르지 않는다.
     * 재고 복원 · 환불 경로({@link OrderCancellationPipelineProcessor})는 부르지 않는다. 처리 횟수를 세지 않는다 — 거절은 자동 처리 대상이 아니다.
     */
    @Override
    public ClaimAdminResponse rejectCancellation(long claimId, long expectedVersion, String reason, long adminId) {
        try {
            Claim eligible = cancellationRejectionProcessor.prepare(claimId, expectedVersion);
            cancellationVoidProcessor.confirmNoRefund(eligible);
            recordRejection(eligible, expectedVersion, reason, adminId);
        } catch (RuntimeException exception) {
            audit.cancellationRejected(adminId, claimId, false);
            throw exception;
        }
        audit.cancellationRejected(adminId, claimId, true);
        return presenter.toResponse(processor.getDetail(claimId));
    }

    /**
     * '환불 없음' 수동 확정 (#795, {@code order-flow-guide.md} §5 "'환불 없음' 수동 확정") — 기능 플래그(꺼지면 503 {@code ORDER_081}, payment 미호출) →
     * 자격 확인(tx1, 일반 취소 거절과 같은 {@link ClaimCancellationRejectionProcessor#prepare}) → payment 수동 무환불 봉인 1회(트랜잭션 밖,
     * {@link ClaimManualNoRefundProcessor}) → 거절 기록(tx2, 일반 취소 거절과 같은 {@link #recordRejection} — 결정 이력 종류도 같은 {@code CANCELLATION_REJECTION}) →
     * 현재 상세. 원격을 기다리는 동안 DB 커넥션 · 주문 잠금을 쥐지 않으려고 트랜잭션을 단계별 Processor 로 나눈다. 자격을 통과한 뒤에만 봉인을 부르고, 봉인 확정이 아니면
     * tx2 를 부르지 않는다. <b>메모({@code reason})는 다듬지 않고 payment 근거 메모와 클레임 결정 사유에 같은 문자열로 쓴다</b> — 응답 유실 · tx2 실패의 수습은 같은 대표가
     * 같은 메모로 같은 동작을 다시 하는 것이다(payment 가 최초 근거와 같을 때만 같은 확정을 준다). 성공 감사는 tx2 커밋 뒤에만 남긴다.
     */
    @Override
    public ClaimAdminResponse confirmNoRefundManually(ClaimNoRefundConfirmationCommand command, long adminId) {
        long claimId = command.claimId();
        try {
            manualNoRefundProcessor.requireEnabled();
            Claim eligible = cancellationRejectionProcessor.prepare(claimId, command.expectedVersion());
            manualNoRefundProcessor.confirm(eligible, adminId, command.evidenceSource(), command.reason());
            recordRejection(eligible, command.expectedVersion(), command.reason(), adminId);
        } catch (RuntimeException exception) {
            audit.noRefundConfirmed(adminId, claimId, false);
            throw exception;
        }
        audit.noRefundConfirmed(adminId, claimId, true);
        return presenter.toResponse(processor.getDetail(claimId));
    }

    /**
     * payment 가 이미 무환불을 봉인한 뒤의 거절 기록(tx2) — 일반 취소 거절과 '환불 없음' 수동 확정이 같이 쓴다. 여기서 지면 payment 는 봉인됐는데 order 는 거절을 남기지
     * 못한 상태다 — 상세를 다시 읽어 다시 거절하면 payment 가 같은 판정(확정)을 다시 주므로 그대로 끝난다(수동 확정은 같은 대표 · 같은 메모일 때만). 그 사이 다른 대표가
     * 환불 완료로 확정했다면 결제 관리 화면과 대조한다(#693). 그래서 예외는 바꾸지 않고 그대로 내고, 어느 클레임인지만 warn 으로 남긴다(사유 · 메모는 남기지 않는다).
     */
    private void recordRejection(Claim sealed, long expectedVersion, String reason, long adminId) {
        try {
            cancellationRejectionProcessor.reject(sealed.id(), expectedVersion, reason, adminId);
        } catch (RuntimeException exception) {
            log.warn("cancellation no refund sealed in payment but rejection not recorded. claimId={}, orderId={}, paymentId={}, error={}", sealed.id(),
                sealed.orderId(), sealed.paymentId(), exception.getClass().getSimpleName());
            throw exception;
        }
    }

    /**
     * 주문 정리 미리보기(tx, 읽기 전용 · 잠금 없음) — 원격 호출 없음 (#695 PR-3). 돈 대조 금액을 보는 조회라 실패도 감사에 남긴다. 응답 변환까지 끝난 뒤에만
     * 성공으로 남긴다 — 변환이 실패한 500 이 금액을 본 성공 열람으로 기록되지 않게 한다.
     */
    @Override
    public ClaimOrderSettlementPreviewResponse previewOrderSettlement(long claimId, long adminId) {
        ClaimOrderSettlementPreviewResponse response;
        try {
            ClaimOrderSettlementPreviewInfo preview = orderSettlementProcessor.preview(claimId);
            response = presenter.toOrderSettlementPreviewResponse(preview);
        } catch (RuntimeException exception) {
            audit.orderSettlementViewed(adminId, claimId, false);
            throw exception;
        }
        audit.orderSettlementViewed(adminId, claimId, true);
        return response;
    }

    /**
     * 주문 정리 (#695 PR-3 · PR-4 반품, {@code order-flow-guide.md} §5 "주문 정리") — 정리(tx: 주문 → 클레임 NOWAIT 잠금 · 재판정 · 클레임 · 결정 이력 · 주문 이력) →
     * 재고 복원(원격, 클레임이 REFUNDED 일 때만) → 현재 상세. <b>새 환불을 부르지 않는다</b> — 환불은 이미 기록돼 있고, REFUNDED 클레임은 파이프라인이 환불 단계를
     * 건너뛰고({@code isAwaitingRefund} 가 아니다) 복원만 한다(반품이면 반품 복원). 출고 뒤 종결 취소 · 재고로 되돌리지 않는 반품(COMPLETED)은 복원을 부르지 않는다.
     * 정리가 커밋되면 성공 감사를 바로 남긴다 — 복원이 끊기면 다시 시도와 같이 미확정 한 번으로 세고(클레임은 REFUNDED + lease) 스케줄러가 잇는다.
     * 복원 원격이 섞여 Facade 에 트랜잭션을 걸지 않는다(클래스 {@code NEVER}).
     */
    @Override
    public ClaimAdminResponse settleOrder(ClaimOrderSettlementCommand command, long adminId) {
        long claimId = command.claimId();
        Claim settled;
        try {
            settled = orderSettlementProcessor.settle(claimId, command.expectedVersion(), command.expectedOrderStatus(), command.expectedAction(),
                command.reason(), adminId);
        } catch (RuntimeException exception) {
            audit.orderSettled(adminId, claimId, false);
            throw exception;
        }
        audit.orderSettled(adminId, claimId, true);
        if (settled.status() == Claim.Status.REFUNDED) {
            progress(settled);
        }
        return presenter.toResponse(processor.getDetail(claimId));
    }

    private void progress(Claim held) {
        try {
            pipelineProcessor.progress(held);
        } catch (OrderException exception) {
            if (exception.getErrorCode() == OrderErrorCode.CANCELLATION_REFUND_RECORDING_UNAVAILABLE) {
                throw exception;
            }
            countFailure(held, exception);
        } catch (RuntimeException exception) {
            countFailure(held, exception);
        }
    }

    private void countFailure(Claim held, RuntimeException exception) {
        log.error("admin claim recovery interrupted after commit, scheduler will continue. claimId={}, error={}", held.id(), exception.getClass().getSimpleName(),
            RedactedThrowable.of(exception));
        try {
            orderCancellationProcessor.recordAttemptFailure(held);
        } catch (RuntimeException countFailure) {
            log.error("admin claim retry failure count not saved. claimId={}, error={}", held.id(), countFailure.getClass().getSimpleName(),
                RedactedThrowable.of(countFailure));
        }
    }
}
