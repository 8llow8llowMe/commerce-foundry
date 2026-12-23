package com.commercefoundry.domainlayer.product.adapter.in.internal.dto.request;

import com.commercefoundry.domainlayer.product.application.command.ProductDetailImageReplacementCommand;
import com.commercefoundry.domainlayer.product.application.exception.ProductDetailImageValidationMessage;
import com.commercefoundry.domainlayer.product.application.exception.ProductEditValidationMessage;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import lombok.Builder;

/** 승인된 관리 이미지로의 교체 요청 (#678). 주소를 받지 않는다 — 원본은 해시로 가리키고 공개 주소는 서버가 키로 만든다. */
@Builder
@Schema(description = "상품 본문의 관리 이미지 교체 요청 (operations-service → product-service)")
public record ProductDetailImageReplacementRequest(

    @Schema(description = "출처 조회가 돌려준 상품 버전. 지금 버전과 다르면 409 PRODUCT_010", example = "3")
    @NotNull(message = ProductEditValidationMessage.VERSION_REQUIRED_OR_MIN)
    @PositiveOrZero(message = ProductEditValidationMessage.VERSION_REQUIRED_OR_MIN)
    Long version,

    @Schema(description = "원본 → 관리 이미지 승인 (1~100건). 원본 해시는 겹치지 않는다")
    @NotEmpty(message = ProductDetailImageValidationMessage.APPROVALS_REQUIRED)
    @Size(max = MAX_APPROVALS, message = ProductDetailImageValidationMessage.APPROVALS_SIZE_MAX)
    List<@Valid @NotNull(message = ProductDetailImageValidationMessage.APPROVALS_REQUIRED) Approval> approvals
) {

    static final int MAX_APPROVALS = 100;

    @Schema(hidden = true)
    @AssertTrue(message = ProductDetailImageValidationMessage.SOURCE_SHA256_DUPLICATED)
    public boolean isSourceSha256Distinct() {
        if (approvals == null) {
            return true;
        }
        List<String> hashes = approvals.stream().filter(Objects::nonNull).map(Approval::sourceSha256).toList();
        return new HashSet<>(hashes).size() == hashes.size();
    }

    public ProductDetailImageReplacementCommand toCommand(long productId) {
        return new ProductDetailImageReplacementCommand(productId, version,
            approvals.stream().collect(Collectors.toMap(Approval::sourceSha256, Approval::storageKey)));
    }

    /** 관리 키를 로그 · 오류에 남기지 않는다. */
    @Override
    public String toString() {
        return "ProductDetailImageReplacementRequest[version=" + version + ", approvals=" + (approvals == null ? 0 : approvals.size()) + "]";
    }

    @Builder
    @Schema(description = "승인 한 건")
    public record Approval(

        @Schema(description = "출처 조회가 돌려준 원본 해시 (64자리 소문자 16진수)", example = "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08")
        @NotNull(message = ProductDetailImageValidationMessage.SOURCE_SHA256_FORMAT)
        @Pattern(regexp = "[0-9a-f]{64}", message = ProductDetailImageValidationMessage.SOURCE_SHA256_FORMAT)
        String sourceSha256,

        @Schema(description = "관리 키 — products/migrated/{이미지 바이트의 SHA-256}.{jpg|png|webp}",
            example = "products/migrated/60303ae22b998861bce3b28f33eec1be758a213c86c93c076dbe9f558c11c752.jpg")
        @NotNull(message = ProductDetailImageValidationMessage.STORAGE_KEY_FORMAT)
        @Pattern(regexp = "products/migrated/[0-9a-f]{64}\\.(?:jpg|png|webp)", message = ProductDetailImageValidationMessage.STORAGE_KEY_FORMAT)
        String storageKey
    ) {

        @Override
        public String toString() {
            return "Approval[redacted]";
        }
    }
}
