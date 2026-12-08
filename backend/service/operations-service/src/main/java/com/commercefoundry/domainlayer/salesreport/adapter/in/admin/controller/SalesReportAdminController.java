package com.commercefoundry.domainlayer.salesreport.adapter.in.admin.controller;

import com.commercefoundry.common.config.SwaggerSecurityConfigurer;
import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.salesreport.adapter.in.admin.dto.item.SalesReportAdminItem;
import com.commercefoundry.domainlayer.salesreport.adapter.in.admin.dto.request.SalesReportObservationDate;
import com.commercefoundry.domainlayer.salesreport.adapter.in.admin.dto.response.SalesReportAdminResponse;
import com.commercefoundry.domainlayer.salesreport.adapter.in.admin.dto.response.SalesReportObservationResponse;
import com.commercefoundry.domainlayer.salesreport.application.exception.SalesReportValidationMessage;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportPeriodUnit;
import com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportAdminUseCase;
import com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportObservationAdminUseCase;
import com.commercefoundry.persistence.dto.PageResponse;
import com.commercefoundry.security.audit.AdminAudited;
import com.commercefoundry.security.principal.AdminAuthority;
import com.commercefoundry.security.principal.MemberPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.time.LocalDate;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 어드민 매출 리포트 — 생성 요청 · 목록 · 상세 (#220 PR3b, {@code sales-report.md} §7). 생성은 작업 엔진에 맡기고 {@code 202 + jobId} 로 답한다 —
 * 진행은 어드민 작업 API 로 본다. 요청한 어드민은 access 토큰의 memberId 로만 남긴다.
 *
 * <p>파라미터 검증은 Spring MVC 의 메서드 검증이 한다 — 클래스에 {@code @Validated} 를 달지 않는다 ({@code coding-conventions.md} §8-2).
 */
@Tag(name = "[어드민] 매출 리포트", description = "일간 · 주간 · 월간 매출 리포트 만들기 · 목록 · 상세 · 정기 리포트 관측")
@SecurityRequirement(name = SwaggerSecurityConfigurer.BEARER_AUTH)
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/admin/reports/sales")
public class SalesReportAdminController {

    private final SalesReportAdminUseCase salesReportAdminUseCase;
    private final SalesReportObservationAdminUseCase salesReportObservationAdminUseCase;

    @Operation(
        summary = "매출 리포트 만들기 요청",
        description = "리포트를 만드는 작업을 등록하고 202 와 작업 아이디 · 확정한 기간을 돌려준다. date 가 없으면 매장 시간대 기준 어제 · 지난주(월 ~ 일) · 지난달, "
            + "있으면 그 날짜가 속한 기간이다. 아직 끝나지 않은 기간이면 400(SALES_REPORT_002), 기능이 꺼져 있으면 503(SALES_REPORT_501)이다. "
            + "같은 Idempotency-Key 로 다시 보내면 진행 중인 같은 작업을 돌려주고, 다른 기간이면 409(SALES_REPORT_003)다. 작업이 끝난 뒤 다시 보내면 새 리포트를 만든다."
    )
    @PreAuthorize(AdminAuthority.REPORT_MANAGE)
    @AdminAudited(action = "SALES_REPORT_REGISTER")
    @PostMapping
    public ResponseEntity<Response<SalesReportAdminResponse.Accepted>> register(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "같은 요청을 다시 보낼 때 쓰는 요청 키 (영문 · 숫자로 시작, 영문 · 숫자 · 하이픈 · 밑줄 16 ~ 80자)")
        @RequestHeader("Idempotency-Key")
        @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9_-]{15,79}", message = SalesReportValidationMessage.REQUEST_KEY_PATTERN) String requestKey,
        @Parameter(description = "기간 단위", example = "WEEKLY") @RequestParam SalesReportPeriodUnit period,
        @Parameter(description = "이 날짜가 속한 기간을 만든다 (yyyy-MM-dd, 매장 시간대). 없으면 바로 앞에 끝난 기간", example = "2026-11-18")
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date
    ) {
        SalesReportAdminResponse.Accepted accepted = salesReportAdminUseCase.register(member.memberId(), requestKey, period, date);
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).body(Response.success(accepted));
    }

    @Operation(
        summary = "매출 리포트 목록",
        description = "만든 순서의 최신순으로 페이지 단위로 읽는다. 기간 단위로 거를 수 있고, 없으면 전체다. 리포트 내용은 상세에서 본다. 같은 기간을 다시 만들면 따로 쌓인다."
    )
    @PreAuthorize(AdminAuthority.REPORT_READ)
    @GetMapping
    public ResponseEntity<Response<PageResponse<SalesReportAdminItem>>> getReports(
        @Parameter(description = "기간 단위. 없으면 전체") @RequestParam(required = false) SalesReportPeriodUnit periodType,
        @Parameter(description = "페이지 (0부터)") @RequestParam(defaultValue = "0") @PositiveOrZero(message = SalesReportValidationMessage.PAGE_MIN) int page,
        @Parameter(description = "페이지 크기 (1~100)") @RequestParam(defaultValue = "20")
        @Min(value = 1, message = SalesReportValidationMessage.SIZE_RANGE) @Max(value = 100, message = SalesReportValidationMessage.SIZE_RANGE) int size
    ) {
        return ResponseEntity.ok().body(Response.success(salesReportAdminUseCase.getReports(periodType, page, size)));
    }

    @Operation(
        summary = "완료 기간의 정기 매출 리포트 관측",
        description = "저장한 정기 리포트와 작업 기록에서 해당 기간의 상태를 읽는다. 집계·리포트 기능이 꺼져 있어도 조회할 수 있다. "
            + "SOURCE_UNAVAILABLE은 해당 기간의 저장된 일별 집계 원천 실패를 뜻한다."
    )
    @PreAuthorize(AdminAuthority.REPORT_READ)
    @GetMapping("/scheduled-observation")
    public ResponseEntity<Response<SalesReportObservationResponse>> observeScheduledReport(
        @Parameter(description = "기간 단위", example = "WEEKLY") @RequestParam SalesReportPeriodUnit period,
        @Parameter(description = "이 날짜가 속한 완료 기간 (yyyy-MM-dd, 매장 시간대). 없으면 바로 앞에 끝난 기간", example = "2026-11-18",
            schema = @Schema(type = "string", format = "date"))
        @RequestParam(required = false) SalesReportObservationDate date
    ) {
        var observation = salesReportObservationAdminUseCase.observe(period, date == null ? null : date.value());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(observation));
    }

    @Operation(
        summary = "매출 리포트 상세",
        description = "만들 때 저장한 리포트 내용과 안내 문구를 돌려준다. 검증된 AI 요약이 있으면 aiSummary에 함께 제공한다. 없는 리포트면 404(SALES_REPORT_001)다."
    )
    @PreAuthorize(AdminAuthority.REPORT_READ)
    @GetMapping("/{reportId}")
    public ResponseEntity<Response<SalesReportAdminResponse>> getReport(
        @Parameter(description = "리포트 아이디") @PathVariable @Positive(message = SalesReportValidationMessage.REPORT_ID_POSITIVE) long reportId
    ) {
        return ResponseEntity.ok().body(Response.success(salesReportAdminUseCase.getReport(reportId)));
    }
}
