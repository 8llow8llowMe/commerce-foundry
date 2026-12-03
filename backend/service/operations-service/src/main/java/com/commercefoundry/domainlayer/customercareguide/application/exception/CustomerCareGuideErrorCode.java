package com.commercefoundry.domainlayer.customercareguide.application.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

@Getter
@RequiredArgsConstructor
public enum CustomerCareGuideErrorCode {
    NOT_FOUND("CUSTOMER_CARE_GUIDE_001", "조회할 고객 안내가 없습니다.", HttpStatus.NOT_FOUND),
    CONFLICT("CUSTOMER_CARE_GUIDE_020", "고객 안내가 변경되었습니다. 다시 조회해 주세요.", HttpStatus.CONFLICT),
    REVIEW_REQUIRED("CUSTOMER_CARE_GUIDE_021", "내용을 확인한 뒤 게시해 주세요.", HttpStatus.BAD_REQUEST),
    EMPTY_DRAFT("CUSTOMER_CARE_GUIDE_022", "한 항목 이상 작성한 뒤 게시해 주세요.", HttpStatus.BAD_REQUEST),
    INVALID_REQUEST("CUSTOMER_CARE_GUIDE_100", "요청 값이 올바르지 않습니다.", HttpStatus.BAD_REQUEST),
    PARAMETER_TYPE_INVALID("CUSTOMER_CARE_GUIDE_198", "요청 파라미터 형식이 올바르지 않습니다.", HttpStatus.BAD_REQUEST),
    PARAMETER_REQUIRED("CUSTOMER_CARE_GUIDE_199", "필수 요청 파라미터가 없습니다.", HttpStatus.BAD_REQUEST);

    private final String code;
    private final String message;
    private final HttpStatus httpStatus;
}
