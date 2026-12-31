package com.commercefoundry.domainlayer.conversation.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** 번호는 모두 합성 값이다. A = 90071992547409931(17자리), B = 90071992547409942. */
class ProductInquiryTest {

    private static final long PRODUCT = 90071992547409931L;

    @ParameterizedTest
    @ValueSource(strings = {
        "상품번호 90071992547409931 사이즈 알려주세요", "상품 번호: 90071992547409931은 품절인가요?", "상품번호#90071992547409931",
        "상품번호는 90071992547409931 입니다. 옵션이 뭔가요?", "상품 번호는 90071992547409931", "상품번호은 90071992547409931", "상품번호는: 90071992547409931",
        "상품번호 ９００７１９９２５４７４０９９３１ 옵션이 뭔가요", "What sizes does product id 90071992547409931 have?",
        "Product No. 90071992547409931, please", "PRODUCT NUMBER: 90071992547409931",
        "https://shop.example.invalid/ko/products/90071992547409931?color=1 이 상품 치수", "/products/90071992547409931/size-chart",
        "상품번호 90071992547409931 (/products/90071992547409931) 사이즈", "상품번호 90071992547409931, 90071992547409931 맞죠?",
        "상품번호 90071992547409931, 주문번호 9007199254740994 사이즈", "주문번호는 90071992547409942 이고 상품번호는 90071992547409931",
        "order number 90071992547409942, product id 90071992547409931", "상품번호 90071992547409931 100cm 2026-12-31 010-0000-0000"
    })
    void readsOneExplicitlyLabelledProduct(String content) {
        assertThat(ProductInquiry.productId(content)).hasValue(PRODUCT);
    }

    @Test
    void readsNineteenDigitsWithinTheIdentifierRange() {
        assertThat(ProductInquiry.productId("상품번호 9223372036854775807")).hasValue(Long.MAX_VALUE);
        assertThat(ProductInquiry.productId("상품번호 9223372036854775808")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "이 상품 사이즈 알려주세요", "90071992547409931 사이즈", "주문번호 90071992547409931", "order number 90071992547409931", "byproduct id 90071992547409931",
        // 앞에 한글이 붙은 말은 다른 번호의 이름표다
        "주문상품번호 90071992547409931", "이전상품 번호는 90071992547409931",
        "상품번호 090071992547409931", "상품번호 90071992547409931234", "상품번호 90071992547409931-1", "상품번호 90071992547409931.5",
        "상품번호 90071992547409931abc", "상품번호 -90071992547409931", "상품번호     90071992547409931", "products 90071992547409931", ""
    })
    void refusesUnlabelledOrMalformedReferences(String content) {
        assertThat(ProductInquiry.productId(content)).isEmpty();
    }

    /** 주민등록번호 13자리 · 카드번호 16자리와 같은 자릿수는 이름표가 붙어도 상품으로 보지 않는다. */
    @ParameterizedTest
    @ValueSource(strings = {
        "상품번호 9001011234567", "상품번호 123456789012345", "상품번호 4111111111111111", "product id 4012888888881881", "/products/9007199254740993",
        "상품번호 90071992547409931 카드 4111111111111111", "상품번호 90071992547409931 주민번호 9001011234567"
    })
    void refusesNumbersAsShortAsCardOrResidentNumbers(String content) {
        assertThat(ProductInquiry.productId(content)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "상품번호 90071992547409931, 90071992547409942 비교", "상품번호 90071992547409931,90071992547409942", "상품번호 90071992547409931와 90071992547409942",
        "product id 90071992547409931 and 90071992547409942", "상품번호 90071992547409931/90071992547409942",
        "상품번호 90071992547409931 말고 상품 번호는 90071992547409942", "상품번호 90071992547409931 와 상품번호 90071992547409942",
        "90071992547409942 말고 상품번호 90071992547409931", "상품번호 90071992547409931 /products/90071992547409942", "상품번호 90071992547409931 /products/12",
        "주문번호 9007199254740994, 9007199254740995 상품번호 90071992547409931", "상품번호 90071992547409931 SKU9007199254740994123456"
    })
    void refusesTextThatMayPointAtAnotherProduct(String content) {
        assertThat(ProductInquiry.productId(content)).isEmpty();
    }

    @Test
    void hostileLongInputIsReadInLinearTime() {
        String product = "상품번호 " + PRODUCT + " ";
        String[] hostile = {
            "상품번호 " + "1".repeat(1995), "product no. ".repeat(166), "/products/" + "1-1.".repeat(490), product + "1".repeat(1970),
            product + "주문번호 ".repeat(390), product + "주문번호: ".repeat(330) + "1".repeat(12), product + "123456789012 ".repeat(150), "상품번호는".repeat(400)
        };
        Assertions.assertTimeout(Duration.ofSeconds(2), () -> {
            for (int i = 0; i < 200; i++) {
                for (String content : hostile) {
                    ProductInquiry.productId(content);
                }
            }
        });
    }
}
