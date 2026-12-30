package com.commercefoundry.domainlayer.migration.adapter.in.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.response.Cafe24DetailImageReviewResponse;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.domainlayer.migration.application.port.in.Cafe24DetailImageReviewAdminUseCase;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24DetailImageReviewProcessor;
import com.commercefoundry.security.audit.AdminAudited;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.resourceserver.ResourceServerSecurityConfigurer;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@WebMvcTest(Cafe24DetailImageReviewAdminController.class)
@Import({ResourceServerSecurityConfigurer.class, JwtVerificationPropertiesConfig.class})
class Cafe24DetailImageReviewAdminControllerTest {

    private static final String URL = "https://staging.example.com/synthetic-signed-image";

    @Autowired
    private MockMvcTester mvc;

    @MockitoBean
    private Cafe24DetailImageReviewAdminUseCase useCase;

    /** 취득 결과 파일을 내려받을 수 있는 역할과 같다. */
    @ParameterizedTest
    @EnumSource(value = MemberRole.class, names = {"ADMIN", "OWNER", "MANAGER"})
    void issuesUrlsWithoutCachingAndUsesOnlyTheAuthenticatedActor(MemberRole role) {
        long transferJobId = 4611686018427387905L;
        given(useCase.issueViews(transferJobId, TestTokens.MEMBER_ID)).willReturn(new Cafe24DetailImageReviewResponse(Long.toString(transferJobId),
            Instant.parse("2026-12-03T03:01:00Z"), List.of(new Cafe24DetailImageReviewResponse.Image("0".repeat(64), "image/png", URL))));

        var result = post(role, Long.toString(transferJobId));

        assertThat(result).hasStatus(HttpStatus.OK);
        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
        assertThat(result).bodyJson().extractingPath("$.dataBody").isEqualTo(Map.of("transferJobId", "4611686018427387905",
            "expiresAt", "2026-12-03T03:01:00Z", "images", List.of(Map.of("sourceSha256", "0".repeat(64), "contentType", "image/png", "url", URL))));
        verify(useCase).issueViews(transferJobId, TestTokens.MEMBER_ID);
    }

    @ParameterizedTest
    @EnumSource(value = MemberRole.class, names = {"STAFF", "CUSTOMER"})
    void rejectsActorsWithoutEveryRequiredAuthority(MemberRole role) {
        assertThat(post(role, "42")).hasStatus(HttpStatus.FORBIDDEN);
        verifyNoInteractions(useCase);
    }

    @Test
    void requiresAToken() {
        assertThat(mvc.post().uri(path("42"))).hasStatus(HttpStatus.UNAUTHORIZED);
        verifyNoInteractions(useCase);
    }

    @ParameterizedTest
    @CsvSource({"0, MIGRATION_107", "-1, MIGRATION_107", "abc, MIGRATION_198", "99999999999999999999, MIGRATION_198"})
    void validatesTheTransferJobId(String transferJobId, String code) {
        var result = post(MemberRole.ADMIN, transferJobId);

        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.fieldErrors[0].field").isEqualTo("transferJobId");
        verifyNoInteractions(useCase);
    }

    @ParameterizedTest
    @CsvSource({"DETAIL_IMAGE_DISABLED, 409, MIGRATION_017", "DETAIL_IMAGE_TRANSFER_NOT_FOUND, 404, MIGRATION_021", "DETAIL_IMAGE_NOTHING_TO_APPLY, 409, MIGRATION_022",
        "DETAIL_IMAGE_TRANSFER_RESULT_INVALID, 409, MIGRATION_023", "DETAIL_IMAGE_STAGING_EXPIRED, 410, MIGRATION_030",
        "DETAIL_IMAGE_VIEW_UNAVAILABLE, 503, MIGRATION_514"})
    void reportsEveryRefusalWithItsStatus(MigrationErrorCode error, int status, String code) {
        given(useCase.issueViews(anyLong(), anyLong())).willThrow(new MigrationException(error));

        var result = post(MemberRole.ADMIN, "42");

        assertThat(result).hasStatus(status);
        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
    }

    @Test
    void declaresTheActionTheAuditWrites() {
        assertThat(Arrays.stream(Cafe24DetailImageReviewAdminController.class.getDeclaredMethods())
            .filter(method -> method.isAnnotationPresent(AdminAudited.class))
            .map(method -> method.getAnnotation(AdminAudited.class).action()))
            .containsExactly(Cafe24DetailImageReviewProcessor.AUDIT_ACTION);
    }

    private MvcTestResult post(MemberRole role, String transferJobId) {
        String token = TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue();
        return mvc.post().uri(path(transferJobId)).header(HttpHeaders.AUTHORIZATION, "Bearer " + token).exchange();
    }

    private static String path(String transferJobId) {
        return "/api/v1/admin/jobs/cafe24-detail-image-transfers/" + transferJobId + "/image-views";
    }
}
