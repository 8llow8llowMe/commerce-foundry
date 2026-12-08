package com.commercefoundry.domainlayer.migration.application.service.processor;

import static com.commercefoundry.domainlayer.migration.application.port.out.Cafe24ManagedImageStoragePort.KEY_PREFIX;
import static com.commercefoundry.domainlayer.migration.application.port.out.Cafe24ManagedImageStoragePort.isStrongETag;

import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24ManagedImageStoragePort;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24ManagedImageStoragePort.ObjectVersion;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ManagedImageFetchValidator.ValidatedImage;
import java.net.URI;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Objects;

/** #678 D5의 검증 바이트와 관리 객체를 대조하는 준비 단계. 대상 미디어 기준 주소는 신뢰된 호출자가 제공한다. */
final class Cafe24ManagedImageStageProcessor {

    private final Cafe24ManagedImageStoragePort storage;
    private final String mediaBase;

    Cafe24ManagedImageStageProcessor(Cafe24ManagedImageStoragePort storage, URI mediaBase) {
        this.storage = Objects.requireNonNull(storage);
        this.mediaBase = requireMediaBase(mediaBase);
    }

    StagedImage stage(ValidatedImage image) {
        byte[] expected = image.body();
        String contentType = image.format().contentType();
        String key = KEY_PREFIX + sha256(expected) + "." + image.format().extension();
        try {
            var existing = storage.head(key);
            if (existing.isEmpty()) {
                // HEAD가 비어도 다른 호출이 먼저 생성할 수 있으므로 조건부 쓰기만 한다.
                storage.putIfAbsent(key, expected.clone(), contentType);
                existing = storage.head(key);
            }
            ObjectVersion observed = existing.orElseThrow(() -> new Rejected(Reason.STORAGE_UNCONFIRMED));
            if (observed.contentLength() != expected.length || !contentType.equals(observed.contentType())) {
                throw new Rejected(Reason.CONTENT_MISMATCH);
            }
            if (!isStrongETag(observed.eTag())) {
                throw new Rejected(Reason.STORAGE_UNCONFIRMED);
            }
            byte[] stored = storage.read(key, expected.length, observed.eTag());
            if (!Arrays.equals(stored, expected)) {
                throw new Rejected(Reason.CONTENT_MISMATCH);
            }
            if (storage.head(key).filter(observed::equals).isEmpty()) {
                throw new Rejected(Reason.STORAGE_UNCONFIRMED);
            }
            return new StagedImage(key, mediaBase + "/" + key);
        } catch (Rejected rejection) {
            throw rejection;
        } catch (RuntimeException failure) {
            // 주소, 스토리지 오류의 원인 메시지 및 원본 데이터를 상위에 넘기지 않는다.
            throw new Rejected(Reason.STORAGE_UNCONFIRMED);
        }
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

    /** 보관 대조 결과. 상품별 매핑 승인이나 공개 CDN 읽기 성공의 증거로 쓰지 않는다. */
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
