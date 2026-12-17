package com.commercefoundry.domainlayer.order.domain.model;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.stream.Stream;

/**
 * 주문 — 불변 값이다. 상태는 아래 도메인 메서드로만 바꾸고(새 값을 돌려준다), 표 밖 전이는 {@link OrderStatusTransitionException} 이다
 * ({@code order-flow-guide.md} §1-1). {@code setStatus} 를 두지 않는다. 고객에게 보이는 주문 식별자는 주문 아이디(Snowflake 문자열) 하나다.
 *
 * <p>항목 · 금액 · 배송비는 주문서({@link OrderQuote}) 그대로 스냅숏한다 — 미리보기와 같은 계산으로 만든 값이고, 생성 뒤 바뀌지 않는다.
 * 읽어 올 때도 {@link OrderQuote} 로 다시 조립해 금액 불변식(상품 합계 · 총액 · 배송비 산식 · 범위)을 다시 본다.
 *
 * @param quote 주문 시점 주문서 — 줄 순서가 항목의 줄 번호(1부터) 순서다
 * @param itemIds 항목 아이디 — {@code quote.lines()} 와 같은 순서 · 같은 개수
 * @param stockReservationId product-service 재고 선점 아이디 — 만료 뒤 재선점(#14)하면 바뀐다
 * @param paymentDueAt 결제 기한 — 재고 선점 만료 시각을 DB 정밀도(마이크로초)로 자른 값이다
 * @param shippedAt 출고 시각 — {@link #ship(Instant)} 가 채운다(#18). 출고 전이면 null
 * @param deliveredAt 배송 완료 시각 — {@link #deliver(Instant)} 가 채운다(#18). 자동 구매 확정의 기준이다. 배송 완료 전이면 null.
 *     두 칸이 생기기 전에 배송 중 · 배송 완료가 된 주문은 배포 전 운영 SQL(PR 본문)로 상태 이력 시각을 채운다 — 채우지 못한 행은 null 로 남을 수 있어
 *     상태와 묶는 check 를 두지 않는다 ({@code order-flow-guide.md} §1-1)
 * @param createdAt 저장된 시각(읽기 전용). 저장 전이면 null. 주문 응답(생성 · 재생)이 접수 시각을 보여 주려고 들고 다닌다 — 쓰기({@code OrderMapper#toEntity})는
 *     이 값을 싣지 않는다. 감사({@code BaseEntity})가 채우고 {@code updatable = false} 라 merge 가 덮지 않으므로, 쓰기 쪽에서 들고 다니지 않는다는
 *     {@code coding-conventions.md} §9-1 의 규칙과 어긋나지 않는다
 * @param version 낙관적 락 버전. 저장 전이면 null
 * @param autoConfirmDueAt 자동 구매 확정 기한 (#722) — 반품 정리로 배송 완료에 돌아올 때만 {@link #settleReturn} 이 {@link ReturnReapplyGrace} 로 채운다.
 *     <b>배송 완료(DELIVERED)일 때만 뜻이 있다</b> — 자동 구매 확정만 읽고, 다른 상태로 옮겨도 지우지 않아 마지막 값이 남는다(다시 반품 요청 → 정리면 새로 계산한다).
 *     null 이면 기본 기한(배송 완료 시각 + 기본 기간)만 본다. 배송 완료 때 채우지 않고, 칸이 생기기 전의 행도 null 이다(소급 없음).
 *     기본 기한을 앞당기지 않고 늦추기만 한다({@link #autoConfirmPurchase}). 고객 직접 구매 확정 · 신규 반품 접수는 이 값을 보지 않는다
 */
