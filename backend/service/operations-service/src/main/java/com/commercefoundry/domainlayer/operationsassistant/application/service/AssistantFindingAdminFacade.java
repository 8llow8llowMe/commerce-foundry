package com.commercefoundry.domainlayer.operationsassistant.application.service;

import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.item.AssistantFindingAdminItem;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.presenter.AssistantFindingAdminPresenter;
import com.commercefoundry.domainlayer.operationsassistant.application.command.AssistantFindingSearchCommand;
import com.commercefoundry.domainlayer.operationsassistant.application.port.in.AssistantFindingAdminUseCase;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantFindingQueryProcessor;
import com.commercefoundry.persistence.dto.PageResponse;
import com.commercefoundry.security.principal.AdminPermission;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 어드민 운영 비서 탐지 결과 조회 (#224 P3-1). 외부 I/O 가 없는 읽기라 읽기 전용 트랜잭션 하나다. 감사 로그는 남기지 않는다(목록 조회). */
@Service
@RequiredArgsConstructor
public class AssistantFindingAdminFacade implements AssistantFindingAdminUseCase {

    private final AssistantFindingQueryProcessor queryProcessor;
    private final AssistantFindingAdminPresenter presenter;

    @Override
    @Transactional(readOnly = true)
    public PageResponse<AssistantFindingAdminItem> getFindings(AssistantFindingSearchCommand command, Set<AdminPermission> permissions) {
        return presenter.toPageResponse(queryProcessor.search(command, permissions));
    }
}
