package com.commercefoundry.domainlayer.shipment.adapter.in.internal.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import com.commercefoundry.domainlayer.shipment.adapter.in.internal.presenter.ShipmentObservationInternalPresenter;
import com.commercefoundry.domainlayer.shipment.application.port.out.ShipmentObservationQueryPort;
import com.commercefoundry.domainlayer.shipment.application.port.out.ShipmentObservationQueryPort.ShipmentObservationQueryResult;
import com.commercefoundry.domainlayer.shipment.application.service.ShipmentObservationInternalFacade;
import com.commercefoundry.domainlayer.shipment.application.service.processor.ShipmentObservationProcessor;
import com.commercefoundry.security.internal.InternalTokenPropertiesConfig;
import com.commercefoundry.security.resourceserver.InternalResourceServerConfigurer;
import com.commercefoundry.security.resourceserver.ResourceServerSecurityConfigurer;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionSystemException;

@WebMvcTest(ShipmentObservationInternalController.class)
@Import({InternalResourceServerConfigurer.class, InternalTokenPropertiesConfig.class, JwtVerificationPropertiesConfig.class,
    ResourceServerSecurityConfigurer.class, ShipmentObservationInternalFacade.class, ShipmentObservationInternalPresenter.class,
    ShipmentObservationProcessor.class})
@WithMockUser(authorities = "SERVICE_operations-service")
class ShipmentObservationInternalControllerTest {

    private static final String PATH = "/internal/v1/shipment-observations";
    private static final long ORDER_ID = 4611686018427387904L;
    private static final Instant SHIPPED_AT = Instant.parse("2026-12-01T00:12:30.123456Z");

    @Autowired private MockMvcTester mvc;
    @MockitoBean private ShipmentObservationQueryPort queryPort;

    @Test
    void returnsOnlyEvidenceFieldsInRequestOrderAndOmitsUnknownOrders() throws Exception {
        given(queryPort.findByOrderIds(List.of(ORDER_ID, 8L, 9L))).willReturn(List.of(
            new ShipmentObservationQueryResult(9L, SHIPPED_AT, true),
            new ShipmentObservationQueryResult(ORDER_ID, SHIPPED_AT, false)
        ));

        MvcTestResult result = get("?ids=" + ORDER_ID + ",8,9," + ORDER_ID);

        assertThat(result).hasStatusOk().hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        assertThat(result).bodyJson().extractingPath("$.dataBody").isEqualTo(Map.of("items", List.of(
            Map.of("orderId", Long.toString(ORDER_ID), "shippedAt", SHIPPED_AT.toString(), "orderSynced", false),
            Map.of("orderId", "9", "shippedAt", SHIPPED_AT.toString(), "orderSynced", true)
        )));
        verify(queryPort).findByOrderIds(List.of(ORDER_ID, 8L, 9L));
    }

    @Test
    void repeatedParametersWorkAndAnEmptyObservationIsSuccess() {
        MvcTestResult result = get("?ids=2&ids=1&ids=2");

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.dataBody.items").asArray().isEmpty();
        verify(queryPort).findByOrderIds(List.of(2L, 1L));
    }

    @Test
    void checksTheRawLimitBeforeDeduplication() {
        String max = IntStream.rangeClosed(1, 100).mapToObj(Integer::toString).collect(Collectors.joining(","));
        List<Long> expected = IntStream.rangeClosed(1, 100).mapToObj(value -> (long) value).toList();

        assertThat(get("?ids=" + max)).hasStatusOk();
        verify(queryPort).findByOrderIds(expected);

        MvcTestResult oversized = get("?ids=" + max + ",1");
        assertThat(oversized).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(oversized).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("DELIVERY_162");
        verifyNoMoreInteractions(queryPort);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "''            | DELIVERY_199",
        "?ids=         | DELIVERY_161",
        "?ids=nope     | DELIVERY_198",
        "?ids=0        | DELIVERY_142",
        "?ids=-1       | DELIVERY_142",
        "?ids=1,,2     | DELIVERY_142"
    })
    void rejectsInvalidIdsBeforeQuerying(String query, String code) {
        MvcTestResult result = get(query);

        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        verifyNoInteractions(queryPort);
    }

    @Test
    void reportsQueryAndTransactionFailuresWithoutLeakingTheirMessages() throws Exception {
        given(queryPort.findByOrderIds(List.of(1L))).willThrow(
            new QueryTimeoutException("synthetic internal timeout detail"),
            new CannotCreateTransactionException("synthetic connection detail"),
            new TransactionSystemException("synthetic transaction completion detail")
        );

        for (int attempt = 0; attempt < 3; attempt++) {
            MvcTestResult result = get("?ids=1");

            assertThat(result).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("DELIVERY_040");
            assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
            assertThat(result.getResponse().getContentAsString()).doesNotContain("synthetic");
        }
    }

    private MvcTestResult get(String query) {
        return mvc.get().uri(PATH + query).exchange();
    }
}
