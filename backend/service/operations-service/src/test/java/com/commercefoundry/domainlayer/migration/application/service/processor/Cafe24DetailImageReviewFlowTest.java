package com.commercefoundry.domainlayer.migration.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verifyNoInteractions;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.commercefoundry.domainlayer.job.application.service.processor.JobContextReadProcessor;
import com.commercefoundry.domainlayer.job.domain.model.JobSucceededResult;
import com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.response.Cafe24DetailImageReviewResponse;
import com.commercefoundry.domainlayer.migration.adapter.in.admin.presenter.Cafe24DetailImageReviewPresenter;
import com.commercefoundry.domainlayer.migration.adapter.out.client.storage.Cafe24LoopbackObjectStorage;
import com.commercefoundry.domainlayer.migration.adapter.out.client.storage.Cafe24LoopbackObjectStorage.Request;
import com.commercefoundry.domainlayer.migration.adapter.out.client.storage.Cafe24StagedImageS3StorageAdapter;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.domainlayer.migration.application.info.Cafe24DetailImageReviewInfo;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24StagedImageStoragePort;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24StagedImageStoragePort.SignedView;
import com.commercefoundry.domainlayer.migration.application.service.Cafe24DetailImageReviewAdminFacade;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24DetailImageTransferResult.Failed;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24DetailImageTransferResult.Staged;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24DetailImageTransferResult.Truncated;
import com.commercefoundry.global.properties.Cafe24DetailImageProperties;
import com.commercefoundry.security.audit.AdminAuditLog;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

