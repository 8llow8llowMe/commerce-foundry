package com.commercefoundry;

import static com.commercefoundry.shared.commerce.CurrencyCode.KRW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.product.adapter.in.internal.dto.item.ProductDetailImageSourceInternalItem;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ProductEntity;
import com.commercefoundry.domainlayer.product.application.command.ProductDetailImageReplacementCommand;
import com.commercefoundry.domainlayer.product.application.command.ProductHeaderUpdateCommand;
import com.commercefoundry.domainlayer.product.application.exception.ProductDetailImageErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.ProductDetailImageException;
import com.commercefoundry.domainlayer.product.application.exception.ProductErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.ProductException;
import com.commercefoundry.domainlayer.product.application.port.in.ProductAdminUseCase;
import com.commercefoundry.domainlayer.product.application.port.in.ProductDetailImageInternalUseCase;
import com.commercefoundry.domainlayer.product.application.port.out.ProductRepositoryPort;
import com.commercefoundry.domainlayer.product.domain.model.Product;
import com.commercefoundry.domainlayer.product.domain.model.SaleStatus;
import com.commercefoundry.storage.client.ObjectStorageClient;
import com.commercefoundry.storage.client.StorageException;
import com.commercefoundry.storage.client.StoredObject;
import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 실제 Facade · 트랜잭션 · 저장소 어댑터로 본 관리 이미지 교체 (#678). 오브젝트 스토리지 클라이언트만 대신한다. PostgreSQL 하위 클래스가 같은 계약을 돌린다. */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:product-detail-image;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1;"
        + "INIT=CREATE SCHEMA IF NOT EXISTS product",
    "product-detail-image-migration.enabled=true",
    "store.media.public-base-url=https://media.example.test"
})
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ExtendWith(OutputCaptureExtension.class)
class ProductDetailImageReplacementIntegrationTest {

    private static final long ID = 830001L;
    private static final String SOURCE = "https://images.example.com/detail/1.png";
    private static final String UNAPPROVED = "https://images.example.com/detail/2.png";
    private static final byte[] PNG = HexFormat.of().parseHex("89504e470d0a1a0a0000000d49484452");
    private static final String KEY = "products/migrated/02a3e298f1533f62558c58e4c70edcab9af5a50d62d925fd5390942020fb0fb8.png";
    private static final String MANAGED = "https://media.example.test/" + KEY;
    private static final StoredObject OBJECT = new StoredObject(PNG.length, "image/png", "\"storage-1\"");

    @Autowired EntityManager em;
    @Autowired PlatformTransactionManager transactionManager;
    @MockitoSpyBean ProductRepositoryPort repository;
    @Autowired ProductAdminUseCase admin;
    @Autowired ProductDetailImageInternalUseCase images;
    @MockitoBean ObjectStorageClient objects;
    private TransactionTemplate tx;
    /** 스토리지 호출마다 — 이 스레드에 진행 중 트랜잭션이나 묶인 영속성 컨텍스트 · 커넥션이 있으면 true. */
    private final List<Boolean> databaseHeldDuringStorageCall = new ArrayList<>();

    @BeforeEach
    void seed() {
        tx = new TransactionTemplate(transactionManager);
        tx.executeWithoutResult(status -> em.persist(ProductEntity.builder().id(ID).categoryId(5L).name("retained").summary("summary")
            .descriptionHtml("<p>국문</p><img src=\"" + SOURCE + "\"><img src=\"" + UNAPPROVED + "\">").nameEn("English").summaryEn("English summary")
            .descriptionHtmlEn("<p>English</p><img src=\"" + SOURCE + "\">").visible(true).saleStatus(SaleStatus.ON_SALE)
            .salePriceAmount(10000).salePriceCurrency(KRW).listPriceAmount(20000L).listPriceCurrency(KRW).maxQuantityPerOrder(3)
            .customOrder(true).customOrderNotice("notice").customOrderLeadTimeDays(14).preorder(true).expectedShipDate(LocalDate.of(2027, 1, 1))
            .createdByMemberId(99L).build()));
        given(objects.head(KEY)).willAnswer(invocation -> observed(Optional.of(OBJECT)));
        given(objects.read(KEY, PNG.length, OBJECT.eTag())).willAnswer(invocation -> observed(PNG));
        given(objects.publicUrlOf(KEY)).willReturn(MANAGED);
    }

