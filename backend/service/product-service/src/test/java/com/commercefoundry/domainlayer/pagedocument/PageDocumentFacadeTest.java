package com.commercefoundry.domainlayer.pagedocument;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.look.application.service.processor.LookProcessor;
import com.commercefoundry.domainlayer.pagedocument.application.exception.PageDocumentAdminException;
import com.commercefoundry.domainlayer.pagedocument.application.port.out.PageDocumentRepositoryPort;
import com.commercefoundry.domainlayer.pagedocument.application.service.PageDocumentFacade;
import com.commercefoundry.domainlayer.pagedocument.application.service.processor.PageDocumentProcessor;
import com.commercefoundry.domainlayer.pagedocument.domain.model.Page;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException.Reason;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PagePublication;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageSlug;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageVersion;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductLookupProcessor;
import com.commercefoundry.global.properties.PageDocumentProperties;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.HttpStatus;

/**
 * 스키마 2 쓰기 설정과 페이지 이미지 참조 검증 (#75). 생성 · 저장 · 게시 · 복원이 같은 검증을 거치고, 이미지가 없는 문서는 자산 원장을 조회하지 않는다.
 * 실제 Facade · Processor 를 저장소 포트 목 위에 올려 자산 원장 조회 여부를 포트에서 확인한다.
 */
@ExtendWith(MockitoExtension.class)
class PageDocumentFacadeTest {
    private static final long PAGE_ID = 9007199254741101L;
    private static final long ACTOR = 31L;
    private static final PageSlug SLUG = new PageSlug("image-page");
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-16T00:00:00.123456789Z"), ZoneOffset.UTC);
    private static final UUID ASSET = UUID.fromString("0e7b3a9c-5d21-4f6a-8b3e-2c1d9f0a7b64");
    private static final UUID OTHER_ASSET = UUID.fromString("9a1f2e3d-4c5b-4a69-8877-665544332211");
    private static final Set<UUID> BOTH_ASSETS = Set.of(ASSET, OTHER_ASSET);
    private static final String ALT = "\"alt\":{\"ko\":\"겨울 생활한복 앞모습\",\"en\":\"Front view of a winter hanbok\"}";
    private static final String V1 = "{\"schemaVersion\":1,\"blocks\":[]}";
    private static final String V2_EMPTY = "{\"schemaVersion\":2,\"blocks\":[]}";
    // 장식 이미지와 국 · 영문 대체 텍스트를 가진 의미 있는 이미지를 함께 담는다
    private static final String V2_IMAGES = "{\"schemaVersion\":2,\"blocks\":[" + image(ASSET) + ","
        + "{\"type\":\"group\",\"desktopSpan\":12,\"mobileSpan\":12,\"children\":[" + meaningfulImage(OTHER_ASSET) + "]}]}";

    @Mock
    private PageDocumentRepositoryPort repository;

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

        given(repository.findByIdForUpdate(PAGE_ID)).willReturn(Optional.of(new Page(PAGE_ID, SLUG, 2)));
        given(repository.findVersion(PAGE_ID, 2)).willReturn(Optional.of(version(2, 2, V2_IMAGES)));
        failsWith(() -> facade.publish(PAGE_ID, 2, ACTOR), Reason.SCHEMA_VERSION);

        given(repository.findPublication(PAGE_ID, 1)).willReturn(Optional.of(publication(1)));
        given(repository.findVersion(PAGE_ID, 1)).willReturn(Optional.of(version(1, 2, V2_EMPTY)));
        failsWith(() -> facade.restorePublication(PAGE_ID, 1, 2, ACTOR), Reason.SCHEMA_VERSION);

