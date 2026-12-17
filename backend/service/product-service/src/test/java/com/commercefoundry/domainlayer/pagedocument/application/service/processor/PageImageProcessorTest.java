package com.commercefoundry.domainlayer.pagedocument.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.commercefoundry.domainlayer.adminaudit.application.service.processor.ProductAdminAuditProcessor;
import com.commercefoundry.domainlayer.pagedocument.adapter.in.admin.presenter.PageImageAdminPresenter;
import com.commercefoundry.domainlayer.pagedocument.adapter.in.web.presenter.PageDocumentWebPresenter;
import com.commercefoundry.domainlayer.pagedocument.application.exception.PageDocumentAdminException;
import com.commercefoundry.domainlayer.pagedocument.application.exception.PageDocumentErrorCode;
import com.commercefoundry.domainlayer.pagedocument.application.exception.PageDocumentWebException;
import com.commercefoundry.domainlayer.pagedocument.application.port.out.PageDocumentRepositoryPort;
import com.commercefoundry.domainlayer.pagedocument.application.port.out.PageImageStoragePort;
import com.commercefoundry.domainlayer.pagedocument.application.port.out.query.PageImageQueryResult;
import com.commercefoundry.domainlayer.pagedocument.application.service.PageImageAdminFacade;
import com.commercefoundry.domainlayer.pagedocument.application.service.PageImageWebFacade;
import com.commercefoundry.domainlayer.pagedocument.domain.model.Page;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException.Reason;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageImageAsset;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageImageFormat;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageImageUploadKey;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageSlug;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;

/**
 * 페이지 이미지 업로드 발급 · 확정 · 미리보기 (#75). 실제 Facade · Processor · Presenter 를 저장소 · 스토리지 포트 목 위에 올려
 * 멱등 재확정 · 남의 키 · 동시 확정의 유일 제약 경합 · 미리보기 동시 읽기 상한과 감사 대상을 본다.
 * 익명 게시 이미지 조회는 Web Facade 로 같은 Processor 를 불러 바이트 가중 자리 · 대기자 상한 · 미리보기와의 분리를 본다.
 */
class PageImageProcessorTest {
    private static final long PAGE = 9007199254741301L;
    private static final long ACTOR = 41L;
    private static final UUID UPLOAD = UUID.fromString("0e7b3a9c-5d21-4f6a-8b3e-2c1d9f0a7b64");
    private static final UUID ASSET = UUID.fromString("3c2b1a09-8f7e-4d6c-9b5a-0123456789ab");
    private static final String UPLOAD_KEY = UPLOAD + ".webp";
    private static final String OBJECT_KEY = "page-media/" + PAGE + "/" + "c".repeat(64) + ".webp";
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-16T00:00:00.123456789Z"), ZoneOffset.UTC);
    private static final byte[] WEBP = {'R', 'I', 'F', 'F', 0, 0, 0, 0, 'W', 'E', 'B', 'P'};
    private static final PageSlug SLUG = new PageSlug("image-page");

    private final PageDocumentRepositoryPort repository = mock(PageDocumentRepositoryPort.class);
    private final PageImageStoragePort storage = mock(PageImageStoragePort.class);
    private final ProductAdminAuditProcessor audit = mock(ProductAdminAuditProcessor.class);
    private final PageImageAdminFacade facade = facade(new Semaphore(4), Duration.ofSeconds(2));

    @BeforeEach
    void pageExists() {
        given(repository.findById(PAGE)).willReturn(Optional.of(new Page(PAGE, SLUG, 1)));
    }

    private PageImageAdminFacade facade(Semaphore permits, Duration wait) {
        return new PageImageAdminFacade(new PageImageProcessor(repository, storage, CLOCK, permits, wait), new PageImageAdminPresenter(), audit);
    }

