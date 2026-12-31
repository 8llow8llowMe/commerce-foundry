package com.commercefoundry.domainlayer.conversation.application.service.processor;

import java.text.Normalizer;
import java.util.OptionalLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 고객 원문에 이름표({@code 상품번호} · {@code product id})나 상품 경로({@code /products/<id>})로 명시된 공개 상품 하나만 인정한다(#222).
 * 상품은 서버가 원문에서 정하고 모델에 묻지 않는다. 서로 다른 값이 있거나 형식에 맞지 않는 값이 섞이면 고르지 않는다.
 */
public final class ProductInquiry {
    // 이어 붙은 글자 · 소수점 · 하이픈까지 한 값으로 묶어, 번호의 앞부분만 잘라 다른 상품으로 읽지 않는다
    private static final Pattern REFERENCE = Pattern.compile(
        "(?:(?:상품 ?번호|\\bproduct (?:id|number|no\\.?))[ \\t]{0,2}[:#]?[ \\t]{0,2}|/products/)([0-9][0-9a-z_]*+(?:[-.,][0-9][0-9a-z_]*+)*+)",
        Pattern.CASE_INSENSITIVE);
    private static final Pattern PRODUCT_ID = Pattern.compile("[1-9][0-9]{12,18}");

    private ProductInquiry() {
    }

    public static OptionalLong productId(String content) {
        Matcher reference = REFERENCE.matcher(Normalizer.normalize(content, Normalizer.Form.NFKC));
        String found = null;
        while (reference.find()) {
            String value = reference.group(1);
            if (!PRODUCT_ID.matcher(value).matches() || found != null && !found.equals(value)) {
                return OptionalLong.empty();
            }
            found = value;
        }
        if (found == null) {
            return OptionalLong.empty();
        }
        try {
            return OptionalLong.of(Long.parseLong(found));
        } catch (NumberFormatException overflow) {
            return OptionalLong.empty();
        }
    }
}
