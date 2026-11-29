package com.commercefoundry.domainlayer.settlement.application.port.in;

import com.commercefoundry.domainlayer.settlement.adapter.in.admin.dto.item.SettlementDayAdminItem;
import com.commercefoundry.domainlayer.settlement.application.command.SettlementDaySearchCommand;
import java.util.List;

public interface SettlementDayAdminUseCase {

    /** 기간 안의 매출일 요약을 매출일 내림차순으로 돌려준다. 행이 없는 날짜는 채우지 않는다. */
    List<SettlementDayAdminItem> search(SettlementDaySearchCommand command);
}
