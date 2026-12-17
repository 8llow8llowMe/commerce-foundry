package com.commercefoundry.domainlayer.conversation.adapter.in.internal.dto.request;

import static com.commercefoundry.domainlayer.conversation.application.exception.ConversationValidationMessage.HANDOFF_OBSERVATION_CURSOR;

import com.commercefoundry.domainlayer.conversation.application.model.HandoffObservationCursor;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.AssertTrue;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.regex.Pattern;

/**
 * 장기 미수락 관측(#471)의 다음 페이지 커서. 직전 응답 마지막 item 의 {@code handoffRequestedAt} · {@code conversationId} 를 그대로 넘긴다 — 둘 다 주거나 둘 다 뺀다.
 *
 * <p>두 값을 문자열로 받아 한 제약({@code SUPPORT_132})으로 본다 — 쌍 누락 · 시각 형식 · 아이디 형식이 같은 코드이고, 바인딩 단계에서 실패하지 않으므로
 * 다른 파라미터처럼 메서드 검증(권한 판정 앞)에서 400 이 된다.
 */
public record ConversationHandoffObservationCursorRequest(
    @Schema(description = "다음 페이지 커서 — 직전 응답 마지막 항목의 handoffRequestedAt(ISO-8601, 오프셋 포함). afterConversationId 와 함께 보낸다",
        example = "2026-12-16T07:00:00Z")
    String afterHandoffRequestedAt,

    @Schema(description = "다음 페이지 커서 — 직전 응답 마지막 항목의 conversationId(양의 정수 문자열). afterHandoffRequestedAt 과 함께 보낸다",
        example = "7340032019324928")
    String afterConversationId
) {

    private static final Pattern CONVERSATION_ID = Pattern.compile("[1-9][0-9]{0,18}");
    private static final Instant MIN_REQUESTED_AT = Instant.parse("0001-01-01T00:00:00Z");
    private static final Instant MAX_REQUESTED_AT = Instant.parse("9999-12-31T23:59:59.999999Z");

    @Schema(hidden = true)
    @AssertTrue(message = HANDOFF_OBSERVATION_CURSOR)
    public boolean isCursorValid() {
        if (absent()) {
            return true;
        }
        return parsedRequestedAt().isPresent() && parsedConversationId().isPresent();
    }

    /** 커서가 없으면 {@code null} — 첫 페이지다. 검증을 통과한 요청에만 부른다. */
    public HandoffObservationCursor toCursor() {
        if (absent()) {
            return null;
        }
        return new HandoffObservationCursor(parsedRequestedAt().orElseThrow(), parsedConversationId().orElseThrow());
    }

    private boolean absent() {
        return afterHandoffRequestedAt == null && afterConversationId == null;
    }

    private Optional<Instant> parsedRequestedAt() {
        if (afterHandoffRequestedAt == null) {
            return Optional.empty();
        }
        try {
            Instant value = OffsetDateTime.parse(afterHandoffRequestedAt).toInstant();
            return value.isBefore(MIN_REQUESTED_AT) || value.isAfter(MAX_REQUESTED_AT) ? Optional.empty() : Optional.of(value);
        } catch (DateTimeParseException invalid) {
            return Optional.empty();
        }
    }

    /** 응답의 {@code Long.toString} 과 같은 모양(양의 long)만 받는다. */
    private OptionalLong parsedConversationId() {
        if (afterConversationId == null || !CONVERSATION_ID.matcher(afterConversationId).matches()) {
            return OptionalLong.empty();
        }
        try {
            return OptionalLong.of(Long.parseLong(afterConversationId));
        } catch (NumberFormatException overflow) {
            return OptionalLong.empty();
        }
    }
}
