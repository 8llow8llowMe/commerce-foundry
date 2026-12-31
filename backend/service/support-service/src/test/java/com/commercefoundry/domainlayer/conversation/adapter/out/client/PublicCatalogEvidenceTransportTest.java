package com.commercefoundry.domainlayer.conversation.adapter.out.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportPublicCatalogClient;
import com.commercefoundry.domainlayer.conversation.application.port.out.PublicCatalogEvidencePort.Language;
import com.commercefoundry.domainlayer.conversation.application.port.out.PublicCatalogEvidencePort.Query;
import com.commercefoundry.domainlayer.conversation.application.port.out.PublicCatalogEvidencePort.Resource;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.Missing;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.Product;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.SaleStatus;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.SizeChart;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.Unit;
import feign.Client;
import feign.Feign;
import feign.Request;
import feign.Response;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.cloud.openfeign.support.SpringMvcContract;
import org.springframework.core.io.ClassPathResource;

class PublicCatalogEvidenceTransportTest {

    private static final long PRODUCT_ID = 9007199254740993L;
    private static final String PATH = "http://product-service/api/v1/products/" + PRODUCT_ID;
    private static final String PRODUCT = """
        {"productId":"9007199254740993","name":"English name","saleStatus":{"code":"STOP_SELLING"},
         "optionGroups":[{"optionGroupId":"11","name":"Color","values":[{"optionValueId":"12","name":"국문 색상"}]}],
         "skus":[{"skuId":"13","optionValueIds":["12"],"saleStatus":{"code":"STOP_SELLING","name":"No longer sold"}}],
         "descriptionHtml":"raw-html-marker","summary":"raw-summary-marker","externalUrl":"https://example.invalid",
         "memberId":"99","contentBlocks":[{"bodyHtml":"unreviewed-material-marker"}]}
        """;
    private static final String CHART = """
        {"productId":"9007199254740993","templateId":"17","templateName":"상의",
         "displayUnit":{"code":"CM","name":"Centimeters"},"note":"raw-note-marker",
         "columns":[{"columnId":"21","name":"어깨","description":"raw-description-marker"}],
         "rows":[{"sizeLabel":"M","cells":[{"columnId":"21","value":46.25}]}]}
        """;
    private static final String NOT_FOUND = """
        {"dataHeader":{"success":false,"resultCode":"PRODUCT_001","resultMessage":"source-error-marker"},"dataBody":null}
        """;

    private final SupportPublicCatalogClient.ReadConfiguration config = new SupportPublicCatalogClient.ReadConfiguration();
    private final CircuitBreakerRegistry circuits = CircuitBreakerRegistry.of(CircuitBreakerConfig.custom().slidingWindowSize(4).minimumNumberOfCalls(4).build());

    @Test
    void readsPublicProductAndOptionsWithSafeSourceAndPreservesKoreanFallback() {
        var adapter = adapter((request, opts) -> {
            assertRequest(request, opts, PATH, "en");
            return response(request, 200, ok(PRODUCT));
        });
        var evidence = (Product) adapter.read(new Query(PRODUCT_ID, Language.EN, Resource.PRODUCT));
        assertThat(evidence.sourceId()).isEqualTo("public-product:" + PRODUCT_ID);
        assertThat(evidence.name()).isEqualTo("English name");
        assertThat(evidence.status()).isEqualTo(SaleStatus.STOP_SELLING);
        assertThat(evidence.optionGroups()).singleElement().satisfies(group -> {
            assertThat(group.id()).isEqualTo("11");
            assertThat(group.name()).isEqualTo("Color");
            assertThat(group.values()).singleElement().satisfies(value -> {
                assertThat(value.id()).isEqualTo("12");
                assertThat(value.name()).isEqualTo("국문 색상");
            });
        });
        assertThat(evidence.skus()).singleElement().satisfies(sku -> {
            assertThat(sku.id()).isEqualTo("13");
            assertThat(sku.optionValueIds()).containsExactly("12");
            assertThat(sku.status()).isEqualTo(SaleStatus.STOP_SELLING);
        });
        assertThat(evidence.toString()).doesNotContain("raw-html-marker", "raw-summary-marker", "example.invalid",
            "memberId", "unreviewed-material-marker");
    }

