package com.commercefoundry.domainlayer.storetheme.adapter.in.web.dto.response;

import java.util.Map;

public record StoreThemeWebResponse(Map<String, String> tokens) {
    public record Published(String etag, StoreThemeWebResponse content) {
    }
}
