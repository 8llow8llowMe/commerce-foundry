package com.commercefoundry.domainlayer.shipment.adapter.in.internal.controller;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.shipment.adapter.in.internal.dto.response.ShipmentObservationInternalResponse;
import com.commercefoundry.domainlayer.shipment.application.exception.ShipmentValidationMessage;
import com.commercefoundry.domainlayer.shipment.application.port.in.ShipmentObservationInternalUseCase;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 주문별 저장 송장 관측 (#224). 요청 순서로 송장 근거를 반환하고 조회한 시점에 저장 송장이 없는 ID는 생략한다.
 * shippedAt은 송장에 저장된 최초 출고 등록 시각이다. orderSynced=false는 배송 서비스가 출고의 주문 반영을 확인하지 못했음을 뜻한다.
 * 실제 인계 여부는 별도 근거로 확인한다. 일시적인 조회 실패는 503(DELIVERY_040)이며, 누락된 ID의 관측 결과로 해석하지 않는다.
 */
@Hidden
@RestController
@RequiredArgsConstructor
@RequestMapping("/internal/v1/shipment-observations")
public class ShipmentObservationInternalController {

    private final ShipmentObservationInternalUseCase useCase;

    @PreAuthorize("hasAuthority('SERVICE_operations-service')")
    @GetMapping
    public ResponseEntity<Response<ShipmentObservationInternalResponse>> observe(
        @RequestParam
        @NotEmpty(message = ShipmentValidationMessage.OBSERVATION_IDS_REQUIRED)
        @Size(max = ShipmentObservationInternalUseCase.MAX_IDS, message = ShipmentValidationMessage.OBSERVATION_IDS_SIZE_MAX)
        List<@NotNull(message = ShipmentValidationMessage.ORDER_ID_FORMAT) @Positive(message = ShipmentValidationMessage.ORDER_ID_FORMAT) Long> ids
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(useCase.observe(ids)));
    }
}
