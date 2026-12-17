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

    /**
     * 수신 조건으로 받는 업무 조회 권한. 이 GET 은 매니저 · 스태프까지 수신자를 넓히므로, 그 밖의 권한
     * (정산 · 원가 · 보안 · 설정 · 직원 관리 · {@code *_MANAGE} 등)을 받으면 대표 전용 범위의 알림이 이 경로로 새어 나갈 수 있다.
     * 시스템 경보와 대표 전용 알림은 {@code /internal/v1/admin-notification-recipients} 만 쓴다. 목록 밖 이름은 잘못된 값과 같은 AUTH_198 이다.
     */
    static final Set<AdminPermission> ALLOWED_AUTHORITIES = Collections.unmodifiableSet(EnumSet.of(
        AdminPermission.FULFILLMENT_READ, AdminPermission.ORDER_READ, AdminPermission.CS_READ,
        AdminPermission.INVENTORY_READ, AdminPermission.CATALOG_READ, AdminPermission.REPORT_READ
    ));

    private final AdminNotificationRecipientQueryPort adminNotificationRecipientQueryPort;

    public List<Long> findIds(String authority, long afterId, int size) {
        Set<MemberRole> roles = eligibleRoles(parseAuthority(authority));
        if (roles.isEmpty()) {
            // 허용 목록 권한은 ADMIN · OWNER 가 늘 가져 현재는 오지 않는 방어 분기다. 역할표가 바뀌어도 DB 를 읽지 않는다.
            return List.of();
        }
        return adminNotificationRecipientQueryPort.findActiveIdsByRolesAfter(roles, afterId, size);
    }

    /** 요청 권한을 역할표에서 가진 운영자 역할. 고객은 운영자 역할이 아니라 늘 빠진다. 역할 순서를 고정해 질의 인자를 안정되게 한다. */
    static Set<MemberRole> eligibleRoles(AdminPermission required) {
        return Collections.unmodifiableSet(MemberRole.OPERATOR_ROLES.stream()
            .filter(role -> AdminPermission.grantedTo(role).contains(required))
            .collect(Collectors.toCollection(() -> EnumSet.noneOf(MemberRole.class))));
    }

    /** 정확한 {@code AdminPermission} 이름(대소문자 · 앞뒤 공백 · 접두사 불허)이면서 업무 조회 허용 목록 안이어야 한다. */
    private static AdminPermission parseAuthority(String authority) {
        if (authority == null) {
            throw new MemberException(MemberErrorCode.PARAMETER_REQUIRED);
        }
        AdminPermission permission;
        try {
            permission = AdminPermission.valueOf(authority);
        } catch (IllegalArgumentException exception) {
            throw new MemberException(MemberErrorCode.PARAMETER_TYPE_INVALID);
        }
        if (!ALLOWED_AUTHORITIES.contains(permission)) {
            throw new MemberException(MemberErrorCode.PARAMETER_TYPE_INVALID);
        }
        return permission;
    }
}
