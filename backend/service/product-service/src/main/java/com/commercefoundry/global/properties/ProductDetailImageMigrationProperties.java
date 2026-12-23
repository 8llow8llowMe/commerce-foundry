package com.commercefoundry.global.properties;

import java.time.Duration;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 등록된 상품 본문의 외부 이미지를 관리 이미지로 바꾸는 internal API 설정 (#678, {@code migration-guide.md} D5). 기본값은 {@code application.yml} 에 둔다.
 *
 * @param enabled       두 internal API 를 연다. null · 빈 값은 false(꺼짐 — GET · POST 모두 DB · 스토리지를 읽기 전에 409 {@code PRODUCT_DETAIL_IMAGE_001})
 * @param confirmBudget 한 요청이 스토리지 확인을 새로 시작할 수 있는 시간. 키마다 시작 전에 보고, 이미 시작한 확인은 {@code storage.api-call-timeout} 이 끊는다
 */
@ConfigurationProperties(prefix = "product-detail-image-migration")
public record ProductDetailImageMigrationProperties(Boolean enabled, Duration confirmBudget) {

    public ProductDetailImageMigrationProperties {
        enabled = Boolean.TRUE.equals(enabled);
        Objects.requireNonNull(confirmBudget, "product-detail-image-migration.confirm-budget 설정이 없습니다.");
        if (confirmBudget.isZero() || confirmBudget.isNegative()) {
            throw new IllegalArgumentException("product-detail-image-migration.confirm-budget 는 0 보다 커야 합니다: " + confirmBudget);
        }
    }
}
