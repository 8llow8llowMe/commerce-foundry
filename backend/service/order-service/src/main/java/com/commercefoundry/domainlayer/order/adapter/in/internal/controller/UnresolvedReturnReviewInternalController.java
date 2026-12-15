package com.commercefoundry.domainlayer.order.adapter.in.internal.controller;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.UnresolvedReturnReviewInternalResponse;
import com.commercefoundry.domainlayer.order.application.port.in.UnresolvedReturnReviewInternalUseCase;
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

/** 미처리 반품 검토 후보의 주문 원천 조회 (#224). 지연 기준과 알림 여부는 호출자가 정한다. */
@Hidden
@RestController
@RequiredArgsConstructor
@RequestMapping("/internal/v1/claims/unresolved-return-review-candidates")
public class UnresolvedReturnReviewInternalController {

    private final UnresolvedReturnReviewInternalUseCase useCase;

    @PreAuthorize("hasAuthority('SERVICE_operations-service')")
    @GetMapping
    public ResponseEntity<Response<UnresolvedReturnReviewInternalResponse>> read(
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant fromInclusive,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant cutoffExclusive,
        @RequestParam int limit
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(useCase.read(fromInclusive, cutoffExclusive, limit)));
    }
}
