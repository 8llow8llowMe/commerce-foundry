package com.commercefoundry.domainlayer.migration.application.service.processor;

import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24DetailImageReplacementPort.Approval;
import com.commercefoundry.global.properties.Cafe24DetailImageProperties;
import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;

/**
 * 취득 작업의 확정 결과 JSON. 승인 목록은 {@link #staged} 의 (원본 해시, 관리 키)로 만든다. 주소와 비공개 키는 싣지 않는다.
 *
 * @param productVersion 원본을 읽은 시점의 상품 버전
 * @param stagedAt 이 시도가 저장을 시작하기 전의 시각. 승인할 수 있는 기간을 여기서부터 센다
 */
record Cafe24DetailImageTransferResult(
    int schemaVersion, String productId, long productVersion, @JsonFormat(shape = JsonFormat.Shape.STRING) Instant stagedAt,
    List<Staged> staged, List<Failed> failed, Truncated truncated
) {

    /** 1 은 공개 키에 바로 저장하던 형식이라 승인 자료로 받지 않는다. */
    static final int SCHEMA_VERSION = 2;

    private static final Pattern PRODUCT_ID = Pattern.compile("[1-9][0-9]{0,17}");
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

    /** 저장된 결과를 승인 자료로 읽는다. 취득 작업이 쓰는 형식과 조금이라도 다르면 일부도 쓰지 않고 거절한다. */
    static Cafe24DetailImageTransferResult read(ObjectMapper mapper, String json) {
        try {
            Cafe24DetailImageTransferResult result = mapper.readerFor(Cafe24DetailImageTransferResult.class)
                .with(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES, DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES)
                .without(DeserializationFeature.ACCEPT_FLOAT_AS_INT).readValue(json);
            if (result == null) {
                throw new IllegalArgumentException("취득 결과가 비었습니다.");
            }
            result.requireConsistent();
            return result;
        } catch (JacksonException | IllegalArgumentException unusable) {
            throw new MigrationException(MigrationErrorCode.DETAIL_IMAGE_TRANSFER_RESULT_INVALID);
        }
    }

    /** 준비된 이미지 전부. */
    List<Approval> approvals() {
        return staged.stream().map(image -> new Approval(image.sourceSha256(), image.storageKey())).toList();
    }

    private void requireConsistent() {
        if (staged.contains(null) || failed.contains(null)) {
            throw new IllegalArgumentException("취득 결과에 빈 항목이 있습니다.");
        }
        Set<String> hashes = new HashSet<>();
        staged.forEach(image -> hashes.add(image.sourceSha256()));
        failed.forEach(source -> hashes.add(source.sourceSha256()));
        if (schemaVersion != SCHEMA_VERSION || !PRODUCT_ID.matcher(productId).matches() || productVersion < 0
            || hashes.size() != staged.size() + failed.size() || hashes.size() > Cafe24DetailImageProperties.MAX_SOURCES_LIMIT
            || !hashes.stream().allMatch(hash -> SHA256.matcher(hash).matches())) {
            throw new IllegalArgumentException("취득 결과의 값이 서로 맞지 않습니다.");
        }
        approvals();
    }

    @Override
    public String toString() {
        return "Cafe24DetailImageTransferResult[staged=" + staged.size() + ", failed=" + failed.size() + "]";
    }

    /** @param storageKey 승인하면 놓일 공개 관리 키의 이름 */
    record Staged(String sourceSha256, String storageKey) {

        @Override
        public String toString() {
            return "Staged[redacted]";
        }
    }

    /**
     * @param step {@code FETCH}(취득 검증) 또는 {@code STAGE}(저장 대조)
     * @param reason 그 단계의 고정 사유 이름
     */
    record Failed(String sourceSha256, String step, String reason) {
    }

    /**
     * 처리하지 않은 원본이 있다.
     *
     * @param productSources product-service 의 목록이 이미 잘렸다
     * @param maxSources 이 작업의 {@code max-sources} 를 넘어 뒤쪽 원본을 처리하지 않았다
     */
    record Truncated(boolean productSources, boolean maxSources) {
    }

    /** 원본별 처리 내역을 보는 비공개 결과 파일. 원본 주소는 만료되는 이 파일에만 있다. 저장한 이미지의 주소는 없다. */
    record Review(int schemaVersion, String productId, long productVersion, Truncated truncated, List<Item> items) {

        @Override
        public String toString() {
            return "Review[items=" + items.size() + "]";
        }

        @JsonInclude(JsonInclude.Include.NON_NULL)
        record Item(int no, String status, String sourceSha256, String source, String storageKey, String step, String reason) {

            @Override
            public String toString() {
                return "Item[redacted]";
            }
        }
    }
}
