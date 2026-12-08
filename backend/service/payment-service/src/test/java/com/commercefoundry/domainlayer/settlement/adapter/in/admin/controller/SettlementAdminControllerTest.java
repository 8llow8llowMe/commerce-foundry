package com.commercefoundry.domainlayer.settlement.adapter.in.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.common.dto.item.MoneyItem;
import com.commercefoundry.common.web.servlet.FallbackErrorAutoConfiguration;
import com.commercefoundry.domainlayer.settlement.adapter.in.admin.dto.item.SettlementDayAdminItem;
import com.commercefoundry.domainlayer.settlement.adapter.in.admin.dto.item.SettlementMismatchAdminItem;
import com.commercefoundry.domainlayer.settlement.application.command.SettlementDaySearchCommand;
import com.commercefoundry.domainlayer.settlement.application.command.SettlementMismatchResolveCommand;
import com.commercefoundry.domainlayer.settlement.application.command.SettlementMismatchSearchCommand;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementErrorCode;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementException;
import com.commercefoundry.domainlayer.settlement.application.model.SettlementMismatchStatusFilter;
import com.commercefoundry.domainlayer.settlement.application.model.SettlementMismatchTypeFilter;
import com.commercefoundry.domainlayer.settlement.application.port.in.SettlementDayAdminUseCase;
import com.commercefoundry.domainlayer.settlement.application.port.in.SettlementMismatchAdminUseCase;
import com.commercefoundry.domainlayer.settlement.application.service.processor.SettlementAdminAuditProcessor;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementDayStatus;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchResolution;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchStatus;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchType;
import com.commercefoundry.persistence.dto.PageResponse;
import com.commercefoundry.security.audit.AdminAudited;
import com.commercefoundry.security.error.SecurityErrorCode;
import com.commercefoundry.security.principal.AdminAuthority;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.resourceserver.ResourceServerSecurityConfigurer;
import com.commercefoundry.security.support.SecurityEnvelopeAssertions;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** 어드민 정산 조회 진입 (#219 PR3a) — 권한 · 검증 오류 코드 · 응답 칸 · 노출 금지 칸. UseCase 는 가짜다(기간 · 필터 판정은 Processor 시험). */
@WebMvcTest(SettlementAdminController.class)
@Import({ResourceServerSecurityConfigurer.class, JwtVerificationPropertiesConfig.class})
@ImportAutoConfiguration(FallbackErrorAutoConfiguration.class)
class SettlementAdminControllerTest {

    private static final String DAYS_PATH = "/api/v1/admin/settlements";
    private static final String MISMATCHES_PATH = DAYS_PATH + "/mismatches";
    private static final LocalDate FROM = LocalDate.parse("2026-11-01");
    private static final LocalDate TO = LocalDate.parse("2026-11-20");
    private static final Instant AT = Instant.parse("2026-11-21T00:00:00Z");

    @Autowired MockMvcTester mvc;
    @MockitoBean SettlementDayAdminUseCase dayUseCase;
    @MockitoBean SettlementMismatchAdminUseCase mismatchUseCase;

    @Test
    @DisplayName("매출일 요약 — 운영자 칸만 싣고(실행 아이디 · 내부 아이디 없음) 금액은 {amount, currency}, 시각은 UTC, 응답은 no-store 다")
    void adminReceivesDaySummaryWithSafeContract() {
        SettlementDayAdminItem item = new SettlementDayAdminItem(TO, SettlementDayStatus.RECONCILED.toMetadata(), 3, MoneyItem.of(-12_000, "KRW"),
            MoneyItem.of(300, "KRW"), MoneyItem.of(-12_300, "KRW"), 2, AT, AT.plusSeconds(60),
            new SettlementDayAdminItem.PayoutSchedule(List.of(TO.plusDays(2), TO.plusDays(4)), 1, "TOSS_SETTLEMENT", AT));
        given(dayUseCase.search(any())).willReturn(List.of(item));

        MvcTestResult result = get(DAYS_PATH + "?from=2026-11-01&to=2026-11-20", MemberRole.ADMIN);

        assertThat(result).hasStatusOk();
        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
        assertThat(result).bodyJson().extractingPath("$.dataBody[0]").asMap().containsOnlyKeys("soldDate", "status", "itemCount", "pgAmountTotal",
            "feeTotal", "payOutTotal", "mismatchCount", "collectedAt", "reconciledAt", "payoutSchedule");
        assertThat(result).bodyJson().extractingPath("$.dataBody[0].soldDate").isEqualTo("2026-11-20");
        assertThat(result).bodyJson().extractingPath("$.dataBody[0].status.code").isEqualTo("RECONCILED");
        assertThat(result).bodyJson().extractingPath("$.dataBody[0].status.name").isEqualTo("대사 완료");
        assertThat(result).bodyJson().extractingPath("$.dataBody[0].pgAmountTotal.amount").asNumber().isEqualTo(-12_000);
        assertThat(result).bodyJson().extractingPath("$.dataBody[0].pgAmountTotal.currency").isEqualTo("KRW");
        assertThat(result).bodyJson().extractingPath("$.dataBody[0].mismatchCount").asNumber().isEqualTo(2);
        assertThat(result).bodyJson().extractingPath("$.dataBody[0].collectedAt").isEqualTo("2026-11-21T00:00:00Z");
        assertThat(result).bodyJson().extractingPath("$.dataBody[0].payoutSchedule").asMap()
            .containsOnlyKeys("dates", "undatedItemCount", "source", "observedAt");
        assertThat(result).bodyJson().extractingPath("$.dataBody[0].payoutSchedule.dates").asList().containsExactly("2026-11-22", "2026-11-24");
        assertThat(result).bodyJson().extractingPath("$.dataBody[0].payoutSchedule.undatedItemCount").asNumber().isEqualTo(1);
        assertThat(result).bodyJson().extractingPath("$.dataBody[0].payoutSchedule.source").isEqualTo("TOSS_SETTLEMENT");
        assertThat(result).bodyJson().extractingPath("$.dataBody[0].payoutSchedule.observedAt").isEqualTo("2026-11-21T00:00:00Z");
        verify(dayUseCase).search(new SettlementDaySearchCommand(FROM, TO));
    }

    @Test
    @DisplayName("매출일 요약 — 행이 없는 기간은 200 빈 목록이다(빈 날짜를 채우지 않는다)")
    void emptyPeriodIsEmptyList() {
        given(dayUseCase.search(any())).willReturn(List.of());

        MvcTestResult result = get(DAYS_PATH + "?from=2026-11-01&to=2026-11-20", MemberRole.OWNER);

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.dataBody").asList().isEmpty();
    }

    @Test
    @DisplayName("매출일 요약 — 지급 예정일을 관측할 수 없는 행은 payoutSchedule이 null이다")
    void unavailablePayoutScheduleIsNull() {
        MoneyItem zero = MoneyItem.of(0, "KRW");
        given(dayUseCase.search(any())).willReturn(List.of(
            new SettlementDayAdminItem(TO, SettlementDayStatus.FAILED.toMetadata(), 0, zero, zero, zero, 0, null, null, null)));

        MvcTestResult result = get(DAYS_PATH + "?from=2026-11-01&to=2026-11-20", MemberRole.ADMIN);

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.dataBody[0]").asMap().containsEntry("payoutSchedule", null);
    }

    @Test
    @DisplayName("매출일 요약 — 저장소 장애는 기존 서버 오류 응답으로 나간다")
    void repositoryFailureIsServerError() {
        given(dayUseCase.search(any())).willThrow(new DataAccessResourceFailureException("synthetic repository failure"));

        MvcTestResult result = get(DAYS_PATH + "?from=2026-11-01&to=2026-11-20", MemberRole.ADMIN);

        assertThat(result).hasStatus(500);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("COMMON_000");
        assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
    }

    @Test
    @DisplayName("매출일 요약 항목 칸은 계약 순서 그대로이고 실행 아이디 · 내부 아이디 칸이 없다")
    void dayItemComponentsAreContract() {
        assertThat(Arrays.stream(SettlementDayAdminItem.class.getRecordComponents()).map(RecordComponent::getName)).containsExactly(
            "soldDate", "status", "itemCount", "pgAmountTotal", "feeTotal", "payOutTotal", "mismatchCount", "collectedAt", "reconciledAt", "payoutSchedule");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
        ?to=2026-11-20                  | SETTLEMENT_103
        ?from=2026-11-01                | SETTLEMENT_105
        ?from=2026-11-1&to=2026-11-20   | SETTLEMENT_104
        ?from=2026-13-01&to=2026-11-20  | SETTLEMENT_104
        ?from=2026-11-01&to=20261120    | SETTLEMENT_106
        ?from=abc&to=2026-11-20         | SETTLEMENT_104
        """)
    @DisplayName("매출일 요약 — 기간 누락 · 날짜 형식 오류는 유스케이스 전에 400 이고 코드는 필드별 SETTLEMENT_103~106 이다")
    void invalidDayPeriodFailsBeforeQuery(String query, String code) {
        MvcTestResult result = get(DAYS_PATH + query, MemberRole.ADMIN);

        assertThat(result).hasStatus(400);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        verifyNoInteractions(dayUseCase);
    }

    @Test
    @DisplayName("기간 규칙 위반(시작 > 끝 · 92일 초과 · 오늘 이후)은 Processor 의 SETTLEMENT_111 · 112 가 400 봉투로 나간다")
    void periodRuleViolationsAreEnvelopes() {
        given(dayUseCase.search(any())).willThrow(new SettlementException(SettlementErrorCode.QUERY_PERIOD_INVALID));

        MvcTestResult result = get(DAYS_PATH + "?from=2026-11-20&to=2026-11-01", MemberRole.ADMIN);

        assertThat(result).hasStatus(400);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("SETTLEMENT_111");

        given(mismatchUseCase.search(any())).willThrow(new SettlementException(SettlementErrorCode.QUERY_PERIOD_PAIR_REQUIRED));
        MvcTestResult pair = get(MISMATCHES_PATH + "?from=2026-11-01", MemberRole.ADMIN);

        assertThat(pair).hasStatus(400);
        assertThat(pair).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("SETTLEMENT_113");
    }

    @Test
    @DisplayName("불일치 목록 — 결제키는 가린 값 · 결제 아이디는 문자열 · 금액 · 메타데이터를 싣고 주문번호 · 고객 정보 칸이 없다")
    void adminReceivesMismatchPageWithMaskedKeyAndNoOrderOrCustomerFields() {
        SettlementMismatchAdminItem item = new SettlementMismatchAdminItem("4611686018427387904", TO, "tgen_abc***", "4611686018427387905",
            SettlementMismatchType.AMOUNT.toMetadata(), SettlementMismatchStatus.RESOLVED.toMetadata(), SettlementMismatchResolution.AUTO_CLEARED.toMetadata(),
            MoneyItem.of(129_000, "KRW"), MoneyItem.of(100_000, "KRW"), AT, AT.plusSeconds(60), null);
        given(mismatchUseCase.search(any())).willReturn(new PageResponse<>(List.of(item), 0, 20, 1, 1));

        MvcTestResult result = get(MISMATCHES_PATH + "?status=RESOLVED&type=AMOUNT&from=2026-11-01&to=2026-11-20&page=0&size=20", MemberRole.ADMIN);

        assertThat(result).hasStatusOk();
        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0]").asMap().containsOnlyKeys("mismatchId", "soldDate", "paymentKey", "paymentId",
            "type", "status", "resolution", "expected", "actual", "detectedAt", "resolvedAt", "resolutionNote");
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].mismatchId").isEqualTo("4611686018427387904");
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].paymentKey").isEqualTo("tgen_abc***");
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].paymentId").isEqualTo("4611686018427387905");
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].type.code").isEqualTo("AMOUNT");
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].status.code").isEqualTo("RESOLVED");
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].resolution.code").isEqualTo("AUTO_CLEARED");
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].expected.amount").asNumber().isEqualTo(129_000);
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].actual.currency").isEqualTo("KRW");
        assertThat(result).bodyJson().extractingPath("$.dataBody.totalElements").asNumber().isEqualTo(1);
        verify(mismatchUseCase).search(new SettlementMismatchSearchCommand(SettlementMismatchStatusFilter.RESOLVED, SettlementMismatchTypeFilter.AMOUNT, FROM, TO, 0, 20));
        assertThat(Arrays.stream(SettlementMismatchAdminItem.class.getRecordComponents()).map(RecordComponent::getName)).containsExactly(
            "mismatchId", "soldDate", "paymentKey", "paymentId", "type", "status", "resolution", "expected", "actual", "detectedAt", "resolvedAt",
            "resolutionNote");
    }

    @Test
    @DisplayName("불일치 목록 — 결제 기록 누락은 결제 아이디가 null 이고 미해결은 해결 방법 · 시각이 null 이다")
    void nullableColumnsAreNull() {
        SettlementMismatchAdminItem item = new SettlementMismatchAdminItem("1", TO, "***", null, SettlementMismatchType.MISSING_IN_LEDGER.toMetadata(),
            SettlementMismatchStatus.OPEN.toMetadata(), null, MoneyItem.of(0, "KRW"), MoneyItem.of(5_000, "KRW"), AT, null, null);
        given(mismatchUseCase.search(any())).willReturn(new PageResponse<>(List.of(item), 0, 20, 1, 1));

        MvcTestResult result = get(MISMATCHES_PATH, MemberRole.ADMIN);

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].paymentId").isNull();
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].resolution").isNull();
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].resolvedAt").isNull();
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].resolutionNote").isNull();
    }

    @Test
    @DisplayName("불일치 목록 — 필터 없는 기본 요청은 상태 · 종류 · 기간 없이 page 0 · size 20 이다")
    void defaultRequestHasNoFilters() {
        given(mismatchUseCase.search(any())).willReturn(new PageResponse<>(List.of(), 0, 20, 0, 0));

        assertThat(get(MISMATCHES_PATH, MemberRole.ADMIN)).hasStatusOk();

        verify(mismatchUseCase).search(new SettlementMismatchSearchCommand(null, null, null, null, 0, 20));
    }

    @ParameterizedTest
    @CsvSource({"page=-1,SETTLEMENT_107", "size=0,SETTLEMENT_108", "size=101,SETTLEMENT_108", "status=closed,SETTLEMENT_109", "type=other,SETTLEMENT_110",
        "from=2026-13-01&to=2026-11-20,SETTLEMENT_104", "from=2026-11-01&to=abc,SETTLEMENT_106"})
    @DisplayName("불일치 목록 — 페이지 · 크기 범위, 상태 · 종류 값, 날짜 형식 오류는 유스케이스 전에 400 이고 필드별 SETTLEMENT_104~110 이다")
    void invalidFiltersFailBeforeQuery(String query, String code) {
        MvcTestResult result = get(MISMATCHES_PATH + "?" + query, MemberRole.ADMIN);

        assertThat(result).hasStatus(400);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        verifyNoInteractions(mismatchUseCase);
    }

    @ParameterizedTest
    @ValueSource(strings = {DAYS_PATH + "?from=2026-11-01&to=2026-11-20", MISMATCHES_PATH})
    @DisplayName("비로그인은 401, 고객은 403 이고 유스케이스를 부르지 않는다")
    void anonymousAndCustomerCannotRead(String uri) {
        assertThat(mvc.get().uri(uri).exchange()).hasStatus(401);
        assertThat(get(uri, MemberRole.CUSTOMER)).hasStatus(403);
        verifyNoInteractions(dayUseCase, mismatchUseCase);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = MemberRole.class, names = {"ADMIN", "OWNER"})
    @DisplayName("정산 조회는 SETTLEMENT_READ 라 ADMIN · OWNER 는 두 경로 모두 200 이다")
    void settlementReadersMayRead(MemberRole role) {
        given(dayUseCase.search(any())).willReturn(List.of());
        given(mismatchUseCase.search(any())).willReturn(new PageResponse<>(List.of(), 0, 20, 0, 0));

        assertThat(get(DAYS_PATH + "?from=2026-11-01&to=2026-11-20", role)).hasStatusOk();
        assertThat(get(MISMATCHES_PATH, role)).hasStatusOk();
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = MemberRole.class, names = {"MANAGER", "STAFF"})
    @DisplayName("MANAGER · STAFF 는 SETTLEMENT_READ 가 없어 두 경로 모두 403 · SECURITY_005 이고 유스케이스를 부르지 않는다")
    void nonSettlementOperatorsMayNotRead(MemberRole role) {
        SecurityEnvelopeAssertions.assertEnvelope(get(DAYS_PATH + "?from=2026-11-01&to=2026-11-20", role).getResponse(), SecurityErrorCode.FORBIDDEN);
        SecurityEnvelopeAssertions.assertEnvelope(get(MISMATCHES_PATH, role).getResponse(), SecurityErrorCode.FORBIDDEN);
        verifyNoInteractions(dayUseCase, mismatchUseCase);
    }

    // ---- 불일치 직접 해소 (#219 PR3b) ----

    private static final long MISMATCH_ID = 4_611_686_018_427_387_904L;
    private static final String RESOLVE_PATH = MISMATCHES_PATH + "/" + MISMATCH_ID + "/resolve";
    private static final String REASON = "PG 정산서에서 승인 금액을 직접 확인함";

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = MemberRole.class, names = {"ADMIN", "OWNER"})
    @DisplayName("직접 해소는 SETTLEMENT_MANAGE 라 ADMIN · OWNER 가 200 이고, 닫힌 한 건을 no-store 로 돌려준다 — 사유는 있고 해소한 관리자 · 주문번호 · 결제키 원문은 없다")
    void settlementManagersResolve(MemberRole role) throws Exception {
        given(mismatchUseCase.resolve(any())).willReturn(manualItem());

        MvcTestResult result = resolve(RESOLVE_PATH, role, reasonBody(REASON));

        assertThat(result).hasStatusOk();
        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
        assertThat(result).bodyJson().extractingPath("$.dataBody").asMap().containsOnlyKeys("mismatchId", "soldDate", "paymentKey", "paymentId", "type", "status",
            "resolution", "expected", "actual", "detectedAt", "resolvedAt", "resolutionNote");
        assertThat(result).bodyJson().extractingPath("$.dataBody.mismatchId").isEqualTo("4611686018427387904");
        assertThat(result).bodyJson().extractingPath("$.dataBody.status.code").isEqualTo("RESOLVED");
        assertThat(result).bodyJson().extractingPath("$.dataBody.resolution.code").isEqualTo("MANUAL");
        assertThat(result).bodyJson().extractingPath("$.dataBody.resolution.name").isEqualTo("직접 확인 후 해소");
        assertThat(result).bodyJson().extractingPath("$.dataBody.resolutionNote").isEqualTo(REASON);
        assertThat(result).bodyJson().extractingPath("$.dataBody.paymentKey").isEqualTo("tgen_abc***");
        assertThat(result).bodyJson().extractingPath("$.dataBody.resolvedAt").isEqualTo("2026-11-21T00:01:00Z");
        String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(body).doesNotContain("resolvedBy", "adminMemberId", "orderId", "pgOrderId", "tgen_abcdefghijklmnop");
        verify(mismatchUseCase).resolve(new SettlementMismatchResolveCommand(MISMATCH_ID, TestTokens.MEMBER_ID, REASON));
    }

    @Test
    @DisplayName("직접 해소 사유는 앞뒤 공백(전각 공백 포함)을 뺀 뒤 검증하고 그 값을 유스케이스에 넘긴다 — 공백을 뺀 500자는 통과한다")
    void reasonIsTrimmedBeforeValidation() {
        given(mismatchUseCase.resolve(any())).willReturn(manualItem());

        assertThat(resolve(RESOLVE_PATH, MemberRole.ADMIN, reasonBody("  확인함 \\u3000"))).hasStatusOk();
        assertThat(resolve(RESOLVE_PATH, MemberRole.ADMIN, reasonBody("  " + "가".repeat(500) + "  "))).hasStatusOk();

        verify(mismatchUseCase).resolve(new SettlementMismatchResolveCommand(MISMATCH_ID, TestTokens.MEMBER_ID, "확인함"));
        verify(mismatchUseCase).resolve(new SettlementMismatchResolveCommand(MISMATCH_ID, TestTokens.MEMBER_ID, "가".repeat(500)));
    }

    @ParameterizedTest(name = "{0} → {1}")
    @CsvSource(delimiter = '|', value = {
        "{}|SETTLEMENT_115",
        "{\"reason\":null}|SETTLEMENT_115",
        "{\"reason\":\"\"}|SETTLEMENT_115",
        "{\"reason\":\"   \"}|SETTLEMENT_115",
        // @NotBlank 가 못 거르는 유니코드 공백만인 사유도 공백을 뺀 뒤 비어 있다
        "{\"reason\":\"\\u3000\\u3000\"}|SETTLEMENT_115",
        "{\"reason\":\" \\u2029\\u3000\\t\"}|SETTLEMENT_115",
        "{\"reason\":\"확인\\n완료\"}|SETTLEMENT_117",
        "{\"reason\":\"확인\\t완료\"}|SETTLEMENT_117",
        "{\"reason\":\"확인\\u2028완료\"}|SETTLEMENT_117",
        "{\"reason\":\"확인\\u200B완료\"}|SETTLEMENT_117",
        "{\"reason\"|PAYMENT_100"
    })
    @DisplayName("직접 해소 본문 — 사유 없음 · 공백만 SETTLEMENT_115, 제어 · 서식 문자 SETTLEMENT_117, 깨진 JSON PAYMENT_100 이고 유스케이스를 부르지 않는다")
    void invalidResolveBody(String body, String code) {
        MvcTestResult result = resolve(RESOLVE_PATH, MemberRole.OWNER, body);

        assertThat(result).hasStatus(400);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        verifyNoInteractions(mismatchUseCase);
    }

    @Test
    @DisplayName("직접 해소 사유가 공백을 뺀 뒤 501자면 400 SETTLEMENT_116 이고 유스케이스를 부르지 않는다")
    void reasonLongerThan500IsRejected() {
        MvcTestResult result = resolve(RESOLVE_PATH, MemberRole.ADMIN, reasonBody("가".repeat(501)));

        assertThat(result).hasStatus(400);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("SETTLEMENT_116");
        verifyNoInteractions(mismatchUseCase);
    }

    @ParameterizedTest(name = "{0} → {1}")
    @CsvSource({"0,SETTLEMENT_114", "-5,SETTLEMENT_114", "abc,PAYMENT_198", "99999999999999999999,PAYMENT_198"})
    @DisplayName("직접 해소 경로의 불일치 아이디가 양수가 아니면 400 SETTLEMENT_114, 숫자가 아니거나 범위를 넘으면 400 PAYMENT_198 이고 유스케이스를 부르지 않는다")
    void invalidMismatchIdFailsBeforeUseCase(String id, String code) {
        MvcTestResult result = resolve(MISMATCHES_PATH + "/" + id + "/resolve", MemberRole.ADMIN, reasonBody(REASON));

        assertThat(result).hasStatus(400);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        verifyNoInteractions(mismatchUseCase);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({"MISMATCH_NOT_FOUND,404,SETTLEMENT_005", "MISMATCH_ALREADY_RESOLVED,409,SETTLEMENT_006", "MISMATCH_RESOLVE_CONFLICT,409,SETTLEMENT_007"})
    @DisplayName("직접 해소의 업무 오류는 없음 404 SETTLEMENT_005 · 이미 해결 409 SETTLEMENT_006 · 동시 수정 409 SETTLEMENT_007 봉투로 나가고 사유를 되돌려 싣지 않는다")
    void resolveBusinessErrorsAreEnvelopes(SettlementErrorCode errorCode, int status, String code) throws Exception {
        given(mismatchUseCase.resolve(any())).willThrow(new SettlementException(errorCode));

        MvcTestResult result = resolve(RESOLVE_PATH, MemberRole.ADMIN, reasonBody(REASON));

        assertThat(result).hasStatus(status);
        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultMessage").isEqualTo(errorCode.getMessage());
        assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8)).doesNotContain(REASON);
    }

    @Test
    @DisplayName("MANAGER · STAFF · 고객은 직접 해소 403 · SECURITY_005, 토큰 없으면 401 이고 유스케이스를 부르지 않는다 — 읽기 권한(SETTLEMENT_READ)으로는 닫을 수 없다")
    void othersMayNotResolve() {
        for (MemberRole role : List.of(MemberRole.MANAGER, MemberRole.STAFF, MemberRole.CUSTOMER)) {
            SecurityEnvelopeAssertions.assertEnvelope(resolve(RESOLVE_PATH, role, reasonBody(REASON)).getResponse(), SecurityErrorCode.FORBIDDEN);
        }
        SecurityEnvelopeAssertions.assertEnvelope(mvc.post().uri(RESOLVE_PATH).contentType(MediaType.APPLICATION_JSON).content(reasonBody(REASON)).exchange()
            .getResponse(), SecurityErrorCode.UNAUTHORIZED);
        verifyNoInteractions(mismatchUseCase);
    }

    @Test
    @DisplayName("직접 해소 핸들러는 감사 행위 SETTLEMENT_MISMATCH_RESOLVE(감사 Processor 상수와 같다)와 SETTLEMENT_MANAGE 를 선언한다")
    void resolveHandlerDeclaresAuditAndAuthority() {
        Method handler = Arrays.stream(SettlementAdminController.class.getDeclaredMethods()).filter(method -> method.getName().equals("resolveMismatch"))
            .findFirst().orElseThrow();

        assertThat(handler.getAnnotation(AdminAudited.class).action()).isEqualTo(SettlementAdminAuditProcessor.MISMATCH_RESOLVE).isEqualTo("SETTLEMENT_MISMATCH_RESOLVE");
        assertThat(handler.getAnnotation(PreAuthorize.class).value()).isEqualTo(AdminAuthority.SETTLEMENT_MANAGE);
    }

    private MvcTestResult resolve(String uri, MemberRole role, String body) {
        return mvc.post().uri(uri).header(HttpHeaders.AUTHORIZATION, bearer(role)).contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    /** {@code reasonJson} 은 JSON 문자열 안에 그대로 들어간다 — 이스케이프가 필요한 문자는 호출자가 쓴다. */
    private static String reasonBody(String reasonJson) {
        return "{\"reason\":\"" + reasonJson + "\"}";
    }

    private static SettlementMismatchAdminItem manualItem() {
        return new SettlementMismatchAdminItem("4611686018427387904", TO, "tgen_abc***", "4611686018427387905", SettlementMismatchType.AMOUNT.toMetadata(),
            SettlementMismatchStatus.RESOLVED.toMetadata(), SettlementMismatchResolution.MANUAL.toMetadata(), MoneyItem.of(129_000, "KRW"),
            MoneyItem.of(100_000, "KRW"), AT, AT.plusSeconds(60), REASON);
    }

    private MvcTestResult get(String uri, MemberRole role) {
        return mvc.get().uri(uri).header(HttpHeaders.AUTHORIZATION, bearer(role)).exchange();
    }

    private static String bearer(MemberRole role) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue();
    }
}
