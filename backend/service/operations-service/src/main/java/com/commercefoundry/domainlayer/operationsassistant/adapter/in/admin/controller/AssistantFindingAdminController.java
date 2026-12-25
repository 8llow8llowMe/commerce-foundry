package com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.controller;

import com.commercefoundry.common.config.SwaggerSecurityConfigurer;
import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.item.AssistantFindingAdminItem;
import com.commercefoundry.domainlayer.operationsassistant.application.command.AssistantFindingSearchCommand;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.AssistantFindingValidationMessage;
import com.commercefoundry.domainlayer.operationsassistant.application.model.AssistantFindingStatusFilter;
import com.commercefoundry.domainlayer.operationsassistant.application.port.in.AssistantFindingAdminUseCase;
import com.commercefoundry.persistence.dto.PageResponse;
import com.commercefoundry.security.principal.AdminAuthority;
import com.commercefoundry.security.principal.AdminPermission;
import com.commercefoundry.security.principal.MemberPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 어드민 운영 비서 탐지 결과(업무 할 일) 목록 (#224 P3-1, {@code operations-assistant.md} "탐지 결과 조회").
 *
 * <p>URL 단계는 운영자 역할이면서 어떤 종류든 하나의 조회 권한(출고 지연 {@code FULFILLMENT_READ} · 미처리 반품 · 반복 취소 회원 · 고액 주문 · 같은 배송지 여러 계정 {@code ORDER_READ} ·
 * 결제 결과 미확정 · 결제 실패 급증 {@code SETTLEMENT_READ})을 가진 토큰만 받는다 —
 * {@link #READ_AUTHORITY} 는 모든 종류의 조회 권한을 {@code or} 로 담는다(괄호 안 {@code or} 라 운영자 역할이 여전히 필요조건이다). 어떤 종류를 볼지는
 * 유스케이스가 토큰 역할의 종류별 조회 권한으로 다시 거른다(작업 목록과 같은 모양). 거른 뒤 볼 종류가 없으면 403 이 아니라 빈 페이지다.
 * 파라미터 검증은 Spring MVC 의 메서드 검증이 한다 — 클래스에 {@code @Validated} 를 달지 않는다 ({@code coding-conventions.md} §8-2).
 */
@Tag(name = "[어드민] 운영 비서")
@SecurityRequirement(name = SwaggerSecurityConfigurer.BEARER_AUTH)
@RestController
@RequiredArgsConstructor
@RequestMapping(AssistantFindingAdminController.PATH)
public class AssistantFindingAdminController {

    static final String PATH = "/api/v1/admin/assistant/findings";
    /** 운영자 역할 ∧ (종류별 조회 권한 중 하나). 종류를 더해 새 권한을 쓰면 여기 {@code or} 에 더한다 — 컨트롤러 시험이 종류별 조회 권한 전체와 대조한다. */
    static final String READ_AUTHORITY = AdminAuthority.OPERATOR + " and (" + AdminAuthority.FULFILLMENT_READ + " or " + AdminAuthority.ORDER_READ
        + " or " + AdminAuthority.SETTLEMENT_READ + ")";

    private final AssistantFindingAdminUseCase useCase;

    @Operation(
        summary = "탐지 결과 목록 조회",
        description = "운영 비서가 찾은 업무 할 일(출고 지연 주문 · 미처리 반품 · 결제 결과 미확정 · 반복 취소 회원 · 고액 주문 · 같은 배송지 여러 계정 · 결제 실패 급증)을 탐지 결과 행 생성순(최근 생성 먼저, 아이디 내림차순)으로 "
            + "페이지 단위로 읽는다. "
            + "닫혔다가 다시 열린 결과는 원래 자리에 남으므로 화면은 firstDetectedAt(이번 회차 첫 탐지 시각)을 함께 보여 준다. RESOLVED · EXPIRED 도 닫힌 시각순이 아니다. "
            + "로그인한 운영자가 그 종류의 조회 권한(출고 지연 FULFILLMENT_READ · 미처리 반품 · 반복 취소 회원 · 고액 주문 · 같은 배송지 여러 계정 ORDER_READ · "
            + "결제 결과 미확정 · 결제 실패 급증 SETTLEMENT_READ)을 가질 때 보이고, "
            + "OPEN 은 그 탐지가 켜져 있을 때만 보인다. "
            + "모르는 종류 · 권한 밖 · 꺼진 종류(OPEN)를 거르면 빈 목록이다. 주문번호 · 고객 정보 · 금액은 담지 않고 원천 상세 경로(linkPath)를 준다."
    )
    @PreAuthorize(READ_AUTHORITY)
    @GetMapping
    public ResponseEntity<Response<PageResponse<AssistantFindingAdminItem>>> getFindings(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "처리 상태 OPEN · RESOLVED · EXPIRED. 기본 OPEN") @RequestParam(defaultValue = "OPEN") AssistantFindingStatusFilter status,
        @Parameter(description = "탐지 종류 코드 (영문 대문자로 시작, 영문 대문자 · 숫자 · 밑줄 1 ~ 48자). 생략 · 빈 값(type=)이면 보이는 종류 전체",
            example = "OVERDUE_FULFILLMENT")
        @RequestParam(required = false) @Pattern(regexp = "\\s*|[A-Z][A-Z0-9_]{0,47}", message = AssistantFindingValidationMessage.TYPE_PATTERN) String type,
        @Parameter(description = "페이지 (0부터, page × size ≤ 2147483647)") @RequestParam(defaultValue = "0")
        @PositiveOrZero(message = AssistantFindingValidationMessage.PAGE_RANGE) int page,
        @Parameter(description = "페이지 크기 (1~100)") @RequestParam(defaultValue = "20")
        @Min(value = 1, message = AssistantFindingValidationMessage.SIZE_RANGE) @Max(value = 100, message = AssistantFindingValidationMessage.SIZE_RANGE) int size
    ) {
        var findings = useCase.getFindings(new AssistantFindingSearchCommand(status, type, page, size), AdminPermission.grantedTo(member.role()));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(findings));
    }
}
