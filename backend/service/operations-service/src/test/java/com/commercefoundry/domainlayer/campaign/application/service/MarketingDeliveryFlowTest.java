package com.commercefoundry.domainlayer.campaign.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.campaign.adapter.out.persistence.entity.MarketingDeliveryEntity;
import com.commercefoundry.domainlayer.campaign.application.command.MarketingTriggerCommand;
import com.commercefoundry.domainlayer.campaign.application.exception.CampaignErrorCode;
import com.commercefoundry.domainlayer.campaign.application.exception.CampaignException;
import com.commercefoundry.domainlayer.campaign.application.port.in.MarketingTriggerUseCase.Outcome;
import com.commercefoundry.domainlayer.campaign.application.port.out.CampaignConsentQueryPort;
import com.commercefoundry.domainlayer.campaign.application.port.out.MarketingDeliveryRepositoryPort;
import com.commercefoundry.domainlayer.campaign.application.port.out.MarketingMessageSenderPort;
import com.commercefoundry.domainlayer.campaign.application.port.out.query.CampaignConsentQueryResult;
import com.commercefoundry.domainlayer.campaign.application.service.facade.MarketingTriggerFacade;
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
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;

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
    private static final MarketingTriggerCommand TRIGGER = new MarketingTriggerCommand(MarketingScenario.RESTOCK, MEMBER, "sku:42");

    private final InMemoryDeliveries deliveries = new InMemoryDeliveries();
    private final CampaignConsentQueryPort consents = mock(CampaignConsentQueryPort.class);
    private final MarketingMessageSenderPort sender = mock(MarketingMessageSenderPort.class);
    private final JobRegistrationProcessor jobs = mock(JobRegistrationProcessor.class);
    private final JobExecution execution = mock(JobExecution.class);

    private MarketingDeliveryProcessor processor() {
        SnowflakeIdGenerator ids = mock(SnowflakeIdGenerator.class);
        given(ids.generateId()).willReturn(100L);
        return new MarketingDeliveryProcessor(deliveries, consents, ids);
    }

    private static MarketingDeliveryProperties properties(boolean enabled) {
        return new MarketingDeliveryProperties(enabled, SEOUL, null, null);
    }

    private MarketingTriggerFacade facade(boolean enabled, Instant now) {
        return new MarketingTriggerFacade(processor(), jobs, new NoOpTransactionManager(), properties(enabled), Clock.fixed(now, ZoneOffset.UTC));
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
    @DisplayName("미동의 · 철회 고객은 예약하지 않는다. 같은 대상이 이미 있으면 동의 조회 없이 그대로 둔다. 기능이 꺼져 있으면 아무것도 하지 않는다")
    void onlyAgreedMembersAreScheduled() {
        consent(false);
        assertThat(facade(true, NOON).receive(TRIGGER)).isEqualTo(Outcome.SKIPPED_NO_CONSENT);
        assertThat(deliveries.findById(100L)).isEmpty();
        verifyNoInteractions(jobs);

        deliveries.insert(MarketingDelivery.schedule(5L, MarketingScenario.RESTOCK, MEMBER, "sku:42", NOON));
        consent(true);
        assertThat(facade(true, NOON).receive(TRIGGER)).isEqualTo(Outcome.ALREADY_SCHEDULED);
        verifyNoInteractions(jobs);

        assertThat(facade(false, NOON).receive(new MarketingTriggerCommand(MarketingScenario.NEW_PRODUCT, MEMBER, "product:1"))).isEqualTo(Outcome.DISABLED);
        verifyNoInteractions(jobs);
    }

    @Test
    @DisplayName("야간(22:30 KST)에 들어온 트리거는 다음 날 08:00 KST 로 예약한다")
    void nightTriggerIsPostponedToMorning() {
        consent(true);
        facade(true, NIGHT).receive(TRIGGER);
        assertThat(deliveries.findById(100L).orElseThrow().scheduledAt()).isEqualTo(Instant.parse("2026-11-29T23:00:00Z"));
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
        deliveries.insert(MarketingDelivery.schedule(100L, MarketingScenario.RESTOCK, MEMBER, "sku:42", NOON));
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
        deliveries.insert(MarketingDelivery.schedule(100L, MarketingScenario.RESTOCK, MEMBER, "sku:42", NOON));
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
        deliveries.insert(MarketingDelivery.schedule(100L, MarketingScenario.RESTOCK, MEMBER, "sku:42", NOON));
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
    @DisplayName("개인정보 최소화 — 저장 칸 · 도메인 · 작업 payload 에 회원 아이디 밖의 개인정보(이름 · 연락처 · 이메일 · 주소) 칸이 없다")
    void storesNoContactInformation() {
        Set<String> entityFields = Arrays.stream(MarketingDeliveryEntity.class.getDeclaredFields())
            .filter(field -> !Modifier.isStatic(field.getModifiers())).map(Field::getName).collect(java.util.stream.Collectors.toSet());
        assertThat(entityFields).containsExactlyInAnyOrder("id", "scenario", "memberId", "subjectKey", "scheduledAt", "status", "finishedAt", "version");
        assertThat(Arrays.stream(MarketingDelivery.class.getRecordComponents()).map(RecordComponent::getName))
            .containsExactly("id", "scenario", "memberId", "subjectKey", "scheduledAt", "status", "finishedAt", "version");
        assertThat(MarketingDeliveryJobProcessor.payloadOf(100L)).isEqualTo("{\"deliveryId\":\"100\"}");
    }

    /** 키 유니크 · 낙관적 락 버전을 흉내 내는 메모리 저장소. */
    private static final class InMemoryDeliveries implements MarketingDeliveryRepositoryPort {
        private final java.util.Map<Long, MarketingDelivery> rows = new java.util.HashMap<>();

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

        private static MarketingDelivery withVersion(MarketingDelivery delivery, long version) {
            return new MarketingDelivery(delivery.id(), delivery.scenario(), delivery.memberId(), delivery.subjectKey(), delivery.scheduledAt(),
                delivery.status(), delivery.finishedAt(), version);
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
