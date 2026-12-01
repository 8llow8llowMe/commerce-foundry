package com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.controller;

import com.commercefoundry.common.config.SwaggerSecurityConfigurer;
import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.dto.response.VisitAnalyticsResponses.Day;
import com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.dto.response.VisitAnalyticsResponses.Product;
import com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.dto.response.VisitAnalyticsResponses.Referrer;
import com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.dto.response.VisitAnalyticsResponses.Summary;
import com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.dto.response.VisitAnalyticsResponses.Utm;
import com.commercefoundry.domainlayer.visitanalytics.adapter.in.support.VisitAnalyticsHttpErrors;
import com.commercefoundry.domainlayer.visitanalytics.application.port.in.VisitAnalyticsAdminUseCase;
import com.commercefoundry.security.principal.AdminAuthority;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "[어드민] 방문 분석", description = "상품 조회수 순위 · 방문 요약 · 유입 경로 집계")
@SecurityRequirement(name = SwaggerSecurityConfigurer.BEARER_AUTH)
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/admin/analytics")
public class VisitAnalyticsAdminController {

    private static final String ANALYTICS_READ = AdminAuthority.REPORT_READ + " and hasAnyRole('ADMIN','OWNER')";

    private final VisitAnalyticsAdminUseCase useCase;

    @Operation(summary = "기간 방문 요약",
        description = "페이지 조회 수 · 유입 수 · 평균 체류 시간과 화면 종류별 요약입니다. 유입 수는 고유 방문자 수가 아닙니다. "
            + "한국 날짜 기준 from과 to를 포함하며 최대 31일을 조회합니다.")
    @PreAuthorize(ANALYTICS_READ)
    @GetMapping("/summary")
    public ResponseEntity<Response<Summary>> summary(
        @Parameter(description = "시작일(포함, yyyy-MM-dd)", example = "2026-11-01") @RequestParam(required = false) String from,
        @Parameter(description = "종료일(포함, yyyy-MM-dd)", example = "2026-11-27") @RequestParam(required = false) String to
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(useCase.summary(date(from), date(to))));
    }

    @Operation(summary = "유입 경로 상위 20개", description = "어느 사이트에서 들어왔는지 유입 수 많은 순입니다. 직접 들어온 유입은 사이트 주소가 비어 있습니다. "
        + "한국 날짜 기준 from과 to를 포함하며 최대 31일을 조회합니다.")
    @PreAuthorize(ANALYTICS_READ)
    @GetMapping("/referrers")
    public ResponseEntity<Response<List<Referrer>>> referrers(
        @Parameter(description = "시작일(포함, yyyy-MM-dd)", example = "2026-11-01") @RequestParam(required = false) String from,
        @Parameter(description = "종료일(포함, yyyy-MM-dd)", example = "2026-11-27") @RequestParam(required = false) String to
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(useCase.topReferrers(date(from), date(to))));
    }

    @Operation(summary = "광고 · 캠페인(UTM) 유입 상위 20개", description = "캠페인 링크로 들어온 유입 수 많은 순입니다. "
        + "한국 날짜 기준 from과 to를 포함하며 최대 31일을 조회합니다.")
    @PreAuthorize(ANALYTICS_READ)
    @GetMapping("/utm")
    public ResponseEntity<Response<List<Utm>>> utm(
        @Parameter(description = "시작일(포함, yyyy-MM-dd)", example = "2026-11-01") @RequestParam(required = false) String from,
        @Parameter(description = "종료일(포함, yyyy-MM-dd)", example = "2026-11-27") @RequestParam(required = false) String to
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(useCase.topUtm(date(from), date(to))));
    }

    @Operation(summary = "기간별 상품 조회수 상위 20개", description = "한국 날짜 기준 from과 to를 포함하며 최대 31일을 조회합니다.")
    @PreAuthorize(ANALYTICS_READ)
    @GetMapping("/products/top")
    public ResponseEntity<Response<List<Product>>> top(
        @RequestParam(required = false) String from, @RequestParam(required = false) String to
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(Response.success(useCase.topProducts(date(from), date(to))));
    }

    @Operation(summary = "상품의 일간 조회수", description = "한국 날짜 기준 from과 to를 포함합니다. 조회수가 0인 날짜는 생략합니다.")
    @PreAuthorize(ANALYTICS_READ)
    @GetMapping("/products/{productId}/daily")
    public ResponseEntity<Response<List<Day>>> daily(
        @PathVariable String productId, @RequestParam(required = false) String from, @RequestParam(required = false) String to
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(Response.success(useCase.dailyProduct(productId(productId), date(from), date(to))));
    }

    private static LocalDate date(String value) {
        if (value != null && value.length() == 10) {
            try {
                return LocalDate.parse(value);
            } catch (DateTimeParseException ignored) {
                // 날짜 원문을 응답과 로그에 기록하지 않는다.
            }
        }
        throw VisitAnalyticsHttpErrors.invalidPeriod();
    }

    private static long productId(String value) {
        if (value.matches("[1-9][0-9]{0,18}")) {
            try {
                return Long.parseLong(value);
            } catch (NumberFormatException ignored) {
                // long 범위를 넘은 상품 식별자다.
            }
        }
        throw VisitAnalyticsHttpErrors.invalidProduct();
    }
}
