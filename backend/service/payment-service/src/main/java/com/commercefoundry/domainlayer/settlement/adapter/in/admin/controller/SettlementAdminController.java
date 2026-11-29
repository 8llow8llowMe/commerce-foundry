package com.commercefoundry.domainlayer.settlement.adapter.in.admin.controller;

import com.commercefoundry.common.config.SwaggerSecurityConfigurer;
import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.settlement.adapter.in.admin.dto.item.SettlementDayAdminItem;
import com.commercefoundry.domainlayer.settlement.adapter.in.admin.dto.item.SettlementMismatchAdminItem;
import com.commercefoundry.domainlayer.settlement.adapter.in.admin.dto.request.SettlementMismatchResolveRequest;
import com.commercefoundry.domainlayer.settlement.application.command.SettlementDaySearchCommand;
import com.commercefoundry.domainlayer.settlement.application.command.SettlementMismatchResolveCommand;
import com.commercefoundry.domainlayer.settlement.application.command.SettlementMismatchSearchCommand;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementValidationMessage;
import com.commercefoundry.domainlayer.settlement.application.model.SettlementMismatchStatusFilter;
import com.commercefoundry.domainlayer.settlement.application.model.SettlementMismatchTypeFilter;
import com.commercefoundry.domainlayer.settlement.application.port.in.SettlementDayAdminUseCase;
import com.commercefoundry.domainlayer.settlement.application.port.in.SettlementMismatchAdminUseCase;
import com.commercefoundry.persistence.dto.PageResponse;
import com.commercefoundry.security.audit.AdminAudited;
import com.commercefoundry.security.principal.AdminAuthority;
import com.commercefoundry.security.principal.MemberPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.time.LocalDate;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "[어드민] 정산 관리", description = "결제대행사(PG) 정산 요약 · 결제 기록과 어긋난 건 조회, 어긋난 건을 직접 확인하고 닫기")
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

    @Operation(summary = "정산 불일치 직접 해소", description = "운영자가 PG 정산서 등으로 직접 확인한 불일치를 \"직접 확인 후 해소\"로 닫는다. 사유(reason)는 필수이고 앞뒤 공백을 뺀 뒤 1~500자다. "
        + "닫은 관리자 · 시각 · 사유와 그때 본 금액이 해소 이력으로 남고, 같은 금액이 다음 대사에서 다시 나와도 다시 열지 않는다(금액이 달라지면 다시 열린다). "
        + "닫힌 뒤의 불일치 한 건을 돌려준다. 대표 관리자만(SETTLEMENT_MANAGE). "
        + "없는 불일치 404(SETTLEMENT_005), 이미 해결됨 409(SETTLEMENT_006), 읽은 뒤 대사 · 다른 운영자가 먼저 바꿈 409(SETTLEMENT_007), "
        + "사유 없음 · 공백만 400(SETTLEMENT_115) · 500자 초과 400(SETTLEMENT_116) · 제어 문자 400(SETTLEMENT_117), 양수가 아닌 아이디 400(SETTLEMENT_114).")
    @PreAuthorize(AdminAuthority.SETTLEMENT_MANAGE)
    @AdminAudited(action = "SETTLEMENT_MISMATCH_RESOLVE")
    @PostMapping("/mismatches/{mismatchId}/resolve")
    public ResponseEntity<Response<SettlementMismatchAdminItem>> resolveMismatch(
        @AuthenticationPrincipal MemberPrincipal admin,
        @Parameter(description = "불일치 아이디", example = "4611686018427387904")
        @PathVariable @Positive(message = SettlementValidationMessage.RESOLVE_MISMATCH_ID_POSITIVE) long mismatchId,
        @RequestBody @Valid SettlementMismatchResolveRequest request
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(Response.success(mismatchUseCase.resolve(new SettlementMismatchResolveCommand(mismatchId, admin.memberId(), request.reason()))));
    }
}
