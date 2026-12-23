package com.commercefoundry.domainlayer.migration.adapter.out.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.commercefoundry.domainlayer.migration.adapter.out.client.feign.Cafe24DetailImageSourceClient;
import com.commercefoundry.domainlayer.migration.adapter.out.client.support.Cafe24DetailImageSourceInternalResponseSupport;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24DetailImageSourceQueryPort.Source;
import com.commercefoundry.security.internal.client.InternalFeignClientConfiguration;
import feign.FeignException;
import feign.Request;
import feign.RetryableException;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.cloud.openfeign.support.SpringMvcContract;
import org.springframework.http.ResponseEntity;

/** product-service 응답은 합성 값이다. 해시는 sha256("https://images.example.com/detail/1.jpg") · 2.jpg 다. */
class Cafe24DetailImageSourceClientAdapterTest {

    private static final long PRODUCT_ID = 7301L;
    private static final String FIRST = "https://images.example.com/detail/1.jpg";
    private static final String FIRST_HASH = "5a719552dedda95a516a036f45567ae3e5250a2abb15a3e9d95f4d9c57dc14ac";
    private static final String SECOND = "https://images.example.com/detail/2.jpg";
    private static final String SECOND_HASH = "d071146fa9dfe59a278ae7e1ae7b4b670010dca84145aaac12e662a2fd9d3e5f";
    private static final String REMOTE_TEXT = "synthetic-raw-remote-data";
    private static final String VALID = """
        {"dataHeader":{"success":true,"resultCode":null,"resultMessage":null},
         "dataBody":{"productId":"7301","version":3,"sources":[{"sourceSha256":"%s","source":"%s"}],"unresolvedReferences":4,"truncated":false}}
        """.formatted(FIRST_HASH, FIRST);

    private final Cafe24DetailImageSourceClient client = mock(Cafe24DetailImageSourceClient.class);
    private final CircuitBreakerRegistry circuits = CircuitBreakerRegistry.ofDefaults();
    private final Cafe24DetailImageSourceClientAdapter adapter = new Cafe24DetailImageSourceClientAdapter(
        client, new Cafe24DetailImageSourceInternalResponseSupport(circuits));

    @Test
    void callsTheProductEndpointWithTheInternalServiceTokenConfiguration() {
        assertThat(new SpringMvcContract().parseAndValidateMetadata(Cafe24DetailImageSourceClient.class)).singleElement().satisfies(call -> {
            assertThat(call.template().method()).isEqualTo("GET");
            assertThat(call.template().path()).isEqualTo("/internal/v1/products/{productId}/detail-image-sources");
        });
        assertThat(Cafe24DetailImageSourceClient.class.getAnnotation(FeignClient.class).configuration())
            .containsExactly(InternalFeignClientConfiguration.class);
    }

    @Test
    void keepsSourceOrderVersionAndTruncation() {
        respond(VALID.replace("}],", "},{\"sourceSha256\":\"" + SECOND_HASH + "\",\"source\":\"" + SECOND + "\"}],")
            .replace("\"truncated\":false", "\"truncated\":true,\"later\":\"ignored\""));

        var found = adapter.findSources(PRODUCT_ID);

        assertThat(found.productId()).isEqualTo(PRODUCT_ID);
        assertThat(found.version()).isEqualTo(3);
        assertThat(found.truncated()).isTrue();
        assertThat(found.sources()).containsExactly(new Source(FIRST_HASH, FIRST), new Source(SECOND_HASH, SECOND));
        assertThat(found.toString() + found.sources()).doesNotContain("example.com", FIRST_HASH);
    }

