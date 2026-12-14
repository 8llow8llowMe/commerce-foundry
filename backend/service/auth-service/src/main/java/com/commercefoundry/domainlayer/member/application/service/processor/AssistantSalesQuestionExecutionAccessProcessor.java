package com.commercefoundry.domainlayer.member.application.service.processor;

import com.commercefoundry.domainlayer.member.application.port.out.MemberRepositoryPort;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import com.commercefoundry.security.principal.AdminPermission;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
public class AssistantSalesQuestionExecutionAccessProcessor {

    private final MemberRepositoryPort members;

    @Transactional(readOnly = true)
    public boolean hasReportRead(long memberId) {
        return members.findById(memberId)
            .filter(Member::isActiveOperator)
            .filter(member -> AdminPermission.grantedTo(member.role()).contains(AdminPermission.REPORT_READ))
            .isPresent();
    }
}
