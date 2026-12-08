package com.commercefoundry.domainlayer.salesreport.adapter.in.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.job.application.exception.JobErrorCode;
import com.commercefoundry.domainlayer.job.application.exception.JobException;
import com.commercefoundry.domainlayer.salesreport.adapter.in.admin.dto.item.SalesReportAdminItem;
import com.commercefoundry.domainlayer.salesreport.adapter.in.admin.dto.response.SalesReportAdminResponse;
import com.commercefoundry.domainlayer.salesreport.adapter.in.admin.dto.response.SalesReportObservationResponse;
import com.commercefoundry.domainlayer.salesreport.application.exception.SalesReportErrorCode;
import com.commercefoundry.domainlayer.salesreport.application.exception.SalesReportException;
import com.commercefoundry.domainlayer.salesreport.application.info.SalesReportObservationInfo.Status;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportPeriodUnit;
import com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportAdminUseCase;
import com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportObservationAdminUseCase;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReport;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import com.commercefoundry.persistence.dto.PageResponse;
import com.commercefoundry.security.error.SecurityErrorCode;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.resourceserver.ResourceServerSecurityConfigurer;
import com.commercefoundry.security.support.SecurityEnvelopeAssertions;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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
import tools.jackson.databind.json.JsonMapper;

/**
 * 어드민 매출 리포트 API 의 HTTP 계약 — 권한 · 요청한 어드민(토큰의 memberId) 전달 · 202 · 파라미터 검증 코드 · 도메인 오류 봉투 · 응답 모양.
 * 기존 어드민 컨트롤러 슬라이스({@code JobAdminControllerTest})와 같은 구성이다 — 보안 구성을 직접 import 하고 테스트 키로 서명한 실제 access 토큰을 보낸다.
 */
@WebMvcTest(SalesReportAdminController.class)
@Import({ResourceServerSecurityConfigurer.class, JwtVerificationPropertiesConfig.class})
class SalesReportAdminControllerTest {

    private static final String PATH = "/api/v1/admin/reports/sales";
    private static final String REPORT_PATH = PATH + "/4611686018427387904";
    private static final String OBSERVATION_PATH = PATH + "/scheduled-observation";
    private static final String KEY = "report-request-0001";

    @Autowired
    private MockMvcTester mvc;

    @MockitoBean
    private SalesReportAdminUseCase salesReportAdminUseCase;

    @MockitoBean
    private SalesReportObservationAdminUseCase salesReportObservationAdminUseCase;

    private static SalesReportAdminResponse.Accepted accepted() {
        return new SalesReportAdminResponse.Accepted("4611686018427387905", SalesReportPeriod.Type.WEEKLY.toMetadata(), LocalDate.of(2026, 11, 23),
            LocalDate.of(2026, 11, 29));
    }

    private static SalesReportAdminItem item() {
        return new SalesReportAdminItem("4611686018427387904", SalesReportPeriod.Type.DAILY.toMetadata(), LocalDate.of(2026, 11, 28),
            LocalDate.of(2026, 11, 28), SalesReport.Source.SCHEDULED.toMetadata(), "4611686018427387905", "v1", Instant.parse("2026-11-28T22:00:00Z"));
    }

    private static SalesReportAdminResponse detail() {
        return detail(null);
    }

    private static SalesReportAdminResponse detail(SalesReportAdminResponse.AiSummary aiSummary) {
        return new SalesReportAdminResponse("4611686018427387904", SalesReportPeriod.Type.DAILY.toMetadata(), LocalDate.of(2026, 11, 28),
            LocalDate.of(2026, 11, 28), SalesReport.Source.REQUESTED.toMetadata(), null, "v1", Instant.parse("2026-11-28T22:00:00Z"),
            List.of("카테고리는 지금 기준입니다."),
            JsonMapper.builder().build().readTree("{\"currencies\":[{\"currency\":\"KRW\",\"totals\":{\"grossAmount\":53000}}],\"missingDates\":[]}"), aiSummary);
    }

