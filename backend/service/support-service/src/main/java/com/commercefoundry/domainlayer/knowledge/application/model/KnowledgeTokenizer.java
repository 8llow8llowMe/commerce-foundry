package com.commercefoundry.domainlayer.knowledge.application.model;

import java.text.Normalizer;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** 내부 지식 검색과 고객 FAQ 검색이 함께 쓰는 낱말 분리 규칙. 길이 · 개수 상한은 쓰는 쪽이 정한다. */
final class KnowledgeTokenizer {

    private KnowledgeTokenizer() {
    }

    static String normalize(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFKC);
    }

    /** 정규화한 글을 소문자로 바꾸고 문자 · 숫자가 아닌 곳에서 나눈다. 나온 순서대로 중복을 뺀다. */
    static List<String> tokens(String normalized) {
        return Arrays.stream(normalized.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{Nd}]+"))
            .filter(token -> !token.isEmpty()).distinct().toList();
    }
}
