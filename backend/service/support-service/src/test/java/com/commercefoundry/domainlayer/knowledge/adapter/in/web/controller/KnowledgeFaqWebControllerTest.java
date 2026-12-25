package com.commercefoundry.domainlayer.knowledge.adapter.in.web.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.knowledge.adapter.in.web.presenter.KnowledgeFaqWebPresenter;
import com.commercefoundry.domainlayer.knowledge.application.info.KnowledgeFaqInfo;
import com.commercefoundry.domainlayer.knowledge.application.model.KnowledgeFaqQuery;
import com.commercefoundry.domainlayer.knowledge.application.port.in.KnowledgeFaqUseCase;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeCategory;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeLocale;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.resourceserver.ResourceServerSecurityConfigurer;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@WebMvcTest(KnowledgeFaqWebController.class)
@Import({ResourceServerSecurityConfigurer.class, JwtVerificationPropertiesConfig.class})
class KnowledgeFaqWebControllerTest {

    private static final String PATH = "/api/v1/support/faqs";
    private static final long ID = 4_611_686_018_427_387_904L;

    @Autowired MockMvcTester mvc;
    @MockitoBean KnowledgeFaqUseCase useCase;

    @Test
    @DisplayName("비로그인 고객도 게시 FAQ 를 읽고 식별자는 문자열 · 카테고리는 metadata 다")
    void anonymousReadsPublishedFaqs() {
        var page = new PageImpl<>(List.of(new KnowledgeFaqInfo(ID, 2, KnowledgeCategory.SIZE, "Size question", "Size answer")),
            PageRequest.of(0, 20), 1);
        given(useCase.list(any())).willReturn(new KnowledgeFaqWebPresenter().toPage(page));

        MvcTestResult result = get("?locale=KO&category=SIZE", null);

        assertThat(result).hasStatusOk();
        assertThat(result).headers().hasValue(HttpHeaders.CACHE_CONTROL, "no-store");
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].documentId").isEqualTo(Long.toString(ID));
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].revisionNumber").isEqualTo(2);
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].category.code").isEqualTo("SIZE");
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].question").isEqualTo("Size question");
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].answer").isEqualTo("Size answer");
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0]").asMap()
            .doesNotContainKeys("approvedBy", "status", "validFrom", "documentVersion");
        assertThat(result).bodyJson().extractingPath("$.dataBody.totalElements").isEqualTo(1);
        verify(useCase).list(new KnowledgeFaqQuery(KnowledgeLocale.KO, KnowledgeCategory.SIZE, null, 0, 20));
    }

    @Test
    @DisplayName("로그인 고객도 같은 목록을 읽는다. 카테고리를 빼면 전체다")
    void customerReadsWithoutCategory() {
        given(useCase.list(any())).willReturn(new KnowledgeFaqWebPresenter().toPage(new PageImpl<>(List.of(), PageRequest.of(1, 5), 0)));

        assertThat(get("?locale=EN&page=1&size=5", MemberRole.CUSTOMER)).hasStatusOk();
        verify(useCase).list(new KnowledgeFaqQuery(KnowledgeLocale.EN, null, null, 1, 5));
    }

    @Test
    @DisplayName("틀린 토큰은 공개 API 여도 401 이고 유스케이스에 닿지 않는다")
    void invalidTokenIsRejected() {
        MvcTestResult result = mvc.get().uri(PATH + "?locale=KO").header(HttpHeaders.AUTHORIZATION, "Bearer not-a-token").exchange();

        assertThat(result).hasStatus(401);
        verifyNoInteractions(useCase);
    }

    @ParameterizedTest
    @CsvSource({"'', SUPPORT_102, locale", "?locale=KO&page=-1, SUPPORT_113, page", "?locale=KO&size=0, SUPPORT_114, size",
        "?locale=KO&size=101, SUPPORT_114, size", "?locale=JA, SUPPORT_198, locale", "?locale=KO&category=OOPS, SUPPORT_198, category",
        "?locale=KO&page=oops, SUPPORT_198, page"})
    void invalidQueryIsFieldError(String query, String code, String field) {
        MvcTestResult result = get(query, null);

        assertThat(result).hasStatus(400);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.fieldErrors[0].field").isEqualTo(field);
        assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
        verifyNoInteractions(useCase);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   ", "\t\n", "\u3000"})
    @DisplayName("공백뿐인 검색어는 생략한 것과 같다")
    void blankKeywordIsPlainList(String keyword) {
        givenEmptyPage();

        assertThat(search(keyword)).hasStatusOk();
        verify(useCase).list(new KnowledgeFaqQuery(KnowledgeLocale.KO, null, null, 0, 20));
    }

    @Test
    @DisplayName("비로그인 고객이 검색하고 앞뒤 공백을 뺀 100자 · 서로 다른 낱말 10개까지 받는다. 기호만 있는 검색어도 빈 페이지로 답한다")
    void anonymousSearchesWithinLimit() {
        givenEmptyPage();

        for (String keyword : List.of("배송 Shipping", "가".repeat(100), "\uFDFA".repeat(100), "!!!",
            "a b c d e f g h i j", "a b c d e f g h i j A Ｊ")) {
            MvcTestResult result = search("  " + keyword + "  ");
            assertThat(result).hasStatusOk();
            assertThat(result).headers().hasValue(HttpHeaders.CACHE_CONTROL, "no-store");
            assertThat(result).bodyJson().extractingPath("$.dataBody.contents").asArray().isEmpty();
            verify(useCase).list(new KnowledgeFaqQuery(KnowledgeLocale.KO, null, keyword, 0, 20));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"비밀번호aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
        "비밀번호 aaa b c d e f g h i j"})
    @DisplayName("101자와 낱말 11개는 SUPPORT_134 이고 응답에도 예외 메시지에도 검색어가 남지 않는다")
    void overLimitKeywordIsFieldErrorWithoutEchoingInput(String keyword) throws Exception {
        MvcTestResult result = search(keyword);

        assertThat(result).hasStatus(400);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("SUPPORT_134");
        assertThat(result).bodyJson().extractingPath("$.dataHeader.fieldErrors[0].field").isEqualTo("keyword");
        assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8)).doesNotContain("비밀번호", "aaa");
        assertThat(result.getMvcResult().getResolvedException()).isNotNull()
            .satisfies(e -> assertThat(e.toString()).contains("keyword").doesNotContain("비밀번호", "aaa"));
        verifyNoInteractions(useCase);
    }

    private void givenEmptyPage() {
        given(useCase.list(any())).willReturn(new KnowledgeFaqWebPresenter().toPage(new PageImpl<>(List.of(), PageRequest.of(0, 20), 0)));
    }

    private MvcTestResult search(String keyword) {
        return mvc.get().uri(PATH).param("locale", "KO").param("keyword", keyword).exchange();
    }

    private MvcTestResult get(String query, MemberRole role) {
        var request = mvc.get().uri(PATH + query);
        if (role != null) {
            request = request.header(HttpHeaders.AUTHORIZATION,
                "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue());
        }
        return request.exchange();
    }
}
