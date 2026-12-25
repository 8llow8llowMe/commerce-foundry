package com.commercefoundry.domainlayer.member.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import com.commercefoundry.domainlayer.member.application.exception.LoginAttemptLimitedException;
import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.application.port.out.CustomerPasswordResetMailPort;
import com.commercefoundry.domainlayer.member.application.port.out.CustomerPasswordResetStorePort;
import com.commercefoundry.domainlayer.member.domain.model.CustomerPasswordResetAttempt;
import com.commercefoundry.domainlayer.member.domain.model.CustomerPasswordResetGrant;
import com.commercefoundry.domainlayer.member.domain.model.LoginAttemptOutcome;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import com.commercefoundry.global.properties.CustomerPasswordResetProperties;
import com.commercefoundry.global.properties.CustomerPasswordResetPropertiesTest;
import com.commercefoundry.security.issuer.OpaqueTokenGenerator;
import com.commercefoundry.security.principal.MemberRole;
import java.time.Duration;
import java.util.Optional;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

class CustomerPasswordResetProcessorTest {

    private static final String EMAIL = "customer@example.com";
    private static final String CLIENT = "A".repeat(22);
    private static final Member CUSTOMER = Member.restore(7L, EMAIL, "$2a$10$hash", "홍길동", null, MemberRole.CUSTOMER, 3L);

    private final CustomerPasswordResetStorePort store = mock(CustomerPasswordResetStorePort.class);
    private final CustomerPasswordResetMailPort mail = mock(CustomerPasswordResetMailPort.class);
    private final OpaqueTokenGenerator tokens = new OpaqueTokenGenerator();
    private final CustomerPasswordResetProcessor processor = processor(CustomerPasswordResetPropertiesTest.enabled());

    @BeforeEach
    void withinLimit() {
        given(store.record(any(), any())).willReturn(new LoginAttemptOutcome(1, Duration.ofMinutes(1)));
    }

    @Test
    @DisplayName("링크 요청은 클라이언트 → 이메일 → 전체 순서로 센다 — 좁은 한도에 걸린 요청은 전체 창을 쓰지 않는다")
    void countsNarrowDimensionsFirst() {
        processor.admitRequest(EMAIL, CLIENT);

        InOrder order = inOrder(store);
        order.verify(store).record(CustomerPasswordResetAttempt.REQUEST_CLIENT, CLIENT);
        order.verify(store).record(CustomerPasswordResetAttempt.REQUEST_EMAIL, EMAIL);
        order.verify(store).record(CustomerPasswordResetAttempt.REQUEST_GLOBAL, null);
        verifyNoMoreInteractions(store);
    }

    @ParameterizedTest
    @EnumSource(value = CustomerPasswordResetAttempt.class, names = "USE_CLIENT", mode = EnumSource.Mode.EXCLUDE)
    @DisplayName("어느 차원이든 한도와 같으면 통과, 하나 넘으면 429 AUTH_067 + 창의 남은 시간이다")
    void limitBoundary(CustomerPasswordResetAttempt attempt) {
        String subject = switch (attempt) {
            case REQUEST_CLIENT -> CLIENT;
            case REQUEST_EMAIL -> EMAIL;
            default -> null;
        };
        given(store.record(attempt, subject)).willReturn(new LoginAttemptOutcome(attempt.maxAttempts(), Duration.ofSeconds(40)),
            new LoginAttemptOutcome(attempt.maxAttempts() + 1L, Duration.ofSeconds(40)));

        processor.admitRequest(EMAIL, CLIENT);

        assertThatThrownBy(() -> processor.admitRequest(EMAIL, CLIENT)).isInstanceOfSatisfying(LoginAttemptLimitedException.class, limited -> {
            assertThat(limited.getErrorCode()).isEqualTo(MemberErrorCode.CUSTOMER_PASSWORD_RESET_LIMITED);
            assertThat(limited.getRetryAfter()).isEqualTo(Duration.ofSeconds(40));
        });
    }

    @Test
    @DisplayName("이메일 한도에 걸린 요청은 전체 창을 세지 않는다 — 한 이메일로 모두의 창을 채우지 못한다")
    void emailLimitDoesNotSpendGlobalWindow() {
        given(store.record(CustomerPasswordResetAttempt.REQUEST_EMAIL, EMAIL)).willReturn(new LoginAttemptOutcome(4, Duration.ofMinutes(5)));

        assertThatThrownBy(() -> processor.admitRequest(EMAIL, null)).isInstanceOf(LoginAttemptLimitedException.class);

        verify(store, never()).record(eq(CustomerPasswordResetAttempt.REQUEST_GLOBAL), any());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "short", "AAAAAAAAAAAAAAAAAAAAA!", "AAAAAAAAAAAAAAAAAAAAAAA"})
    @DisplayName("클라이언트 주체가 없거나 게이트웨이 형식이 아니면 그 차원만 건너뛴다")
    void skipsUntrustedClientSubject(String subject) {
        processor.admitRequest(EMAIL, subject);

        verify(store, never()).record(eq(CustomerPasswordResetAttempt.REQUEST_CLIENT), any());
        verify(store).record(CustomerPasswordResetAttempt.REQUEST_EMAIL, EMAIL);
        verify(store).record(CustomerPasswordResetAttempt.REQUEST_GLOBAL, null);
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
        verify(store).save(fingerprint.capture(), eq(new CustomerPasswordResetGrant(7L, 3L)), eq(Duration.ofMinutes(30)));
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
    @DisplayName("소비는 클라이언트 창을 센 뒤 지문으로 한 번 읽고, 없으면 AUTH_066 이다")
    void consume() {
        String token = tokens.generate();
        CustomerPasswordResetGrant grant = new CustomerPasswordResetGrant(7L, 3L);
        given(store.consume(tokens.fingerprint(token))).willReturn(Optional.of(grant), Optional.empty());

        assertThat(processor.consume(token, CLIENT)).isEqualTo(grant);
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
        given(store.record(CustomerPasswordResetAttempt.USE_CLIENT, CLIENT))
            .willReturn(new LoginAttemptOutcome(CustomerPasswordResetAttempt.USE_CLIENT.maxAttempts() + 1L, Duration.ofSeconds(9)));

        assertError(() -> processor.consume(tokens.generate(), CLIENT), MemberErrorCode.CUSTOMER_PASSWORD_RESET_LIMITED);

        verify(store).record(CustomerPasswordResetAttempt.USE_CLIENT, CLIENT);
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
        return new CustomerPasswordResetProcessor(store, mail, properties, tokens);
    }

    private static void assertError(ThrowingCallable call, MemberErrorCode code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(MemberException.class, failure -> assertThat(failure.getErrorCode()).isEqualTo(code));
    }
}
