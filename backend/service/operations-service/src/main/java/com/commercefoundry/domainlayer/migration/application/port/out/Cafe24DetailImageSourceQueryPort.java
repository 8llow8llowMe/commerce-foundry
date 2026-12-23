package com.commercefoundry.domainlayer.migration.application.port.out;

import java.util.List;

/** 등록된 상품의 현재 본문에서 이관할 외부 이미지 원본을 읽는 경계. */
public interface Cafe24DetailImageSourceQueryPort {

    /** 계약과 대조한 응답만 반환한다. 실패는 재시도 여부가 정해진 오류 코드의 예외로 전달한다. */
    Sources findSources(long productId);

    /**
     * @param version 읽은 상품 버전
     * @param sources 본문에 처음 나온 순서의 고유한 원본
     * @param truncated product-service 가 상한 때문에 일부 원본을 뺐다
     */
    record Sources(long productId, long version, List<Source> sources, boolean truncated) {

        public Sources {
            sources = List.copyOf(sources);
        }

        @Override
        public String toString() {
            return "Sources[count=" + sources.size() + ", truncated=" + truncated + "]";
        }
    }

    record Source(String sha256, String url) {

        @Override
        public String toString() {
            return "Source[redacted]";
        }
    }
}
