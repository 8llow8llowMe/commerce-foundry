package com.commercefoundry.domainlayer.migration.adapter.in.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.request.Cafe24DetailImageApplyRegisterRequest;
import com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.response.Cafe24DetailImageApplyRegisteredResponse;
import com.commercefoundry.domainlayer.migration.application.command.Cafe24DetailImageApplyRegisterCommand;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.domainlayer.migration.application.port.in.Cafe24DetailImageApplyAdminUseCase;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24DetailImageApplyRegistrationProcessor;
import com.commercefoundry.security.audit.AdminAudited;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.resourceserver.ResourceServerSecurityConfigurer;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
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

@WebMvcTest(Cafe24DetailImageApplyAdminController.class)
@Import({ResourceServerSecurityConfigurer.class, JwtVerificationPropertiesConfig.class})
class Cafe24DetailImageApplyAdminControllerTest {

    private static final String PATH = "/api/v1/admin/jobs/cafe24-detail-image-applications";
    private static final String KEY = "detail-image-request-0001";
    private static final String FIRST = "0".repeat(63) + "1";
    private static final String SECOND = "0".repeat(63) + "2";
    private static final String INPUT = body("[\"" + SECOND + "\",\"" + FIRST + "\"]");

    @Autowired
    private MockMvcTester mvc;

    @MockitoBean
    private Cafe24DetailImageApplyAdminUseCase useCase;

    @ParameterizedTest
    @EnumSource(value = MemberRole.class, names = {"ADMIN", "OWNER"})
    void acceptsWithTheJobLocationAndUsesOnlyTheAuthenticatedActor(MemberRole role) {
        given(useCase.register(any())).willReturn(new Cafe24DetailImageApplyRegisteredResponse("4611686018427387905"));

        var result = post(role, KEY, INPUT);

        assertThat(result).hasStatus(HttpStatus.ACCEPTED);
        assertThat(result.getResponse().getHeader(HttpHeaders.LOCATION)).isEqualTo("/api/v1/admin/jobs/4611686018427387905");
        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        assertThat(result).bodyJson().extractingPath("$.dataBody.jobId").isEqualTo("4611686018427387905");
        verify(useCase).register(new Cafe24DetailImageApplyRegisterCommand(TestTokens.MEMBER_ID, KEY, 42L, List.of(SECOND, FIRST)));
    }

    @ParameterizedTest
    @EnumSource(value = MemberRole.class, names = {"MANAGER", "STAFF", "CUSTOMER"})
    void rejectsActorsWithoutEveryRequiredAuthority(MemberRole role) {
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
        short                     | {"transferJobId":"42","privacyReviewed":true}  | MIGRATION_101
        detail-image-request-0001 | {"privacyReviewed":true}                       | MIGRATION_106
        detail-image-request-0001 | {"transferJobId":"0","privacyReviewed":true}   | MIGRATION_107
        detail-image-request-0001 | {"transferJobId":"42"}                         | MIGRATION_108
        detail-image-request-0001 | {"transferJobId":"42","privacyReviewed":false} | MIGRATION_108
        detail-image-request-0001 | {"transferJobId":"42","privacyReviewed":null}  | MIGRATION_108
        detail-image-request-0001 | {"transferJobId":"42","privacyReviewed":"true"} | MIGRATION_100
        detail-image-request-0001 | {"transferJobId":"42","privacyReviewed":1}     | MIGRATION_100
        detail-image-request-0001 | {"transferJobId":"abc","privacyReviewed":true} | MIGRATION_100
        """)
    void validatesTheRequestKeyTransferAndPrivacyReview(String key, String body, String code) {
        var result = post(MemberRole.ADMIN, key, body.replace("}", ",\"sourceSha256s\":[\"" + FIRST + "\"]}"));

        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        verifyNoInteractions(useCase);
    }

    /** #1994 화면이 보내는 본문이다. 목록이 없는 요청을 전부 승인으로 받으면 고르지 않은 이미지가 공개된다. */
    @Test
    void refusesTheCurrentScreenBodyWithoutASelection() {
        assertRefused("{\"transferJobId\":\"42\",\"privacyReviewed\":true}", "MIGRATION_109");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
        null                                                                 | MIGRATION_109
        []                                                                   | MIGRATION_109
        [null]                                                               | MIGRATION_111
        ["short"]                                                            | MIGRATION_111
        ["A000000000000000000000000000000000000000000000000000000000000001"] | MIGRATION_111
        "0000000000000000000000000000000000000000000000000000000000000001"   | MIGRATION_100
        {"0":"1"}                                                            | MIGRATION_100
        """, quoteCharacter = '`')
    void refusesAnUnusableSelection(String selection, String code) {
        assertRefused(body(selection), code);
    }

