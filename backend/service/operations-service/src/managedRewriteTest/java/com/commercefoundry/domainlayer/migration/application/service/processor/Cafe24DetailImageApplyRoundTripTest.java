package com.commercefoundry.domainlayer.migration.application.service.processor;

import static com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ManagedImageDraftRoundTripTest.img;
import static com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ManagedImageDraftRoundTripTest.productClient;
import static com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ManagedImageDraftRoundTripTest.stageClient;
import static com.commercefoundry.domainlayer.migration.application.service.processor.ManagedRewriteProductFixture.PRODUCT_ID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobExecutionException;
import com.commercefoundry.domainlayer.job.domain.model.JobSucceededResult;
import com.commercefoundry.domainlayer.migration.adapter.out.client.Cafe24DetailImageReplacementClientAdapter;
import com.commercefoundry.domainlayer.migration.adapter.out.client.Cafe24DetailImageSourceClientAdapter;
import com.commercefoundry.domainlayer.migration.adapter.out.client.storage.Cafe24ManagedImageS3StorageAdapter;
import com.commercefoundry.domainlayer.migration.adapter.out.client.support.Cafe24DetailImageReplacementInternalResponseSupport;
import com.commercefoundry.domainlayer.migration.adapter.out.client.support.Cafe24DetailImageSourceInternalResponseSupport;
import com.commercefoundry.domainlayer.migration.application.command.Cafe24DetailImageApplyRegisterCommand;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ManagedImageFetchValidator.RawResponse;
import com.commercefoundry.global.properties.Cafe24DetailImageProperties;
import com.commercefoundry.storage.client.ObjectStorageClient;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.io.ByteArrayInputStream;
import java.net.InetAddress;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import software.amazon.awssdk.services.s3.S3Client;
import tools.jackson.databind.json.JsonMapper;

