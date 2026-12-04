package com.commercefoundry.domainlayer.payment.domain.model;

import java.time.Instant;
import java.util.Objects;

/** 결제사 화면에서 무환불을 확인한 최초 기록. 메모는 운영 로그에 싣지 않는다. */
public record ManualNoRefundEvidence(long claimId, long paymentId, long actorId, Source source, String memo, Instant recordedAt) {
    public static final int MEMO_MAX_LENGTH = 200;
    public static final String MEMO_PATTERN = "[^\\p{Cc}\\p{Cs}\\p{Cf}\\p{Zl}\\p{Zp}]*";

    public ManualNoRefundEvidence {
        if (claimId <= 0 || paymentId <= 0 || actorId <= 0 || memo == null || memo.isBlank()
            || memo.length() > MEMO_MAX_LENGTH || !memo.matches(MEMO_PATTERN)) {
            throw new IllegalArgumentException("Invalid manual no-refund evidence");
        }
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(recordedAt, "recordedAt");
    }

    public enum Source { PG_CONSOLE }

    @Override
    public String toString() {
        return "ManualNoRefundEvidence[claimId=%s, paymentId=%s, source=%s, recordedAt=%s]".formatted(claimId, paymentId, source, recordedAt);
    }
}
