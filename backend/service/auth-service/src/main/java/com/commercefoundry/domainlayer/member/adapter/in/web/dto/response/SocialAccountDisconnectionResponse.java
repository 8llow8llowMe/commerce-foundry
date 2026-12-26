package com.commercefoundry.domainlayer.member.adapter.in.web.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

@Schema(description = "소셜 계정 연결 해제 결과")
public record SocialAccountDisconnectionResponse(

    @Schema(description = "비밀번호를 쓰는 계정인지. 간편 로그인 전용 계정은 해제할 수 없어 이 응답에서는 항상 true 다", example = "true")
    boolean passwordEnabled,

    @Schema(description = "해제한 뒤 남은 제공자 제어 코드. FE가 이름과 아이콘을 매핑한다", allowableValues = {"kakao", "naver"})
    List<String> providers,

    @Schema(description = "이번 요청이 연결을 지워 현재 기기를 포함한 모든 로그인을 끊었는지. false 면 연결돼 있지 않던 제공자라 로그인을 그대로 둔다", example = "true")
    boolean sessionsRevoked
) {
}
