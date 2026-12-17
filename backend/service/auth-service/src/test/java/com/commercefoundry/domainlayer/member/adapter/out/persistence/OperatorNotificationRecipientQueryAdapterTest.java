package com.commercefoundry.domainlayer.member.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.member.adapter.out.persistence.entity.MemberEntity;
import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.application.service.processor.AdminNotificationRecipientQueryProcessor;
import com.commercefoundry.domainlayer.member.application.service.processor.OperatorNotificationRecipientQueryProcessor;
import com.commercefoundry.global.config.AuthServiceFeaturesConfig;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.time.Instant;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** 업무 할 일 알림 수신자(#224)의 역할 묶음 질의를 실제 PostgreSQL17에 실행한다. Docker 없이는 skip, CI에서는 실패한다. */
@DataJpaTest
@EnabledWithDockerOrOnCi
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
    "spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.properties.hibernate.default_schema=auth",
    "spring.jpa.properties.hibernate.generate_statistics=true",
    "spring.cloud.discovery.enabled=false", "eureka.client.enabled=false"
})
@Import({AuthServiceFeaturesConfig.class, QuerydslConfigurer.class, AdminNotificationRecipientQueryAdapter.class,
    OperatorNotificationRecipientQueryProcessor.class, AdminNotificationRecipientQueryProcessor.class})
class OperatorNotificationRecipientQueryAdapterTest {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = MemberRepositoryPostgres.instance();

    @Autowired
    private TestEntityManager entityManager;

    @Autowired
    private OperatorNotificationRecipientQueryProcessor operatorRecipients;

    @Autowired
    private AdminNotificationRecipientQueryProcessor systemAlertRecipients;

    @Test
    @DisplayName("권한을 가진 활성 운영자만 숫자 오름차순이고 고객 · 비활성 · afterId 이하는 빼며 한 번에 ID만 읽는다")
    void filtersByGrantedRolesAndSorts() {
        save(100L, MemberRole.ADMIN, null);
        save(2L, MemberRole.OWNER, null);
        save(4L, MemberRole.MANAGER, null);
        save(5L, MemberRole.STAFF, null);
        save(3L, MemberRole.CUSTOMER, null);
        save(6L, MemberRole.MANAGER, Instant.now());
        save(7L, MemberRole.STAFF, Instant.now());
        entityManager.flush();
        entityManager.clear();

        var statistics = entityManager.getEntityManager().getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        assertThat(operatorRecipients.findIds("FULFILLMENT_READ", 0L, 100)).containsExactly(2L, 4L, 5L, 100L);
        assertThat(statistics.getPrepareStatementCount()).as("count/N+1 없이 한 번 조회").isEqualTo(1L);
        assertThat(statistics.getEntityLoadCount()).as("개인정보 Entity 없이 ID projection만 조회").isZero();

        assertThat(operatorRecipients.findIds("REPORT_READ", 0L, 100)).containsExactly(2L, 4L, 100L);
        statistics.clear();
        assertThatThrownBy(() -> operatorRecipients.findIds("SETTLEMENT_READ", 0L, 100))
            .as("허용 목록 밖 권한은 DB 를 읽지 않고 거절한다")
            .isInstanceOfSatisfying(MemberException.class,
                exception -> assertThat(exception.getErrorCode()).isEqualTo(MemberErrorCode.PARAMETER_TYPE_INVALID));
        assertThat(statistics.getPrepareStatementCount()).isZero();
        assertThat(operatorRecipients.findIds("FULFILLMENT_READ", 2L, 2)).containsExactly(4L, 5L);
        assertThat(operatorRecipients.findIds("FULFILLMENT_READ", 5L, 2)).containsExactly(100L);
        assertThat(operatorRecipients.findIds("FULFILLMENT_READ", 100L, 2)).isEmpty();
    }

    @Test
    @DisplayName("시스템 경보 수신자 조회는 그대로 대표 관리자만 읽는다")
    void systemAlertRecipientsStayOwnerOnly() {
        save(2L, MemberRole.OWNER, null);
        save(4L, MemberRole.MANAGER, null);
        save(5L, MemberRole.STAFF, null);
        save(9L, MemberRole.ADMIN, null);
        entityManager.flush();
        entityManager.clear();

        assertThat(systemAlertRecipients.findIds(0L, 100, null)).containsExactly(2L, 9L);
        assertThat(systemAlertRecipients.findIds(0L, 100, "FULFILLMENT_READ")).containsExactly(2L, 9L);
        assertThat(operatorRecipients.findIds("FULFILLMENT_READ", 0L, 100)).containsExactly(2L, 4L, 5L, 9L);
    }

    private void save(long id, MemberRole role, Instant deactivatedAt) {
        entityManager.persist(MemberEntity.builder().id(id).email("member" + id + "@example.com")
            .name("테스트").passwordHash("test-only-hash").role(role).deactivatedAt(deactivatedAt).build());
    }
}
