package com.commercefoundry.domainlayer.conversation.adapter.in.admin.controller;

import com.commercefoundry.common.config.SwaggerSecurityConfigurer;
import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.ConversationMetricsAdminResponse;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationMetricsAdminUseCase;
import com.commercefoundry.security.principal.AdminAuthority;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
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

@Tag(name = "[어드민] 상담 지표")
@SecurityRequirement(name = SwaggerSecurityConfigurer.BEARER_AUTH)
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/admin/support/metrics")
public class ConversationMetricsAdminController {
    private final ConversationMetricsAdminUseCase useCase;

    @Operation(summary = "상담 일별 지표 조회",
        description = "서울 달력으로 최대 31일의 저장된 지표를 보여준다. 집계가 없는 날은 관측 기준 시각과 지표가 null이다. "
            + "AI 응답 실패율(aiResponse)은 저장된 집계와 무관하게 조회 시점에 끝난 날만 원장에서 읽는다. "
            + "재문의율(recontact)도 저장된 집계와 무관하게 조회 시점에 관측 창이 끝난 날만 읽으며, 설정이 꺼져 있으면 DISABLED 다. "
            + "AI 자동 해결률은 근거 시작일 설정이 있고 관측 창이 끝난 날만 값이 있고, 사유는 automaticResolution.status 로 구분한다.")
    @PreAuthorize(AdminAuthority.CS_READ)
    @GetMapping
    public ResponseEntity<Response<ConversationMetricsAdminResponse>> read(
        @Parameter(description = "시작 날짜(포함)", example = "2026-11-01")
        @RequestParam @DateTimeFormat(pattern = "uuuu-MM-dd") LocalDate from,
        @Parameter(description = "끝 날짜(제외)", example = "2026-12-01")
        @RequestParam @DateTimeFormat(pattern = "uuuu-MM-dd") LocalDate to,
        @Parameter(description = "일별 집계", example = "DAY")
        @RequestParam GroupBy groupBy
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(useCase.readDaily(from, to)));
    }

    public enum GroupBy {
        DAY
    }
}
