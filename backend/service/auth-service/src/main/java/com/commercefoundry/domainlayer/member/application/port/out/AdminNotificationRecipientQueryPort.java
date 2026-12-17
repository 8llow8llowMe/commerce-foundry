package com.commercefoundry.domainlayer.member.application.port.out;

import com.commercefoundry.security.principal.MemberRole;
import java.util.List;
import java.util.Set;

/**
 * 알림 수신자 활성 계정 아이디만 읽는다. 이름 · 계정 정보 조회와 분리한다. 역할 묶음은 호출자가 정한다 — 시스템 경보는 대표 관리자
 * ({@code MemberRole.OWNER_ROLES}, #236), 업무 할 일 알림(#224)은 기능 권한을 가진 운영자 역할이다.
 */
public interface AdminNotificationRecipientQueryPort {

    /** 역할 집합 안의 활성 운영자 아이디를 {@code afterId} 초과 숫자 오름차순으로 최대 {@code size}개 읽는다. */
    List<Long> findActiveIdsByRolesAfter(Set<MemberRole> eligibleRoles, long afterId, int size);
}
