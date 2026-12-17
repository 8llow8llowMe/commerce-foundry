package com.commercefoundry.domainlayer.pagedocument;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.pagedocument.adapter.out.persistence.entity.PageDocumentAssetEntity;
import com.commercefoundry.domainlayer.pagedocument.adapter.out.persistence.entity.PageDocumentEntity;
import com.commercefoundry.domainlayer.pagedocument.adapter.out.persistence.entity.PageDocumentVersionAssetEntity;
import com.commercefoundry.domainlayer.pagedocument.adapter.out.persistence.entity.PageDocumentVersionEntity;
import com.commercefoundry.domainlayer.pagedocument.adapter.out.persistence.entity.PagePublicationEntity;
import com.commercefoundry.domainlayer.pagedocument.adapter.out.persistence.repository.PageDocumentAssetRepository;
import com.commercefoundry.domainlayer.pagedocument.adapter.out.persistence.repository.PageDocumentVersionRepository;
import com.commercefoundry.domainlayer.pagedocument.domain.model.Page;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageAssetMediaType;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageImageAsset;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageImageFormat;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PagePublication;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageSlug;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageVersion;
import com.commercefoundry.global.config.ProductServiceFeaturesConfig;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@DataJpaTest(properties = "spring.jpa.hibernate.ddl-auto=validate")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({ProductServiceFeaturesConfig.class, QuerydslConfigurer.class})
@ActiveProfiles("test")
@Testcontainers
@EnabledWithDockerOrOnCi
class PageDocumentPublishedQueryTest {
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final String DOCUMENT = "{\"schemaVersion\":1,\"blocks\":[]}";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine")
        .withInitScript("ddl/product-schema.sql");

    @Autowired EntityManager entityManager;
    @Autowired PageDocumentVersionRepository versions;
    @Autowired PageDocumentAssetRepository assets;

    @Test
    void selectsTheSamePagesHighestPublicationEvenWithANewerDraftAndAnotherPagesHigherPublication() {
        entityManager.persist(PageDocumentEntity.create(new Page(1, new PageSlug("sample"), 3)));
        entityManager.persist(PageDocumentEntity.create(new Page(2, new PageSlug("another-page"), 3)));
        String latestPublished = " " + DOCUMENT + "\n";
        for (int version = 1; version <= 3; version++) {
            String sampleDocument = version == 2 ? latestPublished : DOCUMENT;
            entityManager.persist(PageDocumentVersionEntity.create(new PageVersion(1, version, "합성 제목", 1, sampleDocument, 10, NOW)));
            entityManager.persist(PageDocumentVersionEntity.create(new PageVersion(2, version, "다른 페이지", 1, DOCUMENT, 20, NOW)));
        }
        entityManager.persist(PagePublicationEntity.create(new PagePublication(1, 1, 10, NOW)));
        entityManager.persist(PagePublicationEntity.create(new PagePublication(1, 2, 10, NOW)));
        entityManager.persist(PagePublicationEntity.create(new PagePublication(2, 3, 20, NOW)));
        entityManager.flush();
        entityManager.clear();

        assertThat(versions.findPublishedDocumentJson("sample")).contains(latestPublished);
        assertThat(versions.findPublishedDocumentJson("another-page")).contains(DOCUMENT);
    }

