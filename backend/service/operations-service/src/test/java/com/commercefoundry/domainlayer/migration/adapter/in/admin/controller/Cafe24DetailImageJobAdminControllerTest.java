package com.commercefoundry.domainlayer.migration.adapter.in.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.response.Cafe24DetailImageApplyJobResponse;
import com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.response.Cafe24DetailImageTransferJobResponse;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.domainlayer.migration.application.port.in.Cafe24DetailImageJobAdminUseCase;
import com.commercefoundry.domainlayer.migration.domain.model.Cafe24DetailImageApplyOutcome;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.resourceserver.ResourceServerSecurityConfigurer;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@WebMvcTest(Cafe24DetailImageJobAdminController.class)
@Import({ResourceServerSecurityConfigurer.class, JwtVerificationPropertiesConfig.class})
class Cafe24DetailImageJobAdminControllerTest {

    private static final String TRANSFERS = "/api/v1/admin/jobs/cafe24-detail-image-transfers/";
    private static final String APPLICATIONS = "/api/v1/admin/jobs/cafe24-detail-image-applications/";

    @Autowired
    private MockMvcTester mvc;

    @MockitoBean
    private Cafe24DetailImageJobAdminUseCase useCase;

    /** 확인 주소를 발급받을 수 있는 역할과 같다. */
    @ParameterizedTest
    @EnumSource(value = MemberRole.class, names = {"ADMIN", "OWNER", "MANAGER"})
    void showsTheProductAndTheOutcomeWithoutCaching(MemberRole role) {
        var outcome = Cafe24DetailImageApplyOutcome.NO_NEW_REPLACEMENT;
        given(useCase.getTransferJob(42L, TestTokens.MEMBER_ID)).willReturn(new Cafe24DetailImageTransferJobResponse("42", "7301"));
        given(useCase.getApplyJob(77L, TestTokens.MEMBER_ID))
            .willReturn(new Cafe24DetailImageApplyJobResponse("77", "7301", "42", 2, outcome.toMetadata(), 0L));

        var transfer = get(role, TRANSFERS + "42");
        assertThat(transfer).hasStatus(HttpStatus.OK);
        assertThat(transfer.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
        assertThat(transfer).bodyJson().extractingPath("$.dataBody").isEqualTo(Map.of("jobId", "42", "productId", "7301"));

        var apply = get(role, APPLICATIONS + "77");
        assertThat(apply).hasStatus(HttpStatus.OK);
        assertThat(apply.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
        assertThat(apply).bodyJson().extractingPath("$.dataBody").isEqualTo(Map.of("jobId", "77", "productId", "7301", "transferJobId", "42",
            "approvedImages", 2, "replacedImages", 0,
            "outcome", Map.of("code", "NO_NEW_REPLACEMENT", "name", outcome.getDisplayName(), "description", outcome.getDescription())));
    }

    @Test
    void omitsUnknownValues() {
        given(useCase.getTransferJob(42L, TestTokens.MEMBER_ID)).willReturn(new Cafe24DetailImageTransferJobResponse("42", null));
        given(useCase.getApplyJob(77L, TestTokens.MEMBER_ID)).willReturn(new Cafe24DetailImageApplyJobResponse("77", null, null, null, null, null));

        assertThat(get(MemberRole.ADMIN, TRANSFERS + "42")).bodyJson().extractingPath("$.dataBody").isEqualTo(Map.of("jobId", "42"));
        assertThat(get(MemberRole.ADMIN, APPLICATIONS + "77")).bodyJson().extractingPath("$.dataBody").isEqualTo(Map.of("jobId", "77"));
    }

    @ParameterizedTest
    @EnumSource(value = MemberRole.class, names = {"STAFF", "CUSTOMER"})
    void rejectsActorsWithoutEveryRequiredAuthority(MemberRole role) {
        assertThat(get(role, TRANSFERS + "42")).hasStatus(HttpStatus.FORBIDDEN);
        assertThat(get(role, APPLICATIONS + "77")).hasStatus(HttpStatus.FORBIDDEN);
        verifyNoInteractions(useCase);
    }

    @ParameterizedTest
    @ValueSource(strings = {TRANSFERS, APPLICATIONS})
    void requiresATokenAndANumericId(String path) {
        assertThat(mvc.get().uri(path + "42")).hasStatus(HttpStatus.UNAUTHORIZED);

        var result = get(MemberRole.ADMIN, path + "abc");
        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("MIGRATION_198");
        verifyNoInteractions(useCase);
    }

    @ParameterizedTest
    @ValueSource(strings = {TRANSFERS, APPLICATIONS})
    void reportsAMissingJobAsNotFound(String path) {
        given(useCase.getTransferJob(anyLong(), anyLong())).willThrow(new MigrationException(MigrationErrorCode.DETAIL_IMAGE_JOB_NOT_FOUND));
        given(useCase.getApplyJob(anyLong(), anyLong())).willThrow(new MigrationException(MigrationErrorCode.DETAIL_IMAGE_JOB_NOT_FOUND));

        var result = get(MemberRole.ADMIN, path + "0");

        assertThat(result).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("MIGRATION_034");
    }

    private MvcTestResult get(MemberRole role, String path) {
        String token = TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue();
        return mvc.get().uri(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + token).exchange();
    }
}
