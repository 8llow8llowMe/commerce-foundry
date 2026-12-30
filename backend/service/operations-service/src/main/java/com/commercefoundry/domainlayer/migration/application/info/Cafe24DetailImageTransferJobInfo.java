package com.commercefoundry.domainlayer.migration.application.info;

/** @param productId 등록할 때 정한 상품. 저장된 입력을 읽지 못하면 null */
public record Cafe24DetailImageTransferJobInfo(long jobId, Long productId) {
}