/** #678 취득 작업의 결과가 승인을 거쳐 등록된 상품 본문까지 이어지는 합성 왕복. 원본 서버와 상품 저장만 메모리이고 나머지는 두 서비스의 구현이다. */
@Timeout(30)
class Cafe24DetailImageApplyRoundTripTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String HOST = "catalog-images.example.test";
    private static final String PNG_SOURCE = "https://" + HOST + "/chart.png";
    private static final String JPEG_SOURCE = "https://" + HOST + "/detail.jpg";
    private static final String MISSING_SOURCE = "https://" + HOST + "/missing.png";
    private static final String MEDIA = "https://media.example.test";
    private static final String ALREADY_MANAGED = MEDIA + "/products/migrated/" + "b".repeat(64) + ".webp";
    private static final Map<String, byte[]> IMAGES = Map.of(
        "/chart.png", HexFormat.of().parseHex("89504e470d0a1a0a0000000d49484452"), "/detail.jpg", HexFormat.of().parseHex("ffd8ffe000104a464946000101"));

    private final CircuitBreakerRegistry circuits = CircuitBreakerRegistry.ofDefaults();
    private final Cafe24DetailImageProperties properties = new Cafe24DetailImageProperties(true, List.of(HOST), MEDIA, 20, Duration.ofMinutes(30),
        Duration.ofSeconds(3), Duration.ofSeconds(3), Duration.ofSeconds(5), Duration.ofSeconds(20), null);
    private ManagedRewriteObjectGateway gateway;
    private S3Client stageClient;
    private ObjectStorageClient productStorage;
    private ManagedRewriteProductFixture product;

    @BeforeEach
    void start() throws Exception {
        gateway = new ManagedRewriteObjectGateway();
        stageClient = stageClient(gateway.endpoint());
        productStorage = productClient(gateway.endpoint());
        product = new ManagedRewriteProductFixture("<p>국문</p>" + img(PNG_SOURCE) + img(MISSING_SOURCE) + img(PNG_SOURCE),
            "<p>English</p>" + img(JPEG_SOURCE) + img(ALREADY_MANAGED), productStorage, MEDIA);
    }

    @AfterEach
    void stop() throws Exception {
        ((AutoCloseable) productStorage).close();
        stageClient.close();
        gateway.close();
    }

    @Test
    void carriesTheTransferResultThroughApprovalIntoTheRegisteredBody() {
        String transferred = transfer();
        String payload = approve(transferred);

        assertThat(apply(payload)).isEqualTo(new Cafe24DetailImageApplyResult(1, "7301", "42", 4, 3, 1, 0, false));

        var managed = JSON.readValue(transferred, Cafe24DetailImageTransferResult.class).staged().stream()
            .map(image -> MEDIA + "/" + image.storageKey()).toList();
        assertThat(managed).hasSize(2);
        assertThat(product.product().descriptionHtml()).containsOnlyOnce(MISSING_SOURCE).contains(managed.getFirst()).doesNotContain(PNG_SOURCE);
        assertThat(product.product().descriptionHtmlEn()).contains(managed.getLast(), ALREADY_MANAGED).doesNotContain(JPEG_SOURCE);

        // 같은 승인을 다시 실행해도 바꿀 참조가 없고 본문은 그대로다.
        var applied = product.product();
        assertThat(apply(payload)).isEqualTo(new Cafe24DetailImageApplyResult(1, "7301", "42", 4, 0, 1, 0, false));
        assertThat(product.product()).isEqualTo(applied);
        assertThat(product.saves()).isOne();
    }

    @Test
    void recoversFromAConcurrentEditAndALostResponseWithTheSameApproval() {
        String payload = approve(transfer());
        product.editBeforeNextReplacement();
        assertRetryable(payload, MigrationErrorCode.DETAIL_IMAGE_PRODUCT_CHANGED);
        assertThat(product.saves()).isZero();
        assertThat(product.product().descriptionHtml()).contains(PNG_SOURCE);

        product.loseNextResponse();
        assertRetryable(payload, MigrationErrorCode.DETAIL_IMAGE_REPLACEMENT_UNAVAILABLE);
        assertThat(product.saves()).isOne();

        assertThat(apply(payload)).isEqualTo(new Cafe24DetailImageApplyResult(1, "7301", "42", 5, 0, 1, 0, false));
        assertThat(product.saves()).isOne();
    }

    private String transfer() {
        var staging = new Cafe24DetailImageStagingProcessor(properties, new Cafe24ManagedImageS3StorageAdapter(stageClient, ManagedRewriteObjectGateway.BUCKET),
            host -> List.of(InetAddress.getByAddress(HexFormat.of().parseHex("97582c0b"))), request -> respond(request.requestTarget()));
        var handler = new Cafe24DetailImageTransferJobProcessor(properties, sources(), staging, JSON);
        return handler.execute(execution(JSON.writeValueAsString(new Cafe24DetailImageTransferJobPayload(12, PRODUCT_ID, "request")))).resultJson();
    }

    private String approve(String transferred) {
        return new Cafe24DetailImageApplyRegistrationProcessor(properties, JSON).prepare(
            new Cafe24DetailImageApplyRegisterCommand(12, "detail-image-request-0001", 42),
            Optional.of(new JobSucceededResult(Cafe24DetailImageTransferJobProcessor.TYPE, transferred))).payloadJson();
    }

    private Cafe24DetailImageApplyResult apply(String payload) {
        return JSON.readValue(applyHandler().execute(execution(payload)).resultJson(), Cafe24DetailImageApplyResult.class);
    }

    private void assertRetryable(String payload, MigrationErrorCode code) {
        var failure = catchThrowableOfType(JobExecutionException.class, () -> applyHandler().execute(execution(payload)));
        assertThat(failure.getErrorCode()).isEqualTo(code.getCode());
        assertThat(failure.isRetryable()).isTrue();
    }

    private Cafe24DetailImageApplyJobProcessor applyHandler() {
        return new Cafe24DetailImageApplyJobProcessor(properties, sources(),
            new Cafe24DetailImageReplacementClientAdapter(product, new Cafe24DetailImageReplacementInternalResponseSupport(circuits)), JSON);
    }

    private Cafe24DetailImageSourceClientAdapter sources() {
        return new Cafe24DetailImageSourceClientAdapter(product, new Cafe24DetailImageSourceInternalResponseSupport(circuits));
    }

    private static JobExecution execution(String payload) {
        JobExecution execution = mock(JobExecution.class);
        given(execution.payloadJson()).willReturn(payload);
        return execution;
    }

    private static RawResponse respond(String target) {
        byte[] body = IMAGES.get(target);
        return body == null ? new RawResponse(404, 0L, null, new ByteArrayInputStream(new byte[0]))
            : new RawResponse(200, (long) body.length, null, new ByteArrayInputStream(body));
    }
}
