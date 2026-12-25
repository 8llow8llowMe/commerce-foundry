package com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.item;

import com.commercefoundry.common.dto.metadata.CodeNameDescriptionMetadata;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import lombok.Builder;

/**
 * 어드민 운영 비서 탐지 결과 목록 한 행 (#224 P3-1) — 쇼핑몰 운영자가 읽는 칸만 담는다 ({@code api-design-guide.md} §2-8).
 * 단계 · 알린 단계 · 관측 수 · 버전은 내리지 않는다. 주문번호 · 고객 정보 · 금액은 이 행에 없다 — 원천 상세 화면({@code linkPath})에서 본다.
 */
@Builder
@Schema(description = "어드민 운영 비서 탐지 결과 항목")
public record AssistantFindingAdminItem(

    @Schema(description = "탐지 결과 아이디", example = "4611686018427387904")
    String findingId,

    @Schema(
        description = "탐지 종류 — OVERDUE_FULFILLMENT(출고 지연 주문) · UNRESOLVED_RETURN(미처리 반품) · PAYMENT_UNKNOWN_STUCK(결제 결과 미확정) · "
            + "REPEATED_CANCELLATION(반복 취소 회원) · HIGH_VALUE_ORDER(고액 주문) · "
            + "SHARED_SHIPPING_ADDRESS(같은 배송지 여러 계정) · PAYMENT_FAILURE_SPIKE(결제 실패 급증). code 를 목록 거르기(type)에 쓴다",
        example = "{\"code\": \"OVERDUE_FULFILLMENT\", \"name\": \"출고 지연 주문\", \"description\": \"결제 승인 뒤 기준 시간이 지나도록 출고되지 않은 주문입니다.\"}"
    )
    CodeNameDescriptionMetadata type,

    @Schema(
        description = "처리 상태 — OPEN(확인 필요) · RESOLVED(해소) · EXPIRED(만료)",
        example = "{\"code\": \"OPEN\", \"name\": \"확인 필요\", \"description\": \"아직 처리되지 않아 확인이 필요한 건입니다.\"}"
    )
    CodeNameDescriptionMetadata status,

    @Schema(
        description = "심각도 — INFO(안내) · WARNING(주의) · CRITICAL(긴급)",
        example = "{\"code\": \"WARNING\", \"name\": \"주의\", \"description\": \"기준 시간이 지나 확인이 필요한 건입니다.\"}"
    )
    CodeNameDescriptionMetadata severity,

    @Schema(description = "원천 아이디 — 출고 지연 주문 · 고액 주문은 주문 아이디, 미처리 반품은 클레임 아이디, 결제 결과 미확정은 결제 아이디(PG 주문번호와 같은 값 — 화면 밖으로 옮기지 않는다), "
        + "반복 취소 회원은 회원 아이디, 같은 배송지 여러 계정은 그 배송지의 대표 주문 아이디(기간 안 가장 작은 주문 아이디), "
        + "결제 실패 급증은 통화의 고정 값(원화 1 · 달러 2 — 결제 · 주문 아이디가 아니다)", example = "4611686018427387905")
    String sourceId,

    @Schema(description = "원천 상세 콘솔 경로 (/admin 아래, 알림 linkPath 와 같은 형태). 결제 결과 미확정은 결제 상세 화면이 없어 결제 목록 /admin/payments?status=UNKNOWN, "
        + "반복 취소 회원은 회원 필터 화면이 없어 취소 클레임 목록 /admin/claims?type=CANCELLATION 고정. "
        + "고액 주문은 주문 상세 /admin/orders/{주문 아이디}, 같은 배송지 여러 계정은 대표 주문 상세 /admin/orders/{대표 주문 아이디}. "
        + "결제 실패 급증은 통화 단위 결과라 결제 목록 /admin/payments?status=FAILED 고정", example = "/admin/orders/4611686018427387905")
    String linkPath,

    @Schema(description = "원천 기준 시각 (UTC, ISO-8601) — 출고 지연은 결제 승인 시각, 미처리 반품은 반품 접수 시각, 결제 결과 미확정은 마지막 승인 요청 시작 시각, "
        + "반복 취소 회원은 창 안 마지막 취소 접수 시각(관측마다 갱신), 고액 주문은 주문 생성 시각, "
        + "같은 배송지 여러 계정은 기간 안 마지막 주문 생성 시각(관측마다 갱신), "
        + "결제 실패 급증은 기간 안 마지막으로 실패한 승인 요청의 시작 시각(관측마다 갱신)", example = "2026-12-15T02:00:00Z")
    Instant occurredAt,

    @Schema(description = "이번 회차를 처음 탐지한 시각 (UTC, ISO-8601)", example = "2026-12-17T03:00:00Z")
    Instant firstDetectedAt,

    @Schema(description = "마지막으로 본 시각 (UTC, ISO-8601)", example = "2026-12-17T05:00:00Z")
    Instant lastSeenAt,

    @Schema(description = "닫힌 시각 (RESOLVED · EXPIRED 일 때만)", example = "2026-12-17T06:00:00Z", nullable = true)
    Instant resolvedAt
) {
}
