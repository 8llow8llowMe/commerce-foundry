package com.commercefoundry;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.conversation.adapter.in.admin.controller.CsMessageFeedbackAdminController;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.exception.CsMessageFeedbackAdminExceptionHandler;
import com.commercefoundry.security.audit.AdminAudited;
import com.commercefoundry.security.principal.AdminAuthority;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import java.time.Instant;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * 운영자 AI 답변 피드백 어드민 API(#472)의 기동 플래그 가드 — 저장소의 첫 조건부 어드민 컨트롤러다. 운영 DDL(#1027)이 먼저 적용돼야 해 기본은 꺼짐이고,
 * 꺼져 있으면 경로 자체가 없다(404). 켠 컨텍스트에서만 네 핸들러가 권한 · 감사 선언과 함께 등록된다.
 *
 * <p>바깥 클래스 애노테이션은 {@link SupportServiceApplicationTests} 와 같아 기본(꺼짐) 컨텍스트를 같이 쓴다. 켠 컨텍스트는 중첩 클래스 하나만 새로 띄운다.
 * {@link SupportAdminAuthorizationMappingTest} 는 기본 컨텍스트라 이 네 핸들러를 표에 넣지 않는다 — 권한 표는 아래 켠 컨텍스트에서 본다.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class CsMessageFeedbackAdminFeatureFlagTest {

    private static final String CREATE = "/api/v1/admin/support/conversations/101/messages/201/feedback";
    private static final String LIST = "/api/v1/admin/support/message-feedbacks?from=2026-11-01&to=2026-12-01";
    private static final String SUMMARY = "/api/v1/admin/support/feedback/summary?from=2026-11-01&to=2026-12-01";
    private static final String AI_ANSWERS = "/api/v1/admin/support/conversations/101/ai-answers";

    @Autowired ApplicationContext context;
    @Autowired MockMvcTester mvc;

    @Test
    @DisplayName("기본(꺼짐)이면 컨트롤러 · 예외 처리 빈이 없고 네 경로가 운영자 토큰으로도 404 다")
    void disabledByDefaultLeavesNoRoute() {
        assertThat(context.getEnvironment().getProperty("support.ai-feedback.enabled")).isEqualTo("false");
        assertThat(context.getBeanNamesForType(CsMessageFeedbackAdminController.class)).isEmpty();
        assertThat(context.getBeanNamesForType(CsMessageFeedbackAdminExceptionHandler.class)).isEmpty();

        assertThat(mvc.get().uri(LIST).header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.MANAGER))).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(mvc.get().uri(SUMMARY).header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.MANAGER))).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(mvc.get().uri(AI_ANSWERS).header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.MANAGER))).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(mvc.post().uri(CREATE).header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.MANAGER))
            .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"WRONG_ANSWER\"}")).hasStatus(HttpStatus.NOT_FOUND);
    }

    @Nested
    @TestPropertySource(properties = "support.ai-feedback.enabled=true")
    @DisplayName("켠 컨텍스트(support.ai-feedback.enabled=true)")
    class Enabled {

        @Autowired ApplicationContext context;
        @Autowired MockMvcTester mvc;
        @Autowired @Qualifier("requestMappingHandlerMapping") RequestMappingHandlerMapping handlerMapping;

        @Test
        @DisplayName("컨트롤러 · 예외 처리 빈이 하나씩 등록되고 네 핸들러의 권한 · 감사 선언이 계약과 같다")
        void registersHandlersWithAuthorityAndAudit() {
            assertThat(context.getBeanNamesForType(CsMessageFeedbackAdminController.class)).hasSize(1);
            assertThat(context.getBeanNamesForType(CsMessageFeedbackAdminExceptionHandler.class)).hasSize(1);

            Map<String, String> authorities = new TreeMap<>();
            Map<String, String> audits = new TreeMap<>();
            handlerMapping.getHandlerMethods().forEach((mapping, handler) -> {
                if (handler.getBeanType() != CsMessageFeedbackAdminController.class) {
                    return;
                }
                String key = mapping.getMethodsCondition().getMethods().iterator().next() + " " + mapping.getPatternValues().iterator().next();
                authorities.put(key, AnnotatedElementUtils.findMergedAnnotation(handler.getMethod(), PreAuthorize.class).value());
                AdminAudited audited = handler.getMethod().getAnnotation(AdminAudited.class);
                if (audited != null) {
                    audits.put(key, audited.action());
                }
            });

            assertThat(authorities).containsExactlyInAnyOrderEntriesOf(Map.of(
                "POST /api/v1/admin/support/conversations/{conversationId}/messages/{messageId}/feedback", AdminAuthority.CS_MANAGE,
                "GET /api/v1/admin/support/message-feedbacks", AdminAuthority.CS_READ,
                "GET /api/v1/admin/support/feedback/summary", AdminAuthority.CS_READ,
                "GET /api/v1/admin/support/conversations/{conversationId}/ai-answers", AdminAuthority.CS_READ));
            assertThat(audits).containsExactlyEntriesOf(Map.of(
                "POST /api/v1/admin/support/conversations/{conversationId}/messages/{messageId}/feedback", "CS_MESSAGE_FEEDBACK_CREATE"));
        }

        @Test
        @DisplayName("실제 저장소(H2)로 경로가 동작한다 — 빈 기간 집계는 모든 사유 0, 없는 AI 메시지 등록은 404 SUPPORT_030, 없는 대화의 AI 답변은 404 SUPPORT_010")
        void routesReachTheStore() {
            var summary = assertThat(mvc.get().uri(SUMMARY).header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.STAFF)).exchange())
                .hasStatusOk().hasHeader(HttpHeaders.CACHE_CONTROL, "no-store").bodyJson();
            summary.extractingPath("$.dataBody.reasons[*].reason.code").asArray().containsExactly("WRONG_ANSWER", "NO_EVIDENCE", "POLICY_VIOLATION");
            summary.extractingPath("$.dataBody.feedbackCount").isEqualTo(0);

            assertThat(mvc.get().uri(LIST).header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.STAFF)).exchange())
                .hasStatusOk().bodyJson().extractingPath("$.dataBody.items").asArray().isEmpty();

            var missing = assertThat(mvc.post().uri(CREATE).header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.MANAGER))
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"WRONG_ANSWER\"}").exchange()).hasStatus(HttpStatus.NOT_FOUND);
            missing.hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
            missing.bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("SUPPORT_030");

            var noConversation = assertThat(mvc.get().uri(AI_ANSWERS).header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.STAFF)).exchange())
                .hasStatus(HttpStatus.NOT_FOUND);
            noConversation.hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
            noConversation.bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("SUPPORT_010");
        }
    }

    private static String bearer(MemberRole role) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue();
    }
}
