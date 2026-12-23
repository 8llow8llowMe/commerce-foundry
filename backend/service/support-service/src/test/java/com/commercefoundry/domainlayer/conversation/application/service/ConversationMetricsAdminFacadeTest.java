package com.commercefoundry.domainlayer.conversation.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import com.commercefoundry.domainlayer.conversation.adapter.in.admin.presenter.ConversationMetricsAdminPresenter;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsException;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationAiResponseProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationAiUsageProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationAutomaticResolutionObservationProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationAutomaticResolutionProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationDailyMetricsProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationMetricsProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationMetricsProcessor.RecontactCandidate;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationRecontactObservationProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationRecontactProcessor;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAutomaticResolution;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAutomaticResolutionCounts;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRecontact;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRecontactCounts;
import com.commercefoundry.domainlayer.guestsession.application.service.processor.GuestSessionProcessor;
import com.commercefoundry.global.properties.SupportAutomaticResolutionMetricsProperties;
import com.commercefoundry.global.properties.SupportRecontactMetricsProperties;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.CannotCreateTransactionException;

/** 재문의 관측의 날짜 반복 · 실패 번역 (#472). HTTP 계약은 {@code ConversationMetricsAdminRecontactControllerTest} 가 본다. */
class ConversationMetricsAdminFacadeTest {
    private static final LocalDate FROM = LocalDate.parse("2026-11-28");
    private static final LocalDate TO = LocalDate.parse("2026-12-02");
    /** 서울 2026-12-01 12:00 — N = 1 이면 11-28 · 11-29 는 관측이 끝났고 11-30(어제) · 12-01(오늘)은 관측 중이다. 나노초는 컷오프에서 절사된다. */
    private static final Instant NOW = Instant.parse("2026-12-01T03:00:00.123456789Z");
    private static final Instant AS_OF = Instant.parse("2026-12-01T03:00:00.123456Z");
    private static final Instant FIRST_DAY_START = Instant.parse("2026-11-27T15:00:00Z");
    private static final Instant SECOND_DAY_START = Instant.parse("2026-11-28T15:00:00Z");
    private static final Instant THIRD_DAY_START = Instant.parse("2026-11-29T15:00:00Z");

    private final ConversationDailyMetricsProcessor snapshots = mock(ConversationDailyMetricsProcessor.class);
    private final ConversationAiUsageProcessor aiUsage = mock(ConversationAiUsageProcessor.class);
    private final ConversationAiResponseProcessor aiResponse = mock(ConversationAiResponseProcessor.class);
    private final ConversationRecontactObservationProcessor observation = mock(ConversationRecontactObservationProcessor.class);
    private final ConversationAutomaticResolutionObservationProcessor automaticObservation = mock(ConversationAutomaticResolutionObservationProcessor.class);
    private final GuestSessionProcessor guestSessions = mock(GuestSessionProcessor.class);
    private final ConversationMetricsAdminPresenter presenter = mock(ConversationMetricsAdminPresenter.class);

    @Test
    void observesOnlyMatureDaysOneReadEachAndKeepsSettledDaysUnread() {
        given(observation.read(eq(FIRST_DAY_START), eq(SECOND_DAY_START), eq(AS_OF), eq(1), any())).willReturn(new ConversationRecontactCounts(2, 1, 3));
        given(observation.read(eq(SECOND_DAY_START), eq(THIRD_DAY_START), eq(AS_OF), eq(1), any())).willReturn(new ConversationRecontactCounts(0, 0, 0));

        facade(true, observation).readDaily(FROM, TO);

        assertThat(presentedRecontacts()).containsExactly(
            Map.entry(FROM, ConversationRecontact.observed(1, new ConversationRecontactCounts(2, 1, 3))),
            Map.entry(FROM.plusDays(1), ConversationRecontact.observed(1, new ConversationRecontactCounts(0, 0, 0))),
            Map.entry(FROM.plusDays(2), ConversationRecontact.observing(1)),
            Map.entry(FROM.plusDays(3), ConversationRecontact.observing(1)));
        verify(observation).read(eq(FIRST_DAY_START), eq(SECOND_DAY_START), eq(AS_OF), eq(1), any());
        verify(observation).read(eq(SECOND_DAY_START), eq(THIRD_DAY_START), eq(AS_OF), eq(1), any());
        verifyNoMoreInteractions(observation);
    }

    @Test
    void aDisabledObservationReadsNothing() {
        facade(false, observation).readDaily(FROM, TO);

        assertThat(presentedRecontacts()).hasSize(4).allSatisfy((date, recontact) -> assertThat(recontact).isEqualTo(ConversationRecontact.disabled()));
        verifyNoInteractions(observation, guestSessions);
    }

