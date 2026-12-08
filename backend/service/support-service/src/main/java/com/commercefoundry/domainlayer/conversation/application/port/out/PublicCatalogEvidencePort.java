package com.commercefoundry.domainlayer.conversation.application.port.out;

import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence;
import java.util.Objects;

/** 상담 서버가 선택한 공개 상품 읽기만 허용한다. */
public interface PublicCatalogEvidencePort {

    PublicCatalogEvidence read(Query query);

    record Query(long productId, Language language, Resource resource) {
        public Query {
            if (productId <= 0) {
                throw new IllegalArgumentException("공개 상품 아이디는 양수여야 합니다.");
            }
            Objects.requireNonNull(language, "language");
            Objects.requireNonNull(resource, "resource");
        }
    }

    enum Resource {
        PRODUCT, SIZE_CHART
    }

    enum Language {
        KO, EN
    }
}
