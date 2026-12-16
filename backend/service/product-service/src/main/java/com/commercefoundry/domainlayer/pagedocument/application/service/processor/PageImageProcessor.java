package com.commercefoundry.domainlayer.pagedocument.application.service.processor;

import com.commercefoundry.domainlayer.pagedocument.application.info.PageImageInfo;
import com.commercefoundry.domainlayer.pagedocument.application.port.out.PageDocumentRepositoryPort;
import com.commercefoundry.domainlayer.pagedocument.application.port.out.PageImageStoragePort;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException.Reason;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageImageAsset;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageImageFormat;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageImageUploadKey;
import java.time.Clock;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 페이지 이미지 업로드 발급 · 확정과 관리자 미리보기 (#75). 스토리지 I/O 는 트랜잭션 밖에서 하고, 원장 읽기 · 쓰기만 메서드별 짧은 트랜잭션이다 —
 * Facade 가 단계마다 이 빈을 불러 프록시를 거친다.
 */
@Slf4j
@Component
public class PageImageProcessor {
    /**
     * 미리보기는 객체 전체(최대 10 MiB)를 메모리에 올려 응답을 다 쓸 때까지 쥔다. 동시 미리보기 수를 묶어 힙을 지키고,
     * 기다려도 자리가 없으면 {@code Retry-After} 를 붙인 503 이다.
     */
    static final int PREVIEW_CONCURRENCY = 4;
    static final Duration PREVIEW_WAIT = Duration.ofSeconds(2);

    private final PageDocumentRepositoryPort repository;
    private final PageImageStoragePort storage;
    private final Clock clock;
    private final Semaphore previewPermits;
    private final Duration previewWait;

    @Autowired
    public PageImageProcessor(PageDocumentRepositoryPort repository, PageImageStoragePort storage, Clock clock) {
        this(repository, storage, clock, new Semaphore(PREVIEW_CONCURRENCY), PREVIEW_WAIT);
    }

    PageImageProcessor(
        PageDocumentRepositoryPort repository, PageImageStoragePort storage, Clock clock,
        Semaphore previewPermits, Duration previewWait
    ) {
        this.repository = repository;
        this.storage = storage;
        this.clock = clock;
        this.previewPermits = previewPermits;
        this.previewWait = previewWait;
    }

    public PageImageUploadKey parseKey(String value) {
        return PageImageUploadKey.parse(value);
    }

    @Transactional(readOnly = true)
    public void requirePage(long pageId) {
        ensurePage(pageId);
    }

    /** 서명은 로컬 연산이다. 페이지 확인은 Facade 가 먼저 부른다. */
    public PageImageInfo.Ticket issue(long pageId, long actorId, String contentType, long contentLength) {
        PageImageFormat format = PageImageFormat.ofContentType(contentType)
            .orElseThrow(() -> new PageDocumentException(Reason.IMAGE_FORMAT));
        if (!PageImageFormat.allowsSize(contentLength)) {
            throw new PageDocumentException(Reason.IMAGE_SIZE);
        }
        var key = new PageImageUploadKey(UUID.randomUUID(), format);
        var ticket = storage.issue(pageId, actorId, key, contentLength);
        return new PageImageInfo.Ticket(key.value(), ticket.uploadUrl(), ticket.method(), ticket.headers(), ticket.expiresAt());
    }

    /** 확정의 첫 읽기. 페이지 확인(없으면 404 001)과 같은 키의 원장 조회를 한 읽기 트랜잭션 · 한 커넥션으로 묶는다. */
    @Transactional(readOnly = true)
    public Optional<PageImageAsset> requirePageAndFindConfirmed(long pageId, long actorId, PageImageUploadKey key) {
        ensurePage(pageId);
        return confirmed(pageId, actorId, key);
    }

    /** 동시 확정에 진 뒤의 다시 읽기. 판정은 {@link #requirePageAndFindConfirmed} 와 같다. */
    @Transactional(readOnly = true)
    public Optional<PageImageAsset> findConfirmed(long pageId, long actorId, PageImageUploadKey key) {
        return confirmed(pageId, actorId, key);
    }

    /** 원본을 검증해 비공개 객체로 복사하고, 넣을 원장 행을 만든다. 자산 아이디는 업로드 키와 별개로 서버가 새로 만든다. */
    public PageImageAsset copyToPage(long pageId, long actorId, PageImageUploadKey key) {
        var stored = storage.copyToPage(pageId, actorId, key);
        return new PageImageAsset(UUID.randomUUID(), key.id(), pageId, key.format(), stored.contentLength(), stored.objectKey(),
            actorId, clock.instant().truncatedTo(ChronoUnit.MICROS));
    }

    /** 같은 키의 동시 확정에 지면 {@code ASSET_DUPLICATE} 로 롤백된다. 호출한 쪽이 새로 읽어 판정한다. */
    @Transactional(timeout = 5)
    public void record(PageImageAsset asset) {
        repository.insertImageAsset(asset);
    }

    @Transactional(readOnly = true)
    public PageImageAsset requireAsset(long pageId, String assetId) {
        return PageImageAsset.parseId(assetId)
            .flatMap(id -> repository.findImageAsset(pageId, id))
            .orElseThrow(() -> new PageDocumentException(Reason.ASSET_NOT_FOUND));
    }

    /**
     * 동시 읽기 자리를 잡고 객체를 읽어 임대로 돌려준다. 자리는 바이트가 응답에 다 쓰일 때까지 쥐고 있어야 힙 상한(자리 수 × 10 MiB)이 지켜지므로
     * 성공하면 돌려주지 않고 임대의 {@code close} 에 맡긴다. 읽기가 실패하면 여기서 돌려준다.
     */
    public PageImageInfo.Preview read(PageImageAsset asset) {
        acquirePreviewPermit(asset);
        boolean leased = false;
        try {
            byte[] bytes = storage.read(asset.objectKey(), asset.contentLength()).orElseThrow(() -> {
                // 원장 행은 있는데 객체가 없거나 크기가 다르다. 객체 키 · URL 은 남기지 않는다
                log.error("page image object missing or altered. pageId={}, assetId={}", asset.pageId(), asset.assetId());
                return new PageDocumentException(Reason.IMAGE_STORAGE);
            });
            var preview = new PageImageInfo.Preview(asset.format().contentType(), bytes, previewPermits::release);
            leased = true;
            return preview;
        } finally {
            if (!leased) {
                previewPermits.release();
            }
        }
    }

    private void ensurePage(long pageId) {
        if (repository.findById(pageId).isEmpty()) {
            throw new PageDocumentException(Reason.NOT_FOUND);
        }
    }

    /**
     * 같은 업로드 키로 이미 확정한 행. 같은 페이지 · 같은 운영자 · 같은 형식이면 그 행을 그대로 돌려주고(스토리지를 읽지 않는다),
     * 남의 키면 없는 업로드와 같은 404 다.
     */
    private Optional<PageImageAsset> confirmed(long pageId, long actorId, PageImageUploadKey key) {
        var found = repository.findImageAssetByUploadKey(key.id());
        if (found.isPresent() && !found.get().confirmedBy(pageId, actorId, key)) {
            throw new PageDocumentException(Reason.UPLOAD_NOT_FOUND);
        }
        return found;
    }

    private void acquirePreviewPermit(PageImageAsset asset) {
        boolean acquired;
        try {
            acquired = previewPermits.tryAcquire(previewWait.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new PageDocumentException(Reason.IMAGE_STORAGE);
        }
        if (!acquired) {
            // 포화는 장애가 아니라 혼잡이다. 객체 키는 남기지 않는다
            log.warn("page image preview saturated. pageId={}, assetId={}", asset.pageId(), asset.assetId());
            throw new PageDocumentException(Reason.PREVIEW_BUSY);
        }
    }
}
