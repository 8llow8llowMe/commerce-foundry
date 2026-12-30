package com.commercefoundry.domainlayer.migration.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.job.application.service.processor.JobContextReadProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.RetryPolicy;
import com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.response.Cafe24DetailImageApplyJobResponse;
import com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.response.Cafe24DetailImageTransferJobResponse;
import com.commercefoundry.domainlayer.migration.adapter.in.admin.presenter.Cafe24DetailImageJobPresenter;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24DetailImageJobSummaryProcessor;
import com.commercefoundry.domainlayer.migration.domain.model.Cafe24DetailImageApplyOutcome;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.json.JsonMapper;

/** 저장된 작업 행만으로 만든다. 못 읽는 값이 있어도 조회는 실패하지 않는다. */
class Cafe24DetailImageJobAdminFacadeTest {

    private static final Instant NOW = Instant.parse("2026-12-03T03:00:00Z");
    private static final long ADMIN = 9L;
    private static final String TRANSFER = "CAFE24_DETAIL_IMAGE_TRANSFER";
    private static final String APPLY = "CAFE24_DETAIL_IMAGE_APPLY";
    private static final String TRANSFER_PAYLOAD = "{\"memberId\":12,\"productId\":7301,\"requestKeySha256\":\"synthetic\"}";
    private static final String APPLY_PAYLOAD = "{\"memberId\":12,\"productId\":7301,\"transferJobId\":42,\"requestKeySha256\":\"synthetic\","
        + "\"stagedAt\":\"2026-12-03T02:00:00Z\",\"approvals\":[{\"sourceSha256\":\"first\"},{\"sourceSha256\":\"second\"}]}";
    private static final String V3 = "{\"schemaVersion\":3,\"productId\":\"7301\",\"transferJobId\":\"42\",\"version\":4,\"replaced\":3,\"replacedImages\":2,"
        + "\"unresolved\":1,\"unconfirmed\":0,\"sanitized\":false,\"promoted\":2}";

    private final JobContextReadProcessor jobs = mock(JobContextReadProcessor.class);
    private final Cafe24DetailImageJobAdminFacade facade = facade(new Cafe24DetailImageJobSummaryProcessor(JsonMapper.builder().build()));

    /** 대상 상품과 고른 이미지 수는 등록할 때 정해진다. 결과는 성공한 작업에만 있다. */
    @Test
    void showsTheTargetInEveryStatusAndTheOutcomeOnlyAfterSuccess() {
        for (Job transfer : everyStatus(TRANSFER, TRANSFER_PAYLOAD)) {
            given(jobs.findById(42L)).willReturn(Optional.of(transfer));
            assertThat(facade.getTransferJob(42L, ADMIN)).isEqualTo(new Cafe24DetailImageTransferJobResponse("77", "7301"));
        }
        for (Job apply : everyStatus(APPLY, APPLY_PAYLOAD)) {
            assertThat(applied(apply)).isEqualTo(new Cafe24DetailImageApplyJobResponse("77", "7301", "42", 2, null, null));
        }
        assertThat(applied(succeeded(APPLY_PAYLOAD, V3)))
            .isEqualTo(new Cafe24DetailImageApplyJobResponse("77", "7301", "42", 2, Cafe24DetailImageApplyOutcome.REPLACED.toMetadata(), 2L));
    }

