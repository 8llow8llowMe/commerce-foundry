package com.commercefoundry.domainlayer.order.adapter.in.internal.controller;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.RepeatedCancellationMemberInternalResponse;
import com.commercefoundry.domainlayer.order.application.port.in.RepeatedCancellationMemberInternalUseCase;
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
 * 반복 취소 회원 원천 조회 (#224). 결제 후 취소 접수 시각 범위에서 서로 다른 주문을 {@code minOrders} 이상 취소 접수한 회원을 회원 아이디 keyset 으로 읽는다.
 * 반복 기준과 알림 여부는 호출자가 정한다. 형식 오류 400 {@code ORDER_198}, 누락 400 {@code ORDER_199}, 범위 오류 400 {@code ORDER_082}, 조회 불가 503 {@code ORDER_083}.
 */
@Hidden
@RestController
@RequiredArgsConstructor
@RequestMapping("/internal/v1/claims/repeated-cancellation-members")
public class RepeatedCancellationMemberInternalController {

    private final RepeatedCancellationMemberInternalUseCase useCase;

    @PreAuthorize("hasAuthority('SERVICE_operations-service')")
    @GetMapping
    public ResponseEntity<Response<RepeatedCancellationMemberInternalResponse>> read(
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant fromInclusive,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant cutoffExclusive,
        @RequestParam int minOrders, @RequestParam(defaultValue = "0") long afterMemberId, @RequestParam int limit
    ) {
        var body = useCase.read(fromInclusive, cutoffExclusive, minOrders, afterMemberId, limit);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(body));
    }
}
