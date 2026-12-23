package com.commercefoundry.domainlayer.migration.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.Mockito.mock;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.migration.adapter.out.client.feign.Cafe24DetailImageReplacementClient;
import com.commercefoundry.domainlayer.migration.adapter.out.client.feign.Cafe24DetailImageSourceClient;
import com.commercefoundry.domainlayer.product.adapter.in.internal.dto.request.ProductDetailImageReplacementRequest;
import com.commercefoundry.domainlayer.product.adapter.in.internal.presenter.ProductDetailImageInternalPresenter;
import com.commercefoundry.domainlayer.product.adapter.out.storage.ProductDetailImageStorageAdapter;
import com.commercefoundry.domainlayer.product.application.exception.ProductException;
import com.commercefoundry.domainlayer.product.application.port.out.ProductRepositoryPort;
import com.commercefoundry.domainlayer.product.application.service.ProductDetailImageInternalFacade;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductDescriptionSanitizer;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductDetailImageBodyRewriteProcessor;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductDetailImageReferenceRewriter;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductHeaderUpdateProcessor;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductLookupProcessor;
import com.commercefoundry.domainlayer.product.domain.model.Product;
import com.commercefoundry.domainlayer.product.domain.model.SaleStatus;
import com.commercefoundry.global.media.MediaUrlPolicy;
import com.commercefoundry.global.properties.ProductDetailImageMigrationProperties;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import com.commercefoundry.storage.client.ObjectStorageClient;
import feign.FeignException;
import feign.Request;
import feign.RetryableException;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

/** product-service 의 실제 교체 Facade 를 메모리 상품에 잇고 operations-service 의 두 Feign 계약으로 부른다. 요청과 응답은 JSON 으로 오간다. */
final class ManagedRewriteProductFixture implements Cafe24DetailImageSourceClient, Cafe24DetailImageReplacementClient {

    static final long PRODUCT_ID = 7301L;

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Validator VALIDATOR = Validation.buildDefaultValidatorFactory().getValidator();

    private final ProductDetailImageInternalFacade facade;
    private Product product;
    private int saves;
    private boolean editBeforeReplacement;
    private boolean loseResponse;

    ManagedRewriteProductFixture(String html, String htmlEn, ObjectStorageClient storage, String mediaBase) {
        product = product(html, htmlEn, 3L);
        ProductRepositoryPort repository = mock(ProductRepositoryPort.class);
        given(repository.findAllByIdsIncludingHidden(anyCollection())).willAnswer(call -> List.of(product));
        willAnswer(call -> {
            Product updated = call.getArgument(0);
            assertThat(updated.version()).isEqualTo(product.version());
            product = product(updated.descriptionHtml(), updated.descriptionHtmlEn(), product.version() + 1);
            saves++;
            return null;
        }).given(repository).update(any());
        MediaUrlPolicy media = MediaUrlPolicy.of(mediaBase);
        facade = new ProductDetailImageInternalFacade(mock(PlatformTransactionManager.class), new ProductLookupProcessor(repository),
            new ProductDetailImageBodyRewriteProcessor(new ProductDetailImageStorageAdapter(storage), new ProductDetailImageReferenceRewriter(media),
                new ProductDescriptionSanitizer(), media, new ProductDetailImageMigrationProperties(true, Duration.ofSeconds(60))),
            new ProductHeaderUpdateProcessor(repository, null), new ProductDetailImageInternalPresenter());
    }

    Product product() {
        return product;
    }

    int saves() {
        return saves;
    }

    /** 다음 교체 요청이 도착하기 전에 다른 운영자가 상품을 저장한다. */
    void editBeforeNextReplacement() {
        editBeforeReplacement = true;
    }

    /** 다음 교체는 저장까지 끝나지만 호출자가 응답을 받지 못한다. */
    void loseNextResponse() {
        loseResponse = true;
    }

    @Override
    public ResponseEntity<byte[]> detailImageSources(long productId) {
        return ok(facade.getSources(productId));
    }

    @Override
    public ResponseEntity<byte[]> replace(long productId, ReplacementRequest request) {
        var received = JSON.readValue(JSON.writeValueAsBytes(request), ProductDetailImageReplacementRequest.class);
        assertThat(VALIDATOR.validate(received)).isEmpty();
        if (editBeforeReplacement) {
            editBeforeReplacement = false;
            product = product(product.descriptionHtml(), product.descriptionHtmlEn(), product.version() + 1);
        }
        ResponseEntity<byte[]> response;
        try {
            response = ok(facade.replace(received.toCommand(productId)));
        } catch (ProductException refused) {
            var code = refused.getErrorCode();
            throw FeignException.errorStatus("replace", feign.Response.builder().status(code.getHttpStatus().value()).request(request())
                .body(JSON.writeValueAsBytes(Response.fail(code.getCode(), code.getMessage()))).build());
        }
        if (loseResponse) {
            loseResponse = false;
            throw new RetryableException(-1, "synthetic timeout", Request.HttpMethod.POST, new SocketTimeoutException(), (Long) null, request());
        }
        return response;
    }

    private static ResponseEntity<byte[]> ok(Object body) {
        return ResponseEntity.ok(JSON.writeValueAsBytes(Response.success(body)));
    }

    private static Request request() {
        return Request.create(Request.HttpMethod.POST, "http://product-service", Map.of(), null, StandardCharsets.UTF_8, null);
    }

    private static Product product(String html, String htmlEn, long version) {
        return new Product(PRODUCT_ID, 5L, "합성 상품", null, html, SaleStatus.ON_SALE, true, Money.of(1000, CurrencyCode.KRW), null, null,
            false, null, null, false, null, version, null, null, null, null, htmlEn);
    }
}
