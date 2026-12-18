package com.commercefoundry.domainlayer.operationsassistant.adapter.out.client.support;

import com.commercefoundry.domainlayer.operationsassistant.application.exception.PaymentUnknownSourceException;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.PaymentUnknownSourceException.Reason;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentUnknownCandidate;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentUnknownCandidatePage;
import feign.FeignException;
import feign.codec.DecodeException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * payment 결과 미확정 결제 후보 한 쪽 (#224 P3-1 PR-C, {@code payment-observation-guide.md} {@code unknown-candidates}) 의 서킷 · 응답 계약 검증.
 *
 * <p>서킷은 이 원천 전용 인스턴스({@code payment-unknown-candidates})다 — 결제 이상 알림의 {@code payment-service} 서킷과 나눠 한쪽 장애가 다른 쪽을 열지 않게 한다.
 * 4xx 는 서킷 실패로 세지 않는다(yml {@code ignore-exceptions}). 응답 해석은 서킷 밖에서 한다 — 대상이 정상 응답한 비정상 본문이 서킷을 열지 않게.
 * 실패는 원인 · 원격 본문 · 결제 아이디 없이 {@link PaymentUnknownSourceException} 이고, 이 클래스는 로그를 남기지 않는다(결제 아이디는 PG 주문번호와 같은 값).
 * 받는 것: 성공 봉투, 상한 이하 행, 잘림이면 정확히 상한 개, 정규형 양의 long 문자열 결제 아이디, 계약의 일곱 사유, 요청 범위 안 · 마이크로초 승인 요청 시작 시각,
 * 시각 · 결제 아이디 엄격한 오름차순(중복 없음). 모르는 사유는 계약 위반이다(사유가 늘면 operations 가 먼저 판정을 정한다). 모르는 필드는 무시한다.
 */
@Component
@RequiredArgsConstructor
public class PaymentUnknownSourceInternalResponseSupport {

    static final String CIRCUIT = "payment-unknown-candidates";
    private static final JsonMapper JSON = JsonMapper.builder()
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
        .build();

    private final CircuitBreakerRegistry registry;

    public PaymentUnknownCandidatePage read(Supplier<ResponseEntity<String>> request, Instant fromInclusive, Instant cutoffExclusive, int limit) {
        ResponseEntity<String> response;
        try {
            response = registry.circuitBreaker(CIRCUIT).executeSupplier(request);
        } catch (DecodeException exception) {
            throw new PaymentUnknownSourceException(Reason.INVALID_RESPONSE);
        } catch (FeignException exception) {
            throw new PaymentUnknownSourceException(reasonForStatus(exception.status()));
        } catch (CallNotPermittedException exception) {
            throw new PaymentUnknownSourceException(Reason.UNAVAILABLE);
        } catch (RuntimeException exception) {
            // Feign 밖 예외(직렬화 · 로드밸런서 등)도 원천 확인 불가다. 원인을 싣지 않는다 — 요청 URL · 토큰이 예외 메시지에 섞일 수 있다.
            throw new PaymentUnknownSourceException(Reason.UNAVAILABLE);
        }
        try {
            return page(response, fromInclusive, cutoffExclusive, limit);
        } catch (JacksonException | IllegalArgumentException | DateTimeException exception) {
            // 해석 예외 메시지에는 결제 아이디 원문이 섞일 수 있다(NumberFormatException 등) — 원인을 싣지 않는다.
            throw new PaymentUnknownSourceException(Reason.INVALID_RESPONSE);
        }
    }

    private static PaymentUnknownCandidatePage page(ResponseEntity<String> response, Instant fromInclusive, Instant cutoffExclusive, int limit) {
        require(response != null && response.getStatusCode().value() == 200 && response.getBody() != null);
        JsonNode envelope = JSON.readTree(response.getBody());
        require(envelope != null && envelope.isObject());
        var header = envelope.path("dataHeader");
        var body = envelope.path("dataBody");
        require(header.isObject() && requiredBoolean(header.path("success"))
            && header.path("resultCode").isNull() && header.path("resultMessage").isNull() && header.path("fieldErrors").isNull()
            && body.isObject());

        var rows = body.path("candidates");
        boolean truncated = requiredBoolean(body.path("truncated"));
        require(rows.isArray() && rows.size() <= limit && (!truncated || rows.size() == limit));

        var candidates = new ArrayList<PaymentUnknownCandidate>(rows.size());
        var seen = new HashSet<Long>();
        PaymentUnknownCandidate previous = null;
        for (JsonNode row : rows) {
            require(row.isObject());
            long paymentId = id(row.path("paymentId"));
            Instant startedAt = instant(row.path("approvalStartedAt"));
            require(!startedAt.isBefore(fromInclusive) && startedAt.isBefore(cutoffExclusive) && seen.add(paymentId));
            require(row.path("unknownReason").isString());
            var reason = PaymentUnknownCandidate.Reason.valueOf(row.path("unknownReason").stringValue());
            if (previous != null) {
                require(startedAt.isAfter(previous.approvalStartedAt()) || startedAt.equals(previous.approvalStartedAt()) && paymentId > previous.paymentId());
            }
            previous = new PaymentUnknownCandidate(paymentId, startedAt, reason);
            candidates.add(previous);
        }
        return new PaymentUnknownCandidatePage(candidates, previous == null ? null : previous.approvalStartedAt(), truncated);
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

    private static long id(JsonNode value) {
        require(value.isString());
        String text = value.stringValue();
        long id = Long.parseLong(text);
        require(id > 0 && Long.toString(id).equals(text));
        return id;
    }

    private static Instant instant(JsonNode value) {
        require(value.isString());
        Instant instant = OffsetDateTime.parse(value.stringValue()).toInstant();
        require(!instant.isBefore(Instant.EPOCH) && instant.getNano() % 1_000 == 0);
        return instant;
    }

    private static boolean requiredBoolean(JsonNode value) {
        require(value.isBoolean());
        return value.booleanValue();
    }

    private static void require(boolean valid) {
        if (!valid) {
            throw new IllegalArgumentException("결과 미확정 결제 원천 응답이 계약과 다릅니다.");
        }
    }
}
