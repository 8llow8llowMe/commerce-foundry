package com.commercefoundry.domainlayer.settlementreconcile.application.service.processor;

import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobExecutionException;
import com.commercefoundry.domainlayer.job.domain.model.JobHandler;
import com.commercefoundry.domainlayer.job.domain.model.JobHandlerOptions;
import com.commercefoundry.domainlayer.job.domain.model.JobOutcome;
import com.commercefoundry.domainlayer.settlementreconcile.application.model.SettlementReconcileFailure;
import com.commercefoundry.domainlayer.settlementreconcile.application.port.out.SettlementReconcileGatewayPort;
import com.commercefoundry.domainlayer.settlementreconcile.application.port.out.query.SettlementReconcileQueryResult;
import com.commercefoundry.domainlayer.settlementreconcile.domain.model.SettlementMismatchFoundEvent;
import com.commercefoundry.domainlayer.settlementreconcile.domain.model.SettlementReconcilePeriod;
import com.commercefoundry.security.principal.AdminPermission;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 정산 대사 작업 {@code SETTLEMENT_RECONCILE} (#219 PR2 · PR3c, {@code payment-guide.md} §10). PG 매출일을
 * <b>최신부터 하나씩 차례로</b> payment 의 정산 수집 · 대사 internal 에 요청한다. 병렬로 부르지 않는다 — 다른 날짜의 대사가 같은 결제의 불일치 행을 두고
 * 겹치면 409 가 나고 PG 호출이 겹쳐 429 가 늘어난다. DB 에 쓰지 않는다 — 결과 기록은 payment 가 한다.
 *
 * <p><b>대사할 날짜(payload).</b> {@code {}}(정기 플래너 · 비었거나 공백)이면 오늘(KST) 기준 어제부터 7일 전까지다. {@code {"from":"yyyy-MM-dd","to":"yyyy-MM-dd"}} 이면
 * 그 범위(시작 · 끝 포함)를 종료일부터 최신순으로 본다 — 어드민 재대사 등록(PR3c)이 90일을 7일 이하 묶음으로 나눠 작업 여러 개로 등록한다. 한 작업을 7일 이하로 두는
 * 까닭은 아래 실행 시간 상한(2시간) 산정이 날짜당 최악 약 15분 × 7일 기준이기 때문이다. 형식 오류 · 두 날짜 중 하나만 있음 · 모르는 칸 · 시작이 종료보다 늦음 ·
 * 7일 초과 · 종료일이 어제 이후는 다시 해도 같아 재시도 없는 실패({@link #PAYLOAD_INVALID})다. 날짜 경계는 <b>실행 시점</b>의 오늘로 다시 본다.
 * <b>오늘 − 90일보다 앞선 날짜는 실패시키지 않고 건너뛴다</b> — 등록할 때는 허용 범위였는데 대기 · 재시도 중에 날이 바뀌어 밀려난 날짜가 있어도 payment 가
 * 어차피 거절할 날짜일 뿐이고, 나머지 날짜의 대사를 막을 이유가 없다. 건너뛴 일수는 결과 요약에 남긴다("기간이 지나 건너뜀 n일").
 *
 * <p><b>정기 실행은 기본 꺼짐이다.</b> 플래그 {@code operations.settlement-reconcile.enabled}({@code SETTLEMENT_RECONCILE_ENABLED}, 기본 false)가 닫혀 있으면
 * 재시도 없는 실패로 끝낸다. 플래너 {@code operations.jobs.planner.schedules} 에도 등록하지 않는다 — 켜는 순서는 {@code payment-guide.md} §10.
 *
 * <p><b>날짜별 결과</b>
 * <ul>
 *   <li>성공 — 불일치 신규 건수({@code newMismatchCount})를 누적한다.</li>
 *   <li>진행 중(409 {@code SETTLEMENT_002}) · 일시 장애(503 · 연결 실패 · 읽기 시간 초과 · 서킷 열림) — 그 날짜만 <b>미완료</b>로 세고 다음 날짜로 간다.
 *       409 는 끝난 것이 아니다. 끝에 미완료가 있으면 재시도 가능한 실패로 끝낸다. 날짜별로 멱등이라 전체를 다시 돌려도 안전하다 — 이미 대사한 날짜는
 *       같은 결과로 한 번 더 대사하고(새 불일치는 이미 열려 있어 다시 세지 않는다), 못 한 날짜만 새로 채운다.</li>
 *   <li>기능 꺼짐(409 {@code SETTLEMENT_001}) · 그 밖의 4xx(날짜 범위 · 인가 · 형식) · 계약과 다른 응답 — 다시 해도 같아 즉시 재시도 불가 실패다.</li>
 * </ul>
 *
 * <p><b>리스 · heartbeat.</b> payment 호출 한 번이 최악 약 13분, Feign read timeout 15분이라 호출 스레드가 그동안 막힌다. 그래도 이 작업의
 * 리스는 끊기지 않는다 — heartbeat 는 호출 스레드가 아니라 전용 스케줄러({@code jobLeaseTaskScheduler}, {@code JobWorkerFacade#run} 이 시작)가 주기(1분)마다 DB 의
 * {@code lease_expires_at} 을 연장한다(기본 리스 5분, {@code JobWorkerFacade#heartbeat} → {@code JobRunProcessor#heartbeat}). 그래서 리스는 기본값 그대로 두고
 * {@code maxRunDuration} 만 늘린다. 한 시도의 상한은 7일 × 최악 호출 15분 = 105분이라 2시간이면 모든 날짜가 느려도 끝나고, 그보다 오래 걸리는 시도는
 * heartbeat 가 {@code RUN_TIMEOUT}(재시도 없음)으로 끝낸다. 워커가 죽으면 heartbeat 도 멈춰 5분 뒤 만료 판정이 다른 워커에 돌려 주고, 그 사이 늦게 끝난 쪽의 기록은
 * {@code JobRunProcessor} 가 소유 확인으로 버린다 — 같은 작업이 두 워커에서 동시에 돌지 않는다.
 *
 * <p><b>불일치 알림.</b> 시도가 끝날 때(성공 · 실패 · 취소 · 리스 상실 모두 {@code finally}) 이미 확인한 날짜의 신규 불일치 합계가 1 이상이면
 * {@link SettlementMismatchFoundEvent} 를 낸다 — {@code notification} 컨텍스트의 이벤트 진입이 받아 알림을 남긴다. 알림 실패는 작업을 실패시키지 않는다.
 * 이미 연 불일치는 다음 시도에서 "새로" 로 다시 세지 않으므로 시도마다 알려도 같은 건이 두 번 알려지지 않는다.
 *
 * <p>진행 문구 · 결과 문구 · 실패 문구는 운영자가 읽는 말이다 — 건수만 싣고 금액 · 결제키 · 주문번호 · 거래키 · 오류 코드 원문을 싣지 않는다.
 */
@Slf4j
@Component
public class SettlementReconcileJobProcessor implements JobHandler {

    public static final String TYPE = "SETTLEMENT_RECONCILE";
    /** 정산 대사 기능이 꺼져 있다 — 이 서비스의 플래그 또는 payment 의 플래그. 재시도 없음. */
    public static final String DISABLED = "SETTLEMENT_RECONCILE_DISABLED";
    /** payment 가 요청을 받아들이지 않았다(날짜 범위 · 인가 · 계약). 재시도 없음. */
    public static final String REJECTED = "SETTLEMENT_RECONCILE_REJECTED";
    /** 일부 날짜를 끝내지 못했다. 재시도한다. */
    public static final String INCOMPLETE = "SETTLEMENT_RECONCILE_INCOMPLETE";
    /** payload 의 날짜 범위가 올바르지 않다(형식 · 순서 · 7일 초과 · 종료일이 어제 이후). 재시도 없음. */
    public static final String PAYLOAD_INVALID = "SETTLEMENT_RECONCILE_PAYLOAD_INVALID";

    /** 한 작업이 대사하는 최대 매출일 수. 빈 payload 면 어제부터 이만큼이다. {@code payment-guide.md} §10 "정기 실행은 매일 최근 7일". */
    static final int DAYS = SettlementReconcilePeriod.BATCH_DAYS;
    /** 한 시도의 상한. 7일 × 호출 한 번 최악 15분(Feign read timeout) = 105분보다 길어야 느린 날에도 끝난다. */
    static final Duration MAX_RUN_DURATION = Duration.ofHours(2);
    static final int MAX_ATTEMPTS = 3;

    private final SettlementReconcileGatewayPort gatewayPort;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;
    private final ObjectMapper mapper;
    private final boolean enabled;

    public SettlementReconcileJobProcessor(
        SettlementReconcileGatewayPort gatewayPort, ApplicationEventPublisher eventPublisher, Clock clock, ObjectMapper mapper,
        @Value("${operations.settlement-reconcile.enabled:false}") boolean enabled
    ) {
        this.gatewayPort = gatewayPort;
        this.eventPublisher = eventPublisher;
        this.clock = clock;
        this.mapper = mapper;
        this.enabled = enabled;
    }

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public AdminPermission permission() {
        return AdminPermission.SETTLEMENT_READ;
    }

    @Override
    public String displayName() {
        return "정산 대사";
    }

    @Override
    public String failureNotice(String errorCode) {
        if (errorCode == null) {
            return null;
        }
        return switch (errorCode) {
            case DISABLED -> "정산 대사가 꺼져 있어 실행하지 못했습니다. 정산 대사를 켠 뒤 다시 시도해 주세요.";
            case REJECTED -> "정산 대사 요청이 받아들여지지 않았습니다. 다시 시도해도 같으니 담당자에게 문의해 주세요.";
            case INCOMPLETE -> "일부 날짜의 정산 대사를 끝내지 못했습니다. 잠시 뒤 다시 시도해 주세요. 자동으로 다시 확인합니다.";
            case PAYLOAD_INVALID -> "정산 대사 기간이 올바르지 않아 실행하지 못했습니다. 기간을 다시 선택해 등록해 주세요.";
            default -> null;
        };
    }

    /** 리스는 기본값(heartbeat 가 연장한다)이고 실행 시간 상한만 2시간이다. 동시 실행은 인스턴스당 1건 — 날짜를 병렬로 부르지 않는 규칙과 같다. */
    @Override
    public JobHandlerOptions options() {
        return new JobHandlerOptions(null, MAX_ATTEMPTS, MAX_RUN_DURATION, 1);
    }

    @Override
    public JobOutcome execute(JobExecution execution) {
        if (!enabled) {
            throw new JobExecutionException(DISABLED, false, "정산 대사가 꺼져 있습니다.");
        }
        // 날짜 범위가 틀리면 payment 를 부르기 전에 끝낸다 — 확인한 날짜가 없어 알릴 것도 없다
        DayPlan plan = plan(execution.payloadJson(), SettlementReconcilePeriod.today(clock));
        Tally tally = new Tally(plan.dates().size(), plan.skippedDays());
        try {
            reconcileDays(execution, plan.dates(), tally);
            execution.checkpoint(100, summary(tally));
            if (tally.unconfirmedDays > 0) {
                // 날짜별 멱등이라 전체 재실행이 안전하다 — 확인한 날짜는 같은 결과로 한 번 더, 못 한 날짜는 새로 채운다
                throw new JobExecutionException(INCOMPLETE, true, summary(tally) + ", 일부 날짜는 끝내지 못했습니다.");
            }
            log.info("settlement reconcile finished. jobId={}, attempt={}, totalDays={}, confirmedDays={}, skippedDays={}, newMismatchCount={}",
                execution.jobId(), execution.attempt(), tally.totalDays, tally.confirmedDays, tally.skippedDays, tally.newMismatchCount);
            return new JobOutcome(resultJson(tally));
        } finally {
            // 성공 · 실패 · 취소 · 리스 상실 어느 쪽이든 이미 확인한 날짜의 신규 불일치는 알린다 — 다음 시도는 같은 건을 "새로" 로 다시 세지 않는다
            alertIfAny(execution.jobId(), tally.newMismatchCount);
        }
    }

    /**
     * 최신부터 하나씩. 날짜마다 먼저 checkpoint 를 둔다 — 취소 요청 · 리스 상실 · 실행 시간 초과는 여기서 {@code JobCancelledException} 으로 올라오고 잡지 않는다.
     * 호출 중에는 checkpoint 를 부를 수 없어 그 날짜의 응답이 올 때까지(최대 15분) 기다린다.
     */
    private void reconcileDays(JobExecution execution, List<LocalDate> dates, Tally tally) {
        int total = dates.size();
        for (int handled = 0; handled < total; handled++) {
            execution.checkpoint(handled * 100 / total, "정산 대사 확인 중 (" + handled + "/" + total + "일 확인)");
            try {
                SettlementReconcileQueryResult result = gatewayPort.reconcile(dates.get(handled));
                tally.confirmedDays++;
                tally.newMismatchCount += result.newMismatchCount();
            } catch (SettlementReconcileFailure failure) {
                switch (failure.kind()) {
                    // 409 는 끝난 것이 아니다. 503 · 연결 실패 · 시간 초과도 같다 — 그 날짜만 미완료로 두고 다음 날짜를 계속한다
                    case IN_PROGRESS, UNAVAILABLE -> tally.unconfirmedDays++;
                    case DISABLED -> throw new JobExecutionException(DISABLED, false, "정산 대사가 꺼져 있습니다.");
                    case REJECTED -> throw new JobExecutionException(REJECTED, false, "정산 대사 요청이 받아들여지지 않았습니다.");
                }
            }
        }
    }

    /** 알림은 부가 기능이다 — 보내지 못해도 대사 결과를 가리지 않는다. 로그에는 작업 아이디만 남긴다. */
    private void alertIfAny(long jobId, long newMismatchCount) {
        if (newMismatchCount <= 0) {
            return;
        }
        try {
            eventPublisher.publishEvent(new SettlementMismatchFoundEvent(jobId, newMismatchCount));
        } catch (RuntimeException ignored) {
            log.warn("settlement reconcile alert not published. jobId={}", jobId);
        }
    }

    /**
     * payload 로 이번 시도가 대사할 날짜(최신부터)와 건너뛸 일수를 정한다. 오늘은 실행 시점의 KST 날짜다.
     *
     * @throws JobExecutionException {@link #PAYLOAD_INVALID} 범위가 올바르지 않다 — 재시도 없음
     */
    private DayPlan plan(String payloadJson, LocalDate today) {
        JsonNode root = parsePayload(payloadJson);
        SettlementReconcilePeriod period;
        if (root.size() == 0) {
            period = new SettlementReconcilePeriod(today.minusDays(DAYS), today.minusDays(1));
        } else {
            JsonNode from = root.get("from");
            JsonNode to = root.get("to");
            if (root.size() != 2 || from == null || to == null || !from.isString() || !to.isString()) {
                throw payloadInvalid();
            }
            LocalDate fromDate = parseDate(from.stringValue());
            LocalDate toDate = parseDate(to.stringValue());
            // 오늘 − 90일보다 앞선 시작일만 허용한다(FROM_TOO_OLD) — 아래에서 그 날짜들을 건너뛴다. 순서 · 종료일 위반은 실패다
            var violation = SettlementReconcilePeriod.violation(fromDate, toDate, today);
            if (violation.isPresent() && violation.get() != SettlementReconcilePeriod.Violation.FROM_TOO_OLD) {
                throw payloadInvalid();
            }
            period = new SettlementReconcilePeriod(fromDate, toDate);
            if (!period.fitsOneBatch()) {
                throw payloadInvalid();
            }
        }
        List<LocalDate> dates = period.datesNewestFirst().stream().filter(date -> SettlementReconcilePeriod.reconcilable(date, today)).toList();
        return new DayPlan(dates, period.dayCount() - dates.size());
    }

    /** 비었으면(null · 공백) {@code {}} 와 같다. JSON 객체가 아니면 올바르지 않다. */
    private JsonNode parsePayload(String payloadJson) {
        if (payloadJson == null || payloadJson.isBlank()) {
            return mapper.createObjectNode();
        }
        JsonNode root;
        try {
            root = mapper.readTree(payloadJson);
        } catch (JacksonException exception) {
            throw payloadInvalid();
        }
        if (root == null || !root.isObject()) {
            throw payloadInvalid();
        }
        return root;
    }

    private static LocalDate parseDate(String text) {
        try {
            return LocalDate.parse(text);
        } catch (DateTimeParseException exception) {
            throw payloadInvalid();
        }
    }

    /** 문구에 payload 원문 · 날짜를 싣지 않는다 — 운영자 안내는 {@link #failureNotice} 가 한다. */
    private static JobExecutionException payloadInvalid() {
        return new JobExecutionException(PAYLOAD_INVALID, false, "정산 대사 기간이 올바르지 않습니다.");
    }

    /** "n일 중 m일 확인, 새로 맞지 않는 거래 k건" — n 은 이번 작업이 실제로 대사할 일수다. 건너뛴 날짜가 있으면 뒤에 일수를 붙인다. */
    private static String summary(Tally tally) {
        String text = tally.totalDays + "일 중 " + tally.confirmedDays + "일 확인, 새로 맞지 않는 거래 " + tally.newMismatchCount + "건";
        return tally.skippedDays > 0 ? text + ", 기간이 지나 건너뜀 " + tally.skippedDays + "일" : text;
    }

    /** 문구에 따옴표 · 역슬래시가 없어 이스케이프가 필요 없다. 숫자 칸은 건수뿐이다. */
    private static String resultJson(Tally tally) {
        return String.format(Locale.ROOT,
            "{\"totalDays\":%d,\"confirmedDays\":%d,\"skippedDays\":%d,\"newMismatchCount\":%d,\"summary\":\"%s\"}",
            tally.totalDays, tally.confirmedDays, tally.skippedDays, tally.newMismatchCount, summary(tally));
    }

    /** 이번 시도가 대사할 날짜(최신부터)와, 90일 밖이라 건너뛸 일수. */
    private record DayPlan(List<LocalDate> dates, int skippedDays) {
    }

    /** 한 시도의 진행 집계. 실행 스레드 하나만 쓴다. */
    private static final class Tally {
        private final int totalDays;
        private final int skippedDays;
        private int confirmedDays;
        private int unconfirmedDays;
        private long newMismatchCount;

        private Tally(int totalDays, int skippedDays) {
            this.totalDays = totalDays;
            this.skippedDays = skippedDays;
        }
    }
}
