package com.commercefoundry.domainlayer.migration.application.service.processor;

import static com.commercefoundry.domainlayer.migration.application.port.out.Cafe24ManagedImageStoragePort.KEY_PREFIX;
import static com.commercefoundry.domainlayer.migration.application.port.out.Cafe24ManagedImageStoragePort.MAX_IMAGE_BYTES;
import static com.commercefoundry.domainlayer.migration.application.port.out.Cafe24ManagedImageStoragePort.isStrongETag;

import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24ManagedImageStoragePort;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24ManagedImageStoragePort.ObjectVersion;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24StagedImageStoragePort;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ManagedImageFetchValidator.ValidatedImage;
import com.commercefoundry.storage.image.ImageFormat;
import java.net.URI;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * #678 D5의 검증 바이트와 저장 객체를 대조하는 준비 단계. 대상 미디어 기준 주소는 신뢰된 호출자가 제공한다.
 *
 * <p>저장 위치는 공개 키 또는 비공개 준비 위치({@link #staging}) 중 하나다. 어느 쪽이든 받고 돌려주는 키는 공개 관리 키의 이름이다.
 */
final class Cafe24ManagedImageStageProcessor {

    private final Location storage;
    private final String mediaBase;

    Cafe24ManagedImageStageProcessor(Cafe24ManagedImageStoragePort storage, URI mediaBase) {
        this.storage = new PublishedLocation(storage);
        this.mediaBase = requireMediaBase(mediaBase);
    }

    private Cafe24ManagedImageStageProcessor(StagingLocation location) {
        this.storage = location;
        this.mediaBase = null;
    }

    /** 취득 작업마다 따로 쓰는 비공개 위치에 준비한다. 공개 주소가 없으므로 {@link StagedImage#publicUrl()} 은 null 이다. */
    static Cafe24ManagedImageStageProcessor staging(Cafe24StagedImageStoragePort storage, long transferJobId) {
        return new Cafe24ManagedImageStageProcessor(new StagingLocation(storage, transferJobId));
    }

    /**
     * 공개 관리 키의 이름에 맞는 그 취득 작업의 비공개 키. 저장 · 대조와 운영자 확인 주소가 같은 객체를 가리키도록 이 규칙은 여기에만 둔다.
     *
     * @param storageKey 공개 관리 키의 이름({@code products/migrated/…})
     */
    static String stagedKey(long transferJobId, String storageKey) {
        if (!storageKey.startsWith(KEY_PREFIX)) {
            throw new IllegalArgumentException("D5 관리 키 형식이 올바르지 않습니다.");
        }
        return Cafe24StagedImageStoragePort.KEY_PREFIX + transferJobId + "/" + storageKey.substring(KEY_PREFIX.length());
    }

    StagedImage stage(ValidatedImage image) {
        return stage(image.body(), image.format());
    }

    /** @param verifiedBody 형식과 크기를 이미 확인한 전체 바이트 */
    StagedImage stage(byte[] verifiedBody, ImageFormat format) {
        String contentType = format.contentType();
        String key = keyOf(verifiedBody, format);
        return guarded(() -> {
            var existing = storage.head(key);
            if (existing.isEmpty()) {
                // HEAD가 비어도 다른 호출이 먼저 생성할 수 있으므로 조건부 쓰기만 한다.
                storage.putIfAbsent(key, verifiedBody.clone(), contentType);
                existing = storage.head(key);
            }
            ObjectVersion observed = existing.orElseThrow(() -> new Rejected(Reason.STORAGE_UNCONFIRMED));
            if (observed.contentLength() != verifiedBody.length) {
                throw new Rejected(Reason.CONTENT_MISMATCH);
            }
            if (!Arrays.equals(readPinned(key, contentType, observed), verifiedBody)) {
                throw new Rejected(Reason.CONTENT_MISMATCH);
            }
            requireUnchanged(key, observed);
            return new StagedImage(key, mediaBase == null ? null : mediaBase + "/" + key);
        });
    }

    /** 객체가 있는지만 본다. 내용은 대조하지 않는다. 판정할 수 없으면 {@link Reason#STORAGE_UNCONFIRMED} 로 거절한다. */
    boolean exists(String storageKey) {
        return guarded(() -> storage.head(storageKey).isPresent());
    }

    /** 저장된 전체 바이트가 키 이름의 SHA-256 · 형식과 맞을 때만 돌려준다. 확정된 부재만 empty 다. */
    Optional<VerifiedObject> readVerified(String storageKey) {
        return guarded(() -> {
            var existing = storage.head(storageKey);
            if (existing.isEmpty()) {
                return Optional.empty();
            }
            ObjectVersion observed = existing.get();
            ImageFormat format = ImageFormat.ofContentType(observed.contentType()).orElseThrow(() -> new Rejected(Reason.CONTENT_MISMATCH));
            byte[] body = readPinned(storageKey, format.contentType(), observed);
            if (!storageKey.equals(keyOf(body, format)) || ImageFormat.detect(body).filter(format::equals).isEmpty()) {
                throw new Rejected(Reason.CONTENT_MISMATCH);
            }
            requireUnchanged(storageKey, observed);
            return Optional.of(new VerifiedObject(body, format));
        });
    }

    private byte[] readPinned(String key, String contentType, ObjectVersion observed) {
        if (!contentType.equals(observed.contentType()) || observed.contentLength() < 1 || observed.contentLength() > MAX_IMAGE_BYTES) {
            throw new Rejected(Reason.CONTENT_MISMATCH);
        }
        if (!isStrongETag(observed.eTag())) {
            throw new Rejected(Reason.STORAGE_UNCONFIRMED);
        }
        return storage.read(key, (int) observed.contentLength(), observed.eTag());
    }

    private void requireUnchanged(String key, ObjectVersion observed) {
        if (storage.head(key).filter(observed::equals).isEmpty()) {
            throw new Rejected(Reason.STORAGE_UNCONFIRMED);
        }
    }

    private static <T> T guarded(Supplier<T> work) {
        try {
            return work.get();
        } catch (Rejected rejection) {
            throw rejection;
        } catch (RuntimeException failure) {
            // 주소, 스토리지 오류의 원인 메시지 및 원본 데이터를 상위에 넘기지 않는다.
            throw new Rejected(Reason.STORAGE_UNCONFIRMED);
        }
    }

    private static String keyOf(byte[] body, ImageFormat format) {
        return KEY_PREFIX + sha256(body) + "." + format.extension();
    }

    private static String requireMediaBase(URI base) {
        if (!isCanonicalMediaBase(base)) {
            throw new IllegalArgumentException("D5 미디어 기준 주소는 정규 HTTPS 주소여야 합니다.");
        }
        String value = base.toString();
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }

    private static boolean isCanonicalMediaBase(URI base) {
        if (base == null || !"https".equalsIgnoreCase(base.getScheme()) || base.getHost() == null
            || base.getRawUserInfo() != null || base.getRawQuery() != null || base.getRawFragment() != null
            || !base.equals(base.normalize()) || !base.toString().equals(base.toASCIIString()) || base.toString().contains("%")) {
            return false;
        }
        int port = base.getPort();
        String authority = port == -1 ? base.getHost() : base.getHost() + ":" + port;
        return port != 0 && port <= 65535 && authority.equals(base.getRawAuthority())
            && Arrays.stream(base.getRawPath().split("/")).noneMatch(segment -> segment.equals(".") || segment.equals(".."));
    }

    private static String sha256(byte[] body) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256을 사용할 수 없습니다.", failure);
        }
    }

    /** 공개 관리 키의 이름으로 부르는 저장 위치. 비공개 위치가 공개 포트 타입이 되지 않게 따로 둔다. */
    private interface Location {

        Optional<ObjectVersion> head(String key);

        void putIfAbsent(String key, byte[] body, String contentType);

        byte[] read(String key, int maxBytes, String expectedETag);
    }

    private record PublishedLocation(Cafe24ManagedImageStoragePort storage) implements Location {

        private PublishedLocation {
            Objects.requireNonNull(storage);
        }

        @Override
        public Optional<ObjectVersion> head(String key) {
            return storage.head(key);
        }

        @Override
        public void putIfAbsent(String key, byte[] body, String contentType) {
            storage.putIfAbsent(key, body, contentType);
        }

        @Override
        public byte[] read(String key, int maxBytes, String expectedETag) {
            return storage.read(key, maxBytes, expectedETag);
        }
    }

    /** 공개 관리 키의 이름을 그 취득 작업의 비공개 키로 옮겨 읽고 쓴다. 비공개 키는 {@link #stagedKey} 로만 만든다. */
    private record StagingLocation(Cafe24StagedImageStoragePort storage, long transferJobId) implements Location {

        private StagingLocation {
            Objects.requireNonNull(storage);
            if (transferJobId < 1) {
                throw new IllegalArgumentException("D5 비공개 준비에는 취득 작업 아이디가 필요합니다.");
            }
        }

        @Override
        public Optional<ObjectVersion> head(String key) {
            return storage.head(stagedKey(transferJobId, key));
        }

        @Override
        public void putIfAbsent(String key, byte[] body, String contentType) {
            storage.putIfAbsent(stagedKey(transferJobId, key), body, contentType);
        }

        @Override
        public byte[] read(String key, int maxBytes, String expectedETag) {
            return storage.read(stagedKey(transferJobId, key), maxBytes, expectedETag);
        }

        @Override
        public String toString() {
            return "StagingLocation[redacted]";
        }
    }

    /** 키 이름과 대조한 저장 객체의 전체 바이트. */
    record VerifiedObject(byte[] body, ImageFormat format) {

        @Override
        public String toString() {
            return "VerifiedObject[redacted]";
        }
    }

    /**
     * 보관 대조 결과. 상품별 매핑 승인이나 공개 CDN 읽기 성공의 증거로 쓰지 않는다.
     *
     * @param storageKey 공개 관리 키의 이름. 비공개 준비에서는 승인하면 놓일 자리이고 아직 객체가 없다
     * @param publicUrl 비공개 준비에서는 null
     */
    record StagedImage(String storageKey, String publicUrl) {

        @Override
        public String toString() {
            return "StagedImage[redacted]";
        }
    }

    enum Reason {
        CONTENT_MISMATCH, STORAGE_UNCONFIRMED
    }

    static final class Rejected extends RuntimeException {

        private final Reason reason;

        private Rejected(Reason reason) {
            super(reason.name());
            this.reason = reason;
        }

        Reason reason() {
            return reason;
        }
    }
}
