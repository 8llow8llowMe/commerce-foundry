package com.commercefoundry.domainlayer.conversation.application.service.processor;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 공개 상품 답변(#222)에 그대로 옮기지 않는 원천 값. 상품 이름 · 옵션 · 사이즈 라벨은 운영자가 쓴 글이라 배송 · 할인 · 환불 같은 말이 섞일 수 있고,
 * 자동 답변으로 나가면 쇼핑몰이 약속한 말로 읽힌다. 걸리면 답을 만들지 않고 상담원에게 넘기므로 애매하면 막는 쪽으로 둔다.
 * 게시 FAQ 가 쓰는 {@link AnswerPromisePhrases} 와는 따로 두며, 값의 언어 · 대화 언어와 무관하게 같은 목록을 쓴다.
 */
final class CatalogValuePhrases {

    /** 제어 · 서식 문자(방향 바꿈 · 폭 없는 글자), 줄 · 문단 구분자, 빈칸으로 보이는 한글 채움 문자. */
    private static final Pattern HIDDEN = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}\\u115F\\u1160\\u3164\\uFFA0]");
    // '세일러 칼라' · '보상화문' 은 옷깃과 전통 무늬 이름이다
    private static final Pattern KOREAN = Pattern.compile("배송|발송|출고|도착|할인|세일(?!러)|특가|환불|반품|교환|보상(?!화)|적립|쿠폰|무료");
    // 낱말 전체만 본다('wholesale' 제외). 'new arrival' 과 'free size' 는 결과를 약속하는 말이 아니다
    private static final Pattern ENGLISH = Pattern.compile("(?<![a-z])(?:deliver(?:y|ies|s|ed|ing)?|ship(?:s|ped|ping|ments?)|arriv(?:e|es|ed|ing)|(?<!new )arrivals?"
        + "|discount(?:s|ed)?|sales?|refund(?:s|ed|able|ing)?|return(?:s|ed|able|ing)?|exchang(?:e|es|ed|eable|ing)|compensat(?:e|es|ed|ion)"
        + "|coupons?|points|free(?![ -]?size))(?![a-z])");
    /** 사이즈 라벨로 흔한 'FREE' · 'FREE(55~66)'. 값 전체가 이 모양일 때만 뺀다. */
    private static final Pattern FREE_SIZE_LABEL = Pattern.compile("free(?: ?\\([0-9sxml~/ -]{1,20}\\))?");
    private static final Pattern PERCENT_OFF = Pattern.compile("[0-9] ?(?:%|퍼센트|프로|per ?cent) ?(?:off|dc|오프)(?![a-z])");
    // 'v.neck' 처럼 한 글자 뒤의 점은 짧은 주소에 쓰는 끝자리일 때만 주소로 본다
    private static final Pattern ADDRESS = Pattern.compile("://|(?<![a-z0-9])www[.。]|(?<=[\\p{L}\\p{N}-]{2})[.。](?:[a-z]{2,}|한국|닷컴)"
        + "|(?<=[\\p{L}\\p{N}])[.。](?:co|com|net|me|ly|kr|gg|link|shop)(?![a-z])");

    private CatalogValuePhrases() {
    }

    static boolean contains(String value) {
        if (HIDDEN.matcher(value).find() || value.codePoints().anyMatch(CatalogValuePhrases::losesNumberMeaning)) {
            return true;
        }
        String normalized = Normalizer.normalize(value, Normalizer.Form.NFKC).replaceAll("(?U)\\s+", " ").strip().toLowerCase(Locale.ROOT);
        return KOREAN.matcher(normalized).find() || ENGLISH.matcher(normalized).find() && !FREE_SIZE_LABEL.matcher(normalized).matches()
            || PERCENT_OFF.matcher(normalized).find() || ADDRESS.matcher(normalized).find();
    }

    /** 저장할 때의 NFKC 가 숫자의 뜻을 바꾸는 글자인가 — '5½' 은 '51⁄2', 'cm²' 은 'cm2' 가 된다. '㎝' 처럼 숫자와 무관한 호환 문자는 둔다. */
    private static boolean losesNumberMeaning(int codePoint) {
        int type = Character.getType(codePoint);
        if (type == Character.OTHER_NUMBER) {
            return true;
        }
        return codePoint > 0x7f && type != Character.DECIMAL_DIGIT_NUMBER
            && Normalizer.normalize(Character.toString(codePoint), Normalizer.Form.NFKC).codePoints().anyMatch(Character::isDigit);
    }
}
