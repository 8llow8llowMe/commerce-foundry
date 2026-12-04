package com.commercefoundry.domainlayer.storetheme.domain.model;

import java.time.Instant;
import java.util.Map;

public record StoreTheme(Long version, Map<String, String> draft, Long publishedRevision) {
    public StoreTheme {
        draft = Map.copyOf(draft);
    }

    public static StoreTheme empty() {
        return new StoreTheme(null, Map.of(), null);
    }

    public StoreTheme save(Map<String, String> tokens) {
        return new StoreTheme(version, tokens, publishedRevision);
    }

    public boolean matchesPublished(Publication publication) {
        return draft.equals(publication.tokens());
    }

    public Publication nextPublication(long actorMemberId, Instant now) {
        long revision = publishedRevision == null ? 1 : publishedRevision + 1;
        return new Publication(revision, draft, actorMemberId, now);
    }

    public StoreTheme publish(Publication publication) {
        return new StoreTheme(version, draft, publication.revision());
    }

    public record Publication(long revision, Map<String, String> tokens, long publishedBy, Instant publishedAt) {
        public Publication {
            tokens = Map.copyOf(tokens);
        }
    }
}
