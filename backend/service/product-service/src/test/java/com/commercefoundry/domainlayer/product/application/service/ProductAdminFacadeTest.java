package com.commercefoundry.domainlayer.product.application.service;

import static com.commercefoundry.shared.commerce.CurrencyCode.KRW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.category.application.service.processor.CategoryProcessor;
import com.commercefoundry.domainlayer.category.domain.model.CategoryTree;
import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.item.ProductListAdminItem;
import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response.ProductCreateAdminResponse;
import com.commercefoundry.domainlayer.product.adapter.in.admin.presenter.ProductAdminPresenter;
import com.commercefoundry.domainlayer.product.application.command.ProductAdminSearchCommand;
import com.commercefoundry.domainlayer.product.application.command.ProductCreateCommand;
import com.commercefoundry.domainlayer.product.application.exception.ProductErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.ProductException;
import com.commercefoundry.domainlayer.product.application.info.ProductAdminDetailInfo;
import com.commercefoundry.domainlayer.product.application.info.ProductAdminListItemInfo;
import com.commercefoundry.domainlayer.product.application.model.ProductAdminSortType;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductAdminDetailProcessor;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductAdminQueryProcessor;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductDescriptionSanitizer;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductDetailImageReferenceRewriter;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductDetailImageReferenceRewriter.ApprovedImage;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductWriteProcessor;
import com.commercefoundry.domainlayer.product.domain.model.Product;
import com.commercefoundry.domainlayer.product.domain.model.SaleAvailability;
import com.commercefoundry.domainlayer.product.domain.model.SaleStatus;
import com.commercefoundry.global.media.MediaUrlPolicy;
import com.commercefoundry.persistence.dto.PageResponse;
import com.commercefoundry.shared.commerce.Money;
import com.commercefoundry.domainlayer.productdraft.application.exception.ProductDraftErrorCode;
import com.commercefoundry.domainlayer.productdraft.application.exception.ProductDraftException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

/**
 * 어드민 상품 Facade — 목록: 카테고리를 하위까지 펼쳐 넘기는지, Presenter 가 페이지 정보 · 아이디 String · 금액 · enum 메타데이터로 바꾸는지 본다.
 * 등록(#9 E1): 판정 → 카테고리 잠금 → 저장 순서, 잠금 실패의 409, 정제 여부 응답.
 * Presenter 는 실제 객체를 쓴다.
 */
@ExtendWith(MockitoExtension.class)
class ProductAdminFacadeTest {

    private static final ProductAdminSearchCommand ALL = ProductAdminSearchCommand.builder().sortType(ProductAdminSortType.NEWEST).page(0).size(20).build();

    @Mock
    private CategoryProcessor categoryProcessor;

    @Mock
    private ProductAdminQueryProcessor productAdminQueryProcessor;

    @Mock
    private ProductAdminDetailProcessor productAdminDetailProcessor;

    @Mock
    private ProductWriteProcessor productWriteProcessor;

    @Mock
    private com.commercefoundry.domainlayer.product.application.service.processor.ProductDeleteProcessor productDeleteProcessor;

    @Mock
    private com.commercefoundry.domainlayer.adminaudit.application.service.processor.ProductAdminAuditProcessor productAdminAuditProcessor;

    @Mock
    private com.commercefoundry.domainlayer.product.application.service.processor.ProductCategoryUpdateProcessor productCategoryUpdateProcessor;

    @Mock
    private com.commercefoundry.domainlayer.productdraft.application.service.processor.ProductDraftApplyProcessor draftApply;

    private ProductAdminFacade facade;

    @BeforeEach
    void setUp() {
        var attachments = attachments();
        var transactionManager = new TestTransactionManager(null);
        facade = new ProductAdminFacade(pipeline(new com.commercefoundry.domainlayer.product.application.service.processor.ProductRegistrationProcessor(
            productWriteProcessor, productAdminDetailProcessor,
            org.mockito.Mockito.mock(com.commercefoundry.domainlayer.product.application.port.out.ProductImageRepositoryPort.class),
            org.mockito.Mockito.mock(com.commercefoundry.domainlayer.product.application.service.processor.ProductCustomOrderProcessor.class)), attachments, transactionManager),
            attachments, transactionManager, categoryProcessor, productAdminQueryProcessor, new ProductAdminPresenter(), productAdminDetailProcessor,
            new ProductDescriptionSanitizer(), org.mockito.Mockito.mock(
            com.commercefoundry.domainlayer.product.application.service.processor.ProductImageUploadProcessor.class),
            productDeleteProcessor, headerUpdate,
            productCategoryUpdateProcessor,
            productAdminAuditProcessor, org.mockito.Mockito.mock(com.commercefoundry.domainlayer.product.application.service.processor.ProductPricingUpdateProcessor.class),
            org.mockito.Mockito.mock(com.commercefoundry.domainlayer.product.application.service.processor.ProductImagesPrepareProcessor.class),
            org.mockito.Mockito.mock(com.commercefoundry.domainlayer.product.application.service.processor.ProductImagesUpdateProcessor.class),
            org.mockito.Mockito.mock(com.commercefoundry.domainlayer.product.application.service.processor.ProductOptionsUpdateProcessor.class),
            org.mockito.Mockito.mock(com.commercefoundry.domainlayer.product.application.service.processor.ProductCustomOrderProcessor.class),
            new com.commercefoundry.domainlayer.product.application.service.processor.ProductFromDraftProcessor(), draftApply);
    }

    @Mock
    private com.commercefoundry.domainlayer.product.application.service.processor.ProductHeaderUpdateProcessor headerUpdate;

    private static com.commercefoundry.domainlayer.product.application.command.ProductDraftApplyToProductCommand toProductCommand(long productId, long version) {
        return new com.commercefoundry.domainlayer.product.application.command.ProductDraftApplyToProductCommand(5L, 100L, productId, version, "새 저고리", null,
            "<p>본문</p><script>alert(1)</script>", java.util.Set.of());
    }

