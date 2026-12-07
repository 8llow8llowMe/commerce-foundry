package com.commercefoundry.domainlayer.pagedocument.domain.model;

import java.time.Instant;

/** 한 페이지 문서 버전의 최초 게시 사실. */
public record PagePublication(long pageId, int version, long publishedBy, Instant publishedAt) {
}
