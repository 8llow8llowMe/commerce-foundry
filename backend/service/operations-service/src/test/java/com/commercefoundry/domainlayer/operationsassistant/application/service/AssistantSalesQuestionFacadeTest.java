package com.commercefoundry.domainlayer.operationsassistant.application.service;

import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status.AVAILABLE;
import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status.SOURCE_JOB_MISSING;
import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status.SOURCE_REPORT_UNVERIFIED;
import static com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod.Type.DAILY;
import static com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod.Type.MONTHLY;
import static com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod.Type.WEEKLY;
import static com.commercefoundry.security.principal.MemberRole.MANAGER;
import static com.commercefoundry.security.principal.MemberRole.OWNER;
import static com.commercefoundry.security.principal.MemberRole.STAFF;
import static com.commercefoundry.shared.commerce.CurrencyCode.KRW;
import static com.commercefoundry.shared.commerce.CurrencyCode.USD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.job.application.service.processor.JobContextReadProcessor;
import com.commercefoundry.domainlayer.job.domain.model.JobSucceededResult;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Day;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Source;
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantSalesQuestionFacade.Question;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantSalesSnapshotProcessor;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportStoreProcessor;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReport;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import com.commercefoundry.global.properties.SalesReportProperties;
import com.commercefoundry.security.principal.MemberPrincipal;
import com.commercefoundry.security.principal.MemberRole;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import tools.jackson.databind.json.JsonMapper;

class AssistantSalesQuestionFacadeTest {

    private static final ZoneId STORE_ZONE = ZoneId.of("Asia/Seoul");
    private static final Instant BEFORE_MIDNIGHT = Instant.parse("2026-11-30T14:59:59Z");
    private static final Instant AFTER_MIDNIGHT = BEFORE_MIDNIGHT.plusSeconds(1);
    private static final LocalDate SUN = LocalDate.of(2026, 11, 29);
    private static final long JOB_ID = 81001L;
    private static final long REPORT_ID = 91001L;
    private static final UUID REQUEST_KEY = UUID.fromString("11f0a000-0000-4000-8000-000000000001");
    private static final MemberPrincipal REQUESTER = principal(7L, MANAGER);
    private static final MemberPrincipal OTHER = principal(8L, OWNER);
    private static final MemberPrincipal FORMER_REQUESTER = principal(7L, STAFF);

    private final JsonMapper mapper = JsonMapper.builder().build();
    private final Clock clock = mock(Clock.class);
    private final JobContextReadProcessor jobs = mock(JobContextReadProcessor.class);
    private final SalesReportStoreProcessor reports = mock(SalesReportStoreProcessor.class);
    private final AssistantSalesQuestionFacade facade = new AssistantSalesQuestionFacade(
        new SalesReportProperties(false, STORE_ZONE, null, false), clock, mapper, jobs, reports, new AssistantSalesSnapshotProcessor(mapper));

    @BeforeEach
    void setStoreTime() {
        when(clock.withZone(STORE_ZONE)).thenReturn(Clock.fixed(BEFORE_MIDNIGHT, STORE_ZONE));
    }

    @Test
    void preparesFinishedStorePeriodsAndKeepsTheResolvedPeriodAcrossMidnight() {
        var daily = facade.prepare(REQUESTER, question(DAILY, null));
        assertThat(daily.period()).isEqualTo(new SalesReportPeriod(DAILY, SUN, SUN));
        assertThat(daily.zone()).isEqualTo(STORE_ZONE);
        assertThat(facade.prepare(REQUESTER, question(WEEKLY, null)).period())
            .isEqualTo(new SalesReportPeriod(WEEKLY, SUN.minusDays(6), SUN));
        assertThat(facade.prepare(REQUESTER, question(MONTHLY, null)).period())
            .isEqualTo(new SalesReportPeriod(MONTHLY, LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31)));
        assertThat(facade.prepare(REQUESTER, question(WEEKLY, SUN.minusDays(2))).period())
            .isEqualTo(new SalesReportPeriod(WEEKLY, SUN.minusDays(6), SUN));

        when(clock.withZone(STORE_ZONE)).thenReturn(Clock.fixed(AFTER_MIDNIGHT, STORE_ZONE));
        assertThat(daily.period().startDate()).isEqualTo(SUN);
        assertThat(facade.prepare(REQUESTER, question(DAILY, null)).period().startDate()).isEqualTo(SUN.plusDays(1));

