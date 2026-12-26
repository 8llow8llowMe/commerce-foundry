package com.commercefoundry.domainlayer.member.application.info;

/**
 * 소셜 연결 해제의 결과 (#1895).
 *
 * @param accounts 해제한 뒤의 연결 상태
 * @param sessionsRevoked 이번 요청이 연결을 지워 그 회원의 refresh 토큰을 모두 폐기했는가. 연결돼 있지 않았으면 false
 */
public record SocialAccountDisconnectionInfo(SocialAccountsInfo accounts, boolean sessionsRevoked) {
}
