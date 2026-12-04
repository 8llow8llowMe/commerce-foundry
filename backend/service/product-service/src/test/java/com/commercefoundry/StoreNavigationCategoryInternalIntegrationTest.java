package com.commercefoundry;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.category.adapter.out.persistence.entity.CategoryEntity;
import com.commercefoundry.domainlayer.category.adapter.out.persistence.repository.CategoryRepository;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestServiceTokens;
import com.commercefoundry.security.support.TestTokens;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class StoreNavigationCategoryInternalIntegrationTest {
    private static final long VISIBLE = 4611686018427387910L;
    private static final long HIDDEN = VISIBLE + 1;
    private static final long MISSING = HIDDEN + 1;
    private static final String PATH = "/internal/v1/products/categories/existing";

    @Autowired MockMvcTester mvc;
    @Autowired CategoryRepository categories;

    @BeforeEach
    void setUp() {
        categories.saveAllAndFlush(List.of(
            CategoryEntity.builder().id(VISIBLE).name("테스트 노출").visible(true).build(),
            CategoryEntity.builder().id(HIDDEN).name("테스트 숨김").parentId(VISIBLE).visible(false).build()));
    }

    @AfterEach
    void tearDown() {
        categories.deleteAllById(List.of(HIDDEN, VISIBLE));
    }

    @Test
    void existingIdsIncludeHiddenCategoriesAndOmitMissingAndDuplicateIds() {
        var response = mvc.get().uri(PATH).param("ids", Long.toString(HIDDEN), Long.toString(MISSING),
                Long.toString(VISIBLE), Long.toString(HIDDEN))
            .header(HttpHeaders.AUTHORIZATION, TestServiceTokens.bearer("operations-service", "product-service"));
        assertThat(response.exchange()).hasStatusOk().hasHeader(HttpHeaders.CACHE_CONTROL, "no-store")
            .bodyJson().extractingPath("$.dataBody").asArray().containsExactly(Long.toString(HIDDEN), Long.toString(VISIBLE));
    }

    @Test
    void lookupRequiresOperationsServiceTokenAndPositiveIds() {
        assertThat(mvc.get().uri(PATH).param("ids", "1").exchange()).hasStatus(HttpStatus.UNAUTHORIZED);
        String ownerToken = TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, MemberRole.OWNER).tokenValue();
        assertThat(mvc.get().uri(PATH).param("ids", "1")
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken).exchange()).hasStatus(HttpStatus.UNAUTHORIZED);
        assertThat(mvc.get().uri(PATH).param("ids", "1")
            .header(HttpHeaders.AUTHORIZATION, TestServiceTokens.bearer("order-service", "product-service")).exchange()).hasStatus(HttpStatus.FORBIDDEN);
        assertThat(mvc.get().uri(PATH).param("ids", "0")
            .header(HttpHeaders.AUTHORIZATION, TestServiceTokens.bearer("operations-service", "product-service")).exchange()).hasStatus(HttpStatus.BAD_REQUEST);
    }
}
