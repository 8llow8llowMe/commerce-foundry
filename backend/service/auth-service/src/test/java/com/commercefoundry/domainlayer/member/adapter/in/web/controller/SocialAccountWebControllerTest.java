package com.commercefoundry.domainlayer.member.adapter.in.web.controller;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.commercefoundry.domainlayer.member.adapter.in.web.dto.response.*;
import com.commercefoundry.domainlayer.member.adapter.in.web.dto.request.*;
import com.commercefoundry.domainlayer.member.application.port.in.SocialAccountWebUseCase;
import com.commercefoundry.security.resourceserver.ResourceServerSecurityConfigurer;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.*;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

@WebMvcTest(SocialAccountWebController.class)
@Import({JwtVerificationPropertiesConfig.class, ResourceServerSecurityConfigurer.class})
class SocialAccountWebControllerTest {
    private static final String BASE = "/api/v1/members/me/social-accounts";
    @Autowired MockMvcTester mvc;
    @MockitoBean SocialAccountWebUseCase useCase;

    private String bearer(MemberRole role) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(10, role).tokenValue();
    }

    @Test
    void anonymousAndAdminCannotUseAnyLinkEndpoint() {
        assertThat(mvc.get().uri(BASE).exchange()).hasStatus(HttpStatus.UNAUTHORIZED);
        assertThat(mvc.get().uri(BASE).header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.ADMIN)).exchange()).hasStatus(HttpStatus.FORBIDDEN);
        for (String path : List.of("/kakao", "/kakao/authorize-url", "/kakao/disconnection")) {
            String body = path.equals("/kakao") ? body() : "{\"currentPassword\":\"password\"}";
            assertThat(mvc.post().uri(BASE + path).contentType(MediaType.APPLICATION_JSON).content(body).exchange()).hasStatus(HttpStatus.UNAUTHORIZED);
            assertThat(mvc.post().uri(BASE + path).header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.ADMIN))
                .contentType(MediaType.APPLICATION_JSON).content(body).exchange()).hasStatus(HttpStatus.FORBIDDEN);
        }
        verifyNoInteractions(useCase);
    }

    @Test
    void customerIdFromJwtAndMinimalNoStoreResponses() throws Exception {
        when(useCase.list(10)).thenReturn(new SocialAccountsResponse(true, List.of("kakao")));
        var result = mvc.get().uri(BASE).header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.CUSTOMER)).exchange();
        assertThat(result).hasStatusOk();
        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
        assertThat(result.getResponse().getContentAsString()).contains("kakao").doesNotContain("subject", "email", "token", "verifier");
        assertThat(result).bodyJson().extractingPath("$.dataBody").isEqualTo(Map.of("passwordEnabled", true, "providers", List.of("kakao")));
        // access 토큰의 iat(초)를 그대로 넘긴다 — 비밀번호 재설정 전 토큰을 가리는 기준이다 (#1879)
        Instant issuedAt = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        String bearer = "Bearer " + TestTokens.issuer(issuedAt).issueAccessToken(10, MemberRole.CUSTOMER).tokenValue();
        when(useCase.authorize(10, issuedAt, "kakao", "password")).thenReturn(new SocialAuthorizationResponse("https://example.com", "state", "verifier"));
        var authorize = mvc.post().uri(BASE + "/kakao/authorize-url").header(HttpHeaders.AUTHORIZATION, bearer)
            .contentType(MediaType.APPLICATION_JSON).content("{\"currentPassword\":\"password\"}").exchange();
        assertThat(authorize).hasStatusOk();
        assertThat(authorize.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
        when(useCase.link(10, issuedAt, "kakao", "code", "s".repeat(43), "v".repeat(43))).thenReturn(new SocialAccountsResponse(true, List.of("kakao")));
        var linked = mvc.post().uri(BASE + "/kakao").header(HttpHeaders.AUTHORIZATION, bearer)
            .contentType(MediaType.APPLICATION_JSON).content(body()).exchange();
        assertThat(linked).hasStatusOk();
        assertThat(linked.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
        verify(useCase).link(10, issuedAt, "kakao", "code", "s".repeat(43), "v".repeat(43));
        when(useCase.disconnect(10, issuedAt, "kakao", "password")).thenReturn(new SocialAccountDisconnectionResponse(true, List.of("naver"), true));
        var disconnected = mvc.post().uri(BASE + "/kakao/disconnection").header(HttpHeaders.AUTHORIZATION, bearer)
            .contentType(MediaType.APPLICATION_JSON).content("{\"currentPassword\":\"password\"}").exchange();
        assertThat(disconnected).hasStatusOk();
        assertThat(disconnected.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
        assertThat(disconnected).bodyJson().extractingPath("$.dataBody")
            .isEqualTo(Map.of("passwordEnabled", true, "providers", List.of("naver"), "sessionsRevoked", true));
    }

    @Test
    void invalidRequestNeverReachesUseCaseAndSecretsHaveRedactedToString() {
        assertThat(mvc.post().uri(BASE + "/kakao").header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.CUSTOMER))
            .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"code\",\"state\":\"bad\",\"verifier\":\"bad\"}").exchange()).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(mvc.post().uri(BASE + "/kakao/authorize-url").header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.CUSTOMER))
            .contentType(MediaType.APPLICATION_JSON).content("{\"currentPassword\":\"\"}").exchange()).hasStatus(HttpStatus.BAD_REQUEST);
        var blankPassword = mvc.post().uri(BASE + "/kakao/disconnection").header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.CUSTOMER))
            .contentType(MediaType.APPLICATION_JSON).content("{\"currentPassword\":\" \"}").exchange();
        assertThat(blankPassword).hasStatus(HttpStatus.BAD_REQUEST).bodyText().contains("AUTH_104");
        verifyNoInteractions(useCase);
        assertThat(new SocialAccountAuthorizationRequest("secret").toString()).doesNotContain("secret");
        assertThat(new SocialAccountDisconnectionRequest("secret").toString()).doesNotContain("secret");
        assertThat(new SocialAccountLinkRequest("code", "state", "verifier").toString()).doesNotContain("code", "state", "verifier");
    }

    private String body() {
        return "{\"code\":\"code\",\"state\":\"" + "s".repeat(43) + "\",\"verifier\":\"" + "v".repeat(43) + "\"}";
    }
}
