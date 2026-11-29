package com.commercefoundry.domainlayer.settlementreconcile.adapter.out.client;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.settlementreconcile.application.model.SettlementReconcileFailure;
import com.commercefoundry.domainlayer.settlementreconcile.application.model.SettlementReconcileFailure.Kind;
import com.commercefoundry.domainlayer.settlementreconcile.application.port.out.SettlementReconcileGatewayPort;
import com.commercefoundry.domainlayer.settlementreconcile.application.port.out.query.SettlementReconcileQueryResult;
import com.commercefoundry.security.internal.InternalTokenDecoderFactory;
import com.commercefoundry.security.support.TestServiceTokens;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.http.Fault;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.time.Clock;
import java.time.LocalDate;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.env.Environment;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 실제 Feign(서비스 토큰 · Spring 인코더 · 디코더 · 오류 디코더) → WireMock payment. 본문은 payment PR1(#219)의 {@code SettlementReconcileResponse} ·
 * {@code SettlementExceptionHandler} 응답 모양 그대로다. 컨텍스트 구성(프로퍼티 · {@code DirtiesContext})은 {@code PaymentAnomalyObservationClientTest} 와 같다.
 */
@SpringBootTest(properties = {"operations.jobs.worker.enabled=false", "operations.jobs.planner.enabled=false",
    "spring.datasource.url=jdbc:h2:mem:settlement-reconcile-http;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS operations"})
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ExtendWith(OutputCaptureExtension.class)
class SettlementReconcileClientAdapterTest {

    private static final String PATH = "/internal/v1/settlements/reconcile";
    private static final LocalDate SOLD_DATE = LocalDate.of(2026, 11, 20);
    private static final String SENTINEL = "SENTINEL_PRIVATE_PAYMENT_BODY";
    private static final WireMockServer SERVER = start();

    @Autowired
    SettlementReconcileGatewayPort port;
    @Autowired
    CircuitBreakerRegistry circuits;
    @Autowired
    Environment environment;

    private static WireMockServer start() {
        var server = new WireMockServer(wireMockConfig().dynamicPort());
        server.start();
        return server;
    }

    @DynamicPropertySource
    static void url(DynamicPropertyRegistry properties) {
        properties.add("spring.cloud.openfeign.client.config.settlementReconcileClient.url", SERVER::baseUrl);
    }

    @BeforeEach
    void reset() {
        SERVER.resetAll();
        circuits.circuitBreaker("payment-settlement").reset();
        circuits.circuitBreaker("payment-service").reset();
    }

    @AfterAll
    static void close() {
        SERVER.stop();
    }

    /** payment {@code SettlementReconcileInternalPresenter} 가 만드는 성공 봉투(결제키 · 식별자 없음). */
    static String success(String soldDate) {
        return """
            {"dataHeader":{"success":true,"resultCode":null,"resultMessage":null,"fieldErrors":null},
             "dataBody":{"soldDate":"%s","itemCount":120,"pgAmountTotal":{"amount":-1500,"currency":"KRW"},"mismatchCount":5,"newMismatchCount":2,
              "autoClearedCount":1,"graceDeferredCount":3,"approvalUncollectedCount":0,"netZeroSkippedCount":0,"staleDeletedCount":0,
              "status":{"code":"RECONCILED","name":"대사 완료","description":"대사까지 끝났습니다."}}}
            """.formatted(soldDate);
    }

    /** payment {@code SettlementExceptionHandler} 가 만드는 오류 봉투. */
    static String error(String code) {
        return "{\"dataHeader\":{\"success\":false,\"resultCode\":\"" + code + "\",\"resultMessage\":\"" + SENTINEL + "\",\"fieldErrors\":null},\"dataBody\":null}";
    }

    @Test
    @DisplayName("200 — 작업이 쓰는 칸만 파싱하고, 매출일 본문 · 서비스 토큰 · 자기 타임아웃(읽기 15분)으로 한 번 부른다")
    void parsesSuccessWithScopedServiceTokenAndOwnTimeout() {
        respond(200, success("2026-11-20"));

        SettlementReconcileQueryResult result = port.reconcile(SOLD_DATE);

        assertThat(result).isEqualTo(new SettlementReconcileQueryResult(SOLD_DATE, 120, 5, 2));
        var requests = SERVER.findAll(postRequestedFor(urlEqualTo(PATH)).withHeader("Content-Type", containing("application/json"))
            .withRequestBody(equalToJson("{\"soldDate\":\"2026-11-20\"}", true, false)));
        assertThat(requests).hasSize(1);
        var jwt = InternalTokenDecoderFactory.create(TestServiceTokens.properties("payment-service"), Clock.systemUTC())
            .decode(requests.getFirst().getHeader("Authorization").substring(7));
        assertThat(jwt.getAudience()).containsExactly("payment-service");
        assertThat(jwt.getClaimAsString("iss")).isEqualTo("operations-service");
        assertThat(environment.getProperty("spring.cloud.openfeign.client.config.settlementReconcileClient.connect-timeout")).isEqualTo("2000");
        assertThat(environment.getProperty("spring.cloud.openfeign.client.config.settlementReconcileClient.read-timeout")).isEqualTo("900000");
    }

    @Test
    @DisplayName("409 SETTLEMENT_002 는 진행 중이다 — 끝난 것이 아니라 재시도 대상")
    void conflictInProgressIsInProgress(CapturedOutput output) {
        respond(409, error("SETTLEMENT_002"));

        failsWith(Kind.IN_PROGRESS);

        assertThat(output.getAll()).doesNotContain(SENTINEL);
    }

    @Test
    @DisplayName("409 SETTLEMENT_001 은 기능 꺼짐이다")
    void conflictDisabledIsDisabled() {
        respond(409, error("SETTLEMENT_001"));

        failsWith(Kind.DISABLED);
    }

    @Test
    @DisplayName("모르는 409 코드 · 본문 없는 409 는 거절이다")
    void unknownConflictIsRejected() {
        respond(409, error("SETTLEMENT_999"));
        failsWith(Kind.REJECTED);

        respond(409, "not json " + SENTINEL);
        failsWith(Kind.REJECTED);

        respond(409, "");
        failsWith(Kind.REJECTED);
    }

    @Test
    @DisplayName("그 밖의 4xx(날짜 범위 102 · 형식 · 인가)는 거절이다 — 서킷 실패로 세지 않는다")
    void otherClientErrorsAreRejectedAndDoNotCountAsCircuitFailures(CapturedOutput output) {
        for (int status : new int[] {400, 401, 403, 404, 422}) {
            respond(status, error("SETTLEMENT_102"));
            failsWith(Kind.REJECTED);
        }
        CircuitBreaker circuit = circuits.circuitBreaker("payment-settlement");
        assertThat(circuit.getMetrics().getNumberOfFailedCalls()).isZero();
        assertThat(circuit.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
        assertThat(output.getAll()).doesNotContain(SENTINEL);
    }

    @Test
    @DisplayName("503(PG 수집 실패 003 · 시간 초과 004) · 500 은 일시 장애다 — 결제 관측 서킷(payment-service)이 아니라 전용 서킷에만 센다")
    void serverErrorsAreUnavailableAndCountOnlyOnDedicatedCircuit(CapturedOutput output) {
        for (String code : new String[] {"SETTLEMENT_003", "SETTLEMENT_004"}) {
            respond(503, error(code));
            failsWith(Kind.UNAVAILABLE);
        }
        respond(500, error("PAYMENT_999"));
        failsWith(Kind.UNAVAILABLE);

        assertThat(circuits.circuitBreaker("payment-settlement").getMetrics().getNumberOfFailedCalls()).isEqualTo(3);
        assertThat(circuits.circuitBreaker("payment-service").getMetrics().getNumberOfFailedCalls()).isZero();
        assertThat(output.getAll()).doesNotContain(SENTINEL);
    }

    @Test
    @DisplayName("연결이 끊기면 일시 장애다 — 같은 날짜를 알아서 다시 보내지 않는다(JDK 의 연결 재사용 재전송 한 번까지만 허용)")
    void connectionResetIsUnavailable() {
        SERVER.stubFor(post(urlEqualTo(PATH)).willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));

        failsWith(Kind.UNAVAILABLE);

        assertThat(SERVER.findAll(postRequestedFor(urlEqualTo(PATH)))).hasSizeBetween(1, 2);
    }

    @Test
    @DisplayName("서킷이 열려 있으면 호출하지 않고 일시 장애다")
    void openCircuitIsUnavailableWithoutCall() {
        circuits.circuitBreaker("payment-settlement").transitionToOpenState();

        failsWith(Kind.UNAVAILABLE);

        assertThat(SERVER.findAll(postRequestedFor(urlEqualTo(PATH)))).isEmpty();
    }

    @Test
    @DisplayName("2xx 인데 실패 봉투 · 다른 매출일 · 칸 누락 · 음수는 계약 위반이라 거절이다")
    void contractViolationsOnSuccessStatusAreRejected() {
        respond(200, error("SETTLEMENT_003"));
        failsWith(Kind.REJECTED);

        respond(200, success("2026-11-19"));
        failsWith(Kind.REJECTED);

        respond(200, success("2026-11-20").replace("\"newMismatchCount\":2,", ""));
        failsWith(Kind.REJECTED);

        respond(200, success("2026-11-20").replace("\"itemCount\":120", "\"itemCount\":-1"));
        failsWith(Kind.REJECTED);

        respond(200, "{\"dataHeader\":{\"success\":true},\"dataBody\":null}");
        failsWith(Kind.REJECTED);
    }

    @Test
    @DisplayName("2xx 인데 JSON 이 깨졌으면 디코딩 실패라 일시 장애다 — 본문을 실패에 싣지 않는다")
    void brokenJsonIsUnavailableWithoutLeakingBody(CapturedOutput output) {
        respond(200, "{broken " + SENTINEL);

        assertThatThrownBy(() -> port.reconcile(SOLD_DATE)).isInstanceOfSatisfying(SettlementReconcileFailure.class, failure -> {
            assertThat(failure.kind()).isEqualTo(Kind.UNAVAILABLE);
            assertThat(failure.getCause()).isNull();
            assertThat(failure.getMessage()).isNull();
            assertThat(failure.toString()).doesNotContain(SENTINEL);
        });
        assertThat(output.getAll()).doesNotContain(SENTINEL);
    }

    private void failsWith(Kind kind) {
        assertThatThrownBy(() -> port.reconcile(SOLD_DATE)).isInstanceOfSatisfying(SettlementReconcileFailure.class, failure -> {
            assertThat(failure.kind()).isEqualTo(kind);
            assertThat(failure.getCause()).isNull();
            assertThat(failure.toString()).doesNotContain(SENTINEL);
        });
    }

    private void respond(int status, String body) {
        SERVER.stubFor(post(urlEqualTo(PATH)).willReturn(aResponse().withStatus(status).withHeader("Content-Type", "application/json").withBody(body)));
    }
}
