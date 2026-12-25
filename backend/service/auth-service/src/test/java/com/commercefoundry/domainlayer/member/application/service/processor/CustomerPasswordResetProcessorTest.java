package com.commercefoundry.domainlayer.member.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import com.commercefoundry.domainlayer.member.application.exception.LoginAttemptLimitedException;
import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.application.info.CustomerPasswordResetRecipient;
import com.commercefoundry.domainlayer.member.application.port.out.CustomerPasswordResetMailPort;
import com.commercefoundry.domainlayer.member.application.port.out.CustomerPasswordResetStorePort;
import com.commercefoundry.domainlayer.member.domain.model.CustomerPasswordResetAttempt;
import com.commercefoundry.domainlayer.member.domain.model.CustomerPasswordResetGrant;
import com.commercefoundry.domainlayer.member.domain.model.LoginAttemptOutcome;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import com.commercefoundry.domainlayer.member.domain.model.SocialProvider;
import com.commercefoundry.global.properties.CustomerPasswordResetProperties;
import com.commercefoundry.global.properties.CustomerPasswordResetPropertiesTest;
import com.commercefoundry.security.issuer.OpaqueTokenGenerator;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.support.AdjustableClock;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

class CustomerPasswordResetProcessorTest {

    private static final String EMAIL = "customer@example.com";
    private static final String CLIENT = "A".repeat(22);
    private static final Member CUSTOMER = Member.restore(7L, EMAIL, "$2a$10$hash", "홍길동", null, MemberRole.CUSTOMER, 3L);
    private static final CustomerPasswordResetGrant GRANT = CustomerPasswordResetGrant.of(CUSTOMER);

    private final CustomerPasswordResetStorePort store = mock(CustomerPasswordResetStorePort.class);
    private final CustomerPasswordResetMailPort mail = mock(CustomerPasswordResetMailPort.class);
    private final OpaqueTokenGenerator tokens = new OpaqueTokenGenerator();
    private final AdjustableClock clock = new AdjustableClock();
    private final CustomerPasswordResetProcessor processor = processor(CustomerPasswordResetPropertiesTest.enabled());

    @BeforeEach
    void withinLimit() {
        given(store.admitRequest(any(), any())).willReturn(Optional.empty());
        given(store.recordUse(any())).willReturn(new LoginAttemptOutcome(1, Duration.ofMinutes(1)));
    }

