package com.commercefoundry.domainlayer.conversation.adapter.in.internal.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.conversation.adapter.in.internal.presenter.ConversationHandoffObservationInternalPresenter;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationHandoffObservationReadPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.WaitingHandoffQueryResult;
import com.commercefoundry.domainlayer.conversation.application.service.ConversationHandoffObservationInternalFacade;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationHandoffObservationProcessor;
import com.commercefoundry.global.properties.SupportBusinessHoursProperties;
import com.commercefoundry.security.error.SecurityErrorCode;
import com.commercefoundry.security.internal.InternalTokenPropertiesConfig;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.resourceserver.InternalResourceServerConfigurer;
import com.commercefoundry.security.resourceserver.ResourceServerSecurityConfigurer;
import com.commercefoundry.security.support.SecurityEnvelopeAssertions;
import com.commercefoundry.security.support.TestServiceTokens;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** 영업시간 판정(OPEN · CLOSED)은 Processor 시험이 본다 — 여기는 설정이 꺼진 상태로 권한 · 검증 · 응답 모양을 본다. */
@WebMvcTest(ConversationHandoffObservationInternalController.class)
@Import({
    InternalResourceServerConfigurer.class, InternalTokenPropertiesConfig.class,
    ResourceServerSecurityConfigurer.class, JwtVerificationPropertiesConfig.class,
    ConversationHandoffObservationInternalFacade.class, ConversationHandoffObservationProcessor.class,
    ConversationHandoffObservationInternalPresenter.class, ConversationHandoffObservationInternalControllerTest.Fixture.class
})
class ConversationHandoffObservationInternalControllerTest {
    private static final String PATH = "/internal/v1/support/handoff-observations";
    private static final String OPERATIONS = "operations-service";
    private static final String SUPPORT = "support-service";
    private static final Instant NOW = Instant.parse("2026-12-16T12:00:00Z");

    @Autowired MockMvcTester mvc;
    @MockitoBean ConversationHandoffObservationReadPort readPort;

    @TestConfiguration
    static class Fixture {
        @Bean
        Clock clock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }

        @Bean
        SupportBusinessHoursProperties supportBusinessHoursProperties() {
            return new SupportBusinessHoursProperties(false, null, null, null, null);
        }
    }

    @Test
    void returnsWaitingConversationsForOperations() {
        given(readPort.findWaitingRequestedAtOrBefore(NOW.minusSeconds(30 * 60), 2)).willReturn(List.of(
            new WaitingHandoffQueryResult(9_007_199_254_740_993L, Instant.parse("2026-12-16T10:00:00Z")),
            new WaitingHandoffQueryResult(42L, Instant.parse("2026-12-16T11:00:00Z"))));

        var result = getAsOperations("30", "1");

        assertThat(result).hasStatusOk().hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        var body = assertThat(result).bodyJson();
        body.extractingPath("$.dataBody").asMap().containsOnlyKeys("observedAt", "businessHours", "items", "hasMore");
        body.extractingPath("$.dataBody.observedAt").isEqualTo(NOW.toString());
        body.extractingPath("$.dataBody.businessHours.code").isEqualTo("NOT_CONFIGURED");
        body.extractingPath("$.dataBody.businessHours.name").isEqualTo("영업시간 미설정");
        body.extractingPath("$.dataBody.items").asArray().hasSize(1);
        body.extractingPath("$.dataBody.items[0]").asMap().containsOnlyKeys("conversationId", "handoffRequestedAt", "waitingSince");
        // 식별자는 JS 정밀도를 넘는 값도 문자열 그대로다
        body.extractingPath("$.dataBody.items[0].conversationId").isEqualTo("9007199254740993");
        body.extractingPath("$.dataBody.items[0].handoffRequestedAt").isEqualTo("2026-12-16T10:00:00Z");
        body.extractingPath("$.dataBody.items[0].waitingSince").isEqualTo("2026-12-16T10:00:00Z");
        body.extractingPath("$.dataBody.hasMore").isEqualTo(true);
    }

    @Test
    void sizeDefaultsToFiftyAndAnEmptyResultIsSuccess() {
        given(readPort.findWaitingRequestedAtOrBefore(NOW.minusSeconds(60), 51)).willReturn(List.of());

        var result = getAs(TestServiceTokens.bearer(OPERATIONS, SUPPORT), "1", null);

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.dataBody.items").asArray().isEmpty();
        assertThat(result).bodyJson().extractingPath("$.dataBody.hasMore").isEqualTo(false);
    }

    @ParameterizedTest
    @CsvSource(value = {
        "NULL|10|SUPPORT_130|minWaitMinutes",
        "0|10|SUPPORT_130|minWaitMinutes",
        "1441|10|SUPPORT_130|minWaitMinutes",
        "soon|10|SUPPORT_130|minWaitMinutes",
        "30|0|SUPPORT_131|size",
        "30|101|SUPPORT_131|size",
        "30|many|SUPPORT_131|size"
    }, delimiter = '|', nullValues = "NULL")
    void reportsInvalidParametersByField(String minWaitMinutes, String size, String code, String field) {
        var result = getAsOperations(minWaitMinutes, size);

        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST).hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.fieldErrors[0].field").isEqualTo(field);
        assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
        verifyNoInteractions(readPort);
    }

    @Test
    void rejectsAnAuthenticatedButUnlistedService() {
        var result = getAs(TestServiceTokens.bearer("order-service", SUPPORT), "30", "10");

        SecurityEnvelopeAssertions.assertEnvelope(result.getResponse(), SecurityErrorCode.FORBIDDEN);
        verifyNoInteractions(readPort);
    }

    /** 사용자 토큰 · 무토큰 · 다른 대상의 서비스 토큰은 서비스 인증 단계에서 401 이다 — internal 은 사용자 토큰을 받지 않는다. */
    @Test
    void requiresAServiceTokenForSupport() {
        assertUnauthorized(null);
        assertUnauthorized(TestServiceTokens.bearer(OPERATIONS, "order-service"));
        assertUnauthorized(userToken(MemberRole.ADMIN));
        assertUnauthorized(userToken(MemberRole.CUSTOMER));
        verifyNoInteractions(readPort);
    }

    private static String userToken(MemberRole role) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue();
    }

    private void assertUnauthorized(String authorization) {
        var result = getAs(authorization, "30", "10");
        SecurityEnvelopeAssertions.assertEnvelope(result.getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);
    }

    private MvcTestResult getAsOperations(String minWaitMinutes, String size) {
        return getAs(TestServiceTokens.bearer(OPERATIONS, SUPPORT), minWaitMinutes, size);
    }

    private MvcTestResult getAs(String authorization, String minWaitMinutes, String size) {
        var request = mvc.get().uri(PATH);
        if (authorization != null) {
            request.header(HttpHeaders.AUTHORIZATION, authorization);
        }
        if (minWaitMinutes != null) {
            request.param("minWaitMinutes", minWaitMinutes);
        }
        if (size != null) {
            request.param("size", size);
        }
        return request.exchange();
    }
}
