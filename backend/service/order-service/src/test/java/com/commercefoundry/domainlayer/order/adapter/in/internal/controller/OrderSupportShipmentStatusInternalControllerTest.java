package com.commercefoundry.domainlayer.order.adapter.in.internal.controller;

import static com.commercefoundry.domainlayer.order.support.OrderFixtures.address;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.domesticQuote;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.quoteLine;
import static com.commercefoundry.security.support.SecurityEnvelopeAssertions.assertEnvelope;
import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.order.application.port.out.OrderRepositoryPort;
import com.commercefoundry.domainlayer.order.domain.model.Order;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatusHistory;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.security.error.SecurityErrorCode;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestServiceTokens;
import com.commercefoundry.security.support.TestTokens;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 실제 서비스 JWT와 주문 영속성 어댑터를 통과해 회원 소유 조회를 검증한다. */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class OrderSupportShipmentStatusInternalControllerTest {

    private static final String PATH = "/internal/v1/orders/%s/support-shipment-status";
    private static final String CALLER = "support-service";
    private static final String AUDIENCE = "order-service";

    @Autowired private MockMvcTester mvc;
    @Autowired private OrderRepositoryPort orders;
    @Autowired private SnowflakeIdGenerator ids;
    @Autowired private PlatformTransactionManager transactions;

    @Test
    void readsOnlyStatusForOwnerAndRespondsIdenticallyForAnotherMemberAndMissingOrder() throws Exception {
        long owner = ids.generateId();
        long anotherMember = ids.generateId();
        Order order = Order.place(ids.generateId(), owner, domesticQuote(quoteLine(101, 1_000, 1)), ids::generateId,
            address("KR"), ids.generateId(), Instant.now().plusSeconds(600));
        TransactionTemplate transaction = new TransactionTemplate(transactions);
        Order saved = transaction.execute(status -> orders.insert(order, OrderStatusHistory.created(ids.generateId(), order)));

        MvcTestResult owned = getOwned(order.id(), owner);
        assertPrivateSuccess(owned);
        assertThat(owned).bodyJson().extractingPath("$.dataBody").asMap().containsOnly(Map.entry("status", "PENDING_PAYMENT"));

        MvcTestResult foreign = getOwned(order.id(), anotherMember);
        assertPrivateSuccess(foreign);
        assertThat(foreign).bodyJson().extractingPath("$.dataBody").isNull();

        MvcTestResult missing = getOwned(ids.generateId(), owner);
        assertPrivateSuccess(missing);
        assertThat(missing).bodyJson().isEqualTo(foreign.getResponse().getContentAsString());

        transaction.executeWithoutResult(status -> {
            Order after = orders.findByIdAndMemberId(order.id(), owner).orElseThrow();
            assertThat(after.version()).isEqualTo(saved.version());
            assertThat(after.status()).isEqualTo(OrderStatus.PENDING_PAYMENT);
            assertThat(orders.findHistories(order.id())).hasSize(1);
        });
    }

    @Test
    void requiresServiceTokenWithOrderServiceAudience() {
        assertDenied(null, SecurityErrorCode.SERVICE_UNAUTHORIZED);
        assertDenied("Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, MemberRole.ADMIN).tokenValue(),
            SecurityErrorCode.SERVICE_UNAUTHORIZED);
        assertDenied(TestServiceTokens.bearer(CALLER, "delivery-service"), SecurityErrorCode.SERVICE_UNAUTHORIZED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"payment-service", "delivery-service", "operations-service"})
    void forbidsValidTokenFromAnotherService(String caller) {
        assertDenied(TestServiceTokens.bearer(caller, AUDIENCE), SecurityErrorCode.FORBIDDEN);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "0 | ?memberId=1 | ORDER_141 | orderId",
        "-1 | ?memberId=1 | ORDER_141 | orderId",
        "abc | ?memberId=1 | ORDER_198 | orderId",
        "9223372036854775808 | ?memberId=1 | ORDER_198 | orderId",
        "1 | ?memberId=0 | ORDER_142 | memberId",
        "1 | ?memberId=-1 | ORDER_142 | memberId",
        "1 | ?memberId=abc | ORDER_198 | memberId",
        "1 | ?memberId=9223372036854775808 | ORDER_198 | memberId",
        "1 | '' | ORDER_199 | memberId"
    })
    void validatesIdentifiers(String orderId, String query, String code, String field) {
        MvcTestResult response = getAs(orderId, query, TestServiceTokens.bearer(CALLER, AUDIENCE));

        assertThat(response).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(response).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        assertThat(response).bodyJson().extractingPath("$.dataHeader.fieldErrors[0].field").isEqualTo(field);
        assertThat(response).bodyJson().extractingPath("$.dataBody").isNull();
    }

    private static void assertPrivateSuccess(MvcTestResult response) {
        assertThat(response).hasStatusOk();
        assertThat(response.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store", "private");
        assertThat(response).bodyJson().extractingPath("$.dataHeader.success").isEqualTo(true);
    }

    private void assertDenied(String token, SecurityErrorCode code) {
        assertEnvelope(getAs("1", "?memberId=1", token).getResponse(), code);
    }

    private MvcTestResult getOwned(long orderId, long memberId) {
        return getAs(Long.toString(orderId), "?memberId=" + memberId, TestServiceTokens.bearer(CALLER, AUDIENCE));
    }

    private MvcTestResult getAs(String orderId, String query, String token) {
        var request = mvc.get().uri(PATH.formatted(orderId) + query);
        if (token != null) {
            request.header(HttpHeaders.AUTHORIZATION, token);
        }
        return request.exchange();
    }
}