    @AfterEach
    void cleanup() {
        tx.executeWithoutResult(status -> em.createQuery("delete from ProductEntity where id = :id").setParameter("id", ID).executeUpdate());
    }

    @Test
    @DisplayName("승인된 참조만 바꿔 저장하고 다른 칸은 그대로다 — 스토리지를 읽는 동안 트랜잭션 · 커넥션을 잡지 않고, 다시 보내면 409, 새 버전으로 보내면 변화가 없다")
    void replacesApprovedReferencesOnceWithoutHoldingTheDatabase(CapturedOutput output) {
        Product before = current();
        var sources = images.getSources(ID);
        assertThat(sources.sources()).extracting(ProductDetailImageSourceInternalItem::source).containsExactly(SOURCE, UNAPPROVED);
        assertThat(sources.unresolvedReferences()).isEqualTo(3);
        var command = new ProductDetailImageReplacementCommand(ID, sources.version(), Map.of(sources.sources().getFirst().sourceSha256(), KEY));

        var replaced = images.replace(command);

        assertThat(replaced.version()).isEqualTo(before.version() + 1);
        assertThat(replaced.replacedReferences()).isEqualTo(2);
        assertThat(replaced.replacedImages()).isOne();
        assertThat(replaced.unresolvedReferences()).isOne();
        assertThat(replaced.unconfirmedReferences()).isZero();
        assertThat(replaced.sanitized()).isFalse();
        assertThat(databaseHeldDuringStorageCall).hasSize(3).containsOnly(false);
        Product after = current();
        assertThat(after).usingRecursiveComparison().ignoringFields("descriptionHtml", "descriptionHtmlEn", "version").isEqualTo(before);
        assertThat(after.version()).isEqualTo(replaced.version());
        assertThat(after.descriptionHtml()).contains(MANAGED, UNAPPROVED).doesNotContain(SOURCE);
        assertThat(after.descriptionHtmlEn()).contains(MANAGED).doesNotContain(SOURCE);
        assertThat(output.getAll()).contains("product detail images replaced. productId=" + ID).doesNotContain(SOURCE, UNAPPROVED, KEY);

        clearInvocations(objects);
        assertConflict(() -> images.replace(command));
        var reread = images.getSources(ID);
        assertThat(reread.sources()).extracting(ProductDetailImageSourceInternalItem::source).containsExactly(UNAPPROVED);
        assertThat(reread.unresolvedReferences()).isEqualTo(replaced.unresolvedReferences());
        var replayed = images.replace(new ProductDetailImageReplacementCommand(ID, reread.version(), command.approvals()));
        assertThat(replayed.replacedReferences()).isZero();
        assertThat(replayed.replacedImages()).isZero();
        assertThat(replayed.version()).isEqualTo(replaced.version());
        assertThat(current()).isEqualTo(after);
        verifyNoInteractions(objects);
    }

    @Test
    @DisplayName("이미지를 확인하는 동안 어드민이 먼저 저장하면 409 이고 어드민의 본문이 남는다")
    void adminCommitDuringConfirmationWins() {
        var sources = images.getSources(ID);
        given(objects.head(KEY)).willAnswer(invocation -> {
            CompletableFuture.runAsync(() -> admin.updateHeader(adminUpdate(sources.version()))).get(10, TimeUnit.SECONDS);
            return Optional.of(OBJECT);
        }).willReturn(Optional.of(OBJECT));

        assertConflict(() -> images.replace(command(sources.version(), sources.sources().getFirst().sourceSha256())));

        assertAdminValuesKept(sources.version() + 1);
    }