    @Test
    @DisplayName("기존 상품 적용(#797) — 판정 → 한 트랜잭션에서 초안 적용 기록을 먼저 쓰고 정제한 문구로 상품을 바꾼다. 응답은 상품 수정 모양이고 성공을 감사로 남긴다")
    void applyDraftToProductMarksDraftFirst() {
        given(draftApply.prepareForProduct(5L, java.util.Set.of())).willReturn(draft(
            com.commercefoundry.domainlayer.productdraft.domain.model.ProductDraftStatus.READY, null));
        given(headerUpdate.replaceText(7L, 3L, "새 저고리", null, "<p>본문</p>")).willReturn(detailInfo(7L));

        var response = facade.applyDraftToProduct(toProductCommand(7L, 3L));

        assertThat(response.product().productId()).isEqualTo("7");
        assertThat(response.descriptionHtmlSanitized()).isTrue();
        InOrder order = inOrder(draftApply, headerUpdate);
        order.verify(draftApply).prepareForProduct(5L, java.util.Set.of());
        order.verify(draftApply).markApplied(org.mockito.ArgumentMatchers.eq(5L), org.mockito.ArgumentMatchers.eq(7L), org.mockito.ArgumentMatchers.eq(100L),
            org.mockito.ArgumentMatchers.matches("[0-9a-f]{64}"));
        order.verify(headerUpdate).replaceText(7L, 3L, "새 저고리", null, "<p>본문</p>");
        verify(productAdminAuditProcessor).productDraftAppliedToProduct(100L, 5L, true);
        verify(productAdminAuditProcessor, never()).productUpdated(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyLong(),
            org.mockito.ArgumentMatchers.anyBoolean());
    }

    @Test
    @DisplayName("기존 상품 적용 재시도 — 이미 적용한 초안이면 같은 요청인지 확인하고 지금 상품을 돌려준다. 상품을 다시 바꾸지 않는다")
    void applyDraftToProductReplays() {
        var applied = draft(com.commercefoundry.domainlayer.productdraft.domain.model.ProductDraftStatus.APPLIED,
            new com.commercefoundry.domainlayer.productdraft.domain.model.ProductDraftApplication(7L, 100L, java.time.Instant.parse("2026-11-02T00:00:00Z"),
                "b".repeat(64)));
        given(draftApply.prepareForProduct(5L, java.util.Set.of())).willReturn(applied);
        given(productAdminDetailProcessor.getProduct(7L)).willReturn(detailInfo(7L));

        assertThat(facade.applyDraftToProduct(toProductCommand(7L, 3L)).product().productId()).isEqualTo("7");
        verify(draftApply).requireSameRequest(org.mockito.ArgumentMatchers.eq(applied), org.mockito.ArgumentMatchers.matches("[0-9a-f]{64}"));
        verify(draftApply, never()).markApplied(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyLong(),
            org.mockito.ArgumentMatchers.anyLong(), any());
        verifyNoInteractions(headerUpdate);
    }

    @Test
    @DisplayName("기존 상품 적용 — 버전이 다르면 PRODUCT_010(409) 그대로이고, 다시 읽어도 초안이 적용되지 않았으면(같이 롤백) 실패 감사를 남긴다")
    void applyDraftToProductVersionConflict() {
        var ready = draft(com.commercefoundry.domainlayer.productdraft.domain.model.ProductDraftStatus.READY, null);
        given(draftApply.prepareForProduct(5L, java.util.Set.of())).willReturn(ready);
        given(headerUpdate.replaceText(7L, 2L, "새 저고리", null, "<p>본문</p>"))
            .willThrow(new ProductException(ProductErrorCode.PRODUCT_MODIFICATION_CONFLICT));
        given(draftApply.current(5L)).willReturn(ready);

        assertThatThrownBy(() -> facade.applyDraftToProduct(toProductCommand(7L, 2L))).isInstanceOfSatisfying(ProductException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(ProductErrorCode.PRODUCT_MODIFICATION_CONFLICT));
        verify(draftApply, never()).requireSameRequest(any(), any());
        verify(productAdminAuditProcessor).productDraftAppliedToProduct(100L, 5L, false);
    }

    @Test
    @DisplayName("기존 상품 적용 — 상품 행을 오래 기다리다 롤백되면 500 이 아니라 PRODUCT_010(409)이고, 초안 적용 표시 쪽 실패는 바꾸지 않는다")
    void applyDraftToProductLockTimeoutIsVersionConflict() {
        var ready = draft(com.commercefoundry.domainlayer.productdraft.domain.model.ProductDraftStatus.READY, null);
        given(draftApply.prepareForProduct(5L, java.util.Set.of())).willReturn(ready);
        given(draftApply.current(5L)).willReturn(ready);
        var timeout = new org.springframework.dao.QueryTimeoutException("product row lock timeout");
        given(headerUpdate.replaceText(7L, 2L, "새 저고리", null, "<p>본문</p>")).willThrow(timeout);

        assertThatThrownBy(() -> facade.applyDraftToProduct(toProductCommand(7L, 2L))).isInstanceOfSatisfying(ProductException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(ProductErrorCode.PRODUCT_MODIFICATION_CONFLICT)).hasCause(timeout);

        org.mockito.Mockito.doThrow(timeout).when(draftApply).markApplied(org.mockito.ArgumentMatchers.eq(5L), org.mockito.ArgumentMatchers.eq(7L),
            org.mockito.ArgumentMatchers.anyLong(), any());
        assertThatThrownBy(() -> facade.applyDraftToProduct(toProductCommand(7L, 2L))).isSameAs(timeout);
    }

