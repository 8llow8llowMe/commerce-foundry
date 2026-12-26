package com.commercefoundry;

import static com.commercefoundry.shared.commerce.CurrencyCode.KRW;
import static com.commercefoundry.shared.commerce.CurrencyCode.USD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;

import com.commercefoundry.domainlayer.category.adapter.out.persistence.entity.CategoryEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ProductEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ProductImageEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ProductOptionGroupEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ProductOptionValueEntity;
import com.commercefoundry.domainlayer.product.application.command.ProductContentBlocksUpdateCommand;
import com.commercefoundry.domainlayer.product.application.command.ProductCurrencyPricesUpdateCommand;
import com.commercefoundry.domainlayer.product.application.command.ProductCustomOrderCommand;
import com.commercefoundry.domainlayer.product.application.command.ProductCustomOrderUpdateCommand;
import com.commercefoundry.domainlayer.product.application.command.ProductHeaderUpdateCommand;
import com.commercefoundry.domainlayer.product.application.command.ProductImagesUpdateCommand;
import com.commercefoundry.domainlayer.product.application.command.ProductOptionsUpdateCommand;
import com.commercefoundry.domainlayer.product.application.command.ProductPricingUpdateCommand;
import com.commercefoundry.domainlayer.product.application.exception.ProductException;
import com.commercefoundry.domainlayer.product.application.port.in.ProductAdminUseCase;
import com.commercefoundry.domainlayer.product.application.port.in.ProductContentBlockAdminUseCase;
import com.commercefoundry.domainlayer.product.application.port.in.ProductCurrencyPriceAdminUseCase;
import com.commercefoundry.domainlayer.product.application.port.out.ProductImageRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.ProductRepositoryPort;
import com.commercefoundry.domainlayer.product.domain.model.ImageType;
import com.commercefoundry.domainlayer.product.domain.model.ProductContentBlockType;
import com.commercefoundry.domainlayer.product.domain.model.SaleStatus;
import com.commercefoundry.shared.commerce.Money;
import jakarta.persistence.EntityManager;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongConsumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.stubbing.Answer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 상품 쓰기끼리 겹칠 때 진 쪽이 받는 응답 (#1921). PostgreSQL 판이 그대로 이어받는다. */
@SpringBootTest(properties = {"additional-currency-pricing.admin-edit-enabled=true",
    "spring.datasource.url=jdbc:h2:mem:product-write-conflict;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
    + "DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS product"})
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ProductWriteConflictIntegrationTest {

    static final long ID = 840001L;
    /** 쓰기마다 다른 상품을 쓴다 — 서로의 잠금이 아니라 시험이 잡은 상품 행만 기다리게 한다. */
    static final int PRODUCTS = 8;
    private static final long ACTOR = 99L;

    @Autowired EntityManager em;
    @Autowired ProductAdminUseCase products;
    @Autowired ProductContentBlockAdminUseCase contentBlocks;
    @Autowired ProductCurrencyPriceAdminUseCase currencyPrices;
    @Autowired PlatformTransactionManager transactions;
    @MockitoSpyBean ProductRepositoryPort repository;
    @MockitoSpyBean ProductImageRepositoryPort images;
    TransactionTemplate tx;

    @BeforeEach
    void seed() {
        tx = new TransactionTemplate(transactions);
        tx.executeWithoutResult(status -> {
            em.persist(CategoryEntity.builder().id(ID).name("write conflict").build());
            for (long id = ID; id < ID + PRODUCTS; id++) {
                em.persist(ProductEntity.builder().id(id).categoryId(ID).name("before").visible(false).saleStatus(SaleStatus.ON_SALE)
                    .salePriceAmount(10000).salePriceCurrency(KRW).build());
                em.persist(ProductImageEntity.builder().id(imageOf(id)).productId(id).imageType(ImageType.GALLERY).displayOrder(1)
                    .url("https://media.example.com/" + id).build());
                em.persist(ProductOptionGroupEntity.builder().id(id + 200).productId(id).name("size").displayOrder(0).build());
                em.persist(ProductOptionValueEntity.builder().id(id + 300).productId(id).optionGroupId(id + 200).name("S").displayOrder(0).build());
            }
        });
    }

    @AfterEach
    void cleanup() {
        reset(repository, images);
        tx.executeWithoutResult(status -> {
            for (String entity : List.of("ProductContentBlockImageEntity where blockId in (select b.id from ProductContentBlockEntity b where b.productId >= :id)",
                "ProductContentBlockEntity where productId >= :id", "ProductPriceEntity where productId >= :id", "ProductImageEntity where productId >= :id",
                "ProductOptionValueEntity where productId >= :id", "ProductOptionGroupEntity where productId >= :id",
                "ProductEntity where id >= :id", "CategoryEntity where id >= :id")) {
                em.createQuery("delete from " + entity).setParameter("id", ID).executeUpdate();
            }
        });
    }

    /** 두 조회 사이에 이미지 수정이 커밋돼 블록이 고른 이미지가 사라진다. 이미지가 잘못된 요청(400)이 아니라 버전 충돌이다. */
    @Test
    void imageEditCommittedBetweenContentBlockReadsIsVersionConflict() {
        var pending = new AtomicBoolean(true);
        Answer<Object> removeImageAfterFirstRead = call -> {
            Object read = call.callRealMethod();
            if (pending.compareAndSet(true, false)) {
                try (var pool = Executors.newSingleThreadExecutor()) {
                    pool.submit(() -> products.updateImages(new ProductImagesUpdateCommand(ID, 0, ACTOR, List.of()))).get(20, TimeUnit.SECONDS);
                }
            }
            return read;
        };
        doAnswer(removeImageAfterFirstRead).when(repository).findAllByIdsIncludingHidden(List.of(ID));
        doAnswer(removeImageAfterFirstRead).when(images).findAllByProductId(ID);

        assertThat(outcome(ID, this::replaceContentBlocks)).isEqualTo("PRODUCT_010");
        assertThat(pending).isFalse();
        assertThat(versionOf(ID)).isEqualTo(1);
    }

    /** 다른 트랜잭션이 상품 행을 오래 잡으면 롤백되고, 500 이 아니라 다시 조회하라는 충돌로 답한다. */
    @Test
    void productRowLockWaitTimeoutIsVersionConflictForEveryWriter() throws Exception {
        Map<String, LongConsumer> writers = new LinkedHashMap<>();
        writers.put("header", this::updateHeader);
        writers.put("pricing", id -> products.updatePricing(new ProductPricingUpdateCommand(id, 0, ACTOR, Money.of(9000, KRW), Money.of(10000, KRW))));
        writers.put("options", id -> products.updateOptions(new ProductOptionsUpdateCommand(id, 0, ACTOR, List.of(
            new ProductOptionsUpdateCommand.Group(id + 200, "after", List.of(new ProductOptionsUpdateCommand.Value(id + 300, "M")))))));
        writers.put("customOrder", id -> products.updateCustomOrder(
            new ProductCustomOrderUpdateCommand(id, 0, ACTOR, new ProductCustomOrderCommand(false, "after", null, List.of()))));
        writers.put("delete", id -> products.delete(id, ACTOR));
        writers.put("contentBlocks", this::replaceContentBlocks);
        writers.put("currencyPrices", id -> currencyPrices.updateCurrencyPrices(new ProductCurrencyPricesUpdateCommand(id, 0, ACTOR,
            List.of(new ProductCurrencyPricesUpdateCommand.CurrencyChange(USD, new ProductCurrencyPricesUpdateCommand.Pricing(1000, null, Map.of(), Set.of()))))));

        var held = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        Map<String, String> outcomes = new TreeMap<>();
        try (var pool = Executors.newFixedThreadPool(writers.size() + 1)) {
            var holder = pool.submit(() -> tx.executeWithoutResult(status -> {
                em.createQuery("update ProductEntity set name = name where id >= :id").setParameter("id", ID).executeUpdate();
                held.countDown();
                await(release);
            }));
            try {
                await(held);
                Map<String, Future<String>> running = new LinkedHashMap<>();
                long id = ID;
                for (var writer : writers.entrySet()) {
                    long productId = id++;
                    running.put(writer.getKey(), pool.submit(() -> outcome(productId, writer.getValue())));
                }
                for (var result : running.entrySet()) {
                    outcomes.put(result.getKey(), result.getValue().get(20, TimeUnit.SECONDS));
                }
            } finally {
                release.countDown();
            }
            holder.get(20, TimeUnit.SECONDS);
        }

        Map<String, String> expected = new TreeMap<>();
        writers.keySet().forEach(name -> expected.put(name, "PRODUCT_010"));
        assertThat(outcomes).isEqualTo(expected);
        for (long id = ID; id < ID + PRODUCTS; id++) {
            assertThat(versionOf(id)).isZero();
        }
    }

    /** 상한(5초)이 문장을 기다리는 동안이 아니라 문장과 문장 사이에 지나도 같은 충돌이다. Hibernate 가 다음 문장을 보내지 않고 끝낸다. */
    @Test
    void transactionDeadlinePassedBetweenStatementsIsVersionConflict() {
        doAnswer(call -> {
            Object read = call.callRealMethod();
            Thread.sleep(5_200);
            return read;
        }).when(repository).findAllByIdsIncludingHidden(List.of(ID));

        assertThat(outcome(ID, this::updateHeader)).isEqualTo("PRODUCT_010");
        assertThat(versionOf(ID)).isZero();
    }

    private void updateHeader(long id) {
        products.updateHeader(new ProductHeaderUpdateCommand(id, 0, ACTOR, "after", null, null, SaleStatus.ON_SALE, false));
    }

    private void replaceContentBlocks(long id) {
        contentBlocks.replaceContentBlocks(new ProductContentBlocksUpdateCommand(id, 0, ACTOR, List.of(
            new ProductContentBlocksUpdateCommand.Block(ProductContentBlockType.CRAFT, "title", null, "<p>body</p>", null, List.of(imageOf(id)), null))));
    }

    private static long imageOf(long productId) {
        return productId + 100;
    }

    private long versionOf(long id) {
        return tx.execute(status -> em.find(ProductEntity.class, id).getVersion());
    }

    private static String outcome(long id, LongConsumer writer) {
        try {
            writer.accept(id);
            return "success";
        } catch (ProductException exception) {
            return exception.getErrorCode().getCode();
        } catch (RuntimeException exception) {
            return exception.getClass().getSimpleName();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(15, TimeUnit.SECONDS)) {
                throw new IllegalStateException("barrier timeout");
            }
        } catch (InterruptedException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
