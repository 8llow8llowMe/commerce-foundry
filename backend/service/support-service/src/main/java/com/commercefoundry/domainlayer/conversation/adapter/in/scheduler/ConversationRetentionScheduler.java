package com.commercefoundry.domainlayer.conversation.adapter.in.scheduler;

import com.commercefoundry.common.exception.RedactedThrowable;
import com.commercefoundry.domainlayer.conversation.application.info.ConversationRetentionBatchInfo;
import com.commercefoundry.domainlayer.conversation.application.info.ConversationRetentionBatchInfo.Counts;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationRetentionSchedulerUseCase;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionCutoffs;
import com.commercefoundry.global.config.SupportRetentionLock;
import com.commercefoundry.global.properties.SupportRetentionProperties;
import com.commercefoundry.global.properties.SupportRetentionProperties.Mode;
import java.time.Clock;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.event.Level;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 보존 기간이 지난 상담 메시지 본문을 정리한다(#470). 경계 시각은 실행마다 한 번 정하고, 묶음마다 다른 트랜잭션으로 후보가 없을 때까지 잇는다.
 * 한 묶음이 실패하면 그 실행은 멈추고 다음 주기가 남은 대화를 처음부터 다시 집는다 — 이미 지운 대화는 후보가 아니라 두 번 지우지 않는다.
 *
 * <p>로그에는 건수만 남긴다. 본문 · 대화 아이디 · 회원 아이디 · 예외 메시지를 남기지 않는다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnBooleanProperty("support.retention.enabled")
public class ConversationRetentionScheduler {

    private final ConversationRetentionSchedulerUseCase useCase;
    private final SupportRetentionLock lock;
    private final SupportRetentionProperties properties;
    private final Clock clock;

    @Scheduled(cron = "${support.retention.cron}", zone = "Asia/Seoul", scheduler = "supportRetentionTaskScheduler")
    public void cleanUp() {
        try {
            if (!lock.runIfAcquired(properties.lockAtMostFor(), this::run)) {
                log.info("support retention skipped. reason=already-running");
            }
        } catch (RuntimeException exception) {
            // 스프링 기본 처리기에 넘기면 예외 메시지가 그대로 로그에 남는다
            log.error("support retention lock failed. error={}", exception.getClass().getSimpleName(), RedactedThrowable.of(exception));
        }
    }

    private void run() {
        Progress progress = new Progress();
        RuntimeException failure = null;
        try {
            sweep(progress);
        } catch (RuntimeException exception) {
            progress.stop = Stop.FAILED;
            failure = exception;
        }
        report(progress, failure);
    }

    private void sweep(Progress progress) {
        Instant startedAt = clock.instant();
        Instant deadline = startedAt.plus(properties.maxRunTime());
        ConversationRetentionCutoffs cutoffs = properties.cutoffsAt(startedAt);
        long cursor = 0;
        while (progress.stop == null) {
            if (erasing() && progress.counts.conversations() >= properties.maxConversationsPerRun()) {
                progress.stop = Stop.CONVERSATION_LIMIT;
            } else if (!clock.instant().isBefore(deadline)) {
                progress.stop = Stop.TIME_LIMIT;
            } else {
                ConversationRetentionBatchInfo batch = erasing()
                    ? useCase.eraseBatch(cutoffs, cursor, properties.batchSize()) : useCase.previewBatch(cutoffs, cursor, properties.batchSize());
                progress.counts = progress.counts.plus(batch.counts());
                cursor = batch.lastConversationId();
                progress.stop = batch.hasMore() ? null : Stop.EXHAUSTED;
            }
        }
    }

    /** 참고용 집계다. 실패해도 이미 끝난 정리의 결과를 바꾸지 않고 -1 로 남긴다. */
    private long countUndated() {
        try {
            return useCase.countUndated();
        } catch (RuntimeException exception) {
            log.warn("support retention undated count failed. error={}", exception.getClass().getSimpleName(), RedactedThrowable.of(exception));
            return -1;
        }
    }

    private boolean erasing() {
        return properties.mode() == Mode.ERASE;
    }

    private void report(Progress progress, RuntimeException failure) {
        Counts counts = progress.counts;
        log.atLevel(progress.stop.level).setCause(RedactedThrowable.of(failure)).log(
            "support retention finished. mode={}, complete={}, stop={}, conversations={}, messages={}, disputeRecords={}, memberInquiries={}, "
                + "guestInquiries={}, retained={}, locked={}, undated={}",
            properties.mode(), progress.stop == Stop.EXHAUSTED, progress.stop, counts.conversations(), counts.messages(), counts.disputeRecords(),
            counts.memberInquiries(), counts.guestInquiries(), counts.retained(), counts.locked(), countUndated());
    }

    /** 실패해도 그때까지 지운 건수를 남기려고 밖에 둔다. */
    private static final class Progress {
        private Counts counts = Counts.ZERO;
        private Stop stop;
    }

    @RequiredArgsConstructor
    private enum Stop {
        /** 후보를 끝까지 봤다. 이때만 complete=true 다. */
        EXHAUSTED(Level.INFO),
        CONVERSATION_LIMIT(Level.INFO),
        TIME_LIMIT(Level.WARN),
        FAILED(Level.ERROR);

        private final Level level;
    }
}
