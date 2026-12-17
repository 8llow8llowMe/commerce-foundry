package com.commercefoundry.domainlayer.member.application.service.processor;

import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.application.port.out.AdminNotificationRecipientQueryPort;
import com.commercefoundry.security.principal.AdminPermission;
import com.commercefoundry.security.principal.MemberRole;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class AdminNotificationRecipientQueryProcessor {

    private final AdminNotificationRecipientQueryPort adminNotificationRecipientQueryPort;

    public List<Long> findIds(long afterId, int size, String authority) {
        Set<MemberRole> roles = MemberRole.OWNER_ROLES;
        if (authority != null) {
            AdminPermission required = parseAuthority(authority);
            // 기능 권한은 기존 대표 관리자 수신 범위 안에서만 적용한다.
            roles = roles.stream().filter(role -> AdminPermission.grantedTo(role).contains(required))
                .collect(Collectors.toUnmodifiableSet());
        }
        if (roles.isEmpty()) {
            return List.of();
        }
        return adminNotificationRecipientQueryPort.findActiveIdsByRolesAfter(roles, afterId, size);
    }

    private static AdminPermission parseAuthority(String authority) {
        try {
            return AdminPermission.valueOf(authority);
        } catch (IllegalArgumentException exception) {
            throw new MemberException(MemberErrorCode.PARAMETER_TYPE_INVALID);
        }
    }
}
