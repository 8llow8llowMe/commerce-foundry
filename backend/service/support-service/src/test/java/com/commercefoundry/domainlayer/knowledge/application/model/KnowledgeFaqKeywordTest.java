package com.commercefoundry.domainlayer.knowledge.application.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.knowledge.application.command.KnowledgeSearchCommand;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeLocale;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class KnowledgeFaqKeywordTest {

    @Test
    @DisplayName("내부 지식 검색과 같은 규칙으로 낱말을 나눈다")
    void splitsLikeInternalSearch() {
        String text = " Shipping, SHIPPING! 배송 ＡＢＣ abc a-b.c_d%e!f 123 ";

        assertThat(KnowledgeFaqKeyword.from(text).tokens())
            .containsExactly("shipping", "배송", "abc", "a", "b", "c", "d", "e", "f", "123")
            .isEqualTo(KnowledgeSearchCriteria.from(new KnowledgeSearchCommand(text, KnowledgeLocale.KO, null, 1)).tokens());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", " ", " \t\n", "\u3000", "\u00A0"})
    @DisplayName("검색어가 없거나 공백뿐이면 검색하지 않는다")
    void blankMeansNoSearch(String keyword) {
        assertThat(KnowledgeFaqKeyword.from(keyword)).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"!!!", "%_!", "?", "\u0000", "\uD83D\uDE00", "\uD800"})
    @DisplayName("문자 · 숫자가 하나도 없으면 낱말이 빈 검색이다")
    void symbolsOnlyMeansNoToken(String keyword) {
        assertThat(KnowledgeFaqKeyword.from(keyword).tokens()).isEmpty();
    }

    @Test
    @DisplayName("상한은 앞뒤 공백을 뺀 원문 100자이고 낱말을 잘라 버리지 않는다")
    void lengthBoundUsesStrippedOriginal() {
        assertThat(KnowledgeFaqKeyword.from("  " + "a".repeat(100) + "  ").tokens()).containsExactly("a".repeat(100));
        String manyTokens = IntStream.range(0, 50).mapToObj(i -> String.valueOf((char) ('가' + i))).collect(Collectors.joining(" "));
        assertThat(KnowledgeFaqKeyword.from(manyTokens).tokens()).hasSize(50);
        assertThatThrownBy(() -> KnowledgeFaqKeyword.from("a".repeat(101))).isInstanceOf(IllegalArgumentException.class)
            .hasMessage("keyword");
    }

    @Test
    @DisplayName("NFKC 로 길이가 늘어나는 100자도 받아들인다")
    void normalizationMayExpand() {
        assertThat(KnowledgeFaqKeyword.from("\uFDFA".repeat(100)).tokens()).isNotEmpty();
        assertThat(KnowledgeFaqKeyword.from("㍿".repeat(100)).tokens()).containsExactly("株式会社".repeat(100));
    }

    @Test
    @DisplayName("검색어와 낱말은 문자열로 드러나지 않는다")
    void toStringOmitsKeyword() {
        assertThat(KnowledgeFaqKeyword.from("privatekeyword").toString()).doesNotContain("privatekeyword");
        assertThat(new KnowledgeFaqQuery(KnowledgeLocale.KO, null, "privatekeyword", 0, 20).toString()).doesNotContain("privatekeyword");
    }
}
