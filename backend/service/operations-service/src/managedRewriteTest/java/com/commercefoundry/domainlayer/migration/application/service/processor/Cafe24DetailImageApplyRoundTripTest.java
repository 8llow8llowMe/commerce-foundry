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
import com.commercefoundry.domainlayer.migration.adapter.out.client.storage.Cafe24StagedImageS3StorageAdapter;
import com.commercefoundry.domainlayer.migration.adapter.out.client.support.Cafe24DetailImageReplacementInternalResponseSupport;
import com.commercefoundry.domainlayer.migration.adapter.out.client.support.Cafe24DetailImageSourceInternalResponseSupport;
import com.commercefoundry.domainlayer.migration.application.command.Cafe24DetailImageApplyRegisterCommand;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ManagedImageFetchValidator.RawResponse;
import com.commercefoundry.domainlayer.migration.application.service.processor.ManagedRewriteObjectGateway.Request;
import com.commercefoundry.domainlayer.migration.application.service.Cafe24DetailImageApplyExecutionFacade;
import com.commercefoundry.global.properties.Cafe24DetailImageProperties;
import com.commercefoundry.storage.client.ObjectStorageClient;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.io.ByteArrayInputStream;
import java.net.InetAddress;
import java.time.Clock;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import tools.jackson.databind.json.JsonMapper;

/**
 * #678 취득 작업의 결과가 승인을 거쳐 등록된 상품 본문까지 이어지는 합성 왕복. 원본 서버와 상품 저장만 메모리이고 나머지는 두 서비스의 구현이다.
 * 비공개 준비 버킷과 공개 버킷은 서로 다른 루프백 서버이고, product-service 는 공개 버킷만 읽는다.
 */
