package com.commercefoundry.domainlayer.member.adapter.in.internal.controller;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.member.adapter.in.internal.dto.response.OperatorNotificationRecipientInternalResponse;
import com.commercefoundry.domainlayer.member.application.exception.MemberValidationMessage;
import com.commercefoundry.domainlayer.member.application.port.in.OperatorNotificationRecipientInternalUseCase;
import io.swagger.v3.oas.annotations.Hidden;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.PositiveOrZero;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 업무 할 일 알림 수신자 조회 (#224). 기능 권한을 가진 활성 운영자(대표 관리자 · 매니저 · 스태프) 아이디만 내린다.
 * 시스템 경보 수신자(대표 관리자만)는 {@code /internal/v1/admin-notification-recipients} 다. 사용자 토큰은 internal 체인이 거부한다.
 */
@Hidden
@RestController
@RequiredArgsConstructor
@RequestMapping("/internal/v1/operator-notification-recipients")
public class OperatorNotificationRecipientInternalController {

    private final OperatorNotificationRecipientInternalUseCase operatorNotificationRecipientInternalUseCase;

    @Operation(summary = "기능 권한별 운영자 알림 수신자 조회",
        description = "authority 기능 권한을 역할표에서 가진 활성 운영자 아이디를 숫자 오름차순 keyset 으로 최대 size 개 내린다.")
    @PreAuthorize("hasAuthority('SERVICE_operations-service')")
    @GetMapping
    public ResponseEntity<Response<OperatorNotificationRecipientInternalResponse>> list(
        @Parameter(description = "수신 조건 기능 권한 이름(AdminPermission 그대로, 예: FULFILLMENT_READ)")
        @RequestParam String authority,
        @Parameter(description = "직전 페이지의 마지막 회원 아이디. 첫 페이지는 0")
        @RequestParam(defaultValue = "0")
        @PositiveOrZero(message = MemberValidationMessage.NOTIFICATION_RECIPIENT_AFTER_ID_MIN) long afterId,
        @Parameter(description = "페이지 크기(1~100)")
        @RequestParam(defaultValue = "100")
        @Min(value = 1, message = MemberValidationMessage.NOTIFICATION_RECIPIENT_SIZE_RANGE)
        @Max(value = 100, message = MemberValidationMessage.NOTIFICATION_RECIPIENT_SIZE_RANGE) int size
    ) {
        return ResponseEntity.ok(Response.success(operatorNotificationRecipientInternalUseCase.list(authority, afterId, size)));
    }
}
