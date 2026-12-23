package com.commercefoundry.domainlayer.product.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.product.adapter.in.internal.presenter.ProductDetailImageInternalPresenter;
import com.commercefoundry.domainlayer.product.application.command.ProductDetailImageReplacementCommand;
import com.commercefoundry.domainlayer.product.application.exception.ProductDetailImageErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.ProductDetailImageException;
import com.commercefoundry.domainlayer.product.application.port.out.ProductDetailImageStoragePort;
import com.commercefoundry.domainlayer.product.application.port.out.ProductRepositoryPort;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductDescriptionSanitizer;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductDetailImageBodyRewriteProcessor;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductDetailImageReferenceRewriter;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductHeaderUpdateProcessor;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductLookupProcessor;
import com.commercefoundry.global.media.MediaUrlPolicy;
import com.commercefoundry.global.properties.ProductDetailImageMigrationProperties;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.transaction.PlatformTransactionManager;

/** 거절이 DB · 스토리지보다 먼저인지 본다. 저장 · 경합 · 트랜잭션 경계는 {@code ProductDetailImageReplacementIntegrationTest} 가 실제 DB 로 본다. */
class ProductDetailImageInternalFacadeTest {

    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
    private final ProductRepositoryPort products = mock(ProductRepositoryPort.class);
    private final ProductDetailImageStoragePort storage = mock(ProductDetailImageStoragePort.class);

    @ParameterizedTest
    @CsvSource({"false, https://media.example.test, MIGRATION_DISABLED", "false, '', MIGRATION_DISABLED", "true, '', STORAGE_UNDETERMINED"})
    @DisplayName("꺼져 있거나 미디어 기준 주소가 없으면 트랜잭션을 열지 않고 스토리지도 읽지 않고 거절한다")
    void rejectsBeforeReadingAnything(boolean enabled, String mediaBase, ProductDetailImageErrorCode code) {
        ProductDetailImageInternalFacade facade = facade(enabled, mediaBase);

        assertRejected(() -> facade.getSources(7301L), code);
        assertRejected(() -> facade.replace(new ProductDetailImageReplacementCommand(7301L, 3L, Map.of())), code);

        verifyNoInteractions(transactionManager, products, storage);
    }

    private ProductDetailImageInternalFacade facade(boolean enabled, String mediaBase) {
        MediaUrlPolicy policy = MediaUrlPolicy.of(mediaBase);
        var bodyRewriteProcessor = new ProductDetailImageBodyRewriteProcessor(storage, new ProductDetailImageReferenceRewriter(policy),
            new ProductDescriptionSanitizer(), policy, new ProductDetailImageMigrationProperties(enabled, Duration.ofSeconds(60)));
        return new ProductDetailImageInternalFacade(transactionManager, new ProductLookupProcessor(products), bodyRewriteProcessor,
            new ProductHeaderUpdateProcessor(products, null), new ProductDetailImageInternalPresenter());
    }

    private static void assertRejected(Runnable action, ProductDetailImageErrorCode code) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(ProductDetailImageException.class,
            failure -> assertThat(failure.getErrorCode()).isEqualTo(code));
    }
}
