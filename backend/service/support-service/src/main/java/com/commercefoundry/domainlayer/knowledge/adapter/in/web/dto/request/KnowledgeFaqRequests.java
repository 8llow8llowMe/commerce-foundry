package com.commercefoundry.domainlayer.knowledge.adapter.in.web.dto.request;

import static com.commercefoundry.domainlayer.knowledge.application.exception.KnowledgeValidationMessage.*;

import com.commercefoundry.domainlayer.knowledge.application.model.KnowledgeFaqQuery;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeCategory;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeLocale;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.Setter;

public final class KnowledgeFaqRequests {

    private KnowledgeFaqRequests() {
    }

    @Getter
    @Setter
    public static class ListQuery {

        @Schema(description = "언어 (KO|EN, 필수 — 다른 언어로 대체하지 않는다)", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotNull(message = LOCALE)
        private KnowledgeLocale locale;

        @Schema(description = "카테고리 필터 (생략 시 전체)")
        private KnowledgeCategory category;

        @Schema(description = "0부터 시작하는 페이지", defaultValue = "0")
        @Min(value = 0, message = PAGE)
        private int page;

        @Schema(description = "페이지 크기 (1~100)", defaultValue = "20")
        @Min(value = 1, message = SIZE)
        @Max(value = 100, message = SIZE)
        private int size = 20;

        public KnowledgeFaqQuery toQuery() {
            return new KnowledgeFaqQuery(locale, category, page, size);
        }
    }
}
