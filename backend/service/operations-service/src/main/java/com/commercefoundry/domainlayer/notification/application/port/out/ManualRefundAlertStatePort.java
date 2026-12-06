package com.commercefoundry.domainlayer.notification.application.port.out;

import com.commercefoundry.domainlayer.notification.domain.model.ManualRefundAlertPolicy.State;
import java.util.Optional;

public interface ManualRefundAlertStatePort {
    Optional<State> findLocked();

    void insertInitial(State state);

    void updateLocked(State state);
}
