package com.commercefoundry.domainlayer.member.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.member.application.port.out.MemberRepositoryPort;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import com.commercefoundry.security.principal.MemberRole;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class SupportAssignmentEligibilityProcessorTest {

    private static final long ID = 5L;
    private final MemberRepositoryPort members = mock(MemberRepositoryPort.class);
    private final SupportAssignmentEligibilityProcessor processor = new SupportAssignmentEligibilityProcessor(members);

    @ParameterizedTest
    @CsvSource({"ADMIN, true", "OWNER, true", "MANAGER, true", "STAFF, false", "CUSTOMER, false"})
    void checksCurrentActiveOperatorPermission(MemberRole role, boolean eligible) {
        when(members.findById(ID)).thenReturn(Optional.of(member(role, null)));
        assertThat(processor.isEligible(ID)).isEqualTo(eligible);
    }

    @Test
    void missingAndInactiveOperatorsAreIneligible() {
        when(members.findById(ID)).thenReturn(Optional.empty(), Optional.of(member(MemberRole.MANAGER, Instant.EPOCH)));
        assertThat(processor.isEligible(ID)).isFalse();
        assertThat(processor.isEligible(ID)).isFalse();
    }

    private static Member member(MemberRole role, Instant deactivatedAt) {
        return Member.restore(ID, "example@example.invalid", "unused", "예시", null, role, 0L, deactivatedAt);
    }
}