    @Test
    @DisplayName("기존 상품 적용 hash — 대상 상품 · 버전 · 문구 · 확인 속성이 다르면 다른 요청이고, 새 상품 적용 hash 와도 다르다. 명령 문자열에 상세설명을 싣지 않는다")
    void applyToProductHashSeparatesTargets() {
        var hashes = new com.commercefoundry.domainlayer.product.application.service.processor.ProductFromDraftProcessor();
        String base = hashes.requestHash(toProductCommand(7L, 3L));
        assertThat(base).matches("[0-9a-f]{64}").isEqualTo(hashes.requestHash(toProductCommand(7L, 3L)));
        assertThat(hashes.requestHash(toProductCommand(8L, 3L))).isNotEqualTo(base);
        assertThat(hashes.requestHash(toProductCommand(7L, 4L))).isNotEqualTo(base);
        assertThat(hashes.requestHash(new com.commercefoundry.domainlayer.product.application.command.ProductDraftApplyToProductCommand(5L, 100L, 7L, 3L,
            "새 저고리", null, "<p>본문</p><script>alert(1)</script>", java.util.Set.of("MATERIALS")))).isNotEqualTo(base);
        assertThat(hashes.requestHash(createCommand("<p>본문</p><script>alert(1)</script>"), List.of(), java.util.Set.of())).isNotEqualTo(base);
        assertThat(toProductCommand(7L, 3L).toString()).doesNotContain("본문").doesNotContain("script");
    }

    private com.commercefoundry.persistence.util.SnowflakeIdGenerator idGenerator() {
        var ids = org.mockito.Mockito.mock(com.commercefoundry.persistence.util.SnowflakeIdGenerator.class);
        org.mockito.Mockito.lenient().when(ids.generateId()).thenReturn(7L);
        return ids;
    }

    /** 등록 단계 묶음 — 판정 · 아이디 · 정제는 이 테스트의 mock · 실제 객체를 그대로 쓴다. */
    private com.commercefoundry.domainlayer.product.application.service.processor.ProductCreationPipelineProcessor pipeline(
        com.commercefoundry.domainlayer.product.application.service.processor.ProductRegistrationProcessor registration,
        com.commercefoundry.domainlayer.product.application.service.processor.ProductImageAttachmentProcessor attachment,
        org.springframework.transaction.PlatformTransactionManager transactionManager) {
        return new com.commercefoundry.domainlayer.product.application.service.processor.ProductCreationPipelineProcessor(new ProductDescriptionSanitizer(),
            productWriteProcessor, org.mockito.Mockito.mock(com.commercefoundry.domainlayer.product.application.service.processor.ProductCustomOrderProcessor.class),
            idGenerator(), attachment, registration, transactionManager);
    }

    private com.commercefoundry.domainlayer.product.application.service.processor.ProductImageAttachmentProcessor attachments() {
        return new com.commercefoundry.domainlayer.product.application.service.processor.ProductImageAttachmentProcessor(
            org.mockito.Mockito.mock(com.commercefoundry.domainlayer.product.application.port.out.ProductImageStoragePort.class), idGenerator());
    }

    @Test
    void categoryUpdateLocksTreeBeforeLoadingAndTranslatesBusyLock() {
        var command = new com.commercefoundry.domainlayer.product.application.command.ProductCategoryUpdateCommand(7L, 0, 99L, 1L, List.of());
        var tree = CategoryTree.of(List.of());
        given(categoryProcessor.getTreeForUpdate()).willReturn(tree);
        given(productCategoryUpdateProcessor.update(command, tree)).willThrow(new ProductException(ProductErrorCode.NOT_FOUND_PRODUCT));
        assertThatThrownBy(() -> facade.updateCategories(command)).isInstanceOf(ProductException.class);
        var order = inOrder(categoryProcessor, productCategoryUpdateProcessor);
        order.verify(categoryProcessor).getTreeForUpdate();
        order.verify(productCategoryUpdateProcessor).update(command, tree);
        verify(productAdminAuditProcessor).productCategoriesReplaced(99L, 7L, false);

        given(categoryProcessor.getTreeForUpdate()).willThrow(new PessimisticLockingFailureException("busy"));
        assertThatThrownBy(() -> facade.updateCategories(command)).isInstanceOfSatisfying(ProductException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(ProductErrorCode.CATEGORY_BUSY));
    }

    @Test
    void deleteDelegatesWithoutQueryingChildrenOrIssuingUploads() {
        facade.delete(7L, 99L);
        verify(productDeleteProcessor).delete(7L);
        verify(productAdminAuditProcessor).productDeleted(99L, 7L, true);
        verifyNoInteractions(categoryProcessor, productAdminDetailProcessor, productAdminQueryProcessor, productWriteProcessor);
    }

    @Test
    void failedDeleteKeepsOriginalFailureAndAuditTarget() {
        var failure = new com.commercefoundry.domainlayer.product.application.exception.ProductException(
            com.commercefoundry.domainlayer.product.application.exception.ProductErrorCode.NOT_FOUND_PRODUCT);
        org.mockito.Mockito.doThrow(failure).when(productDeleteProcessor).delete(7L);
        assertThatThrownBy(() -> facade.delete(7L, 99L)).isSameAs(failure);
        verify(productAdminAuditProcessor).productDeleted(99L, 7L, false);
    }

    @Test
    @DisplayName("등록 — 구성 판정을 잠금 전에 하고, 잠근 카테고리 트리로 존재를 본 뒤 정제본을 저장한다. 응답은 저장된 상세와 정제 여부다")
    void create() {
        ProductCreateCommand command = createCommand("<p>본문</p><script>alert(1)</script>");
        CategoryTree tree = CategoryTree.of(List.of());
        given(productWriteProcessor.displayCategoryIdsOf(command)).willReturn(List.of(12L));
        given(categoryProcessor.getTreeForUpdate()).willReturn(tree);
        given(productWriteProcessor.create(command, "<p>본문</p>", List.of(12L), 7L)).willReturn(7L);
        given(productAdminDetailProcessor.getProduct(7L)).willReturn(detailInfo(7L));

        ProductCreateAdminResponse response = facade.create(command);

        InOrder order = inOrder(productWriteProcessor, categoryProcessor);
        order.verify(productWriteProcessor).validate(command);
        order.verify(categoryProcessor).getTreeForUpdate();
        order.verify(productWriteProcessor).requireCategories(tree, List.of(12L));
        order.verify(productWriteProcessor).create(command, "<p>본문</p>", List.of(12L), 7L);
        assertThat(response.descriptionHtmlSanitized()).isTrue();
        assertThat(response.product().productId()).isEqualTo("7");
    }

