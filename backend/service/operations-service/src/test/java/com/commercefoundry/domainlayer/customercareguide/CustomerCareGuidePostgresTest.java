package com.commercefoundry.domainlayer.customercareguide;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.customercareguide.adapter.out.persistence.CustomerCareGuideRepositoryAdapter;
import com.commercefoundry.domainlayer.customercareguide.adapter.out.persistence.repository.CustomerCareGuideRepository;
import com.commercefoundry.domainlayer.customercareguide.application.exception.CustomerCareGuideErrorCode;
import com.commercefoundry.domainlayer.customercareguide.application.exception.CustomerCareGuideException;
import com.commercefoundry.domainlayer.customercareguide.domain.model.CustomerCareGuide;
import com.commercefoundry.global.config.OperationsServiceFeaturesConfig;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import com.commercefoundry.support.StorefrontConfigTestPostgres;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.aopalliance.intercept.MethodInterceptor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.aop.framework.Advised;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.postgresql.PostgreSQLContainer;

@DataJpaTest
@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock(StorefrontConfigTestPostgres.RESOURCE_LOCK)
@EnabledWithDockerOrOnCi
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@TestPropertySource(properties = {"spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.properties.hibernate.default_schema=operations",
    "spring.sql.init.mode=never", "spring.cloud.discovery.enabled=false", "eureka.client.enabled=false"})
@Import({OperationsServiceFeaturesConfig.class, CustomerCareGuideRepositoryAdapter.class})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class CustomerCareGuidePostgresTest {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = StorefrontConfigTestPostgres.instance();

    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final String KO = "ko";
    private static final String EN = "en";

    private final Set<Long> createdGuideIds = ConcurrentHashMap.newKeySet();

    @Autowired
    CustomerCareGuideRepository repository;

    @Autowired
    CustomerCareGuideRepositoryAdapter adapter;

    @BeforeEach
    void assertNoCommittedGuides() {
        assertThat(repository.count()).as("Committed customer care guides at the test boundary").isZero();
    }

    @AfterEach
    void cleanUpCreatedGuides() {
        repository.deleteAllByIdInBatch(createdGuideIds);
        assertNoCommittedGuides();
    }

    @Test
    void concurrentCreationHasOneWinnerAndOneRowPerLocale() throws Exception {
        race(() -> draft(KO, null, "예시 A", 11L), () -> draft(KO, null, "예시 B", 12L));
        assertThat(repository.count()).isEqualTo(1);
        assertThat(adapter.find(KO).orElseThrow().version()).isZero();
        assertThat(adapter.findPublished(KO)).isEmpty();

        assertThat(draft(EN, null, "Example", 13L).version()).isZero();
        assertThat(repository.count()).isEqualTo(2);
    }

    @Test
    void concurrentEqualTextEditsStillConsumeOnlyOneVersionAndKeepPublishedSnapshot() throws Exception {
        draft(KO, null, "예시 게시본", 11L);
        adapter.publish(KO, 0L, true, 21L, NOW);
        var before = adapter.findPublished(KO);
        race(() -> draft(KO, 1L, "예시 게시본", 12L), () -> draft(KO, 1L, "예시 게시본", 13L));

        var after = adapter.find(KO).orElseThrow();
        assertThat(after.version()).isEqualTo(2);
        assertThat(after.draftRevision()).isEqualTo(2);
        assertThat(after.publication().draftRevision()).isEqualTo(1);
        assertThat(adapter.findPublished(KO)).isEqualTo(before);
        assertThat(adapter.findPublished(EN)).isEmpty();
    }

    @Test
    void concurrentDraftAndPublishCannotPublishAnotherEditorsDraft() throws Exception {
        draft(KO, null, "검토 예시", 11L);
        race(() -> draft(KO, 0L, "다른 합성 초안", 12L), () -> adapter.publish(KO, 0L, true, 21L, NOW));

        var after = adapter.find(KO).orElseThrow();
        assertThat(after.version()).isEqualTo(1);
        if (after.publication() == null) {
            assertThat(after.draft().deliveryPeriodText()).isEqualTo("다른 합성 초안");
            assertThat(adapter.findPublished(KO)).isEmpty();
        } else {
            assertThat(after.draft().deliveryPeriodText()).isEqualTo("검토 예시");
            assertThat(adapter.findPublished(KO).orElseThrow().deliveryPeriodText()).isEqualTo("검토 예시");
        }
    }

    @Test
    void simultaneousPublishHasOneWinnerAndMatchingVersionRetryKeepsPublishedFacts() throws Exception {
        draft(KO, null, "합성 초안", 11L);
        race(() -> adapter.publish(KO, 0L, true, 21L, NOW), () -> adapter.publish(KO, 0L, true, 22L, NOW.plusSeconds(1)));

        var after = adapter.find(KO).orElseThrow();
        assertThat(after.version()).isEqualTo(1);
        assertThat(after.publication().actorMemberId()).isIn(21L, 22L);
        assertThat(adapter.publish(KO, 1L, true, 23L, NOW.plusSeconds(2))).isEqualTo(after);
        assertThat(adapter.findPublished(KO).orElseThrow().publishedAt()).isEqualTo(after.publication().publishedAt());
    }

    private CustomerCareGuide draft(String locale, Long version, String text, long id) {
        var guide = adapter.saveDraft(locale, version, new CustomerCareGuide.Texts(text, null), id);
        if (version == null) {
            createdGuideIds.add(guide.id());
        }
        return guide;
    }

    private void race(Callable<CustomerCareGuide> first, Callable<CustomerCareGuide> second) throws Exception {
        // ორივ 호출이 같은 버전/미등록 상태를 읽은 뒤에만 쓰도록 한다.
        var readBarrier = new CyclicBarrier(2);
        var proxy = (Advised) repository;
        MethodInterceptor synchronizeReads = invocation -> {
            Object result = invocation.proceed();
            if (invocation.getMethod().getName().equals("findByLocale") && KO.equals(invocation.getArguments()[0])) {
                readBarrier.await(20, TimeUnit.SECONDS);
            }
            return result;
        };
        proxy.addAdvice(0, synchronizeReads);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var a = executor.submit(() -> succeeds(first));
            var b = executor.submit(() -> succeeds(second));
            assertThat(a.get(30, TimeUnit.SECONDS)).isNotEqualTo(b.get(30, TimeUnit.SECONDS));
        } finally {
            proxy.removeAdvice(synchronizeReads);
        }
    }

    private static boolean succeeds(Callable<CustomerCareGuide> action) throws Exception {
        try {
            action.call();
            return true;
        } catch (CustomerCareGuideException exception) {
            assertThat(exception.getErrorCode()).isEqualTo(CustomerCareGuideErrorCode.CONFLICT);
            return false;
        }
    }
}
