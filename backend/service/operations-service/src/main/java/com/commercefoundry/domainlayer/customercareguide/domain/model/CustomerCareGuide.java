package com.commercefoundry.domainlayer.customercareguide.domain.model;

import java.time.Instant;
import java.util.regex.Pattern;

public record CustomerCareGuide(long id, String locale, Long version, long draftRevision, Texts draft, Publication publication) {

    public static CustomerCareGuide start(long id, String locale, Long expectedVersion, Texts draft) {
        if (expectedVersion != null) {
            throw new RuleViolation(Reason.CONFLICT);
        }
        return new CustomerCareGuide(id, locale, null, 1, draft, null);
    }

    public CustomerCareGuide save(Long expectedVersion, Texts texts) {
        requireVersion(expectedVersion);
        return new CustomerCareGuide(id, locale, version, draftRevision + 1, texts, publication);
    }

    public CustomerCareGuide publish(Long expectedVersion, boolean reviewConfirmed, long actorMemberId, Instant now) {
        requireVersion(expectedVersion);
        if (!reviewConfirmed) {
            throw new RuleViolation(Reason.REVIEW_REQUIRED);
        }
        if (draft.isEmpty()) {
            throw new RuleViolation(Reason.EMPTY_DRAFT);
        }
        if (publication != null && publication.draftRevision() == draftRevision) {
            return this;
        }
        return new CustomerCareGuide(id, locale, version, draftRevision, draft, new Publication(draftRevision, draft, now, actorMemberId));
    }

    private void requireVersion(Long expectedVersion) {
        if (expectedVersion == null || !expectedVersion.equals(version)) {
            throw new RuleViolation(Reason.CONFLICT);
        }
    }

    public record Texts(String deliveryPeriodText, String exchangeReturnText) {

        private static final Pattern OUTER_WHITESPACE = Pattern.compile("\\A\\s+|\\s+\\z", Pattern.UNICODE_CHARACTER_CLASS);

        public Texts {
            deliveryPeriodText = normalize(deliveryPeriodText);
            exchangeReturnText = normalize(exchangeReturnText);
        }

        public boolean isEmpty() {
            return deliveryPeriodText == null && exchangeReturnText == null;
        }

        private static String normalize(String text) {
            if (text == null) {
                return null;
            }
            String normalized = OUTER_WHITESPACE.matcher(text).replaceAll("");
            return normalized.isEmpty() ? null : normalized;
        }
    }

    public record Publication(long draftRevision, Texts texts, Instant publishedAt, long actorMemberId) {}

    public enum Reason { CONFLICT, REVIEW_REQUIRED, EMPTY_DRAFT }

    public static final class RuleViolation extends RuntimeException {
        private final Reason reason;

        public RuleViolation(Reason reason) {
            this.reason = reason;
        }

        public Reason reason() {
            return reason;
        }
    }
}
