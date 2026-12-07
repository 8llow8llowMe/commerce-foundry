package com.commercefoundry.domainlayer.aiusage.adapter.in.internal.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.aiusage.adapter.in.internal.presenter.SupportFaqDailyUsagePresenter;
import com.commercefoundry.domainlayer.aiusage.application.port.out.AiUsageDailyCostQueryPort;
import com.commercefoundry.domainlayer.aiusage.application.port.out.query.AiUsageDailyCostQueryResult;
import com.commercefoundry.domainlayer.aiusage.application.service.SupportFaqDailyUsageFacade;
import com.commercefoundry.domainlayer.aiusage.application.service.processor.SupportFaqDailyUsageProcessor;
import com.commercefoundry.domainlayer.aiusage.domain.model.AiTokenUsage;
import com.commercefoundry.global.properties.AiUsageProperties;
import com.commercefoundry.security.internal.InternalTokenPropertiesConfig;
import com.commercefoundry.security.resourceserver.InternalResourceServerConfigurer;
import com.commercefoundry.security.support.TestServiceTokens;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.ObjectMapper;

@WebMvcTest(SupportFaqDailyUsageInternalController.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Import({InternalResourceServerConfigurer.class, InternalTokenPropertiesConfig.class, JwtVerificationPropertiesConfig.class,
    SupportFaqDailyUsageFacade.class, SupportFaqDailyUsageProcessor.class, SupportFaqDailyUsagePresenter.class})
class SupportFaqDailyUsageInternalControllerTest {

    private static final String PATH = "/internal/v1/ai-usage/support-faq/daily-costs";
    private static final String FROM = "2026-11-30";
    private static final String TO = "2026-12-02";
    private static final String AS_OF = "2026-12-01T00:00:00.000000100Z";

    @Autowired private MockMvcTester mvc;
    @Autowired private ObjectMapper json;
    @MockitoBean private AiUsageDailyCostQueryPort dailyCost;
    @MockitoBean private AiUsageProperties properties;

    @Test
    void returnsOnlyObservedLedgerGroupsWithTheWindowZoneAndCutoff() throws Exception {
        budgetZone("Asia/Seoul");
        LocalDate firstDay = LocalDate.parse(FROM);
        var settled = new AiUsageDailyCostQueryResult(firstDay, "support-faq", null, "model-a", "USD",
            null, 0L, null, null, null);
        var measured = new AiUsageDailyCostQueryResult(firstDay.plusDays(1), "support-faq", "openai", "model-b", "USD",
            new AiTokenUsage(8, 3, 2, 9), 21L, 17L, 4L, 6L);
        given(dailyCost.readSupportFaq(firstDay, LocalDate.parse(TO), Instant.parse(AS_OF))).willReturn(List.of(settled, measured));

        var response = request(supportToken(), FROM, TO, AS_OF);

        assertThat(response).hasStatus(200).hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        var data = json.readTree(response.getResponse().getContentAsString()).path("dataBody");
        assertThat(data.path("from").asString()).isEqualTo(FROM);
        assertThat(data.path("to").asString()).isEqualTo(TO);
        assertThat(data.path("zone").asString()).isEqualTo("Asia/Seoul");
        assertThat(Instant.parse(data.path("asOf").asString())).isEqualTo(Instant.parse(AS_OF));
        assertThat(data.path("groups").size()).isEqualTo(2);
        var zero = data.path("groups").get(0);
        assertThat(zero.path("calledDate").asString()).isEqualTo(FROM);
        assertThat(zero.path("feature").asString()).isEqualTo("support-faq");
        assertThat(zero.path("provider").isNull()).isTrue();
        assertThat(zero.path("model").asString()).isEqualTo("model-a");
        assertThat(zero.path("costCurrency").asString()).isEqualTo("USD");
        assertThat(zero.path("settledCostMicros").asLong()).isZero();
        for (String missing : List.of("measuredTokens", "measuredCostMicros", "estimatedSettledCostMicros", "pendingEstimateMicros")) {
            assertThat(zero.path(missing).isNull()).isTrue();
        }
        var observed = data.path("groups").get(1);
        assertThat(observed.path("calledDate").asString()).isEqualTo("2026-12-01");
        assertThat(observed.path("provider").asString()).isEqualTo("openai");
        assertThat(observed.path("model").asString()).isEqualTo("model-b");
        assertThat(observed.path("settledCostMicros").asLong()).isEqualTo(21);
        assertThat(observed.path("measuredCostMicros").asLong()).isEqualTo(17);
        assertThat(observed.path("estimatedSettledCostMicros").asLong()).isEqualTo(4);
        assertThat(observed.path("pendingEstimateMicros").asLong()).isEqualTo(6);
        var tokens = observed.path("measuredTokens");
        assertThat(tokens.path("inputTokens").asLong()).isEqualTo(8);
        assertThat(tokens.path("outputTokens").asLong()).isEqualTo(3);
        assertThat(tokens.path("cacheCreationInputTokens").asLong()).isEqualTo(2);
        assertThat(tokens.path("cacheReadInputTokens").asLong()).isEqualTo(9);
        assertThat(response.getResponse().getContentAsString()).doesNotContain("callId", "conversationId", "monthlyBudget");
    }

    @Test
    void keepsAnUnobservedRangeEmptyAndReportsTheActualLedgerZone() {
        budgetZone("America/New_York");
        String to = "2026-12-31";
        given(dailyCost.readSupportFaq(LocalDate.parse(FROM), LocalDate.parse(to), Instant.parse(AS_OF))).willReturn(List.of());

        var response = request(supportToken(), FROM, to, AS_OF);

        assertThat(response).hasStatus(200);
        assertThat(response).bodyJson().extractingPath("$.dataBody.zone").isEqualTo("America/New_York");
        assertThat(response).bodyJson().extractingPath("$.dataBody.groups").asArray().isEmpty();
    }

    @Test
    void onlyAllowsSupportServiceTokensForOperations() {
        assertDenied(request(null, FROM, TO, AS_OF), 401);
        assertDenied(request(TestServiceTokens.bearer("support-service", "support-service"), FROM, TO, AS_OF), 401);
        assertDenied(request(TestServiceTokens.bearer("product-service", "operations-service"), FROM, TO, AS_OF), 403);
        verifyNoInteractions(dailyCost);
    }

    @ParameterizedTest
    @CsvSource({
        "2026-12-02,2026-11-30,2026-12-01T00:00:00Z",
        "2026-12-02,2026-12-02,2026-12-01T00:00:00Z",
        "2026-11-30,2027-01-01,2026-12-01T00:00:00Z",
        "0000-12-31,0001-01-01,2026-12-01T00:00:00Z",
        "2026-11-30,2026-12-02,0000-12-31T23:59:59Z",
        "2026-11-30,2026-12-02,+10000-01-01T00:00:00Z"
    })
    void rejectsUnsupportedWindowsBeforeAccessingTheLedger(String from, String to, String asOf) {
        assertError(request(supportToken(), from, to, asOf), 400, "AI_USAGE_120");
        verifyNoInteractions(dailyCost);
    }

    @Test
    void distinguishesMalformedAndMissingParameters() {
        assertError(request(supportToken(), "no-date", TO, AS_OF), 400, "AI_USAGE_198");
        assertError(request(supportToken(), FROM, TO, "no-time"), 400, "AI_USAGE_198");
        assertError(mvc.get().uri(PATH).param("from", FROM).param("to", TO)
            .header(HttpHeaders.AUTHORIZATION, supportToken()).exchange(), 400, "AI_USAGE_199");
        verifyNoInteractions(dailyCost);
    }

    @Test
    void neverTreatsAReadFailureAsAnUnobservedDay() {
        budgetZone("Asia/Seoul");
        given(dailyCost.readSupportFaq(LocalDate.parse(FROM), LocalDate.parse(TO), Instant.parse(AS_OF)))
            .willThrow(new DataAccessResourceFailureException("synthetic outage"));

        assertError(request(supportToken(), FROM, TO, AS_OF), 503, "AI_USAGE_501");
    }

    @Test
    void onlySupportCanReadTheBatchAndTheResponseEchoesEachCutoff() throws Exception {
        var from = LocalDate.parse(FROM);
        var to = LocalDate.parse(TO);
        var first = Instant.parse(AS_OF);
        var second = Instant.parse("2026-12-03T00:00:00Z");
        var query = """
            {"days":[{"calledDate":"2026-12-02","asOf":"2026-12-03T00:00:00Z"},
                     {"calledDate":"2026-11-30","asOf":"%s"}]}
            """.formatted(AS_OF);
        assertDenied(batch(null, query), 401);
        assertDenied(batch(TestServiceTokens.bearer("product-service", "operations-service"), query), 403);
        verifyNoInteractions(dailyCost);

        budgetZone("Asia/Seoul");
        given(dailyCost.readSupportFaqByDay(Map.of(from, first, to, second))).willReturn(List.of());
        var response = batch(supportToken(), query);

        assertThat(response).hasStatusOk().hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        var body = json.readTree(response.getResponse().getContentAsString()).path("dataBody");
        assertThat(body.path("zone").asString()).isEqualTo("Asia/Seoul");
        assertThat(body.path("groups").size()).isZero();
        assertThat(body.path("days").get(0).path("calledDate").asString()).isEqualTo(FROM);
        assertThat(Instant.parse(body.path("days").get(0).path("asOf").asString())).isEqualTo(first);
        assertThat(Instant.parse(body.path("days").get(1).path("asOf").asString())).isEqualTo(second);
    }

    @Test
    void rejectsEmptyDuplicateAndOutOfWindowBatchesBeforeReadingTheLedger() {
        String day = """
            {"calledDate":"2026-11-30","asOf":"2026-12-01T00:00:00Z"}
            """;
        assertError(batch(supportToken(), "{\"days\":[]}"), 400, "AI_USAGE_100");
        assertError(batch(supportToken(), "{\"days\":[" + day + "," + day + "]}"), 400, "AI_USAGE_120");
        assertError(batch(supportToken(), "{\"days\":[" + day + "," + day.replace("2026-11-30", "2026-12-31") + "]}"),
            400, "AI_USAGE_120");
        verifyNoInteractions(dailyCost);
    }

    private MvcTestResult batch(String token, String content) {
        var request = mvc.post().uri(PATH + "/query").contentType(MediaType.APPLICATION_JSON).content(content);
        if (token != null) {
            request.header(HttpHeaders.AUTHORIZATION, token);
        }
        return request.exchange();
    }

    private static void assertDenied(MvcTestResult response, int status) {
        assertThat(response).hasStatus(status);
        assertThat(response.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
    }

    private static String supportToken() {
        return TestServiceTokens.bearer("support-service", "operations-service");
    }

    private void budgetZone(String zone) {
        given(properties.budget()).willReturn(new AiUsageProperties.Budget(null, ZoneId.of(zone), "0.8", List.of()));
    }

    private static void assertError(MvcTestResult response, int status, String code) {
        assertThat(response).hasStatus(status).hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        assertThat(response).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
    }

    private MvcTestResult request(String token, String from, String to, String asOf) {
        var request = mvc.get().uri(PATH).param("from", from).param("to", to).param("asOf", asOf);
        if (token != null) {
            request.header(HttpHeaders.AUTHORIZATION, token);
        }
        return request.exchange();
    }
}
