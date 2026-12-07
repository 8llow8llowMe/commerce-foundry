package com.commercefoundry.domainlayer.shipment.adapter.in.internal.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import com.commercefoundry.domainlayer.shipment.adapter.in.internal.presenter.ShipmentSupportStatusInternalPresenter;
import com.commercefoundry.domainlayer.shipment.application.port.out.ShipmentRepositoryPort;
import com.commercefoundry.domainlayer.shipment.application.service.ShipmentSupportStatusInternalFacade;
import com.commercefoundry.domainlayer.shipment.application.service.processor.ShipmentQueryProcessor;
import com.commercefoundry.domainlayer.shipment.domain.model.CarrierCode;
import com.commercefoundry.domainlayer.shipment.domain.model.Shipment;
import com.commercefoundry.domainlayer.shipment.domain.model.ShipmentStatus;
import com.commercefoundry.security.error.SecurityErrorCode;
import com.commercefoundry.security.internal.InternalTokenPropertiesConfig;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.resourceserver.InternalResourceServerConfigurer;
import com.commercefoundry.security.resourceserver.ResourceServerSecurityConfigurer;
import com.commercefoundry.security.support.SecurityEnvelopeAssertions;
import com.commercefoundry.security.support.TestServiceTokens;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import com.commercefoundry.shared.commerce.ShippingScope;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@WebMvcTest(ShipmentSupportStatusInternalController.class)
@Import({
    InternalResourceServerConfigurer.class, InternalTokenPropertiesConfig.class, JwtVerificationPropertiesConfig.class, ResourceServerSecurityConfigurer.class,
    ShipmentSupportStatusInternalFacade.class, ShipmentQueryProcessor.class, ShipmentSupportStatusInternalPresenter.class
})
class ShipmentSupportStatusInternalControllerTest {

    private static final long ORDER_ID = 4611686018427387904L;
    private static final long MEMBER_ID = 4611686018427387905L;
    private static final long SHIPMENT_ID = 4611686018427387906L;
    private static final String PATH = "/internal/v1/shipments/";
    private static final String REQUEST = ORDER_ID + "/support-status?memberId=" + MEMBER_ID;
    private static final String CALLER = "support-service";
    private static final String AUDIENCE = "delivery-service";
    private static final Instant SHIPPED_AT = Instant.parse("2026-12-01T00:12:30Z");
    private static final Instant DELIVERED_AT = Instant.parse("2026-12-03T08:30:00Z");

    @Autowired
    private MockMvcTester mvc;

    @MockitoBean
    private ShipmentRepositoryPort shipmentRepository;

    @ParameterizedTest
    @MethodSource("visibleStatuses")
    void returnsOnlyTheCustomerVisibleStatus(Shipment shipment, String expectedStatus) {
        given(shipmentRepository.findByOrderId(ORDER_ID)).willReturn(Optional.of(shipment));

        MvcTestResult result = get(REQUEST, TestServiceTokens.bearer(CALLER, AUDIENCE));

        assertThat(result).hasStatusOk();
        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).contains("private", "no-store");
        assertThat(result).bodyJson().extractingPath("$.dataBody").isEqualTo(Map.of("status", expectedStatus));
        verify(shipmentRepository).findByOrderId(ORDER_ID);
        verifyNoMoreInteractions(shipmentRepository);
    }

    private static Stream<Arguments> visibleStatuses() {
        Shipment shipped = registeredShipment().markOrderSynced(MEMBER_ID, ShippingScope.DOMESTIC);
        Shipment inTransit = shipped.startTransit();
        Shipment completionPending = shipped.deliver(DELIVERED_AT);
        return Stream.of(
            Arguments.of(shipped, "SHIPPED"),
            Arguments.of(inTransit, "IN_TRANSIT"),
            Arguments.of(completionPending, "IN_TRANSIT"),
            Arguments.of(completionPending.markCompletionSynced(), "DELIVERED")
        );
    }

    @Test
    void hidesMissingOtherMembersAndUnsyncedShipmentsTheSameWay() {
        Shipment otherMembersShipment = registeredShipment().markOrderSynced(MEMBER_ID + 1, ShippingScope.DOMESTIC);
        Shipment unsyncedShipment = new Shipment(
            SHIPMENT_ID, ORDER_ID, MEMBER_ID, CarrierCode.LOTTE, "L-1", ShipmentStatus.SHIPPED,
            ShippingScope.DOMESTIC, false, false, null, SHIPPED_AT, null, null
        );
        given(shipmentRepository.findByOrderId(ORDER_ID))
            .willReturn(Optional.empty(), Optional.of(otherMembersShipment), Optional.of(unsyncedShipment));

        for (int attempt = 0; attempt < 3; attempt++) {
            MvcTestResult result = get(REQUEST, TestServiceTokens.bearer(CALLER, AUDIENCE));

            assertThat(result).hasStatusOk();
            assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).contains("private", "no-store");
            assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
        }
    }

    @ParameterizedTest
    @CsvSource({
        "0/support-status?memberId=1, DELIVERY_142",
        "-1/support-status?memberId=1, DELIVERY_142",
        "text/support-status?memberId=1, DELIVERY_198",
        "1/support-status?memberId=0, DELIVERY_163",
        "1/support-status?memberId=-1, DELIVERY_163",
        "1/support-status?memberId=text, DELIVERY_198",
        "1/support-status, DELIVERY_199"
    })
    void rejectsInvalidIdsBeforeReading(String request, String resultCode) {
        MvcTestResult result = get(request, TestServiceTokens.bearer(CALLER, AUDIENCE));

        assertThat(result).hasStatus(400);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(resultCode);
        verifyNoInteractions(shipmentRepository);
    }

    @Test
    void rejectsOtherCallersBeforeReading() {
        assertAccessError(TestServiceTokens.bearer("order-service", AUDIENCE), SecurityErrorCode.FORBIDDEN);
        assertAccessError(TestServiceTokens.bearer(CALLER, "order-service"), SecurityErrorCode.SERVICE_UNAUTHORIZED);
        assertAccessError(null, SecurityErrorCode.SERVICE_UNAUTHORIZED);
        for (MemberRole role : List.of(MemberRole.CUSTOMER, MemberRole.ADMIN)) {
            String accessToken = TestTokens.issuer(Instant.now()).issueAccessToken(MEMBER_ID, role).tokenValue();
            assertAccessError("Bearer " + accessToken, SecurityErrorCode.SERVICE_UNAUTHORIZED);
        }
        verifyNoInteractions(shipmentRepository);
    }

    private void assertAccessError(String authorization, SecurityErrorCode error) {
        SecurityEnvelopeAssertions.assertEnvelope(get(REQUEST, authorization).getResponse(), error);
    }

    private MvcTestResult get(String request, String authorization) {
        var builder = mvc.get().uri(PATH + request);
        if (authorization != null) {
            builder.header(HttpHeaders.AUTHORIZATION, authorization);
        }
        return builder.exchange();
    }

    private static Shipment registeredShipment() {
        return Shipment.register(SHIPMENT_ID, ORDER_ID, CarrierCode.LOTTE, "L-1", SHIPPED_AT);
    }
}