public record Order(
    long id, long memberId, OrderStatus status, OrderQuote quote, List<Long> itemIds, ShippingAddress shippingAddress,
    long stockReservationId, Instant paymentDueAt, Instant shippedAt, Instant deliveredAt, Instant createdAt, Long version, Instant autoConfirmDueAt
) {

    /**
     * 출고 뒤 상태 — 이미 출고된 주문의 출고 요청은 바꾸지 않고 성공이다(송장 등록 재시도). 아래 배송 완료 뒤 상태와 함께, 전이 표({@link OrderStatus})에서
     * 배송 중 · 배송 완료로부터 닿는 상태와 같아야 한다 — {@code OrderTest} 가 표로 계산해 맞춘다.
     */
    private static final Set<OrderStatus> SHIPPED_OR_LATER = Collections.unmodifiableSet(EnumSet.of(
        OrderStatus.SHIPPING, OrderStatus.DELIVERED, OrderStatus.PURCHASE_CONFIRMED, OrderStatus.RETURN_REQUESTED, OrderStatus.RETURNED));

    /** 배송 완료 뒤 상태 — 이미 배송 완료된 주문의 배송 완료 요청은 바꾸지 않고 성공이다. */
    private static final Set<OrderStatus> DELIVERED_OR_LATER = Collections.unmodifiableSet(EnumSet.of(
        OrderStatus.DELIVERED, OrderStatus.PURCHASE_CONFIRMED, OrderStatus.RETURN_REQUESTED, OrderStatus.RETURNED));

    /**
     * 결제 뒤 출고 전 상태 — 고객 결제 후 취소({@link #requestCancellation()})가 취소 요청으로 보낼 수 있는 상태이자, 취소 거절({@link #rejectCancellation})이
     * 되돌릴 수 있는 상태다(#17 A4). 전이 표와 같아야 한다.
     */
    private static final Set<OrderStatus> PAID_BEFORE_SHIPMENT = Collections.unmodifiableSet(EnumSet.of(
        OrderStatus.PAID, OrderStatus.MAKING, OrderStatus.PREPARING));

    public Order {
        if (id <= 0 || memberId <= 0 || stockReservationId <= 0 || (version != null && version < 0)) {
            throw new IllegalArgumentException("Invalid order identifiers or version");
        }
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(quote, "quote");
        Objects.requireNonNull(shippingAddress, "shippingAddress");
        Objects.requireNonNull(paymentDueAt, "paymentDueAt");
        itemIds = List.copyOf(Objects.requireNonNull(itemIds, "itemIds"));
        if (itemIds.stream().anyMatch(value -> value <= 0) || itemIds.stream().distinct().count() != itemIds.size()) {
            throw new IllegalArgumentException("Item identifiers must be positive and unique");
        }
        if (itemIds.size() != quote.lines().size()) {
            throw new IllegalArgumentException("항목 아이디 수가 주문서 줄 수와 다릅니다: %d ≠ %d".formatted(itemIds.size(), quote.lines().size()));
        }
        if (!quote.countryCode().equals(shippingAddress.countryCode())) {
            throw new IllegalArgumentException("주문서의 배송 국가와 배송지 국가가 다릅니다");
        }
    }

    /**
     * 자동 구매 확정 기한이 없는 주문 — {@code autoConfirmDueAt} 칸(#722) 전의 생성자 호환이다. <b>시험 픽스처 · 신규 주문 조립의 호환용</b>이다.
     * 저장된 주문의 전이 · 복사에 쓰지 않는다 — 기한이 null 로 바뀌어 저장 때 덮인다(기한이 사라진다). 도메인 안의 전이는 정식 생성자로 기한을 이어 받는다.
     */
    public Order(
        long id, long memberId, OrderStatus status, OrderQuote quote, List<Long> itemIds, ShippingAddress shippingAddress,
        long stockReservationId, Instant paymentDueAt, Instant shippedAt, Instant deliveredAt, Instant createdAt, Long version
    ) {
        this(id, memberId, status, quote, itemIds, shippingAddress, stockReservationId, paymentDueAt, shippedAt, deliveredAt, createdAt, version, null);
    }

    /**
     * 주문을 낸다 — 결제 대기(PENDING_PAYMENT)로 시작한다. 저장 전이라 버전 · 생성 시각이 없다.
     *
     * <p>결제 기한은 마이크로초로 자른다 — {@code payment_due_at} 은 {@code timestamp(6)} 이라 그 아래 자리는 저장되지 않고(드라이버가 반올림한다),
     * 자르지 않으면 새 주문 응답(이 값)과 같은 키 재생 응답(DB 에서 읽은 값)의 결제 기한이 달라진다.
     *
     * @param itemIdGenerator 항목 아이디 발급 (줄마다 한 번)
     * @param paymentDueAt 재고 선점 만료 시각
     * @throws IllegalArgumentException 배송지 국가가 주문서의 배송 국가와 다를 때
     */
    public static Order place(
        long id, long memberId, OrderQuote quote, LongSupplier itemIdGenerator, ShippingAddress shippingAddress, long stockReservationId, Instant paymentDueAt
    ) {
        Objects.requireNonNull(quote, "quote");
        Objects.requireNonNull(paymentDueAt, "paymentDueAt");
        List<Long> itemIds = Stream.generate(itemIdGenerator::getAsLong).limit(quote.lines().size()).toList();
        return new Order(id, memberId, OrderStatus.PENDING_PAYMENT, quote, itemIds, shippingAddress, stockReservationId,
            paymentDueAt.truncatedTo(ChronoUnit.MICROS), null, null, null, null, null);
    }

    /**
     * 결제 기한이 지났으면 만료한다 — {@code PENDING_PAYMENT && paymentDueAt <= now} 일 때만 EXPIRED 다. 이미 EXPIRED 거나 아직 기한 전이면
     * 바꾸지 않은 이 값을 돌려준다(만료 스윕 #96 이 같은 주문을 두 번 봐도 안전하게).
     *
     * @throws OrderStatusTransitionException 결제 대기 · 만료가 아닌 상태(결제 완료 등)
     */
    public Order expire(Instant now) {
        if (status == OrderStatus.EXPIRED) {
            return this;
        }
        if (status != OrderStatus.PENDING_PAYMENT) {
            throw new OrderStatusTransitionException(status, OrderStatus.EXPIRED);
        }
        if (paymentDueAt.isAfter(now)) {
            return this;
        }
        return transitionTo(OrderStatus.EXPIRED);
    }

    /**
     * 표({@link OrderStatus})에 있는 전이로 상태를 바꾼다 — 누가 어떤 전이를 해도 되는지는 부르는 쪽(어드민 정책 · 결제 · 클레임)이 먼저 거른다.
     *
     * 결제 전 취소(결제 대기 → 취소 완료)는 이 메서드로 하지 않는다 — 재고 해제 이벤트가 따라가야 해 {@link #cancelBeforePayment()} 를 쓴다(#16).
     * 출고(배송 중) · 배송 완료도 이 메서드로 하지 않는다 — 시각을 함께 남겨야 해 {@link #ship(Instant)} · {@link #deliver(Instant)} 를 쓴다(#18).
     * 반품 요청 → 배송 완료 복귀도 마찬가지로 {@link #settleReturn(ReturnRefundPolicy.ReturnOutcome, Instant, ReturnReapplyGrace)} 만 한다(#17 B1).
     * 취소 요청 → 결제 완료 복귀(부분 취소 정리)도 {@link #settleCancellation(CancellationRefundPolicy.CancellationOutcome)} 만 한다(#684) — 정리 불가 취소의
     * 운영자 주문 정리는 {@link #settleUnsettledCancellation(CancellationRefundPolicy.CancellationOutcome)} 이다(#695). 정리 불가 반품의 운영자 주문 정리는
     * {@link #settleUnsettledReturn(ReturnRefundPolicy.ReturnOutcome, Instant, ReturnReapplyGrace)} 다(#695 PR-4).
     * 취소 요청 → 제작 중 · 상품 준비중 복귀(취소 거절)는 {@link #rejectCancellation(OrderStatus)} 만 한다(#17 A4) — 결제 완료 복귀도 그 메서드가 함께 쓴다.
     *
     * @throws OrderStatusTransitionException 표 밖 전이 · 저장 전 주문 · 결제 전 취소 · 출고 · 배송 완료 · 취소 요청에서 결제 완료 · 제작 중 · 상품 준비중
     */
    public Order changeStatus(OrderStatus next) {
        Objects.requireNonNull(next, "next");
        if (isNew() || (status == OrderStatus.PENDING_PAYMENT && next == OrderStatus.CANCELED)
            || (status == OrderStatus.CANCEL_REQUESTED && PAID_BEFORE_SHIPMENT.contains(next))
            || next == OrderStatus.SHIPPING || next == OrderStatus.DELIVERED) {
            throw new OrderStatusTransitionException(status, next);
        }
        return transitionTo(next);
    }

    /**
     * 출고한다 (#18) — 상품 준비중이면 배송 중으로 바꾸고 출고 시각을 남긴다. 이미 출고된 뒤(배송 중 · 배송 완료 · 구매 확정 · 반품)면 바꾸지 않은 이 값을
     * 돌려준다 — 송장 등록 재시도가 안전하고, 처음 출고 시각을 덮지 않는다.
     *
     * @param shippedAt 출고 시각 — DB 정밀도(마이크로초)로 자른다
     * @throws OrderStatusTransitionException 상품 준비중 · 출고 뒤가 아닌 상태(결제 대기 · 결제 완료 · 제작 중 · 만료 · 취소 등) · 저장 전 주문
     */
    public Order ship(Instant shippedAt) {
        Objects.requireNonNull(shippedAt, "shippedAt");
        if (SHIPPED_OR_LATER.contains(status)) {
            return this;
        }
        if (isNew() || status != OrderStatus.PREPARING) {
            throw new OrderStatusTransitionException(status, OrderStatus.SHIPPING);
        }
        return transitionTo(OrderStatus.SHIPPING, shippedAt.truncatedTo(ChronoUnit.MICROS), deliveredAt);
    }

    /**
     * 배송 완료한다 (#18) — 배송 중이면 배송 완료로 바꾸고 배송 완료 시각(자동 구매 확정 기준)을 남긴다. 이미 배송 완료된 뒤(구매 확정 · 반품 포함)면
     * 바꾸지 않은 이 값을 돌려준다. delivery-service 의 배송 완료와 어드민 수동 완료(#17)가 함께 쓴다.
     *
     * @param deliveredAt 배송 완료 시각 — DB 정밀도(마이크로초)로 자른다
     * @throws OrderStatusTransitionException 배송 중 · 배송 완료 뒤가 아닌 상태(상품 준비중 이전 · 취소 등) · 저장 전 주문
     */
    public Order deliver(Instant deliveredAt) {
        Objects.requireNonNull(deliveredAt, "deliveredAt");
        if (DELIVERED_OR_LATER.contains(status)) {
            return this;
        }
        if (isNew() || status != OrderStatus.SHIPPING) {
            throw new OrderStatusTransitionException(status, OrderStatus.DELIVERED);
        }
        return transitionTo(OrderStatus.DELIVERED, shippedAt, deliveredAt.truncatedTo(ChronoUnit.MICROS));
    }

    /**
     * 자동 구매 확정 (#18 PR-C, #722) — 배송 완료이고 두 기한이 모두 지났을 때만 구매 확정으로 바꾼다. 반품 등 다른 상태 · 배송 완료 시각이 없는 주문은 그대로 둔다.
     *
     * <ul>
     *   <li>기본 기한 — {@code deliveredAt <= cutoff}({@code cutoff = now − 기본 기간})</li>
     *   <li>재접수 유예 기한 — {@code autoConfirmDueAt} 이 null 이거나 {@code autoConfirmDueAt <= now}. 정각이면 확정한다(기본 기한과 같은 방향)</li>
     * </ul>
     *
     * <p>유예 기한은 기본 기한을 앞당기지 못하고 늦추기만 한다 — 기본 기간 설정을 뒤에 늘려도 저장된 기한이 그보다 먼저 확정하지 않는다.
     * 배치 후보 조회({@code OrderRepositoryPort#findDueForConfirmation})와 같은 조건이다.
     *
     * @param now 배치 실행 시작 시각 (마이크로초로 자른 값)
     * @param cutoff {@code now − 기본 기간}
     * @throws IllegalArgumentException {@code cutoff} 가 {@code now} 보다 뒤일 때
     */
    public Order autoConfirmPurchase(Instant now, Instant cutoff) {
        Objects.requireNonNull(now, "now");
        Objects.requireNonNull(cutoff, "cutoff");
        if (cutoff.isAfter(now)) {
            throw new IllegalArgumentException("자동 구매 확정 기준 시각이 현재보다 뒤입니다");
        }
        if (isNew() || status != OrderStatus.DELIVERED || deliveredAt == null || deliveredAt.isAfter(cutoff)
            || (autoConfirmDueAt != null && autoConfirmDueAt.isAfter(now))) {
            return this;
        }
        return transitionTo(OrderStatus.PURCHASE_CONFIRMED);
    }

    /**
     * 반품 정리 (#17 B1) — 반품 요청 주문을 {@link ReturnRefundPolicy#outcome} 이 판정한 상태로 바꾼다. 반품 완료(전량 환불) 또는 배송 완료(열린 반품 없이
     * 일부만 환불 · 전부 거절)로 가고, 배송 완료 시각 · 출고 시각은 그대로 둔다. 이미 그 상태면(반품 요청 유지 포함) 바꾸지 않은 이 값을 돌려준다.
     * 목표는 정책 결과 {@link ReturnRefundPolicy.ReturnOutcome} 으로만 받는다 — 주문은 클레임을 읽지 않는다.
     *
     * <p>배송 완료로 실제로 돌아갈 때만 자동 구매 확정 기한({@code autoConfirmDueAt})을 {@link ReturnReapplyGrace#dueAt} 로 다시 정한다(#722) — 반복 거절이면
     * 매번 이 정리 시각으로 다시 계산하고, 배송 완료 기준 상한이 끝없는 연장을 막는다. 배송 완료 시각이 없는 옛 행이면 기한도 null 이다.
     * 반품 완료로 가거나 바뀌지 않으면 기한을 건드리지 않는다.
     *
     * <p>배송 완료로 돌아가는 전이는 이 메서드만 한다 — {@link #changeStatus} 는 여전히 배송 완료를 거절하고, 어드민 직접 전이({@link AdminStatusChangePolicy})에도 없다.
     *
     * @param settledAt 정리 시각 — 이 정리를 기록하는 트랜잭션의 현재 시각
     * @param grace 재접수 유예 설정
     * @throws OrderStatusTransitionException 반품 요청이 아닌 상태에서의 전이 · 저장 전 주문
     */
    public Order settleReturn(ReturnRefundPolicy.ReturnOutcome outcome, Instant settledAt, ReturnReapplyGrace grace) {
        Objects.requireNonNull(outcome, "outcome");
        Objects.requireNonNull(settledAt, "settledAt");
        Objects.requireNonNull(grace, "grace");
        OrderStatus next = outcome.getOrderStatus();
        if (status == next) {
            return this;
        }
        if (isNew() || status != OrderStatus.RETURN_REQUESTED) {
            throw new OrderStatusTransitionException(status, next);
        }
        if (next != OrderStatus.DELIVERED) {
            return transitionTo(next);
        }
        Instant nextDueAt = deliveredAt == null ? null : grace.dueAt(deliveredAt, settledAt);
        return transitionTo(next, shippedAt, deliveredAt, nextDueAt);
    }

    /** 맞춤 제작 항목이 하나라도 있는가 — 제작 중(MAKING) 단계는 이런 주문만 거친다 ({@code order-flow-guide.md} §1). */
    public boolean hasCustomOrderItem() {
        return quote.lines().stream().anyMatch(OrderQuoteLine::customOrder);
    }

    /**
     * 결제 전 고객 취소 (#16) — 결제 대기면 CANCELED 다. 이미 취소됐으면 바꾸지 않은 이 값을 돌려준다(같은 요청의 재시도가 안전하게).
     * 결제 뒤 취소(PAID · MAKING · PREPARING → CANCEL_REQUESTED)는 환불 · 재고 복원이 함께 가야 해 이 메서드가 아니다(#16 PR-2).
     *
     * @throws OrderStatusTransitionException 결제 대기 · 취소 완료가 아닌 상태(결제 완료 · 만료 등)
     */
    public Order cancelBeforePayment() {
        if (status == OrderStatus.CANCELED) {
            return this;
        }
        if (status != OrderStatus.PENDING_PAYMENT) {
            throw new OrderStatusTransitionException(status, OrderStatus.CANCELED);
        }
        return transitionTo(OrderStatus.CANCELED);
    }

    /**
     * 결제 완료 (#308) — 결제 대기 · 만료 주문을 결제 완료로 바꾸고 재고 선점 아이디를 확정한 선점으로 바꾼다.
     * <b>부르기 전에 선점 확정의 200 · CONFIRMED 응답을 받아야 한다</b> — 만료 주문이면 같은 주문 아이디의 재선점 뒤 확정이다
     * ({@code order-flow-guide.md} §1-2 · §3-4). 진위 확인(payment 재조회) · 결제 대조 · 취소 주문 거절은 부르는 쪽이 먼저 한다.
     *
     * @param reservationId 확정 200 을 받은 재고 선점 아이디 — 결제 대기면 보통 지금 값과 같고, 재선점했으면 새 아이디다
     * @throws OrderStatusTransitionException 결제 대기 · 만료가 아닌 상태(이미 결제 완료 · 취소 등) · 저장 전 주문
     * @throws IllegalArgumentException 선점 아이디가 양수가 아닐 때
     */
    public Order markPaid(long reservationId) {
        if (reservationId <= 0) {
            throw new IllegalArgumentException("positive reservationId required");
        }
        if (isNew() || !isAwaitingPaymentApproval() || !status.canTransitionTo(OrderStatus.PAID)) {
            throw new OrderStatusTransitionException(status, OrderStatus.PAID);
        }
        return new Order(id, memberId, OrderStatus.PAID, quote, itemIds, shippingAddress, reservationId, paymentDueAt, shippedAt, deliveredAt, createdAt, version,
            autoConfirmDueAt);
    }

    /** 결제 승인을 반영할 수 있는 상태인가 — 결제 대기 · 만료 (#308). {@link #markPaid} 와 재고 확정 · 재선점이 같은 판정을 쓴다. */
    public boolean isAwaitingPaymentApproval() {
        return status == OrderStatus.PENDING_PAYMENT || status == OrderStatus.EXPIRED;
    }

    /**
     * 결제 후 고객 취소 요청 (#16 PR-2) — 결제 완료 · 제작 중 · 상품 준비중이면 취소 요청(CANCEL_REQUESTED)으로 바꾼다. 환불 · 재고 복원은 클레임이 이어 간다.
     * 이미 취소 요청 · 취소 완료면 바꾸지 않은 이 값을 돌려준다(더블클릭 · 재시도). 제작 중 허용 여부는 부르는 쪽이 {@link #isCancelableByCustomer(boolean)} 로 먼저 본다.
     * 환불이 확정되면 {@link #settleCancellation} 이 취소 완료 · 결제 완료로 정리한다.
     *
     * @throws OrderStatusTransitionException 그 밖의 상태(결제 대기 · 만료 · 배송 중 이후 등) · 저장 전 주문
     */
    public Order requestCancellation() {
        if (status == OrderStatus.CANCEL_REQUESTED || status == OrderStatus.CANCELED) {
            return this;
        }
        if (isNew() || !PAID_BEFORE_SHIPMENT.contains(status)) {
            throw new OrderStatusTransitionException(status, OrderStatus.CANCEL_REQUESTED);
        }
        return transitionTo(OrderStatus.CANCEL_REQUESTED);
    }

    /**
     * 결제 후 고객 부분 취소 요청 (#684) — 결제 완료({@link OrderStatus#acceptsPartialCancellation()})만 취소 요청으로 바꾼다. 환불 · 재고 복원은 클레임이 잇고,
     * 환불이 확정되면 {@link #settleCancellation} 이 결제 완료(남은 수량 출고) · 취소 완료로 정리한다.
     *
     * <p>{@link #requestCancellation()} 과 달리 <b>멱등 분기가 없다</b> — 이미 취소 요청 · 취소 완료면 전이 예외다. "주문당 열린 취소 클레임은 하나"를 도메인이
     * 지킨다: 열린 취소가 있는 동안 주문은 취소 요청이라 두 번째 부분 취소의 전이가 여기서 막힌다(같은 키의 재생은 부르는 쪽이 전이 전에 클레임으로 판정한다).
     *
     * @throws OrderStatusTransitionException 결제 완료가 아닌 상태(제작 중 · 상품 준비중 · 취소 요청 · 취소 완료 등) · 저장 전 주문
     */
    public Order requestPartialCancellation() {
        if (isNew() || !status.acceptsPartialCancellation()) {
            throw new OrderStatusTransitionException(status, OrderStatus.CANCEL_REQUESTED);
        }
        return transitionTo(OrderStatus.CANCEL_REQUESTED);
    }

    /**
     * 취소 정리 (#684) — 취소 요청 주문을 {@link CancellationRefundPolicy#outcome} 이 판정한 상태로 바꾼다. 환불이 기록된 취소 수량이 모든 주문 수량이면 취소 완료,
     * 열린 취소 없이 일부만이면 결제 완료로 돌아가고(부분 취소 — 남은 수량을 출고한다), 열린 취소가 남았으면 취소 요청에 머문다. 이미 그 상태면 바꾸지 않은 이 값을
     * 돌려준다 — 확정 반영 재시도가 안전하다. 목표는 정책 결과로만 받는다 — 주문은 클레임을 읽지 않는다.
     *
     * <p>결제 후 취소의 환불 확정 뒤 취소 요청 → 취소 완료 · 결제 완료 전이는 이 메서드만 한다(#684 PR-2 — 전에 쓰던 무판정 취소 완료 전이는 없앴다).
     * 환불 없는 되돌림(취소 요청 → 결제 완료 · 제작 중 · 상품 준비중)은 취소 거절({@link #rejectCancellation}, #17 A4)이다. {@link #changeStatus} 는
     * 취소 요청 → 결제 완료를 거절하고, 어드민 직접 전이({@link AdminStatusChangePolicy})에도 없다. 부르는 곳은 환불이 기록되는 전이(자동 환불 확정 반영 ·
     * 운영자 수동 환불 확정)뿐이다 — 복원 단계에서 부르면 정리 뒤 상품 준비중으로 간 주문에 전이 예외다.
     *
     * @throws OrderStatusTransitionException 취소 요청이 아닌 상태에서의 전이 · 저장 전 주문
     */
    public Order settleCancellation(CancellationRefundPolicy.CancellationOutcome outcome) {
        Objects.requireNonNull(outcome, "outcome");
        OrderStatus next = outcome.getOrderStatus();
        if (status == next) {
            return this;
        }
        if (isNew() || status != OrderStatus.CANCEL_REQUESTED) {
            throw new OrderStatusTransitionException(status, next);
        }
        return transitionTo(next);
    }

    /**
     * 결제 후 취소 거절 (#17 A4) — 취소 요청 주문을 취소 요청 전 상태(결제 완료 · 제작 중 · 상품 준비중)로 되돌린다. 되돌릴 상태는 부르는 쪽이 주문 상태 이력의
     * 최신 행(그 상태 → 취소 요청)에서 꺼내고 {@link ClaimAdminRecoveryPolicy#requireCancellationRejection} 이 확인한다 — 주문은 클레임 · 이력을 읽지 않는다.
     * 출고 · 배송 완료 시각은 그대로 둔다.
     *
     * <p>취소 요청 → 제작 중 · 상품 준비중 전이는 이 메서드만 한다 — {@link #changeStatus} 는 거절하고, 어드민 직접 전이({@link AdminStatusChangePolicy})에도 없다
     * (어드민 PATCH 는 {@code ORDER_023}). 취소 요청 → 결제 완료는 부분 취소 정리({@link #settleCancellation})와 함께 쓴다.
     * 멱등 분기를 두지 않는다 — 이미 되돌린 주문은 취소 요청이 아니어서 전이 예외다. 같은 거절의 재요청은 부르는 쪽이 클레임 상태 · 버전으로 먼저 거른다.
     *
     * @param restoreTo 되돌릴 상태 — 결제 완료 · 제작 중 · 상품 준비중만
     * @throws OrderStatusTransitionException 저장 전 주문 · 취소 요청이 아닌 상태 · 그 밖의 목표 상태
     */
    public Order rejectCancellation(OrderStatus restoreTo) {
        Objects.requireNonNull(restoreTo, "restoreTo");
        if (isNew() || status != OrderStatus.CANCEL_REQUESTED || !PAID_BEFORE_SHIPMENT.contains(restoreTo)) {
            throw new OrderStatusTransitionException(status, restoreTo);
        }
        return transitionTo(restoreTo);
    }

    /**
     * 정리 불가 취소의 운영자 주문 정리 (#695 PR-2, {@code order-flow-guide.md} §5 "주문 정리") — 환불은 기록됐는데 주문이 취소 요청 · 취소 완료로 정리되지 못한
     * 출고 전 주문을 {@link CancellationRefundPolicy#outcome} 이 클레임 전부로 다시 판정한 결과에 맞춘다. 전이 표({@link OrderStatus})는 바꾸지 않고 표의 전이를
     * 이어 붙인다 — 결제 완료 · 제작 중 · 상품 준비중의 취소 완료는 {@code 그 상태 → 취소 요청 → 취소 완료} 를 한 값으로 만든다. 이력은 부르는 쪽이 한 줄(직전 상태 → 결과)로 남긴다.
     *
     * <ul>
     *   <li>결제 완료 · 제작 중 · 상품 준비중 · 취소 요청 + 전 수량 취소 → 취소 완료</li>
     *   <li>취소 요청 + 일부 수량 취소 → 결제 완료(남은 수량 출고)</li>
     *   <li>결제 완료 · 제작 중 + 일부 수량 취소, 취소 완료 + 전 수량 취소 → 그대로(바꾸지 않은 이 값)</li>
     * </ul>
     *
     * <p>그 밖은 모두 전이 예외다 — 상품 준비중의 일부 수량(출고 묶음이 수량을 스냅숏했다), 열린 취소가 남음, 결제 대기 · 만료 · 출고 뒤 상태, 출고 증거
     * ({@link #hasShipmentEvidence()} — 출고 시각 · 배송 완료 시각)가 있는 출고 전 상태, 저장 전 주문. 이 메서드가 다음 상태의 정본이다 —
     * {@link ClaimOrderSettlementPolicy#plan} 은 이 결과로 정리 방법을 정하고, 예외면 판정 불가로 막는다.
     *
     * @throws OrderStatusTransitionException 위 조합 밖
     */
    public Order settleUnsettledCancellation(CancellationRefundPolicy.CancellationOutcome outcome) {
        Objects.requireNonNull(outcome, "outcome");
        OrderStatus next = outcome.getOrderStatus();
        if (isNew() || hasShipmentEvidence() || outcome == CancellationRefundPolicy.CancellationOutcome.STILL_REQUESTED) {
            throw new OrderStatusTransitionException(status, next);
        }
        if (outcome == CancellationRefundPolicy.CancellationOutcome.CANCELED) {
            if (status == OrderStatus.CANCELED) {
                return this;
            }
            if (PAID_BEFORE_SHIPMENT.contains(status)) {
                return transitionTo(OrderStatus.CANCEL_REQUESTED).transitionTo(OrderStatus.CANCELED);
            }
            if (status == OrderStatus.CANCEL_REQUESTED) {
                return transitionTo(OrderStatus.CANCELED);
            }
            throw new OrderStatusTransitionException(status, next);
        }
        // 일부 수량 취소 — 취소 요청은 결제 완료로 돌아가고, 결제 완료 · 제작 중은 남은 수량으로 그대로 진행한다
        if (status == OrderStatus.CANCEL_REQUESTED) {
            return transitionTo(OrderStatus.PAID);
        }
        if (status == OrderStatus.PAID || status == OrderStatus.MAKING) {
            return this;
        }
        throw new OrderStatusTransitionException(status, next);
    }

    /**
     * 정리 불가 반품의 운영자 주문 정리 (#695 PR-4, {@code order-flow-guide.md} §5 "주문 정리") — 반품 환불은 기록됐는데 주문이 반품 요청이 아니어서 정리되지 못한
     * 주문을 {@link ReturnRefundPolicy#outcome} 이 클레임 전부로 다시 판정한 결과에 맞춘다. 다음 상태는 {@link #unsettledReturnStatus} 가 정한다.
     *
     * <ul>
     *   <li>반품 요청 — {@link #settleReturn} 에 그대로 위임한다. 정상 반품 정리와 같은 값이고 배송 완료 복귀의 자동 구매 확정 기한(#722)도 같다</li>
     *   <li>배송 완료 + 전 수량 환불 — 표의 전이를 이어 붙여 {@code 배송 완료 → 반품 요청 → 반품 완료} 를 한 값으로 만든다. 이력은 부르는 쪽이 한 줄로 남긴다</li>
     *   <li>그 밖 정리 가능한 조합 — 바꾸지 않은 이 값(자동 구매 확정 기한도 그대로)</li>
     * </ul>
     *
     * @param settledAt 정리 시각 — 이 정리를 기록하는 트랜잭션의 현재 시각(반품 요청 → 배송 완료에서만 쓴다)
     * @param grace 재접수 유예 설정
     * @throws OrderStatusTransitionException {@link #unsettledReturnStatus} 의 조합 밖
     */
    public Order settleUnsettledReturn(ReturnRefundPolicy.ReturnOutcome outcome, Instant settledAt, ReturnReapplyGrace grace) {
        Objects.requireNonNull(settledAt, "settledAt");
        Objects.requireNonNull(grace, "grace");
        OrderStatus next = unsettledReturnStatus(outcome);
        if (status == OrderStatus.RETURN_REQUESTED) {
            return settleReturn(outcome, settledAt, grace);
        }
        if (next == status) {
            return this;
        }
        // 배송 완료 + 전 수량 환불 — 전이 표는 바꾸지 않고 표에 있는 두 전이를 잇는다
        return transitionTo(OrderStatus.RETURN_REQUESTED).transitionTo(next);
    }

    /**
     * 정리 불가 반품의 주문 다음 상태 (#695 PR-4) — 이 판정이 정본이고 {@link #settleUnsettledReturn} 과 {@link ClaimOrderSettlementPolicy#plan} 이 같이 쓴다.
     *
     * <table>
     *   <caption>주문 상태 × 반품 판정</caption>
     *   <tr><th>주문</th><th>전 수량 환불(반품 완료)</th><th>일부 · 열린 반품 없음(배송 완료)</th><th>열린 반품 있음(반품 요청 유지)</th></tr>
     *   <tr><td>반품 요청</td><td>반품 완료</td><td>배송 완료</td><td>그대로</td></tr>
     *   <tr><td>배송 완료</td><td>반품 완료</td><td>그대로</td><td>불가</td></tr>
     *   <tr><td>구매 확정</td><td>그대로(구매 확정 → 반품 완료 전이는 표에 없다)</td><td>그대로</td><td>불가</td></tr>
     *   <tr><td>반품 완료</td><td>그대로</td><td>불가</td><td>불가</td></tr>
     *   <tr><td>그 밖(결제 대기 · 출고 전 · 배송 중 · 취소 · 만료)</td><td>불가</td><td>불가</td><td>불가</td></tr>
     * </table>
     *
     * <p>배송 완료 + 열린 반품은 막는다 — 열린 반품이 있으면 주문은 반품 요청이어야 하는데, 반품 요청으로 되돌리는 정리 방법은 두지 않는다(자체 결정 D4).
     *
     * @throws OrderStatusTransitionException 불가 조합 · 저장 전 주문
     */
    OrderStatus unsettledReturnStatus(ReturnRefundPolicy.ReturnOutcome outcome) {
        Objects.requireNonNull(outcome, "outcome");
        OrderStatus target = outcome.getOrderStatus();
        if (isNew()) {
            throw new OrderStatusTransitionException(status, target);
        }
        OrderStatus next = switch (status) {
            case RETURN_REQUESTED -> target;
            case DELIVERED -> outcome == ReturnRefundPolicy.ReturnOutcome.STILL_REQUESTED ? null : target;
            case PURCHASE_CONFIRMED -> outcome == ReturnRefundPolicy.ReturnOutcome.STILL_REQUESTED ? null : status;
            case RETURNED -> outcome == ReturnRefundPolicy.ReturnOutcome.RETURNED ? status : null;
            default -> null;
        };
        if (next == null) {
            throw new OrderStatusTransitionException(status, target);
        }
        return next;
    }

    /**
     * 출고됐거나 그 뒤 상태인가 — 배송 중 · 배송 완료 · 구매 확정 · 반품 요청 · 반품 완료 (#695 PR-2). 전이 표에서 배송 중으로부터 닿는 상태와 같다 —
     * {@code OrderTest} 가 표로 계산해 맞춘다. 출고 증거({@link #hasShipmentEvidence()})는 따로 본다 — 출고 전 상태에 시각만 남은 행은 데이터 이상이다.
     */
    public boolean isShippedOrLater() {
        return SHIPPED_OR_LATER.contains(status);
    }

    /**
     * 출고 증거가 있는가 — 출고 시각 또는 배송 완료 시각 (#695 PR-2). 출고 시각 칸이 생기기 전에 출고돼 배송 완료({@link #deliver})가 배송 완료 시각만 남긴 옛 주문도
     * 출고된 것으로 본다. 상태와 따로 본다 — 운영 SQL 등으로 출고 전 상태가 된 행에 남은 시각은 재고를 되돌리면 안 되는 증거다.
     */
    public boolean hasShipmentEvidence() {
        return shippedAt != null || deliveredAt != null;
    }

    /** 결제 뒤 출고 전 상태인가 — 고객 결제 후 취소의 출발 상태이자 취소 거절의 복귀 상태다. 클레임 수습 정책이 같은 집합으로 이력을 판정한다(#17 A4). */
    static boolean isPaidBeforeShipment(OrderStatus status) {
        return PAID_BEFORE_SHIPMENT.contains(status);
    }

    /** 결제 전 취소({@link #cancelBeforePayment()})를 할 수 있는가 — 결제 대기만이다(#16 PR-1). */
    public boolean isCancelableBeforePayment() {
        return status == OrderStatus.PENDING_PAYMENT;
    }

    /**
     * 결제 전 · 결제 후를 합친 고객 취소 가능 판정 (#16 PR-2) — 결제 대기 · 결제 완료 · 상품 준비중이고, 제작 중은 {@code allowWhileMaking} 일 때만이다.
     * 결제 후 취소의 운영 게이트(재시도 스케줄러)는 보지 않는다 — 게이트까지 합친 판정은 {@link OrderStatus#isCancelableByCustomer(boolean, boolean)} 다.
     *
     * @param allowWhileMaking {@code order.cancellation.allow-while-making} — 제작에 들어간 맞춤 상품의 취소를 고객에게 열지
     */
    public boolean isCancelableByCustomer(boolean allowWhileMaking) {
        return status.isCancelableByCustomer(allowWhileMaking, true);
    }

    public boolean isNew() {
        return version == null;
    }

    private Order transitionTo(OrderStatus next) {
        return transitionTo(next, shippedAt, deliveredAt);
    }

    private Order transitionTo(OrderStatus next, Instant nextShippedAt, Instant nextDeliveredAt) {
        return transitionTo(next, nextShippedAt, nextDeliveredAt, autoConfirmDueAt);
    }

    private Order transitionTo(OrderStatus next, Instant nextShippedAt, Instant nextDeliveredAt, Instant nextAutoConfirmDueAt) {
        if (!status.canTransitionTo(next)) {
            throw new OrderStatusTransitionException(status, next);
        }
        return new Order(id, memberId, next, quote, itemIds, shippingAddress, stockReservationId, paymentDueAt, nextShippedAt, nextDeliveredAt, createdAt, version,
            nextAutoConfirmDueAt);
    }

    @Override
    public String toString() {
        // 배송지 · 맞춤 제작 입력은 로그로 새지 않게 뺀다
        return "Order[id=" + id + ", memberId=" + memberId + ", status=" + status + ", version=" + version + "]";
    }
}