    @Test
    void parsesOnlyLowercaseCanonicalUuidBasenamesWithAnImageExtension() {
        var key = PageImageUploadKey.parse(UPLOAD_KEY);
        assertThat(key.id()).isEqualTo(UPLOAD);
        assertThat(key.format()).isEqualTo(PageImageFormat.WEBP);
        assertThat(key.value()).isEqualTo(UPLOAD_KEY);
        assertThat(key.sourceKey(PAGE, ACTOR)).isEqualTo("uploads/page-media/" + PAGE + "/" + ACTOR + "/" + UPLOAD_KEY);
        assertThat(key.toString()).doesNotContain(UPLOAD.toString());
        assertThat(PageImageUploadKey.parse(UPLOAD + ".jpg").format()).isEqualTo(PageImageFormat.JPEG);
        for (String invalid : new String[] {UPLOAD.toString().toUpperCase() + ".png", UPLOAD + ".PNG", UPLOAD + ".jpeg", UPLOAD + ".gif",
            UPLOAD + ".mp4", UPLOAD.toString(), "0e7b3a9c-5d21-4f6a-8b3e-2c1d9f0a7b6.png", "../" + UPLOAD_KEY, UPLOAD + ".png/x", ""}) {
            assertThatThrownBy(() -> PageImageUploadKey.parse(invalid)).as(invalid)
                .isInstanceOfSatisfying(PageDocumentException.class, exception -> assertThat(exception.reason()).isEqualTo(Reason.UPLOAD_KEY));
        }
        assertThat(PageImageAsset.parseId(ASSET.toString())).hasValue(ASSET);
        assertThat(PageImageAsset.parseId(ASSET.toString().toUpperCase())).isEmpty();
        assertThat(PageImageAsset.parseId("1-1-1-1-1")).isEmpty();
        assertThat(PageImageFormat.ofContentType(" IMAGE/WEBP ")).hasValue(PageImageFormat.WEBP);
        assertThat(PageImageFormat.ofContentType("image/jpg")).isEmpty();
        assertThat(PageImageFormat.ofContentType("image/png;charset=binary")).isEmpty();
    }

    @Test
    void issuesANewUploadKeyForAnExistingPageAndAuditsThePage() {
        given(storage.issue(eq(PAGE), eq(ACTOR), any(), eq(1024L))).willReturn(
            new PageImageQueryResult.Ticket("https://storage.example.com/private?signature=secret", "PUT", Map.of("Content-Type", "image/png"), Instant.EPOCH));

        var ticket = facade.issue(PAGE, ACTOR, " IMAGE/PNG ", 1024);

        var key = ArgumentCaptor.forClass(PageImageUploadKey.class);
        verify(storage).issue(eq(PAGE), eq(ACTOR), key.capture(), eq(1024L));
        assertThat(key.getValue().format()).isEqualTo(PageImageFormat.PNG);
        assertThat(ticket.uploadKey()).isEqualTo(key.getValue().value()).matches(PageImageUploadKey.BASENAME_REGEX);
        assertThat(ticket.headers()).containsEntry("Content-Type", "image/png");
        verify(audit).pageImageUploadIssued(ACTOR, PAGE, true);
    }

    @Test
    void issueRejectsAMissingPageAndUnsupportedInputWithoutSigning() {
        fails(() -> facade.issue(PAGE + 1, ACTOR, "image/png", 1024), PageDocumentErrorCode.NOT_FOUND);
        fails(() -> facade.issue(PAGE, ACTOR, "image/gif", 1024), PageDocumentErrorCode.IMAGE_FORMAT);
        fails(() -> facade.issue(PAGE, ACTOR, "image/png", 0), PageDocumentErrorCode.IMAGE_SIZE);
        fails(() -> facade.issue(PAGE, ACTOR, "image/png", PageImageFormat.MAX_CONTENT_LENGTH + 1), PageDocumentErrorCode.IMAGE_SIZE);
        verifyNoInteractions(storage);
        verify(audit).pageImageUploadIssued(ACTOR, PAGE + 1, false);
        verify(audit, times(3)).pageImageUploadIssued(ACTOR, PAGE, false);
    }

