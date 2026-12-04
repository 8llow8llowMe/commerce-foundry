package com.commercefoundry.domainlayer.storetheme.adapter.in.admin.dto.response;

import java.time.Instant;
import java.util.Map;

public final class StoreThemeAdminResponses {
    private StoreThemeAdminResponses() {
    }

    public record Detail(Long version, Map<String, String> draft, Long publishedRevision,
                         Map<String, Map<String, String>> colorPresets, Map<String, Map<String, String>> fontPresets) {
    }

    public record Publication(long revision, Map<String, String> tokens, String publishedBy, Instant publishedAt) {
    }
}
