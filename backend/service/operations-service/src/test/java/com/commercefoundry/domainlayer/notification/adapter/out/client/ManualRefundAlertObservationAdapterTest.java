package com.commercefoundry.domainlayer.notification.adapter.out.client;

import static com.commercefoundry.domainlayer.notification.domain.model.ManualRefundAlertObservation.Category.ORDER_CLEANUP_FAILED;
import static com.commercefoundry.domainlayer.notification.domain.model.ManualRefundAlertObservation.Category.PERMANENT_DIVERGENCE;
import static com.commercefoundry.domainlayer.notification.domain.model.ManualRefundAlertPolicy.Signal.OPENED;
import static com.commercefoundry.domainlayer.notification.domain.model.ManualRefundAlertPolicy.Signal.RESOLVED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.notification.adapter.out.client.feign.ManualRefundAlertObservationClient;
import com.commercefoundry.domainlayer.notification.adapter.out.client.support.ManualRefundAlertObservationInternalResponseSupport;
import com.commercefoundry.domainlayer.notification.application.exception.NotificationErrorCode;
import com.commercefoundry.domainlayer.notification.application.exception.NotificationException;
import com.commercefoundry.domainlayer.notification.domain.model.ManualRefundAlertObservation;
import com.commercefoundry.domainlayer.notification.domain.model.ManualRefundAlertPolicy;
import com.commercefoundry.domainlayer.notification.domain.model.ManualRefundAlertPolicy.Settings;
import com.commercefoundry.domainlayer.notification.domain.model.ManualRefundAlertPolicy.Timing;
import com.commercefoundry.security.internal.client.InternalFeignClientConfiguration;
import feign.Feign;
import feign.Request;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.time.Instant;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.cloud.openfeign.support.SpringMvcContract;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class ManualRefundAlertObservationAdapterTest {

    private static final String SUCCESS = """
        {
          "dataHeader":{"success":true},
          "dataBody":{
            "observedAt":"2026-12-01T00:00:00.123456Z",
            "scanGeneration":5,
            "permanentDivergence":{"count":2,"oldestAt":"2026-11-30T23:59:00Z"},
            "restorationFailed":{"count":0,"oldestAt":null},
            "orderCleanupFailed":{"count":3,"oldestAt":"2026-12-01T00:00:00Z"}
          }
        }
        """;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void usesDedicatedOrderServiceClientWithInternalServiceTokenConfiguration() throws ReflectiveOperationException {
        var config = ManualRefundAlertObservationClient.class.getAnnotation(FeignClient.class);
        assertThat(config.name()).isEqualTo("${feign-client.target-services.order-service:order-service}");
        assertThat(config.contextId()).isEqualTo("manualRefundAlertObservationClient");
        assertThat(config.configuration()).containsExactly(InternalFeignClientConfiguration.class);
        assertThat(ManualRefundAlertObservationClient.class.getMethod("observation").getAnnotation(GetMapping.class).value())
            .containsExactly("/internal/v1/manual-refund-reconciliations/observation");
    }

    @Test
    void sendsExactlyOneGetToTheObservationRouteWithoutQueryInputs() {
        var feignClient = Feign.builder().contract(new SpringMvcContract())
            .client((request, options) -> {
                assertThat(request.httpMethod()).isEqualTo(Request.HttpMethod.GET);
                assertThat(request.url()).isEqualTo("http://order-service/internal/v1/manual-refund-reconciliations/observation");
                return feign.Response.builder().status(200).request(request).build();
            })
            .decoder((response, type) -> ResponseEntity.ok(JSON.readTree(SUCCESS)))
            .target(ManualRefundAlertObservationClient.class, "http://order-service");

        assertThat(adapter(feignClient).observe().scanGeneration()).isEqualTo(5);
    }

    @Test
    void existingOrderCircuitDoesNotBlockThisSource() {
        var registry = CircuitBreakerRegistry.ofDefaults();
        var existing = registry.circuitBreaker("order-service");
        existing.transitionToForcedOpenState();
        ManualRefundAlertObservationClient client = () -> ResponseEntity.ok(JSON.readTree(SUCCESS));
        var isolated = new ManualRefundAlertObservationAdapter(client, new ManualRefundAlertObservationInternalResponseSupport(),
            registry);

        assertThat(isolated.observe().scanGeneration()).isEqualTo(5);
        assertThat(existing.getState().name()).isEqualTo("FORCED_OPEN");
    }

    @Test
    void preservesSeparateBucketsAndAnExplicitZero() {
        var observation = adapter(() -> ResponseEntity.ok(JSON.readTree(SUCCESS))).observe();

        assertThat(observation.observedAt()).isEqualTo(Instant.parse("2026-12-01T00:00:00.123456Z"));
        assertThat(observation.scanGeneration()).isEqualTo(5);
        assertThat(observation.permanentDivergence().count()).isEqualTo(2);
        assertThat(observation.restorationFailed().count()).isZero();
        assertThat(observation.restorationFailed().oldestAt()).isNull();
        assertThat(observation.orderCleanupFailed().count()).isEqualTo(3);
    }

    @Test
    void permanentDivergenceHasItsOwnSignalAndNeedsACommittedScanToResolve() {
        Instant now = Instant.parse("2026-12-01T00:00:01Z");
        var settings = Settings.defaults();
        var baseline = ManualRefundAlertPolicy.evaluate(null, adapter(() -> ResponseEntity.ok(JSON.readTree(SUCCESS))).observe(),
            new Timing(now, now, now, 0), false, settings);
        assertThat(baseline.signals()).isEmpty();

        Instant next = now.plusSeconds(1);
        var opened = ManualRefundAlertPolicy.evaluate(baseline.state(), observation(next, 6, 2),
            new Timing(next, next, next, 0), false, settings);
        assertThat(opened.signals()).containsExactlyInAnyOrderEntriesOf(Map.of(PERMANENT_DIVERGENCE, OPENED, ORDER_CLEANUP_FAILED, OPENED));

        Instant later = next.plusSeconds(1);
        var timing = new Timing(later, later, later, 0);
        var sameScan = ManualRefundAlertPolicy.evaluate(opened.state(), observation(later, 6, 0), timing, false, settings);
        assertThat(sameScan.state()).isSameAs(opened.state());
        assertThat(sameScan.signals()).isEmpty();

        var resolved = ManualRefundAlertPolicy.evaluate(opened.state(), observation(later, 7, 0), timing, false, settings);
        assertThat(resolved.signals()).containsExactlyEntriesOf(Map.of(PERMANENT_DIVERGENCE, RESOLVED));
        assertThat(resolved.state().lastAlertAt()).containsExactlyEntriesOf(Map.of(ORDER_CLEANUP_FAILED, next));
    }

    @ParameterizedTest
    @MethodSource("malformedObservations")
    void rejectsWholeMalformedObservation(String source) {
        assertUnavailable(() -> ResponseEntity.ok(JSON.readTree(source)));
    }

    @Test
    void transportFailureAndUnavailableOrNon200SourceNeverBecomeZero() {
        assertUnavailable(() -> {
            throw new IllegalStateException("synthetic-private-response");
        });
        assertUnavailable(() -> ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build());
        assertUnavailable(() -> ResponseEntity.status(HttpStatus.CREATED).body(JSON.readTree(SUCCESS)));
    }

    private static ManualRefundAlertObservation observation(Instant observedAt, long generation, long permanentCount) {
        var root = JSON.readTree(SUCCESS);
        var body = (ObjectNode) root.path("dataBody");
        body.put("observedAt", observedAt.toString());
        body.put("scanGeneration", generation);
        var permanent = (ObjectNode) body.path("permanentDivergence");
        permanent.put("count", permanentCount);
        if (permanentCount == 0) {
            permanent.putNull("oldestAt");
        }
        return adapter(() -> ResponseEntity.ok(root)).observe();
    }

    private static ManualRefundAlertObservationAdapter adapter(ManualRefundAlertObservationClient client) {
        return new ManualRefundAlertObservationAdapter(client, new ManualRefundAlertObservationInternalResponseSupport(),
            CircuitBreakerRegistry.ofDefaults());
    }

    private static void assertUnavailable(ManualRefundAlertObservationClient client) {
        var adapter = adapter(client);
        assertThatThrownBy(adapter::observe)
            .isInstanceOfSatisfying(NotificationException.class,
                failure -> assertThat(failure.getErrorCode()).isEqualTo(NotificationErrorCode.REFUND_RECORDING_OBSERVATION_UNAVAILABLE))
            .hasNoCause().hasMessageNotContaining("synthetic-private-response");
    }

    static Stream<String> malformedObservations() {
        return Stream.of(
            SUCCESS.replace("\"success\":true", "\"success\":false"),
            SUCCESS.replace("\"success\":true", "\"success\":\"true\""),
            SUCCESS.replace("\"scanGeneration\":5", "\"scanGeneration\":0"),
            SUCCESS.replace("\"scanGeneration\":5", "\"scanGeneration\":-1"),
            SUCCESS.replace("\"scanGeneration\":5", "\"scanGeneration\":5.0"),
            SUCCESS.replace("\"scanGeneration\":5", "\"scanGeneration\":\"5\""),
            SUCCESS.replace("\"scanGeneration\":5", "\"scanGeneration\":9223372036854775808"),
            SUCCESS.replace("\"scanGeneration\":5", "\"unknown\":5"),
            SUCCESS.replace("\"scanGeneration\":5", "\"scanGeneration\":5,\"unexpected\":false"),
            SUCCESS.replace(".123456Z", ".1234561Z"),
            SUCCESS.replace(".123456Z", ".123456+00:00"),
            SUCCESS.replace("\"count\":2", "\"count\":-2"),
            SUCCESS.replace("\"count\":2", "\"count\":2.0"),
            SUCCESS.replace("\"count\":2", "\"count\":9223372036854775808"),
            SUCCESS.replace("\"count\":2", "\"count\":0"),
            SUCCESS.replace("\"count\":0", "\"count\":1"),
            SUCCESS.replace(",\"oldestAt\":null", ""),
            SUCCESS.replace("\"oldestAt\":null", "\"oldestAt\":null,\"internalId\":100"),
            SUCCESS.replace("2026-11-30T23:59:00Z", "2026-12-01T00:00:01Z"),
            SUCCESS.replace("\"orderCleanupFailed\"","\"otherBucket\"")
        );
    }
}
