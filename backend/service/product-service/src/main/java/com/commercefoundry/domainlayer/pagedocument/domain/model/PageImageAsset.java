package com.commercefoundry.domainlayer.pagedocument.domain.model;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 페이지가 소유한 확정 이미지 원장 행. 불변이다 — 같은 업로드 키의 재확정은 이 행을 그대로 돌려준다.
 * 자산 아이디는 확정할 때 서버가 새로 만들어 업로드 키와 다르고, 객체 키는 자산 아이디로 유추할 수 없다.
 */
public record PageImageAsset(
    UUID assetId, UUID uploadKey, long pageId, PageImageFormat format, long contentLength,
    String objectKey, long uploadedBy, Instant createdAt
) {
    private static final Pattern ASSET_ID = Pattern.compile(PageImageUploadKey.UUID_REGEX);

    public PageImageAsset {
        Objects.requireNonNull(assetId, "assetId");
        Objects.requireNonNull(uploadKey, "uploadKey");
        Objects.requireNonNull(format, "format");
        Objects.requireNonNull(objectKey, "objectKey");
        Objects.requireNonNull(createdAt, "createdAt");
    }

    /** 이 행이 같은 페이지 · 같은 운영자 · 같은 형식의 업로드 키로 확정한 것인가. 아니면 남의 키라 없는 업로드와 같게 답한다. */
    public boolean confirmedBy(long pageId, long actorId, PageImageUploadKey key) {
        return this.pageId == pageId && uploadedBy == actorId && uploadKey.equals(key.id()) && format == key.format();
    }

    /** 경로로 받은 자산 아이디. lowercase canonical UUID 가 아니면 비어 있다 — 대문자 · 짧은 자리를 같은 자산으로 받지 않는다. */
    public static Optional<UUID> parseId(String value) {
        if (value == null || !ASSET_ID.matcher(value).matches()) {
            return Optional.empty();
        }
        return Optional.of(UUID.fromString(value));
    }

    @Override
    public String toString() {
        return "PageImageAsset[assetId=" + assetId + ", pageId=" + pageId + ", format=" + format + "]";
    }
}