    /**
     * 익명 이미지 판정 (#75). 현재 게시본(가장 큰 게시 버전)이 참조할 때만 자산을 돌려준다 — 이전 게시본에만 있음 · 최신 미게시 초안에만 있음 ·
     * 다른 페이지 자산 · 미게시 페이지 · 없는 slug 는 모두 비어 있다.
     */
    @Test
    void findsAnAssetOnlyWhenTheCurrentPublicationOfTheSlugReferencesIt() {
        UUID current = UUID.fromString("0e7b3a9c-5d21-4f6a-8b3e-2c1d9f0a7b64");
        UUID previous = UUID.fromString("3c2b1a09-8f7e-4d6c-9b5a-0123456789ab");
        UUID draftOnly = UUID.fromString("9a1f2e3d-4c5b-4a69-8877-665544332211");
        UUID foreign = UUID.fromString("5f0c6b1e-2a3d-4e8f-9a7b-112233445566");
        UUID unpublished = UUID.fromString("7c9e6679-7425-40de-944b-e07fc1f90ae7");
        entityManager.persist(PageDocumentEntity.create(new Page(1, new PageSlug("sample"), 3)));
        entityManager.persist(PageDocumentEntity.create(new Page(2, new PageSlug("another-page"), 1)));
        entityManager.persist(PageDocumentEntity.create(new Page(3, new PageSlug("draft-page"), 1)));
        for (UUID assetId : List.of(current, previous, draftOnly)) {
            entityManager.persist(asset(assetId, 1));
        }
        entityManager.persist(asset(foreign, 2));
        entityManager.persist(asset(unpublished, 3));
        for (int version = 1; version <= 3; version++) {
            entityManager.persist(PageDocumentVersionEntity.create(new PageVersion(1, version, "합성 제목", 2, DOCUMENT, 10, NOW)));
        }
        entityManager.persist(PageDocumentVersionEntity.create(new PageVersion(2, 1, "다른 페이지", 2, DOCUMENT, 20, NOW)));
        entityManager.persist(PageDocumentVersionEntity.create(new PageVersion(3, 1, "미게시", 2, DOCUMENT, 30, NOW)));
        // 버전 1(게시): 이전 자산, 버전 2(현재 게시): 현재 자산 · 다른 페이지 자산(소유 이중 확인), 버전 3(미게시 초안): 초안 자산 · 현재 자산
        entityManager.persist(PageDocumentVersionAssetEntity.create(1, 1, previous));
        entityManager.persist(PageDocumentVersionAssetEntity.create(1, 2, current));
        entityManager.persist(PageDocumentVersionAssetEntity.create(1, 2, foreign));
        entityManager.persist(PageDocumentVersionAssetEntity.create(1, 3, draftOnly));
        entityManager.persist(PageDocumentVersionAssetEntity.create(1, 3, current));
        entityManager.persist(PageDocumentVersionAssetEntity.create(2, 1, foreign));
        entityManager.persist(PageDocumentVersionAssetEntity.create(3, 1, unpublished));
        entityManager.persist(PagePublicationEntity.create(new PagePublication(1, 1, 10, NOW)));
        entityManager.persist(PagePublicationEntity.create(new PagePublication(1, 2, 10, NOW)));
        entityManager.persist(PagePublicationEntity.create(new PagePublication(2, 1, 20, NOW)));
        entityManager.flush();
        entityManager.clear();

        assertThat(assets.findPublishedBySlug("sample", current, PageAssetMediaType.IMAGE))
            .hasValueSatisfying(asset -> {
                assertThat(asset.toDomain().assetId()).isEqualTo(current);
                assertThat(asset.toDomain().pageId()).isEqualTo(1);
                assertThat(asset.toDomain().objectKey()).isEqualTo("page-media/1/" + current + ".webp");
            });
        assertThat(assets.findPublishedBySlug("sample", previous, PageAssetMediaType.IMAGE)).isEmpty();
        assertThat(assets.findPublishedBySlug("sample", draftOnly, PageAssetMediaType.IMAGE)).isEmpty();
        assertThat(assets.findPublishedBySlug("sample", foreign, PageAssetMediaType.IMAGE)).isEmpty();
        assertThat(assets.findPublishedBySlug("another-page", foreign, PageAssetMediaType.IMAGE)).isPresent();
        assertThat(assets.findPublishedBySlug("another-page", current, PageAssetMediaType.IMAGE)).isEmpty();
        assertThat(assets.findPublishedBySlug("draft-page", unpublished, PageAssetMediaType.IMAGE)).isEmpty();
        assertThat(assets.findPublishedBySlug("missing-page", current, PageAssetMediaType.IMAGE)).isEmpty();
    }

    private static PageDocumentAssetEntity asset(UUID assetId, long pageId) {
        return PageDocumentAssetEntity.create(new PageImageAsset(assetId, UUID.randomUUID(), pageId, PageImageFormat.WEBP, 1024,
            "page-media/" + pageId + "/" + assetId + ".webp", 10, NOW));
    }
}
