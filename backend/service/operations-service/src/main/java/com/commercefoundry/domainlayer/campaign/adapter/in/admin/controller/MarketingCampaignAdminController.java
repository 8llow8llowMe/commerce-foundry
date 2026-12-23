package com.commercefoundry.domainlayer.campaign.adapter.in.admin.controller;

import com.commercefoundry.common.config.SwaggerSecurityConfigurer;
import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.campaign.adapter.in.admin.dto.request.MarketingCampaignAdminRequests;
import com.commercefoundry.domainlayer.campaign.adapter.in.admin.dto.response.MarketingCampaignAdminResponses;
import com.commercefoundry.domainlayer.campaign.application.command.MarketingCampaignCommands;
import com.commercefoundry.domainlayer.campaign.application.exception.CampaignValidationMessage;
import com.commercefoundry.domainlayer.campaign.application.model.MarketingCampaignStatusFilter;
import com.commercefoundry.domainlayer.campaign.application.model.MarketingDeliveryStatusFilter;
import com.commercefoundry.domainlayer.campaign.application.port.in.MarketingCampaignAdminUseCase;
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
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 어드민 캠페인 관리 (#230). 수신자 동의 미리보기({@code CampaignAdminController})와 경로 머리만 같다 — 원격 조회와 DB 쓰기를 섞지 않는다.
 *
 * <p>상태 변경은 전이마다 경로를 나눈다 — 핸들러 하나에 권한 식과 감사 행위가 하나씩이라 {@code PUT} 에 섞으면 어떤 전이였는지 남지 않는다.
 * 경로 변수에는 제약을 달지 않는다 — 본문 검증과 한 메서드에 있으면 예외가 합쳐진다({@code coding-conventions.md} §8-2). 0 · 음수는 없는 캠페인(404)이다.
 */
@Tag(name = "[어드민] 캠페인 관리", description = "시나리오별 마케팅 캠페인의 등록 · 수정 · 상태 변경과 발송 이력 조회. 캠페인 상태는 발송을 켜거나 끄지 않는다")
@SecurityRequirement(name = SwaggerSecurityConfigurer.BEARER_AUTH)
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/admin/campaigns")
public class MarketingCampaignAdminController {

    private final MarketingCampaignAdminUseCase useCase;

    @Operation(summary = "캠페인 목록 조회", description = "등록 최신순(아이디 내림차순)으로 페이지 단위로 읽는다. 상태로 거를 수 있고, 없으면 전체다. 메시지 제목 · 본문은 상세에만 있다.")
    @PreAuthorize(AdminAuthority.CS_READ)
    @GetMapping
    public ResponseEntity<Response<PageResponse<MarketingCampaignAdminResponses.Summary>>> search(
        @Parameter(description = "상태. 없으면 전체") @RequestParam(required = false) MarketingCampaignStatusFilter status,
        @Parameter(description = "페이지 (0~1000000)") @RequestParam(defaultValue = "0")
        @Min(value = 0, message = CampaignValidationMessage.PAGE) @Max(value = 1_000_000, message = CampaignValidationMessage.PAGE) int page,
        @Parameter(description = "페이지 크기 (1~100)") @RequestParam(defaultValue = "20")
        @Min(value = 1, message = CampaignValidationMessage.SIZE) @Max(value = 100, message = CampaignValidationMessage.SIZE) int size
    ) {
        return respond(HttpStatus.OK, useCase.search(new MarketingCampaignCommands.Search(status, page, size)));
    }

    @Operation(summary = "캠페인 상세 조회", description = "메시지 내용과 편집 버전, 지금 할 수 있는 작업을 본다. 없는 캠페인이면 404(CAMPAIGN_003)다.")
    @PreAuthorize(AdminAuthority.CS_READ)
    @GetMapping("/{campaignId}")
    public ResponseEntity<Response<MarketingCampaignAdminResponses.Detail>> detail(@Parameter(description = "캠페인 아이디") @PathVariable long campaignId) {
        return respond(HttpStatus.OK, useCase.detail(campaignId));
    }

    @Operation(
        summary = "캠페인별 발송 이력 조회",
        description = "예약할 때 이 캠페인에 귀속된 발송 예약을 생성 시각 최신순으로 읽는다. 귀속되지 않은 예약은 어느 캠페인에도 나오지 않는다. 없는 캠페인이면 404(CAMPAIGN_003)다. "
            + "기간은 예약 생성 시각의 [createdFrom, createdTo) 이고 1970~9999년 안에서 최대 31일이다(400 CAMPAIGN_111). "
            + "다음 페이지는 같은 캠페인 · 기간 · 상태와 응답의 nextCursor 를 cursor 로 보낸다 — 조건이 다르거나 깨진 커서는 400(CAMPAIGN_112)이다. "
            + "상태는 고객에게 도달했는지를 뜻하지 않는다. 받는 사람 · 대상 · 메시지 · 자동 작업 상태는 담지 않는다."
    )
    @PreAuthorize(AdminAuthority.CS_READ)
    @GetMapping("/{campaignId}/deliveries")
    public ResponseEntity<Response<MarketingCampaignAdminResponses.DeliveryPage>> deliveries(
        @Parameter(description = "캠페인 아이디") @PathVariable long campaignId,
        @Parameter(description = "예약 생성 시각의 시작(포함, UTC ISO-8601, 마이크로초 이내)", example = "2026-12-01T00:00:00Z") @RequestParam Instant createdFrom,
        @Parameter(description = "예약 생성 시각의 끝(제외, UTC ISO-8601, 마이크로초 이내)", example = "2027-01-01T00:00:00Z") @RequestParam Instant createdTo,
        @Parameter(description = "예약 상태. 없으면 전체") @RequestParam(required = false) MarketingDeliveryStatusFilter status,
        @Parameter(description = "페이지 크기 (1~100)") @RequestParam(defaultValue = "20")
        @Min(value = 1, message = CampaignValidationMessage.SIZE) @Max(value = 100, message = CampaignValidationMessage.SIZE) int size,
        @Parameter(description = "다음 페이지 커서 — 직전 응답의 nextCursor. 첫 페이지면 보내지 않는다") @RequestParam(required = false) String cursor
    ) {
        return respond(HttpStatus.OK, useCase.deliveries(new MarketingCampaignCommands.SearchDeliveries(campaignId, createdFrom, createdTo, status, size, cursor)));
    }

    @Operation(
        summary = "캠페인 등록",
        description = "언제나 초안으로 만든다. 발송 조건이 정해지지 않은 시나리오(신상품 · 쿠폰)도 초안은 만들 수 있다. "
            + "멱등하지 않다 — 응답을 잃었으면 목록에서 확인하고, 중복된 초안은 종료한다. 메시지에 고객 이름 · 연락처 같은 개인정보를 적지 않는다."
    )
    @AdminAudited(action = "CAMPAIGN_CREATE")
    @PreAuthorize(AdminAuthority.CS_MANAGE)
    @PostMapping
    public ResponseEntity<Response<MarketingCampaignAdminResponses.Detail>> create(
        @AuthenticationPrincipal MemberPrincipal member, @Valid @RequestBody MarketingCampaignAdminRequests.Create request
    ) {
        return respond(HttpStatus.CREATED, useCase.create(member.memberId(), request.toCommand()));
    }

    @Operation(
        summary = "캠페인 내용 수정",
        description = "이름 · 메시지 제목 · 본문을 통째로 바꾼다. 초안과 일시중지에서만 된다(그 밖은 409 CAMPAIGN_005). 시나리오와 상태는 바꾸지 않는다. "
            + "읽은 뒤 다른 운영자가 바꿨으면 409(CAMPAIGN_004)이고, 다시 불러와 고친다. 메시지에 고객 이름 · 연락처 같은 개인정보를 적지 않는다."
    )
    @AdminAudited(action = "CAMPAIGN_UPDATE")
    @PreAuthorize(AdminAuthority.CS_MANAGE)
    @PutMapping("/{campaignId}")
    public ResponseEntity<Response<MarketingCampaignAdminResponses.Detail>> update(
        @AuthenticationPrincipal MemberPrincipal member, @Parameter(description = "캠페인 아이디") @PathVariable long campaignId,
        @Valid @RequestBody MarketingCampaignAdminRequests.Update request
    ) {
        return respond(HttpStatus.OK, useCase.update(member.memberId(), request.toCommand(campaignId)));
    }

    @Operation(
        summary = "캠페인 활성화",
        description = "초안 · 일시중지를 진행 중으로 바꾼다. 활성화가 발송을 시작하지는 않는다 — 발송 여부는 발송 기능 설정을 따른다. "
            + "장바구니 이탈 · 재입고 알림만 활성화할 수 있고(그 밖은 409 CAMPAIGN_006), 시나리오마다 진행 중 캠페인은 하나다(409 CAMPAIGN_007). "
            + "이미 진행 중이면 버전이 오래돼도 변경 없이 성공한다. 종료한 캠페인은 409(CAMPAIGN_005)다."
    )
    @AdminAudited(action = "CAMPAIGN_ACTIVATE")
    @PreAuthorize(AdminAuthority.SETTINGS_MANAGE)
    @PostMapping("/{campaignId}/activation")
    public ResponseEntity<Response<MarketingCampaignAdminResponses.Detail>> activate(
        @AuthenticationPrincipal MemberPrincipal member, @Parameter(description = "캠페인 아이디") @PathVariable long campaignId,
        @Valid @RequestBody MarketingCampaignAdminRequests.ChangeStatus request
    ) {
        return respond(HttpStatus.OK, useCase.activate(member.memberId(), request.toCommand(campaignId)));
    }

    @Operation(
        summary = "캠페인 일시중지",
        description = "진행 중을 일시중지로 바꾼다. 발송을 멈추는 기능이 아니다 — 이미 만든 예약과 새 예약은 멈추지 않고, 발송 여부는 발송 기능 설정을 따른다. "
            + "이미 일시중지면 버전이 오래돼도 변경 없이 성공한다. 초안 · 종료는 409(CAMPAIGN_005)다."
    )
    @AdminAudited(action = "CAMPAIGN_PAUSE")
    @PreAuthorize(AdminAuthority.SETTINGS_MANAGE)
    @PostMapping("/{campaignId}/suspension")
    public ResponseEntity<Response<MarketingCampaignAdminResponses.Detail>> pause(
        @AuthenticationPrincipal MemberPrincipal member, @Parameter(description = "캠페인 아이디") @PathVariable long campaignId,
        @Valid @RequestBody MarketingCampaignAdminRequests.ChangeStatus request
    ) {
        return respond(HttpStatus.OK, useCase.pause(member.memberId(), request.toCommand(campaignId)));
    }

    @Operation(
        summary = "캠페인 종료",
        description = "어느 상태에서든 종료로 바꾸며 되돌릴 수 없다. 발송을 멈추는 기능이 아니다 — 이미 만든 예약과 새 예약은 멈추지 않고, 발송 여부는 발송 기능 설정을 따른다. "
            + "이미 종료면 버전이 오래돼도 변경 없이 성공한다. 삭제 API 는 없다."
    )
    @AdminAudited(action = "CAMPAIGN_END")
    @PreAuthorize(AdminAuthority.SETTINGS_MANAGE)
    @PostMapping("/{campaignId}/termination")
    public ResponseEntity<Response<MarketingCampaignAdminResponses.Detail>> end(
        @AuthenticationPrincipal MemberPrincipal member, @Parameter(description = "캠페인 아이디") @PathVariable long campaignId,
        @Valid @RequestBody MarketingCampaignAdminRequests.ChangeStatus request
    ) {
        return respond(HttpStatus.OK, useCase.end(member.memberId(), request.toCommand(campaignId)));
    }

    private static <T> ResponseEntity<Response<T>> respond(HttpStatus status, T data) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(Response.success(data));
    }
}
