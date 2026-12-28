package com.commercefoundry.domainlayer.conversation.application.command;

import java.util.UUID;

/**
 * 회원 탈퇴 이벤트로 열린 상담을 종료하는 요청(#1932).
 *
 * @param eventId 봉투 eventId — 로그로만 쓴다. 상태 조건으로 멱등이라 처리 기록을 두지 않는다
 */
public record MemberWithdrawnCommand(UUID eventId, long memberId) {
}