    @Test
    void confirmCopiesVerifiedBytesAndRecordsAServerGeneratedAssetId() {
        given(storage.copyToPage(eq(PAGE), eq(ACTOR), any())).willReturn(new PageImageQueryResult.Stored(OBJECT_KEY, 12));

        var confirmed = facade.confirm(PAGE, ACTOR, UPLOAD_KEY);

        var recorded = ArgumentCaptor.forClass(PageImageAsset.class);
        verify(repository).insertImageAsset(recorded.capture());
        var asset = recorded.getValue();
        assertThat(asset.assetId()).isNotEqualTo(UPLOAD);
        assertThat(asset.uploadKey()).isEqualTo(UPLOAD);
        assertThat(asset.pageId()).isEqualTo(PAGE);
        assertThat(asset.uploadedBy()).isEqualTo(ACTOR);
        assertThat(asset.format()).isEqualTo(PageImageFormat.WEBP);
        assertThat(asset.objectKey()).isEqualTo(OBJECT_KEY);
        assertThat(asset.contentLength()).isEqualTo(12);
        assertThat(asset.createdAt()).isEqualTo(Instant.parse("2026-12-16T00:00:00.123456Z"));
        assertThat(asset.toString()).doesNotContain(OBJECT_KEY, UPLOAD.toString());
        assertThat(confirmed.assetId()).isEqualTo(asset.assetId().toString());
        assertThat(confirmed.contentType()).isEqualTo("image/webp");
        assertThat(confirmed.contentLength()).isEqualTo(12);
        verify(audit).pageImageUploadConfirmed(ACTOR, PAGE, true);
        // 페이지 확인과 첫 원장 조회는 한 읽기(requirePageAndFindConfirmed)다. 페이지는 한 번만 읽는다
        verify(repository).findById(PAGE);
        verify(repository).findImageAssetByUploadKey(UPLOAD);
    }

    @Test
    void reconfirmingTheSameKeyReturnsTheRecordedAssetWithoutStorageIo() {
        given(repository.findImageAssetByUploadKey(UPLOAD)).willReturn(Optional.of(asset(PAGE, ACTOR, PageImageFormat.WEBP)));

        var confirmed = facade.confirm(PAGE, ACTOR, UPLOAD_KEY);

        assertThat(confirmed.assetId()).isEqualTo(ASSET.toString());
        verifyNoInteractions(storage);
        verify(repository, never()).insertImageAsset(any());
        verify(audit).pageImageUploadConfirmed(ACTOR, PAGE, true);
    }

    @Test
    void anotherPageActorOrFormatOfTheSameUploadIsAMissingUpload() {
        for (PageImageAsset foreign : new PageImageAsset[] {
            asset(PAGE + 1, ACTOR, PageImageFormat.WEBP), asset(PAGE, ACTOR + 1, PageImageFormat.WEBP), asset(PAGE, ACTOR, PageImageFormat.PNG)}) {
            given(repository.findImageAssetByUploadKey(UPLOAD)).willReturn(Optional.of(foreign));
            fails(() -> facade.confirm(PAGE, ACTOR, UPLOAD_KEY), PageDocumentErrorCode.UPLOAD_NOT_FOUND);
        }
        verifyNoInteractions(storage);
        verify(repository, never()).insertImageAsset(any());
    }

    @Test
    void confirmChecksTheKeyThenThePageAndAuditsThePageNotTheUpload() {
        fails(() -> facade.confirm(PAGE, ACTOR, "not-a-key.png"), PageDocumentErrorCode.UPLOAD_KEY);
        fails(() -> facade.confirm(PAGE + 1, ACTOR, UPLOAD_KEY), PageDocumentErrorCode.NOT_FOUND);
        verify(repository, never()).findImageAssetByUploadKey(any());
        verifyNoInteractions(storage);
        verify(audit).pageImageUploadConfirmed(ACTOR, PAGE, false);
        verify(audit).pageImageUploadConfirmed(ACTOR, PAGE + 1, false);
    }

