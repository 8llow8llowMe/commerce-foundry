package com.commercefoundry.domainlayer.migration.adapter.out.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.commercefoundry.domainlayer.migration.adapter.out.client.feign.Cafe24DetailImageReplacementClient;
import com.commercefoundry.domainlayer.migration.adapter.out.client.feign.Cafe24DetailImageReplacementClient.ApprovedImage;
import com.commercefoundry.domainlayer.migration.adapter.out.client.feign.Cafe24DetailImageReplacementClient.ReplacementRequest;
import com.commercefoundry.domainlayer.migration.adapter.out.client.support.Cafe24DetailImageReplacementInternalResponseSupport;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24DetailImageReplacementPort.Approval;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24DetailImageReplacementPort.Replaced;
import com.commercefoundry.security.internal.client.InternalFeignClientConfiguration;
import feign.FeignException;
import feign.Request;
import feign.RetryableException;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.cloud.openfeign.support.SpringMvcContract;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.json.JsonMapper;

/** product-service 응답은 합성 값이다. */
class Cafe24DetailImageReplacementClientAdapterTest {

    private static final long PRODUCT_ID = 7301L;
    private static final String KEY = "products/migrated/" + "b".repeat(64) + ".png";
    private static final List<Approval> APPROVALS = List.of(new Approval("a".repeat(64), KEY), new Approval("c".repeat(64), KEY));
    private static final String REMOTE_TEXT = "synthetic-raw-remote-data";
    private static final String VALID = """
        {"dataHeader":{"success":true,"resultCode":null,"resultMessage":null},
         "dataBody":{"productId":"7301","version":4,"replacedReferences":2,"unresolvedReferences":3,"unconfirmedReferences":1,"sanitized":true}}
        """;
    private static final String COUNTED = VALID.replace("\"replacedReferences\":2", "\"replacedReferences\":3,\"replacedImages\":2");

    private final Cafe24DetailImageReplacementClient client = mock(Cafe24DetailImageReplacementClient.class);
    private final CircuitBreakerRegistry circuits = CircuitBreakerRegistry.ofDefaults();
    private final Cafe24DetailImageReplacementClientAdapter adapter = new Cafe24DetailImageReplacementClientAdapter(
        client, new Cafe24DetailImageReplacementInternalResponseSupport(circuits));

    @Test
    void callsTheProductEndpointWithTheServiceTokenAndWaitsLongerThanItsWorstCase() {
        assertThat(new SpringMvcContract().parseAndValidateMetadata(Cafe24DetailImageReplacementClient.class)).singleElement().satisfies(call -> {
            assertThat(call.template().method()).isEqualTo("POST");
            assertThat(call.template().path()).isEqualTo("/internal/v1/products/{productId}/detail-image-replacement");
        });
        var annotation = Cafe24DetailImageReplacementClient.class.getAnnotation(FeignClient.class);
        assertThat(annotation.contextId()).isEqualTo("cafe24DetailImageReplacementClient");
        assertThat(annotation.configuration()).containsExactly(InternalFeignClientConfiguration.class);

        new ApplicationContextRunner().withInitializer(new ConfigDataApplicationContextInitializer()).run(context -> {
            var environment = context.getEnvironment();
            // product-service 의 최악은 확인 예산 60초, 마지막 키의 저장소 호출 8초 × 3, 본문 조회 · 저장 트랜잭션 5초 × 2 다.
            assertThat(environment.getProperty("spring.cloud.openfeign.client.config.cafe24DetailImageReplacementClient.read-timeout", Integer.class))
                .isGreaterThan(94_000);
            assertThat(environment.getProperty("resilience4j.circuitbreaker.instances.product-detail-image-replacement.base-config")).isEqualTo("default");
        });
    }

    @Test
    void sendsOnlyTheVersionAndApprovalsAndReadsTheCounts() {
        respond(VALID);

        assertThat(adapter.replace(PRODUCT_ID, 3, APPROVALS)).isEqualTo(new Replaced(4, 2, null, 3, 1, true));

        var request = new ReplacementRequest(3, List.of(new ApprovedImage("a".repeat(64), KEY), new ApprovedImage("c".repeat(64), KEY)));
        verify(client).replace(PRODUCT_ID, request);
        assertThat(JsonMapper.builder().build().valueToTree(request).toString())
            .isEqualTo("{\"version\":3,\"approvals\":[{\"sourceSha256\":\"" + "a".repeat(64) + "\",\"storageKey\":\"" + KEY + "\"},"
                + "{\"sourceSha256\":\"" + "c".repeat(64) + "\",\"storageKey\":\"" + KEY + "\"}]}");
        assertThat(request.toString()).doesNotContain(KEY);
    }

