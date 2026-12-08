package com.commercefoundry.domainlayer.onboarding.adapter.in.admin.controller;

import static com.commercefoundry.domainlayer.onboarding.domain.model.TourStatus.COMPLETED;
import static com.commercefoundry.domainlayer.onboarding.domain.model.TourStatus.IN_PROGRESS;
import static com.commercefoundry.domainlayer.onboarding.domain.model.TourStatus.NOT_STARTED;
import static com.commercefoundry.security.principal.MemberRole.ADMIN;
import static com.commercefoundry.security.principal.MemberRole.CUSTOMER;
import static com.commercefoundry.security.principal.MemberRole.STAFF;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.http.HttpMethod.PATCH;
import static org.springframework.http.HttpMethod.PUT;
import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.CONFLICT;
import static org.springframework.http.HttpStatus.FORBIDDEN;
import static org.springframework.http.HttpStatus.NOT_FOUND;

import com.commercefoundry.domainlayer.onboarding.adapter.out.persistence.OnboardingTourProgressRepositoryAdapter;
import com.commercefoundry.domainlayer.onboarding.adapter.out.persistence.entity.OnboardingTourProgressEntity;
import com.commercefoundry.domainlayer.onboarding.adapter.out.persistence.repository.OnboardingTourProgressRepository;
import com.commercefoundry.domainlayer.onboarding.application.port.out.ProductRegistrationFactQueryPort;
import com.commercefoundry.domainlayer.onboarding.application.port.out.ShippingPolicyFactQueryPort;
import com.commercefoundry.domainlayer.onboarding.application.port.out.query.ProductRegistrationFactQueryResult;
import com.commercefoundry.domainlayer.onboarding.application.port.out.query.ShippingPolicyFactQueryResult;
import com.commercefoundry.domainlayer.onboarding.domain.model.TourProgress;
import com.commercefoundry.domainlayer.onboarding.domain.model.TourStatus;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "operations.jobs.lease-sweep.initial-delay=1h",
    "operations.jobs.worker.enabled=false"
})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Testcontainers
@EnabledWithDockerOrOnCi
class OnboardingTourProgressHttpPostgresTest {

    private static final String PATH = "/api/v1/admin/onboarding/me";
    private static final String CONSOLE = "console";
    private static final String NAVIGATION = "store-navigation";
    private static final String SIZE_CHART_EDITOR = "size-chart-editor";
    private static final long MEMBER = TestTokens.MEMBER_ID;
    private static final long OTHER_MEMBER = MEMBER + 1;
    private static final int WAIT_SECONDS = 15;

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");

    @Autowired
    private MockMvcTester mvc;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private OnboardingTourProgressRepository repository;

    @MockitoSpyBean
    private OnboardingTourProgressRepositoryAdapter storage;

    @MockitoBean
    private ShippingPolicyFactQueryPort shippingFacts;

    @MockitoBean
    private ProductRegistrationFactQueryPort productFacts;

    @BeforeEach
    void prepare() {
        repository.deleteAllInBatch();
        given(shippingFacts.findShippingPolicyFact(anyLong())).willReturn(new ShippingPolicyFactQueryResult(true, null));
        given(productFacts.findProductRegistrationFact(anyLong())).willReturn(new ProductRegistrationFactQueryResult(false, null));
    }

    @Test
    void patchAndCompatiblePutShareProgressAndPreserveCompletion() throws Exception {
        dataBody(update(PATCH, MEMBER, ADMIN, CONSOLE, 1, COMPLETED, 5));
        JsonNode initial = dataBody(get(MEMBER, ADMIN));
        JsonNode console = tour(initial, CONSOLE);
        assertTour(console, CONSOLE, 1, COMPLETED, 5);
        assertTour(tour(initial, NAVIGATION), NAVIGATION, 1, NOT_STARTED, null);
        assertThat(initial.get("tasks").valueStream().map(task -> task.get("taskKey").asString()).toList()).containsExactly("SHIPPING_POLICY_SAVED");
        assertThat(initial.at("/tasks/0/storeStatus/code").asString()).isEqualTo("READY");
        assertThat(initial.at("/tasks/0/myStatus/code").asString()).isEqualTo("NO_EVIDENCE");
        assertThat(repository.count()).isOne();

        assertTour(dataBody(update(PATCH, MEMBER, ADMIN, NAVIGATION, 1, IN_PROGRESS, 4)), NAVIGATION, 1, IN_PROGRESS, 4);
        assertTour(dataBody(update(PUT, MEMBER, ADMIN, NAVIGATION, 1, COMPLETED, 2)), NAVIGATION, 1, COMPLETED, 4);
        assertTour(dataBody(update(PATCH, MEMBER, ADMIN, NAVIGATION, 1, IN_PROGRESS, 7)), NAVIGATION, 1, COMPLETED, 4);

        JsonNode restored = dataBody(get(MEMBER, ADMIN));
        assertTour(tour(restored, NAVIGATION), NAVIGATION, 1, COMPLETED, 4);
        assertThat(tour(restored, CONSOLE)).isEqualTo(console);
        assertThat(restored.get("tasks")).isEqualTo(initial.get("tasks"));
        assertThat(repository.count()).isEqualTo(2);
    }

