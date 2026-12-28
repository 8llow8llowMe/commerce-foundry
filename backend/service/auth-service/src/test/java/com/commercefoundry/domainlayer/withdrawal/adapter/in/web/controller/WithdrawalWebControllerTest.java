package com.commercefoundry.domainlayer.withdrawal.adapter.in.web.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.withdrawal.adapter.in.web.dto.item.WithdrawalBlockerItem;
import com.commercefoundry.domainlayer.withdrawal.adapter.in.web.dto.request.WithdrawalRequest;
import com.commercefoundry.domainlayer.withdrawal.adapter.in.web.dto.response.WithdrawalPreviewResponse;
import com.commercefoundry.domainlayer.withdrawal.adapter.in.web.dto.response.WithdrawalResponse;
import com.commercefoundry.domainlayer.withdrawal.application.exception.WithdrawalErrorCode;
import com.commercefoundry.domainlayer.withdrawal.application.exception.WithdrawalException;
import com.commercefoundry.domainlayer.withdrawal.application.port.in.WithdrawalWebUseCase;
import com.commercefoundry.domainlayer.withdrawal.domain.model.WithdrawalBlocker;
import com.commercefoundry.security.issuer.IssuedAccessToken;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.resourceserver.ResourceServerSecurityConfigurer;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * 탈퇴 미리보기 · 실행 API 의 HTTP 계약 — 봉투 모양 · no-store · 인가 · 오류 코드 (#884). 슬라이스라 보안 구성을 직접 import 하고,
 * 픽스처 발급기로 만든 실제 access 토큰을 보낸다 — 토큰의 memberId 가 UseCase 로 가는지까지 본다.
 */
@WebMvcTest(WithdrawalWebController.class)
@Import({
    JwtVerificationPropertiesConfig.class,
    ResourceServerSecurityConfigurer.class
})
class WithdrawalWebControllerTest {

    private static final String PATH = "/api/v1/members/me/withdrawal";
    private static final long MEMBER_ID = 4611686018427387904L;

    @Autowired
    private MockMvcTester mvc;

    @MockitoBean
    private WithdrawalWebUseCase withdrawalWebUseCase;

    @Test
    @DisplayName("200 — 토큰의 memberId 로 조회하고 봉투 · 칸 모양 · Cache-Control: no-store 로 낸다")
    void ok() {
        given(withdrawalWebUseCase.getMyWithdrawalPreview(MEMBER_ID)).willReturn(WithdrawalPreviewResponse.builder()
            .enabled(false)
            .withdrawable(false)
            .blockers(List.of(WithdrawalBlockerItem.builder().reason(WithdrawalBlocker.ORDER_IN_PROGRESS.toMetadata()).count(2).build(),
                WithdrawalBlockerItem.builder().reason(WithdrawalBlocker.REFUND_UNRESOLVED.toMetadata()).count(1).build()))
            .socialProviders(List.of("kakao", "naver"))
            .build());

        MvcTestResult result = get(bearer(MemberRole.CUSTOMER));

        assertThat(result).hasStatusOk();
        assertThat(result).headers().hasValue(HttpHeaders.CACHE_CONTROL, "no-store");
        assertThat(result).bodyJson().extractingPath("$.dataHeader.success").isEqualTo(true);
        assertThat(result).bodyJson().extractingPath("$.dataBody.enabled").asBoolean().isFalse();
        assertThat(result).bodyJson().extractingPath("$.dataBody.withdrawable").asBoolean().isFalse();
        assertThat(result).bodyJson().extractingPath("$.dataBody.blockers[0].reason.code").isEqualTo("ORDER_IN_PROGRESS");
        assertThat(result).bodyJson().extractingPath("$.dataBody.blockers[0].reason.name").isEqualTo("진행 중인 주문");
        assertThat(result).bodyJson().extractingPath("$.dataBody.blockers[0].reason.description")
            .isEqualTo("결제 대기 · 결제 완료 · 제작 · 출고 준비 · 배송 중이거나 취소 · 반품을 요청한 주문이 있습니다.");
        assertThat(result).bodyJson().extractingPath("$.dataBody.blockers[0].count").asNumber().isEqualTo(2);
        assertThat(result).bodyJson().doesNotHavePath("$.dataBody.blockers[0].code");
        assertThat(result).bodyJson().extractingPath("$.dataBody.blockers[1].reason.code").isEqualTo("REFUND_UNRESOLVED");
        assertThat(result).bodyJson().extractingPath("$.dataBody.blockers[1].reason.name").isEqualTo("확인이 필요한 환불");
        assertThat(result).bodyJson().extractingPath("$.dataBody.socialProviders").asArray().containsExactly("kakao", "naver");
        verify(withdrawalWebUseCase).getMyWithdrawalPreview(MEMBER_ID);
    }

    @Test
    @DisplayName("탈퇴 가능이면 withdrawable=true · 빈 배열 두 개다")
    void withdrawable() {
        given(withdrawalWebUseCase.getMyWithdrawalPreview(MEMBER_ID)).willReturn(WithdrawalPreviewResponse.builder()
            .enabled(true).withdrawable(true).blockers(List.of()).socialProviders(List.of()).build());

        MvcTestResult result = get(bearer(MemberRole.CUSTOMER));

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.dataBody.enabled").asBoolean().isTrue();
        assertThat(result).bodyJson().extractingPath("$.dataBody.withdrawable").asBoolean().isTrue();
        assertThat(result).bodyJson().extractingPath("$.dataBody.blockers").asArray().isEmpty();
        assertThat(result).bodyJson().extractingPath("$.dataBody.socialProviders").asArray().isEmpty();
    }

    @Test
    @DisplayName("토큰이 없으면 401 · SECURITY_001 이고 UseCase 를 부르지 않는다")
    void anonymous() {
        MvcTestResult result = get(null);

        assertThat(result).hasStatus(HttpStatus.UNAUTHORIZED);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("SECURITY_001");
        verifyNoInteractions(withdrawalWebUseCase);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = MemberRole.class, names = "CUSTOMER", mode = EnumSource.Mode.EXCLUDE)
    @DisplayName("운영자 토큰은 403 · SECURITY_005 이고 UseCase 를 부르지 않는다")
    void operatorForbidden(MemberRole role) {
        MvcTestResult result = get(bearer(role));

        assertThat(result).hasStatus(HttpStatus.FORBIDDEN);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("SECURITY_005");
        verifyNoInteractions(withdrawalWebUseCase);
    }

    @Test
    @DisplayName("회원이 없거나 탈퇴했으면 404 · AUTH_003 이다")
    void notFound() {
        given(withdrawalWebUseCase.getMyWithdrawalPreview(MEMBER_ID)).willThrow(new MemberException(MemberErrorCode.NOT_FOUND_MEMBER));

        MvcTestResult result = get(bearer(MemberRole.CUSTOMER));

        assertThat(result).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("AUTH_003");
        assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
    }

    @Test
    @DisplayName("주문 관측을 못 하면 503 · AUTH_065 이고 탈퇴 가능 여부를 싣지 않는다")
    void unavailable() throws Exception {
        given(withdrawalWebUseCase.getMyWithdrawalPreview(MEMBER_ID))
            .willThrow(new WithdrawalException(WithdrawalErrorCode.WITHDRAWAL_CHECK_UNAVAILABLE, new IllegalStateException("remote body must not leak")));

        MvcTestResult result = get(bearer(MemberRole.CUSTOMER));

        assertThat(result).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.success").isEqualTo(false);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("AUTH_065");
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultMessage").isEqualTo("지금은 탈퇴 가능 여부를 확인할 수 없습니다. 잠시 후 다시 시도해 주세요.");
        assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
        assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8)).doesNotContain("remote body must not leak");
    }

    @Test
    @DisplayName("탈퇴 200 — 토큰의 memberId · iat · jti 와 본문을 넘기고, 탈퇴 시각만 no-store 로 준다")
    void withdraw() {
        Instant issuedAt = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        IssuedAccessToken token = TestTokens.issuer(issuedAt).issueAccessToken(MEMBER_ID, MemberRole.CUSTOMER);
        given(withdrawalWebUseCase.withdraw(MEMBER_ID, issuedAt, token.tokenId(), "fixture-password-1", "fixture-refresh"))
            .willReturn(new WithdrawalResponse(Instant.parse("2026-12-26T03:00:00.123456Z")));

        MvcTestResult result = post("Bearer " + token.tokenValue(), "{\"currentPassword\":\"fixture-password-1\",\"refreshToken\":\"fixture-refresh\"}");

        assertThat(result).hasStatusOk();
        assertThat(result).headers().hasValue(HttpHeaders.CACHE_CONTROL, "no-store");
        assertThat(result).bodyJson().extractingPath("$.dataHeader.success").isEqualTo(true);
        assertThat(result).bodyJson().extractingPath("$.dataBody").asMap().containsExactly(entry("withdrawnAt", "2026-12-26T03:00:00.123456Z"));
    }

    @ParameterizedTest(name = "{0}")
    @NullSource
    @ValueSource(strings = {"{}", "{\"currentPassword\":null,\"refreshToken\":null}"})
    @DisplayName("본문이 없거나 비어 있어도 400 으로 끝내지 않고 넘긴다 — 무엇이 빠졌는지는 계정 종류를 아는 재확인이 정한다")
    void withdrawWithoutBody(String body) {
        given(withdrawalWebUseCase.withdraw(eq(MEMBER_ID), any(), any(), isNull(), isNull())).willThrow(new MemberException(MemberErrorCode.SOCIAL_REAUTH_FAILED));

        MvcTestResult result = post(bearer(MemberRole.CUSTOMER), body);

        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("AUTH_058");
    }

    @Test
    @DisplayName("64자를 넘는 비밀번호는 400 · AUTH_105 이고 UseCase 를 부르지 않는다. 64자는 넘긴다")
    void withdrawPasswordLength() throws Exception {
        MvcTestResult tooLong = post(bearer(MemberRole.CUSTOMER), "{\"currentPassword\":\"%s\"}".formatted("x".repeat(65)));

        assertThat(tooLong).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(tooLong).bodyJson().extractingPath("$.dataHeader.fieldErrors[0].field").isEqualTo("currentPassword");
        assertThat(tooLong).bodyJson().extractingPath("$.dataHeader.fieldErrors[0].code").isEqualTo("AUTH_105");
        assertThat(tooLong.getResponse().getContentAsString(StandardCharsets.UTF_8)).doesNotContain("xxxx");
        verifyNoInteractions(withdrawalWebUseCase);

        post(bearer(MemberRole.CUSTOMER), "{\"currentPassword\":\"%s\"}".formatted("x".repeat(64)));

        verify(withdrawalWebUseCase).withdraw(eq(MEMBER_ID), any(), any(), eq("x".repeat(64)), isNull());
    }

    @Test
    @DisplayName("탈퇴도 토큰이 없으면 401 · SECURITY_001 이고 UseCase 를 부르지 않는다")
    void withdrawAnonymous() {
        MvcTestResult result = post(null, "{}");

        assertThat(result).hasStatus(HttpStatus.UNAUTHORIZED);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("SECURITY_001");
        verifyNoInteractions(withdrawalWebUseCase);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = MemberRole.class, names = "CUSTOMER", mode = EnumSource.Mode.EXCLUDE)
    @DisplayName("운영자 토큰의 탈퇴는 403 · SECURITY_005 이고 UseCase 를 부르지 않는다")
    void withdrawOperatorForbidden(MemberRole role) {
        MvcTestResult result = post(bearer(role), "{}");

        assertThat(result).hasStatus(HttpStatus.FORBIDDEN);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("SECURITY_005");
        verifyNoInteractions(withdrawalWebUseCase);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({"WITHDRAWAL_DISABLED, 503, AUTH_071", "WITHDRAWAL_BLOCKED, 409, AUTH_072", "RECENT_LOGIN_REQUIRED, 400, AUTH_073", "WITHDRAWAL_BUSY, 409, AUTH_074",
        "WITHDRAWAL_CHECK_UNAVAILABLE, 503, AUTH_065"})
    @DisplayName("탈퇴 거절은 정해진 상태 · 코드이고 본문이 비어 있으며 원인을 싣지 않는다")
    void withdrawRejected(WithdrawalErrorCode code, int status, String resultCode) throws Exception {
        given(withdrawalWebUseCase.withdraw(anyLong(), any(), any(), any(), any()))
            .willThrow(new WithdrawalException(code, new IllegalStateException("cause must not leak")));

        MvcTestResult result = post(bearer(MemberRole.CUSTOMER), "{}");

        assertThat(result).hasStatus(status);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(resultCode);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultMessage").isEqualTo(code.getMessage());
        assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
        assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8)).doesNotContain("cause must not leak");
    }

    @Test
    @DisplayName("요청의 toString 은 비밀번호 · 토큰을 싣지 않는다")
    void requestToStringIsMasked() {
        assertThat(new WithdrawalRequest("fixture-password-1", "fixture-refresh")).hasToString("WithdrawalRequest[]");
    }

    private MvcTestResult post(String authorization, String body) {
        var request = mvc.post().uri(PATH);
        if (authorization != null) {
            request.header(HttpHeaders.AUTHORIZATION, authorization);
        }
        return body == null ? request.exchange() : request.contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    private MvcTestResult get(String authorization) {
        var request = mvc.get().uri(PATH);
        return authorization == null ? request.exchange() : request.header(HttpHeaders.AUTHORIZATION, authorization).exchange();
    }

    private static String bearer(MemberRole role) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(MEMBER_ID, role).tokenValue();
    }
}
