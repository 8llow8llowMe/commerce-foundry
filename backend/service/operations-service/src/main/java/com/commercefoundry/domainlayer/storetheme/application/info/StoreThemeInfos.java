package com.commercefoundry.domainlayer.storetheme.application.info;

import java.time.Instant;
import java.util.Map;

public final class StoreThemeInfos {
    private StoreThemeInfos() {
    }

    public record Detail(Long version, Map<String, String> draft, Long publishedRevision,
                         Map<String, Map<String, String>> colorPresets, Map<String, Map<String, String>> fontPresets) {
    }

    public record Publication(long revision, Map<String, String> tokens, long publishedBy, Instant publishedAt) {
    }

    public record Published(Long revision, Map<String, String> tokens) {
    }
}
