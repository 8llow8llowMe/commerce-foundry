package com.commercefoundry.domainlayer.pagedocument;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.look.application.service.processor.LookProcessor;
import com.commercefoundry.domainlayer.pagedocument.application.exception.PageDocumentAdminException;
import com.commercefoundry.domainlayer.pagedocument.application.info.PageDocumentDraftInfo;
import com.commercefoundry.domainlayer.pagedocument.application.service.PageDocumentFacade;
import com.commercefoundry.domainlayer.pagedocument.application.service.processor.PageDocumentProcessor;
import com.commercefoundry.domainlayer.pagedocument.domain.model.Page;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException.Reason;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDraft;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PagePublication;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageSlug;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageVersion;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductLookupProcessor;
import com.commercefoundry.global.properties.PageDocumentProperties;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.HttpStatus;

/**
 * 스키마 2 쓰기 설정과 페이지 이미지 참조 검증 (#75). 생성 · 저장 · 게시 · 복원이 같은 검증을 거치고,
 * 이미지가 없는 문서는 자산 원장을 조회하지 않는다.
 */
@ExtendWith(MockitoExtension.class)
class PageDocumentFacadeTest {
    private static final long PAGE_ID = 9007199254741101L;
    private static final long ACTOR = 31L;
    private static final PageSlug SLUG = new PageSlug("image-page");
    private static final UUID ASSET = UUID.fromString("0e7b3a9c-5d21-4f6a-8b3e-2c1d9f0a7b64");
    private static final UUID OTHER_ASSET = UUID.fromString("9a1f2e3d-4c5b-4a69-8877-665544332211");
    private static final String V1 = "{\"schemaVersion\":1,\"blocks\":[]}";
    private static final String V2_EMPTY = "{\"schemaVersion\":2,\"blocks\":[]}";
    private static final String V2_IMAGES = "{\"schemaVersion\":2,\"blocks\":[" + image(ASSET) + ","
        + "{\"type\":\"group\",\"desktopSpan\":12,\"mobileSpan\":12,\"children\":[" + image(OTHER_ASSET) + "]}]}";

    @Mock
    private PageDocumentProcessor pages;

    @Mock
    private ProductLookupProcessor products;

    @Mock
    private LookProcessor looks;

    @Test
    void closedSchemaTwoRejectsEveryWritePathAsUnsupportedWithoutReadingAssets() {
        var facade = facade(false);
        for (String json : new String[] {V2_EMPTY, V2_IMAGES}) {
            failsWith(() -> facade.create(SLUG.value(), "제목", json, ACTOR), Reason.SCHEMA_VERSION);
            failsWith(() -> facade.append(PAGE_ID, 1, "제목", json, ACTOR), Reason.SCHEMA_VERSION);
            failsWith(() -> facade.append(SLUG.value(), 1, "제목", json, ACTOR), Reason.SCHEMA_VERSION);
        }

        given(pages.lockForWrite(PAGE_ID)).willReturn(new Page(PAGE_ID, SLUG, 2));
        given(pages.requireVersion(PAGE_ID, 2)).willReturn(version(2, 2, V2_IMAGES));
        failsWith(() -> facade.publish(PAGE_ID, 2, ACTOR), Reason.SCHEMA_VERSION);

        given(pages.findPublication(PAGE_ID, 1)).willReturn(Optional.of(publication(1)));
        given(pages.requireVersion(PAGE_ID, 1)).willReturn(version(1, 2, V2_EMPTY));
        failsWith(() -> facade.restorePublication(PAGE_ID, 1, 2, ACTOR), Reason.SCHEMA_VERSION);

        then(pages).should(never()).findImageAssetIds(anyLong(), any());
        then(pages).should(never()).create(any(), any(), anyLong());
        then(pages).should(never()).append(anyLong(), anyInt(), any(), anyLong());
        then(pages).should(never()).lockForWrite(any(PageSlug.class));
        then(pages).should(never()).recordPublication(any(), anyLong());
        then(pages).should(never()).appendToLockedPage(any(), anyInt(), any(), anyLong());
        verifyNoInteractions(products, looks);
    }

