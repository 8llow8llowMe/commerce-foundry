package com.commercefoundry.domainlayer.migration.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willReturn;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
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
import com.commercefoundry.domainlayer.migration.application.command.Cafe24DetailImageApplyRegisterCommand;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24DetailImageReplacementPort;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24DetailImageSourceQueryPort;
import com.commercefoundry.domainlayer.migration.application.service.Cafe24DetailImageApplyAdminFacade;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24DetailImageTransferResult.Failed;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24DetailImageTransferResult.Staged;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24DetailImageTransferResult.Truncated;
import com.commercefoundry.global.properties.Cafe24DetailImageProperties;
import com.commercefoundry.security.audit.AdminAuditLog;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

/** #678 반영 작업의 등록과 실행. 상품은 버전 확인과 재요청 0건을 흉내 내는 합성 상품이다. */
class Cafe24DetailImageApplyJobFlowTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Instant NOW = Instant.parse("2026-12-03T03:00:00Z");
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
    private final Product product = new Product();

    @BeforeEach
    void setUp() {
        givenTransfer(TRANSFER);
        given(jobs.register(any())).willAnswer(call -> new JobRegistration(job(call.getArgument(0)), true));
        given(execution.jobId()).willReturn(JOB_ID);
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
        assertThat(payload.propertyNames()).containsExactlyInAnyOrder("memberId", "productId", "transferJobId", "requestKeySha256", "approvals");
        assertThat(payload.path("approvals").toString()).isEqualTo("[{\"sourceSha256\":\"" + FIRST + "\",\"storageKey\":\"" + storageKey(1)
            + "\"},{\"sourceSha256\":\"" + SECOND + "\",\"storageKey\":\"" + storageKey(2) + "\"}]");
        assertThat(request.payloadJson()).doesNotContain(KEY, "http");
        assertThat(Cafe24DetailImageApplyJobPayload.read(JSON, request.payloadJson()).toString()).doesNotContain("products/migrated", FIRST);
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
        "schemaVersion":1          | "schemaVersion":2
        "schemaVersion":1,         | ``
        "productId":"7301"         | "productId":"07301"
        "productId":"7301"         | "productId":null
        "productVersion":3         | "productVersion":-1
        "productVersion":3         | "productVersion":3.5
        "productVersion":3         | "productVersion":3,"extra":1
        "productVersion":3         | "productVersion":3,"productVersion":3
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

    @Test
    void replaysTheActiveJobOnlyForTheSameActorKeyAndTransfer() {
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
        for (var other : List.of(command(MEMBER_ID, "detail-image-request-0002", TRANSFER_JOB_ID), command(13L, KEY, TRANSFER_JOB_ID),
            command(MEMBER_ID, KEY, 43L))) {
            var failure = catchThrowableOfType(MigrationException.class, () -> facade(true).register(other));
            assertThat(failure.getErrorCode()).isEqualTo(MigrationErrorCode.DETAIL_IMAGE_APPLY_IN_PROGRESS);
        }
    }

    @Test
    void hidesTheCauseOfAnEngineFailure() {
        given(results.findSucceededResult(anyLong(), anyString())).willThrow(new IllegalStateException("synthetic database detail"));

        assertThat(logsOf(Cafe24DetailImageApplyAdminFacade.class, () -> assertRejected(MigrationErrorCode.DETAIL_IMAGE_APPLY_UNAVAILABLE)))
            .containsExactly("cafe24 detail image apply registration failed. causeType=IllegalStateException");
    }

    @Test
    void sendsTheApprovalsWithTheCurrentVersionAndRecordsOnlyCounts() {
        product.version = 9;
        product.unapproved = 1;
        given(execution.payloadJson()).willReturn(prepare(TRANSFER).payloadJson());
        var outcomes = new ArrayList<String>();

        var logs = logsOf(Cafe24DetailImageApplyJobProcessor.class, () -> {
            var outcome = handler(true).execute(execution);
            assertThat(outcome.file()).isNull();
            outcomes.add(outcome.resultJson());
        });

        assertThat(outcomes).containsExactly("{\"schemaVersion\":1,\"productId\":\"7301\",\"transferJobId\":\"42\",\"version\":10,"
            + "\"replaced\":2,\"unresolved\":1,\"unconfirmed\":0,\"sanitized\":false}");
        assertThat(logs).containsExactly("cafe24 detail images applied. jobId=77, productId=7301, version=10, replaced=2, unresolved=1, unconfirmed=0, sanitized=false");
        var order = inOrder(execution);
        order.verify(execution).checkpoint(10, "상품 본문 확인 중");
        order.verify(execution).checkpoint(40, "승인한 이미지 2건 반영 중");
        order.verify(execution).jobId();
        order.verifyNoMoreInteractions();
    }

    @Test
    void retriesWithANewVersionWhenTheProductChangedOrTheResponseWasLost() {
        given(execution.payloadJson()).willReturn(prepare(TRANSFER).payloadJson());
        product.editBeforeReplace = 1;
        assertFailed(MigrationErrorCode.DETAIL_IMAGE_PRODUCT_CHANGED, true);
        assertThat(product.saves).isZero();

        product.loseResponses = 1;
        assertFailed(MigrationErrorCode.DETAIL_IMAGE_REPLACEMENT_UNAVAILABLE, true);
        assertThat(product.saves).isOne();

        assertThat(result(handler(true)).replaced()).isZero();
        assertThat(product.saves).isOne();
    }

    @Test
    void registeringTheSameTransferAgainAfterEveryRetryWasUsedDoesNotChangeTheBodyTwice() {
        given(execution.payloadJson()).willReturn(prepare(TRANSFER).payloadJson());
        product.loseResponses = 3;
        for (int attempt = 0; attempt < 3; attempt++) {
            assertFailed(MigrationErrorCode.DETAIL_IMAGE_REPLACEMENT_UNAVAILABLE, true);
        }
        assertThat(product.saves).isOne();
        long saved = product.version;

        // 끝난 작업은 활성 키를 쥐지 않으므로 같은 키로도 새 작업이 등록된다.
        assertThat(facade(true).register(command(MEMBER_ID, KEY, TRANSFER_JOB_ID)).jobId()).isEqualTo("77");
        assertThat(result(handler(true))).isEqualTo(new Cafe24DetailImageApplyResult(1, "7301", "42", saved, 0, 0, 0, false));
        assertThat(product.saves).isOne();
    }

    @Test
    void failsWithoutRetryOnlyWhenNothingWasReplacedAndObjectsAreUnconfirmed() {
        given(execution.payloadJson()).willReturn(prepare(TRANSFER).payloadJson());
        product.confirmed.clear();
        assertFailed(MigrationErrorCode.DETAIL_IMAGE_OBJECTS_UNCONFIRMED, false);
        assertThat(product.saves).isZero();

        product.confirmed.add(storageKey(1));
        assertThat(result(handler(true))).isEqualTo(new Cafe24DetailImageApplyResult(1, "7301", "42", 4, 1, 1, 1, false));

        // 앞 시도가 일부를 바꾼 뒤라면 남은 참조를 알리는 실패다. 본문이 그대로라고 안내하지 않는다.
        assertFailed(MigrationErrorCode.DETAIL_IMAGE_OBJECTS_UNCONFIRMED, false);
        assertThat(product.saves).isOne();
    }

    @Test
    void retriesOnlyFailuresThatAFreshReadCanResolve() {
        given(execution.payloadJson()).willReturn(prepare(TRANSFER).payloadJson());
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

    @Test
    void stopsBeforeTheReplacementOnCancellationOrLeaseLoss() {
        given(execution.payloadJson()).willReturn(prepare(TRANSFER).payloadJson());
        willThrow(new JobCancelledException(JobCancelledException.Reason.LEASE_LOST)).given(execution).checkpoint(eq(40), anyString());

        assertThatThrownBy(() -> handler(true).execute(execution)).isInstanceOf(JobCancelledException.class);
        assertThat(product.saves).isZero();
    }

    @Test
    void failsWithoutRetryWhenDisabledOrThePayloadIsUnreadable() {
        String payload = prepare(TRANSFER).payloadJson();
        given(execution.payloadJson()).willReturn(payload);
        var disabled = catchThrowableOfType(JobExecutionException.class, () -> handler(false).execute(execution));
        assertThat(disabled.getErrorCode()).isEqualTo(MigrationErrorCode.DETAIL_IMAGE_DISABLED.getCode());
        assertThat(disabled.isRetryable()).isFalse();

        for (String unreadable : List.of(payload.replace(SECOND, FIRST), payload.replace(".png", ".gif"), payload.replace("\"memberId\":12", "\"memberId\":0"),
            payload.replace("\"memberId\":12,", ""), payload.replaceAll("\\[.*]", "[]"), payload.replace("{\"memberId\"", "{\"source\":1,\"memberId\""))) {
            given(execution.payloadJson()).willReturn(unreadable);
            assertFailed(MigrationErrorCode.DETAIL_IMAGE_APPLY_UNAVAILABLE, false);
        }
        assertThat(product.saves).isZero();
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
        var failure = catchThrowableOfType(MigrationException.class, () -> facade(true).register(command(MEMBER_ID, KEY, TRANSFER_JOB_ID)));
        assertThat(failure.getErrorCode()).isEqualTo(code);
        assertThat(failure).hasNoCause();
    }

    private void givenTransfer(String json) {
        given(results.findSucceededResult(TRANSFER_JOB_ID, "CAFE24_DETAIL_IMAGE_TRANSFER"))
            .willReturn(Optional.of(new JobSucceededResult("CAFE24_DETAIL_IMAGE_TRANSFER", json)));
    }

    private Cafe24DetailImageApplyAdminFacade facade(boolean enabled) {
        return new Cafe24DetailImageApplyAdminFacade(new Cafe24DetailImageApplyRegistrationProcessor(properties(enabled), JSON), results,
            new JobConcurrentRegistrationProcessor(jobs), new Cafe24DetailImageApplyPresenter());
    }

    private static JobRequest prepare(String transfer) {
        return new Cafe24DetailImageApplyRegistrationProcessor(properties(true), JSON).prepare(command(MEMBER_ID, KEY, TRANSFER_JOB_ID),
            Optional.of(new JobSucceededResult("CAFE24_DETAIL_IMAGE_TRANSFER", transfer)));
    }

    private Cafe24DetailImageApplyJobProcessor handler(boolean enabled) {
        var handler = new Cafe24DetailImageApplyJobProcessor(properties(enabled), product, product, JSON);
        assertThat(handler.options().maxConcurrencyPerInstance()).isOne();
        return handler;
    }

    private static Cafe24DetailImageProperties properties(boolean enabled) {
        return new Cafe24DetailImageProperties(enabled, null, null, 0, null, null, null, null, null, null);
    }

    private static Cafe24DetailImageApplyRegisterCommand command(long memberId, String key, long transferJobId) {
        return new Cafe24DetailImageApplyRegisterCommand(memberId, key, transferJobId);
    }

    private static Job job(JobRequest request) {
        return Job.register(JOB_ID, request.type(), request.payloadJson(), request.dedupKey(), request.requestedByMemberId(), 0, NOW, 3);
    }

    /** 취득 작업이 쓰는 레코드를 그대로 직렬화한다. 실패 한 건을 늘 더한다. */
    private static String transferResult(int staged) {
        return JSON.writeValueAsString(new Cafe24DetailImageTransferResult(1, "7301", 3,
            IntStream.rangeClosed(1, staged).mapToObj(i -> new Staged(hash(i), storageKey(i))).toList(),
            List.of(new Failed(hash(900), "FETCH", "RESPONSE_STATUS")), new Truncated(false, false)));
    }

    private static String hash(int value) {
        return String.format("%064x", value);
    }

    private static String storageKey(int value) {
        return "products/migrated/" + String.format("%064x", 1000 + value) + ".png";
    }

    private static List<String> logsOf(Class<?> type, Runnable action) {
        var logger = (Logger) LoggerFactory.getLogger(type);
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
    private static final class Product implements Cafe24DetailImageSourceQueryPort, Cafe24DetailImageReplacementPort {

        private final Set<String> remaining = new HashSet<>(Set.of(FIRST, SECOND));
        private final Set<String> confirmed = new HashSet<>(Set.of(storageKey(1), storageKey(2)));
        private long version = 3;
        private int unapproved;
        private int saves;
        private int editBeforeReplace;
        private int loseResponses;
        private MigrationErrorCode failure;

        @Override
        public Sources findSources(long productId) {
            assertThat(productId).isEqualTo(PRODUCT_ID);
            return new Sources(productId, version, List.of(), false);
        }

        @Override
        public Replaced replace(long productId, long requestedVersion, List<Approval> approvals) {
            assertThat(productId).isEqualTo(PRODUCT_ID);
            assertThat(approvals).extracting(Approval::sourceSha256).containsExactly(FIRST, SECOND);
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
            var replaceable = matched.stream().filter(approval -> confirmed.contains(approval.storageKey())).toList();
            if (!replaceable.isEmpty()) {
                replaceable.forEach(approval -> remaining.remove(approval.sourceSha256()));
                version++;
                saves++;
            }
            if (loseResponses-- > 0) {
                throw new MigrationException(MigrationErrorCode.DETAIL_IMAGE_REPLACEMENT_UNAVAILABLE);
            }
            return new Replaced(version, replaceable.size(), remaining.size() + unapproved, matched.size() - replaceable.size(), false);
        }
    }
}
