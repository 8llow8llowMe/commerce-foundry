package com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.controller;

import static com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.controller.VisitAnalyticsAdminController.ANALYTICS_READ;
import static com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.controller.VisitAnalyticsAdminController.date;

import com.commercefoundry.common.config.SwaggerSecurityConfigurer;
import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.dto.response.VisitAnalyticsResponses.Countries;
import com.commercefoundry.domainlayer.visitanalytics.application.port.in.VisitAnalyticsAdminUseCase;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "[어드민] 방문 분석", description = "상품 조회수 순위 · 방문 요약 · 유입 경로 집계")
@SecurityRequirement(name = SwaggerSecurityConfigurer.BEARER_AUTH)
@ConditionalOnBooleanProperty("visit-analytics.country-read.enabled")
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/admin/analytics")
public class VisitAnalyticsCountryAdminController {

    private final VisitAnalyticsAdminUseCase useCase;

    @Operation(summary = "국가별 유입 집계",
        description = "한국 날짜 기준 양 끝을 포함해 최대 31일을 조회합니다. 국가별 합계에는 저장된 미확인 유입도 포함합니다.")
    @PreAuthorize(ANALYTICS_READ)
    @GetMapping("/countries")
    public ResponseEntity<Response<Countries>> countries(
        @Parameter(description = "시작일(포함, yyyy-MM-dd)", example = "2026-11-01", required = true) @RequestParam(required = false) String from,
        @Parameter(description = "종료일(포함, yyyy-MM-dd)", example = "2026-11-27", required = true) @RequestParam(required = false) String to
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(Response.success(useCase.countries(date(from), date(to))));
    }
}