    @Test
    void storageFailuresDuringConfirmLeaveTheLedgerUntouched() {
        willThrow(new PageDocumentException(Reason.UPLOAD_CHANGED)).given(storage).copyToPage(eq(PAGE), eq(ACTOR), any());
        fails(() -> facade.confirm(PAGE, ACTOR, UPLOAD_KEY), PageDocumentErrorCode.UPLOAD_CHANGED);
        willThrow(new PageDocumentException(Reason.IMAGE_STORAGE)).given(storage).copyToPage(eq(PAGE), eq(ACTOR), any());
        fails(() -> facade.confirm(PAGE, ACTOR, UPLOAD_KEY), PageDocumentErrorCode.IMAGE_STORAGE);
        verify(repository, never()).insertImageAsset(any());
        verify(audit, times(2)).pageImageUploadConfirmed(ACTOR, PAGE, false);
    }

    @Test
    void losingAConcurrentConfirmRereadsTheWinnerAndAppliesTheOwnershipRule() {
        given(storage.copyToPage(eq(PAGE), eq(ACTOR), any())).willReturn(new PageImageQueryResult.Stored(OBJECT_KEY, 12));
        willThrow(new PageDocumentException(Reason.ASSET_DUPLICATE)).given(repository).insertImageAsset(any());

        given(repository.findImageAssetByUploadKey(UPLOAD)).willReturn(Optional.empty(), Optional.of(asset(PAGE, ACTOR, PageImageFormat.WEBP)));
        assertThat(facade.confirm(PAGE, ACTOR, UPLOAD_KEY).assetId()).isEqualTo(ASSET.toString());

        given(repository.findImageAssetByUploadKey(UPLOAD)).willReturn(Optional.empty(), Optional.of(asset(PAGE, ACTOR + 1, PageImageFormat.WEBP)));
        fails(() -> facade.confirm(PAGE, ACTOR, UPLOAD_KEY), PageDocumentErrorCode.UPLOAD_NOT_FOUND);

        // 유일 제약에 졌는데 다시 읽어도 없으면(객체 키 경합 뒤 롤백 등) 재시도할 수 있는 503 이다
        given(repository.findImageAssetByUploadKey(UPLOAD)).willReturn(Optional.empty(), Optional.empty());
        fails(() -> facade.confirm(PAGE, ACTOR, UPLOAD_KEY), PageDocumentErrorCode.IMAGE_STORAGE);
    }

    @Test
    void previewServesTheLedgerMimeAndBytesOfThisPagesAssetAndHoldsAPermitUntilClosed() {
        given(repository.findImageAsset(PAGE, ASSET)).willReturn(Optional.of(asset(PAGE, ACTOR, PageImageFormat.WEBP)));
        given(storage.read(OBJECT_KEY, 12)).willReturn(Optional.of(WEBP));
        var permits = new Semaphore(4);
        var leasing = facade(permits, Duration.ofMillis(10));

        var preview = leasing.preview(PAGE, ASSET.toString());

        assertThat(preview.contentType()).isEqualTo("image/webp");
        assertThat(preview.bytes()).isEqualTo(WEBP);
        // 바이트를 응답에 다 쓸 때까지 자리를 쥔다. 닫기는 한 번만 돌려준다
        assertThat(permits.availablePermits()).isEqualTo(3);
        preview.close();
        preview.close();
        assertThat(permits.availablePermits()).isEqualTo(4);
        verifyNoInteractions(audit);
    }

    @ParameterizedTest
    @ValueSource(strings = {"3C2B1A09-8F7E-4D6C-9B5A-0123456789AB", "3c2b1a09-8f7e-4d6c-9b5a-0123456789a", "not-an-id", ""})
    void previewTreatsMalformedAssetIdsAsMissingWithoutQuerying(String assetId) {
        fails(() -> facade.preview(PAGE, assetId), PageDocumentErrorCode.ASSET_NOT_FOUND);
        verify(repository, never()).findImageAsset(anyLong(), any());
        verifyNoInteractions(storage);
    }

