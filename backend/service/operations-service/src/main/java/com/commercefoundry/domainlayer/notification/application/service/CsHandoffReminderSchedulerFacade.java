package com.commercefoundry.domainlayer.notification.application.service;

import com.commercefoundry.domainlayer.notification.application.port.in.CsHandoffReminderSchedulerUseCase;
import com.commercefoundry.domainlayer.notification.application.service.processor.CsHandoffReminderObservationProcessor;
import com.commercefoundry.domainlayer.notification.application.service.processor.CsHandoffReminderProcessor;
import com.commercefoundry.domainlayer.notification.application.service.processor.PaymentAnomalyAlertPushProcessor;
import com.commercefoundry.domainlayer.notification.domain.model.CsHandoffReminderPolicy;
import com.commercefoundry.domainlayer.notification.domain.model.CsHandoffWaitingPage;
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
 * 상담 장기 미수락 재알림 한 주기 (#471 PR-2b): 락 → 받는 사람(auth) → support 관측 커서 순회 → 후보마다 판정 · 저장(대화별 트랜잭션) → 커밋 뒤 SSE 전달.
 *
 * <p>원격 호출(auth · support)은 모두 DB 트랜잭션 밖이다. 받는 사람 · 관측이 실패하면 고정 사유만 로그로 남기고 아무것도 저장하지 않는다 — 다음 주기에 처음부터 다시 읽는다.
 * 한 대화의 저장 실패는 그 대화만 건너뛰고 다음 대화로 간다(다음 주기에 다시 후보가 된다). 로그에는 대화 아이디 · 원격 본문 · 예외 원문을 넣지 않는다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CsHandoffReminderSchedulerFacade implements CsHandoffReminderSchedulerUseCase {
    private final CsHandoffReminderObservationProcessor observations;
    private final CsHandoffReminderProcessor reminders;
    private final PaymentAnomalyAlertPushProcessor push;
    private final CsHandoffAlertProperties properties;
    private final Clock clock;

    /**
     * 원격 I/O 가 섞여 Facade 에는 트랜잭션을 걸지 않는다 — 호출자 트랜잭션이 있어도 중단(NOT_SUPPORTED)해 HTTP 동안 커넥션을 쥐지 않고,
     * 대화별 저장 트랜잭션이 커밋된 뒤에만 전달한다.
     */
    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void observe() {
        // 스케줄러는 두 게이트가 다 켜져야 뜨지만, 빈이 다른 경로로 불려도 한쪽만 켜진 조합에서는 아무것도 하지 않는다.
        if (!properties.reminderActive()) {
            return;
        }
        try {
            observations.runLocked(this::collectGuarded);
        } catch (RuntimeException ignored) {
            log.warn("cs_handoff_reminder_failed reason=lock");
        }
    }

    /** 락을 얻은 뒤의 예상 밖 예외를 락 실패와 구분한다 — 예외 원문(원격 본문이 섞일 수 있다)은 남기지 않는다. */
    private void collectGuarded() {
        try {
            collect();
        } catch (RuntimeException ignored) {
            log.warn("cs_handoff_reminder_failed reason=unexpected");
        }
    }

    private void collect() {
        var reminder = properties.reminder();
        CsHandoffReminderPolicy policy = reminder.policy();
        List<Long> recipients;
        try {
            recipients = observations.recipients();
        } catch (RuntimeException ignored) {
            // 실제 auth 어댑터는 0명 · 1,000명 초과도 RECIPIENTS_UNAVAILABLE 로 던진다.
            log.warn("cs_handoff_reminder_failed reason=recipient");
            return;
        }
        List<CsHandoffWaitingPage> pages;
        try {
            pages = observations.scan(policy.minWaitMinutes(), reminder.pageSize(), reminder.maxPages());
        } catch (RuntimeException ignored) {
            log.warn("cs_handoff_reminder_failed reason=observation");
            return;
        }
        if (pages.getLast().hasMore()) {
            // 오래 기다린 순이라 읽은 범위(가장 오래된 대기)만 판정한다. 남은 대기는 다음 주기에도 이 뒤에 있다 — 상한 · 페이지 크기를 검토한다.
            log.warn("cs_handoff_reminder_truncated reason=page_limit maxPages={}", reminder.maxPages());
        }
        remindAll(policy, policy.dueConversationIds(pages), recipients);
    }

    private void remindAll(CsHandoffReminderPolicy policy, List<Long> due, List<Long> recipients) {
        int reminded = 0;
        int failed = 0;
        int undelivered = 0;
        for (long conversationId : due) {
            List<Notification> saved;
            try {
                saved = reminders.remind(conversationId, recipients, clock.instant(), policy.interval());
            } catch (RuntimeException ignored) {
                // 처음 보는 대화의 동시 INSERT 충돌 · DB 오류 — 이 대화만 건너뛴다. 아무것도 커밋되지 않았으니 다음 주기에 다시 판정한다.
                failed++;
                continue;
            }
            if (saved.isEmpty()) {
                continue;
            }
            reminded++;
            try {
                // 대화 하나 × 받는 사람(최대 1,000)이라 전달 배치 상한(5,000) 안이다. 최선 전달이며 실패해도 저장을 되돌리지 않는다 — 목록 조회로 따라잡는다.
                push.enqueue(saved);
            } catch (RuntimeException ignored) {
                undelivered++;
            }
        }
        if (failed > 0) {
            log.warn("cs_handoff_reminder_failed reason=storage conversations={}", failed);
        }
        if (undelivered > 0) {
            log.warn("cs_handoff_reminder_push_unavailable conversations={}; persisted notifications remain available", undelivered);
        }
        if (reminded > 0) {
            log.info("cs_handoff_reminder_sent conversations={} candidates={}", reminded, due.size());
        }
    }
}
