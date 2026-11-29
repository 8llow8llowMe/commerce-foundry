package com.commercefoundry.domainlayer.settlement.adapter.in.admin.controller;

import com.commercefoundry.common.config.SwaggerSecurityConfigurer;
import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.settlement.adapter.in.admin.dto.item.SettlementDayAdminItem;
import com.commercefoundry.domainlayer.settlement.adapter.in.admin.dto.item.SettlementMismatchAdminItem;
import com.commercefoundry.domainlayer.settlement.application.command.SettlementDaySearchCommand;
import com.commercefoundry.domainlayer.settlement.application.command.SettlementMismatchSearchCommand;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementValidationMessage;
import com.commercefoundry.domainlayer.settlement.application.model.SettlementMismatchStatusFilter;
import com.commercefoundry.domainlayer.settlement.application.model.SettlementMismatchTypeFilter;
import com.commercefoundry.domainlayer.settlement.application.port.in.SettlementDayAdminUseCase;
import com.commercefoundry.domainlayer.settlement.application.port.in.SettlementMismatchAdminUseCase;
import com.commercefoundry.persistence.dto.PageResponse;
import com.commercefoundry.security.principal.AdminAuthority;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.PositiveOrZero;
import java.time.LocalDate;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "[어드민] 정산 관리", description = "결제대행사(PG) 정산 요약 · 결제 기록과 어긋난 건을 보는 읽기 전용 조회")
@SecurityRequirement(name = SwaggerSecurityConfigurer.BEARER_AUTH)
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/admin/settlements")
public class SettlementAdminController {
    private final SettlementDayAdminUseCase dayUseCase;
    private final SettlementMismatchAdminUseCase mismatchUseCase;

    @Operation(summary = "정산 매출일 요약 조회", description = "기간 안의 PG 매출일별 원화 정산 요약을 매출일 내림차순으로 조회한다. 기간은 시작 · 끝을 포함해 92일 이하이고 "
        + "어제(한국 시간)까지만 받는다. 아직 수집하지 않은 날은 행이 없으며 채우지 않는다 — 화면이 \"아직 수집 안 됨\"으로 표시한다.")
    @PreAuthorize(AdminAuthority.SETTLEMENT_READ)
    @GetMapping
    public ResponseEntity<Response<List<SettlementDayAdminItem>>> searchDays(
        @Parameter(description = "조회 시작 매출일 (한국 시간, yyyy-MM-dd, 포함)", example = "2026-11-01")
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
        @Parameter(description = "조회 종료 매출일 (한국 시간, yyyy-MM-dd, 포함). 어제까지", example = "2026-11-20")
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(dayUseCase.search(new SettlementDaySearchCommand(from, to))));
    }

    @Operation(summary = "정산 불일치 목록 조회", description = "결제 기록과 PG 정산 내역이 어긋난 건을 최근 발견한 순서로 조회한다. 결제키는 앞 8자만 보인다. "
        + "주문번호 · 고객 정보는 내려주지 않는다. 기간(from · to)은 처음 발견한 매출일 기준이며 둘 다 입력하거나 둘 다 생략한다.")
    @PreAuthorize(AdminAuthority.SETTLEMENT_READ)
    @GetMapping("/mismatches")
    public ResponseEntity<Response<PageResponse<SettlementMismatchAdminItem>>> searchMismatches(
        @Parameter(description = "처리 상태. OPEN(미해결) · RESOLVED(해결). 미지정이면 전체") @RequestParam(required = false) SettlementMismatchStatusFilter status,
        @Parameter(description = "불일치 종류. AMOUNT · STATUS · MISSING_IN_PG · MISSING_IN_LEDGER · CANCEL_TOTAL. 미지정이면 전체")
        @RequestParam(required = false) SettlementMismatchTypeFilter type,
        @Parameter(description = "처음 발견한 매출일의 시작 (한국 시간, yyyy-MM-dd, 포함). to 와 함께 입력", example = "2026-11-01")
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
        @Parameter(description = "처음 발견한 매출일의 끝 (한국 시간, yyyy-MM-dd, 포함). from 과 함께 입력, 기간은 92일 이하·어제까지", example = "2026-11-20")
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
        @Parameter(description = "페이지 (0부터)") @RequestParam(defaultValue = "0") @PositiveOrZero(message = SettlementValidationMessage.PAGE_MIN) int page,
        @Parameter(description = "페이지 크기 (1~100)") @RequestParam(defaultValue = "20")
        @Min(value = 1, message = SettlementValidationMessage.SIZE_RANGE) @Max(value = 100, message = SettlementValidationMessage.SIZE_RANGE) int size
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(Response.success(mismatchUseCase.search(new SettlementMismatchSearchCommand(status, type, from, to, page, size))));
    }
}
