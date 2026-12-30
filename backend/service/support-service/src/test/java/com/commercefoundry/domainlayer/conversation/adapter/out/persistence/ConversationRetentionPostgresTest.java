package com.commercefoundry.domainlayer.conversation.adapter.out.persistence;

import static com.commercefoundry.domainlayer.conversation.adapter.out.persistence.ConversationRetentionFixture.ROUTINE;
import static com.commercefoundry.domainlayer.conversation.adapter.out.persistence.ConversationRetentionFixture.STORED_AT;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.AI_ACTIVE;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.HUMAN_ACTIVE;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.RESOLVED;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.WAITING_AGENT;
import static com.commercefoundry.domainlayer.conversation.domain.model.InquiryCategory.DELIVERY;
import static com.commercefoundry.domainlayer.conversation.domain.model.InquiryCategory.EXCHANGE_RETURN;
import static com.commercefoundry.domainlayer.conversation.domain.model.InquiryCategory.ORDER;
import static com.commercefoundry.domainlayer.conversation.domain.model.InquiryCategory.OTHER;
import static com.commercefoundry.domainlayer.conversation.domain.model.InquiryCategory.SIZE;
import static com.commercefoundry.domainlayer.conversation.domain.model.InquiryUrgency.ELEVATED;
import static com.commercefoundry.domainlayer.conversation.domain.model.InquiryUrgency.NORMAL;
import static com.commercefoundry.domainlayer.conversation.domain.model.InquiryUrgency.URGENT;
import static java.time.temporal.ChronoUnit.MICROS;
import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.conversation.application.info.ConversationRetentionBatchInfo;
import com.commercefoundry.domainlayer.conversation.application.info.ConversationRetentionBatchInfo.Counts;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationRetentionSchedulerUseCase;
import com.commercefoundry.domainlayer.conversation.application.service.ConversationRetentionSchedulerFacade;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationRetentionProcessor;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionCutoffs;
import com.commercefoundry.global.config.SupportServiceFeaturesConfig;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.Period;
import java.time.ZoneOffset;
import java.util.List;
import java.util.stream.LongStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** 상담 본문 보존 정리(#470)의 대상 판정과 덮어쓰기를 운영 스냅숏 DDL 의 PostgreSQL 에서 본다. 본문은 모두 합성 값이다. */
@DataJpaTest(showSql = false)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Testcontainers
@EnabledWithDockerOrOnCi
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
    "spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.properties.hibernate.default_schema=support",
    "spring.cloud.discovery.enabled=false", "eureka.client.enabled=false"
})
@Import({SupportServiceFeaturesConfig.class, ConversationRetentionSchedulerFacade.class, ConversationRetentionProcessor.class,
    ConversationRetentionStoreAdapter.class, ConversationRetentionPostgresTest.Config.class})
class ConversationRetentionPostgresTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/support-schema.sql");

    private static final Instant NOW = Instant.parse("2030-06-15T03:00:00.654321Z");
    private static final ConversationRetentionCutoffs CUTOFFS =
        ConversationRetentionCutoffs.at(NOW, Period.ofYears(3), Period.ofYears(1), Period.ofDays(30));
    private static final Instant PAST_DISPUTE = CUTOFFS.disputeRecord().minus(1, MICROS);
    private static final Instant PAST_MEMBER = CUTOFFS.memberInquiry().minus(1, MICROS);
    private static final Instant PAST_GUEST = CUTOFFS.guestInquiry().minus(1, MICROS);
    private static final String ERASED_KO = "보존 기간이 지나 삭제된 메시지입니다.";
    private static final String ERASED_EN = "This message was deleted after its retention period.";

    @Autowired ConversationRetentionSchedulerUseCase useCase;
    @Autowired JdbcTemplate jdbc;
    private ConversationRetentionFixture fixture;

    @TestConfiguration
    static class Config {
        @Bean
        Clock clock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }
    }

    @BeforeEach
    void clear() {
        fixture = new ConversationRetentionFixture(jdbc);
        fixture.clear();
    }

    @Test
    @DisplayName("구분마다 마지막 종료 시각이 경계보다 앞이면 지우고, 경계와 같거나 뒤면 남긴다")
    void eachClassHasItsOwnBoundary() {
        long id = 10;
        for (Instant cutoff : List.of(CUTOFFS.memberInquiry(), CUTOFFS.guestInquiry(), CUTOFFS.disputeRecord(), CUTOFFS.disputeRecord())) {
            for (Instant endedAt : List.of(cutoff.minus(1, MICROS), cutoff, cutoff.plus(1, MICROS))) {
                boolean member = id < 20 || id >= 40;
                var conversation = member ? fixture.member(id) : fixture.guest(id);
                if (id >= 30) {
                    conversation.inquiry(EXCHANGE_RETURN, NORMAL);
                }
                conversation.customer(id >= 30 ? "교환하고 싶어요" : ROUTINE).closedAt(endedAt).insert();
                id++;
            }
            id += 7;
        }

        assertThat(erase(100).counts()).isEqualTo(new Counts(4, 2, 1, 1, 0, 0));

        assertErased(10, 20, 30, 40);
        assertKept(11, 12, 21, 22, 31, 32, 41, 42);
    }

    @Test
    @DisplayName("열린 대화는 옛 종료 기록이 있어도 남기고, 종료 기록이 없는 종료 대화는 남기며 따로 센다")
    void openAndUndatedConversationsAreKept() {
        long id = 1;
        for (var status : List.of(AI_ACTIVE, WAITING_AGENT, HUMAN_ACTIVE)) {
            fixture.member(id++).status(status).customer(ROUTINE).closedAt(PAST_DISPUTE).insert();
        }
        fixture.member(4).customer(ROUTINE).insert();
        fixture.guest(5).status(RESOLVED).customer(ROUTINE).assigned(PAST_DISPUTE).insert();
        // 메시지가 없거나 이미 지운 대화는 정리할 것이 없어 세지 않는다
        fixture.member(6).insert();
        fixture.member(7).customer(ERASED_KO).insert();

        assertThat(useCase.countUndated()).isEqualTo(2);
        assertThat(erase(100)).isEqualTo(new ConversationRetentionBatchInfo(0, false, Counts.ZERO));
        assertKept(1, 2, 3, 4, 5);
    }

    @Test
    @DisplayName("해결 뒤 닫은 대화는 마지막 종료 시각부터 센다")
    void theLastTerminalTransitionCounts() {
        fixture.member(1).customer(ROUTINE).resolvedAt(PAST_DISPUTE).closedAfterResolvedAt(CUTOFFS.memberInquiry()).insert();
        fixture.member(2).customer(ROUTINE).resolvedAt(PAST_DISPUTE).closedAfterResolvedAt(PAST_MEMBER).insert();

        assertThat(erase(100).counts()).isEqualTo(new Counts(1, 0, 1, 0, 0, 0));
        assertKept(1);
        assertErased(2);
    }

    /** 고객 본문이나 이관 기록을 읽어야 아는 대화는 후보로 올라왔다가 남는다(retained). 대화 칸으로 아는 대화는 후보도 아니다. */
    @Test
    @DisplayName("단순 문의로 확인되지 않은 대화는 회원 · 비회원 경계가 지나도 3년까지 남긴다")
    void anythingNotConfirmedAsRoutineIsKeptForThreeYears() {
        // 앞 메시지는 교환인데 대화 칸은 뒤 메시지로 덮여 배송이다
        fixture.member(1).customer("교환하고 싶어요").customer(ROUTINE).closedAt(PAST_MEMBER).insert();
        fixture.guest(2).customer(ROUTINE).customer("결제했는데 배송 언제 와요").closedAt(PAST_GUEST).insert();
        fixture.guest(3).customer("[CARD] 배송 문의").closedAt(PAST_GUEST).insert();
        fixture.guest(4).inquiry(SIZE, NORMAL).agent("합성 상담원 답변").closedAt(PAST_GUEST).insert();
        fixture.guest(5).ai("합성 답변").closedAt(PAST_GUEST).insert();
        fixture.member(11).customer(ROUTINE).cancelledHandoff(PAST_DISPUTE).closedAt(PAST_MEMBER).insert();
        fixture.member(12).customer(ROUTINE).assigned(PAST_DISPUTE).closedAt(PAST_MEMBER).insert();
        fixture.member(13).customer(ROUTINE).assignee().closedAt(PAST_MEMBER).insert();
        fixture.member(14).customer(ROUTINE).handoffReason().closedAt(PAST_MEMBER).insert();
        fixture.member(15).inquiry(DELIVERY, ELEVATED).customer(ROUTINE).closedAt(PAST_MEMBER).insert();
        fixture.member(16).inquiry(DELIVERY, URGENT).customer(ROUTINE).closedAt(PAST_MEMBER).insert();
        fixture.member(17).inquiry(null, null).customer(ROUTINE).closedAt(PAST_MEMBER).insert();
        fixture.member(18).inquiry(OTHER, NORMAL).customer(ROUTINE).closedAt(PAST_MEMBER).insert();
        fixture.member(19).inquiry(ORDER, NORMAL).customer(ROUTINE).closedAt(PAST_MEMBER).insert();
        fixture.member(20).inquiry(EXCHANGE_RETURN, NORMAL).customer(ROUTINE).closedAt(PAST_MEMBER).insert();

        assertThat(erase(100)).isEqualTo(new ConversationRetentionBatchInfo(12, false, new Counts(0, 0, 0, 0, 7, 0)));
        long[] all = LongStream.concat(LongStream.rangeClosed(1, 5), LongStream.rangeClosed(11, 20)).toArray();
        assertKept(all);

        // 같은 대화들이 3년이 지나면 모두 지워진다
        jdbc.update("update support.support_conversation_event set occurred_at = ?", Timestamp.from(PAST_DISPUTE));
        assertThat(erase(100).counts()).isEqualTo(new Counts(17, 15, 0, 0, 0, 0));
        assertErased(all);
    }

    @Test
    @DisplayName("대화의 언어로 본문만 덮고, 수정 시각은 지운 시각이며, 순번 · 키 · 작성자 · 근거 · 대화 · 전이 기록은 그대로다")
    void onlyTheContentAndItsUpdatedAtChange() {
        fixture.member(1).customer(ROUTINE).ai("합성 답변").customer("감사합니다").closedAt(PAST_MEMBER).insert();
        fixture.guest(2).english().customer("How long does shipping take?").ai("Synthetic answer.").closedAt(PAST_GUEST).insert();
        fixture.member(3).inquiry(EXCHANGE_RETURN, URGENT).assignee().handoffReason().customer("환불이요").agent("합성 상담원 답변").closedAt(PAST_DISPUTE).insert();
        fixture.member(4).customer(ROUTINE).closedAt(CUTOFFS.memberInquiry()).insert();
        var messages = fixture.untouchedMessageColumns();
        var conversations = fixture.rows("support_conversation");
        var events = fixture.rows("support_conversation_event");

        assertThat(erase(100).counts()).isEqualTo(new Counts(7, 1, 1, 1, 0, 0));

        assertThat(fixture.contents(1)).containsExactly(ERASED_KO, ERASED_KO, ERASED_KO);
        assertThat(fixture.contents(2)).containsExactly(ERASED_EN, ERASED_EN);
        assertThat(fixture.contents(3)).containsExactly(ERASED_KO, ERASED_KO);
        assertThat(fixture.contents(4)).containsExactly(ROUTINE);
        assertThat(fixture.untouchedMessageColumns()).isEqualTo(messages);
        assertThat(fixture.rows("support_conversation")).isEqualTo(conversations);
        assertThat(fixture.rows("support_conversation_event")).isEqualTo(events);
        assertThat(updatedAt(1, 2, 3)).hasSize(7).containsOnly(NOW);
        assertThat(updatedAt(4)).containsExactly(STORED_AT);
    }

    @Test
    @DisplayName("미리보기는 아무것도 바꾸지 않고 이어서 실제로 지운 건수와 같으며, 다시 돌리면 0건이다")
    void previewMatchesTheErasureAndRerunsFindNothing() {
        fixture.member(1).customer(ROUTINE).ai("합성 답변").closedAt(PAST_MEMBER).insert();
        fixture.guest(2).english().customer("Which size?").closedAt(PAST_GUEST).insert();
        fixture.member(3).inquiry(EXCHANGE_RETURN, NORMAL).customer("환불이요").closedAt(PAST_DISPUTE).insert();
        fixture.guest(4).customer("환불이요").closedAt(PAST_GUEST).insert();
        fixture.member(5).customer(ROUTINE).closedAt(PAST_DISPUTE).insert();
        // 일부만 지워진 대화는 남은 메시지만 센다
        fixture.guest(6).customer(ERASED_KO).customer(ROUTINE).closedAt(PAST_DISPUTE).insert();
        var messages = fixture.rows("support_message");

        var preview = useCase.previewBatch(CUTOFFS, 0, 100);

        assertThat(preview.counts()).isEqualTo(new Counts(6, 3, 1, 1, 1, 0));
        assertThat(fixture.rows("support_message")).isEqualTo(messages);
        assertThat(erase(100)).isEqualTo(preview);
        // 3년으로 남긴 4번만 계속 후보다
        var rerun = new ConversationRetentionBatchInfo(4, false, new Counts(0, 0, 0, 0, 1, 0));
        assertThat(erase(100)).isEqualTo(rerun);
        assertThat(useCase.previewBatch(CUTOFFS, 0, 100)).isEqualTo(rerun);
    }

    @Test
    @DisplayName("3년으로 남는 대화가 앞 묶음을 채워도 커서가 넘어가 뒤 대상을 지운다")
    void retainedConversationsDoNotBlockLaterBatches() {
        for (long id : new long[] {1, 2, 3}) {
            fixture.guest(id).customer("환불이요").closedAt(PAST_GUEST).insert();
        }
        fixture.guest(4).customer(ROUTINE).closedAt(PAST_GUEST).insert();
        fixture.guest(9).customer(ROUTINE).closedAt(PAST_GUEST).insert();

        assertThat(useCase.eraseBatch(CUTOFFS, 0, 2)).isEqualTo(new ConversationRetentionBatchInfo(2, true, new Counts(0, 0, 0, 0, 2, 0)));
        assertThat(useCase.eraseBatch(CUTOFFS, 2, 2)).isEqualTo(new ConversationRetentionBatchInfo(4, true, new Counts(1, 0, 0, 1, 1, 0)));
        assertThat(useCase.eraseBatch(CUTOFFS, 4, 2)).isEqualTo(new ConversationRetentionBatchInfo(9, false, new Counts(1, 0, 0, 1, 0, 0)));
        assertThat(useCase.eraseBatch(CUTOFFS, 9, 2)).isEqualTo(new ConversationRetentionBatchInfo(9, false, Counts.ZERO));
        assertKept(1, 2, 3);
        assertErased(4, 9);
    }

    @Test
    @DisplayName("보류한 대화는 구분과 관계없이 미리보기 · 정리에서 빠지고 어디에도 세지 않으며, 풀면 다음 실행부터 다시 대상이다")
    void heldConversationsAreExcludedUntilReleased() {
        fixture.member(1).inquiry(EXCHANGE_RETURN, NORMAL).customer("환불이요").closedAt(PAST_DISPUTE).insert();
        fixture.member(2).customer(ROUTINE).closedAt(PAST_MEMBER).insert();
        fixture.guest(3).customer(ROUTINE).closedAt(PAST_GUEST).insert();
        // 단순 문의로 확인되지 않아 후보로 올라왔다가 남는 대화도 보류하면 retained 에서 빠진다
        fixture.guest(4).customer("환불이요").closedAt(PAST_GUEST).insert();
        fixture.member(5).customer(ROUTINE).closedAt(PAST_MEMBER).insert();
        for (long id = 1; id <= 4; id++) {
            fixture.hold(id);
        }
        // 풀린 보류만 있는 대화는 보류가 아니다
        fixture.hold(5);
        fixture.releaseHold(5);
        var held = fixture.rows("support_conversation_retention_hold");
        var onlyTheReleasedOne = new ConversationRetentionBatchInfo(5, false, new Counts(1, 0, 1, 0, 0, 0));

        assertThat(useCase.previewBatch(CUTOFFS, 0, 100)).isEqualTo(onlyTheReleasedOne);
        assertThat(erase(100)).isEqualTo(onlyTheReleasedOne);
        assertThat(erase(100)).isEqualTo(new ConversationRetentionBatchInfo(0, false, Counts.ZERO));
        assertKept(1, 2, 3, 4);
        assertErased(5);
        assertThat(fixture.rows("support_conversation_retention_hold")).as("정리는 보류를 바꾸지 않는다").isEqualTo(held);

        for (long id = 1; id <= 4; id++) {
            fixture.releaseHold(id);
        }
        var released = new ConversationRetentionBatchInfo(4, false, new Counts(3, 1, 1, 1, 1, 0));
        assertThat(useCase.previewBatch(CUTOFFS, 0, 100)).isEqualTo(released);
        assertThat(erase(100)).isEqualTo(released);
        assertErased(1, 2, 3);
        assertKept(4);
    }

    @Test
    @DisplayName("보류한 대화가 앞에 몰려 있어도 묶음을 채우지 않는다")
    void heldConversationsDoNotFillABatch() {
        for (long id : new long[] {1, 2, 3, 4}) {
            fixture.guest(id).customer(ROUTINE).closedAt(PAST_GUEST).insert();
        }
        fixture.hold(1);
        fixture.hold(2);

        assertThat(useCase.eraseBatch(CUTOFFS, 0, 2)).isEqualTo(new ConversationRetentionBatchInfo(4, true, new Counts(2, 0, 0, 2, 0, 0)));
        assertKept(1, 2);
        assertErased(3, 4);
    }

    private ConversationRetentionBatchInfo erase(int limit) {
        return useCase.eraseBatch(CUTOFFS, 0, limit);
    }

    private void assertErased(long... conversationIds) {
        for (long id : conversationIds) {
            assertThat(fixture.contents(id)).as("conversation %d", id).isNotEmpty().containsOnly(ERASED_KO);
        }
    }

    private void assertKept(long... conversationIds) {
        for (long id : conversationIds) {
            assertThat(fixture.contents(id)).as("conversation %d", id).isNotEmpty().doesNotContain(ERASED_KO, ERASED_EN);
        }
    }

    private List<Instant> updatedAt(long... conversationIds) {
        return LongStream.of(conversationIds).boxed()
            .flatMap(id -> jdbc.queryForList("select updated_at from support.support_message where conversation_id = ?", Timestamp.class, id).stream())
            .map(Timestamp::toInstant).toList();
    }
}
