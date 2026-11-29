package com.commercefoundry.domainlayer.product.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ProductContentBlockEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ProductContentBlockImageEntity;
import com.commercefoundry.domainlayer.product.application.port.out.ProductContentBlockRepositoryPort;
import com.commercefoundry.domainlayer.product.domain.model.ProductContentBlock;
import com.commercefoundry.domainlayer.product.domain.model.ProductContentBlockFit;
import com.commercefoundry.domainlayer.product.domain.model.ProductContentBlockType;
import com.commercefoundry.global.config.ProductServiceFeaturesConfig;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import jakarta.persistence.PersistenceException;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 상세 콘텐츠 블록 저장소 (#810) — 전체 교체, 노출 순서 · 이미지 순서, 갤러리에서 빠진 이미지의 참조 정리를 실제 PostgreSQL 에 보낸다
 * (스키마는 운영 DDL 스냅숏 {@code ddl/product-schema.sql}). Docker 없는 로컬은 건너뛰고, CI 에서는 Docker 가 없으면 실패한다 ({@link EnabledWithDockerOrOnCi}).
 */
@DataJpaTest
@Testcontainers
@EnabledWithDockerOrOnCi
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "spring.jpa.properties.hibernate.default_schema=product",
    "spring.cloud.discovery.enabled=false",
    "eureka.client.enabled=false"
})
@Import({QuerydslConfigurer.class, ProductServiceFeaturesConfig.class, ProductContentBlockRepositoryAdapter.class,
    ProductContentBlockRepositoryAdapterTest.Ids.class})
class ProductContentBlockRepositoryAdapterTest {

    private static final long PRODUCT = 101L;
    private static final long OTHER_PRODUCT = 102L;

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/product-schema.sql");

    @TestConfiguration
    static class Ids {
        @Bean
        SnowflakeIdGenerator snowflakeIdGenerator() {
            return new SnowflakeIdGenerator(1, 1);
        }
    }

    @Autowired
    private TestEntityManager entityManager;

    @Autowired
    private ProductContentBlockRepositoryPort port;

    private static ProductContentBlock craft(long id, long productId, int order, List<Long> imageIds) {
        return new ProductContentBlock(id, productId, ProductContentBlockType.CRAFT, order, "공정" + id, "Craft" + id, "<p>본문" + id + "</p>", null, null, imageIds);
    }

    private static ProductContentBlock fit(long id, long productId, int order) {
        return new ProductContentBlock(id, productId, ProductContentBlockType.FIT, order, "착용", null, null, null,
            new ProductContentBlockFit(165, "M", "넉넉해요", null), List.of());
    }

    private void flushAndClear() {
        entityManager.flush();
        entityManager.clear();
    }

    private List<Long> referencedImageIds(long productId) {
        return entityManager.getEntityManager().createQuery("select i.imageId from ProductContentBlockImageEntity i where i.blockId in "
                + "(select b.id from ProductContentBlockEntity b where b.productId = :productId) order by i.blockId, i.displayOrder", Long.class)
            .setParameter("productId", productId).getResultList();
    }

    @Test
    @DisplayName("블록은 노출 순서대로, 블록 이미지는 고른 순서대로 읽고 착용 정보와 두 언어 문구를 그대로 돌려준다")
    void savesAndReadsInOrder() {
        port.replaceAll(PRODUCT, List.of(craft(2002L, PRODUCT, 1, List.of(902L, 901L)), fit(2001L, PRODUCT, 2), craft(2003L, PRODUCT, 3, List.of())));
        flushAndClear();

        var blocks = port.findAllByProductId(PRODUCT);

        assertThat(blocks).extracting(ProductContentBlock::id).containsExactly(2002L, 2001L, 2003L);
        assertThat(blocks).extracting(ProductContentBlock::displayOrder).containsExactly(1, 2, 3);
        var first = blocks.getFirst();
        assertThat(first.type()).isEqualTo(ProductContentBlockType.CRAFT);
        assertThat(first.title()).isEqualTo("공정2002");
        assertThat(first.titleEn()).isEqualTo("Craft2002");
        assertThat(first.bodyHtml()).isEqualTo("<p>본문2002</p>");
        assertThat(first.bodyHtmlEn()).isNull();
        assertThat(first.fit()).isNull();
        assertThat(first.imageIds()).containsExactly(902L, 901L);
        assertThat(blocks.get(1).fit()).isEqualTo(new ProductContentBlockFit(165, "M", "넉넉해요", null));
        assertThat(blocks.get(1).imageIds()).isEmpty();
        assertThat(blocks.get(2).imageIds()).isEmpty();
    }

    @Test
    @DisplayName("블록이 없는 상품은 빈 목록이다")
    void emptyWhenNothingStored() {
        assertThat(port.findAllByProductId(PRODUCT)).isEmpty();
    }

    @Test
    @DisplayName("교체는 이전 블록과 이미지 참조를 모두 지우고 새로 넣으며, 다른 상품의 블록은 건드리지 않는다")
    void replaceSwapsEverythingOfThisProductOnly() {
        port.replaceAll(PRODUCT, List.of(craft(2001L, PRODUCT, 1, List.of(901L, 902L)), craft(2002L, PRODUCT, 2, List.of(902L))));
        port.replaceAll(OTHER_PRODUCT, List.of(craft(3001L, OTHER_PRODUCT, 1, List.of(901L))));
        flushAndClear();

        // 같은 노출 순서(1)에 새 블록이 들어가도 유일 키와 겹치지 않는다 — 지우는 문장이 먼저다
        port.replaceAll(PRODUCT, List.of(fit(2101L, PRODUCT, 1), craft(2102L, PRODUCT, 2, List.of(903L))));
        flushAndClear();

        assertThat(port.findAllByProductId(PRODUCT)).extracting(ProductContentBlock::id).containsExactly(2101L, 2102L);
        assertThat(referencedImageIds(PRODUCT)).containsExactly(903L);
        assertThat(entityManager.find(ProductContentBlockEntity.class, 2001L)).isNull();
        assertThat(port.findAllByProductId(OTHER_PRODUCT)).extracting(ProductContentBlock::id).containsExactly(3001L);
        assertThat(referencedImageIds(OTHER_PRODUCT)).containsExactly(901L);
    }