        var request = facade.toJobRequest(REQUESTER, daily);
        assertThat(request.type()).isEqualTo("ASSISTANT_SALES_QUESTION");
        assertThat(request.dedupKey()).isEqualTo("assistant-sales-question:7:" + REQUEST_KEY);
        assertThat(request.requestedByMemberId()).isEqualTo(7L);
        assertThat(request.priority()).isZero();
        assertThat(request.scheduledAt()).isNull();
        assertThat(mapper.readTree(request.payloadJson())).isEqualTo(mapper.readTree("""
            {"metric":"NET_SALES","periodType":"DAILY","startDate":"2026-11-29","endDate":"2026-11-29","zone":"Asia/Seoul",
             "currency":"KRW","sourceSalesReportJobId":"81001"}
            """));
        assertThat(facade.toJobRequest(REQUESTER, daily)).isEqualTo(request);
        var anotherActor = facade.toJobRequest(OTHER, facade.prepare(OTHER, question(DAILY, SUN)));
        assertThat(anotherActor.payloadJson()).isEqualTo(request.payloadJson());
        assertThat(anotherActor.dedupKey()).isNotEqualTo(request.dedupKey());
        verifyNoInteractions(jobs, reports);
    }

    @Test
    void rejectsUnfinishedAndExtremeDatesAndInvalidTypedFields() {
        assertThatIllegalArgumentException().isThrownBy(() -> facade.prepare(REQUESTER, question(DAILY, SUN.plusDays(1))));
        assertThatIllegalArgumentException().isThrownBy(() -> facade.prepare(REQUESTER, question(MONTHLY, SUN)));
        assertThatIllegalArgumentException().isThrownBy(() -> facade.prepare(REQUESTER, question(WEEKLY, SUN.plusDays(1))));
        assertThatIllegalArgumentException().isThrownBy(() -> question(WEEKLY, LocalDate.MIN));
        assertThatIllegalArgumentException().isThrownBy(() -> question(MONTHLY, LocalDate.MAX));
        assertThatIllegalArgumentException().isThrownBy(() -> question(null, SUN));
        assertThatIllegalArgumentException().isThrownBy(() -> new Question(DAILY, SUN, KRW, 0L, REQUEST_KEY));
        assertThatIllegalArgumentException().isThrownBy(() -> new Question(DAILY, SUN, null, JOB_ID, REQUEST_KEY));
        assertThatIllegalArgumentException().isThrownBy(() -> new Question(DAILY, SUN, KRW, JOB_ID, null));
        verifyNoInteractions(jobs, reports);
    }

    @Test
    void rechecksPermissionAndRequesterForEveryOperationBeforeUsingSources() {
        var prepared = facade.prepare(REQUESTER, question(DAILY, SUN));

        assertThatThrownBy(() -> facade.prepare(FORMER_REQUESTER, question(DAILY, SUN))).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> facade.prepare(null, question(DAILY, SUN))).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> facade.read(FORMER_REQUESTER, prepared)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> facade.toJobRequest(FORMER_REQUESTER, prepared)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> facade.read(OTHER, prepared)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> facade.toJobRequest(OTHER, prepared)).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(jobs, reports);
    }

    @Test
    void requiresSucceededSalesJobAndLinkedReportAndPropagatesReadErrors() {
        var prepared = facade.prepare(REQUESTER, question(DAILY, SUN));
        when(jobs.findSucceededResult(JOB_ID, "SALES_REPORT")).thenReturn(Optional.empty());

        assertThat(facade.read(REQUESTER, prepared).status()).isEqualTo(SOURCE_JOB_MISSING);
        verifyNoInteractions(reports);

        String pointer = "{\"reportId\":\"91001\"}";
        when(jobs.findSucceededResult(JOB_ID, "SALES_REPORT")).thenReturn(Optional.of(new JobSucceededResult("SALES_REPORT", pointer)));
        when(reports.findForJobResult(JOB_ID, pointer)).thenReturn(Optional.empty());
        assertThat(facade.read(REQUESTER, prepared).status()).isEqualTo(SOURCE_REPORT_UNVERIFIED);

        var unavailable = new IllegalStateException("synthetic store failure");
        when(reports.findForJobResult(JOB_ID, pointer)).thenThrow(unavailable);
        assertThatThrownBy(() -> facade.read(REQUESTER, prepared)).isSameAs(unavailable);
    }

    @Test
    void readsOnlyTheSelectedCurrencyFromTheFrozenSnapshotEvenWithGenerationFlagsOff() {
        var question = new Question(DAILY, null, USD, JOB_ID, REQUEST_KEY);
        var prepared = facade.prepare(REQUESTER, question);
        when(clock.withZone(STORE_ZONE)).thenReturn(Clock.fixed(AFTER_MIDNIGHT, STORE_ZONE));
        String pointer = "{\"reportId\":\"91001\"}";
        when(jobs.findSucceededResult(JOB_ID, "SALES_REPORT")).thenReturn(Optional.of(new JobSucceededResult("SALES_REPORT", pointer)));
        when(reports.findForJobResult(JOB_ID, pointer)).thenReturn(Optional.of(new SalesReport(REPORT_ID, prepared.period(),
            SalesReport.Source.SCHEDULED, JOB_ID, "v2", """
                {"periodType":"DAILY","startDate":"2026-11-29","endDate":"2026-11-29","zone":"Asia/Seoul","currencies":[
                  {"currency":"KRW","totals":{"netAmount":10000},"dailyNetSales":[{"date":"2026-11-29","netAmount":10000}]},
                  {"currency":"USD","totals":{"netAmount":0},"dailyNetSales":[{"date":"2026-11-29","netAmount":0}],
                   "topProducts":[{"productName":"synthetic-unused"}]}]}
                """, BEFORE_MIDNIGHT)));

        var evidence = facade.read(REQUESTER, prepared);
        assertThat(evidence.status()).isEqualTo(AVAILABLE);
        assertThat(evidence.currency()).isEqualTo(USD);
        assertThat(evidence.source()).isEqualTo(new Source(JOB_ID, REPORT_ID, BEFORE_MIDNIGHT, "v2"));
        assertThat(evidence.dailyNetSales()).containsExactly(new Day(SUN, 0L));
        assertThat(evidence.periodNetSales()).isZero();
        assertThat(evidence.toString()).doesNotContain("10000", "synthetic-unused");
    }

    private static Question question(SalesReportPeriod.Type type, LocalDate date) {
        return new Question(type, date, KRW, JOB_ID, REQUEST_KEY);
    }

    private static MemberPrincipal principal(long id, MemberRole role) {
        return new MemberPrincipal(id, role, "synthetic-token-id", BEFORE_MIDNIGHT);
    }
}
