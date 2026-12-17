package com.commercefoundry.domainlayer.member.adapter.in.internal.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import com.commercefoundry.domainlayer.member.adapter.in.internal.presenter.OperatorNotificationRecipientInternalPresenter;
import com.commercefoundry.domainlayer.member.application.port.out.AdminNotificationRecipientQueryPort;
import com.commercefoundry.domainlayer.member.application.service.OperatorNotificationRecipientInternalFacade;
import com.commercefoundry.domainlayer.member.application.service.processor.OperatorNotificationRecipientQueryProcessor;
import com.commercefoundry.security.error.SecurityErrorCode;
import com.commercefoundry.security.internal.InternalTokenPropertiesConfig;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.resourceserver.InternalResourceServerConfigurer;
import com.commercefoundry.security.resourceserver.ResourceServerSecurityConfigurer;
import com.commercefoundry.security.support.SecurityEnvelopeAssertions;
import com.commercefoundry.security.support.TestServiceTokens;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import com.nimbusds.jose.JOSEObjectType;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** 실제 보안 체인 · JWT와 Controller→Facade→Processor→Presenter를 통과한다. DB 포트만 대체한다. */
@WebMvcTest(OperatorNotificationRecipientInternalController.class)
@Import({
    InternalResourceServerConfigurer.class, InternalTokenPropertiesConfig.class,
    JwtVerificationPropertiesConfig.class, ResourceServerSecurityConfigurer.class,
    OperatorNotificationRecipientInternalFacade.class, OperatorNotificationRecipientQueryProcessor.class,
    OperatorNotificationRecipientInternalPresenter.class
})
class OperatorNotificationRecipientInternalControllerTest {

    private static final String PATH = "/internal/v1/operator-notification-recipients";
    private static final String CALLER = "operations-service";
    private static final String AUDIENCE = "auth-service";
    private static final Set<MemberRole> ALL_OPERATORS = Set.of(MemberRole.ADMIN, MemberRole.OWNER, MemberRole.MANAGER, MemberRole.STAFF);

    @Autowired
    private MockMvcTester mvc;

    @MockitoBean
    private AdminNotificationRecipientQueryPort queryPort;

    @Test
    @DisplayName("FULFILLMENT_READ는 스태프까지 네 운영자 역할로 기본 0/100 조회하고 Snowflake 문자열 ID만 받는다")
    void defaultsAndIdsOnly() {
        given(queryPort.findActiveIdsByRolesAfter(ALL_OPERATORS, 0L, 100)).willReturn(List.of(10L, 9007199254740993L));

        var result = mvc.get().uri(PATH).param("authority", "FULFILLMENT_READ").header(HttpHeaders.AUTHORIZATION, serviceBearer()).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.dataBody")
            .isEqualTo(Map.of("memberIds", List.of("10", "9007199254740993")));
        verify(queryPort).findActiveIdsByRolesAfter(ALL_OPERATORS, 0L, 100);
        verifyNoMoreInteractions(queryPort);
    }

    @Test
    @DisplayName("INVENTORY_READ는 스태프를 빼고, 넘긴 afterId · size 그대로 조회한다")
    void staffExcludedPermissionWithCursor() {
        Set<MemberRole> inventoryReaders = Set.of(MemberRole.ADMIN, MemberRole.OWNER, MemberRole.MANAGER);
        given(queryPort.findActiveIdsByRolesAfter(inventoryReaders, 50L, 2)).willReturn(List.of(51L, 70L));

        var result = mvc.get().uri(PATH).param("authority", "INVENTORY_READ").param("afterId", "50").param("size", "2")
            .header(HttpHeaders.AUTHORIZATION, serviceBearer()).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.dataBody").isEqualTo(Map.of("memberIds", List.of("51", "70")));
        verify(queryPort).findActiveIdsByRolesAfter(inventoryReaders, 50L, 2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"SETTLEMENT_READ", "SECURITY_READ", "SETTINGS_MANAGE", "STAFF_MANAGE", "COST_READ", "ORDER_MANAGE", "FULFILLMENT_MANAGE"})
    @DisplayName("업무 조회 허용 목록 밖의 기능 권한은 400 AUTH_198이고 DB 조회가 없다 — 대표 전용 범위를 이 GET 으로 넓히지 않는다")
    void rejectsPermissionOutsideAllowList(String authority) {
        var result = mvc.get().uri(PATH).param("authority", authority).header(HttpHeaders.AUTHORIZATION, serviceBearer()).exchange();

        assertThat(result).hasStatus(400);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("AUTH_198");
        verifyNoInteractions(queryPort);
    }

