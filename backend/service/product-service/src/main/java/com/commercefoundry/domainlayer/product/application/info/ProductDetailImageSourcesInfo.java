package com.commercefoundry.domainlayer.product.application.info;

import java.util.List;

/**
 * 상품 본문에서 아직 관리 이미지로 바꾸지 않은 외부 이미지 (#678). 세는 규칙은 {@code ProductDetailImageBodyRewriteProcessor} 가 정한다.
 *
 * @param unresolvedReferences 우리 공개 이미지가 아닌 {@code img[src]} 참조 수
 * @param truncated 개수 · 길이 상한 때문에 {@code sources} 에서 빠진 https 주소가 있다
 */
public record ProductDetailImageSourcesInfo(long productId, long version, List<Source> sources, int unresolvedReferences, boolean truncated) {

    @Override
    public String toString() {
        return "ProductDetailImageSourcesInfo[productId=" + productId + ", version=" + version + ", sources=" + sources.size()
            + ", unresolvedReferences=" + unresolvedReferences + ", truncated=" + truncated + "]";
    }

    public record Source(String sourceSha256, String source) {

        @Override
        public String toString() {
            return "Source[redacted]";
        }
    }
}
