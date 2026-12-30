package com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.presenter;

import com.commercefoundry.common.dto.item.MoneyItem;
import com.commercefoundry.common.dto.metadata.CodeNameDescribable;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.response.AssistantSalesInquiryResponse;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.response.AssistantSalesInquirySubmitResponse;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesInquiryResultView;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesInquiryResultView.AnswerPeriod;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesInquiryResultView.CurrencyAnswer;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesInquiryResultView.RenderedAnswer;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
public class AssistantSalesInquiryAdminPresenter {

    public AssistantSalesInquirySubmitResponse toSubmitResponse(long inquiryId, boolean replayed) {
        return new AssistantSalesInquirySubmitResponse(Long.toString(inquiryId), replayed);
    }

    public AssistantSalesInquiryResponse toResponse(long inquiryId, AssistantSalesInquiryResultView view) {
        return new AssistantSalesInquiryResponse(Long.toString(inquiryId), InquiryState.valueOf(view.status().name()).toMetadata(), view.retryScheduledAt(),
            view.failureNotice(), view.answer() == null ? null : toAnswer(view.answer()));
    }

    private static AssistantSalesInquiryResponse.Answer toAnswer(RenderedAnswer rendered) {
        var answer = rendered.answer();
        return new AssistantSalesInquiryResponse.Answer(
            AnswerKind.valueOf(answer.kind().name()).toMetadata(),
            answer.unsupportedReason() == null ? null : Unsupported.valueOf(answer.unsupportedReason().name()).toMetadata(),
            answer.period() == null ? null : toPeriod(answer.period()),
            answer.requestedCurrency() == null ? null : answer.requestedCurrency().name(),
            EvidenceState.valueOf(answer.evidence().name()).toMetadata(),
            answer.periodDays(), answer.recordedDays(), answer.missingDates(), answer.truncatedDates(),
            answer.currencies().stream().map(AssistantSalesInquiryAdminPresenter::toCurrency).toList(),
            rendered.text(), rendered.notices(), rendered.answeredAt());
    }

    private static AssistantSalesInquiryResponse.Period toPeriod(AnswerPeriod period) {
        return new AssistantSalesInquiryResponse.Period(period.code().name(), PeriodName.valueOf(period.code().name()).displayName,
            period.startDate(), period.endDate(), period.zone().getId(), period.clamped());
    }

    private static AssistantSalesInquiryResponse.Currency toCurrency(CurrencyAnswer answer) {
        String currency = answer.currency().name();
        var rows = answer.rows().stream()
            .map(row -> new AssistantSalesInquiryResponse.Row(row.rank(), row.name(), row.quantity(), MoneyItem.of(row.amount(), currency))).toList();
        return new AssistantSalesInquiryResponse.Currency(currency, answer.netSales() == null ? null : MoneyItem.of(answer.netSales(), currency),
            answer.orderCount(), rows);
    }

    @Getter
    @RequiredArgsConstructor
    private enum InquiryState implements CodeNameDescribable {
        QUEUED("대기", "질문을 확인할 차례를 기다리고 있습니다."),
        RUNNING("확인 중", "질문에 답할 값을 찾고 있습니다."),
        RETRY_WAITING("재시도 대기", "예약한 시각에 다시 시도합니다."),
        SUCCEEDED("완료", "답을 만들었습니다."),
        FAILED("실패", "질문에 답하지 못했습니다."),
        CANCELLED("취소", "질문이 취소되었습니다."),
        LEASE_EXPIRED("실행 시간 만료", "처리하던 서버의 응답이 끊겨 답하지 못했습니다. 새로 질문해 주세요.");

        private final String displayName;
        private final String description;
    }

    @Getter
    @RequiredArgsConstructor
    private enum AnswerKind implements CodeNameDescribable {
        NET_SALES("순매출", "취소와 환불을 뺀 금액입니다."),
        TOP_PRODUCTS("많이 팔린 상품", "환불을 빼지 않은 주문 금액이 큰 순서입니다."),
        CATEGORY_SALES("카테고리별 매출", "환불을 빼지 않은 주문 금액을 가장 위 카테고리별로 합했습니다."),
        UNSUPPORTED("답할 수 없는 질문", "지금은 답할 수 없는 질문입니다.");

        private final String displayName;
        private final String description;
    }

    @Getter
    @RequiredArgsConstructor
    private enum Unsupported implements CodeNameDescribable {
        CHANNEL("판매 채널", "판매 채널이나 유입 경로별 매출은 답할 수 없습니다."),
        OTHER_BREAKDOWN("다른 기준", "상품과 카테고리가 아닌 기준으로 나눈 매출은 답할 수 없습니다."),
        SPECIFIC_TARGET("특정 대상", "특정 상품 · 카테고리 · 주문 · 고객만 고른 매출은 답할 수 없습니다."),
        COMPARISON("비교 · 예측", "비교 · 증감 · 예측 · 원인은 답할 수 없습니다."),
        NOT_SALES("매출 외 질문", "매출 질문에만 답할 수 있습니다."),
        UNCLEAR("알 수 없는 질문", "무엇을 묻는지 알 수 없었습니다."),
        PERIOD_REQUIRED("기간 없음", "질문에 기간이 필요합니다."),
        PERIOD_INVALID("잘못된 기간", "시작일이 종료일보다 늦습니다."),
        PERIOD_NOT_STARTED("집계 전 기간", "아직 집계된 날이 없는 기간입니다."),
        PERIOD_TOO_LONG("너무 긴 기간", "한 번에 31일까지만 답할 수 있습니다.");

        private final String displayName;
        private final String description;
    }

    @RequiredArgsConstructor
    private enum PeriodName {
        YESTERDAY("어제"),
        THIS_WEEK("이번 주"),
        LAST_WEEK("지난주"),
        THIS_MONTH("이번 달"),
        LAST_MONTH("지난달"),
        LAST_7_DAYS("최근 7일"),
        LAST_30_DAYS("최근 30일"),
        DATE_RANGE("직접 지정한 기간");

        private final String displayName;
    }

    @Getter
    @RequiredArgsConstructor
    private enum EvidenceState implements CodeNameDescribable {
        AVAILABLE("전체 기록 확인", "기간의 모든 날짜에 매출 기록이 있습니다."),
        PARTIAL("일부 날짜 기록", "매출 기록이 있는 날짜만 계산했습니다."),
        EMPTY("기록 없음", "물어본 매출의 기록이 기간에 없습니다."),
        TRUNCATED("상품 기록 일부 누락", "상품이 아주 많은 날이 있어 순위를 내지 않았습니다."),
        NOT_APPLICABLE("해당 없음", "매출 기록을 읽지 않았습니다.");

        private final String displayName;
        private final String description;
    }
}