    @Test
    @DisplayName("이관 본문 — 승인된 img src만 치환한 뒤 허용된 본문 구조로 정제해 상품 쓰기에 전달한다")
    void createPassesRewrittenMigrationHtmlThroughTheExistingAllowlist() {
        String mediaBase = "https://media.example.test";
        String imageKey = "products/migrated/" + "a".repeat(64) + ".png";
        String alternateKey = "products/migrated/" + "b".repeat(64) + ".webp";
        String imageUrl = mediaBase + "/" + imageKey;
        String alternateUrl = mediaBase + "/" + alternateKey;
        String approved = "https://source.example.test/chart.png";
        String alternate = "https://source.example.test/chart-wide.webp";
        String unresolved = "https://source.example.test/detail.png";
        String html = """
            <figure>
              <picture>
                <source srcset="%2$s">
                <img src="%1$s" srcset="%2$s 2x" data-src="%2$s" alt="합성 치수표" width="320" onload="example()">
              </picture>
              <figcaption>치수 안내</figcaption>
            </figure>
            <table><tbody><tr><td>합성 치수</td></tr></tbody></table>
            <img src="%3$s" alt="기존 상세 이미지">
            """.formatted(approved, alternate, unresolved);
        var rewriter = new ProductDetailImageReferenceRewriter(MediaUrlPolicy.of(mediaBase));
        var rewritten = rewriter.rewrite(html, Map.of(
            approved, new ApprovedImage(imageKey, imageUrl),
            alternate, new ApprovedImage(alternateKey, alternateUrl)
        ));
        assertThat(rewritten.replacedReferences()).isOne();
        assertThat(rewritten.unresolvedReferences()).isOne();
        ProductCreateCommand command = createCommand(rewritten.html());
        given(productWriteProcessor.displayCategoryIdsOf(command)).willReturn(List.of(12L));
        given(categoryProcessor.getTreeForUpdate()).willReturn(CategoryTree.of(List.of()));
        given(productWriteProcessor.create(eq(command), anyString(), eq(List.of(12L)), eq(7L))).willReturn(7L);
        given(productAdminDetailProcessor.getProduct(7L)).willReturn(detailInfo(7L));

        ProductCreateAdminResponse response = facade.create(command);

        var savedHtml = ArgumentCaptor.forClass(String.class);
        verify(productWriteProcessor).create(eq(command), savedHtml.capture(), eq(List.of(12L)), eq(7L));
        var body = Jsoup.parseBodyFragment(savedHtml.getValue()).body();
        assertThat(body.select("img[src]").eachAttr("src")).containsExactly(imageUrl, unresolved);
        assertThat(body.select("figure > img")).singleElement().satisfies(image -> {
            assertThat(image.attr("alt")).isEqualTo("합성 치수표");
            assertThat(image.attr("width")).isEqualTo("320");
            assertThat(image.attr("loading")).isEqualTo("lazy");
            assertThat(image.attr("decoding")).isEqualTo("async");
        });
        assertThat(body.select("figure > figcaption").text()).isEqualTo("치수 안내");
        assertThat(body.select("table td").text()).isEqualTo("합성 치수");
        assertThat(body.select("picture, source, [srcset], [data-src], [onload]")).isEmpty();
        assertThat(savedHtml.getValue()).doesNotContain(approved, alternate, alternateUrl);
        assertThat(response.descriptionHtmlSanitized()).isTrue();
    }

    @Test
    @DisplayName("등록 — 카테고리 잠금을 시간 안에 얻지 못하면 409 · PRODUCT_045 이고 저장하지 않는다")
    void createLockTimeout() {
        ProductCreateCommand command = createCommand(null);
        given(productWriteProcessor.displayCategoryIdsOf(command)).willReturn(List.of(12L));
        given(categoryProcessor.getTreeForUpdate()).willThrow(new PessimisticLockingFailureException("lock"));

        assertThatThrownBy(() -> facade.create(command))
            .isInstanceOfSatisfying(ProductException.class, exception -> assertThat(exception.getErrorCode()).isEqualTo(ProductErrorCode.CATEGORY_BUSY));
        verify(productWriteProcessor, never()).create(any(), any(), any(), org.mockito.ArgumentMatchers.anyLong());
        verify(productAdminAuditProcessor).productCreated(100L, null, false);
    }

    private static com.commercefoundry.domainlayer.productdraft.domain.model.ProductDraft draft(
        com.commercefoundry.domainlayer.productdraft.domain.model.ProductDraftStatus status,
        com.commercefoundry.domainlayer.productdraft.domain.model.ProductDraftApplication application) {
        var candidate = new com.commercefoundry.domainlayer.productdraft.domain.model.ProductDraftCandidate(
            new com.commercefoundry.domainlayer.productdraft.domain.model.ProductDraftCandidate.Suggestion("저고리", "설명", List.of(), "제목", "소개", List.of()),
            List.of(), List.of());
        return new com.commercefoundry.domainlayer.productdraft.domain.model.ProductDraft(5L, status, 100L,
            new com.commercefoundry.domainlayer.productdraft.domain.model.ProductDraftFacts(null, null, null, null, null, null, null, null, null, null),
            List.of(), null, null, java.time.Instant.parse("2099-01-01T00:00:00Z"), java.time.Instant.parse("2026-11-01T00:00:00Z"),
            new com.commercefoundry.domainlayer.productdraft.domain.model.ProductDraftGeneration(1, 100L, java.time.Instant.parse("2026-11-01T00:00:00Z"),
                "a".repeat(64), 9L), candidate, null, application);
    }

