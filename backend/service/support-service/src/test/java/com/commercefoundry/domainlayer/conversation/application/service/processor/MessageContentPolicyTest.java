package com.commercefoundry.domainlayer.conversation.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeout;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class MessageContentPolicyTest {
    private final MessageContentPolicy policy = new MessageContentPolicy();

    @Test
    void canonicalMaskIsNormalizedStrippedAndDoesNotRetainCredentials() {
        assertThat(policy.canonicalize("  ０１０－１２３４－５６７８  ")).isEqualTo("[PHONE]");
        assertThat(policy.canonicalize("reply to sample@example.test")).isEqualTo("reply to [EMAIL]");
        assertThat(policy.canonicalize("010-1111-2222")).isEqualTo(policy.canonicalize("010-3333-4444"));
        assertThat(policy.canonicalize("hello")).isEqualTo("hello");
        assertThat(policy.canonicalize("hello\n\tworld")).isEqualTo("hello\n\tworld");
    }

    @Test
    void rawAndCanonicalLengthAndBlankAreBothValidated() {
        for (String raw : new String[] {null, "", " \n", "x".repeat(2001), "ﬃ".repeat(667), "\u3000", "a\u0000b"}) {
            assertThatThrownBy(() -> policy.canonicalize(raw)).isInstanceOfSatisfying(ConversationException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ConversationErrorCode.INVALID_MESSAGE_CONTENT));
        }
        assertThat(policy.canonicalize("x".repeat(2000))).hasSize(2000);
        assertThat(policy.canonicalize("😀".repeat(1000))).hasSize(2000);
    }

    @Test
    void onlyCanonicalLowercaseUuidIsAcceptedWithoutVersionRestriction() {
        policy.validateKey("12345678-1234-1234-1234-123456789abc");
        for (String key : new String[] {null, "", "12345678-1234-1234-1234-123456789ABC", "1-1-1-1-1", "12345678123412341234123456789abc"}) {
            assertThatThrownBy(() -> policy.validateKey(key)).isInstanceOfSatisfying(ConversationException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ConversationErrorCode.INVALID_MESSAGE_KEY));
        }
    }

    /** 사람이 쓴 글의 저장 본문(#1783). 모두 합성 값이다. 값만 가리고 이름표 · 대소문자 · 공백은 남긴다. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "로그인 비밀번호는 qwer1234 입니다 | 로그인 비밀번호는 [SECRET] 입니다",
        "비밀번호는 qwer1234입니다 | 비밀번호는 [SECRET]입니다",
        "My Password is  Hunter22, Thanks | My Password is  [SECRET], Thanks",
        "비밀번호는 ｑｗｅｒ１２３４ | 비밀번호는 [SECRET]",
        "인증번호가 482913인데 안 돼요 | 인증번호가 [SECRET]인데 안 돼요",
        "OTP 482 913 입니다 | OTP [SECRET] 입니다",
        "OTP 482913 2번 입력했어요 | OTP [SECRET] 2번 입력했어요",
        "CVC는 123, 비밀번호 앞 두자리 12 | CVC는 [SECRET], 비밀번호 앞 두자리 [SECRET]",
        // 값 안의 전화번호 모양만 가려져 앞부분이 남지 않는다
        "비밀번호 abc01012345678 | 비밀번호 [SECRET]",
        "비밀번호 abc123 연락처 010-1234-5678 | 비밀번호 [SECRET] 연락처 [PHONE]",
        "계좌번호 110 123 456789 | 계좌번호 [SECRET]",
        "카드번호 4111\u20131111\u20131111\u20131111 | 카드번호 [SECRET]",
        "카드번호 4111-1111-1111-1111 | 카드번호 [CARD]",
        // 허용 문자 밖의 기호 · 나눠 쓴 묶음 · 단위로 시작하는 다른 낱말에서 끊기지 않는다
        "비밀번호: Ab1(cd9)xY 예요 | 비밀번호: [SECRET] 예요",
        "비밀번호(qwer1234) 맞나요 | 비밀번호([SECRET]) 맞나요",
        "비밀번호는 qwer12,34. 안 돼요 | 비밀번호는 [SECRET]. 안 돼요",
        "비밀번호 1234\u20135678 | 비밀번호 [SECRET]",
        "OTP 482 913번 안 돼요 | OTP [SECRET]번 안 돼요",
        "OTP 482 913 일치하지 않아요 | OTP [SECRET] 일치하지 않아요",
        "인증번호는 482913번이에요 | 인증번호는 [SECRET]번이에요",
        "인증번호 482913 일치하지 않아요 | 인증번호 [SECRET] 일치하지 않아요",
        "비밀번호 qwer1234 자꾸 틀려요 | 비밀번호 [SECRET] 자꾸 틀려요",
        "otp 1234 5678901 | otp [SECRET]",
        // 뒤따르는 개인정보의 앞부분만 먹어 나머지가 드러나지 않는다
        "비밀번호 1234 901010-1234567 | 비밀번호 [SECRET] [RRN]",
        "인증번호 482913 010-12345678 | 인증번호 [SECRET] [PHONE]",
        "비밀번호 1234 110-123-4567890 | 비밀번호 [SECRET] [ACCOUNT]",
        "공동현관 비밀번호 1234 101동 1203호 | 공동현관 비밀번호 [SECRET] [ADDRESS]",
        "인증번호 1588 1234 안돼요 | 인증번호 [SECRET] 안돼요",
        "비밀번호 1234 5678 9012 3456 | 비밀번호 [SECRET]",
        "비밀번호 1234 4111 1111 1111 1111 | 비밀번호 [SECRET] [CARD]",
        "비밀번호 1234 4111-1111-1111-1111 | 비밀번호 [SECRET] [CARD]",
        "비밀번호 101동 1203호 | 비밀번호 [ADDRESS]",
        "비밀번호 1234/101동 1203호 | 비밀번호 [SECRET][ADDRESS]",
        "비밀번호 1234:010 1234 5678 | 비밀번호 [SECRET]",
        "비밀번호는 qwer1234 4111-1111-1111-1111 | 비밀번호는 [SECRET] [CARD]",
        // 앞 번호나 주소 규칙이 계좌 문맥을 지우지 않는다
        "연락처 010-1234-5678, 110 123 456789 계좌로 환불해 주세요 | 연락처 [PHONE], [SECRET] 계좌로 환불해 주세요",
        "택배 비밀번호는 abc12, 110 123 456789 계좌로 환불 | 택배 비밀번호는 [SECRET], [SECRET] 계좌로 환불",
        "계좌로 110 123 456789 입금해 주세요 | 계좌로 [SECRET] 입금해 주세요",
        "이 계좌로 110123456789 | 이 계좌로 [SECRET]",
        "계좌로 110\u2013123\u2013456789 | 계좌로 [SECRET]",
        "계좌 3333 02 1234567 | 계좌 [SECRET]"
    })
    void authoredMessageHidesCredentialsAndRemainingSensitiveNumbers(String raw, String stored) {
        assertThat(policy.canonicalizeAuthored(raw)).isEqualTo(stored);
    }

    /** 비밀번호 뒤에 어떤 번호가 이어져도 네 자리 이상 숫자가 드러나지 않는다. */
    @ParameterizedTest
    @ValueSource(strings = {
        "010-1234-5678", "010 1234 5678", "02)123-4567", "900101-1234567", "110-123-456789", "4111-1111-1111-1111", "4111 1111 1111 1111",
        "101동 1203호", "sample1234@example.test", "110 123 456789 계좌", "+82 10-1234-5678", "1588-1234", "테스트로 123"
    })
    void credentialNextToAnotherNumberExposesNeither(String personal) {
        for (String credential : new String[] {"비밀번호 1234", "비밀번호는 qwer1234", "OTP 482 913", "비밀번호: ab,12"}) {
            for (String separator : new String[] {" ", ", ", "/", "\n", " 그리고 "}) {
                String raw = credential + separator + personal;
                assertThat(policy.canonicalizeAuthored(raw)).as(raw).doesNotContainPattern("\\d{3,}|qwer|sample");
            }
        }
    }

    @Test
    void credentialOnTheLineAfterItsLabelIsHidden() {
        assertThat(policy.canonicalizeAuthored("비밀번호:\nqwer1234\n감사합니다")).isEqualTo("비밀번호:\n[SECRET]\n감사합니다");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "비밀번호를 잊어버렸어요", "인증번호 6자리를 입력하라는데요", "OTP 30초 지나면 다시 받나요", "인증번호가 10:30부터 안 와요",
        "인증번호를 010-1234-5678로 받았어요", "주문번호 4611686018427387904 배송 문의", "키 165 몸무게 55 사이즈 66", "110 123 456789"
    })
    void authoredMessageWithoutCredentialsKeepsThePreviousStoredForm(String raw) {
        assertThat(policy.canonicalizeAuthored(raw)).isEqualTo(policy.canonicalize(raw));
    }

    @Test
    void replayMatchesBothThePreviousAndTheCurrentStoredForm() {
        String raw = "비밀번호는 qwer1234 입니다";
        assertThat(policy.matchesStored(raw, "비밀번호는 qwer1234 입니다")).isTrue();
        assertThat(policy.matchesStored(raw, "비밀번호는 [SECRET] 입니다")).isTrue();
        assertThat(policy.matchesStored("비밀번호는 zxcv5678 입니다", "비밀번호는 qwer1234 입니다")).isFalse();
        assertThat(policy.matchesStored("다른 문의입니다", "비밀번호는 [SECRET] 입니다")).isFalse();
    }

    @Test
    void authoredMessageLengthIsCheckedAfterMaskingButNotForStoredReplay() {
        String raw = "핀번호 12".concat(" ").concat("x".repeat(1993));
        assertThat(raw).hasSize(2000);
        assertThatThrownBy(() -> policy.canonicalizeAuthored(raw)).isInstanceOfSatisfying(ConversationException.class,
            error -> assertThat(error.getErrorCode()).isEqualTo(ConversationErrorCode.INVALID_MESSAGE_CONTENT));
        assertThat(policy.matchesStored(raw, raw)).isTrue();
        assertThat(policy.matchesStored(raw, "다른 저장 본문")).isFalse();
    }

    /** 이름표를 되풀이한 최대 길이 본문도 대화 행 잠금 안에서 처리한다 — 비용이 길이의 제곱으로 늘지 않는다. */
    @Test
    void repeatedCredentialsStayCheap() {
        String raw = "비번12345678 ".repeat(153).strip();
        assertTimeout(Duration.ofSeconds(2), () -> assertThat(policy.canonicalizeAuthored(raw)).doesNotContainPattern("\\d"));
    }
}
