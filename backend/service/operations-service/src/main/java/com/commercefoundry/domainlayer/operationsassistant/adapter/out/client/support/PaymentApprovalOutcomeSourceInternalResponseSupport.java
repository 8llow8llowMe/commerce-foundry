package com.commercefoundry.domainlayer.operationsassistant.adapter.out.client.support;

import com.commercefoundry.domainlayer.operationsassistant.application.exception.PaymentApprovalOutcomeSourceException;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.PaymentApprovalOutcomeSourceException.Reason;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentApprovalOutcomes;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentApprovalOutcomes.CurrencyOutcome;
import com.commercefoundry.shared.commerce.CurrencyCode;
import feign.FeignException;
import feign.codec.DecodeException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * payment 결제 승인 결과 집계 (#224, {@code payment-observation-guide.md} "결제 승인 결과 집계")의 서킷 · 응답 계약 검증.
 *
 * <p>서킷은 이 원천 전용 인스턴스({@code payment-approval-outcomes})다 — 결제 이상 알림({@code payment-service}) · 결제 결과 미확정({@code payment-unknown-candidates})
 * 서킷과 나눠 한쪽 장애가 다른 쪽을 열지 않게 한다. 4xx 는 서킷 실패로 세지 않는다(yml {@code ignore-exceptions}). 응답 해석은 서킷 밖에서 한다.
 * 실패는 원인 · 원격 본문 없이 {@link PaymentApprovalOutcomeSourceException} 이고, 이 클래스는 로그를 남기지 않는다.
 * 받는 것: 성공 봉투, 아는 통화 코드만 · 중복 없는 오름차순, 0 이상 정수 건수(둘 다 0 인 통화는 거절), 실패 0 이면 {@code null} · 아니면 요청 범위 안 마이크로초인 마지막 실패 시각.
 * 모르는 통화는 계약 위반이다(통화가 늘면 operations 가 먼저 원천 아이디 · 표시를 정한다). 모르는 필드는 무시한다.
 */
@Component
@RequiredArgsConstructor
public class PaymentApprovalOutcomeSourceInternalResponseSupport {

    static final String CIRCUIT = "payment-approval-outcomes";
    private static final JsonMapper JSON = JsonMapper.builder()
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
        .build();

    private final CircuitBreakerRegistry registry;

    public PaymentApprovalOutcomes read(Supplier<ResponseEntity<String>> request, Instant fromInclusive, Instant cutoffExclusive) {
        ResponseEntity<String> response;
        try {
            response = registry.circuitBreaker(CIRCUIT).executeSupplier(request);
        } catch (DecodeException exception) {
            throw new PaymentApprovalOutcomeSourceException(Reason.INVALID_RESPONSE);
        } catch (FeignException exception) {
            throw new PaymentApprovalOutcomeSourceException(reasonForStatus(exception.status()));
        } catch (CallNotPermittedException exception) {
            throw new PaymentApprovalOutcomeSourceException(Reason.UNAVAILABLE);
        } catch (RuntimeException exception) {
            // Feign 밖 예외(직렬화 · 로드밸런서 등)도 원천 확인 불가다. 원인을 싣지 않는다 — 요청 URL · 토큰이 예외 메시지에 섞일 수 있다.
            throw new PaymentApprovalOutcomeSourceException(Reason.UNAVAILABLE);
        }
        try {
            var outcomes = outcomes(response);
            outcomes.requireWithin(fromInclusive, cutoffExclusive);
            return outcomes;
        } catch (JacksonException | IllegalArgumentException | DateTimeException exception) {
            // 해석 예외 메시지에는 원격 본문이 섞일 수 있다 — 원인을 싣지 않는다.
            throw new PaymentApprovalOutcomeSourceException(Reason.INVALID_RESPONSE);
        }
    }

    private static PaymentApprovalOutcomes outcomes(ResponseEntity<String> response) {
        require(response != null && response.getStatusCode().value() == 200 && response.getBody() != null);
        JsonNode envelope = JSON.readTree(response.getBody());
        require(envelope != null && envelope.isObject());
        var header = envelope.path("dataHeader");
        var body = envelope.path("dataBody");
        require(header.isObject() && header.path("success").isBoolean() && header.path("success").booleanValue()
            && header.path("resultCode").isNull() && header.path("resultMessage").isNull() && header.path("fieldErrors").isNull()
            && body.isObject());

        var rows = body.path("currencies");
        require(rows.isArray() && rows.size() <= CurrencyCode.values().length);
        var currencies = new ArrayList<CurrencyOutcome>(rows.size());
        for (JsonNode row : rows) {
            require(row.isObject() && row.path("currency").isString());
            currencies.add(new CurrencyOutcome(CurrencyCode.valueOf(row.path("currency").stringValue()), count(row.path("failedOrderCount")),
                count(row.path("approvedOrderCount")), nullableInstant(row.path("lastFailedAttemptAt"))));
        }
        return new PaymentApprovalOutcomes(currencies);
    }

    private static Reason reasonForStatus(int status) {
        if (status == 401) {
            return Reason.UNAUTHENTICATED;
        }
        if (status == 403) {
            return Reason.FORBIDDEN;
        }
        if (status >= 400 && status < 500 && status != 408 && status != 429) {
            return Reason.REQUEST_REJECTED;
        }
        return Reason.UNAVAILABLE;
    }

    private static long count(JsonNode value) {
        require(value.isIntegralNumber() && value.canConvertToLong());
        return value.longValue();
    }

    /** 필드가 빠진 것과 {@code null} 을 구분한다 — 계약은 실패가 0이어도 필드를 {@code null} 로 싣는다. */
    private static Instant nullableInstant(JsonNode value) {
        if (value.isNull()) {
            return null;
        }
        require(value.isString());
        return OffsetDateTime.parse(value.stringValue()).toInstant();
    }

    private static void require(boolean valid) {
        if (!valid) {
            throw new IllegalArgumentException("결제 승인 결과 집계 원천 응답이 계약과 다릅니다.");
        }
    }
}
