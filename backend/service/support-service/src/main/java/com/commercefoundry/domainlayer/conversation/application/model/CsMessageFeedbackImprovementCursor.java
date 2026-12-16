package com.commercefoundry.domainlayer.conversation.application.model;

import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 개선 목록의 다음 페이지 위치. 직전 페이지 마지막 피드백의 저장 작성 시각(마이크로초)과 아이디다.
 * 조회 모델 경계의 값 검증은 400 {@code SUPPORT_100} 이고, 어드민 문자열을 해석하는 {@link #decode} 는 400 {@code SUPPORT_129} 다.
 *
 * <p>어드민 API(#472)에는 불투명 문자열로 내린다 — {@code <작성 시각 epoch 마이크로초>-<아이디>} 를 base64url(패딩 없음)로 감싼 값이다.
 * 클라이언트는 해석하지 않고 그대로 되돌려 보낸다. {@link #decode} 는 {@link #encode} 가 만든 정규형만 받는다.
 */
public record CsMessageFeedbackImprovementCursor(Instant createdAt, long id) {

    // 부호 있는 19자리 마이크로초 + "-" + 19자리 아이디를 base64 로 감싸도 60자를 넘지 않는다 — 긴 입력은 해석하지 않고 거절한다
    private static final int MAX_ENCODED_LENGTH = 64;
    private static final Pattern PLAIN = Pattern.compile("(-?\\d{1,19})-(\\d{1,19})");

    /** 불투명 커서 문자열. 작성 시각이 마이크로초 단위가 아니면(저장 값이 아니면) 만들지 않는다. */
    public String encode() {
        if (createdAt == null || createdAt.getNano() % 1_000 != 0 || id <= 0) {
            throw new IllegalStateException("Feedback cursor requires a stored microsecond timestamp and positive id");
        }
        long micros = Math.addExact(Math.multiplyExact(createdAt.getEpochSecond(), 1_000_000L), createdAt.getNano() / 1_000);
        String plain = micros + "-" + id;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(plain.getBytes(StandardCharsets.US_ASCII));
    }

    /** {@link #encode} 의 역. 형식 · 범위 · 정규형이 어긋나면 400 {@code SUPPORT_129} 다. 기간 포함 여부는 호출자가 본다. */
    public static CsMessageFeedbackImprovementCursor decode(String encoded) {
        if (encoded == null || encoded.isEmpty() || encoded.length() > MAX_ENCODED_LENGTH) {
            throw invalid();
        }
        CsMessageFeedbackImprovementCursor cursor;
        try {
            String plain = new String(Base64.getUrlDecoder().decode(encoded), StandardCharsets.US_ASCII);
            Matcher matcher = PLAIN.matcher(plain);
            if (!matcher.matches()) {
                throw invalid();
            }
            long micros = Long.parseLong(matcher.group(1));
            long id = Long.parseLong(matcher.group(2));
            if (id <= 0) {
                throw invalid();
            }
            Instant createdAt = Instant.ofEpochSecond(Math.floorDiv(micros, 1_000_000L), Math.floorMod(micros, 1_000_000L) * 1_000L);
            cursor = new CsMessageFeedbackImprovementCursor(createdAt, id);
            // 앞자리 0 · 패딩 같은 다른 표기를 받지 않는다 — 같은 위치는 언제나 같은 문자열이다.
            // 음수 끝 마이크로초는 encode 의 곱셈이 넘치므로(ArithmeticException) 이 비교도 try 안에서 400 으로 바꾼다
            if (!cursor.encode().equals(encoded)) {
                throw invalid();
            }
        } catch (IllegalArgumentException | java.time.DateTimeException | ArithmeticException exception) {
            // NumberFormatException(자리 넘침)도 IllegalArgumentException 이다
            throw invalid();
        }
        return cursor;
    }

    private static ConversationException invalid() {
        return new ConversationException(ConversationErrorCode.INVALID_FEEDBACK_CURSOR);
    }
}