    @Test
    @DisplayName("링크 요청의 세 한도는 저장소를 한 번 불러 함께 본다. 남았으면 통과, 찼으면 429 AUTH_067 + 저장소가 준 남은 시간이다")
    void requestLimit() {
        given(store.admitRequest(EMAIL, CLIENT)).willReturn(Optional.empty(), Optional.of(Duration.ofSeconds(40)));

        processor.admitRequest(EMAIL, CLIENT);
        verify(store).admitRequest(EMAIL, CLIENT);
        verifyNoMoreInteractions(store);

        assertThatThrownBy(() -> processor.admitRequest(EMAIL, CLIENT)).isInstanceOfSatisfying(LoginAttemptLimitedException.class, limited -> {
            assertThat(limited.getErrorCode()).isEqualTo(MemberErrorCode.CUSTOMER_PASSWORD_RESET_LIMITED);
            assertThat(limited.getRetryAfter()).isEqualTo(Duration.ofSeconds(40));
        });
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "short", "AAAAAAAAAAAAAAAAAAAAA!", "AAAAAAAAAAAAAAAAAAAAAAA"})
    @DisplayName("클라이언트 주체가 없거나 게이트웨이 형식이 아니면 그 차원만 건너뛴다")
    void skipsUntrustedClientSubject(String subject) {
        processor.admitRequest(EMAIL, subject);

        verify(store).admitRequest(EMAIL, null);
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    @DisplayName("클라이언트 주체 누락 · 형식 오류 warn 은 두 API 를 합쳐 1분에 한 번이고 받은 값이 없다. 정상 주체는 남기지 않는다")
    void warnsMissingClientSubjectOncePerInterval(CapturedOutput output) {
        clock.freezeAt(TestTokens.NOW);
        processor.admitRequest(EMAIL, CLIENT);
        assertThat(missingSubjectWarnings(output)).isZero();

        processor.admitRequest(EMAIL, null);
        processor.admitRequest(EMAIL, "forged-subject-value");
        assertError(() -> processor.consume("malformed", "forged-subject-value"), MemberErrorCode.CUSTOMER_PASSWORD_RESET_INVALID);
        assertThat(missingSubjectWarnings(output)).isEqualTo(1);

        clock.advance(CustomerPasswordResetProcessor.MISSING_SUBJECT_WARN_INTERVAL);
        processor.admitRequest(EMAIL, "forged-subject-value");
        assertThat(missingSubjectWarnings(output)).isEqualTo(2);
        assertThat(output.getAll()).contains("is missing", "is malformed").doesNotContain("forged-subject-value", EMAIL);
    }

    private static long missingSubjectWarnings(CapturedOutput output) {
        return output.getAll().lines().filter(line -> line.contains("customer password reset client limit is off")).count();
    }

    @Test
    @DisplayName("이메일 1회 되돌리기는 저장소 장애여도 예외를 내지 않는다")
    void releaseIsBestEffort() {
        willThrow(new MemberException(MemberErrorCode.TOKEN_STORE_UNAVAILABLE)).given(store).releaseRequestEmail(EMAIL);

        assertThatCode(() -> processor.releaseRequestEmail(EMAIL)).doesNotThrowAnyException();

        verify(store).releaseRequestEmail(EMAIL);
    }

    @Test
    @DisplayName("한도 관계 — 이메일 창은 링크의 최소 유효 시간을 넘지 않고, 한 클라이언트가 전체 창의 일부만 쓸 수 있다")
    void limitsCannotLockOutEveryone() {
        assertThat(CustomerPasswordResetAttempt.REQUEST_EMAIL.window()).isLessThanOrEqualTo(CustomerPasswordResetPropertiesTest.enabled().tokenTtl());
        assertThat(CustomerPasswordResetAttempt.REQUEST_CLIENT.maxAttempts() * 10).isLessThanOrEqualTo(CustomerPasswordResetAttempt.REQUEST_GLOBAL.maxAttempts());
        assertThat(CustomerPasswordResetAttempt.REQUEST_GLOBAL.window()).isLessThanOrEqualTo(Duration.ofMinutes(1));
    }

    @Test
    @DisplayName("링크는 지문으로 저장하고, 저장된 회원 이메일로 프래그먼트에 원문을 실어 보낸다")
    void sendsLinkToStoredEmail() {
        processor.send(CUSTOMER);

        ArgumentCaptor<String> fingerprint = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> link = ArgumentCaptor.forClass(String.class);
        verify(store).save(fingerprint.capture(), eq(GRANT), eq(Duration.ofMinutes(30)));
        verify(mail).send(eq(EMAIL), link.capture(), eq(Duration.ofMinutes(30)));
        assertThat(link.getValue()).matches("https://shop\\.example\\.com/password-reset#token=[A-Za-z0-9_-]{43}");
        String token = link.getValue().substring(link.getValue().indexOf("#token=") + 7);
        assertThat(fingerprint.getValue()).isEqualTo(tokens.fingerprint(token)).isNotEqualTo(token);
        verify(store, never()).discard(anyString());
    }

    @Test
    @DisplayName("메일 발송이 실패하면 그 링크를 폐기하고 실패를 올린다")
    void mailFailureDiscardsGrant() {
        willThrow(new MemberException(MemberErrorCode.CUSTOMER_PASSWORD_RESET_UNAVAILABLE)).given(mail).send(any(), any(), any());

        assertError(() -> processor.send(CUSTOMER), MemberErrorCode.CUSTOMER_PASSWORD_RESET_UNAVAILABLE);

        ArgumentCaptor<String> saved = ArgumentCaptor.forClass(String.class);
        verify(store).save(saved.capture(), any(), any());
        verify(store).discard(saved.getValue());
    }

    @Test
    @DisplayName("간편 로그인 안내는 저장된 회원 이메일로 보내고 링크를 만들지도 저장하지도 않는다 — 실패해도 폐기할 것이 없다 (#1894)")
    void socialLoginNoticeCreatesNoGrant() {
        Member socialOnly = Member.socialSignUp(7L, EMAIL, "$2a$10$hash", "홍길동");
        CustomerPasswordResetRecipient recipient = new CustomerPasswordResetRecipient(socialOnly, List.of(SocialProvider.KAKAO));

        processor.sendSocialLoginNotice(recipient);
        verify(mail).sendSocialLoginNotice(EMAIL, List.of(SocialProvider.KAKAO));

        willThrow(new MemberException(MemberErrorCode.CUSTOMER_PASSWORD_RESET_UNAVAILABLE)).given(mail).sendSocialLoginNotice(any(), any());
        assertError(() -> processor.sendSocialLoginNotice(recipient), MemberErrorCode.CUSTOMER_PASSWORD_RESET_UNAVAILABLE);
        verify(mail, never()).send(any(), any(), any());
        verifyNoInteractions(store);
    }

    @Test
    @DisplayName("소비는 클라이언트 창을 센 뒤 지문으로 한 번 읽고, 없으면 AUTH_066 이다")
    void consume() {
        String token = tokens.generate();
        given(store.consume(tokens.fingerprint(token))).willReturn(Optional.of(GRANT), Optional.empty());

        assertThat(processor.consume(token, CLIENT)).isEqualTo(GRANT);
        assertError(() -> processor.consume(token, CLIENT), MemberErrorCode.CUSTOMER_PASSWORD_RESET_INVALID);
    }

    @ParameterizedTest
    @ValueSource(strings = {"short", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=", "../../../../../../../../../../../../../../../"})
    @DisplayName("발급 모양이 아닌 토큰은 저장소를 읽지 않고 AUTH_066 이다")
    void malformedTokenSkipsStore(String token) {
        assertError(() -> processor.consume(token, null), MemberErrorCode.CUSTOMER_PASSWORD_RESET_INVALID);

        verifyNoInteractions(store);
    }

    @Test
    @DisplayName("사용 한도를 넘은 클라이언트는 링크를 소비하지 않고 429 AUTH_067 이다. 전체 창은 없다")
    void useLimitKeepsGrant() {
        int limit = CustomerPasswordResetAttempt.USE_CLIENT.maxAttempts();
        given(store.recordUse(CLIENT)).willReturn(new LoginAttemptOutcome(limit, Duration.ofSeconds(9)), new LoginAttemptOutcome(limit + 1L, Duration.ofSeconds(9)));

        assertError(() -> processor.consume(tokens.generate(), CLIENT), MemberErrorCode.CUSTOMER_PASSWORD_RESET_INVALID);
        assertError(() -> processor.consume(tokens.generate(), CLIENT), MemberErrorCode.CUSTOMER_PASSWORD_RESET_LIMITED);

        verify(store, times(2)).recordUse(CLIENT);
        verify(store, times(1)).consume(anyString());
        verifyNoMoreInteractions(store);
    }

    @Test
    @DisplayName("기능이 꺼져 있으면 두 API 모두 세지도 읽지도 않고 503 AUTH_068 이다")
    void disabledRejectsBoth() {
        CustomerPasswordResetProcessor disabled = processor(CustomerPasswordResetPropertiesTest.disabled());

        assertError(() -> disabled.admitRequest(EMAIL, CLIENT), MemberErrorCode.CUSTOMER_PASSWORD_RESET_UNAVAILABLE);
        assertError(() -> disabled.consume(tokens.generate(), CLIENT), MemberErrorCode.CUSTOMER_PASSWORD_RESET_UNAVAILABLE);

        verifyNoInteractions(store, mail);
    }

    private CustomerPasswordResetProcessor processor(CustomerPasswordResetProperties properties) {
        return new CustomerPasswordResetProcessor(store, mail, properties, tokens, clock);
    }

    private static void assertError(ThrowingCallable call, MemberErrorCode code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(MemberException.class, failure -> assertThat(failure.getErrorCode()).isEqualTo(code));
    }
}
