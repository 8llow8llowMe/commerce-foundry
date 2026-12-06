package com.commercefoundry.domainlayer.reorderexplanation.domain.model;

import java.time.Instant;

/** 성공 작업으로 확인하기 전의 등록 영수증과 실행 결과. */
public record ReorderExplanationResultCandidate(Long skuId, Long jobId, String explanation, Instant generatedAt) {
}
