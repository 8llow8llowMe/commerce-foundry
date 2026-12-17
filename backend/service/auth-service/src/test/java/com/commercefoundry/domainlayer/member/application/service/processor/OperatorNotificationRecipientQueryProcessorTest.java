package com.commercefoundry.domainlayer.member.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.application.port.out.AdminNotificationRecipientQueryPort;
import com.commercefoundry.security.principal.AdminPermission;
import com.commercefoundry.security.principal.MemberRole;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

class OperatorNotificationRecipientQueryProcessorTest {

    private final AdminNotificationRecipientQueryPort port = mock(AdminNotificationRecipientQueryPort.class);
    private final OperatorNotificationRecipientQueryProcessor processor = new OperatorNotificationRecipientQueryProcessor(port);

    @ParameterizedTest(name = "{0} → {1}")
    @CsvSource(delimiter = '|', value = {
        "FULFILLMENT_READ | ADMIN OWNER MANAGER STAFF",
        "ORDER_READ       | ADMIN OWNER MANAGER STAFF",
        "CS_READ          | ADMIN OWNER MANAGER STAFF",
        "CATALOG_READ     | ADMIN OWNER MANAGER STAFF",
        "INVENTORY_READ   | ADMIN OWNER MANAGER",
        "REPORT_READ      | ADMIN OWNER MANAGER"
    })
    @DisplayName("허용 목록의 업무 조회 권한은 역할표에서 가진 운영자 역할만 넘기고 afterId · size는 그대로 넘긴다")
    void mapsPermissionToGrantedOperatorRoles(String authority, String roles) {
        Set<MemberRole> expected = Arrays.stream(roles.split(" ")).map(MemberRole::valueOf)
            .collect(Collectors.toCollection(() -> EnumSet.noneOf(MemberRole.class)));
        when(port.findActiveIdsByRolesAfter(expected, 7L, 30)).thenReturn(List.of(8L, 12L));

        assertThat(processor.findIds(authority, 7L, 30)).containsExactly(8L, 12L);

        verify(port).findActiveIdsByRolesAfter(expected, 7L, 30);
    }

    @ParameterizedTest
    @EnumSource(AdminPermission.class)
    @DisplayName("모든 기능 권한은 대표 관리자를 포함하고 고객을 넣지 않으며 운영자 역할 안에서만 고른다")
    void everyPermissionStaysWithinOperatorRoles(AdminPermission permission) {
        Set<MemberRole> roles = OperatorNotificationRecipientQueryProcessor.eligibleRoles(permission);

        assertThat(roles).containsAll(MemberRole.OWNER_ROLES).doesNotContain(MemberRole.CUSTOMER);
        assertThat(MemberRole.OPERATOR_ROLES).containsAll(roles);
        assertThat(roles).allMatch(role -> AdminPermission.grantedTo(role).contains(permission));
        assertThat(MemberRole.OPERATOR_ROLES.stream().filter(role -> !roles.contains(role)))
            .noneMatch(role -> AdminPermission.grantedTo(role).contains(permission));
    }

    @Test
    @DisplayName("포트가 넘긴 역할 집합은 수정할 수 없다")
    void passesUnmodifiableRoles() {
        when(port.findActiveIdsByRolesAfter(anySet(), anyLong(), anyInt())).thenReturn(List.of());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Set<MemberRole>> captor = ArgumentCaptor.forClass(Set.class);

        assertThat(processor.findIds("REPORT_READ", 0L, 100)).isEmpty();

        verify(port).findActiveIdsByRolesAfter(captor.capture(), eq(0L), eq(100));
        assertThat(captor.getValue()).containsExactlyInAnyOrder(MemberRole.ADMIN, MemberRole.OWNER, MemberRole.MANAGER);
        assertThatThrownBy(() -> captor.getValue().add(MemberRole.STAFF)).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("허용 목록은 업무 조회 권한 여섯 개이고 각각 대표 관리자를 포함해 빈 역할 집합이 없다")
    void allowedAuthoritiesAreWorkReadPermissions() {
        assertThat(OperatorNotificationRecipientQueryProcessor.ALLOWED_AUTHORITIES).containsExactlyInAnyOrder(
            AdminPermission.FULFILLMENT_READ, AdminPermission.ORDER_READ, AdminPermission.CS_READ,
            AdminPermission.INVENTORY_READ, AdminPermission.CATALOG_READ, AdminPermission.REPORT_READ);
        assertThat(OperatorNotificationRecipientQueryProcessor.ALLOWED_AUTHORITIES)
            .allMatch(permission -> OperatorNotificationRecipientQueryProcessor.eligibleRoles(permission).containsAll(MemberRole.OWNER_ROLES));
    }

    @ParameterizedTest
    @EnumSource(value = AdminPermission.class, mode = EnumSource.Mode.EXCLUDE,
        names = {"FULFILLMENT_READ", "ORDER_READ", "CS_READ", "INVENTORY_READ", "CATALOG_READ", "REPORT_READ"})
    @DisplayName("허용 목록 밖의 정확한 기능 권한(정산 · 보안 · 설정 · 직원 · 원가 · *_MANAGE 등)은 AUTH_198이고 포트를 부르지 않는다")
    void rejectsPermissionOutsideAllowList(AdminPermission permission) {
        assertThatThrownBy(() -> processor.findIds(permission.name(), 0L, 100))
            .isInstanceOfSatisfying(MemberException.class, exception -> assertThat(exception.getErrorCode()).isEqualTo(MemberErrorCode.PARAMETER_TYPE_INVALID));
        verifyNoInteractions(port);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "fulfillment_read", "ADMIN_FULFILLMENT_READ", "FULFILLMENT_READ ", "ROLE_STAFF", "UNKNOWN"})
    @DisplayName("기능 권한 이름과 정확히 같지 않으면 AUTH_198이고 포트를 부르지 않는다")
    void rejectsInvalidAuthority(String authority) {
        assertThatThrownBy(() -> processor.findIds(authority, 0L, 100))
            .isInstanceOfSatisfying(MemberException.class, exception -> assertThat(exception.getErrorCode()).isEqualTo(MemberErrorCode.PARAMETER_TYPE_INVALID));
        verifyNoInteractions(port);
    }

    @Test
    @DisplayName("권한이 없으면 AUTH_199이고 포트를 부르지 않는다 — 대표 관리자 전체로 넓히지 않는다")
    void rejectsMissingAuthority() {
        assertThatThrownBy(() -> processor.findIds(null, 0L, 100))
            .isInstanceOfSatisfying(MemberException.class, exception -> assertThat(exception.getErrorCode()).isEqualTo(MemberErrorCode.PARAMETER_REQUIRED));
        verifyNoInteractions(port);
    }
}
