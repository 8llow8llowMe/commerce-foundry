package com.commercefoundry.domainlayer.order.adapter.out.persistence;

import com.commercefoundry.domainlayer.order.adapter.out.persistence.entity.OrderEntity;
import com.commercefoundry.domainlayer.order.adapter.out.persistence.entity.OrderItemCustomOptionEntity;
import com.commercefoundry.domainlayer.order.adapter.out.persistence.entity.OrderItemEntity;
import com.commercefoundry.domainlayer.order.adapter.out.persistence.entity.OrderShippingAddressEntity;
import com.commercefoundry.domainlayer.order.adapter.out.persistence.repository.OrderItemCustomOptionRepository;
import com.commercefoundry.domainlayer.order.adapter.out.persistence.repository.OrderItemRepository;
import com.commercefoundry.domainlayer.order.adapter.out.persistence.repository.OrderRepository;
import com.commercefoundry.domainlayer.order.adapter.out.persistence.repository.OrderShippingAddressRepository;
import com.commercefoundry.domainlayer.order.adapter.out.persistence.repository.OrderStatusHistoryRepository;
import com.commercefoundry.domainlayer.order.application.exception.OrderSaveException;
import com.commercefoundry.domainlayer.order.application.mapper.OrderMapper;
import com.commercefoundry.domainlayer.order.application.port.out.OrderRepositoryPort;
import com.commercefoundry.domainlayer.order.application.port.out.query.OrderAdminSummaryQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.OrderConfirmationCandidateQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.OrderExpiryCandidateQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.OrderMemberSummaryQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.OrderStatusHistoryQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.PendingProductQuantityQueryResult;
import com.commercefoundry.domainlayer.order.domain.model.Order;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatusHistory;
import com.commercefoundry.domainlayer.order.domain.model.StatusChangedBy;
import com.commercefoundry.persistence.util.ConstraintViolations;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import jakarta.persistence.PersistenceException;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Slice;
import org.springframework.data.domain.SliceImpl;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Component
@RequiredArgsConstructor
public class OrderRepositoryAdapter implements OrderRepositoryPort {

    /** {@code orders} 의 기본 키 — PostgreSQL 이 붙이는 이름이다(이름을 지정할 수 없다). */
    static final String ORDER_ID_CONSTRAINT = "orders_pkey";

