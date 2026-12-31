package com.commercefoundry.domainlayer.conversation.application.service.processor;

import java.text.Normalizer;
import java.util.OptionalLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 고객 원문에 이름표({@code 상품번호} · {@code product id})나 상품 경로({@code /products/<id>})로 명시된 공개 상품 하나만 인정한다(#222).
 * 상품은 서버가 원문에서 정하고 모델에 묻지 않는다. 서로 다른 값이 있거나, 형식에 맞지 않는 값이나 가리키는 것을 알 수 없는 긴 숫자가 섞이면 고르지 않는다.
 *
 * <p>17~19자리만 본다 — 13자리 주민등록번호 · 16자리 카드번호와 겹치지 않는다. Snowflake 아이디는 2026-01-28 무렵부터 17자리라, 그 전에 만든 상품은 고르지 않는다.
 */
public final class ProductInquiry {
    private static final String SEPARATOR = "[ \\t]{0,2}[:#]?[ \\t]{0,2}";
    // '주문상품번호' 처럼 앞에 한글이 붙은 말은 다른 번호의 이름표다. 이어 붙은 글자 · 소수점 · 하이픈까지 한 값으로 묶어, 앞부분만 잘라 다른 상품으로 읽지 않는다
    private static final Pattern REFERENCE = Pattern.compile(
        "(?:(?:(?<![가-힣])상품 ?번호[은는]?|\\bproduct (?:id|number|no\\.?))" + SEPARATOR + "|/products/)([0-9][0-9a-z_]*+(?:[-.,][0-9][0-9a-z_]*+)*+)",
        Pattern.CASE_INSENSITIVE);
    private static final Pattern PRODUCT_ID = Pattern.compile("[1-9][0-9]{16,18}");
    /** 13자리 이상 숫자. 주문번호 이름표가 붙은 것(첫 묶음)만 다른 상품을 가리키는 값으로 보지 않는다. */
    private static final Pattern LONG_NUMBER = Pattern.compile(
        "((?:주문 ?번호[은는]?|\\border (?:id|number|no\\.?))" + SEPARATOR + ")?([0-9]{13,}+)", Pattern.CASE_INSENSITIVE);

    private ProductInquiry() {
    }

    public static OptionalLong productId(String content) {
        String text = Normalizer.normalize(content, Normalizer.Form.NFKC);
        Matcher reference = REFERENCE.matcher(text);
        String found = null;
        while (reference.find()) {
            String value = reference.group(1);
            if (!PRODUCT_ID.matcher(value).matches() || found != null && !found.equals(value)) {
                return OptionalLong.empty();
            }
            found = value;
        }
        if (found == null || mentionsAnotherNumber(text, found)) {
            return OptionalLong.empty();
        }
        try {
            return OptionalLong.of(Long.parseLong(found));
        } catch (NumberFormatException overflow) {
            return OptionalLong.empty();
        }
    }

    /** '상품번호 A, B 비교' 의 B 처럼 이름표 없이 이어지는 긴 숫자가 있는가. */
    private static boolean mentionsAnotherNumber(String text, String found) {
        Matcher number = LONG_NUMBER.matcher(text);
        while (number.find()) {
            if (number.group(1) == null && !number.group(2).equals(found)) {
                return true;
            }
        }
        return false;
    }
}
