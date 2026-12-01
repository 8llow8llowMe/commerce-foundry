package com.commercefoundry.domainlayer.order.domain.model;

public record ManualRefundScanCursor(long generation, long afterClaimId, Long upperClaimId) {

    public static ManualRefundScanCursor initial() {
        return new ManualRefundScanCursor(0, 0, null);
    }

    public ManualRefundScanCursor advance(ManualRefundCandidatePage page) {
        long nextGeneration = Math.incrementExact(generation);
        if (page.nextAfterClaimId() == null) {
            return new ManualRefundScanCursor(nextGeneration, 0, null);
        }
        return new ManualRefundScanCursor(nextGeneration, page.nextAfterClaimId(), page.upperClaimId());
    }
}
