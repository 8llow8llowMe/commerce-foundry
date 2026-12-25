package com.commercefoundry.domainlayer.order.adapter.out.persistence;

import static com.commercefoundry.domainlayer.order.adapter.out.persistence.entity.QOrderEntity.orderEntity;
import static com.commercefoundry.domainlayer.order.adapter.out.persistence.entity.QOrderShippingAddressEntity.orderShippingAddressEntity;

import com.commercefoundry.domainlayer.order.application.command.SharedShippingAddressGroupQuery;
import com.commercefoundry.domainlayer.order.application.port.out.SharedShippingAddressGroupQueryPort;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import com.querydsl.core.types.Projections;
import com.querydsl.core.types.dsl.Expressions;
import com.querydsl.core.types.dsl.StringExpression;
import com.querydsl.jpa.impl.JPAQueryFactory;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

/**
 * 같은 배송지 묶음 집계 (#224) — 결제가 확인된 적 있는 주문을 배송지(국가 · 우편번호 · 기본 · 상세 주소 · 도시 · 주/도)로 묶어 서로 다른 회원 수를 센다.
 * 받는 분 이름 · 연락처 · 배송 메모는 비교하지 않는다.
 *
 * <p><b>개인정보</b> — 비교는 DB 안에서만 한다. select 는 집계 셋(대표 주문 아이디 · 회원 수 · 마지막 주문 시각)뿐이고 배송지 · 회원 아이디를 애플리케이션으로 올리지 않는다.
 * 커서는 반드시 having 이다 — where 에 넣으면 묶음에서 앞 주문이 빠져 대표 주문과 회원 수가 달라진다.
 * 그래서 keyset 쪽마다 범위 안 주문 전체를 다시 묶는다({@code api-design-guide.md} §1-5j 한계).
 */
@Repository
@RequiredArgsConstructor
public class SharedShippingAddressGroupQueryAdapter implements SharedShippingAddressGroupQueryPort {

    /** 결제가 확인된 적 있는 상태의 양의 목록. 결제 대기 · 만료와, 결제 여부를 가를 수 없는 취소 완료는 넣지 않는다 — 상태가 늘면 어느 쪽인지 정한다(계약 시험이 먼저 깨진다). */
    private static final List<OrderStatus> PAID_ONCE = List.of(OrderStatus.PAID, OrderStatus.MAKING, OrderStatus.PREPARING, OrderStatus.SHIPPING,
        OrderStatus.DELIVERED, OrderStatus.PURCHASE_CONFIRMED, OrderStatus.CANCEL_REQUESTED, OrderStatus.RETURN_REQUESTED, OrderStatus.RETURNED);

    private final JPAQueryFactory queryFactory;

    @Override
    public List<GroupQueryResult> findGroups(SharedShippingAddressGroupQuery query, int fetchLimit) {
        var address = orderShippingAddressEntity;
        var representativeOrderId = orderEntity.id.min();
        var memberCount = orderEntity.memberId.countDistinct();
        return queryFactory.select(Projections.constructor(GroupQueryResult.class, representativeOrderId, memberCount, orderEntity.createdAt.max()))
            .from(orderEntity)
            .join(address).on(address.orderId.eq(orderEntity.id))
            .where(orderEntity.status.in(PAID_ONCE),
                orderEntity.createdAt.goe(query.fromInclusive()), orderEntity.createdAt.lt(query.cutoffExclusive()))
            .groupBy(normalized(address.countryCode), normalized(address.postalCode), normalized(address.addressLine1),
                normalized(address.addressLine2), normalized(address.city), normalized(address.stateProvince))
            .having(memberCount.goe((long) query.minMembers()), representativeOrderId.gt(query.afterOrderId()))
            .orderBy(representativeOrderId.asc())
            .limit(fetchLimit)
            .fetch();
    }

    /** null 은 빈 문자열로, 대소문자와 공백은 무시한다. 도로명/지번 · 약어 같은 표기 차이는 풀지 않는다. */
    private static StringExpression normalized(StringExpression column) {
        return Expressions.stringTemplate("replace(lower(coalesce({0}, '')), ' ', '')", column);
    }
}
