package com.commercefoundry.global.properties;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 상담 실시간 연결 (#470 PR-1a, 설계 3~5). 값이 빠지면 기본값, 범위를 벗어나면 기동하지 않는다.
 *
 * @param ticketTtl 1회용 티켓 수명 — 기본 60초(설계 3)
 * @param maxConnectionDuration 연결 하나의 최대 수명 — 기본 30분. 넘으면 서버가 닫고 클라이언트는 새 티켓으로 다시 붙어 순번 재구독한다
 * @param maxConnectionsPerInstance 인스턴스당 동시 연결 상한 — 기본 500. 넘으면 연결을 받자마자 닫는다
 * @param maxConnectionsPerConversation 대화 하나의 동시 연결 상한(같은 고객의 여러 탭) — 기본 3
 * @param maxFrameBytes 받는 프레임 크기 상한 — 기본 4096 바이트(구독 · 핑만 받는다)
 * @param snapshotMaxMessages 재구독 한 번에 돌려줄 최대 메시지 수 — 기본 500. 넘으면 잘림을 알리고 클라이언트가 REST 커서로 채운다
 * @param allowedOrigins 브라우저 Origin 허용 목록 — 게이트웨이 CORS 와 같은 값을 준다. 비면 어떤 브라우저 Origin 도 받지 않는다
 */
@ConfigurationProperties(prefix = "support.stream")
public record SupportStreamProperties(Duration ticketTtl, Duration maxConnectionDuration, Integer maxConnectionsPerInstance,
                                      Integer maxConnectionsPerConversation, Integer maxFrameBytes, Integer snapshotMaxMessages,
                                      List<String> allowedOrigins) {

    public SupportStreamProperties {
        ticketTtl = bounded(ticketTtl, Duration.ofSeconds(60), Duration.ofMinutes(5), "ticket-ttl");
        maxConnectionDuration = bounded(maxConnectionDuration, Duration.ofMinutes(30), Duration.ofHours(4), "max-connection-duration");
        maxConnectionsPerInstance = bounded(maxConnectionsPerInstance, 500, 10_000, "max-connections-per-instance");
        maxConnectionsPerConversation = bounded(maxConnectionsPerConversation, 3, 20, "max-connections-per-conversation");
        maxFrameBytes = bounded(maxFrameBytes, 4096, 65_536, "max-frame-bytes");
        snapshotMaxMessages = bounded(snapshotMaxMessages, 500, 2_000, "snapshot-max-messages");
        allowedOrigins = allowedOrigins == null ? List.of() : allowedOrigins.stream().filter(origin -> !origin.isBlank()).map(String::strip).toList();
    }

    private static Duration bounded(Duration value, Duration defaultValue, Duration maximum, String name) {
        Duration resolved = value == null ? defaultValue : value;
        if (resolved.isZero() || resolved.isNegative() || resolved.compareTo(maximum) > 0) {
            throw new IllegalArgumentException("support.stream." + name + " 가 허용 범위를 벗어났습니다.");
        }
        return resolved;
    }

    private static int bounded(Integer value, int defaultValue, int maximum, String name) {
        int resolved = value == null ? defaultValue : value;
        if (resolved < 1 || resolved > maximum) {
            throw new IllegalArgumentException("support.stream." + name + " 가 허용 범위를 벗어났습니다.");
        }
        return resolved;
    }
}
