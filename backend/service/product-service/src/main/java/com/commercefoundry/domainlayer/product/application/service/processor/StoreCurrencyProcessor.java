package com.commercefoundry.domainlayer.product.application.service.processor;

import com.commercefoundry.domainlayer.product.application.exception.ProductErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.ProductException;
import com.commercefoundry.global.properties.StoreProperties;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 고객이 고른 가격 통화(#20 C1)의 판정 한 곳. 허용 통화는 스토어 설정 {@code store.selectable-currencies} 이고 언어와 독립이다.
 * 상품 상세 Facade 가 상품을 읽기 전에 부른다. 목록 · 전시 · 룩(C2)도 같은 판정을 쓴다 — 쓰는 곳마다 따로 파싱하지 않는다.
 */
@Component
@RequiredArgsConstructor
public class StoreCurrencyProcessor {

    private final StoreProperties storeProperties;

    /**
     * 통화를 안 보냈으면(null) 빈 값 — 지금 응답 그대로다. 보냈으면 {@link CurrencyCode} 이름과 정확히 같고 선택 통화 목록에 있어야 한다.
     * 앞뒤 공백 · 소문자도 고치지 않는다 — 같은 통화를 여러 URL 로 받으면 캐시 키가 갈라진다.
     *
     * @throws ProductException {@link ProductErrorCode#CURRENCY_UNSUPPORTED} — 빈 값 · 소문자 · 모르는 통화 · 목록 밖 통화 · 목록이 비어 꺼진 기능
     */
    public Optional<CurrencyCode> select(String requested) {
        if (requested == null) {
            return Optional.empty();
        }
        return Optional.of(storeProperties.selectableCurrencies().stream()
            .filter(currency -> currency.name().equals(requested))
            .findFirst()
            .orElseThrow(() -> new ProductException(ProductErrorCode.CURRENCY_UNSUPPORTED)));
    }
}
