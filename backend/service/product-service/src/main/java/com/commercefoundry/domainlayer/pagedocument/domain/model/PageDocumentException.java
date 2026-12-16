package com.commercefoundry.domainlayer.pagedocument.domain.model;

public final class PageDocumentException extends RuntimeException {
    public enum Reason {
        SLUG, SLUG_CONFLICT, TITLE, DOCUMENT_SIZE, DOCUMENT_STRUCTURE, SCHEMA_VERSION, PRODUCT_REFERENCE, LOOK_REFERENCE,
        ASSET_REFERENCE, AUTHOR, NOT_FOUND, VERSION_CONFLICT
    }

    private final Reason reason;

    public PageDocumentException(Reason reason) {
        super(reason.name());
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
