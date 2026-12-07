package com.commercefoundry.domainlayer.pagedocument.domain.model;

public record Page(long id, PageSlug slug, int latestVersion) {

    public static Page create(long id, PageSlug slug) {
        return new Page(id, slug, 1);
    }

    public void requireLatestVersion(int expectedVersion) {
        if (latestVersion != expectedVersion) {
            throw new PageDocumentException(PageDocumentException.Reason.VERSION_CONFLICT);
        }
    }

    public Page append(int expectedVersion) {
        requireLatestVersion(expectedVersion);
        if (latestVersion == Integer.MAX_VALUE) {
            throw new PageDocumentException(PageDocumentException.Reason.VERSION_CONFLICT);
        }
        return new Page(id, slug, latestVersion + 1);
    }
}
