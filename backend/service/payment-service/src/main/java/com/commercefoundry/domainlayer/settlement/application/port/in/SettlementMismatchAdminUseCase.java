package com.commercefoundry.domainlayer.settlement.application.port.in;

import com.commercefoundry.domainlayer.settlement.adapter.in.admin.dto.item.SettlementMismatchAdminItem;
import com.commercefoundry.domainlayer.settlement.application.command.SettlementMismatchResolveCommand;
import com.commercefoundry.domainlayer.settlement.application.command.SettlementMismatchSearchCommand;
import com.commercefoundry.persistence.dto.PageResponse;

public interface SettlementMismatchAdminUseCase {

    /** 불일치를 발견 시각 내림차순으로 한 페이지 돌려준다. */
    PageResponse<SettlementMismatchAdminItem> search(SettlementMismatchSearchCommand command);

    /**
     * 운영자가 확인하고 불일치를 직접 닫는다(#219 PR3b). 해소 이력을 남기고 감사 한 줄을 쓴다.
     *
     * @return 닫힌 뒤의 불일치 한 건
     */
    SettlementMismatchAdminItem resolve(SettlementMismatchResolveCommand command);
}