    /** 0건 성공은 "이미 반영됨"과 "본문에서 빠짐"을 가르지 못한다. 성공과는 구분하되 어느 쪽으로도 단정하지 않는다. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
        {"schemaVersion":3,"replaced":3,"replacedImages":2}    | REPLACED           | 2
        {"schemaVersion":3,"replaced":3,"replacedImages":null} | REPLACED           |
        {"schemaVersion":2,"replaced":3}                       | REPLACED           |
        {"schemaVersion":3,"replaced":0,"replacedImages":0}    | NO_NEW_REPLACEMENT | 0
        {"schemaVersion":3,"replaced":0,"replacedImages":null} | NO_NEW_REPLACEMENT | 0
        {"schemaVersion":2,"replaced":0}                       | NO_NEW_REPLACEMENT | 0
        {"schemaVersion":1,"replaced":3}                       | UNKNOWN            |
        {"schemaVersion":4,"replaced":3,"replacedImages":2}    | UNKNOWN            |
        {"replaced":3,"replacedImages":2}                      | UNKNOWN            |
        {"schemaVersion":3,"replacedImages":2}                 | UNKNOWN            |
        {"schemaVersion":3,"replaced":"3","replacedImages":2}  | UNKNOWN            |
        {"schemaVersion":3,"replaced":-1,"replacedImages":2}   | UNKNOWN            |
        []                                                     | UNKNOWN            |
        not json                                               | UNKNOWN            |
                                                               | UNKNOWN            |
        """)
    void classifiesTheOutcomeOfASucceededJob(String result, Cafe24DetailImageApplyOutcome outcome, Long replacedImages) {
        assertThat(applied(succeeded(APPLY_PAYLOAD, result)))
            .isEqualTo(new Cafe24DetailImageApplyJobResponse("77", "7301", "42", 2, outcome.toMetadata(), replacedImages));
    }

    @Test
    void leavesOutOnlyWhatItCannotRead() {
        for (String unreadable : List.of("not json", "[]", "null", "{}", "{\"productId\":\"7301\",\"transferJobId\":0,\"approvals\":2}")) {
            given(jobs.findById(42L)).willReturn(Optional.of(job(TRANSFER, unreadable)));
            assertThat(facade.getTransferJob(42L, ADMIN)).isEqualTo(new Cafe24DetailImageTransferJobResponse("77", null));
            assertThat(applied(succeeded(unreadable, V3)))
                .isEqualTo(new Cafe24DetailImageApplyJobResponse("77", null, null, null, Cafe24DetailImageApplyOutcome.REPLACED.toMetadata(), 2L));
        }
    }

    /** 없는 작업 · 다른 종류 · 요청자에게만 보이는 작업을 같은 404 로 답하고, 저장된 입력은 읽지 않는다. */
    @Test
    void hidesOtherJobsWithoutReadingTheirInput() {
        var summaries = mock(Cafe24DetailImageJobSummaryProcessor.class);
        var hiding = facade(summaries);
        given(jobs.findById(1L)).willReturn(Optional.empty());
        given(jobs.findById(2L)).willReturn(Optional.of(job("SALES_REPORT_EXPORT", TRANSFER_PAYLOAD)));
        given(jobs.findById(3L)).willReturn(Optional.of(job("CAFE24_PRODUCT_PREFLIGHT", TRANSFER_PAYLOAD)));
        given(jobs.findById(4L)).willReturn(Optional.of(job(TRANSFER, TRANSFER_PAYLOAD)));
        given(jobs.findById(5L)).willReturn(Optional.of(job(APPLY, APPLY_PAYLOAD)));

        for (long jobId : List.of(1L, 2L, 3L, 5L)) {
            assertNotFound(() -> hiding.getTransferJob(jobId, ADMIN));
        }
        for (long jobId : List.of(1L, 2L, 3L, 4L)) {
            assertNotFound(() -> hiding.getApplyJob(jobId, ADMIN));
        }
        verifyNoInteractions(summaries);
    }

    private static void assertNotFound(Runnable read) {
        assertThat(catchThrowableOfType(MigrationException.class, read::run).getErrorCode()).isEqualTo(MigrationErrorCode.DETAIL_IMAGE_JOB_NOT_FOUND);
    }

    private Cafe24DetailImageApplyJobResponse applied(Job job) {
        given(jobs.findById(77L)).willReturn(Optional.of(job));
        return facade.getApplyJob(77L, ADMIN);
    }

    private Cafe24DetailImageJobAdminFacade facade(Cafe24DetailImageJobSummaryProcessor summaries) {
        return new Cafe24DetailImageJobAdminFacade(jobs, summaries, new Cafe24DetailImageJobPresenter());
    }

    /** 대기 · 실행 · 재시도 대기 · 실패 · 취소. */
    private static List<Job> everyStatus(String type, String payload) {
        var retry = new RetryPolicy(Duration.ofSeconds(30), 4, Duration.ofMinutes(30), 0.0);
        Job queued = job(type, payload);
        Job running = queued.claim("worker-1", NOW, Duration.ofMinutes(5));
        return List.of(queued, running, running.fail("MIGRATION_510", null, true, NOW, retry), running.fail("MIGRATION_512", null, false, NOW, retry),
            queued.cancel(NOW));
    }

    private static Job succeeded(String payload, String result) {
        return job(APPLY, payload).claim("worker-1", NOW, Duration.ofMinutes(5)).succeed(result, NOW);
    }

    private static Job job(String type, String payload) {
        return Job.register(77L, type, payload, null, 12L, 0, NOW, 3);
    }
}
