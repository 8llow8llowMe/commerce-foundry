package com.commercefoundry.domainlayer.legaldraftgeneration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;

import com.commercefoundry.domainlayer.legaldraftgeneration.application.command.LegalDraftRegisterCommand;
import com.commercefoundry.domainlayer.legaldraftgeneration.application.port.in.LegalDraftGenerationAdminUseCase;
import com.commercefoundry.domainlayer.legaldraftgeneration.application.service.processor.LegalDraftGenerationGate;
import com.commercefoundry.domainlayer.legaldraftgeneration.application.service.processor.LegalDraftJobProcessor;
import com.commercefoundry.global.messaging.JobRunMessage;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import com.commercefoundry.support.StorefrontConfigTestPostgres;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootTest
@ActiveProfiles("test")
@ResourceLock(StorefrontConfigTestPostgres.RESOURCE_LOCK)
@EnabledWithDockerOrOnCi
@TestPropertySource(properties = {"spring.jpa.hibernate.ddl-auto=validate", "operations.jobs.worker.enabled=false"})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class LegalDraftGenerationPostgresTest {
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = StorefrontConfigTestPostgres.instance();

    private final long memberId = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);

    @Autowired LegalDraftGenerationAdminUseCase useCase;
    @Autowired JdbcTemplate jdbc;
    @MockitoSpyBean LegalDraftGenerationGate gate;

    @AfterEach
    void removeCommittedRegistration() {
        // 작업 ID를 반환받기 전에 실패해도 합성 요청자로 이번 등록에서 생성한 행을 찾는다.
        jdbc.update("""
            delete from operations.outbox
            where aggregate_type = ? and event_type = ? and aggregate_id in (
                select cast(id as text) from operations.job where type = ? and requested_by_member_id = ?
            )
            """, JobRunMessage.AGGREGATE_TYPE, JobRunMessage.EVENT_TYPE, LegalDraftJobProcessor.TYPE, memberId);
        jdbc.update("delete from operations.legal_draft_generation_receipt where member_id = ?", memberId);
        jdbc.update("delete from operations.job where type = ? and requested_by_member_id = ?", LegalDraftJobProcessor.TYPE, memberId);
    }

    @Test
    void concurrentRequestsCommitOneReceiptAndOneJob() throws Exception {
        doReturn(true).when(gate).enabled();
        var command = new LegalDraftRegisterCommand(memberId, UUID.randomUUID().toString(), "TERMS", "ko", 1,
            Map.of("COMPANY_NAME", "예시 상점"));
        var start = new CountDownLatch(1);
        Callable<Long> register = () -> {
            assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
            return Long.parseLong(useCase.register(command).jobId());
        };
        long jobId;
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var left = executor.submit(register);
            var right = executor.submit(register);
            start.countDown();
            jobId = left.get(15, TimeUnit.SECONDS);
            assertThat(right.get(15, TimeUnit.SECONDS)).isEqualTo(jobId);
        }

        assertThat(jdbc.queryForList("select job_id from operations.legal_draft_generation_receipt where member_id = ?",
            Long.class, memberId)).containsExactly(jobId);
        assertThat(jdbc.queryForList("select id from operations.job where type = ? and requested_by_member_id = ?",
            Long.class, LegalDraftJobProcessor.TYPE, memberId)).containsExactly(jobId);
    }
}
