package com.commercefoundry.domainlayer.pagedocument.domain.model;

import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;

/** 페이지 이미지가 받는 형식. 정규 MIME 은 업로드 서명 · 복사본 메타데이터 · 원장에, 확장자는 업로드 키 · 객체 키에 쓴다. */
public enum PageImageFormat {
    JPEG("image/jpeg", "jpg"),
    PNG("image/png", "png"),
    WEBP("image/webp", "webp");

    /** 이미지 한 장의 크기 상한(10 MiB). 원장의 check 제약과 같은 값이다. */
    public static final long MAX_CONTENT_LENGTH = 10L * 1024 * 1024;

    private final String contentType;
    private final String extension;

    PageImageFormat(String contentType, String extension) {
        this.contentType = contentType;
        this.extension = extension;
    }

    public String contentType() {
        return contentType;
    }

    public String extension() {
        return extension;
    }

    public static boolean allowsSize(long contentLength) {
        return contentLength >= 1 && contentLength <= MAX_CONTENT_LENGTH;
    }

    /** 앞뒤 공백 제거 · 소문자 정규화 뒤 정확히 같아야 한다. 파라미터({@code ;charset=…}) · 비표준 별칭({@code image/jpg})은 받지 않는다. */
    public static Optional<PageImageFormat> ofContentType(String value) {
        String normalized = value == null ? "" : value.strip().toLowerCase(Locale.ROOT);
        return Arrays.stream(values()).filter(format -> format.contentType.equals(normalized)).findFirst();
    }

    static Optional<PageImageFormat> ofExtension(String extension) {
        return Arrays.stream(values()).filter(format -> format.extension.equals(extension)).findFirst();
    }
}
