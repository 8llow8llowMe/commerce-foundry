package com.commercefoundry.domainlayer.cart.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.cart.adapter.out.persistence.repository.CartAbandonmentStateRepository;
import com.commercefoundry.global.config.OrderServiceFeaturesConfig;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

@DataJpaTest
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({QuerydslConfigurer.class, OrderServiceFeaturesConfig.class})
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:cart-abandonment-bootstrap;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;INIT=CREATE SCHEMA IF NOT EXISTS orders",
    "spring.jpa.hibernate.ddl-auto=create-drop",
    "spring.jpa.properties.hibernate.default_schema=orders"
})
class CartAbandonmentBootstrapH2Test {

    @Autowired
    private CartAbandonmentStateRepository states;

    @Test
    void repeatedBootstrapKeepsFirstRowAndWriteLockAvailableInSameTransaction() {
        long memberId = 101L;
        var original = UUID.fromString("00000000-0000-4000-8000-000000000001");
        var activity = Instant.parse("2026-11-15T09:00:00Z");

        assertThat(states.insertIfAbsent(memberId, original, activity)).isOne();
        assertThat(states.insertIfAbsent(memberId, UUID.randomUUID(), activity.plusSeconds(1))).isZero();
        assertThat(states.lockByMemberId(memberId)).hasValueSatisfying(state -> {
            assertThat(state.getGeneration()).isEqualTo(original);
            assertThat(state.getLastActivityAt()).isEqualTo(activity);
            assertThat(state.getTriggerRecordedAt()).isNull();
        });
    }
}
