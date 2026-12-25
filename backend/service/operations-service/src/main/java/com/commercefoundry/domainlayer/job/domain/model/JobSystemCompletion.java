package com.commercefoundry.domainlayer.job.domain.model;

import java.time.Instant;

/**
 * 결과를 남기고 성공한 시스템 작업의 실행 구간.
 *
 * @param startedAt 성공한 시도를 가져간 시각
 */
public record JobSystemCompletion(long jobId, Instant startedAt, Instant finishedAt, String resultJson) {
}
