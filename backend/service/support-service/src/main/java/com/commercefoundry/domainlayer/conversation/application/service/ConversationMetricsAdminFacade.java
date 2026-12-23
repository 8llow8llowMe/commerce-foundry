package com.commercefoundry.domainlayer.conversation.application.service;

import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.ConversationMetricsAdminResponse;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.presenter.ConversationMetricsAdminPresenter;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsException;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationMetricsAdminUseCase;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationAiResponseProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationAiUsageProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationAutomaticResolutionObservationProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationAutomaticResolutionProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationDailyMetricsProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationRecontactObservationProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationRecontactProcessor;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAutomaticResolution;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationDailyMetrics;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRecontact;
import com.commercefoundry.domainlayer.guestsession.application.service.processor.GuestSessionProcessor;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

@Slf4j
@Service
@RequiredArgsConstructor
public class ConversationMetricsAdminFacade implements ConversationMetricsAdminUseCase {
    private static final int MAX_DAYS = 31;

    private final ConversationDailyMetricsProcessor processor;
    private final ConversationAiUsageProcessor aiUsage;
    private final ConversationAiResponseProcessor aiResponse;
    private final ConversationRecontactProcessor recontact;
    private final ConversationRecontactObservationProcessor recontactObservation;
    private final ConversationAutomaticResolutionProcessor automaticResolution;
    private final ConversationAutomaticResolutionObservationProcessor automaticResolutionObservation;
    private final GuestSessionProcessor guestSessionProcessor;
    private final ConversationMetricsAdminPresenter presenter;
    private final Clock clock;

    /**
     * 트랜잭션을 걸지 않는다 — 상담 스냅숏과 재문의 · 자동 해결 관측(관측이 끝난 날마다 하나씩)은 Processor 의 짧은 읽기 트랜잭션으로 끝내고,
     * operations 원장 조회(비용 · AI 응답 실패) 두 번은 DB 커넥션 없이 한다. 상담 DB 조회 실패는 503 이고, 원장 조회 실패는 각 칸의 상태로만 표시하고 요청은 성공시킨다.
     * 두 관측은 날짜를 한 트랜잭션으로 묶지 않으려고(31일 스냅숏을 오래 쥐지 않는다) 이 Facade 가 날짜마다 관측 Processor 의 {@code REQUIRES_NEW} 읽기를 부른다.
     * 비회원 세션 조회는 guestsession Processor 를 함수로 넘겨 그 트랜잭션 안에서 한다(컨텍스트 간 Processor 주입 금지).
     */
    @Override
    public ConversationMetricsAdminResponse readDaily(LocalDate from, LocalDate to) {
        if (from.getYear() < 1 || to.getYear() > 9999 || !from.isBefore(to) || ChronoUnit.DAYS.between(from, to) > MAX_DAYS) {
            throw new ConversationMetricsException(ConversationMetricsErrorCode.INVALID_DATE_WINDOW);
        }

        List<ConversationDailyMetrics> snapshots;
        try {
            snapshots = processor.read(from, to);
        } catch (DataAccessException | TransactionException exception) {
            log.warn("Support daily metrics read failed. causeType={}", exception.getClass().getSimpleName());
            throw new ConversationMetricsException(ConversationMetricsErrorCode.UNAVAILABLE);
        }

        var now = clock.instant().atZone(ConversationMetricsTime.DAILY_ZONE);
        Map<LocalDate, ConversationRecontact> recontacts;
        try {
            recontacts = readRecontacts(from, to, now);
        } catch (DataAccessException | TransactionException exception) {
            log.warn("Support recontact observation read failed. causeType={}", exception.getClass().getSimpleName());
            throw new ConversationMetricsException(ConversationMetricsErrorCode.UNAVAILABLE);
        }

        Map<LocalDate, ConversationAutomaticResolution> automaticResolutions;
        try {
            automaticResolutions = readAutomaticResolutions(from, to, now);
        } catch (DataAccessException | TransactionException exception) {
            log.warn("Support automatic resolution observation read failed. causeType={}", exception.getClass().getSimpleName());
            throw new ConversationMetricsException(ConversationMetricsErrorCode.UNAVAILABLE);
        }

        var costs = aiUsage.read(snapshots);
        var responses = aiResponse.read(from, to, now);
        return presenter.toResponse(from, to, ConversationMetricsTime.DAILY_ZONE, snapshots, costs, responses, recontacts,
            automaticResolutions);
    }

    /** DISABLED · OBSERVING 으로 판정된 날은 저장소를 읽지 않는다. 관측이 끝난 날만 순서대로 하나씩 짧은 읽기 트랜잭션을 연다. */
    private Map<LocalDate, ConversationRecontact> readRecontacts(LocalDate from, LocalDate to, ZonedDateTime now) {
        Map<LocalDate, ConversationRecontact> result = new LinkedHashMap<>();
        for (var day : recontact.judge(from, to, now)) {
            if (day.settled() != null) {
                result.put(day.date(), day.settled());
                continue;
            }
            var window = day.window();
            var counts = recontactObservation.read(window.from(), window.to(), window.asOf(), window.observationDays(),
                guestSessionProcessor::observationUntil);
            result.put(day.date(), recontact.observed(window, counts));
        }
        return result;
    }

    /** DISABLED · BEFORE_EVIDENCE · OBSERVING 으로 판정된 날은 저장소를 읽지 않는다. */
    private Map<LocalDate, ConversationAutomaticResolution> readAutomaticResolutions(LocalDate from, LocalDate to, ZonedDateTime now) {
        Map<LocalDate, ConversationAutomaticResolution> result = new LinkedHashMap<>();
        for (var day : automaticResolution.judge(from, to, now)) {
            if (day.settled() != null) {
                result.put(day.date(), day.settled());
                continue;
            }
            var window = day.window();
            var counts = automaticResolutionObservation.read(window.from(), window.to(), window.asOf(), window.observationDays());
            result.put(day.date(), automaticResolution.observed(window, counts));
        }
        return result;
    }
}
