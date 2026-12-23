package com.commercefoundry.domainlayer.migration.adapter.in.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.response.Cafe24DetailImageTransferRegisteredResponse;
import com.commercefoundry.domainlayer.migration.application.command.Cafe24DetailImageTransferRegisterCommand;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.domainlayer.migration.application.port.in.Cafe24DetailImageTransferAdminUseCase;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24DetailImageTransferRegistrationProcessor;
import com.commercefoundry.security.audit.AdminAudited;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.resourceserver.ResourceServerSecurityConfigurer;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import java.time.Instant;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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

@WebMvcTest(Cafe24DetailImageTransferAdminController.class)
@Import({ResourceServerSecurityConfigurer.class, JwtVerificationPropertiesConfig.class})
class Cafe24DetailImageTransferAdminControllerTest {

    private static final String PATH = "/api/v1/admin/jobs/cafe24-detail-image-transfers";
    private static final String KEY = "detail-image-request-0001";
    private static final String INPUT = "{\"productId\":\"7301\"}";

    @Autowired
    private MockMvcTester mvc;

    @MockitoBean
    private Cafe24DetailImageTransferAdminUseCase useCase;

    @ParameterizedTest
    @EnumSource(value = MemberRole.class, names = {"ADMIN", "OWNER"})
    void acceptsWithTheJobLocationAndUsesOnlyTheAuthenticatedActor(MemberRole role) {
        given(useCase.register(any())).willReturn(new Cafe24DetailImageTransferRegisteredResponse("4611686018427387905"));

        var result = post(role, KEY, INPUT);

        assertThat(result).hasStatus(HttpStatus.ACCEPTED);
        assertThat(result.getResponse().getHeader(HttpHeaders.LOCATION)).isEqualTo("/api/v1/admin/jobs/4611686018427387905");
        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        assertThat(result).bodyJson().extractingPath("$.dataBody.jobId").isEqualTo("4611686018427387905");
        verify(useCase).register(new Cafe24DetailImageTransferRegisterCommand(TestTokens.MEMBER_ID, KEY, 7301L));
    }

    @ParameterizedTest
    @EnumSource(value = MemberRole.class, names = {"MANAGER", "STAFF", "CUSTOMER"})
    void rejectsActorsWithoutBothRequiredAuthorities(MemberRole role) {
        assertThat(post(role, KEY, INPUT)).hasStatus(HttpStatus.FORBIDDEN);
        verifyNoInteractions(useCase);
    }

    @Test
    void requiresAToken() {
        assertThat(mvc.post().uri(PATH).header("Idempotency-Key", KEY).contentType(MediaType.APPLICATION_JSON).content(INPUT))
            .hasStatus(HttpStatus.UNAUTHORIZED);
        verifyNoInteractions(useCase);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
        short                     | {"productId":"7301"} | MIGRATION_101
        detail-image-request-0001 | {}                   | MIGRATION_104
        detail-image-request-0001 | {"productId":"0"}    | MIGRATION_105
        detail-image-request-0001 | {"productId":"abc"}  | MIGRATION_100
        """)
    void validatesTheRequestKeyAndProductId(String key, String body, String code) {
        var result = post(MemberRole.ADMIN, key, body);

        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        verifyNoInteractions(useCase);
    }

    @ParameterizedTest
    @EnumSource(value = MigrationErrorCode.class, names = {"DETAIL_IMAGE_DISABLED", "DETAIL_IMAGE_TRANSFER_IN_PROGRESS"})
    void reportsDisabledAndAnotherActiveRequestAsConflict(MigrationErrorCode code) {
        given(useCase.register(any())).willThrow(new MigrationException(code));

        var result = post(MemberRole.ADMIN, KEY, INPUT);

        assertThat(result).hasStatus(HttpStatus.CONFLICT);
        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code.getCode());
    }

    @Test
    void declaresTheActionTheAuditWrites() {
        assertThat(Arrays.stream(Cafe24DetailImageTransferAdminController.class.getDeclaredMethods())
            .filter(method -> method.isAnnotationPresent(AdminAudited.class))
            .map(method -> method.getAnnotation(AdminAudited.class).action()))
            .containsExactly(Cafe24DetailImageTransferRegistrationProcessor.AUDIT_ACTION);
    }

    private MvcTestResult post(MemberRole role, String key, String body) {
        String token = TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue();
        return mvc.post().uri(PATH).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
            .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }
}
