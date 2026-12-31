package com.commercefoundry.domainlayer.conversation.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ProductInquiryTest {

    private static final long PRODUCT = 9007199254740993L;

    @ParameterizedTest
    @ValueSource(strings = {
        "상품번호 9007199254740993 사이즈 알려주세요", "상품 번호: 9007199254740993은 품절인가요?", "상품번호#9007199254740993",
        "상품번호 ９００７１９９２５４７４０９９３ 옵션이 뭔가요", "What sizes does product id 9007199254740993 have?", "Product No. 9007199254740993, please",
        "PRODUCT NUMBER: 9007199254740993", "https://shop.example.invalid/ko/products/9007199254740993?color=1 이 상품 치수", "/products/9007199254740993/size-chart",
        "상품번호 9007199254740993 (/products/9007199254740993) 사이즈", "상품번호 9007199254740993, 주문번호 9007199254740994 사이즈"
    })
    void readsOneExplicitlyLabelledProduct(String content) {
        assertThat(ProductInquiry.productId(content)).hasValue(PRODUCT);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "이 상품 사이즈 알려주세요", "9007199254740993 사이즈", "주문번호 9007199254740993", "order number 9007199254740993", "byproduct id 9007199254740993",
        "상품번호 123456789012", "상품번호 0907199254740993", "상품번호 90071992547409931234", "상품번호 9223372036854775808",
        "상품번호 9007199254740993-1", "상품번호 9007199254740993.5", "상품번호 9007199254740993abc", "상품번호 -9007199254740993", "상품번호     9007199254740993",
        "상품번호 9007199254740993 와 상품번호 9007199254740994", "상품번호 9007199254740993 /products/9007199254740994",
        "상품번호 9007199254740993 /products/12", "products 9007199254740993", ""
    })
    void refusesAmbiguousOrMalformedReferences(String content) {
        assertThat(ProductInquiry.productId(content)).isEmpty();
    }

    @Test
    void hostileLongInputIsReadInLinearTime() {
        String longest = "상품번호 " + "1".repeat(1995);
        String repeated = "product no. ".repeat(166);
        String chained = "/products/" + "1-1.".repeat(490);
        Assertions.assertTimeout(Duration.ofSeconds(2), () -> {
            for (int i = 0; i < 200; i++) {
                assertThat(ProductInquiry.productId(longest)).isEmpty();
                assertThat(ProductInquiry.productId(repeated)).isEmpty();
                assertThat(ProductInquiry.productId(chained)).isEmpty();
            }
        });
    }
}
