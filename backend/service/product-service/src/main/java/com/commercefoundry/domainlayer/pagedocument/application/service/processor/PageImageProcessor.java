package com.commercefoundry.domainlayer.pagedocument.application.service.processor;

import com.commercefoundry.domainlayer.pagedocument.application.info.PageImageInfo;
import com.commercefoundry.domainlayer.pagedocument.application.port.out.PageDocumentRepositoryPort;
import com.commercefoundry.domainlayer.pagedocument.application.port.out.PageImageStoragePort;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException.Reason;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageImageAsset;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageImageFormat;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageImageUploadKey;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageSlug;
import java.time.Clock;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.ToIntFunction;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 페이지 이미지 업로드 발급 · 확정, 관리자 미리보기와 익명 게시 이미지 조회 (#75). 스토리지 I/O 는 트랜잭션 밖에서 하고, 원장 읽기 · 쓰기만 메서드별
 * 짧은 트랜잭션이다 — Facade 가 단계마다 이 빈을 불러 프록시를 거친다.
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

    /**
     * 익명 게시 이미지 조회는 미리보기와 자리를 나눠 익명 트래픽이 운영자 미리보기를 굶기지 않게 한다. 바이트 가중 공정 세마포어로
     * 동시에 메모리에 올리는 크기 합을 80 MiB(1 MiB 단위 자리 80개, 미리보기 40 MiB 와 합쳐 prod 힙 약 17% · dev 약 22%)로 묶는다 —
     * 대부분인 1 MiB 이하 이미지는 자리 하나라 건수 상한(8건)보다 처리량이 크다. 원장이 크기를 미리 알아 읽기 전에 자리 수를 정한다.
     */
    static final int PUBLIC_READ_BUDGET_MIB = 80;
    static final long PUBLIC_READ_PERMIT_BYTES = 1024L * 1024L;
    /** 블록 상한 60장인 한 화면의 동시 요청이 빠지는 대기. 넘으면 {@code Retry-After} 를 붙인 503 이다. */
    static final Duration PUBLIC_READ_WAIT = Duration.ofSeconds(2);
    /**
     * 자리를 기다리거나 쥐고 있는 요청 합의 상한. 같은 Tomcat 풀(기본 200)이 주문용 internal 재고 API 도 처리하므로 이 경로가
     * 잡아 두는 스레드를 풀의 약 16% 로 묶는다 — 바이트 예산만으로는 1 MiB 이하 이미지가 80건까지 동시에 자리를 쥘 수 있다.
     * 넘으면 기다리지 않고 503 이다.
     */
    static final int PUBLIC_READ_MAX_IN_FLIGHT = 32;

    private final PageDocumentRepositoryPort repository;
    private final PageImageStoragePort storage;
    private final Clock clock;
    private final ReadGate previewGate;
    private final ReadGate publicGate;

    @Autowired
    public PageImageProcessor(PageDocumentRepositoryPort repository, PageImageStoragePort storage, Clock clock) {
        this(repository, storage, clock, ReadGate.preview(new Semaphore(PREVIEW_CONCURRENCY), PREVIEW_WAIT),
            ReadGate.publicRead(new Semaphore(PUBLIC_READ_BUDGET_MIB, true), PUBLIC_READ_WAIT, PUBLIC_READ_MAX_IN_FLIGHT));
    }

    PageImageProcessor(
        PageDocumentRepositoryPort repository, PageImageStoragePort storage, Clock clock,
        Semaphore previewPermits, Duration previewWait
    ) {
        this(repository, storage, clock, ReadGate.preview(previewPermits, previewWait),
            ReadGate.publicRead(new Semaphore(PUBLIC_READ_BUDGET_MIB, true), PUBLIC_READ_WAIT, PUBLIC_READ_MAX_IN_FLIGHT));
    }

    PageImageProcessor(PageDocumentRepositoryPort repository, PageImageStoragePort storage, Clock clock, ReadGate previewGate, ReadGate publicGate) {
        this.repository = repository;
        this.storage = storage;
        this.clock = clock;
        this.previewGate = previewGate;
        this.publicGate = publicGate;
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
     * 현재 게시본이 참조하는 자산 (익명 조회). 형식이 틀린 아이디는 DB 를 묻지 않는다. 미게시 · 이전 게시본에만 있음 · 다른 페이지 · 없는 자산은
     * 모두 같은 {@code ASSET_NOT_FOUND} 다 — 게시 여부를 따로 알려 주지 않는다.
     */
    @Transactional(readOnly = true)
    public PageImageAsset requirePublishedAsset(PageSlug slug, String assetId) {
        return PageImageAsset.parseId(assetId)
            .flatMap(id -> repository.findPublishedImageAsset(slug, id))
            .orElseThrow(() -> new PageDocumentException(Reason.ASSET_NOT_FOUND));
    }

    /** 관리자 미리보기의 읽기. 자리 · 임대 규칙은 {@link #read(PageImageAsset, ReadGate)} 와 같다. */
    public PageImageInfo.Preview read(PageImageAsset asset) {
        return read(asset, previewGate);
    }

    /** 익명 게시 이미지의 읽기. 미리보기와 나눈 바이트 가중 자리를 쓴다. */
    public PageImageInfo.Preview readPublished(PageImageAsset asset) {
        return read(asset, publicGate);
    }

    /**
     * 동시 읽기 자리를 잡고 객체를 읽어 임대로 돌려준다. 자리는 바이트가 응답에 다 쓰일 때까지 쥐고 있어야 힙 상한이 지켜지므로
     * 성공하면 돌려주지 않고 임대의 {@code close} 에 맡긴다. 읽기가 실패하면 여기서 돌려준다.
     */
    private PageImageInfo.Preview read(PageImageAsset asset, ReadGate gate) {
        int permits = gate.acquire(asset);
        boolean leased = false;
        try {
            byte[] bytes = storage.read(asset.objectKey(), asset.contentLength()).orElseThrow(() -> {
                // 원장 행은 있는데 객체가 없거나 크기가 다르다. 객체 키 · URL 은 남기지 않는다
                log.error("page image object missing or altered. pageId={}, assetId={}", asset.pageId(), asset.assetId());
                return new PageDocumentException(Reason.IMAGE_STORAGE);
            });
            var preview = new PageImageInfo.Preview(asset.format().contentType(), bytes, () -> gate.release(permits));
            leased = true;
            return preview;
        } finally {
            if (!leased) {
                gate.release(permits);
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

    /** 익명 조회가 잡는 자리 수 — 원장 크기를 1 MiB 단위로 올림한다(최소 1, 최대 10 MiB 면 10). */
    static int publicReadPermits(long contentLength) {
        return (int) Math.max(1, (contentLength + PUBLIC_READ_PERMIT_BYTES - 1) / PUBLIC_READ_PERMIT_BYTES);
    }

    /**
     * 동시 읽기 자리. 자산마다 잡을 자리 수와 대기 시간, 기다리거나 쥐고 있는 요청 합의 상한을 정한다. 그 상한을 넘거나 기다려도
     * 자리가 나지 않으면 {@code PREVIEW_BUSY}(503 030 + {@code Retry-After}) 다. 포화는 장애가 아니라 혼잡이다 — 미리보기는 WARN
     * 한 줄(페이지 · 자산 아이디만)을 남기고, 누구나 부를 수 있는 익명 조회는 폭주가 로그 양으로 번지지 않게 DEBUG 로 남긴다.
     */
    static final class ReadGate {
        private final String name;
        private final Semaphore permits;
        private final Duration wait;
        private final ToIntFunction<PageImageAsset> weight;
        private final int maxInFlight;
        private final boolean warnOnSaturation;
        private final AtomicInteger inFlight = new AtomicInteger();

        private ReadGate(
            String name, Semaphore permits, Duration wait, ToIntFunction<PageImageAsset> weight, int maxInFlight, boolean warnOnSaturation
        ) {
            this.name = name;
            this.permits = permits;
            this.wait = wait;
            this.weight = weight;
            this.maxInFlight = maxInFlight;
            this.warnOnSaturation = warnOnSaturation;
        }

        /** 미리보기 — 건당 자리 하나, 요청 합 상한 없음(자리 4개가 곧 상한이고 운영자 화면이라 동시 요청이 적다). */
        static ReadGate preview(Semaphore permits, Duration wait) {
            return new ReadGate("preview", permits, wait, asset -> 1, Integer.MAX_VALUE, true);
        }

        /** 익명 조회 — 원장 크기만큼(1 MiB 단위) 자리를 잡는다. 공정 세마포어여야 큰 이미지가 작은 이미지에 밀려 계속 굶지 않는다. */
        static ReadGate publicRead(Semaphore permits, Duration wait, int maxInFlight) {
            return new ReadGate("public read", permits, wait, asset -> publicReadPermits(asset.contentLength()), maxInFlight, false);
        }

        int acquire(PageImageAsset asset) {
            int count = weight.applyAsInt(asset);
            if (inFlight.incrementAndGet() > maxInFlight) {
                inFlight.decrementAndGet();
                saturated("in-flight limit exceeded", asset);
            }
            boolean acquired = false;
            try {
                acquired = permits.tryAcquire(count, wait.toMillis(), TimeUnit.MILLISECONDS);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new PageDocumentException(Reason.IMAGE_STORAGE);
            } finally {
                if (!acquired) {
                    inFlight.decrementAndGet();
                }
            }
            if (!acquired) {
                saturated("saturated", asset);
            }
            return count;
        }

        /** 자리를 돌려주고 요청 합에서 뺀다. 임대의 {@code close} 나 읽기 실패 때 한 번만 부른다. */
        void release(int count) {
            permits.release(count);
            inFlight.decrementAndGet();
        }

        int inFlight() {
            return inFlight.get();
        }

        private void saturated(String what, PageImageAsset asset) {
            // 객체 키는 남기지 않는다
            if (warnOnSaturation) {
                log.warn("page image {} {}. pageId={}, assetId={}", name, what, asset.pageId(), asset.assetId());
            } else {
                log.debug("page image {} {}. pageId={}, assetId={}", name, what, asset.pageId(), asset.assetId());
            }
            throw new PageDocumentException(Reason.PREVIEW_BUSY);
        }
    }
}
