package com.commercefoundry.domainlayer.operationsassistant.adapter.out.client;

import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantSalesQuestionExecutionAccess.DENIED;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantSalesQuestionExecutionAccess.GRANTED;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantSalesQuestionExecutionAccess.UNAVAILABLE;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantSalesQuestionExecutionAccessPort;
import com.commercefoundry.security.internal.InternalTokenDecoderFactory;
import com.commercefoundry.security.support.TestServiceTokens;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.time.Clock;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(properties = {
    "operations.jobs.worker.enabled=false", "operations.jobs.planner.enabled=false",
    "spring.datasource.url=jdbc:h2:mem:assistant-execution-access;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;"
        + "INIT=CREATE SCHEMA IF NOT EXISTS operations",
    "spring.cloud.openfeign.client.config.assistantSalesQuestionExecutionAccessClient.read-timeout=700"
})
@ActiveProfiles("test")
class AssistantSalesQuestionExecutionAccessClientAdapterTest {

    private static final long REQUESTER = 9_007_199_254_740_993L;
    private static final String PATH = "/internal/v1/assistant-sales-question-execution-access/" + REQUESTER;
    private static final WireMockServer AUTH = startAuth();

    @Autowired private AssistantSalesQuestionExecutionAccessPort access;
    @Autowired private CircuitBreakerRegistry circuits;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry properties) {
        properties.add("spring.cloud.openfeign.client.config.assistantSalesQuestionExecutionAccessClient.url", AUTH::baseUrl);
    }

    @BeforeEach
    void reset() {
        AUTH.resetAll();
        authCircuit().reset();
    }

    @AfterAll
    static void stop() {
        AUTH.stop();
    }

    @Test
    void readsTheSameRequesterAgainWithoutCachingAnEarlierGrant() {
        respond(json(200, envelope(true)));
        assertThat(access.checkReportRead(REQUESTER)).isEqualTo(GRANTED);

        AUTH.resetMappings();
        respond(json(200, envelope(false)));
        assertThat(access.checkReportRead(REQUESTER)).isEqualTo(DENIED);

        AUTH.verify(2, getRequestedFor(urlEqualTo(PATH)));
        var decoder = InternalTokenDecoderFactory.create(TestServiceTokens.properties("auth-service"), Clock.systemUTC());
        for (var event : AUTH.getAllServeEvents()) {
            var authorization = event.getRequest().getHeaders().getHeader(HttpHeaders.AUTHORIZATION).values();
            assertThat(authorization.size()).isEqualTo(1);
            assertThat(authorization.getFirst().startsWith("Bearer ")).isTrue();
            var token = decoder.decode(authorization.getFirst().substring("Bearer ".length()));
            assertThat(token.getClaimAsString("iss")).isEqualTo("operations-service");
            assertThat(token.getAudience()).containsExactly("auth-service");
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {201, 401, 403, 404, 503})
    void nonContractHttpStatusIsUnavailable(int status) {
        respond(json(status, envelope(true)));

        assertThat(access.checkReportRead(REQUESTER)).isEqualTo(UNAVAILABLE);
        AUTH.verify(1, getRequestedFor(urlEqualTo(PATH)));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "",
        "invalid",
        "{\"dataHeader\":{\"success\":true}}",
        "{\"dataHeader\":{\"success\":\"true\"},\"dataBody\":{\"allowed\":true}}",
        "{\"dataHeader\":{\"success\":false},\"dataBody\":{\"allowed\":true}}",
        "{\"dataHeader\":{\"success\":true,\"resultCode\":\"AUTH_001\"},\"dataBody\":{\"allowed\":true}}",
        "{\"dataHeader\":{\"success\":true,\"resultMessage\":\"error\"},\"dataBody\":{\"allowed\":true}}",
        "{\"dataHeader\":{\"success\":true,\"fieldErrors\":[]},\"dataBody\":{\"allowed\":true}}",
        "{\"dataHeader\":{\"success\":true},\"dataBody\":{\"allowed\":\"false\"}}",
        "{\"dataHeader\":{\"success\":true},\"dataBody\":{\"allowed\":false,\"allowed\":true}}",
        "{\"dataHeader\":{\"success\":true},\"dataBody\":{\"allowed\":true}}{}"
    })
    void malformedOrContradictoryEvidenceIsUnavailable(String body) {
        respond(json(200, body));

        assertThat(access.checkReportRead(REQUESTER)).isEqualTo(UNAVAILABLE);
    }

    @Test
    void rejectsRedirectsAndNeverCallsTheirTarget() {
        String redirected = "/redirected-access";
        respond(aResponse().withStatus(302).withHeader("Location", AUTH.baseUrl() + redirected));
        AUTH.stubFor(get(urlEqualTo(redirected)).willReturn(json(200, envelope(true))));

        assertThat(access.checkReportRead(REQUESTER)).isEqualTo(UNAVAILABLE);
        AUTH.verify(1, getRequestedFor(urlEqualTo(PATH)));
        AUTH.verify(0, getRequestedFor(urlEqualTo(redirected)));
    }

    @Test
    void rejectsNonJsonContentEvenWithAnAllowedBody() {
        respond(aResponse().withStatus(200).withHeader("Content-Type", "text/plain").withBody(envelope(true)));

        assertThat(access.checkReportRead(REQUESTER)).isEqualTo(UNAVAILABLE);
    }

    @Test
    void countsUpstreamFailureButNotCallerRefusalInTheExistingCircuit() {
        respond(json(403, envelope(true)));
        assertThat(access.checkReportRead(REQUESTER)).isEqualTo(UNAVAILABLE);
        assertThat(authCircuit().getMetrics().getNumberOfBufferedCalls()).isZero();

        AUTH.resetMappings();
        respond(json(503, envelope(true)));
        assertThat(access.checkReportRead(REQUESTER)).isEqualTo(UNAVAILABLE);
        assertThat(authCircuit().getMetrics().getNumberOfFailedCalls()).isOne();
    }

    @Test
    void openCircuitDoesNotContactAuth() {
        respond(json(200, envelope(true)));
        authCircuit().transitionToOpenState();

        assertThat(access.checkReportRead(REQUESTER)).isEqualTo(UNAVAILABLE);
        AUTH.verify(0, getRequestedFor(urlEqualTo(PATH)));
    }

    @Test
    void timedOutCallIsUnavailableEvenIfTheUpstreamWouldGrantAccess() {
        respond(json(200, envelope(true)).withFixedDelay(1500));

        assertThat(access.checkReportRead(REQUESTER)).isEqualTo(UNAVAILABLE);
        assertThat(authCircuit().getMetrics().getNumberOfFailedCalls()).isOne();
    }

    private CircuitBreaker authCircuit() {
        return circuits.circuitBreaker("auth-service");
    }

    private static WireMockServer startAuth() {
        var server = new WireMockServer(wireMockConfig().bindAddress("127.0.0.1").dynamicPort());
        server.start();
        return server;
    }

    private static String envelope(boolean allowed) {
        return "{\"dataHeader\":{\"success\":true},\"dataBody\":{\"allowed\":" + allowed + "}}";
    }

    private static ResponseDefinitionBuilder json(int status, String body) {
        return aResponse().withStatus(status).withHeader("Content-Type", "application/json").withBody(body);
    }

    private static void respond(ResponseDefinitionBuilder response) {
        AUTH.stubFor(get(urlEqualTo(PATH)).willReturn(response));
    }
}