    @Test
    void refusesRepeatedImagesAndMoreThanATransferCanHold() {
        assertRefused(body("[\"" + FIRST + "\",\"" + FIRST + "\"]"), "MIGRATION_112");
        assertRefused(body(hashes(61)), "MIGRATION_110");

        given(useCase.register(any())).willReturn(new Cafe24DetailImageApplyRegisteredResponse("77"));
        assertThat(post(MemberRole.ADMIN, KEY, body(hashes(60)))).hasStatus(HttpStatus.ACCEPTED);
    }

    /** 틀린 원소마다 오류를 만들면 긴 목록 하나로 응답을 만드는 비용이 크게 는다. */
    @Test
    void reportsOneErrorHoweverManyImagesAreWrong() {
        for (String selection : List.of("[" + "\"\",".repeat(1_000) + "null]", "[\"short\",\"short\",null,\"\"]")) {
            var result = post(MemberRole.ADMIN, KEY, body(selection));

            assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
            assertThat(result).bodyJson().extractingPath("$.dataHeader.fieldErrors.length()").isEqualTo(1);
        }
        assertRefused(body("[" + "\"\",".repeat(1_000) + "null]"), "MIGRATION_110");
        assertRefused(body("[\"short\",\"short\"]"), "MIGRATION_111");
    }

    /**
     * 모르는 칸은 버리고 받는다. 이 목록을 모르는 이전 인스턴스도 목록을 버리고 전부 승인한다는 뜻이라, 목록을 보내는 화면은 이 서비스가 모두 바뀐 뒤에 배포한다.
     */
    @Test
    void ignoresUnknownFields() {
        given(useCase.register(any())).willReturn(new Cafe24DetailImageApplyRegisteredResponse("77"));

        assertThat(post(MemberRole.ADMIN, KEY, INPUT.replace("{", "{\"unknown\":[1],"))).hasStatus(HttpStatus.ACCEPTED);
    }

    @Test
    void hidesTheSelectionInText() {
        var request = new Cafe24DetailImageApplyRegisterRequest(42L, true, List.of(FIRST));

        assertThat(request + " " + new Cafe24DetailImageApplyRegisterCommand(1, KEY, 42, request.sourceSha256s())).doesNotContain(FIRST, KEY);
    }

    @ParameterizedTest
    @EnumSource(value = MigrationErrorCode.class, names = {
        "DETAIL_IMAGE_APPLY_REQUEST_CHANGED", "DETAIL_IMAGE_SELECTION_NOT_STAGED",
        "DETAIL_IMAGE_DISABLED", "DETAIL_IMAGE_TRANSFER_NOT_FOUND", "DETAIL_IMAGE_NOTHING_TO_APPLY", "DETAIL_IMAGE_TRANSFER_RESULT_INVALID", "DETAIL_IMAGE_APPLY_IN_PROGRESS"})
    void reportsEveryRegistrationRefusalWithItsStatus(MigrationErrorCode code) {
        given(useCase.register(any())).willThrow(new MigrationException(code));

        var result = post(MemberRole.ADMIN, KEY, INPUT);

        assertThat(result).hasStatus(code.getHttpStatus());
        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code.getCode());
    }

    @Test
    void declaresTheActionTheAuditWrites() {
        assertThat(Arrays.stream(Cafe24DetailImageApplyAdminController.class.getDeclaredMethods())
            .filter(method -> method.isAnnotationPresent(AdminAudited.class))
            .map(method -> method.getAnnotation(AdminAudited.class).action()))
            .containsExactly(Cafe24DetailImageApplyRegistrationProcessor.AUDIT_ACTION);
    }

    private void assertRefused(String body, String code) {
        var result = post(MemberRole.ADMIN, KEY, body);

        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        verifyNoInteractions(useCase);
    }

    private static String body(String selection) {
        return "{\"transferJobId\":\"42\",\"privacyReviewed\":true,\"sourceSha256s\":" + selection + "}";
    }

    private static String hashes(int count) {
        return IntStream.range(0, count).mapToObj("\"%064x\""::formatted).collect(Collectors.joining(",", "[", "]"));
    }

    private MvcTestResult post(MemberRole role, String key, String body) {
        String token = TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue();
        return mvc.post().uri(PATH).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
            .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }
}
