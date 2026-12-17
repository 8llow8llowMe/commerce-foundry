package com.commercefoundry.domainlayer.picking.adapter.in.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.commercefoundry.domainlayer.picking.application.exception.PickingErrorCode;
import com.commercefoundry.domainlayer.picking.application.exception.PickingException;
import com.commercefoundry.domainlayer.picking.application.port.out.OrderPickingSnapshotQueryPort;
import com.commercefoundry.domainlayer.picking.application.port.out.SkuBarcodeQueryPort;
import com.commercefoundry.domainlayer.picking.domain.model.PickingSnapshot;
import com.commercefoundry.security.audit.AdminAuditLog;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** HTTP 진입부터 묶음 저장·재조회까지 실제 빈을 사용하고 원격 주문 조회만 대체한다. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:delivery-picking-api;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
    + "DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS delivery")
class PickingBatchAdminIntegrationTest {

    private static final MediaType CSV = MediaType.parseMediaType("text/csv");

    @Autowired
    private MockMvcTester mvc;

    @MockitoBean
    private OrderPickingSnapshotQueryPort snapshots;

    @MockitoBean
    private SkuBarcodeQueryPort barcodes;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void persistsExclusionsAndCheckHistoryWithoutDuplicatingRetries() {
        List<Long> orderIds = List.of(101L, 102L);
        given(snapshots.findAll(orderIds)).willReturn(List.of(
            new PickingSnapshot(101, "PREPARING", "KR", List.of(new PickingSnapshot.Line(10, 2, false))),
            new PickingSnapshot(102, "CANCELED", "KR", List.of(new PickingSnapshot.Line(10, 1, false)))
        ));

        Logger auditLogger = (Logger) LoggerFactory.getLogger(AdminAuditLog.LOGGER_NAME);
        ListAppender<ILoggingEvent> audit = new ListAppender<>();
        audit.start();
        auditLogger.addAppender(audit);
        try {
            var created = post(PickingBatchAdminController.PATH, """
                {"orderIds":["101","102"]}
                """);
            assertThat(created).hasStatus(201);
            assertThat(created).bodyJson().extractingPath("$.dataBody.exclusions[0].reason.code").isEqualTo("CANCELED_OR_EXPIRED");
            assertThat(created).bodyJson().extractingPath("$.dataBody.totalQuantity").isEqualTo(2);
            String detail = created.getResponse().getHeader(HttpHeaders.LOCATION);
            assertThat(detail).startsWith(PickingBatchAdminController.PATH + "/");
            String batchId = detail.substring(detail.lastIndexOf('/') + 1);
            String check = detail + "/orders/101/checks";

            var wrongSku = post(check, """
                {"quantities":{"11":2}}
                """);
            assertThat(wrongSku).hasStatusOk();
            assertThat(wrongSku).bodyJson().extractingPath("$.dataBody.checks[0].reason.code").isEqualTo("WRONG_SKU");
            var shortage = post(check, """
                {"quantities":{}}
                """);
            assertThat(shortage).hasStatusOk();
            assertThat(shortage).bodyJson().extractingPath("$.dataBody.checks[1].reason.code").isEqualTo("SHORTAGE");
            assertThat(shortage).bodyJson().extractingPath("$.dataBody.inspectionComplete").isEqualTo(false);
            String correct = """
                {"quantities":{"10":2}}
                """;
            var passed = post(check, correct);
            assertThat(passed).hasStatusOk();
            assertThat(passed).bodyJson().extractingPath("$.dataBody.checks[2].reason.code").isEqualTo("NONE");
            assertThat(passed).bodyJson().extractingPath("$.dataBody.inspectionComplete").isEqualTo(true);
            var retried = post(check, correct);
            assertThat(retried).hasStatusOk();
            assertThat(retried).bodyJson().extractingPath("$.dataBody.checks.length()").isEqualTo(3);

            var fetched = mvc.get().uri(detail).header(HttpHeaders.AUTHORIZATION, bearer()).exchange();
            assertThat(fetched).hasStatusOk();
            assertThat(fetched).bodyJson().extractingPath("$.dataBody.exclusions[0].orderId").isEqualTo("102");
            assertThat(fetched).bodyJson().extractingPath("$.dataBody.checks.length()").isEqualTo(3);
            assertThat(fetched).bodyJson().extractingPath("$.dataBody.orders[0].checked").isEqualTo(true);

            String target = " actorMemberId=" + TestTokens.MEMBER_ID + " target=picking-batch:" + batchId;
            assertThat(audit.list).extracting(ILoggingEvent::getFormattedMessage).containsExactly(
                "action=PICKING_BATCH_CREATE" + target + " result=SUCCESS",
                "action=PICKING_ORDER_CHECK" + target + " result=FAILURE",
                "action=PICKING_ORDER_CHECK" + target + " result=FAILURE",
                "action=PICKING_ORDER_CHECK" + target + " result=SUCCESS",
                "action=PICKING_ORDER_CHECK" + target + " result=SUCCESS"
            );
            verify(snapshots).findAll(orderIds);
            verifyNoMoreInteractions(snapshots);
            verifyNoInteractions(barcodes);
        } finally {
            auditLogger.detachAppender(audit);
            audit.stop();
        }
    }

