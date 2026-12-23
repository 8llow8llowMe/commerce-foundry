package com.commercefoundry.domainlayer.conversation.application.service.processor;

import com.commercefoundry.ai.masking.PiiMasker;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import java.text.Normalizer;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * 상담 메시지의 저장 본문 규칙. 고객 · 상담원이 쓴 글은 {@link #canonicalizeAuthored} 로, 게시 답변처럼 시스템이 만든 글은 {@link #canonicalize} 로 만든다.
 * 규칙을 바꾸면 이미 저장한 메시지의 같은 키 재생이 깨지지 않도록 {@link #matchesStored} 에 이전 규칙을 남긴다(#1783).
 */
@Component
public class MessageContentPolicy {
    /** 비밀번호 · 인증번호 · OTP · CVC 값과 {@link PiiMasker} 형식에 걸리지 않은 민감 번호의 자리표시. */
    static final String SECRET = "[SECRET]";

    private static final Pattern BASIC_PLACEHOLDER = Pattern.compile("\\[[A-Z]+]");

    private final PiiMasker masker = new PiiMasker(Map.of());

    /**
     * 사람이 쓴 글: 이관 판정과 같은 {@link SensitiveContentDetector} 가 찾은 값을 먼저 가리고 나머지에 기본 개인정보 규칙을 적용한다.
     * 순서를 바꾸면 판정에 쓰는 앞뒤 문맥이나 값의 일부가 자리표시로 바뀌어 나머지가 원문으로 남는다.
     */
    public String canonicalizeAuthored(String raw) {
        validate(raw);
        String canonical = maskAuthored(raw);
        validate(canonical);
        return canonical;
    }

    /** 같은 키 재생 판정. 지금 규칙과, 비밀번호류를 가리지 않던 이전 규칙(#1783 전)으로 저장한 본문을 모두 같은 글로 본다. */
    public boolean matchesStored(String raw, String stored) {
        return stored.equals(maskBasic(raw)) || stored.equals(maskAuthored(raw));
    }

    public String canonicalize(String raw) {
        validate(raw);
        String canonical = maskBasic(raw);
        validate(canonical);
        return canonical;
    }

    /** 재생 비교 전에 원문만 본다. 가린 결과의 길이는 새로 저장할 때만 검사한다 — 규칙이 바뀌어도 이미 저장한 글의 재생은 막지 않는다. */
    public void validateRaw(String raw) {
        validate(raw);
    }

    public void validateKey(String key) {
        if (key == null || !key.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) {
            throw new ConversationException(ConversationErrorCode.INVALID_MESSAGE_KEY);
        }
    }

    private String maskBasic(String raw) {
        return masker.mask(raw, List.of()).strip();
    }

    private String maskAuthored(String raw) {
        String text = Normalizer.normalize(raw, Normalizer.Form.NFKC);
        NormalizedInquiryText normalized = NormalizedInquiryText.of(text);
        List<SensitiveContentDetector.Span> spans = SensitiveContentDetector.find(normalized.text()).stream()
            .filter(span -> span.end() > span.start())
            .sorted(Comparator.comparingInt(SensitiveContentDetector.Span::start)).toList();
        StringBuilder out = new StringBuilder(text.length());
        int cursor = 0;
        for (SensitiveContentDetector.Span span : spans) {
            int start = normalized.originalStart(span.start());
            int end = normalized.originalEnd(span.end());
            if (start >= cursor) {
                out.append(text, cursor, start).append(span.credential() ? SECRET : placeholder(text.substring(start, end)));
            }
            cursor = Math.max(cursor, end);
        }
        return maskBasic(out.append(text, cursor, text.length()).toString());
    }

    /** 기본 규칙이 값 전체를 알아보면 그 이름({@code [CARD]} 등)을, 아니면 {@link #SECRET} 을 쓴다. */
    private String placeholder(String value) {
        String masked = maskBasic(value);
        return BASIC_PLACEHOLDER.matcher(masked).matches() ? masked : SECRET;
    }

    private static void validate(String value) {
        if (value == null || value.isBlank() || value.length() > 2000 || value.indexOf('\u0000') >= 0) {
            throw new ConversationException(ConversationErrorCode.INVALID_MESSAGE_CONTENT);
        }
    }
}
