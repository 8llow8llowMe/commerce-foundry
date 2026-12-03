package com.commercefoundry.domainlayer.customercareguide;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.commercefoundry.domainlayer.customercareguide.adapter.out.persistence.repository.CustomerCareGuideRepository;
import com.commercefoundry.security.audit.AdminAuditLog;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.ResourceServerSmokeTestSupport;
import com.commercefoundry.security.support.TestTokens;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:operations-customer-care-guides-992;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
    + "DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS operations")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class CustomerCareGuideFlowTest extends ResourceServerSmokeTestSupport {

    private static final String ADMIN = "/api/v1/admin/store/customer-care-guides/";
    private static final String PUBLIC = "/api/v1/store/customer-care-guides";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired
    CustomerCareGuideRepository guides;

    @BeforeEach
    void clear() {
        guides.deleteAll();
    }

    @Test
    void requiresSettingsPermissionsForAllAdminRoutes() throws Exception {
        assertThat(perform(get(ADMIN + "ko")).getStatus()).isEqualTo(401);
        assertThat(perform(unauthorizedOperator(get(ADMIN + "ko"))).getStatus()).isEqualTo(403);
        assertThat(perform(json(put(ADMIN + "ko/draft"), "{}")).getStatus()).isEqualTo(401);
        assertThat(perform(unauthorizedOperator(json(put(ADMIN + "ko/draft"), "{}"))).getStatus()).isEqualTo(403);
        assertThat(perform(json(post(ADMIN + "ko/publish"), publishBody(0, true))).getStatus()).isEqualTo(401);
        assertThat(perform(unauthorizedOperator(json(post(ADMIN + "ko/publish"), publishBody(0, true)))).getStatus()).isEqualTo(403);
        assertThat(guides.count()).isZero();

        var response = adminGet("ko");
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        assertThat(data(response).equals(JSON.readTree("""
            {"locale":"ko","version":null,"draft":null,"published":null}
            """))).isTrue();
        assertError(publicGet("ko"), 404, "CUSTOMER_CARE_GUIDE_001");
    }

    @Test
    void publishesOnlyApprovedTextForTheRequestedLocaleAndKeepsPublishedSnapshotWhileEditing() throws Exception {
        assertThat(data(save("ko", null, "  예시 안내\n두 번째 줄 ", " \t ")).get("version").longValue()).isZero();
        assertError(publicGet("ko"), 404, "CUSTOMER_CARE_GUIDE_001");
        assertError(publish("ko", 0, false), 400, "CUSTOMER_CARE_GUIDE_021");

        var publication = publish("ko", 0, true);
        assertThat(publication.getStatus()).isEqualTo(200);
        assertThat(data(publication).get("version").longValue()).isEqualTo(1);
        var customer = publicGet("ko");
        assertThat(customer.getStatus()).isEqualTo(200);
        assertThat(customer.getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        var visible = data(customer);
        assertThat(visible.properties()).extracting(Map.Entry::getKey)
            .containsExactlyInAnyOrder("locale", "deliveryPeriodText", "publishedAt");
        assertThat(visible.get("deliveryPeriodText").stringValue()).isEqualTo("예시 안내\n두 번째 줄");

        assertThat(save("en", null, null, "Synthetic English guide").getStatus()).isEqualTo(200);
        assertError(publicGet("en"), 404, "CUSTOMER_CARE_GUIDE_001");
        assertThat(publish("en", 0, true).getStatus()).isEqualTo(200);
        var english = data(publicGet("en"));
        assertThat(english.properties()).extracting(Map.Entry::getKey)
            .containsExactlyInAnyOrder("locale", "exchangeReturnText", "publishedAt");
        assertThat(english.get("exchangeReturnText").stringValue()).isEqualTo("Synthetic English guide");

        assertThat(save("ko", 1L, null, "합성 초안").getStatus()).isEqualTo(200);
        assertThat(data(publicGet("ko"))).isEqualTo(visible);
        assertThat(data(adminGet("ko")).get("draft").get("exchangeReturnText").stringValue()).isEqualTo("합성 초안");
        assertError(publish("ko", 1, true), 409, "CUSTOMER_CARE_GUIDE_020");
        assertThat(data(publicGet("ko"))).isEqualTo(visible);
        assertThat(publish("ko", 2, true).getStatus()).isEqualTo(200);
        assertThat(data(publicGet("ko")).get("exchangeReturnText").stringValue()).isEqualTo("합성 초안");
        assertThat(data(publicGet("en"))).isEqualTo(english);
    }

    @Test
    void validatesLocaleVersionAndRawPlainTextWithoutDisclosingRejectedBody() throws Exception {
        assertError(perform(get(PUBLIC)), 400, "CUSTOMER_CARE_GUIDE_199");
        assertError(publicGet("KO"), 400, "CUSTOMER_CARE_GUIDE_101");
        assertError(save("fr", null, "예시", null), 400, "CUSTOMER_CARE_GUIDE_101");
        assertError(save("ko", -1L, null, null), 400, "CUSTOMER_CARE_GUIDE_104");
        assertError(save("ko", 0L, null, null), 409, "CUSTOMER_CARE_GUIDE_020");

        var tooLong = save("ko", null, " ".repeat(4000) + "x", null);
        assertError(tooLong, 400, "CUSTOMER_CARE_GUIDE_102");
        assertThat(envelope(tooLong).get("dataHeader").get("fieldErrors").get(0).get("field").stringValue())
            .isEqualTo("deliveryPeriodText");
        var forbidden = save("ko", null, null, "private-example" + (char) 0);
        assertError(forbidden, 400, "CUSTOMER_CARE_GUIDE_103");
        assertThat(forbidden.getContentAsString()).doesNotContain("private-example");
        assertError(perform(admin(json(post(ADMIN + "ko/publish"), "{\"reviewConfirmed\":true}"))), 400, "CUSTOMER_CARE_GUIDE_104");
        assertError(perform(admin(json(post(ADMIN + "ko/publish"), "{\"expectedVersion\":0}"))), 400, "CUSTOMER_CARE_GUIDE_105");
        assertThat(guides.count()).isZero();

        assertThat(save("ko", null, "🙂".repeat(2000), null).getStatus()).isEqualTo(200);
        assertError(save("ko", null, null, null), 409, "CUSTOMER_CARE_GUIDE_020");
        assertThat(save("ko", 0L, "\t \n", null).getStatus()).isEqualTo(200);
        assertError(publish("ko", 1, true), 400, "CUSTOMER_CARE_GUIDE_022");
        assertError(publicGet("ko"), 404, "CUSTOMER_CARE_GUIDE_001");
    }

    @Test
    void recordsActorActionLocaleAndOutcomeWithoutText() throws Exception {
        Logger logger = (Logger) LoggerFactory.getLogger(AdminAuditLog.LOGGER_NAME);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            assertThat(save("ko", null, "private-example", null).getStatus()).isEqualTo(200);
            assertError(publish("ko", 0, false), 400, "CUSTOMER_CARE_GUIDE_021");
            assertThat(publish("ko", 0, true).getStatus()).isEqualTo(200);
            assertError(save("ko", 0L, "other-example", null), 409, "CUSTOMER_CARE_GUIDE_020");

            String target = " actorMemberId=" + TestTokens.MEMBER_ID + " target=customer-care-guide:ko result=";
            assertThat(appender.list).extracting(ILoggingEvent::getFormattedMessage).containsExactly(
                "action=CUSTOMER_CARE_GUIDE_DRAFT_SAVE" + target + "SUCCESS",
                "action=CUSTOMER_CARE_GUIDE_PUBLISH" + target + "FAILURE",
                "action=CUSTOMER_CARE_GUIDE_PUBLISH" + target + "SUCCESS",
                "action=CUSTOMER_CARE_GUIDE_DRAFT_SAVE" + target + "FAILURE");
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    private MockHttpServletResponse adminGet(String locale) throws Exception {
        return perform(admin(get(ADMIN + locale)));
    }

    private MockHttpServletResponse publicGet(String locale) throws Exception {
        return perform(get(PUBLIC).param("locale", locale));
    }

    private MockHttpServletResponse save(String locale, Long version, String delivery, String exchangeReturn) throws Exception {
        Map<String, Object> parts = new LinkedHashMap<>();
        parts.put("expectedVersion", version);
        parts.put("deliveryPeriodText", delivery);
        parts.put("exchangeReturnText", exchangeReturn);
        return perform(admin(json(put(ADMIN + locale + "/draft"), JSON.writeValueAsString(parts))));
    }

    private MockHttpServletResponse publish(String locale, long version, boolean reviewed) throws Exception {
        return perform(admin(json(post(ADMIN + locale + "/publish"), publishBody(version, reviewed))));
    }

    private static String publishBody(long version, boolean reviewed) {
        return JSON.writeValueAsString(Map.of("expectedVersion", version, "reviewConfirmed", reviewed));
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, String body) {
        return request.contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static MockHttpServletRequestBuilder admin(MockHttpServletRequestBuilder request) {
        return request.header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.ADMIN));
    }

    private static MockHttpServletRequestBuilder unauthorizedOperator(MockHttpServletRequestBuilder request) {
        return request.header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.MANAGER));
    }

    private static void assertError(MockHttpServletResponse response, int status, String code) throws Exception {
        assertThat(response.getStatus()).isEqualTo(status);
        assertThat(response.getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        assertThat(envelope(response).get("dataHeader").get("resultCode").stringValue()).isEqualTo(code);
    }

    private static JsonNode data(MockHttpServletResponse response) throws Exception {
        return envelope(response).get("dataBody");
    }

    private static JsonNode envelope(MockHttpServletResponse response) throws Exception {
        return JSON.readTree(response.getContentAsString());
    }
}
