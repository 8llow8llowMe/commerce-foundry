package com.commercefoundry.domainlayer.order.adapter.in.admin.dto.request;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.order.application.command.ClaimOrderSettlementCommand;
import com.commercefoundry.domainlayer.order.domain.model.ClaimOrderSettlementPolicy.Action;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import java.util.Arrays;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * 주문 정리 요청 (#695 PR-3) — 문자열로 받는 두 enum 값의 허용 정규식이 enum 값 전체 · 선언 순서와 같은지 고정한다. enum 에 값이 늘거나 이름이 바뀌면 여기서 깨진다
 * (정규식만 남아 새 값이 400 이 되거나, 없어진 값이 통과해 {@code valueOf} 가 500 이 되는 것을 막는다).
 */
class ClaimOrderSettlementRequestTest {

    @Test
    @DisplayName("expectedOrderStatus 허용 정규식은 OrderStatus 이름 전체를 선언 순서대로 | 로 이은 것이다")
    void orderStatusPatternMatchesEnum() {
        assertThat(ClaimOrderSettlementRequest.ORDER_STATUS_PATTERN)
            .isEqualTo(Arrays.stream(OrderStatus.values()).map(Enum::name).collect(Collectors.joining("|")));
    }

    @Test
    @DisplayName("expectedAction 허용 정규식은 ClaimOrderSettlementPolicy.Action 이름 전체를 선언 순서대로 | 로 이은 것이다")
    void actionPatternMatchesEnum() {
        assertThat(ClaimOrderSettlementRequest.ACTION_PATTERN).isEqualTo(Arrays.stream(Action.values()).map(Enum::name).collect(Collectors.joining("|")));
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(OrderStatus.class)
    @DisplayName("모든 주문 상태 이름이 정규식을 통과하고 toCommand 가 같은 enum 으로 옮긴다")
    void everyOrderStatusReachesCommand(OrderStatus status) {
        assertThat(status.name()).matches(ClaimOrderSettlementRequest.ORDER_STATUS_PATTERN);

        ClaimOrderSettlementCommand command = new ClaimOrderSettlementRequest(3L, status.name(), Action.KEEP_ORDER.name(), "확인").toCommand(1L);

        assertThat(command).isEqualTo(new ClaimOrderSettlementCommand(1L, 3L, status, Action.KEEP_ORDER, "확인"));
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Action.class)
    @DisplayName("모든 정리 방법 이름이 정규식을 통과하고 toCommand 가 같은 enum 으로 옮긴다")
    void everyActionReachesCommand(Action action) {
        assertThat(action.name()).matches(ClaimOrderSettlementRequest.ACTION_PATTERN);

        ClaimOrderSettlementCommand command = new ClaimOrderSettlementRequest(0L, OrderStatus.PAID.name(), action.name(), "확인").toCommand(7L);

        assertThat(command).isEqualTo(new ClaimOrderSettlementCommand(7L, 0L, OrderStatus.PAID, action, "확인"));
    }
}
