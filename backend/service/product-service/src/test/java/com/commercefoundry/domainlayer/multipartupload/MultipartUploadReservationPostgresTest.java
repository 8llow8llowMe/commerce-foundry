package com.commercefoundry.domainlayer.multipartupload;

import static com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadErrorCode.QUOTA;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadException;
import com.commercefoundry.domainlayer.multipartupload.application.port.out.MultipartUploadSessionPort;
import com.commercefoundry.domainlayer.multipartupload.application.service.processor.MultipartUploadSessionProcessor;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.time.Duration;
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
    "multipart-upload.environment-max-bytes=2147483648"
})
@ActiveProfiles("test")
@EnabledWithDockerOrOnCi
@Testcontainers
class MultipartUploadReservationPostgresTest {

    private static final long OWNER_LIMIT = 1073741824L;

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/product-schema.sql");

    @Autowired
    private MultipartUploadSessionProcessor sessions;

    @Autowired
    private MultipartUploadSessionPort storage;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void seedQuota() {
        jdbc.update("delete from product.multipart_upload_session");
        jdbc.update("insert into product.multipart_upload_quota (id) values (1) on conflict (id) do nothing");
    }

    @Test
    void concurrentRequestsCannotBothReserveTheSameEnvironmentCapacity() throws Exception {
        insertCompleted(OWNER_LIMIT, "READY", null);
        assertOnlyOneConcurrentReservation(2);
        assertThat(storage.environmentReservedBytes()).isEqualTo(2 * OWNER_LIMIT);
    }

    @Test
    void concurrentRequestsFromOneOwnerCannotBothReserveTheSameActiveCapacity() throws Exception {
        assertOnlyOneConcurrentReservation(1);
        assertThat(storage.ownerActiveBytes(1)).isEqualTo(OWNER_LIMIT);
        assertThat(storage.environmentReservedBytes()).isEqualTo(OWNER_LIMIT);
    }

    @Test
    void completedUploadsFreeOwnerCapacityWhileStillCountingTowardEnvironmentCapacity() {
        insertCompleted(OWNER_LIMIT / 2, "READY", null);
        insertCompleted(OWNER_LIMIT / 2, "REJECTED", null);
        assertThat(storage.ownerActiveBytes(1)).isZero();
        assertThat(storage.environmentReservedBytes()).isEqualTo(OWNER_LIMIT);

        var next = sessions.tryReserve(1, UUID.randomUUID(), "video/mp4", OWNER_LIMIT, OWNER_LIMIT, false).orElseThrow();
        assertThat(next.created()).isTrue();
        assertThat(storage.ownerActiveBytes(1)).isEqualTo(OWNER_LIMIT);
        assertThat(storage.environmentReservedBytes()).isEqualTo(2 * OWNER_LIMIT);
        assertThatThrownBy(() -> sessions.tryReserve(2, UUID.randomUUID(), "image/png", 1, OWNER_LIMIT, false))
            .isInstanceOfSatisfying(MultipartUploadException.class, exception -> assertThat(exception.getErrorCode()).isEqualTo(QUOTA));
    }

