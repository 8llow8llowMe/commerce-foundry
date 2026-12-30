package com.commercefoundry.domainlayer.migration.application.info;

import java.time.Instant;
import java.util.List;

/**
 * 운영자가 승인 전에 저장된 이미지를 여는 주소 묶음. 주소 자체가 접근 권한이라 {@code toString} 을 가린다.
 *
 * @param expiresAt 주소 가운데 가장 먼저 끝나는 시각
 */
public record Cafe24DetailImageReviewInfo(long transferJobId, Instant expiresAt, List<Image> images) {

    @Override
    public String toString() {
        return "Cafe24DetailImageReviewInfo[transferJobId=" + transferJobId + ", images=" + images.size() + "]";
    }

    public record Image(String sourceSha256, String contentType, String url) {

        @Override
        public String toString() {
            return "Image[redacted]";
        }
    }
}
