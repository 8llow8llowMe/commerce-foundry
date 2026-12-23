package com.commercefoundry.domainlayer.campaign;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.campaign.adapter.out.persistence.MarketingCampaignRepositoryAdapter;
import com.commercefoundry.domainlayer.campaign.adapter.out.persistence.repository.MarketingCampaignRepository;
import com.commercefoundry.domainlayer.campaign.application.command.MarketingCampaignCommands;
import com.commercefoundry.domainlayer.campaign.application.exception.CampaignErrorCode;
import com.commercefoundry.domainlayer.campaign.application.exception.CampaignException;
import com.commercefoundry.domainlayer.campaign.application.info.MarketingCampaignInfo;
import com.commercefoundry.domainlayer.campaign.application.model.MarketingCampaignStatusFilter;
import com.commercefoundry.domainlayer.campaign.application.service.processor.MarketingCampaignProcessor;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingCampaign;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingCampaignStatus;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingScenario;
import com.commercefoundry.global.config.OperationsServiceFeaturesConfig;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.aopalliance.intercept.MethodInterceptor;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.aop.framework.Advised;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** PostgreSQL 스냅숏 위에서 시나리오당 진행 중 하나 · 버전 충돌 · 목록을 검증한다 (#230). 유니크 위반 번역은 H2 로 볼 수 없다. */
@DataJpaTest(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "spring.jpa.properties.hibernate.default_schema=operations"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({OperationsServiceFeaturesConfig.class, MarketingCampaignRepositoryAdapter.class, MarketingCampaignProcessor.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Testcontainers
@EnabledWithDockerOrOnCi
class MarketingCampaignPersistencePostgresTest {

    private static final String INSERT = """
        insert into operations.marketing_campaign
            (id, name, scenario, status, active_scenario, message_subject, message_body, version, created_at, updated_at)
        values (?, '이름', ?, ?, ?, '제목', '본문', 0, now(), now())
        """;

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");

    @MockitoBean private SnowflakeIdGenerator ids;
    @Autowired private MarketingCampaignProcessor campaigns;
    @Autowired private MarketingCampaignRepositoryAdapter adapter;
    @Autowired private MarketingCampaignRepository repository;
    @Autowired private JdbcTemplate jdbc;

    @AfterEach
    void removeCampaigns() {
        jdbc.update("delete from operations.marketing_campaign");
    }

    @Test
    @DisplayName("등록 → 수정 → 활성화 → 일시중지 → 종료가 저장되고 활성 시나리오 칸은 진행 중에만 찬다")
    void lifecycleIsStored() {
        MarketingCampaignInfo draft = create(1, MarketingScenario.RESTOCK);
        assertThat(draft.campaign().version()).isZero();
        assertThat(draft.createdAt()).isNotNull();
        MarketingCampaignInfo read = campaigns.get(1);
        assertThat(read.campaign()).isEqualTo(draft.campaign());
        // DB 는 마이크로초까지 저장한다
        assertThat(read.createdAt()).isCloseTo(draft.createdAt(), within(1, ChronoUnit.MICROS));

        MarketingCampaignInfo edited = campaigns.update(new MarketingCampaignCommands.Update(1, 0, "새 이름", "새 제목", "첫 줄\n둘째 줄"));
        assertThat(edited.campaign())
            .isEqualTo(new MarketingCampaign(1, "새 이름", MarketingScenario.RESTOCK, MarketingCampaignStatus.DRAFT, "새 제목", "첫 줄\n둘째 줄", 1L));
        assertThat(edited.createdAt()).isEqualTo(read.createdAt());
        assertThat(edited.updatedAt()).isAfterOrEqualTo(read.updatedAt());
        assertThat(activeScenario(1)).isNull();

        assertThat(campaigns.activate(change(1, 1)).campaign().status()).isEqualTo(MarketingCampaignStatus.ACTIVE);
        assertThat(activeScenario(1)).isEqualTo("RESTOCK");
        assertThat(campaigns.pause(change(1, 2)).campaign().status()).isEqualTo(MarketingCampaignStatus.PAUSED);
        assertThat(activeScenario(1)).isNull();
        assertThat(campaigns.end(change(1, 3)).campaign().status()).isEqualTo(MarketingCampaignStatus.ENDED);
        assertThat(campaigns.get(1).campaign().version()).isEqualTo(4);
    }

    @Test
    @DisplayName("같은 시나리오의 두 번째 활성화는 007 이고, 앞의 캠페인을 멈추거나 끝내면 된다. 다른 시나리오는 서로 막지 않는다")
    void onlyOneActiveCampaignPerScenario() {
        create(1, MarketingScenario.RESTOCK);
        create(2, MarketingScenario.RESTOCK);
        create(3, MarketingScenario.RESTOCK);
        create(4, MarketingScenario.ABANDONED_CART);
        campaigns.activate(change(1, 0));
        campaigns.activate(change(4, 0));

        assertCode(() -> campaigns.activate(change(2, 0)), CampaignErrorCode.CAMPAIGN_SCENARIO_ALREADY_ACTIVE);
        assertThat(campaigns.get(2).campaign().status()).isEqualTo(MarketingCampaignStatus.DRAFT);

        campaigns.pause(change(1, 1));
        campaigns.activate(change(2, 0));
        assertCode(() -> campaigns.activate(change(1, 2)), CampaignErrorCode.CAMPAIGN_SCENARIO_ALREADY_ACTIVE);

        campaigns.end(change(2, 1));
        assertThat(campaigns.activate(change(3, 0)).campaign().status()).isEqualTo(MarketingCampaignStatus.ACTIVE);
    }

    @Test
    @DisplayName("사전 조회를 지난 저장도 유니크 키가 막고 007 로 번역한다")
    void uniqueKeyViolationIsTranslated() {
        create(1, MarketingScenario.RESTOCK);
        MarketingCampaign other = create(2, MarketingScenario.RESTOCK).campaign();
        campaigns.activate(change(1, 0));

        assertThatThrownBy(() -> adapter.update(other.activate(0)))
            .isInstanceOfSatisfying(CampaignException.class, exception -> assertThat(exception.getErrorCode()).isEqualTo(CampaignErrorCode.CAMPAIGN_SCENARIO_ALREADY_ACTIVE))
            .hasCauseInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("같은 시나리오의 두 캠페인을 동시에 활성화하면 하나만 성공하고 나머지는 007 이다")
    void concurrentActivationsHaveOneWinner() throws Exception {
        create(1, MarketingScenario.RESTOCK);
        create(2, MarketingScenario.RESTOCK);

        List<CampaignErrorCode> errors = raceAfter("existsByActiveScenarioAndIdNot", () -> campaigns.activate(change(1, 0)), () -> campaigns.activate(change(2, 0)));

        assertThat(errors).containsExactly(CampaignErrorCode.CAMPAIGN_SCENARIO_ALREADY_ACTIVE);
        assertThat(jdbc.queryForObject("select count(*) from operations.marketing_campaign where status = 'ACTIVE'", Long.class)).isEqualTo(1);
    }

    @Test
    @DisplayName("같은 캠페인을 동시에 활성화하면 하나만 저장되고 나머지는 다른 캠페인 충돌(007)이 아니라 버전 충돌 004 다")
    void concurrentActivationsOfTheSameCampaignConflictOnVersion() throws Exception {
        create(1, MarketingScenario.RESTOCK);

        List<CampaignErrorCode> errors = raceAfter("existsByActiveScenarioAndIdNot", () -> campaigns.activate(change(1, 0)), () -> campaigns.activate(change(1, 0)));

        assertThat(errors).containsExactly(CampaignErrorCode.CAMPAIGN_VERSION_CONFLICT);
        assertThat(campaigns.get(1).campaign().version()).isEqualTo(1);
    }

    @Test
    @DisplayName("같은 캠페인을 같은 버전으로 동시에 고치면 하나만 저장되고 나머지는 004 다")
    void concurrentEditsHaveOneWinner() throws Exception {
        create(1, MarketingScenario.RESTOCK);

        List<CampaignErrorCode> errors = raceAfter("findById",
            () -> campaigns.update(new MarketingCampaignCommands.Update(1, 0, "가", "제목", "본문")),
            () -> campaigns.update(new MarketingCampaignCommands.Update(1, 0, "나", "제목", "본문")));

        assertThat(errors).containsExactly(CampaignErrorCode.CAMPAIGN_VERSION_CONFLICT);
        assertThat(campaigns.get(1).campaign().version()).isEqualTo(1);
    }

    @Test
    @DisplayName("낡은 버전의 수정 · 전이는 004, 없는 캠페인은 003 이고 아무것도 바꾸지 않는다")
    void staleVersionAndMissingCampaign() {
        create(1, MarketingScenario.RESTOCK);
        MarketingCampaign saved = campaigns.update(new MarketingCampaignCommands.Update(1, 0, "이름", "제목", "본문 2")).campaign();

        assertCode(() -> campaigns.update(new MarketingCampaignCommands.Update(1, 0, "낡은 이름", "제목", "본문")), CampaignErrorCode.CAMPAIGN_VERSION_CONFLICT);
        assertCode(() -> campaigns.activate(change(1, 0)), CampaignErrorCode.CAMPAIGN_VERSION_CONFLICT);
        assertCode(() -> campaigns.get(404), CampaignErrorCode.CAMPAIGN_NOT_FOUND);
        assertCode(() -> campaigns.end(change(404, 0)), CampaignErrorCode.CAMPAIGN_NOT_FOUND);
        assertThat(campaigns.get(1).campaign()).isEqualTo(saved);
    }

    @ParameterizedTest(name = "{0} / active_scenario={1}")
    @CsvSource(value = {"ACTIVE, NULL", "ACTIVE, RESTOCK", "DRAFT, ABANDONED_CART", "PAUSED, ABANDONED_CART", "ENDED, ABANDONED_CART"}, nullValues = "NULL")
    @DisplayName("상태와 활성 시나리오 칸이 어긋난 행은 CHECK 가 거절한다 — ACTIVE + null 도 통과하지 않는다")
    void inconsistentActiveScenarioIsRejected(String status, String activeScenario) {
        assertThatThrownBy(() -> jdbc.update(INSERT, 1L, "ABANDONED_CART", status, activeScenario))
            .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("ck_marketing_campaign_active_scenario");
    }

    @Test
    @DisplayName("목록은 최신 등록순이고 상태로 거르며, 마지막 쪽을 넘으면 비어 있고 전체 건수는 그대로다")
    void searchFiltersSortsAndPages() {
        for (long id = 1; id <= 5; id++) {
            create(id, MarketingScenario.ABANDONED_CART);
        }
        campaigns.end(change(2, 0));
        campaigns.end(change(4, 0));
        campaigns.activate(change(5, 0));

        assertThat(idsOf(search(null, 0, 2))).containsExactly(5L, 4L);
        assertThat(idsOf(search(null, 2, 2))).containsExactly(1L);
        assertThat(idsOf(search(MarketingCampaignStatusFilter.ENDED, 0, 20))).containsExactly(4L, 2L);
        assertThat(idsOf(search(MarketingCampaignStatusFilter.ACTIVE, 0, 20))).containsExactly(5L);
        assertThat(search(MarketingCampaignStatusFilter.PAUSED, 0, 20)).isEmpty();
        assertThat(search(null, 0, 2).getTotalElements()).isEqualTo(5);

        Page<MarketingCampaignInfo> beyond = search(MarketingCampaignStatusFilter.DRAFT, 9, 2);
        assertThat(beyond.getContent()).isEmpty();
        assertThat(beyond.getTotalElements()).isEqualTo(2);
    }

    private MarketingCampaignInfo create(long id, MarketingScenario scenario) {
        when(ids.generateId()).thenReturn(id);
        return campaigns.create(new MarketingCampaignCommands.Create("이름", scenario, "제목", "본문"));
    }

    private Page<MarketingCampaignInfo> search(MarketingCampaignStatusFilter status, int page, int size) {
        return campaigns.search(new MarketingCampaignCommands.Search(status, page, size));
    }

    private static List<Long> idsOf(Page<MarketingCampaignInfo> page) {
        return page.map(info -> info.campaign().id()).getContent();
    }

    private String activeScenario(long id) {
        return jdbc.queryForObject("select active_scenario from operations.marketing_campaign where id = ?", String.class, id);
    }

    private static MarketingCampaignCommands.ChangeStatus change(long id, long expectedVersion) {
        return new MarketingCampaignCommands.ChangeStatus(id, expectedVersion);
    }

    private static void assertCode(ThrowingCallable call, CampaignErrorCode code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(CampaignException.class, exception -> assertThat(exception.getErrorCode()).isEqualTo(code));
    }

    /** 두 요청이 모두 {@code readMethod} 를 마친 뒤에만 저장으로 넘어가게 묶는다. 스레드마다 첫 호출만 기다린다. 실패한 요청의 오류 코드를 돌려준다. */
    private List<CampaignErrorCode> raceAfter(String readMethod, Callable<?> first, Callable<?> second) throws Exception {
        CyclicBarrier bothRead = new CyclicBarrier(2);
        ThreadLocal<Boolean> waited = ThreadLocal.withInitial(() -> false);
        Advised repositoryProxy = (Advised) repository;
        MethodInterceptor synchronizeReads = invocation -> {
            Object result = invocation.proceed();
            if (invocation.getMethod().getName().equals(readMethod) && !waited.get()) {
                waited.set(true);
                bothRead.await(20, TimeUnit.SECONDS);
            }
            return result;
        };
        repositoryProxy.addAdvice(0, synchronizeReads);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var results = List.of(executor.submit(() -> errorOf(first)), executor.submit(() -> errorOf(second)));
            var errors = new ArrayList<CampaignErrorCode>();
            for (var result : results) {
                CampaignErrorCode error = result.get(30, TimeUnit.SECONDS);
                if (error != null) {
                    errors.add(error);
                }
            }
            return errors;
        } finally {
            repositoryProxy.removeAdvice(synchronizeReads);
        }
    }

    private static CampaignErrorCode errorOf(Callable<?> action) throws Exception {
        try {
            action.call();
            return null;
        } catch (CampaignException exception) {
            return exception.getErrorCode();
        }
    }
}
