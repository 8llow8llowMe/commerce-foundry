package com.commercefoundry.domainlayer.order.domain.model;

import java.util.List;
import java.util.Objects;

public record ManualRefundCandidatePage(long upperClaimId, List<Candidate> items, Long nextAfterClaimId) {

    public static final int PAGE_SIZE = 100;

    public ManualRefundCandidatePage {
        items = List.copyOf(items);
    }

    /** 커서가 바뀌거나 유효하지 않은 페이지는 부분 적용할 수 없다. */
    public void validate(ManualRefundScanCursor cursor) {
        long previous = cursor.afterClaimId();
        if (upperClaimId < previous || items.size() > PAGE_SIZE
            || cursor.upperClaimId() != null && cursor.upperClaimId() != upperClaimId) {
            throw new IllegalArgumentException("invalid refund page bounds");
        }
        for (Candidate candidate : items) {
            if (candidate.claimId() <= previous || candidate.claimId() > upperClaimId()) {
                throw new IllegalArgumentException("invalid refund candidate order");
            }
            previous = candidate.claimId();
        }
        if (nextAfterClaimId != null
            && (items.size() != PAGE_SIZE || nextAfterClaimId != previous || nextAfterClaimId >= upperClaimId)) {
            throw new IllegalArgumentException("invalid refund page continuation");
        }
    }

    public record Candidate(long claimId, long paymentId, SourceStatus sourceStatus) {

        public Candidate {
            if (claimId <= 0 || paymentId <= 0) {
                throw new IllegalArgumentException("invalid candidate identifier");
            }
            Objects.requireNonNull(sourceStatus, "sourceStatus");
        }
    }

    public enum SourceStatus {
        EXTERNAL_PG_REFUNDED,
        OFF_PG_REFUNDED
    }
}
