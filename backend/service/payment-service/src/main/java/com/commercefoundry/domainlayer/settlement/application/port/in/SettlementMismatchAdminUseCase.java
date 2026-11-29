package com.commercefoundry.domainlayer.settlement.application.port.in;

import com.commercefoundry.domainlayer.settlement.adapter.in.admin.dto.item.SettlementMismatchAdminItem;
import com.commercefoundry.domainlayer.settlement.application.command.SettlementMismatchSearchCommand;
import com.commercefoundry.persistence.dto.PageResponse;

public interface SettlementMismatchAdminUseCase {

    /** 불일치를 발견 시각 내림차순으로 한 페이지 돌려준다. */
    PageResponse<SettlementMismatchAdminItem> search(SettlementMismatchSearchCommand command);
}
