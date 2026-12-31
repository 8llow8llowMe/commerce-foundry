package com.commercefoundry.domainlayer.multipartupload.application.service.processor;

import static com.commercefoundry.domainlayer.multipartupload.application.command.MultipartUploadPartCommand.MAX_ETAG_LENGTH;
import static com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadErrorCode.CHECKSUM;
import static com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadErrorCode.DISABLED;
import static com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadErrorCode.IDEMPOTENCY_KEY;
import static com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadErrorCode.MEDIA_TYPE;
import static com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadErrorCode.PARTS_MISMATCH;
import static com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadErrorCode.SIZE;
import static com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadErrorCode.STATE;
import static com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadErrorCode.STORAGE;
import static com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadStatus.CANCELING;
import static com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadStatus.CREATING;
import static com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadStatus.UPLOADED;
import static com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadStatus.UPLOADING;

import com.commercefoundry.domainlayer.multipartupload.application.command.MultipartUploadPartCommand;
import com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadException;
import com.commercefoundry.domainlayer.multipartupload.application.model.MultipartUploadInfo;
import com.commercefoundry.domainlayer.multipartupload.application.port.out.MultipartUploadStoragePort;
import com.commercefoundry.domainlayer.multipartupload.application.port.out.MultipartUploadStoragePort.Part;
import com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadSession;
import com.commercefoundry.global.properties.MultipartUploadProperties;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class MultipartUploadProcessor {
    private static final Set<String> IMAGE_TYPES = Set.of("image/jpeg", "image/png", "image/webp");
    private static final String VIDEO_TYPE = "video/mp4";
    private static final int MAX_ABORTS_PER_OPERATION = 3;
    private static final int CLEANUP_BATCH = 3;

    private final MultipartUploadSessionProcessor transactions;
    private final MultipartUploadStoragePort storage;
    private final MultipartUploadProperties properties;
    private final Clock clock;

    public Creation create(long owner, String key, String contentType, long contentLength) {
        requireIssuing();
        if (!IMAGE_TYPES.contains(contentType) && !VIDEO_TYPE.equals(contentType)) {
            throw new MultipartUploadException(MEDIA_TYPE);
        }
        if (contentLength < 1) {
            throw new MultipartUploadException(SIZE);
        }
        long maximumBytes = VIDEO_TYPE.equals(contentType) ? properties.videoMaxBytes() : properties.imageMaxBytes();
        var reservation = reserve(owner, parseIdempotencyKey(key), contentType, contentLength, maximumBytes);
        var session = reservation.session();
        if (session.getStatus() != CREATING) {
            return new Creation(MultipartUploadInfo.from(session), false);
        }

        UUID token = session.getLeaseToken();
        String uploadId = findOrCreateUpload(reservation, contentType);
        var created = transactions.created(session.getId(), token, uploadId);
        return new Creation(MultipartUploadInfo.from(created), reservation.created());
    }

    private MultipartUploadSessionProcessor.Operation reserve(
        long owner, UUID idempotencyKey, String contentType, long contentLength, long maximumBytes
    ) {
        var existing = transactions.tryReserve(owner, idempotencyKey, contentType, contentLength, maximumBytes, false);
        if (existing.isPresent()) {
            return existing.get();
        }

        // 새 v2 예약만 트랜잭션 밖에서 버저닝을 확인한다. 예약 잠금을 다시 잡아 멱등 키와 quota를 대조한다.
        boolean versioningVerified;
        try {
            versioningVerified = properties.scanRequestEnabled() && storage.isBucketVersioningEnabled();
        } catch (MultipartUploadException exception) {
            if (exception.getErrorCode() != STORAGE) {
                throw exception;
            }
            return transactions.tryReserve(owner, idempotencyKey, contentType, contentLength, maximumBytes, false)
                .orElseThrow(() -> exception);
        }
        return transactions.tryReserve(owner, idempotencyKey, contentType, contentLength, maximumBytes, versioningVerified)
            .orElseThrow(() -> new MultipartUploadException(STORAGE));
    }

    private String findOrCreateUpload(MultipartUploadSessionProcessor.Operation reservation, String contentType) {
        var session = reservation.session();
        if (session.isVersionedSourceRequired() && reservation.created()) {
            // 새 UUID 키의 첫 예약만 Create를 보낸다. 응답이 늦어져도 같은 키로 다시 생성하지 않는다.
            renewLease(session);
            return storage.create(session.objectKey(), contentType);
        }

        List<String> existing = storage.findUploads(session.objectKey());
        if (session.isVersionedSourceRequired()) {
            if (existing.size() != 1 || existing.getFirst().isBlank()) {
                throw new MultipartUploadException(STORAGE);
            }
        } else if (existing.size() > 1) {
            abortUploads(session, existing);
            // 이 lease 안에서 다시 생성하지 않는다. 다음 요청은 정확한 키로 잔여 업로드를 재조회한다.
            throw new MultipartUploadException(STORAGE);
        }
        renewLease(session);
        return existing.isEmpty() ? storage.create(session.objectKey(), contentType) : existing.getFirst();
    }

    public MultipartUploadInfo get(long owner, UUID sessionId) {
        requireEnabled();
        return MultipartUploadInfo.from(transactions.find(owner, sessionId));
    }

    public List<MultipartUploadInfo.UploadedPart> uploadedParts(long owner, UUID sessionId) {
        requireEnabled();
        var session = transactions.find(owner, sessionId);
        requireResumable(session);

        List<Part> stored;
        try {
            stored = storage.listParts(session.objectKey(), session.getUploadId());
        } catch (MultipartUploadException exception) {
            if (exception.getErrorCode() == STORAGE) {
                // 완료·취소와 경합해 저장소의 업로드가 제거됐다면 현재 세션 상태 오류를 우선한다.
                requireResumable(transactions.find(owner, sessionId));
            }
            throw exception;
        }

        var current = transactions.find(owner, sessionId);
        requireResumable(current);
        return stored.stream()
            .filter(part -> isReusable(current, part))
            .sorted(Comparator.comparingInt(Part::number))
            .map(part -> new MultipartUploadInfo.UploadedPart(part.number(), part.size(), part.etag(), part.checksumSha256()))
            .toList();
    }

    private void requireResumable(MultipartUploadSession session) {
        if (session.getStatus() != UPLOADING || session.expired(clock.instant())) {
            throw new MultipartUploadException(STATE);
        }
    }

    public MultipartUploadInfo.PartTicket issuePart(long owner, UUID sessionId, int number, String checksum) {
        requireIssuing();
        validateChecksum(checksum);
        var session = transactions.issuePart(owner, sessionId, number, checksum);
        Duration remaining = Duration.between(clock.instant(), session.getExpiresAt()).minusSeconds(2);
        if (remaining.isNegative() || remaining.isZero()) {
            throw new MultipartUploadException(STATE);
        }
        Duration ttl = properties.urlTtl().compareTo(remaining) < 0 ? properties.urlTtl() : remaining;
        long length = session.partLength(number);
        var ticket = storage.presignPart(session.objectKey(), session.getUploadId(), number, length, checksum, ttl);
        if (ticket.expiresAt().isAfter(session.getExpiresAt())) {
            throw new MultipartUploadException(STATE);
        }
        return new MultipartUploadInfo.PartTicket(number, length, ticket.method(), ticket.uploadUrl(), ticket.headers(), ticket.expiresAt());
    }

    public MultipartUploadInfo complete(long owner, UUID sessionId, List<MultipartUploadPartCommand> submitted) {
        requireEnabled();
        var session = transactions.claimCompletion(owner, sessionId);
        if (session.getStatus() == UPLOADED) {
            return MultipartUploadInfo.from(session);
        }
        // 버전 세션은 저장된 조립 근거가 있을 때만 원본을 조회하여 복구한다.
        if (session.isCompletionAttempted() && (!session.isVersionedSourceRequired() || session.getSourceVersionId() != null)
            && verifiedHead(session)) {
            return markUploaded(session);
        }
        if (session.getSourceVersionId() != null) {
            throw new MultipartUploadException(STORAGE);
        }
        List<Part> stored = storage.listParts(session.objectKey(), session.getUploadId());
        if (!matches(session, submitted, stored)) {
            transactions.rejectedParts(sessionId, session.getLeaseToken());
            throw new MultipartUploadException(PARTS_MISMATCH);
        }
        transactions.beforeCompletion(sessionId, session.getLeaseToken());
        var completion = storage.complete(session.objectKey(), session.getUploadId(), stored);
        if (session.isVersionedSourceRequired()) {
            if (completion == null) {
                throw new MultipartUploadException(STORAGE);
            }
            UUID versionId = requireSourceVersion(completion.versionId());
            if (completion.etag() == null || completion.etag().isBlank() || completion.etag().length() > 1024) {
                throw new MultipartUploadException(STORAGE);
            }
            session = transactions.bindSourceVersion(sessionId, session.getLeaseToken(), versionId, completion.etag());
        }
        if (!verifiedHead(session)) {
            throw new MultipartUploadException(STORAGE);
        }
        return markUploaded(session);
    }

    public MultipartUploadInfo cancel(long owner, UUID sessionId) {
        requireEnabled();
        var session = transactions.cancel(owner, sessionId);
        return session.getStatus() == CANCELING ? cleanup(session) : MultipartUploadInfo.from(session);
    }

    public void cleanupExpired() {
        if (!properties.enabled()) {
            return;
        }
        for (UUID sessionId : transactions.cleanupCandidates(CLEANUP_BATCH)) {
            try {
                transactions.claimExpired(sessionId).ifPresent(this::cleanup);
            } catch (RuntimeException exception) {
                log.warn("멀티파트 업로드 정리 실패 sessionId={} errorType={}", sessionId, exception.getClass().getSimpleName());
            }
        }
    }

    private MultipartUploadInfo cleanup(MultipartUploadSession session) {
        if (session.isVersionedSourceRequired() && session.isCompletionAttempted()) {
            if (session.getSourceVersionId() != null && verifiedHead(session)) {
                return markUploaded(session);
            }
            throw new MultipartUploadException(STORAGE);
        }
        if (session.isCompletionAttempted() && verifiedHead(session)) {
            return markUploaded(session);
        }

        List<String> uploads = storage.findUploads(session.objectKey());
        if (session.isVersionedSourceRequired()) {
            // v2 세션에 기록된 ID만 중단한다. 다른 ID가 남으면 조회 결과에 따라 정산을 보류한다.
            String uploadId = session.getUploadId();
            uploads = uploads.contains(uploadId) ? List.of(uploadId) : List.of();
        }
        abortUploads(session, uploads);
        if (!storage.findUploads(session.objectKey()).isEmpty()) {
            throw new MultipartUploadException(STORAGE);
        }
        if (session.isCompletionAttempted() && verifiedHead(session)) {
            return markUploaded(session);
        }
        return MultipartUploadInfo.from(transactions.cleaned(session.getId(), session.getLeaseToken()));
    }

    private void abortUploads(MultipartUploadSession session, List<String> uploads) {
        for (String uploadId : uploads.subList(0, Math.min(uploads.size(), MAX_ABORTS_PER_OPERATION))) {
            renewLease(session);
            storage.abort(session.objectKey(), uploadId);
        }
    }

    private boolean verifiedHead(MultipartUploadSession session) {
        UUID versionId = session.getSourceVersionId();
        if (session.isVersionedSourceRequired() && (versionId == null || session.getSourceEtag() == null)) {
            throw new MultipartUploadException(STORAGE);
        }
        var candidate = versionId == null ? storage.head(session.objectKey()) : storage.head(session.objectKey(), versionId.toString());
        if (candidate.isEmpty()) {
            return false;
        }
        var head = candidate.get();
        if (head.size() != session.getContentLength() || !session.getContentType().equals(head.contentType())
            || (versionId != null && (!versionId.toString().equals(head.versionId()) || !session.getSourceEtag().equals(head.etag())))) {
            // 조회가 되더라도 선언과 다른 객체는 공개하거나 quota에서 제외하지 않는다.
            throw new MultipartUploadException(STORAGE);
        }
        return true;
    }

    private static UUID requireSourceVersion(String raw) {
        if (raw != null && raw.length() == 36) {
            try {
                UUID version = UUID.fromString(raw);
                if (version.toString().equals(raw)) {
                    return version;
                }
            } catch (IllegalArgumentException exception) {
                // 원격 응답은 오류 정보에 포함하지 않는다.
            }
        }
        throw new MultipartUploadException(STORAGE);
    }

    private MultipartUploadInfo markUploaded(MultipartUploadSession session) {
        return MultipartUploadInfo.from(transactions.uploaded(session.getId(), session.getLeaseToken()));
    }

    private void renewLease(MultipartUploadSession session) {
        transactions.renewBeforeMutation(session.getId(), session.getLeaseToken());
    }

    private void requireEnabled() {
        if (!properties.enabled()) {
            throw new MultipartUploadException(DISABLED);
        }
    }

    private void requireIssuing() {
        requireEnabled();
        if (!properties.issueEnabled()) {
            throw new MultipartUploadException(DISABLED);
        }
    }

    private static UUID parseIdempotencyKey(String key) {
        if (key == null || key.length() != 36) {
            throw new MultipartUploadException(IDEMPOTENCY_KEY);
        }
        try {
            return UUID.fromString(key);
        } catch (IllegalArgumentException exception) {
            throw new MultipartUploadException(IDEMPOTENCY_KEY);
        }
    }

    private static void validateChecksum(String checksum) {
        if (checksum == null || checksum.length() != 44) {
            throw new MultipartUploadException(CHECKSUM);
        }
        try {
            byte[] bytes = Base64.getDecoder().decode(checksum);
            if (bytes.length != 32 || !Base64.getEncoder().encodeToString(bytes).equals(checksum)) {
                throw new MultipartUploadException(CHECKSUM);
            }
        } catch (IllegalArgumentException exception) {
            throw new MultipartUploadException(CHECKSUM);
        }
    }

    private static boolean matches(MultipartUploadSession session, List<MultipartUploadPartCommand> submitted, List<Part> stored) {
        int count = session.partCount();
        if (submitted.size() != count || stored.size() != count) {
            return false;
        }
        var etags = new HashMap<Integer, String>();
        for (var part : submitted) {
            if (etags.putIfAbsent(part.partNumber(), normalizeEtag(part.etag())) != null) {
                return false;
            }
        }
        for (int index = 0; index < count; index++) {
            int number = index + 1;
            Part part = stored.get(index);
            String expectedEtag = etags.get(number);
            if (part.number() != number || !matchesPinnedPart(session, part)
                || expectedEtag == null || expectedEtag.isBlank() || !expectedEtag.equals(normalizeEtag(part.etag()))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isReusable(MultipartUploadSession session, Part part) {
        String etag = normalizeEtag(part.etag());
        return part.number() >= 1 && part.number() <= session.partCount() && matchesPinnedPart(session, part)
            && etag != null && !etag.isBlank() && part.etag().length() <= MAX_ETAG_LENGTH;
    }

    private static boolean matchesPinnedPart(MultipartUploadSession session, Part part) {
        String checksum = session.pinnedPart(part.number()).checksum();
        return part.size() == session.partLength(part.number()) && checksum != null && checksum.equals(part.checksumSha256());
    }

    private static String normalizeEtag(String etag) {
        if (etag != null && etag.length() > 1 && etag.startsWith("\"") && etag.endsWith("\"")) {
            return etag.substring(1, etag.length() - 1);
        }
        return etag;
    }

    public record Creation(MultipartUploadInfo info, boolean created) {
    }
}