    @Test
    void downloadsOnlyPickingQuantitiesWithReadPermissionAndAuditsTheOutcome() {
        long orderId = 4611686018427387904L;
        long skuId = 4611686018427387905L;
        given(snapshots.findAll(List.of(orderId, 102L, 103L))).willReturn(List.of(
            new PickingSnapshot(orderId, "PREPARING", "KR", List.of(new PickingSnapshot.Line(skuId, 2, false))),
            new PickingSnapshot(102, "PREPARING", "KR",
                List.of(new PickingSnapshot.Line(skuId, 3, false), new PickingSnapshot.Line(10, 1, false))),
            new PickingSnapshot(103, "CANCELED", "KR", List.of(new PickingSnapshot.Line(skuId, 100, false)))
        ));

        var created = post(PickingBatchAdminController.PATH, """
            {"orderIds":["4611686018427387904","102","103"]}
            """);
        assertThat(created).hasStatus(201);
        String detail = created.getResponse().getHeader(HttpHeaders.LOCATION);
        assertThat(detail).startsWith(PickingBatchAdminController.PATH + "/");
        String batchId = detail.substring(detail.lastIndexOf('/') + 1);
        String download = detail + "/picking-list";

        Logger auditLogger = (Logger) LoggerFactory.getLogger(AdminAuditLog.LOGGER_NAME);
        ListAppender<ILoggingEvent> audit = new ListAppender<>();
        audit.start();
        auditLogger.addAppender(audit);
        try {
            var json = mvc.get().uri(detail).header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.STAFF)).exchange();
            assertThat(json).hasStatusOk();
            assertThat(json).bodyJson().extractingPath("$.dataBody.totalQuantity").isEqualTo(6);
            assertThat(json).bodyJson().extractingPath("$.dataBody.pickingQuantities[1].quantity").isEqualTo(5);

