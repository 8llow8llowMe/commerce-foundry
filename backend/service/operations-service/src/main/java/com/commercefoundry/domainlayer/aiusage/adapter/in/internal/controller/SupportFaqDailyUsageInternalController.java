package com.commercefoundry.domainlayer.aiusage.adapter.in.internal.controller;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.aiusage.adapter.in.internal.dto.request.SupportFaqDailyUsageBatchRequest;
import com.commercefoundry.domainlayer.aiusage.adapter.in.internal.dto.response.SupportFaqDailyUsageBatchResponse;
import com.commercefoundry.domainlayer.aiusage.adapter.in.internal.dto.response.SupportFaqDailyUsageResponse;
import com.commercefoundry.domainlayer.aiusage.application.port.in.SupportFaqDailyUsageUseCase;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.Valid;
import java.time.Instant;
import java.time.LocalDate;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Hidden
@RestController
@RequiredArgsConstructor
@RequestMapping("/internal/v1/ai-usage/support-faq/daily-costs")
public class SupportFaqDailyUsageInternalController {

    private final SupportFaqDailyUsageUseCase useCase;

    @PreAuthorize("hasAuthority('SERVICE_support-service')")
    @GetMapping
    public ResponseEntity<Response<SupportFaqDailyUsageResponse>> read(
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant asOf
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(useCase.read(from, to, asOf)));
    }

    @PreAuthorize("hasAuthority('SERVICE_support-service')")
    @PostMapping("/query")
    public ResponseEntity<Response<SupportFaqDailyUsageBatchResponse>> readByDay(@Valid @RequestBody SupportFaqDailyUsageBatchRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(useCase.readByDay(request.toQuery())));
    }
}