    private static com.commercefoundry.domainlayer.product.application.command.ProductDraftApplyCommand applyCommand() {
        return new com.commercefoundry.domainlayer.product.application.command.ProductDraftApplyCommand(5L, 100L, 1, createCommand("<p>본문</p>"), List.of(),
            java.util.Set.of());
    }

    @Test
    @DisplayName("초안 적용 — 판정 → 등록 트랜잭션에서 초안 적용 기록을 카테고리 잠금 · 상품 저장보다 먼저 쓴다. 성공을 적용 감사로 남긴다")
    void applyDraftMarksDraftFirstInRegistrationTransaction() {
        var command = applyCommand();
        given(draftApply.prepare(5L, 1, java.util.Set.of(), 0)).willReturn(draft(
            com.commercefoundry.domainlayer.productdraft.domain.model.ProductDraftStatus.READY, null));
        given(productWriteProcessor.displayCategoryIdsOf(any())).willReturn(List.of(12L));
        given(categoryProcessor.getTreeForUpdate()).willReturn(CategoryTree.of(List.of()));
        given(productWriteProcessor.create(any(), org.mockito.ArgumentMatchers.eq("<p>본문</p>"), org.mockito.ArgumentMatchers.eq(List.of(12L)),
            org.mockito.ArgumentMatchers.eq(7L))).willReturn(7L);
        given(productAdminDetailProcessor.getProduct(7L)).willReturn(detailInfo(7L));

        ProductCreateAdminResponse response = facade.applyDraft(command);

        assertThat(response.product().productId()).isEqualTo("7");
        InOrder order = inOrder(draftApply, categoryProcessor, productWriteProcessor);
        order.verify(draftApply).prepare(5L, 1, java.util.Set.of(), 0);
        order.verify(draftApply).markApplied(org.mockito.ArgumentMatchers.eq(5L), org.mockito.ArgumentMatchers.eq(1), org.mockito.ArgumentMatchers.eq(7L), org.mockito.ArgumentMatchers.eq(100L),
            org.mockito.ArgumentMatchers.matches("[0-9a-f]{64}"));
        order.verify(categoryProcessor).getTreeForUpdate();
        order.verify(productWriteProcessor).create(any(), any(), any(), org.mockito.ArgumentMatchers.anyLong());
        verify(productAdminAuditProcessor).productDraftApplied(100L, 5L, true);
        verify(productAdminAuditProcessor, never()).productCreated(org.mockito.ArgumentMatchers.anyLong(), any(), org.mockito.ArgumentMatchers.anyBoolean());
    }

    @Test
    @DisplayName("초안 적용 재시도 — 이미 적용한 초안이면 같은 검토 값인지 확인하고 만든 상품을 돌려준다. 상품을 다시 만들지 않는다")
    void applyDraftReplaysAppliedDraft() {
        var command = applyCommand();
        var applied = draft(com.commercefoundry.domainlayer.productdraft.domain.model.ProductDraftStatus.APPLIED,
            new com.commercefoundry.domainlayer.productdraft.domain.model.ProductDraftApplication(7L, 100L, java.time.Instant.parse("2026-11-02T00:00:00Z"),
                "b".repeat(64)));
        given(draftApply.prepare(5L, 1, java.util.Set.of(), 0)).willReturn(applied);
        given(productAdminDetailProcessor.getProduct(7L)).willReturn(detailInfo(7L));

        assertThat(facade.applyDraft(command).product().productId()).isEqualTo("7");
        verify(draftApply).requireSameRequest(org.mockito.ArgumentMatchers.eq(applied), org.mockito.ArgumentMatchers.matches("[0-9a-f]{64}"));
        verify(draftApply, never()).markApplied(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyLong(),
            org.mockito.ArgumentMatchers.anyLong(), any());
        verifyNoInteractions(categoryProcessor);
        verify(productAdminAuditProcessor).productDraftApplied(100L, 5L, true);
    }

    @Test
    @DisplayName("초안 적용 경합 — 적용 기록에서 지면(동시 적용이 먼저 커밋) 롤백 뒤 다시 읽어 그 적용으로 판정한다")
    void applyDraftLoserReplaysWinner() {
        var command = applyCommand();
        given(draftApply.prepare(5L, 1, java.util.Set.of(), 0)).willReturn(draft(
            com.commercefoundry.domainlayer.productdraft.domain.model.ProductDraftStatus.READY, null));
        given(productWriteProcessor.displayCategoryIdsOf(any())).willReturn(List.of(12L));
        given(draftApply.markApplied(org.mockito.ArgumentMatchers.eq(5L), org.mockito.ArgumentMatchers.eq(1), org.mockito.ArgumentMatchers.eq(7L), org.mockito.ArgumentMatchers.eq(100L), any()))
            .willThrow(new ProductDraftException(
                ProductDraftErrorCode.DRAFT_BUSY));
        var winner = draft(com.commercefoundry.domainlayer.productdraft.domain.model.ProductDraftStatus.APPLIED,
            new com.commercefoundry.domainlayer.productdraft.domain.model.ProductDraftApplication(8L, 101L, java.time.Instant.parse("2026-11-02T00:00:00Z"),
                "b".repeat(64)));
        given(draftApply.current(5L, 1)).willReturn(winner);
        given(productAdminDetailProcessor.getProduct(8L)).willReturn(detailInfo(8L));

        assertThat(facade.applyDraft(command).product().productId()).isEqualTo("8");
        verify(categoryProcessor, never()).getTreeForUpdate();
        verify(draftApply).requireSameRequest(org.mockito.ArgumentMatchers.eq(winner), any());
    }

