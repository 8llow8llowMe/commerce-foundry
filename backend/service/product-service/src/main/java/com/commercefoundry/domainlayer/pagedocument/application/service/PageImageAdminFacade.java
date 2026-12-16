package com.commercefoundry.domainlayer.pagedocument.application.service;

import com.commercefoundry.domainlayer.adminaudit.application.service.processor.ProductAdminAuditProcessor;
import com.commercefoundry.domainlayer.pagedocument.adapter.in.admin.dto.response.PageImageAdminResponse;
import com.commercefoundry.domainlayer.pagedocument.adapter.in.admin.presenter.PageImageAdminPresenter;
import com.commercefoundry.domainlayer.pagedocument.application.exception.PageDocumentAdminException;
import com.commercefoundry.domainlayer.pagedocument.application.port.in.PageImageAdminUseCase;
import com.commercefoundry.domainlayer.pagedocument.application.service.processor.PageImageProcessor;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException.Reason;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageImageAsset;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageImageUploadKey;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 페이지 이미지 업로드 발급 · 확정과 관리자 미리보기 (#75). 스토리지 HEAD · range · copy · read 동안 DB 커넥션을 잡지 않도록
 * 호출자의 트랜잭션도 중단하고(NOT_SUPPORTED), 원장 읽기 · 쓰기만 {@link PageImageProcessor} 의 메서드별 짧은 트랜잭션에 맡긴다.
 * 쓰기 감사의 대상은 업로드 키가 아니라 경로의 페이지다.
 */
@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class PageImageAdminFacade implements PageImageAdminUseCase {
    private final PageImageProcessor images;
    private final PageImageAdminPresenter presenter;
    private final ProductAdminAuditProcessor audit;

    @Override
    public PageImageAdminResponse.UploadTicket issue(long pageId, long actorId, String contentType, long contentLength) {
        boolean succeeded = false;
        try {
            images.requirePage(pageId);
            var response = presenter.toResponse(images.issue(pageId, actorId, contentType, contentLength));
            succeeded = true;
            return response;
        } catch (PageDocumentException exception) {
            throw new PageDocumentAdminException(exception);
        } finally {
            audit.pageImageUploadIssued(actorId, pageId, succeeded);
        }
    }

    @Override
    public PageImageAdminResponse.Confirmed confirm(long pageId, long actorId, String uploadKey) {
        boolean succeeded = false;
        try {
            var key = images.parseKey(uploadKey);
            var asset = images.requirePageAndFindConfirmed(pageId, actorId, key).orElseGet(() -> copyAndRecord(pageId, actorId, key));
            var response = presenter.toResponse(asset);
            succeeded = true;
            return response;
        } catch (PageDocumentException exception) {
            throw new PageDocumentAdminException(exception);
        } finally {
            audit.pageImageUploadConfirmed(actorId, pageId, succeeded);
        }
    }

    /** 돌려준 미리보기는 동시 읽기 자리를 쥔 임대다. 호출자가 바이트를 다 쓴 뒤 닫는다. 실패(404 · 503)는 임대 전에 던진다. */
    @Override
    public PageImageAdminResponse.Preview preview(long pageId, String assetId) {
        try {
            var asset = images.requireAsset(pageId, assetId);
            var lease = images.read(asset);
            try {
                return presenter.toResponse(lease);
            } catch (RuntimeException exception) {
                lease.close();
                throw exception;
            }
        } catch (PageDocumentException exception) {
            throw new PageDocumentAdminException(exception);
        }
    }

    private PageImageAsset copyAndRecord(long pageId, long actorId, PageImageUploadKey key) {
        // 원본은 남겨 두므로 복사 응답을 잃어도 같은 키로 다시 확정할 수 있다. 객체 키는 같은 ETag 면 같은 값이다
        PageImageAsset copied = images.copyToPage(pageId, actorId, key);
        try {
            images.record(copied);
            return copied;
        } catch (PageDocumentException exception) {
            if (exception.reason() != Reason.ASSET_DUPLICATE) {
                throw exception;
            }
            // 같은 키의 동시 확정이 먼저 커밋했다. 진 쪽 트랜잭션은 롤백됐으므로 새로 읽어 같은 소유 규칙으로 판정한다
            return images.findConfirmed(pageId, actorId, key)
                .orElseThrow(() -> new PageDocumentException(Reason.IMAGE_STORAGE));
        }
    }
}