    @Test
    @DisplayName("마지막 ID를 afterId로 넘기는 다음 페이지가 비었으면 200 빈 배열이다")
    void emptyNextPage() {
        Set<MemberRole> reportReaders = Set.of(MemberRole.ADMIN, MemberRole.OWNER, MemberRole.MANAGER);
        given(queryPort.findActiveIdsByRolesAfter(reportReaders, Long.MAX_VALUE, 1)).willReturn(List.of());

        var result = mvc.get().uri(PATH).param("authority", "REPORT_READ").param("afterId", String.valueOf(Long.MAX_VALUE)).param("size", "1")
            .header(HttpHeaders.AUTHORIZATION, serviceBearer()).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.dataBody").isEqualTo(Map.of("memberIds", List.of()));
        verify(queryPort).findActiveIdsByRolesAfter(reportReaders, Long.MAX_VALUE, 1);
    }

    @Test
    @DisplayName("authority가 없으면 400 AUTH_199이고 DB 조회가 없다")
    void requiresAuthority() {
        var result = mvc.get().uri(PATH).header(HttpHeaders.AUTHORIZATION, serviceBearer()).exchange();

        assertThat(result).hasStatus(400);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("AUTH_199");
        verifyNoInteractions(queryPort);
    }

    @ParameterizedTest
    @CsvSource({
        "afterId, -1, AUTH_157", "size, 0, AUTH_158", "size, 101, AUTH_158",
        "afterId, text, AUTH_198", "afterId, 9223372036854775808, AUTH_198", "size, 2147483648, AUTH_198"
    })
    @DisplayName("잘못된 커서·크기는 400이고 DB 조회가 없다")
    void invalidParameters(String parameter, String value, String code) {
        var result = mvc.get().uri(PATH).param("authority", "FULFILLMENT_READ").param(parameter, value)
            .header(HttpHeaders.AUTHORIZATION, serviceBearer()).exchange();

        assertThat(result).hasStatus(400);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        verifyNoInteractions(queryPort);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "fulfillment_read", "ADMIN_FULFILLMENT_READ", "FULFILLMENT_READ ", "ROLE_STAFF", "STAFF", "UNKNOWN"})
    @DisplayName("권한은 기능 권한 이름과 정확히 일치해야 하고 실패하면 400 AUTH_198이며 DB 조회가 없다")
    void rejectsInvalidAuthority(String authority) {
        var result = mvc.get().uri(PATH).param("authority", authority).header(HttpHeaders.AUTHORIZATION, serviceBearer()).exchange();

        assertThat(result).hasStatus(400);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("AUTH_198");
        verifyNoInteractions(queryPort);
    }

    @Test
    @DisplayName("무토큰 · 사용자 운영자/고객 JWT는 internal 인증에서 401 SECURITY_007이다")
    void rejectsAnonymousAndUserTokens() {
        assertServiceAuthenticationFailure(null);
        for (MemberRole role : MemberRole.values()) {
            String accessToken = TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue();
            assertServiceAuthenticationFailure("Bearer " + accessToken);
        }
        verifyNoInteractions(queryPort);
    }

    @Test
    @DisplayName("잘못된 audience/typ · 만료 · 위조 서명인 서비스 JWT는 401이고 조회하지 않는다")
    void rejectsInvalidServiceTokens() {
        Instant now = Instant.now();
        var claims = TestServiceTokens.claims(CALLER, AUDIENCE).issueTime(Date.from(now)).expirationTime(Date.from(now.plusSeconds(60))).build();
        assertServiceAuthenticationFailure(TestServiceTokens.bearer(CALLER, "payment-service"));
        assertServiceAuthenticationFailure("Bearer " + TestServiceTokens.sign(TestServiceTokens.SECRET,
            TestServiceTokens.header().type(new JOSEObjectType("at+jwt")).build(), claims));
        assertServiceAuthenticationFailure("Bearer " + TestServiceTokens.issuer(CALLER, Instant.now().minusSeconds(3600)).issue(AUDIENCE));
        assertServiceAuthenticationFailure("Bearer " + TestServiceTokens.sign(TestServiceTokens.OTHER_SECRET, claims));
        verifyNoInteractions(queryPort);
    }

    @Test
    @DisplayName("다른 서비스 · 미등록 호출자의 유효 JWT는 403 SECURITY_005이고 조회하지 않는다")
    void rejectsOtherService() {
        for (String caller : List.of("order-service", "support-service", "unknown-service")) {
            var result = mvc.get().uri(PATH).param("authority", "FULFILLMENT_READ")
                .header(HttpHeaders.AUTHORIZATION, TestServiceTokens.bearer(caller, AUDIENCE)).exchange();
            SecurityEnvelopeAssertions.assertEnvelope(result.getResponse(), SecurityErrorCode.FORBIDDEN);
        }
        verifyNoInteractions(queryPort);
    }

    private void assertServiceAuthenticationFailure(String authorization) {
        var request = mvc.get().uri(PATH).param("authority", "FULFILLMENT_READ");
        if (authorization != null) {
            request.header(HttpHeaders.AUTHORIZATION, authorization);
        }
        SecurityEnvelopeAssertions.assertEnvelope(request.exchange().getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);
    }

    private String serviceBearer() {
        return TestServiceTokens.bearer(CALLER, AUDIENCE);
    }
}
