package com.commercefoundry.domainlayer.migration.application.service.processor;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/**
 * 취득 작업의 확정 결과 JSON. 승인 목록은 {@link #staged} 의 (원본 해시, 관리 키)로 만든다. 주소는 싣지 않는다.
 *
 * @param productVersion 원본을 읽은 시점의 상품 버전
 */
record Cafe24DetailImageTransferResult(
    int schemaVersion, String productId, long productVersion, List<Staged> staged, List<Failed> failed, Truncated truncated
) {

    static final int SCHEMA_VERSION = 1;

    @Override
    public String toString() {
        return "Cafe24DetailImageTransferResult[staged=" + staged.size() + ", failed=" + failed.size() + "]";
    }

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

    /** 사람이 이미지를 확인하는 비공개 결과 파일. 원본과 관리 주소는 만료되는 이 파일에만 있다. */
    record Review(int schemaVersion, String productId, long productVersion, Truncated truncated, List<Item> items) {

        @Override
        public String toString() {
            return "Review[items=" + items.size() + "]";
        }

        @JsonInclude(JsonInclude.Include.NON_NULL)
        record Item(int no, String status, String sourceSha256, String source, String storageKey, String managedUrl, String step, String reason) {

            @Override
            public String toString() {
                return "Item[redacted]";
            }
        }
    }
}
