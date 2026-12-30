package com.commercefoundry.domainlayer.migration.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willDoNothing;
import static org.mockito.BDDMockito.willReturn;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verifyNoInteractions;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.commercefoundry.domainlayer.job.application.exception.JobErrorCode;
import com.commercefoundry.domainlayer.job.application.exception.JobException;
import com.commercefoundry.domainlayer.job.application.service.processor.JobConcurrentRegistrationProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobContextReadProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobRegistrationProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobCancelledException;
import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobExecutionException;
import com.commercefoundry.domainlayer.job.domain.model.JobRegistration;
import com.commercefoundry.domainlayer.job.domain.model.JobRequest;
import com.commercefoundry.domainlayer.job.domain.model.JobSucceededResult;
import com.commercefoundry.domainlayer.migration.adapter.in.admin.presenter.Cafe24DetailImageApplyPresenter;
import com.commercefoundry.domainlayer.migration.adapter.out.client.storage.Cafe24LoopbackObjectStorage;
import com.commercefoundry.domainlayer.migration.adapter.out.client.storage.Cafe24LoopbackObjectStorage.Request;
import com.commercefoundry.domainlayer.migration.adapter.out.client.storage.Cafe24ManagedImageS3StorageAdapter;
import com.commercefoundry.domainlayer.migration.adapter.out.client.storage.Cafe24StagedImageS3StorageAdapter;
import com.commercefoundry.domainlayer.migration.application.command.Cafe24DetailImageApplyRegisterCommand;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.domainlayer.migration.application.info.Cafe24DetailImageApplyJobInfo;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24DetailImageReplacementPort;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24DetailImageSourceQueryPort;
import com.commercefoundry.domainlayer.migration.application.service.Cafe24DetailImageApplyAdminFacade;
import com.commercefoundry.domainlayer.migration.application.service.Cafe24DetailImageApplyExecutionFacade;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24DetailImageTransferResult.Failed;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24DetailImageTransferResult.Staged;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24DetailImageTransferResult.Truncated;
import com.commercefoundry.domainlayer.migration.domain.model.Cafe24DetailImageApplyOutcome;
import com.commercefoundry.global.properties.Cafe24DetailImageProperties;
import com.commercefoundry.security.audit.AdminAuditLog;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

/**
 * #678 반영 작업의 등록과 실행. 상품은 버전 확인과 재요청 0건을 흉내 내는 합성 상품이고, 비공개 · 공개 저장소는 서로 다른 루프백 서버다.
 * 합성 상품은 바꿀 승인이 모두 공개 키에 놓이기 전에 교체 요청이 오면 실패한다.
 */
