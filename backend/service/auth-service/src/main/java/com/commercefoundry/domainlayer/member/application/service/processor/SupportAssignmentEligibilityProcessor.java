package com.commercefoundry.domainlayer.member.application.service.processor;

import com.commercefoundry.domainlayer.member.application.port.out.MemberRepositoryPort;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import com.commercefoundry.security.principal.AdminPermission;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
public class SupportAssignmentEligibilityProcessor {

    private final MemberRepositoryPort members;

    @Transactional(readOnly = true)
    public boolean isEligible(long memberId) {
        return members.findById(memberId)
            .filter(Member::isActiveOperator)
            .filter(member -> AdminPermission.grantedTo(member.role()).contains(AdminPermission.CS_MANAGE))
            .isPresent();
    }
}
