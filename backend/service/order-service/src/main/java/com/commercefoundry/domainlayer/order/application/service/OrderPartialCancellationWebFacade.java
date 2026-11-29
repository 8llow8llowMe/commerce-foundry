package com.commercefoundry.domainlayer.order.application.service;

import com.commercefoundry.common.exception.RedactedThrowable;
import com.commercefoundry.domainlayer.order.adapter.in.web.dto.response.OrderPartialCancellationQuoteResponse;
import com.commercefoundry.domainlayer.order.adapter.in.web.presenter.OrderPartialCancellationWebPresenter;
import com.commercefoundry.domainlayer.order.application.command.OrderPartialCancellationCommand;
import com.commercefoundry.domainlayer.order.application.command.OrderPartialCancellationQuoteCommand;
import com.commercefoundry.domainlayer.order.application.exception.ClaimRequestKeyConflictException;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.info.OrderPartialCancellationInfo;
import com.commercefoundry.domainlayer.order.application.info.OrderPartialCancellationQuoteInfo;
import com.commercefoundry.domainlayer.order.application.port.in.OrderPartialCancellationWebUseCase;
import com.commercefoundry.domainlayer.order.application.service.processor.OrderCancellationPipelineProcessor;
import com.commercefoundry.domainlayer.order.application.service.processor.OrderPartialCancellationProcessor;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import jakarta.persistence.LockTimeoutException;
import jakarta.persistence.OptimisticLockException;
import jakarta.persistence.PessimisticLockException;
import java.util.EnumSet;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 결제 후 고객 부분 취소 (#684 PR-4a · PR-4b, {@code order-flow-guide.md} §1-4 "접수" · "미리보기"). <b>트랜잭션을 걸지 않는다</b> — 결제수단 확인(payment 조회)과
 * 환불 · 재고 복원(PG 취소 · product 복원)이 원격 호출이라, Facade 에 걸면 DB 커넥션 · 주문 행 잠금을 쥔 채 원격을 기다리고 원격이 성공한 뒤의 롤백으로
 * "PG 는 취소했는데 DB 는 모르는" 상태가 생긴다. DB 구간은 Processor 의 짧은 트랜잭션(판정 · 접수 tx1 · 결과 읽기)으로 좁히고, 접수 뒤는 전체 취소와 같은 엔진이 잇는다.
 *
 * <p>흐름: 판정(읽기 — 재생이면 여기서 끝) → 결제수단 확인(원격) → 접수(tx1, 주문 NOWAIT 잠금) → 엔진 진행(환불 → 정리 → 복원) → 결과 읽기.
 * 미리보기는 판정(재생 없음) → 결제수단 확인(원격) → 계산(읽기)이다. 로그에는 주문 · 클레임 아이디만 남긴다 — 회원 · 요청 본문 · 금액은 남기지 않는다.
 *
 * <p>Info 를 돌려주는 {@link #requestPartialCancellation} · {@link #quotePartialCancellation} 은 UseCase 의 응답 변환 앞 단계다 — 엔진 시험 · 영속성 계약이
 * 응답 모양과 무관하게 판정 · 금액을 직접 본다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.NEVER)
public class OrderPartialCancellationWebFacade implements OrderPartialCancellationWebUseCase {

    /**
     * 판정 · 결제수단 확인에서 받으면 같은 키 · 같은 본문의 재생을 한 번 더 보는 거절 (결제 검토 LOW-1) — 같은 요청의 다른 시도가 판정의 재생 조회 뒤에 접수 · 환불을
     * 마치면 주문은 취소 요청 · 결제 완료(정리) · 취소 완료(020), 결제는 부분 취소 · 전액 취소(056)가 되어 재시도가 처음 결과 대신 409 를 받는다. 055 는 같은 판정
     * 단계의 상태성 거절이라 함께 둔다. 게이트(035) · 데이터 이상(033) · 404 는 재생과 무관해 그대로 낸다.
     */
    private static final Set<OrderErrorCode> REPLAY_ON_REJECTION = EnumSet.of(OrderErrorCode.ORDER_STATUS_TRANSITION_INVALID,
        OrderErrorCode.CANCELLATION_ALREADY_REJECTED, OrderErrorCode.PARTIAL_CANCELLATION_NOT_SUPPORTED);

    private final OrderPartialCancellationProcessor orderPartialCancellationProcessor;
    private final OrderCancellationPipelineProcessor orderCancellationPipelineProcessor;
    private final OrderPartialCancellationWebPresenter orderPartialCancellationWebPresenter;

    @Override
    public OrderPartialCancellationQuoteResponse quote(OrderPartialCancellationQuoteCommand command) {
        return orderPartialCancellationWebPresenter.toQuoteResponse(quotePartialCancellation(command));
    }

    @Override
    public Result request(OrderPartialCancellationCommand command) {
        OrderPartialCancellationInfo info = requestPartialCancellation(command);
        return new Result(info.created(), orderPartialCancellationWebPresenter.toResponse(info));
    }

    /** 미리보기 — 판정(잠금 없음) → 결제수단 확인(원격, 트랜잭션 밖) → 계산(읽기). 판정 · 금액은 접수와 같은 Processor 메서드다. */
    public OrderPartialCancellationQuoteInfo quotePartialCancellation(OrderPartialCancellationQuoteCommand command) {
        long paymentId = orderPartialCancellationProcessor.prepareQuote(command.memberId(), command.orderId());
        orderPartialCancellationProcessor.requirePartiallyCancelablePayment(command.memberId(), command.orderId(), paymentId);
        return orderPartialCancellationProcessor.quote(command, paymentId);
    }

    /** 접수 — 클래스 설명의 흐름. 응답은 엔진 진행 뒤(또는 재생) 다시 읽은 주문 상태 · 클레임 · 환불 내역이다. */
    public OrderPartialCancellationInfo requestPartialCancellation(OrderPartialCancellationCommand command) {
        OrderPartialCancellationProcessor.Preparation prepared;
        try {
            prepared = orderPartialCancellationProcessor.prepare(command);
            if (!prepared.isReplay()) {
                orderPartialCancellationProcessor.requirePartiallyCancelablePayment(command.memberId(), command.orderId(), prepared.paymentId());
            }
        } catch (OrderException rejection) {
            return result(command, replayAfterRejection(command, rejection).id(), false);
        }
        if (prepared.isReplay()) {
            return result(command, prepared.replay().id(), false);
        }
        long paymentId = prepared.paymentId();
        OrderPartialCancellationProcessor.Requested requested;
        try {
            requested = orderPartialCancellationProcessor.request(command, paymentId);
        } catch (ConcurrencyFailureException | ClaimRequestKeyConflictException | OptimisticLockException | PessimisticLockException
                 | LockTimeoutException exception) {
            // 잠금(NOWAIT) · 버전 · 키에서 졌다 — 같은 키 · 같은 본문이 먼저 접수했으면 재생, 아니면 다시 판정할 수 없다(다시 조회 뒤 재시도 — 409 ORDER_025)
            Claim replay = orderPartialCancellationProcessor.findReplay(command).orElseThrow(() -> {
                log.warn("partial cancel lost to a concurrent change. orderId={}, error={}", command.orderId(), exception.getClass().getSimpleName());
                return new OrderException(OrderErrorCode.ORDER_CONCURRENTLY_CHANGED);
            });
            return result(command, replay.id(), false);
        }
        if (requested.created()) {
            try {
                orderCancellationPipelineProcessor.progress(requested.claim());
            } catch (RuntimeException exception) {
                if (exception instanceof OrderException failure && failure.getErrorCode() == OrderErrorCode.CANCELLATION_REFUND_RECORDING_UNAVAILABLE) {
                    throw failure;
                }
                // 접수는 커밋됐다 — 클레임의 다음 시각에 재시도 스케줄러가 같은 클레임으로 잇는다
                log.error("partial cancel pipeline interrupted after request. orderId={}, claimId={}, error={}", command.orderId(), requested.claim().id(),
                    exception.getClass().getSimpleName(), RedactedThrowable.of(exception));
            }
        }
        return result(command, requested.claim().id(), requested.created());
    }

    /**
     * 판정 · 결제수단 확인의 거절 뒤 재생 (결제 검토 LOW-1, tx1 잠금 패배 처리와 같은 방식) — {@code REPLAY_ON_REJECTION} 이면 같은 키 · 같은 본문이 그 사이 먼저
     * 접수됐는지 한 번 더 읽어 그 클레임을 돌려주고, 없으면 처음 거절을 그대로 던진다. 같은 키 · 다른 본문이면 409 {@code ORDER_049} 가 난다(재생 판정 그대로).
     */
    private Claim replayAfterRejection(OrderPartialCancellationCommand command, OrderException rejection) {
        if (!REPLAY_ON_REJECTION.contains(rejection.getErrorCode())) {
            throw rejection;
        }
        return orderPartialCancellationProcessor.findReplay(command).orElseThrow(() -> rejection);
    }

    private OrderPartialCancellationInfo result(OrderPartialCancellationCommand command, long claimId, boolean created) {
        return orderPartialCancellationProcessor.result(command.memberId(), command.orderId(), claimId, created);
    }
}