    private void assertOnlyOneConcurrentReservation(long secondOwner) throws Exception {
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = pool.submit(reserve(1, ready, start));
            var second = pool.submit(reserve(secondOwner, ready, start));
            boolean workersReady = ready.await(5, TimeUnit.SECONDS);
            start.countDown();
            assertThat(workersReady).isTrue();
            assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                .containsExactlyInAnyOrder("CREATING", "MULTIPART_UPLOAD_005");
        }
    }

    @Test
    void sameIdempotencyKeyKeepsReservationAndObservesTerminalState() {
        UUID key = UUID.randomUUID();
        var first = sessions.tryReserve(1, key, "video/mp4", 1073741824L, 1073741824L, false).orElseThrow().session();
        sessions.created(first.getId(), first.getLeaseToken(), "storage-upload-id");
        var canceling = sessions.cancel(1, first.getId());
        sessions.cleaned(canceling.getId(), canceling.getLeaseToken());

        var replay = sessions.tryReserve(1, key, "video/mp4", 1073741824L, 1073741824L, false).orElseThrow();
        assertThat(replay.created()).isFalse();
        assertThat(replay.session().getId()).isEqualTo(first.getId());
        assertThat(replay.session().getStatus().name()).isEqualTo("CANCELED");
        assertThat(sessions.cleanupCandidates(1)).isEmpty();
        assertThat(storage.ownerActiveBytes(1)).isZero();
        assertThat(storage.environmentReservedBytes()).isZero();
        assertThat(sessions.tryReserve(2, UUID.randomUUID(), "video/mp4", 1073741824L, 1073741824L, false).orElseThrow().created()).isTrue();
    }

    @Test
    void terminalQuarantineReleaseRetainsApprovalAndItsShareOfEnvironmentCapacity() {
        var legacy = insertCompleted(11, "READY", null);
        var approved = insertCompleted(13, "READY", 48);
        var held = insertCompleted(17, "REJECTED", 36);
        var rejected = insertCompleted(19, "REJECTED", 180);
        var readyRetention = Duration.ofDays(1);
        var rejectedRetention = Duration.ofDays(7);
        assertThat(storage.ownerActiveBytes(1)).isZero();
        assertThat(storage.environmentReservedBytes()).isEqualTo(60);

        var claimedRejection = sessions.claimQuarantineRelease(readyRetention, rejectedRetention).orElseThrow();
        assertThat(claimedRejection.getId()).isEqualTo(rejected);
        var claimedApproval = sessions.claimQuarantineRelease(readyRetention, rejectedRetention).orElseThrow();
        assertThat(claimedApproval.getId()).isEqualTo(approved);
        assertThat(sessions.claimQuarantineRelease(readyRetention, rejectedRetention)).isEmpty();
        assertThatThrownBy(() -> sessions.finishQuarantineRelease(approved, claimedRejection.getLeaseToken()))
            .isInstanceOf(MultipartUploadException.class);
        assertThat(storage.environmentReservedBytes()).isEqualTo(60);

        sessions.finishQuarantineRelease(rejected, claimedRejection.getLeaseToken());
        sessions.finishQuarantineRelease(approved, claimedApproval.getLeaseToken());

        assertThat(storage.ownerActiveBytes(1)).isZero();
        assertThat(storage.environmentReservedBytes()).isEqualTo(41);
        var approval = storage.find(approved, 1).orElseThrow();
        assertThat(approval.getApprovedEtag()).isEqualTo("approved-etag");
        assertThat(approval.getScanResultFingerprint()).isEqualTo("scan-result");
        assertThat(approval.getScanRequestEventId()).isNotNull();
        assertThat(approval.getQuarantineReleasedAt()).isNotNull();
        assertThat(storage.find(legacy, 1).orElseThrow().getQuarantineReleasedAt()).isNull();
        assertThat(storage.find(held, 1).orElseThrow().getQuarantineReleasedAt()).isNull();
    }

    @Test
    void aCrashedWorkerKeepsQuotaUntilTheNextLeaseConfirmsRelease() {
        var rejected = insertCompleted(19, "REJECTED", 180);
        var readyRetention = Duration.ofDays(1);
        var rejectedRetention = Duration.ofDays(7);
        var first = sessions.claimQuarantineRelease(readyRetention, rejectedRetention).orElseThrow();
        assertThat(sessions.claimQuarantineRelease(readyRetention, rejectedRetention)).isEmpty();
        assertThat(storage.environmentReservedBytes()).isEqualTo(19);

        jdbc.update("update product.multipart_upload_session set lease_until = current_timestamp - interval '1 second' where id = ?", rejected);
        var retry = sessions.claimQuarantineRelease(readyRetention, rejectedRetention).orElseThrow();
        assertThat(retry.getLeaseToken()).isNotEqualTo(first.getLeaseToken());
        assertThatThrownBy(() -> sessions.finishQuarantineRelease(rejected, first.getLeaseToken())).isInstanceOf(MultipartUploadException.class);
        sessions.finishQuarantineRelease(rejected, retry.getLeaseToken());
        assertThat(storage.environmentReservedBytes()).isZero();
    }

    @Test
    void olderVersionedOriginalDoesNotOccupyTheSingleLegacyReleaseSlot() {
        var versioned = insertCompleted(23, "REJECTED", 210);
        var legacy = insertCompleted(19, "REJECTED", 180);
        jdbc.update("""
            update product.multipart_upload_session
            set versioned_source_required = true, source_version_id = ?, source_etag = 'source-etag'
            where id = ?
            """, UUID.randomUUID(), versioned);

        var claimed = sessions.claimQuarantineRelease(Duration.ofDays(1), Duration.ofDays(7)).orElseThrow();
        assertThat(claimed.getId()).isEqualTo(legacy);
        sessions.finishQuarantineRelease(legacy, claimed.getLeaseToken());

        assertThat(sessions.claimQuarantineRelease(Duration.ofDays(1), Duration.ofDays(7))).isEmpty();
        assertThat(storage.find(versioned, 1).orElseThrow().getQuarantineReleasedAt()).isNull();
        assertThat(storage.ownerActiveBytes(1)).isZero();
        assertThat(storage.environmentReservedBytes()).isEqualTo(23L);
    }

    @Test
    void unknownVersionedCreationDoesNotOccupyCleanupSlotsOrReturnItsQuota() {
        UUID unknown = insertExpired("CREATING", true, null, false, null, 6);
        UUID blank = insertExpired("CANCELING", true, " ", false, null, 5);
        UUID unconfirmedCompletion = insertExpired("COMPLETING", true, "known-1", true, null, 4);
        UUID known = insertExpired("UPLOADING", true, "known-2", false, null, 3);
        UUID provenCompletion = insertExpired("COMPLETING", true, "known-3", true, UUID.randomUUID(), 2);
        UUID legacy = insertExpired("CREATING", false, null, false, null, 1);

        assertThat(sessions.cleanupCandidates(3)).containsExactly(known, provenCompletion, legacy);
        assertThat(sessions.claimExpired(unknown)).isEmpty();
        assertThat(sessions.claimExpired(blank)).isEmpty();
        assertThat(sessions.claimExpired(unconfirmedCompletion)).isEmpty();
        assertThat(storage.ownerActiveBytes(1)).isEqualTo(72);
        assertThat(storage.environmentReservedBytes()).isEqualTo(72);
        assertThat(storage.ownerActiveSessions(1)).isEqualTo(6);
    }

    private UUID insertExpired(String status, boolean versioned, String uploadId, boolean completionAttempted, UUID versionId, int hoursAgo) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
            insert into product.multipart_upload_session
            (id, completion_attempted, content_length, content_type, expires_at, idempotency_key, owner_id, part_size,
                pinned_parts, status, upload_id, versioned_source_required, source_version_id, source_etag)
            values (?, ?, 12, 'image/png', current_timestamp - cast(? as integer) * interval '1 hour', ?, 1, 12,
                '', ?, ?, ?, ?, ?)
            """, id, completionAttempted, hoursAgo, UUID.randomUUID(), status, uploadId, versioned, versionId,
            versionId == null ? null : "source-etag");
        return id;
    }

    private UUID insertCompleted(long bytes, String verdict, Integer hoursAgo) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
            insert into product.multipart_upload_session
            (id, approved_etag, completion_attempted, content_length, content_type, expires_at, idempotency_key, owner_id,
                part_size, pinned_parts, scan_request_event_id, scan_result_fingerprint, scan_status, scan_finalized_at, status)
            values (?, ?, true, ?, 'image/png', current_timestamp, ?, 1,
                ?, '', ?, 'scan-result', ?, current_timestamp - cast(? as integer) * interval '1 hour', 'UPLOADED')
            """, id, "READY".equals(verdict) ? "approved-etag" : null, bytes, UUID.randomUUID(), bytes, UUID.randomUUID(), verdict, hoursAgo);
        return id;
    }

    private Callable<String> reserve(long owner, CountDownLatch ready, CountDownLatch start) {
        return () -> {
            ready.countDown();
            if (!start.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("동시 예약 시작 대기가 만료됐습니다.");
            }
            try {
                return sessions.tryReserve(owner, UUID.randomUUID(), "video/mp4", OWNER_LIMIT, OWNER_LIMIT, false)
                    .orElseThrow().session().getStatus().name();
            } catch (MultipartUploadException exception) {
                return exception.getErrorCode().getCode();
            }
        };
    }
}
