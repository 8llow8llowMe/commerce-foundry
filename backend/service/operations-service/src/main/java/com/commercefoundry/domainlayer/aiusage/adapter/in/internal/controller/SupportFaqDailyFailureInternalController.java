package com.commercefoundry.domainlayer.aiusage.adapter.in.internal.controller;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.aiusage.adapter.in.internal.dto.response.SupportFaqDailyFailureResponse;
import com.commercefoundry.domainlayer.aiusage.application.port.in.SupportFaqDailyFailureUseCase;
import io.swagger.v3.oas.annotations.Hidden;
import java.time.Instant;
import java.time.LocalDate;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 상담 어드민 일별 지표의 AI 응답 실패율 원천 (#472). 끝난 호출일만 읽으며 날짜별 건수는 0을 포함해 모두 돌려준다. */
@Hidden
@RestController
@RequiredArgsConstructor
@RequestMapping("/internal/v1/ai-usage/support-faq/daily-failures")
public class SupportFaqDailyFailureInternalController {

    private final SupportFaqDailyFailureUseCase useCase;

    @PreAuthorize("hasAuthority('SERVICE_support-service')")
    @GetMapping
    public ResponseEntity<Response<SupportFaqDailyFailureResponse>> read(
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant asOf
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(useCase.read(from, to, asOf)));
    }
}