    @Test
    void previewOfAnotherPagesAssetIsMissing() {
        given(repository.findImageAsset(PAGE, ASSET)).willReturn(Optional.empty());
        fails(() -> facade.preview(PAGE, ASSET.toString()), PageDocumentErrorCode.ASSET_NOT_FOUND);
        verifyNoInteractions(storage);
    }

    @Test
    void aMissingObjectBehindALedgerRowIsAServiceFailureLoggedWithoutTheObjectKey() {
        given(repository.findImageAsset(PAGE, ASSET)).willReturn(Optional.of(asset(PAGE, ACTOR, PageImageFormat.WEBP)));
        given(storage.read(OBJECT_KEY, 12)).willReturn(Optional.empty());
        var lines = processorLog(() -> fails(() -> facade.preview(PAGE, ASSET.toString()), PageDocumentErrorCode.IMAGE_STORAGE, false));
        assertThat(lines).singleElement().satisfies(line -> {
            assertThat(line.getLevel()).isEqualTo(Level.ERROR);
            assertThat(line.getFormattedMessage()).contains("pageId=" + PAGE, "assetId=" + ASSET).doesNotContain(OBJECT_KEY, "page-media");
            assertThat(line.getThrowableProxy()).isNull();
        });
    }

    @Test
    void saturatedPreviewsFailFastAsBusyAndAFailedReadReturnsItsPermit() {
        given(repository.findImageAsset(PAGE, ASSET)).willReturn(Optional.of(asset(PAGE, ACTOR, PageImageFormat.WEBP)));
        given(storage.read(OBJECT_KEY, 12)).willReturn(Optional.of(WEBP));

        // 포화는 장애가 아니라 혼잡이다 — 같은 503 030 이지만 busy 로 구분되고 WARN 한 줄(페이지 · 자산 아이디만)을 남긴다
        var saturated = facade(new Semaphore(0), Duration.ofMillis(10));
        var lines = processorLog(() -> fails(() -> saturated.preview(PAGE, ASSET.toString()), PageDocumentErrorCode.IMAGE_STORAGE, true));
        assertThat(lines).singleElement().satisfies(line -> {
            assertThat(line.getLevel()).isEqualTo(Level.WARN);
            assertThat(line.getFormattedMessage()).contains("pageId=" + PAGE, "assetId=" + ASSET).doesNotContain(OBJECT_KEY, "page-media");
        });
        verify(storage, never()).read(anyString(), anyLong());

        // 열린 미리보기가 하나뿐인 자리를 쥐고 있으면 다음 미리보기는 포화다. 닫으면 다시 받는다
        var permits = new Semaphore(1);
        var single = facade(permits, Duration.ofMillis(10));
        var held = single.preview(PAGE, ASSET.toString());
        fails(() -> single.preview(PAGE, ASSET.toString()), PageDocumentErrorCode.IMAGE_STORAGE, true);
        held.close();
        single.preview(PAGE, ASSET.toString()).close();

        // 읽기에 실패하면 임대 없이 자리를 바로 돌려준다
        given(storage.read(OBJECT_KEY, 12)).willReturn(Optional.empty());
        fails(() -> single.preview(PAGE, ASSET.toString()), PageDocumentErrorCode.IMAGE_STORAGE, false);
        willThrow(new PageDocumentException(Reason.IMAGE_STORAGE)).given(storage).read(OBJECT_KEY, 12);
        fails(() -> single.preview(PAGE, ASSET.toString()), PageDocumentErrorCode.IMAGE_STORAGE, false);
        assertThat(permits.availablePermits()).isOne();
    }

