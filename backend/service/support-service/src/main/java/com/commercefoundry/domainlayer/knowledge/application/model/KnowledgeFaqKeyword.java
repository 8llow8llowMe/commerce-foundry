package com.commercefoundry.domainlayer.knowledge.application.model;

import java.util.List;

/**
 * 고객 FAQ 검색어를 나눈 낱말. 문자 · 숫자가 하나도 없는 검색어는 낱말이 비며, 전체 목록이 아니라 빈 결과를 뜻한다.
 * 모든 낱말이 맞아야 하는 검색이라 상한을 넘은 낱말을 잘라 버리지 않고 검색어 전체를 거절한다.
 */
public record KnowledgeFaqKeyword(List<String> tokens) {

    /** 앞뒤 공백을 뺀 원문 길이 상한 (UTF-16). NFKC 로 늘어난 길이는 거절 사유가 아니다. */
    public static final int MAX_LENGTH = 100;

    /** 서로 다른 낱말 수 상한. 낱말마다 인덱스 없는 LIKE 가 늘어나는 공개 조회라 비용을 묶는다. */
    public static final int MAX_TOKENS = 10;

    public KnowledgeFaqKeyword {
        if (tokens.size() > MAX_TOKENS) {
            throw new IllegalArgumentException("keyword");
        }
        tokens = List.copyOf(tokens);
    }

    /** 앞뒤 공백을 뺀 검색어가 길이와 낱말 수 상한 안인지 본다. */
    public static boolean withinLimits(String stripped) {
        return stripped.length() <= MAX_LENGTH && KnowledgeTokenizer.tokens(KnowledgeTokenizer.normalize(stripped)).size() <= MAX_TOKENS;
    }

    /** 검색어가 없거나 공백뿐이면 {@code null} — 검색하지 않는 기존 목록이다. */
    public static KnowledgeFaqKeyword from(String keyword) {
        if (keyword == null) {
            return null;
        }
        String stripped = keyword.strip();
        if (stripped.length() > MAX_LENGTH) {
            throw new IllegalArgumentException("keyword");
        }
        String normalized = KnowledgeTokenizer.normalize(stripped);
        return normalized.isBlank() ? null : new KnowledgeFaqKeyword(KnowledgeTokenizer.tokens(normalized));
    }

    @Override
    public String toString() {
        return "KnowledgeFaqKeyword[tokens=<redacted>]";
    }
}
