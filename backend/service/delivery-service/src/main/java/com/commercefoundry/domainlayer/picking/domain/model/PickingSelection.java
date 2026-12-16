package com.commercefoundry.domainlayer.picking.domain.model;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 출고 묶음 요청(주문 1~20건)을 주문별로 판정한 결과 — 담을 주문({@link #targets})과 사유와 함께 뺀 주문({@link #exclusions}).
 * 대상이 하나도 없으면 묶음을 만들지 않는다({@link #hasTarget()} 으로 호출자가 판단한다). 둘 다 요청 순서를 지킨다.
 *
 * <p>판정은 두 단계다 — 주문 스냅숏으로 {@link #judge} 한 뒤, 저장 트랜잭션에서 다른 열린 묶음의 점유를 {@link #excludingHeld} 로 뺀다.
 */
public record PickingSelection(List<PickingSnapshot> targets, List<PickingExclusion> exclusions) {

    /** 한 묶음에 담을 수 있는 요청 주문 수 상한. */
    public static final int MAX_ORDERS = 20;

    public PickingSelection {
        targets = List.copyOf(targets);
        exclusions = List.copyOf(exclusions);
        if (targets.size() + exclusions.size() > MAX_ORDERS) {
            throw new IllegalArgumentException("한 묶음의 주문은 20건 이하입니다.");
        }
        if (targets.stream().anyMatch(target -> !target.eligible())) {
            throw new IllegalArgumentException("대상이 아닌 주문은 제외 목록에 둡니다.");
        }
        Set<Long> seen = new HashSet<>();
        targets.forEach(target -> requireNew(seen, target.orderId()));
        exclusions.forEach(exclusion -> requireNew(seen, exclusion.orderId()));
        PickingBatch.sum(targets);
    }

    /**
     * 요청한 주문 아이디마다 판정한다. 응답에 없는 주문은 {@link PickingExclusion.Reason#ORDER_NOT_FOUND} 다.
     *
     * @param requestedOrderIds 1~20건 · 양수 · 중복 없음
     * @param snapshots         order 가 돌려준 스냅숏 — 요청한 아이디만, 한 번씩이어야 한다(아니면 계약 위반 {@link IllegalArgumentException})
     * @throws ArithmeticException 대상 주문의 수량 합이 long 을 넘는다
     */
    public static PickingSelection judge(List<Long> requestedOrderIds, List<PickingSnapshot> snapshots) {
        validateRequest(requestedOrderIds);
        Map<Long, PickingSnapshot> byOrderId = new LinkedHashMap<>();
        for (PickingSnapshot snapshot : snapshots) {
            if (snapshot == null || !requestedOrderIds.contains(snapshot.orderId()) || byOrderId.putIfAbsent(snapshot.orderId(), snapshot) != null) {
                throw new IllegalArgumentException("요청하지 않았거나 중복된 주문 스냅숏입니다.");
            }
        }
        List<PickingSnapshot> targets = new ArrayList<>();
        List<PickingExclusion> exclusions = new ArrayList<>();
        for (long orderId : requestedOrderIds) {
            PickingSnapshot snapshot = byOrderId.get(orderId);
            if (snapshot == null) {
                exclusions.add(new PickingExclusion(orderId, PickingExclusion.Reason.ORDER_NOT_FOUND));
                continue;
            }
            snapshot.exclusionReason().ifPresentOrElse(
                reason -> exclusions.add(new PickingExclusion(orderId, reason)),
                () -> targets.add(snapshot));
        }
        return new PickingSelection(targets, exclusions);
    }

    /** 요청 주문 목록의 모양 — 1~20건 · 양수 · 중복 없음. 원격 조회 전에 부른다. */
    public static void validateRequest(List<Long> requestedOrderIds) {
        if (requestedOrderIds == null || requestedOrderIds.isEmpty() || requestedOrderIds.size() > MAX_ORDERS) {
            throw new IllegalArgumentException("주문은 1건 이상 20건 이하입니다.");
        }
        Set<Long> seen = new HashSet<>();
        for (Long orderId : requestedOrderIds) {
            if (orderId == null || orderId <= 0) {
                throw new IllegalArgumentException("주문 아이디는 양수여야 합니다.");
            }
            requireNew(seen, orderId);
        }
    }

    public boolean hasTarget() {
        return !targets.isEmpty();
    }

    /** 담을 주문 아이디 — 요청 순서. 다른 열린 묶음의 점유를 조회할 키다(제외 주문은 조회하지 않는다). */
    public List<Long> targetOrderIds() {
        return targets.stream().map(PickingSnapshot::orderId).toList();
    }

    /**
     * 다른 열린 출고 묶음이 점유한 대상 주문을 {@link PickingExclusion.Reason#IN_ANOTHER_BATCH} 제외로 옮긴 판정. 대상이 아닌 아이디는 무시한다.
     * 옮길 주문이 없으면 자신을 그대로 돌려준다. 옮긴 주문은 기존 제외 뒤에 요청 순서로 붙는다(응답은 아이디 오름차순이라 순서가 드러나지 않는다).
     * 대상이 모두 옮겨지면 대상 없는 판정이다 — 호출자가 {@link #hasTarget()} 으로 판단한다.
     *
     * @param heldOrderIds 다른 열린 묶음이 점유한 주문 아이디
     */
    public PickingSelection excludingHeld(Set<Long> heldOrderIds) {
        List<PickingSnapshot> available = new ArrayList<>();
        List<PickingExclusion> held = new ArrayList<>();
        for (PickingSnapshot target : targets) {
            if (heldOrderIds.contains(target.orderId())) {
                held.add(new PickingExclusion(target.orderId(), PickingExclusion.Reason.IN_ANOTHER_BATCH));
            } else {
                available.add(target);
            }
        }
        if (held.isEmpty()) {
            return this;
        }
        List<PickingExclusion> nextExclusions = new ArrayList<>(exclusions);
        nextExclusions.addAll(held);
        return new PickingSelection(available, nextExclusions);
    }

    private static void requireNew(Set<Long> seen, long orderId) {
        if (!seen.add(orderId)) {
            throw new IllegalArgumentException("같은 주문을 두 번 담을 수 없습니다.");
        }
    }
}
