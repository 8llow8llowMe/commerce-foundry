package com.commercefoundry.domainlayer.order.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.order.adapter.out.persistence.repository.custom.OrderSalesSummaryCustomRepository;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** 리포트용 주문 매출 집계 (#220) — decimal 합의 long 변환이 넘치면 부분 결과 없이 500 {@code ORDER_060} 이다. */
class OrderSalesSummaryQueryAdapterTest {

    private static final Instant FROM = Instant.parse("2026-11-01T00:00:00Z");
    private static final Instant TO = Instant.parse("2026-11-02T00:00:00Z");

    private final OrderSalesSummaryCustomRepository repository = mock(OrderSalesSummaryCustomRepository.class);
    private final OrderSalesSummaryQueryAdapter adapter = new OrderSalesSummaryQueryAdapter(repository);

    @Test
    void overflowBecomesInconsistent() {
        when(repository.findPaidOrderGroups(FROM, TO)).thenThrow(new ArithmeticException("Overflow"));
        when(repository.findProducts(FROM, TO, CurrencyCode.KRW, 1001)).thenThrow(new ArithmeticException("Overflow"));

        assertThatThrownBy(() -> adapter.findPaidOrderGroups(FROM, TO)).isInstanceOfSatisfying(OrderException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo(OrderErrorCode.SALES_SUMMARY_INCONSISTENT));
        assertThatThrownBy(() -> adapter.findProducts(FROM, TO, CurrencyCode.KRW, 1001)).isInstanceOfSatisfying(OrderException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo(OrderErrorCode.SALES_SUMMARY_INCONSISTENT));
    }
}
