package com.commercefoundry.domainlayer.knowledge.application.model;

import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeCategory;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeLocale;

/** 고객 FAQ 목록 조회 조건. locale 은 필수이고 category · keyword 는 선택이다. 검색어는 고객이 쓴 글이라 문자열로 드러내지 않는다. */
public record KnowledgeFaqQuery(KnowledgeLocale locale, KnowledgeCategory category, String keyword, int page, int size) {

    @Override
    public String toString() {
        return "KnowledgeFaqQuery[locale=" + locale + ", category=" + category + ", keyword=<redacted>, page=" + page + ", size=" + size + "]";
    }
}
