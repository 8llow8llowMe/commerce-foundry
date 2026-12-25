package com.commercefoundry.domainlayer.operationsassistant.adapter.out.lock;

import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantFindingScanLockPort;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import com.commercefoundry.global.properties.AssistantFindingProperties;
import java.time.Clock;
import java.time.Duration;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.core.SimpleLock;
import org.springframework.stereotype.Component;

/**
 * 종류별 ShedLock — 미출고 {@code operations-assistant-finding-scan}(P1-3 이름 그대로), 미처리 반품 {@code operations-assistant-finding-scan-unresolved-return},
 * 결제 결과 미확정 {@code operations-assistant-finding-scan-payment-unknown-stuck}, 반복 취소 회원 {@code operations-assistant-finding-scan-repeated-cancellation},
 * 고액 주문 {@code operations-assistant-finding-scan-high-value-order},
 * 같은 배송지 여러 계정 {@code operations-assistant-finding-scan-shared-shipping-address},
 * 결제 실패 급증 {@code operations-assistant-finding-scan-payment-failure-spike} (ShedLock {@code name} 열 64자 이하).
 * lease 만료가 직렬화를 보장하지 않으므로 저장 쪽(종류별 스캔 행 NOWAIT · 관측 시각 증가)이 겹친 스캔을 다시 걸러낸다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AssistantFindingScanLockAdapter implements AssistantFindingScanLockPort {

    static final String LOCK_NAME = "operations-assistant-finding-scan";
    static final String UNRESOLVED_RETURN_LOCK_NAME = "operations-assistant-finding-scan-unresolved-return";
    static final String PAYMENT_UNKNOWN_STUCK_LOCK_NAME = "operations-assistant-finding-scan-payment-unknown-stuck";
    static final String REPEATED_CANCELLATION_LOCK_NAME = "operations-assistant-finding-scan-repeated-cancellation";
    static final String HIGH_VALUE_ORDER_LOCK_NAME = "operations-assistant-finding-scan-high-value-order";
    static final String SHARED_SHIPPING_ADDRESS_LOCK_NAME = "operations-assistant-finding-scan-shared-shipping-address";
    static final String PAYMENT_FAILURE_SPIKE_LOCK_NAME = "operations-assistant-finding-scan-payment-failure-spike";

    private final LockProvider locks;
    private final Clock clock;
    private final AssistantFindingProperties properties;

    @Override
    public void runLocked(AssistantFindingType type, Runnable action) {
        var lock = locks.lock(new LockConfiguration(clock.instant(), lockName(type), properties.scan().lockAtMost(), Duration.ZERO));
        if (lock.isEmpty()) {
            log.info("assistant_finding_scan_skipped type={} reason=lock_busy", type);
            return;
        }
        try {
            action.run();
        } finally {
            unlock(lock.get());
        }
    }

    /** 종류를 더하면 여기서 락 이름을 정해야 컴파일된다. 미출고는 P1-3 배포 문서의 이름을 그대로 쓴다. */
    static String lockName(AssistantFindingType type) {
        return switch (type) {
            case OVERDUE_FULFILLMENT -> LOCK_NAME;
            case UNRESOLVED_RETURN -> UNRESOLVED_RETURN_LOCK_NAME;
            case PAYMENT_UNKNOWN_STUCK -> PAYMENT_UNKNOWN_STUCK_LOCK_NAME;
            case REPEATED_CANCELLATION -> REPEATED_CANCELLATION_LOCK_NAME;
            case HIGH_VALUE_ORDER -> HIGH_VALUE_ORDER_LOCK_NAME;
            case SHARED_SHIPPING_ADDRESS -> SHARED_SHIPPING_ADDRESS_LOCK_NAME;
            case PAYMENT_FAILURE_SPIKE -> PAYMENT_FAILURE_SPIKE_LOCK_NAME;
        };
    }

    /** 스캔이 이미 끝난 뒤의 해제 실패는 스캔 실패로 올리지 않는다 — lease 는 lock-at-most 뒤 저절로 풀린다. */
    private static void unlock(SimpleLock lock) {
        try {
            lock.unlock();
        } catch (RuntimeException ignored) {
            log.warn("assistant_finding_scan_unlock_failed");
        }
    }
}
