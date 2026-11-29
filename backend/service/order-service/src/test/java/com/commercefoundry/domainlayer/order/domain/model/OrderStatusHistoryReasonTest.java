package com.commercefoundry.domainlayer.order.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.common.dto.metadata.CodeNameDescribable;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** 상태 이력 사유 코드 → 업무 문구 (#883). 어드민에 영문 코드가 보이지 않게 이력에 남는 코드마다 문구가 있어야 한다. */
class OrderStatusHistoryReasonTest {

    /** {@link OrderStatusHistory} 의 팩터리 · 처리기가 문자열로 남기는 코드 — 상수로 뽑히지 않은 것까지 함께 본다. */
    private static final List<String> LITERAL_CODES = List.of("PAYMENT_TIMEOUT", "AUTO_PURCHASE_CONFIRMATION", "CUSTOMER_PURCHASE_CONFIRMATION",
        "CUSTOMER_RETURN_REQUESTED");

    @Test
    @DisplayName("이력에 남는 시스템 · 연동 · 고객 사유 코드는 모두 업무 문구가 있다 — 상수를 더하면 여기서 걸린다")
    void everyRecordedCodeHasBusinessWording() throws IllegalAccessException {
        List<String> codes = new ArrayList<>(LITERAL_CODES);
        for (Field field : OrderStatusHistory.class.getDeclaredFields()) {
            int modifiers = field.getModifiers();
            if (Modifier.isStatic(modifiers) && Modifier.isPublic(modifiers) && field.getType() == String.class) {
                codes.add((String) field.get(null));
            }
        }
        assertThat(codes).hasSizeGreaterThan(LITERAL_CODES.size());
        for (String code : codes) {
            for (StatusChangedBy changedBy : List.of(StatusChangedBy.SYSTEM, StatusChangedBy.SERVICE, StatusChangedBy.CUSTOMER)) {
                assertThat(OrderStatusHistoryReason.describe(changedBy, code)).as("%s · %s", changedBy, code).isPresent();
            }
        }
    }

    @Test
    @DisplayName("결제 기한 만료는 '결제 기한 지남' 이다")
    void paymentTimeout() {
        assertThat(OrderStatusHistoryReason.describe(StatusChangedBy.SYSTEM, "PAYMENT_TIMEOUT")).get()
            .extracting(CodeNameDescribable::toMetadata)
            .satisfies(metadata -> {
                assertThat(metadata.code()).isEqualTo("PAYMENT_TIMEOUT");
                assertThat(metadata.name()).isEqualTo("결제 기한 지남");
            });
    }

    @ParameterizedTest
    @EnumSource(OrderCancelReason.class)
    @DisplayName("고객 취소 사유 코드는 취소 사유 이름으로 찾는다")
    void customerCancelReason(OrderCancelReason reason) {
        assertThat(OrderStatusHistoryReason.describe(StatusChangedBy.CUSTOMER, reason.name())).get()
            .extracting(describable -> describable.toMetadata().name()).isEqualTo(reason.getDisplayName());
    }

    @Test
    @DisplayName("운영자가 적은 사유는 코드와 같은 글자여도 자유 입력이라 찾지 않는다 · 사유 없음 · 모르는 코드는 빈 값이다")
    void adminFreeTextNullAndUnknownAreNotDescribed() {
        assertThat(OrderStatusHistoryReason.describe(StatusChangedBy.ADMIN, "PAYMENT_TIMEOUT")).isEmpty();
        assertThat(OrderStatusHistoryReason.describe(StatusChangedBy.ADMIN, "OTHER")).isEmpty();
        assertThat(OrderStatusHistoryReason.describe(StatusChangedBy.SYSTEM, null)).isEmpty();
        assertThat(OrderStatusHistoryReason.describe(StatusChangedBy.SERVICE, "포장 시작")).isEmpty();
    }

    @Test
    @DisplayName("문구는 비어 있지 않고 영문 대문자 코드를 그대로 쓰지 않는다")
    void wordingIsBusinessLanguage() {
        assertThat(Arrays.stream(OrderStatusHistoryReason.values())).allSatisfy(value -> {
            assertThat(value.getDisplayName()).isNotBlank().doesNotContainPattern("[A-Z_]{3,}");
            assertThat(value.getDescription()).isNotBlank().doesNotContainPattern("[A-Z_]{3,}");
        });
    }
}