    @Test
    void readsPublishedSizeMeasurementsWithoutNoteAndDoesNotInventTranslationOrVersion() {
        var adapter = adapter((request, opts) -> {
            assertRequest(request, opts, PATH + "/size-chart", "ko");
            return response(request, 200, ok(CHART));
        });
        var chart = (SizeChart) adapter.read(new Query(PRODUCT_ID, Language.KO, Resource.SIZE_CHART));
        assertThat(chart.sourceId()).isEqualTo("public-size-chart:" + PRODUCT_ID);
        assertThat(chart.unit()).isEqualTo(Unit.CM);
        assertThat(chart.columns()).singleElement().satisfies(column -> {
            assertThat(column.id()).isEqualTo("21");
            assertThat(column.name()).isEqualTo("어깨");
        });
        assertThat(chart.rows()).singleElement().satisfies(row -> {
            assertThat(row.sizeLabel()).isEqualTo("M");
            assertThat(row.cells()).singleElement().satisfies(cell -> {
                assertThat(cell.columnId()).isEqualTo("21");
                assertThat(cell.value()).isEqualByComparingTo("46.25");
            });
        });
        assertThat(chart.toString()).doesNotContain("raw-note-marker", "raw-description-marker", "templateId", "version");
    }

    @ParameterizedTest
    @CsvSource({"PRODUCT,NOT_PUBLIC_OR_MISSING", "SIZE_CHART,NOT_PUBLIC_OR_MISSING"})
    void hiddenOrMissingProductUsesTheSamePublicResult(Resource resource, Missing expected) {
        var adapter = adapter((request, opts) -> response(request, 404, NOT_FOUND));
        assertThat(adapter.read(new Query(PRODUCT_ID, Language.KO, resource))).isEqualTo(expected);
    }

    @Test
    void publicProductWithNoChartIsDifferentFromAnUnavailableProduct() {
        var adapter = adapter((request, opts) -> response(request, 200, ok("null")));
        assertThat(adapter.read(new Query(PRODUCT_ID, Language.EN, Resource.SIZE_CHART))).isEqualTo(Missing.NO_SIZE_CHART);
        assertThat(adapter.read(new Query(PRODUCT_ID, Language.EN, Resource.PRODUCT))).isEqualTo(Missing.UNAVAILABLE);
    }

    @ParameterizedTest
    @EnumSource(Resource.class)
    void transportTimeoutDoesNotReturnFactsOrRetry(Resource resource) {
        AtomicInteger calls = new AtomicInteger();
        var adapter = adapter((request, opts) -> {
            calls.incrementAndGet();
            throw new SocketTimeoutException("source-error-marker");
        });
        assertThat(adapter.read(new Query(PRODUCT_ID, Language.EN, resource))).isEqualTo(Missing.TIMEOUT);
        assertThat(calls).hasValue(1);
    }

    @Test
    void feignBodyReadTimeoutDoesNotEscapeTheReadBoundary() {
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger closes = new AtomicInteger();
        var adapter = adapter((request, opts) -> {
            calls.incrementAndGet();
            return Response.builder().request(request).status(200).body(new InputStream() {
                @Override
                public int read() throws SocketTimeoutException {
                    throw new SocketTimeoutException("source-error-marker");
                }

                @Override
                public void close() {
                    closes.incrementAndGet();
                }
            }, 128).build();
        });
        assertThat(adapter.read(new Query(PRODUCT_ID, Language.EN, Resource.PRODUCT))).isEqualTo(Missing.TIMEOUT);
        assertThat(calls).hasValue(1);
        assertThat(closes.get()).isPositive();
    }

    @ParameterizedTest
    @ValueSource(ints = {301, 401, 403, 500, 503})
    void redirectAuthorizationAndServerErrorsAreUnavailable(int status) {
        AtomicInteger calls = new AtomicInteger();
        var adapter = adapter((request, opts) -> {
            calls.incrementAndGet();
            assertThat(opts.isFollowRedirects()).isFalse();
            return response(request, status, NOT_FOUND);
        });
        assertThat(adapter.read(new Query(PRODUCT_ID, Language.EN, Resource.PRODUCT))).isEqualTo(Missing.UNAVAILABLE);
        assertThat(calls).hasValue(1);
    }

    @ParameterizedTest
    @ValueSource(ints = {408, 504})
    void sourceTimeoutStatusDoesNotReturnFacts(int status) {
        var adapter = adapter((request, opts) -> response(request, status, NOT_FOUND));
        assertThat(adapter.read(new Query(PRODUCT_ID, Language.EN, Resource.PRODUCT))).isEqualTo(Missing.TIMEOUT);
    }