    @Test
    void rejectsUnknownKeysAndUnavailableVersionsWithoutWriting() throws Exception {
        assertError(update(PATCH, MEMBER, ADMIN, "unregistered-tour", 1, IN_PROGRESS, 2), NOT_FOUND, "ONBOARDING_001");
        assertError(update(PATCH, MEMBER, ADMIN, NAVIGATION, 2, IN_PROGRESS, 2), BAD_REQUEST, "ONBOARDING_103");
        assertError(update(PATCH, MEMBER, ADMIN, SIZE_CHART_EDITOR, 1, IN_PROGRESS, 2), CONFLICT, "ONBOARDING_020");
        assertThat(repository.count()).isZero();
    }

    @Test
    void isolatesOperatorsByTokenSubjectAndRejectsCustomers() throws Exception {
        dataBody(update(PATCH, MEMBER, ADMIN, NAVIGATION, 1, IN_PROGRESS, 2));
        assertTour(tour(dataBody(get(OTHER_MEMBER, STAFF)), NAVIGATION), NAVIGATION, 1, NOT_STARTED, null);
        dataBody(update(PUT, OTHER_MEMBER, STAFF, NAVIGATION, 1, IN_PROGRESS, 7));

        assertError(get(MEMBER, CUSTOMER), FORBIDDEN, "SECURITY_005");
        assertError(update(PATCH, MEMBER, CUSTOMER, NAVIGATION, 1, COMPLETED, 10), FORBIDDEN, "SECURITY_005");
        assertError(update(PUT, OTHER_MEMBER, CUSTOMER, NAVIGATION, 1, COMPLETED, 10), FORBIDDEN, "SECURITY_005");
        assertTour(tour(dataBody(get(MEMBER, ADMIN)), NAVIGATION), NAVIGATION, 1, IN_PROGRESS, 2);
        assertTour(tour(dataBody(get(OTHER_MEMBER, STAFF)), NAVIGATION), NAVIGATION, 1, IN_PROGRESS, 7);
        assertThat(repository.count()).isEqualTo(2);
    }

    @Test
    void currentVersionReplacesAnOlderStoredRowAndPreservesTheSiblingGuide() throws Exception {
        long oldRowId = 101L;
        repository.saveAndFlush(OnboardingTourProgressEntity.from(
            TourProgress.start(oldRowId, MEMBER, SIZE_CHART_EDITOR, 1, COMPLETED, 9, Instant.parse("2026-01-01T00:00:00Z"))
        ));
        JsonNode navigation = dataBody(update(PATCH, MEMBER, ADMIN, NAVIGATION, 1, IN_PROGRESS, 3));

        JsonNode initial = dataBody(get(MEMBER, ADMIN));
        assertTour(tour(initial, SIZE_CHART_EDITOR), SIZE_CHART_EDITOR, 2, NOT_STARTED, null);
        assertThat(repository.findById(oldRowId)).isPresent();

        assertTour(dataBody(update(PATCH, MEMBER, ADMIN, SIZE_CHART_EDITOR, 2, IN_PROGRESS, 1)), SIZE_CHART_EDITOR, 2, IN_PROGRESS, 1);
        JsonNode restored = dataBody(get(MEMBER, ADMIN));
        assertTour(tour(restored, SIZE_CHART_EDITOR), SIZE_CHART_EDITOR, 2, IN_PROGRESS, 1);
        assertThat(tour(restored, NAVIGATION)).isEqualTo(navigation);
        assertThat(repository.findById(oldRowId)).hasValueSatisfying(row -> assertThat(row.getGuideVersion()).isEqualTo(2));
        assertThat(repository.count()).isEqualTo(2);
    }

