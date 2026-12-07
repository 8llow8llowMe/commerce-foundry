package com.commercefoundry.domainlayer.salesreport.application.service.processor;

import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobExecutionException;
import com.commercefoundry.domainlayer.job.domain.model.JobHandler;
import com.commercefoundry.domainlayer.job.domain.model.JobHandlerOptions;
import com.commercefoundry.domainlayer.job.domain.model.JobOutcome;
import com.commercefoundry.domainlayer.salesreport.application.exception.SalesReportRecoveryConflictException;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportContent;
import com.commercefoundry.domainlayer.salesreport.application.port.out.query.SalesDailyRowsQueryResult;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReport;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import com.commercefoundry.global.properties.SalesReportProperties;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.security.principal.AdminPermission;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 매출 리포트 작업 {@value #TYPE} (#220 PR3b, {@code sales-report.md} §7). 일별 요약 세 테이블만 합산한다 — 주문 · 결제 · 상품 서비스를 다시 부르지 않는다.
 *
 * <ul>
 *   <li>payload {@code {"period":"DAILY|WEEKLY|MONTHLY","date":"yyyy-MM-dd"(선택),"source":"REQUESTED"(선택)}}. date 가 없으면 매장 시간대 오늘 바로 앞에 끝난 기간
 *       (어제 · 지난주 월 ~ 일 · 지난달), 있으면 그 날짜가 속한 기간이다. 끝나지 않은 기간(오늘 이후 포함)은 재시도 없는 실패다.</li>
 *   <li>{@code source} 는 어드민 요청 API 만 넣는다. 없으면 정기 생성(SCHEDULED)이다 — 정기 생성만 리포트 준비 알림 이벤트를 받은 알림 센터가 운영자 전원에게 알린다.</li>
 *   <li>날짜가 확정된 정기 작업은 이전 시도의 저장 결과를 재사용한다. 별도로 등록된 생성은 독립 이력이다.</li>
 *   <li>작업 결과 JSON 에는 저장된 리포트 아이디 · 기간 · 결측일 수만 싣고, 정기 알림은 작업의 성공 커밋 뒤 발행한다.</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SalesReportJobProcessor implements JobHandler {

    public static final String TYPE = "SALES_REPORT";
    public static final String SOURCE_REQUESTED = "REQUESTED";
    static final String DISABLED = "SALES_REPORT_DISABLED";
    static final String PAYLOAD_INVALID = "SALES_REPORT_PAYLOAD_INVALID";
    static final String RESULT_TOO_LARGE = "SALES_REPORT_RESULT_TOO_LARGE";
    static final String DAILY_NET_AMOUNT_OVERFLOW = "SALES_REPORT_DAILY_NET_AMOUNT_OVERFLOW";
    static final String PAYMENT_METHOD_TOTAL_OVERFLOW = "SALES_REPORT_PAYMENT_METHOD_TOTAL_OVERFLOW";
    /** 한 시도의 시간 상한. DB 읽기 네 번(월간도 일별 요약 31일치) · 계산 · 쓰기 한 번이라 보통 1초 안팎이다. */
    static final Duration MAX_RUN_DURATION = Duration.ofMinutes(5);
    private static final Set<String> PAYLOAD_FIELDS = Set.of("period", "date", "source");

    private final SalesReportProperties properties;
    private final SalesReportStoreProcessor store;
    private final SnowflakeIdGenerator ids;
    private final ObjectMapper mapper;
    private final Clock clock;

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public AdminPermission permission() {
        return AdminPermission.REPORT_READ;
    }

    @Override
    public String displayName() {
        return "매출 리포트 만들기";
    }

    @Override
    public JobHandlerOptions options() {
        // 시도 횟수 · lease · 동시 실행은 엔진 기본값이다. 날짜가 확정된 정기 작업은 저장소에서 결과를 한 건으로 확정한다.
        return new JobHandlerOptions(null, null, MAX_RUN_DURATION, null);
    }

    @Override
    public String failureNotice(String errorCode) {
        if (errorCode == null) {
            return null;
        }
        return switch (errorCode) {
            case DISABLED -> "매출 리포트가 꺼져 있습니다.";
            case PAYLOAD_INVALID -> "리포트 기간을 확인해 주세요. 아직 끝나지 않은 기간은 만들 수 없습니다.";
            case RESULT_TOO_LARGE -> "리포트 내용이 너무 커서 저장하지 못했습니다. 담당자에게 문의해 주세요.";
            case DAILY_NET_AMOUNT_OVERFLOW -> "일별 순매출 합계가 저장할 수 있는 금액 범위를 넘었습니다. 담당자에게 문의해 주세요.";
            case PAYMENT_METHOD_TOTAL_OVERFLOW -> "결제수단별 승인 건수 또는 승인 원금 합계가 저장 범위를 넘었습니다. 담당자에게 문의해 주세요.";
            default -> null;
        };
    }

    @Override
    public JobOutcome execute(JobExecution execution) {
        if (!properties.enabled()) {
            throw new JobExecutionException(DISABLED, false);
        }
        boolean dailyTrendEnabled = properties.dailyTrendEnabled();
        ZoneId zone = properties.zone();
        RequestedReport requested = parse(execution.payloadJson(), LocalDate.now(clock.withZone(zone)));
        SalesReportPeriod period = requested.period();

        execution.checkpoint(10, "매출 요약을 읽는 중");
        if (requested.recoveryReceipt()) {
            var saved = store.findScheduled(execution.jobId(), period);
            if (saved.isPresent()) {
                return outcome(saved.get());
            }
        }
        SalesDailyRowsQueryResult current = store.readDailyRows(period.startDate(), period.endDate());
        SalesReportPeriod previousPeriod = period.previous();
        List<SalesDailyRowsQueryResult.Summary> previousSummaries = store.findDailySummaries(previousPeriod.startDate(), previousPeriod.endDate());

        SalesReportContent content;
        try {
            content = SalesReportContent.assemble(period, zone, current, previousSummaries, dailyTrendEnabled);
        } catch (SalesReportContent.DailyNetSalesOverflowException exception) {
            throw new JobExecutionException(DAILY_NET_AMOUNT_OVERFLOW, false);
        } catch (SalesReportContent.PaymentMethodTotalOverflowException exception) {
            throw new JobExecutionException(PAYMENT_METHOD_TOTAL_OVERFLOW, false);
        }
        String resultJson = mapper.writeValueAsString(content);
        if (SalesReport.resultBytes(resultJson) > SalesReport.MAX_RESULT_JSON_BYTES) {
            throw new JobExecutionException(RESULT_TOO_LARGE, false, "period=" + period.type() + ":" + period.startDate());
        }

        execution.checkpoint(80, "매출 리포트를 저장하는 중");
        String definitionVersion = dailyTrendEnabled ? SalesReport.DEFINITION_VERSION : SalesReport.LEGACY_DEFINITION_VERSION;
        SalesReport candidate = new SalesReport(ids.generateId(), period, requested.source(), execution.jobId(), definitionVersion, resultJson, clock.instant());
        SalesReport report;
        try {
            report = store.save(candidate, requested.recoveryReceipt());
        } catch (SalesReportRecoveryConflictException conflict) {
            // 저장 트랜잭션이 롤백된 뒤, 같은 작업 · 기간의 확정 결과가 있을 때만 경합을 회복한다.
            return outcome(store.findScheduled(execution.jobId(), period).orElseThrow(() -> conflict));
        }
        log.info("sales report generated. jobId={}, reportId={}, period={}, startDate={}, missingDates={}", execution.jobId(), report.id(), period.type(),
            period.startDate(), content.missingDates().size());
        return outcome(report);
    }

    private JobOutcome outcome(SalesReport report) {
        SalesReportPeriod period = report.period();
        ObjectNode result = mapper.createObjectNode();
        result.put("reportId", Long.toString(report.id()));
        result.put("periodType", period.type().name());
        result.put("startDate", period.startDate().toString());
        result.put("endDate", period.endDate().toString());
        result.put("missingDateCount", mapper.readTree(report.resultJson()).path("missingDates").size());
        return new JobOutcome(mapper.writeValueAsString(result));
    }

    /** payload 를 읽어 기간 · 생성 방식을 정한다. 형식이 틀렸거나 끝나지 않은 기간이면 재시도 없는 실패다. */
    RequestedReport parse(String payloadJson, LocalDate today) {
        JsonNode root = readPayload(payloadJson);
        JsonNode periodNode = root.get("period");
        JsonNode dateNode = root.get("date");
        JsonNode sourceNode = root.get("source");
        boolean unknownField = root.propertyNames().stream().anyMatch(name -> !PAYLOAD_FIELDS.contains(name));
        if (unknownField || periodNode == null || !periodNode.isString() || dateNode != null && !dateNode.isString()
            || sourceNode != null && !(sourceNode.isString() && SOURCE_REQUESTED.equals(sourceNode.stringValue()))) {
            throw new JobExecutionException(PAYLOAD_INVALID, false);
        }
        SalesReportPeriod.Type periodType;
        try {
            periodType = SalesReportPeriod.Type.valueOf(periodNode.stringValue());
        } catch (IllegalArgumentException exception) {
            throw new JobExecutionException(PAYLOAD_INVALID, false);
        }
        SalesReportPeriod period;
        if (dateNode == null) {
            period = SalesReportPeriod.latestFinished(periodType, today);
        } else {
            try {
                period = SalesReportPeriod.containing(periodType, LocalDate.parse(dateNode.stringValue()));
            } catch (DateTimeParseException exception) {
                throw new JobExecutionException(PAYLOAD_INVALID, false);
            }
        }
        if (!period.isFinishedBefore(today)) {
            throw new JobExecutionException(PAYLOAD_INVALID, false);
        }
        return new RequestedReport(period, sourceNode == null ? SalesReport.Source.SCHEDULED : SalesReport.Source.REQUESTED,
            sourceNode == null && dateNode != null);
    }

    private JsonNode readPayload(String payloadJson) {
        if (payloadJson == null || payloadJson.isBlank()) {
            throw new JobExecutionException(PAYLOAD_INVALID, false);
        }
        JsonNode root;
        try {
            root = mapper.readTree(payloadJson);
        } catch (JacksonException exception) {
            throw new JobExecutionException(PAYLOAD_INVALID, false);
        }
        if (root == null || !root.isObject()) {
            throw new JobExecutionException(PAYLOAD_INVALID, false);
        }
        return root;
    }

    /** payload 에서 정한 기간 · 생성 방식. */
    record RequestedReport(SalesReportPeriod period, SalesReport.Source source, boolean recoveryReceipt) {
    }
}
