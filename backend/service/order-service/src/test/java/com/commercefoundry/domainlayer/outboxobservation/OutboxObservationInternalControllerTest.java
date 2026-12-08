package com.commercefoundry.domainlayer.outboxobservation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.outboxobservation.adapter.in.internal.controller.OutboxObservationInternalController;
import com.commercefoundry.domainlayer.outboxobservation.adapter.in.internal.presenter.OutboxObservationInternalPresenter;
import com.commercefoundry.domainlayer.outboxobservation.application.port.out.OutboxObservationRepositoryPort;
import com.commercefoundry.domainlayer.outboxobservation.application.port.out.query.OutboxObservationQueryResult;
import com.commercefoundry.domainlayer.outboxobservation.application.service.OutboxObservationInternalFacade;
import com.commercefoundry.domainlayer.outboxobservation.application.service.processor.OutboxObservationProcessor;
import com.commercefoundry.security.error.SecurityErrorCode;
import com.commercefoundry.security.internal.InternalTokenPropertiesConfig;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.resourceserver.InternalResourceServerConfigurer;
import com.commercefoundry.security.resourceserver.ResourceServerSecurityConfigurer;
import com.commercefoundry.security.support.SecurityEnvelopeAssertions;
import com.commercefoundry.security.support.TestServiceTokens;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.TransactionSystemException;
import tools.jackson.databind.json.JsonMapper;

@WebMvcTest(OutboxObservationInternalController.class)
@Import({InternalResourceServerConfigurer.class, InternalTokenPropertiesConfig.class, JwtVerificationPropertiesConfig.class,
    ResourceServerSecurityConfigurer.class, OutboxObservationInternalFacade.class, OutboxObservationProcessor.class,
    OutboxObservationInternalPresenter.class, OutboxObservationInternalControllerTest.FixedClock.class})
@ExtendWith(OutputCaptureExtension.class)
class OutboxObservationInternalControllerTest {

    private static final String PATH = "/internal/v1/outbox-observations/ready";
    private static final String SELF = "order-service";
    private static final Instant OBSERVED_AT = Instant.parse("2026-12-08T01:02:03.123456Z");

    @Autowired private MockMvcTester mvc;
    @MockitoSpyBean private Clock clock;
    @MockitoBean private OutboxObservationRepositoryPort repository;

    @Test
    void operationsReceivesExactlyThreeFieldsIncludingExplicitNullForNoReadyRows() throws Exception {
        String token = TestServiceTokens.bearer("operations-service", SELF);
        given(repository.observeReady(OBSERVED_AT)).willReturn(new OutboxObservationQueryResult(0, null));

        var result = mvc.get().uri(PATH).header(HttpHeaders.AUTHORIZATION, token).exchange();

        assertThat(result).hasStatusOk().hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        var body = JsonMapper.builder().build().readTree(result.getResponse().getContentAsString()).get("dataBody");
        assertThat(body.propertyNames()).containsExactlyInAnyOrder("observedAt", "readyUnpublishedCount", "oldestReadyAvailableAt");
        assertThat(Instant.parse(body.get("observedAt").asText())).isEqualTo(OBSERVED_AT);
        assertThat(body.get("readyUnpublishedCount").asLong()).isZero();
        assertThat(body.get("oldestReadyAvailableAt").isNull()).isTrue();
        verify(clock).instant();
        verify(repository).observeReady(OBSERVED_AT);
    }

    @Test
    void rejectsUnauthenticatedUserAndOtherServiceRequestsBeforeReading() {
        SecurityEnvelopeAssertions.assertEnvelope(mvc.get().uri(PATH).exchange().getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);
        assertDenied("Bearer malformed", SecurityErrorCode.SERVICE_UNAUTHORIZED);
        assertDenied(TestServiceTokens.bearer("operations-service", "payment-service"), SecurityErrorCode.SERVICE_UNAUTHORIZED);
        assertDenied(TestServiceTokens.bearer("payment-service", SELF), SecurityErrorCode.FORBIDDEN);
        for (MemberRole role : MemberRole.values()) {
            String userToken = TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue();
            assertDenied("Bearer " + userToken, SecurityErrorCode.SERVICE_UNAUTHORIZED);
        }
        verifyNoInteractions(repository);
    }

    @Test
    void storageAndTransactionFailuresReturnSafe503InsteadOfAnEmptyObservation(CapturedOutput output) throws Exception {
        String syntheticDetail = "synthetic-private-outbox-detail";
        given(repository.observeReady(OBSERVED_AT)).willThrow(
            new DataAccessResourceFailureException(syntheticDetail), new TransactionSystemException(syntheticDetail));

        for (int attempt = 0; attempt < 2; attempt++) {
            var result = mvc.get().uri(PATH).header(HttpHeaders.AUTHORIZATION, TestServiceTokens.bearer("operations-service", SELF)).exchange();

            assertThat(result).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("OUTBOX_OBSERVATION_001");
            assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
            assertThat(result.getResponse().getContentAsString()).doesNotContain(syntheticDetail);
        }
        assertThat(output.getAll()).contains("OUTBOX_OBSERVATION_001", "DataAccessResourceFailureException", "TransactionSystemException")
            .doesNotContain(syntheticDetail);
    }

    private void assertDenied(String token, SecurityErrorCode code) {
        SecurityEnvelopeAssertions.assertEnvelope(mvc.get().uri(PATH).header(HttpHeaders.AUTHORIZATION, token).exchange().getResponse(), code);
    }

    @TestConfiguration
    static class FixedClock {
        @Bean
        Clock clock() {
            return Clock.fixed(OBSERVED_AT.plusNanos(999), ZoneOffset.UTC);
        }
    }
}
