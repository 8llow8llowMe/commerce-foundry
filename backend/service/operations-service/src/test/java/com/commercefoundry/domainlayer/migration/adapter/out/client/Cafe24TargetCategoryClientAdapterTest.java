package com.commercefoundry.domainlayer.migration.adapter.out.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.migration.adapter.out.client.feign.Cafe24TargetCategoryClient;
import com.commercefoundry.domainlayer.migration.adapter.out.client.support.Cafe24TargetCategoryInternalResponseSupport;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import feign.FeignException;
import feign.Request;
import feign.RetryableException;
import feign.codec.DecodeException;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

class Cafe24TargetCategoryClientAdapterTest {

    private static final List<Long> IDS = List.of(42L, 43L);
    private static final String REMOTE_SECRET = "synthetic-raw-remote-data";

    private final Cafe24TargetCategoryClient client = mock(Cafe24TargetCategoryClient.class);
    private final CircuitBreakerRegistry circuits = CircuitBreakerRegistry.ofDefaults();
    private final Cafe24TargetCategoryClientAdapter adapter = new Cafe24TargetCategoryClientAdapter(
        client, new Cafe24TargetCategoryInternalResponseSupport(circuits));

    @Test
    void sortsAndDeduplicatesBeforePartitioningAtTheRawIdLimit() {
        long largeId = 4611686018427387910L;
        var first = LongStream.rangeClosed(1, 100).boxed().toList();
        var last = List.of(101L, largeId);
        var unsorted = new ArrayList<>(LongStream.iterate(101, id -> id - 1).limit(101).boxed().toList());
        unsorted.addAll(List.of(1L, 101L, largeId, largeId));
        when(client.existingCategoryIds(first)).thenReturn(ok(success("[\"1\",\"100\"]")));
        when(client.existingCategoryIds(last)).thenReturn(ok(success("[\"" + largeId + "\"]")));

        assertThat(adapter.findExistingCategoryIds(unsorted)).containsExactlyInAnyOrder(1L, 100L, largeId);
        var ordered = inOrder(client);
        ordered.verify(client).existingCategoryIds(first);
        ordered.verify(client).existingCategoryIds(last);
        ordered.verifyNoMoreInteractions();
    }

