package com.commercefoundry.domainlayer.settlementreconcile.adapter.in.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.job.application.exception.JobErrorCode;
import com.commercefoundry.domainlayer.job.application.exception.JobException;
import com.commercefoundry.domainlayer.settlementreconcile.adapter.in.admin.dto.request.SettlementReconcileJobsRequest;
import com.commercefoundry.domainlayer.settlementreconcile.adapter.in.admin.dto.response.SettlementReconcileJobsResponse;
import com.commercefoundry.domainlayer.settlementreconcile.application.command.SettlementReconcileRegisterCommand;
import com.commercefoundry.domainlayer.settlementreconcile.application.exception.SettlementReconcileErrorCode;
import com.commercefoundry.domainlayer.settlementreconcile.application.exception.SettlementReconcileException;
import com.commercefoundry.domainlayer.settlementreconcile.application.port.in.SettlementReconcileAdminUseCase;
import com.commercefoundry.security.audit.AdminAudited;
import com.commercefoundry.security.error.SecurityErrorCode;
import com.commercefoundry.security.principal.MemberPrincipal;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.resourceserver.ResourceServerSecurityConfigurer;
import com.commercefoundry.security.support.SecurityEnvelopeAssertions;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import java.lang.reflect.Method;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * 어드민 정산 재대사 등록 API 의 계약 (#219 PR3c) — 인가(ADMIN · OWNER 만, 대표만 정산을 바꾼다) · 본문 검증 · 오류 봉투 · 감사 선언.
 * 기간 규칙(오늘 · 90일 전)은 시계가 있어야 알 수 있어 {@code SettlementReconcileAdminFacadeTest} 가 보고, 여기서는 유스케이스가 던진 코드가 봉투로 나가는지만 본다.
 * 테스트 값은 모두 가짜다.
 */
@WebMvcTest(SettlementReconcileAdminController.class)
@Import({ResourceServerSecurityConfigurer.class, JwtVerificationPropertiesConfig.class})
class SettlementReconcileAdminControllerTest {

    private static final String PATH = "/api/v1/admin/settlement-reconcile-jobs";
    private static final String BODY = "{\"from\":\"2026-09-01\",\"to\":\"2026-11-29\"}";

    @Autowired
    private MockMvcTester mvc;

    @MockitoBean
    private SettlementReconcileAdminUseCase useCase;

    private static String bearer(MemberRole role) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue();
    }

    private MvcTestResult post(String body, MemberRole role) {
        return mvc.post().uri(PATH).header(HttpHeaders.AUTHORIZATION, bearer(role)).contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    private static SettlementReconcileJobsResponse accepted() {
        return new SettlementReconcileJobsResponse(List.of(
            new SettlementReconcileJobsResponse.Job("1002", LocalDate.of(2026, 11, 23), LocalDate.of(2026, 11, 29)),
            new SettlementReconcileJobsResponse.Job("1001", LocalDate.of(2026, 11, 16), LocalDate.of(2026, 11, 22))), 14);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = MemberRole.class, names = {"ADMIN", "OWNER"})
    @DisplayName("ADMIN · OWNER 는 202 로 받고, 요청 관리자는 토큰의 memberId 이며 날짜가 그대로 유스케이스에 닿는다 — 작업 식별자는 문자열이다")
    void ownersRegisterAndGetAccepted(MemberRole role) {
        when(useCase.register(any())).thenReturn(accepted());

        MvcTestResult result = post(BODY, role);

        assertThat(result).hasStatus(202);
        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
        assertThat(result).bodyJson().extractingPath("$.dataBody.dayCount").isEqualTo(14);
        assertThat(result).bodyJson().extractingPath("$.dataBody.jobs[0].jobId").isEqualTo("1002");
        assertThat(result).bodyJson().extractingPath("$.dataBody.jobs[0].from").isEqualTo("2026-11-23");
        assertThat(result).bodyJson().extractingPath("$.dataBody.jobs[0].to").isEqualTo("2026-11-29");
        assertThat(result).bodyJson().extractingPath("$.dataBody.jobs[1].jobId").isEqualTo("1001");
        var command = ArgumentCaptor.forClass(SettlementReconcileRegisterCommand.class);
        verify(useCase).register(command.capture());
        assertThat(command.getValue()).isEqualTo(new SettlementReconcileRegisterCommand(TestTokens.MEMBER_ID, LocalDate.of(2026, 9, 1), LocalDate.of(2026, 11, 29)));
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = MemberRole.class, names = {"MANAGER", "STAFF", "CUSTOMER"})
    @DisplayName("MANAGER · STAFF · CUSTOMER 는 SETTLEMENT_MANAGE 가 없어 유효한 본문도 403 · SECURITY_005 이고 유스케이스를 부르지 않는다")
    void othersAreForbidden(MemberRole role) {
        SecurityEnvelopeAssertions.assertEnvelope(post(BODY, role).getResponse(), SecurityErrorCode.FORBIDDEN);

        verifyNoInteractions(useCase);
    }

    @Test
    @DisplayName("토큰이 없으면 401 · SECURITY_001 이다")
    void anonymousIsUnauthorized() {
        SecurityEnvelopeAssertions.assertEnvelope(
            mvc.post().uri(PATH).contentType(MediaType.APPLICATION_JSON).content(BODY).exchange().getResponse(), SecurityErrorCode.UNAUTHORIZED);

        verifyNoInteractions(useCase);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value = {
        "{}|SETTLEMENT_RECONCILE_101",
        "{\"to\":\"2026-11-29\"}|SETTLEMENT_RECONCILE_101",
        "{\"from\":null,\"to\":\"2026-11-29\"}|SETTLEMENT_RECONCILE_101",
        "{\"from\":\"2026-09-01\"}|SETTLEMENT_RECONCILE_102",
        "{\"from\":\"2026-09-01\",\"to\":null}|SETTLEMENT_RECONCILE_102",
        "{\"from\":\"2026/09/01\",\"to\":\"2026-11-29\"}|SETTLEMENT_RECONCILE_100",
        "{\"from\":\"2026-09-01\",\"to\":\"yesterday\"}|SETTLEMENT_RECONCILE_100",
        "{\"from\":\"2026-02-30\",\"to\":\"2026-11-29\"}|SETTLEMENT_RECONCILE_100",
        "{broken|SETTLEMENT_RECONCILE_100"
    })
    @DisplayName("본문이 누락 · 형식 오류면 400 이고 필드별 코드(101 시작일 · 102 종료일) 또는 폴백 100 이다 — 유스케이스를 부르지 않는다")
    void invalidBodyIsBadRequest(String body, String code) {
        MvcTestResult result = post(body, MemberRole.ADMIN);

        assertThat(result).hasStatus(400);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        verifyNoInteractions(useCase);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({
        "PERIOD_ORDER_INVALID,400,SETTLEMENT_RECONCILE_103",
        "TO_NOT_PAST,400,SETTLEMENT_RECONCILE_104",
        "FROM_TOO_OLD,400,SETTLEMENT_RECONCILE_105",
        "DISABLED,409,SETTLEMENT_RECONCILE_001",
        "REQUEST_CONFLICT,409,SETTLEMENT_RECONCILE_002",
        "REGISTRATION_UNAVAILABLE,503,SETTLEMENT_RECONCILE_501"
    })
    @DisplayName("유스케이스가 던진 정산 재대사 오류는 코드 · 상태가 그대로 봉투로 나간다 — 꺼짐 409 · 기간 위반 400")
    void domainErrorsBecomeEnvelopes(SettlementReconcileErrorCode errorCode, int status, String code) {
        when(useCase.register(any())).thenThrow(new SettlementReconcileException(errorCode));

        MvcTestResult result = post(BODY, MemberRole.OWNER);

        assertThat(result).hasStatus(status);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
    }

    @Test
    @DisplayName("꺼짐 문구는 운영자 말이다 — 기술 용어가 없다")
    void disabledMessageIsOperatorLanguage() {
        when(useCase.register(any())).thenThrow(new SettlementReconcileException(SettlementReconcileErrorCode.DISABLED));

        MvcTestResult result = post(BODY, MemberRole.ADMIN);

        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultMessage").isEqualTo("정산 대사가 꺼져 있습니다.");
    }

    @Test
    @DisplayName("같은 묶음이 동시에 등록돼 엔진이 낸 JOB_020 은 409 · SETTLEMENT_RECONCILE_002 로, 그 밖의 엔진 오류는 503 · 501 로 번역한다")
    void jobEngineErrorsAreTranslatedByThisContextHandler() {
        when(useCase.register(any())).thenThrow(new JobException(JobErrorCode.JOB_DEDUP_CONFLICT));
        MvcTestResult conflict = post(BODY, MemberRole.ADMIN);
        assertThat(conflict).hasStatus(409);
        assertThat(conflict).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("SETTLEMENT_RECONCILE_002");

        // 같은 목을 다시 스텁한다 — when(...) 은 앞 스텁의 예외를 실제로 던지므로 doThrow 를 쓴다
        doThrow(new JobException(JobErrorCode.JOB_PAYLOAD_TOO_LARGE)).when(useCase).register(any());
        MvcTestResult unavailable = post(BODY, MemberRole.ADMIN);
        assertThat(unavailable).hasStatus(503);
        assertThat(unavailable).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("SETTLEMENT_RECONCILE_501");
    }

    @Test
    @DisplayName("감사 선언 — 등록 핸들러는 @AdminAudited(SETTLEMENT_RECONCILE_REQUEST) 를 단다")
    void registerHandlerDeclaresAudit() throws NoSuchMethodException {
        Method handler = SettlementReconcileAdminController.class.getDeclaredMethod("register", MemberPrincipal.class,
            SettlementReconcileJobsRequest.class);

        assertThat(handler.getAnnotation(AdminAudited.class)).isNotNull();
        assertThat(handler.getAnnotation(AdminAudited.class).action()).isEqualTo("SETTLEMENT_RECONCILE_REQUEST");
    }
}
