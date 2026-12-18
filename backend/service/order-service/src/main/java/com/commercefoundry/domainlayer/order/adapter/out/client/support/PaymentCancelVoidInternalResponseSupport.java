package com.commercefoundry.domainlayer.order.adapter.out.client.support;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.order.adapter.out.client.feign.dto.PaymentCancelVoidInternalResponse;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentCancelVoidQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentCancelVoidQueryResult.Outcome;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentManualNoRefundQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentManualNoRefundQueryResult.UnconfirmedReason;
import com.commercefoundry.global.support.RemoteResultCodes;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import feign.FeignException;
import feign.codec.DecodeException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.util.Map;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * payment-service 무환불 판정(void)의 서킷 · 결과 분류 (#17 A4, {@code payment-guide.md} §8-1, {@code coding-conventions.md} §10).
 * {@code FeignException} · 원격 본문 · cause 를 이 밖으로 내보내지 않는다.
 *
 * <p><b>확정은 좁게, 나머지는 닫힌 쪽이다</b> — 무환불을 잘못 확정하면 환불이 나갔거나 나갈 수 있는 취소를 거절해 주문이 다시 출고된다. 그래서
 * {@code NO_REFUND_CONFIRMED} 는 성공 봉투 · 같은 결제 · 같은 클레임 · {@code outcome} 문자열 정확 일치 · {@code sealed=true} 를 모두 만족할 때만이고,
 * 그 밖은 모두 거절을 막는 값({@code REFUNDED} · {@code UNCONFIRMED} · {@code UNAVAILABLE})으로 분류한다.
 *
 * <ul>
 *   <li>서킷 인스턴스는 {@value #CIRCUIT_BREAKER} 다 — 환불 실행({@code payment-cancellation})과 나눠, 판정 장애가 환불 재시도 스케줄러를 막지 않게 한다.
 *       설정은 {@code application.yml} 의 {@code resilience4j.circuitbreaker.instances.payment-cancellation-void}, 4xx 는 세지 않는다.</li>
 *   <li>200 + 계약 — {@code outcome} 그대로다. {@code UNCONFIRMED} 중 이유 {@code PG_UNAVAILABLE}(PG 잔액 조회 장애)는 {@code UNAVAILABLE},
 *       {@code PG_CHECK_UNSUPPORTED}(구조적 대조 불가 — 가상계좌 · 해외 통화 · 결제키 없음)는 {@code UNVERIFIABLE}(#795 D5) 로 옮긴다. 결과 값으로 옮기는 이유는 이 둘뿐이고
 *       나머지 이유는 로그 전용이다.</li>
 *   <li>200 인데 계약 위반(실패 봉투 · 본문 없음 · 다른 결제 · 다른 클레임 · 모르는 {@code outcome} · {@code sealed} 가 true 가 아닌 확정) — {@code UNAVAILABLE}(error 로그).</li>
 *   <li>{@code PAYMENT_*} 4xx(404 {@code PAYMENT_001} · 409 {@code PAYMENT_019} · {@code 017} · {@code 012} · 400 검증 코드) — {@code UNCONFIRMED}, 사유는 그 코드.</li>
 *   <li>그 밖의 4xx(코드 없음 · 다른 도메인 코드 · 401 · 403 · 408 · 429) · 5xx · 타임아웃 · 전송 실패 · 서킷 오픈 — {@code UNAVAILABLE}.</li>
 *   <li>로그에는 status · resultCode · 판정 이유(코드 모양일 때만) · 예외 타입 · 결제 · 클레임 아이디만 남긴다.</li>
 * </ul>
 *
 * <p><b>수동 무환불 봉인({@link #sealManualNoRefund}, #795)도 이 support 가 분류한다</b> — 응답 봉투 · 서킷 인스턴스가 void 와 같다. 차이는 셋이다.
 * <ul>
 *   <li>확정({@code CONFIRMED})은 위 조건에 더해 판정 이유가 정확히 {@value #MANUAL_CONFIRMATION} 일 때만이다 — 그 밖의 확정 모양은 계약 위반({@code UNAVAILABLE})이다.
 *       그래서 "order 의 수동 거절이 있으면 payment 에 수동 근거 행이 있다"가 성립한다.</li>
 *   <li>미확정 이유와 {@code PAYMENT_*} 4xx 는 운영자 안내 묶음({@link #MANUAL_UNCONFIRMED_REASONS} · {@code 012} · {@code 019} · 400 검증 코드)으로 옮긴다. 표에 없는 이유 ·
 *       코드는 {@link UnconfirmedReason#PAYMENT_RECORD_ANOMALY}(error 로그)다. 수동 봉인은 PG 를 부르지 않으므로 {@code PG_UNAVAILABLE} 도 표 밖이다.
 *       200 미확정은 응답의 {@code sealed} 를 {@code paymentSealed} 로 그대로 옮긴다(결제 쪽이 이미 봉인됐는지 운영자 안내용).</li>
 *   <li>판정 이유를 결과에 실을지는 {@link PaymentManualNoRefundQueryResult#isReasonCode} 로 본다 — 결과 생성자와 같은 식이라 원격 이유 문자열로 생성자 예외가 나지 않는다.</li>
 *   <li>메모 · 행위자는 이 support 에 넘어오지 않는다 — 로그에 남을 수 없다.</li>
 * </ul>
 */
@Slf4j
@Component
public class PaymentCancelVoidInternalResponseSupport {

    static final String CIRCUIT_BREAKER = "payment-cancellation-void";
    /** payment 가 PG 잔액 조회에 답을 받지 못했다는 판정 이유 — 판정 장애로 본다. */
    static final String PG_UNAVAILABLE = "PG_UNAVAILABLE";
    /** payment 가 로컬 검사를 통과한 뒤 결제사 잔액 조회를 지원하지 않는 결제라고 답한 판정 이유 — 대조 불가({@code UNVERIFIABLE})로 본다 (#795 D5). */
    static final String PG_CHECK_UNSUPPORTED = "PG_CHECK_UNSUPPORTED";
    static final String CIRCUIT_OPEN = "CIRCUIT_OPEN";
    static final String SERVER_ERROR = "SERVER_ERROR";
    static final String TRANSPORT_FAILURE = "TRANSPORT_FAILURE";
    static final String CLIENT_ERROR = "CLIENT_ERROR";
    static final String CONTRACT_VIOLATION = "CONTRACT_VIOLATION";
    /** 판정 이유가 비었을 때의 사유 코드. */
    static final String UNSPECIFIED_REASON = "UNSPECIFIED";
    /** 판정 이유가 코드 모양이 아닐 때의 사유 코드 — 원격 임의 문자열을 싣지 않는다. */
    static final String UNRECOGNIZED_REASON = "UNRECOGNIZED";
    private static final String PAYMENT_CODE_PREFIX = "PAYMENT_";
    /** 수동 봉인 확정이 받는 판정 이유 — payment {@code PaymentManualNoRefundProcessor} 가 확정에 쓰는 한 값이다. */
    static final String MANUAL_CONFIRMATION = "MANUAL_CONFIRMATION";
    /** payment 의 요청 겹침(결제 행 낙관 락 · 같은 claimId 의 다른 결제 행) — 다시 부르면 새로 판정한다. */
    static final String PAYMENT_REQUEST_CONFLICT = "PAYMENT_012";
    /** 근거 충돌 · 주문 · 금액 불일치 · 자동 취소 클레임 — 같은 클레임의 다른 근거 재호출이 여기다. */
    static final String PAYMENT_KEY_REUSED = "PAYMENT_019";
    /** payment 400 검증 코드 — 폴백 {@code PAYMENT_100} · 필드별 {@code PAYMENT_101~199}(수동 근거 칸 {@code 128}~{@code 130} 포함, payment {@code PaymentErrorCode}). */
    private static final Pattern PAYMENT_VALIDATION_CODE = Pattern.compile("PAYMENT_1[0-9]{2}");

    /**
     * payment 수동 봉인 미확정 판정 이유({@code PaymentCancelVoidInfo.Reason}) → 운영자 안내 묶음. 수동 봉인이 실제로 내는 이유만 둔다 —
     * 표에 없는 이유(없음 · 자동 판정 전용 이유 포함)는 {@link UnconfirmedReason#PAYMENT_RECORD_ANOMALY} 다. payment 에 이유가 늘면 이 표와 시험을 함께 고친다.
     */
    static final Map<String, UnconfirmedReason> MANUAL_UNCONFIRMED_REASONS = Map.ofEntries(
        Map.entry("CLAIM_REFUND_PENDING", UnconfirmedReason.REFUND_IN_PROGRESS),
        Map.entry("REJECTION_SETTLING", UnconfirmedReason.REFUND_IN_PROGRESS),
        Map.entry("OTHER_CANCEL_PENDING", UnconfirmedReason.REFUND_IN_PROGRESS),
        Map.entry("OTHER_CANCEL_SETTLING", UnconfirmedReason.REFUND_IN_PROGRESS),
        Map.entry("PG_CHECK_SUPPORTED", UnconfirmedReason.PG_VERIFIABLE),
        Map.entry("LOCAL_LEDGER_MISMATCH", UnconfirmedReason.PAYMENT_RECORD_ANOMALY),
        Map.entry("RETAINED_SHORT", UnconfirmedReason.PAYMENT_RECORD_ANOMALY),
        Map.entry("AUTO_CANCEL_UNRESOLVED", UnconfirmedReason.PAYMENT_RECORD_ANOMALY),
        Map.entry("PAYMENT_STATE_UNSUPPORTED", UnconfirmedReason.PAYMENT_RECORD_ANOMALY),
        Map.entry("CLAIM_STATE_UNSUPPORTED", UnconfirmedReason.PAYMENT_RECORD_ANOMALY));

    private final CircuitBreaker circuitBreaker;
    private final JsonMapper jsonMapper;

    public PaymentCancelVoidInternalResponseSupport(CircuitBreakerRegistry circuitBreakerRegistry, JsonMapper jsonMapper) {
        this.circuitBreaker = circuitBreakerRegistry.circuitBreaker(CIRCUIT_BREAKER);
        this.jsonMapper = jsonMapper;
    }

    /** 원격 호출을 서킷으로 감싸고 결과로 분류한다. Feign · 서킷 예외는 던지지 않는다. */
    public PaymentCancelVoidQueryResult confirmNoRefund(long paymentId, long claimId, Supplier<Response<PaymentCancelVoidInternalResponse>> remoteCall) {
        Response<PaymentCancelVoidInternalResponse> response;
        try {
            response = circuitBreaker.executeSupplier(remoteCall);
        } catch (CallNotPermittedException exception) {
            log.warn("payment-service void circuit open. circuitBreaker={}, paymentId={}, claimId={}", CIRCUIT_BREAKER, paymentId, claimId);
            return unavailable(CIRCUIT_OPEN);
        } catch (FeignException.FeignClientException exception) {
            // 서킷은 4xx 를 세지 않고(ignore-exceptions) 지나보냈다. resultCode 해석은 서킷 밖에서 한다
            return classifyClientError(exception, paymentId, claimId);
        } catch (FeignException exception) {
            log.warn("payment-service void unavailable. status={}, type={}, paymentId={}, claimId={}", exception.status(),
                exception.getClass().getSimpleName(), paymentId, claimId);
            return unavailable(remoteFailureReason(exception));
        }
        return classifyResponse(response, paymentId, claimId);
    }

    private PaymentCancelVoidQueryResult classifyResponse(Response<PaymentCancelVoidInternalResponse> response, long paymentId, long claimId) {
        if (response == null || response.dataHeader() == null || !response.dataHeader().success() || response.dataBody() == null) {
            return contractViolation(paymentId, claimId);
        }
        PaymentCancelVoidInternalResponse body = response.dataBody();
        if (!Long.toString(paymentId).equals(body.paymentId()) || !Long.toString(claimId).equals(body.claimId()) || body.outcome() == null) {
            return contractViolation(paymentId, claimId);
        }
        String reason = loggableReason(body.reason(), PaymentCancelVoidQueryResult::isReasonCode);
        PaymentCancelVoidQueryResult result = switch (body.outcome()) {
            case "NO_REFUND_CONFIRMED" -> Boolean.TRUE.equals(body.sealed()) ? new PaymentCancelVoidQueryResult(Outcome.NO_REFUND_CONFIRMED, reason) : null;
            case "REFUNDED" -> new PaymentCancelVoidQueryResult(Outcome.REFUNDED, reason);
            case "UNCONFIRMED" -> voidUnconfirmed(body.reason(), reason);
            default -> null;
        };
        if (result == null) {
            return contractViolation(paymentId, claimId);
        }
        if (result.isNoRefundConfirmed()) {
            log.info("payment-service confirmed no refund. reason={}, paymentId={}, claimId={}", reason, paymentId, claimId);
        } else {
            log.warn("payment-service did not confirm no refund. outcome={}, reason={}, paymentId={}, claimId={}", result.outcome(), reason, paymentId, claimId);
        }
        return result;
    }

    /** 200 {@code UNCONFIRMED} — 이유가 정확히 {@value #PG_UNAVAILABLE} 이면 판정 장애, {@value #PG_CHECK_UNSUPPORTED} 면 대조 불가, 그 밖은 미확정이다. */
    private static PaymentCancelVoidQueryResult voidUnconfirmed(String remoteReason, String reason) {
        if (PG_UNAVAILABLE.equals(remoteReason)) {
            return unavailable(PG_UNAVAILABLE);
        }
        if (PG_CHECK_UNSUPPORTED.equals(remoteReason)) {
            return new PaymentCancelVoidQueryResult(Outcome.UNVERIFIABLE, PG_CHECK_UNSUPPORTED);
        }
        return new PaymentCancelVoidQueryResult(Outcome.UNCONFIRMED, reason);
    }

    private PaymentCancelVoidQueryResult classifyClientError(FeignException exception, long paymentId, long claimId) {
        String resultCode = RemoteResultCodes.loggable(resultCodeOf(exception));
        int status = exception.status();
        if (resultCode != null && resultCode.startsWith(PAYMENT_CODE_PREFIX)) {
            log.warn("payment-service rejected void. status={}, resultCode={}, paymentId={}, claimId={}", status, resultCode, paymentId, claimId);
            return new PaymentCancelVoidQueryResult(Outcome.UNCONFIRMED, resultCode);
        }
        log.error("payment-service void returned unclassified client error. status={}, resultCode={}, paymentId={}, claimId={}", status, resultCode,
            paymentId, claimId);
        return unavailable(CLIENT_ERROR);
    }

    /** 수동 봉인 원격 호출을 void 서킷으로 감싸고 결과로 분류한다. Feign · 서킷 예외는 던지지 않는다. */
    public PaymentManualNoRefundQueryResult sealManualNoRefund(
        long paymentId, long claimId, Supplier<Response<PaymentCancelVoidInternalResponse>> remoteCall
    ) {
        Response<PaymentCancelVoidInternalResponse> response;
        try {
            response = circuitBreaker.executeSupplier(remoteCall);
        } catch (CallNotPermittedException exception) {
            log.warn("payment-service manual no-refund circuit open. circuitBreaker={}, paymentId={}, claimId={}", CIRCUIT_BREAKER, paymentId, claimId);
            return PaymentManualNoRefundQueryResult.unavailable(CIRCUIT_OPEN);
        } catch (FeignException.FeignClientException exception) {
            // 서킷은 4xx 를 세지 않고(ignore-exceptions) 지나보냈다. resultCode 해석은 서킷 밖에서 한다
            return classifyManualClientError(exception, paymentId, claimId);
        } catch (FeignException exception) {
            log.warn("payment-service manual no-refund unavailable. status={}, type={}, paymentId={}, claimId={}", exception.status(),
                exception.getClass().getSimpleName(), paymentId, claimId);
            return PaymentManualNoRefundQueryResult.unavailable(remoteFailureReason(exception));
        }
        return classifyManualResponse(response, paymentId, claimId);
    }

    private static PaymentManualNoRefundQueryResult classifyManualResponse(
        Response<PaymentCancelVoidInternalResponse> response, long paymentId, long claimId
    ) {
        if (response == null || response.dataHeader() == null || !response.dataHeader().success() || response.dataBody() == null) {
            return manualContractViolation(paymentId, claimId);
        }
        PaymentCancelVoidInternalResponse body = response.dataBody();
        if (!Long.toString(paymentId).equals(body.paymentId()) || !Long.toString(claimId).equals(body.claimId()) || body.outcome() == null) {
            return manualContractViolation(paymentId, claimId);
        }
        String reason = loggableReason(body.reason(), PaymentManualNoRefundQueryResult::isReasonCode);
        return switch (body.outcome()) {
            case "NO_REFUND_CONFIRMED" -> manualConfirmed(body, reason, paymentId, claimId);
            case "REFUNDED" -> {
                log.warn("payment-service reported refund instead of manual no-refund. reason={}, paymentId={}, claimId={}", reason, paymentId, claimId);
                yield PaymentManualNoRefundQueryResult.refunded(reason);
            }
            case "UNCONFIRMED" -> manualUnconfirmed(body, reason, paymentId, claimId);
            default -> manualContractViolation(paymentId, claimId);
        };
    }

    /** {@code sealed=true} 이고 이유가 정확히 {@value #MANUAL_CONFIRMATION} 일 때만 확정이다. */
    private static PaymentManualNoRefundQueryResult manualConfirmed(PaymentCancelVoidInternalResponse body, String reason, long paymentId, long claimId) {
        if (!Boolean.TRUE.equals(body.sealed()) || !MANUAL_CONFIRMATION.equals(body.reason())) {
            return manualContractViolation(paymentId, claimId);
        }
        log.info("payment-service sealed manual no-refund. reason={}, paymentId={}, claimId={}", reason, paymentId, claimId);
        return PaymentManualNoRefundQueryResult.confirmed(reason);
    }

    /** 이유를 안내 묶음으로 옮기고 응답의 {@code sealed} 를 그대로 싣는다 — 이유가 없거나(null · 키 없음) 표 밖이면 결제 기록 이상이다. */
    private static PaymentManualNoRefundQueryResult manualUnconfirmed(PaymentCancelVoidInternalResponse body, String reason, long paymentId, long claimId) {
        Boolean sealed = body.sealed();
        UnconfirmedReason group = body.reason() == null ? null : MANUAL_UNCONFIRMED_REASONS.get(body.reason());
        if (group == null) {
            log.error("payment-service manual no-refund returned unclassified unconfirmed reason. reason={}, sealed={}, paymentId={}, claimId={}", reason, sealed,
                paymentId, claimId);
            return PaymentManualNoRefundQueryResult.unconfirmed(UnconfirmedReason.PAYMENT_RECORD_ANOMALY, reason, sealed);
        }
        log.warn("payment-service did not seal manual no-refund. group={}, reason={}, sealed={}, paymentId={}, claimId={}", group, reason, sealed, paymentId,
            claimId);
        return PaymentManualNoRefundQueryResult.unconfirmed(group, reason, sealed);
    }

    private PaymentManualNoRefundQueryResult classifyManualClientError(FeignException exception, long paymentId, long claimId) {
        String resultCode = RemoteResultCodes.loggable(resultCodeOf(exception));
        int status = exception.status();
        if (resultCode != null && resultCode.startsWith(PAYMENT_CODE_PREFIX)) {
            UnconfirmedReason group = manualClientErrorGroup(status, resultCode);
            if (group == UnconfirmedReason.PAYMENT_RECORD_ANOMALY || group == UnconfirmedReason.REQUEST_REJECTED) {
                // 검증 거절도 error 다 — order 가 같은 규칙으로 먼저 검증하므로 payment 400 은 두 검증이 어긋났다는 신호다
                log.error("payment-service rejected manual no-refund. status={}, resultCode={}, group={}, paymentId={}, claimId={}", status, resultCode, group,
                    paymentId, claimId);
            } else {
                log.warn("payment-service rejected manual no-refund. status={}, resultCode={}, group={}, paymentId={}, claimId={}", status, resultCode, group,
                    paymentId, claimId);
            }
            return PaymentManualNoRefundQueryResult.unconfirmed(group, resultCode);
        }
        log.error("payment-service manual no-refund returned unclassified client error. status={}, resultCode={}, paymentId={}, claimId={}", status,
            resultCode, paymentId, claimId);
        return PaymentManualNoRefundQueryResult.unavailable(CLIENT_ERROR);
    }

    /** {@code PAYMENT_*} 4xx → 안내 묶음. 400 검증 코드만 요청 거절이고, 같은 코드라도 400 이 아니면 결제 기록 이상이다. */
    private static UnconfirmedReason manualClientErrorGroup(int status, String resultCode) {
        if (PAYMENT_REQUEST_CONFLICT.equals(resultCode)) {
            return UnconfirmedReason.REFUND_IN_PROGRESS;
        }
        if (PAYMENT_KEY_REUSED.equals(resultCode)) {
            return UnconfirmedReason.EVIDENCE_CONFLICT;
        }
        if (status == 400 && PAYMENT_VALIDATION_CODE.matcher(resultCode).matches()) {
            return UnconfirmedReason.REQUEST_REJECTED;
        }
        return UnconfirmedReason.PAYMENT_RECORD_ANOMALY;
    }

    private static PaymentManualNoRefundQueryResult manualContractViolation(long paymentId, long claimId) {
        log.error("payment-service manual no-refund response violates contract. paymentId={}, claimId={}", paymentId, claimId);
        return PaymentManualNoRefundQueryResult.unavailable(CONTRACT_VIOLATION);
    }

    private static String remoteFailureReason(FeignException exception) {
        if (exception instanceof DecodeException) {
            return CONTRACT_VIOLATION;
        }
        return exception.status() >= 500 ? SERVER_ERROR : TRANSPORT_FAILURE;
    }

    private static PaymentCancelVoidQueryResult contractViolation(long paymentId, long claimId) {
        log.error("payment-service void response violates contract. paymentId={}, claimId={}", paymentId, claimId);
        return unavailable(CONTRACT_VIOLATION);
    }

    private static PaymentCancelVoidQueryResult unavailable(String reasonCode) {
        return new PaymentCancelVoidQueryResult(Outcome.UNAVAILABLE, reasonCode);
    }

    /**
     * 판정 이유를 사유 코드로 — 실을 결과 타입의 판정({@code isReasonCode})을 통과할 때만 그대로이고, 비었으면 {@value #UNSPECIFIED_REASON}, 그 밖은
     * {@value #UNRECOGNIZED_REASON} 다. 결과 타입마다 자기 판정을 넘겨 생성자 검증과 어긋나지 않게 한다.
     */
    private static String loggableReason(String reason, Predicate<String> isReasonCode) {
        if (reason == null || reason.isBlank()) {
            return UNSPECIFIED_REASON;
        }
        return isReasonCode.test(reason) ? reason : UNRECOGNIZED_REASON;
    }

    /** 오류 봉투의 {@code dataHeader.resultCode}. 본문이 없거나 JSON 이 아니거나 코드가 없으면 null 이다. */
    private String resultCodeOf(FeignException exception) {
        String body = exception.contentUTF8();
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            ErrorEnvelope envelope = jsonMapper.readValue(body, ErrorEnvelope.class);
            return envelope == null || envelope.dataHeader() == null ? null : envelope.dataHeader().resultCode();
        } catch (JacksonException parseFailure) {
            return null;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record ErrorEnvelope(ErrorHeader dataHeader) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record ErrorHeader(String resultCode) {
    }
}
