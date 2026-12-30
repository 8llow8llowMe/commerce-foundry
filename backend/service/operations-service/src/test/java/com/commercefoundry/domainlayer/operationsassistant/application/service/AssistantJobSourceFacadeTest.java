package com.commercefoundry.domainlayer.operationsassistant.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.job.application.service.processor.JobContextReadProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobCancelledException;
import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobExecutionException;
import com.commercefoundry.domainlayer.operationsassistant.adapter.out.persistence.AssistantFindingQueryAdapter;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantFindingQueryProcessor;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingOpenCounts;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingOpenSnapshot;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportStoreProcessor;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 실행 중인 작업 행의 소유권 확인. 어떤 작업 종류에도 같은 검사를 쓴다. */
class AssistantJobSourceFacadeTest {

    private static final String TYPE = "SYNTHETIC_ASSISTANT_JOB";
    private static final String WORKER = "synthetic-worker";
    private static final Instant NOW = Instant.parse("2026-12-30T01:00:00Z");
    private static final Job RUNNING = job(7L, "{}").claim(WORKER, NOW, Duration.ofMinutes(1));

    private final JobContextReadProcessor jobs = mock(JobContextReadProcessor.class);
    private final AssistantFindingQueryProcessor findings = mock(AssistantFindingQueryProcessor.class);
    private final AssistantJobSourceFacade facade =
        new AssistantJobSourceFacade(Clock.fixed(NOW, ZoneOffset.UTC), jobs, mock(SalesReportStoreProcessor.class), findings);

    @Test
    @DisplayName("저장 행과 실행이 같으면 요청자를 돌려준다")
    void returnsTheStoredRequester() {
        when(jobs.findById(13L)).thenReturn(Optional.of(RUNNING));

        assertThat(facade.runningRequester(execution(TYPE, WORKER, 1, "{}"), TYPE)).isEqualTo(7L);
    }

    @Test
    @DisplayName("종류가 다르면 행을 읽지 않고, 행이 없거나 시도 · 입력 · 상태 · 요청자가 다르면 다시 시도하지 않는 실패다")
    void rejectsExecutionsThatDoNotMatchTheStoredRow() {
        assertInvalid(execution("OTHER", WORKER, 1, "{}"));
        verifyNoInteractions(jobs);

        when(jobs.findById(13L)).thenReturn(Optional.empty(), Optional.of(RUNNING), Optional.of(RUNNING), Optional.of(job(7L, "{}")),
            Optional.of(job(null, "{}").claim(WORKER, NOW, Duration.ofMinutes(1))));
        assertInvalid(execution(TYPE, WORKER, 1, "{}"));
        assertInvalid(execution(TYPE, WORKER, 2, "{}"));
        assertInvalid(execution(TYPE, WORKER, 1, "{\"changed\":true}"));
        assertInvalid(execution(TYPE, WORKER, 1, "{}"));
        assertInvalid(execution(TYPE, WORKER, 1, "{}"));
    }

    @Test
    @DisplayName("다른 작업자가 가져갔거나 lease 가 끝났으면 LEASE_LOST, 취소를 요청받았으면 CANCEL_REQUESTED 로 멈춘다")
    void stopsWhenTheRunIsNoLongerOwned() {
        when(jobs.findById(13L)).thenReturn(Optional.of(RUNNING), Optional.of(job(7L, "{}").claim(WORKER, NOW, Duration.ZERO)),
            Optional.of(RUNNING.requestCancel(7L, NOW)));

        assertCancelled(execution(TYPE, "other-worker", 1, "{}"), JobCancelledException.Reason.LEASE_LOST);
        assertCancelled(execution(TYPE, WORKER, 1, "{}"), JobCancelledException.Reason.LEASE_LOST);
        assertCancelled(execution(TYPE, WORKER, 1, "{}"), JobCancelledException.Reason.CANCEL_REQUESTED);
    }

