package com.commercefoundry.domainlayer.withdrawal.adapter.out.client.support;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.withdrawal.adapter.out.client.feign.dto.MemberOrderObservationInternalResponse;
import com.commercefoundry.domainlayer.withdrawal.application.exception.WithdrawalErrorCode;
import com.commercefoundry.domainlayer.withdrawal.application.exception.WithdrawalException;
import com.commercefoundry.domainlayer.withdrawal.application.port.out.query.MemberOrderObservationQueryResult;
import com.commercefoundry.domainlayer.withdrawal.domain.model.ObservedOrderStatus;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import feign.FeignException;
import feign.RetryableException;
import feign.codec.DecodeException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * order-service 회원 범위 주문 · 클레임 관측 호출의 서킷 · 예외 변환 · 계약 검사 ({@code coding-conventions.md} §10, #884 BE-3a).
 * {@code FeignException} 과 원격 응답 모양을 이 밖으로 내보내지 않는다.
 *
 * <p><b>모든 실패는 같은 503 {@code AUTH_065} 다</b> — 탈퇴 미리보기는 관측 결과가 없으면 판정할 수 없고, 관측 불가를 0 건 · 탈퇴 가능으로 바꾸면 안 된다.
 * 대신 로그(warn)로 분류를 나눠 운영에서 진단한다.
 *
 * <table>
 *   <caption>결과 분류</caption>
 *   <tr><th>order-service 응답</th><th>로그 분류</th></tr>
 *   <tr><td>200 성공 봉투 + 계약을 지킨 본문</td><td>없음 — 관측 결과</td></tr>
 *   <tr><td>4xx(401 {@code SECURITY_007} · 403 {@code SECURITY_005} · 400 · 404 포함)</td><td>{@code rejected} — status · resultCode. 서킷 실패로 세지 않는다</td></tr>
 *   <tr><td>5xx(503 {@code ORDER_071} 포함)</td><td>{@code failed} — status · resultCode. 서킷 실패로 센다</td></tr>
 *   <tr><td>타임아웃 · 연결 실패 · 서킷 오픈 · 그 밖의 전송 실패</td><td>{@code transport failure} · {@code circuit open} — 예외 타입</td></tr>
 *   <tr><td>200 인데 실패 봉투 · 본문 없음 · 읽지 못한 본문 · 계약 위반</td><td>{@code violates contract} — 고정된 위반 사유. 서킷 실패로 센다</td></tr>
 * </table>
 *
 * <ul>
 *   <li>서킷 인스턴스는 {@value #CIRCUIT_BREAKER}(대상 서비스 논리명) — {@code application.yml} 의 {@code resilience4j.circuitbreaker.instances.order-service}.
 *       4xx({@code FeignClientException})는 그 인스턴스의 {@code ignore-exceptions} 로 서킷 실패로 세지 않는다. resultCode 는 <b>서킷 밖</b>(catch)에서 읽는다.</li>
 *   <li>401 {@code SECURITY_007} 은 서비스 토큰 비밀 · 서비스 ID 설정 문제라 재시도로 풀리지 않는다 ({@code security-guide.md} §9-5) — 다시 발급해 재시도하지 않는다.</li>
 *   <li>로그에는 status · resultCode · 예외 타입 · 고정 사유만 남긴다. resultCode 는 코드 모양일 때만 그대로이고 아니면 {@code <unrecognized>} 다. 응답 본문 원문은 남기지 않는다.
 *       원인 예외의 메시지에는 대상 응답 본문이 들어 있으므로 이 클래스가 던진 {@link WithdrawalException} 을 받는 핸들러는 원인을 로그하지 않는다.</li>
 * </ul>
 */
@Slf4j
@Component
public class MemberOrderObservationInternalResponseSupport {

    static final String CIRCUIT_BREAKER = "order-service";
    /** 로그에 그대로 남겨도 되는 resultCode 모양 ({@code coding-conventions.md} §10). 원격의 임의 문자열(CR/LF · 긴 값)을 로그에 넣지 않는다. */
    private static final Pattern RESULT_CODE = Pattern.compile("[A-Z][A-Z0-9_]*_[0-9]{3}");
    private static final int RESULT_CODE_MAX_LENGTH = 40;
    private static final int CLIENT_ERROR_MIN = 400;
    private static final int SERVER_ERROR_MIN = 500;

    private final CircuitBreaker circuitBreaker;
    private final JsonMapper jsonMapper;

    /** {@code jsonMapper} 는 서비스 컨텍스트의 빈(Boot 의 Jackson 3 자동설정)이다 — 오류 봉투의 resultCode 하나만 읽는다. */
    public MemberOrderObservationInternalResponseSupport(CircuitBreakerRegistry circuitBreakerRegistry, JsonMapper jsonMapper) {
        this.circuitBreaker = circuitBreakerRegistry.circuitBreaker(CIRCUIT_BREAKER);
        this.jsonMapper = jsonMapper;
    }

    /**
     * 원격 호출과 응답 계약 검사를 함께 서킷으로 감싸고, 실패를 {@link WithdrawalException} 으로 바꾼다.
     *
     * <p>계약 검사가 서킷 안에 있어 200 계약 위반도 서킷 실패로 센다 — 읽지 못한 본문({@link DecodeException})과 같다. 계약을 어기는 응답을 계속 받으면 서킷이 열려
     * order 를 더 부르지 않는다. 4xx({@code FeignClientException})는 계속 {@code ignore-exceptions} 로 세지 않는다.
     *
     * <p>계약 위반: 실패 봉투 · 헤더 · 본문 없음, 목록 없음, 항목 없음, 상태 · 유형 공백, 건수 없음 · 음수, 주문 상태 중복, auth 가 아는 주문 상태 누락(완결 목록 계약),
     * 클레임 건수 1 미만, 모든 건수의 합이 {@code long} 을 넘음. 모르는 상태 문자열은 위반이 아니다 — 판정이 막는 쪽으로 센다.
     *
     * @throws WithdrawalException {@code WITHDRAWAL_CHECK_UNAVAILABLE} — 응답을 받지 못했거나, 2xx 가 아니거나, 봉투 · 본문이 계약과 다르다
     */
    public MemberOrderObservationQueryResult observe(Supplier<Response<MemberOrderObservationInternalResponse>> remoteCall) {
        try {
            return circuitBreaker.executeSupplier(() -> toObservationResult(remoteCall.get()));
        } catch (CallNotPermittedException exception) {
            log.warn("order-service observation circuit open. circuitBreaker={}", CIRCUIT_BREAKER);
            throw unavailable(exception);
        } catch (ContractViolation violation) {
            log.warn("order-service observation violates contract. reason={}", violation.getMessage());
            throw unavailable(violation);
        } catch (DecodeException exception) {
            // 2xx 인데 본문을 읽지 못했다(JSON 아님 · 타입 불일치) — 계약 위반이다
            log.warn("order-service observation violates contract. reason=undecodable body");
            throw unavailable(exception);
        } catch (RetryableException exception) {
            log.warn("order-service observation transport failure. type={}", exception.getClass().getSimpleName());
            throw unavailable(exception);
        } catch (FeignException exception) {
            logHttpFailure(exception);
            throw unavailable(exception);
        } catch (RuntimeException exception) {
            log.warn("order-service observation transport failure. type={}", exception.getClass().getSimpleName());
            throw unavailable(exception);
        }
    }

    /** 관측 응답을 조회 결과로 바꾼다. 봉투나 본문이 계약과 다르면 추측하지 않고 {@link ContractViolation} 이다(서킷 안에서 부른다). */
    private static MemberOrderObservationQueryResult toObservationResult(Response<MemberOrderObservationInternalResponse> response) {
        if (response == null || response.dataHeader() == null || !response.dataHeader().success()) {
            throw new ContractViolation("success envelope required");
        }
        MemberOrderObservationInternalResponse body = response.dataBody();
        if (body == null) {
            throw new ContractViolation("body required");
        }
        MemberOrderObservationQueryResult result =
            new MemberOrderObservationQueryResult(body.observedAt(), orderCounts(body.orderStatusCounts()), claimCounts(body.claimStatusCounts()));
        requireTotalWithinLong(result);
        return result;
    }

    private static List<MemberOrderObservationQueryResult.OrderStatusCount> orderCounts(List<MemberOrderObservationInternalResponse.OrderStatusCount> items) {
        if (items == null) {
            throw new ContractViolation("orderStatusCounts required");
        }
        Set<String> seen = new HashSet<>();
        Set<ObservedOrderStatus> missing = EnumSet.allOf(ObservedOrderStatus.class);
        List<MemberOrderObservationQueryResult.OrderStatusCount> counts = new ArrayList<>(items.size());
        for (MemberOrderObservationInternalResponse.OrderStatusCount item : items) {
            if (item == null) {
                throw new ContractViolation("order status item required");
            }
            requireNonBlank(item.status(), "order status required");
            long count = requireNonNegative(item.count(), "order count must be zero or more");
            if (!seen.add(item.status())) {
                throw new ContractViolation("duplicate order status");
            }
            ObservedOrderStatus.parse(item.status()).ifPresent(missing::remove);
            counts.add(new MemberOrderObservationQueryResult.OrderStatusCount(item.status(), count));
        }
        if (!missing.isEmpty()) {
            throw new ContractViolation("known order status missing");
        }
        return counts;
    }

    private static List<MemberOrderObservationQueryResult.ClaimStatusCount> claimCounts(List<MemberOrderObservationInternalResponse.ClaimStatusCount> items) {
        if (items == null) {
            throw new ContractViolation("claimStatusCounts required");
        }
        List<MemberOrderObservationQueryResult.ClaimStatusCount> counts = new ArrayList<>(items.size());
        for (MemberOrderObservationInternalResponse.ClaimStatusCount item : items) {
            if (item == null) {
                throw new ContractViolation("claim status item required");
            }
            requireNonBlank(item.type(), "claim type required");
            requireNonBlank(item.status(), "claim status required");
            long count = requireNonNegative(item.count(), "claim count must be one or more");
            if (count < 1) {
                throw new ContractViolation("claim count must be one or more");
            }
            counts.add(new MemberOrderObservationQueryResult.ClaimStatusCount(item.type(), item.status(), item.refundFailure(), count));
        }
        return counts;
    }

    /**
     * 모든 주문 · 클레임 건수의 합이 {@code long} 안이어야 한다. 건수는 음수가 아니므로 이 합이 넘치지 않으면 사유별 합(부분합)도 넘치지 않는다 —
     * 판정이 합산 중 {@link ArithmeticException}(500)으로 깨지지 않게 여기서 관측 불가로 막는다.
     */
    private static void requireTotalWithinLong(MemberOrderObservationQueryResult result) {
        try {
            long total = 0;
            for (MemberOrderObservationQueryResult.OrderStatusCount item : result.orderStatusCounts()) {
                total = Math.addExact(total, item.count());
            }
            for (MemberOrderObservationQueryResult.ClaimStatusCount item : result.claimStatusCounts()) {
                total = Math.addExact(total, item.count());
            }
        } catch (ArithmeticException overflow) {
            throw new ContractViolation("count total overflows");
        }
    }

    private static void requireNonBlank(String value, String reason) {
        if (value == null || value.isBlank()) {
            throw new ContractViolation(reason);
        }
    }

    private static long requireNonNegative(Long value, String reason) {
        if (value == null || value < 0) {
            throw new ContractViolation(reason);
        }
        return value;
    }

    /** 4xx 는 rejected, 5xx 는 failed, 상태 없는 Feign 예외는 전송 실패로 남긴다. 본문은 resultCode 하나만 읽는다. */
    private void logHttpFailure(FeignException exception) {
        int status = exception.status();
        if (status >= CLIENT_ERROR_MIN && status < SERVER_ERROR_MIN) {
            log.warn("order-service observation rejected. status={}, resultCode={}", status, loggableResultCode(exception));
        } else if (status >= SERVER_ERROR_MIN) {
            log.warn("order-service observation failed. status={}, resultCode={}", status, loggableResultCode(exception));
        } else {
            log.warn("order-service observation transport failure. status={}, type={}", status, exception.getClass().getSimpleName());
        }
    }

    /** 오류 봉투의 {@code dataHeader.resultCode} — 코드 모양이 아니면 {@code <unrecognized>}, 본문 · 코드가 없으면 null 이다. */
    private String loggableResultCode(FeignException exception) {
        String body = exception.contentUTF8();
        if (body == null || body.isBlank()) {
            return null;
        }
        String resultCode;
        try {
            ErrorEnvelope envelope = jsonMapper.readValue(body, ErrorEnvelope.class);
            resultCode = envelope == null || envelope.dataHeader() == null ? null : envelope.dataHeader().resultCode();
        } catch (JacksonException parseFailure) {
            return null;
        }
        if (resultCode == null) {
            return null;
        }
        return resultCode.length() <= RESULT_CODE_MAX_LENGTH && RESULT_CODE.matcher(resultCode).matches() ? resultCode : "<unrecognized>";
    }

    private static WithdrawalException unavailable(Throwable cause) {
        return new WithdrawalException(WithdrawalErrorCode.WITHDRAWAL_CHECK_UNAVAILABLE, cause);
    }

    /** 응답 계약 위반. 메시지는 이 클래스가 정한 고정 사유뿐이다 — 응답 값을 싣지 않는다. */
    private static final class ContractViolation extends RuntimeException {

        private ContractViolation(String reason) {
            super(reason, null, false, false);
        }
    }

    /** 4xx · 5xx 오류 봉투에서 읽는 칸 — {@code dataHeader.resultCode} 하나다. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record ErrorEnvelope(ErrorHeader dataHeader) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record ErrorHeader(String resultCode) {
    }
}
