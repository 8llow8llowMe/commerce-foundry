package com.commercefoundry.domainlayer.cart.application.command;

import java.util.UUID;

/**
 * 회원 탈퇴 이벤트로 장바구니를 정리하는 요청 (#1926).
 *
 * @param eventId 봉투 eventId — 처리 기록(멱등) 키
 */
public record MemberWithdrawnCommand(UUID eventId, long memberId) {
}
