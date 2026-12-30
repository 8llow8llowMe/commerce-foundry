package com.commercefoundry.domainlayer.conversation.adapter.out.persistence;

import static com.commercefoundry.domainlayer.conversation.adapter.out.persistence.ConversationRetentionFixture.ROUTINE;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionHoldReason.CUSTOMER_DISPUTE;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionHoldReason.INCIDENT_INVESTIGATION;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionHoldReleaseReason.PLACED_BY_MISTAKE;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionHoldReleaseReason.REASON_ENDED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.mapper.ConversationMapperImpl;
import com.commercefoundry.domainlayer.conversation.application.mapper.ConversationRetentionHoldMapperImpl;
import com.commercefoundry.domainlayer.conversation.application.mapper.MessageMapperImpl;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationRetentionHoldRepositoryPort;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationRetentionHoldProcessor;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionHold;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.domainlayer.conversation.domain.model.ErasedMessageContent;
import com.commercefoundry.global.config.SupportServiceFeaturesConfig;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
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

/** 대화별 보존 보류(#470)의 저장 · 해제 · 조회를 운영 스냅숏 DDL 의 PostgreSQL 에서 본다. 정리와 겹치는 순서는 {@link ConversationRetentionRacePostgresTest} 가 본다. */
@DataJpaTest(showSql = false)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Testcontainers
@EnabledWithDockerOrOnCi
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
    "spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.properties.hibernate.default_schema=support",
    "spring.cloud.discovery.enabled=false", "eureka.client.enabled=false"
})
@Import({SupportServiceFeaturesConfig.class, ConversationRetentionHoldProcessor.class, ConversationRetentionHoldRepositoryAdapter.class,
    ConversationRetentionHoldMapperImpl.class, ConversationRepositoryAdapter.class, ConversationMapperImpl.class, MessageRepositoryAdapter.class,
    MessageMapperImpl.class, ConversationRetentionHoldPostgresTest.Config.class})
class ConversationRetentionHoldPostgresTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/support-schema.sql");

    private static final Instant NOW = Instant.parse("2030-06-15T03:00:00.654321987Z");
    private static final long PLACER = 98L;
    private static final long RELEASER = 97L;

    @Autowired ConversationRetentionHoldProcessor processor;
    @Autowired ConversationRetentionHoldRepositoryPort port;
    @Autowired JdbcTemplate jdbc;
    private ConversationRetentionFixture fixture;

    @TestConfiguration
    static class Config {
        @Bean
        Clock clock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }

        @Bean
        SnowflakeIdGenerator snowflakeIdGenerator() {
            return new SnowflakeIdGenerator(1, 1);
        }
    }

    @BeforeEach
    void seed() {
        fixture = new ConversationRetentionFixture(jdbc);
        fixture.clear();
        fixture.member(1).customer(ROUTINE).insert();
    }

    @Test
    @DisplayName("걸고 · 풀고 · 다시 걸어도 지난 기록이 남고, 다시 읽은 값은 응답과 같으며, 대화 행은 바뀌지 않는다")
    void placeReleaseAndPlaceAgain() {
        var conversation = fixture.rows("support_conversation");

        var first = processor.place(1, CUSTOMER_DISPUTE, PLACER);
        assertThat(first.created()).isTrue();
        assertThat(processor.get(1)).isEqualTo(first.state());
        long firstId = first.state().activeHold().orElseThrow().id();

        var released = processor.release(1, firstId, REASON_ENDED, RELEASER);
        assertThat(released.activeHold()).isEmpty();
        assertThat(released.holds()).singleElement().satisfies(hold -> {
            assertThat(hold.reason()).isEqualTo(CUSTOMER_DISPUTE);
            assertThat(hold.placedByMemberId()).isEqualTo(PLACER);
            assertThat(hold.placedAt()).isEqualTo(NOW.truncatedTo(ChronoUnit.MICROS));
            assertThat(hold.release().reason()).isEqualTo(REASON_ENDED);
            assertThat(hold.release().releasedByMemberId()).isEqualTo(RELEASER);
            assertThat(hold.release().releasedAt()).isEqualTo(NOW.truncatedTo(ChronoUnit.MICROS));
        });
        assertThat(processor.get(1)).isEqualTo(released);

        var second = processor.place(1, INCIDENT_INVESTIGATION, PLACER);
        assertThat(second.created()).isTrue();
        assertThat(second.state().holds()).hasSize(2);
        assertThat(second.state().holds().getFirst()).isEqualTo(second.state().activeHold().orElseThrow());
        assertThat(second.state().holds().getLast()).isEqualTo(released.holds().getFirst());
        assertThat(processor.get(1)).isEqualTo(second.state());
        assertThat(fixture.rows("support_conversation")).isEqualTo(conversation);
    }

    @Test
    @DisplayName("재요청은 행을 바꾸지 않고, 다른 사유는 SUPPORT_032, 다른 대화의 보류는 SUPPORT_033 이다")
    void repeatedRequests() {
        fixture.member(2).customer(ROUTINE).insert();
        long holdId = processor.place(1, CUSTOMER_DISPUTE, PLACER).state().activeHold().orElseThrow().id();
        var active = fixture.rows("support_conversation_retention_hold");

        assertThat(processor.place(1, CUSTOMER_DISPUTE, RELEASER).created()).isFalse();
        assertRejected(() -> processor.place(1, INCIDENT_INVESTIGATION, RELEASER), ConversationErrorCode.RETENTION_HOLD_CONFLICT);
        assertRejected(() -> processor.release(2, holdId, REASON_ENDED, RELEASER), ConversationErrorCode.RETENTION_HOLD_NOT_FOUND);
        assertThat(fixture.rows("support_conversation_retention_hold")).isEqualTo(active);

        processor.release(1, holdId, REASON_ENDED, RELEASER);
        var released = fixture.rows("support_conversation_retention_hold");
        assertThat(processor.release(1, holdId, REASON_ENDED, PLACER).activeHold()).isEmpty();
        assertRejected(() -> processor.release(1, holdId, PLACED_BY_MISTAKE, PLACER), ConversationErrorCode.RETENTION_HOLD_CONFLICT);
        assertThat(fixture.rows("support_conversation_retention_hold")).isEqualTo(released);
    }

    @Test
    @DisplayName("상태를 가리지 않고 걸리고, 지운 본문이 하나라도 있으면 알리며, 없는 대화는 SUPPORT_010 이다")
    void anyStatusAndErasedContent() {
        long id = 10;
        for (var status : ConversationStatus.values()) {
            fixture.member(id).status(status).customer(ROUTINE).insert();
            assertThat(processor.place(id, CUSTOMER_DISPUTE, PLACER).state().contentErased()).as("%s", status).isFalse();
            id++;
        }
        fixture.member(1_000).customer(ErasedMessageContent.forLocale(ConversationLocale.KO)).customer(ROUTINE).insert();
        fixture.guest(1_001).english().customer(ErasedMessageContent.forLocale(ConversationLocale.EN)).insert();
        fixture.guest(1_002).insert();

        assertThat(processor.place(1_000, CUSTOMER_DISPUTE, PLACER).state().contentErased()).isTrue();
        assertThat(processor.get(1_001).contentErased()).isTrue();
        assertThat(processor.get(1_002).contentErased()).isFalse();
        assertRejected(() -> processor.get(404), ConversationErrorCode.NOT_FOUND);
        assertRejected(() -> processor.place(404, CUSTOMER_DISPUTE, PLACER), ConversationErrorCode.NOT_FOUND);
        assertRejected(() -> processor.release(404, 1, REASON_ENDED, PLACER), ConversationErrorCode.NOT_FOUND);
    }

    /** 정상 경로는 대화 행 잠금이 먼저 막는다. 잠금 없이 저장해도 두 번째 보류나 덮어쓴 해제 기록이 남지 않는지 본다. */
    @Test
    @DisplayName("잠금을 거치지 않은 저장도 유니크 · 버전이 막는다")
    void theStoreItselfRejectsASecondHoldAndAStaleRelease() {
        var stored = port.saveAndFlush(ConversationRetentionHold.place(1, 1, CUSTOMER_DISPUTE, PLACER, NOW));

        assertRejected(() -> port.saveAndFlush(ConversationRetentionHold.place(2, 1, CUSTOMER_DISPUTE, PLACER, NOW)), ConversationErrorCode.RETENTION_HOLD_CONFLICT);

        port.saveAndFlush(stored.release(REASON_ENDED, RELEASER, NOW));
        assertRejected(() -> port.saveAndFlush(stored.release(PLACED_BY_MISTAKE, PLACER, NOW)), ConversationErrorCode.CONCURRENTLY_CHANGED);
        assertThat(port.findByConversationId(1)).singleElement().satisfies(hold -> assertThat(hold.release().reason()).isEqualTo(REASON_ENDED));
    }

    private static void assertRejected(ThrowingCallable request, ConversationErrorCode code) {
        assertThatExceptionOfType(ConversationException.class).isThrownBy(request)
            .satisfies(exception -> assertThat(exception.getErrorCode()).isEqualTo(code));
    }
}
