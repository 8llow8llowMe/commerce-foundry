package com.commercefoundry.domainlayer.settlement.adapter.in.admin.presenter;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.common.dto.item.MoneyItem;
import com.commercefoundry.domainlayer.settlement.adapter.in.admin.dto.item.SettlementDayAdminItem;
import com.commercefoundry.domainlayer.settlement.adapter.in.admin.dto.item.SettlementMismatchAdminItem;
import com.commercefoundry.domainlayer.settlement.application.info.SettlementDayAdminInfo;
import com.commercefoundry.domainlayer.settlement.application.info.SettlementMismatchAdminInfo;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementDayStatus;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchResolution;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchStatus;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchType;
import com.commercefoundry.persistence.dto.PageResponse;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.lang.reflect.RecordComponent;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

class SettlementAdminPresenterTest {

    private static final LocalDate SOLD_DATE = LocalDate.parse("2026-11-20");
    private static final Instant AT = Instant.parse("2026-11-21T00:00:00Z");

    private final SettlementAdminPresenter presenter = new SettlementAdminPresenter();

    @Test
    @DisplayName("요약은 음수 합도 {amount, currency} 로 싣고 상태는 운영자 언어 메타데이터로, 시각 칸은 null 을 그대로 둔다")
    void dayItemKeepsNegativeAmountsAndNullTimes() {
        List<SettlementDayAdminItem> items = presenter.toDayItems(List.of(
            new SettlementDayAdminInfo(SOLD_DATE, SettlementDayStatus.FAILED, 4, -9_000, 300, -9_300, CurrencyCode.KRW, 1, null, null, null)));

        assertThat(items).singleElement().satisfies(item -> {
            assertThat(item.soldDate()).isEqualTo(SOLD_DATE);
            assertThat(item.status().code()).isEqualTo("FAILED");
            assertThat(item.status().name()).isEqualTo("실행 실패");
            assertThat(item.pgAmountTotal()).isEqualTo(MoneyItem.of(-9_000, "KRW"));
            assertThat(item.feeTotal()).isEqualTo(MoneyItem.of(300, "KRW"));
            assertThat(item.payOutTotal()).isEqualTo(MoneyItem.of(-9_300, "KRW"));
            assertThat(item.mismatchCount()).isEqualTo(1);
            assertThat(item.collectedAt()).isNull();
            assertThat(item.reconciledAt()).isNull();
            assertThat(item.payoutSchedule()).isNull();
        });
    }

    @Test
    @DisplayName("수집 성공 0건의 지급 예정일은 빈 날짜 배열과 출처, 마지막 수집 시각을 싣는다")
    void payoutScheduleUsesLastSuccessfulCollectionTime() {
        SettlementDayAdminInfo info = new SettlementDayAdminInfo(SOLD_DATE, SettlementDayStatus.COLLECTED, 0, 0, 0, 0, CurrencyCode.KRW, 0, AT, null,
            new SettlementDayAdminInfo.PayoutSchedule(List.of(), 0));

        assertThat(presenter.toDayItems(List.of(info))).singleElement().satisfies(item -> assertThat(item.payoutSchedule())
            .isEqualTo(new SettlementDayAdminItem.PayoutSchedule(List.of(), 0, "TOSS_SETTLEMENT", AT)));
    }

    @Test
    @DisplayName("불일치는 식별자를 문자열로 바꾸고 이미 가려진 결제키를 그대로 싣는다 — 결제 기록 누락의 결제 아이디 · 미해결의 해결 칸은 null 이다")
    void mismatchItemStringifiesIdsAndKeepsMaskedKey() {
        SettlementMismatchAdminInfo resolved = new SettlementMismatchAdminInfo(4_611_686_018_427_387_904L, SOLD_DATE, "tgen_abc***", 4_611_686_018_427_387_905L,
            SettlementMismatchType.CANCEL_TOTAL, SettlementMismatchStatus.RESOLVED, SettlementMismatchResolution.AUTO_CLEARED, 29_000, -29_000, CurrencyCode.KRW,
            AT, AT.plusSeconds(60), null);
        SettlementMismatchAdminInfo open = new SettlementMismatchAdminInfo(2L, SOLD_DATE, "***", null, SettlementMismatchType.MISSING_IN_LEDGER,
            SettlementMismatchStatus.OPEN, null, 0, 5_000, CurrencyCode.KRW, AT, null, null);

        PageResponse<SettlementMismatchAdminItem> page = presenter.toMismatchPage(new PageImpl<>(List.of(resolved, open), PageRequest.of(2, 2), 6));

        assertThat(page.page()).isEqualTo(2);
        assertThat(page.size()).isEqualTo(2);
        assertThat(page.totalElements()).isEqualTo(6);
        assertThat(page.totalPages()).isEqualTo(3);
        SettlementMismatchAdminItem first = page.contents().get(0);
        assertThat(first.mismatchId()).isEqualTo("4611686018427387904");
        assertThat(first.paymentId()).isEqualTo("4611686018427387905");
        assertThat(first.paymentKey()).isEqualTo("tgen_abc***");
        assertThat(first.type().code()).isEqualTo("CANCEL_TOTAL");
        assertThat(first.resolution().code()).isEqualTo("AUTO_CLEARED");
        assertThat(first.expected()).isEqualTo(MoneyItem.of(29_000, "KRW"));
        assertThat(first.actual()).isEqualTo(MoneyItem.of(-29_000, "KRW"));
        SettlementMismatchAdminItem second = page.contents().get(1);
        assertThat(second.mismatchId()).isEqualTo("2");
        assertThat(second.paymentId()).isNull();
        assertThat(second.resolution()).isNull();
        assertThat(second.resolvedAt()).isNull();
        assertThat(first.resolutionNote()).isNull();
        assertThat(second.resolutionNote()).isNull();
    }

    @Test
    @DisplayName("직접 해소(MANUAL)한 불일치는 해소 방법을 운영자 언어로 · 사유를 그대로 싣고, 해소한 관리자 아이디 칸은 없다 (#219 PR3b)")
    void manualResolutionCarriesNoteAndNoAdminId() {
        SettlementMismatchAdminInfo manual = new SettlementMismatchAdminInfo(7L, SOLD_DATE, "tgen_abc***", 9L, SettlementMismatchType.AMOUNT,
            SettlementMismatchStatus.RESOLVED, SettlementMismatchResolution.MANUAL, 129_000, 100_000, CurrencyCode.KRW, AT, AT.plusSeconds(60), "PG 정산서 확인");

        SettlementMismatchAdminItem item = presenter.toMismatchItem(manual);

        assertThat(item.mismatchId()).isEqualTo("7");
        assertThat(item.resolution().code()).isEqualTo("MANUAL");
        assertThat(item.resolution().name()).isEqualTo("직접 확인 후 해소");
        assertThat(item.resolutionNote()).isEqualTo("PG 정산서 확인");
        assertThat(item.resolvedAt()).isEqualTo(AT.plusSeconds(60));
        assertThat(Arrays.stream(SettlementMismatchAdminItem.class.getRecordComponents()).map(RecordComponent::getName))
            .doesNotContain("resolvedBy", "adminMemberId");
    }
}
