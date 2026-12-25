package com.commercefoundry.domainlayer.contributionmargin.application.model;

/** 원천 본문, 키, 금액, 토큰 또는 Feign 메시지를 보존하지 않는다. */
public final class ContributionMarginSourceFailure extends RuntimeException {

    private final Kind kind;

    public ContributionMarginSourceFailure(Kind kind) {
        super(kind.name());
        this.kind = kind;
    }

    public static ContributionMarginSourceFailure rejected() {
        return new ContributionMarginSourceFailure(Kind.REJECTED);
    }

    public static ContributionMarginSourceFailure outOfBounds() {
        return new ContributionMarginSourceFailure(Kind.OUT_OF_BOUNDS);
    }

    public Kind kind() {
        return kind;
    }

    public enum Kind {
        REJECTED, UNAVAILABLE, OUT_OF_BOUNDS
    }
}
