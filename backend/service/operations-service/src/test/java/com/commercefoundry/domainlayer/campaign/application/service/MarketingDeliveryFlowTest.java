package com.commercefoundry.domainlayer.campaign.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.campaign.adapter.out.persistence.entity.MarketingDeliveryEntity;
import com.commercefoundry.domainlayer.campaign.application.command.MarketingTriggerCommand;
import com.commercefoundry.domainlayer.campaign.application.exception.CampaignErrorCode;
import com.commercefoundry.domainlayer.campaign.application.exception.CampaignException;
import com.commercefoundry.domainlayer.campaign.application.port.in.MarketingTriggerUseCase.Outcome;
import com.commercefoundry.domainlayer.campaign.application.port.out.CampaignConsentQueryPort;
import com.commercefoundry.domainlayer.campaign.application.port.out.CartAbandonmentEligibilityQueryPort;
import com.commercefoundry.domainlayer.campaign.application.port.out.MarketingCampaignRepositoryPort;
import com.commercefoundry.domainlayer.campaign.application.port.out.MarketingDeliveryRepositoryPort;
import com.commercefoundry.domainlayer.campaign.application.port.out.MarketingMessageSenderPort;
import com.commercefoundry.domainlayer.campaign.application.port.out.query.CampaignConsentQueryResult;
import com.commercefoundry.domainlayer.campaign.application.service.facade.MarketingTriggerFacade;
import com.commercefoundry.domainlayer.campaign.application.service.processor.MarketingCampaignProcessor;
import com.commercefoundry.domainlayer.campaign.application.service.processor.MarketingDeliveryJobProcessor;
import com.commercefoundry.domainlayer.campaign.application.service.processor.MarketingDeliveryProcessor;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingChannelResult;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingDelivery;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingDeliveryStatus;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingScenario;
import com.commercefoundry.domainlayer.job.application.service.processor.JobRegistrationProcessor;
import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobExecutionException;
import com.commercefoundry.domainlayer.job.domain.model.JobRequest;
import com.commercefoundry.global.properties.MarketingDeliveryProperties;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.RecordComponent;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 동의 고객만 예약하고, 실행 직전 다시 확인해 철회하면 멈춘다 — 발송은 스텁 (#230 PR-C1 완료 기준).
 * 저장은 메모리 포트, 동의 조회 · 발송 채널은 목이다.
 */
class MarketingDeliveryFlowTest {

    private static final long MEMBER = 7L;
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    /** 12:00 KST — 야간 창 밖. */
    private static final Instant NOON = Instant.parse("2026-11-29T03:00:00Z");
    /** 22:30 KST — 야간 창 안. */
    private static final Instant NIGHT = Instant.parse("2026-11-29T13:30:00Z");
    private static final Instant QUIET_START = Instant.parse("2026-11-29T12:00:00Z");
    private static final Instant QUIET_END = Instant.parse("2026-11-29T23:00:00Z");
    private static final MarketingTriggerCommand TRIGGER = new MarketingTriggerCommand(MarketingScenario.RESTOCK, MEMBER, "sku:42");

    private final InMemoryDeliveries deliveries = new InMemoryDeliveries();
    /** 따로 정하지 않으면 진행 중 캠페인이 없다. */
    private final MarketingCampaignRepositoryPort campaigns = mock(MarketingCampaignRepositoryPort.class);
    private final CampaignConsentQueryPort consents = mock(CampaignConsentQueryPort.class);
    private final CartAbandonmentEligibilityQueryPort carts = mock(CartAbandonmentEligibilityQueryPort.class);
    private final MarketingMessageSenderPort sender = mock(MarketingMessageSenderPort.class);
    private final JobRegistrationProcessor jobs = mock(JobRegistrationProcessor.class);
    private final JobExecution execution = mock(JobExecution.class);

    private MarketingDeliveryProcessor processor() {
        SnowflakeIdGenerator ids = mock(SnowflakeIdGenerator.class);
        given(ids.generateId()).willReturn(100L);
        return new MarketingDeliveryProcessor(deliveries, consents, carts, ids);
    }

    private static MarketingDeliveryProperties properties(boolean enabled) {
        return new MarketingDeliveryProperties(enabled, SEOUL, null, null, null);
    }

    /** 회원별 발송 빈도 제한 — 7일에 2건. */
    private static final Duration CAP_WINDOW = Duration.ofDays(7);

    private MarketingDeliveryJobProcessor cappedHandler(Instant now) {
        var properties = new MarketingDeliveryProperties(true, SEOUL, null, null, new MarketingDeliveryProperties.FrequencyCap(2, CAP_WINDOW));
        return new MarketingDeliveryJobProcessor(processor(), sender, properties, Clock.fixed(now, ZoneOffset.UTC));
    }

    /** 이미 끝난 예약 이력 한 건. */
    private void history(long id, long memberId, MarketingScenario scenario, MarketingDeliveryStatus status, Instant finishedAt) {
        deliveries.insert(new MarketingDelivery(id, scenario, memberId, "history:" + id, finishedAt.minusSeconds(60), status, finishedAt, null, null));
    }

    private static void assertFrequencyCapped(MarketingDeliveryJobProcessor handler, JobExecution job) {
        assertThatThrownBy(() -> handler.execute(job)).isInstanceOfSatisfying(JobExecutionException.class, exception -> {
            assertThat(exception.getErrorCode()).isEqualTo("MARKETING_DELIVERY_FREQUENCY_CAPPED");
            assertThat(exception.isRetryable()).isTrue();
        });
    }

    private MarketingTriggerFacade facade(boolean enabled, Instant now) {
        return new MarketingTriggerFacade(processor(), new MarketingCampaignProcessor(campaigns, mock(SnowflakeIdGenerator.class)), jobs, new NoOpTransactionManager(),
            properties(enabled), Clock.fixed(now, ZoneOffset.UTC));
    }

    private MarketingDeliveryJobProcessor handler(boolean enabled, Instant now) {
        return new MarketingDeliveryJobProcessor(processor(), sender, properties(enabled), Clock.fixed(now, ZoneOffset.UTC));
    }

    private void consent(boolean agreed) {
        given(consents.findConsents(java.util.List.of(MEMBER))).willReturn(new CampaignConsentQueryResult(agreed ? Set.of(MEMBER) : Set.of()));
    }

    private JobExecution run(long deliveryId) {
        given(execution.payloadJson()).willReturn(MarketingDeliveryJobProcessor.payloadOf(deliveryId));
        return execution;
    }

    @Test
    @DisplayName("동의 고객 — 예약 행과 실행 작업(예약 시각 · 예약 아이디만 담은 payload)을 함께 만든다")
    void agreedMemberIsScheduledWithJob() {
        consent(true);

        assertThat(facade(true, NOON).receive(TRIGGER)).isEqualTo(Outcome.SCHEDULED);

        MarketingDelivery saved = deliveries.findById(100L).orElseThrow();
        assertThat(saved.status()).isEqualTo(MarketingDeliveryStatus.SCHEDULED);
        assertThat(saved.scheduledAt()).isEqualTo(NOON);
        ArgumentCaptor<JobRequest> job = ArgumentCaptor.forClass(JobRequest.class);
        verify(jobs).register(job.capture());
        assertThat(job.getValue().type()).isEqualTo(MarketingDeliveryJobProcessor.TYPE);
        assertThat(job.getValue().payloadJson()).isEqualTo("{\"deliveryId\":\"100\"}");
        assertThat(job.getValue().scheduledAt()).isEqualTo(NOON);
        assertThat(job.getValue().dedupKey()).isEqualTo("marketing-delivery:100");
    }

    @Test
    @DisplayName("진행 중 캠페인이 있으면 예약 트랜잭션 안에서 읽어 기록하고, 실행이 끝난 뒤에도 남는다")
    void reservationRecordsTheActiveCampaign() {
        consent(true);
        given(sender.send(any())).willReturn(MarketingChannelResult.STUB_ACCEPTED);
        given(campaigns.findActiveId(MarketingScenario.RESTOCK)).willAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            return Optional.of(230L);
        });

        assertThat(facade(true, NOON).receive(TRIGGER)).isEqualTo(Outcome.SCHEDULED);
        assertThat(deliveries.findById(100L).orElseThrow().campaignId()).isEqualTo(230L);

        handler(true, NOON).execute(run(100L));

        MarketingDelivery finished = deliveries.findById(100L).orElseThrow();
        assertThat(finished.status()).isEqualTo(MarketingDeliveryStatus.STUB_ACCEPTED);
        assertThat(finished.campaignId()).isEqualTo(230L);
    }

    @Test
    @DisplayName("진행 중 캠페인이 없어도 같은 예약과 작업을 만들고 캠페인만 비운다")
    void reservationWithoutActiveCampaignStaysUnattributed() {
        consent(true);

        assertThat(facade(true, NOON).receive(TRIGGER)).isEqualTo(Outcome.SCHEDULED);

        verify(campaigns).findActiveId(MarketingScenario.RESTOCK);
        assertThat(deliveries.findById(100L)).contains(
            new MarketingDelivery(100L, MarketingScenario.RESTOCK, MEMBER, "sku:42", NOON, MarketingDeliveryStatus.SCHEDULED, null, 0L, null));
        verify(jobs).register(any());
    }

    @Test
    @DisplayName("재전달은 진행 중 캠페인이 바뀌었어도 첫 귀속을 유지한다 — 캠페인을 다시 읽지 않는다")
    void redeliveryKeepsTheFirstCampaign() {
        consent(true);
        given(campaigns.findActiveId(MarketingScenario.RESTOCK)).willReturn(Optional.of(230L), Optional.of(231L));
        var facade = facade(true, NOON);

        assertThat(facade.receive(TRIGGER)).isEqualTo(Outcome.SCHEDULED);
        assertThat(facade.receive(TRIGGER)).isEqualTo(Outcome.ALREADY_SCHEDULED);

        assertThat(deliveries.rows.values()).singleElement().satisfies(row -> assertThat(row.campaignId()).isEqualTo(230L));
        verify(campaigns).findActiveId(any());
        verify(jobs).register(any());
    }

    @Test
    @DisplayName("진행 중 캠페인을 읽지 못하면 귀속 없는 예약으로 넘기지 않고 실패한다 — 예약 · 작업 0건, 다시 받으면 예약한다")
    void campaignLookupFailureReservesNothing() {
        consent(true);
        var failure = new DataAccessResourceFailureException("synthetic");
        given(campaigns.findActiveId(MarketingScenario.RESTOCK)).willThrow(failure).willReturn(Optional.of(230L));
        var facade = facade(true, NOON);

        assertThatThrownBy(() -> facade.receive(TRIGGER)).isSameAs(failure);
        assertThat(deliveries.rows).isEmpty();
        verifyNoInteractions(jobs);

        assertThat(facade.receive(TRIGGER)).isEqualTo(Outcome.SCHEDULED);
        assertThat(deliveries.findById(100L).orElseThrow().campaignId()).isEqualTo(230L);
    }

    @Test
    @DisplayName("미동의 · 철회 고객은 예약하지 않는다. 같은 대상이 이미 있으면 동의 조회 없이 그대로 둔다. 기능이 꺼져 있으면 아무것도 하지 않는다")
    void onlyAgreedMembersAreScheduled() {
        consent(false);
        assertThat(facade(true, NOON).receive(TRIGGER)).isEqualTo(Outcome.SKIPPED_NO_CONSENT);
        assertThat(deliveries.findById(100L)).isEmpty();
        verifyNoInteractions(jobs);

        deliveries.insert(MarketingDelivery.schedule(5L, MarketingScenario.RESTOCK, MEMBER, "sku:42", NOON, null));
        consent(true);
        assertThat(facade(true, NOON).receive(TRIGGER)).isEqualTo(Outcome.ALREADY_SCHEDULED);
        verifyNoInteractions(jobs);

        assertThat(facade(false, NOON).receive(new MarketingTriggerCommand(MarketingScenario.NEW_PRODUCT, MEMBER, "product:1"))).isEqualTo(Outcome.DISABLED);
        verifyNoInteractions(jobs);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(MarketingScenario.class)
    @DisplayName("동의 고객의 트리거를 예약하는 시나리오와 캠페인을 활성화할 수 있는 시나리오(reservable)는 같다")
    void reservableMatchesTriggerIntake(MarketingScenario scenario) {
        consent(true);

        Outcome outcome = facade(true, NOON).receive(new MarketingTriggerCommand(scenario, MEMBER, "subject:1"));

        assertThat(outcome == Outcome.SCHEDULED).isEqualTo(scenario.reservable());
    }

    @Test
    @DisplayName("최초 공개와 대상 범위가 미확정인 신상품은 동의 고객에게도 예약하지 않는다")
    void unconfirmedNewProductDoesNotReserveForConsentingMember() {
        consent(true);
        var trigger = new MarketingTriggerCommand(MarketingScenario.NEW_PRODUCT, MEMBER, "product:1");
        var facade = facade(true, NOON);

        assertThat(facade.receive(trigger)).isEqualTo(Outcome.SKIPPED_UNCONFIRMED_ELIGIBILITY);
        assertThat(facade.receive(trigger)).isEqualTo(Outcome.SKIPPED_UNCONFIRMED_ELIGIBILITY);

        assertThat(deliveries.rows).isEmpty();
        verifyNoInteractions(consents, campaigns, jobs, sender);
    }

    @ParameterizedTest
    @ValueSource(strings = {"BIRTHDAY_COUPON", "FIRST_PURCHASE_COUPON", "REPURCHASE_COUPON"})
    @DisplayName("쿠폰 발급 근거가 미확정인 쿠폰 시나리오는 동의 고객에게도 예약하지 않는다 — 동의 조회 · 예약 · 작업 0건")
    void unconfirmedCouponScenarioDoesNotReserveForConsentingMember(MarketingScenario scenario) {
        consent(true);
        var trigger = new MarketingTriggerCommand(scenario, MEMBER, "coupon:1");
        var facade = facade(true, NOON);

        assertThat(facade.receive(trigger)).isEqualTo(Outcome.SKIPPED_UNCONFIRMED_COUPON);
        assertThat(facade.receive(trigger)).isEqualTo(Outcome.SKIPPED_UNCONFIRMED_COUPON);
        // 기능 OFF 가 먼저다
        assertThat(facade(false, NOON).receive(trigger)).isEqualTo(Outcome.DISABLED);

        assertThat(deliveries.rows).isEmpty();
        verifyNoInteractions(consents, campaigns, jobs, sender);
    }

    @ParameterizedTest
    @ValueSource(strings = {"BIRTHDAY_COUPON", "FIRST_PURCHASE_COUPON", "REPURCHASE_COUPON"})
    @DisplayName("진입점이 막기 전에 만들어진 쿠폰 시나리오 예약은 실행에서 동의 조회 · 채널 호출 없이 재시도 없이 보류하고 예약을 그대로 둔다")
    void scheduledCouponScenarioIsHeldWithoutConsentLookupOrChannelCall(MarketingScenario scenario) {
        consent(true);
        given(sender.send(any())).willReturn(MarketingChannelResult.STUB_ACCEPTED);
        MarketingDelivery legacy = deliveries.insert(MarketingDelivery.schedule(100L, scenario, MEMBER, "coupon:1", NOON, null));

        for (int attempt = 0; attempt < 2; attempt++) {
            assertThatThrownBy(() -> handler(true, NOON).execute(run(legacy.id())))
                .isInstanceOfSatisfying(JobExecutionException.class, failure -> {
                    assertThat(failure.getErrorCode()).isEqualTo("MARKETING_COUPON_UNCONFIRMED");
                    assertThat(failure.isRetryable()).isFalse();
                });
        }
        // 야간에도 같은 코드로 보류한다 — 야간 재시도로 넘기지 않는다
        assertThatThrownBy(() -> handler(true, NIGHT).execute(run(legacy.id())))
            .isInstanceOfSatisfying(JobExecutionException.class, failure -> assertThat(failure.getErrorCode()).isEqualTo("MARKETING_COUPON_UNCONFIRMED"));
        // 기능 OFF 가 먼저다
        assertThatThrownBy(() -> handler(false, NOON).execute(run(legacy.id())))
            .isInstanceOfSatisfying(JobExecutionException.class, failure -> assertThat(failure.getErrorCode()).isEqualTo("MARKETING_DELIVERY_DISABLED"));

        assertThat(deliveries.findById(legacy.id())).contains(legacy);
        verifyNoInteractions(consents, carts, sender);
        assertThat(handler(true, NOON).failureNotice("MARKETING_COUPON_UNCONFIRMED")).isEqualTo("쿠폰 발급 기준이 정해지지 않은 쿠폰 안내라 보내지 않았습니다.");
    }

    @Test
    @DisplayName("쿠폰 전제 시나리오는 생일 · 첫 구매 · 재구매 쿠폰뿐이다")
    void onlyCouponScenariosRequireCouponIssuance() {
        assertThat(Arrays.stream(MarketingScenario.values()).filter(MarketingScenario::requiresCouponIssuance))
            .containsExactlyInAnyOrder(MarketingScenario.BIRTHDAY_COUPON, MarketingScenario.FIRST_PURCHASE_COUPON, MarketingScenario.REPURCHASE_COUPON);
    }

    @ParameterizedTest
    @CsvSource({
        "2026-11-29T11:59:59Z, 2026-11-29T11:59:59Z",
        "2026-11-29T12:00:00Z, 2026-11-29T23:00:00Z",
        "2026-11-29T13:30:00Z, 2026-11-29T23:00:00Z",
        "2026-11-29T22:59:59Z, 2026-11-29T23:00:00Z",
        "2026-11-29T23:00:00Z, 2026-11-29T23:00:00Z",
        "2026-11-29T23:00:01Z, 2026-11-29T23:00:01Z"
    })
    @DisplayName("21:00 포함·08:00 제외 — 같은 실행 시각으로 예약과 작업을 함께 기록한다")
    void triggerScheduleRespectsQuietHoursBoundary(Instant now, Instant scheduledAt) {
        consent(true);
        assertThat(facade(true, now).receive(TRIGGER)).isEqualTo(Outcome.SCHEDULED);

        assertThat(deliveries.findById(100L).orElseThrow().scheduledAt()).isEqualTo(scheduledAt);
        ArgumentCaptor<JobRequest> job = ArgumentCaptor.forClass(JobRequest.class);
        verify(jobs).register(job.capture());
        assertThat(job.getValue().scheduledAt()).isEqualTo(scheduledAt);
        verifyNoInteractions(sender);
    }

    @Test
    @DisplayName("카트 이탈 예약은 기능 OFF에서 만들지 않고, 야간에 만든 예약은 아침 실행에서 철회를 다시 확인한다")
    void abandonedCartQuietHoursWaitsAndChecksConsentAgain() {
        var trigger = new MarketingTriggerCommand(MarketingScenario.ABANDONED_CART, MEMBER, "cart:68287c14-05ee-4292-9511-8205782e62ab");
        assertThat(facade(false, NIGHT).receive(trigger)).isEqualTo(Outcome.DISABLED);
        assertThat(deliveries.findById(100L)).isEmpty();
        verifyNoInteractions(consents, jobs, sender);

        consent(true);
        assertThat(facade(true, NIGHT).receive(trigger)).isEqualTo(Outcome.SCHEDULED);
        var reservation = deliveries.findById(100L).orElseThrow();
        assertThat(reservation.scheduledAt()).isEqualTo(QUIET_END);
        ArgumentCaptor<JobRequest> job = ArgumentCaptor.forClass(JobRequest.class);
        verify(jobs).register(job.capture());
        assertThat(job.getValue().scheduledAt()).isEqualTo(QUIET_END);

        assertQuietHoursRetry(handler(true, QUIET_END.minusSeconds(1)), run(reservation.id()));
        assertThat(deliveries.findById(reservation.id())).contains(reservation);
        verify(consents).findConsents(java.util.List.of(MEMBER));

        consent(false);
        handler(true, QUIET_END).execute(run(reservation.id()));
        assertThat(deliveries.findById(reservation.id())).hasValueSatisfying(delivery -> {
            assertThat(delivery.status()).isEqualTo(MarketingDeliveryStatus.SKIPPED_NO_CONSENT);
            assertThat(delivery.finishedAt()).isEqualTo(QUIET_END);
        });
        verify(consents, times(2)).findConsents(java.util.List.of(MEMBER));
        verifyNoInteractions(sender);
    }

    @Test
    @DisplayName("카트 이탈 예약은 동의가 있어도 회차가 무효면 보내지 않고 멈추며, 회차 조회 실패는 예약을 두고 재시도한다")
    void abandonedCartChecksTheCartGenerationRightBeforeSending() {
        String generation = "68287c14-05ee-4292-9511-8205782e62ab";
        consent(true);
        MarketingDelivery inactive = deliveries.insert(MarketingDelivery.schedule(100L, MarketingScenario.ABANDONED_CART, MEMBER, "cart:" + generation, NOON, null));
        given(carts.isActive(MEMBER, generation)).willReturn(false);

        handler(true, NOON).execute(run(inactive.id()));
        assertThat(deliveries.findById(inactive.id())).hasValueSatisfying(delivery -> {
            assertThat(delivery.status()).isEqualTo(MarketingDeliveryStatus.SKIPPED_CART_INACTIVE);
            assertThat(delivery.finishedAt()).isEqualTo(NOON);
        });
        // 끝난 예약은 다시 실행해도 동의 · 회차를 다시 묻지 않는다
        handler(true, NOON).execute(run(inactive.id()));
        verify(carts, times(1)).isActive(MEMBER, generation);
        verifyNoInteractions(sender);

        String retried = "0d6b7e21-93c4-4f5a-8b12-6a7c9e3f4d50";
        MarketingDelivery pending = deliveries.insert(MarketingDelivery.schedule(101L, MarketingScenario.ABANDONED_CART, MEMBER, "cart:" + retried, NOON, null));
        given(carts.isActive(MEMBER, retried)).willThrow(new CampaignException(CampaignErrorCode.CART_SERVICE_UNAVAILABLE)).willReturn(true);
        assertThatThrownBy(() -> handler(true, NOON).execute(run(pending.id())))
            .isInstanceOfSatisfying(JobExecutionException.class, failure -> {
                assertThat(failure.getErrorCode()).isEqualTo("MARKETING_CART_UNAVAILABLE");
                assertThat(failure.isRetryable()).isTrue();
            });
        assertThat(deliveries.findById(pending.id())).contains(pending);
        verifyNoInteractions(sender);

        given(sender.send(any())).willReturn(MarketingChannelResult.STUB_ACCEPTED);
        handler(true, NOON).execute(run(pending.id()));
        assertThat(deliveries.findById(pending.id())).hasValueSatisfying(delivery ->
            assertThat(delivery.status()).isEqualTo(MarketingDeliveryStatus.STUB_ACCEPTED));
        verify(sender, times(1)).send(any());
        assertThat(handler(true, NOON).failureNotice("MARKETING_CART_UNAVAILABLE")).isEqualTo("장바구니 상태를 확인하지 못해 보내지 않았습니다.");
    }

    @Test
    @DisplayName("카트 이탈 외 시나리오와 미동의 카트 이탈 예약은 장바구니를 묻지 않는다. 회차를 읽을 수 없는 예약은 재시도 없이 보류한다")
    void cartLookupIsOnlyForAgreedAbandonedCartReservations() {
        consent(true);
        given(sender.send(any())).willReturn(MarketingChannelResult.STUB_ACCEPTED);
        MarketingDelivery restock = deliveries.insert(MarketingDelivery.schedule(100L, MarketingScenario.RESTOCK, MEMBER, "sku:42", NOON, null));
        handler(true, NOON).execute(run(restock.id()));
        assertThat(deliveries.findById(restock.id())).hasValueSatisfying(delivery ->
            assertThat(delivery.status()).isEqualTo(MarketingDeliveryStatus.STUB_ACCEPTED));

        MarketingDelivery unreadable = deliveries.insert(MarketingDelivery.schedule(101L, MarketingScenario.ABANDONED_CART, MEMBER, "cart:legacy", NOON, null));
        assertThatThrownBy(() -> handler(true, NOON).execute(run(unreadable.id())))
            .isInstanceOfSatisfying(JobExecutionException.class, failure -> {
                assertThat(failure.getErrorCode()).isEqualTo("MARKETING_CART_SUBJECT_INVALID");
                assertThat(failure.isRetryable()).isFalse();
            });
        assertThat(deliveries.findById(unreadable.id())).contains(unreadable);

        consent(false);
        MarketingDelivery withdrawn = deliveries.insert(MarketingDelivery.schedule(102L, MarketingScenario.ABANDONED_CART, MEMBER,
            "cart:7a1e5c3b-2d4f-4e6a-9b8c-1f0e2d3c4b5a", NOON, null));
        handler(true, NOON).execute(run(withdrawn.id()));
        assertThat(deliveries.findById(withdrawn.id())).hasValueSatisfying(delivery ->
            assertThat(delivery.status()).isEqualTo(MarketingDeliveryStatus.SKIPPED_NO_CONSENT));
        verifyNoInteractions(carts);
        verify(sender, times(1)).send(any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("동의 조회 중 21:00이 되면 예약을 보존하고 08:00 실행에서 최신 동의를 다시 확인한다")
    void consentLookupCrossingQuietHoursStartWaitsForFreshConsent(boolean stillAgreed) {
        MarketingDelivery scheduled = deliveries.insert(MarketingDelivery.schedule(100L, MarketingScenario.RESTOCK, MEMBER, "sku:42", NOON, null));
        AtomicReference<Instant> now = new AtomicReference<>(QUIET_START.minusSeconds(1));
        Clock clock = mock(Clock.class);
        given(clock.instant()).willAnswer(invocation -> now.get());
        given(consents.findConsents(java.util.List.of(MEMBER))).willAnswer(invocation -> {
            now.set(QUIET_START);
            return new CampaignConsentQueryResult(Set.of(MEMBER));
        }).willReturn(new CampaignConsentQueryResult(stillAgreed ? Set.of(MEMBER) : Set.of()));
        given(sender.send(any())).willReturn(MarketingChannelResult.STUB_ACCEPTED);
        MarketingDeliveryJobProcessor handler = new MarketingDeliveryJobProcessor(processor(), sender, properties(true), clock);
        JobExecution job = run(scheduled.id());

        assertQuietHoursRetry(handler, job);
        now.set(QUIET_END.minusSeconds(1));
        assertQuietHoursRetry(handler, job);
        assertThat(deliveries.findById(scheduled.id())).contains(scheduled);
        verify(consents).findConsents(java.util.List.of(MEMBER));
        verifyNoInteractions(sender);

        now.set(QUIET_END);
        handler.execute(job);
        handler.execute(job);

        assertThat(deliveries.findById(scheduled.id())).hasValueSatisfying(delivery -> {
            assertThat(delivery.status()).isEqualTo(stillAgreed ? MarketingDeliveryStatus.STUB_ACCEPTED : MarketingDeliveryStatus.SKIPPED_NO_CONSENT);
            assertThat(delivery.scheduledAt()).isEqualTo(scheduled.scheduledAt());
            assertThat(delivery.finishedAt()).isEqualTo(QUIET_END);
        });
        verify(consents, times(2)).findConsents(java.util.List.of(MEMBER));
        verify(sender, times(stillAgreed ? 1 : 0)).send(any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @DisplayName("작업 진행 확인 또는 회원별 락 대기 중 21:00이 되면 발송을 선점하지 않는다")
    void checkpointCrossingQuietHoursStartDoesNotClaimDelivery(boolean afterMemberLock) {
        MarketingDelivery scheduled = deliveries.insert(MarketingDelivery.schedule(100L, MarketingScenario.RESTOCK, MEMBER, "sku:42", NOON, null));
        AtomicReference<Instant> now = new AtomicReference<>(QUIET_START.minusSeconds(1));
        Clock clock = mock(Clock.class);
        given(clock.instant()).willAnswer(invocation -> now.get());
        consent(true);
        JobExecution job = run(scheduled.id());
        doAnswer(invocation -> {
            if (!afterMemberLock || deliveries.lockCalls == 1) {
                now.set(QUIET_START);
            }
            return null;
        }).when(job).checkpoint(anyInt(), anyString());
        MarketingDeliveryProperties.FrequencyCap cap = afterMemberLock ? new MarketingDeliveryProperties.FrequencyCap(2, CAP_WINDOW) : null;
        var properties = new MarketingDeliveryProperties(true, SEOUL, null, null, cap);

        assertQuietHoursRetry(new MarketingDeliveryJobProcessor(processor(), sender, properties, clock), job);

        assertThat(deliveries.findById(scheduled.id())).contains(scheduled);
        assertThat(deliveries.lockCalls).isEqualTo(afterMemberLock ? 1 : 0);
        assertThat(deliveries.countCalls).isZero();
        verifyNoInteractions(sender);
    }

    private static void assertQuietHoursRetry(MarketingDeliveryJobProcessor handler, JobExecution job) {
        assertThatThrownBy(() -> handler.execute(job)).isInstanceOfSatisfying(JobExecutionException.class, exception -> {
            assertThat(exception.getErrorCode()).isEqualTo("MARKETING_DELIVERY_QUIET_HOURS");
            assertThat(exception.isRetryable()).isTrue();
        });
    }

    @Test
    @DisplayName("같은 트리거가 동시에 와서 유니크 키에 걸리면 다시 읽어 이미 예약됨으로 답한다")
    void concurrentDuplicateTriggerIsAlreadyScheduled() {
        consent(true);
        given(jobs.register(any())).willAnswer(invocation -> {
            throw new DataIntegrityViolationException("uk_marketing_delivery_scenario_member_id_subject_key");
        });
        assertThat(facade(true, NOON).receive(TRIGGER)).isEqualTo(Outcome.ALREADY_SCHEDULED);
    }

    @Test
    @DisplayName("실행 — 직전에 다시 확인해 동의가 있으면 스텁 채널에 넘기고 STUB_ACCEPTED 로 끝낸다(실제 발송 아님)")
    void runSendsToStubWhenStillAgreed() {
        deliveries.insert(MarketingDelivery.schedule(100L, MarketingScenario.RESTOCK, MEMBER, "sku:42", NOON, null));
        consent(true);
        given(sender.send(any())).willReturn(MarketingChannelResult.STUB_ACCEPTED);

        handler(true, NOON).execute(run(100L));

        var order = inOrder(consents, sender);
        order.verify(consents).findConsents(java.util.List.of(MEMBER));
        order.verify(sender).send(any());
        assertThat(deliveries.findById(100L).orElseThrow().status()).isEqualTo(MarketingDeliveryStatus.STUB_ACCEPTED);
    }

    @Test
    @DisplayName("실행 — 예약 뒤 철회했으면 보내지 않고 SKIPPED_NO_CONSENT 로 멈춘다. 다시 실행해도 아무것도 하지 않는다")
    void withdrawnAfterSchedulingStops() {
        deliveries.insert(MarketingDelivery.schedule(100L, MarketingScenario.RESTOCK, MEMBER, "sku:42", NOON, null));
        consent(false);

        handler(true, NOON).execute(run(100L));
        assertThat(deliveries.findById(100L).orElseThrow().status()).isEqualTo(MarketingDeliveryStatus.SKIPPED_NO_CONSENT);

        consent(true);
        handler(true, NOON).execute(run(100L));
        verify(sender, never()).send(any());
    }

    @Test
    @DisplayName("실행 — 동의 조회 실패는 보내지 않고 재시도, 야간이면 재시도, 기능이 꺼져 있으면 재시도 없이 실패다. 예약은 그대로 남는다")
    void runRefusals() {
        deliveries.insert(MarketingDelivery.schedule(100L, MarketingScenario.RESTOCK, MEMBER, "sku:42", NOON, null));
        given(consents.findConsents(any())).willThrow(new CampaignException(CampaignErrorCode.CONSENT_SERVICE_UNAVAILABLE));

        assertThatThrownBy(() -> handler(true, NOON).execute(run(100L))).isInstanceOfSatisfying(JobExecutionException.class, e -> {
            assertThat(e.getErrorCode()).isEqualTo("MARKETING_CONSENT_UNAVAILABLE");
            assertThat(e.isRetryable()).isTrue();
        });
        assertThatThrownBy(() -> handler(true, NIGHT).execute(run(100L))).isInstanceOfSatisfying(JobExecutionException.class, e -> {
            assertThat(e.getErrorCode()).isEqualTo("MARKETING_DELIVERY_QUIET_HOURS");
            assertThat(e.isRetryable()).isTrue();
        });
        assertThatThrownBy(() -> handler(false, NOON).execute(run(100L))).isInstanceOfSatisfying(JobExecutionException.class, e -> {
            assertThat(e.getErrorCode()).isEqualTo("MARKETING_DELIVERY_DISABLED");
            assertThat(e.isRetryable()).isFalse();
        });
        assertThatThrownBy(() -> handler(true, NOON).execute(run(999L))).isInstanceOf(JobExecutionException.class);
        given(execution.payloadJson()).willReturn("{\"deliveryId\":\"x\"}");
        assertThatThrownBy(() -> handler(true, NOON).execute(execution)).isInstanceOf(JobExecutionException.class);

        verify(sender, never()).send(any());
        assertThat(deliveries.findById(100L).orElseThrow().status()).isEqualTo(MarketingDeliveryStatus.SCHEDULED);
    }

    @Test
    @DisplayName("빈도 제한 OFF(기본) — 이력이 많아도 집계 쿼리 없이 기존대로 보낸다")
    void frequencyCapOffDoesNotCount() {
        for (long id = 1; id <= 5; id++) {
            history(id, MEMBER, MarketingScenario.NEW_PRODUCT, MarketingDeliveryStatus.STUB_ACCEPTED, NOON.minusSeconds(id));
        }
        MarketingDelivery pending = deliveries.insert(MarketingDelivery.schedule(100L, MarketingScenario.RESTOCK, MEMBER, "sku:42", NOON, null));
        consent(true);
        given(sender.send(any())).willReturn(MarketingChannelResult.STUB_ACCEPTED);

        handler(true, NOON).execute(run(pending.id()));

        assertThat(deliveries.findById(pending.id()).orElseThrow().status()).isEqualTo(MarketingDeliveryStatus.STUB_ACCEPTED);
        assertThat(deliveries.countCalls).isZero();
        assertThat(deliveries.lockCalls).isZero();
        verify(sender).send(any());
    }

    @Test
    @DisplayName("빈도 제한 — 기간 안 채널 호출(시나리오 무관 · 미확정 포함)이 상한에 닿으면 보내지 않고 재시도한다. 예약은 SCHEDULED 그대로다")
    void frequencyCapReachedHoldsWithRetry() {
        history(1L, MEMBER, MarketingScenario.NEW_PRODUCT, MarketingDeliveryStatus.STUB_ACCEPTED, NOON.minus(CAP_WINDOW));
        history(2L, MEMBER, MarketingScenario.ABANDONED_CART, MarketingDeliveryStatus.OUTCOME_UNKNOWN, NOON.minusSeconds(1));
        MarketingDelivery pending = deliveries.insert(MarketingDelivery.schedule(100L, MarketingScenario.RESTOCK, MEMBER, "sku:42", NOON, null));
        consent(true);
        MarketingDeliveryJobProcessor handler = cappedHandler(NOON);

        assertFrequencyCapped(handler, run(pending.id()));

        assertThat(deliveries.findById(pending.id())).contains(pending);
        assertThat(deliveries.lastSince).isEqualTo(NOON.minus(CAP_WINDOW));
        assertThat(deliveries.lastMemberId).isEqualTo(MEMBER);
        verifyNoInteractions(sender);
        assertThat(handler.failureNotice("MARKETING_DELIVERY_FREQUENCY_CAPPED")).isEqualTo("회원별 발송 빈도 제한에 걸려 보내지 않았습니다.");
    }

    @Test
    @DisplayName("빈도 제한 — 기간 밖 · 거절 · 미발송 종료 · 다른 회원 이력은 세지 않아 상한 미만이면 보낸다")
    void frequencyCapIgnoresUncountedHistory() {
        Instant since = NOON.minus(CAP_WINDOW);
        history(1L, MEMBER, MarketingScenario.NEW_PRODUCT, MarketingDeliveryStatus.STUB_ACCEPTED, since.minusSeconds(1));
        history(2L, MEMBER, MarketingScenario.NEW_PRODUCT, MarketingDeliveryStatus.CHANNEL_REJECTED, NOON.minusSeconds(1));
        history(3L, MEMBER, MarketingScenario.NEW_PRODUCT, MarketingDeliveryStatus.SKIPPED_NO_CONSENT, NOON.minusSeconds(1));
        history(4L, MEMBER, MarketingScenario.ABANDONED_CART, MarketingDeliveryStatus.SKIPPED_CART_INACTIVE, NOON.minusSeconds(1));
        history(5L, MEMBER + 1, MarketingScenario.NEW_PRODUCT, MarketingDeliveryStatus.TEST_ACCEPTED, NOON.minusSeconds(1));
        history(6L, MEMBER + 1, MarketingScenario.NEW_PRODUCT, MarketingDeliveryStatus.TEST_ACCEPTED, NOON.minusSeconds(2));
        history(7L, MEMBER, MarketingScenario.NEW_PRODUCT, MarketingDeliveryStatus.TEST_ACCEPTED, NOON.minusSeconds(1));
        deliveries.insert(MarketingDelivery.schedule(8L, MarketingScenario.NEW_PRODUCT, MEMBER, "history:8", NOON, null));
        MarketingDelivery pending = deliveries.insert(MarketingDelivery.schedule(100L, MarketingScenario.RESTOCK, MEMBER, "sku:42", NOON, null));
        consent(true);
        given(sender.send(any())).willReturn(MarketingChannelResult.STUB_ACCEPTED);

        cappedHandler(NOON).execute(run(pending.id()));

        assertThat(deliveries.findById(pending.id()).orElseThrow().status()).isEqualTo(MarketingDeliveryStatus.STUB_ACCEPTED);
        assertThat(deliveries.countCalls).isEqualTo(1);
        verify(sender).send(any());
    }

    @Test
    @DisplayName("빈도 제한 — 상한에 닿아도 철회 · 장바구니 무효면 집계 없이 기존대로 SKIPPED 로 끝난다")
    void frequencyCapDoesNotPrecedeSkips() {
        history(1L, MEMBER, MarketingScenario.NEW_PRODUCT, MarketingDeliveryStatus.STUB_ACCEPTED, NOON.minusSeconds(1));
        history(2L, MEMBER, MarketingScenario.NEW_PRODUCT, MarketingDeliveryStatus.TEST_ACCEPTED, NOON.minusSeconds(1));
        MarketingDelivery withdrawn = deliveries.insert(MarketingDelivery.schedule(100L, MarketingScenario.RESTOCK, MEMBER, "sku:42", NOON, null));
        consent(false);

        cappedHandler(NOON).execute(run(withdrawn.id()));

        assertThat(deliveries.findById(withdrawn.id()).orElseThrow().status()).isEqualTo(MarketingDeliveryStatus.SKIPPED_NO_CONSENT);

        String generation = "68287c14-05ee-4292-9511-8205782e62ab";
        MarketingDelivery inactive = deliveries.insert(MarketingDelivery.schedule(101L, MarketingScenario.ABANDONED_CART, MEMBER, "cart:" + generation, NOON, null));
        consent(true);
        given(carts.isActive(MEMBER, generation)).willReturn(false);

        cappedHandler(NOON).execute(run(inactive.id()));

        assertThat(deliveries.findById(inactive.id()).orElseThrow().status()).isEqualTo(MarketingDeliveryStatus.SKIPPED_CART_INACTIVE);
        assertThat(deliveries.countCalls).isZero();
        assertThat(deliveries.lockCalls).isZero();
        verifyNoInteractions(sender);
    }

    @Test
    @DisplayName("개인정보 최소화 — 저장 칸 · 도메인 · 작업 payload 에 회원 아이디 밖의 개인정보(이름 · 연락처 · 이메일 · 주소) 칸이 없다")
    void storesNoContactInformation() {
        Set<String> entityFields = Arrays.stream(MarketingDeliveryEntity.class.getDeclaredFields())
            .filter(field -> !Modifier.isStatic(field.getModifiers())).map(Field::getName).collect(java.util.stream.Collectors.toSet());
        assertThat(entityFields).containsExactlyInAnyOrder("id", "scenario", "memberId", "subjectKey", "campaignId", "scheduledAt", "status", "finishedAt", "version");
        assertThat(Arrays.stream(MarketingDelivery.class.getRecordComponents()).map(RecordComponent::getName))
            .containsExactly("id", "scenario", "memberId", "subjectKey", "scheduledAt", "status", "finishedAt", "version", "campaignId");
        assertThat(MarketingDeliveryJobProcessor.payloadOf(100L)).isEqualTo("{\"deliveryId\":\"100\"}");
    }

    /** 키 유니크 · 낙관적 락 버전을 흉내 내는 메모리 저장소. */
    private static final class InMemoryDeliveries implements MarketingDeliveryRepositoryPort {
        private final java.util.Map<Long, MarketingDelivery> rows = new java.util.HashMap<>();
        private int countCalls;
        private int lockCalls;
        private Long lastMemberId;
        private Instant lastSince;

        @Override
        public Optional<MarketingDelivery> findById(long deliveryId) {
            return Optional.ofNullable(rows.get(deliveryId));
        }

        @Override
        public Optional<MarketingDelivery> findByKey(MarketingScenario scenario, long memberId, String subjectKey) {
            return rows.values().stream()
                .filter(row -> row.scenario() == scenario && row.memberId() == memberId && row.subjectKey().equals(subjectKey)).findFirst();
        }

        @Override
        public MarketingDelivery insert(MarketingDelivery delivery) {
            if (findByKey(delivery.scenario(), delivery.memberId(), delivery.subjectKey()).isPresent()) {
                throw new DataIntegrityViolationException("uk");
            }
            MarketingDelivery saved = withVersion(delivery, 0L);
            rows.put(saved.id(), saved);
            return saved;
        }

        @Override
        public MarketingDelivery update(MarketingDelivery delivery) {
            MarketingDelivery current = rows.get(delivery.id());
            if (current == null || !current.version().equals(delivery.version())) {
                throw new org.springframework.orm.ObjectOptimisticLockingFailureException(MarketingDeliveryEntity.class, delivery.id());
            }
            MarketingDelivery saved = withVersion(delivery, delivery.version() + 1);
            rows.put(saved.id(), saved);
            return saved;
        }

        @Override
        public boolean lockMemberForFrequencyCap(long deliveryId) {
            lockCalls++;
            return rows.containsKey(deliveryId);
        }

        @Override
        public long countChannelAttemptsSince(long memberId, Instant since) {
            countCalls++;
            lastMemberId = memberId;
            lastSince = since;
            return rows.values().stream()
                .filter(row -> row.memberId() == memberId && row.status().countsTowardFrequencyCap() && !row.finishedAt().isBefore(since)).count();
        }

        private static MarketingDelivery withVersion(MarketingDelivery delivery, long version) {
            return new MarketingDelivery(delivery.id(), delivery.scenario(), delivery.memberId(), delivery.subjectKey(), delivery.scheduledAt(),
                delivery.status(), delivery.finishedAt(), version, delivery.campaignId());
        }
    }

    /** 트랜잭션 콜백만 실행하는 관리자 — DB 없이 Facade 의 TransactionTemplate 을 돌린다. */
    private static final class NoOpTransactionManager extends AbstractPlatformTransactionManager {
        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, org.springframework.transaction.TransactionDefinition definition) {
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
        }
    }
}
