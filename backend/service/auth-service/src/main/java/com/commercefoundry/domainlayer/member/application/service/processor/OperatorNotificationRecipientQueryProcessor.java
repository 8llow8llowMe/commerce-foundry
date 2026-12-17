package com.commercefoundry.domainlayer.member.application.service.processor;

import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.application.port.out.AdminNotificationRecipientQueryPort;
import com.commercefoundry.security.principal.AdminPermission;
import com.commercefoundry.security.principal.MemberRole;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 업무 할 일 알림 수신자 (#224). 운영자 역할({@code MemberRole.OPERATOR_ROLES}) 중 역할표({@code AdminPermission.grantedTo})에
 * 요청한 기능 권한이 있는 역할의 활성 계정 아이디만 읽는다. 시스템 경보 수신자({@link AdminNotificationRecipientQueryProcessor})는
 * 대표 관리자({@code OWNER_ROLES}) 안에서만 거르므로 범위가 다르다 — 그쪽 동작은 바꾸지 않는다.
 */
@Component
@RequiredArgsConstructor
public class OperatorNotificationRecipientQueryProcessor {

    private final AdminNotificationRecipientQueryPort adminNotificationRecipientQueryPort;

    public List<Long> findIds(String authority, long afterId, int size) {
        Set<MemberRole> roles = eligibleRoles(parseAuthority(authority));
        if (roles.isEmpty()) {
            // 그 권한을 가진 운영자 역할이 없으면 DB 를 읽지 않는다.
            return List.of();
        }
        return adminNotificationRecipientQueryPort.findActiveOwnerIdsAfter(roles, afterId, size);
    }

    /** 요청 권한을 역할표에서 가진 운영자 역할. 고객은 운영자 역할이 아니라 늘 빠진다. 역할 순서를 고정해 질의 인자를 안정되게 한다. */
    static Set<MemberRole> eligibleRoles(AdminPermission required) {
        return Collections.unmodifiableSet(MemberRole.OPERATOR_ROLES.stream()
            .filter(role -> AdminPermission.grantedTo(role).contains(required))
            .collect(Collectors.toCollection(() -> EnumSet.noneOf(MemberRole.class))));
    }

    /** 기존 수신자 조회와 같은 규칙 — 정확한 {@code AdminPermission} 이름만 받는다(대소문자 · 앞뒤 공백 · 접두사 불허). */
    private static AdminPermission parseAuthority(String authority) {
        if (authority == null) {
            throw new MemberException(MemberErrorCode.PARAMETER_REQUIRED);
        }
        try {
            return AdminPermission.valueOf(authority);
        } catch (IllegalArgumentException exception) {
            throw new MemberException(MemberErrorCode.PARAMETER_TYPE_INVALID);
        }
    }
}