    @Test
    void schemaOneWritesNeverReadTheAssetLedgerWhetherOrNotSchemaTwoIsOpen() {
        for (boolean schemaV2WriteEnabled : new boolean[] {false, true}) {
            var facade = facade(schemaV2WriteEnabled);
            facade.create(SLUG.value(), "제목", V1, ACTOR);
            facade.append(PAGE_ID, 1, "제목", V1, ACTOR);
        }
        given(pages.lockForWrite(PAGE_ID)).willReturn(new Page(PAGE_ID, SLUG, 2));
        given(pages.findPublication(PAGE_ID, 2)).willReturn(Optional.empty());
        given(pages.requireVersion(PAGE_ID, 2)).willReturn(version(2, 1, V1));
        given(pages.findPublication(PAGE_ID, 1)).willReturn(Optional.of(publication(1)));
        given(pages.requireVersion(PAGE_ID, 1)).willReturn(version(1, 1, V1));
        var facade = facade(true);
        facade.publish(PAGE_ID, 2, ACTOR);
        facade.restorePublication(PAGE_ID, 1, 2, ACTOR);

        then(pages).should(never()).findImageAssetIds(anyLong(), any());
        then(pages).should().recordPublication(any(), eq(ACTOR));
        then(pages).should().appendToLockedPage(any(), eq(2), any(), eq(ACTOR));
    }

    @Test
    void openSchemaTwoSavesOnlyWhenEveryImageBelongsToThePage() {
        var facade = facade(true);
        given(pages.findImageAssetIds(PAGE_ID, Set.of(ASSET, OTHER_ASSET)))
            .willReturn(Set.of(ASSET))
            .willReturn(Set.of())
            .willReturn(Set.of(ASSET, OTHER_ASSET));
        // 없는 자산 하나 또는 다른 페이지의 자산(저장소가 걸러 비어 있다)은 거절하고 쓰지 않는다
        failsWith(() -> facade.append(PAGE_ID, 1, "제목", V2_IMAGES, ACTOR), Reason.ASSET_REFERENCE);
        failsWith(() -> facade.append(PAGE_ID, 1, "제목", V2_IMAGES, ACTOR), Reason.ASSET_REFERENCE);
        then(pages).should(never()).append(anyLong(), anyInt(), any(), anyLong());

        var saved = new PageDocumentDraftInfo(SLUG.value(), version(2, 2, V2_IMAGES));
        given(pages.append(eq(PAGE_ID), eq(1), any(), eq(ACTOR))).willReturn(saved);
        assertThat(facade.append(PAGE_ID, 1, "제목", V2_IMAGES, ACTOR)).isEqualTo(saved);
        var draft = ArgumentCaptor.forClass(PageDraft.class);
        then(pages).should().append(eq(PAGE_ID), eq(1), draft.capture(), eq(ACTOR));
        assertThat(draft.getValue().schemaVersion()).isEqualTo(2);
        assertThat(draft.getValue().assetIds()).containsExactlyInAnyOrder(ASSET, OTHER_ASSET);
    }

    @Test
    void openSchemaTwoCreateHasNoPageImagesYet() {
        var facade = facade(true);
        failsWith(() -> facade.create(SLUG.value(), "제목", V2_IMAGES, ACTOR), Reason.ASSET_REFERENCE);
        then(pages).should(never()).create(any(), any(), anyLong());

        facade.create(SLUG.value(), "제목", V2_EMPTY, ACTOR);
        var draft = ArgumentCaptor.forClass(PageDraft.class);
        then(pages).should().create(eq(SLUG), draft.capture(), eq(ACTOR));
        assertThat(draft.getValue().schemaVersion()).isEqualTo(2);
        then(pages).should(never()).findImageAssetIds(anyLong(), any());
    }

    @Test
    void openSchemaTwoSlugAppendChecksImagesAgainstTheLockedPage() {
        var facade = facade(true);
        var page = new Page(PAGE_ID, SLUG, 1);
        given(pages.lockForWrite(SLUG)).willReturn(page);
        given(pages.findImageAssetIds(PAGE_ID, Set.of(ASSET, OTHER_ASSET))).willReturn(Set.of(OTHER_ASSET)).willReturn(Set.of(ASSET, OTHER_ASSET));
        failsWith(() -> facade.append(SLUG.value(), 1, "제목", V2_IMAGES, ACTOR), Reason.ASSET_REFERENCE);
        then(pages).should(never()).appendToLockedPage(any(), anyInt(), any(), anyLong());

        var saved = version(2, 2, V2_IMAGES);
        given(pages.appendToLockedPage(eq(page), eq(1), any(), eq(ACTOR))).willReturn(new PageDocumentDraftInfo(SLUG.value(), saved));
        assertThat(facade.append(SLUG.value(), 1, "제목", V2_IMAGES, ACTOR)).isEqualTo(saved);
    }

