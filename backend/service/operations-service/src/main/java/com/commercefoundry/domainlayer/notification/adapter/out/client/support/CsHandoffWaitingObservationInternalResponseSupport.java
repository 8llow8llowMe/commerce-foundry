package com.commercefoundry.domainlayer.notification.adapter.out.client.support;

import com.commercefoundry.domainlayer.notification.domain.model.CsHandoffReminderPolicy;
import com.commercefoundry.domainlayer.notification.domain.model.CsHandoffWaitingPage;
import com.commercefoundry.global.support.RemoteResultCodes;
import feign.FeignException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.time.Instant;
import java.util.ArrayList;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * support 장기 미수락 관측의 서킷 · 예외 변환 · 응답 계약 검증(#471 PR-2b).
 *
 * <p>서킷 {@code support-service} 는 operations 의 support 호출 전용이다. 서킷 안에서는 원격 호출만 하고 계약 검증은 서킷 밖에서 한다 —
 * 우리 쪽 해석 문제가 서킷을 열지 않게. 실패는 모두 원인 없는 {@link IllegalStateException} 이다 — 스케줄러 안에서만 쓰여 HTTP 로 나가지 않으므로
 * 오류 코드를 두지 않는다. 원격 예외 · 본문 · URL 은 남기지 않는다. 형식이 어긋난 응답을 빈 목록으로 바꾸지 않는다.
 *
 * <p>응답에서는 {@code observedAt} · {@code businessHours.code} · {@code items[].conversationId · handoffRequestedAt · waitingSince} · {@code hasMore} 만 읽는다.
 * 검증: 성공 봉투, 크기 상한, 아이디 정규형(양의 long 문자열), 대기 시작점이 이관 요청 이후 · 관측 시각 이전, (요청 시각, 아이디) 엄격 오름차순 · 커서 뒤,
 * {@code hasMore} 인데 빈 목록 아님, {@code CLOSED} 면 빈 목록.
 */
@Slf4j
@Component
public class CsHandoffWaitingObservationInternalResponseSupport {
    static final String CIRCUIT_BREAKER = "support-service";
    private static final Pattern CONVERSATION_ID = Pattern.compile("[1-9][0-9]{0,18}");
    private final CircuitBreaker circuitBreaker;

    public CsHandoffWaitingObservationInternalResponseSupport(CircuitBreakerRegistry registry) {
        this.circuitBreaker = registry.circuitBreaker(CIRCUIT_BREAKER);
    }

    /** 호출 전 요청 값 확인. 우리 쪽 오류라 원격을 부르지 않고 바로 실패한다. */
    public void requireRequest(int minWaitMinutes, int size) {
        int maxMinutes = Math.toIntExact(CsHandoffReminderPolicy.MAX_INTERVAL.toMinutes());
        if (minWaitMinutes < 1 || minWaitMinutes > maxMinutes || size < 1 || size > CsHandoffReminderPolicy.PAGE_SIZE_LIMIT) {
            throw new IllegalArgumentException("Invalid CS handoff observation request");
        }
    }

    public JsonNode call(Supplier<JsonNode> remoteCall) {
        try {
            return circuitBreaker.executeSupplier(remoteCall);
        } catch (CallNotPermittedException ignored) {
            log.warn("cs_handoff_observation_failed reason=circuit_open");
        } catch (FeignException.FeignClientException exception) {
            log.error("cs_handoff_observation_failed reason=rejected status={}", exception.status());
        } catch (FeignException exception) {
            log.warn("cs_handoff_observation_failed reason=remote status={} type={}", exception.status(), exception.getClass().getSimpleName());
        } catch (RuntimeException exception) {
            log.warn("cs_handoff_observation_failed reason=remote type={}", exception.getClass().getSimpleName());
        }
        throw unavailable();
    }

    public CsHandoffWaitingPage toPage(JsonNode root, int size, CsHandoffWaitingPage.Cursor after) {
        try {
            return normalize(root, size, after);
        } catch (RuntimeException ignored) {
            // 본문 · 원인 예외에는 대화 아이디나 URL 이 실릴 수 있어 남기지 않는다.
            log.error("cs_handoff_observation_failed reason=contract resultCode={}", resultCode(root));
            throw unavailable();
        }
    }

    private static CsHandoffWaitingPage normalize(JsonNode root, int size, CsHandoffWaitingPage.Cursor after) {
        object(root);
        var header = root.path("dataHeader");
        object(header);
        var success = header.path("success");
        if (!success.isBoolean() || !success.booleanValue()) {
            throw new IllegalArgumentException("envelope");
        }
        var body = root.path("dataBody");
        object(body);
        Instant observedAt = instant(body.path("observedAt"));
        var businessHours = body.path("businessHours");
        object(businessHours);
        var code = businessHours.path("code");
        if (!code.isString()) {
            throw new IllegalArgumentException("businessHours");
        }
        var items = body.path("items");
        if (!items.isArray() || items.size() > size) {
            throw new IllegalArgumentException("items");
        }
        if ("CLOSED".equals(code.stringValue()) && !items.isEmpty()) {
            throw new IllegalArgumentException("closed");
        }
        var waitings = new ArrayList<CsHandoffWaitingPage.Waiting>(items.size());
        CsHandoffWaitingPage.Cursor previous = after;
        for (int index = 0; index < items.size(); index++) {
            var item = items.get(index);
            object(item);
            var waiting = new CsHandoffWaitingPage.Waiting(conversationId(item.path("conversationId")), instant(item.path("handoffRequestedAt")),
                instant(item.path("waitingSince")));
            if (waiting.waitingSince().isAfter(observedAt) || previous != null && !waiting.isAfter(previous)) {
                throw new IllegalArgumentException("order");
            }
            waitings.add(waiting);
            previous = new CsHandoffWaitingPage.Cursor(waiting.handoffRequestedAt(), waiting.conversationId());
        }
        var hasMore = body.path("hasMore");
        if (!hasMore.isBoolean()) {
            throw new IllegalArgumentException("hasMore");
        }
        // hasMore 인데 빈 목록이면 CsHandoffWaitingPage 가 거절한다.
        return new CsHandoffWaitingPage(observedAt, waitings, hasMore.booleanValue());
    }

    private static long conversationId(JsonNode node) {
        if (!node.isString() || !CONVERSATION_ID.matcher(node.stringValue()).matches()) {
            throw new IllegalArgumentException("conversationId");
        }
        return Long.parseLong(node.stringValue());
    }

    private static Instant instant(JsonNode node) {
        if (!node.isString()) {
            throw new IllegalArgumentException("instant");
        }
        return Instant.parse(node.stringValue());
    }

    private static void object(JsonNode node) {
        if (node == null || !node.isObject()) {
            throw new IllegalArgumentException("object");
        }
    }

    private static IllegalStateException unavailable() {
        return new IllegalStateException("CS handoff observation unavailable");
    }

    private static String resultCode(JsonNode root) {
        if (root == null || !root.isObject()) {
            return null;
        }
        var code = root.path("dataHeader").path("resultCode");
        return code.isString() ? RemoteResultCodes.loggable(code.stringValue()) : null;
    }
}