    @Test
    void acceptsAnUnchangedVersionOnlyWhenNothingWasReplaced() {
        respond(VALID.replace("\"version\":4", "\"version\":3").replace("\"replacedReferences\":2", "\"replacedReferences\":0"));

        assertThat(adapter.replace(PRODUCT_ID, 3, APPROVALS)).isEqualTo(new Replaced(3, 0, null, 3, 1, true));
    }

    /** 칸이 없는 응답은 {@link #VALID} 다. 이미 바뀐 본문을 실패로 만들지 않고 모름으로 둔다. */
    @Test
    void readsTheReplacedImageCountOnlyWhenTheProductServiceSendsIt() {
        respond(COUNTED);
        assertThat(adapter.replace(PRODUCT_ID, 3, APPROVALS)).isEqualTo(new Replaced(4, 3, 2L, 3, 1, true));

        respond(COUNTED.replace("\"version\":4", "\"version\":3").replace("\"replacedReferences\":3", "\"replacedReferences\":0")
            .replace("\"replacedImages\":2", "\"replacedImages\":0"));
        assertThat(adapter.replace(PRODUCT_ID, 3, APPROVALS)).isEqualTo(new Replaced(3, 0, 0L, 3, 1, true));

        respond(VALID);
        assertThat(adapter.replace(PRODUCT_ID, 3, APPROVALS).replacedImages()).isNull();
    }

    /** 승인은 2건이다. 3 은 참조 수(3)를 넘지 않지만 보낸 승인보다 많다. */
    @ParameterizedTest
    @CsvSource({"4, -1", "4, 1.5", "4, '\"2\"'", "4, null", "4, 0", "4, 3", "3, 1"})
    void reportsAnImpossibleImageCountAsPossiblyApplied(int version, String images) {
        String body = COUNTED.replace("\"replacedImages\":2", "\"replacedImages\":" + images);
        respond(version == 4 ? body : body.replace("\"version\":4", "\"version\":3").replace("\"replacedReferences\":3", "\"replacedReferences\":0"));

        assertFailure(MigrationErrorCode.DETAIL_IMAGE_REPLACEMENT_UNVERIFIED);
    }

