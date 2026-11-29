package com.commercefoundry.domainlayer.notification.application.service;

import com.commercefoundry.domainlayer.notification.application.command.ConversationHandoffAlertCommand;
import com.commercefoundry.domainlayer.notification.application.port.in.ConversationHandoffAlertUseCase;
import com.commercefoundry.domainlayer.notification.application.service.processor.ConversationHandoffAlertProcessor;
import com.commercefoundry.domainlayer.notification.application.service.processor.PaymentAnomalyAlertPushProcessor;
import com.commercefoundry.domainlayer.notification.domain.model.Notification;
import com.commercefoundry.global.properties.CsHandoffAlertProperties;
import java.time.Clock;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 상담원 이관 알림 한 건 (#471-B2): 받는 사람 조회(auth, 트랜잭션 밖) → 판정 · 기록 · 알림 저장(한 트랜잭션) → 커밋 뒤 화면 전달.
 *
 * <p>받는 사람 조회 · 저장이 실패하면 예외를 그대로 던진다 — 컨슈머가 재시도하고 다 쓰면 DLT 로 보낸다. 전달 실패는 저장된 알림이 남아 있어 로그만 남긴다.
 * 로그에는 아이디 · 원격 본문 · 예외 원문을 넣지 않는다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ConversationHandoffAlertFacade implements ConversationHandoffAlertUseCase {
    private final ConversationHandoffAlertProcessor processor;
    private final PaymentAnomalyAlertPushProcessor push;
    private final CsHandoffAlertProperties properties;
    private final Clock clock;

    /** 원격 호출이 섞여 Facade 에는 트랜잭션을 걸지 않는다 — HTTP 동안 커넥션을 쥐지 않고, 저장 트랜잭션이 커밋된 뒤에만 전달한다. */
    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void receive(ConversationHandoffAlertCommand command) {
        List<Long> recipients = processor.recipients();
        List<Notification> saved = processor.record(command, recipients, clock.instant(), properties.suppressionWindow());
        if (saved.isEmpty()) {
            return;
        }
        try {
            push.enqueue(saved);
        } catch (RuntimeException ignored) {
            log.warn("cs_handoff_alert_push_unavailable; persisted notifications remain available");
        }
    }
}
