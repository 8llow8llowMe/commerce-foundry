package com.commercefoundry.domainlayer.pagedocument.application.port.out;

import com.commercefoundry.domainlayer.pagedocument.application.port.out.query.PageImageQueryResult;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageImageUploadKey;
import java.util.Optional;

/** 페이지 이미지 업로드 서명, 원본 검증 · 비공개 복사, 확정 객체 읽기. 실패는 {@code PageDocumentException} 의 업로드 사유로 알린다. */
public interface PageImageStoragePort {
    PageImageQueryResult.Ticket issue(long pageId, long actorId, PageImageUploadKey key, long contentLength);

    /** 페이지 · 운영자 namespace 의 원본을 HEAD · 조건부 range 로 검증하고 같은 ETag 조건으로 비공개 객체에 복사한다. 원본은 지우지 않는다. */
    PageImageQueryResult.Stored copyToPage(long pageId, long actorId, PageImageUploadKey key);

    /** 확정 객체 전체. 객체가 없거나 원장 크기와 다르면 비어 있다. */
    Optional<byte[]> read(String objectKey, long contentLength);
}
