package com.commercefoundry.domainlayer.pagedocument.domain.model;

import java.time.Instant;

/** 페이지별 불변 문서 버전의 목록용 메타데이터. */
public record PageVersionSummary(long pageId, int versionNumber, String title, int schemaVersion, long authoredBy, Instant createdAt) {
}
