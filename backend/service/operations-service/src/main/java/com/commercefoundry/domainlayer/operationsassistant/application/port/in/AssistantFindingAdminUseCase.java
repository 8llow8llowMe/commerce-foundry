package com.commercefoundry.domainlayer.operationsassistant.application.port.in;

import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.item.AssistantFindingAdminItem;
import com.commercefoundry.domainlayer.operationsassistant.application.command.AssistantFindingSearchCommand;
import com.commercefoundry.persistence.dto.PageResponse;
import com.commercefoundry.security.principal.AdminPermission;
import java.util.Set;

public interface AssistantFindingAdminUseCase {

    /** 보이는 종류(역할의 종류별 조회 권한, OPEN 이면 그중 켜진 종류)의 탐지 결과 한 페이지, 아이디 내림차순(행 생성순). 조건에 맞는 결과가 없으면 빈 페이지다. */
    PageResponse<AssistantFindingAdminItem> getFindings(AssistantFindingSearchCommand command, Set<AdminPermission> permissions);
}
