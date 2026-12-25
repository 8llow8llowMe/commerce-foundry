package com.commercefoundry.domainlayer.conversation.application.service.processor;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 자동 답변이 먼저 내보내면 안 되는, 결과를 약속하는 표현(#222). 브랜드와 무관한 작은 고정 목록이고 여기에만 둔다.
 * 걸려도 답변을 막는 것이 아니라 먼저 보내기만 멈춘다 — 그래서 애매하면 막는 쪽으로 둔다.
 */
final class AnswerPromisePhrases {

    private static final Pattern KOREAN = Pattern.compile(
        "무조건|틀림없이|보장(?:합|해|드|됩|된다|한다)"
            + "|(?<!\\d)(?:100|백) ?(?:%|퍼센트|프로) ?(?:보장|환불|교환|보상|만족|안전|해결|가능)"
            + "|(?:반드시|확실히|책임지고) ?(?:환불|교환|보상|배송|도착|해결|보장)");
    private static final Pattern ENGLISH = Pattern.compile("guarante|\\bwe promise\\b|\\bunconditional|\\bno matter what\\b|\\bwithout fail\\b|\\brisk[- ]free\\b");
    /** 한글이 없는 문장에서는 100% 자체를 막는다. 국문은 '면 100%' 같은 혼용률이 흔해 약속하는 말이 붙을 때만 막는다. */
    private static final Pattern ENGLISH_ABSOLUTE = Pattern.compile("(?<![\\d.])100(?:\\.0+)? ?(?:%|percent\\b)");
    private static final Pattern HANGUL = Pattern.compile("[가-힣]");
    /** 폭 없는 글자를 끼워 목록을 피하지 못하게 한다. */
    private static final Pattern INVISIBLE = Pattern.compile("\\p{Cf}+");

    private AnswerPromisePhrases() {
    }

    static boolean contains(String text) {
        String normalized = INVISIBLE.matcher(Normalizer.normalize(text, Normalizer.Form.NFKC)).replaceAll("")
            .replaceAll("(?U)\\s+", " ").toLowerCase(Locale.ROOT);
        return KOREAN.matcher(normalized).find() || ENGLISH.matcher(normalized).find()
            || !HANGUL.matcher(normalized).find() && ENGLISH_ABSOLUTE.matcher(normalized).find();
    }
}