        then(repository).should(never()).findImageAssetIds(anyLong(), any());
        then(repository).should(never()).findBySlugForUpdate(any());
        assertNoWrites();
        verifyNoInteractions(products, looks);
    }

    @Test
    void schemaOneWritesNeverReadTheAssetLedgerWhetherOrNotSchemaTwoIsOpen() {
        given(repository.findByIdForUpdate(PAGE_ID)).willReturn(Optional.of(new Page(PAGE_ID, SLUG, 2)));
        given(repository.findBySlugForUpdate(SLUG)).willReturn(Optional.of(new Page(PAGE_ID, SLUG, 2)));
        for (boolean schemaV2WriteEnabled : new boolean[] {false, true}) {
            var facade = facade(schemaV2WriteEnabled);
            facade.create(SLUG.value(), "제목", V1, ACTOR);
            facade.append(PAGE_ID, 2, "제목", V1, ACTOR);
            facade.append(SLUG.value(), 2, "제목", V1, ACTOR);
        }
        given(repository.findPublication(PAGE_ID, 2)).willReturn(Optional.empty());
        given(repository.findVersion(PAGE_ID, 2)).willReturn(Optional.of(version(2, 1, V1)));
        given(repository.findPublication(PAGE_ID, 1)).willReturn(Optional.of(publication(1)));
        given(repository.findVersion(PAGE_ID, 1)).willReturn(Optional.of(version(1, 1, V1)));
        var facade = facade(true);
        facade.publish(PAGE_ID, 2, ACTOR);
        assertThat(facade.restorePublication(PAGE_ID, 1, 2, ACTOR).version().version()).isEqualTo(3);

        then(repository).should(never()).findImageAssetIds(anyLong(), any());
        then(repository).should().insertPublication(any());
    }

    @Test
    void openSchemaTwoSavesOnlyWhenEveryImageBelongsToThePage() {
        var facade = facade(true);
        given(repository.findByIdForUpdate(PAGE_ID)).willReturn(Optional.of(new Page(PAGE_ID, SLUG, 1)));
        given(repository.findImageAssetIds(PAGE_ID, BOTH_ASSETS))
            .willReturn(Set.of(ASSET))
            .willReturn(Set.of())
            .willReturn(BOTH_ASSETS);
        // 없는 자산 하나 또는 다른 페이지의 자산(저장소가 걸러 비어 있다)은 거절하고 쓰지 않는다
        failsWith(() -> facade.append(PAGE_ID, 1, "제목", V2_IMAGES, ACTOR), Reason.ASSET_REFERENCE);
        failsWith(() -> facade.append(PAGE_ID, 1, "제목", V2_IMAGES, ACTOR), Reason.ASSET_REFERENCE);
        assertNoWrites();

        var saved = facade.append(PAGE_ID, 1, "제목", V2_IMAGES, ACTOR).version();
        var inserted = ArgumentCaptor.forClass(PageVersion.class);
        // 버전과 함께 그 버전이 참조한 자산(그룹 안 포함, 중복 없이)을 기록한다 — 익명 조회는 현재 게시본의 이 기록만 본다
        then(repository).should().insertVersion(inserted.capture(), eq(BOTH_ASSETS));
        assertThat(inserted.getValue()).isEqualTo(saved);
        assertThat(saved.version()).isEqualTo(2);
        assertThat(saved.schemaVersion()).isEqualTo(2);
        assertThat(saved.documentJson()).isEqualTo(V2_IMAGES);
    }

    @Test
    void missingPageAnswersNotFoundBeforeImageReferencesAreRead() {
        var facade = facade(true);
        given(repository.findByIdForUpdate(PAGE_ID)).willReturn(Optional.empty());
        given(repository.findBySlugForUpdate(SLUG)).willReturn(Optional.empty());
        failsWith(() -> facade.append(PAGE_ID, 1, "제목", V2_IMAGES, ACTOR), Reason.NOT_FOUND);
        failsWith(() -> facade.append(SLUG.value(), 1, "제목", V2_IMAGES, ACTOR), Reason.NOT_FOUND);
        then(repository).should(never()).findImageAssetIds(anyLong(), any());
        assertNoWrites();
    }

    @Test
    void restoringASchemaTwoPublicationKeepsAltTextAsStoredAndClosedSchemaTwoStillRejectsIt() {
        given(repository.findByIdForUpdate(PAGE_ID)).willReturn(Optional.of(new Page(PAGE_ID, SLUG, 2)));
        given(repository.findPublication(PAGE_ID, 1)).willReturn(Optional.of(publication(1)));
        given(repository.findVersion(PAGE_ID, 1)).willReturn(Optional.of(version(1, 2, V2_IMAGES)));
        failsWith(() -> facade(false).restorePublication(PAGE_ID, 1, 2, ACTOR), Reason.SCHEMA_VERSION);
        assertNoWrites();

        given(repository.findImageAssetIds(PAGE_ID, BOTH_ASSETS)).willReturn(BOTH_ASSETS);
        var restored = facade(true).restorePublication(PAGE_ID, 1, 2, ACTOR).version();
        assertThat(restored.version()).isEqualTo(3);
        assertThat(restored.schemaVersion()).isEqualTo(2);
        assertThat(restored.authoredBy()).isEqualTo(ACTOR);
        // 복원은 게시본 원문을 그대로 새 초안으로 쓴다 — 대체 텍스트를 다시 직렬화하거나 다듬지 않는다
        assertThat(restored.documentJson()).isEqualTo(V2_IMAGES).contains(ALT);
    }

    @Test
    void openSchemaTwoCreateHasNoPageImagesYet() {
        var facade = facade(true);
        failsWith(() -> facade.create(SLUG.value(), "제목", V2_IMAGES, ACTOR), Reason.ASSET_REFERENCE);
        assertNoWrites();

        var created = facade.create(SLUG.value(), "제목", V2_EMPTY, ACTOR);
        assertThat(created.schemaVersion()).isEqualTo(2);
        assertThat(created.version()).isOne();
        then(repository).should().insert(any());
        then(repository).should().insertVersion(created, Set.of());
        then(repository).should(never()).findImageAssetIds(anyLong(), any());
    }

    @Test
    void openSchemaTwoSlugAppendChecksImagesAgainstTheLockedPage() {
        var facade = facade(true);
        given(repository.findBySlugForUpdate(SLUG)).willReturn(Optional.of(new Page(PAGE_ID, SLUG, 1)));
        given(repository.findImageAssetIds(PAGE_ID, BOTH_ASSETS)).willReturn(Set.of(OTHER_ASSET)).willReturn(BOTH_ASSETS);
        failsWith(() -> facade.append(SLUG.value(), 1, "제목", V2_IMAGES, ACTOR), Reason.ASSET_REFERENCE);
        assertNoWrites();

        var saved = facade.append(SLUG.value(), 1, "제목", V2_IMAGES, ACTOR);
        assertThat(saved.version()).isEqualTo(2);
        assertThat(saved.schemaVersion()).isEqualTo(2);
    }

    @Test
    void openSchemaTwoPublicationAndRestorationRevalidateStoredImagesForTheLockedPage() {
        var facade = facade(true);
        given(repository.findByIdForUpdate(PAGE_ID)).willReturn(Optional.of(new Page(PAGE_ID, SLUG, 2)));
        given(repository.findPublication(PAGE_ID, 2)).willReturn(Optional.empty());
        given(repository.findVersion(PAGE_ID, 2)).willReturn(Optional.of(version(2, 2, V2_IMAGES)));
        given(repository.findPublication(PAGE_ID, 1)).willReturn(Optional.of(publication(1)));
        given(repository.findVersion(PAGE_ID, 1)).willReturn(Optional.of(version(1, 2, V2_IMAGES)));
        given(repository.findImageAssetIds(PAGE_ID, BOTH_ASSETS))
            .willReturn(Set.of(ASSET))
            .willReturn(Set.of(OTHER_ASSET))
            .willReturn(BOTH_ASSETS);

        failsWith(() -> facade.publish(PAGE_ID, 2, ACTOR), Reason.ASSET_REFERENCE);
        failsWith(() -> facade.restorePublication(PAGE_ID, 1, 2, ACTOR), Reason.ASSET_REFERENCE);
        assertNoWrites();

        var published = facade.publish(PAGE_ID, 2, ACTOR);
        assertThat(published).isEqualTo(new PagePublication(PAGE_ID, 2, ACTOR, Instant.parse("2026-12-16T00:00:00.123456Z")));
        then(repository).should().insertPublication(published);
        // 게시는 버전을 만들지 않으므로 참조를 새로 기록하지 않는다
        then(repository).should(never()).insertVersion(any(), any());

        // 복원은 새 버전 번호로 같은 참조를 다시 기록한다
        var restored = facade.restorePublication(PAGE_ID, 1, 2, ACTOR).version();
        assertThat(restored.version()).isEqualTo(3);
        then(repository).should().insertVersion(restored, BOTH_ASSETS);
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

    /** 배포 compose 가 넘기는 환경변수가 실제 application.yml 을 거쳐 게이트에 닿는다 (#1881). */
    @Test
    void schemaTwoWriteFlagFollowsTheDeploymentVariable() {
        var runner = new ApplicationContextRunner().withInitializer(new ConfigDataApplicationContextInitializer()).withUserConfiguration(PropertiesOnly.class);
        runner.run(context -> assertThat(context.getBean(PageDocumentProperties.class).schemaV2WriteEnabled()).isFalse());
        runner.withPropertyValues("PAGE_DOCUMENT_SCHEMA_V2_WRITE_ENABLED=true")
            .run(context -> assertThat(context.getBean(PageDocumentProperties.class).schemaV2WriteEnabled()).isTrue());
    }

    @EnableConfigurationProperties(PageDocumentProperties.class)
    static class PropertiesOnly {
    }

    private PageDocumentFacade facade(boolean schemaV2WriteEnabled) {
        var processor = new PageDocumentProcessor(repository, new SnowflakeIdGenerator(1, 1), CLOCK);
        return new PageDocumentFacade(processor, products, looks, new PageDocumentProperties(schemaV2WriteEnabled));
    }

    private void assertNoWrites() {
        then(repository).should(never()).insert(any());
        then(repository).should(never()).updateLatestVersion(any());
        then(repository).should(never()).insertVersion(any(), any());
        then(repository).should(never()).insertPublication(any());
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

    private static String meaningfulImage(UUID assetId) {
        return "{\"type\":\"image\",\"desktopSpan\":6,\"mobileSpan\":12,\"assetId\":\"" + assetId + "\",\"decorative\":false," + ALT + "}";
    }

    private static void failsWith(Runnable action, Reason reason) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(PageDocumentException.class,
            exception -> assertThat(exception.reason()).isEqualTo(reason));
    }
}