    @Test
    void malformedOversizedAndMismatchedResponsesDoNotBecomeEvidence() {
        var query = new Query(PRODUCT_ID, Language.EN, Resource.PRODUCT);
        for (String payload : List.of("", "{", ok(PRODUCT.replace(Long.toString(PRODUCT_ID), "1")),
            ok(PRODUCT.replace("\"9007199254740993\"", "9007199254740993")), ok(PRODUCT.replace("\"skuId\":\"13\"", "\"skuId\":\"-13\"")),
            ok(PRODUCT.replace("raw-html-marker", "x".repeat(4 * 1024 * 1024))))) {
            assertThat(adapter((request, opts) -> response(request, 200, payload)).read(query)).isEqualTo(Missing.UNAVAILABLE);
        }
        assertThat(adapter((request, opts) -> response(request, 404, "{}")).read(query)).isEqualTo(Missing.UNAVAILABLE);
        assertThat(adapter((request, opts) -> response(request, 200, "{\"dataHeader\":{\"success\":true}}"))
            .read(new Query(PRODUCT_ID, Language.EN, Resource.SIZE_CHART))).isEqualTo(Missing.UNAVAILABLE);
    }

    @Test
    void allowedLongKoreanHtmlDoesNotHideStructuredEvidence() {
        var query = new Query(PRODUCT_ID, Language.EN, Resource.PRODUCT);
        var payload = ok(PRODUCT.replace("raw-html-marker", "가".repeat(180_000)));
        assertThat(adapter((request, opts) -> response(request, 200, payload)).read(query)).isInstanceOf(Product.class);
    }

    @Test
    void contradictoryOrIncompleteFactsHaveNoSource() {
        var productQuery = new Query(PRODUCT_ID, Language.EN, Resource.PRODUCT);
        var chartQuery = new Query(PRODUCT_ID, Language.EN, Resource.SIZE_CHART);
        for (String payload : List.of(ok(PRODUCT).replace("\"success\":true", "\"success\":true,\"resultCode\":\"SECURITY_005\""),
            ok(PRODUCT) + " {}", ok(PRODUCT.replace("\"optionValueIds\":[\"12\"]", "\"optionValueIds\":[\"999\"]")))) {
            assertThat(adapter((request, opts) -> response(request, 200, payload)).read(productQuery)).isEqualTo(Missing.UNAVAILABLE);
        }
        for (String payload : List.of(
            ok(CHART.replace("\"cells\":[{\"columnId\":\"21\",\"value\":46.25}]", "\"cells\":[]")),
            ok(CHART.replace("\"columnId\":\"21\",\"value\":46.25", "\"columnId\":\"999\",\"value\":46.25")))) {
            assertThat(adapter((request, opts) -> response(request, 200, payload)).read(chartQuery)).isEqualTo(Missing.UNAVAILABLE);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "10000", "46.251"})
    void unsupportedMeasurementHasNoSource(String value) {
        var payload = ok(CHART.replace("46.25", value));
        var query = new Query(PRODUCT_ID, Language.EN, Resource.SIZE_CHART);
        assertThat(adapter((request, opts) -> response(request, 200, payload)).read(query)).isEqualTo(Missing.UNAVAILABLE);
    }

    @Test
    void requestUsesOnlyTypedProductResourceAndPublicClientConfiguration() {
        assertThatThrownBy(() -> new Query(0, Language.KO, Resource.PRODUCT)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Query(-1, Language.KO, Resource.SIZE_CHART)).isInstanceOf(IllegalArgumentException.class);
        var contract = SupportPublicCatalogClient.class.getAnnotation(FeignClient.class);
        assertThat(contract.configuration()).containsExactly(SupportPublicCatalogClient.ReadConfiguration.class);
        assertThat(config.catalogReadLogging()).isEqualTo(feign.Logger.Level.NONE);
    }

