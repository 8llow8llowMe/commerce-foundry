package com.commercefoundry.domainlayer.campaign;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.commercefoundry.domainlayer.campaign.application.command.MarketingCampaignCommands;
import com.commercefoundry.domainlayer.campaign.application.command.MarketingTriggerCommand;
import com.commercefoundry.domainlayer.campaign.application.port.in.MarketingTriggerUseCase;
import com.commercefoundry.domainlayer.campaign.application.port.in.MarketingTriggerUseCase.Outcome;
import com.commercefoundry.domainlayer.campaign.application.port.out.CampaignConsentQueryPort;
import com.commercefoundry.domainlayer.campaign.application.port.out.MarketingDeliveryRepositoryPort;
import com.commercefoundry.domainlayer.campaign.application.port.out.MarketingMessageSenderPort;
import com.commercefoundry.domainlayer.campaign.application.port.out.query.CampaignConsentQueryResult;
import com.commercefoundry.domainlayer.campaign.application.service.processor.MarketingCampaignProcessor;
import com.commercefoundry.domainlayer.campaign.application.service.processor.MarketingDeliveryJobProcessor;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingCampaign;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingChannelResult;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingDelivery;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingDeliveryStatus;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingScenario;
import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** 귀속 칸이 없던 스키마에 운영 SQL 을 적용한 PostgreSQL 에서, 발송 예약의 캠페인 귀속이 한 번만 정해지고 남는지 검증한다 (#230). */
@SpringBootTest(properties = {
    "spring.jpa.hibernate.ddl-auto=validate", "operations.marketing-delivery.enabled=true", "operations.marketing-delivery.zone=UTC"
})
@ActiveProfiles("test")
@DirtiesContext
@Testcontainers
@EnabledWithDockerOrOnCi
class MarketingDeliveryCampaignPostgresTest {

    private static final long MEMBER_ID = 230L;
    private static final List<Long> MEMBER_IDS = List.of(MEMBER_ID);
    private static final CampaignConsentQueryResult AGREED = new CampaignConsentQueryResult(Set.of(MEMBER_ID));

    @Container @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");

    private static Map<String, Object> snapshotColumn;
    private static Map<String, Object> snapshotIndex;

    @Autowired private MarketingTriggerUseCase triggers;
    @Autowired private MarketingCampaignProcessor campaigns;
    @Autowired private MarketingDeliveryJobProcessor handler;
    @Autowired private MarketingDeliveryRepositoryPort deliveries;
    @Autowired private JdbcTemplate jdbc;
    @MockitoBean private MarketingMessageSenderPort sender;
    @MockitoBean private CampaignConsentQueryPort consents;

    @DynamicPropertySource
    static void quietHours(DynamicPropertyRegistry registry) {
        LocalTime start = LocalTime.now(ZoneOffset.UTC).plusHours(12).withSecond(0).withNano(0);
        registry.add("operations.marketing-delivery.quiet-start", start::toString);
        registry.add("operations.marketing-delivery.quiet-end", () -> start.plusHours(1).toString());
    }

    @BeforeAll
    static void upgradeFromUnattributedSchema(@Autowired JdbcTemplate jdbc, @Autowired DataSource dataSource) {
        snapshotColumn = campaignColumn(jdbc);
        snapshotIndex = campaignIndex(jdbc);
        // 스냅숏에서 귀속 칸을 뺀 것이 구 스키마다. 칸을 지우면 그 칸이 든 인덱스도 함께 없어진다
        jdbc.execute("alter table operations.marketing_delivery drop column campaign_id");
        insertAsOldVersion(jdbc, 11, "SCHEDULED", null);
        insertAsOldVersion(jdbc, 12, "STUB_ACCEPTED", Instant.now());
        new ResourceDatabasePopulator(new ClassPathResource("ddl/marketing-delivery-campaign.sql")).execute(dataSource);
    }

    @BeforeEach
    void agreed() {
        given(consents.findConsents(MEMBER_IDS)).willReturn(AGREED);
        given(sender.send(any())).willReturn(MarketingChannelResult.STUB_ACCEPTED);
    }

    @AfterEach
    void removeCampaigns() {
        jdbc.update("delete from operations.marketing_campaign");
    }

    @Test
    @DisplayName("운영 SQL 은 스냅숏과 같은 칸 · 코멘트 · 인덱스를 만든다")
    void upgradeMatchesSnapshot() {
        assertThat(campaignColumn(jdbc)).isEqualTo(snapshotColumn)
            .containsEntry("data_type", "bigint").containsEntry("is_nullable", "YES");
        assertThat(campaignIndex(jdbc)).isEqualTo(snapshotIndex).containsEntry("indisvalid", true)
            .hasEntrySatisfying("definition", definition -> assertThat(definition).asString().contains("(campaign_id, created_at, id)"));
    }

    @Test
    @DisplayName("기존 예약과 DDL 적용 뒤 구버전이 저장한 예약은 귀속 없이 남고, 진행 중 캠페인이 있어도 실행이 채우지 않는다")
    void legacyRowsStayUnattributed() {
        activeCampaign(MarketingScenario.RESTOCK);
        insertAsOldVersion(jdbc, 13, "SCHEDULED", null);

        assertThat(List.of(11L, 12L, 13L)).allSatisfy(id -> assertThat(campaignIdOf(id)).isNull());
        assertThat(deliveries.findById(12L)).hasValueSatisfying(delivery -> assertThat(delivery.status()).isEqualTo(MarketingDeliveryStatus.STUB_ACCEPTED));

        assertThat(List.of(11L, 13L)).allSatisfy(id -> {
            handler.execute(jobFor(id));
            assertThat(deliveries.findById(id)).hasValueSatisfying(delivery -> {
                assertThat(delivery.status()).isEqualTo(MarketingDeliveryStatus.STUB_ACCEPTED);
                assertThat(delivery.campaignId()).isNull();
            });
        });
    }

    /** 예약 시점에 같은 시나리오에서 진행 중인 캠페인이 없는 경우들. */
    private enum NoActiveCampaign { NONE, DRAFT, PAUSED, ENDED, OTHER_SCENARIO }

    @ParameterizedTest
    @EnumSource(NoActiveCampaign.class)
    @DisplayName("진행 중 캠페인이 없으면(없음 · 초안 · 일시중지 · 종료 · 다른 시나리오) 귀속 없이 예약과 작업을 만든다")
    void reservesWithoutActiveCampaign(NoActiveCampaign state) {
        switch (state) {
            case NONE -> { }
            case DRAFT -> draft(MarketingScenario.RESTOCK);
            case PAUSED -> campaigns.pause(change(activeCampaign(MarketingScenario.RESTOCK)));
            case ENDED -> campaigns.end(change(activeCampaign(MarketingScenario.RESTOCK)));
            case OTHER_SCENARIO -> activeCampaign(MarketingScenario.ABANDONED_CART);
        }
        MarketingTriggerCommand trigger = restock("none:" + state);

        assertThat(triggers.receive(trigger)).isEqualTo(Outcome.SCHEDULED);

        MarketingDelivery saved = saved(trigger);
        assertThat(saved.campaignId()).isNull();
        assertThat(jobCount(saved.id())).isEqualTo(1);
    }

    @Test
    @DisplayName("진행 중 캠페인에 귀속하고, 그 캠페인을 종료해도 예약은 그대로 실행되며 귀속이 남는다")
    void attributionSurvivesExecutionAndCampaignEnd() {
        MarketingCampaign campaign = activeCampaign(MarketingScenario.RESTOCK);
        MarketingTriggerCommand trigger = restock("executed");
        assertThat(triggers.receive(trigger)).isEqualTo(Outcome.SCHEDULED);
        MarketingDelivery scheduled = saved(trigger);
        assertThat(scheduled.campaignId()).isEqualTo(campaign.id());

        campaigns.end(change(campaign));
        handler.execute(jobFor(scheduled.id()));

        MarketingDelivery finished = saved(trigger);
        assertThat(finished.status()).isEqualTo(MarketingDeliveryStatus.STUB_ACCEPTED);
        assertThat(finished.version()).isGreaterThan(scheduled.version());
        assertThat(finished.campaignId()).isEqualTo(campaign.id());
    }

    @Test
    @DisplayName("진행 중 캠페인이 바뀐 뒤의 재전달은 첫 귀속을 유지하고, 새 대상만 새 캠페인에 귀속한다")
    void redeliveryAfterCampaignChangeKeepsTheFirstAttribution() {
        MarketingCampaign first = activeCampaign(MarketingScenario.RESTOCK);
        MarketingTriggerCommand trigger = restock("redelivered");
        assertThat(triggers.receive(trigger)).isEqualTo(Outcome.SCHEDULED);
        MarketingDelivery scheduled = saved(trigger);

        campaigns.pause(change(first));
        MarketingCampaign second = activeCampaign(MarketingScenario.RESTOCK);

        assertThat(triggers.receive(trigger)).isEqualTo(Outcome.ALREADY_SCHEDULED);
        assertThat(saved(trigger)).isEqualTo(scheduled);
        assertThat(scheduled.campaignId()).isEqualTo(first.id());
        assertThat(jobCount(scheduled.id())).isEqualTo(1);

        MarketingTriggerCommand next = restock("after-change");
        assertThat(triggers.receive(next)).isEqualTo(Outcome.SCHEDULED);
        assertThat(saved(next).campaignId()).isEqualTo(second.id());
    }

    @Test
    @DisplayName("사전 조회를 함께 지난 재전달이 바뀐 캠페인으로 저장하려 해도 유니크 키가 막고 첫 귀속이 남는다")
    void concurrentRedeliveryKeepsTheFirstAttribution() {
        MarketingCampaign first = activeCampaign(MarketingScenario.RESTOCK);
        MarketingTriggerCommand trigger = restock("raced");
        long jobsBefore = marketingJobCount();
        // 늦은 전달이 동의를 확인하는 사이에 앞선 전달이 예약을 커밋하고, 이어서 진행 중 캠페인이 바뀐다
        given(consents.findConsents(MEMBER_IDS)).willAnswer(invocation -> {
            assertThat(triggers.receive(trigger)).isEqualTo(Outcome.SCHEDULED);
            campaigns.end(change(first));
            activeCampaign(MarketingScenario.RESTOCK);
            return AGREED;
        }).willReturn(AGREED);

        assertThat(triggers.receive(trigger)).isEqualTo(Outcome.ALREADY_SCHEDULED);

        verify(consents, times(2)).findConsents(MEMBER_IDS);
        assertThat(saved(trigger).campaignId()).isEqualTo(first.id());
        assertThat(marketingJobCount()).isEqualTo(jobsBefore + 1);
    }

    @Test
    @DisplayName("캠페인을 읽지 못하면 예약 · 작업을 남기지 않고 실패하며, 회복 뒤 다시 받으면 귀속해 예약한다")
    void campaignLookupFailureLeavesNothing() {
        MarketingCampaign campaign = activeCampaign(MarketingScenario.RESTOCK);
        MarketingTriggerCommand trigger = restock("lookup-failed");
        long jobsBefore = marketingJobCount();

        jdbc.execute("alter table operations.marketing_campaign rename to marketing_campaign_unavailable");
        try {
            assertThatThrownBy(() -> triggers.receive(trigger)).isInstanceOf(DataAccessException.class);
        } finally {
            jdbc.execute("alter table operations.marketing_campaign_unavailable rename to marketing_campaign");
        }
        assertThat(deliveries.findByKey(trigger.scenario(), trigger.memberId(), trigger.subjectKey())).isEmpty();
        assertThat(marketingJobCount()).isEqualTo(jobsBefore);

        assertThat(triggers.receive(trigger)).isEqualTo(Outcome.SCHEDULED);
        assertThat(saved(trigger).campaignId()).isEqualTo(campaign.id());
    }

    @Test
    @DisplayName("갱신에 다른 캠페인이나 null 을 실어도 저장된 첫 귀속은 바뀌지 않는다")
    void updateCannotRewriteTheAttribution() {
        Instant now = Instant.now();
        MarketingDelivery inserted = deliveries.insert(MarketingDelivery.schedule(21L, MarketingScenario.RESTOCK, MEMBER_ID, "sku:update", now, 1L));

        MarketingDelivery updated = deliveries.update(withCampaign(inserted.beginChannelAttempt(now), 2L));
        assertThat(campaignIdOf(21L)).isEqualTo(1L);

        deliveries.update(withCampaign(updated.recordChannelResult(MarketingChannelResult.STUB_ACCEPTED, now), null));
        assertThat(deliveries.findById(21L)).hasValueSatisfying(delivery -> {
            assertThat(delivery.status()).isEqualTo(MarketingDeliveryStatus.STUB_ACCEPTED);
            assertThat(delivery.campaignId()).isEqualTo(1L);
        });
    }

    /** 귀속 칸을 모르는 구버전의 insert — 칸 목록에 {@code campaign_id} 가 없다. */
    private static void insertAsOldVersion(JdbcTemplate jdbc, long id, String status, Instant finishedAt) {
        jdbc.update("""
            insert into operations.marketing_delivery
                (id, created_at, updated_at, finished_at, member_id, scenario, scheduled_at, status, subject_key, version)
            values (?, now(), now(), ?, ?, 'RESTOCK', now(), ?, ?, 0)
            """, id, finishedAt == null ? null : finishedAt.atOffset(ZoneOffset.UTC), MEMBER_ID, status, "legacy:" + id);
    }

    private static Map<String, Object> campaignColumn(JdbcTemplate jdbc) {
        return jdbc.queryForMap("""
            select data_type, is_nullable, col_description('operations.marketing_delivery'::regclass, ordinal_position) as comment
            from information_schema.columns
            where table_schema = 'operations' and table_name = 'marketing_delivery' and column_name = 'campaign_id'
            """);
    }

    private static Map<String, Object> campaignIndex(JdbcTemplate jdbc) {
        return jdbc.queryForMap("""
            select pg_get_indexdef(indexrelid) as definition, indisvalid
            from pg_index
            where indexrelid = 'operations.idx_marketing_delivery_campaign_id_created_at_id'::regclass
            """);
    }

    private static MarketingTriggerCommand restock(String subject) {
        return new MarketingTriggerCommand(MarketingScenario.RESTOCK, MEMBER_ID, "sku:" + subject);
    }

    private static MarketingDelivery withCampaign(MarketingDelivery delivery, Long campaignId) {
        return new MarketingDelivery(delivery.id(), delivery.scenario(), delivery.memberId(), delivery.subjectKey(), delivery.scheduledAt(),
            delivery.status(), delivery.finishedAt(), delivery.version(), campaignId);
    }

    private static MarketingCampaignCommands.ChangeStatus change(MarketingCampaign campaign) {
        return new MarketingCampaignCommands.ChangeStatus(campaign.id(), campaign.version());
    }

    private static JobExecution jobFor(long deliveryId) {
        JobExecution execution = mock(JobExecution.class);
        given(execution.payloadJson()).willReturn(MarketingDeliveryJobProcessor.payloadOf(deliveryId));
        return execution;
    }

    private MarketingCampaign draft(MarketingScenario scenario) {
        return campaigns.create(new MarketingCampaignCommands.Create("합성 캠페인", scenario, "제목", "본문")).campaign();
    }

    private MarketingCampaign activeCampaign(MarketingScenario scenario) {
        return campaigns.activate(change(draft(scenario))).campaign();
    }

    private MarketingDelivery saved(MarketingTriggerCommand trigger) {
        return deliveries.findByKey(trigger.scenario(), trigger.memberId(), trigger.subjectKey()).orElseThrow();
    }

    private Long campaignIdOf(long deliveryId) {
        return jdbc.queryForObject("select campaign_id from operations.marketing_delivery where id = ?", Long.class, deliveryId);
    }

    private long jobCount(long deliveryId) {
        return jdbc.queryForObject("select count(*) from operations.job where dedup_key = ?", Long.class, MarketingDeliveryJobProcessor.dedupKeyOf(deliveryId));
    }

    private long marketingJobCount() {
        return jdbc.queryForObject("select count(*) from operations.job where type = ?", Long.class, MarketingDeliveryJobProcessor.TYPE);
    }
}
