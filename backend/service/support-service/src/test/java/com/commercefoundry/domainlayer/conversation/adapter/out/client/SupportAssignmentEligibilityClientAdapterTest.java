package com.commercefoundry.domainlayer.conversation.adapter.out.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAssignmentEligibilityClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.support.SupportAssignmentEligibilityInternalResponseSupport;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import feign.FeignException;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

class SupportAssignmentEligibilityClientAdapterTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final long MEMBER_ID = 7L;
    private final SupportAssignmentEligibilityClient client = mock(SupportAssignmentEligibilityClient.class);
    private final CircuitBreakerRegistry circuits = CircuitBreakerRegistry.ofDefaults();
    private final SupportAssignmentEligibilityClientAdapter adapter =
        new SupportAssignmentEligibilityClientAdapter(client, new SupportAssignmentEligibilityInternalResponseSupport(circuits));

    @Test
    void usesBooleanEligibilityFromSuccessfulEnvelope() {
        when(client.lookup(MEMBER_ID)).thenReturn(Response.success(JSON.readTree("{\"eligible\":true}")));
        assertThat(adapter.isEligible(MEMBER_ID)).isTrue();

        when(client.lookup(MEMBER_ID)).thenReturn(Response.success(JSON.readTree("{\"eligible\":false}")));
        assertThat(adapter.isEligible(MEMBER_ID)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"eligible\":null}", "{\"eligible\":\"true\"}", "{\"eligible\":1}"})
    void failsClosedOnInvalidEligibility(String body) {
        when(client.lookup(MEMBER_ID)).thenReturn(Response.success(JSON.readTree(body)));
        assertUnavailable();
    }

    @Test
    void convertsServiceFailureAndOpenCircuitToUnavailable() {
        when(client.lookup(MEMBER_ID)).thenThrow(mock(FeignException.class));
        assertUnavailable();
        circuits.circuitBreaker("auth-service").transitionToOpenState();
        assertUnavailable();
    }

    private void assertUnavailable() {
        assertThatThrownBy(() -> adapter.isEligible(MEMBER_ID)).isInstanceOfSatisfying(ConversationException.class,
            error -> assertThat(error.getErrorCode()).isEqualTo(ConversationErrorCode.ASSIGNMENT_AUTH_UNAVAILABLE));
    }
}
