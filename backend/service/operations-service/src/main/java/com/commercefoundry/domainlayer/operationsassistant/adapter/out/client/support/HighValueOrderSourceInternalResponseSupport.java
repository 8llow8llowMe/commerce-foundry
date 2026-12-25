package com.commercefoundry.domainlayer.operationsassistant.adapter.out.client.support;

import com.commercefoundry.domainlayer.operationsassistant.application.exception.HighValueOrderSourceException;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.HighValueOrderSourceException.Reason;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.HighValueOrderCandidate;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.HighValueOrderCandidatePage;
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
 * order 고액 주문 검토 후보 한 쪽 (#224, {@code api-design-guide.md} §1-5i {@code high-value-review-candidates}) 의 서킷 · 응답 계약 검증.
 *
 * <p>서킷은 이 원천 전용 인스턴스({@code order-high-value-orders})다 — 다른 order 원천 서킷과 나눠 한쪽 장애가 다른 종류의 스캔을 막지 않게 한다.
 * 4xx 는 서킷 실패로 세지 않는다(yml {@code ignore-exceptions}). 응답 해석은 서킷 밖에서 한다 — 대상이 정상 응답한 비정상 본문이 서킷을 열지 않게.
 * 실패는 원인 · 원격 본문 · 주문 아이디 없이 {@link HighValueOrderSourceException} 이고, 이 클래스는 로그를 남기지 않는다.
 * 받는 것: 성공 봉투, 상한 이하 행, 잘림이면 정확히 상한 개, 정규형 양의 long 문자열 주문 아이디(커서보다 크고 엄격한 오름차순 — 중복 없음),
 * 요청 범위 안 · 마이크로초 주문 생성 시각. 금액 하한은 원천이 적용하고 응답에 금액이 없어 여기서 다시 보지 않는다. 모르는 필드는 무시한다.
 */
@Component
@RequiredArgsConstructor
public class HighValueOrderSourceInternalResponseSupport {

    static final String CIRCUIT = "order-high-value-orders";
    private static final JsonMapper JSON = JsonMapper.builder()
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
        .build();

    private final CircuitBreakerRegistry registry;

    public HighValueOrderCandidatePage read(
        Supplier<ResponseEntity<String>> request, Instant fromInclusive, Instant cutoffExclusive, long afterOrderId, int limit
    ) {
        ResponseEntity<String> response;
        try {
            response = registry.circuitBreaker(CIRCUIT).executeSupplier(request);
        } catch (DecodeException exception) {
            throw new HighValueOrderSourceException(Reason.INVALID_RESPONSE);
        } catch (FeignException exception) {
            throw new HighValueOrderSourceException(reasonForStatus(exception.status()));
        } catch (CallNotPermittedException exception) {
            throw new HighValueOrderSourceException(Reason.UNAVAILABLE);
        } catch (RuntimeException exception) {
            // Feign 밖 예외(직렬화 · 로드밸런서 등)도 원천 확인 불가다. 원인을 싣지 않는다 — 요청 URL · 토큰이 예외 메시지에 섞일 수 있다.
            throw new HighValueOrderSourceException(Reason.UNAVAILABLE);
        }
        try {
            return page(response, fromInclusive, cutoffExclusive, afterOrderId, limit);
        } catch (JacksonException | IllegalArgumentException | DateTimeException exception) {
            // 해석 예외 메시지에는 주문 아이디 원문이 섞일 수 있다(NumberFormatException 등) — 원인을 싣지 않는다.
            throw new HighValueOrderSourceException(Reason.INVALID_RESPONSE);
        }
    }

    private static HighValueOrderCandidatePage page(
        ResponseEntity<String> response, Instant fromInclusive, Instant cutoffExclusive, long afterOrderId, int limit
    ) {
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

        var candidates = new ArrayList<HighValueOrderCandidate>(rows.size());
        long previous = afterOrderId;
        for (JsonNode row : rows) {
            require(row.isObject());
            long orderId = id(row.path("orderId"));
            // 커서보다 크고 엄격히 늘어난다 — 중복 · 되감기 · 커서 이전 주문을 거절한다.
            require(orderId > previous);
            previous = orderId;
            Instant orderedAt = instant(row.path("orderedAt"));
            require(!orderedAt.isBefore(fromInclusive) && orderedAt.isBefore(cutoffExclusive));
            candidates.add(new HighValueOrderCandidate(orderId, orderedAt));
        }
        return new HighValueOrderCandidatePage(candidates, truncated);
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
            throw new IllegalArgumentException("고액 주문 원천 응답이 계약과 다릅니다.");
        }
    }
}
