package com.commercefoundry.domainlayer.settlement.adapter.in.internal.presenter;

import com.commercefoundry.common.dto.item.MoneyItem;
import com.commercefoundry.domainlayer.settlement.adapter.in.internal.dto.response.SettlementPaymentFeeInternalResponse;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementPaymentFee;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class SettlementPaymentFeeInternalPresenter {

    /** 정산 기능이 꺼져 있어 정산 표를 읽지 않았다. */
    public SettlementPaymentFeeInternalResponse toDisabledResponse() {
        return new SettlementPaymentFeeInternalResponse(false, List.of());
    }

    /** 결제 아이디는 여기서 문자열로 바꾼다. 수수료는 취소 거래의 환급으로 음수일 수 있어 {@code Money}(음수 불가)를 거치지 않고 정수 · 통화로 바로 싣는다. */
    public SettlementPaymentFeeInternalResponse toResponse(List<SettlementPaymentFee> fees) {
        return new SettlementPaymentFeeInternalResponse(true, fees.stream().map(SettlementPaymentFeeInternalPresenter::toItem).toList());
    }

    private static SettlementPaymentFeeInternalResponse.Item toItem(SettlementPaymentFee fee) {
        MoneyItem feeAmount = fee.feeAmount() == null ? null : MoneyItem.of(fee.feeAmount(), fee.currency().name());
        return new SettlementPaymentFeeInternalResponse.Item(String.valueOf(fee.paymentId()), fee.status().toMetadata(), feeAmount);
    }
}
