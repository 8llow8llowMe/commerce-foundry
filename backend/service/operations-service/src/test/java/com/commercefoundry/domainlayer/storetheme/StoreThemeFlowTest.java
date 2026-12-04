package com.commercefoundry.domainlayer.storetheme;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

import com.commercefoundry.domainlayer.storetheme.adapter.out.persistence.repository.StoreThemePublicationRepository;
import com.commercefoundry.domainlayer.storetheme.adapter.out.persistence.repository.StoreThemeRepository;
import com.commercefoundry.domainlayer.storetheme.domain.model.StoreThemeTokens;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.ResourceServerSmokeTestSupport;
import com.commercefoundry.security.support.TestTokens;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@TestPropertySource(properties =
    "spring.datasource.url=jdbc:h2:mem:store-theme-flow;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
        + "DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS operations")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class StoreThemeFlowTest extends ResourceServerSmokeTestSupport {
    private static final String ADMIN = "/api/v1/admin/store/theme";
    private static final String PUBLIC = "/api/v1/store/theme";
    private static final String HISTORY = ADMIN + "/history";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired StoreThemeRepository themes;
    @Autowired StoreThemePublicationRepository publications;

    @BeforeEach
    void clear() {
        themes.deleteAllInBatch();
        publications.deleteAllInBatch();
    }

    @Test
    void publishesAtomicallyKeepsDraftPrivateAndRestoresThroughAnotherExplicitPublication() throws Exception {
        var empty = perform(get(PUBLIC));
        assertThat(empty.getStatus()).isEqualTo(200);
        assertThat(data(empty).get("tokens").isEmpty()).isTrue();
        assertThat(empty.getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("max-age=60, public");
        String emptyTag = empty.getHeader(HttpHeaders.ETAG);
        assertThat(emptyTag).startsWith("W/");
        assertThat(perform(get(PUBLIC).header(HttpHeaders.IF_NONE_MATCH, emptyTag)).getStatus()).isEqualTo(304);
        var detail = admin(get(ADMIN), null);
        assertThat(detail.getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
        assertThat(data(detail).get("version").isNull()).isTrue();
        assertThat(data(detail).get("fontPresets").get("--cf-font-sans").has("arial")).isTrue();

        var first = data(save(null, "neutral"));
        assertThat(first.get("version").longValue()).isZero();
        assertThat(data(perform(get(PUBLIC)))).isEqualTo(data(empty));
        assertThat(data(publish(0)).get("publishedRevision").longValue()).isEqualTo(1);
        var current = perform(get(PUBLIC).header(HttpHeaders.IF_NONE_MATCH, emptyTag));
        assertThat(current.getStatus()).isEqualTo(200);
        assertThat(current.getHeader(HttpHeaders.ETAG)).isNotEqualTo(emptyTag);
        assertThat(data(current).get("tokens")).isEqualTo(first.get("draft"));
        assertThat(data(current).size()).isEqualTo(1);
        var notModified = perform(get(PUBLIC).header(HttpHeaders.IF_NONE_MATCH, current.getHeader(HttpHeaders.ETAG)));
        assertThat(notModified.getStatus()).isEqualTo(304);
        assertThat(notModified.getContentAsByteArray()).isEmpty();
        assertThat(notModified.getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo(current.getHeader(HttpHeaders.CACHE_CONTROL));
        assertThat(data(publish(1)).get("version").longValue()).isEqualTo(1);

        var second = data(save(1L, "navy"));
        assertThat(second.get("version").longValue()).isEqualTo(2);
        assertThat(data(perform(get(PUBLIC)))).isEqualTo(data(current));
        error(publish(1), 409, "STORE_THEME_001");
        assertThat(data(publish(2)).get("publishedRevision").longValue()).isEqualTo(2);
        var history = data(admin(get(HISTORY + "?size=1"), null));
        assertThat(history.get("totalElements").longValue()).isEqualTo(2);
        var latest = history.get("contents").get(0);
        assertThat(latest.get("revision").longValue()).isEqualTo(2);
        assertThat(latest.get("publishedBy").stringValue()).isEqualTo(Long.toString(TestTokens.MEMBER_ID));
        assertThat(latest.get("tokens")).isEqualTo(second.get("draft"));

        error(admin(post(HISTORY + "/99/restoration"), version(3)), 404, "STORE_THEME_004");
        var restored = data(admin(post(HISTORY + "/1/restoration"), version(3)));
        assertThat(restored.get("draft")).isEqualTo(first.get("draft"));
        assertThat(data(perform(get(PUBLIC))).get("tokens")).isEqualTo(second.get("draft"));
        assertThat(data(publish(4)).get("publishedRevision").longValue()).isEqualTo(3);
        assertThat(data(perform(get(PUBLIC))).get("tokens")).isEqualTo(first.get("draft"));
        assertThat(data(admin(get(HISTORY + "?page=2&size=1"), null)).get("contents").get(0).get("revision").longValue()).isEqualTo(1);
    }

    @Test
    void validatesWcagThresholdColorsAndFontPresetsBeforeWriting() throws Exception {
        var colors = new HashMap<>(StoreThemeTokens.palettes().get("neutral"));
        colors.put("--cf-color-bg", "#FFFFFF");
        colors.put("--cf-color-accent", "#ffffff");
        colors.put("--cf-color-accent-fg", "#777777"); // 4.48:1, so rounding to 4.5 must not pass.
        error(admin(put(ADMIN), JSON.writeValueAsString(Map.of("colors", colors))), 400, "STORE_THEME_002");
        colors.put("--cf-color-accent-fg", "#767676"); // 4.54:1.
        var accepted = admin(put(ADMIN), JSON.writeValueAsString(Map.of("colors", colors)));
        assertThat(accepted.getStatus()).isEqualTo(200);
        assertThat(data(accepted).get("draft").get("--cf-color-bg").stringValue()).isEqualTo("#ffffff");
        colors.put("--cf-color-border", "#fff; }");
        error(admin(put(ADMIN), JSON.writeValueAsString(Map.of("expectedVersion", 0, "colors", colors))), 400, "STORE_THEME_101");
        error(admin(put(ADMIN), """
            {"expectedVersion":0,"colorPreset":"neutral","fontPresets":{"--cf-font-sans":"url(https://example.invalid/font)"}}
            """), 400, "STORE_THEME_003");
        error(admin(put(ADMIN), """
            {"expectedVersion":0,"colorPreset":"neutral","fontPresets":{"--cf-font-unknown":"arial"}}
            """), 400, "STORE_THEME_003");
        error(admin(put(ADMIN), "{"), 400, "STORE_THEME_100");
        error(admin(put(ADMIN), """
            {"expectedVersion":"","colorPreset":"navy"}
            """), 400, "STORE_THEME_102");
        error(admin(post(ADMIN + "/publication"), """
            {"expectedVersion":0.9}
            """), 400, "STORE_THEME_102");
        error(admin(get(HISTORY + "?size=101"), null), 400, "STORE_THEME_102");
        assertThat(data(admin(get(ADMIN), null))).isEqualTo(data(accepted));
        assertThat(publications.count()).isZero();
    }

    @Test
    void validatesPrimaryAndDangerTextOnStorefrontSurfaces() throws Exception {
        var colors = new HashMap<>(StoreThemeTokens.palettes().get("neutral"));
        colors.put("--cf-color-primary", "#ffffff");
        colors.put("--cf-color-primary-fg", "#000000");
        error(admin(put(ADMIN), JSON.writeValueAsString(Map.of("colors", colors))), 400, "STORE_THEME_002");

        colors.put("--cf-color-primary", "#767676"); // Passes white and its button text but fails on muted cards.
        error(admin(put(ADMIN), JSON.writeValueAsString(Map.of("colors", colors))), 400, "STORE_THEME_002");

        colors = new HashMap<>(StoreThemeTokens.palettes().get("neutral"));
        colors.put("--cf-color-danger", "#767676"); // Passes white but fails on the muted address-card surface.
        error(admin(put(ADMIN), JSON.writeValueAsString(Map.of("colors", colors))), 400, "STORE_THEME_002");
    }

    @Test
    void realJwtRestrictsEveryAdminEndpointAndPublicReadStaysAnonymous() throws Exception {
        var methods = Map.of(ADMIN, List.of(HttpMethod.GET, HttpMethod.PUT), HISTORY, List.of(HttpMethod.GET),
            ADMIN + "/publication", List.of(HttpMethod.POST), HISTORY + "/1/restoration", List.of(HttpMethod.POST));
        for (var path : methods.entrySet()) {
            for (var method : path.getValue()) {
                assertThat(perform(request(method, path.getKey()).contentType(MediaType.APPLICATION_JSON).content("{}")).getStatus()).isEqualTo(401);
                for (var role : List.of(MemberRole.CUSTOMER, MemberRole.MANAGER, MemberRole.STAFF)) {
                    var denied = request(method, path.getKey()).headers(headers(role)).contentType(MediaType.APPLICATION_JSON).content("{}");
                    assertThat(perform(denied).getStatus()).isEqualTo(403);
                }
            }
        }
        assertThat(perform(get(PUBLIC)).getStatus()).isEqualTo(200);
        assertThat(perform(get(ADMIN).headers(headers(MemberRole.OWNER))).getStatus()).isEqualTo(200);
        error(publish(0), 409, "STORE_THEME_005");
    }

    private MockHttpServletResponse save(Long expectedVersion, String preset) throws Exception {
        var request = new HashMap<String, Object>();
        request.put("expectedVersion", expectedVersion);
        request.put("colorPreset", preset);
        request.put("fontPresets", Map.of("--cf-font-sans", "arial"));
        return admin(put(ADMIN), JSON.writeValueAsString(request));
    }

    private MockHttpServletResponse publish(long expectedVersion) throws Exception {
        return admin(post(ADMIN + "/publication"), version(expectedVersion));
    }

    private static String version(long expectedVersion) {
        return JSON.writeValueAsString(Map.of("expectedVersion", expectedVersion));
    }

    private MockHttpServletResponse admin(MockHttpServletRequestBuilder request, String body) throws Exception {
        request.headers(headers(MemberRole.ADMIN));
        return perform(body == null ? request : request.contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private HttpHeaders headers(MemberRole role) {
        var headers = new HttpHeaders();
        headers.set(HttpHeaders.AUTHORIZATION, bearer(role));
        return headers;
    }

    private static JsonNode data(MockHttpServletResponse response) throws Exception {
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);
        return JSON.readTree(response.getContentAsString()).get("dataBody");
    }

    private static void error(MockHttpServletResponse response, int status, String code) throws Exception {
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(status);
        assertThat(response.getContentAsString()).contains(code);
        assertThat(response.getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
    }
}