    @Test
    void openSchemaTwoPublicationAndRestorationRevalidateStoredImagesForTheLockedPage() {
        var facade = facade(true);
        given(pages.lockForWrite(PAGE_ID)).willReturn(new Page(PAGE_ID, SLUG, 2));
        var latest = version(2, 2, V2_IMAGES);
        given(pages.findPublication(PAGE_ID, 2)).willReturn(Optional.empty());
        given(pages.requireVersion(PAGE_ID, 2)).willReturn(latest);
        given(pages.findPublication(PAGE_ID, 1)).willReturn(Optional.of(publication(1)));
        given(pages.requireVersion(PAGE_ID, 1)).willReturn(version(1, 2, V2_IMAGES));
        given(pages.findImageAssetIds(PAGE_ID, Set.of(ASSET, OTHER_ASSET)))
            .willReturn(Set.of(ASSET))
            .willReturn(Set.of(OTHER_ASSET))
            .willReturn(Set.of(ASSET, OTHER_ASSET));

        failsWith(() -> facade.publish(PAGE_ID, 2, ACTOR), Reason.ASSET_REFERENCE);
        failsWith(() -> facade.restorePublication(PAGE_ID, 1, 2, ACTOR), Reason.ASSET_REFERENCE);
        then(pages).should(never()).recordPublication(any(), anyLong());
        then(pages).should(never()).appendToLockedPage(any(), anyInt(), any(), anyLong());

        var published = new PagePublication(PAGE_ID, 2, ACTOR, Instant.parse("2026-12-16T00:00:00Z"));
        given(pages.recordPublication(latest, ACTOR)).willReturn(published);
        assertThat(facade.publish(PAGE_ID, 2, ACTOR)).isEqualTo(published);
    }

    @Test
    void schemaAndAssetFailuresMapToTheAdminErrorCodes() {
        var schema = new PageDocumentAdminException(new PageDocumentException(Reason.SCHEMA_VERSION)).getErrorCode();
        assertThat(schema.getCode()).isEqualTo("PAGE_DOCUMENT_105");
        var asset = new PageDocumentAdminException(new PageDocumentException(Reason.ASSET_REFERENCE)).getErrorCode();
        assertThat(asset.getCode()).isEqualTo("PAGE_DOCUMENT_112");
        assertThat(asset.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void schemaTwoWriteFlagBindsFromItsKebabCaseKeyAndStaysClosedWithoutIt() {
        var runner = new ApplicationContextRunner().withUserConfiguration(PropertiesOnly.class);
        runner.run(context -> assertThat(context.getBean(PageDocumentProperties.class).schemaV2WriteEnabled()).isFalse());
        runner.withPropertyValues("page-document.schema-v2-write-enabled=false")
            .run(context -> assertThat(context.getBean(PageDocumentProperties.class).schemaV2WriteEnabled()).isFalse());
        runner.withPropertyValues("page-document.schema-v2-write-enabled=true")
            .run(context -> assertThat(context.getBean(PageDocumentProperties.class).schemaV2WriteEnabled()).isTrue());
    }

    @EnableConfigurationProperties(PageDocumentProperties.class)
    static class PropertiesOnly {
    }

    private PageDocumentFacade facade(boolean schemaV2WriteEnabled) {
        return new PageDocumentFacade(pages, products, looks, new PageDocumentProperties(schemaV2WriteEnabled));
    }

    private static PageVersion version(int number, int schemaVersion, String json) {
        return new PageVersion(PAGE_ID, number, "저장본", schemaVersion, json, 702L, Instant.parse("2026-12-15T00:00:00Z"));
    }

    private static PagePublication publication(int version) {
        return new PagePublication(PAGE_ID, version, 702L, Instant.parse("2026-12-15T01:00:00Z"));
    }

    private static String image(UUID assetId) {
        return "{\"type\":\"image\",\"desktopSpan\":6,\"mobileSpan\":12,\"assetId\":\"" + assetId + "\",\"decorative\":true}";
    }

    private static void failsWith(Runnable action, Reason reason) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(PageDocumentException.class,
            exception -> assertThat(exception.reason()).isEqualTo(reason));
    }
}
