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
 * <p>URL 단계는 운영자 역할 전체({@code OPERATOR})만 보고, 어떤 종류를 볼지는 유스케이스가 토큰 역할의 종류별 조회 권한으로 거른다 — 종류마다 필요한 권한이 달라
 * 한 기능 권한 상수로 묶을 수 없다(작업 목록과 같은 모양). 볼 수 있는 종류가 없으면 403 이 아니라 빈 페이지다.
 * 파라미터 검증은 Spring MVC 의 메서드 검증이 한다 — 클래스에 {@code @Validated} 를 달지 않는다 ({@code coding-conventions.md} §8-2).
 */
@Tag(name = "[어드민] 운영 비서")
@SecurityRequirement(name = SwaggerSecurityConfigurer.BEARER_AUTH)
@RestController
@RequiredArgsConstructor
@RequestMapping(AssistantFindingAdminController.PATH)
public class AssistantFindingAdminController {

    static final String PATH = "/api/v1/admin/assistant/findings";

    private final AssistantFindingAdminUseCase useCase;

    @Operation(
        summary = "탐지 결과 목록 조회",
        description = "운영 비서가 찾은 업무 할 일(출고 지연 주문 · 미처리 반품)을 최신 탐지순(아이디 내림차순)으로 페이지 단위로 읽는다. "
            + "로그인한 운영자가 그 종류의 조회 권한(출고 지연 FULFILLMENT_READ · 미처리 반품 ORDER_READ)을 갖고 그 탐지가 켜져 있을 때만 보인다. "
            + "모르는 종류 · 권한 밖 · 꺼진 종류를 거르면 빈 목록이다. 주문번호 · 고객 정보 · 금액은 담지 않고 원천 상세 경로(linkPath)를 준다."
    )
    @PreAuthorize(AdminAuthority.OPERATOR)
    @GetMapping
    public ResponseEntity<Response<PageResponse<AssistantFindingAdminItem>>> getFindings(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "처리 상태 OPEN · RESOLVED · EXPIRED. 기본 OPEN") @RequestParam(defaultValue = "OPEN") AssistantFindingStatusFilter status,
        @Parameter(description = "탐지 종류 코드 (영문 대문자로 시작, 영문 대문자 · 숫자 · 밑줄 1 ~ 48자). 없으면 보이는 종류 전체", example = "OVERDUE_FULFILLMENT")
        @RequestParam(required = false) @Pattern(regexp = "[A-Z][A-Z0-9_]{0,47}", message = AssistantFindingValidationMessage.TYPE_PATTERN) String type,
        @Parameter(description = "페이지 (0부터)") @RequestParam(defaultValue = "0") @PositiveOrZero(message = AssistantFindingValidationMessage.PAGE_MIN) int page,
        @Parameter(description = "페이지 크기 (1~100)") @RequestParam(defaultValue = "20")
        @Min(value = 1, message = AssistantFindingValidationMessage.SIZE_RANGE) @Max(value = 100, message = AssistantFindingValidationMessage.SIZE_RANGE) int size
    ) {
        var findings = useCase.getFindings(new AssistantFindingSearchCommand(status, type, page, size), AdminPermission.grantedTo(member.role()));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(findings));
    }
}
