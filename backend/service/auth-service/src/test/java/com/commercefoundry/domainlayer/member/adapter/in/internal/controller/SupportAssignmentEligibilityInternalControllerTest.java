package com.commercefoundry.domainlayer.member.adapter.in.internal.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.member.adapter.in.internal.dto.response.SupportAssignmentEligibilityInternalResponse;
import com.commercefoundry.domainlayer.member.application.port.in.SupportAssignmentEligibilityInternalUseCase;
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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

@WebMvcTest(SupportAssignmentEligibilityInternalController.class)
@Import({InternalResourceServerConfigurer.class, InternalTokenPropertiesConfig.class, JwtVerificationPropertiesConfig.class,
    ResourceServerSecurityConfigurer.class})
class SupportAssignmentEligibilityInternalControllerTest {

    private static final String PATH = "/internal/v1/support-assignment-eligibility/7";
    private static final String AUTH = "auth-service";

    @Autowired MockMvcTester mvc;
    @MockitoBean SupportAssignmentEligibilityInternalUseCase useCase;

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void supportServiceReceivesOnlyEligibility(boolean eligible) {
        when(useCase.lookup(7L)).thenReturn(new SupportAssignmentEligibilityInternalResponse(eligible));

        var result = mvc.get().uri(PATH).header(HttpHeaders.AUTHORIZATION, TestServiceTokens.bearer("support-service", AUTH)).exchange();
        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.dataBody").isEqualTo(java.util.Map.of("eligible", eligible));
        verify(useCase).lookup(7L);
    }

    @Test
    void wrongServiceUserTokenAndAnonymousCannotLookUp() {
        var other = mvc.get().uri(PATH).header(HttpHeaders.AUTHORIZATION, TestServiceTokens.bearer("operations-service", AUTH)).exchange();
        SecurityEnvelopeAssertions.assertEnvelope(other.getResponse(), SecurityErrorCode.FORBIDDEN);

        var userToken = TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, MemberRole.OWNER).tokenValue();
        var user = mvc.get().uri(PATH).header(HttpHeaders.AUTHORIZATION, "Bearer " + userToken).exchange();
        SecurityEnvelopeAssertions.assertEnvelope(user.getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);

        SecurityEnvelopeAssertions.assertEnvelope(mvc.get().uri(PATH).exchange().getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);
        verifyNoInteractions(useCase);
    }
}
