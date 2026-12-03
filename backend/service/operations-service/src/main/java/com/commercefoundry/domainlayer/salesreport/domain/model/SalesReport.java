package com.commercefoundry.domainlayer.salesreport.domain.model;

import com.commercefoundry.common.dto.metadata.CodeNameDescribable;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Objects;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 만들어 둔 매출 리포트 한 건 ({@code sales-report.md} §7). 일별 요약 세 테이블에서만 합산한 결과 JSON 을 그대로 보관한다 — 같은 기간을 다시 만들면 새 행이다(이력).
 * 결과에는 날짜 · 상품 · 카테고리 · 결제수단 단위 합계가 있으며 주문 · 회원 식별자와 고객 정보는 없다. 행을 고치지 않는다.
 *
 * @param id 리포트 아이디 (Snowflake)
 * @param jobId 만든 작업 아이디. 작업 없이 만든 행이면 null
 * @param definitionVersion 리포트 정의 버전 — 칸 · 계산 규칙이 바뀌면 올린다
 * @param resultJson 리포트 내용 JSON ({@value #MAX_RESULT_JSON_BYTES} 바이트 이하)
 */
public record SalesReport(long id, SalesReportPeriod period, Source source, Long jobId, String definitionVersion, String resultJson, Instant generatedAt) {

    /** 일별 순매출 저장이 꺼져 있을 때 사용하는 기존 정의. */
    public static final String LEGACY_DEFINITION_VERSION = "v1";
    /** 일별 순매출을 저장하는 정의. 결과 칸 · 계산 규칙(반올림 · 비율 · 상위 개수)이 바뀌면 올린다. */
    public static final String DEFINITION_VERSION = "v2";
    /** 결과 JSON 상한 (UTF-8 바이트). 상위 상품은 통화별 10개라 보통 수십 KiB 다 — 카테고리가 아주 많아도 넘지 않게 넉넉히 둔다. */
    public static final int MAX_RESULT_JSON_BYTES = 256 * 1024;
    public static final int DEFINITION_VERSION_MAX_LENGTH = 20;

    public SalesReport {
        if (id < 1) {
            throw new IllegalArgumentException("id 는 양수여야 합니다.");
        }
        Objects.requireNonNull(period, "period");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(generatedAt, "generatedAt");
        if (jobId != null && jobId < 1) {
            throw new IllegalArgumentException("jobId 는 양수여야 합니다.");
        }
        if (definitionVersion == null || definitionVersion.isBlank() || definitionVersion.length() > DEFINITION_VERSION_MAX_LENGTH) {
            throw new IllegalArgumentException("definitionVersion 이 올바르지 않습니다.");
        }
        if (resultJson == null || resultJson.isBlank() || resultBytes(resultJson) > MAX_RESULT_JSON_BYTES) {
            throw new IllegalArgumentException("resultJson 이 비었거나 상한을 넘습니다.");
        }
    }

    public static int resultBytes(String json) {
        return json.getBytes(StandardCharsets.UTF_8).length;
    }

    /** 생성 방식. 어드민 목록에 보이므로 {@code {code, name, description}} 으로 내린다. */
    @Getter
    @RequiredArgsConstructor
    public enum Source implements CodeNameDescribable {

        SCHEDULED("정기 생성", "정해 둔 일정에 맞춰 자동으로 만들었습니다."),
        REQUESTED("요청 생성", "운영자가 요청해 만들었습니다.");

        private final String displayName;
        private final String description;
    }
}