    @Test
    void acceptsAnEmptyListingAsMissingAndDoesNotSendAnEmptyRequest() {
        assertThat(adapter.findExistingCategoryIds(List.of())).isEmpty();
        verifyNoInteractions(client);

        when(client.existingCategoryIds(IDS)).thenReturn(ok(success("[]")));
        assertThat(adapter.findExistingCategoryIds(IDS)).isEmpty();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {
        "{}",
        "{\"dataHeader\":{},\"dataBody\":[]}",
        "{\"dataHeader\":{\"success\":\"true\"},\"dataBody\":[]}",
        "{\"dataHeader\":{\"success\":false},\"dataBody\":[]}",
        "{\"dataHeader\":{\"success\":true,\"resultMessage\":\"synthetic-raw-remote-data\"},\"dataBody\":[]}",
        "{\"dataHeader\":{\"success\":true}}",
        "{\"dataHeader\":{\"success\":true},\"dataBody\":null}",
        "{\"dataHeader\":{\"success\":true},\"dataBody\":\"42\"}",
        "{\"dataHeader\":{\"success\":true},\"dataBody\":[\"42\",\"42\"]}",
        "{\"dataHeader\":{\"success\":true},\"dataBody\":[\"42\",\"44\"]}",
        "{\"dataHeader\":{\"success\":true},\"dataBody\":[\"43\",\"42\"]}",
        "{\"dataHeader\":{\"success\":true},\"dataBody\":[null]}",
        "{\"dataHeader\":{\"success\":true},\"dataBody\":[42]}",
        "{\"dataHeader\":{\"success\":true},\"dataBody\":[\"042\"]}",
        "{\"dataHeader\":{\"success\":false,\"success\":true},\"dataBody\":[]}",
        "{\"dataHeader\":{\"success\":true},\"dataBody\":[\"synthetic-raw-remote-data\"],\"dataBody\":[]}",
        "{\"dataHeader\":{\"success\":true},\"dataBody\":[]} {}"
    })
    void refusesMalformedEnvelopeOrUnrequestedIdsInsteadOfReportingMissing(String body) {
        when(client.existingCategoryIds(IDS)).thenReturn(body == null ? null : ok(body));
        assertUnavailable(IDS);
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 404, 503})
    void translatesHttpErrorsWithoutLeakingAnyRemoteData(int status) {
        var response = feign.Response.builder().status(status).reason(REMOTE_SECRET).request(request())
            .body(REMOTE_SECRET, StandardCharsets.UTF_8).build();
        when(client.existingCategoryIds(IDS)).thenThrow(FeignException.errorStatus("existingCategoryIds", response));
        assertUnavailable(IDS);
    }

    @Test
    void refusesOtherSuccessStatusesAndDecodeFailures() {
        when(client.existingCategoryIds(IDS))
            .thenReturn(ResponseEntity.status(HttpStatus.PARTIAL_CONTENT).body(success("[]").getBytes(StandardCharsets.UTF_8)))
            .thenThrow(new DecodeException(200, REMOTE_SECRET, request()));
        assertUnavailable(IDS);
        assertUnavailable(IDS);
    }

    @Test
    void translatesTransportAndOpenCircuitFailuresWithoutRetry() {
        when(client.existingCategoryIds(IDS)).thenThrow(new RetryableException(
            -1, REMOTE_SECRET, Request.HttpMethod.GET, new IOException(REMOTE_SECRET), (Long) null, request()));
        assertUnavailable(IDS);

        circuits.circuitBreaker("product-service").transitionToOpenState();
        assertUnavailable(IDS);
        var ordered = inOrder(client);
        ordered.verify(client).existingCategoryIds(IDS);
        ordered.verifyNoMoreInteractions();
    }

    @Test
    void neverReturnsPartialResultsWhenALaterBatchFails() {
        var first = LongStream.rangeClosed(1, 100).boxed().toList();
        var last = List.of(101L);
        when(client.existingCategoryIds(first)).thenReturn(ok(success("[\"1\"]")));
        when(client.existingCategoryIds(last)).thenReturn(ok(success("[\"1\"]")));

        assertUnavailable(LongStream.rangeClosed(1, 101).boxed().toList());
        var ordered = inOrder(client);
        ordered.verify(client).existingCategoryIds(first);
        ordered.verify(client).existingCategoryIds(last);
        ordered.verifyNoMoreInteractions();
    }

    private void assertUnavailable(List<Long> ids) {
        assertThatThrownBy(() -> adapter.findExistingCategoryIds(ids)).isInstanceOfSatisfying(MigrationException.class, error -> {
            assertThat(error.getErrorCode()).isEqualTo(MigrationErrorCode.TARGET_CATEGORY_LOOKUP_UNAVAILABLE);
            assertThat(error.getErrorCode().getHttpStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(error.getMessage()).isEqualTo(MigrationErrorCode.TARGET_CATEGORY_LOOKUP_UNAVAILABLE.getMessage());
            assertThat(error.getCause()).isNull();
            assertThat(error.toString()).doesNotContain(REMOTE_SECRET);
        });
    }

    private static String success(String dataBody) {
        return "{\"dataHeader\":{\"success\":true},\"dataBody\":" + dataBody + "}";
    }

    private static ResponseEntity<byte[]> ok(String body) {
        return ResponseEntity.ok(body.getBytes(StandardCharsets.UTF_8));
    }

    private static Request request() {
        return Request.create(Request.HttpMethod.GET, "http://product-service/internal/v1/products/categories/existing?ids=42&ids=43",
            Map.of(), null, StandardCharsets.UTF_8, null);
    }
}
