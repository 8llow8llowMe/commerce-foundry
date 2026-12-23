package com.commercefoundry.domainlayer.campaign.adapter.in.admin.dto.response;

import com.commercefoundry.common.dto.metadata.CodeNameDescriptionMetadata;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;

/** 어드민 캠페인 응답 (#230). 등록 · 수정한 관리자는 싣지 않는다 — 감사 로그가 정본이다. */
public final class MarketingCampaignAdminResponses {

    private MarketingCampaignAdminResponses() {
    }

    @Schema(name = "MarketingCampaignSummary", description = "어드민 캠페인 목록 항목 — 메시지 내용은 상세에만 있다")
    public record Summary(

        @Schema(description = "캠페인 아이디", example = "4611686018427387904")
        String campaignId,

        @Schema(description = "캠페인 이름", example = "봄 장바구니 안내")
        String name,

        @Schema(
            description = "시나리오 — ABANDONED_CART(장바구니 이탈) · RESTOCK(재입고 알림) · NEW_PRODUCT(신상품 알림) · BIRTHDAY_COUPON(생일 쿠폰) · "
                + "FIRST_PURCHASE_COUPON(첫 구매 쿠폰) · REPURCHASE_COUPON(재구매 쿠폰)",
            example = "{\"code\": \"ABANDONED_CART\", \"name\": \"장바구니 이탈\", \"description\": \"장바구니에 담아 둔 상품을 다시 알립니다.\"}"
        )
        CodeNameDescriptionMetadata scenario,

        @Schema(
            description = "상태 — DRAFT(초안) · ACTIVE(진행 중) · PAUSED(일시중지) · ENDED(종료). 상태는 발송을 켜거나 끄지 않는다",
            example = "{\"code\": \"DRAFT\", \"name\": \"초안\", \"description\": \"내용을 작성하고 있습니다. 활성화하기 전까지 고칠 수 있습니다.\"}"
        )
        CodeNameDescriptionMetadata status,

        @Schema(description = "등록 시각 (UTC, ISO-8601)", example = "2026-12-23T03:00:00Z")
        Instant createdAt,

        @Schema(description = "마지막 변경 시각 (UTC, ISO-8601)", example = "2026-12-23T03:10:00Z")
        Instant updatedAt
    ) {
    }

    @Schema(name = "MarketingCampaignDetail", description = "어드민 캠페인 상세")
    public record Detail(

        @Schema(description = "캠페인 아이디", example = "4611686018427387904")
        String campaignId,

        @Schema(description = "캠페인 이름", example = "봄 장바구니 안내")
        String name,

        @Schema(
            description = "시나리오 — 등록한 뒤 바뀌지 않는다",
            example = "{\"code\": \"ABANDONED_CART\", \"name\": \"장바구니 이탈\", \"description\": \"장바구니에 담아 둔 상품을 다시 알립니다.\"}"
        )
        CodeNameDescriptionMetadata scenario,

        @Schema(
            description = "상태 — DRAFT(초안) · ACTIVE(진행 중) · PAUSED(일시중지) · ENDED(종료). 상태는 발송을 켜거나 끄지 않으며, "
                + "일시중지 · 종료해도 이미 만든 예약과 새 예약은 멈추지 않는다",
            example = "{\"code\": \"DRAFT\", \"name\": \"초안\", \"description\": \"내용을 작성하고 있습니다. 활성화하기 전까지 고칠 수 있습니다.\"}"
        )
        CodeNameDescriptionMetadata status,

        @Schema(description = "메시지 제목 (단순 텍스트)", example = "장바구니에 담아 둔 상품이 있어요")
        String messageSubject,

        @Schema(description = "메시지 본문 (단순 텍스트)", example = "담아 둔 상품을 다시 확인해 보세요.")
        String messageBody,

        @Schema(description = "낙관적 편집 버전 — 수정 · 상태 변경 요청의 expectedVersion 으로 돌려보낸다", example = "0")
        long version,

        @Schema(description = "지금 내용을 고칠 수 있는 상태다(초안 · 일시중지). 보는 사람의 권한과 무관하다", example = "true")
        boolean editable,

        @Schema(
            description = "지금 활성화를 요청할 수 있는 상태와 시나리오다. 보는 사람의 권한과 무관하다. "
                + "같은 시나리오에 진행 중인 캠페인이 있는지는 요청할 때 확인한다(409 CAMPAIGN_007)",
            example = "true"
        )
        boolean activatable,

        @Schema(description = "발송 기능 설정이 켜져 있다. 캠페인 상태와 별개이고 이 API 로 바꾸지 않는다. false 면 진행 중이어도 발송을 예약하지 않는다", example = "false")
        boolean deliveryEnabled,

        @Schema(description = "등록 시각 (UTC, ISO-8601)", example = "2026-12-23T03:00:00Z")
        Instant createdAt,

        @Schema(description = "마지막 변경 시각 (UTC, ISO-8601)", example = "2026-12-23T03:10:00Z")
        Instant updatedAt
    ) {
    }

