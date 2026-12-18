package com.commercefoundry.domainlayer.product.application.service.processor;

import static com.commercefoundry.shared.commerce.CurrencyCode.KRW;
import static com.commercefoundry.shared.commerce.CurrencyCode.USD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.product.application.exception.ProductErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.ProductException;
import com.commercefoundry.global.properties.StoreProperties;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** #20 C1 고객 선택 통화 판정. HTTP 봉투(400 PRODUCT_009)는 {@code ProductWebControllerTest} 가 본다. */
class StoreCurrencyProcessorTest {

    private final StoreCurrencyProcessor processor = new StoreCurrencyProcessor(new StoreProperties(null, List.of(KRW, USD)));

    @Test
    @DisplayName("null 은 통화 미지정(빈 값)이고, 목록에 있는 이름과 정확히 같으면 그 통화다")
    void selects() {
        assertThat(processor.select(null)).isEmpty();
        assertThat(processor.select("USD")).contains(USD);
        assertThat(processor.select("KRW")).contains(KRW);
    }

    @ParameterizedTest(name = "\"{0}\"")
    @ValueSource(strings = {"", " ", "usd", "Usd", " USD", "USD ", "EUR", "USD,KRW"})
    @DisplayName("빈 값 · 공백 · 대소문자 · 앞뒤 공백 · 모르는 통화 · 여러 값은 PRODUCT_009 다 — 고쳐 받지 않는다")
    void rejectsAnythingButTheExactName(String requested) {
        assertUnsupported(processor, requested);
    }

    @Test
    @DisplayName("목록 밖 통화와, 목록이 비어 꺼진 기능은 PRODUCT_009 다")
    void rejectsOutsideTheList() {
        assertUnsupported(new StoreCurrencyProcessor(new StoreProperties(null, List.of(KRW))), "USD");
        assertUnsupported(new StoreCurrencyProcessor(new StoreProperties(null)), "KRW");
        assertThat(new StoreCurrencyProcessor(new StoreProperties(null)).select(null)).as("꺼져도 미지정은 그대로").isEmpty();
    }

    private static void assertUnsupported(StoreCurrencyProcessor target, String requested) {
        assertThatThrownBy(() -> target.select(requested)).isInstanceOf(ProductException.class)
            .extracting(error -> ((ProductException) error).getErrorCode()).isEqualTo(ProductErrorCode.CURRENCY_UNSUPPORTED);
    }
}