    @Test
    void reportsMoreImagesThanReplacedReferencesAsPossiblyApplied() {
        respond(COUNTED.replace("\"replacedReferences\":3", "\"replacedReferences\":1"));

        assertFailure(MigrationErrorCode.DETAIL_IMAGE_REPLACEMENT_UNVERIFIED);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
        "productId":"7301"           | "productId":"7302"
        "productId":"7301"           | "productId":7301
        "version":4                  | "version":3
        "version":4                  | "version":2
        "version":4                  | "version":"4"
        "replacedReferences":2       | "replacedReferences":0
        "replacedReferences":2       | "replacedReferences":-1
        "replacedReferences":2       | "replacedReferences":1.5
        "replacedReferences":2       | "replaced":2
        "unresolvedReferences":3     | "unresolvedReferences":0
        "unresolvedReferences":3     | "unresolvedReferences":null
        "unconfirmedReferences":1    | "unconfirmedReferences":-1
        "sanitized":true             | "sanitized":"true"
        "success":true               | "success":false
        "dataBody"                   | "data"
        """, quoteCharacter = '`')
    void reportsAMismatchedSuccessAsPossiblyApplied(String original, String changed) {
        assertThat(VALID).contains(original);
        respond(VALID.replace(original, changed));

        assertFailure(MigrationErrorCode.DETAIL_IMAGE_REPLACEMENT_UNVERIFIED);
    }

    @Test
    void reportsOtherSuccessStatusesAndUnreadableBodiesAsPossiblyApplied() {
        doReturn(ResponseEntity.noContent().build()).when(client).replace(anyLong(), any());
        assertFailure(MigrationErrorCode.DETAIL_IMAGE_REPLACEMENT_UNVERIFIED);

        respond(REMOTE_TEXT);
        assertFailure(MigrationErrorCode.DETAIL_IMAGE_REPLACEMENT_UNVERIFIED);
    }

    @ParameterizedTest
    @CsvSource({
        "409, PRODUCT_DETAIL_IMAGE_001, DETAIL_IMAGE_PRODUCT_DISABLED",
        "409, PRODUCT_010, DETAIL_IMAGE_PRODUCT_CHANGED",
        "409, PRODUCT_DETAIL_IMAGE_003, DETAIL_IMAGE_BODY_REFUSED",
        "409, PRODUCT_DETAIL_IMAGE_004, DETAIL_IMAGE_BODY_TOO_LONG",
        "409, PRODUCT_999, DETAIL_IMAGE_REPLACEMENT_REJECTED",
        "404, PRODUCT_001, DETAIL_IMAGE_PRODUCT_NOT_FOUND",
        "404, COMMON_404, DETAIL_IMAGE_REPLACEMENT_REJECTED",
        "400, PRODUCT_DETAIL_IMAGE_104, DETAIL_IMAGE_REPLACEMENT_REJECTED",
        "403, SECURITY_002, DETAIL_IMAGE_REPLACEMENT_REJECTED",
        "408, COMMON_408, DETAIL_IMAGE_REPLACEMENT_UNAVAILABLE",
        "429, COMMON_429, DETAIL_IMAGE_REPLACEMENT_UNAVAILABLE",
        "503, PRODUCT_DETAIL_IMAGE_002, DETAIL_IMAGE_REPLACEMENT_UNAVAILABLE"
    })
    void translatesHttpErrorsIntoCodes(int status, String remoteCode, MigrationErrorCode expected) {
        String body = "{\"dataHeader\":{\"success\":false,\"resultCode\":\"" + remoteCode + "\",\"resultMessage\":\"" + REMOTE_TEXT + "\"}}";
        when(client.replace(anyLong(), any())).thenThrow(httpError(status, body));

        assertFailure(expected);
    }

    @Test
    void treatsTimeoutsAndAnOpenCircuitAsUnknownAndLogsOnlyTheCauseType() {
        var logger = (Logger) LoggerFactory.getLogger(Cafe24DetailImageReplacementInternalResponseSupport.class);
        var logs = new ListAppender<ILoggingEvent>();
        logs.start();
        logger.addAppender(logs);
        try {
            when(client.replace(anyLong(), any())).thenThrow(new RetryableException(
                -1, REMOTE_TEXT, Request.HttpMethod.POST, new SocketTimeoutException(REMOTE_TEXT), (Long) null, request()));
            assertFailure(MigrationErrorCode.DETAIL_IMAGE_REPLACEMENT_UNAVAILABLE);

            // 조회 서킷이 아니라 교체 전용 서킷만 본다.
            circuits.circuitBreaker("product-detail-image-replacement").transitionToOpenState();
            reset(client);
            assertFailure(MigrationErrorCode.DETAIL_IMAGE_REPLACEMENT_UNAVAILABLE);
            verifyNoInteractions(client);
        } finally {
            logger.detachAppender(logs);
        }
        assertThat(logs.list).extracting(ILoggingEvent::getFormattedMessage).containsExactly(
            "cafe24 detail image replacement failed. causeType=RetryableException",
            "cafe24 detail image replacement failed. causeType=CallNotPermittedException");
        assertThat(logs.list).allMatch(event -> event.getThrowableProxy() == null);
    }

    private void respond(String body) {
        doReturn(ResponseEntity.ok(body.getBytes(StandardCharsets.UTF_8))).when(client).replace(anyLong(), any());
    }

    private void assertFailure(MigrationErrorCode expected) {
        var failure = catchThrowableOfType(MigrationException.class, () -> adapter.replace(PRODUCT_ID, 3, APPROVALS));
        assertThat(failure.getErrorCode()).isEqualTo(expected);
        assertThat(failure).hasNoCause();
        assertThat(failure.getMessage()).doesNotContain(REMOTE_TEXT, KEY);
    }

    private static FeignException httpError(int status, String body) {
        return FeignException.errorStatus("replace", feign.Response.builder().status(status).reason(REMOTE_TEXT)
            .request(request()).body(body, StandardCharsets.UTF_8).build());
    }

    private static Request request() {
        return Request.create(Request.HttpMethod.POST, "http://product-service", Map.of(), null, StandardCharsets.UTF_8, null);
    }
}
