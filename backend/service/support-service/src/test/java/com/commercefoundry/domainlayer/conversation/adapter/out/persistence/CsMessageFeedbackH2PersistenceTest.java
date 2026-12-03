package com.commercefoundry.domainlayer.conversation.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.conversation.application.port.out.CsMessageFeedbackRepositoryPort;
import com.commercefoundry.domainlayer.conversation.domain.model.CsMessageFeedback;
import com.commercefoundry.domainlayer.conversation.domain.model.CsMessageFeedback.Reason;
import com.commercefoundry.global.config.SupportServiceFeaturesConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({CsMessageFeedbackRepositoryAdapter.class, SupportServiceFeaturesConfig.class})
@TestPropertySource(properties = {
    "spring.datasource.type=com.zaxxer.hikari.HikariDataSource",
    "spring.datasource.url=jdbc:h2:mem:cs-feedback-contract;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;INIT=CREATE SCHEMA IF NOT EXISTS support",
    "spring.datasource.username=sa", "spring.datasource.password=",
    "spring.jpa.hibernate.ddl-auto=create-drop", "spring.jpa.properties.hibernate.default_schema=support",
    "spring.jpa.properties.hibernate.hbm2ddl.create_namespaces=true", "spring.cloud.discovery.enabled=false", "eureka.client.enabled=false"
})
class CsMessageFeedbackH2PersistenceTest {

    @Autowired
    private CsMessageFeedbackRepositoryPort feedback;

    @Test
    void restoresOriginalReasonAuditActorAndCreationTimeAndRejectsAnotherWriteForTheSameReviewer() {
        var first = new CsMessageFeedback(11, 21, 31, 41, Reason.NO_EVIDENCE, "Synthetic masked memo");
        feedback.insert(first);
        feedback.insert(new CsMessageFeedback(12, 21, 31, 42, Reason.POLICY_VIOLATION, null));
        feedback.insert(new CsMessageFeedback(13, 21, 32, 41, Reason.WRONG_ANSWER, null));

        assertThatThrownBy(() -> feedback.insert(new CsMessageFeedback(14, 22, 31, 41, Reason.WRONG_ANSWER, null)))
            .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(feedback.find(22, 31, 41)).isEmpty();

        var restored = feedback.find(21, 31, 41).orElseThrow();
        assertThat(restored.feedback()).isEqualTo(first);
        assertThat(restored.createdAt()).isNotNull();
        assertThat(feedback.find(21, 31, 42)).isPresent();
        assertThat(feedback.find(21, 32, 41)).isPresent();
    }
}