    @Test
    void publicReadPermitsRoundTheLedgerSizeUpToWholeMebibytes() {
        long mib = 1024L * 1024L;
        assertThat(PageImageProcessor.publicReadPermits(1)).isOne();
        assertThat(PageImageProcessor.publicReadPermits(mib)).isOne();
        assertThat(PageImageProcessor.publicReadPermits(mib + 1)).isEqualTo(2);
        assertThat(PageImageProcessor.publicReadPermits(PageImageFormat.MAX_CONTENT_LENGTH)).isEqualTo(10);
        // 가장 큰 이미지도 예산 안에 든다 — 예산보다 큰 요청은 영원히 자리를 얻지 못한다
        assertThat(PageImageProcessor.publicReadPermits(PageImageFormat.MAX_CONTENT_LENGTH)).isLessThanOrEqualTo(PageImageProcessor.PUBLIC_READ_BUDGET_MIB);
    }

    @Test
    void publishedImageServesTheLedgerMimeAndHoldsWeightedPermitsUntilClosed() {
        long length = 3L * 1024 * 1024 + 1;
        given(repository.findPublishedImageAsset(SLUG, ASSET)).willReturn(Optional.of(asset(PAGE, ACTOR, PageImageFormat.WEBP, length)));
        given(storage.read(OBJECT_KEY, length)).willReturn(Optional.of(WEBP));
        var budget = new Semaphore(PageImageProcessor.PUBLIC_READ_BUDGET_MIB, true);
        var web = webFacade(budget, Duration.ofMillis(10), 64);

        var image = web.getPublishedImage(SLUG.value(), ASSET.toString());

        assertThat(image.contentType()).isEqualTo("image/webp");
        assertThat(image.bytes()).isEqualTo(WEBP);
        assertThat(image.toString()).doesNotContain(OBJECT_KEY);
        // 3 MiB + 1 바이트는 자리 넷이다. 응답을 다 쓸 때까지 쥐고, 닫기는 한 번만 돌려준다
        assertThat(budget.availablePermits()).isEqualTo(PageImageProcessor.PUBLIC_READ_BUDGET_MIB - 4);
        image.close();
        image.close();
        assertThat(budget.availablePermits()).isEqualTo(PageImageProcessor.PUBLIC_READ_BUDGET_MIB);
        verifyNoInteractions(audit);
    }

    @Test
    void publishedImageRejectsMalformedInputBeforeQueryingAndHidesWhyAnAssetIsNotPublished() {
        var web = webFacade(new Semaphore(PageImageProcessor.PUBLIC_READ_BUDGET_MIB, true), Duration.ofMillis(10), 64);
        for (String slug : new String[] {"Image-Page", "image--page", "-image", "a".repeat(81), ""}) {
            webFails(() -> web.getPublishedImage(slug, ASSET.toString()), PageDocumentErrorCode.SLUG, false);
        }
        for (String assetId : new String[] {ASSET.toString().toUpperCase(), "3c2b1a09-8f7e-4d6c-9b5a-0123456789a", "not-an-id", ""}) {
            webFails(() -> web.getPublishedImage(SLUG.value(), assetId), PageDocumentErrorCode.ASSET_NOT_FOUND, false);
        }
        verify(repository, never()).findPublishedImageAsset(any(), any());

        // 미게시 · 이전 게시본에만 있음 · 다른 페이지 · 없는 자산은 저장소가 모두 비워 돌려준다 — 같은 404 이고 스토리지를 읽지 않는다
        given(repository.findPublishedImageAsset(SLUG, ASSET)).willReturn(Optional.empty());
        webFails(() -> web.getPublishedImage(SLUG.value(), ASSET.toString()), PageDocumentErrorCode.ASSET_NOT_FOUND, false);
        verifyNoInteractions(storage);
    }

