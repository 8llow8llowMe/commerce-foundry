package com.commercefoundry.global.properties;

import com.commercefoundry.storage.properties.StorageProperties;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 카페24 상세 이미지 취득 · 반영 작업 설정 (#678, {@code migration-guide.md} D5). 기본 OFF 다. 취득은 비공개 준비 버킷에만 쓰고, 반영이 승인한 이미지를 공개 버킷으로 옮긴다.
 *
 * <p>생성자는 정규화만 하고 검사는 {@link #requireUsable(boolean)} 이 한다. 바인딩 중에 던지면 Boot 의 실패 안내가 직전에 묶은 값(비밀 키일 수 있다)을 함께 찍는다.
 *
 * @param allowedHosts 원본을 내려받을 정확한 호스트 이름
 * @param mediaBaseUrl 관리 객체의 공개 기준 주소. product-service 의 미디어 기준 주소와 같은 값을 넣는다. 여기서는 형식만 검사한다
 * @param maxSources 한 작업이 처리하는 원본 수. 반영할 수 있는 승인 수의 상한이기도 하다
 * @param maxRunDuration 취득 한 시도의 실행 시간 상한. 작업 엔진에도 같은 값을 넘긴다
 * @param applyMaxRunDuration 반영 한 시도의 실행 시간 상한. 작업 엔진에도 같은 값을 넘긴다
 * @param dnsTimeout 호스트 해석 한 번의 상한
 * @param callTimeout 원본 하나의 연결부터 본문 끝까지의 상한
 * @param storage 공개 미디어 버킷의 전용 접속. 반영 작업만 쓴다. operations 의 {@code storage.*} 는 비공개 버킷이라 쓰지 않는다
 * @param stagingStorage 비공개 준비 버킷의 전용 접속. 공개 버킷과 이름이 달라야 한다. 운영자 확인 주소도 이 키로 서명하므로 주소에 access key 의 아이디가 실린다
 * @param stagingRetention 취득한 이미지를 확인하고 승인할 수 있는 기간. 객체 삭제는 준비 버킷의 수명 규칙이 맡는다
 */
@ConfigurationProperties(prefix = Cafe24DetailImageProperties.PREFIX)
public record Cafe24DetailImageProperties(
    Boolean enabled, List<String> allowedHosts, String mediaBaseUrl, int maxSources, Duration maxRunDuration, Duration applyMaxRunDuration,
    Duration dnsTimeout, Duration connectTimeout, Duration readTimeout, Duration callTimeout,
    Storage storage, Storage stagingStorage, Duration stagingRetention
) {

    public static final String PREFIX = "operations.cafe24-detail-image";
    /** 승인 목록이 작업 payload 상한(16KiB)에 들어가는 원본 수. */
    public static final int MAX_SOURCES_LIMIT = 60;
    /**
     * 원본 하나를 준비할 때 스토리지 호출의 최대 수. 부재 확인 2(HEAD · 범위 GET), 조건부 PUT 1, 재확인 3, 본문 GET 1, 마지막 확인 3 이다.
     * 재확인이 HEAD 404 뒤 객체를 발견하면 HEAD 를 한 번 더 부른다. 보통은 처음 저장할 때 6번이다.
     */
    public static final int STORAGE_CALLS_PER_SOURCE = 10;
    /**
     * 승인한 이미지 하나를 공개 키로 옮길 때 스토리지 호출의 최대 수. 공개 키 부재 확인 2, 비공개 원본 위치 확인 3, 비공개 원본 대조 읽기 7(확인 3 · GET 1 · 확인 3),
     * 공개 키 준비 {@value #STORAGE_CALLS_PER_SOURCE} 이다. 보통은 12번이다.
     */
    public static final int PROMOTION_STORAGE_CALLS_PER_IMAGE = 22;
    /** 상품 조회와 결과 파일 저장 몫. */
    static final Duration FIXED_OVERHEAD = Duration.ofMinutes(1);
    /** 상품 조회(읽기 10초)와 교체(읽기 100초) 몫. */
    static final Duration APPLY_FIXED_OVERHEAD = Duration.ofMinutes(3);
    static final Duration MIN_STAGING_RETENTION = Duration.ofHours(1);
    static final Duration MAX_STAGING_RETENTION = Duration.ofDays(14);

    private static final Set<String> LOOPBACK_HOSTS = Set.of("localhost", "127.0.0.1", "[::1]");

    public Cafe24DetailImageProperties {
        enabled = Boolean.TRUE.equals(enabled);
        allowedHosts = allowedHosts == null ? List.of() : allowedHosts.stream().map(String::strip).filter(host -> !host.isEmpty()).toList();
        mediaBaseUrl = strip(mediaBaseUrl);
        storage = storage == null ? Storage.EMPTY : storage;
        stagingStorage = stagingStorage == null ? Storage.EMPTY : stagingStorage;
    }

    /**
     * 켠 채로 필수값이 비었거나 시간 예산이 실행 상한을 넘으면 던진다. 메시지에는 프로퍼티 이름만 싣는다.
     *
     * @param resultStorage 작업 결과 저장소({@code storage.*}). 원본 주소가 든 결과 파일이 놓이므로 켜져 있고 공개 버킷과 달라야 한다
     */
    public void requireUsable(StorageProperties resultStorage) {
        List<String> problems = new ArrayList<>();
        if (!resultStorage.enabled()) {
            problems.add("작업 결과 저장소(" + StorageProperties.ENABLED + ")가 꺼져 있습니다");
        }
        if (allowedHosts.isEmpty() || allowedHosts.stream().anyMatch(Cafe24DetailImageProperties::isAbsent)) {
            problems.add("allowed-hosts 가 비었습니다");
        }
        requireText("media-base-url", mediaBaseUrl, problems);
        requireStorage("storage", storage, problems);
        requireStorage("staging-storage", stagingStorage, problems);
        // endpoint 는 비교하지 않는다. 별칭이나 포트 표기만 달라도 같은 버킷을 놓친다.
        if (!isAbsent(storage.bucket) && storage.bucket.equals(stagingStorage.bucket)) {
            problems.add("staging-storage.bucket 은 공개 버킷인 storage.bucket 과 이름이 달라야 합니다");
        }
        // 확인 주소에는 준비 키의 access key ID 가 실린다. 공개 버킷에 쓰는 키가 실리지 않게 한다.
        if (!isAbsent(storage.accessKey) && storage.accessKey.equals(stagingStorage.accessKey)) {
            problems.add("staging-storage.access-key 는 공개 버킷의 storage.access-key 와 달라야 합니다");
        }
        if (!isAbsent(storage.bucket) && storage.bucket.equals(strip(resultStorage.bucket()))) {
            problems.add("작업 결과 저장소의 버킷은 공개 버킷인 storage.bucket 과 이름이 달라야 합니다");
        }
        if (maxSources < 1 || maxSources > MAX_SOURCES_LIMIT) {
            problems.add("max-sources 는 1~" + MAX_SOURCES_LIMIT + " 이어야 합니다");
        }
        if (stagingRetention == null || stagingRetention.compareTo(MIN_STAGING_RETENTION) < 0 || stagingRetention.compareTo(MAX_STAGING_RETENTION) > 0) {
            problems.add("staging-retention 은 1시간~14일이어야 합니다");
        }
        boolean timeoutsPresent = Stream.of(maxRunDuration, applyMaxRunDuration, dnsTimeout, connectTimeout, readTimeout, callTimeout,
            storage.connectTimeout, storage.readTimeout, storage.apiCallTimeout,
            stagingStorage.connectTimeout, stagingStorage.readTimeout, stagingStorage.apiCallTimeout).allMatch(Cafe24DetailImageProperties::isPositive);
        if (!timeoutsPresent) {
            problems.add("timeout 과 max-run-duration · apply-max-run-duration 은 모두 1ms 이상이어야 합니다");
        } else {
            if (worstCaseRunDuration().compareTo(maxRunDuration) > 0) {
                problems.add("max-sources × 원본당 최악 시간이 max-run-duration 을 넘습니다");
            }
            if (worstCaseApplyRunDuration().compareTo(applyMaxRunDuration) > 0) {
                problems.add("max-sources × 이미지당 최악 승격 시간이 apply-max-run-duration 을 넘습니다");
            }
        }
        if (!problems.isEmpty()) {
            throw new IllegalStateException(PREFIX + " 설정을 확인해 주세요 — " + String.join(", ", problems));
        }
    }

    /**
     * 원본마다 해석 · 취득 · 스토리지 호출이 모두 제한 시간까지 걸린 경우다. 객체 본문을 끝까지 읽는 시간은 SDK 상한 밖이라 빠져 있다.
     * 본문이 끝없이 느리면 실행 상한에서 작업은 실패로 닫히지만, 읽기가 끝날 때까지 실행 칸은 남는다.
     */
    Duration worstCaseRunDuration() {
        Duration perSource = dnsTimeout.plus(callTimeout).plus(stagingStorage.apiCallTimeout.multipliedBy(STORAGE_CALLS_PER_SOURCE));
        return perSource.multipliedBy(maxSources).plus(FIXED_OVERHEAD);
    }

    /** 승인마다 두 버킷의 호출이 모두 더 긴 쪽의 제한 시간까지 걸린 경우다. 객체 본문을 읽는 시간은 위와 같이 빠져 있다. */
    Duration worstCaseApplyRunDuration() {
        Duration slower = storage.apiCallTimeout.compareTo(stagingStorage.apiCallTimeout) >= 0 ? storage.apiCallTimeout : stagingStorage.apiCallTimeout;
        return slower.multipliedBy((long) PROMOTION_STORAGE_CALLS_PER_IMAGE * maxSources).plus(APPLY_FIXED_OVERHEAD);
    }

    /** 이 시각에 취득한 이미지는 더 승인하거나 공개하지 않는다. 기한이 된 순간부터 지난 것으로 본다. */
    public boolean stagingExpired(Instant stagedAt, Instant now) {
        return !stagingRemaining(stagedAt, now).isPositive();
    }

    /** 승인하거나 확인할 수 있는 남은 시간. 기한이 지났으면 0 이하다. */
    public Duration stagingRemaining(Instant stagedAt, Instant now) {
        return stagingRetention.minus(Duration.between(stagedAt, now));
    }

    @Override
    public String toString() {
        return "Cafe24DetailImageProperties[enabled=" + enabled + ", maxSources=" + maxSources + ", maxRunDuration=" + maxRunDuration + "]";
    }

    private static void requireStorage(String name, Storage storage, List<String> problems) {
        requireText(name + ".endpoint", storage.endpoint, problems);
        requireText(name + ".region", storage.region, problems);
        requireText(name + ".bucket", storage.bucket, problems);
        requireText(name + ".access-key", storage.accessKey, problems);
        requireText(name + ".secret-key", storage.secretKey, problems);
        if (!isAbsent(storage.endpoint) && !isSecureEndpoint(storage.endpoint)) {
            problems.add(name + ".endpoint 는 경로 없는 https 주소여야 합니다(루프백만 http 허용)");
        }
    }

    private static void requireText(String name, String value, List<String> problems) {
        if (isAbsent(value)) {
            problems.add(name + " 가 비었습니다");
        }
    }

    /** Binder 는 풀리지 않은 {@code ${...}} 를 문자 그대로 남긴다. */
    private static boolean isAbsent(String value) {
        return value == null || value.isBlank() || value.contains("${");
    }

    private static boolean isPositive(Duration value) {
        return value != null && value.compareTo(Duration.ofMillis(1)) >= 0;
    }

    /** 경로가 있으면 SDK 가 버킷 앞에 붙인다. 다른 버킷 안에 쓰면서 이름 검사를 지나칠 수 있어 받지 않는다. */
    private static boolean isSecureEndpoint(String value) {
        try {
            URI uri = URI.create(value);
            return uri.getHost() != null && uri.getRawUserInfo() == null && uri.getRawQuery() == null && uri.getRawFragment() == null
                && (uri.getRawPath().isEmpty() || uri.getRawPath().equals("/"))
                && ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()) && LOOPBACK_HOSTS.contains(uri.getHost()));
        } catch (IllegalArgumentException malformed) {
            return false;
        }
    }

    private static String strip(String value) {
        return value == null ? null : value.strip();
    }

    /**
     * 버킷 접속. 키에는 자기 접두어(공개 {@code products/migrated/}, 준비 {@code cafe24-detail-image-staging/}) 객체의 {@code s3:GetObject} · {@code s3:PutObject} 와
     * 버킷 수준의 {@code s3:ListBucket}(접두어 조건)만 준다. 목록 권한이 없으면 없는 객체의 HEAD 가 404 가 아니라 403 이라 새 이미지를 하나도 저장하지 못한다.
     *
     * @param apiCallTimeout SDK 호출 한 번의 전체 시간 상한
     */
    public record Storage(
        String endpoint, String region, String bucket, String accessKey, String secretKey, Boolean pathStyleAccess,
        Duration connectTimeout, Duration readTimeout, Duration apiCallTimeout
    ) {

        private static final Storage EMPTY = new Storage(null, null, null, null, null, null, null, null, null);

        public Storage {
            endpoint = strip(endpoint);
            region = strip(region);
            bucket = strip(bucket);
            accessKey = strip(accessKey);
            secretKey = strip(secretKey);
            pathStyleAccess = pathStyleAccess == null || pathStyleAccess;
        }

        @Override
        public String toString() {
            return "Storage[redacted]";
        }
    }
}
