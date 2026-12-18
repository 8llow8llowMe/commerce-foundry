package com.commercefoundry.domainlayer.operationsassistant.application.command;

import com.commercefoundry.domainlayer.operationsassistant.application.exception.AssistantFindingErrorCode;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.AssistantFindingException;
import com.commercefoundry.domainlayer.operationsassistant.application.model.AssistantFindingStatusFilter;
import java.util.Objects;

/**
 * 어드민 탐지 결과 목록 조건. 형식 검증(종류 패턴 · page 하한 · size 범위)은 컨트롤러가 끝냈다.
 *
 * @param status 처리 상태(컨트롤러 기본 {@code OPEN})
 * @param type 탐지 종류 코드. 없거나 빈 문자열 · 공백뿐이면 필터 없음(null, 보이는 종류 전체), 모르는 종류 · 보이지 않는 종류면 빈 페이지
 * @param page 0 부터 센다. page × size 가 int 를 넘으면 400 {@code ASSISTANT_FINDING_101} — DB 를 읽지 않는다
 * @param size 1 ~ 100
 */
public record AssistantFindingSearchCommand(AssistantFindingStatusFilter status, String type, int page, int size) {

    public AssistantFindingSearchCommand {
        Objects.requireNonNull(status, "status");
        type = type == null || type.isBlank() ? null : type;
        if ((long) page * size > Integer.MAX_VALUE) {
            throw new AssistantFindingException(AssistantFindingErrorCode.PAGE_OUT_OF_RANGE);
        }
    }
}