@Timeout(30)
class Cafe24DetailImageApplyRoundTripTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String HOST = "catalog-images.example.test";
    private static final String PNG_SOURCE = "https://" + HOST + "/chart.png";
    private static final String JPEG_SOURCE = "https://" + HOST + "/detail.jpg";
    private static final String MISSING_SOURCE = "https://" + HOST + "/missing.png";
    private static final String MEDIA = "https://media.example.test";
    private static final String ALREADY_MANAGED = MEDIA + "/products/migrated/" + "b".repeat(64) + ".webp";
    private static final String STAGING_BUCKET = "d5-staging-fixture";
    private static final Pattern STAGED_KEY = Pattern.compile("cafe24-detail-image-staging/42/[0-9a-f]{64}\\.(jpg|png|webp)");
    private static final Map<String, byte[]> IMAGES = Map.of(
        "/chart.png", HexFormat.of().parseHex("89504e470d0a1a0a0000000d49484452"), "/detail.jpg", HexFormat.of().parseHex("ffd8ffe000104a464946000101"));

    private final CircuitBreakerRegistry circuits = CircuitBreakerRegistry.ofDefaults();
    private final Cafe24DetailImageProperties properties = new Cafe24DetailImageProperties(true, List.of(HOST), MEDIA, 20, Duration.ofMinutes(30),
        Duration.ofMinutes(50), Duration.ofSeconds(3), Duration.ofSeconds(3), Duration.ofSeconds(5), Duration.ofSeconds(20), null, null, Duration.ofHours(72));
    private ManagedRewriteObjectGateway staging;
    private ManagedRewriteObjectGateway published;
    private S3Client stagingClient;
    private S3Client publishedClient;
    private ObjectStorageClient productStorage;
    private ManagedRewriteProductFixture product;

    @BeforeEach
    void start() throws Exception {
        staging = new ManagedRewriteObjectGateway(STAGING_BUCKET, STAGED_KEY);
        published = new ManagedRewriteObjectGateway();
        stagingClient = stageClient(staging.endpoint());
        publishedClient = stageClient(published.endpoint());
        productStorage = productClient(published.endpoint());
        product = new ManagedRewriteProductFixture("<p>국문</p>" + img(PNG_SOURCE) + img(MISSING_SOURCE) + img(PNG_SOURCE),
            "<p>English</p>" + img(JPEG_SOURCE) + img(ALREADY_MANAGED), productStorage, MEDIA);
    }

    @AfterEach
    void stop() throws Exception {
        ((AutoCloseable) productStorage).close();
        stagingClient.close();
        publishedClient.close();
        staging.close();
        published.close();
    }

    @Test
    void carriesPrivateStagingThroughApprovalAndPromotionIntoTheRegisteredBody() {
        String transferred = transfer();
        String payload = approve(transferred);
        var keys = JSON.readValue(transferred, Cafe24DetailImageTransferResult.class).staged().stream()
            .map(Cafe24DetailImageTransferResult.Staged::storageKey).toList();
        assertThat(keys).hasSize(2);
        assertThat(staging.storedKeys()).containsExactlyInAnyOrderElementsOf(keys.stream()
            .map(key -> key.replace("products/migrated/", "cafe24-detail-image-staging/42/")).toList());
        // 승인을 등록했어도 반영 작업이 돌기 전에는 공개 버킷에 아무 요청도 없다.
        assertThat(published.requests()).isEmpty();

        assertThat(apply(payload)).isEqualTo(new Cafe24DetailImageApplyResult(3, "7301", "42", 4, 3, 2L, 1, 0, false, 2));

        assertThat(published.storedKeys()).containsExactlyInAnyOrderElementsOf(keys);
        assertThat(published.stored(keys.getFirst()).bytes()).isEqualTo(IMAGES.get("/chart.png"));
        var managed = keys.stream().map(key -> MEDIA + "/" + key).toList();
        assertThat(product.product().descriptionHtml()).containsOnlyOnce(MISSING_SOURCE).contains(managed.getFirst()).doesNotContain(PNG_SOURCE);
        assertThat(product.product().descriptionHtmlEn()).contains(managed.getLast(), ALREADY_MANAGED).doesNotContain(JPEG_SOURCE);

        // 같은 승인을 다시 실행해도 바꿀 참조가 없고 본문은 그대로다. 옮길 이미지도 없어 저장소를 부르지 않는다.
        var applied = product.product();
        int requests = published.requests().size();
        assertThat(apply(payload)).isEqualTo(new Cafe24DetailImageApplyResult(3, "7301", "42", 4, 0, 0L, 1, 0, false, 0));
        assertThat(published.requests()).hasSize(requests);
        assertThat(product.product()).isEqualTo(applied);
        assertThat(product.saves()).isOne();
    }

    /** 고른 한 장만 공개 버킷과 본문에 닿는다. 남긴 이미지는 같은 취득 작업으로 나중에 따로 반영할 수 있다. */
    @Test
    void publishesAndReplacesOnlyTheSelectedImage() {
        String transferred = transfer();
        var staged = JSON.readValue(transferred, Cafe24DetailImageTransferResult.class).staged();
        var chart = staged.getFirst();
        var detail = staged.getLast();

        assertThat(apply(approve(transferred, List.of(detail.sourceSha256()))))
            .isEqualTo(new Cafe24DetailImageApplyResult(3, "7301", "42", 4, 1, 1L, 3, 0, false, 1));

        assertThat(published.storedKeys()).containsExactly(detail.storageKey());
        assertThat(published.requests()).extracting(Request::key).containsOnly(detail.storageKey());
        assertThat(product.product().descriptionHtml().split(Pattern.quote(PNG_SOURCE), -1)).hasSize(3);
        assertThat(product.product().descriptionHtmlEn()).contains(MEDIA + "/" + detail.storageKey()).doesNotContain(JPEG_SOURCE);

        assertThat(apply(approve(transferred, List.of(chart.sourceSha256()))))
            .isEqualTo(new Cafe24DetailImageApplyResult(3, "7301", "42", 5, 2, 1L, 1, 0, false, 1));
        assertThat(product.product().descriptionHtml()).doesNotContain(PNG_SOURCE);
    }

    @Test
    void aTransferThatIsNeverApprovedNeverReachesThePublishedBucket() {
        String transferred = transfer();

        assertThat(JSON.readValue(transferred, Cafe24DetailImageTransferResult.class).staged()).hasSize(2);
        assertThat(staging.storedKeys()).hasSize(2);
        assertThat(published.requests()).isEmpty();
        assertThat(product.saves()).isZero();
        assertThat(product.product().descriptionHtml()).contains(PNG_SOURCE);
    }

    @Test
    void recoversFromAConcurrentEditAndALostResponseWithTheSameApproval() {
        String payload = approve(transfer());
        product.editBeforeNextReplacement();
        assertRetryable(payload, MigrationErrorCode.DETAIL_IMAGE_PRODUCT_CHANGED);
        assertThat(product.saves()).isZero();
        assertThat(product.product().descriptionHtml()).contains(PNG_SOURCE);
        assertThat(published.storedKeys()).hasSize(2);

        product.loseNextResponse();
        assertRetryable(payload, MigrationErrorCode.DETAIL_IMAGE_REPLACEMENT_UNAVAILABLE);
        assertThat(product.saves()).isOne();

        assertThat(apply(payload)).isEqualTo(new Cafe24DetailImageApplyResult(3, "7301", "42", 5, 0, 0L, 1, 0, false, 0));
        assertThat(product.saves()).isOne();
        // 첫 시도가 옮긴 두 이미지를 뒤 시도가 다시 쓰지 않는다.
        assertThat(published.requests().stream().map(Request::method).filter("PUT"::equals)).hasSize(2);
    }

    private String transfer() {
        var processor = new Cafe24DetailImageStagingProcessor(properties, stagedStorage(),
            host -> List.of(InetAddress.getByAddress(HexFormat.of().parseHex("97582c0b"))), request -> respond(request.requestTarget()));
        var handler = new Cafe24DetailImageTransferJobProcessor(properties, sources(), processor, JSON, Clock.systemUTC());
        return handler.execute(execution(JSON.writeValueAsString(new Cafe24DetailImageTransferJobPayload(12, PRODUCT_ID, "request")))).resultJson();
    }

    private String approve(String transferred) {
        return approve(transferred, JSON.readValue(transferred, Cafe24DetailImageTransferResult.class).staged().stream()
            .map(Cafe24DetailImageTransferResult.Staged::sourceSha256).toList());
    }

    private String approve(String transferred, List<String> selected) {
        return new Cafe24DetailImageApplyRegistrationProcessor(properties, JSON, Clock.systemUTC()).prepare(
            new Cafe24DetailImageApplyRegisterCommand(12, "detail-image-request-0001", 42, selected),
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
        var promotions = new Cafe24DetailImagePromotionProcessor(properties, stagedStorage(),
            new Cafe24ManagedImageS3StorageAdapter(publishedClient, ManagedRewriteObjectGateway.BUCKET));
        return new Cafe24DetailImageApplyJobProcessor(properties, sources(),
            new Cafe24DetailImageReplacementClientAdapter(product, new Cafe24DetailImageReplacementInternalResponseSupport(circuits)), promotions, mock(Cafe24DetailImageApplyExecutionFacade.class), JSON,
            Clock.systemUTC());
    }

    /** 이 왕복은 확인 주소를 만들지 않는다. */
    private Cafe24StagedImageS3StorageAdapter stagedStorage() {
        return new Cafe24StagedImageS3StorageAdapter(stagingClient, mock(S3Presigner.class), STAGING_BUCKET);
    }

    private Cafe24DetailImageSourceClientAdapter sources() {
        return new Cafe24DetailImageSourceClientAdapter(product, new Cafe24DetailImageSourceInternalResponseSupport(circuits));
    }

    private static JobExecution execution(String payload) {
        JobExecution execution = mock(JobExecution.class);
        given(execution.jobId()).willReturn(42L);
        given(execution.payloadJson()).willReturn(payload);
        return execution;
    }

    private static RawResponse respond(String target) {
        byte[] body = IMAGES.get(target);
        return body == null ? new RawResponse(404, 0L, null, new ByteArrayInputStream(new byte[0]))
            : new RawResponse(200, (long) body.length, null, new ByteArrayInputStream(body));
    }
}