    @Test
    void saturatedPublicReadsAreBusyWithoutStarvingPreviewsAndAFailedReadReturnsItsPermits() {
        given(repository.findPublishedImageAsset(SLUG, ASSET)).willReturn(Optional.of(asset(PAGE, ACTOR, PageImageFormat.WEBP)));
        given(repository.findImageAsset(PAGE, ASSET)).willReturn(Optional.of(asset(PAGE, ACTOR, PageImageFormat.WEBP)));
        given(storage.read(OBJECT_KEY, 12)).willReturn(Optional.of(WEBP));

        // 익명 자리가 하나도 없어도 미리보기는 자기 자리로 읽는다
        var previewPermits = new Semaphore(4);
        var processor = new PageImageProcessor(repository, storage, CLOCK, PageImageProcessor.ReadGate.preview(previewPermits, Duration.ofMillis(10)),
            PageImageProcessor.ReadGate.publicRead(new Semaphore(0, true), Duration.ofMillis(10), 64));
        var web = new PageImageWebFacade(processor, new PageDocumentWebPresenter());
        var lines = processorLog(() -> webFails(() -> web.getPublishedImage(SLUG.value(), ASSET.toString()), PageDocumentErrorCode.IMAGE_STORAGE, true));
        // 누구나 부를 수 있는 경로라 익명 포화는 DEBUG 로만 남긴다
        assertThat(lines).singleElement().satisfies(line -> {
            assertThat(line.getLevel()).isEqualTo(Level.DEBUG);
            assertThat(line.getFormattedMessage()).contains("public read", "pageId=" + PAGE, "assetId=" + ASSET).doesNotContain(OBJECT_KEY, "page-media");
        });
        verify(storage, never()).read(anyString(), anyLong());
        new PageImageAdminFacade(processor, new PageImageAdminPresenter(), audit).preview(PAGE, ASSET.toString()).close();
        assertThat(previewPermits.availablePermits()).isEqualTo(4);

        // 읽기에 실패하면 임대 없이 자리를 바로 돌려준다
        var budget = new Semaphore(PageImageProcessor.PUBLIC_READ_BUDGET_MIB, true);
        var failing = webFacade(budget, Duration.ofMillis(10), 64);
        given(storage.read(OBJECT_KEY, 12)).willReturn(Optional.empty());
        webFails(() -> failing.getPublishedImage(SLUG.value(), ASSET.toString()), PageDocumentErrorCode.IMAGE_STORAGE, false);
        willThrow(new PageDocumentException(Reason.IMAGE_STORAGE)).given(storage).read(OBJECT_KEY, 12);
        webFails(() -> failing.getPublishedImage(SLUG.value(), ASSET.toString()), PageDocumentErrorCode.IMAGE_STORAGE, false);
        assertThat(budget.availablePermits()).isEqualTo(PageImageProcessor.PUBLIC_READ_BUDGET_MIB);
    }

    @Test
    void publicReadsBeyondTheInFlightLimitFailFastWhileEarlierWaitersKeepTheirTurn() throws Exception {
        given(repository.findPublishedImageAsset(SLUG, ASSET)).willReturn(Optional.of(asset(PAGE, ACTOR, PageImageFormat.WEBP)));
        given(storage.read(OBJECT_KEY, 12)).willReturn(Optional.of(WEBP));
        var budget = new Semaphore(0, true);
        var web = webFacade(budget, Duration.ofSeconds(10), 1);

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<byte[]> waiting = pool.submit(() -> {
                try (var image = web.getPublishedImage(SLUG.value(), ASSET.toString())) {
                    return image.bytes();
                }
            });
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!budget.hasQueuedThreads() && System.nanoTime() < deadline) {
                Thread.sleep(5);
            }
            assertThat(budget.hasQueuedThreads()).isTrue();