    @Test
    @DisplayName("초안 적용 — 초안 이미지가 바뀌어 첨부가 PRODUCT_032 면 운영자 문구 PRODUCT_015(409)로 바꾸고 적용 기록을 쓰지 않는다")
    void applyDraftTranslatesChangedImage() {
        var attachment = org.mockito.Mockito.mock(
            com.commercefoundry.domainlayer.product.application.service.processor.ProductImageAttachmentProcessor.class);
        var subject = new ProductAdminFacade(pipeline(null, attachment, new TestTransactionManager(null)), attachment, new TestTransactionManager(null),
            categoryProcessor, productAdminQueryProcessor,
            new ProductAdminPresenter(), productAdminDetailProcessor, new ProductDescriptionSanitizer(), null,
            productDeleteProcessor, org.mockito.Mockito.mock(com.commercefoundry.domainlayer.product.application.service.processor.ProductHeaderUpdateProcessor.class),
            productCategoryUpdateProcessor,
            productAdminAuditProcessor, org.mockito.Mockito.mock(com.commercefoundry.domainlayer.product.application.service.processor.ProductPricingUpdateProcessor.class),
            org.mockito.Mockito.mock(com.commercefoundry.domainlayer.product.application.service.processor.ProductImagesPrepareProcessor.class),
            org.mockito.Mockito.mock(com.commercefoundry.domainlayer.product.application.service.processor.ProductImagesUpdateProcessor.class),
            org.mockito.Mockito.mock(com.commercefoundry.domainlayer.product.application.service.processor.ProductOptionsUpdateProcessor.class),
            org.mockito.Mockito.mock(com.commercefoundry.domainlayer.product.application.service.processor.ProductCustomOrderProcessor.class),
            new com.commercefoundry.domainlayer.product.application.service.processor.ProductFromDraftProcessor(), draftApply);
        given(draftApply.prepare(5L, 1, java.util.Set.of(), 0)).willReturn(draft(
            com.commercefoundry.domainlayer.productdraft.domain.model.ProductDraftStatus.READY, null));
        given(productWriteProcessor.displayCategoryIdsOf(any())).willReturn(List.of(12L));
        given(attachment.attach(org.mockito.ArgumentMatchers.eq(7L), any(ProductCreateCommand.class)))
            .willThrow(new ProductException(ProductErrorCode.IMAGE_UPLOAD_NOT_FOUND));

        assertThatThrownBy(() -> subject.applyDraft(applyCommand())).isInstanceOfSatisfying(ProductException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(ProductErrorCode.DRAFT_IMAGE_CHANGED));
        verify(draftApply, never()).markApplied(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyLong(),
            org.mockito.ArgumentMatchers.anyLong(), any());
        verify(productAdminAuditProcessor).productDraftApplied(100L, 5L, false);
    }

    @Test
    @DisplayName("다른 회차가 동시 적용을 먼저 커밋하면 상품 응답을 재생하지 않고 064 를 반환한다")
    void applyDraftDoesNotReplayAfterGenerationChanges() {
        var command = applyCommand();
        given(draftApply.prepare(5L, 1, java.util.Set.of(), 0)).willReturn(draft(
            com.commercefoundry.domainlayer.productdraft.domain.model.ProductDraftStatus.READY, null));
        given(productWriteProcessor.displayCategoryIdsOf(any())).willReturn(List.of(12L));
        given(draftApply.markApplied(org.mockito.ArgumentMatchers.eq(5L), org.mockito.ArgumentMatchers.eq(1), org.mockito.ArgumentMatchers.eq(7L),
            org.mockito.ArgumentMatchers.eq(100L), any())).willThrow(new ProductDraftException(ProductDraftErrorCode.DRAFT_BUSY));
        given(draftApply.current(5L, 1)).willThrow(new ProductDraftException(ProductDraftErrorCode.APPLY_GENERATION_MISMATCH));

        assertThatThrownBy(() -> facade.applyDraft(command)).isInstanceOfSatisfying(ProductDraftException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo(ProductDraftErrorCode.APPLY_GENERATION_MISMATCH));
        verifyNoInteractions(categoryProcessor, productAdminDetailProcessor);
        verify(productWriteProcessor, never()).create(any(), any(), any(), org.mockito.ArgumentMatchers.anyLong());
        verify(draftApply, never()).requireSameRequest(any(), any());
        verify(productAdminAuditProcessor).productDraftApplied(100L, 5L, false);
    }

