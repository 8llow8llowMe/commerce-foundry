package com.commercefoundry.domainlayer.operationsassistant.domain.model;

import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.LocalDate;
import java.util.Objects;

/**
 * 매출 문장 문의의 해석 — 모델이 고를 수 있는 것은 정해진 집계 · 기간 · 통화뿐이다. 금액 · 이름 · 답 문장을 담을 칸이 없어 모델이 만든 값이 답에 들어갈 길이 없다.
 * 날짜는 조회 범위를 정하는 입력이고, 범위가 맞는지는 서버가 다시 판정한다.
 *
 * @param tool 답할 집계. 답할 수 없는 질문이면 {@link Tool#UNSUPPORTED}
 * @param unsupportedReason {@code UNSUPPORTED} 일 때만 {@link UnsupportedReason#NONE} 이 아니다
 * @param startDate {@link Period#DATE_RANGE} 일 때만 있다 (포함). 종료일보다 늦을 수 있다 — 서버가 "지원 안 함" 으로 답한다
 * @param endDate {@link Period#DATE_RANGE} 일 때만 있다 (포함)
 * @param currency 질문이 통화를 정하지 않았으면 null
 */
public record AssistantSalesInquiryInterpretation(Tool tool, UnsupportedReason unsupportedReason, Period period, LocalDate startDate, LocalDate endDate,
                                                  CurrencyCode currency) {

    public AssistantSalesInquiryInterpretation {
        Objects.requireNonNull(tool, "tool");
        Objects.requireNonNull(unsupportedReason, "unsupportedReason");
        Objects.requireNonNull(period, "period");
        if ((tool == Tool.UNSUPPORTED) == (unsupportedReason == UnsupportedReason.NONE)) {
            throw new IllegalArgumentException("지원하지 않는 질문에만 사유가 있어야 합니다.");
        }
        if ((period == Period.DATE_RANGE) != (startDate != null) || (period == Period.DATE_RANGE) != (endDate != null)) {
            throw new IllegalArgumentException("날짜는 직접 지정한 기간에만 있어야 합니다.");
        }
    }

    public enum Tool {
        NET_SALES, TOP_PRODUCTS, CATEGORY_SALES, UNSUPPORTED
    }

    public enum UnsupportedReason {
        NONE, CHANNEL, OTHER_BREAKDOWN, SPECIFIC_TARGET, COMPARISON, NOT_SALES, UNCLEAR
    }

    /** 상대 기간의 날짜는 서버가 접수한 날을 기준으로 계산한다. */
    public enum Period {
        YESTERDAY, THIS_WEEK, LAST_WEEK, THIS_MONTH, LAST_MONTH, LAST_7_DAYS, LAST_30_DAYS, DATE_RANGE, UNSPECIFIED
    }
}
