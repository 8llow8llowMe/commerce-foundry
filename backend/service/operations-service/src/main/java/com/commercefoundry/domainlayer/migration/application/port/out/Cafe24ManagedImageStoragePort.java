package com.commercefoundry.domainlayer.migration.application.port.out;

import java.util.Optional;

/**
 * #678 D5 전용 쓰기 소유권의 계약. 검증 및 URL 사용 기간에 이 접두어의 기존 객체를 교체하거나 삭제하는 작성자가 없어야 한다.
 * HEAD는 승인된 대상에서 없는 키만 empty로 돌려주며 접근 거절을 없다고 취급하지 않는다.
 */
public interface Cafe24ManagedImageStoragePort {

    String KEY_PREFIX = "products/migrated/";
    int MAX_IMAGE_BYTES = 10 * 1024 * 1024;

    Optional<ObjectVersion> head(String key);

    /**
     * 한 키에 대해 원자적으로 최초 저장한다. 정상 반환은 생성 또는 이미 존재함을 뜻한다.
     * 호출자는 검증된 바이트와 해당 바이트로 산출한 관리 키를 전달한다.
     * HEAD 다음 일반 PUT으로 구현할 수 없으며, 대상 버킷의 공개 권한을 변경하지 않는다.
     */
    void putIfAbsent(String key, byte[] body, String contentType);

    /** HEAD에서 본 ETag가 일치할 때만 최대 maxBytes까지 전체 객체를 읽는다. */
    byte[] read(String key, int maxBytes, String expectedETag);

    static boolean isStrongETag(String value) {
        return value != null && value.length() >= 3 && value.length() <= 128
            && value.charAt(0) == '"' && value.charAt(value.length() - 1) == '"'
            && value.substring(1, value.length() - 1).chars().allMatch(character -> character > 0x20 && character <= 0x7e && character != '"');
    }

    record ObjectVersion(long contentLength, String contentType, String eTag) {

        @Override
        public String toString() {
            return "ObjectVersion[redacted]";
        }
    }
}
