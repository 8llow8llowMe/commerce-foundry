package com.commercefoundry.global.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 운영자 역할 나누기 ({@code auth.operator-roles.*}, #236). 기본값은 {@code application.yml} 에 둔다.
 *
 * <p>켜져 있으면(기본, 어드민 화면 #237 전환 뒤) 새 운영자 역할(OWNER · MANAGER · STAFF)을 주는 요청 — 역할을 지정한 운영자 추가와 역할 변경 — 을 받고,
 * 초기 시드 · 역할 없는 운영자 추가는 대표(OWNER)로 만든다. 꺼져 있으면 역할 지정 · 변경은 409 {@code AUTH_049} 이고 시드 · 역할 없는 추가는
 * 이행 전과 같은 ADMIN 이다 — 끄는 것이 되돌리기다. 상태 변경 · 목록은 플래그와 무관하다. 기존 ADMIN 은 OWNER 와 같은 권한으로 계속 인정한다.
 * 기존 ADMIN 행의 OWNER 이행(운영 데이터) 확인 뒤 ADMIN 정리 이슈에서 플래그를 지운다.
 *
 * @param issuanceEnabled 새 운영자 역할 발급 · 역할 변경을 받고 새 대표를 OWNER 로 만드는가. 기본 true
 */
@ConfigurationProperties(prefix = "auth.operator-roles")
public record OperatorRoleProperties(boolean issuanceEnabled) {
}
