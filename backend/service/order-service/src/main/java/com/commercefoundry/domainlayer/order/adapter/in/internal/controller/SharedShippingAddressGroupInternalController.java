package com.commercefoundry.domainlayer.order.adapter.in.internal.controller;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.SharedShippingAddressGroupInternalResponse;
import com.commercefoundry.domainlayer.order.application.port.in.SharedShippingAddressGroupInternalUseCase;
import io.swagger.v3.oas.annotations.Hidden;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 같은 배송지를 쓰는 여러 회원의 원천 조회 (#224). 주문 생성 시각 범위의 결제된 주문을 배송지로 묶어 서로 다른 회원이 {@code minMembers} 명 이상인 묶음을
 * 대표 주문 아이디 keyset 으로 읽는다. 주소 비교는 DB 질의 안에서 끝나고 배송지 · 받는 분 · 회원 아이디와 그 파생값은 싣지 않는다. 기준과 알림 여부는 호출자가 정한다.
 * 형식 오류 400 {@code ORDER_198}, 누락 400 {@code ORDER_199}, 범위 오류 400 {@code ORDER_086}, 조회 불가 503 {@code ORDER_087}.
 */
@Hidden
@RestController
@RequiredArgsConstructor
@RequestMapping("/internal/v1/orders/shared-shipping-address-groups")
public class SharedShippingAddressGroupInternalController {

    private final SharedShippingAddressGroupInternalUseCase useCase;

    @PreAuthorize("hasAuthority('SERVICE_operations-service')")
    @GetMapping
    public ResponseEntity<Response<SharedShippingAddressGroupInternalResponse>> read(
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant fromInclusive,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant cutoffExclusive,
        @RequestParam int minMembers, @RequestParam(defaultValue = "0") long afterOrderId, @RequestParam int limit
    ) {
        var body = useCase.read(fromInclusive, cutoffExclusive, minMembers, afterOrderId, limit);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(body));
    }
}
