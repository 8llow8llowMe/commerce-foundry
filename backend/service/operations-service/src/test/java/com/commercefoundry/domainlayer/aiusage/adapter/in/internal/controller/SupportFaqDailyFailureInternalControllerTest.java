package com.commercefoundry.domainlayer.aiusage.adapter.in.internal.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.aiusage.adapter.in.internal.presenter.SupportFaqDailyFailurePresenter;
import com.commercefoundry.domainlayer.aiusage.application.port.out.SupportFaqFailureObservationPort;
import com.commercefoundry.domainlayer.aiusage.application.service.SupportFaqDailyFailureFacade;
import com.commercefoundry.domainlayer.aiusage.application.service.processor.SupportFaqFailureObservationProcessor;
import com.commercefoundry.domainlayer.aiusage.domain.model.SupportFaqDailyFailureObservation;
import com.commercefoundry.domainlayer.aiusage.domain.model.SupportFaqFailureObservation;
import com.commercefoundry.global.properties.AiUsageProperties;
import com.commercefoundry.security.internal.InternalTokenPropertiesConfig;
import com.commercefoundry.security.resourceserver.InternalResourceServerConfigurer;
import com.commercefoundry.security.support.TestServiceTokens;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.ObjectMapper;

@WebMvcTest(SupportFaqDailyFailureInternalController.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Import({InternalResourceServerConfigurer.class, InternalTokenPropertiesConfig.class, JwtVerificationPropertiesConfig.class,
    SupportFaqDailyFailureFacade.class, SupportFaqFailureObservationProcessor.class, SupportFaqDailyFailurePresenter.class})
class SupportFaqDailyFailureInternalControllerTest {

    private static final String PATH = "/internal/v1/ai-usage/support-faq/daily-failures";
    private static final LocalDate FROM = LocalDate.parse("2026-11-30");
    private static final LocalDate TO = LocalDate.parse("2026-12-02");
    private static final String AS_OF = "2026-12-03T04:05:06.123456Z";

    @Autowired private MockMvcTester mvc;
    @Autowired private ObjectMapper json;
    @MockitoBean private SupportFaqFailureObservationPort observation;
    @MockitoBean private AiUsageProperties properties;

    @Test
    void returnsEveryRequestedCallDayWithZerosAndTheLedgerZoneAndCutoff() throws Exception {
        budgetZone("Asia/Seoul");
        var empty = new SupportFaqFailureObservation(0, 0, 0, 0, 0, 0, 0);
        given(observation.readSupportFaqDailyFailures(FROM, TO, Instant.parse(AS_OF))).willReturn(List.of(
            new SupportFaqDailyFailureObservation(FROM, new SupportFaqFailureObservation(7, 1, 2, 3, 4, 5, 6)),
            new SupportFaqDailyFailureObservation(FROM.plusDays(1), empty)));

        var response = request(supportToken(), FROM.toString(), TO.toString(), AS_OF);

        assertThat(response).hasStatus(200).hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        var data = json.readTree(response.getResponse().getContentAsString()).path("dataBody");
        assertThat(data.propertyNames()).containsExactlyInAnyOrder("from", "to", "zone", "asOf", "days");
        assertThat(data.path("from").asString()).isEqualTo(FROM.toString());
        assertThat(data.path("to").asString()).isEqualTo(TO.toString());
        assertThat(data.path("zone").asString()).isEqualTo("Asia/Seoul");
        assertThat(Instant.parse(data.path("asOf").asString())).isEqualTo(Instant.parse(AS_OF));
        assertThat(data.path("days").size()).isEqualTo(2);
        var observed = data.path("days").get(0);
        assertThat(observed.path("calledDate").asString()).isEqualTo("2026-11-30");
        assertThat(observed.path("completedCount").asLong()).isEqualTo(7);
        assertThat(observed.path("unusableCount").asLong()).isEqualTo(1);
        assertThat(observed.path("failedCount").asLong()).isEqualTo(2);
        assertThat(observed.path("timeoutCount").asLong()).isEqualTo(3);
        assertThat(observed.path("notSentCount").asLong()).isEqualTo(4);
        assertThat(observed.path("pendingCount").asLong()).isEqualTo(5);
        assertThat(observed.path("abandonedCount").asLong()).isEqualTo(6);
        var zero = data.path("days").get(1);
        assertThat(zero.path("calledDate").asString()).isEqualTo("2026-12-01");
        for (String count : List.of("completedCount", "unusableCount", "failedCount", "timeoutCount", "pendingCount", "notSentCount",
            "abandonedCount")) {
            assertThat(zero.path(count).isNumber()).as(count).isTrue();
            assertThat(zero.path(count).asLong()).as(count).isZero();
        }
        assertThat(response.getResponse().getContentAsString()).doesNotContain("callId", "conversationId", "failureRate");
        verify(observation).readSupportFaqDailyFailures(FROM, TO, Instant.parse(AS_OF));
    }

    @Test
    void onlyAllowsSupportServiceTokensForOperations() {
        assertDenied(request(null, FROM.toString(), TO.toString(), AS_OF), 401);
        assertDenied(request(TestServiceTokens.bearer("support-service", "support-service"), FROM.toString(), TO.toString(), AS_OF), 401);
        assertDenied(request(TestServiceTokens.bearer("product-service", "operations-service"), FROM.toString(), TO.toString(), AS_OF), 403);
        verifyNoInteractions(observation);
    }

    @ParameterizedTest
    @CsvSource({
        "2026-12-02,2026-11-30,2026-12-03T00:00:00Z",
        "2026-12-02,2026-12-02,2026-12-03T00:00:00Z",
        "2026-11-30,2027-01-01,2027-01-02T00:00:00Z",
        "2026-11-30,2026-12-02,2026-12-01T14:59:59.999999Z",
        "2026-11-30,2026-12-02,+10000-01-01T00:00:00Z"
    })
    void rejectsUnsupportedOrUnfinishedWindowsBeforeAccessingTheLedger(String from, String to, String asOf) {
        budgetZone("Asia/Seoul");
        assertError(request(supportToken(), from, to, asOf), 400, "AI_USAGE_120");
        verifyNoInteractions(observation);
    }

    @Test
    void distinguishesMalformedAndMissingParameters() {
        assertError(request(supportToken(), "no-date", TO.toString(), AS_OF), 400, "AI_USAGE_198");
        assertError(request(supportToken(), FROM.toString(), TO.toString(), "no-time"), 400, "AI_USAGE_198");
        assertError(mvc.get().uri(PATH).param("from", FROM.toString()).param("to", TO.toString())
            .header(HttpHeaders.AUTHORIZATION, supportToken()).exchange(), 400, "AI_USAGE_199");
        verifyNoInteractions(observation);
    }

    @Test
    void neverTurnsALedgerFailureIntoZeroCounts() {
        budgetZone("Asia/Seoul");
        given(observation.readSupportFaqDailyFailures(FROM, TO, Instant.parse(AS_OF)))
            .willThrow(new DataAccessResourceFailureException("synthetic outage"));

        var response = request(supportToken(), FROM.toString(), TO.toString(), AS_OF);

        assertError(response, 503, "AI_USAGE_501");
        assertThat(response).bodyJson().extractingPath("$.dataBody").isNull();
    }

    private static void assertDenied(MvcTestResult response, int status) {
        assertThat(response).hasStatus(status);
        assertThat(response.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
    }

    private static void assertError(MvcTestResult response, int status, String code) {
        assertThat(response).hasStatus(status).hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        assertThat(response).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
    }

    private static String supportToken() {
        return TestServiceTokens.bearer("support-service", "operations-service");
    }

    private void budgetZone(String zone) {
        given(properties.budget()).willReturn(new AiUsageProperties.Budget(null, ZoneId.of(zone), "0.8", List.of()));
    }

    private MvcTestResult request(String token, String from, String to, String asOf) {
        var request = mvc.get().uri(PATH).param("from", from).param("to", to).param("asOf", asOf);
        if (token != null) {
            request.header(HttpHeaders.AUTHORIZATION, token);
        }
        return request.exchange();
    }
}
