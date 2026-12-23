package com.commercefoundry.domainlayer.campaign.application.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

@Getter
@RequiredArgsConstructor
public enum CampaignErrorCode {
    CONSENT_SERVICE_UNAVAILABLE("CAMPAIGN_001", "수신 동의를 잠시 확인할 수 없습니다. 잠시 후 다시 시도해 주세요.", HttpStatus.SERVICE_UNAVAILABLE),
    CART_SERVICE_UNAVAILABLE("CAMPAIGN_002", "장바구니 상태를 잠시 확인할 수 없습니다. 잠시 후 다시 시도해 주세요.", HttpStatus.SERVICE_UNAVAILABLE),
    CAMPAIGN_NOT_FOUND("CAMPAIGN_003", "존재하지 않는 캠페인입니다.", HttpStatus.NOT_FOUND),
    CAMPAIGN_VERSION_CONFLICT("CAMPAIGN_004", "다른 운영자가 먼저 캠페인을 바꿨습니다. 다시 불러와 확인해 주세요.", HttpStatus.CONFLICT),
    CAMPAIGN_STATUS_NOT_ALLOWED("CAMPAIGN_005", "현재 상태에서는 할 수 없는 작업입니다. 캠페인 상태를 확인해 주세요.", HttpStatus.CONFLICT),
    CAMPAIGN_SCENARIO_NOT_RESERVABLE("CAMPAIGN_006", "발송 조건이 정해지지 않은 시나리오라 활성화할 수 없습니다.", HttpStatus.CONFLICT),
    CAMPAIGN_SCENARIO_ALREADY_ACTIVE("CAMPAIGN_007", "같은 시나리오에 이미 진행 중인 캠페인이 있습니다. 먼저 일시중지하거나 종료해 주세요.", HttpStatus.CONFLICT),
    INVALID_REQUEST("CAMPAIGN_100", "요청 값이 올바르지 않습니다.", HttpStatus.BAD_REQUEST),
    DELIVERY_PERIOD_INVALID("CAMPAIGN_111", "발송 이력 조회 기간은 1970~9999년 안에서 시작이 끝보다 빠르고 최대 31일이어야 하며, 시각은 마이크로초까지만 지정할 수 있습니다.", HttpStatus.BAD_REQUEST),
    DELIVERY_CURSOR_INVALID("CAMPAIGN_112", "이 조회 조건에서 받은 커서가 아닙니다. 첫 페이지부터 다시 조회해 주세요.", HttpStatus.BAD_REQUEST),
    PARAMETER_TYPE_INVALID("CAMPAIGN_198", "요청 파라미터 형식이 올바르지 않습니다.", HttpStatus.BAD_REQUEST),
    PARAMETER_REQUIRED("CAMPAIGN_199", "필수 요청 파라미터가 없습니다.", HttpStatus.BAD_REQUEST);

    private final String code;
    private final String message;
    private final HttpStatus httpStatus;
}
