package com.commercefoundry.domainlayer.withdrawal.adapter.in.web.dto.request;

import com.commercefoundry.domainlayer.withdrawal.application.exception.WithdrawalValidationMessage;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Size;

/**
 * 필요한 값이 계정 종류마다 달라 필수 검증을 두지 않는다. 빠졌으면 재확인이 거절한다.
 * refresh 토큰은 재발급 · 로그아웃처럼 길이를 검증하지 않는다 — 발급 모양(43자)이 아니면 지문을 계산하기 전에 버린다.
 */
@Schema(description = "회원 탈퇴 본인 재확인. 계정 종류에 맞는 값을 보낸다")
public record WithdrawalRequest(

    @Schema(description = "현재 비밀번호. 비밀번호를 쓰는 계정에 필요하다(없으면 400 AUTH_058). 간편 로그인 전용 계정이면 보지 않는다", nullable = true)
    @Size(max = 64, message = WithdrawalValidationMessage.CURRENT_PASSWORD_LENGTH_INVALID)
    String currentPassword,

    @Schema(description = "지금 로그인의 refresh 토큰. 간편 로그인 전용 계정은 이 로그인이 최근 것인지 보는 데 필요하다(없으면 400 AUTH_073). "
        + "비밀번호를 쓰는 계정도 보내면 이 기기의 로그인을 함께 정리한다", example = "n4bQgYhMfWWaL-qgxVrQFaO_TxsrC4Is0V1sFbDwCgg", nullable = true)
    String refreshToken
) {

    /** 비밀번호 · 토큰 원문을 싣지 않는다 — 로그 · 예외 메시지로 새지 않게 ({@code coding-conventions.md} §8). */
    @Override
    public String toString() {
        return "WithdrawalRequest[]";
    }
}
