package com.commercefoundry.domainlayer.order.adapter.out.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.order.adapter.out.client.feign.ManualRefundReconciliationClient;
import com.commercefoundry.domainlayer.order.application.exception.PaymentQueryException;
import com.commercefoundry.domainlayer.order.application.exception.PaymentQueryException.Failure;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundCandidatePage.Candidate;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundCandidatePage.SourceStatus;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundScanCursor;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

class ManualRefundReconciliationClientTest {

    private final ManualRefundReconciliationClient client = mock(ManualRefundReconciliationClient.class);
    private final ManualRefundCandidateClientAdapter adapter = new ManualRefundCandidateClientAdapter(client, CircuitBreakerRegistry.ofDefaults());
    private final JsonMapper mapper = JsonMapper.builder().build();

    @Test
    void decodesBothSourceStatesAndPreservesLargeDecimalIdentifiers() {
        when(client.candidates(0, null, 100)).thenReturn(mapper.readTree(envelope("""
            {"upperClaimId":"9007199254740993","items":[
             {"claimId":"1","paymentId":"33","status":"EXTERNAL_PG_REFUNDED"},
             {"claimId":"9007199254740993","paymentId":"44","status":"OFF_PG_REFUNDED"}],
             "nextAfterClaimId":null}
            """)));
        var page = adapter.readPage(ManualRefundScanCursor.initial());

        assertThat(page.upperClaimId()).isEqualTo(9007199254740993L);
        assertThat(page.items()).containsExactly(new Candidate(1, 33, SourceStatus.EXTERNAL_PG_REFUNDED),
            new Candidate(9007199254740993L, 44, SourceStatus.OFF_PG_REFUNDED));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"upperClaimId\":0,\"items\":[],\"nextAfterClaimId\":null}",
        "{\"upperClaimId\":\"00\",\"items\":[],\"nextAfterClaimId\":null}",
        "{\"upperClaimId\":\"9223372036854775808\",\"items\":[],\"nextAfterClaimId\":null}",
        "{\"upperClaimId\":\"0\",\"items\":[]}",
        "{\"upperClaimId\":\"3\",\"items\":[{\"claimId\":\"1\",\"paymentId\":\"0\",\"status\":\"OFF_PG_REFUNDED\"}],\"nextAfterClaimId\":null}",
        "{\"upperClaimId\":\"3\",\"items\":[{\"claimId\":\"1\",\"paymentId\":\"2\",\"status\":\"REFUNDED\"}],\"nextAfterClaimId\":null}",
        "{\"upperClaimId\":\"3\",\"items\":[{\"claimId\":\"1\",\"paymentId\":\"2\",\"status\":\"OFF_PG_REFUNDED\"}],\"nextAfterClaimId\":\"1\"}"
    })
    void failsEntireInvalidPage(String body) {
        when(client.candidates(0, null, 100)).thenReturn(mapper.readTree(envelope(body)));

        assertThatThrownBy(() -> adapter.readPage(ManualRefundScanCursor.initial())).isInstanceOfSatisfying(PaymentQueryException.class,
            error -> assertThat(error.getFailure()).isEqualTo(Failure.CONTRACT_VIOLATION));
    }

    @Test
    void rejectsChangedContinuationUpperAndNonBooleanEnvelopeSuccess() {
        when(client.candidates(5, 20L, 100))
            .thenReturn(mapper.readTree(envelope("{\"upperClaimId\":\"21\",\"items\":[],\"nextAfterClaimId\":null}")))
            .thenReturn(mapper.readTree("{\"dataHeader\":{\"success\":\"true\"},\"dataBody\":{}}"));
        var cursor = new ManualRefundScanCursor(1, 5, 20L);

        for (int attempt = 0; attempt < 2; attempt++) {
            assertThatThrownBy(() -> adapter.readPage(cursor)).isInstanceOfSatisfying(PaymentQueryException.class,
                error -> assertThat(error.getFailure()).isEqualTo(Failure.CONTRACT_VIOLATION));
        }
    }

    private static String envelope(String body) {
        return "{\"dataHeader\":{\"success\":true},\"dataBody\":" + body + "}";
    }
}
