package com.commercefoundry.messaging.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MockClock;
import io.micrometer.registry.otlp.OtlpConfig;
import io.micrometer.registry.otlp.OtlpMeterRegistry;
import io.opentelemetry.proto.collector.metrics.v1.ExportMetricsServiceRequest;
import io.opentelemetry.proto.metrics.v1.AggregationTemporality;
import io.opentelemetry.proto.metrics.v1.Metric;
import io.opentelemetry.proto.metrics.v1.NumberDataPoint;
import io.opentelemetry.proto.metrics.v1.ResourceMetrics;
import io.opentelemetry.proto.metrics.v1.ScopeMetrics;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class OutboxAgeOtlpTest {

    private static final Instant NOW = Instant.parse("2026-11-02T03:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final String AGE = "commerce.messaging.outbox.unpublished.oldest.age";
    private static final String FAILURES = AGE + ".observation.failed.total";

    @Test
    @DisplayName("OTLP 전송에서 미발행 나이의 정상 0·조회 실패 NaN·복구와 관측 실패 누계를 구분한다")
    void exportsUnknownAgeAndSeparateFailureCounter() throws IOException {
        Queue<byte[]> payloads = new ConcurrentLinkedQueue<>();
        HttpServer receiver = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        receiver.createContext("/v1/metrics", exchange -> {
            try (exchange) {
                payloads.add(exchange.getRequestBody().readAllBytes());
                exchange.sendResponseHeaders(200, -1);
            }
        });
        receiver.start();
        try (TestOtlpRegistry registry = new TestOtlpRegistry(receiver.getAddress().getPort())) {
            AtomicReference<Supplier<Instant>> query = new AtomicReference<>(() -> null);
            Gauge.builder(AGE, query, source -> OutboxAgeMetrics.oldestAgeSeconds(source.get(), CLOCK, registry))
                .baseUnit("seconds")
                .strongReference(true)
                .register(registry);

            registry.publish();
            List<Metric> empty = readMetrics(payloads);
            assertThat(empty).extracting(Metric::getName).containsExactly(AGE);
            assertThat(ageValue(empty)).isZero();

            query.set(() -> {
                throw new IllegalStateException("synthetic query failure");
            });
            registry.publish();
            assertThat(ageValue(readMetrics(payloads))).isNaN();

            query.set(() -> NOW.minusMillis(1250));
            registry.publish();
            List<Metric> recovered = readMetrics(payloads);
            // 첫 실패에서 등록한 카운터는 다음 발행부터 전송 목록에 포함된다.
            assertThat(recovered).extracting(Metric::getName).containsExactlyInAnyOrder(AGE, FAILURES);
            assertThat(ageValue(recovered)).isEqualTo(1.25);
            assertThat(recovered).filteredOn(metric -> metric.getName().equals(FAILURES)).singleElement()
                .satisfies(metric -> {
                    assertThat(metric.getSum().getIsMonotonic()).isTrue();
                    assertThat(metric.getSum().getAggregationTemporality())
                        .isEqualTo(AggregationTemporality.AGGREGATION_TEMPORALITY_CUMULATIVE);
                    assertThat(metric.getSum().getDataPointsList()).singleElement().satisfies(point -> {
                        assertThat(point.getAttributesList()).isEmpty();
                        assertThat(point.getAsDouble()).isEqualTo(1);
                    });
                });
        } finally {
            receiver.stop(0);
        }
    }

    private static List<Metric> readMetrics(Queue<byte[]> payloads) throws IOException {
        assertThat(payloads).hasSize(1);
        return ExportMetricsServiceRequest.parseFrom(payloads.remove()).getResourceMetricsList().stream()
            .map(ResourceMetrics::getScopeMetricsList)
            .flatMap(List::stream)
            .map(ScopeMetrics::getMetricsList)
            .flatMap(List::stream)
            .toList();
    }

    private static double ageValue(List<Metric> metrics) {
        List<Metric> ages = metrics.stream().filter(metric -> metric.getName().equals(AGE)).toList();
        assertThat(ages).singleElement().satisfies(age -> {
            assertThat(age.getUnit()).isEqualTo("seconds");
            assertThat(age.getGauge().getDataPointsList()).singleElement().satisfies(point -> {
                assertThat(point.getValueCase()).isEqualTo(NumberDataPoint.ValueCase.AS_DOUBLE);
                assertThat(point.getAttributesList()).isEmpty();
            });
        });
        return ages.getFirst().getGauge().getDataPoints(0).getAsDouble();
    }

    private static final class TestOtlpRegistry extends OtlpMeterRegistry implements AutoCloseable {

        private TestOtlpRegistry(int port) {
            super(config(port), new MockClock());
        }

        private static OtlpConfig config(int port) {
            // 발행 시점을 시험에서 제어하고 수집 주소·헤더 등은 합성 값만 사용한다.
            Map<String, String> values = Map.of(
                "otlp.enabled", "false",
                "otlp.url", "http://127.0.0.1:" + port + "/v1/metrics",
                "otlp.step", "PT30S",
                "otlp.headers", "",
                "otlp.resourceAttributes", "service.name=messaging-core-test",
                "otlp.aggregationTemporality", "CUMULATIVE"
            );
            return values::get;
        }

        @Override
        protected void publish() {
            super.publish();
        }
    }
}
