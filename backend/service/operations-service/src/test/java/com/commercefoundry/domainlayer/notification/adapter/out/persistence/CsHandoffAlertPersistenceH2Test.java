package com.commercefoundry.domainlayer.notification.adapter.out.persistence;

import com.commercefoundry.domainlayer.notification.adapter.out.persistence.entity.CsHandoffAlertEntity;
import com.commercefoundry.domainlayer.notification.adapter.out.persistence.repository.CsHandoffAlertRepository;
import com.commercefoundry.domainlayer.notification.application.service.processor.ConversationHandoffAlertProcessor;
import com.commercefoundry.domainlayer.notification.application.service.processor.CsHandoffReminderProcessor;
import com.commercefoundry.global.config.OperationsServiceFeaturesConfig;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@DataJpaTest
@EntityScan(basePackageClasses = CsHandoffAlertEntity.class)
@EnableJpaRepositories(basePackageClasses = CsHandoffAlertRepository.class)
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {"spring.datasource.url=jdbc:h2:mem:cs-handoff-alert;MODE=PostgreSQL;"
    + "DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "spring.jpa.hibernate.ddl-auto=validate",
    "spring.sql.init.mode=always", "spring.sql.init.schema-locations=classpath:ddl/operations-schema.sql",
    "spring.jpa.defer-datasource-initialization=false"})
@Import({OperationsServiceFeaturesConfig.class, CsHandoffAlertAdapter.class, NotificationBatchInsertAdapter.class, ConversationHandoffAlertProcessor.class,
    CsHandoffReminderProcessor.class, CsHandoffAlertPersistenceContract.Config.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class CsHandoffAlertPersistenceH2Test extends CsHandoffAlertPersistenceContract {
}
