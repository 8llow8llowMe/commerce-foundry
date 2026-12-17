package com.commercefoundry.domainlayer.pagedocument.application.service;

import com.commercefoundry.domainlayer.pagedocument.adapter.in.web.dto.response.PageImageWebResponse;
import com.commercefoundry.domainlayer.pagedocument.adapter.in.web.presenter.PageDocumentWebPresenter;
import com.commercefoundry.domainlayer.pagedocument.application.exception.PageDocumentWebException;
import com.commercefoundry.domainlayer.pagedocument.application.port.in.PageImageWebUseCase;
import com.commercefoundry.domainlayer.pagedocument.application.service.processor.PageImageProcessor;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageSlug;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 익명 게시 이미지 조회 (#75). 스토리지 HEAD · GET 동안 DB 커넥션을 잡지 않도록 호출자의 트랜잭션도 중단하고(NOT_SUPPORTED),
 * 현재 게시본 참조 판정만 {@link PageImageProcessor#requirePublishedAsset} 의 짧은 읽기 트랜잭션에 맡긴다 — 클래스 전체가 readOnly 인
 * {@code PageDocumentWebFacade} 에 두지 않는 이유다. 형식이 틀린 slug(400) · 자산 아이디(404)는 DB 를 묻기 전에 거른다.
 */
@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class PageImageWebFacade implements PageImageWebUseCase {
    private final PageImageProcessor images;
    private final PageDocumentWebPresenter presenter;

    /** 돌려준 응답은 동시 읽기 자리를 쥔 임대다. 실패(400 · 404 · 503)는 임대 전에 던진다. */
    @Override
    public PageImageWebResponse getPublishedImage(String slug, String assetId) {
        try {
            var asset = images.requirePublishedAsset(new PageSlug(slug), assetId);
            var lease = images.readPublished(asset);
            try {
                return presenter.toResponse(lease);
            } catch (RuntimeException exception) {
                lease.close();
                throw exception;
            }
        } catch (PageDocumentException exception) {
            throw new PageDocumentWebException(exception);
        }
    }
}
