package com.commercefoundry.domainlayer.product.adapter.out.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.product.adapter.out.client.feign.StockReorderExplanationJobClient;
import com.commercefoundry.domainlayer.product.adapter.out.client.feign.StockReorderExplanationJobClient.Receipt;
import com.commercefoundry.domainlayer.product.adapter.out.client.feign.StockReorderExplanationJobClient.Registration;
import com.commercefoundry.domainlayer.product.application.exception.StockReorderErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.StockReorderException;
import feign.FeignException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.ResponseEntity;

class StockReorderExplanationJobClientAdapterTest {

    private static final Instant GENERATION = Instant.parse("2026-12-04T00:00:00.123456Z");
    private static final Registration REQUEST = new Registration(41, GENERATION, 71);
    private final StockReorderExplanationJobClient client = mock(StockReorderExplanationJobClient.class);
    private final StockReorderExplanationJobClientAdapter adapter = new StockReorderExplanationJobClientAdapter(client);

    @Test
    void acceptsOnlyTheJobReceiptAndPreservesRequesterAndGeneration() {
        when(client.register(REQUEST)).thenReturn(ResponseEntity.accepted().body(Response.success(new Receipt("4611686018427387905"))));
        assertThat(adapter.register(41, GENERATION, 71)).isEqualTo(4611686018427387905L);
    }

    @Test
    void aSuccessfulHttpResponseWithoutAcceptedStatusIsNotARegistration() {
        when(client.register(REQUEST)).thenReturn(ResponseEntity.ok(Response.success(new Receipt("1"))));
        assertFailure(StockReorderErrorCode.EXPLANATION_UNAVAILABLE);
    }

    @ParameterizedTest
    @CsvSource({
        "404,REORDER_EXPLANATION_001,EXPLANATION_INPUT_NOT_FOUND",
        "409,REORDER_EXPLANATION_021,EXPLANATION_CONFLICT",
        "409,REORDER_EXPLANATION_022,EXPLANATION_CONFLICT",
        "404,PROXY_ERROR,EXPLANATION_UNAVAILABLE",
        "409,PROXY_ERROR,EXPLANATION_UNAVAILABLE",
        "403,REORDER_EXPLANATION_001,EXPLANATION_UNAVAILABLE",
        "503,REORDER_EXPLANATION_501,EXPLANATION_UNAVAILABLE"
    })
    void mapsDownstreamFailuresWithoutExposingTheirPayload(int status, String code, StockReorderErrorCode error) {
        FeignException failure = mock(FeignException.class);
        when(failure.status()).thenReturn(status);
        String body = """
            {"dataHeader":{"success":false,"resultCode":"%s","resultMessage":"private diagnostic"},"dataBody":null}
            """.formatted(code);
        when(failure.responseBody()).thenReturn(Optional.of(ByteBuffer.wrap(body.getBytes(StandardCharsets.UTF_8))));
        if (status == 404 || status == 409) {
            when(failure.contentUTF8()).thenReturn(body);
        }
        when(client.register(REQUEST)).thenThrow(failure);
        assertFailure(error);
    }

    private void assertFailure(StockReorderErrorCode error) {
        assertThatThrownBy(() -> adapter.register(41, GENERATION, 71))
            .isInstanceOfSatisfying(StockReorderException.class, failure -> {
                assertThat(failure.getErrorCode()).isEqualTo(error);
                assertThat(failure.getCause()).isNull();
            });
    }
}
