package com.commercefoundry.domainlayer.picking.adapter.in.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.picking.adapter.in.admin.dto.response.PickingBatchAdminResponse;
import com.commercefoundry.domainlayer.picking.adapter.in.admin.dto.response.PickingHoldingsAdminResponse;
import com.commercefoundry.domainlayer.picking.application.command.PickingOrderCheckCommand;
import com.commercefoundry.domainlayer.picking.application.exception.PickingErrorCode;
import com.commercefoundry.domainlayer.picking.application.exception.PickingException;
import com.commercefoundry.domainlayer.picking.application.port.in.PickingBatchAdminUseCase;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.resourceserver.ResourceServerSecurityConfigurer;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@WebMvcTest(PickingBatchAdminController.class)
@Import({ResourceServerSecurityConfigurer.class, JwtVerificationPropertiesConfig.class})
class PickingBatchAdminControllerTest {

    private static final String PATH = PickingBatchAdminController.PATH;
    private static final String DETAIL = PATH + "/1";
    private static final String CHECK = DETAIL + "/orders/2/checks";
    private static final String BULK_CHECK = DETAIL + "/checks";
    private static final String CLOSURE = DETAIL + "/closure";
    private static final String HOLDINGS = PATH + "/holdings";
    private static final String BULK_BODY = """
        {"items":[{"orderId":"2","check":{"quantities":{"10":2}}}]}
        """;
    private static final String CREATE_BODY = """
        {"orderIds":["2"]}
        """;
    private static final String CHECK_BODY = """
        {"quantities":{"10":2}}
        """;
    private static final String BATCH_ID = "4611686018427387904";
    private static final long ACTOR = TestTokens.MEMBER_ID;

    @Autowired
    private MockMvcTester mvc;

    @MockitoBean
    private PickingBatchAdminUseCase useCase;

    @Test
    void managerCreatesAndChecksWhileStaffCanRead() {
        PickingBatchAdminResponse response = new PickingBatchAdminResponse(BATCH_ID, 0L, null, false, 2, List.of(), List.of(), List.of(), List.of());
        Instant closedAt = Instant.parse("2026-12-16T05:10:00.123456Z");
        given(useCase.create(List.of(2L), ACTOR)).willReturn(response);
        given(useCase.detail(1L)).willReturn(response);
        given(useCase.check(1L, new PickingOrderCheckCommand(2L, Map.of(10L, 2L)), ACTOR)).willReturn(response);
        given(useCase.close(1L, ACTOR)).willReturn(new PickingBatchAdminResponse(BATCH_ID, 1L, closedAt, false, 2, List.of(), List.of(), List.of(), List.of()));

        var created = post(PATH, CREATE_BODY, MemberRole.MANAGER);
        assertThat(created).hasStatus(201).hasHeader(HttpHeaders.LOCATION, PATH + "/" + BATCH_ID);
        assertThat(created).bodyJson().extractingPath("$.dataBody.batchId").isEqualTo(BATCH_ID);
        assertThat(get(DETAIL, MemberRole.STAFF)).hasStatusOk();
        assertThat(post(CHECK, CHECK_BODY, MemberRole.MANAGER)).hasStatusOk();

        var closed = close(MemberRole.MANAGER);
        assertThat(closed).hasStatusOk();
        assertThat(closed).bodyJson().extractingPath("$.dataBody.closedAt").isEqualTo("2026-12-16T05:10:00.123456Z");
        assertThat(get(DETAIL, MemberRole.STAFF)).bodyJson().extractingPath("$.dataBody.closedAt").isNull();
    }

