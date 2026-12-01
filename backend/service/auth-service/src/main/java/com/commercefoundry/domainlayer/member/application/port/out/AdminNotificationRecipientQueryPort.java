package com.commercefoundry.domainlayer.member.application.port.out;

import com.commercefoundry.security.principal.MemberRole;
import java.util.List;
import java.util.Set;

/** 활성 대표 관리자(기존 ADMIN · OWNER — {@code MemberRole.OWNER_ROLES}, #236) 아이디만 읽는다. 이름 · 계정 정보 조회와 분리한다. */
public interface AdminNotificationRecipientQueryPort {

    List<Long> findActiveOwnerIdsAfter(Set<MemberRole> eligibleRoles, long afterId, int size);
}