    @ParameterizedTest
    @CsvSource({"500,UNAVAILABLE", "503,UNAVAILABLE", "504,TIMEOUT", "408,TIMEOUT"})
    void repeatedSourceFailuresOpenTheCircuitAndStopCalling(int status, Missing expected) {
        var calls = new AtomicInteger();
        var adapter = adapter((request, opts) -> {
            calls.incrementAndGet();
            return response(request, status, NOT_FOUND);
        });
        for (int i = 0; i < 4; i++) {
            assertThat(adapter.read(new Query(PRODUCT_ID, Language.KO, Resource.PRODUCT))).isEqualTo(expected);
        }
        assertThat(circuit().getState()).isEqualTo(CircuitBreaker.State.OPEN);
        assertThat(adapter.read(new Query(PRODUCT_ID, Language.KO, Resource.SIZE_CHART))).isEqualTo(Missing.UNAVAILABLE);
        assertThat(calls).hasValue(4);
    }

    @Test
    void connectionAndReadFailuresAreCountedAsSourceFailures() {
        var refused = adapter((request, opts) -> {
            throw new IOException("source-error-marker");
        });
        var slow = adapter((request, opts) -> {
            throw new SocketTimeoutException("source-error-marker");
        });
        for (int i = 0; i < 2; i++) {
            assertThat(refused.read(new Query(PRODUCT_ID, Language.KO, Resource.PRODUCT))).isEqualTo(Missing.UNAVAILABLE);
            assertThat(slow.read(new Query(PRODUCT_ID, Language.KO, Resource.PRODUCT))).isEqualTo(Missing.TIMEOUT);
        }
        assertThat(circuit().getState()).isEqualTo(CircuitBreaker.State.OPEN);
    }

    @Test
    void oneProductsMissingOrMalformedResponseNeverBlocksOtherProducts() {
        var adapter = adapter((request, opts) -> {
            if (!request.url().endsWith("/" + PRODUCT_ID)) {
                return request.url().endsWith("/1") ? response(request, 404, NOT_FOUND) : response(request, 200, "not-json");
            }
            return response(request, 200, ok(PRODUCT));
        });
        for (int i = 0; i < 10; i++) {
            assertThat(adapter.read(new Query(1, Language.KO, Resource.PRODUCT))).isEqualTo(Missing.NOT_PUBLIC_OR_MISSING);
            assertThat(adapter.read(new Query(2, Language.KO, Resource.PRODUCT))).isEqualTo(Missing.UNAVAILABLE);
        }
        assertThat(circuit().getMetrics().getNumberOfFailedCalls()).isZero();
        assertThat(adapter.read(new Query(PRODUCT_ID, Language.KO, Resource.PRODUCT))).isInstanceOf(Product.class);
    }

    @Test
    void productServiceCircuitIsConfiguredWithASmallWindow() throws IOException {
        var yaml = new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yml"));
        String prefix = "resilience4j.circuitbreaker.instances." + circuit().getName();
        assertThat(yaml).anySatisfy(source -> {
            assertThat(source.getProperty(prefix + ".sliding-window-size")).isEqualTo(20);
            assertThat(source.getProperty(prefix + ".minimum-number-of-calls")).isEqualTo(10);
        });
    }

    private CircuitBreaker circuit() {
        return circuits.circuitBreaker("product-service");
    }

    private PublicCatalogEvidenceClientAdapter adapter(Client transport) {
        var client = Feign.builder().contract(new SpringMvcContract()).client(transport)
            .options(config.catalogReadOptions()).retryer(config.catalogReadRetryer()).logLevel(config.catalogReadLogging())
            .target(SupportPublicCatalogClient.class, "http://product-service");
        return new PublicCatalogEvidenceClientAdapter(client, circuits);
    }

    private static void assertRequest(Request request, Request.Options options, String path, String language) {
        assertThat(request.url()).isEqualTo(path);
        assertThat(request.httpMethod()).isEqualTo(Request.HttpMethod.GET);
        assertThat(request.body()).isNull();
        assertThat(request.headers()).containsOnlyKeys("Accept-Language");
        assertThat(request.headers().get("Accept-Language")).containsExactly(language);
        assertThat(options.connectTimeoutMillis()).isEqualTo(2000);
        assertThat(options.readTimeoutMillis()).isEqualTo(3000);
        assertThat(options.isFollowRedirects()).isFalse();
    }

    private static String ok(String payload) {
        return "{\"dataHeader\":{\"success\":true},\"dataBody\":" + payload + "}";
    }

    private static Response response(Request request, int status, String body) {
        return Response.builder().request(request).status(status).body(body, StandardCharsets.UTF_8).build();
    }
}
