package com.commercefoundry.domainlayer.operationsassistant.application.info;

import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;

/**
 * 요청자에게 확인된 매출 문의 한 건.
 *
 * @param retryScheduledAt {@link Status#RETRY_WAITING} 일 때만 있다
 * @param failureNotice {@link Status#FAILED} 일 때만 있는 운영자 안내
 * @param answer 완료했고 저장 결과를 확인한 때만 있다
 */
public record AssistantSalesInquiryResultView(Status status, Instant retryScheduledAt, String failureNotice, RenderedAnswer answer) {

    /** @param text · notices 저장하지 않고 조회할 때 {@code answer} 로만 만든다 — 문구의 출처가 하나다 */
    public record RenderedAnswer(Answer answer, String text, List<String> notices, Instant answeredAt) {

        public RenderedAnswer {
            Objects.requireNonNull(answer, "answer");
            Objects.requireNonNull(text, "text");
            Objects.requireNonNull(answeredAt, "answeredAt");
            notices = List.copyOf(notices);
        }
    }

    /**
     * 작업 결과로 저장하는 값(v1). 생성자가 칸 사이의 규칙을 지키므로 저장 결과를 다시 읽을 때도 같은 검사를 거친다.
     *
     * @param unsupportedReason {@link Kind#UNSUPPORTED} 일 때만 있다
     * @param period 답한 기간. {@code UNSUPPORTED} 면 기간은 알지만 너무 길 때만 있다
     * @param requestedCurrency 질문이 정한 통화. 정하지 않았으면 null — 기록이 있는 통화를 모두 답한다
     * @param missingDates 기간 안에서 매출 기록이 없는 날짜 (통화와 무관)
     * @param truncatedDates 상품 행이 잘린 날짜. 순매출 답에는 영향이 없어 비어 있다
     */
    public record Answer(Kind kind, UnsupportedReason unsupportedReason, AnswerPeriod period, Evidence evidence, CurrencyCode requestedCurrency,
                         List<LocalDate> missingDates, List<LocalDate> truncatedDates, List<CurrencyAnswer> currencies) {

        public Answer {
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(evidence, "evidence");
            missingDates = List.copyOf(missingDates);
            truncatedDates = List.copyOf(truncatedDates);
            currencies = List.copyOf(currencies);
            boolean unsupported = kind == Kind.UNSUPPORTED;
            boolean truncated = evidence == Evidence.TRUNCATED;
            require(unsupported == (unsupportedReason != null) && unsupported == (evidence == Evidence.NOT_APPLICABLE));
            require(unsupported ? period == null || unsupportedReason == UnsupportedReason.PERIOD_TOO_LONG : period != null);
            require(truncated != truncatedDates.isEmpty() && !(truncated && kind == Kind.NET_SALES));
            require(switch (evidence) {
                case AVAILABLE -> missingDates.isEmpty() && !currencies.isEmpty();
                case PARTIAL -> !missingDates.isEmpty() && !currencies.isEmpty();
                case EMPTY -> currencies.isEmpty();
                case NOT_APPLICABLE -> missingDates.isEmpty() && currencies.isEmpty();
                case TRUNCATED -> true;
            });
            for (CurrencyAnswer currency : currencies) {
                boolean totals = currency.netSales() != null && currency.orderCount() != null;
                boolean noTotals = currency.netSales() == null && currency.orderCount() == null;
                require(kind == Kind.NET_SALES ? totals && currency.rows().isEmpty() : noTotals && currency.rows().isEmpty() == truncated);
            }
        }

        private static void require(boolean consistent) {
            if (!consistent) {
                throw new IllegalArgumentException("매출 문의 답의 칸이 서로 맞지 않습니다.");
            }
        }

        public static Answer unsupported(UnsupportedReason reason, AnswerPeriod period) {
            return new Answer(Kind.UNSUPPORTED, reason, period, Evidence.NOT_APPLICABLE, null, List.of(), List.of(), List.of());
        }

        /** 답한 기간의 일수. 지원하지 않는 질문이면 null. */
        public Integer periodDays() {
            return kind == Kind.UNSUPPORTED ? null : period.days();
        }

        /** 답한 기간에서 매출 기록이 있는 일수. 지원하지 않는 질문이면 null. */
        public Integer recordedDays() {
            return kind == Kind.UNSUPPORTED ? null : period.days() - missingDates.size();
        }
    }

    /** @param clamped 아직 끝나지 않은 날을 빼려고 질문이 말한 종료일보다 앞당겼다 */
    public record AnswerPeriod(PeriodCode code, LocalDate startDate, LocalDate endDate, ZoneId zone, boolean clamped) {

        public AnswerPeriod {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(zone, "zone");
            if (endDate.isBefore(startDate)) {
                throw new IllegalArgumentException("종료일이 시작일보다 앞설 수 없습니다.");
            }
        }

        public int days() {
            return Math.toIntExact(ChronoUnit.DAYS.between(startDate, endDate) + 1);
        }
    }

    /** @param netSales · orderCount 순매출 답에만 있다. 금액은 최소 화폐 단위 정수다 */
    public record CurrencyAnswer(CurrencyCode currency, Long netSales, Long orderCount, List<Row> rows) {

        public CurrencyAnswer {
            Objects.requireNonNull(currency, "currency");
            rows = List.copyOf(rows);
        }
    }

    /** 순위 한 줄. 금액은 환불을 빼지 않은 주문 금액이다. */
    public record Row(int rank, String name, long quantity, long amount) {

        public Row {
            Objects.requireNonNull(name, "name");
        }
    }

    public enum Status {
        QUEUED, RUNNING, RETRY_WAITING, SUCCEEDED, FAILED, CANCELLED, LEASE_EXPIRED
    }

    public enum Kind {
        NET_SALES, TOP_PRODUCTS, CATEGORY_SALES, UNSUPPORTED
    }

    /** 앞 여섯은 질문 해석, 뒤 넷은 서버의 기간 판정이다. */
    public enum UnsupportedReason {
        CHANNEL, OTHER_BREAKDOWN, SPECIFIC_TARGET, COMPARISON, NOT_SALES, UNCLEAR,
        PERIOD_REQUIRED, PERIOD_INVALID, PERIOD_NOT_STARTED, PERIOD_TOO_LONG
    }

    public enum PeriodCode {
        YESTERDAY, THIS_WEEK, LAST_WEEK, THIS_MONTH, LAST_MONTH, LAST_7_DAYS, LAST_30_DAYS, DATE_RANGE
    }

    public enum Evidence {
        AVAILABLE, PARTIAL, EMPTY, TRUNCATED, NOT_APPLICABLE
    }
}