    @Schema(name = "MarketingCampaignDeliveryPage", description = "캠페인별 발송 이력 한 페이지 — 예약 생성 시각 · 아이디 내림차순")
    public record DeliveryPage(

        @Schema(description = "이 캠페인에 귀속된 발송 예약")
        List<Delivery> deliveries,

        @Schema(description = "다음 페이지가 있다", example = "false")
        boolean hasNext,

        @Schema(description = "다음 페이지 커서 — 같은 캠페인 · 기간 · 상태와 함께 cursor 로 그대로 보낸다. 마지막 페이지면 null", nullable = true)
        String nextCursor
    ) {
    }

    @Schema(name = "MarketingCampaignDelivery", description = "발송 예약 한 건 — 받는 사람 · 대상 · 메시지 · 자동 작업 상태는 담지 않는다")
    public record Delivery(

        @Schema(description = "발송 예약 아이디", example = "4611686018427387904")
        String deliveryId,

        @Schema(
            description = "시나리오 — ABANDONED_CART(장바구니 이탈) · RESTOCK(재입고 알림) 등 예약한 자동화 종류",
            example = "{\"code\": \"RESTOCK\", \"name\": \"재입고 알림\", \"description\": \"품절됐던 상품이 다시 들어온 것을 알립니다.\"}"
        )
        CodeNameDescriptionMetadata scenario,

        @Schema(
            description = "예약 상태 — SCHEDULED(예약됨) · STUB_ACCEPTED(모의 채널 접수) · TEST_ACCEPTED(시험 채널 접수) · CHANNEL_REJECTED(채널 거절) · "
                + "OUTCOME_UNKNOWN(결과 미확정) · SKIPPED_NO_CONSENT(수신 미동의로 미발송) · SKIPPED_CART_INACTIVE(장바구니 변경으로 미발송). "
                + "어느 상태도 고객에게 도달했다는 뜻이 아니다",
            example = "{\"code\": \"SCHEDULED\", \"name\": \"예약됨\", "
                + "\"description\": \"예약 시각에 실행하도록 등록한 상태입니다. 실행이 늦어지거나 실패해도 이 상태로 남을 수 있습니다.\"}"
        )
        CodeNameDescriptionMetadata status,

        @Schema(description = "예약을 만든 시각 — 조회 기간과 정렬의 기준 (UTC, ISO-8601)", example = "2026-12-23T03:00:00Z")
        Instant createdAt,

        @Schema(description = "실행 예정 시각 (UTC, ISO-8601)", example = "2026-12-23T03:00:00Z")
        Instant scheduledAt,

        @Schema(description = "자동 실행을 닫았거나 채널 응답을 기록한 시각 (UTC, ISO-8601). 고객에게 도달한 시각이 아니다. 예약됨이면 null", example = "2026-12-23T03:00:05Z", nullable = true)
        Instant finishedAt
    ) {
    }
}