    private static ProductCreateCommand createCommand(String descriptionHtml) {
        return ProductCreateCommand.builder()
            .name("저고리").descriptionHtml(descriptionHtml).categoryId(12L).categoryIds(List.of())
            .saleStatus(SaleStatus.ON_SALE).visible(true).salePrice(Money.of(59_000, KRW))
            .optionGroups(List.of())
            .skus(List.of(ProductCreateCommand.Sku.builder().optionValues(List.of()).additionalPrice(Money.of(0, KRW)).saleStatus(SaleStatus.ON_SALE).build()))
            .createdByMemberId(100L)
            .build();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void deletesOnlyWhenTransactionConfirmsRollback(boolean confirmedRollback) {
        var attachment = org.mockito.Mockito.mock(
            com.commercefoundry.domainlayer.product.application.service.processor.ProductImageAttachmentProcessor.class);
        var registration = org.mockito.Mockito.mock(
            com.commercefoundry.domainlayer.product.application.service.processor.ProductRegistrationProcessor.class);
        var command = createCommand(null);
        var image = new com.commercefoundry.domainlayer.product.domain.model.ProductImage(8, 7,
            com.commercefoundry.domainlayer.product.domain.model.ImageType.THUMBNAIL, "https://media.example.com/8.png",
            null, null, null, 0, null, "products/7/8.png");
        given(attachment.attach(7, command)).willReturn(List.of(image));
        RuntimeException failure = confirmedRollback ? new IllegalStateException("registration failed")
            : new org.springframework.transaction.TransactionSystemException("commit outcome unknown");
        org.mockito.Mockito.doAnswer(call -> {
            if (confirmedRollback) {
                throw failure;
            }
            return detailInfo(7L);
        }).when(registration).register(org.mockito.ArgumentMatchers.eq(7L), org.mockito.ArgumentMatchers.eq(command),
            isNull(), any(), any(), any());
        var transactionManager = new TestTransactionManager(confirmedRollback ? null : failure);
        var subject = new ProductAdminFacade(pipeline(registration, attachment, transactionManager), attachment,
            transactionManager, categoryProcessor, productAdminQueryProcessor,
            new ProductAdminPresenter(), productAdminDetailProcessor, new ProductDescriptionSanitizer(), null,
            productDeleteProcessor, org.mockito.Mockito.mock(com.commercefoundry.domainlayer.product.application.service.processor.ProductHeaderUpdateProcessor.class),
            productCategoryUpdateProcessor,
            productAdminAuditProcessor, org.mockito.Mockito.mock(com.commercefoundry.domainlayer.product.application.service.processor.ProductPricingUpdateProcessor.class),
            org.mockito.Mockito.mock(com.commercefoundry.domainlayer.product.application.service.processor.ProductImagesPrepareProcessor.class),
            org.mockito.Mockito.mock(com.commercefoundry.domainlayer.product.application.service.processor.ProductImagesUpdateProcessor.class),
            org.mockito.Mockito.mock(com.commercefoundry.domainlayer.product.application.service.processor.ProductOptionsUpdateProcessor.class),
            org.mockito.Mockito.mock(com.commercefoundry.domainlayer.product.application.service.processor.ProductCustomOrderProcessor.class),
            new com.commercefoundry.domainlayer.product.application.service.processor.ProductFromDraftProcessor(), draftApply);
        assertThatThrownBy(() -> subject.create(command)).isSameAs(failure);
        verify(attachment, org.mockito.Mockito.times(confirmedRollback ? 1 : 0)).cleanup(List.of("products/7/8.png"));
        verify(productAdminAuditProcessor).productCreated(100L, null, false);
    }

    @Test
    void committedImageSurvivesPresenterFailure() {
        var attachment = org.mockito.Mockito.mock(
            com.commercefoundry.domainlayer.product.application.service.processor.ProductImageAttachmentProcessor.class);
        var registration = org.mockito.Mockito.mock(
            com.commercefoundry.domainlayer.product.application.service.processor.ProductRegistrationProcessor.class);
        var presenter = org.mockito.Mockito.mock(ProductAdminPresenter.class);
        var command = createCommand(null);
        given(attachment.attach(7, command)).willReturn(List.of(new com.commercefoundry.domainlayer.product.domain.model.ProductImage(
            8, 7, com.commercefoundry.domainlayer.product.domain.model.ImageType.THUMBNAIL,
            "https://media.example.com/8.png", null, null, null, 0, null, "products/7/8.png")));
        given(registration.register(org.mockito.ArgumentMatchers.eq(7L), org.mockito.ArgumentMatchers.eq(command),
            isNull(), any(), any(), any())).willReturn(detailInfo(7L));
        var failure = new IllegalStateException("response conversion");
        given(presenter.toCreateResponse(any(), org.mockito.ArgumentMatchers.anyBoolean())).willThrow(failure);
        var transactionManager = new TestTransactionManager(null);
        var subject = new ProductAdminFacade(pipeline(registration, attachment, transactionManager), attachment, transactionManager,
            categoryProcessor, productAdminQueryProcessor,
            presenter, productAdminDetailProcessor, new ProductDescriptionSanitizer(), null,
            productDeleteProcessor, org.mockito.Mockito.mock(com.commercefoundry.domainlayer.product.application.service.processor.ProductHeaderUpdateProcessor.class),
            productCategoryUpdateProcessor,
            productAdminAuditProcessor, org.mockito.Mockito.mock(com.commercefoundry.domainlayer.product.application.service.processor.ProductPricingUpdateProcessor.class),
            org.mockito.Mockito.mock(com.commercefoundry.domainlayer.product.application.service.processor.ProductImagesPrepareProcessor.class),
            org.mockito.Mockito.mock(com.commercefoundry.domainlayer.product.application.service.processor.ProductImagesUpdateProcessor.class),
            org.mockito.Mockito.mock(com.commercefoundry.domainlayer.product.application.service.processor.ProductOptionsUpdateProcessor.class),
            org.mockito.Mockito.mock(com.commercefoundry.domainlayer.product.application.service.processor.ProductCustomOrderProcessor.class),
            new com.commercefoundry.domainlayer.product.application.service.processor.ProductFromDraftProcessor(), draftApply);
        assertThatThrownBy(() -> subject.create(command)).isSameAs(failure);
        verify(attachment, never()).cleanup(any());
        // 상품은 커밋됐다 — 응답 조립 실패와 무관하게 등록 성공으로 남긴다
        verify(productAdminAuditProcessor).productCreated(100L, 7L, true);
    }

    @Test
    @DisplayName("이미지 업로드 발급 — 성공은 키 토큰을 대상으로, 실패는 대상 없이 감사를 남긴다(키 원문 · 회원 아이디는 싣지 않는다)")
    void issueImageUploadAudits() {
        var uploads = org.mockito.Mockito.mock(
            com.commercefoundry.domainlayer.product.application.service.processor.ProductImageUploadProcessor.class);
        var subject = new ProductAdminFacade(null, null, new TestTransactionManager(null),
            categoryProcessor, productAdminQueryProcessor,
            new ProductAdminPresenter(), productAdminDetailProcessor, new ProductDescriptionSanitizer(), uploads,
            productDeleteProcessor, org.mockito.Mockito.mock(com.commercefoundry.domainlayer.product.application.service.processor.ProductHeaderUpdateProcessor.class),
            productCategoryUpdateProcessor,
            productAdminAuditProcessor, org.mockito.Mockito.mock(com.commercefoundry.domainlayer.product.application.service.processor.ProductPricingUpdateProcessor.class),
            org.mockito.Mockito.mock(com.commercefoundry.domainlayer.product.application.service.processor.ProductImagesPrepareProcessor.class),
            org.mockito.Mockito.mock(com.commercefoundry.domainlayer.product.application.service.processor.ProductImagesUpdateProcessor.class),
            org.mockito.Mockito.mock(com.commercefoundry.domainlayer.product.application.service.processor.ProductOptionsUpdateProcessor.class),
            org.mockito.Mockito.mock(com.commercefoundry.domainlayer.product.application.service.processor.ProductCustomOrderProcessor.class),
            new com.commercefoundry.domainlayer.product.application.service.processor.ProductFromDraftProcessor(), draftApply);
        var key = com.commercefoundry.domainlayer.product.domain.model.ProductImageUploadKey.issue(
            100L, com.commercefoundry.domainlayer.product.domain.model.ProductImageFormat.PNG);
        given(uploads.issue(100L, "image/png", 10L)).willReturn(new com.commercefoundry.domainlayer.product.application.info.ProductImageUploadInfo(
            key.value(), "https://storage.example.com/put", "PUT", java.util.Map.of(), java.time.Instant.parse("2099-01-01T00:00:00Z")));
        var failure = new IllegalStateException("storage");
        given(uploads.issue(100L, "image/png", 20L)).willThrow(failure);

        subject.issueImageUpload(100L, "image/png", 10L);
        assertThatThrownBy(() -> subject.issueImageUpload(100L, "image/png", 20L)).isSameAs(failure);

        verify(productAdminAuditProcessor).productImageUploadIssued(100L, key.token(), true);
        verify(productAdminAuditProcessor).productImageUploadIssued(100L, null, false);
    }

    /** 실제 Spring 완료 콜백을 실행하되 DB 자원은 필요 없는 단위 테스트용 트랜잭션 매니저. */
    private static final class TestTransactionManager extends org.springframework.transaction.support.AbstractPlatformTransactionManager {
        private final RuntimeException commitFailure;

        private TestTransactionManager(RuntimeException commitFailure) {
            this.commitFailure = commitFailure;
        }

        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, org.springframework.transaction.TransactionDefinition definition) {
            assertThat(definition.getTimeout()).isEqualTo(5);
        }

        @Override
        protected void doCommit(org.springframework.transaction.support.DefaultTransactionStatus status) {
            if (commitFailure != null) {
                throw commitFailure;
            }
        }

        @Override
        protected void doRollback(org.springframework.transaction.support.DefaultTransactionStatus status) {
        }
    }

