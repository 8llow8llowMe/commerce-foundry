package com.commercefoundry.domainlayer.withdrawal.application.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

/**
 * 회원 탈퇴 오류 코드 ({@code coding-conventions.md} §8, #884). 접두어는 서비스 단위 {@code AUTH_} 다.
 *
 * <p>회원이 없거나 활성 고객이 아니면 member 컨텍스트의 {@code AUTH_003}(404)이 그대로 올라간다 — 같은 서비스 · 같은 코드 공간이라 번역하지 않는다
 * ({@code architecture-guide.md} §3 컨텍스트 간 의존).
 */
@Getter
@RequiredArgsConstructor
public enum WithdrawalErrorCode {

    /**
     * 탈퇴 가능 여부를 정할 주문 · 클레임 사실을 order-service 에서 받지 못했다 — 타임아웃 · 연결 실패 · 서킷 오픈 · 5xx · 모든 4xx · 실패 봉투 · 응답 계약 위반.
     * 관측 불가를 0 건 · 탈퇴 가능으로 바꾸지 않는다.
     */
    WITHDRAWAL_CHECK_UNAVAILABLE("AUTH_065", "지금은 탈퇴 가능 여부를 확인할 수 없습니다. 잠시 후 다시 시도해 주세요.", HttpStatus.SERVICE_UNAVAILABLE);

    private final String code;
    private final String message;
    private final HttpStatus httpStatus;
}