    @Test
    @DisplayName("매출 집계 읽기는 바깥 트랜잭션을 열지 않는다 — 커넥션을 하나만 쓴다")
    void readsSalesTotalsInASingleTransaction() throws NoSuchMethodException {
        assertThat(AssistantJobSourceFacade.class.isAnnotationPresent(Transactional.class)).isFalse();
        assertThat(AssistantJobSourceFacade.class.getMethod("readSalesTotals", LocalDate.class, LocalDate.class, ZoneId.class)
            .isAnnotationPresent(Transactional.class)).isFalse();
        assertThat(SalesReportStoreProcessor.class.getMethod("readRangeTotals", LocalDate.class, LocalDate.class, ZoneId.class)
            .getAnnotation(Transactional.class).propagation()).isEqualTo(Propagation.REQUIRES_NEW);
    }

    @Test
    @DisplayName("탐지 결과 건수와 스캔 상태는 안쪽에 트랜잭션이 없어 이 경계에서 읽기 전용으로 하나만 열고, 한 시점의 값으로 읽는다")
    void readsFindingCountsAndTheScanStateInASingleTransaction() throws NoSuchMethodException {
        var snapshot = AssistantFindingOpenSnapshot.of(new AssistantFindingOpenCounts(0, 2, 1), null);
        when(findings.openSnapshot(AssistantFindingType.HIGH_VALUE_ORDER)).thenReturn(snapshot);

        assertThat(facade.readOpenFindings(AssistantFindingType.HIGH_VALUE_ORDER)).isEqualTo(snapshot);
        var boundary = AssistantJobSourceFacade.class.getMethod("readOpenFindings", AssistantFindingType.class).getAnnotation(Transactional.class);
        assertThat(boundary.readOnly()).isTrue();
        assertThat(boundary.propagation()).isEqualTo(Propagation.REQUIRES_NEW);
        assertThat(boundary.isolation()).isEqualTo(Isolation.REPEATABLE_READ);
        for (Class<?> inner : new Class<?>[] {AssistantFindingQueryProcessor.class, AssistantFindingQueryAdapter.class}) {
            assertThat(inner.isAnnotationPresent(Transactional.class)).isFalse();
        }
        for (var read : List.of(AssistantFindingQueryProcessor.class.getMethod("openSnapshot", AssistantFindingType.class),
            AssistantFindingQueryAdapter.class.getMethod("countOpen", AssistantFindingType.class),
            AssistantFindingQueryAdapter.class.getMethod("findScan", AssistantFindingType.class))) {
            assertThat(read.isAnnotationPresent(Transactional.class)).as(read.getName()).isFalse();
        }
    }

    private void assertInvalid(JobExecution execution) {
        assertThatThrownBy(() -> facade.runningRequester(execution, TYPE)).isInstanceOfSatisfying(JobExecutionException.class, failure -> {
            assertThat(failure.getErrorCode()).isEqualTo("ASSISTANT_SALES_EXECUTION_INVALID");
            assertThat(failure.isRetryable()).isFalse();
        });
    }

    private void assertCancelled(JobExecution execution, JobCancelledException.Reason reason) {
        assertThatThrownBy(() -> facade.runningRequester(execution, TYPE))
            .isInstanceOfSatisfying(JobCancelledException.class, stopped -> assertThat(stopped.getReason()).isEqualTo(reason));
    }

    private static Job job(Long requester, String payload) {
        return Job.register(13L, TYPE, payload, null, requester, 0, NOW, 2);
    }

    private static JobExecution execution(String type, String worker, int attempt, String payload) {
        var execution = mock(JobExecution.class);
        when(execution.jobId()).thenReturn(13L);
        when(execution.type()).thenReturn(type);
        when(execution.workerId()).thenReturn(worker);
        when(execution.attempt()).thenReturn(attempt);
        when(execution.payloadJson()).thenReturn(payload);
        return execution;
    }
}
