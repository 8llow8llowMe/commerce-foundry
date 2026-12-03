package com.commercefoundry.domainlayer.conversation.application.model;

import java.time.Instant;

/** 이관 요청 시각의 범위. afterExclusive 가 null 이면 가장 오래된 시각을 제한하지 않는다. */
public record HandoffRequestedWindow(Instant afterExclusive, Instant atOrBeforeInclusive) {
}
