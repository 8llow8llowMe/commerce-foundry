package com.commercefoundry.domainlayer.settlement.adapter.in.admin.presenter;

import com.commercefoundry.common.dto.item.MoneyItem;
import com.commercefoundry.domainlayer.settlement.adapter.in.admin.dto.item.SettlementDayAdminItem;
import com.commercefoundry.domainlayer.settlement.adapter.in.admin.dto.item.SettlementMismatchAdminItem;
import com.commercefoundry.domainlayer.settlement.application.info.SettlementDayAdminInfo;
import com.commercefoundry.domainlayer.settlement.application.info.SettlementMismatchAdminInfo;
import com.commercefoundry.persistence.dto.PageResponse;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Component;

/**
 * 어드민 정산 조회의 Info → Item 변환. 식별자 {@code long → String} 은 여기서만 한다. 금액은 취소가 섞이면 음수일 수 있어 {@code Money}(음수 불가)를 거치지 않고
 * 정수 · 통화로 바로 싣는다. 결제키는 Processor 가 이미 가려서 보낸다.
 */
@Component
public class SettlementAdminPresenter {

    public List<SettlementDayAdminItem> toDayItems(List<SettlementDayAdminInfo> infos) {
        return infos.stream().map(SettlementAdminPresenter::toDayItem).toList();
    }

    public PageResponse<SettlementMismatchAdminItem> toMismatchPage(Page<SettlementMismatchAdminInfo> page) {
        return PageResponse.of(page).map(this::toMismatchItem);
    }

    private static SettlementDayAdminItem toDayItem(SettlementDayAdminInfo info) {
        String currency = info.currency().name();
        SettlementDayAdminInfo.PayoutSchedule schedule = info.payoutSchedule();
        SettlementDayAdminItem.PayoutSchedule payoutSchedule = schedule == null ? null
            : new SettlementDayAdminItem.PayoutSchedule(schedule.dates(), schedule.undatedItemCount(), "TOSS_SETTLEMENT", info.collectedAt());
        return new SettlementDayAdminItem(info.soldDate(), info.status().toMetadata(), info.itemCount(), MoneyItem.of(info.pgAmountTotal(), currency),
            MoneyItem.of(info.feeTotal(), currency), MoneyItem.of(info.payOutTotal(), currency), info.mismatchCount(), info.collectedAt(),
            info.reconciledAt(), payoutSchedule);
    }

    /** 불일치 한 건 — 목록 항목과 직접 해소 응답이 같은 모양이다. 해소한 관리자 아이디는 싣지 않는다(Info 에도 없다). */
    public SettlementMismatchAdminItem toMismatchItem(SettlementMismatchAdminInfo info) {
        String currency = info.currency().name();
        return new SettlementMismatchAdminItem(String.valueOf(info.mismatchId()), info.soldDate(), info.maskedPaymentKey(),
            info.paymentId() == null ? null : String.valueOf(info.paymentId()), info.type().toMetadata(), info.status().toMetadata(),
            info.resolution() == null ? null : info.resolution().toMetadata(), MoneyItem.of(info.expectedAmount(), currency),
            MoneyItem.of(info.actualAmount(), currency), info.detectedAt(), info.resolvedAt(), info.resolutionNote());
    }
}