    private final OrderRepository orderRepository;
    private final OrderShippingAddressRepository orderShippingAddressRepository;
    private final OrderItemRepository orderItemRepository;
    private final OrderItemCustomOptionRepository orderItemCustomOptionRepository;
    private final OrderStatusHistoryRepository orderStatusHistoryRepository;
    private final OrderMapper orderMapper;
    private final SnowflakeIdGenerator snowflakeIdGenerator;
    private final EntityManager entityManager;

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Order> findByIdAndMemberIdForUpdate(long orderId, long memberId) {
        return findOwnedForUpdate(orderId, memberId, Map.of("jakarta.persistence.lock.timeout", 0));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Order> findByIdAndMemberIdForConfirmation(long orderId, long memberId) {
        return findOwnedForUpdate(orderId, memberId, Map.of());
    }

    private Optional<Order> findOwnedForUpdate(long orderId, long memberId, Map<String, Object> hints) {
        return orderRepository.findOwnedId(orderId, memberId).flatMap(id -> {
            OrderEntity entity = entityManager.getReference(OrderEntity.class, id);
            entityManager.refresh(entity, LockModeType.PESSIMISTIC_WRITE, hints);
            return entity.getMemberId() == memberId ? Optional.of(toDomain(entity)) : Optional.empty();
        });
    }

    /** {@link #findByIdAndMemberIdForUpdate} 와 같은 방식이다 — 엔티티를 미리 적재하지 않고(존재만 본다) refresh 로 최신 행을 NOWAIT 잠근다. */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Order> findByIdForUpdate(long orderId) {
        if (!orderRepository.existsById(orderId)) {
            return Optional.empty();
        }
        OrderEntity entity = entityManager.getReference(OrderEntity.class, orderId);
        entityManager.refresh(entity, LockModeType.PESSIMISTIC_WRITE, Map.of("jakarta.persistence.lock.timeout", 0));
        return Optional.of(toDomain(entity));
    }

    /**
     * 주문 행을 {@code saveAndFlush} 로 바로 넣고(버전 null → persist) 그 자리에서 제약 위반을 가른다 — 커밋 때 터지면 Facade 밖에서 나 바꿀 자리가 없다
     * ({@code coding-conventions.md} §9-1). 배송지 · 항목 · 입력 · 이력은 {@code Persistable} 이라 SELECT 없이 넣고(배치 insert) 마지막에 flush 한다.
     *
     * <ul>
     *   <li>주문 PK 위반 — 같은 주문 아이디로 다른 시도가 이미 저장했다 → {@link OrderSaveException.Reason#ALREADY_SAVED}(보상 해제가 없으므로 같은 주문을 재생하면 된다).
     *       같은 아이디의 이중 저장은 같은 재고 선점도 가리키지만, PostgreSQL 은 PK 인덱스를 먼저 만들고 INSERT 때 그 순서로 검사해 PK 위반으로 나온다</li>
     *   <li>그 밖의 DB 거절 — {@link OrderSaveException.Reason#REJECTED}. 다른 주문 아이디가 같은 재고 선점을 가리킨 경우({@code uk_orders_stock_reservation_id})도
     *       여기다 — 재생할 주문이 아니라 데이터 이상이다. check 위반은 금액 · 스냅숏 조립 버그다</li>
     * </ul>
     *
     * <p>원인 예외는 싣지 않는다 — 제약 위반 · 배치 실패 메시지에 행 값(배송지 · 맞춤 입력)이 들어 있다. 로그에는 주문 아이디 · 예외 타입만 남긴다.
     * 호출 Processor의 트랜잭션을 필수로 요구하여 뒤쪽 스냅숏 · 이력 저장 실패도 주문과 함께 롤백한다.
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Order insert(Order order, OrderStatusHistory history) {
        if (!order.isNew() || order.createdAt() != null || order.status() != OrderStatus.PENDING_PAYMENT
            || history.orderId() != order.id() || history.fromStatus() != null || history.toStatus() != OrderStatus.PENDING_PAYMENT
            || history.changedByType() != StatusChangedBy.CUSTOMER || !Long.valueOf(order.memberId()).equals(history.changedById())) {
            throw new IllegalArgumentException("New order and creation history must match");
        }
        OrderEntity saved;
        List<OrderItemEntity> items = orderMapper.toItemEntities(order);
        List<OrderItemCustomOptionEntity> options = orderMapper.toCustomOptionEntities(order, snowflakeIdGenerator::generateId);
        OrderShippingAddressEntity address = orderMapper.toShippingAddressEntity(order);
        try {
            saved = orderRepository.saveAndFlush(orderMapper.toEntity(order));
            orderShippingAddressRepository.save(address);
            orderItemRepository.saveAll(items);
            orderItemCustomOptionRepository.saveAll(options);
            orderStatusHistoryRepository.save(orderMapper.toEntity(history));
            orderRepository.flush();
        } catch (DataAccessException | PersistenceException exception) {
            String causeType = exception.getClass().getSimpleName();
            if (ConstraintViolations.violates(exception, ORDER_ID_CONSTRAINT)) {
                log.info("order already saved by another attempt. orderId={}", order.id());
                throw new OrderSaveException(OrderSaveException.Reason.ALREADY_SAVED, causeType);
            }
            log.error("order save rejected. orderId={}, type={}", order.id(), causeType);
            throw new OrderSaveException(OrderSaveException.Reason.REJECTED, causeType);
        }
        return orderMapper.toDomain(saved, address, items, options.stream().collect(Collectors.groupingBy(OrderItemCustomOptionEntity::getOrderItemId)));
    }

    /** 주문 1번 + 배송지 1번 + 항목 1번 + 입력 1번 (모두 주문 아이디 하나로). */
    @Override
    public Optional<Order> findByIdAndMemberId(long orderId, long memberId) {
        return orderRepository.findByIdAndMemberId(orderId, memberId).map(this::toDomain);
    }

    @Override
    public Optional<Order> findById(long orderId) {
        return orderRepository.findById(orderId).map(this::toDomain);
    }

    private Order toDomain(OrderEntity entity) {
        OrderShippingAddressEntity address = orderShippingAddressRepository.findById(entity.getId())
            .orElseThrow(() -> new IllegalStateException("주문의 배송지가 없습니다: orderId=" + entity.getId()));
        List<OrderItemEntity> items = orderItemRepository.findAllByOrderIdOrderByLineNoAsc(entity.getId());
        Map<Long, List<OrderItemCustomOptionEntity>> options = orderItemCustomOptionRepository.findAllByOrderIdOrderByOrderItemIdAscDisplayOrderAsc(entity.getId())
            .stream().collect(Collectors.groupingBy(OrderItemCustomOptionEntity::getOrderItemId));
        return orderMapper.toDomain(entity, address, items, options);
    }

    /**
     * 짧은 읽기 트랜잭션 하나 (#436). 부른 쪽({@code OrderProcessor#heldQuantitiesByProduct})은 진행 중 기록 수량(REQUIRES_NEW 읽기) → 이 합계를 순서대로 읽어
     * 트랜잭션을 걸지 않는다 — 걸면 기록 어댑터가 커넥션을 하나 더 잡는다. 선언 쿼리 메서드는 Spring Data 가 트랜잭션을 붙이지 않으므로 여기서 건다
     * ({@code architecture-guide.md} §3 예외).
     */
    @Override
    @Transactional(readOnly = true, timeout = 5)
    public List<PendingProductQuantityQueryResult> sumPendingQuantitiesByProduct(long memberId, Collection<Long> productIds) {
        if (productIds.isEmpty()) {
            return List.of();
        }
        return orderRepository.sumQuantityByProduct(memberId, OrderStatus.PENDING_PAYMENT, productIds);
    }

    /** 배송 완료 시각의 키셋 첫 배치. null 배송 완료 시각은 비교식에서 제외되고, null 유예 기한은 기본 기한만 본다(#722). */
    @Override
    public List<OrderConfirmationCandidateQueryResult> findDueForConfirmation(Instant now, Instant cutoff, int limit) {
        return orderRepository.findConfirmationDue(OrderStatus.DELIVERED, now, cutoff, Limit.of(limit));
    }

    @Override
    public List<OrderConfirmationCandidateQueryResult> findDueForConfirmationAfter(Instant now, Instant cutoff, Instant afterDeliveredAt, long afterOrderId, int limit) {
        return orderRepository.findConfirmationDueAfter(OrderStatus.DELIVERED, now, cutoff, afterDeliveredAt, afterOrderId, Limit.of(limit));
    }

    @Override
    public List<OrderExpiryCandidateQueryResult> findDueForExpiry(Instant now, int limit) {
        return orderRepository.findDue(OrderStatus.PENDING_PAYMENT, now, Limit.of(limit));
    }

    @Override
    public List<OrderExpiryCandidateQueryResult> findDueForExpiryAfter(Instant now, Instant afterDueAt, long afterOrderId, int limit) {
        return orderRepository.findDueAfter(OrderStatus.PENDING_PAYMENT, now, afterDueAt, afterOrderId, Limit.of(limit));
    }

    /**
     * 주문 헤더만 merge 하고 바로 flush 한 뒤 이력을 넣는다. 배송지 · 항목 · 입력 스냅숏은 바뀌지 않으므로 다시 저장하지 않는다.
     *
     * <p>동시성 보호는 merge 의 {@code UPDATE ... where id = ? and version = ?} 다 — 읽은 뒤 결제 완료 · 다른 인스턴스의 만료가 먼저 커밋했으면 0 행이라
     * (영속성 컨텍스트에 더 새 버전이 있으면 merge 가 먼저) {@code OptimisticLockingFailureException} 을 던지고, 이 트랜잭션(이력 · outbox 포함)이 롤백된다.
     * 같은 트랜잭션에서 다시 읽어 버전을 견주지 않는다 — Processor 가 읽은 엔티티가 1차 캐시에 있어 늘 같은 값이 나온다.
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void saveExpiry(Order expired, OrderStatusHistory history) {
        if (expired.isNew() || expired.status() != OrderStatus.EXPIRED || history.orderId() != expired.id()
            || history.fromStatus() != OrderStatus.PENDING_PAYMENT || history.toStatus() != OrderStatus.EXPIRED
            || history.changedByType() != StatusChangedBy.SYSTEM || !"PAYMENT_TIMEOUT".equals(history.reason())) {
            throw new IllegalArgumentException("만료 저장은 결제 대기 → 만료(SYSTEM, PAYMENT_TIMEOUT) 이력과 그 주문이어야 합니다: orderId=" + expired.id() + ", historyOrderId=" + history.orderId());
        }
        orderRepository.saveAndFlush(orderMapper.toEntity(expired));
        orderStatusHistoryRepository.save(orderMapper.toEntity(history));
        orderStatusHistoryRepository.flush();
    }

    /** {@link #saveExpiry} 와 같은 방식(헤더 merge · 버전 비교 → 이력)이다. 어떤 전이를 해도 되는지는 호출 Processor 가 거른다. */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void saveStatusChange(Order changed, OrderStatusHistory history) {
        if (changed.isNew() || history.orderId() != changed.id() || history.toStatus() != changed.status() || history.fromStatus() == null
            || history.fromStatus() == history.toStatus()) {
            throw new IllegalArgumentException("상태 변경 저장은 같은 주문의 이전 → 새 상태 이력이어야 합니다: orderId=" + changed.id() + ", historyOrderId=" + history.orderId());
        }
        orderRepository.saveAndFlush(orderMapper.toEntity(changed));
        orderStatusHistoryRepository.save(orderMapper.toEntity(history));
        orderStatusHistoryRepository.flush();
    }

    /**
     * 주문 한 페이지(주문 시각 인덱스 범위 — {@code idx_orders_created_at_id} · {@code idx_orders_status_created_at_id}) + 그 페이지 주문의 항목 1번 · 배송지 1번. 상태가 없으면 상태 조건 없는 쿼리다
     * — null 일 수 있는 파라미터를 한 쿼리에 두지 않는다({@link OrderRepository} 주석).
     */
    @Override
    public Page<OrderAdminSummaryQueryResult> findAdminSummaryPage(OrderStatus status, Instant from, Instant to, int page, int size) {
        PageRequest pageable = PageRequest.of(page, size);
        Page<OrderEntity> orders = status == null
            ? orderRepository.findAllByCreatedAtGreaterThanEqualAndCreatedAtLessThanOrderByCreatedAtDescIdDesc(from, to, pageable)
            : orderRepository.findAllByStatusAndCreatedAtGreaterThanEqualAndCreatedAtLessThanOrderByCreatedAtDescIdDesc(status, from, to, pageable);
        if (orders.isEmpty()) {
            // 범위 밖 페이지도 전체 건수는 그대로 알린다 — 빈 IN 쿼리는 부르지 않는다
            return new PageImpl<>(List.of(), pageable, orders.getTotalElements());
        }
        List<Long> orderIds = orders.stream().map(OrderEntity::getId).toList();
        Map<Long, List<OrderItemEntity>> items = orderItemRepository.findAllByOrderIdInOrderByOrderIdAscLineNoAsc(orderIds).stream()
            .collect(Collectors.groupingBy(OrderItemEntity::getOrderId));
        Map<Long, String> recipients = orderShippingAddressRepository.findAllById(orderIds).stream()
            .collect(Collectors.toMap(OrderShippingAddressEntity::getOrderId, OrderShippingAddressEntity::getRecipientName));
        return orders.map(order -> {
            List<OrderItemEntity> lines = items.getOrDefault(order.getId(), List.of());
            return new OrderAdminSummaryQueryResult(
                order.getId(), order.getMemberId(), order.getStatus(), order.getTotalAmount(), order.getTotalCurrency(),
                lines.isEmpty() ? null : lines.getFirst().getProductName(), lines.size(), recipients.get(order.getId()),
                order.getCreatedAt(), order.getPaymentDueAt()
            );
        });
    }

    @Override
    public List<OrderStatusHistoryQueryResult> findHistories(long orderId) {
        return orderStatusHistoryRepository.findAllByOrderIdOrderByIdAsc(orderId).stream()
            .map(history -> new OrderStatusHistoryQueryResult(
                history.getFromStatus(), history.getToStatus(), history.getChangedByType(), history.getChangedById(), history.getReason(), history.getCreatedAt()))
            .toList();
    }

    /** 주문 한 조각(회원 아이디 인덱스) + 그 조각 주문의 항목 1번. 비면 IN 쿼리를 부르지 않는다. */
    @Override
    public Slice<OrderMemberSummaryQueryResult> findMemberSummarySlice(long memberId, int page, int size) {
        PageRequest pageable = PageRequest.of(page, size);
        Slice<OrderEntity> orders = orderRepository.findSliceByMemberIdOrderByIdDesc(memberId, pageable);
        if (orders.isEmpty()) {
            return new SliceImpl<>(List.of(), pageable, false);
        }
        Map<Long, List<OrderItemEntity>> items = orderItemRepository.findAllByOrderIdInOrderByOrderIdAscLineNoAsc(orders.map(OrderEntity::getId).toList())
            .stream().collect(Collectors.groupingBy(OrderItemEntity::getOrderId));
        return orders.map(order -> {
            List<OrderItemEntity> lines = items.getOrDefault(order.getId(), List.of());
            return new OrderMemberSummaryQueryResult(order.getId(), order.getStatus(), order.getTotalAmount(), order.getTotalCurrency(),
                lines.isEmpty() ? null : lines.getFirst().getProductName(), lines.size(), order.getCreatedAt(), order.getPaymentDueAt());
        });
    }

    /** {@link #saveExpiry} 와 같은 방식 — 헤더 merge(버전 비교) · flush 뒤 이력. 결제 전 고객 취소만 받는다. */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void saveCustomerCancel(Order canceled, OrderStatusHistory history) {
        if (canceled.isNew() || canceled.status() != OrderStatus.CANCELED || history.orderId() != canceled.id()
            || history.fromStatus() != OrderStatus.PENDING_PAYMENT || history.toStatus() != OrderStatus.CANCELED
            || history.changedByType() != StatusChangedBy.CUSTOMER || !Long.valueOf(canceled.memberId()).equals(history.changedById())) {
            throw new IllegalArgumentException("결제 전 취소 저장은 결제 대기 → 취소 완료(그 주문의 고객) 이력과 그 주문이어야 합니다: orderId=" + canceled.id()
                + ", historyOrderId=" + history.orderId());
        }
        orderRepository.saveAndFlush(orderMapper.toEntity(canceled));
        orderStatusHistoryRepository.save(orderMapper.toEntity(history));
        orderStatusHistoryRepository.flush();
    }
}