    @Test
    void acceptsAnEmptyListing() {
        respond(VALID.replaceFirst("\"sources\":\\[.*?]", "\"sources\":[]"));

        assertThat(adapter.findSources(PRODUCT_ID).sources()).isEmpty();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
        "success":true           | "success":false
        "resultCode":null        | "resultCode":"PRODUCT_001"
        "productId":"7301"       | "productId":"7302"
        "productId":"7301"       | "productId":7301
        "productId":"7301",      | ''
        "version":3              | "version":"3"
        "version":3              | "version":-1
        "version":3,             | ''
        "unresolvedReferences":4, | ''
        ,"truncated":false       | ''
        "truncated":false        | "truncated":"false"
        "sources":[              | "others":[
        detail/1.jpg             | detail/3.jpg
        "source":"               | "url":"
        "sourceSha256":"         | "sourceSha256":"0
        "sourceSha256":"         | "hash":"
        "version":3              | "version":3,"version":4
        """)
    void refusesMissingOrMismatchedFieldsWithoutRetry(String original, String changed) {
        assertThat(VALID).contains(original);
        respond(VALID.replace(original, changed));

        assertFailure(MigrationErrorCode.DETAIL_IMAGE_SOURCES_REJECTED);
    }

    @Test
    void refusesDuplicatesOversizedListingsAndOtherBodies() throws NoSuchAlgorithmException {
        respond(VALID.replace("}],", "},{\"sourceSha256\":\"" + FIRST_HASH + "\",\"source\":\"" + FIRST + "\"}],"));
        assertFailure(MigrationErrorCode.DETAIL_IMAGE_SOURCES_REJECTED);

        String many = IntStream.rangeClosed(0, 100).mapToObj(no -> "{}").collect(Collectors.joining(","));
        respond(VALID.replaceFirst("\"sources\":\\[.*?]", "\"sources\":[" + many + "]"));
        assertFailure(MigrationErrorCode.DETAIL_IMAGE_SOURCES_REJECTED);

        String tooLong = FIRST + "?" + "a".repeat(2048);
        respond(VALID.replace(FIRST_HASH, sha256(tooLong)).replace(FIRST, tooLong));
        assertFailure(MigrationErrorCode.DETAIL_IMAGE_SOURCES_REJECTED);

        respond("{} {}");
        assertFailure(MigrationErrorCode.DETAIL_IMAGE_SOURCES_REJECTED);

        when(client.detailImageSources(PRODUCT_ID)).thenReturn(ResponseEntity.noContent().build());
        assertFailure(MigrationErrorCode.DETAIL_IMAGE_SOURCES_REJECTED);
    }

    @ParameterizedTest
    @CsvSource({
        "409, PRODUCT_DETAIL_IMAGE_001, DETAIL_IMAGE_PRODUCT_DISABLED",
        "409, PRODUCT_010, DETAIL_IMAGE_SOURCES_REJECTED",
        "404, PRODUCT_001, DETAIL_IMAGE_PRODUCT_NOT_FOUND",
        "404, COMMON_404, DETAIL_IMAGE_SOURCES_REJECTED",
        "403, SECURITY_002, DETAIL_IMAGE_SOURCES_REJECTED",
        "408, COMMON_408, DETAIL_IMAGE_SOURCES_UNAVAILABLE",
        "429, COMMON_429, DETAIL_IMAGE_SOURCES_UNAVAILABLE",
        "503, PRODUCT_DETAIL_IMAGE_002, DETAIL_IMAGE_SOURCES_UNAVAILABLE",
        "500, COMMON_500, DETAIL_IMAGE_SOURCES_UNAVAILABLE"
    })
    void translatesHttpErrorsIntoCodesWithAFixedRetryDecision(int status, String remoteCode, MigrationErrorCode expected) {
        String body = "{\"dataHeader\":{\"success\":false,\"resultCode\":\"" + remoteCode + "\",\"resultMessage\":\"" + REMOTE_TEXT + "\"}}";
        when(client.detailImageSources(PRODUCT_ID)).thenThrow(httpError(status, body));

        assertFailure(expected);
    }

    @Test
    void doesNotTreatAMalformedConflictAsDisabled() {
        when(client.detailImageSources(PRODUCT_ID)).thenThrow(httpError(409, REMOTE_TEXT));

        assertFailure(MigrationErrorCode.DETAIL_IMAGE_SOURCES_REJECTED);
    }

    @Test
    void treatsTimeoutsAndAnOpenCircuitAsTransientAndLogsOnlyTheCauseType() {
        var logger = (Logger) LoggerFactory.getLogger(Cafe24DetailImageSourceInternalResponseSupport.class);
        var logs = new ListAppender<ILoggingEvent>();
        logs.start();
        logger.addAppender(logs);
        try {
            when(client.detailImageSources(PRODUCT_ID)).thenThrow(new RetryableException(
                -1, REMOTE_TEXT, Request.HttpMethod.GET, new SocketTimeoutException(REMOTE_TEXT), (Long) null, request()));
            assertFailure(MigrationErrorCode.DETAIL_IMAGE_SOURCES_UNAVAILABLE);

            circuits.circuitBreaker("product-service").transitionToOpenState();
            reset(client);
            assertFailure(MigrationErrorCode.DETAIL_IMAGE_SOURCES_UNAVAILABLE);
            verifyNoInteractions(client);
        } finally {
            logger.detachAppender(logs);
        }
        assertThat(logs.list).extracting(ILoggingEvent::getFormattedMessage).containsExactly(
            "cafe24 detail image source lookup failed. causeType=RetryableException",
            "cafe24 detail image source lookup failed. causeType=CallNotPermittedException");
        assertThat(logs.list).allMatch(event -> event.getThrowableProxy() == null);
    }

    private void respond(String body) {
        doReturn(ResponseEntity.ok(body.getBytes(StandardCharsets.UTF_8))).when(client).detailImageSources(PRODUCT_ID);
    }

    private void assertFailure(MigrationErrorCode expected) {
        var failure = catchThrowableOfType(MigrationException.class, () -> adapter.findSources(PRODUCT_ID));
        assertThat(failure.getErrorCode()).isEqualTo(expected);
        assertThat(failure).hasNoCause();
        assertThat(failure.getMessage()).doesNotContain(REMOTE_TEXT, "example.com");
    }

    private static String sha256(String value) throws NoSuchAlgorithmException {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    }

    private static FeignException httpError(int status, String body) {
        return FeignException.errorStatus("detailImageSources", feign.Response.builder().status(status).reason(REMOTE_TEXT)
            .request(request()).body(body, StandardCharsets.UTF_8).build());
    }

    private static Request request() {
        return Request.create(Request.HttpMethod.GET, "http://product-service", Map.of(), null, StandardCharsets.UTF_8, null);
    }
}
