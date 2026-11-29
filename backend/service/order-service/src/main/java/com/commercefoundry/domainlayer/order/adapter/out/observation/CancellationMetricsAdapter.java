package com.commercefoundry.domainlayer.order.adapter.out.observation;

import com.commercefoundry.domainlayer.order.application.port.out.CancellationMetricsPort;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * 결제 후 취소 관측 지표의 Micrometer 구현 (#684). 태그는 취소 범위 하나뿐이다({@code partial} · {@code full}) — 주문 · 클레임 아이디 · 금액을 태그로 두지 않는다
 * (카디널리티 · 노출). 아이디는 같은 사건의 ERROR 로그에 있다. MeterRegistry 가 없는 컨텍스트(슬라이스 시험)에서는 아무것도 하지 않고, 지표 실패는 삼킨다.
 */
@Component
public class CancellationMetricsAdapter implements CancellationMetricsPort {

    /** 환불은 확정됐는데 주문을 정리하지 못한 취소 건수 — 0 이 아니면 운영자 수습(#695) 대상이다. */
    public static final String UNSETTLED = "commerce.order.cancellation.unsettled.total";
    public static final String SCOPE_TAG = "scope";

    private final ObjectProvider<MeterRegistry> registries;

    public CancellationMetricsAdapter(ObjectProvider<MeterRegistry> registries) {
        this.registries = registries;
    }

    @Override
    public void recordUnsettledCancellation(boolean partial) {
        try {
            registries.ifAvailable(registry -> Counter.builder(UNSETTLED)
                .description("환불은 확정됐지만 주문을 정리하지 못해 취소 요청에 갇힌 결제 후 취소 건수(ORDER_STATUS_UNEXPECTED)")
                .tag(SCOPE_TAG, partial ? "partial" : "full")
                .register(registry)
                .increment());
        } catch (RuntimeException ignored) {
            // 관측 실패가 환불 · 정리 결과를 바꾸지 않는다. 아이디는 파이프라인의 ERROR 로그에 남아 있다
        }
    }
}
