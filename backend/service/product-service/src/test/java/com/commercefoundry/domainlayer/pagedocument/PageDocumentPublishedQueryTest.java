package com.commercefoundry.domainlayer.pagedocument;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.pagedocument.adapter.out.persistence.entity.PageDocumentEntity;
import com.commercefoundry.domainlayer.pagedocument.adapter.out.persistence.entity.PageDocumentVersionEntity;
import com.commercefoundry.domainlayer.pagedocument.adapter.out.persistence.entity.PagePublicationEntity;
import com.commercefoundry.domainlayer.pagedocument.adapter.out.persistence.repository.PageDocumentVersionRepository;
import com.commercefoundry.domainlayer.pagedocument.domain.model.Page;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PagePublication;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageSlug;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageVersion;
import com.commercefoundry.global.config.ProductServiceFeaturesConfig;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import jakarta.persistence.EntityManager;
import java.time.Instant;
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
}
