package com.commercefoundry.domainlayer.storetheme.application.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

@Getter
@RequiredArgsConstructor
public enum StoreThemeErrorCode {
    CONFLICT("STORE_THEME_001", "테마가 변경되었습니다. 다시 조회해 주세요.", HttpStatus.CONFLICT),
    CONTRAST("STORE_THEME_002", "텍스트와 배경의 명암 대비는 4.5:1 이상이어야 합니다.", HttpStatus.BAD_REQUEST),
    FONTS("STORE_THEME_003", "글꼴 토큰마다 허용된 프리셋을 선택해 주세요.", HttpStatus.BAD_REQUEST),
    REVISION_NOT_FOUND("STORE_THEME_004", "게시 이력을 찾을 수 없습니다.", HttpStatus.NOT_FOUND),
    NO_DRAFT("STORE_THEME_005", "게시할 초안을 먼저 저장해 주세요.", HttpStatus.CONFLICT),
    COLORS("STORE_THEME_101", "색 프리셋 하나 또는 10개 HEX 색 토큰을 입력해 주세요.", HttpStatus.BAD_REQUEST),
    INVALID_REQUEST("STORE_THEME_100", "테마 요청 형식이 올바르지 않습니다.", HttpStatus.BAD_REQUEST),
    VERSION_OR_PAGE("STORE_THEME_102", "버전 또는 페이지 값이 올바르지 않습니다.", HttpStatus.BAD_REQUEST),
    PARAMETER_TYPE_INVALID("STORE_THEME_198", "요청 파라미터 형식이 올바르지 않습니다.", HttpStatus.BAD_REQUEST);

    private final String code;
    private final String message;
    private final HttpStatus httpStatus;
}