            // 요청 합 상한(1)이 차 있으면 기다리지 않고 바로 포화다
            long started = System.nanoTime();
            webFails(() -> web.getPublishedImage(SLUG.value(), ASSET.toString()), PageDocumentErrorCode.IMAGE_STORAGE, true);
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(2));

            // 자리가 나면 먼저 기다리던 요청이 받는다. 응답을 다 쓰면 자리를 돌려준다
            budget.release(PageImageProcessor.PUBLIC_READ_BUDGET_MIB);
            assertThat(waiting.get(5, TimeUnit.SECONDS)).isEqualTo(WEBP);
            assertThat(budget.availablePermits()).isEqualTo(PageImageProcessor.PUBLIC_READ_BUDGET_MIB);
            web.getPublishedImage(SLUG.value(), ASSET.toString()).close();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void requestsHoldingPermitsCountTowardTheInFlightLimitUntilTheLeaseCloses() {
        given(repository.findPublishedImageAsset(SLUG, ASSET)).willReturn(Optional.of(asset(PAGE, ACTOR, PageImageFormat.WEBP)));
        given(storage.read(OBJECT_KEY, 12)).willReturn(Optional.of(WEBP));
        var budget = new Semaphore(PageImageProcessor.PUBLIC_READ_BUDGET_MIB, true);
        var web = webFacade(budget, Duration.ofSeconds(10), 2);

        // 바이트 예산은 남아도, 자리를 쥔 요청이 상한(2)을 채우면 세 번째는 기다리지 않고 포화다 — 스레드 점유를 묶는다
        var first = web.getPublishedImage(SLUG.value(), ASSET.toString());
        var second = web.getPublishedImage(SLUG.value(), ASSET.toString());
        long started = System.nanoTime();
        webFails(() -> web.getPublishedImage(SLUG.value(), ASSET.toString()), PageDocumentErrorCode.IMAGE_STORAGE, true);
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(2));

        // 임대를 닫으면 요청 합에서 빠져 다음 요청이 들어온다. 두 번 닫아도 한 번만 뺀다
        first.close();
        first.close();
        web.getPublishedImage(SLUG.value(), ASSET.toString()).close();
        second.close();
        assertThat(budget.availablePermits()).isEqualTo(PageImageProcessor.PUBLIC_READ_BUDGET_MIB);

        // 읽기 실패도 요청 합에서 뺀다
        given(storage.read(OBJECT_KEY, 12)).willReturn(Optional.empty());
        for (int i = 0; i < 3; i++) {
            webFails(() -> web.getPublishedImage(SLUG.value(), ASSET.toString()), PageDocumentErrorCode.IMAGE_STORAGE, false);
        }
    }

    private PageImageWebFacade webFacade(Semaphore budget, Duration wait, int maxInFlight) {
        var processor = new PageImageProcessor(repository, storage, CLOCK, PageImageProcessor.ReadGate.preview(new Semaphore(4), Duration.ofMillis(10)),
            PageImageProcessor.ReadGate.publicRead(budget, wait, maxInFlight));
        return new PageImageWebFacade(processor, new PageDocumentWebPresenter());
    }

    private static void webFails(Runnable action, PageDocumentErrorCode code, boolean busy) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(PageDocumentWebException.class, exception -> {
            assertThat(exception.getErrorCode()).isEqualTo(code);
            assertThat(exception.isBusy()).isEqualTo(busy);
        });
    }

    private static List<ILoggingEvent> processorLog(Runnable action) {
        var logger = (Logger) LoggerFactory.getLogger(PageImageProcessor.class);
        var lines = new ListAppender<ILoggingEvent>();
        var level = logger.getLevel();
        lines.start();
        logger.addAppender(lines);
        logger.setLevel(Level.DEBUG);
        try {
            action.run();
        } finally {
            logger.setLevel(level);
            logger.detachAppender(lines);
            lines.stop();
        }
        return lines.list;
    }

    private static PageImageAsset asset(long pageId, long uploadedBy, PageImageFormat format) {
        return asset(pageId, uploadedBy, format, 12);
    }

    private static PageImageAsset asset(long pageId, long uploadedBy, PageImageFormat format, long contentLength) {
        return new PageImageAsset(ASSET, UPLOAD, pageId, format, contentLength, OBJECT_KEY, uploadedBy, Instant.parse("2026-12-15T00:00:00Z"));
    }

    private static void fails(Runnable action, PageDocumentErrorCode code) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(PageDocumentAdminException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo(code));
    }

    private static void fails(Runnable action, PageDocumentErrorCode code, boolean busy) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(PageDocumentAdminException.class, exception -> {
            assertThat(exception.getErrorCode()).isEqualTo(code);
            assertThat(exception.isBusy()).isEqualTo(busy);
        });
    }
}
