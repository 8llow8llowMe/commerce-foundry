package com.commercefoundry.domainlayer.multipartupload;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadException;
import com.commercefoundry.domainlayer.multipartupload.application.service.processor.MultipartUploadSessionProcessor;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootTest(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "multipart-upload.owner-max-bytes=1073741824",
    "multipart-upload.environment-max-bytes=1073741824"
})
@ActiveProfiles("test")
@EnabledWithDockerOrOnCi
@Testcontainers
class MultipartUploadReservationPostgresTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/product-schema.sql");

    @Autowired
    private MultipartUploadSessionProcessor sessions;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void seedQuota() {
        jdbc.update("delete from product.multipart_upload_session");
        jdbc.update("insert into product.multipart_upload_quota (id) values (1) on conflict (id) do nothing");
    }

    @Test
    void concurrentRequestsCannotBothReserveTheSameEnvironmentCapacity() throws Exception {
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = pool.submit(reserve(1, ready, start));
            var second = pool.submit(reserve(2, ready, start));
            boolean workersReady = ready.await(5, TimeUnit.SECONDS);
            start.countDown();
            assertThat(workersReady).isTrue();
            assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                .containsExactlyInAnyOrder("CREATING", "MULTIPART_UPLOAD_005");
        }
        assertThat(jdbc.queryForObject("select sum(content_length) from product.multipart_upload_session", Long.class)).isEqualTo(1073741824L);
    }

    @Test
    void sameIdempotencyKeyKeepsReservationAndObservesTerminalState() {
        UUID key = UUID.randomUUID();
        var first = sessions.reserve(1, key, "video/mp4", 1073741824L, 1073741824L).session();
        sessions.created(first.getId(), first.getLeaseToken(), "storage-upload-id");
        var canceling = sessions.cancel(1, first.getId());
        sessions.cleaned(canceling.getId(), canceling.getLeaseToken());

        var replay = sessions.reserve(1, key, "video/mp4", 1073741824L, 1073741824L);
        assertThat(replay.created()).isFalse();
        assertThat(replay.session().getId()).isEqualTo(first.getId());
        assertThat(replay.session().getStatus().name()).isEqualTo("CANCELED");
        assertThat(sessions.cleanupCandidates(1)).isEmpty();
        assertThat(sessions.reserve(2, UUID.randomUUID(), "video/mp4", 1073741824L, 1073741824L).created()).isTrue();
    }

    private Callable<String> reserve(long owner, CountDownLatch ready, CountDownLatch start) {
        return () -> {
            ready.countDown();
            if (!start.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("동시 예약 시작 대기가 만료됐습니다.");
            }
            try {
                return sessions.reserve(owner, UUID.randomUUID(), "video/mp4", 1073741824L, 1073741824L).session().getStatus().name();
            } catch (MultipartUploadException exception) {
                return exception.getErrorCode().getCode();
            }
        };
    }
}
