package com.commercefoundry.domainlayer.pagedocument.domain.model;

import java.time.Instant;

/** 이전 버전은 현재 쓰기 규칙으로 재검증하지 않고 스냅숏 그대로 읽는다. */
public record PageVersion(long pageId, int version, String title, int schemaVersion, String documentJson,
                          long authoredBy, Instant createdAt) {
}
