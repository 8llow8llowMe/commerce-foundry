package com.commercefoundry.domainlayer.visitanalytics.adapter.in.admin.dto.response;

import com.commercefoundry.common.dto.metadata.CodeNameDescriptionMetadata;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDate;
import java.util.List;

public final class VisitAnalyticsResponses {

    private VisitAnalyticsResponses() {
    }

    public record Product(String productId, long views) {
    }

    public record Day(LocalDate day, long views) {
    }

    @Schema(description = "한국 날짜 기간의 국가별 유입 집계")
    public record Countries(
        @Schema(description = "국가별 집계의 전체 유입 수(미확인 포함)", example = "70") long totalVisits,
        @Schema(description = "유입 수 내림차순, 동률은 국가 코드 오름차순, 미확인은 마지막") List<Country> rows
    ) {
    }

    public record Country(
        @JsonInclude(JsonInclude.Include.ALWAYS)
        @Schema(description = "ISO 3166-1 alpha-2 국가 코드, 미확인은 null", example = "KR", nullable = true) String countryCode,
        @Schema(description = "유입 수", example = "50") long visits
    ) {
    }

    @Schema(description = "기간 방문 요약 — 방문은 유입 수(탭을 연 뒤 첫 화면 조회 수)이며 고유 방문자 수가 아닙니다.")
    public record Summary(
        @Schema(description = "페이지 조회 수", example = "1200") long pageViews,
        @Schema(description = "유입 수(고유 방문자 아님)", example = "340") long visits,
        @Schema(description = "평균 체류 시간(초), 체류 보고가 없으면 null", example = "37", nullable = true) Long averageDwellSeconds,
        @Schema(description = "페이지 종류별 요약, 조회 수 많은 순") List<PageSummary> pages
    ) {
    }

    public record PageSummary(
        @Schema(description = "페이지 종류", example = "{\"code\":\"PRODUCT_DETAIL\",\"name\":\"상품 상세\",\"description\":\"상품 상세 화면입니다.\"}")
        CodeNameDescriptionMetadata page,
        @Schema(description = "페이지 조회 수", example = "500") long views,
        @Schema(description = "이 화면으로 들어온 유입 수", example = "200") long visits,
        @Schema(description = "평균 체류 시간(초), 체류 보고가 없으면 null", example = "41", nullable = true) Long averageDwellSeconds
    ) {
    }

    public record Referrer(
        @Schema(description = "유입 출처 사이트 주소(호스트), 직접 유입은 null", example = "search.example", nullable = true) String host,
        @Schema(description = "유입 수", example = "120") long visits
    ) {
    }

    public record Utm(
        @Schema(description = "utm_source, 없으면 null", example = "newsletter", nullable = true) String source,
        @Schema(description = "utm_medium, 없으면 null", example = "email", nullable = true) String medium,
        @Schema(description = "utm_campaign, 없으면 null", example = "winter-sale", nullable = true) String campaign,
        @Schema(description = "유입 수", example = "30") long visits
    ) {
    }
}
