package com.commercefoundry.domainlayer.conversation.application.service.processor;

import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationMetricsProcessor.RecontactCandidate;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRecontactCounts;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 재문의 관측 (#472, support-conversation-guide.md "support 재문의 관측 읽기"). 대화와 비회원 세션의 관측 조건을 같은 DB 스냅숏에서 판정한다.
 *
 * <p>비회원 세션의 만료 · 폐기 시각은 guestsession 컨텍스트가 소유한다. 컨텍스트를 넘는 Processor 주입을 피하려고(architecture-guide.md §3)
 * 호출한 Facade 가 {@code GuestSessionProcessor::observationUntil} 을 {@code guestObservationUntil} 로 넘기고, 이 Processor 는 배치마다 그 함수만 부른다.
 * 함수는 이 Processor 의 트랜잭션 안에서 실행되므로 세션 조회도 같은 스냅숏을 본다.
 */
@Service
@RequiredArgsConstructor
public class ConversationRecontactObservationProcessor {
    private static final int BATCH_SIZE = 500;

    private final ConversationMetricsProcessor metrics;

    /**
     * 새 읽기 스냅숏 하나에서 관측한다 — 어드민 일별 지표가 날짜마다 부른다. 호출자 트랜잭션에 합류하면 격리 수준이 무시되므로 항상 새로 연다.
     * 경계는 저장 단위(마이크로초)로 맞춘 값이어야 한다.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, propagation = Propagation.REQUIRES_NEW)
    public ConversationRecontactCounts read(Instant storedFrom, Instant storedTo, Instant storedAsOf, Instant asOf, int observationDays,
                                            Function<Set<Long>, Map<Long, Instant>> guestObservationUntil) {
        return observe(storedFrom, storedTo, storedAsOf, asOf, observationDays, guestObservationUntil);
    }

    /** 호출자가 연 읽기 스냅숏 안에서 관측한다 — 다른 일별 품질 관측과 같은 스냅숏을 써야 할 때. */
    @Transactional(readOnly = true, propagation = Propagation.MANDATORY)
    public ConversationRecontactCounts observeInSnapshot(Instant storedFrom, Instant storedTo, Instant storedAsOf, Instant asOf, int observationDays,
                                                         Function<Set<Long>, Map<Long, Instant>> guestObservationUntil) {
        return observe(storedFrom, storedTo, storedAsOf, asOf, observationDays, guestObservationUntil);
    }

    private ConversationRecontactCounts observe(Instant storedFrom, Instant storedTo, Instant storedAsOf, Instant asOf, int observationDays,
                                                Function<Set<Long>, Map<Long, Instant>> guestObservationUntil) {
        Duration observationWindow = Duration.ofDays(observationDays);
        // 배타적 저장 시각 경계와 달리 관측 완료 여부는 원래 컷오프까지의 경과를 본다.
        Instant latestMatureTerminal = asOf.truncatedTo(ChronoUnit.MICROS).minus(observationWindow);
        if (storedFrom.equals(storedTo) || latestMatureTerminal.isBefore(storedFrom)) {
            return new ConversationRecontactCounts(0, 0);
        }

        long eligibleTerminalCount = 0;
        long recontactedCount = 0;
        long afterTerminalId = 0;
        List<RecontactCandidate> batch;
        do {
            batch = metrics.findRecontactCandidates(storedFrom, storedTo, storedAsOf, latestMatureTerminal,
                observationWindow.toSeconds(), afterTerminalId, BATCH_SIZE);
            var guestSessionIds = batch.stream().map(RecontactCandidate::guestSessionId).filter(Objects::nonNull).collect(Collectors.toSet());
            var observationEnds = guestSessionIds.isEmpty() ? Map.<Long, Instant>of() : guestObservationUntil.apply(guestSessionIds);
            for (RecontactCandidate candidate : batch) {
                if (candidate.guestSessionId() != null) {
                    // 세션의 만료 · 폐기가 창 끝보다 이르면 재문의 없음으로 판정할 수 없어 분모에서 뺀다. 창 끝과 같은 시각은 창 전체를 관측한 것으로 본다.
                    Instant observationEnd = observationEnds.get(candidate.guestSessionId());
                    if (observationEnd == null || observationEnd.isBefore(candidate.terminalAt().plus(observationWindow))) {
                        continue;
                    }
                }
                eligibleTerminalCount++;
                if (candidate.recontacted()) {
                    recontactedCount++;
                }
            }
            if (batch.size() == BATCH_SIZE) {
                afterTerminalId = batch.getLast().terminalId();
            }
        } while (batch.size() == BATCH_SIZE);
        return new ConversationRecontactCounts(eligibleTerminalCount, recontactedCount);
    }
}
