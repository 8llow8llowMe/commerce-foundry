package com.commercefoundry.domainlayer.notification.adapter.out.persistence;

import com.commercefoundry.domainlayer.notification.adapter.out.persistence.entity.CsHandoffAlertEntity;
import com.commercefoundry.domainlayer.notification.adapter.out.persistence.entity.CsHandoffAlertWindowEntity;
import com.commercefoundry.domainlayer.notification.adapter.out.persistence.repository.CsHandoffAlertRepository;
import com.commercefoundry.domainlayer.notification.adapter.out.persistence.repository.CsHandoffAlertWindowRepository;
import com.commercefoundry.domainlayer.notification.application.port.out.CsHandoffAlertPort;
import java.time.Duration;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class CsHandoffAlertAdapter implements CsHandoffAlertPort {
    private final CsHandoffAlertRepository alerts;
    private final CsHandoffAlertWindowRepository windows;

    @Override
    public boolean exists(long handoffId) {
        return alerts.existsById(handoffId);
    }

    @Override
    public boolean claim(long conversationId, Instant now, Duration window) {
        if (windows.claimIfOlder(conversationId, now, now.minus(window)) == 1) {
            return true;
        }
        if (windows.existsById(conversationId)) {
            return false;
        }
        windows.saveAndFlush(CsHandoffAlertWindowEntity.builder().conversationId(conversationId).lastNotifiedAt(now).build());
        return true;
    }

    @Override
    public void record(long handoffId, long conversationId, boolean notified, Instant requestedAt) {
        alerts.saveAndFlush(CsHandoffAlertEntity.builder().handoffId(handoffId).conversationId(conversationId).notified(notified)
            .requestedAt(requestedAt).build());
    }
}
