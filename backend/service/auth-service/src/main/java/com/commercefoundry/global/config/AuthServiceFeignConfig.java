package com.commercefoundry.global.config;

import com.commercefoundry.domainlayer.withdrawal.adapter.out.client.feign.MemberOrderObservationClient;
import com.commercefoundry.security.internal.InternalTokenIssuerConfigurer;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/**
 * internal Feign 클라이언트 등록 (#884 BE-3a — auth-service 의 첫 internal 호출). 웹 · JPA 슬라이스에서 빠지는 별도 설정 클래스에 둔다 —
 * Application 클래스나 {@code *FeaturesConfig} 에 두면 Feign 자동설정이 없는 슬라이스가 클라이언트를 만들려다 실패한다.
 *
 * <ul>
 *   <li>{@code clients} 로 등록할 클라이언트를 나열한다 — 스캔 범위를 넓히지 않는다. {@code defaultConfiguration} 은 두지 않는다(ArchUnit R6) —
 *       서비스 토큰 설정은 클라이언트마다 {@code configuration = InternalFeignClientConfiguration.class} 로 붙인다 ({@code security-guide.md} §9-5).</li>
 *   <li>{@link InternalTokenIssuerConfigurer} — 서비스 토큰 발급기({@code internalTokenIssuer}, HS256 공용 비밀). 사용자 access 토큰 발급기
 *       ({@code JwtIssuerConfigurer} 의 {@code jwtIssuer}, RS256 개인키)와 이름 · 타입이 다른 별개 빈이다. 빠뜨리면 클라이언트를 만들 때 기동이 멈춘다.</li>
 * </ul>
 */
@Configuration
@EnableFeignClients(clients = MemberOrderObservationClient.class)
@Import(InternalTokenIssuerConfigurer.class)
public class AuthServiceFeignConfig {
}
