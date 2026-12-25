package com.commercefoundry.domainlayer.member.domain.model;

/**
 * 고객 비밀번호 재설정 링크 하나의 권한 (#1879). 운영자 링크({@link AdminPasswordResetGrant})와 타입 · 저장 키를 모두 나눠 서로 바꿔 쓰지 못한다.
 * 회원 정보가 바뀌면 버전이 달라져 이전 링크를 거절한다. 토큰 원문과 이메일은 저장하지 않는다.
 */
public record CustomerPasswordResetGrant(long memberId, long memberVersion) {
}
