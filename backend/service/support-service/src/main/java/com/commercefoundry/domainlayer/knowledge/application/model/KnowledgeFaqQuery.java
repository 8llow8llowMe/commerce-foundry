package com.commercefoundry.domainlayer.knowledge.application.model;

import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeCategory;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeLocale;

/** 고객 FAQ 목록 조회 조건. locale 은 필수이고 category 는 선택이다. */
public record KnowledgeFaqQuery(KnowledgeLocale locale, KnowledgeCategory category, int page, int size) {
}
