package com.commercefoundry.domainlayer.migration;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.job.application.port.out.JobRepositoryPort;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 저장된 작업 행에서 HTTP 응답까지. 기능이 꺼진 기본 설정이고, 작업 행 읽기가 요구하는 트랜잭션도 실제 프록시로 연다.
 * 기본 H2 는 다른 컨텍스트가 닫힐 때 create-drop 으로 비워질 수 있어 전용 DB 를 쓴다.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:cafe24-detail-image-job-query;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
    + "DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS operations")
class Cafe24DetailImageJobQueryFlowTest {

    private static final long TRANSFER_JOB_ID = 678001L;
    private static final long APPLY_JOB_ID = 678002L;
    private static final long OTHER_JOB_ID = 678003L;

    @Autowired
    private MockMvcTester mvc;

    @Autowired
    private JobRepositoryPort jobs;

    @Autowired
    private TransactionTemplate transaction;

    @Autowired
    private JdbcTemplate jdbc;

    @AfterEach
    void cleanUp() {
        jdbc.update("delete from operations.job where id in (?, ?, ?)", TRANSFER_JOB_ID, APPLY_JOB_ID, OTHER_JOB_ID);
    }

    @Test
    void readsTheStoredJobsWhileTheFeatureIsOff() {
        Instant now = Instant.now();
        store(Job.register(TRANSFER_JOB_ID, "CAFE24_DETAIL_IMAGE_TRANSFER", "{\"memberId\":12,\"productId\":7301,\"requestKeySha256\":\"synthetic\"}",
            null, 12L, 0, now, 3).cancel(now));
        store(Job.register(APPLY_JOB_ID, "CAFE24_DETAIL_IMAGE_APPLY", "{\"productId\":7301,\"transferJobId\":" + TRANSFER_JOB_ID + ",\"approvals\":[{},{}]}",
            null, 12L, 0, now, 3).claim("worker-1", now, Duration.ofMinutes(5)).succeed("{\"schemaVersion\":3,\"replaced\":3,\"replacedImages\":2}", now));
        store(Job.register(OTHER_JOB_ID, "CAFE24_PRODUCT_PREFLIGHT", "{}", null, TestTokens.MEMBER_ID, 0, now, 3).cancel(now));

        var transfer = get("cafe24-detail-image-transfers/" + TRANSFER_JOB_ID);
        assertThat(transfer).hasStatus(HttpStatus.OK);
        assertThat(transfer).bodyJson().extractingPath("$.dataBody").isEqualTo(Map.of("jobId", "678001", "productId", "7301"));

        var apply = get("cafe24-detail-image-applications/" + APPLY_JOB_ID);
        assertThat(apply).hasStatus(HttpStatus.OK);
        assertThat(apply).bodyJson().extractingPath("$.dataBody.productId").isEqualTo("7301");
        assertThat(apply).bodyJson().extractingPath("$.dataBody.transferJobId").isEqualTo("678001");
        assertThat(apply).bodyJson().extractingPath("$.dataBody.approvedImages").isEqualTo(2);
        assertThat(apply).bodyJson().extractingPath("$.dataBody.outcome.code").isEqualTo("REPLACED");
        assertThat(apply).bodyJson().extractingPath("$.dataBody.replacedImages").isEqualTo(2);

        for (String path : new String[] {"cafe24-detail-image-transfers/" + APPLY_JOB_ID, "cafe24-detail-image-applications/" + TRANSFER_JOB_ID,
            "cafe24-detail-image-transfers/" + OTHER_JOB_ID, "cafe24-detail-image-applications/-1"}) {
            var hidden = get(path);
            assertThat(hidden).hasStatus(HttpStatus.NOT_FOUND);
            assertThat(hidden).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("MIGRATION_034");
        }
    }

    private void store(Job job) {
        transaction.executeWithoutResult(status -> jobs.insert(job));
    }

    private MvcTestResult get(String path) {
        String token = TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, MemberRole.MANAGER).tokenValue();
        return mvc.get().uri("/api/v1/admin/jobs/" + path).header(HttpHeaders.AUTHORIZATION, "Bearer " + token).exchange();
    }
}