    private static ProductAdminDetailInfo detailInfo(long productId) {
        Product product = new Product(productId, 12L, "저고리", null, "<p>본문</p>", SaleStatus.ON_SALE, true, Money.of(59_000, KRW), null, null,
            false, null, null, false, null, 0L, null, 100L);
        return new ProductAdminDetailInfo(product, List.of(12L), List.of(), List.of(), List.of(), List.of(), List.of());
    }

    @Test
    @DisplayName("카테고리 조건은 카테고리 컨텍스트가 펼친 하위 포함 집합으로 넘긴다")
    void expandsCategorySubtree() {
        ProductAdminSearchCommand command = ProductAdminSearchCommand.builder().categoryId(10L).sortType(ProductAdminSortType.NEWEST).page(0).size(20).build();
        given(categoryProcessor.subtreeIdsOf(10L)).willReturn(Set.of(10L, 11L, 111L));
        given(productAdminQueryProcessor.search(any(), any())).willReturn(new PageImpl<>(List.of(), PageRequest.of(0, 20), 0));

        facade.searchProducts(command);

        verify(productAdminQueryProcessor).search(command, Set.of(10L, 11L, 111L));
    }

    @Test
    @DisplayName("카테고리 조건이 없으면 카테고리를 읽지 않고 null 로 넘긴다")
    void noCategory() {
        given(productAdminQueryProcessor.search(any(), isNull())).willReturn(new PageImpl<>(List.of(), PageRequest.of(0, 20), 0));

        facade.searchProducts(ALL);

        verify(productAdminQueryProcessor).search(ALL, null);
        verifyNoInteractions(categoryProcessor);
    }

    @Test
    @DisplayName("응답은 페이지 정보(자르기 전 전체 건수)를 그대로 두고 항목을 아이디 String · {amount, currency} · {code, name, description} 으로 바꾼다")
    void presentsPage() {
        ProductAdminListItemInfo info = ProductAdminListItemInfo.builder()
            .productId(4611686018427387904L)
            .name("저고리")
            .thumbnailUrl("https://cdn.example.com/p.jpg")
            .salePrice(Money.of(39_000, KRW))
            .listPrice(null)
            .saleStatus(SaleStatus.STOP_SELLING)
            .visible(false)
            .availability(SaleAvailability.STOP_SELLING)
            .skuCount(2)
            .updatedAt(Instant.parse("2026-10-18T09:00:00Z"))
            .build();
        given(productAdminQueryProcessor.search(any(), isNull())).willReturn(new PageImpl<>(List.of(info), PageRequest.of(1, 1), 3));

        PageResponse<ProductListAdminItem> page = facade.searchProducts(ALL);

        assertThat(page.page()).isEqualTo(1);
        assertThat(page.size()).isEqualTo(1);
        assertThat(page.totalElements()).isEqualTo(3);
        assertThat(page.totalPages()).isEqualTo(3);
        ProductListAdminItem item = page.contents().getFirst();
        assertThat(item.productId()).isEqualTo("4611686018427387904");
        assertThat(item.thumbnailUrl()).isEqualTo("https://cdn.example.com/p.jpg");
        assertThat(item.salePrice().amount()).isEqualTo(39_000);
        assertThat(item.salePrice().currency()).isEqualTo("KRW");
        assertThat(item.listPrice()).isNull();
        assertThat(item.saleStatus().code()).isEqualTo("STOP_SELLING");
        assertThat(item.saleStatus().name()).isEqualTo("판매 종료");
        assertThat(item.availability().code()).isEqualTo("STOP_SELLING");
        assertThat(item.visible()).isFalse();
        assertThat(item.skuCount()).isEqualTo(2);
        assertThat(item.updatedAt()).isEqualTo(Instant.parse("2026-10-18T09:00:00Z"));
    }
}