            var file = mvc.get().uri(download).accept(CSV).header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.STAFF)).exchange();
            assertThat(file).hasStatusOk().hasHeader(HttpHeaders.CACHE_CONTROL, "no-store")
                .hasHeader(HttpHeaders.CONTENT_TYPE, "text/csv;charset=UTF-8")
                .hasHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"picking-list-" + batchId + ".csv\"");
            String expected = "\uFEFF" + """
                구분,출고 묶음,주문,상품 옵션,꺼낼 수량
                합계,#%1$s,,#10,1
                합계,#%1$s,,#4611686018427387905,5
                주문별,#%1$s,#102,#10,1
                주문별,#%1$s,#102,#4611686018427387905,3
                주문별,#%1$s,#4611686018427387904,#4611686018427387905,2
                """.formatted(batchId).replace("\n", "\r\n");
            assertThat(file.getResponse().getContentAsByteArray()).containsExactly(expected.getBytes(StandardCharsets.UTF_8));

            var missing = mvc.get().uri(PickingBatchAdminController.PATH + "/999/picking-list").accept(CSV)
                .header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.STAFF)).exchange();
            assertThat(missing).hasStatus(404).hasHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE);
            assertThat(missing.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION)).isNull();
            assertThat(missing).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("DELIVERY_034");

            var invalidId = mvc.get().uri(PickingBatchAdminController.PATH + "/invalid/picking-list").accept(CSV, MediaType.APPLICATION_JSON)
                .header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.STAFF)).exchange();
            assertThat(invalidId).hasStatus(400);
            assertThat(invalidId).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("DELIVERY_198");

            var anonymous = mvc.get().uri(download).accept(CSV).exchange();
            assertThat(anonymous).hasStatus(401);
            assertThat(anonymous).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("SECURITY_001");
            var customer = mvc.get().uri(download).accept(CSV).header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.CUSTOMER)).exchange();
            assertThat(customer).hasStatus(403);
            assertThat(customer).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("SECURITY_005");

            String actor = "action=PICKING_LIST_DOWNLOAD actorMemberId=" + TestTokens.MEMBER_ID + " target=picking-batch:";
            assertThat(audit.list).extracting(ILoggingEvent::getFormattedMessage).containsExactly(
                actor + batchId + " result=SUCCESS",
                actor + "999 result=FAILURE"
            );
        } finally {
            auditLogger.detachAppender(audit);
            audit.stop();
        }
    }

    @Test
    void excludesOrdersHeldByAnotherOpenBatchAndRejectsARequestWithNothingLeft() {
        long held = 501;
        long fresh = 502;
        String first = createForScan(held);
        given(snapshots.findAll(List.of(fresh, held))).willReturn(List.of(
            new PickingSnapshot(held, "PREPARING", "KR", List.of(new PickingSnapshot.Line(10, 2, false))),
            new PickingSnapshot(fresh, "PREPARING", "KR", List.of(new PickingSnapshot.Line(30, 1, false)))
        ));

        Logger auditLogger = (Logger) LoggerFactory.getLogger(AdminAuditLog.LOGGER_NAME);
        ListAppender<ILoggingEvent> audit = new ListAppender<>();
        audit.start();
        auditLogger.addAppender(audit);
        try {
            // 생성 응답을 잃고 다시 보낸 혼합 요청 — 이미 담긴 주문만 빼고 새 주문으로 묶음을 만든다
            var mixed = post(PickingBatchAdminController.PATH, """
                {"orderIds":["502","501"]}
                """);
            assertThat(mixed).hasStatus(201);
            assertThat(mixed).bodyJson().extractingPath("$.dataBody.orders[*].orderId").isEqualTo(List.of("502"));
            assertThat(mixed).bodyJson().extractingPath("$.dataBody.exclusions[0].orderId").isEqualTo("501");
            assertThat(mixed).bodyJson().extractingPath("$.dataBody.exclusions[0].reason.code").isEqualTo("IN_ANOTHER_BATCH");
            assertThat(mixed).bodyJson().extractingPath("$.dataBody.exclusions[0].reason.name").isEqualTo("다른 출고 묶음에 있음");
            String mixedDetail = mixed.getResponse().getHeader(HttpHeaders.LOCATION);
            String mixedBatchId = mixedDetail.substring(mixedDetail.lastIndexOf('/') + 1);

            // 이미 담긴 주문만 다시 보내면 빈 묶음을 만들지 않는다
            var sole = post(PickingBatchAdminController.PATH, """
                {"orderIds":["501"]}
                """);
            assertThat(sole).hasStatus(409);
            assertThat(sole).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("DELIVERY_041");
            assertThat(sole).bodyJson().extractingPath("$.dataBody").isNull();

            var original = mvc.get().uri(first).header(HttpHeaders.AUTHORIZATION, bearer()).exchange();
            assertThat(original).bodyJson().extractingPath("$.dataBody.orders[*].orderId").isEqualTo(List.of("501"));
            String actor = "action=PICKING_BATCH_CREATE actorMemberId=" + TestTokens.MEMBER_ID;
            assertThat(audit.list).extracting(ILoggingEvent::getFormattedMessage).containsExactly(
                actor + " target=picking-batch:" + mixedBatchId + " result=SUCCESS",
                actor + " target=- result=FAILURE"
            );
            verify(snapshots, times(2)).findAll(List.of(held));
        } finally {
            auditLogger.detachAppender(audit);
            audit.stop();
        }
    }

    @Test
    void persistsUnknownBarcodeAndReusesTheSameResolvedCountsAcrossInputMethods() {
        String check = createForScan(201) + "/orders/201/checks";
        given(barcodes.resolve(Set.of("0001", "unknown"))).willReturn(Map.of("0001", 10L));
        given(barcodes.resolve(Set.of("0001"))).willReturn(Map.of("0001", 10L));

        String unknown = """
            {"quantities":{"10":1,"20":1},"barcodeQuantities":{"0001":1,"unknown":1}}
            """;
        var failed = post(check, unknown);
        assertThat(failed).hasStatusOk();
        assertThat(failed).bodyJson().extractingPath("$.dataBody.checks[0].reason.code").isEqualTo("UNKNOWN_BARCODE");
        assertThat(failed).bodyJson().extractingPath("$.dataBody.inspectionComplete").isEqualTo(false);
        assertThat(post(check, unknown)).bodyJson().extractingPath("$.dataBody.checks.length()").isEqualTo(1);

        var passed = post(check, """
            {"quantities":{"10":1,"20":1},"barcodeQuantities":{"0001":1}}
            """);
        assertThat(passed).hasStatusOk();
        assertThat(passed).bodyJson().extractingPath("$.dataBody.inspectionComplete").isEqualTo(true);
        assertThat(passed).bodyJson().extractingPath("$.dataBody.checks[1].reason.code").isEqualTo("NONE");

        var manualRetry = post(check, """
            {"quantities":{"20":1,"10":2}}
            """);
        assertThat(manualRetry).hasStatusOk();
        assertThat(manualRetry).bodyJson().extractingPath("$.dataBody.checks.length()").isEqualTo(2);
    }

    @Test
    void allowsScanOnlyAndRejectsUnauthorizedScanBeforeLookup() {
        String check = createForScan(211) + "/orders/211/checks";
        String body = """
            {"barcodeQuantities":{"0001":2,"0002":1}}
            """;
        var forbidden = mvc.post().uri(check).header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.STAFF))
            .contentType(MediaType.APPLICATION_JSON).content(body).exchange();
        assertThat(forbidden).hasStatus(403);
        verifyNoInteractions(barcodes);

        given(barcodes.resolve(Set.of("0001", "0002"))).willReturn(Map.of("0001", 10L, "0002", 20L));
        var scanned = post(check, body);
        assertThat(scanned).hasStatusOk();
        assertThat(scanned).bodyJson().extractingPath("$.dataBody.inspectionComplete").isEqualTo(true);
    }

    @Test
    void rejectsOverflowAndSeparatesRemoteOutageFromAnUnknownBarcode() {
        String detail = createForScan(221);
        String check = detail + "/orders/221/checks";
        given(barcodes.resolve(Set.of("0001"))).willReturn(Map.of("0001", 10L));
        given(barcodes.resolve(Set.of("0002"))).willThrow(new PickingException(PickingErrorCode.BARCODE_LOOKUP_UNAVAILABLE));

        var overflow = post(check, """
            {"quantities":{"10":9223372036854775807},"barcodeQuantities":{"0001":1}}
            """);
        assertThat(overflow).hasStatus(400);
        assertThat(overflow).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("DELIVERY_035");
        var unavailable = post(check, """
            {"barcodeQuantities":{"0002":1}}
            """);
        assertThat(unavailable).hasStatus(503);
        assertThat(unavailable).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("DELIVERY_039");
        var fetched = mvc.get().uri(detail).header(HttpHeaders.AUTHORIZATION, bearer()).exchange();
        assertThat(fetched).bodyJson().extractingPath("$.dataBody.checks.length()").isEqualTo(0);
    }

    @Test
    void rejectsBarcodeInputInBulkInsteadOfCheckingOnlyTheManualCounts() {
        String detail = createForScan(231);
        var result = post(detail + "/checks", """
            {"items":[{"orderId":"231","check":{"quantities":{"10":2,"20":1},"barcodeQuantities":{"unknown":1}}}]}
            """);
        assertThat(result).hasStatus(400);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("DELIVERY_160");
        var fetched = mvc.get().uri(detail).header(HttpHeaders.AUTHORIZATION, bearer()).exchange();
        assertThat(fetched).bodyJson().extractingPath("$.dataBody.checks.length()").isEqualTo(0);
        verifyNoInteractions(barcodes);
    }

    @Test
    void closesOnceReleasesTheOrderAndKeepsTheHistoryReadable() throws Exception {
        long orderId = 601;
        String detail = createForScan(orderId);
        String batchId = detail.substring(detail.lastIndexOf('/') + 1);
        String check = detail + "/orders/601/checks";
        String bulk = """
            {"items":[{"orderId":"601","check":{"quantities":{"10":2,"20":1}}}]}
            """;
        assertThat(post(check, """
            {"quantities":{"10":2}}
            """)).hasStatusOk();

        Logger auditLogger = (Logger) LoggerFactory.getLogger(AdminAuditLog.LOGGER_NAME);
        ListAppender<ILoggingEvent> audit = new ListAppender<>();
        audit.start();
        auditLogger.addAppender(audit);
        try {
            var closed = post(detail + "/closure");
            assertThat(closed).hasStatusOk();
            assertThat(closed).bodyJson().extractingPath("$.dataBody.closedAt").isNotNull();
            assertThat(closed).bodyJson().extractingPath("$.dataBody.orders[0].holding").isEqualTo(false);
            assertThat(closed).bodyJson().extractingPath("$.dataBody.checks.length()").isEqualTo(1);
            var fetched = mvc.get().uri(detail).header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.STAFF)).exchange();
            assertThat(fetched.getResponse().getContentAsString()).isEqualTo(closed.getResponse().getContentAsString());

            // 다시 닫아도 쓰지 않는다 — 처음 닫은 시각 · 버전 그대로
            var closedAgain = post(detail + "/closure");
            assertThat(closedAgain).hasStatusOk();
            assertThat(closedAgain.getResponse().getContentAsString()).isEqualTo(closed.getResponse().getContentAsString());

            var single = post(check, """
                {"quantities":{"10":2,"20":1}}
                """);
            assertThat(single).hasStatus(409);
            assertThat(single).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("DELIVERY_043");
            var bulkResult = post(detail + "/checks", bulk);
            assertThat(bulkResult).hasStatus(409);
            assertThat(bulkResult).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("DELIVERY_043");
            assertThat(mvc.get().uri(detail + "/picking-list").accept(CSV).header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.STAFF)).exchange())
                .hasStatusOk();
            var missing = post(PickingBatchAdminController.PATH + "/999/closure");
            assertThat(missing).hasStatus(404);
            assertThat(missing).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("DELIVERY_034");

            // 풀린 주문은 새 스냅숏으로 새 묶음에 다시 담긴다 — 옛 검수 기록을 가져오지 않는다
            given(snapshots.findAll(List.of(orderId))).willReturn(List.of(new PickingSnapshot(
                orderId, "PREPARING", "KR", List.of(new PickingSnapshot.Line(10, 3, false)))));
            var recreated = post(PickingBatchAdminController.PATH, """
                {"orderIds":["601"]}
                """);
            assertThat(recreated).hasStatus(201);
            assertThat(recreated).bodyJson().extractingPath("$.dataBody.totalQuantity").isEqualTo(3);
            assertThat(recreated).bodyJson().extractingPath("$.dataBody.checks.length()").isEqualTo(0);
            assertThat(recreated).bodyJson().extractingPath("$.dataBody.orders[0].holding").isEqualTo(true);
            String newDetail = recreated.getResponse().getHeader(HttpHeaders.LOCATION);
            String newBatchId = newDetail.substring(newDetail.lastIndexOf('/') + 1);

            String actor = " actorMemberId=" + TestTokens.MEMBER_ID + " target=picking-batch:";
            assertThat(audit.list).extracting(ILoggingEvent::getFormattedMessage).containsExactly(
                "action=PICKING_BATCH_CLOSE" + actor + batchId + " result=SUCCESS",
                "action=PICKING_BATCH_CLOSE" + actor + batchId + " result=SUCCESS",
                "action=PICKING_ORDER_CHECK" + actor + batchId + " result=FAILURE",
                "action=PICKING_BULK_CHECK" + actor + batchId + " result=FAILURE",
                "action=PICKING_LIST_DOWNLOAD" + actor + batchId + " result=SUCCESS",
                "action=PICKING_BATCH_CLOSE" + actor + "999 result=FAILURE",
                "action=PICKING_BATCH_CREATE" + actor + newBatchId + " result=SUCCESS"
            );
        } finally {
            auditLogger.detachAppender(audit);
            audit.stop();
        }
    }

    @Test
    void refusesChecksOnAnOrderTheBatchDoesNotHold() {
        given(snapshots.findAll(List.of(611L, 612L))).willReturn(List.of(
            new PickingSnapshot(611, "PREPARING", "KR", List.of(new PickingSnapshot.Line(10, 2, false))),
            new PickingSnapshot(612, "PREPARING", "KR", List.of(new PickingSnapshot.Line(10, 1, false)))
        ));
        var created = post(PickingBatchAdminController.PATH, """
            {"orderIds":["611","612"]}
            """);
        assertThat(created).hasStatus(201);
        String detail = created.getResponse().getHeader(HttpHeaders.LOCATION);
        // 배포 점검 ②에 남는 밀린 행 — 같은 주문의 다른 열린 묶음이 점유한 채 이 묶음에도 대상으로 남았다
        jdbc.update("update delivery.picking_order set open_order_id = null where order_id = 612");

        var single = post(detail + "/orders/612/checks", """
            {"quantities":{"10":1}}
            """);
        assertThat(single).hasStatus(409);
        assertThat(single).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("DELIVERY_044");
        var bulk = post(detail + "/checks", """
            {"items":[{"orderId":"612","check":{"quantities":{"10":1}}},{"orderId":"611","check":{"quantities":{"10":2}}}]}
            """);
        assertThat(bulk).hasStatusOk();
        assertThat(bulk).bodyJson().extractingPath("$.dataBody.results[0].reason.code").isEqualTo("DELIVERY_044");
        assertThat(bulk).bodyJson().extractingPath("$.dataBody.results[0].retryable").isEqualTo(false);
        assertThat(bulk).bodyJson().extractingPath("$.dataBody.results[1].successful").isEqualTo(true);

        var fetched = mvc.get().uri(detail).header(HttpHeaders.AUTHORIZATION, bearer()).exchange();
        assertThat(fetched).bodyJson().extractingPath("$.dataBody.orders[*].holding").isEqualTo(List.of(true, false));
        assertThat(fetched).bodyJson().extractingPath("$.dataBody.checks[*].orderId").isEqualTo(List.of("611"));
        assertThat(fetched).bodyJson().extractingPath("$.dataBody.inspectionComplete").isEqualTo(false);
    }

    @Test
    void holdingsFollowCreationClosureAndRecreationWithoutAudit() {
        String holdings = PickingBatchAdminController.PATH + "/holdings?orderIds=701,702,701";
        Logger auditLogger = (Logger) LoggerFactory.getLogger(AdminAuditLog.LOGGER_NAME);
        ListAppender<ILoggingEvent> audit = new ListAppender<>();
        audit.start();
        auditLogger.addAppender(audit);
        try {
            String detail = createForScan(701);
            String batchId = detail.substring(detail.lastIndexOf('/') + 1);

            // 담긴 주문은 그 묶음, 담긴 적 없는 주문은 null — 같은 주문은 처음 나온 자리에 한 번이다
            var held = get(holdings, MemberRole.STAFF);
            assertThat(held).hasStatusOk();
            assertThat(held).bodyJson().extractingPath("$.dataBody.holdings[*].orderId").isEqualTo(List.of("701", "702"));
            assertThat(held).bodyJson().extractingPath("$.dataBody.holdings[0].batchId").isEqualTo(batchId);
            assertThat(held).bodyJson().extractingPath("$.dataBody.holdings[1].batchId").isNull();

            assertThat(post(detail + "/closure")).hasStatusOk();
            var released = get(holdings, MemberRole.STAFF);
            assertThat(released).bodyJson().extractingPath("$.dataBody.holdings[0].batchId").isNull();

            String recreated = createForScan(701);
            String newBatchId = recreated.substring(recreated.lastIndexOf('/') + 1);
            assertThat(newBatchId).isNotEqualTo(batchId);
            var reheld = get(holdings, MemberRole.MANAGER);
            assertThat(reheld).bodyJson().extractingPath("$.dataBody.holdings[0].batchId").isEqualTo(newBatchId);

            // 조회라 감사를 남기지 않는다 — 생성 · 닫기 · 재생성만 남는다
            String actor = " actorMemberId=" + TestTokens.MEMBER_ID + " target=picking-batch:";
            assertThat(audit.list).extracting(ILoggingEvent::getFormattedMessage).containsExactly(
                "action=PICKING_BATCH_CREATE" + actor + batchId + " result=SUCCESS",
                "action=PICKING_BATCH_CLOSE" + actor + batchId + " result=SUCCESS",
                "action=PICKING_BATCH_CREATE" + actor + newBatchId + " result=SUCCESS"
            );
        } finally {
            auditLogger.detachAppender(audit);
            audit.stop();
        }
    }

    private MvcTestResult get(String path, MemberRole role) {
        return mvc.get().uri(path).header(HttpHeaders.AUTHORIZATION, bearer(role)).exchange();
    }

    /** 같은 H2 를 시험끼리 공유하고 열린 묶음이 주문을 점유하므로(#742) 시험마다 다른 주문으로 만든다. */
    private String createForScan(long orderId) {
        given(snapshots.findAll(List.of(orderId))).willReturn(List.of(new PickingSnapshot(
            orderId, "PREPARING", "KR", List.of(new PickingSnapshot.Line(10, 2, false), new PickingSnapshot.Line(20, 1, false))
        )));
        var created = post(PickingBatchAdminController.PATH, """
            {"orderIds":["%d"]}
            """.formatted(orderId));
        assertThat(created).hasStatus(201);
        return created.getResponse().getHeader(HttpHeaders.LOCATION);
    }

    private MvcTestResult post(String path) {
        return mvc.post().uri(path).header(HttpHeaders.AUTHORIZATION, bearer()).exchange();
    }

    private MvcTestResult post(String path, String body) {
        return mvc.post().uri(path).header(HttpHeaders.AUTHORIZATION, bearer())
            .contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    private String bearer() {
        return bearer(MemberRole.MANAGER);
    }

    private String bearer(MemberRole role) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue();
    }
}
