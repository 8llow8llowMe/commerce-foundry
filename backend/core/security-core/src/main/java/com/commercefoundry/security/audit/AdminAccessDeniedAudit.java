package com.commercefoundry.security.audit;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.core.env.Environment;

/**
 * 운영자 권한 거부 감사 (#236, {@code security-guide.md} §11-4) — 운영자 역할 토큰의 403 을 {@code admin.audit} 한 줄로 남긴다.
 *
 * <pre>action=ADMIN_ACCESS_DENIED actorMemberId=&lt;sub&gt; target=admin-api?method=PATCH&amp;resource=claims result=FAILURE</pre>
 *
 * <ul>
 *   <li>대상은 HTTP 메서드와 {@code /api/v1/admin/} 바로 아래 한 구간(자원 이름)뿐이다. 그 아래 식별자 · 쿼리 · 본문 · 토큰 · jti 는 싣지 않는다.
 *       자원 이름이 {@code [a-z0-9-]} 가 아니면 {@code unknown}, 어드민 경로가 아니면 {@code non-admin} 이다.</li>
 *   <li>폭주 억제 — 같은 (행위자, 메서드, 자원)은 {@code window} 에 한 줄만 남긴다. 기억하는 키가 {@code maxKeys} 에 차면 지난 키를 지우고,
 *       그래도 차 있으면 새 키는 감사하지 않고 억제 건수만 세어 {@code window} 에 한 번 WARN 으로 남긴다.</li>
 *   <li>억제 상태는 인스턴스 메모리다 — 재시작하면 비고, 인스턴스마다 따로 센다. 인스턴스 수 · 재시작만큼 줄이 늘 수 있다.</li>
 * </ul>
 *
 * 설정: {@code security.admin-audit.access-denied.window}(기본 1분, 1초~1시간) · {@code security.admin-audit.access-denied.max-keys}(기본 1,000, 1~100,000).
 */
@Slf4j
public final class AdminAccessDeniedAudit {

    public static final String ACTION = "ADMIN_ACCESS_DENIED";
    public static final String WINDOW_PROPERTY = "security.admin-audit.access-denied.window";
    public static final String MAX_KEYS_PROPERTY = "security.admin-audit.access-denied.max-keys";
    static final Duration DEFAULT_WINDOW = Duration.ofMinutes(1);
    static final int DEFAULT_MAX_KEYS = 1_000;

    private static final String ADMIN_PREFIX = "/api/v1/admin/";
    private static final Pattern RESOURCE = Pattern.compile("[a-z0-9-]{1,40}");
    private static final Pattern METHOD = Pattern.compile("[A-Z]{1,10}");

    private final Clock clock;
    private final Duration window;
    private final int maxKeys;
    private final Map<String, Instant> lastWritten = new ConcurrentHashMap<>();
    private final AtomicLong suppressed = new AtomicLong();
    private final AtomicReference<Instant> lastSuppressionWarning = new AtomicReference<>();

    public AdminAccessDeniedAudit(Clock clock, Duration window, int maxKeys) {
        if (window == null || window.compareTo(Duration.ofSeconds(1)) < 0 || window.compareTo(Duration.ofHours(1)) > 0) {
            throw new IllegalArgumentException(WINDOW_PROPERTY + " must be between 1s and 1h");
        }
        if (maxKeys < 1 || maxKeys > 100_000) {
            throw new IllegalArgumentException(MAX_KEYS_PROPERTY + " must be between 1 and 100000");
        }
        this.clock = clock;
        this.window = window;
        this.maxKeys = maxKeys;
    }

    /** 서비스 설정에서 읽는다. 키가 없으면 기본값, 범위 밖이면 기동을 멈춘다. */
    public static AdminAccessDeniedAudit fromEnvironment(Environment environment) {
        String window = environment.getProperty(WINDOW_PROPERTY);
        Integer maxKeys = environment.getProperty(MAX_KEYS_PROPERTY, Integer.class);
        return new AdminAccessDeniedAudit(Clock.systemUTC(), window == null ? DEFAULT_WINDOW : DurationStyle.detectAndParse(window),
            maxKeys == null ? DEFAULT_MAX_KEYS : maxKeys);
    }

    /**
     * 운영자 역할 토큰의 거부 한 건. 억제 창 안의 같은 키면 남기지 않는다. 감사 실패는 응답을 바꾸지 않는다(예외 타입만 WARN).
     *
     * @param path 쿼리 없는 요청 경로({@code getRequestURI})
     */
    public void deny(long actorMemberId, String method, String path) {
        String target = target(method, path);
        String key = actorMemberId + " " + target;
        Instant now = clock.instant();
        try {
            if (!lastWritten.containsKey(key) && lastWritten.size() >= maxKeys) {
                lastWritten.values().removeIf(at -> !now.isBefore(at.plus(window)));
                if (lastWritten.size() >= maxKeys) {
                    suppress(now);
                    return;
                }
            }
            boolean[] due = {false};
            lastWritten.compute(key, (ignored, at) -> {
                if (at == null || !now.isBefore(at.plus(window))) {
                    due[0] = true;
                    return now;
                }
                return at;
            });
            if (due[0]) {
                AdminAuditLog.write(ACTION, actorMemberId, target, false);
            }
        } catch (RuntimeException exception) {
            log.warn("admin access denied audit failed. failure={}", exception.getClass().getSimpleName());
        }
    }

    private void suppress(Instant now) {
        long count = suppressed.incrementAndGet();
        Instant last = lastSuppressionWarning.get();
        if ((last == null || !now.isBefore(last.plus(window))) && lastSuppressionWarning.compareAndSet(last, now)) {
            log.warn("admin access denied audit suppressed. suppressedTotal={}, maxKeys={}", count, maxKeys);
        }
    }

    /** {@code admin-api?method=<METHOD>&resource=<자원>} — {@link AdminAuditLog} 대상 형식의 조회 조건 모양이다. */
    static String target(String method, String path) {
        String safeMethod = method != null && METHOD.matcher(method).matches() ? method : "OTHER";
        return "admin-api?method=" + safeMethod + "&resource=" + resource(path);
    }

    private static String resource(String path) {
        if (path == null || !path.startsWith(ADMIN_PREFIX)) {
            return "non-admin";
        }
        String rest = path.substring(ADMIN_PREFIX.length());
        int end = indexOfAny(rest);
        String segment = end < 0 ? rest : rest.substring(0, end);
        return RESOURCE.matcher(segment).matches() ? segment : "unknown";
    }

    private static int indexOfAny(String value) {
        int slash = value.indexOf('/');
        int semicolon = value.indexOf(';');
        if (slash < 0) {
            return semicolon;
        }
        return semicolon < 0 ? slash : Math.min(slash, semicolon);
    }
}