    @ParameterizedTest(name = "existing row = {0}")
    @ValueSource(booleans = {false, true})
    void concurrentWritesRetryInANewTransactionAndKeepTheHighestStep(boolean existingRow) throws Exception {
        if (existingRow) {
            dataBody(update(PATCH, MEMBER, ADMIN, NAVIGATION, 1, IN_PROGRESS, 0));
        }
        var before = repository.findByMemberIdAndGuideKey(MEMBER, NAVIGATION).map(OnboardingTourProgressEntity::toDomain);
        assertThat(before.isPresent()).isEqualTo(existingRow);
        var reads = new AtomicInteger();
        var higherStepRead = new CountDownLatch(1);
        var lowerStepCommitted = new CountDownLatch(1);
        doAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            Object snapshot = invocation.callRealMethod();
            int read = reads.getAndIncrement();
            if (read < 2) {
                assertThat(snapshot).isEqualTo(before);
            }
            if (read == 0) {
                higherStepRead.countDown();
                assertThat(lowerStepCommitted.await(WAIT_SECONDS, SECONDS)).as("lower-step PATCH committed").isTrue();
            }
            return snapshot;
        }).when(storage).find(MEMBER, NAVIGATION);

        var workers = Executors.newFixedThreadPool(2);
        try {
            // 두 요청은 같은 스냅샷을 실제로 읽고, 높은 단계의 요청은 낮은 단계가 커밋한 뒤 그 사본을 사용한다.
            var higher = workers.submit(() -> update(PATCH, MEMBER, ADMIN, NAVIGATION, 1, IN_PROGRESS, 7));
            assertThat(higherStepRead.await(WAIT_SECONDS, SECONDS)).as("higher-step PATCH read its initial snapshot").isTrue();
            var lower = workers.submit(() -> update(PATCH, MEMBER, ADMIN, NAVIGATION, 1, IN_PROGRESS, 2));
            assertTour(dataBody(lower.get(WAIT_SECONDS, SECONDS)), NAVIGATION, 1, IN_PROGRESS, 2);
            lowerStepCommitted.countDown();
            assertTour(dataBody(higher.get(WAIT_SECONDS, SECONDS)), NAVIGATION, 1, IN_PROGRESS, 7);
        } finally {
            workers.shutdownNow();
            assertThat(workers.awaitTermination(WAIT_SECONDS, SECONDS)).as("HTTP workers stopped").isTrue();
        }

        verify(storage, times(existingRow ? 4 : 3)).find(MEMBER, NAVIGATION);
        assertTour(tour(dataBody(get(MEMBER, ADMIN)), NAVIGATION), NAVIGATION, 1, IN_PROGRESS, 7);
        assertThat(repository.findAll()).singleElement().satisfies(row -> {
            assertThat(row.getStatus()).isEqualTo(IN_PROGRESS);
            assertThat(row.getCurrentStep()).isEqualTo(7);
        });
    }

    private MvcTestResult get(long memberId, MemberRole role) {
        return mvc.get().uri(PATH).header(HttpHeaders.AUTHORIZATION, bearer(memberId, role)).exchange();
    }

    private MvcTestResult update(HttpMethod method, long memberId, MemberRole role, String key, int version, TourStatus status, int step) {
        return mvc.method(method).uri(PATH + "/tours/{guideKey}", key)
            .header(HttpHeaders.AUTHORIZATION, bearer(memberId, role))
            .contentType(MediaType.APPLICATION_JSON)
            .content("""
                {"guideVersion": %d, "status": "%s", "currentStep": %d}
                """.formatted(version, status, step))
            .exchange();
    }

    private static String bearer(long memberId, MemberRole role) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(memberId, role).tokenValue();
    }

    private JsonNode dataBody(MvcTestResult result) throws Exception {
        assertThat(result).hasStatusOk();
        JsonNode response = json.readTree(result.getResponse().getContentAsString());
        assertThat(response.at("/dataHeader/success").asBoolean()).isTrue();
        return response.get("dataBody");
    }

    private static JsonNode tour(JsonNode responseBody, String key) {
        var matching = responseBody.get("tours").valueStream().filter(item -> key.equals(item.get("guideKey").asString())).toList();
        assertThat(matching).hasSize(1);
        return matching.getFirst();
    }

    private static void assertTour(JsonNode tour, String key, int version, TourStatus status, Integer step) {
        assertThat(tour.propertyNames()).containsExactlyInAnyOrder("guideKey", "guideVersion", "status", "currentStep", "finishedAt");
        assertThat(tour.get("guideKey").asString()).isEqualTo(key);
        assertThat(tour.get("guideVersion").asInt()).isEqualTo(version);
        assertThat(tour.at("/status/code").asString()).isEqualTo(status.name());
        assertThat(tour.get("finishedAt").isString()).isEqualTo(status.isFinished());
        if (step == null) {
            assertThat(tour.get("currentStep").isNull()).isTrue();
        } else {
            assertThat(tour.get("currentStep").isIntegralNumber()).isTrue();
            assertThat(tour.get("currentStep").asInt()).isEqualTo(step);
        }
    }

    private static void assertError(MvcTestResult result, HttpStatus status, String code) {
        assertThat(result).hasStatus(status);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.success").isEqualTo(false);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
    }
}
