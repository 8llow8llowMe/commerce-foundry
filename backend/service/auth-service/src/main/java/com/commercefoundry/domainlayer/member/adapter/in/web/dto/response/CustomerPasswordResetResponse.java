package com.commercefoundry.domainlayer.member.adapter.in.web.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "비밀번호 재설정 결과. 토큰은 주지 않는다 — 다시 로그인한다")
public record CustomerPasswordResetResponse(

    @Schema(description = "이번 재설정으로 해제한 카카오 · 네이버 연결이 있었는지. true 면 로그인 뒤 다시 연결할 수 있다고 안내한다", example = "true")
    boolean socialAccountsUnlinked
) {
}
