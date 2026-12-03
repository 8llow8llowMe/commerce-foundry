package com.commercefoundry.domainlayer.aiusage.adapter.in.internal.controller;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.aiusage.adapter.in.internal.dto.request.AiUsageReserveRequest;
import com.commercefoundry.domainlayer.aiusage.adapter.in.internal.dto.request.AiUsageSettleRequest;
import com.commercefoundry.domainlayer.aiusage.adapter.in.internal.dto.response.AiUsageReservationResponse;
import com.commercefoundry.domainlayer.aiusage.adapter.in.internal.dto.response.AiUsageSettlementResponse;
import com.commercefoundry.domainlayer.aiusage.application.exception.AiUsageValidationMessage;
import com.commercefoundry.domainlayer.aiusage.application.port.in.AiUsageInternalUseCase;
import com.commercefoundry.security.internal.ServicePrincipal;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * AI 사용량 원장 internal (#222 A1, {@code bootstrap-conventions.md} AI 원장 internal API). 원장 · 월 한도의 정본은 operations 하나이고,
 * operations 밖에서 AI 를 부르는 서비스의 원격 계량 인터셉터가 호출 앞(예약) · 뒤(정산)로 부른다. 허용 호출자는 support-service 하나다.
 *
 * <p>예약과 정산의 호출 서비스는 검증된 토큰에서 꺼낸다. application에서 예약 기능 허용 목록과 정산 소유권을 검사한다.
 * 인증을 통과한 뒤에는 요청 검증이 {@code @PreAuthorize} 보다 먼저 돈다. 클래스에 {@code @Validated} 를 달지 않는다.
 */
@Hidden
@RestController
@RequestMapping("/internal/v1/ai-usage/reservations")
@RequiredArgsConstructor
public class AiUsageInternalController {

    private final AiUsageInternalUseCase aiUsageInternalUseCase;

    @PreAuthorize("hasAuthority('SERVICE_support-service')")
    @PostMapping
    public ResponseEntity<Response<AiUsageReservationResponse>> reserve(
        @AuthenticationPrincipal ServicePrincipal caller, @Valid @RequestBody AiUsageReserveRequest request
    ) {
        AiUsageReservationResponse response = aiUsageInternalUseCase.reserve(request.toCommand(caller.serviceId()));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(response));
    }

    @PreAuthorize("hasAuthority('SERVICE_support-service')")
    @PostMapping("/{callId}/settlement")
    public ResponseEntity<Response<AiUsageSettlementResponse>> settle(
        @AuthenticationPrincipal ServicePrincipal caller, @PathVariable @Positive(message = AiUsageValidationMessage.CALL_ID) long callId,
        @Valid @RequestBody AiUsageSettleRequest request
    ) {
        AiUsageSettlementResponse response = aiUsageInternalUseCase.settle(caller.serviceId(), request.toCommand(callId));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(response));
    }
}
