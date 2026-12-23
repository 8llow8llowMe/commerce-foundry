package com.commercefoundry.domainlayer.campaign;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.campaign.application.exception.CampaignErrorCode;
import com.commercefoundry.domainlayer.campaign.application.exception.CampaignException;
import com.commercefoundry.domainlayer.campaign.application.port.out.CampaignConsentQueryPort;
import com.commercefoundry.domainlayer.campaign.application.port.out.CartAbandonmentEligibilityQueryPort;
import com.commercefoundry.domainlayer.campaign.application.port.out.MarketingDeliveryRepositoryPort;
import com.commercefoundry.domainlayer.campaign.application.port.out.MarketingMessageSenderPort;
import com.commercefoundry.domainlayer.campaign.application.port.out.query.CampaignConsentQueryResult;
import com.commercefoundry.domainlayer.campaign.application.service.processor.MarketingDeliveryJobProcessor;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingChannelResult;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingDelivery;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingDeliveryStatus;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingScenario;
import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobExecutionException;
import com.commercefoundry.domainlayer.job.domain.model.JobOutcome;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootTest(properties = {
    "spring.jpa.hibernate.ddl-auto=validate", "operations.marketing-delivery.enabled=true", "operations.marketing-delivery.zone=UTC"
})
@ActiveProfiles("test")
@DirtiesContext
@Testcontainers
@EnabledWithDockerOrOnCi
class MarketingChannelResultPostgresTest {

    private static final long MEMBER_ID = 230L;
    private static final String UNKNOWN_CODE = "MARKETING_CHANNEL_OUTCOME_UNKNOWN";
    private static final List<Long> MEMBER_IDS = List.of(MEMBER_ID);

    @Container @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");

    @Autowired private MarketingDeliveryJobProcessor handler;
    @Autowired private MarketingDeliveryRepositoryPort deliveries;
    @Autowired private JdbcTemplate jdbc;
    @MockitoBean private MarketingMessageSenderPort sender;
    @MockitoBean private CampaignConsentQueryPort consents;
    @MockitoBean private CartAbandonmentEligibilityQueryPort carts;

    @DynamicPropertySource
    static void quietHours(DynamicPropertyRegistry registry) {
        LocalTime start = LocalTime.now(ZoneOffset.UTC).plusHours(12).withSecond(0).withNano(0);
        registry.add("operations.marketing-delivery.quiet-start", start::toString);
        registry.add("operations.marketing-delivery.quiet-end", () -> start.plusHours(1).toString());
    }

    @BeforeAll
    static void upgradeFromC1(@Autowired JdbcTemplate jdbc, @Autowired DataSource dataSource) {
        // 스냅숏과 초기 C1의 차이는 상태 CHECK와 설명뿐이다. 기존 제약에서 세 상태를 저장한 뒤 운영 SQL을 적용한다.
        jdbc.execute("""
            alter table operations.marketing_delivery drop constraint marketing_delivery_status_check,
                add constraint marketing_delivery_status_check check (status in ('SCHEDULED','STUB_ACCEPTED','SKIPPED_NO_CONSENT'))
            """);
        jdbc.execute("""
            insert into operations.marketing_delivery
                (id, created_at, updated_at, finished_at, member_id, scenario, scheduled_at, status, subject_key, version)
            values
                (11, now(), now(), null, 230, 'NEW_PRODUCT', now(), 'SCHEDULED', 'legacy:scheduled', 0),
                (12, now(), now(), now(), 230, 'NEW_PRODUCT', now(), 'STUB_ACCEPTED', 'legacy:stub', 0),
                (13, now(), now(), now(), 230, 'NEW_PRODUCT', now(), 'SKIPPED_NO_CONSENT', 'legacy:skipped', 0)
            """);
        new ResourceDatabasePopulator(new ClassPathResource("ddl/marketing-delivery-channel-result.sql")).execute(dataSource);
        new ResourceDatabasePopulator(new ClassPathResource("ddl/marketing-delivery-cart-inactive.sql")).execute(dataSource);
    }

    @BeforeEach
    void agreed() {
        given(consents.findConsents(MEMBER_IDS)).willReturn(new CampaignConsentQueryResult(Set.of(MEMBER_ID)));
    }

