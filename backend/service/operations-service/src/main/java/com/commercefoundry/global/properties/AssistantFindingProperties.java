package com.commercefoundry.global.properties;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 운영 비서 업무 할 일 탐지 설정 (#224 P1-3 · P2 · P3-1 PR-C · P3-2 · 고액 주문 · 같은 배송지 여러 계정 · 결제 실패 급증, {@code operations-assistant.md} "업무 할 일 탐지 실행"). <b>기본 OFF</b> — 스캔 플래그와 그 종류의 플래그가
 * 모두 켜져야 그 종류의 탐지가 돈다. 값이 빠지면 아래 기본값을 쓰고, 범위를 벗어나면 기동하지 않는다.
 *
 * @param scan 정기 스캔(스케줄러 · ShedLock)
 * @param overdueFulfillment 결제 승인 뒤 기준 시간이 지나도록 출고되지 않은 주문 탐지
 * @param unresolvedReturn 접수 · 승인 뒤 기준 시간이 지나도록 끝나지 않았거나 환불 · 재고 복원에 실패한 반품 탐지 (#224 P2)
 * @param paymentUnknownStuck 승인 요청 뒤 기준 시간이 지나도록 결과가 확정되지 않은 결제 · 수동 검토 결제 탐지 (#224 P3-1 PR-C, 알림 없는 목록 전용)
 * @param repeatedCancellation 최근 기간에 여러 주문에서 결제 후 취소를 접수한 회원 탐지 (#224 P3-2)
 * @param highValueOrder 결제 금액이 통화별 기준 이상인 출고 전 주문 탐지 (#224)
 * @param sharedShippingAddress 최근 기간에 여러 회원이 함께 쓴 배송지 탐지 (#224)
 * @param paymentFailureSpike 최근 기간에 통화별 결제 승인 실패가 기준을 넘었는지 보는 탐지 (#224)
 */
@ConfigurationProperties("operations.assistant.findings")
public record AssistantFindingProperties(
    Scan scan, OverdueFulfillment overdueFulfillment, UnresolvedReturn unresolvedReturn, PaymentUnknownStuck paymentUnknownStuck,
    RepeatedCancellation repeatedCancellation, HighValueOrder highValueOrder, SharedShippingAddress sharedShippingAddress,
    PaymentFailureSpike paymentFailureSpike
) {

    /**
     * 한 스캔 원천 상한(쪽 크기 × 쪽 수). 저장 트랜잭션(15초)이 결과 행 INSERT · 알림 표시 UPDATE 와 수신자(최대 1,000명) 알림 INSERT 를
     * 한 건씩 보내도(JDBC 배치 없음) 시간 안에 들게 묶는다 — 근거는 {@code operations-assistant.md} "저장 트랜잭션 시간 상한".
     */
    public static final int MAX_ITEMS_PER_SCAN = 1_000;
    /**
     * 원천(order overdue-fulfillment-candidates · unresolved-return-review-candidates · repeated-cancellation-members · high-value-review-candidates,
     * payment unknown-candidates) 한 쪽 상한. order shared-shipping-address-groups 는 한 번에 읽으려고 전용 상한(500)을 쓴다.
     */
    public static final int MAX_PAGE_SIZE = 50;

    public AssistantFindingProperties {
        scan = scan == null ? new Scan(false, null, null, null) : scan;
        overdueFulfillment = overdueFulfillment == null ? new OverdueFulfillment(false, null, null, null, null, null) : overdueFulfillment;
        unresolvedReturn = unresolvedReturn == null ? new UnresolvedReturn(false, null, null, null, null, null, null) : unresolvedReturn;
        paymentUnknownStuck = paymentUnknownStuck == null ? new PaymentUnknownStuck(false, null, null) : paymentUnknownStuck;
        repeatedCancellation = repeatedCancellation == null ? new RepeatedCancellation(false, null, null, null) : repeatedCancellation;
        highValueOrder = highValueOrder == null ? new HighValueOrder(false, null, null, null, null) : highValueOrder;
        sharedShippingAddress = sharedShippingAddress == null ? new SharedShippingAddress(false, null, null, null) : sharedShippingAddress;
        paymentFailureSpike = paymentFailureSpike == null ? new PaymentFailureSpike(false, null, null, null, null) : paymentFailureSpike;
    }

    /**
     * @param enabled 스케줄러 등록 여부. 꺼져 있으면 스케줄러 빈 · 전용 스레드를 만들지 않는다
     * @param initialDelay 기동 뒤 첫 스캔까지(1초~1일, 기본 2분)
     * @param fixedDelay 스캔이 끝난 뒤 다음 스캔까지(1초~1일, 기본 10분)
     * @param lockAtMost ShedLock 최대 보유(1초~30분, 기본 5분). 넘겨 겹친 스캔은 저장 쪽(스캔 행 NOWAIT · 관측 시각 증가)이 다시 거른다
     */
    public record Scan(boolean enabled, Duration initialDelay, Duration fixedDelay, Duration lockAtMost) {

        public Scan {
            initialDelay = bounded(initialDelay, Duration.ofMinutes(2), Duration.ofSeconds(1), Duration.ofDays(1), "initial-delay");
            fixedDelay = bounded(fixedDelay, Duration.ofMinutes(10), Duration.ofSeconds(1), Duration.ofDays(1), "fixed-delay");
            lockAtMost = bounded(lockAtMost, Duration.ofMinutes(5), Duration.ofSeconds(1), Duration.ofMinutes(30), "lock-at-most");
        }
    }

    /**
     * @param enabled 미출고 탐지 여부
     * @param threshold 결제 승인 뒤 기준 시간(1분~30일, 분 단위, 기본 48시간). 알림 제목에 시간 · 분으로 보인다
     * @param lookback 조회 기간(1시간~31일, 기본 31일 — 원천 계약의 창 상한). 이보다 오래된 미출고 결과는 EXPIRED 로 닫힌다
     * @param pageSize 원천 한 쪽(1~50, 기본 50)
     * @param maxPages 쪽 수 상한(1 이상, 기본 10). 쪽 크기 × 쪽 수는 {@link #MAX_ITEMS_PER_SCAN} 이하
     * @param reminderInterval 남은 미출고 재알림 간격(0 이면 재알림 없음 — 기본, 아니면 1분~30일). 새 결과 알림과 별개다
     */
    public record OverdueFulfillment(
        boolean enabled, Duration threshold, Duration lookback, Integer pageSize, Integer maxPages, Duration reminderInterval
    ) {

        public OverdueFulfillment {
            threshold = bounded(threshold, Duration.ofHours(48), Duration.ofMinutes(1), Duration.ofDays(30), "threshold");
            if (threshold.toSecondsPart() != 0 || threshold.toNanosPart() != 0) {
                throw new IllegalArgumentException("운영 비서 미출고 기준 시간은 분 단위여야 합니다.");
            }
            lookback = bounded(lookback, Duration.ofDays(31), Duration.ofHours(1), Duration.ofDays(31), "lookback");
            pageSize = pageSize == null ? MAX_PAGE_SIZE : pageSize;
            maxPages = maxPages == null ? 10 : maxPages;
            if (pageSize < 1 || pageSize > MAX_PAGE_SIZE || maxPages < 1 || (long) pageSize * maxPages > MAX_ITEMS_PER_SCAN) {
                throw new IllegalArgumentException("운영 비서 미출고 탐지 쪽 크기 · 쪽 수가 허용 범위를 벗어났습니다.");
            }
            reminderInterval = reminderInterval == null ? Duration.ZERO : reminderInterval;
            if (!reminderInterval.isZero()) {
                bounded(reminderInterval, null, Duration.ofMinutes(1), Duration.ofDays(30), "reminder-interval");
            }
        }

        /** 재알림을 켰는가(간격 0 이면 꺼짐). */
        public boolean remindersEnabled() {
            return !reminderInterval.isZero();
        }
    }

    /**
     * 미처리 반품 탐지 (#224 P2). 원천(order {@code unresolved-return-review-candidates})의 범위는 반품 접수 시각이라, 창은 접수 시각으로
     * {@code [관측 − 1분 − 조회 기간, 관측 − 1분)} 이고 상태별 기준은 행마다 본다 — 접수는 접수 시각, 환불 · 복원 대기는 승인 시각, 종결 실패는 기준 없이 바로.
     *
     * @param enabled 미처리 반품 탐지 여부
     * @param requestedThreshold 접수(REQUESTED) 뒤 기준 시간(1분~30일, 분 단위, 기본 48시간)
     * @param pendingThreshold 승인 뒤 환불 · 재고 복원 대기(APPROVED · REFUNDED) 기준 시간(1분~30일, 분 단위, 기본 24시간)
     * @param lookback 접수 시각 조회 기간(1시간~31일, 기본 31일 — 원천 계약의 창 상한). 이보다 먼저 접수된 미처리 반품 결과는 EXPIRED 로 닫힌다
     * @param pageSize 원천 한 쪽(1~50, 기본 50)
     * @param maxPages 쪽 수 상한(1 이상, 기본 10). 쪽 크기 × 쪽 수는 {@link #MAX_ITEMS_PER_SCAN} 이하 — 기준 전인 반품도 순회에 들어 상한을 쓴다
     * @param reminderInterval 남은 미처리 반품 재알림 간격(0 이면 재알림 없음 — 기본, 아니면 1분~30일)
     */
    public record UnresolvedReturn(
        boolean enabled, Duration requestedThreshold, Duration pendingThreshold, Duration lookback, Integer pageSize, Integer maxPages,
        Duration reminderInterval
    ) {

        public UnresolvedReturn {
            requestedThreshold = minutes(bounded(requestedThreshold, Duration.ofHours(48), Duration.ofMinutes(1), Duration.ofDays(30), "requested-threshold"),
                "requested-threshold");
            pendingThreshold = minutes(bounded(pendingThreshold, Duration.ofHours(24), Duration.ofMinutes(1), Duration.ofDays(30), "pending-threshold"),
                "pending-threshold");
            lookback = bounded(lookback, Duration.ofDays(31), Duration.ofHours(1), Duration.ofDays(31), "lookback");
            // 창은 접수 시각 축이라 기준 시간보다 짧으면 그 상태는 영영 기준에 닿지 않는다 — 조용히 탐지가 줄지 않게 기동을 막는다.
            if (lookback.compareTo(requestedThreshold) <= 0 || lookback.compareTo(pendingThreshold) <= 0) {
                throw new IllegalArgumentException("운영 비서 미처리 반품 탐지 lookback 은 requested-threshold · pending-threshold 보다 길어야 합니다.");
            }
            pageSize = pageSize == null ? MAX_PAGE_SIZE : pageSize;
            maxPages = maxPages == null ? 10 : maxPages;
            if (pageSize < 1 || pageSize > MAX_PAGE_SIZE || maxPages < 1 || (long) pageSize * maxPages > MAX_ITEMS_PER_SCAN) {
                throw new IllegalArgumentException("운영 비서 미처리 반품 탐지 쪽 크기 · 쪽 수가 허용 범위를 벗어났습니다.");
            }
            reminderInterval = reminderInterval == null ? Duration.ZERO : reminderInterval;
            if (!reminderInterval.isZero()) {
                bounded(reminderInterval, null, Duration.ofMinutes(1), Duration.ofDays(30), "reminder-interval");
            }
        }

        /** 재알림을 켰는가(간격 0 이면 꺼짐). */
        public boolean remindersEnabled() {
            return !reminderInterval.isZero();
        }
    }

    /**
     * 결제 결과 미확정(UNKNOWN) 장기 체류 탐지 (#224 P3-1 PR-C). 원천(payment {@code unknown-candidates})의 범위는 마지막 승인 요청 시작 시각이라, 창은 그 시각으로
     * {@code [관측 − 1분 − 조회 기간, 관측 − 1분)} 이다. 수동 검토(MANUAL_REVIEW)는 기준 없이 바로, 그 밖의 사유는 승인 요청 뒤 {@code threshold} 가 지나면 탐지한다.
     * 알림이 없는 목록 전용이라 재알림 · 쪽 설정을 두지 않는다(쪽 크기 50 × 10쪽 고정).
     *
     * @param enabled 결제 결과 미확정 장기 체류 탐지 여부
     * @param threshold 승인 요청 뒤 기준 시간(1분~30일, 기본 1시간). 수동 검토에는 쓰지 않는다
     * @param lookback 승인 요청 시작 시각 조회 기간(1시간~366일, 기본 90일 — 원천 계약의 창 상한 366일 이하). 이보다 먼저 승인 요청된 결과는 EXPIRED 로 닫힌다.
     *     기준 시간 이하이면 수동 검토가 아닌 결제는 영영 기준에 닿지 않으므로 기동하지 않는다
     */
    public record PaymentUnknownStuck(boolean enabled, Duration threshold, Duration lookback) {

        public PaymentUnknownStuck {
            threshold = bounded(threshold, Duration.ofHours(1), Duration.ofMinutes(1), Duration.ofDays(30), "payment-unknown-stuck.threshold");
            lookback = bounded(lookback, Duration.ofDays(90), Duration.ofHours(1), Duration.ofDays(366), "payment-unknown-stuck.lookback");
            if (lookback.compareTo(threshold) <= 0) {
                throw new IllegalArgumentException("운영 비서 결제 결과 미확정 탐지 lookback 은 threshold 보다 길어야 합니다.");
            }
        }
    }

    /**
     * 반복 취소 회원 탐지 (#224 P3-2). 원천(order {@code repeated-cancellation-members})은 취소 클레임 접수 시각 창 {@code [관측 − window, 관측 − 1분)} 에서
     * 서로 다른 주문에 결제 후 취소를 <b>접수</b>한(거절 포함) 수가 {@code minOrders} 이상인 회원을 회원 아이디 keyset 으로 준다. 쪽 크기 50 × 10쪽 고정이다.
     *
     * @param enabled 반복 취소 회원 탐지 여부
     * @param window 취소 접수 시각 창 길이(1일~31일, 분 단위, 기본 30일 — 원천 계약의 창 상한 31일 이하). 알림 제목에 "30일" 로 보인다
     * @param minOrders 반복으로 보는 서로 다른 취소 접수 주문 수 하한(2~100, 기본 3 — 원천 계약 범위)
     * @param reminderInterval 남은 반복 취소 회원 재알림 간격(0 이면 재알림 없음 — 기본, 아니면 1분~30일). 미처리 반품과 같은 규칙이다
     */
    public record RepeatedCancellation(boolean enabled, Duration window, Integer minOrders, Duration reminderInterval) {

        public RepeatedCancellation {
            window = minutes(bounded(window, Duration.ofDays(30), Duration.ofDays(1), Duration.ofDays(31), "repeated-cancellation.window"),
                "repeated-cancellation.window");
            minOrders = minOrders == null ? 3 : minOrders;
            if (minOrders < 2 || minOrders > 100) {
                throw new IllegalArgumentException("운영 비서 반복 취소 회원 탐지 min-orders 는 2~100이어야 합니다.");
            }
            reminderInterval = reminderInterval == null ? Duration.ZERO : reminderInterval;
            if (!reminderInterval.isZero()) {
                bounded(reminderInterval, null, Duration.ofMinutes(1), Duration.ofDays(30), "repeated-cancellation.reminder-interval");
            }
        }

        /** 재알림을 켰는가(간격 0 이면 꺼짐). */
        public boolean remindersEnabled() {
            return !reminderInterval.isZero();
        }
    }

    /**
     * 고액 주문 탐지 (#224). 원천(order {@code high-value-review-candidates})은 주문 생성 시각 창 {@code [관측 − lookback, 관측 − 1분)} 에서 결제가 끝났고 아직 출고 전이며
     * 결제 금액(배송비 포함)이 그 주문 통화의 하한 이상인 주문을 주문 아이디 keyset 으로 준다. 통화를 섞어 비교하지 않는다. 쪽 크기 50 × 10쪽 고정이다.
     *
     * @param enabled 고액 주문 탐지 여부
     * @param lookback 주문 생성 시각 조회 기간(1일~31일, 분 단위, 기본 31일 — 원천 계약의 창 상한). 이보다 먼저 만든 주문의 결과는 EXPIRED 로 닫힌다
     * @param minKrwAmount KRW 주문의 결제 금액 하한(원, 1 이상, 기본 1,000,000)
     * @param minUsdAmount USD 주문의 결제 금액 하한(<b>센트</b>, 1 이상, 기본 100,000 = 1,000달러)
     * @param reminderInterval 남은 고액 주문 재알림 간격(0 이면 재알림 없음 — 기본, 아니면 1분~30일). 다른 종류와 같은 규칙이다
     */
    public record HighValueOrder(boolean enabled, Duration lookback, Long minKrwAmount, Long minUsdAmount, Duration reminderInterval) {

        public HighValueOrder {
            lookback = minutes(bounded(lookback, Duration.ofDays(31), Duration.ofDays(1), Duration.ofDays(31), "high-value-order.lookback"),
                "high-value-order.lookback");
            minKrwAmount = minKrwAmount == null ? 1_000_000L : minKrwAmount;
            minUsdAmount = minUsdAmount == null ? 100_000L : minUsdAmount;
            if (minKrwAmount < 1 || minUsdAmount < 1) {
                throw new IllegalArgumentException("운영 비서 고액 주문 탐지 min-krw-amount · min-usd-amount 는 최소 화폐 단위로 1 이상이어야 합니다.");
            }
            reminderInterval = reminderInterval == null ? Duration.ZERO : reminderInterval;
            if (!reminderInterval.isZero()) {
                bounded(reminderInterval, null, Duration.ofMinutes(1), Duration.ofDays(30), "high-value-order.reminder-interval");
            }
        }

        /** 재알림을 켰는가(간격 0 이면 꺼짐). */
        public boolean remindersEnabled() {
            return !reminderInterval.isZero();
        }
    }

    /**
     * 같은 배송지 여러 계정 탐지 (#224). 원천(order {@code shared-shipping-address-groups})은 주문 생성 시각 창 {@code [관측 − window, 관측 − 1분)} 의 결제된 주문을
     * 배송지로 묶어 서로 다른 회원이 {@code minMembers} 명 이상인 묶음을 대표 주문 아이디 keyset 으로 준다. 한 번에 최대 500묶음을 읽는다(고정).
     *
     * @param enabled 같은 배송지 여러 계정 탐지 여부
     * @param window 주문 생성 시각 조회 기간(1일~31일, 분 단위, 기본 30일). 알림 제목에 쓴다
     * @param minMembers 한 배송지의 서로 다른 회원 수 하한(3~100, 기본 3). 2 는 받지 않는다 —
     *     운영자가 본인 계정 하나로 가려진 다른 고객의 상세 주소를 맞혀 볼 수 있다
     * @param reminderInterval 남은 묶음 재알림 간격(0 이면 재알림 없음 — 기본, 아니면 1분~30일). 다른 종류와 같은 규칙이다
     */
    public record SharedShippingAddress(boolean enabled, Duration window, Integer minMembers, Duration reminderInterval) {

        public SharedShippingAddress {
            window = minutes(bounded(window, Duration.ofDays(30), Duration.ofDays(1), Duration.ofDays(31), "shared-shipping-address.window"),
                "shared-shipping-address.window");
            minMembers = minMembers == null ? 3 : minMembers;
            if (minMembers < 3 || minMembers > 100) {
                throw new IllegalArgumentException("운영 비서 같은 배송지 여러 계정 탐지 min-members 는 3~100이어야 합니다.");
            }
            reminderInterval = reminderInterval == null ? Duration.ZERO : reminderInterval;
            if (!reminderInterval.isZero()) {
                bounded(reminderInterval, null, Duration.ofMinutes(1), Duration.ofDays(30), "shared-shipping-address.reminder-interval");
            }
        }

        /** 재알림을 켰는가(간격 0 이면 꺼짐). */
        public boolean remindersEnabled() {
            return !reminderInterval.isZero();
        }
    }

    /**
     * 결제 실패 급증 탐지 (#224). 원천(payment {@code approval-outcomes})은 승인 요청 시작 시각 창 {@code [관측 − window, 관측 − 1분)} 의 통화별 실패 · 승인 주문 수를 한 번에 준다.
     * 통화마다 실패 주문이 {@code minFailedOrders} 건 이상이고 실패율(실패 ÷ (실패 + 승인))이 {@code minFailureRatePercent} % 이상이면 탐지한다.
     *
     * @param enabled 결제 실패 급증 탐지 여부
     * @param window 승인 요청 시작 시각 집계 기간(15분~24시간 — 상한은 원천 계약의 창 상한, 분 단위, 기본 1시간). 알림 제목에 쓴다
     * @param minFailedOrders 실패 주문 수 하한(2~10,000, 기본 10). 거래가 적을 때 한두 건의 실패로 알리지 않게 한다
     * @param minFailureRatePercent 실패율 하한(1~100 %, 기본 50)
     * @param reminderInterval 이어지는 급증 재알림 간격(0 이면 재알림 없음 — 기본, 아니면 1분~30일). 다른 종류와 같은 규칙이다
     */
    public record PaymentFailureSpike(
        boolean enabled, Duration window, Integer minFailedOrders, Integer minFailureRatePercent, Duration reminderInterval
    ) {

        /**
         * 집계 기간 하한. 창 끝이 관측보다 1분 이르므로 기간이 기본 스캔 간격(10분)과 같으면 주기마다 1분이 어느 창에도 들지 않는다 — 간격 + 1분보다 길게, 실행 시간 여유를 두어 15분이다.
         * 스캔 간격({@code scan.fixed-delay})을 늘리면 기간도 그 간격보다 1분 넘게 길게 잡아야 한다.
         */
        static final Duration MIN_WINDOW = Duration.ofMinutes(15);

        public PaymentFailureSpike {
            window = minutes(bounded(window, Duration.ofHours(1), MIN_WINDOW, Duration.ofHours(24), "payment-failure-spike.window"),
                "payment-failure-spike.window");
            minFailedOrders = minFailedOrders == null ? 10 : minFailedOrders;
            if (minFailedOrders < 2 || minFailedOrders > 10_000) {
                throw new IllegalArgumentException("운영 비서 결제 실패 급증 탐지 min-failed-orders 는 2~10000이어야 합니다.");
            }
            minFailureRatePercent = minFailureRatePercent == null ? 50 : minFailureRatePercent;
            if (minFailureRatePercent < 1 || minFailureRatePercent > 100) {
                throw new IllegalArgumentException("운영 비서 결제 실패 급증 탐지 min-failure-rate-percent 는 1~100이어야 합니다.");
            }
            reminderInterval = reminderInterval == null ? Duration.ZERO : reminderInterval;
            if (!reminderInterval.isZero()) {
                bounded(reminderInterval, null, Duration.ofMinutes(1), Duration.ofDays(30), "payment-failure-spike.reminder-interval");
            }
        }

        /** 재알림을 켰는가(간격 0 이면 꺼짐). */
        public boolean remindersEnabled() {
            return !reminderInterval.isZero();
        }
    }

    /** 알림 제목에 "48시간" · "90분" 으로 보이므로 분 단위만 받는다. */
    private static Duration minutes(Duration value, String name) {
        if (value.toSecondsPart() != 0 || value.toNanosPart() != 0) {
            throw new IllegalArgumentException("운영 비서 탐지 설정 " + name + " 은(는) 분 단위여야 합니다.");
        }
        return value;
    }

    private static Duration bounded(Duration value, Duration defaultValue, Duration minimum, Duration maximum, String name) {
        value = value == null ? defaultValue : value;
        if (value == null || value.compareTo(minimum) < 0 || value.compareTo(maximum) > 0) {
            throw new IllegalArgumentException("운영 비서 탐지 설정 " + name + " 이(가) 허용 범위를 벗어났습니다.");
        }
        return value;
    }
}