    @Test
    void detailIncludesSummaryOnlyWhenAvailable() {
        var lines = List.of("저장 집계 기준 KRW 결제 금액은 53,000원입니다.", "저장 집계 기준 KRW 순매출은 53,000원입니다.",
            "저장 집계 기준 KRW 환불 금액은 0원입니다.");
        given(salesReportAdminUseCase.getReport(4611686018427387904L))
            .willReturn(detail(), detail(new SalesReportAdminResponse.AiSummary(lines)));

        assertThat(get(REPORT_PATH, MemberRole.MANAGER)).bodyJson().doesNotHavePath("$.dataBody.aiSummary");
        MvcTestResult summarized = get(REPORT_PATH, MemberRole.MANAGER);
        assertThat(summarized).hasStatusOk();
        assertThat(summarized).bodyJson().extractingPath("$.dataBody.aiSummary.lines[0]").isEqualTo(lines.getFirst());
        assertThat(summarized).bodyJson().extractingPath("$.dataBody.result.currencies[0].totals.grossAmount").isEqualTo(53000);
        assertThat(summarized).bodyJson().doesNotHavePath("$.dataBody.result.aiSummary");
    }

    private MvcTestResult get(String uri, MemberRole role) {
        return mvc.get().uri(uri).header(HttpHeaders.AUTHORIZATION, bearer(role)).exchange();
    }

    private MvcTestResult post(String uri, MemberRole role, String requestKey) {
        if (requestKey == null) {
            return mvc.post().uri(uri).header(HttpHeaders.AUTHORIZATION, bearer(role)).exchange();
        }
        return mvc.post().uri(uri).header(HttpHeaders.AUTHORIZATION, bearer(role)).header("Idempotency-Key", requestKey).exchange();
    }

