package com.commercefoundry.domainlayer.settlementreconcile.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.job.domain.model.JobCancelledException;
import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobExecutionException;
import com.commercefoundry.domainlayer.job.domain.model.JobHandlerOptions;
import com.commercefoundry.domainlayer.job.domain.model.JobOutcome;
import com.commercefoundry.domainlayer.settlementreconcile.application.model.SettlementReconcileFailure;
import com.commercefoundry.domainlayer.settlementreconcile.application.model.SettlementReconcileFailure.Kind;
import com.commercefoundry.domainlayer.settlementreconcile.application.port.out.SettlementReconcileGatewayPort;
import com.commercefoundry.domainlayer.settlementreconcile.application.port.out.query.SettlementReconcileQueryResult;
import com.commercefoundry.domainlayer.settlementreconcile.domain.model.SettlementMismatchFoundEvent;
import com.commercefoundry.security.principal.AdminPermission;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * 정산 대사 핸들러 — 포트와 이벤트 발행기는 스텁이다. "오늘" 은 KST 기준이라 UTC 로는 아직 어제인 시각을 쓴다(UTC 날짜로 계산하면 하루 어긋난다).
 * 시계는 2026-11-29T16:30Z = KST 2026-11-30 01:30 이라 어제는 11-29, 7일 전은 11-23 이다.
 */
class SettlementReconcileJobProcessorTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-29T16:30:00Z"), ZoneOffset.UTC);
    private static final LocalDate NEWEST = LocalDate.of(2026, 11, 29);
    private static final ObjectMapper MAPPER = JsonMapper.builder().build();

    private final SettlementReconcileGatewayPort gateway = mock(SettlementReconcileGatewayPort.class);
    private final ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
    private final JobExecution execution = mock(JobExecution.class);
    private final List<String> messages = new ArrayList<>();
    private SettlementReconcileJobProcessor handler;

    @BeforeEach
    void setUp() {
        handler = new SettlementReconcileJobProcessor(gateway, publisher, CLOCK, MAPPER, true);
        when(execution.payloadJson()).thenReturn("{}");
        when(execution.jobId()).thenReturn(42L);
        when(execution.attempt()).thenReturn(1);
        doAnswer(invocation -> {
            messages.add(invocation.getArgument(1));
            return null;
        }).when(execution).checkpoint(anyInt(), anyString());
    }

    private static SettlementReconcileQueryResult result(LocalDate soldDate, long newMismatchCount) {
        return new SettlementReconcileQueryResult(soldDate, 120, 5, newMismatchCount);
    }

    private void everyDaySucceedsWith(long newMismatchCount) {
        when(gateway.reconcile(any())).thenAnswer(invocation -> result(invocation.getArgument(0), newMismatchCount));
    }

    private List<LocalDate> requestedDates() {
        var captor = ArgumentCaptor.forClass(LocalDate.class);
        verify(gateway, atLeastOnce()).reconcile(captor.capture());
        return captor.getAllValues();
    }

    @Test
    @DisplayName("KST 어제부터 7일 전까지를 최신부터 하나씩 부르고, 신규 불일치를 합산해 결과 요약 · 알림 이벤트 한 건으로 낸다")
    void reconcilesSevenDaysNewestFirstAndSumsNewMismatches() {
        everyDaySucceedsWith(1);

        JobOutcome outcome = handler.execute(execution);

        assertThat(requestedDates()).containsExactly(NEWEST, NEWEST.minusDays(1), NEWEST.minusDays(2), NEWEST.minusDays(3), NEWEST.minusDays(4),
            NEWEST.minusDays(5), NEWEST.minusDays(6));
        assertThat(outcome.resultJson()).isEqualTo(
            "{\"totalDays\":7,\"confirmedDays\":7,\"skippedDays\":0,\"newMismatchCount\":7,\"summary\":\"7일 중 7일 확인, 새로 맞지 않는 거래 7건\"}");
        var event = ArgumentCaptor.forClass(Object.class);
        verify(publisher).publishEvent(event.capture());
        assertThat(event.getValue()).isEqualTo(new SettlementMismatchFoundEvent(42L, 7));
    }

    @Test
    @DisplayName("신규 불일치가 없으면 알림 이벤트를 내지 않는다")
    void noEventWithoutNewMismatches() {
        everyDaySucceedsWith(0);

        JobOutcome outcome = handler.execute(execution);

        assertThat(outcome.resultJson()).contains("\"newMismatchCount\":0");
        verifyNoInteractions(publisher);
    }

    @Test
    @DisplayName("진행 중(409)이거나 일시 장애인 날짜는 미완료로 두고 나머지를 계속한다 — 끝에 재시도 가능한 실패로 끝내고, 확인한 날짜의 신규 불일치는 알린다")
    void continuesPastInProgressAndUnavailableThenFailsRetryable() {
        when(gateway.reconcile(any())).thenAnswer(invocation -> {
            LocalDate date = invocation.getArgument(0);
            if (date.equals(NEWEST.minusDays(2))) {
                throw new SettlementReconcileFailure(Kind.IN_PROGRESS);
            }
            if (date.equals(NEWEST.minusDays(4))) {
                throw new SettlementReconcileFailure(Kind.UNAVAILABLE);
            }
            return result(date, 2);
        });

        assertThatThrownBy(() -> handler.execute(execution)).isInstanceOfSatisfying(JobExecutionException.class, exception -> {
            assertThat(exception.getErrorCode()).isEqualTo(SettlementReconcileJobProcessor.INCOMPLETE);
            assertThat(exception.isRetryable()).isTrue();
            assertThat(exception.getMessage()).isEqualTo("7일 중 5일 확인, 새로 맞지 않는 거래 10건, 일부 날짜는 끝내지 못했습니다.");
        });

        assertThat(requestedDates()).hasSize(7);
        var event = ArgumentCaptor.forClass(Object.class);
        verify(publisher).publishEvent(event.capture());
        assertThat(event.getValue()).isEqualTo(new SettlementMismatchFoundEvent(42L, 10));
    }

    @Test
    @DisplayName("payment 의 기능 꺼짐(409 001)은 즉시 재시도 불가 실패다 — 남은 날짜를 부르지 않는다")
    void paymentDisabledFailsImmediatelyWithoutRetry() {
        when(gateway.reconcile(any())).thenThrow(new SettlementReconcileFailure(Kind.DISABLED));

        assertThatThrownBy(() -> handler.execute(execution)).isInstanceOfSatisfying(JobExecutionException.class, exception -> {
            assertThat(exception.getErrorCode()).isEqualTo(SettlementReconcileJobProcessor.DISABLED);
            assertThat(exception.isRetryable()).isFalse();
        });

        verify(gateway, times(1)).reconcile(any());
        verifyNoInteractions(publisher);
    }

    @Test
    @DisplayName("그 밖의 4xx · 계약과 다른 응답(REJECTED)은 즉시 재시도 불가 실패다")
    void rejectedFailsImmediatelyWithoutRetry() {
        when(gateway.reconcile(any())).thenThrow(new SettlementReconcileFailure(Kind.REJECTED));

        assertThatThrownBy(() -> handler.execute(execution)).isInstanceOfSatisfying(JobExecutionException.class, exception -> {
            assertThat(exception.getErrorCode()).isEqualTo(SettlementReconcileJobProcessor.REJECTED);
            assertThat(exception.isRetryable()).isFalse();
        });

        verify(gateway, times(1)).reconcile(any());
    }

    @Test
    @DisplayName("앞 날짜에서 새 불일치를 찾은 뒤 거절을 만나도 찾은 건수는 알린다")
    void alertsFoundMismatchesEvenWhenLaterDateIsRejected() {
        when(gateway.reconcile(any())).thenAnswer(invocation -> {
            LocalDate date = invocation.getArgument(0);
            if (date.equals(NEWEST.minusDays(1))) {
                throw new SettlementReconcileFailure(Kind.REJECTED);
            }
            return result(date, 3);
        });

        assertThatThrownBy(() -> handler.execute(execution)).isInstanceOf(JobExecutionException.class);

        var event = ArgumentCaptor.forClass(Object.class);
        verify(publisher).publishEvent(event.capture());
        assertThat(event.getValue()).isEqualTo(new SettlementMismatchFoundEvent(42L, 3));
    }

    @Test
    @DisplayName("이 서비스의 플래그가 꺼져 있으면 payment 를 부르지 않고 재시도 불가 실패다 — 운영자 문구에 코드가 없다")
    void flagOffFailsWithoutCallingPayment() {
        var disabled = new SettlementReconcileJobProcessor(gateway, publisher, CLOCK, MAPPER, false);

        assertThatThrownBy(() -> disabled.execute(execution)).isInstanceOfSatisfying(JobExecutionException.class, exception -> {
            assertThat(exception.getErrorCode()).isEqualTo(SettlementReconcileJobProcessor.DISABLED);
            assertThat(exception.isRetryable()).isFalse();
            assertThat(exception.getMessage()).isEqualTo("정산 대사가 꺼져 있습니다.");
        });

        verifyNoInteractions(gateway, publisher);
    }

    @Test
    @DisplayName("취소 요청은 checkpoint 에서 올라온 신호를 잡지 않고 그대로 내보내 남은 날짜를 부르지 않는다 — 이미 찾은 불일치는 알린다")
    void cancelStopsBeforeNextDateAndRethrows() {
        when(gateway.reconcile(any())).thenAnswer(invocation -> result(invocation.getArgument(0), 1));
        // 세 번째 날짜 직전 checkpoint(진행 2/7)에서 취소 신호가 온다
        doThrow(new JobCancelledException(JobCancelledException.Reason.CANCEL_REQUESTED)).when(execution).checkpoint(eq(2 * 100 / 7), anyString());

        assertThatThrownBy(() -> handler.execute(execution)).isInstanceOfSatisfying(JobCancelledException.class,
            exception -> assertThat(exception.getReason()).isEqualTo(JobCancelledException.Reason.CANCEL_REQUESTED));

        verify(gateway, times(2)).reconcile(any());
        var event = ArgumentCaptor.forClass(Object.class);
        verify(publisher).publishEvent(event.capture());
        assertThat(event.getValue()).isEqualTo(new SettlementMismatchFoundEvent(42L, 2));
    }

    @Test
    @DisplayName("진행 문구는 날짜 수만 담는다 — 금액 · 결제키 · 주문번호 · 코드 원문이 없다")
    void progressMessagesCarryOnlyDayCounts() {
        everyDaySucceedsWith(4);

        handler.execute(execution);

        assertThat(messages).hasSize(8);
        assertThat(messages.subList(0, 7)).allMatch(message -> message.matches("정산 대사 확인 중 \\([0-6]/7일 확인\\)"));
        assertThat(messages.get(7)).isEqualTo("7일 중 7일 확인, 새로 맞지 않는 거래 28건");
        var percents = ArgumentCaptor.forClass(Integer.class);
        verify(execution, times(8)).checkpoint(percents.capture(), anyString());
        assertThat(percents.getAllValues()).containsExactly(0, 14, 28, 42, 57, 71, 85, 100);
    }

    @Test
    @DisplayName("알림 이벤트 발행이 실패해도 대사 결과를 가리지 않는다")
    void alertPublishFailureDoesNotFailTheJob() {
        everyDaySucceedsWith(1);
        doThrow(new IllegalStateException("listener down")).when(publisher).publishEvent(any(Object.class));

        JobOutcome outcome = handler.execute(execution);

        assertThat(outcome.resultJson()).contains("\"confirmedDays\":7");
    }

    @Test
    @DisplayName("payload 가 null · 공백이어도 비어 있는 {} 와 같다 — 어제부터 7일을 최신부터 부른다")
    void nullAndBlankPayloadBehaveLikeEmptyObject() {
        everyDaySucceedsWith(0);
        when(execution.payloadJson()).thenReturn(null, " ");

        handler.execute(execution);
        handler.execute(execution);

        assertThat(requestedDates()).hasSize(14).startsWith(NEWEST, NEWEST.minusDays(1)).endsWith(NEWEST.minusDays(5), NEWEST.minusDays(6));
    }

    @Test
    @DisplayName("payload 의 from · to 가 있으면 그 범위(포함)를 종료일부터 최신순으로 부르고, 분모는 실제 날짜 수다")
    void payloadRangeIsReconciledNewestFirstWithRealDenominator() {
        when(execution.payloadJson()).thenReturn("{\"from\":\"2026-11-25\",\"to\":\"2026-11-27\"}");
        everyDaySucceedsWith(1);

        JobOutcome outcome = handler.execute(execution);

        assertThat(requestedDates()).containsExactly(LocalDate.of(2026, 11, 27), LocalDate.of(2026, 11, 26), LocalDate.of(2026, 11, 25));
        assertThat(outcome.resultJson()).isEqualTo(
            "{\"totalDays\":3,\"confirmedDays\":3,\"skippedDays\":0,\"newMismatchCount\":3,\"summary\":\"3일 중 3일 확인, 새로 맞지 않는 거래 3건\"}");
        assertThat(messages.subList(0, 3)).containsExactly("정산 대사 확인 중 (0/3일 확인)", "정산 대사 확인 중 (1/3일 확인)", "정산 대사 확인 중 (2/3일 확인)");
        assertThat(messages.get(3)).isEqualTo("3일 중 3일 확인, 새로 맞지 않는 거래 3건");
        var percents = ArgumentCaptor.forClass(Integer.class);
        verify(execution, times(4)).checkpoint(percents.capture(), anyString());
        assertThat(percents.getAllValues()).containsExactly(0, 33, 66, 100);
    }

    @Test
    @DisplayName("하루짜리 범위 · 어제 하루 · 가장 오래된 허용일(오늘 − 90일)도 그대로 부른다")
    void singleDayAndBoundaryDaysAreAccepted() {
        everyDaySucceedsWith(0);
        when(execution.payloadJson()).thenReturn("{\"from\":\"2026-11-29\",\"to\":\"2026-11-29\"}", "{\"from\":\"2026-09-01\",\"to\":\"2026-09-01\"}");

        handler.execute(execution);
        handler.execute(execution);

        assertThat(requestedDates()).containsExactly(LocalDate.of(2026, 11, 29), LocalDate.of(2026, 9, 1));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
        "not json",
        "[]",
        "null",
        "\"2026-11-25\"",
        "{\"from\":\"2026-11-25\"}",
        "{\"to\":\"2026-11-27\"}",
        "{\"from\":\"2026-11-25\",\"to\":\"2026-11-27\",\"extra\":1}",
        "{\"from\":20261125,\"to\":\"2026-11-27\"}",
        "{\"from\":null,\"to\":\"2026-11-27\"}",
        "{\"from\":\"2026/11/25\",\"to\":\"2026-11-27\"}",
        "{\"from\":\"2026-02-30\",\"to\":\"2026-11-27\"}",
        "{\"from\":\"2026-11-28\",\"to\":\"2026-11-27\"}",
        "{\"from\":\"2026-11-20\",\"to\":\"2026-11-27\"}",
        "{\"from\":\"2026-11-29\",\"to\":\"2026-11-30\"}",
        "{\"from\":\"2026-11-30\",\"to\":\"2026-11-30\"}",
        "{\"from\":\"2026-12-01\",\"to\":\"2026-12-02\"}",
        "{\"from\":\"-999999999-01-01\",\"to\":\"2026-11-27\"}"
    })
    @DisplayName("payload 가 올바르지 않으면(형식 · 한쪽만 · 모르는 칸 · 순서 · 7일 초과 · 종료일이 오늘 이후) payment 를 부르지 않고 재시도 불가 실패다")
    void invalidPayloadFailsWithoutRetryAndWithoutCallingPayment(String payload) {
        when(execution.payloadJson()).thenReturn(payload);

        assertThatThrownBy(() -> handler.execute(execution)).isInstanceOfSatisfying(JobExecutionException.class, exception -> {
            assertThat(exception.getErrorCode()).isEqualTo(SettlementReconcileJobProcessor.PAYLOAD_INVALID);
            assertThat(exception.isRetryable()).isFalse();
            assertThat(exception.getMessage()).isEqualTo("정산 대사 기간이 올바르지 않습니다.");
        });

        verifyNoInteractions(gateway, publisher);
    }

    @Test
    @DisplayName("실행 시점에 오늘 − 90일보다 앞선 날짜는 실패시키지 않고 건너뛴다 — 나머지를 부르고 요약에 건너뛴 일수를 남긴다")
    void datesOlderThanNinetyDaysAtRunTimeAreSkipped() {
        // 오늘(KST) 11-30 − 90일 = 09-01. 08-28 ~ 08-31(4일)은 밀려났고 09-01 ~ 09-03(3일)은 아직 허용이다
        when(execution.payloadJson()).thenReturn("{\"from\":\"2026-08-28\",\"to\":\"2026-09-03\"}");
        everyDaySucceedsWith(1);

        JobOutcome outcome = handler.execute(execution);

        assertThat(requestedDates()).containsExactly(LocalDate.of(2026, 9, 3), LocalDate.of(2026, 9, 2), LocalDate.of(2026, 9, 1));
        assertThat(outcome.resultJson()).isEqualTo("{\"totalDays\":3,\"confirmedDays\":3,\"skippedDays\":4,\"newMismatchCount\":3,"
            + "\"summary\":\"3일 중 3일 확인, 새로 맞지 않는 거래 3건, 기간이 지나 건너뜀 4일\"}");
        assertThat(messages.get(messages.size() - 1)).isEqualTo("3일 중 3일 확인, 새로 맞지 않는 거래 3건, 기간이 지나 건너뜀 4일");
    }

    @Test
    @DisplayName("범위 전체가 90일 밖으로 밀려났으면 payment 를 부르지 않고 성공으로 끝낸다 — 요약에 건너뜀만 남는다")
    void wholeRangeOlderThanNinetyDaysIsSkippedWithoutCalls() {
        when(execution.payloadJson()).thenReturn("{\"from\":\"2026-08-01\",\"to\":\"2026-08-05\"}");

        JobOutcome outcome = handler.execute(execution);

        assertThat(outcome.resultJson()).isEqualTo("{\"totalDays\":0,\"confirmedDays\":0,\"skippedDays\":5,\"newMismatchCount\":0,"
            + "\"summary\":\"0일 중 0일 확인, 새로 맞지 않는 거래 0건, 기간이 지나 건너뜀 5일\"}");
        verifyNoInteractions(gateway, publisher);
    }

    @Test
    @DisplayName("작업 종류 · 조회 권한 · 이름 · 옵션 — 리스는 기본값(heartbeat 가 연장), 시도 3회, 실행 상한 2시간, 인스턴스당 동시 1건")
    void declaresTypePermissionNameAndOptions() {
        assertThat(handler.type()).isEqualTo("SETTLEMENT_RECONCILE");
        assertThat(handler.permission()).isEqualTo(AdminPermission.SETTLEMENT_READ);
        assertThat(handler.displayName()).isEqualTo("정산 대사");
        assertThat(handler.options()).isEqualTo(new JobHandlerOptions(null, 3, Duration.ofHours(2), 1));
    }

    @Test
    @DisplayName("실패 안내 문구는 운영자 말이다 — 코드 · 숫자 원문이 없고 모르는 코드는 엔진 공통 문구에 맡긴다")
    void failureNoticesAreOperatorLanguage() {
        for (String code : List.of(SettlementReconcileJobProcessor.DISABLED, SettlementReconcileJobProcessor.REJECTED,
            SettlementReconcileJobProcessor.INCOMPLETE, SettlementReconcileJobProcessor.PAYLOAD_INVALID)) {
            assertThat(handler.failureNotice(code)).isNotBlank().doesNotContain("SETTLEMENT").doesNotContainPattern("[0-9]{3}");
        }
        assertThat(handler.failureNotice("UNKNOWN_CODE")).isNull();
        assertThat(handler.failureNotice(null)).isNull();
        verify(gateway, never()).reconcile(any());
    }
}
