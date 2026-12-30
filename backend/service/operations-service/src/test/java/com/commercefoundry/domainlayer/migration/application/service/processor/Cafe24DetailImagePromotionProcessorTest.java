package com.commercefoundry.domainlayer.migration.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.commercefoundry.domainlayer.migration.adapter.out.client.storage.Cafe24LoopbackObjectStorage;
import com.commercefoundry.domainlayer.migration.adapter.out.client.storage.Cafe24LoopbackObjectStorage.Request;
import com.commercefoundry.domainlayer.migration.adapter.out.client.storage.Cafe24ManagedImageS3StorageAdapter;
import com.commercefoundry.domainlayer.migration.adapter.out.client.storage.Cafe24StagedImageS3StorageAdapter;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24ManagedImageStoragePort;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24StagedImageStoragePort;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24DetailImagePromotionProcessor.Promotion;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24DetailImagePromotionProcessor.State;
import com.commercefoundry.global.properties.Cafe24DetailImageProperties;
import java.io.IOException;
import java.util.HexFormat;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** #678 승인한 이미지 한 건의 위치 확인과 공개. 두 저장소는 서로 다른 루프백 서버다. */
@Timeout(30)
class Cafe24DetailImagePromotionProcessorTest {

    private static final byte[] PNG = HexFormat.of().parseHex("89504e470d0a1a0a0000000d49484452");
    private static final byte[] OTHER = HexFormat.of().parseHex("89504e470d0a1a0a0000000d49484453");
    private static final String FILE = Cafe24LoopbackObjectStorage.sha256(PNG) + ".png";
    private static final String KEY = "products/migrated/" + FILE;
    private static final String STAGED_KEY = "cafe24-detail-image-staging/42/" + FILE;

    private Cafe24LoopbackObjectStorage staged;
    private Cafe24LoopbackObjectStorage published;
    private Promotion promotion;

    @BeforeEach
    void start() throws IOException {
        staged = new Cafe24LoopbackObjectStorage("staging-fixture");
        published = new Cafe24LoopbackObjectStorage("detail-fixture");
        promotion = new Cafe24DetailImagePromotionProcessor(properties(true),
            new Cafe24StagedImageS3StorageAdapter(staged.client(), staged.presigner(), "staging-fixture"),
            new Cafe24ManagedImageS3StorageAdapter(published.client(), "detail-fixture")).open(42);
    }

    @AfterEach
    void stop() {
        staged.close();
        published.close();
    }

    @Test
    void locatesThePublishedObjectFirstAndNeverWrites() {
        assertThat(promotion.locate(KEY)).isEqualTo(State.MISSING);

        // 다른 취득 작업의 비공개 객체는 바이트가 같아도 쓰지 않는다.
        staged.store(STAGED_KEY.replace("/42/", "/43/"), PNG, "image/png");
        assertThat(promotion.locate(KEY)).isEqualTo(State.MISSING);

        staged.store(STAGED_KEY, PNG, "image/png");
        assertThat(promotion.locate(KEY)).isEqualTo(State.STAGED);

        published.store(KEY, PNG, "image/png");
        staged.clearRequests();
        assertThat(promotion.locate(KEY)).isEqualTo(State.PUBLISHED);
        assertThat(staged.requests()).isEmpty();
        assertThat(staged.methods()).doesNotContain("PUT");
        assertThat(published.methods()).doesNotContain("PUT");
    }

    @Test
    void publishesTheVerifiedPrivateBytesConditionally() {
        staged.store(STAGED_KEY, PNG, "image/png");

        promotion.publish(KEY);

        assertThat(published.body(KEY)).isEqualTo(PNG);
        assertThat(published.requests()).filteredOn(request -> request.method().equals("PUT")).singleElement().extracting(Request::ifNoneMatch).isEqualTo("*");
        assertThat(staged.methods()).containsExactly("HEAD", "GET", "HEAD");
        assertThat(staged.keys()).containsExactly(STAGED_KEY);
    }

    @Test
    void sendsNothingToThePublishedStorageWhenThePrivateOriginalIsUnusable() {
        assertRefused(MigrationErrorCode.DETAIL_IMAGE_STAGED_OBJECT_MISSING);

        staged.store(STAGED_KEY, OTHER, "image/png");
        assertRefused(MigrationErrorCode.DETAIL_IMAGE_STAGED_CONTENT_MISMATCH);
        staged.store(STAGED_KEY, PNG, "text/plain");
        assertRefused(MigrationErrorCode.DETAIL_IMAGE_STAGED_CONTENT_MISMATCH);

        staged.failWhen(request -> true);
        assertRefused(MigrationErrorCode.DETAIL_IMAGE_PROMOTION_UNAVAILABLE);
        assertThat(published.requests()).isEmpty();
    }

    @Test
    void refusesWithoutOverwritingWhenAnotherWriterPutsDifferentBytesFirst() {
        staged.store(STAGED_KEY, PNG, "image/png");
        published.beforeResponse(request -> {
            if (request.method().equals("PUT")) {
                published.store(KEY, OTHER, "image/png");
            }
        });

        assertRefused(MigrationErrorCode.DETAIL_IMAGE_STAGED_CONTENT_MISMATCH);

        assertThat(published.created()).isEmpty();
        assertThat(published.body(KEY)).isEqualTo(OTHER);
    }

    @Test
    void reportsAnUndecidableStorageAsRetryableInsteadOfMissing() {
        published.failWhen(request -> true);
        assertUnavailable();

        published.failWhen(request -> false);
        staged.failWhen(request -> true);
        assertUnavailable();
    }

    @Test
    void createsNothingWhileDisabledAndRefusesAnAmbiguousSwitch() {
        assertThat(new Cafe24DetailImagePromotionProcessor(properties(false), (Cafe24StagedImageStoragePort) null, (Cafe24ManagedImageStoragePort) null).enabled())
            .isFalse();
        assertThatThrownBy(() -> new Cafe24DetailImagePromotionProcessor(properties(true), (Cafe24StagedImageStoragePort) null, (Cafe24ManagedImageStoragePort) null))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("enabled");
    }

    private void assertUnavailable() {
        var failure = catchThrowableOfType(MigrationException.class, () -> promotion.locate(KEY));
        assertThat(failure.getErrorCode()).isEqualTo(MigrationErrorCode.DETAIL_IMAGE_PROMOTION_UNAVAILABLE);
        assertThat(failure).hasNoCause();
    }

    private void assertRefused(MigrationErrorCode code) {
        var failure = catchThrowableOfType(MigrationException.class, () -> promotion.publish(KEY));
        assertThat(failure.getErrorCode()).isEqualTo(code);
        assertThat(failure).hasMessage(code.getMessage()).hasNoCause();
    }

    private static Cafe24DetailImageProperties properties(boolean enabled) {
        return new Cafe24DetailImageProperties(enabled, null, "https://media.example.com", 20, null, null, null, null, null, null, null, null, null);
    }
}