/** #678 승인 전에 저장된 비공개 이미지를 여는 주소의 발급. 시간과 거절은 고정 시각과 가짜 저장소로, 실제 서명은 루프백 저장소로 본다. */
@Timeout(60)
class Cafe24DetailImageReviewFlowTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Instant NOW = Instant.parse("2026-12-03T03:00:00Z");
    private static final Instant STAGED_AT = Instant.parse("2026-12-03T02:00:00Z");
    private static final Duration RETENTION = Duration.ofHours(72);
    private static final long MEMBER_ID = 12L;
    private static final long TRANSFER_JOB_ID = 42L;
    private static final byte[] PNG = HexFormat.of().parseHex("89504e470d0a1a0a0000000d49484452");
    private static final byte[] JPEG = HexFormat.of().parseHex("ffd8ff01");
    private static final String PNG_FILE = Cafe24LoopbackObjectStorage.sha256(PNG) + ".png";
    private static final String JPEG_FILE = Cafe24LoopbackObjectStorage.sha256(JPEG) + ".jpg";
    private static final String FIRST = "0".repeat(63) + "1";
    private static final String SECOND = "0".repeat(63) + "2";
    private static final String SIGNED = "https://staging.example.com/synthetic?X-Amz-Signature=synthetic";

    private final JobContextReadProcessor results = mock(JobContextReadProcessor.class);
    private final Cafe24StagedImageStoragePort storage = mock(Cafe24StagedImageStoragePort.class);
    private final Clock clock = mock(Clock.class);
    private Instant now = NOW;

    @BeforeEach
    void setUp() {
        given(clock.instant()).willAnswer(call -> now);
        given(storage.signView(anyString(), anyString(), any()))
            .willAnswer(call -> new SignedView(SIGNED, now.truncatedTo(ChronoUnit.SECONDS).plus(call.<Duration>getArgument(2))));
        givenTransfer(transferResult(STAGED_AT));
    }

    @Test
    void issuesOneShortLivedUrlPerStagedImage() throws Exception {
        try (var staging = new Cafe24LoopbackObjectStorage("staging-fixture"); var browser = HttpClient.newHttpClient()) {
            staging.store("cafe24-detail-image-staging/42/" + PNG_FILE, PNG, "image/png");
            staging.store("cafe24-detail-image-staging/42/" + JPEG_FILE, JPEG, "image/jpeg");
            givenTransfer(transferResult(Instant.now().truncatedTo(ChronoUnit.SECONDS).minusSeconds(3600)));
            var real = new Cafe24StagedImageS3StorageAdapter(staging.client(), staging.presigner(), "staging-fixture");

            var response = facade(true, real, Clock.systemUTC()).issueViews(TRANSFER_JOB_ID, MEMBER_ID);

            assertThat(response.transferJobId()).isEqualTo("42");
            assertThat(response.expiresAt()).isCloseTo(Instant.now().plusSeconds(60), within(10, ChronoUnit.SECONDS));
            assertThat(response.images()).extracting(Cafe24DetailImageReviewResponse.Image::sourceSha256).containsExactly(FIRST, SECOND);
            assertThat(response.images()).extracting(Cafe24DetailImageReviewResponse.Image::contentType).containsExactly("image/png", "image/jpeg");
            // 발급은 로컬 서명뿐이다.
            assertThat(staging.requests()).isEmpty();

            // 운영자가 여는 것은 이 작업의 비공개 원본 그 객체다.
            assertThat(open(browser, response.images().getFirst().url())).isEqualTo(PNG);
            assertThat(open(browser, response.images().getLast().url())).isEqualTo(JPEG);
            assertThat(staging.requests()).extracting(Request::key)
                .containsExactly("cafe24-detail-image-staging/42/" + PNG_FILE, "cafe24-detail-image-staging/42/" + JPEG_FILE);
        }
    }

    @Test
    void signsEachImageOnlyUnderTheRequestedTransferJob() {
        given(results.findSucceededResult(43L, "CAFE24_DETAIL_IMAGE_TRANSFER"))
            .willReturn(Optional.of(new JobSucceededResult("CAFE24_DETAIL_IMAGE_TRANSFER", transferResult(STAGED_AT))));

        facade(true).issueViews(TRANSFER_JOB_ID, MEMBER_ID);
        facade(true).issueViews(43L, MEMBER_ID);

        var order = inOrder(storage);
        for (String prefix : List.of("cafe24-detail-image-staging/42/", "cafe24-detail-image-staging/43/")) {
            order.verify(storage).signView(prefix + PNG_FILE, "image/png", Duration.ofSeconds(60));
            order.verify(storage).signView(prefix + JPEG_FILE, "image/jpeg", Duration.ofSeconds(60));
        }
        order.verifyNoMoreInteractions();
    }

    /** 보관 기한은 2026-12-06T02:00:00Z 다. */
    @ParameterizedTest
    @CsvSource({"2026-12-06T01:58:59Z, 60", "2026-12-06T01:59:00Z, 60", "2026-12-06T01:59:50Z, 10", "2026-12-06T01:59:50.500Z, 9", "2026-12-06T01:59:59Z, 1"})
    void neverSignsPastTheRetentionDeadline(Instant at, long seconds) {
        now = at;

        var response = facade(true).issueViews(TRANSFER_JOB_ID, MEMBER_ID);

        inOrder(storage).verify(storage).signView(anyString(), eq("image/png"), eq(Duration.ofSeconds(seconds)));
        assertThat(response.expiresAt()).isBeforeOrEqualTo(STAGED_AT.plus(RETENTION));
    }

    @ParameterizedTest
    @ValueSource(strings = {"2026-12-06T01:59:59.001Z", "2026-12-06T02:00:00Z", "2027-02-01T00:00:00Z"})
    void refusesExpiredStagingWithoutSigning(Instant at) {
        now = at;

        assertRefused(MigrationErrorCode.DETAIL_IMAGE_STAGING_EXPIRED);
        assertThat(MigrationErrorCode.DETAIL_IMAGE_STAGING_EXPIRED.getHttpStatus().value()).isEqualTo(410);
        verifyNoInteractions(storage);
    }

    /** 서명하는 사이 시각이 지나 저장소의 만료가 기한을 넘은 경우다. */
    @Test
    void dropsUrlsThatWouldOutliveTheRetentionDeadline() {
        now = STAGED_AT.plus(RETENTION).minusSeconds(10);
        given(storage.signView(anyString(), eq("image/jpeg"), any())).willReturn(new SignedView(SIGNED, STAGED_AT.plus(RETENTION).plusSeconds(1)));

        assertRefused(MigrationErrorCode.DETAIL_IMAGE_STAGING_EXPIRED);
    }

    @Test
    void reportsTheEarliestExpiry() {
        given(storage.signView(anyString(), eq("image/jpeg"), any())).willReturn(new SignedView(SIGNED, NOW.plusSeconds(58)));

        assertThat(facade(true).issueViews(TRANSFER_JOB_ID, MEMBER_ID).expiresAt()).isEqualTo(NOW.plusSeconds(58));
    }

    @Test
    void answersNotFoundUnlessTheTransferSucceeded() {
        // 없는 작업 · 다른 종류 · 진행 중 · 실패는 조회가 모두 빈 값으로 준다.
        given(results.findSucceededResult(TRANSFER_JOB_ID, "CAFE24_DETAIL_IMAGE_TRANSFER")).willReturn(Optional.empty());

        assertRefused(MigrationErrorCode.DETAIL_IMAGE_TRANSFER_NOT_FOUND);
        verifyNoInteractions(storage);
    }

    @Test
    void refusesATransferWithoutStagedImagesAndADisabledFeature() {
        givenTransfer(JSON.writeValueAsString(new Cafe24DetailImageTransferResult(2, "7301", 3, STAGED_AT, List.of(),
            List.of(new Failed(FIRST, "FETCH", "RESPONSE_STATUS")), new Truncated(false, false))));
        assertRefused(MigrationErrorCode.DETAIL_IMAGE_NOTHING_TO_APPLY);

        var untouched = mock(JobContextReadProcessor.class);
        var disabled = new Cafe24DetailImageReviewAdminFacade(new Cafe24DetailImageReviewProcessor(properties(false), (Cafe24StagedImageStoragePort) null, JSON, clock),
            untouched, new Cafe24DetailImageReviewPresenter());
        assertRefused(disabled, MigrationErrorCode.DETAIL_IMAGE_DISABLED);
        verifyNoInteractions(storage, untouched);
    }

    /** 결과의 키가 공개 관리 키의 이름이 아니면 다른 작업이나 다른 접두어로 이어지지 않게 전체를 거절한다. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
        "schemaVersion":2  | "schemaVersion":1
        "schemaVersion":2  | "schemaVersion":2,"extra":1
        products/migrated/ | products/migrated/../
        products/migrated/ | cafe24-detail-image-staging/43/
        products/migrated/ | products/media/
        .png               | .gif
        """)
    void refusesATransferResultThatDiffersFromItsFormat(String original, String changed) {
        String result = transferResult(STAGED_AT);
        assertThat(result).contains(original);
        givenTransfer(result.replace(original, changed));

        assertRefused(MigrationErrorCode.DETAIL_IMAGE_TRANSFER_RESULT_INVALID);
        verifyNoInteractions(storage);
    }

    @Test
    void hidesTheCauseWhenSigningOrTheLookupFails() {
        given(storage.signView(anyString(), eq("image/jpeg"), any())).willThrow(new IllegalStateException("synthetic staging-fixture detail"));
        assertThat(logsOf("com.commercefoundry", () -> assertRefused(MigrationErrorCode.DETAIL_IMAGE_VIEW_UNAVAILABLE)))
            .containsExactly("cafe24 detail image view signing failed. causeType=IllegalStateException");

        given(results.findSucceededResult(anyLong(), anyString())).willThrow(new IllegalStateException("synthetic database detail"));
        assertThat(logsOf("com.commercefoundry", () -> assertRefused(MigrationErrorCode.DETAIL_IMAGE_VIEW_UNAVAILABLE)))
            .containsExactly("cafe24 detail image view lookup failed. causeType=IllegalStateException");
        assertThat(MigrationErrorCode.DETAIL_IMAGE_VIEW_UNAVAILABLE.getHttpStatus().value()).isEqualTo(503);
    }

    @Test
    void auditsIssuanceWithoutUrls() {
        assertThat(logsOf(AdminAuditLog.LOGGER_NAME, () -> facade(true).issueViews(TRANSFER_JOB_ID, MEMBER_ID)))
            .containsExactly("action=CAFE24_DETAIL_IMAGE_VIEW actorMemberId=12 target=transfer-job:42 result=SUCCESS");
        assertThat(logsOf("com.commercefoundry", () -> facade(true).issueViews(TRANSFER_JOB_ID, MEMBER_ID))).isEmpty();
    }

    @Test
    void responseAndViewToStringRedactUrls() {
        var response = facade(true).issueViews(TRANSFER_JOB_ID, MEMBER_ID);
        var info = new Cafe24DetailImageReviewInfo(TRANSFER_JOB_ID, NOW, List.of(new Cafe24DetailImageReviewInfo.Image(FIRST, "image/png", SIGNED)));

        assertThat(response.images()).extracting(Cafe24DetailImageReviewResponse.Image::url).containsOnly(SIGNED);
        for (Object value : List.of(response, response.images(), info, info.images(), new SignedView(SIGNED, NOW))) {
            assertThat(value.toString()).doesNotContain("http", "X-Amz", "example.com", "staging");
        }
    }

    /** 거절은 원인 없이 전달되고 감사에는 실패 한 줄만 남는다. */
    private void assertRefused(MigrationErrorCode code) {
        assertRefused(facade(true), code);
    }

    private static void assertRefused(Cafe24DetailImageReviewAdminFacade facade, MigrationErrorCode code) {
        try (var audit = mockStatic(AdminAuditLog.class)) {
            audit.when(() -> AdminAuditLog.target("transfer-job", TRANSFER_JOB_ID)).thenReturn("transfer-job:42");
            var failure = catchThrowableOfType(MigrationException.class, () -> facade.issueViews(TRANSFER_JOB_ID, MEMBER_ID));
            assertThat(failure.getErrorCode()).isEqualTo(code);
            assertThat(failure).hasNoCause().hasMessage(code.getMessage());
            audit.verify(() -> AdminAuditLog.write("CAFE24_DETAIL_IMAGE_VIEW", MEMBER_ID, "transfer-job:42", false));
        }
    }

    private Cafe24DetailImageReviewAdminFacade facade(boolean enabled) {
        return facade(enabled, storage, clock);
    }

    private Cafe24DetailImageReviewAdminFacade facade(boolean enabled, Cafe24StagedImageStoragePort port, Clock time) {
        return new Cafe24DetailImageReviewAdminFacade(new Cafe24DetailImageReviewProcessor(properties(enabled), port, JSON, time), results,
            new Cafe24DetailImageReviewPresenter());
    }

    private static Cafe24DetailImageProperties properties(boolean enabled) {
        return new Cafe24DetailImageProperties(enabled, null, null, 20, null, null, null, null, null, null, null, null, RETENTION);
    }

    private void givenTransfer(String json) {
        given(results.findSucceededResult(TRANSFER_JOB_ID, "CAFE24_DETAIL_IMAGE_TRANSFER"))
            .willReturn(Optional.of(new JobSucceededResult("CAFE24_DETAIL_IMAGE_TRANSFER", json)));
    }

    /** 취득 작업이 쓰는 레코드를 그대로 직렬화한다. */
    private static String transferResult(Instant stagedAt) {
        return JSON.writeValueAsString(new Cafe24DetailImageTransferResult(2, "7301", 3, stagedAt,
            List.of(new Staged(FIRST, "products/migrated/" + PNG_FILE), new Staged(SECOND, "products/migrated/" + JPEG_FILE)),
            List.of(new Failed("0".repeat(63) + "9", "FETCH", "RESPONSE_STATUS")), new Truncated(false, false)));
    }

    private static byte[] open(HttpClient browser, String url) throws Exception {
        var response = browser.send(HttpRequest.newBuilder(URI.create(url)).build(), BodyHandlers.ofByteArray());
        assertThat(response.statusCode()).isEqualTo(200);
        return response.body();
    }

    private static List<String> logsOf(String name, Runnable action) {
        var logger = (Logger) LoggerFactory.getLogger(name);
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        try {
            action.run();
        } finally {
            logger.detachAppender(appender);
        }
        return appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }
}
