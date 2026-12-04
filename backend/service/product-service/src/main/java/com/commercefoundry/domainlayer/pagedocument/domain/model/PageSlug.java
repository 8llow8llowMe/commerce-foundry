package com.commercefoundry.domainlayer.pagedocument.domain.model;

import java.util.regex.Pattern;

public record PageSlug(String value) {
    private static final Pattern FORMAT = Pattern.compile("[a-z0-9]+(?:-[a-z0-9]+)*");

    public PageSlug {
        if (value == null || value.length() > 80 || !FORMAT.matcher(value).matches()) {
            throw new PageDocumentException(PageDocumentException.Reason.SLUG);
        }
    }
}
