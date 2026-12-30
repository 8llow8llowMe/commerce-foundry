package com.commercefoundry.domainlayer.migration.application.port.out;

import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24ManagedImageStoragePort.ObjectVersion;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * #678 D5 사람이 확인하기 전의 이미지를 두는 비공개 준비 위치. 키는 {@code cafe24-detail-image-staging/{취득 작업 아이디}/{SHA-256}.{확장자}} 다.
 *
 * <p>읽고 쓰는 메서드의 계약은 {@link Cafe24ManagedImageStoragePort} 와 같다. 두 위치를 바꿔 끼우면 컴파일되지 않도록 상속 관계를 두지 않는다.
 * 지우는 기능은 없다. 객체는 버킷의 수명 규칙이 지운다.
 */
public interface Cafe24StagedImageStoragePort {

    String KEY_PREFIX = "cafe24-detail-image-staging/";
    /** 확인 주소의 유효 시간 상한. 주소를 가진 사람은 누구나 이 시간 동안 이미지를 볼 수 있다. */
    Duration MAX_VIEW_TTL = Duration.ofSeconds(60);

    /** 확정된 부재만 empty 다. 접근 거절이나 판정할 수 없는 응답은 예외다. */
    Optional<ObjectVersion> head(String key);

    /** 한 키에 최초 한 번만 저장한다. 정상 반환은 생성 또는 이미 존재함을 뜻한다. */
    void putIfAbsent(String key, byte[] body, String contentType);

    /** HEAD 에서 본 ETag 가 일치할 때만 최대 maxBytes 까지 전체 객체를 읽는다. */
    byte[] read(String key, int maxBytes, String expectedETag);

    /**
     * 비공개 원본을 브라우저에서 바로 여는 짧은 서명 주소를 만든다. 저장소를 부르지 않으므로 객체가 있는지는 확인하지 않는다.
     *
     * @param contentType 키의 확장자와 맞는 이미지 MIME. 응답 헤더로 고정한다
     * @param ttl 1초 이상 {@link #MAX_VIEW_TTL} 이하의 정수 초
     */
    SignedView signView(String key, String contentType, Duration ttl);

    /**
     * 주소 자체가 접근 권한이다. 로그 · 예외 · 감사에 남기지 않는다.
     *
     * @param expiresAt 저장소가 주소를 더 받지 않는 시각
     */
    record SignedView(String url, Instant expiresAt) {

        @Override
        public String toString() {
            return "SignedView[redacted]";
        }
    }
}
