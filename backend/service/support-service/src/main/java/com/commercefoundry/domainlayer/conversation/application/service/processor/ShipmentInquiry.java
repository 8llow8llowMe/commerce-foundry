package com.commercefoundry.domainlayer.conversation.application.service.processor;

import java.text.Normalizer;
import java.util.OptionalLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 주문 번호 하나를 명시한 배송 조회만 허용한다. 임의 문장, 숫자 여러 개, 모델 출력은 조회 입력이 아니다. */
public final class ShipmentInquiry {
    private static final Pattern COMMAND = Pattern.compile(
        "(?:배송[ \\t]+조회[ \\t]+주문번호|track[ \\t]+order):?[ \\t]+([1-9][0-9]{12,18})[.!?]?",
        Pattern.CASE_INSENSITIVE);

    private ShipmentInquiry() {
    }

    public static OptionalLong orderId(String content) {
        Matcher request = COMMAND.matcher(Normalizer.normalize(content, Normalizer.Form.NFKC).strip());
        if (!request.matches()) {
            return OptionalLong.empty();
        }
        try {
            return OptionalLong.of(Long.parseLong(request.group(1)));
        } catch (NumberFormatException overflow) {
            return OptionalLong.empty();
        }
    }
}
