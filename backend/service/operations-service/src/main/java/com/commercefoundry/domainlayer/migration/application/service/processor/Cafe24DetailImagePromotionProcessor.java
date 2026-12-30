package com.commercefoundry.domainlayer.migration.application.service.processor;

import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24ManagedImageStoragePort;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24StagedImageStoragePort;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ManagedImageStageProcessor.Reason;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ManagedImageStageProcessor.Rejected;
import com.commercefoundry.global.properties.Cafe24DetailImageProperties;
import java.net.URI;
import java.util.function.Supplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** 승인한 이미지를 취득 작업의 비공개 위치에서 공개 관리 키로 옮긴다. 꺼져 있으면 아무것도 만들지 않는다. */
@Component
public class Cafe24DetailImagePromotionProcessor {

    private final Cafe24StagedImageStoragePort staged;
    private final Cafe24ManagedImageStageProcessor published;

    @Autowired
    public Cafe24DetailImagePromotionProcessor(Cafe24DetailImageProperties properties, ObjectProvider<Cafe24StagedImageStoragePort> staged,
                                               ObjectProvider<Cafe24ManagedImageStoragePort> published) {
        this(properties, staged.getIfAvailable(), published.getIfAvailable());
    }

    Cafe24DetailImagePromotionProcessor(Cafe24DetailImageProperties properties, Cafe24StagedImageStoragePort staged, Cafe24ManagedImageStoragePort published) {
        if (!properties.enabled()) {
            this.staged = null;
            this.published = null;
            return;
        }
        if (staged == null || published == null) {
            throw new IllegalStateException(Cafe24DetailImageProperties.PREFIX + ".enabled 는 true 또는 false 로 적어야 합니다.");
        }
        this.staged = staged;
        this.published = new Cafe24ManagedImageStageProcessor(published, URI.create(properties.mediaBaseUrl()));
    }

    boolean enabled() {
        return published != null;
    }

    /** @param transferJobId 승인한 취득 작업. 다른 작업의 비공개 객체는 읽지 않는다 */
    Promotion open(long transferJobId) {
        return new Promotion(Cafe24ManagedImageStageProcessor.staging(staged, transferJobId), published);
    }

    enum State {
        /** 공개 키에 객체가 있다. 내용은 product-service 가 본문을 바꾸기 전에 대조한다. */
        PUBLISHED,
        /** 비공개 위치에만 있다. */
        STAGED,
        MISSING
    }

    /** 취득 작업 하나의 승격. 받는 키는 모두 공개 관리 키의 이름이다. */
    static final class Promotion {

        private final Cafe24ManagedImageStageProcessor staged;
        private final Cafe24ManagedImageStageProcessor published;

        private Promotion(Cafe24ManagedImageStageProcessor staged, Cafe24ManagedImageStageProcessor published) {
            this.staged = staged;
            this.published = published;
        }

        /** 어디에 있는지만 확인하고 쓰지 않는다. */
        State locate(String storageKey) {
            return translated(() -> {
                if (published.exists(storageKey)) {
                    return State.PUBLISHED;
                }
                return staged.exists(storageKey) ? State.STAGED : State.MISSING;
            });
        }

        /** 비공개 원본 전체를 키 이름의 해시 · 형식과 대조한 뒤 공개 키에 조건부로 놓고 다시 읽어 대조한다. 기존 공개 객체는 덮어쓰지 않는다. */
        void publish(String storageKey) {
            translated(() -> {
                var original = staged.readVerified(storageKey)
                    .orElseThrow(() -> new MigrationException(MigrationErrorCode.DETAIL_IMAGE_STAGED_OBJECT_MISSING));
                return published.stage(original.body(), original.format());
            });
        }

        private static <T> T translated(Supplier<T> work) {
            try {
                return work.get();
            } catch (Rejected rejection) {
                throw new MigrationException(rejection.reason() == Reason.CONTENT_MISMATCH
                    ? MigrationErrorCode.DETAIL_IMAGE_STAGED_CONTENT_MISMATCH : MigrationErrorCode.DETAIL_IMAGE_PROMOTION_UNAVAILABLE);
            }
        }
    }
}
