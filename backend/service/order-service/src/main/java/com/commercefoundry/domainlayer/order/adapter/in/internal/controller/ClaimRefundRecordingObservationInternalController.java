package com.commercefoundry.domainlayer.order.adapter.in.internal.controller;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.ClaimRefundRecordingObservationInternalResponse;
import com.commercefoundry.domainlayer.order.application.port.in.ClaimRefundRecordingObservationInternalUseCase;
import io.swagger.v3.oas.annotations.Hidden;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 환불 기록 연속 실패 관측 (#727, {@code order-flow-guide.md} §5 "환불 기록 연속 실패 경보"). 호출자는 operations-service 하나다 — 환불 기록이
 * 같은 클레임에서 잇달아 반영되지 못하는 상황을 경보하려고 주기적으로 읽는다. 건수와 시각만 돌려주며 캐시하지 않는다.
 *
 * <p>서비스 토큰이 없거나 틀린 요청은 internal 보안 체인이 이 컨트롤러에 닿기 전에 401({@code SECURITY_007})로 막는다.
 */
@Hidden
@RestController
@RequiredArgsConstructor
@RequestMapping("/internal/v1/claim-refund-recordings")
public class ClaimRefundRecordingObservationInternalController {

    private final ClaimRefundRecordingObservationInternalUseCase useCase;

    @PreAuthorize("hasAuthority('SERVICE_operations-service')")
    @GetMapping("/observation")
    public ResponseEntity<Response<ClaimRefundRecordingObservationInternalResponse>> observe() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(useCase.observe()));
    }
}
