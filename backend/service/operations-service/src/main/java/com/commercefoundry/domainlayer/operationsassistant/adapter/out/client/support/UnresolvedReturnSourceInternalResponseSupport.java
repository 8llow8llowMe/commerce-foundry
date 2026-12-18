package com.commercefoundry.domainlayer.operationsassistant.adapter.out.client.support;

import com.commercefoundry.domainlayer.operationsassistant.application.exception.UnresolvedReturnSourceException;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.UnresolvedReturnSourceException.Reason;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.UnresolvedReturnCandidate;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.UnresolvedReturnCandidatePage;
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
 * order 미처리 반품 검토 후보 한 쪽 (#224 P2, {@code api-design-guide.md} §1-5f) 의 서킷 · 응답 계약 검증.
 *
 * <p>서킷은 이 원천 전용 인스턴스({@code order-unresolved-returns})다 — 4xx 는 서킷 실패로 세지 않는다(yml {@code ignore-exceptions}).
 * 응답 해석은 서킷 밖에서 한다 — 대상이 정상 응답한 비정상 본문이 서킷을 열지 않게. 실패는 원인 · 원격 본문 없이 {@link UnresolvedReturnSourceException} 이다.
 * 받는 것: 성공 봉투, 상한 이하 행, 잘림이면 정확히 상한 개, 정규형 양의 long 문자열 클레임 · 주문 아이디, 계약의 다섯 상태, 요청 범위 안 · 마이크로초 접수 시각,
 * 접수 시각 · 클레임 아이디 엄격한 오름차순(중복 없음), null 이거나 마이크로초인 승인 · 다음 시도 시각, 0 이상의 시도 횟수. 모르는 필드는 무시한다.
 */
@Component
@RequiredArgsConstructor
public class UnresolvedReturnSourceInternalResponseSupport {

    static final String CIRCUIT = "order-unresolved-returns";
    private static final JsonMapper JSON = JsonMapper.builder()
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
        .build();

    private final CircuitBreakerRegistry registry;

    public UnresolvedReturnCandidatePage read(Supplier<ResponseEntity<String>> request, Instant fromInclusive, Instant cutoffExclusive, int limit) {
        ResponseEntity<String> response;
        try {
            response = registry.circuitBreaker(CIRCUIT).executeSupplier(request);
        } catch (DecodeException exception) {
            throw new UnresolvedReturnSourceException(Reason.INVALID_RESPONSE);
        } catch (FeignException exception) {
            throw new UnresolvedReturnSourceException(reasonForStatus(exception.status()));
        } catch (CallNotPermittedException exception) {
            throw new UnresolvedReturnSourceException(Reason.UNAVAILABLE);
        } catch (RuntimeException exception) {
            // Feign 밖 예외(직렬화 · 로드밸런서 등)도 원천 확인 불가다. 원인을 싣지 않는다 — 요청 URL · 토큰이 예외 메시지에 섞일 수 있다.
            throw new UnresolvedReturnSourceException(Reason.UNAVAILABLE);
        }
        try {
            return page(response, fromInclusive, cutoffExclusive, limit);
        } catch (JacksonException | IllegalArgumentException | DateTimeException exception) {
            throw new UnresolvedReturnSourceException(Reason.INVALID_RESPONSE);
        }
    }

    private static UnresolvedReturnCandidatePage page(ResponseEntity<String> response, Instant fromInclusive, Instant cutoffExclusive, int limit) {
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

        var candidates = new ArrayList<UnresolvedReturnCandidate>(rows.size());
        var seen = new HashSet<Long>();
        UnresolvedReturnCandidate previous = null;
        for (JsonNode row : rows) {
            require(row.isObject());
            long claimId = id(row.path("claimId"));
            id(row.path("orderId"));
            require(row.path("status").isString());
            var status = UnresolvedReturnCandidate.Status.valueOf(row.path("status").stringValue());
            Instant requestedAt = instant(row.path("requestedAt"));
            require(!requestedAt.isBefore(fromInclusive) && requestedAt.isBefore(cutoffExclusive) && seen.add(claimId));
            Instant approvedAt = optionalInstant(row.path("approvedAt"));
            var attemptCount = row.path("attemptCount");
            require(attemptCount.isIntegralNumber() && attemptCount.canConvertToInt() && attemptCount.intValue() >= 0);
            optionalInstant(row.path("nextAttemptAt"));
            if (previous != null) {
                require(requestedAt.isAfter(previous.requestedAt()) || requestedAt.equals(previous.requestedAt()) && claimId > previous.claimId());
            }
            previous = new UnresolvedReturnCandidate(claimId, status, requestedAt, approvedAt);
            candidates.add(previous);
        }
        return new UnresolvedReturnCandidatePage(candidates, previous == null ? null : previous.requestedAt(), truncated);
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

    private static Instant optionalInstant(JsonNode value) {
        return value.isMissingNode() || value.isNull() ? null : instant(value);
    }

    private static boolean requiredBoolean(JsonNode value) {
        require(value.isBoolean());
        return value.booleanValue();
    }

    private static void require(boolean valid) {
        if (!valid) {
            throw new IllegalArgumentException("미처리 반품 원천 응답이 계약과 다릅니다.");
        }
    }
}
