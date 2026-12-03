package com.commercefoundry.domainlayer.migration.adapter.in.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.response.Cafe24PreflightRegisteredResponse;
import com.commercefoundry.domainlayer.migration.application.command.Cafe24PreflightRegisterCommand;
import com.commercefoundry.domainlayer.migration.application.port.in.Cafe24PreflightAdminUseCase;
import com.commercefoundry.domainlayer.migration.domain.model.Cafe24PreflightEncoding;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.resourceserver.ResourceServerSecurityConfigurer;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@WebMvcTest(Cafe24PreflightAdminController.class)
@Import({ResourceServerSecurityConfigurer.class, JwtVerificationPropertiesConfig.class})
class Cafe24PreflightAdminControllerTest {

    private static final String PATH = "/api/v1/admin/jobs/cafe24-product-preflights";
    private static final String SOURCE_ID = "018f02ec-2f00-7000-8000-000000000001";
    private static final String KEY = "migration-request-0001";
    private static final String INPUT = """
        {"sourceId":"018f02ec-2f00-7000-8000-000000000001","encoding":"UTF_8"}
        """;

    @Autowired
    private MockMvcTester mvc;

    @MockitoBean
    private Cafe24PreflightAdminUseCase useCase;

    @ParameterizedTest
    @EnumSource(value = MemberRole.class, names = {"ADMIN", "OWNER"})
    void acceptsAndUsesOnlyTheAuthenticatedActor(MemberRole role) {
        given(useCase.register(any())).willReturn(new Cafe24PreflightRegisteredResponse("4611686018427387905"));

        var result = post(role, KEY, INPUT);

        assertThat(result).hasStatus(HttpStatus.ACCEPTED);
        assertThat(result.getResponse().getHeader(HttpHeaders.LOCATION)).isEqualTo("/api/v1/admin/jobs/4611686018427387905");
        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        assertThat(result).bodyJson().extractingPath("$.dataBody.jobId").isEqualTo("4611686018427387905");
        verify(useCase).register(new Cafe24PreflightRegisterCommand(TestTokens.MEMBER_ID, KEY, SOURCE_ID, Cafe24PreflightEncoding.UTF_8));
    }

    @ParameterizedTest
    @EnumSource(value = MemberRole.class, names = {"MANAGER", "STAFF", "CUSTOMER"})
    void rejectsActorsWithoutBothRequiredAuthorities(MemberRole role) {
        assertThat(post(role, KEY, INPUT)).hasStatus(HttpStatus.FORBIDDEN);
        verifyNoInteractions(useCase);
    }

    @Test
    void rejectsInvalidRequestKeyAndUnknownEncoding() {
        var keyError = post(MemberRole.ADMIN, "short", INPUT);
        assertThat(keyError).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(keyError).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("MIGRATION_101");

        var encodingError = post(MemberRole.ADMIN, KEY, INPUT.replace("UTF_8", "unknown-encoding"));
        assertThat(encodingError).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(encodingError).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("MIGRATION_100");
        assertThat(new String(encodingError.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8)).doesNotContain("unknown-encoding");
        verifyNoInteractions(useCase);
    }

    private MvcTestResult post(MemberRole role, String key, String body) {
        String token = TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue();
        return mvc.post().uri(PATH).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
            .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }
}
