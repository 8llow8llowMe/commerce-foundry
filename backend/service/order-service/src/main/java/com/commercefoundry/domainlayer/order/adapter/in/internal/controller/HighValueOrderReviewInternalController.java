package com.commercefoundry.domainlayer.order.adapter.in.internal.controller;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.HighValueOrderReviewInternalResponse;
import com.commercefoundry.domainlayer.order.application.port.in.HighValueOrderReviewInternalUseCase;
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
 * 고액 주문 검토 후보의 원천 조회 (#224). 주문 생성 시각 범위에서 결제 금액이 통화별 하한 이상인 출고 전 주문을 주문 아이디 keyset 으로 읽는다.
 * 하한과 알림 여부는 호출자가 정한다. 형식 오류 400 {@code ORDER_198}, 누락 400 {@code ORDER_199}, 범위 오류 400 {@code ORDER_084}, 조회 불가 503 {@code ORDER_085}.
 */
@Hidden
@RestController
@RequiredArgsConstructor
@RequestMapping("/internal/v1/orders/high-value-review-candidates")
public class HighValueOrderReviewInternalController {

    private final HighValueOrderReviewInternalUseCase useCase;

    @PreAuthorize("hasAuthority('SERVICE_operations-service')")
    @GetMapping
    public ResponseEntity<Response<HighValueOrderReviewInternalResponse>> read(
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant fromInclusive,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant cutoffExclusive,
        @RequestParam long minKrwAmount, @RequestParam long minUsdAmount,
        @RequestParam(defaultValue = "0") long afterOrderId, @RequestParam int limit
    ) {
        var body = useCase.read(fromInclusive, cutoffExclusive, minKrwAmount, minUsdAmount, afterOrderId, limit);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(body));
    }
}
