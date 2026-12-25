package com.commercefoundry.domainlayer.knowledge.adapter.in.web.dto.request;

import static com.commercefoundry.domainlayer.knowledge.application.exception.KnowledgeValidationMessage.*;

import com.commercefoundry.domainlayer.knowledge.application.model.KnowledgeFaqKeyword;
import com.commercefoundry.domainlayer.knowledge.application.model.KnowledgeFaqQuery;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeCategory;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeLocale;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

public final class KnowledgeFaqRequests {

    private KnowledgeFaqRequests() {
    }

    @Getter
    @Setter
    public static class ListQuery {

        private static final String REJECTED_KEYWORD = "*".repeat(KnowledgeFaqKeyword.MAX_LENGTH + 1);

        @Schema(description = "언어 (KO|EN, 필수 — 다른 언어로 대체하지 않는다)", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotNull(message = LOCALE)
        private KnowledgeLocale locale;

        @Schema(description = "카테고리 필터 (생략 시 전체)")
        private KnowledgeCategory category;

        @Schema(description = "검색어 (선택, 앞뒤 공백을 뺀 100자 · 서로 다른 낱말 10개 이내). 낱말을 모두 포함하는 FAQ 만 찾는다. "
            + "생략하거나 공백뿐이면 전체, 문자 · 숫자가 없으면 빈 결과",
            maxLength = KnowledgeFaqKeyword.MAX_LENGTH)
        @Size(max = KnowledgeFaqKeyword.MAX_LENGTH, message = KEYWORD)
        private String keyword;

        @Schema(description = "0부터 시작하는 페이지", defaultValue = "0")
        @Min(value = 0, message = PAGE)
        private int page;

        @Schema(description = "페이지 크기 (1~100)", defaultValue = "20")
        @Min(value = 1, message = SIZE)
        @Max(value = 100, message = SIZE)
        private int size = 20;

        /**
         * 길이나 낱말 수 상한을 넘은 검색어는 {@code @Size} 가 거절하는 가림 값으로 바꾼다.
         * Spring 검증 예외의 메시지가 거절한 값을 그대로 싣기 때문이다.
         */
        public void setKeyword(String keyword) {
            String stripped = keyword == null ? "" : keyword.strip();
            if (stripped.isEmpty()) {
                this.keyword = null;
                return;
            }
            this.keyword = KnowledgeFaqKeyword.withinLimits(stripped) ? stripped : REJECTED_KEYWORD;
        }

        public KnowledgeFaqQuery toQuery() {
            return new KnowledgeFaqQuery(locale, category, keyword, page, size);
        }
    }
}
