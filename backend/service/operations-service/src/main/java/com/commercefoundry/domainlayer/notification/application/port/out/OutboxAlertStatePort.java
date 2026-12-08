package com.commercefoundry.domainlayer.notification.application.port.out;

import com.commercefoundry.domainlayer.notification.domain.model.OutboxAlertState;
import java.util.Optional;

/**
 * 관측 사고 워터마크 ({@code operations.outbox_alert_state}) — 관측 원천마다 한 행이다. 원천 이름은 허용 목록뿐이다
 * ({@link #PAYMENT} · {@link #ORDER} #477, {@link #RESTORE_AGING} · {@link #RESTORE_HELD} #808, {@link #REFUND_RECORDING} #727). 인자 없는 메서드는 결제 outbox 원천이다.
 */
public interface OutboxAlertStatePort {
    String PAYMENT = "PAYMENT";
    String ORDER = "ORDER";
    String RESTORE_AGING = "RESTORE_AGING";
    String RESTORE_HELD = "RESTORE_HELD";
    String REFUND_RECORDING = "REFUND_RECORDING";

    /** 원천의 행을 NOWAIT 로 잠근다. 없으면 빈 값(첫 관측). */
    Optional<OutboxAlertState> findLocked(String source);

    /** 첫 관측이면 INSERT(경쟁하면 트랜잭션 전체가 실패한다), 아니면 잠근 행을 바꾼다. */
    void save(String source, OutboxAlertState state, boolean firstObservation);

    default Optional<OutboxAlertState> findLocked() {
        return findLocked(PAYMENT);
    }

    default void save(OutboxAlertState state, boolean firstObservation) {
        save(PAYMENT, state, firstObservation);
    }
}
