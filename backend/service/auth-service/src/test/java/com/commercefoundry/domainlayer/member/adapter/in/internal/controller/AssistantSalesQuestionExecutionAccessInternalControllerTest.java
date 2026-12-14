package com.commercefoundry.domainlayer.member.adapter.in.internal.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.member.adapter.in.internal.presenter.AssistantSalesQuestionExecutionAccessInternalPresenter;
import com.commercefoundry.domainlayer.member.application.port.out.MemberRepositoryPort;
import com.commercefoundry.domainlayer.member.application.service.AssistantSalesQuestionExecutionAccessInternalFacade;
import com.commercefoundry.domainlayer.member.application.service.processor.AssistantSalesQuestionExecutionAccessProcessor;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import com.commercefoundry.security.error.SecurityErrorCode;
import com.commercefoundry.security.internal.InternalTokenPropertiesConfig;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.resourceserver.InternalResourceServerConfigurer;
import com.commercefoundry.security.resourceserver.ResourceServerSecurityConfigurer;
import com.commercefoundry.security.support.SecurityEnvelopeAssertions;
import com.commercefoundry.security.support.TestServiceTokens;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

@WebMvcTest(AssistantSalesQuestionExecutionAccessInternalController.class)
@Import({InternalResourceServerConfigurer.class, InternalTokenPropertiesConfig.class, JwtVerificationPropertiesConfig.class,
    ResourceServerSecurityConfigurer.class, AssistantSalesQuestionExecutionAccessInternalFacade.class,
    AssistantSalesQuestionExecutionAccessInternalPresenter.class, AssistantSalesQuestionExecutionAccessProcessor.class})
class AssistantSalesQuestionExecutionAccessInternalControllerTest {

    private static final long MEMBER_ID = 7L;
    private static final String PATH = "/internal/v1/assistant-sales-question-execution-access/";
    private static final String AUTH = "auth-service";
    private static final String OPERATIONS = "operations-service";

    @Autowired private MockMvcTester mvc;
    @MockitoBean private MemberRepositoryPort members;

    @ParameterizedTest
    @CsvSource({"ADMIN, true", "OWNER, true", "MANAGER, true", "STAFF, false", "CUSTOMER, false"})
    void operationsReceivesOnlyTheCurrentPermissionDecision(MemberRole role, boolean allowed) {
        when(members.findById(MEMBER_ID)).thenReturn(Optional.of(member(role, null)));

        assertDecision(allowed);

        verify(members).findById(MEMBER_ID);
    }

    @Test
    void laterLookupsObserveRevocationDeactivationAndAbsence() {
        when(members.findById(MEMBER_ID)).thenReturn(
            Optional.of(member(MemberRole.MANAGER, null)),
            Optional.of(member(MemberRole.STAFF, null)),
            Optional.of(member(MemberRole.MANAGER, Instant.EPOCH)),
            Optional.empty());

        assertDecision(true);
        assertDecision(false);
        assertDecision(false);
        assertDecision(false);

        verify(members, times(4)).findById(MEMBER_ID);
    }

    @Test
    void rejectsOtherCallersBeforeReadingTheMember() {
        var other = mvc.get().uri(PATH + MEMBER_ID).header(HttpHeaders.AUTHORIZATION, TestServiceTokens.bearer("support-service", AUTH)).exchange();
        SecurityEnvelopeAssertions.assertEnvelope(other.getResponse(), SecurityErrorCode.FORBIDDEN);

        var wrongAudience = mvc.get().uri(PATH + MEMBER_ID).header(HttpHeaders.AUTHORIZATION, TestServiceTokens.bearer(OPERATIONS, "support-service"))
            .exchange();
        SecurityEnvelopeAssertions.assertEnvelope(wrongAudience.getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);

        var userToken = TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, MemberRole.OWNER).tokenValue();
        var user = mvc.get().uri(PATH + MEMBER_ID).header(HttpHeaders.AUTHORIZATION, "Bearer " + userToken).exchange();
        SecurityEnvelopeAssertions.assertEnvelope(user.getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);

        var anonymous = mvc.get().uri(PATH + MEMBER_ID).exchange();
        SecurityEnvelopeAssertions.assertEnvelope(anonymous.getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);
        verifyNoInteractions(members);
    }

    @Test
    void rejectsNonPositiveMemberIdBeforeReading() {
        var result = mvc.get().uri(PATH + "0").header(HttpHeaders.AUTHORIZATION, TestServiceTokens.bearer(OPERATIONS, AUTH)).exchange();

        assertThat(result).hasStatus(org.springframework.http.HttpStatus.BAD_REQUEST);
        verifyNoInteractions(members);
    }

    private void assertDecision(boolean allowed) {
        var result = mvc.get().uri(PATH + MEMBER_ID).header(HttpHeaders.AUTHORIZATION, TestServiceTokens.bearer(OPERATIONS, AUTH)).exchange();
        assertThat(result).hasStatusOk();
        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
        assertThat(result).bodyJson().extractingPath("$.dataBody").isEqualTo(Map.of("allowed", allowed));
    }

    private static Member member(MemberRole role, Instant deactivatedAt) {
        return Member.restore(MEMBER_ID, "example@example.invalid", "unused", "합성 운영자", null, role, 0L, deactivatedAt);
    }
}