    @Test
    void rejectsAnonymousCustomersAndStaffWrites() {
        assertCode(mvc.get().uri(DETAIL).exchange(), 401, "SECURITY_001");
        assertCode(mvc.post().uri(BULK_CHECK).contentType(MediaType.APPLICATION_JSON).content(BULK_BODY).exchange(), 401, "SECURITY_001");
        assertCode(mvc.post().uri(CLOSURE).exchange(), 401, "SECURITY_001");
        assertCode(get(DETAIL, MemberRole.CUSTOMER), 403, "SECURITY_005");
        for (MemberRole role : List.of(MemberRole.CUSTOMER, MemberRole.STAFF)) {
            assertCode(post(PATH, CREATE_BODY, role), 403, "SECURITY_005");
            assertCode(post(CHECK, CHECK_BODY, role), 403, "SECURITY_005");
            assertCode(post(BULK_CHECK, BULK_BODY, role), 403, "SECURITY_005");
            assertCode(close(role), 403, "SECURITY_005");
        }
        verifyNoInteractions(useCase);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
        {"orderIds":[]} | DELIVERY_150
        {"orderIds":["2","2"]} | DELIVERY_155
        {"orderIds":[null]} | DELIVERY_151
        {"orderIds":["9223372036854775808"]} | DELIVERY_151
        """)
    void rejectsInvalidOrderIds(String body, String code) {
        assertCode(post(PATH, body, MemberRole.MANAGER), 400, code);
        verifyNoInteractions(useCase);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
        {} | DELIVERY_152
        {"quantities":{"9223372036854775808":1}} | DELIVERY_153
        {"quantities":{"10":0}} | DELIVERY_154
        {"quantities":{"10":null}} | DELIVERY_154
        {"quantities":{"10":1.5}} | DELIVERY_154
        {"quantities":{"10":9223372036854775808}} | DELIVERY_154
        """)
    void rejectsInvalidCheck(String body, String code) {
        assertCode(post(CHECK, body, MemberRole.MANAGER), 400, code);
        verifyNoInteractions(useCase);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
        {"items":[]} | DELIVERY_156
        {"items":[null]} | DELIVERY_157
        {"items":[{"orderId":"2"}]} | DELIVERY_157
        {"items":[{"orderId":"9223372036854775808","check":{"quantities":{}}}]} | DELIVERY_151
        {"items":[{"orderId":"2","check":{"quantities":{"10":1.5}}}]} | DELIVERY_154
        """)
    void rejectsInvalidBulkChecksBeforeCallingUseCase(String body, String code) {
        assertCode(post(BULK_CHECK, body, MemberRole.MANAGER), 400, code);
        verifyNoInteractions(useCase);
    }

    @Test
    void rejectsMoreThanTwentyBulkOrdersBeforeCallingUseCase() {
        String body = LongStream.rangeClosed(1, 21).mapToObj(id -> """
            {"orderId":"%d","check":{"quantities":{}}}
            """.formatted(id)).collect(Collectors.joining(",", "{\"items\":[", "]}"));
        assertCode(post(BULK_CHECK, body, MemberRole.MANAGER), 400, "DELIVERY_156");
        verifyNoInteractions(useCase);
    }

    @Test
    void rejectsNonPositiveCheckOrderIdAndNonNumericBatchId() {
        assertCode(post(DETAIL + "/orders/0/checks", CHECK_BODY, MemberRole.MANAGER), 400, "DELIVERY_151");
        assertCode(get(PATH + "/bad", MemberRole.STAFF), 400, "DELIVERY_198");
        verifyNoInteractions(useCase);
    }

    @Test
    void returnsPickingErrorEnvelopes() {
        given(useCase.detail(1L)).willThrow(new PickingException(PickingErrorCode.BATCH_NOT_FOUND));
        given(useCase.create(List.of(2L), ACTOR)).willThrow(new PickingException(PickingErrorCode.NO_ELIGIBLE_ORDER),
            new PickingException(PickingErrorCode.SNAPSHOT_UNAVAILABLE));
        given(useCase.check(1L, new PickingOrderCheckCommand(2L, Map.of(10L, 2L)), ACTOR)).willThrow(new PickingException(PickingErrorCode.CONCURRENTLY_CHANGED));

        assertCode(get(DETAIL, MemberRole.STAFF), 404, "DELIVERY_034");
        assertCode(post(PATH, CREATE_BODY, MemberRole.MANAGER), 409, "DELIVERY_033");
        assertCode(post(PATH, CREATE_BODY, MemberRole.MANAGER), 503, "DELIVERY_036");
        assertCode(post(CHECK, CHECK_BODY, MemberRole.MANAGER), 409, "DELIVERY_037");
    }

    @ParameterizedTest
    @CsvSource(textBlock = """
        BATCH_CLOSED, DELIVERY_043
        ORDER_NOT_HELD, DELIVERY_044
        """)
    void returnsBlockedCheckEnvelopes(PickingErrorCode errorCode, String code) {
        given(useCase.check(1L, new PickingOrderCheckCommand(2L, Map.of(10L, 2L)), ACTOR)).willThrow(new PickingException(errorCode));

        var result = post(CHECK, CHECK_BODY, MemberRole.MANAGER);
        assertCode(result, 409, code);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultMessage").isEqualTo(errorCode.getMessage());
    }

    @Test
    void returnsClosureErrorEnvelopes() {
        given(useCase.close(1L, ACTOR)).willThrow(new PickingException(PickingErrorCode.BATCH_NOT_FOUND),
            new PickingException(PickingErrorCode.CONCURRENTLY_CHANGED));

        assertCode(close(MemberRole.MANAGER), 404, "DELIVERY_034");
        assertCode(close(MemberRole.MANAGER), 409, "DELIVERY_037");
        assertCode(mvc.post().uri(PATH + "/bad/closure").header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.MANAGER)).exchange(), 400, "DELIVERY_198");
    }

    @ParameterizedTest
    @CsvSource(textBlock = """
        ALL_IN_ANOTHER_BATCH, DELIVERY_041
        CONCURRENTLY_CREATED, DELIVERY_042
        """)
    void returnsHeldOrderConflictsAsEnvelopesWithoutBatchDetails(PickingErrorCode errorCode, String code) {
        given(useCase.create(List.of(2L), ACTOR)).willThrow(new PickingException(errorCode));

        var result = post(PATH, CREATE_BODY, MemberRole.MANAGER);
        assertCode(result, 409, code);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultMessage").isEqualTo(errorCode.getMessage());
        assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
        assertThat(result.getResponse().getHeader(HttpHeaders.LOCATION)).isNull();
    }

    @Test
    void readersSeeHoldingsInRequestOrderWithTheLiteralPathMatchedBeforeBatchId() {
        PickingHoldingsAdminResponse response = new PickingHoldingsAdminResponse(List.of(
            new PickingHoldingsAdminResponse.Holding("3", BATCH_ID), new PickingHoldingsAdminResponse.Holding("2", null)));
        given(useCase.holdings(List.of(3L, 2L, 3L))).willReturn(response);
        given(useCase.holdings(List.of(3L, 2L))).willReturn(response);

        for (MemberRole role : List.of(MemberRole.STAFF, MemberRole.MANAGER)) {
            var result = get(HOLDINGS + "?orderIds=3,2,3", role);
            assertThat(result).hasStatusOk();
            assertThat(result).bodyJson().extractingPath("$.dataBody.holdings[*].orderId").isEqualTo(List.of("3", "2"));
            assertThat(result).bodyJson().extractingPath("$.dataBody.holdings[0].batchId").isEqualTo(BATCH_ID);
            assertThat(result).bodyJson().extractingPath("$.dataBody.holdings[1].batchId").isNull();
        }
        // 파라미터를 되풀이해도 같은 목록으로 받는다
        assertThat(get(HOLDINGS + "?orderIds=3&orderIds=2", MemberRole.STAFF)).hasStatusOk();
        verify(useCase, times(2)).holdings(List.of(3L, 2L, 3L));
        verify(useCase).holdings(List.of(3L, 2L));
        verify(useCase, never()).detail(anyLong());
    }

    @Test
    void rejectsHoldingsForAnonymousAndCustomers() {
        assertCode(mvc.get().uri(HOLDINGS + "?orderIds=2").exchange(), 401, "SECURITY_001");
        assertCode(get(HOLDINGS + "?orderIds=2", MemberRole.CUSTOMER), 403, "SECURITY_005");
        verifyNoInteractions(useCase);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', nullValues = "NONE", textBlock = """
        NONE | DELIVERY_199
        orderIds= | DELIVERY_164
        orderIds=0 | DELIVERY_151
        orderIds=-1 | DELIVERY_151
        orderIds=abc | DELIVERY_151
        orderIds=2,,3 | DELIVERY_151
        orderIds=9223372036854775808 | DELIVERY_151
        orderIds=1&orderIds=x | DELIVERY_151
        orderIds=1,2&orderIds=3 | DELIVERY_151
        """)
    void rejectsInvalidHoldingQueriesBeforeCallingUseCase(String query, String code) {
        assertCode(get(query == null ? HOLDINGS : HOLDINGS + "?" + query, MemberRole.STAFF), 400, code);
        verifyNoInteractions(useCase);
    }

    @Test
    void acceptsExactlyTwentyHoldingOrders() {
        List<Long> twenty = LongStream.rangeClosed(1, 20).boxed().toList();
        given(useCase.holdings(twenty)).willReturn(new PickingHoldingsAdminResponse(List.of()));
        String query = twenty.stream().map(Object::toString).collect(Collectors.joining(","));

        assertThat(get(HOLDINGS + "?orderIds=" + query, MemberRole.STAFF)).hasStatusOk();
        verify(useCase).holdings(twenty);
    }

    @Test
    void rejectsMoreThanTwentyHoldingOrdersEvenWhenSomeRepeat() {
        String twentyOne = LongStream.rangeClosed(1, 21).map(id -> id == 21 ? 1 : id).mapToObj(Long::toString).collect(Collectors.joining(","));
        var result = get(HOLDINGS + "?orderIds=" + twentyOne, MemberRole.STAFF);
        assertCode(result, 400, "DELIVERY_164");
        assertThat(result).bodyJson().extractingPath("$.dataHeader.fieldErrors[0].field").isEqualTo("orderIds");
        // 개수와 형식이 함께 틀리면 개수(길이)가 먼저다
        String withInvalid = LongStream.rangeClosed(1, 20).mapToObj(Long::toString).collect(Collectors.joining(",")) + ",bad";
        assertCode(get(HOLDINGS + "?orderIds=" + withInvalid, MemberRole.STAFF), 400, "DELIVERY_164");
        verifyNoInteractions(useCase);
    }

    private MvcTestResult get(String path, MemberRole role) {
        return mvc.get().uri(path).header(HttpHeaders.AUTHORIZATION, bearer(role)).exchange();
    }

    private MvcTestResult post(String path, String body, MemberRole role) {
        return mvc.post().uri(path).header(HttpHeaders.AUTHORIZATION, bearer(role))
            .contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    private MvcTestResult close(MemberRole role) {
        return mvc.post().uri(CLOSURE).header(HttpHeaders.AUTHORIZATION, bearer(role)).exchange();
    }

    private String bearer(MemberRole role) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(ACTOR, role).tokenValue();
    }

    private void assertCode(MvcTestResult result, int status, String code) {
        assertThat(result).hasStatus(status);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
    }
}
