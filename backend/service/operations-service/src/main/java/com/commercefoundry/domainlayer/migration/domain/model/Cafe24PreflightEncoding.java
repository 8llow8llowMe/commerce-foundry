package com.commercefoundry.domainlayer.migration.domain.model;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

public enum Cafe24PreflightEncoding {

    UTF_8(StandardCharsets.UTF_8),
    MS949(Charset.forName("MS949"));

    private final Charset charset;

    Cafe24PreflightEncoding(Charset charset) {
        this.charset = charset;
    }

    public Charset charset() {
        return charset;
    }
}
