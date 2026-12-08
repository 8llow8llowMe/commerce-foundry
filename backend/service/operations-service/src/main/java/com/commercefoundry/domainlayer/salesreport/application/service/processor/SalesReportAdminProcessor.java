package com.commercefoundry.domainlayer.salesreport.application.service.processor;

import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobRequest;
import com.commercefoundry.domainlayer.salesreport.application.exception.SalesReportErrorCode;
import com.commercefoundry.domainlayer.salesreport.application.exception.SalesReportException;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import com.commercefoundry.global.properties.SalesReportProperties;
import com.commercefoundry.security.audit.AdminAuditLog;
import java.time.Clock;
import java.time.LocalDate;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 어드민 리포트 요청의 기간 확정 · 작업 요청 만들기 · 같은 요청 키 대조 · 감사 줄 (#220 PR3b). 트랜잭션이 없다 — 등록 트랜잭션은 작업 엔진 Processor 가 연다.
 *
 * <p>기간은 요청 시점에 확정해 payload 에 날짜로 박는다 — 자정 무렵 대기하다 실행돼도 운영자가 본 "어제 · 지난주 · 지난달" 이 바뀌지 않는다.
 * 같은 요청 키는 작업 엔진 멱등 키({@code sales-report:{memberId}:{key}})로 묶는다 — 같은 키의 작업이 대기 · 실행 중이면 그 작업을 돌려주고,
 * 끝난 뒤에 다시 보내면 새 리포트를 만든다(이력).
 */
@Component
@RequiredArgsConstructor
public class SalesReportAdminProcessor {

    static final String AUDIT_ACTION = "SALES_REPORT_REGISTER";
    private static final String DEDUP_KEY_PREFIX = "sales-report:";

    private final SalesReportProperties properties;
    private final ObjectMapper mapper;
    private final Clock clock;

    /**
     * 요청 기간을 확정한다. date 가 없으면 매장 시간대 오늘 바로 앞에 끝난 기간, 있으면 그 날짜가 속한 기간이다.
     *
     * @throws SalesReportException {@code SALES_REPORT_501} 기능 꺼짐, {@code SALES_REPORT_002} 끝나지 않은 기간(오늘 이후 날짜 포함)
     */
    public SalesReportPeriod resolvePeriod(SalesReportPeriod.Type periodType, LocalDate date) {
        if (!properties.enabled()) {
            throw new SalesReportException(SalesReportErrorCode.DISABLED);
        }
        return resolveCompletedPeriod(periodType, date);
    }

    /** 조회에도 쓰는 완료 기간 규칙. 생성 기능 플래그는 생성 요청에서 확인한다. */
    public SalesReportPeriod resolveCompletedPeriod(SalesReportPeriod.Type periodType, LocalDate date) {
        LocalDate today = LocalDate.now(clock.withZone(properties.zone()));
        if (date == null) {
            return SalesReportPeriod.latestFinished(periodType, today);
        }
        if (!date.isBefore(today)) {
            throw new SalesReportException(SalesReportErrorCode.PERIOD_NOT_FINISHED);
        }
        SalesReportPeriod period = SalesReportPeriod.containing(periodType, date);
        if (!period.isFinishedBefore(today)) {
            throw new SalesReportException(SalesReportErrorCode.PERIOD_NOT_FINISHED);
        }
        return period;
    }

    /** 확정한 기간의 리포트 작업 요청. payload 는 기간 시작일 · 요청 표시만 싣는다 — 개인정보 없음. */
    public JobRequest jobRequest(long memberId, String requestKey, SalesReportPeriod period) {
        ObjectNode payload = mapper.createObjectNode();
        payload.put("period", period.type().name());
        payload.put("date", period.startDate().toString());
        payload.put("source", SalesReportJobProcessor.SOURCE_REQUESTED);
        return new JobRequest(SalesReportJobProcessor.TYPE, mapper.writeValueAsString(payload), DEDUP_KEY_PREFIX + memberId + ":" + requestKey, memberId, 0,
            null);
    }

    /** 같은 요청 키로 돌려받은 작업이 다른 기간이면 409 {@code SALES_REPORT_003}. 새로 만든 작업은 payload 가 같아 그대로 지난다. */
    public void requireSameRequest(Job job, JobRequest request) {
        if (!job.payloadJson().equals(request.payloadJson())) {
            throw new SalesReportException(SalesReportErrorCode.REQUEST_KEY_CONFLICT);
        }
    }

    /** 감사 줄 — 행위 · 행위자 · 작업 아이디 · 성공 여부만. 작업 아이디를 모르면 대상은 비운다. */
    public void registered(long memberId, Long jobId, boolean succeeded) {
        AdminAuditLog.write(AUDIT_ACTION, memberId, jobId == null ? null : AdminAuditLog.target("job", jobId), succeeded);
    }
}
