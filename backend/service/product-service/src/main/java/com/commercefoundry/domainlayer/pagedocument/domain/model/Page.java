package com.commercefoundry.domainlayer.pagedocument.domain.model;

public record Page(long id, PageSlug slug, int latestVersion) {

    public static Page create(long id, PageSlug slug) {
        return new Page(id, slug, 1);
    }

    public Page append(int expectedVersion) {
        if (latestVersion != expectedVersion || latestVersion == Integer.MAX_VALUE) {
            throw new PageDocumentException(PageDocumentException.Reason.VERSION_CONFLICT);
        }
        return new Page(id, slug, latestVersion + 1);
    }
}
