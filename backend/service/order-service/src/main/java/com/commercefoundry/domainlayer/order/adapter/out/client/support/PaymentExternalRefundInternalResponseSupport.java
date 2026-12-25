package com.commercefoundry.domainlayer.order.adapter.out.client.support;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.order.adapter.out.client.feign.dto.PaymentExternalRefundInternalResponse;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentExternalRefundQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentExternalRefundQueryResult.UnconfirmedReason;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundChannel;
import com.commercefoundry.global.support.RemoteResultCodes;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import feign.FeignException;
import feign.codec.DecodeException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * payment-service 외부 확인 환불 기록(external-refund)의 서킷 · 결과 분류 (#693, {@code payment-guide.md} §8 "외부 확인 환불 기록 명령", {@code coding-conventions.md} §10).
 * {@code FeignException} · 원격 본문 · cause 를 이 밖으로 내보내지 않는다.
 *
 * <p><b>확정은 좁게, 나머지는 닫힌 쪽이다</b> — 확정이 아닌 답을 확정으로 읽으면 payment 원장에 없는 환불을 order 가 환불 완료로 확정해 두 장부가 갈라진다. 그래서
 * 확정을 허락하는 {@code RECORDED} · {@code ALREADY_REFUNDED} 는 성공 봉투 · 같은 결제 · 같은 클레임 · {@code outcome} 문자열 정확 일치에 더해, payment 의 Info 팩터리가
 * 만드는 조합 그대로일 때만이다 — {@code RECORDED} 는 이유 {@code PG_VERIFIED} · {@code CLAIM_ALREADY_RECORDED} + 경로 {@code PG} · {@code OFF_PG} 정확 일치,
 * 또는 이유 {@code UNRECONCILED_EVIDENCE} + 경로 {@code OFF_PG} + {@code pgReconciled} false(#879, 대조 없이 근거로 기록),
 * {@code ALREADY_REFUNDED} 는 이유 {@code CLAIM_REFUND_SUCCEEDED} + 경로 null. 그 밖은 모두 확정을 막는 값({@code UNCONFIRMED} · {@code UNAVAILABLE})이다.
 *
 * <ul>
 *   <li>서킷 인스턴스는 {@value #CIRCUIT_BREAKER} 다 — 환불 실행({@code payment-cancellation}) · 무환불 판정({@code payment-cancellation-void})과 나눈다.
 *       설정은 {@code application.yml} 의 {@code resilience4j.circuitbreaker.instances.payment-cancellation-external-refund}, 4xx 는 세지 않는다.</li>
 *   <li>200 + 계약 — {@code outcome} 그대로다. {@code UNCONFIRMED} 중 이유 {@code PG_UNAVAILABLE}(PG 잔액 조회 장애)만 {@code UNAVAILABLE} 로 보고, 그 밖 이유는
 *       운영자 안내 묶음({@code UNCONFIRMED_REASONS})으로 옮긴다. 표에 없는 이유(없음 포함)는 {@link UnconfirmedReason#PAYMENT_RECORD_ANOMALY} 다(error 로그).</li>
 *   <li>200 인데 계약 위반(실패 봉투 · 본문 없음 · 다른 결제 · 다른 클레임 · 모르는 {@code outcome} · 이유나 경로가 위 조합과 다른 {@code RECORDED} · {@code ALREADY_REFUNDED})
 *       — {@code UNAVAILABLE} · {@value #CONTRACT_VIOLATION}(error 로그).</li>
 *   <li>{@code PAYMENT_012}(요청 겹침 — 결제 행 낙관 락 등, 다시 부르면 새로 판정한다) 4xx — {@code UNCONFIRMED} · {@link UnconfirmedReason#OTHER_REFUND_IN_PROGRESS}(warn 로그).
 *       그 밖의 {@code PAYMENT_*} 4xx({@code 001} · {@code 017} · {@code 019} · 검증 {@code 1xx} 등 요청과 결제 기록이 어긋난 것) — {@code UNCONFIRMED} ·
 *       {@link UnconfirmedReason#PAYMENT_RECORD_ANOMALY}(error 로그). 사유 코드는 그 resultCode 다.</li>
 *   <li>그 밖의 4xx(코드 없음 · 다른 도메인 코드 · 401 · 403 · 408 · 429) · 5xx · 타임아웃 · 전송 실패 · 서킷 오픈 — {@code UNAVAILABLE}.</li>
 *   <li>로그에는 status · resultCode · 판정 이유(코드 모양일 때만) · 묶음 · 경로 · 예외 타입 · 결제 · 클레임 아이디만 남긴다 — 결제키 · 주문 · 금액 · 원격 메시지는 남기지 않는다.</li>
 * </ul>
 */
@Slf4j
@Component
public class PaymentExternalRefundInternalResponseSupport {

    static final String CIRCUIT_BREAKER = "payment-cancellation-external-refund";
    /** payment 가 PG 잔액 조회에 답을 받지 못했다는 판정 이유 — 판정 장애로 본다. */
    static final String PG_UNAVAILABLE = "PG_UNAVAILABLE";
    static final String CIRCUIT_OPEN = "CIRCUIT_OPEN";
    static final String SERVER_ERROR = "SERVER_ERROR";
    static final String TRANSPORT_FAILURE = "TRANSPORT_FAILURE";
    static final String CLIENT_ERROR = "CLIENT_ERROR";
    static final String CONTRACT_VIOLATION = "CONTRACT_VIOLATION";
    /** 판정 이유가 비었을 때의 사유 코드. */
    static final String UNSPECIFIED_REASON = "UNSPECIFIED";
    /** 판정 이유가 코드 모양이 아닐 때의 사유 코드 — 원격 임의 문자열을 싣지 않는다. */
    static final String UNRECOGNIZED_REASON = "UNRECOGNIZED";
    /** payment 의 요청 겹침(결제 행 낙관 락 · 같은 claimId 의 다른 결제 행) — 다시 부르면 새로 판정하므로 다른 환불 진행 중으로 묶고 warn 으로 남긴다. */
    static final String PAYMENT_REQUEST_CONFLICT = "PAYMENT_012";
    /** PG 잔액으로 대조한 첫 기록의 판정 이유. */
    static final String PG_VERIFIED = "PG_VERIFIED";
    /** 대조 불가 결제를 운영자 근거로 남긴 첫 기록의 판정 이유 (#879). 재요청은 {@code CLAIM_ALREADY_RECORDED} 다. */
    static final String UNRECONCILED_EVIDENCE = "UNRECONCILED_EVIDENCE";
    /** {@code RECORDED} 가 받는 판정 이유 — payment {@code PaymentCancelExternalRefundInfo} 의 기록 팩터리가 허락하는 값이다. */
    static final Set<String> RECORDED_REASONS = Set.of(PG_VERIFIED, "CLAIM_ALREADY_RECORDED", UNRECONCILED_EVIDENCE);
    /** {@code ALREADY_REFUNDED} 가 받는 판정 이유 — payment {@code PaymentCancelExternalRefundInfo.alreadyRefunded} 가 쓰는 한 값이다. */
    static final String ALREADY_REFUNDED_REASON = "CLAIM_REFUND_SUCCEEDED";
    private static final String PAYMENT_CODE_PREFIX = "PAYMENT_";

    /**
     * payment 미확정 판정 이유({@code PaymentCancelExternalRefundInfo.Reason}) → 운영자 안내 묶음. {@code PG_UNAVAILABLE} 은 여기 없다 — 판정 장애({@code UNAVAILABLE})다.
     * 확정 이유({@link #RECORDED_REASONS} · {@code CLAIM_REFUND_SUCCEEDED})가 {@code UNCONFIRMED} 로 오거나 모르는 이유면
     * {@link UnconfirmedReason#PAYMENT_RECORD_ANOMALY} 다. payment 에 이유가 늘면 이 표와 시험을 함께 고친다.
     */
    static final Map<String, UnconfirmedReason> UNCONFIRMED_REASONS = Map.ofEntries(
        Map.entry("CLAIM_REFUND_PENDING", UnconfirmedReason.WAITING),
        Map.entry("REJECTION_SETTLING", UnconfirmedReason.WAITING),
        Map.entry("OTHER_CANCEL_PENDING", UnconfirmedReason.OTHER_REFUND_IN_PROGRESS),
        Map.entry("LEDGER_CHANGED", UnconfirmedReason.OTHER_REFUND_IN_PROGRESS),
        Map.entry("PG_LEDGER_MISMATCH", UnconfirmedReason.CHANNEL_MISMATCH),
        Map.entry("CLAIM_VOIDED", UnconfirmedReason.SEALED),
        Map.entry("PAYMENT_STATE_UNSUPPORTED", UnconfirmedReason.PAYMENT_RECORD_ANOMALY),
        Map.entry("CLAIM_STATE_UNSUPPORTED", UnconfirmedReason.PAYMENT_RECORD_ANOMALY),
        Map.entry("RETAINED_SHORT", UnconfirmedReason.PAYMENT_RECORD_ANOMALY),
        Map.entry("LOCAL_LEDGER_MISMATCH", UnconfirmedReason.PAYMENT_RECORD_ANOMALY),
        Map.entry("PG_CHECK_UNSUPPORTED", UnconfirmedReason.UNVERIFIABLE),
        Map.entry("EVIDENCE_CONFLICT", UnconfirmedReason.EVIDENCE_CONFLICT),
        Map.entry("EVIDENCE_DATE_INVALID", UnconfirmedReason.EVIDENCE_DATE_INVALID));

    private final CircuitBreaker circuitBreaker;
    private final JsonMapper jsonMapper;

    public PaymentExternalRefundInternalResponseSupport(CircuitBreakerRegistry circuitBreakerRegistry, JsonMapper jsonMapper) {
        this.circuitBreaker = circuitBreakerRegistry.circuitBreaker(CIRCUIT_BREAKER);
        this.jsonMapper = jsonMapper;
    }

    /** 원격 호출을 서킷으로 감싸고 결과로 분류한다. Feign · 서킷 예외는 던지지 않는다. */
    public PaymentExternalRefundQueryResult recordExternalRefund(
        long paymentId, long claimId, Supplier<Response<PaymentExternalRefundInternalResponse>> remoteCall
    ) {
        Response<PaymentExternalRefundInternalResponse> response;
        try {
            response = circuitBreaker.executeSupplier(remoteCall);
        } catch (CallNotPermittedException exception) {
            log.warn("payment-service external refund circuit open. circuitBreaker={}, paymentId={}, claimId={}", CIRCUIT_BREAKER, paymentId, claimId);
            return PaymentExternalRefundQueryResult.unavailable(CIRCUIT_OPEN);
        } catch (FeignException.FeignClientException exception) {
            // 서킷은 4xx 를 세지 않고(ignore-exceptions) 지나보냈다. resultCode 해석은 서킷 밖에서 한다
            return classifyClientError(exception, paymentId, claimId);
        } catch (FeignException exception) {
            log.warn("payment-service external refund unavailable. status={}, type={}, paymentId={}, claimId={}", exception.status(),
                exception.getClass().getSimpleName(), paymentId, claimId);
            return PaymentExternalRefundQueryResult.unavailable(remoteFailureReason(exception));
        }
        return classifyResponse(response, paymentId, claimId);
    }

    private PaymentExternalRefundQueryResult classifyResponse(Response<PaymentExternalRefundInternalResponse> response, long paymentId, long claimId) {
        if (response == null || response.dataHeader() == null || !response.dataHeader().success() || response.dataBody() == null) {
            return contractViolation(paymentId, claimId);
        }
        PaymentExternalRefundInternalResponse body = response.dataBody();
        if (!Long.toString(paymentId).equals(body.paymentId()) || !Long.toString(claimId).equals(body.claimId()) || body.outcome() == null) {
            return contractViolation(paymentId, claimId);
        }
        String reason = loggableReason(body.reason());
        return switch (body.outcome()) {
            case "RECORDED" -> recorded(body, reason, paymentId, claimId);
            case "ALREADY_REFUNDED" -> alreadyRefunded(body, reason, paymentId, claimId);
            case "UNCONFIRMED" -> unconfirmed(body.reason(), reason, paymentId, claimId);
            default -> contractViolation(paymentId, claimId);
        };
    }

    /**
     * 이유가 {@link #RECORDED_REASONS} 중 하나이고 경로가 {@code PG} · {@code OFF_PG} 정확 일치이며 대조 여부가 그 조합과 맞을 때만 확정이다.
     * 대조 여부를 주지 않는 이전 payment 의 응답(null)은 그대로 받는다.
     */
    private static PaymentExternalRefundQueryResult recorded(PaymentExternalRefundInternalResponse body, String reason, long paymentId, long claimId) {
        ManualRefundChannel channel = channelOf(body.channel());
        if (channel == null || body.reason() == null || !RECORDED_REASONS.contains(body.reason()) || !isReconciliationConsistent(body, channel)) {
            return contractViolation(paymentId, claimId);
        }
        log.info("payment-service recorded external refund. channel={}, reason={}, pgReconciled={}, paymentId={}, claimId={}", channel, reason,
            body.pgReconciled(), paymentId, claimId);
        return PaymentExternalRefundQueryResult.recorded(channel, body.pgReconciled(), reason);
    }

    /** 대조 없는 기록(false)은 결제사 밖 환불에만 있고 {@value #PG_VERIFIED} 일 수 없다. {@value #UNRECONCILED_EVIDENCE} 는 반드시 false 다 (#879). */
    private static boolean isReconciliationConsistent(PaymentExternalRefundInternalResponse body, ManualRefundChannel channel) {
        if (Boolean.FALSE.equals(body.pgReconciled())) {
            return channel == ManualRefundChannel.OFF_PG && !PG_VERIFIED.equals(body.reason());
        }
        return !UNRECONCILED_EVIDENCE.equals(body.reason());
    }

    /** 이유가 {@value #ALREADY_REFUNDED_REASON} 이고 경로가 null 일 때만 확정이다. */
    private static PaymentExternalRefundQueryResult alreadyRefunded(PaymentExternalRefundInternalResponse body, String reason, long paymentId, long claimId) {
        if (!ALREADY_REFUNDED_REASON.equals(body.reason()) || body.channel() != null) {
            return contractViolation(paymentId, claimId);
        }
        log.info("payment-service reported refund already succeeded. reason={}, paymentId={}, claimId={}", reason, paymentId, claimId);
        return PaymentExternalRefundQueryResult.alreadyRefunded(reason);
    }

    private static PaymentExternalRefundQueryResult unconfirmed(String rawReason, String reason, long paymentId, long claimId) {
        if (PG_UNAVAILABLE.equals(rawReason)) {
            log.warn("payment-service could not check PG for external refund. reason={}, paymentId={}, claimId={}", reason, paymentId, claimId);
            return PaymentExternalRefundQueryResult.unavailable(PG_UNAVAILABLE);
        }
        UnconfirmedReason group = rawReason == null ? null : UNCONFIRMED_REASONS.get(rawReason);
        if (group == null) {
            log.error("payment-service external refund returned unclassified unconfirmed reason. reason={}, paymentId={}, claimId={}", reason, paymentId, claimId);
            return PaymentExternalRefundQueryResult.unconfirmed(UnconfirmedReason.PAYMENT_RECORD_ANOMALY, reason);
        }
        log.warn("payment-service did not record external refund. group={}, reason={}, paymentId={}, claimId={}", group, reason, paymentId, claimId);
        return PaymentExternalRefundQueryResult.unconfirmed(group, reason);
    }

    private PaymentExternalRefundQueryResult classifyClientError(FeignException exception, long paymentId, long claimId) {
        String resultCode = RemoteResultCodes.loggable(resultCodeOf(exception));
        int status = exception.status();
        if (resultCode != null && resultCode.startsWith(PAYMENT_CODE_PREFIX)) {
            if (PAYMENT_REQUEST_CONFLICT.equals(resultCode)) {
                log.warn("payment-service rejected external refund. status={}, resultCode={}, paymentId={}, claimId={}", status, resultCode, paymentId, claimId);
                return PaymentExternalRefundQueryResult.unconfirmed(UnconfirmedReason.OTHER_REFUND_IN_PROGRESS, resultCode);
            }
            log.error("payment-service rejected external refund. status={}, resultCode={}, paymentId={}, claimId={}", status, resultCode, paymentId, claimId);
            return PaymentExternalRefundQueryResult.unconfirmed(UnconfirmedReason.PAYMENT_RECORD_ANOMALY, resultCode);
        }
        log.error("payment-service external refund returned unclassified client error. status={}, resultCode={}, paymentId={}, claimId={}", status, resultCode,
            paymentId, claimId);
        return PaymentExternalRefundQueryResult.unavailable(CLIENT_ERROR);
    }

    /** 응답 경로 문자열 → 경로. 정확히 {@code PG} · {@code OFF_PG} 일 때만이고 그 밖(없음 · 소문자 · 모르는 값)은 null 이다. */
    private static ManualRefundChannel channelOf(String value) {
        if (value == null) {
            return null;
        }
        return switch (value) {
            case "PG" -> ManualRefundChannel.PG;
            case "OFF_PG" -> ManualRefundChannel.OFF_PG;
            default -> null;
        };
    }

    private static String remoteFailureReason(FeignException exception) {
        if (exception instanceof DecodeException) {
            return CONTRACT_VIOLATION;
        }
        return exception.status() >= 500 ? SERVER_ERROR : TRANSPORT_FAILURE;
    }

    private static PaymentExternalRefundQueryResult contractViolation(long paymentId, long claimId) {
        log.error("payment-service external refund response violates contract. paymentId={}, claimId={}", paymentId, claimId);
        return PaymentExternalRefundQueryResult.unavailable(CONTRACT_VIOLATION);
    }

    /** 판정 이유를 사유 코드로 — 코드 모양일 때만 그대로이고, 비었으면 {@value #UNSPECIFIED_REASON}, 그 밖은 {@value #UNRECOGNIZED_REASON} 다. */
    private static String loggableReason(String reason) {
        if (reason == null || reason.isBlank()) {
            return UNSPECIFIED_REASON;
        }
        return PaymentExternalRefundQueryResult.isReasonCode(reason) ? reason : UNRECOGNIZED_REASON;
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
