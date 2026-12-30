package com.commercefoundry.domainlayer.migration.application.info;

import com.commercefoundry.domainlayer.migration.domain.model.Cafe24DetailImageApplyOutcome;

/**
 * 상품 · 취득 작업 · 승인 수는 등록할 때 정해져 작업 상태와 무관하다. 저장된 입력을 읽지 못한 칸은 null 이다.
 *
 * @param outcome 성공한 작업에만 있다
 * @param replacedImages 마지막 실행이 바꾼 이미지 수. 성공하지 않았거나 알 수 없으면 null
 */
public record Cafe24DetailImageApplyJobInfo(
    long jobId, Long productId, Long transferJobId, Integer approvedImages, Cafe24DetailImageApplyOutcome outcome, Long replacedImages
) {
}