    @Test
    @DisplayName("빈 목록으로 교체하면 블록과 이미지 참조가 모두 지워진다")
    void replaceWithEmptyClears() {
        port.replaceAll(PRODUCT, List.of(craft(2001L, PRODUCT, 1, List.of(901L))));
        flushAndClear();

        port.replaceAll(PRODUCT, List.of());
        flushAndClear();

        assertThat(port.findAllByProductId(PRODUCT)).isEmpty();
        assertThat(referencedImageIds(PRODUCT)).isEmpty();
        long leftovers = entityManager.getEntityManager().createQuery("select count(i) from ProductContentBlockImageEntity i", Long.class).getSingleResult();
        assertThat(leftovers).isZero();
    }

    @Test
    @DisplayName("다른 상품의 블록을 섞어 교체하면 거절한다")
    void rejectsBlocksOfAnotherProduct() {
        assertThatThrownBy(() -> port.replaceAll(PRODUCT, List.of(craft(2001L, OTHER_PRODUCT, 1, List.of())))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("갤러리에서 빠진 이미지의 참조만 지우고 블록은 남기며, 같은 이미지를 가리키는 다른 상품의 참조와 다른 이미지의 참조는 건드리지 않는다")
    void deleteImageReferencesKeepsBlocksAndOtherReferences() {
        port.replaceAll(PRODUCT, List.of(craft(2001L, PRODUCT, 1, List.of(901L, 902L)), fit(2002L, PRODUCT, 2), craft(2003L, PRODUCT, 3, List.of(902L, 903L))));
        port.replaceAll(OTHER_PRODUCT, List.of(craft(3001L, OTHER_PRODUCT, 1, List.of(902L))));
        flushAndClear();

        port.deleteImageReferences(PRODUCT, List.of(902L, 999L));
        flushAndClear();

        var blocks = port.findAllByProductId(PRODUCT);
        assertThat(blocks).extracting(ProductContentBlock::id).containsExactly(2001L, 2002L, 2003L);
        assertThat(blocks.get(0).imageIds()).containsExactly(901L);
        assertThat(blocks.get(1).imageIds()).isEmpty();
        assertThat(blocks.get(2).imageIds()).containsExactly(903L);
        assertThat(referencedImageIds(OTHER_PRODUCT)).containsExactly(902L);
    }

    @Test
    @DisplayName("지울 이미지가 없으면 아무 일도 하지 않는다")
    void deleteImageReferencesWithNothingIsANoOp() {
        port.replaceAll(PRODUCT, List.of(craft(2001L, PRODUCT, 1, List.of(901L))));
        flushAndClear();

        port.deleteImageReferences(PRODUCT, List.of());

        assertThat(referencedImageIds(PRODUCT)).containsExactly(901L);
    }

    @Test
    @DisplayName("DB 가 마지막 방어선이다 — 같은 노출 순서의 블록 · FIT 인데 착용 정보가 빈 행 · 한 블록의 같은 이미지는 저장되지 않는다")
    void databaseConstraintsRejectInvalidRows() {
        entityManager.persist(ProductContentBlockEntity.builder().id(5001L).productId(PRODUCT).blockType(ProductContentBlockType.CRAFT)
            .displayOrder(1).title("공정").build());
        entityManager.flush();

        assertThatThrownBy(() -> {
            entityManager.persist(ProductContentBlockEntity.builder().id(5002L).productId(PRODUCT).blockType(ProductContentBlockType.CRAFT)
                .displayOrder(1).title("겹침").build());
            entityManager.flush();
        }).isInstanceOf(PersistenceException.class).hasMessageContaining("uk_product_content_block_product_id_display_order");
    }

    @Test
    @DisplayName("FIT 이 아닌 행에 착용 정보 칸이 있거나 FIT 에 모델 키가 없으면 check 가 거절한다")
    void fitFieldsCheck() {
        assertThatThrownBy(() -> {
            entityManager.persist(ProductContentBlockEntity.builder().id(5101L).productId(PRODUCT).blockType(ProductContentBlockType.FIT)
                .displayOrder(1).title("착용").build());
            entityManager.flush();
        }).isInstanceOf(PersistenceException.class).hasMessageContaining("ck_product_content_block_fit_fields");
    }

    @Test
    @DisplayName("한 블록에 같은 이미지가 두 번 들면 유일 키가 거절한다")
    void sameImageTwiceInOneBlockIsRejected() {
        entityManager.persist(ProductContentBlockImageEntity.builder().id(6001L).blockId(5001L).imageId(901L).displayOrder(1).build());
        entityManager.flush();

        assertThatThrownBy(() -> {
            entityManager.persist(ProductContentBlockImageEntity.builder().id(6002L).blockId(5001L).imageId(901L).displayOrder(2).build());
            entityManager.flush();
        }).isInstanceOf(PersistenceException.class).hasMessageContaining("uk_product_content_block_image_block_id_image_id");
    }
}
