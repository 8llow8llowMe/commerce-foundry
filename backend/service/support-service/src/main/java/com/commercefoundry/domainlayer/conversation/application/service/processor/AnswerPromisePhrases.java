package com.commercefoundry.domainlayer.conversation.application.service.processor;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 자동 답변이 먼저 내보내면 안 되는, 결과를 약속하는 표현(#222). 브랜드와 무관한 작은 고정 목록이고 여기에만 둔다.
 * 걸려도 답변을 막는 것이 아니라 먼저 보내기만 멈춘다 — 그래서 애매하면(부정문 포함) 막는 쪽으로 둔다.
 */
final class AnswerPromisePhrases {

    /** 약속하는 말과 결과 사이에 끼는 말('100% 전액 환불'). 문장은 넘지 않는다. */
    private static final String GAP = "[^.!?。]{0,12}";
    private static final Pattern KOREAN = Pattern.compile(
        "무조건|틀림없이|전액 ?(?:환불|보상)|약속 ?[드합해하]"
            // '보장 기간 · 보장 범위 · 보장 한도' 같은 이름은 약속이 아니다
            + "|보장 ?(?:[하할합해했되된될됩돼됐드받]|한(?!도)|입니다|이에요|예요)"
            + "|(?:환불|교환|보상|품질|만족|효과|배송|평생) ?보장(?! ?(?:기간|범위|대상|내용|조건|여부|한도))"
            + "|(?<!\\d)(?:100|백) ?(?:%|퍼센트|프로) ?(?:안전|해결|가능|" + GAP + "(?:보장|환불|교환|보상|만족))"
            + "|(?:반드시|확실히|확실하게|책임지고|꼭) ?" + GAP + "(?:환불|교환|보상|배송|도착|해결|보장)"
            // '절대 넣지 마세요' · '절대 삶으면 안 됩니다' 같은 주의는 두고 결과를 단정하는 부정만 막는다
            + "|(?:절대|결코|전혀)[^.!?。]{0,30}(?:않(?!도록|게|아야)|없|안(?! ?(?:됩|돼|되|내)))");
    private static final Pattern ENGLISH = Pattern.compile(
        "guarant|\\bpromis|\\bassur(?:e|es|ed)\\b|\\bunconditional|\\bno matter what\\b|\\bwithout fail\\b|\\brisk[- ]free\\b|\\b(?:zero|no) risk\\b"
            + "|\\bfull refunds?\\b|\\bhundred per ?cent\\b|(?:\\b(?:will|would|shall|can|could|does|do|is|are|has|have)|['’]ll) never\\b"
            + "|\\b(?:not|won['’]?t) ever\\b|\\bnever (?:shrink|fade|pill|fail|stretch|tear|wrinkle|lose)"
            + "|\\b(?:always|definitely|absolutely|certainly) (?:[a-z]+ ){0,3}(?:refund|exchange|replace|compensat|deliver|arriv|safe|fit|work)");
    /** 한글이 없는 문장에서는 100% 자체를 막는다. 국문은 '면 100%' 같은 혼용률이 흔해 약속하는 말이 붙을 때만 막는다. */
    private static final Pattern ENGLISH_ABSOLUTE = Pattern.compile("(?<![\\d.])100(?:\\.0+)? ?(?:%|per ?cent\\b)");
    private static final Pattern HANGUL = Pattern.compile("[가-힣]");
    private static final Pattern INVISIBLE = Pattern.compile("\\p{Cf}+");

    private AnswerPromisePhrases() {
    }

    static boolean contains(String text) {
        String normalized = Normalizer.normalize(withoutInvisible(text), Normalizer.Form.NFKC).replaceAll("(?U)\\s+", " ").toLowerCase(Locale.ROOT);
        return KOREAN.matcher(normalized).find() || ENGLISH.matcher(normalized).find()
            || !HANGUL.matcher(normalized).find() && ENGLISH_ABSOLUTE.matcher(normalized).find();
    }

    /** 폭 없는 글자를 지운다 — 낱말 사이에 끼워 검사를 피하지 못하게 한다. */
    static String withoutInvisible(String text) {
        return INVISIBLE.matcher(text).replaceAll("");
    }
}