@Timeout(60)
class Cafe24DetailImageApplyJobFlowTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Instant NOW = Instant.parse("2026-12-03T03:00:00Z");
    private static final Instant STAGED_AT = Instant.parse("2026-12-03T02:00:00Z");
    private static final Duration RETENTION = Duration.ofHours(72);
    private static final long MEMBER_ID = 12L;
    private static final long PRODUCT_ID = 7301L;
    private static final long TRANSFER_JOB_ID = 42L;
    private static final long JOB_ID = 77L;
    private static final String KEY = "detail-image-request-0001";
    private static final String FIRST = hash(1);
    private static final String SECOND = hash(2);
    private static final String TRANSFER = transferResult(2);

    private final JobRegistrationProcessor jobs = mock(JobRegistrationProcessor.class);
    private final JobContextReadProcessor results = mock(JobContextReadProcessor.class);
    private final JobExecution execution = mock(JobExecution.class);
    private final Clock clock = mock(Clock.class);
    private final Product product = new Product();
    private Instant now = NOW;
    private int maxSources = 60;
    private Cafe24LoopbackObjectStorage staged;
    private Cafe24LoopbackObjectStorage published;

    @BeforeEach
    void setUp() throws IOException {
        staged = new Cafe24LoopbackObjectStorage("staging-fixture");
        published = new Cafe24LoopbackObjectStorage("detail-fixture");
        staged.store(stagedKey(1), image(1), "image/png");
        staged.store(stagedKey(2), image(2), "image/png");
        given(clock.instant()).willAnswer(call -> now);
        givenTransfer(TRANSFER);
        given(jobs.register(any())).willAnswer(call -> new JobRegistration(job(call.getArgument(0)), true));
        given(execution.jobId()).willReturn(JOB_ID);
        given(execution.workerId()).willReturn("worker-1");
        given(execution.attempt()).willReturn(1);
        given(results.findById(JOB_ID)).willAnswer(call -> Optional.of(running()));
    }

    @AfterEach
    void stop() {
        staged.close();
        published.close();
    }

    @Test
    void fixesTheApprovalsOfTheSucceededTransferInThePayload() {
        try (var audit = mockStatic(AdminAuditLog.class)) {
            audit.when(() -> AdminAuditLog.target("job", JOB_ID)).thenReturn("job:77");
            assertThat(facade(true).register(command(MEMBER_ID, KEY, TRANSFER_JOB_ID)).jobId()).isEqualTo("77");
            audit.verify(() -> AdminAuditLog.write("CAFE24_DETAIL_IMAGE_APPLY_REGISTER", MEMBER_ID, "job:77", true));
        }

        var request = prepare(TRANSFER);
        assertThat(request.type()).isEqualTo("CAFE24_DETAIL_IMAGE_APPLY");
        assertThat(request.dedupKey()).isEqualTo("cafe24-detail-image-apply:7301");
        assertThat(request.requestedByMemberId()).isEqualTo(MEMBER_ID);
        var payload = JSON.readTree(request.payloadJson());
        assertThat(payload.propertyNames()).containsExactlyInAnyOrder("memberId", "productId", "transferJobId", "requestKeySha256", "stagedAt", "approvals");
        assertThat(payload.path("approvals").toString()).isEqualTo("[{\"sourceSha256\":\"" + FIRST + "\",\"storageKey\":\"" + storageKey(1)
            + "\"},{\"sourceSha256\":\"" + SECOND + "\",\"storageKey\":\"" + storageKey(2) + "\"}]");
        assertThat(request.payloadJson()).doesNotContain(KEY, "http");
        assertThat(Cafe24DetailImageApplyJobPayload.read(JSON, request.payloadJson()).toString()).doesNotContain("products/migrated", FIRST);
    }

    @Test
    void fixesStagedAtInThePayloadWithoutPrivateKeys() {
        String payload = prepare(TRANSFER).payloadJson();

        assertThat(JSON.readTree(payload).path("stagedAt").stringValue()).isEqualTo("2026-12-03T02:00:00Z");
        assertThat(payload).doesNotContain("cafe24-detail-image-staging", "staging-fixture", "detail-fixture");
    }

    @Test
    void refusesATransferWhoseStagingRetentionPassed() {
        now = STAGED_AT.plus(RETENTION).minusSeconds(1);
        assertThat(facade(true).register(command(MEMBER_ID, KEY, TRANSFER_JOB_ID)).jobId()).isEqualTo("77");

        now = STAGED_AT.plus(RETENTION);
        reset(jobs);
        try (var audit = mockStatic(AdminAuditLog.class)) {
            audit.when(() -> AdminAuditLog.target("transfer-job", TRANSFER_JOB_ID)).thenReturn("transfer-job:42");
            assertRejected(MigrationErrorCode.DETAIL_IMAGE_STAGING_EXPIRED);
            audit.verify(() -> AdminAuditLog.write("CAFE24_DETAIL_IMAGE_APPLY_REGISTER", MEMBER_ID, "transfer-job:42", false));
        }
        assertThat(MigrationErrorCode.DETAIL_IMAGE_STAGING_EXPIRED.getHttpStatus().value()).isEqualTo(410);
        verifyNoInteractions(jobs);
        assertNoStorageRequests();
    }

    /** 공개 키에 바로 저장하던 형식이다. 사람이 확인한 이미지가 비공개 원본과 이어지지 않는다. */
    @Test
    void refusesASchemaVersion1TransferResult() {
        for (String old : List.of(TRANSFER.replace("\"schemaVersion\":2", "\"schemaVersion\":1"),
            TRANSFER.replace("\"schemaVersion\":2", "\"schemaVersion\":1").replace("\"stagedAt\":\"2026-12-03T02:00:00Z\",", ""))) {
            assertThat(old).isNotEqualTo(TRANSFER);
            givenTransfer(old);
            assertRejected(MigrationErrorCode.DETAIL_IMAGE_TRANSFER_RESULT_INVALID);
        }
        verifyNoInteractions(jobs);
    }

    /** 반영 실행 상한은 옮길 이미지 수로 계산했다. 저장된 수가 아니라 고른 수를 본다. */
    @Test
    void refusesMoreSelectedImagesThanMaxSources() {
        maxSources = 1;
        assertRejected(MigrationErrorCode.DETAIL_IMAGE_TRANSFER_RESULT_INVALID);
        verifyNoInteractions(jobs);

        assertThat(facade(true).register(selecting(List.of(SECOND))).jobId()).isEqualTo("77");

        maxSources = 2;
        assertThat(facade(true).register(command(MEMBER_ID, KEY, TRANSFER_JOB_ID)).jobId()).isEqualTo("77");
    }

    @Test
    void fixesOnlyTheSelectedImagesInTheTransferOrder() {
        assertThat(approvalsOf(prepare(TRANSFER, List.of(SECOND)))).isEqualTo("[{\"sourceSha256\":\"" + SECOND + "\",\"storageKey\":\"" + storageKey(2) + "\"}]");

        String transfer = transferResult(3);
        assertThat(prepare(transfer, List.of(hash(3), FIRST))).isEqualTo(prepare(transfer, List.of(FIRST, hash(3))));
        assertThat(JSON.readTree(approvalsOf(prepare(transfer, List.of(hash(3), FIRST)))).valueStream().map(approval -> approval.path("sourceSha256").stringValue()))
            .containsExactly(FIRST, hash(3));
    }

    /** 취득에 실패한 이미지와 다른 취득 작업의 이미지다. 고른 것 일부가 맞아도 나머지만 반영하지 않는다. */
    @Test
    void refusesImagesTheTransferDidNotStore() {
        given(results.findSucceededResult(43L, "CAFE24_DETAIL_IMAGE_TRANSFER"))
            .willReturn(Optional.of(new JobSucceededResult("CAFE24_DETAIL_IMAGE_TRANSFER", transferResult(3))));

        for (String notStored : List.of(hash(900), hash(3))) {
            var failure = catchThrowableOfType(MigrationException.class, () -> facade(true).register(selecting(List.of(FIRST, notStored))));
            assertThat(failure.getErrorCode()).isEqualTo(MigrationErrorCode.DETAIL_IMAGE_SELECTION_NOT_STAGED);
            assertThat(failure.getMessage()).doesNotContain(notStored);
        }
        verifyNoInteractions(jobs);
    }

    @Test
    void neverReadsAMissingOrRepeatedSelectionAsEveryImage() {
        for (var unusable : Arrays.asList(null, List.<String>of(), List.of(FIRST, FIRST))) {
            var failure = catchThrowableOfType(MigrationException.class, () -> facade(true).register(selecting(unusable)));
            assertThat(failure.getErrorCode()).isEqualTo(MigrationErrorCode.INVALID_REQUEST);
        }
        verifyNoInteractions(results, jobs);
    }

    @Test
    void answersNotFoundUnlessTheTransferSucceeded() {
        // 없는 작업 · 다른 종류 · 진행 중 · 실패는 조회가 모두 빈 값으로 준다.
        given(results.findSucceededResult(TRANSFER_JOB_ID, "CAFE24_DETAIL_IMAGE_TRANSFER")).willReturn(Optional.empty());

        try (var audit = mockStatic(AdminAuditLog.class)) {
            audit.when(() -> AdminAuditLog.target("transfer-job", TRANSFER_JOB_ID)).thenReturn("transfer-job:42");
            assertRejected(MigrationErrorCode.DETAIL_IMAGE_TRANSFER_NOT_FOUND);
            audit.verify(() -> AdminAuditLog.write("CAFE24_DETAIL_IMAGE_APPLY_REGISTER", MEMBER_ID, "transfer-job:42", false));
        }
        verifyNoInteractions(jobs);
    }

    @Test
    void refusesATransferWithoutStagedImagesAndADisabledFeature() {
        givenTransfer(transferResult(0));
        assertRejected(MigrationErrorCode.DETAIL_IMAGE_NOTHING_TO_APPLY);

        var disabled = catchThrowableOfType(MigrationException.class, () -> facade(false).register(command(MEMBER_ID, KEY, TRANSFER_JOB_ID)));
        assertThat(disabled.getErrorCode()).isEqualTo(MigrationErrorCode.DETAIL_IMAGE_DISABLED);
        verifyNoInteractions(jobs);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
        "schemaVersion":2          | "schemaVersion":3
        "schemaVersion":2,         | ``
        "productId":"7301"         | "productId":"07301"
        "productId":"7301"         | "productId":null
        "productVersion":3         | "productVersion":-1
        "productVersion":3         | "productVersion":3.5
        "productVersion":3         | "productVersion":3,"extra":1
        "productVersion":3         | "productVersion":3,"productVersion":3
        "stagedAt":"2026           | "stagedAt":"later
        "stagedAt":"2026-12-03T02:00:00Z" | "stagedAt":null
        "stagedAt":"2026-12-03T02:00:00Z", | ``
        "staged":[                 | "staged":[null,
        products/migrated/         | products/media/
        .png                       | .gif
        "step":"FETCH"             | "step":null
        "truncated":{              | "truncated":null,"unknown":{
        """)
    void refusesATransferResultThatDiffersFromItsFormat(String original, String changed) {
        assertThat(TRANSFER).contains(original);
        givenTransfer(TRANSFER.replace(original, changed));

        assertRejected(MigrationErrorCode.DETAIL_IMAGE_TRANSFER_RESULT_INVALID);
        verifyNoInteractions(jobs);
    }

    @Test
    void refusesDuplicateOrMalformedHashesAndTooManySources() {
        for (String unusable : List.of(TRANSFER.replace(SECOND, FIRST), TRANSFER.replace(hash(900), FIRST), TRANSFER.replace(FIRST, "A".repeat(64)),
            TRANSFER.replace(hash(900), "short"), TRANSFER + "{}", "null", "[]", "not json", transferResult(60))) {
            givenTransfer(unusable);
            assertRejected(MigrationErrorCode.DETAIL_IMAGE_TRANSFER_RESULT_INVALID);
        }
        verifyNoInteractions(jobs);

        assertThat(Job.payloadBytes(prepare(transferResult(59)).payloadJson())).isLessThanOrEqualTo(Job.MAX_PAYLOAD_BYTES);
    }

    /** 목록을 받기 전에 등록된 작업은 저장된 이미지 전부를 승인했다. 같은 이미지를 모두 고른 재전송만 그 작업을 돌려받는다. */
    @Test
    void replaysAJobRegisteredBeforeSelectionOnlyWhenEveryImageIsSelected() {
        String registeredBefore = "{\"memberId\":12,\"productId\":7301,\"transferJobId\":42,"
            + "\"requestKeySha256\":\"6dce9a8de44e8498fe7f36aa3a6242ff276360fcf9aa906d0a3397e3a37cac84\","
            + "\"stagedAt\":\"2026-12-03T02:00:00Z\",\"approvals\":[{\"sourceSha256\":\"" + FIRST + "\",\"storageKey\":\"" + storageKey(1)
            + "\"},{\"sourceSha256\":\"" + SECOND + "\",\"storageKey\":\"" + storageKey(2) + "\"}]}";
        var active = Job.register(JOB_ID, "CAFE24_DETAIL_IMAGE_APPLY", registeredBefore, "cafe24-detail-image-apply:7301", MEMBER_ID, 0, NOW, 3);
        willReturn(new JobRegistration(active, false)).given(jobs).register(any());

        assertThat(facade(true).register(selecting(List.of(SECOND, FIRST))).jobId()).isEqualTo("77");
        assertRefused(selecting(List.of(FIRST)), MigrationErrorCode.DETAIL_IMAGE_APPLY_REQUEST_CHANGED);
    }

    @Test
    void replaysTheActiveJobOnlyForTheSameActorKeyTransferAndSelection() {
        var active = job(prepare(TRANSFER));
        willReturn(new JobRegistration(active, false)).given(jobs).register(any());
        assertReplayedOnlyForTheSameRequest();

        // 동시 등록에서 져서 이긴 작업을 다시 읽은 경우도 같다.
        willThrow(new JobException(JobErrorCode.JOB_DEDUP_CONFLICT)).given(jobs).register(any());
        given(jobs.findActiveByDedupKey("CAFE24_DETAIL_IMAGE_APPLY", "cafe24-detail-image-apply:7301")).willReturn(Optional.of(active));
        assertReplayedOnlyForTheSameRequest();
    }

    private void assertReplayedOnlyForTheSameRequest() {
        given(results.findSucceededResult(43L, "CAFE24_DETAIL_IMAGE_TRANSFER"))
            .willReturn(Optional.of(new JobSucceededResult("CAFE24_DETAIL_IMAGE_TRANSFER", TRANSFER)));
        assertThat(facade(true).register(command(MEMBER_ID, KEY, TRANSFER_JOB_ID)).jobId()).isEqualTo("77");
        for (var other : List.of(command(MEMBER_ID, "detail-image-request-0002", TRANSFER_JOB_ID), command(13L, KEY, TRANSFER_JOB_ID))) {
            assertRefused(other, MigrationErrorCode.DETAIL_IMAGE_APPLY_IN_PROGRESS);
        }
        for (var changed : List.of(command(MEMBER_ID, KEY, 43L), selecting(List.of(FIRST)), selecting(List.of(SECOND)))) {
            assertRefused(changed, MigrationErrorCode.DETAIL_IMAGE_APPLY_REQUEST_CHANGED);
        }
    }

    @Test
    void hidesTheCauseOfAnEngineFailure() {
        given(results.findSucceededResult(anyLong(), anyString())).willThrow(new IllegalStateException("synthetic database detail"));

        assertThat(logsOf(Cafe24DetailImageApplyAdminFacade.class.getName(), () -> assertRejected(MigrationErrorCode.DETAIL_IMAGE_APPLY_UNAVAILABLE)))
            .containsExactly("cafe24 detail image apply registration failed. causeType=IllegalStateException");
    }

    @Test
    void sendsTheApprovalsWithTheCurrentVersionAndRecordsOnlyCounts() {
        product.version = 9;
        product.unapproved = 1;
        givenRegistered();
        var outcomes = new ArrayList<String>();

        var logs = logsOf(Cafe24DetailImageApplyJobProcessor.class.getName(), () -> {
            var outcome = handler(true).execute(execution);
            assertThat(outcome.file()).isNull();
            outcomes.add(outcome.resultJson());
        });

        assertThat(outcomes).containsExactly("{\"schemaVersion\":3,\"productId\":\"7301\",\"transferJobId\":\"42\",\"version\":10,"
            + "\"replaced\":2,\"replacedImages\":2,\"unresolved\":1,\"unconfirmed\":0,\"sanitized\":false,\"promoted\":2}");
        assertThat(logs).last().isEqualTo(
            "cafe24 detail images applied. jobId=77, productId=7301, version=10, replaced=2, unresolved=1, unconfirmed=0, sanitized=false");
        var order = inOrder(execution);
        order.verify(execution).checkpoint(5, "상품 본문 확인 중");
        order.verify(execution).checkpoint(10, "이미지 2건 저장 위치 확인 중");
        order.verify(execution).checkpoint(20, "이미지 1/2 공개 중");
        order.verify(execution).workerId();
        order.verify(execution).checkpoint(55, "이미지 2/2 공개 중");
        order.verify(execution).workerId();
        // 교체를 보낸 뒤에는 취소를 확인하지 않는다.
        order.verify(execution).checkpoint(90, "승인한 이미지 2건 반영 중");
        order.verify(execution).workerId();
        order.verify(execution).attempt();
        order.verify(execution).jobId();
        order.verifyNoMoreInteractions();
    }

    @Test
    void logsOnlyJobIdAndPublishedKeyAndNeverPrivateKeys() {
        givenRegistered();

        var logs = logsOf("com.commercefoundry", () -> handler(true).execute(execution));

        assertThat(logs).hasSize(3).startsWith("cafe24 detail image promoting. jobId=77, storageKey=" + storageKey(1),
                "cafe24 detail image promoting. jobId=77, storageKey=" + storageKey(2))
            .noneMatch(line -> line.contains("cafe24-detail-image-staging") || line.contains("fixture") || line.contains("127.0.0.1") || line.contains("http"));
    }

    /** 고르지 않은 이미지는 본문에 남아 있어도 공개 키로 옮기지 않고, 공개 키에 있는지 묻지도 않으며, 교체 요청에도 싣지 않는다. */
    @Test
    void neverPublishesOrReplacesAnImageThatWasNotSelected() {
        givenSelected(TRANSFER, List.of(SECOND));

        assertThat(result(handler(true))).isEqualTo(new Cafe24DetailImageApplyResult(3, "7301", "42", 4, 1, 1L, 1, 0, false, 1));

        assertThat(published.keys()).containsExactly(storageKey(2));
        assertThat(published.requests()).extracting(Request::key).containsOnly(storageKey(2));
        assertThat(staged.requests()).extracting(Request::key).containsOnly(stagedKey(2));
        assertThat(product.remaining).containsExactly(FIRST);
    }

    /** 원본 목록이 잘리면 승인 전부를 옮긴다. 이때도 취득한 전부가 아니라 고른 승인 전부다. */
    @Test
    void publishesOnlyTheSelectionEvenWhenTheSourceListIsTruncated() {
        givenSelected(TRANSFER, List.of(FIRST));
        product.remaining.remove(FIRST);
        product.truncated = true;

        assertThat(result(handler(true)).promoted()).isOne();

        assertThat(published.requests()).extracting(Request::key).containsOnly(storageKey(1));
    }

    /** 바이트가 같은 두 원본은 관리 키를 같이 쓴다. 하나만 고르면 그 원본만 바꾸고 다른 원본 주소는 본문에 남는다. */
    @Test
    void acceptsOneOfTwoSourcesThatShareAnImage() {
        givenSelected(TRANSFER.replace(storageKey(2), storageKey(1)), List.of(SECOND));

        assertThat(result(handler(true))).isEqualTo(new Cafe24DetailImageApplyResult(3, "7301", "42", 4, 1, 1L, 1, 0, false, 1));

        assertThat(published.created()).containsExactly(storageKey(1));
        assertThat(product.remaining).containsExactly(FIRST);
    }

    @Test
    void recordsAnUnknownImageCountFromAnOlderProductServiceAsNull() {
        givenRegistered();
        product.countsImages = false;

        String json = handler(true).execute(execution).resultJson();

        assertThat(json).contains("\"replaced\":2,\"replacedImages\":null,\"unresolved\":0");
    }

    @Test
    void promotesOnlyApprovedImagesStillReferencedByTheBody() {
        givenRegistered();
        product.remaining.remove(SECOND);

        assertThat(result(handler(true))).isEqualTo(new Cafe24DetailImageApplyResult(3, "7301", "42", 4, 1, 1L, 0, 0, false, 1));

        assertThat(published.created()).containsExactly(storageKey(1));
        // 본문에서 빠진 승인은 있는지조차 묻지 않는다.
        assertThat(published.requests()).extracting(Request::key).containsOnly(storageKey(1));
        assertThat(staged.requests()).extracting(Request::key).containsOnly(stagedKey(1));
    }

    @Test
    void promotesEveryApprovalWhenTheSourceListIsTruncated() {
        givenRegistered();
        product.remaining.remove(SECOND);
        product.truncated = true;

        assertThat(result(handler(true)).promoted()).isEqualTo(2);

        assertThat(published.created()).containsExactly(storageKey(1), storageKey(2));
    }

    @Test
    void promotesAnImageSharedByTwoSourcesOnce() {
        givenRegistered(TRANSFER.replace(storageKey(2), storageKey(1)));

        assertThat(result(handler(true))).isEqualTo(new Cafe24DetailImageApplyResult(3, "7301", "42", 4, 2, 2L, 0, 0, false, 1));

        assertThat(published.created()).containsExactly(storageKey(1));
    }

    @Test
    void publishesNothingWhenAnyPrivateOriginalIsMissing() {
        givenRegistered();
        staged.remove(stagedKey(2));

        assertFailed(MigrationErrorCode.DETAIL_IMAGE_STAGED_OBJECT_MISSING, false);

        assertThat(published.methods()).doesNotContain("PUT");
        assertThat(published.keys()).isEmpty();
        assertThat(product.replacements).isZero();
    }

    @Test
    void stopsWithoutReplacingWhenAPrivateOriginalDoesNotMatchItsHash() {
        givenRegistered();
        staged.store(stagedKey(2), image(3), "image/png");

        assertFailed(MigrationErrorCode.DETAIL_IMAGE_STAGED_CONTENT_MISMATCH, false);

        assertThat(published.keys()).containsExactly(storageKey(1));
        assertThat(published.requests()).filteredOn(request -> request.method().equals("PUT")).extracting(Request::key).containsExactly(storageKey(1));
        assertThat(product.replacements).isZero();
    }

    @Test
    void skipsImagesAlreadyPublishedEvenWhenThePrivateOriginalExpired() {
        givenRegistered();
        for (int image = 1; image <= 2; image++) {
            published.store(storageKey(image), image(image), "image/png");
            staged.remove(stagedKey(image));
        }

        assertThat(result(handler(true))).isEqualTo(new Cafe24DetailImageApplyResult(3, "7301", "42", 4, 2, 2L, 0, 0, false, 0));

        assertThat(published.methods()).containsExactly("HEAD", "HEAD");
        assertThat(staged.requests()).isEmpty();
    }

    @Test
    void neverOverwritesAnExistingPublishedObject() {
        givenRegistered();
        // 키와 다른 내용이 이미 있으면 건드리지 않는다. 내용 대조와 거절은 product-service 가 한다.
        published.store(storageKey(1), image(3), "image/png");
        product.confirmed.remove(storageKey(1));

        assertThat(result(handler(true))).isEqualTo(new Cafe24DetailImageApplyResult(3, "7301", "42", 4, 1, 1L, 1, 1, false, 1));

        assertThat(published.body(storageKey(1))).isEqualTo(image(3));
        assertThat(published.requests()).filteredOn(request -> request.method().equals("PUT")).extracting(Request::key).containsExactly(storageKey(2));
    }

    /** 조회는 저장된 입력 · 결과를 이름으로 읽는다. 실제로 저장되는 형식을 그대로 넣어, 일부만 바뀐 성공도 모자란 수가 드러나는지 본다. */
    @Test
    void summarizesTheInputAndResultThisJobActuallyStores() {
        givenRegistered();
        product.confirmed.remove(storageKey(1));
        published.store(storageKey(1), image(3), "image/png");
        String stored = handler(true).execute(execution).resultJson();

        var summary = new Cafe24DetailImageJobSummaryProcessor(JSON).summarizeApply(running().succeed(stored, now));

        assertThat(summary).isEqualTo(new Cafe24DetailImageApplyJobInfo(summary.jobId(), 7301L, 42L, 2, Cafe24DetailImageApplyOutcome.REPLACED, 1L));
    }

    @Test
    void retriesStorageFailuresAndResumesWithoutRepublishing() {
        givenRegistered();
        staged.failWhen(request -> true);
        assertFailed(MigrationErrorCode.DETAIL_IMAGE_PROMOTION_UNAVAILABLE, true);
        assertThat(published.methods()).doesNotContain("PUT");

        staged.failWhen(request -> false);
        published.failWhen(request -> request.method().equals("PUT") && request.key().equals(storageKey(2)));
        assertFailed(MigrationErrorCode.DETAIL_IMAGE_PROMOTION_UNAVAILABLE, true);
        assertThat(published.keys()).containsExactly(storageKey(1));
        assertThat(product.replacements).isZero();

        published.failWhen(request -> false);
        published.clearRequests();
        assertThat(result(handler(true))).isEqualTo(new Cafe24DetailImageApplyResult(3, "7301", "42", 4, 2, 2L, 0, 0, false, 1));
        assertThat(published.created()).containsExactly(storageKey(2));
    }

    @Test
    void doesNotCallStorageWhenNoApprovedSourceRemains() {
        givenRegistered();
        product.remaining.clear();

        assertThat(result(handler(true))).isEqualTo(new Cafe24DetailImageApplyResult(3, "7301", "42", 3, 0, 0L, 0, 0, false, 0));

        assertThat(product.replacements).isOne();
        assertNoStorageRequests();
    }

    @Test
    void leavesPublishedObjectsWhenTheReplacementFailsAndConvergesOnReRegistration() {
        givenRegistered();
        product.failure = MigrationErrorCode.DETAIL_IMAGE_BODY_REFUSED;
        assertFailed(MigrationErrorCode.DETAIL_IMAGE_BODY_REFUSED, false);
        assertThat(published.keys()).containsExactlyInAnyOrder(storageKey(1), storageKey(2));

        product.failure = null;
        published.clearRequests();
        assertThat(facade(true).register(command(MEMBER_ID, KEY, TRANSFER_JOB_ID)).jobId()).isEqualTo("77");
        assertThat(result(handler(true))).isEqualTo(new Cafe24DetailImageApplyResult(3, "7301", "42", 4, 2, 2L, 0, 0, false, 0));
        assertThat(published.methods()).containsExactly("HEAD", "HEAD");
    }

    @Test
    void failsWithoutRetryWhenRetentionPassedAtExecution() {
        givenRegistered();
        now = STAGED_AT.plus(RETENTION);

        assertFailed(MigrationErrorCode.DETAIL_IMAGE_STAGING_EXPIRED, false);

        assertThat(product.reads).isZero();
        assertNoStorageRequests();
    }

    /** 두 시도가 같은 객체를 동시에 쓰게 맞춘다. 진 쪽은 기존 객체를 대조하고, 본문은 상품 버전이 한 번만 바뀌게 한다. */
    @Test
    void concurrentAttemptsPublishEachObjectOnce() throws Exception {
        givenRegistered();
        var firstPuts = new CyclicBarrier(2);
        published.beforeResponse(request -> {
            if (request.method().equals("PUT") && request.key().equals(storageKey(1))) {
                try {
                    firstPuts.await(8, TimeUnit.SECONDS);
                } catch (Exception failure) {
                    throw new IllegalStateException(failure);
                }
            }
        });
        Callable<String> attempt = () -> {
            try {
                handler(true).execute(execution);
                return "SUCCEEDED";
            } catch (JobExecutionException failure) {
                return failure.getErrorCode();
            }
        };

        List<String> outcomes = new ArrayList<>();
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            for (var running : workers.invokeAll(List.of(attempt, attempt))) {
                outcomes.add(running.get());
            }
        }

        assertThat(outcomes).contains("SUCCEEDED").allMatch(outcome -> Set.of("SUCCEEDED", "MIGRATION_025").contains(outcome));
        assertThat(published.requests()).filteredOn(request -> request.method().equals("PUT") && request.key().equals(storageKey(1))).hasSize(2);
        assertThat(published.created()).containsExactlyInAnyOrder(storageKey(1), storageKey(2));
        assertThat(product.saves).isOne();
    }

    /** 공개 쓰기 경합에서 지고, HEAD 가 있는 객체를 매번 한 번씩 놓치는 경우가 이미지당 최다 호출이다. */
    @Test
    void staysWithinTheStorageCallCountThePromotionBudgetAssumes() {
        givenRegistered();
        product.remaining.remove(SECOND);
        staged.missHeads(1, 3, 5);
        published.missHeads(3, 5);
        published.beforeResponse(request -> {
            if (request.method().equals("PUT")) {
                published.store(request.key(), image(1), "image/png");
            }
        });

        assertThat(result(handler(true)).replaced()).isOne();

        assertThat(staged.methods()).containsExactly("HEAD", "GET", "HEAD", "HEAD", "GET", "HEAD", "GET", "HEAD", "GET", "HEAD");
        assertThat(published.methods()).containsExactly("HEAD", "GET", "HEAD", "GET", "PUT", "HEAD", "GET", "HEAD", "GET", "HEAD", "GET", "HEAD");
        assertThat(staged.requests().size() + published.requests().size()).isEqualTo(Cafe24DetailImageProperties.PROMOTION_STORAGE_CALLS_PER_IMAGE);
    }

    @Test
    void retriesWithANewVersionWhenTheProductChangedOrTheResponseWasLost() {
        givenRegistered();
        product.editBeforeReplace = 1;
        assertFailed(MigrationErrorCode.DETAIL_IMAGE_PRODUCT_CHANGED, true);
        assertThat(product.saves).isZero();

        product.loseResponses = 1;
        assertFailed(MigrationErrorCode.DETAIL_IMAGE_REPLACEMENT_UNAVAILABLE, true);
        assertThat(product.saves).isOne();

        // 본문은 앞 시도가 바꿨지만 결과는 마지막 시도의 것이라 0건이다.
        assertThat(result(handler(true))).isEqualTo(new Cafe24DetailImageApplyResult(3, "7301", "42", product.version, 0, 0L, 0, 0, false, 0));
        assertThat(product.saves).isOne();
    }

    @Test
    void registeringTheSameTransferAgainAfterEveryRetryWasUsedDoesNotChangeTheBodyTwice() {
        givenRegistered();
        product.loseResponses = 3;
        for (int attempt = 0; attempt < 3; attempt++) {
            assertFailed(MigrationErrorCode.DETAIL_IMAGE_REPLACEMENT_UNAVAILABLE, true);
        }
        assertThat(product.saves).isOne();
        long saved = product.version;

        // 끝난 작업은 활성 키를 쥐지 않으므로 같은 키로도 새 작업이 등록된다.
        assertThat(facade(true).register(command(MEMBER_ID, KEY, TRANSFER_JOB_ID)).jobId()).isEqualTo("77");
        assertThat(result(handler(true))).isEqualTo(new Cafe24DetailImageApplyResult(3, "7301", "42", saved, 0, 0L, 0, 0, false, 0));
        assertThat(product.saves).isOne();
    }

    @Test
    void failsWithoutRetryOnlyWhenNothingWasReplacedAndObjectsAreUnconfirmed() {
        givenRegistered();
        product.confirmed.clear();
        assertFailed(MigrationErrorCode.DETAIL_IMAGE_OBJECTS_UNCONFIRMED, false);
        assertThat(product.saves).isZero();

        product.confirmed.add(storageKey(1));
        assertThat(result(handler(true))).isEqualTo(new Cafe24DetailImageApplyResult(3, "7301", "42", 4, 1, 1L, 1, 1, false, 0));

        // 앞 시도가 일부를 바꾼 뒤라면 남은 참조를 알리는 실패다. 본문이 그대로라고 안내하지 않는다.
        assertFailed(MigrationErrorCode.DETAIL_IMAGE_OBJECTS_UNCONFIRMED, false);
        assertThat(product.saves).isOne();
    }

    @Test
    void retriesOnlyFailuresThatAFreshReadCanResolve() {
        givenRegistered();
        var retryable = EnumSet.of(MigrationErrorCode.DETAIL_IMAGE_PRODUCT_CHANGED, MigrationErrorCode.DETAIL_IMAGE_REPLACEMENT_UNAVAILABLE,
            MigrationErrorCode.DETAIL_IMAGE_SOURCES_UNAVAILABLE);
        for (var code : List.of(MigrationErrorCode.DETAIL_IMAGE_PRODUCT_CHANGED, MigrationErrorCode.DETAIL_IMAGE_REPLACEMENT_UNAVAILABLE,
            MigrationErrorCode.DETAIL_IMAGE_SOURCES_UNAVAILABLE, MigrationErrorCode.DETAIL_IMAGE_SOURCES_REJECTED, MigrationErrorCode.DETAIL_IMAGE_PRODUCT_DISABLED,
            MigrationErrorCode.DETAIL_IMAGE_PRODUCT_NOT_FOUND, MigrationErrorCode.DETAIL_IMAGE_BODY_REFUSED, MigrationErrorCode.DETAIL_IMAGE_BODY_TOO_LONG,
            MigrationErrorCode.DETAIL_IMAGE_REPLACEMENT_REJECTED, MigrationErrorCode.DETAIL_IMAGE_REPLACEMENT_UNVERIFIED)) {
            product.failure = code;
            assertFailed(code, retryable.contains(code));
            assertThat(handler(true).failureNotice(code.getCode())).isEqualTo(code.getMessage());
        }
        assertThat(MigrationErrorCode.DETAIL_IMAGE_REPLACEMENT_UNVERIFIED.getMessage()).contains("이미 바뀌었을 수 있");
    }

    /** 멈춘 자리마다 공개된 이미지 수가 정해져 있고, 다시 실행하면 남은 것만 옮긴다. */
    @ParameterizedTest
    @CsvSource({"5, 0, CANCEL_REQUESTED", "10, 0, LEASE_LOST", "20, 0, CANCEL_REQUESTED", "55, 1, RUN_TIMEOUT", "90, 2, LEASE_LOST"})
    void stopsOnCancellationBeforePublishingBetweenImagesAndBeforeReplacing(int percent, int publishedBefore, JobCancelledException.Reason reason) {
        givenRegistered();
        willThrow(new JobCancelledException(reason)).given(execution).checkpoint(eq(percent), anyString());

        assertThatThrownBy(() -> handler(true).execute(execution)).isInstanceOf(JobCancelledException.class);
        assertThat(published.methods().stream().filter("PUT"::equals)).hasSize(publishedBefore);
        assertThat(published.keys()).hasSize(publishedBefore);
        assertThat(product.replacements).isZero();
        if (percent <= 10) {
            assertNoStorageRequests();
        }

        willDoNothing().given(execution).checkpoint(eq(percent), anyString());
        assertThat(result(handler(true))).isEqualTo(new Cafe24DetailImageApplyResult(3, "7301", "42", 4, 2, 2L, 0, 0, false, 2 - publishedBefore));
        assertThat(published.created()).containsExactly(storageKey(1), storageKey(2));
    }

    /** heartbeat 가 아직 취소를 알리지 않아 checkpoint 는 지나가는 때다. 저장된 취소 요청만 보고 멈춘다. */
    @ParameterizedTest
    @CsvSource({"0, CANCEL_REQUESTED", "1, CANCEL_REQUESTED", "1, LEASE_LOST", "2, CANCEL_REQUESTED"})
    void stopsBeforeTheNextIrreversibleStepWithoutWaitingForTheHeartbeat(int publishedBefore, JobCancelledException.Reason reason) {
        givenRegistered();
        var stopped = reason == JobCancelledException.Reason.CANCEL_REQUESTED ? running().requestCancel(MEMBER_ID, now)
            : claimedBy("worker-2");
        given(results.findById(JOB_ID)).willAnswer(call -> Optional.of(published.created().size() < publishedBefore ? running() : stopped));

        var signal = catchThrowableOfType(JobCancelledException.class, () -> handler(true).execute(execution));

        assertThat(signal.getReason()).isEqualTo(reason);
        assertThat(published.created()).hasSize(publishedBefore);
        assertThat(product.replacements).isZero();
    }

    /** 앞 시도가 본문을 바꾸고 응답을 잃은 뒤 기한이 지나면 만료로 끝난다. 본문은 한 번 바뀐 그대로다. */
    @Test
    void endsAsExpiredWithoutTouchingTheBodyAgainWhenRetentionPassesAfterALostResponse() {
        givenRegistered();
        product.loseResponses = 1;
        assertFailed(MigrationErrorCode.DETAIL_IMAGE_REPLACEMENT_UNAVAILABLE, true);

        now = STAGED_AT.plus(RETENTION);
        assertFailed(MigrationErrorCode.DETAIL_IMAGE_STAGING_EXPIRED, false);

        assertThat(product.saves).isOne();
        assertThat(product.remaining).isEmpty();
        assertThat(published.created()).containsExactly(storageKey(1), storageKey(2));
    }

    @Test
    void failsWithoutRetryWhenDisabledOrThePayloadIsUnreadable() {
        String payload = prepare(TRANSFER).payloadJson();
        given(execution.payloadJson()).willReturn(payload);
        var disabled = catchThrowableOfType(JobExecutionException.class, () -> handler(false).execute(execution));
        assertThat(disabled.getErrorCode()).isEqualTo(MigrationErrorCode.DETAIL_IMAGE_DISABLED.getCode());
        assertThat(disabled.isRetryable()).isFalse();

        for (String unreadable : List.of(payload.replace(SECOND, FIRST), payload.replace(".png", ".gif"), payload.replace("\"memberId\":12", "\"memberId\":0"),
            payload.replace("\"memberId\":12,", ""), payload.replace("\"stagedAt\":\"2026-12-03T02:00:00Z\",", ""),
            payload.replaceAll("\\[.*]", "[]"), payload.replace("{\"memberId\"", "{\"source\":1,\"memberId\""))) {
            given(execution.payloadJson()).willReturn(unreadable);
            assertThat(unreadable).isNotEqualTo(payload);
            assertFailed(MigrationErrorCode.DETAIL_IMAGE_APPLY_UNAVAILABLE, false);
        }
        assertThat(product.saves).isZero();
        assertNoStorageRequests();
    }

    private void givenRegistered() {
        givenRegistered(TRANSFER);
    }

    private void givenRegistered(String transfer) {
        String payload = prepare(transfer).payloadJson();
        given(execution.payloadJson()).willReturn(payload);
    }

    private void givenSelected(String transfer, List<String> selected) {
        String payload = prepare(transfer, selected).payloadJson();
        given(execution.payloadJson()).willReturn(payload);
        product.approved = selected;
    }

    private void assertNoStorageRequests() {
        assertThat(staged.requests()).isEmpty();
        assertThat(published.requests()).isEmpty();
    }

    private Cafe24DetailImageApplyResult result(Cafe24DetailImageApplyJobProcessor handler) {
        return JSON.readValue(handler.execute(execution).resultJson(), Cafe24DetailImageApplyResult.class);
    }

    private void assertFailed(MigrationErrorCode code, boolean retryable) {
        var failure = catchThrowableOfType(JobExecutionException.class, () -> handler(true).execute(execution));
        assertThat(failure.getErrorCode()).isEqualTo(code.getCode());
        assertThat(failure.isRetryable()).isEqualTo(retryable);
        assertThat(failure).hasMessage(code.getMessage()).hasNoCause();
    }

    private void assertRejected(MigrationErrorCode code) {
        assertRefused(command(MEMBER_ID, KEY, TRANSFER_JOB_ID), code);
    }

    private void assertRefused(Cafe24DetailImageApplyRegisterCommand command, MigrationErrorCode code) {
        var failure = catchThrowableOfType(MigrationException.class, () -> facade(true).register(command));
        assertThat(failure.getErrorCode()).isEqualTo(code);
        assertThat(failure).hasNoCause();
    }

    private void givenTransfer(String json) {
        given(results.findSucceededResult(TRANSFER_JOB_ID, "CAFE24_DETAIL_IMAGE_TRANSFER"))
            .willReturn(Optional.of(new JobSucceededResult("CAFE24_DETAIL_IMAGE_TRANSFER", json)));
    }

    private Cafe24DetailImageApplyAdminFacade facade(boolean enabled) {
        return new Cafe24DetailImageApplyAdminFacade(new Cafe24DetailImageApplyRegistrationProcessor(properties(enabled), JSON, clock), results,
            new JobConcurrentRegistrationProcessor(jobs), new Cafe24DetailImageApplyPresenter());
    }

    /** 저장된 이미지를 모두 고른 등록. */
    private JobRequest prepare(String transfer) {
        return prepare(transfer, JSON.readTree(transfer).path("staged").valueStream().map(image -> image.path("sourceSha256").stringValue()).toList());
    }

    private JobRequest prepare(String transfer, List<String> selected) {
        return new Cafe24DetailImageApplyRegistrationProcessor(properties(true), JSON, clock).prepare(selecting(selected),
            Optional.of(new JobSucceededResult("CAFE24_DETAIL_IMAGE_TRANSFER", transfer)));
    }

    private static String approvalsOf(JobRequest request) {
        return JSON.readTree(request.payloadJson()).path("approvals").toString();
    }

    private Cafe24DetailImageApplyJobProcessor handler(boolean enabled) {
        var promotions = new Cafe24DetailImagePromotionProcessor(properties(enabled),
            new Cafe24StagedImageS3StorageAdapter(staged.client(), staged.presigner(), "staging-fixture"),
            new Cafe24ManagedImageS3StorageAdapter(published.client(), "detail-fixture"));
        var handler = new Cafe24DetailImageApplyJobProcessor(properties(enabled), product, product, promotions,
            new Cafe24DetailImageApplyExecutionFacade(results, clock), JSON, clock);
        assertThat(handler.options().maxConcurrencyPerInstance()).isOne();
        assertThat(handler.options().maxRunDuration()).isEqualTo(Duration.ofMinutes(50));
        return handler;
    }

    private Cafe24DetailImageProperties properties(boolean enabled) {
        return new Cafe24DetailImageProperties(enabled, null, "https://media.example.com", maxSources, null, Duration.ofMinutes(50), null, null, null, null,
            null, null, RETENTION);
    }

    private static Cafe24DetailImageApplyRegisterCommand command(long memberId, String key, long transferJobId) {
        return new Cafe24DetailImageApplyRegisterCommand(memberId, key, transferJobId, List.of(FIRST, SECOND));
    }

    private static Cafe24DetailImageApplyRegisterCommand selecting(List<String> selected) {
        return new Cafe24DetailImageApplyRegisterCommand(MEMBER_ID, KEY, TRANSFER_JOB_ID, selected);
    }

    private Job running() {
        return claimedBy("worker-1");
    }

    private Job claimedBy(String workerId) {
        return job(prepare(TRANSFER)).claim(workerId, now, Duration.ofMinutes(5));
    }

    private static Job job(JobRequest request) {
        return Job.register(JOB_ID, request.type(), request.payloadJson(), request.dedupKey(), request.requestedByMemberId(), 0, NOW, 3);
    }

    /** 취득 작업이 쓰는 레코드를 그대로 직렬화한다. 실패 한 건을 늘 더한다. */
    private static String transferResult(int staged) {
        return JSON.writeValueAsString(new Cafe24DetailImageTransferResult(2, "7301", 3, STAGED_AT,
            IntStream.rangeClosed(1, staged).mapToObj(i -> new Staged(hash(i), storageKey(i))).toList(),
            List.of(new Failed(hash(900), "FETCH", "RESPONSE_STATUS")), new Truncated(false, false)));
    }

    private static String hash(int value) {
        return String.format("%064x", value);
    }

    /** 내용이 서로 다른 합성 PNG. */
    private static byte[] image(int value) {
        return HexFormat.of().parseHex("89504e470d0a1a0a" + String.format("%08x", value));
    }

    private static String storageKey(int value) {
        return "products/migrated/" + Cafe24LoopbackObjectStorage.sha256(image(value)) + ".png";
    }

    private static String stagedKey(int value) {
        return "cafe24-detail-image-staging/42/" + Cafe24LoopbackObjectStorage.sha256(image(value)) + ".png";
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

    /** 버전이 다르면 거절하고, 이미 바뀐 참조는 0건으로 끝내는 product-service 의 규칙만 흉내 낸다. */
    private final class Product implements Cafe24DetailImageSourceQueryPort, Cafe24DetailImageReplacementPort {

        private final Set<String> remaining = Collections.synchronizedSet(new LinkedHashSet<>(List.of(FIRST, SECOND)));
        private final Set<String> confirmed = new HashSet<>(Set.of(storageKey(1), storageKey(2)));
        private List<String> approved = List.of(FIRST, SECOND);
        private long version = 3;
        private boolean truncated;
        private boolean countsImages = true;
        private int unapproved;
        private int reads;
        private int replacements;
        private int saves;
        private int editBeforeReplace;
        private int loseResponses;
        private MigrationErrorCode failure;

        @Override
        public synchronized Sources findSources(long productId) {
            assertThat(productId).isEqualTo(PRODUCT_ID);
            reads++;
            return new Sources(productId, version, remaining.stream().map(sha256 -> new Source(sha256, "https://images.example.com/" + sha256)).toList(), truncated);
        }

        @Override
        public synchronized Replaced replace(long productId, long requestedVersion, List<Approval> approvals) {
            replacements++;
            assertThat(productId).isEqualTo(PRODUCT_ID);
            assertThat(approvals).extracting(Approval::sourceSha256).containsExactlyElementsOf(approved);
            if (failure != null) {
                throw new MigrationException(failure);
            }
            if (editBeforeReplace-- > 0) {
                version++;
            }
            if (requestedVersion != version) {
                throw new MigrationException(MigrationErrorCode.DETAIL_IMAGE_PRODUCT_CHANGED);
            }
            var matched = approvals.stream().filter(approval -> remaining.contains(approval.sourceSha256())).toList();
            assertThat(published.keys()).containsAll(matched.stream().map(Approval::storageKey).toList());
            var replaceable = matched.stream().filter(approval -> confirmed.contains(approval.storageKey())).toList();
            if (!replaceable.isEmpty()) {
                replaceable.forEach(approval -> remaining.remove(approval.sourceSha256()));
                version++;
                saves++;
            }
            if (loseResponses-- > 0) {
                throw new MigrationException(MigrationErrorCode.DETAIL_IMAGE_REPLACEMENT_UNAVAILABLE);
            }
            Long replacedImages = countsImages ? (long) replaceable.size() : null;
            return new Replaced(version, replaceable.size(), replacedImages, remaining.size() + unapproved, matched.size() - replaceable.size(), false);
        }
    }
}