    @Test
    void upgradePreservesLegacyRowsAndFinishedAtConstraint() {
        assertThat(jdbc.queryForList("select status from operations.marketing_delivery where id between 11 and 13 order by id", String.class))
            .containsExactly("SCHEDULED", "STUB_ACCEPTED", "SKIPPED_NO_CONSENT");
        assertThat(deliveries.findById(11L)).hasValueSatisfying(delivery -> assertThat(delivery.finishedAt()).isNull());
        assertThat(deliveries.findById(12L)).hasValueSatisfying(delivery -> assertThat(delivery.finishedAt()).isNotNull());
        assertThat(deliveries.findById(13L)).hasValueSatisfying(delivery -> assertThat(delivery.finishedAt()).isNotNull());
        assertThatThrownBy(() -> jdbc.update("update operations.marketing_delivery set status = 'OUTCOME_UNKNOWN' where id = 11"))
            .isInstanceOf(DataIntegrityViolationException.class);
    }

    @ParameterizedTest
    @CsvSource({
        "TEST_ACCEPTED, TEST_ACCEPTED,",
        "REJECTED, CHANNEL_REJECTED, MARKETING_CHANNEL_REJECTED",
        "UNKNOWN, OUTCOME_UNKNOWN, MARKETING_CHANNEL_OUTCOME_UNKNOWN"
    })
    void recordsOneChannelResultAndPreservesItOnRedelivery(MarketingChannelResult reply, MarketingDeliveryStatus expected, String jobError) {
        long deliveryId = 21L + reply.ordinal();
        JobExecution execution = reserve(deliveryId);
        given(sender.send(any())).willAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            MarketingDelivery attempted = deliveries.findById(deliveryId).orElseThrow();
            MarketingDelivery dispatch = invocation.getArgument(0, MarketingDelivery.class);
            assertThat(attempted).usingRecursiveComparison().ignoringFields("finishedAt").isEqualTo(dispatch);
            assertThat(attempted.finishedAt()).isCloseTo(dispatch.finishedAt(), within(1, ChronoUnit.MICROS));
            assertThat(attempted.status()).isEqualTo(MarketingDeliveryStatus.OUTCOME_UNKNOWN);
            // 먼저 시작한 호출의 응답이 오기 전 실행 신호를 다시 받아도 채널은 호출되지 않는다.
            assertJobOutcome(execution, UNKNOWN_CODE);
            return reply;
        });

        assertJobOutcome(execution, jobError);
        MarketingDelivery receipt = deliveries.findById(deliveryId).orElseThrow();
        assertThat(receipt.status()).isEqualTo(expected);
        assertThat(receipt.finishedAt()).isNotNull();

        assertJobOutcome(execution, jobError);
        assertThat(deliveries.findById(deliveryId)).contains(receipt);
        verify(sender).send(any());
        verify(consents).findConsents(MEMBER_IDS);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void missingOrThrownReplyRemainsUnknown(boolean throwsError) {
        long id = throwsError ? 32L : 33L;
        JobExecution execution = reserve(id);
        if (throwsError) {
            given(sender.send(any())).willThrow(new IllegalStateException("synthetic response body"));
        }

        assertJobOutcome(execution, UNKNOWN_CODE);
        assertJobOutcome(execution, UNKNOWN_CODE);

        assertThat(deliveries.findById(id)).hasValueSatisfying(delivery ->
            assertThat(delivery.status()).isEqualTo(MarketingDeliveryStatus.OUTCOME_UNKNOWN));
        verify(sender).send(any());
    }

    @Test
    void resultWriteRollbackDoesNotReopenDispatch() {
        long id = 41L;
        JobExecution execution = reserve(id);
        given(sender.send(any())).willReturn(MarketingChannelResult.TEST_ACCEPTED);
        // 채널의 합성 성공 응답은 도착했으나 결과 트랜잭션만 DB에서 거절되게 한다.
        jdbc.execute("""
            alter table operations.marketing_delivery add constraint ck_marketing_delivery_test_reject
            check (status <> 'TEST_ACCEPTED') not valid
            """);
        try {
            assertThatThrownBy(() -> handler.execute(execution)).isInstanceOf(DataIntegrityViolationException.class);
        } finally {
            jdbc.execute("alter table operations.marketing_delivery drop constraint ck_marketing_delivery_test_reject");
        }

        assertThat(deliveries.findById(id)).hasValueSatisfying(delivery ->
            assertThat(delivery.status()).isEqualTo(MarketingDeliveryStatus.OUTCOME_UNKNOWN));
        assertJobOutcome(execution, UNKNOWN_CODE);
        verify(sender).send(any());
    }

    @Test
    void staleExecutionCannotDispatchAfterAnotherExecutionClosesTheReservation() {
        long id = 51L;
        JobExecution execution = reserve(id);
        doAnswer(invocation -> {
            MarketingDelivery competing = deliveries.findById(id).orElseThrow();
            deliveries.update(competing.beginChannelAttempt(Instant.now()));
            return null;
        }).when(execution).checkpoint(anyInt(), anyString());

        assertThatThrownBy(() -> handler.execute(execution)).isInstanceOf(OptimisticLockingFailureException.class);
        assertJobOutcome(execution, UNKNOWN_CODE);
        verifyNoInteractions(sender);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void committedConsentSkipSurvivesLateConsentResponseAndRedelivery(boolean lateResponseAgreed) {
        long id = lateResponseAgreed ? 61L : 62L;
        JobExecution delayed = reserve(id);
        JobExecution current = jobFor(id);
        MarketingDelivery scheduled = deliveries.findById(id).orElseThrow();
        CampaignConsentQueryResult denied = new CampaignConsentQueryResult(Set.of());
        CampaignConsentQueryResult agreed = new CampaignConsentQueryResult(Set.of(MEMBER_ID));
        AtomicReference<MarketingDelivery> committed = new AtomicReference<>();
        given(consents.findConsents(MEMBER_IDS)).willAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            // 늦은 동의 조회가 돌아오기 전에 다른 실행이 최신 미동의를 읽고 같은 예약을 종료한다.
            assertThat(deliveries.findById(id)).contains(scheduled);
            assertThat(scheduled.status()).isEqualTo(MarketingDeliveryStatus.SCHEDULED);
            assertThat(handler.execute(current)).isEqualTo(JobOutcome.empty());
            MarketingDelivery skipped = deliveries.findById(id).orElseThrow();
            assertThat(skipped.status()).isEqualTo(MarketingDeliveryStatus.SKIPPED_NO_CONSENT);
            assertThat(skipped.finishedAt()).isNotNull();
            assertThat(skipped.version()).isEqualTo(scheduled.version() + 1);
            committed.set(skipped);
            return lateResponseAgreed ? agreed : denied;
        }).willReturn(denied);

        assertThat(handler.execute(delayed)).isEqualTo(JobOutcome.empty());
        assertThat(deliveries.findById(id)).contains(committed.get());
        assertThat(handler.execute(delayed)).isEqualTo(JobOutcome.empty());
        assertThat(deliveries.findById(id)).contains(committed.get());

        doReturn(agreed).when(consents).findConsents(MEMBER_IDS);
        assertThat(handler.execute(delayed)).isEqualTo(JobOutcome.empty());
        assertThat(deliveries.findByKey(scheduled.scenario(), scheduled.memberId(), scheduled.subjectKey())).contains(committed.get());
        verify(consents, times(2)).findConsents(MEMBER_IDS);
        verifyNoInteractions(sender);
    }

    @Test
    void inactiveCartGenerationSkipsTheReservationWithoutCallingTheChannel() {
        long id = 71L;
        String generation = "5f0c3a52-7b9e-4c1d-9a37-2e64d1b0c8f1";
        JobExecution execution = reserveAbandonedCart(id, "cart:" + generation);
        MarketingDelivery scheduled = deliveries.findById(id).orElseThrow();
        given(carts.isActive(MEMBER_ID, generation)).willAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return false;
        });

        assertThat(handler.execute(execution)).isEqualTo(JobOutcome.empty());
        MarketingDelivery skipped = deliveries.findById(id).orElseThrow();
        assertThat(skipped.status()).isEqualTo(MarketingDeliveryStatus.SKIPPED_CART_INACTIVE);
        assertThat(skipped.finishedAt()).isNotNull();
        assertThat(skipped.version()).isEqualTo(scheduled.version() + 1);
        assertThat(jdbc.queryForObject("select status from operations.marketing_delivery where id = ?", String.class, id))
            .isEqualTo("SKIPPED_CART_INACTIVE");

        // 같은 작업 신호를 다시 받아도 끝난 예약이라 동의 · 장바구니를 다시 묻지 않는다.
        assertThat(handler.execute(execution)).isEqualTo(JobOutcome.empty());
        assertThat(deliveries.findById(id)).contains(skipped);
        verify(consents, times(1)).findConsents(MEMBER_IDS);
        verify(carts, times(1)).isActive(MEMBER_ID, generation);
        verifyNoInteractions(sender);
    }

    @Test
    void unavailableCartLookupKeepsTheReservationAndRetriesTheSameJob() {
        long id = 72L;
        String generation = "0d6b7e21-93c4-4f5a-8b12-6a7c9e3f4d50";
        JobExecution execution = reserveAbandonedCart(id, "cart:" + generation);
        MarketingDelivery scheduled = deliveries.findById(id).orElseThrow();
        given(carts.isActive(MEMBER_ID, generation))
            .willThrow(new CampaignException(CampaignErrorCode.CART_SERVICE_UNAVAILABLE))
            .willReturn(true);

        assertThatThrownBy(() -> handler.execute(execution)).isInstanceOfSatisfying(JobExecutionException.class, failure -> {
            assertThat(failure.getErrorCode()).isEqualTo("MARKETING_CART_UNAVAILABLE");
            assertThat(failure.isRetryable()).isTrue();
            assertThat(failure.getCause()).isNull();
        });
        assertThat(deliveries.findById(id)).contains(scheduled);
        verifyNoInteractions(sender);

        given(sender.send(any())).willReturn(MarketingChannelResult.TEST_ACCEPTED);
        assertThat(handler.execute(execution)).isEqualTo(JobOutcome.empty());
        assertThat(deliveries.findById(id)).hasValueSatisfying(delivery ->
            assertThat(delivery.status()).isEqualTo(MarketingDeliveryStatus.TEST_ACCEPTED));
        verify(sender, times(1)).send(any());
    }

    @Test
    void deniedConsentSkipsAbandonedCartWithoutAskingForTheCart() {
        long id = 73L;
        JobExecution execution = reserveAbandonedCart(id, "cart:7a1e5c3b-2d4f-4e6a-9b8c-1f0e2d3c4b5a");
        given(consents.findConsents(MEMBER_IDS)).willReturn(new CampaignConsentQueryResult(Set.of()));

        assertThat(handler.execute(execution)).isEqualTo(JobOutcome.empty());
        assertThat(deliveries.findById(id)).hasValueSatisfying(delivery ->
            assertThat(delivery.status()).isEqualTo(MarketingDeliveryStatus.SKIPPED_NO_CONSENT));
        verifyNoInteractions(carts, sender);
    }

    @Test
    void unreadableCartGenerationHoldsTheReservationWithoutRetry() {
        long id = 74L;
        JobExecution execution = reserveAbandonedCart(id, "cart:not-a-generation");
        MarketingDelivery scheduled = deliveries.findById(id).orElseThrow();

        assertThatThrownBy(() -> handler.execute(execution)).isInstanceOfSatisfying(JobExecutionException.class, failure -> {
            assertThat(failure.getErrorCode()).isEqualTo("MARKETING_CART_SUBJECT_INVALID");
            assertThat(failure.isRetryable()).isFalse();
        });
        assertThat(deliveries.findById(id)).contains(scheduled);
        verifyNoInteractions(carts, sender);
    }

    private JobExecution reserveAbandonedCart(long id, String subjectKey) {
        deliveries.insert(MarketingDelivery.schedule(id, MarketingScenario.ABANDONED_CART, MEMBER_ID, subjectKey, Instant.now(), null));
        return jobFor(id);
    }

    private JobExecution reserve(long id) {
        deliveries.insert(MarketingDelivery.schedule(id, MarketingScenario.NEW_PRODUCT, MEMBER_ID, "product:" + id, Instant.now(), null));
        return jobFor(id);
    }

    private JobExecution jobFor(long id) {
        JobExecution execution = mock(JobExecution.class);
        given(execution.payloadJson()).willReturn(MarketingDeliveryJobProcessor.payloadOf(id));
        return execution;
    }

    private void assertJobOutcome(JobExecution execution, String errorCode) {
        if (errorCode == null) {
            assertThat(handler.execute(execution)).isNotNull();
            return;
        }
        assertThatThrownBy(() -> handler.execute(execution)).isInstanceOfSatisfying(JobExecutionException.class, failure -> {
            assertThat(failure.getErrorCode()).isEqualTo(errorCode);
            assertThat(failure.isRetryable()).isFalse();
            assertThat(failure.getCause()).isNull();
        });
    }
}
