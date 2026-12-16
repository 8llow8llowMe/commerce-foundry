package com.commercefoundry.domainlayer.conversation.application.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

/** 개선 목록 커서의 불투명 문자열(#472) — {@code <epoch 마이크로초>-<아이디>} 의 base64url(패딩 없음) 왕복과 정규형만 받는 해석. */
class CsMessageFeedbackImprovementCursorTest {

    @ParameterizedTest
    @ValueSource(strings = {"2026-12-01T03:00:00.000001Z", "1970-01-01T00:00:00Z", "1969-12-31T23:59:59.999999Z", "0001-01-01T00:00:00Z",
        "9999-12-31T23:59:59.999999Z"})
    void encodesAndDecodesTheSamePosition(String createdAt) {
        var cursor = new CsMessageFeedbackImprovementCursor(Instant.parse(createdAt), 9_007_199_254_740_993L);

        String encoded = cursor.encode();

        assertThat(encoded).matches("[A-Za-z0-9_-]+").doesNotContain("=");
        assertThat(CsMessageFeedbackImprovementCursor.decode(encoded)).isEqualTo(cursor);
    }

    @ParameterizedTest
    @ValueSource(strings = {"1764558000000001-902", "-1-5", "0-1"})
    void plainFormIsEpochMicrosAndId(String plain) {
        String encoded = base64(plain);
        assertThat(CsMessageFeedbackImprovementCursor.decode(encoded).encode()).isEqualTo(encoded);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"!!!", "abc", "MTIzNDU2LTkwMg==", "eyJpZCI6MX0"})
    void rejectsMalformedCursors(String encoded) {
        assertInvalid(encoded);
    }

    @ParameterizedTest
    @ValueSource(strings = {"1764558000000001-0", "1764558000000001--5", "01764558000000001-902", "1764558000000001-0902", "+1-5", "1-5-6", " 1-5",
        "99999999999999999999-5", "1-99999999999999999999", "1-9223372036854775808", "-9223372036854775808-1", "-9223372036854000001-1"})
    void rejectsOutOfRangeOrNonCanonicalPlainForms(String plain) {
        assertInvalid(base64(plain));
    }

    @ParameterizedTest
    @ValueSource(ints = {65, 200})
    void rejectsOversizedInputWithoutDecoding(int length) {
        assertInvalid("A".repeat(length));
    }

    private static void assertInvalid(String encoded) {
        assertThatThrownBy(() -> CsMessageFeedbackImprovementCursor.decode(encoded)).isInstanceOfSatisfying(ConversationException.class,
            error -> assertThat(error.getErrorCode()).isEqualTo(ConversationErrorCode.INVALID_FEEDBACK_CURSOR));
    }

    private static String base64(String plain) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(plain.getBytes(StandardCharsets.US_ASCII));
    }
}