    @Test
    @DisplayName("저장 트랜잭션이 버전을 확인한 뒤 어드민이 커밋해도 UPDATE 의 @Version 조건이 막아 409 이고 어드민의 값이 남는다")
    void adminCommitBetweenVersionCheckAndUpdateWins() throws Exception {
        var sources = images.getSources(ID);
        var checked = new CountDownLatch(1);
        var committed = new CountDownLatch(1);
        doAnswer(invocation -> {
            if (invocation.<Product>getArgument(0).descriptionHtml().contains(MANAGED)) {
                checked.countDown();
                await(committed);
            }
            return invocation.callRealMethod();
        }).when(repository).update(any(Product.class));

        var replacement = CompletableFuture.runAsync(() -> assertConflict(
            () -> images.replace(command(sources.version(), sources.sources().getFirst().sourceSha256()))));
        try {
            await(checked);
            admin.updateHeader(adminUpdate(sources.version()));
        } finally {
            committed.countDown();
        }
        replacement.get(20, TimeUnit.SECONDS);

        assertAdminValuesKept(sources.version() + 1);
    }

    @Test
    @DisplayName("판정 불가면 503 코드로 거절하고, 확정된 부재면 바꿀 것이 없어 저장하지 않는다")
    void savesNothingWithoutConfirmedImage() {
        Product before = current();
        String hash = images.getSources(ID).sources().getFirst().sourceSha256();

        given(objects.head(KEY)).willThrow(new StorageException(StorageException.Reason.UNAVAILABLE, StorageException.Operation.HEAD));
        assertThatThrownBy(() -> images.replace(command(before.version(), hash))).isInstanceOfSatisfying(ProductDetailImageException.class,
            failure -> assertThat(failure.getErrorCode()).isEqualTo(ProductDetailImageErrorCode.STORAGE_UNDETERMINED));
        assertThat(current()).isEqualTo(before);

        doReturn(Optional.empty()).when(objects).head(KEY);
        var response = images.replace(command(before.version(), hash));
        assertThat(response.replacedReferences()).isZero();
        assertThat(response.replacedImages()).isZero();
        assertThat(response.unconfirmedReferences()).isEqualTo(2);
        assertThat(response.unresolvedReferences()).isEqualTo(3);
        assertThat(response.version()).isEqualTo(before.version());
        assertThat(current()).isEqualTo(before);
    }

    @Test
    @DisplayName("없거나 삭제된 상품은 404 코드다")
    void missingOrDeletedProduct() {
        assertNotFound(() -> images.getSources(ID + 1));
        assertNotFound(() -> images.replace(new ProductDetailImageReplacementCommand(ID + 1, 0, Map.of("a".repeat(64), KEY))));
        admin.delete(ID, 99L);
        assertNotFound(() -> images.getSources(ID));
        verifyNoInteractions(objects);
    }

    private <T> T observed(T result) {
        databaseHeldDuringStorageCall.add(TransactionSynchronizationManager.isActualTransactionActive()
            || !TransactionSynchronizationManager.getResourceMap().isEmpty());
        return result;
    }

    private Product current() {
        return tx.execute(status -> repository.findAllByIdsIncludingHidden(List.of(ID)).getFirst());
    }

    private static ProductHeaderUpdateCommand adminUpdate(long version) {
        return new ProductHeaderUpdateCommand(ID, version, 99L, "admin", "summary", "<p>admin</p>", SaleStatus.ON_SALE, true, null, null, null);
    }

    private void assertAdminValuesKept(long version) {
        Product after = current();
        assertThat(after.version()).isEqualTo(version);
        assertThat(after.name()).isEqualTo("admin");
        assertThat(after.descriptionHtml()).isEqualTo("<p>admin</p>");
        assertThat(after.descriptionHtmlEn()).contains(SOURCE).doesNotContain(MANAGED);
    }

    private static void await(CountDownLatch latch) throws InterruptedException {
        if (!latch.await(15, TimeUnit.SECONDS)) {
            throw new IllegalStateException("transaction barrier timed out");
        }
    }

    private static ProductDetailImageReplacementCommand command(long version, String sourceSha256) {
        return new ProductDetailImageReplacementCommand(ID, version, Map.of(sourceSha256, KEY));
    }

    private static void assertConflict(Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(ProductException.class,
            failure -> assertThat(failure.getErrorCode()).isEqualTo(ProductErrorCode.PRODUCT_MODIFICATION_CONFLICT));
    }

    private static void assertNotFound(Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(ProductException.class,
            failure -> assertThat(failure.getErrorCode()).isEqualTo(ProductErrorCode.NOT_FOUND_PRODUCT));
    }
}
