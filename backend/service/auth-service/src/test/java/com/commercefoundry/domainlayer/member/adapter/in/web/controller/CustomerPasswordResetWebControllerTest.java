package com.commercefoundry.domainlayer.member.adapter.in.web.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.member.adapter.in.web.dto.request.CustomerPasswordResetLinkRequest;
import com.commercefoundry.domainlayer.member.adapter.in.web.dto.request.CustomerPasswordResetRequest;
import com.commercefoundry.domainlayer.member.adapter.in.web.dto.response.CustomerPasswordResetResponse;
import com.commercefoundry.domainlayer.member.application.exception.LoginAttemptLimitedException;
import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.application.port.in.CustomerPasswordResetWebUseCase;
import com.commercefoundry.security.resourceserver.ResourceServerSecurityConfigurer;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** 고객 비밀번호 재설정 API 의 HTTP 계약 — 익명 접근 · 봉투 · no-store · 검증 코드 · 오류 상태 (#1879). */
@WebMvcTest(CustomerPasswordResetWebController.class)
@Import({
    JwtVerificationPropertiesConfig.class,
    ResourceServerSecurityConfigurer.class
})
class CustomerPasswordResetWebControllerTest {

    private static final String REQUEST = "/api/v1/auth/password-reset-requests";
    private static final String RESET = "/api/v1/auth/password-reset";
    private static final String TOKEN = "n4bQgYhMfWWaL-qgxVrQFaO_TxsrC4Is0V1sFbDwCgg";

    @Autowired
    private MockMvcTester mvc;

    @MockitoBean
    private CustomerPasswordResetWebUseCase useCase;

    @Test
    @DisplayName("익명으로 두 API 를 부르면 200 · no-store 이고 X-Client-Subject 를 그대로 넘긴다. 요청은 빈 봉투, 재설정은 해제한 연결이 있었는지만 답한다 (#1894)")
    void ok() {
        given(useCase.reset(TOKEN, "new-password-1", "subject")).willReturn(new CustomerPasswordResetResponse(true));
        MvcTestResult requested = post(REQUEST, "{\"email\":\"Customer@Example.com\"}");
        MvcTestResult reset = post(RESET, "{\"token\":\"%s\",\"newPassword\":\"new-password-1\"}".formatted(TOKEN));

        for (MvcTestResult result : new MvcTestResult[] {requested, reset}) {
            assertThat(result).hasStatusOk();
            assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
            assertThat(result).bodyJson().extractingPath("$.dataHeader.success").isEqualTo(true);
        }
        assertThat(requested).bodyJson().extractingPath("$.dataBody").isNull();
        assertThat(reset).bodyJson().extractingPath("$.dataBody").isEqualTo(Map.of("socialAccountsUnlinked", true));
        verify(useCase).requestLink("Customer@Example.com", "subject");
        verify(useCase).reset(TOKEN, "new-password-1", "subject");
    }

    @ParameterizedTest
    @CsvSource({"'',AUTH_101", "not-an-email,AUTH_103"})
    @DisplayName("요청 이메일 검증은 회원가입과 같은 코드다")
    void emailValidation(String email, String code) {
        assertCode(post(REQUEST, "{\"email\":\"%s\"}".formatted(email)), HttpStatus.BAD_REQUEST, code);
        verifyNoInteractions(useCase);
    }

    @ParameterizedTest
    @CsvSource({"'',new-password-1,AUTH_166", "token,'',AUTH_104", "token,short1,AUTH_105", "token,onlyletters,AUTH_106", "token,has space 12,AUTH_106"})
    @DisplayName("새 비밀번호 검증은 회원가입과 같은 코드이고, 걸리면 링크를 소비하지 않는다")
    void resetValidation(String token, String password, String code) {
        MvcTestResult result = post(RESET, "{\"token\":\"%s\",\"newPassword\":\"%s\"}".formatted(token, password));

        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(result).bodyText().contains(code);
        verifyNoInteractions(useCase);
    }

    @Test
    @DisplayName("한도 초과는 429 AUTH_067 + Retry-After, 꺼짐은 두 API 모두 503 AUTH_068 이다")
    void failures() {
        willThrow(new LoginAttemptLimitedException(MemberErrorCode.CUSTOMER_PASSWORD_RESET_LIMITED, Duration.ofSeconds(42)))
            .willThrow(new MemberException(MemberErrorCode.CUSTOMER_PASSWORD_RESET_UNAVAILABLE)).given(useCase).requestLink(any(), any());
        willThrow(new MemberException(MemberErrorCode.CUSTOMER_PASSWORD_RESET_UNAVAILABLE)).given(useCase).reset(any(), any(), any());
        String email = "{\"email\":\"customer@example.com\"}";

        MvcTestResult limited = post(REQUEST, email);
        assertCode(limited, HttpStatus.TOO_MANY_REQUESTS, "AUTH_067");
        assertThat(limited.getResponse().getHeader(HttpHeaders.RETRY_AFTER)).isEqualTo("42");
        assertCode(post(REQUEST, email), HttpStatus.SERVICE_UNAVAILABLE, "AUTH_068");
        assertCode(post(RESET, "{\"token\":\"%s\",\"newPassword\":\"new-password-1\"}".formatted(TOKEN)), HttpStatus.SERVICE_UNAVAILABLE, "AUTH_068");
    }

    @Test
    @DisplayName("요청 DTO 의 toString 에 이메일 · 토큰 · 비밀번호가 없다")
    void requestsAreRedacted() {
        assertThat(new CustomerPasswordResetLinkRequest("customer@example.com").toString()).doesNotContain("customer", "example");
        assertThat(new CustomerPasswordResetRequest(TOKEN, "new-password-1").toString()).doesNotContain(TOKEN, "new-password-1");
    }

    private MvcTestResult post(String uri, String body) {
        return mvc.post().uri(uri).contentType(MediaType.APPLICATION_JSON).header("X-Client-Subject", "subject").content(body).exchange();
    }

    private static void assertCode(MvcTestResult result, HttpStatus status, String code) {
        assertThat(result).hasStatus(status);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
    }
}