    private static String bearer(MemberRole role) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue();
    }

    private static void assertFail(MvcTestResult result, HttpStatus status, String code) {
        assertThat(result).hasStatus(status);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.success").isEqualTo(false);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
    }

    @Nested
    class ScheduledObservation {

        @ParameterizedTest
        @EnumSource(value = MemberRole.class, names = {"ADMIN", "OWNER", "MANAGER"})
        void reportReadersReceiveStatusMetadataAndStringJobIdWithoutCaching(MemberRole role) {
            LocalDate day = LocalDate.of(2026, 11, 24);
            given(salesReportObservationAdminUseCase.observe(SalesReportPeriodUnit.DAILY, day))
                .willReturn(new SalesReportObservationResponse(SalesReportPeriod.Type.DAILY.toMetadata(), day, day,
                    Status.SOURCE_UNAVAILABLE.toMetadata(), null, "4611686018427387905", day));

            MvcTestResult result = get(OBSERVATION_PATH + "?period=DAILY&date=2026-11-24", role);

            assertThat(result).hasStatusOk();
            assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
            assertThat(result).bodyJson().extractingPath("$.dataBody.periodType.code").isEqualTo("DAILY");
            assertThat(result).bodyJson().extractingPath("$.dataBody.startDate").isEqualTo("2026-11-24");
            assertThat(result).bodyJson().extractingPath("$.dataBody.endDate").isEqualTo("2026-11-24");
            assertThat(result).bodyJson().extractingPath("$.dataBody.status.code").isEqualTo("SOURCE_UNAVAILABLE");
            assertThat(result).bodyJson().extractingPath("$.dataBody.status.name").isEqualTo(Status.SOURCE_UNAVAILABLE.getDisplayName());
            assertThat(result).bodyJson().extractingPath("$.dataBody.status.description").isEqualTo(Status.SOURCE_UNAVAILABLE.getDescription());
            assertThat(result).bodyJson().extractingPath("$.dataBody.reportId").isNull();
            assertThat(result).bodyJson().extractingPath("$.dataBody.jobId").isEqualTo("4611686018427387905");
            assertThat(result).bodyJson().extractingPath("$.dataBody.sourceFailureDate").isEqualTo("2026-11-24");
            assertThat(result).bodyJson().doesNotHavePath("$.dataBody.errorMessage");
            verifyNoInteractions(salesReportAdminUseCase);
        }

        @Test
        void requiresAnAuthenticatedReportReader() {
            String path = OBSERVATION_PATH + "?period=DAILY";
            for (MemberRole role : List.of(MemberRole.STAFF, MemberRole.CUSTOMER)) {
                SecurityEnvelopeAssertions.assertEnvelope(get(path, role).getResponse(), SecurityErrorCode.FORBIDDEN);
            }
            SecurityEnvelopeAssertions.assertEnvelope(mvc.get().uri(path).exchange().getResponse(), SecurityErrorCode.UNAUTHORIZED);
            verifyNoInteractions(salesReportObservationAdminUseCase);
        }

        @ParameterizedTest
        @CsvSource(delimiter = '|', value = {"?date=2026-11-24 | 199", "?period=YEARLY | 198", "?period=DAILY&date=2026/11/24 | 198"})
        void validatesRequiredPeriodAndDateFormat(String query, String errorSuffix) {
            assertFail(get(OBSERVATION_PATH + query, MemberRole.MANAGER), HttpStatus.BAD_REQUEST, "SALES_REPORT_" + errorSuffix);
            verifyNoInteractions(salesReportObservationAdminUseCase);
        }

        @ParameterizedTest
        @ValueSource(strings = {"2026-11-24Z", "2026-11-24+09:00", "+10000-11-24", "-0001-11-24", "0000-11-24", "2026-02-30", "2026-11-2"})
        void acceptsOnlyTenCharacterCalendarDates(String date) {
            MvcTestResult result = mvc.get().uri(OBSERVATION_PATH).param("period", "DAILY").param("date", date)
                .header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.MANAGER)).exchange();

            assertFail(result, HttpStatus.BAD_REQUEST, "SALES_REPORT_198");
            verifyNoInteractions(salesReportObservationAdminUseCase);
        }

        @Test
        void passesOmittedDateAndReturnsTheExistingPeriodError() {
            given(salesReportObservationAdminUseCase.observe(SalesReportPeriodUnit.WEEKLY, null))
                .willThrow(new SalesReportException(SalesReportErrorCode.PERIOD_NOT_FINISHED));

            assertFail(get(OBSERVATION_PATH + "?period=WEEKLY", MemberRole.MANAGER), HttpStatus.BAD_REQUEST, "SALES_REPORT_002");
        }
    }

    @Nested
    @DisplayName("권한")
    class Authorization {

        @ParameterizedTest(name = "{0}")
        @EnumSource(value = MemberRole.class, names = {"ADMIN", "OWNER", "MANAGER"})
        @DisplayName("목록 · 상세는 REPORT_READ 라 ADMIN · OWNER · MANAGER 는 200 이다")
        void reportReadersMayRead(MemberRole role) {
            given(salesReportAdminUseCase.getReports(null, 0, 20)).willReturn(new PageResponse<>(List.of(), 0, 20, 0, 0));
            given(salesReportAdminUseCase.getReport(4611686018427387904L)).willReturn(detail());

            assertThat(get(PATH, role)).hasStatusOk();
            assertThat(get(REPORT_PATH, role)).hasStatusOk();
        }

        @Test
        @DisplayName("만들기 요청은 REPORT_MANAGE 라 MANAGER 는 403 · SECURITY_005 이고 유스케이스를 부르지 않는다")
        void managerMayNotRegister() {
            SecurityEnvelopeAssertions.assertEnvelope(post(PATH + "?period=DAILY", MemberRole.MANAGER, KEY).getResponse(), SecurityErrorCode.FORBIDDEN);
            verifyNoInteractions(salesReportAdminUseCase);
        }

        @Test
        @DisplayName("STAFF · CUSTOMER 는 목록 · 상세 · 만들기 모두 403 이다")
        void staffAndCustomerAreForbidden() {
            for (MemberRole role : List.of(MemberRole.STAFF, MemberRole.CUSTOMER)) {
                SecurityEnvelopeAssertions.assertEnvelope(get(PATH, role).getResponse(), SecurityErrorCode.FORBIDDEN);
                SecurityEnvelopeAssertions.assertEnvelope(get(REPORT_PATH, role).getResponse(), SecurityErrorCode.FORBIDDEN);
                SecurityEnvelopeAssertions.assertEnvelope(post(PATH + "?period=DAILY", role, KEY).getResponse(), SecurityErrorCode.FORBIDDEN);
            }
            verifyNoInteractions(salesReportAdminUseCase);
        }

        @Test
        @DisplayName("토큰이 없으면 목록 · 상세 · 만들기 모두 401 · SECURITY_001 이다")
        void anonymousIsUnauthorized() {
            SecurityEnvelopeAssertions.assertEnvelope(mvc.get().uri(PATH).exchange().getResponse(), SecurityErrorCode.UNAUTHORIZED);
            SecurityEnvelopeAssertions.assertEnvelope(mvc.get().uri(REPORT_PATH).exchange().getResponse(), SecurityErrorCode.UNAUTHORIZED);
            SecurityEnvelopeAssertions.assertEnvelope(mvc.post().uri(PATH + "?period=DAILY").header("Idempotency-Key", KEY).exchange().getResponse(),
                SecurityErrorCode.UNAUTHORIZED);
            verifyNoInteractions(salesReportAdminUseCase);
        }
    }

    @Nested
    @DisplayName("만들기 요청")
    class Register {

        @Test
        @DisplayName("202 · no-store 이고 작업 아이디 · 확정한 기간을 돌려준다. 요청자는 토큰의 memberId 다")
        void accepts() {
            given(salesReportAdminUseCase.register(TestTokens.MEMBER_ID, KEY, SalesReportPeriodUnit.WEEKLY, null)).willReturn(accepted());

            MvcTestResult result = post(PATH + "?period=WEEKLY", MemberRole.OWNER, KEY);

            assertThat(result).hasStatus(HttpStatus.ACCEPTED);
            assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
            assertThat(result).bodyJson().extractingPath("$.dataBody.jobId").isEqualTo("4611686018427387905");
            assertThat(result).bodyJson().extractingPath("$.dataBody.periodType.code").isEqualTo("WEEKLY");
            assertThat(result).bodyJson().extractingPath("$.dataBody.startDate").isEqualTo("2026-11-23");
            verify(salesReportAdminUseCase).register(TestTokens.MEMBER_ID, KEY, SalesReportPeriodUnit.WEEKLY, null);
        }

        @Test
        @DisplayName("date 를 주면 그 날짜를 넘긴다")
        void passesDate() {
            given(salesReportAdminUseCase.register(TestTokens.MEMBER_ID, KEY, SalesReportPeriodUnit.MONTHLY, LocalDate.of(2026, 10, 15))).willReturn(accepted());

            assertThat(post(PATH + "?period=MONTHLY&date=2026-10-15", MemberRole.ADMIN, KEY)).hasStatus(HttpStatus.ACCEPTED);
            verify(salesReportAdminUseCase).register(TestTokens.MEMBER_ID, KEY, SalesReportPeriodUnit.MONTHLY, LocalDate.of(2026, 10, 15));
        }

        @ParameterizedTest(name = "{0} → {1}")
        @CsvSource(delimiter = '|', value = {
            "?period=YEARLY | SALES_REPORT_198",
            "?period=weekly | SALES_REPORT_198",
            "?period=DAILY&date=2026/11/18 | SALES_REPORT_198",
            "?period=DAILY&date=2026-13-01 | SALES_REPORT_198",
            "'' | SALES_REPORT_199"
        })
        @DisplayName("잘못된 period · date 와 빠진 period 는 400 이고 유스케이스를 부르지 않는다")
        void invalidParameters(String query, String code) {
            assertFail(post(PATH + query, MemberRole.OWNER, KEY), HttpStatus.BAD_REQUEST, code);
            verifyNoInteractions(salesReportAdminUseCase);
        }

        @Test
        @DisplayName("Idempotency-Key 가 없으면 199, 형식이 틀리면 103 이다")
        void requestKeyIsRequired() {
            assertFail(post(PATH + "?period=DAILY", MemberRole.OWNER, null), HttpStatus.BAD_REQUEST, "SALES_REPORT_199");
            assertFail(post(PATH + "?period=DAILY", MemberRole.OWNER, "short"), HttpStatus.BAD_REQUEST, "SALES_REPORT_103");
            assertFail(post(PATH + "?period=DAILY", MemberRole.OWNER, "-starts-with-hyphen-0001"), HttpStatus.BAD_REQUEST, "SALES_REPORT_103");
            verifyNoInteractions(salesReportAdminUseCase);
        }

        @Test
        @DisplayName("끝나지 않은 기간 400 · 같은 키 다른 기간 409 · 기능 꺼짐 503 · 동시 등록 경합 409 를 봉투로 답한다")
        void domainErrors() {
            // 앞 스텁이 던지므로 다시 스텁할 때는 willThrow(...).given(mock) 형식이다 — given(mock.register(...)) 는 스텁 중에 앞 예외가 터진다
            willThrow(new SalesReportException(SalesReportErrorCode.PERIOD_NOT_FINISHED)).given(salesReportAdminUseCase).register(anyLong(), anyString(), any(), any());
            assertFail(post(PATH + "?period=DAILY&date=2026-11-30", MemberRole.OWNER, KEY), HttpStatus.BAD_REQUEST, "SALES_REPORT_002");

            willThrow(new SalesReportException(SalesReportErrorCode.REQUEST_KEY_CONFLICT)).given(salesReportAdminUseCase).register(anyLong(), anyString(), any(), any());
            assertFail(post(PATH + "?period=DAILY", MemberRole.OWNER, KEY), HttpStatus.CONFLICT, "SALES_REPORT_003");

            willThrow(new SalesReportException(SalesReportErrorCode.DISABLED)).given(salesReportAdminUseCase).register(anyLong(), anyString(), any(), any());
            assertFail(post(PATH + "?period=DAILY", MemberRole.OWNER, KEY), HttpStatus.SERVICE_UNAVAILABLE, "SALES_REPORT_501");

            willThrow(new JobException(JobErrorCode.JOB_DEDUP_CONFLICT)).given(salesReportAdminUseCase).register(anyLong(), anyString(), any(), any());
            assertFail(post(PATH + "?period=DAILY", MemberRole.OWNER, KEY), HttpStatus.CONFLICT, "SALES_REPORT_004");
        }
    }

    @Nested
    @DisplayName("목록 · 상세")
    class Read {

        @Test
        @DisplayName("목록은 기본 전체 · page 0 · size 20 이고 아이디는 문자열, 단위 · 생성 방식은 {code, name, description} 이다")
        void lists() {
            given(salesReportAdminUseCase.getReports(SalesReportPeriodUnit.DAILY, 1, 5)).willReturn(new PageResponse<>(List.of(item()), 1, 5, 6, 2));

            MvcTestResult result = get(PATH + "?periodType=DAILY&page=1&size=5", MemberRole.MANAGER);

            assertThat(result).hasStatusOk();
            assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].reportId").isEqualTo("4611686018427387904");
            assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].source.code").isEqualTo("SCHEDULED");
            assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].periodType.name").isEqualTo("일간");
            assertThat(result).bodyJson().extractingPath("$.dataBody.totalElements").isEqualTo(6);
            verify(salesReportAdminUseCase).getReports(SalesReportPeriodUnit.DAILY, 1, 5);
        }

        @Test
        @DisplayName("상세는 저장한 리포트 내용과 안내 문구를 그대로 싣는다")
        void detailCarriesResult() {
            given(salesReportAdminUseCase.getReport(4611686018427387904L)).willReturn(detail());

            MvcTestResult result = get(REPORT_PATH, MemberRole.ADMIN);

            assertThat(result).hasStatusOk();
            assertThat(result).bodyJson().extractingPath("$.dataBody.result.currencies[0].currency").isEqualTo("KRW");
            assertThat(result).bodyJson().extractingPath("$.dataBody.result.currencies[0].totals.grossAmount").isEqualTo(53000);
            assertThat(result).bodyJson().extractingPath("$.dataBody.notices[0]").isEqualTo("카테고리는 지금 기준입니다.");
            assertThat(result).bodyJson().extractingPath("$.dataBody.jobId").isNull();
        }

        @Test
        @DisplayName("없는 리포트는 404 · SALES_REPORT_001 이다")
        void notFound() {
            given(salesReportAdminUseCase.getReport(4611686018427387904L)).willThrow(new SalesReportException(SalesReportErrorCode.NOT_FOUND_REPORT));

            assertFail(get(REPORT_PATH, MemberRole.ADMIN), HttpStatus.NOT_FOUND, "SALES_REPORT_001");
        }

        @ParameterizedTest(name = "{0} → {1}")
        @CsvSource(delimiter = '|', value = {
            "?page=-1 | SALES_REPORT_101",
            "?size=0 | SALES_REPORT_102",
            "?size=101 | SALES_REPORT_102",
            "?periodType=YEARLY | SALES_REPORT_198",
            "/0 | SALES_REPORT_104",
            "/abc | SALES_REPORT_198"
        })
        @DisplayName("목록 · 상세 파라미터 검증 코드 — 유스케이스를 부르지 않는다")
        void invalid(String suffix, String code) {
            assertFail(get(PATH + suffix, MemberRole.ADMIN), HttpStatus.BAD_REQUEST, code);
            verifyNoInteractions(salesReportAdminUseCase);
        }
    }

    @Test
    @DisplayName("목록 유스케이스 인자는 그대로 넘긴다 (전체 조회)")
    void listDefaultsAreForwarded() {
        given(salesReportAdminUseCase.getReports(any(), anyInt(), anyInt())).willReturn(new PageResponse<>(List.of(), 0, 20, 0, 0));

        assertThat(get(PATH, MemberRole.OWNER)).hasStatusOk();
        verify(salesReportAdminUseCase).getReports(null, 0, 20);
    }
}
