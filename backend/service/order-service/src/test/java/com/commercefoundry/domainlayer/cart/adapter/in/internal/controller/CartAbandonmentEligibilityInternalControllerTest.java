package com.commercefoundry.domainlayer.cart.adapter.in.internal.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import com.commercefoundry.domainlayer.cart.adapter.in.internal.presenter.CartAbandonmentEligibilityInternalPresenter;
import com.commercefoundry.domainlayer.cart.application.port.out.CartAbandonmentStorePort;
import com.commercefoundry.domainlayer.cart.application.port.out.CartAbandonmentTriggerPort;
import com.commercefoundry.domainlayer.cart.application.service.CartAbandonmentEligibilityInternalFacade;
import com.commercefoundry.domainlayer.cart.application.service.processor.CartAbandonmentProcessor;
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
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.CannotCreateTransactionException;

@WebMvcTest(CartAbandonmentEligibilityInternalController.class)
@Import({
    InternalResourceServerConfigurer.class, InternalTokenPropertiesConfig.class, JwtVerificationPropertiesConfig.class, ResourceServerSecurityConfigurer.class,
    CartAbandonmentEligibilityInternalFacade.class, CartAbandonmentEligibilityInternalPresenter.class, CartAbandonmentProcessor.class
})
@ExtendWith(OutputCaptureExtension.class)
class CartAbandonmentEligibilityInternalControllerTest {

    private static final String PATH = "/internal/v1/carts/abandonment-eligibility";
    private static final String SELF = "order-service";
    private static final long MEMBER = 9_100_011_278_555_567L;
    private static final UUID GENERATION = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final String BODY = "{\"memberId\":\"%s\",\"expectedGeneration\":\"%s\"}".formatted(MEMBER, GENERATION);

    @Autowired private MockMvcTester mvc;
    @MockitoBean private CartAbandonmentStorePort store;
    @MockitoBean private CartAbandonmentTriggerPort trigger;
    @MockitoBean private Clock clock;

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void operationsServiceReceivesOnlyTheDecision(boolean eligible) {
        given(store.findActiveGeneration(MEMBER)).willReturn(eligible ? Optional.of(GENERATION) : Optional.empty());

        MvcTestResult result = postAs(operationsToken(), BODY);

        assertThat(result).hasStatusOk().hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        assertThat(result).bodyJson().extractingPath("$.dataBody").asMap().containsOnlyKeys("eligible").containsEntry("eligible", eligible);
        verify(store).findActiveGeneration(MEMBER);
        verifyNoMoreInteractions(store);
        verifyNoInteractions(trigger);
    }

    @Test
    void acceptsAnExactJsonIntegerMemberId() {
        given(store.findActiveGeneration(MEMBER)).willReturn(Optional.of(GENERATION));
        String body = "{\"memberId\":%s,\"expectedGeneration\":\"%s\"}".formatted(MEMBER, GENERATION);

        MvcTestResult result = postAs(operationsToken(), body);

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.dataBody.eligible").isEqualTo(true);
        verify(store).findActiveGeneration(MEMBER);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
        {} | CART_116
        {"memberId":0,"expectedGeneration":"00000000-0000-4000-8000-000000000001"} | CART_117
        {"memberId":12.8,"expectedGeneration":"00000000-0000-4000-8000-000000000001"} | CART_117
        {"memberId":"9223372036854775808","expectedGeneration":"00000000-0000-4000-8000-000000000001"} | CART_117
        {"memberId":"12"} | CART_118
        {"memberId":"12","expectedGeneration":"synthetic-invalid-subject"} | CART_119
        { | CART_100
        """)
    void rejectsInvalidInputWithoutQuerying(String body, String code, CapturedOutput output) {
        String authorization = operationsToken();
        MvcTestResult result = postAs(authorization, body);

        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
        assertThat(output).doesNotContain(authorization, "synthetic-invalid-subject");
        verifyNoInteractions(store, trigger);
    }

    @ParameterizedTest
    @ValueSource(strings = {"auth-service", "payment-service", "order-service"})
    void otherServicesAreForbidden(String caller) {
        SecurityEnvelopeAssertions.assertEnvelope(postAs(TestServiceTokens.bearer(caller, SELF), BODY).getResponse(), SecurityErrorCode.FORBIDDEN);
        verifyNoInteractions(store, trigger);
    }

    @ParameterizedTest
    @ValueSource(strings = {"CUSTOMER", "ADMIN"})
    void userTokensAreUnauthorized(String role) {
        String userToken = TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, MemberRole.valueOf(role)).tokenValue();
        SecurityEnvelopeAssertions.assertEnvelope(postAs("Bearer " + userToken, BODY).getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);
        verifyNoInteractions(store, trigger);
    }

    @Test
    void missingServiceTokenIsUnauthorized() {
        SecurityEnvelopeAssertions.assertEnvelope(postAs(null, BODY).getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);
        verifyNoInteractions(store, trigger);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void storageFailureHasASafeErrorEnvelope(boolean transactionFailure, CapturedOutput output) {
        String authorization = operationsToken();
        String cause = "synthetic failure for " + MEMBER + " " + GENERATION + " " + authorization;
        given(store.findActiveGeneration(MEMBER)).willThrow(transactionFailure
            ? new CannotCreateTransactionException(cause)
            : new DataAccessResourceFailureException(cause));

        MvcTestResult result = postAs(authorization, BODY);

        assertThat(result).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("CART_009");
        assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
        assertThat(output).contains("cart request failed. code=CART_009");
        assertThat(output).doesNotContain(Long.toString(MEMBER), GENERATION.toString(), authorization, "synthetic failure for");
    }

    private static String operationsToken() {
        return TestServiceTokens.bearer("operations-service", SELF);
    }

    private MvcTestResult postAs(String authorization, String body) {
        var request = mvc.post().uri(PATH).contentType(MediaType.APPLICATION_JSON).content(body);
        if (authorization != null) {
            request.header(HttpHeaders.AUTHORIZATION, authorization);
        }
        return request.exchange();
    }
}
