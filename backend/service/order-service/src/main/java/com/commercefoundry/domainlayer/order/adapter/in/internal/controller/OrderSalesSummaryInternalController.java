package com.commercefoundry.domainlayer.order.adapter.in.internal.controller;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.OrderSalesSummaryInternalResponse;
import com.commercefoundry.domainlayer.order.application.command.OrderSalesSummaryCommand;
import com.commercefoundry.domainlayer.order.application.port.in.OrderSalesSummaryInternalUseCase;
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
 * 리포트용 주문 매출 집계 (#220, {@code order-flow-guide.md} §2-6). 호출자는 operations-service 하나다 — 하루 단위로 불러 일별 매출 요약에 쌓는다.
 * {@code [from, to)} 는 결제 승인 시각 UTC 반열린 구간이고 최대 31일이다. 집계 수치만 돌려주며 캐시하지 않는다.
 *
 * <p>서비스 토큰이 없거나 틀린 요청은 internal 보안 체인이 이 컨트롤러에 닿기 전에 401({@code SECURITY_007})로 막는다.
 * 시각 누락은 400 {@code ORDER_199}, 형식 오류는 400 {@code ORDER_198} 이다({@code OrderExceptionHandler}).
 */
@Hidden
@RestController
@RequiredArgsConstructor
@RequestMapping("/internal/v1/orders/sales-summary")
public class OrderSalesSummaryInternalController {

    private final OrderSalesSummaryInternalUseCase useCase;

    @PreAuthorize("hasAuthority('SERVICE_operations-service')")
    @GetMapping
    public ResponseEntity<Response<OrderSalesSummaryInternalResponse>> summarize(
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(useCase.summarize(new OrderSalesSummaryCommand(from, to))));
    }
}
