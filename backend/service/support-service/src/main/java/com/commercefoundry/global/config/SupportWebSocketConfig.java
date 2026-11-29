package com.commercefoundry.global.config;

import com.commercefoundry.domainlayer.conversation.adapter.in.ws.ConversationStreamWebSocketHandler;
import com.commercefoundry.global.properties.SupportStreamProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/**
 * 고객 상담 실시간 연결 {@code /ws/v1/support} (#470 PR-1a, 설계 3). 인증은 핸드셰이크의 1회용 티켓이 한다 — 서비스 보안 체인은 이 경로를 막지 않는다
 * (어드민 · internal 밖이라 {@code permitAll}). Origin 은 {@code support.stream.allowed-origins} 만 받는다(비면 브라우저 교차 Origin 을 모두 거절).
 */
@Configuration
@EnableWebSocket
@EnableConfigurationProperties(SupportStreamProperties.class)
public class SupportWebSocketConfig implements WebSocketConfigurer {

    public static final String STREAM_PATH = "/ws/v1/support";

    private final ConversationStreamWebSocketHandler handler;
    private final SupportStreamProperties properties;

    public SupportWebSocketConfig(ConversationStreamWebSocketHandler handler, SupportStreamProperties properties) {
        this.handler = handler;
        this.properties = properties;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(handler, STREAM_PATH).setAllowedOrigins(properties.allowedOrigins().toArray(String[]::new));
    }
}
