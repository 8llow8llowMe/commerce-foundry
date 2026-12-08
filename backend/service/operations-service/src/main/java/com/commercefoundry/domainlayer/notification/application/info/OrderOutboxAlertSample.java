package com.commercefoundry.domainlayer.notification.application.info;

import java.time.Instant;

public record OrderOutboxAlertSample(Instant observedAt, long readyUnpublishedCount, Instant oldestReadyAvailableAt,
                                    Instant beforeHttp, Instant afterHttp, long startedNanos) {
}
