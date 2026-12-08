package com.commercefoundry.domainlayer.contributionmargin.application.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

@Getter
@RequiredArgsConstructor
public enum ContributionMarginReportErrorCode {

    INVALID_PERIOD("CONTRIBUTION_MARGIN_001", "승인 기간은 종료된 31일 이하의 구간이어야 합니다.", HttpStatus.BAD_REQUEST),
    REQUEST_KEY_CONFLICT("CONTRIBUTION_MARGIN_002", "같은 요청 키로 기간 또는 통화가 다른 리포트를 이미 요청했습니다.", HttpStatus.CONFLICT),
    REGISTER_CONFLICT("CONTRIBUTION_MARGIN_003", "같은 요청이 동시에 들어왔습니다. 잠시 후 다시 시도해 주세요.", HttpStatus.CONFLICT),
    REPORT_NOT_FOUND("CONTRIBUTION_MARGIN_004", "조회할 수 있는 공헌이익 리포트가 없습니다.", HttpStatus.NOT_FOUND),
    INVALID_REQUEST("CONTRIBUTION_MARGIN_100", "요청 값이 올바르지 않습니다.", HttpStatus.BAD_REQUEST),
    PARAMETER_TYPE_INVALID("CONTRIBUTION_MARGIN_198", "요청 파라미터 형식이 올바르지 않습니다.", HttpStatus.BAD_REQUEST),
    PARAMETER_REQUIRED("CONTRIBUTION_MARGIN_199", "필수 요청 값이 없습니다.", HttpStatus.BAD_REQUEST),
    EXECUTION_UNAVAILABLE("CONTRIBUTION_MARGIN_501", "공헌이익 리포트 생성이 아직 준비되지 않았습니다.", HttpStatus.SERVICE_UNAVAILABLE),
    REGISTER_UNAVAILABLE("CONTRIBUTION_MARGIN_502", "리포트 요청을 지금 처리할 수 없습니다. 잠시 후 다시 시도해 주세요.", HttpStatus.SERVICE_UNAVAILABLE),
    READ_UNAVAILABLE("CONTRIBUTION_MARGIN_503", "공헌이익 리포트를 지금 조회할 수 없습니다. 잠시 후 다시 시도해 주세요.", HttpStatus.SERVICE_UNAVAILABLE);

    private final String code;
    private final String message;
    private final HttpStatus httpStatus;
}