    @Test
    void automaticResolutionReadsOnlyMatureDaysFromTheEvidenceDateIndependentlyOfRecontact() {
        given(automaticObservation.read(SECOND_DAY_START, THIRD_DAY_START, AS_OF, 1)).willReturn(new ConversationAutomaticResolutionCounts(3, 0));

        facade(false, observation, FROM.plusDays(1)).readDaily(FROM, TO);

        assertThat(presentedAutomaticResolutions()).containsExactly(
            Map.entry(FROM, ConversationAutomaticResolution.beforeEvidence(1)),
            Map.entry(FROM.plusDays(1), ConversationAutomaticResolution.observed(1, new ConversationAutomaticResolutionCounts(3, 0))),
            Map.entry(FROM.plusDays(2), ConversationAutomaticResolution.observing(1)),
            Map.entry(FROM.plusDays(3), ConversationAutomaticResolution.observing(1)));
        verify(automaticObservation).read(SECOND_DAY_START, THIRD_DAY_START, AS_OF, 1);
        verifyNoMoreInteractions(automaticObservation);
        verifyNoInteractions(observation);
    }

    @Test
    void anUnsetEvidenceDateReadsNoAutomaticResolutionEvenIfRecontactIsEnabled() {
        given(observation.read(any(), any(), any(), anyInt(), any())).willReturn(new ConversationRecontactCounts(0, 0, 0));

        facade(true, observation).readDaily(FROM, TO);

        assertThat(presentedAutomaticResolutions()).hasSize(4)
            .allSatisfy((date, resolution) -> assertThat(resolution).isEqualTo(ConversationAutomaticResolution.disabled()));
        verifyNoInteractions(automaticObservation);
    }

    @Test
    void anAutomaticResolutionReadFailureIsUnavailable() {
        given(automaticObservation.read(any(), any(), any(), anyInt())).willThrow(new DataAccessResourceFailureException("test database detail"));

        assertUnavailable(facade(false, observation, FROM));
    }

    @Test
    void aGuestSessionLookupFailureIsUnavailable() {
        var metrics = mock(ConversationMetricsProcessor.class);
        given(metrics.findRecontactCandidates(any(), any(), any(), any(), anyLong(), anyLong(), anyInt()))
            .willReturn(List.of(new RecontactCandidate(1, 11L, FIRST_DAY_START.plusSeconds(1), false)));
        given(guestSessions.observationUntil(anySet())).willThrow(new DataAccessResourceFailureException("test database detail"));

        assertUnavailable(facade(true, new ConversationRecontactObservationProcessor(metrics)));
        verify(guestSessions).observationUntil(anySet());
    }

    @Test
    void failingToOpenTheObservationTransactionIsUnavailable() {
        given(observation.read(any(), any(), any(), anyInt(), any())).willThrow(new CannotCreateTransactionException("no connection"));

        assertUnavailable(facade(true, observation));
    }

    @Test
    void aCandidateQueryFailureIsUnavailable() {
        given(observation.read(any(), any(), any(), anyInt(), any())).willThrow(new DataAccessResourceFailureException("test database detail"));

        assertUnavailable(facade(true, observation));
    }

    private void assertUnavailable(ConversationMetricsAdminFacade facade) {
        assertThatExceptionOfType(ConversationMetricsException.class)
            .isThrownBy(() -> facade.readDaily(FROM, TO))
            .satisfies(exception -> assertThat(exception.getErrorCode()).isEqualTo(ConversationMetricsErrorCode.UNAVAILABLE));
        // 상담 DB 실패는 원장 호출 전에 요청을 끝낸다.
        verifyNoInteractions(aiUsage, aiResponse, presenter);
    }

    @SuppressWarnings("unchecked")
    private Map<LocalDate, ConversationRecontact> presentedRecontacts() {
        ArgumentCaptor<Map<LocalDate, ConversationRecontact>> captor = ArgumentCaptor.forClass(Map.class);
        verify(presenter).toResponse(eq(FROM), eq(TO), eq(ConversationMetricsTime.DAILY_ZONE), any(), any(), any(), captor.capture(), any());
        return captor.getValue();
    }

    @SuppressWarnings("unchecked")
    private Map<LocalDate, ConversationAutomaticResolution> presentedAutomaticResolutions() {
        ArgumentCaptor<Map<LocalDate, ConversationAutomaticResolution>> captor = ArgumentCaptor.forClass(Map.class);
        verify(presenter).toResponse(eq(FROM), eq(TO), eq(ConversationMetricsTime.DAILY_ZONE), any(), any(), any(), any(), captor.capture());
        return captor.getValue();
    }

    private ConversationMetricsAdminFacade facade(boolean enabled, ConversationRecontactObservationProcessor recontactObservation) {
        return facade(enabled, recontactObservation, null);
    }

    private ConversationMetricsAdminFacade facade(boolean enabled, ConversationRecontactObservationProcessor recontactObservation,
                                                  LocalDate evidenceFrom) {
        var recontactProperties = new SupportRecontactMetricsProperties(enabled, 1);
        return new ConversationMetricsAdminFacade(snapshots, aiUsage, aiResponse,
            new ConversationRecontactProcessor(recontactProperties), recontactObservation,
            new ConversationAutomaticResolutionProcessor(new SupportAutomaticResolutionMetricsProperties(evidenceFrom), recontactProperties),
            automaticObservation, guestSessions, presenter, Clock.fixed(NOW, ZoneOffset.UTC));
    }
}
