package com.commercefoundry.domainlayer.pagedocument.domain.model;

import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 클라이언트에 돌려주는 페이지 이미지 업로드 키 — lowercase canonical UUID + 형식 확장자 basename 이다.
 * 원본 경로는 서버가 경로의 페이지와 JWT 운영자로 재구성한다({@link #sourceKey}). 다른 페이지 · 다른 운영자가 받은 키는
 * 자기 namespace 에서 찾지 못하므로 없는 업로드와 같게 답한다.
 */
public record PageImageUploadKey(UUID id, PageImageFormat format) {
    public static final String UUID_REGEX = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";
    public static final String BASENAME_REGEX = UUID_REGEX + "\\.(jpg|png|webp)";
    private static final Pattern BASENAME = Pattern.compile(BASENAME_REGEX);

    public PageImageUploadKey {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(format, "format");
    }

    /** UUID.fromString 은 대문자 · 짧은 자리도 받아 다른 문자열이 같은 키가 되므로 정규식을 먼저 본다. */
    public static PageImageUploadKey parse(String value) {
        if (value == null || !BASENAME.matcher(value).matches()) {
            throw new PageDocumentException(PageDocumentException.Reason.UPLOAD_KEY);
        }
        int dot = value.indexOf('.');
        PageImageFormat format = PageImageFormat.ofExtension(value.substring(dot + 1))
            .orElseThrow(() -> new PageDocumentException(PageDocumentException.Reason.UPLOAD_KEY));
        return new PageImageUploadKey(UUID.fromString(value.substring(0, dot)), format);
    }

    public String value() {
        return id + "." + format.extension();
    }

    /** 업로드 원본 키. 외부 {@code uploads/} 수명 주기 정책의 대상이다. */
    public String sourceKey(long pageId, long actorId) {
        if (pageId <= 0 || actorId <= 0) {
            throw new IllegalArgumentException("Invalid page or actor");
        }
        return "uploads/page-media/" + pageId + "/" + actorId + "/" + value();
    }

    @Override
    public String toString() {
        return "PageImageUploadKey[redacted]";
    }
}
