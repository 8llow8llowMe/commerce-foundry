package com.commercefoundry.domainlayer.order.adapter.in.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.common.dto.item.MoneyItem;
import com.commercefoundry.domainlayer.order.adapter.in.admin.dto.request.ClaimNoRefundConfirmationRequest;
import com.commercefoundry.domainlayer.order.adapter.in.admin.dto.request.ClaimRefundConfirmationRequest;
import com.commercefoundry.domainlayer.order.adapter.in.admin.dto.response.ClaimOrderSettlementPreviewResponse;
import com.commercefoundry.domainlayer.order.adapter.in.admin.presenter.ManualRefundReconciliationAdminPresenter;
import com.commercefoundry.domainlayer.order.application.command.ClaimNoRefundConfirmationCommand;
import com.commercefoundry.domainlayer.order.application.command.ClaimOrderSettlementCommand;
import com.commercefoundry.domainlayer.order.application.command.ClaimRefundConfirmationCommand;
import com.commercefoundry.domainlayer.order.application.command.ClaimReturnApprovalCommand;
import com.commercefoundry.domainlayer.order.application.model.ClaimAdminFilter;
import com.commercefoundry.domainlayer.order.application.port.in.ClaimAdminUseCase;
import com.commercefoundry.domainlayer.order.application.port.out.ManualRefundReconciliationAdminQueryPort.Observation;
import com.commercefoundry.domainlayer.order.application.port.out.ManualRefundReconciliationAdminQueryPort;
import com.commercefoundry.domainlayer.order.application.service.ManualRefundReconciliationAdminFacade;
import com.commercefoundry.domainlayer.order.application.service.processor.ManualRefundReconciliationAdminProcessor;
import com.commercefoundry.domainlayer.order.domain.model.ClaimOrderSettlementPolicy.Action;
import com.commercefoundry.domainlayer.order.domain.model.ClaimOrderSettlementPolicy.Notice;
import com.commercefoundry.domainlayer.order.domain.model.ManualNoRefundSource;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundChannel;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundObservationReason;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import com.commercefoundry.domainlayer.order.domain.model.ReturnRefundPolicy;
import com.commercefoundry.persistence.dto.PageResponse;
import com.commercefoundry.security.error.SecurityErrorCode;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.resourceserver.ResourceServerSecurityConfigurer;
import com.commercefoundry.security.support.SecurityEnvelopeAssertions;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.domain.PageImpl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * 어드민 클레임 조회 API 의 인가 계약 (#587) — 클레임 조회는 주문 업무라 {@code AdminAuthority.ORDER_READ} 다. 테스트 값은 모두 가짜다.
 * 슬라이스라 {@code *BeansConfig} 가 빠지므로 보안 구성을 직접 import 한다 ({@code security-guide.md} §5-3).
 */
@WebMvcTest({ClaimAdminController.class, ManualRefundReconciliationAdminController.class})
@Import({ResourceServerSecurityConfigurer.class, JwtVerificationPropertiesConfig.class, ManualRefundReconciliationAdminFacade.class,
    ManualRefundReconciliationAdminProcessor.class, ManualRefundReconciliationAdminPresenter.class})
class ClaimAdminControllerTest {

    private static final String PATH = "/api/v1/admin/claims";

    @Autowired
    private MockMvcTester mvc;

    @MockitoBean
    private ClaimAdminUseCase claimAdminUseCase;

    @MockitoBean
    private ManualRefundReconciliationAdminQueryPort reconciliationQuery;

    private static String bearer(MemberRole role) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue();
    }

    private MvcTestResult getClaims(MemberRole role) {
        return mvc.get().uri(PATH).header(HttpHeaders.AUTHORIZATION, bearer(role)).exchange();
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = MemberRole.class, names = {"ADMIN", "OWNER", "MANAGER", "STAFF"})
    @DisplayName("클레임 목록은 ORDER_READ 라 ADMIN · OWNER · MANAGER · STAFF 모두 200 이고 관리자 아이디는 토큰에서 온다 (#587)")
    void orderReadersMayListClaims(MemberRole role) {
        given(claimAdminUseCase.getClaims(any(), anyLong())).willReturn(new PageResponse<>(List.of(), 0, 20, 0, 0));

        assertThat(getClaims(role)).hasStatusOk();

        verify(claimAdminUseCase).getClaims(any(ClaimAdminFilter.class), eq(TestTokens.MEMBER_ID));
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = MemberRole.class, names = {"ADMIN", "OWNER", "MANAGER", "STAFF"})
    @DisplayName("클레임 상세도 ORDER_READ 라 ADMIN · OWNER · MANAGER · STAFF 모두 유스케이스에 닿고 관리자 아이디는 토큰에서 온다 (#587)")
    void orderReadersMayReadClaim(MemberRole role) {
        assertThat(mvc.get().uri(PATH + "/1").header(HttpHeaders.AUTHORIZATION, bearer(role)).exchange()).hasStatusOk();

        verify(claimAdminUseCase).getClaim(1L, TestTokens.MEMBER_ID);
    }

    @Test
    @DisplayName("고객 토큰은 목록 · 상세 모두 403 · SECURITY_005, 토큰 없으면 401 · SECURITY_001 이고 유스케이스를 부르지 않는다")
    void customerAndAnonymousMayNotListClaims() {
        for (String uri : List.of(PATH, PATH + "/1")) {
            SecurityEnvelopeAssertions.assertEnvelope(
                mvc.get().uri(uri).header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.CUSTOMER)).exchange().getResponse(), SecurityErrorCode.FORBIDDEN);
            SecurityEnvelopeAssertions.assertEnvelope(mvc.get().uri(uri).exchange().getResponse(), SecurityErrorCode.UNAUTHORIZED);
        }
        verifyNoInteractions(claimAdminUseCase);
    }

    private MvcTestResult retry(MemberRole role, String body) {
        return mvc.post().uri(PATH + "/1/retries").header(HttpHeaders.AUTHORIZATION, bearer(role)).contentType(MediaType.APPLICATION_JSON).content(body)
            .exchange();
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = MemberRole.class, names = {"ADMIN", "OWNER", "MANAGER"})
    @DisplayName("다시 시도는 ORDER_MANAGE 라 ADMIN · OWNER · MANAGER 가 유스케이스에 닿고 버전은 본문, 관리자 아이디는 토큰에서 온다 (#17 A2b)")
    void orderManagersMayRetry(MemberRole role) {
        assertThat(retry(role, "{\"expectedVersion\":3}")).hasStatusOk();

        verify(claimAdminUseCase).retry(1L, 3L, TestTokens.MEMBER_ID);
    }

    @Test
    @DisplayName("STAFF · 고객은 다시 시도 403 · SECURITY_005, 토큰 없으면 401 이고 유스케이스를 부르지 않는다 (#17 A2b)")
    void readersMayNotRetry() {
        for (MemberRole role : List.of(MemberRole.STAFF, MemberRole.CUSTOMER)) {
            SecurityEnvelopeAssertions.assertEnvelope(retry(role, "{\"expectedVersion\":3}").getResponse(), SecurityErrorCode.FORBIDDEN);
        }
        SecurityEnvelopeAssertions.assertEnvelope(mvc.post().uri(PATH + "/1/retries").contentType(MediaType.APPLICATION_JSON)
            .content("{\"expectedVersion\":3}").exchange().getResponse(), SecurityErrorCode.UNAUTHORIZED);
        verifyNoInteractions(claimAdminUseCase);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"{}", "{\"expectedVersion\":null}", "{\"expectedVersion\":-1}"})
    @DisplayName("expectedVersion 이 없거나 음수면 400 · ORDER_169 이고 유스케이스를 부르지 않는다 (#17 A2b)")
    void retryRequiresExpectedVersion(String body) {
        MvcTestResult result = retry(MemberRole.ADMIN, body);

        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_169");
        verifyNoInteractions(claimAdminUseCase);
    }

    @Test
    @DisplayName("양수가 아닌 클레임 아이디의 다시 시도는 400 · ORDER_166 이다 (#17 A2b)")
    void retryRejectsNonPositiveClaimId() {
        MvcTestResult result = mvc.post().uri(PATH + "/0/retries").header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.ADMIN))
            .contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":3}").exchange();

        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_166");
        verifyNoInteractions(claimAdminUseCase);
    }

    // ---- 수동 환불 확정 · 복원 생략 종결 (#17 A3) ----

    private static final String DECISION_BODY = "{\"expectedVersion\":3,\"reason\":\"결제 관리 화면에서 취소 완료 확인\"}";
    /** 수동 환불 확정만 실제로 환불한 경로(channel)를 받는다 (#693). */
    private static final String CONFIRMATION_BODY = "{\"expectedVersion\":3,\"reason\":\"결제 관리 화면에서 취소 완료 확인\",\"channel\":\"PG\"}";

    private MvcTestResult decide(String action, MemberRole role, String body) {
        return mvc.post().uri(PATH + "/1/" + action).header(HttpHeaders.AUTHORIZATION, bearer(role)).contentType(MediaType.APPLICATION_JSON).content(body)
            .exchange();
    }

    /** 확정 · 종결 본문 검증을 함께 보는 시험용 — 수동 환불 확정에는 올바른 channel 을 붙여 버전 · 사유 검증만 보이게 한다. */
    private static String bodyFor(String action, String body) {
        return action.equals("refund-confirmation") ? body.substring(0, body.length() - 1) + ",\"channel\":\"PG\"}" : body;
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = MemberRole.class, names = {"ADMIN", "OWNER"})
    @DisplayName("수동 환불 확정 · 복원 생략 종결은 SETTLEMENT_MANAGE 라 ADMIN · OWNER 만 유스케이스에 닿고 버전 · 사유 · 경로는 본문, 관리자 아이디는 토큰에서 온다 (#17 A3)")
    void settlementManagersMayDecide(MemberRole role) {
        assertThat(decide("refund-confirmation", role, CONFIRMATION_BODY)).hasStatusOk();
        assertThat(decide("completion", role, DECISION_BODY)).hasStatusOk();

        verify(claimAdminUseCase).confirmRefund(new ClaimRefundConfirmationCommand(1L, 3L, "결제 관리 화면에서 취소 완료 확인", ManualRefundChannel.PG, null, null),
            TestTokens.MEMBER_ID);
        verify(claimAdminUseCase).complete(1L, 3L, "결제 관리 화면에서 취소 완료 확인", TestTokens.MEMBER_ID);
    }

    @Test
    @DisplayName("MANAGER(다시 시도는 가능) · STAFF · 고객은 확정 · 종결 403 · SECURITY_005, 토큰 없으면 401 이고 유스케이스를 부르지 않는다 (#17 A3)")
    void othersMayNotDecide() {
        for (String action : List.of("refund-confirmation", "completion")) {
            String body = bodyFor(action, DECISION_BODY);
            for (MemberRole role : List.of(MemberRole.MANAGER, MemberRole.STAFF, MemberRole.CUSTOMER)) {
                SecurityEnvelopeAssertions.assertEnvelope(decide(action, role, body).getResponse(), SecurityErrorCode.FORBIDDEN);
            }
            SecurityEnvelopeAssertions.assertEnvelope(mvc.post().uri(PATH + "/1/" + action).contentType(MediaType.APPLICATION_JSON).content(body)
                .exchange().getResponse(), SecurityErrorCode.UNAUTHORIZED);
        }
        verifyNoInteractions(claimAdminUseCase);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(ManualRefundChannel.class)
    @DisplayName("수동 환불 확정의 channel 은 PG · OFF_PG 를 그대로 명령의 경로로 넘긴다 (#693)")
    void refundConfirmationChannelReachesCommand(ManualRefundChannel channel) {
        String body = "{\"expectedVersion\":3,\"reason\":\"계좌 송금 확인\",\"channel\":\"" + channel.name() + "\"}";

        assertThat(decide("refund-confirmation", MemberRole.OWNER, body)).hasStatusOk();

        verify(claimAdminUseCase).confirmRefund(new ClaimRefundConfirmationCommand(1L, 3L, "계좌 송금 확인", channel, null, null), TestTokens.MEMBER_ID);
    }

    @ParameterizedTest(name = "[{0}]")
    @ValueSource(strings = {"", ",\"channel\":null", ",\"channel\":\"\"", ",\"channel\":\"pg\"", ",\"channel\":\"off_pg\"", ",\"channel\":\"BANK\"",
        ",\"channel\":\"PG \"", ",\"channel\":\"OFF-PG\""})
    @DisplayName("수동 환불 확정의 channel 이 없거나 PG · OFF_PG 정확 일치가 아니면 400 · ORDER_175 이고(역직렬화 폴백 ORDER_100 이 아니다) 유스케이스를 부르지 않는다 (#693)")
    void refundConfirmationRequiresChannel(String channel) {
        MvcTestResult result = decide("refund-confirmation", MemberRole.OWNER, "{\"expectedVersion\":3,\"reason\":\"확인\"" + channel + "}");

        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_175");
        verifyNoInteractions(claimAdminUseCase);
    }

    @ParameterizedTest(name = "{0} → {1}")
    @org.junit.jupiter.params.provider.CsvSource(delimiter = '|', value = {
        "{\"reason\":\"확인\"}|ORDER_169",
        "{\"expectedVersion\":-1,\"reason\":\"확인\"}|ORDER_169",
        "{\"expectedVersion\":3}|ORDER_170",
        "{\"expectedVersion\":3,\"reason\":\"   \"}|ORDER_170",
        "{\"expectedVersion\":3,\"reason\":\"확인\\n완료\"}|ORDER_151",
        // 도메인 isBlank(Character.isWhitespace)와 같은 기준 — @NotBlank 가 못 거르는 유니코드 공백만인 사유도 ORDER_170 하나다
        "{\"expectedVersion\":3,\"reason\":\"\\u3000\\u3000\"}|ORDER_170",
        "{\"expectedVersion\":3,\"reason\":\"\\u2028\"}|ORDER_170",
        "{\"expectedVersion\":3,\"reason\":\" \\u2029\\u3000\\t\"}|ORDER_170",
        // 이 DTO 만 서식 문자(Cf) · 줄 · 문단 구분자(Zl · Zp)를 섞어 쓰지 못한다
        "{\"expectedVersion\":3,\"reason\":\"확인\\u2028완료\"}|ORDER_151",
        "{\"expectedVersion\":3,\"reason\":\"확인\\u2029완료\"}|ORDER_151",
        "{\"expectedVersion\":3,\"reason\":\"확인\\u200B완료\"}|ORDER_151",
        "{\"expectedVersion\":3,\"reason\":\"\\u200B\"}|ORDER_151"
    })
    @DisplayName("확정 · 종결 본문 — expectedVersion 누락 · 음수 ORDER_169, 사유 없음 · 공백 ORDER_170, 제어 문자 ORDER_151 이고 유스케이스를 부르지 않는다 (#17 A3)")
    void decisionBodyValidation(String body, String code) {
        for (String action : List.of("refund-confirmation", "completion")) {
            MvcTestResult result = decide(action, MemberRole.OWNER, bodyFor(action, body));

            assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
            assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        }
        verifyNoInteractions(claimAdminUseCase);
    }

    @Test
    @DisplayName("확정 · 종결 사유는 200자까지 받고 201자는 400 · ORDER_148 이다 (#17 A3)")
    void decisionReasonLength() {
        String max = "{\"expectedVersion\":3,\"reason\":\"" + "가".repeat(200) + "\",\"channel\":\"OFF_PG\"}";
        String over = "{\"expectedVersion\":3,\"reason\":\"" + "가".repeat(201) + "\"}";

        assertThat(decide("refund-confirmation", MemberRole.OWNER, max)).hasStatusOk();
        MvcTestResult result = decide("completion", MemberRole.OWNER, over);

        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_148");
        verify(claimAdminUseCase).confirmRefund(new ClaimRefundConfirmationCommand(1L, 3L, "가".repeat(200), ManualRefundChannel.OFF_PG, null, null),
            TestTokens.MEMBER_ID);
    }

    // ---- 수동 환불 확정의 대조 불가 결제 근거 (#879) ----

    private static final String REFUND_CONFIRMATION = "refund-confirmation";
    private static final String EVIDENCE_REASON = "합성 사유: 결제사 밖으로 환불함";

    /** {@code evidence} 는 앞에 쉼표를 붙인 JSON 칸 조각이다. */
    private static String evidenceBody(String channel, String evidence) {
        return "{\"expectedVersion\":3,\"reason\":\"" + EVIDENCE_REASON + "\",\"channel\":\"" + channel + "\"" + evidence + "}";
    }

    @ParameterizedTest(name = "{0} · {1}")
    @org.junit.jupiter.params.provider.CsvSource({
        "OFF_PG, 2024-02-29, SYNTH-TRANSFER-01",
        "OFF_PG, 2026-01-15, a",
        "OFF_PG, 2026-01-15, -0-",
        "PG, 2026-01-15, 0123456789-0123456789-0123456789-0123456789-abcdef"
    })
    @DisplayName("환불일 · 이체 확인번호를 함께 보내면 그대로 명령에 싣고 관리자 아이디는 토큰에서 온다 — channel 이 PG 여도 거절하지 않는다(결제 기록에 싣지 않을 뿐이다) (#879)")
    void refundConfirmationEvidenceReachesCommand(ManualRefundChannel channel, String refundedOn, String transferReference) {
        String evidence = ",\"refundedOn\":\"" + refundedOn + "\",\"transferReference\":\"" + transferReference + "\",\"actorId\":7";

        assertThat(decide(REFUND_CONFIRMATION, MemberRole.OWNER, evidenceBody(channel.name(), evidence))).hasStatusOk();

        verify(claimAdminUseCase).confirmRefund(
            new ClaimRefundConfirmationCommand(1L, 3L, EVIDENCE_REASON, channel, LocalDate.parse(refundedOn), transferReference), TestTokens.MEMBER_ID);
        assertThat(ClaimRefundConfirmationRequest.class.getRecordComponents()).extracting(java.lang.reflect.RecordComponent::getName)
            .containsExactly("expectedVersion", "reason", "channel", "refundedOn", "transferReference");
    }

    @Test
    @DisplayName("근거 칸을 null 로 보내면 생략한 것과 같다 (#879)")
    void nullEvidenceIsSameAsAbsent() {
        assertThat(decide(REFUND_CONFIRMATION, MemberRole.OWNER, evidenceBody("OFF_PG", ",\"refundedOn\":null,\"transferReference\":null"))).hasStatusOk();

        verify(claimAdminUseCase).confirmRefund(new ClaimRefundConfirmationCommand(1L, 3L, EVIDENCE_REASON, ManualRefundChannel.OFF_PG, null, null),
            TestTokens.MEMBER_ID);
    }

    @ParameterizedTest(name = "{0} → {1}")
    @org.junit.jupiter.params.provider.CsvSource(delimiter = '|', value = {
        // 하나만 오면 빠진 칸의 코드다
        ",\"transferReference\":\"SYNTH-01\"|ORDER_180",
        ",\"refundedOn\":null,\"transferReference\":\"SYNTH-01\"|ORDER_180",
        ",\"refundedOn\":\"2026-01-15\"|ORDER_181",
        // 형식 위반 — 빈 문자열은 생략이 아니다
        ",\"refundedOn\":\"\",\"transferReference\":\"SYNTH-01\"|ORDER_180",
        ",\"refundedOn\":\"\",\"transferReference\":\"\"|ORDER_180",
        ",\"refundedOn\":\"2026-02-30\",\"transferReference\":\"SYNTH-01\"|ORDER_180",
        ",\"refundedOn\":\"2025-02-29\",\"transferReference\":\"SYNTH-01\"|ORDER_180",
        ",\"refundedOn\":\"2026-1-5\",\"transferReference\":\"SYNTH-01\"|ORDER_180",
        ",\"refundedOn\":\"20260115\",\"transferReference\":\"SYNTH-01\"|ORDER_180",
        ",\"refundedOn\":\"2026/01/15\",\"transferReference\":\"SYNTH-01\"|ORDER_180",
        ",\"refundedOn\":\" 2026-01-15\",\"transferReference\":\"SYNTH-01\"|ORDER_180",
        ",\"refundedOn\":\"2026-01-15T00:00:00Z\",\"transferReference\":\"SYNTH-01\"|ORDER_180",
        ",\"refundedOn\":\"+12026-01-15\",\"transferReference\":\"SYNTH-01\"|ORDER_180",
        ",\"refundedOn\":\"2026-01-15\",\"transferReference\":\"\"|ORDER_181",
        ",\"refundedOn\":\"2026-01-15\",\"transferReference\":\"-\"|ORDER_181",
        ",\"refundedOn\":\"2026-01-15\",\"transferReference\":\"---\"|ORDER_181",
        ",\"refundedOn\":\"2026-01-15\",\"transferReference\":\"-\\nA\"|ORDER_181",
        ",\"refundedOn\":\"2026-01-15\",\"transferReference\":\"SYNTH 01\"|ORDER_181",
        ",\"refundedOn\":\"2026-01-15\",\"transferReference\":\"SYNTH_01\"|ORDER_181",
        ",\"refundedOn\":\"2026-01-15\",\"transferReference\":\"확인번호\"|ORDER_181",
        ",\"refundedOn\":\"2026-01-15\",\"transferReference\":\"SYNTH-01\\n\"|ORDER_181",
        ",\"refundedOn\":\"2026-01-15\",\"transferReference\":\"a0123456789012345678901234567890123456789012345678901\"|ORDER_181"
    })
    @DisplayName("근거를 하나만 보내면 빠진 칸, 형식이 틀리면 그 칸의 코드로 400 이다(ORDER_180 환불일 · ORDER_181 이체 확인번호) — channel 과 무관하고 유스케이스를 부르지 않는다 (#879)")
    void refundConfirmationEvidenceValidation(String evidence, String code) {
        for (String channel : List.of("OFF_PG", "PG")) {
            MvcTestResult result = decide(REFUND_CONFIRMATION, MemberRole.OWNER, evidenceBody(channel, evidence));

            assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
            assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
            assertThat(result).bodyJson().extractingPath("$.dataHeader.fieldErrors[0].code").isEqualTo(code);
        }
        verifyNoInteractions(claimAdminUseCase);
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    @DisplayName("근거 두 칸이 모두 틀리면 둘 다 담고, 앞 칸(버전 · 사유 · 경로) 오류가 있으면 그쪽 코드가 먼저다 — 응답 · 로그에 사유 · 입력값을 되풀이하지 않는다 (#879)")
    void refundConfirmationEvidenceErrorsAreOrderedAndNotEchoed(CapturedOutput output) throws Exception {
        String wrong = ",\"refundedOn\":\"SECRET-DATE\",\"transferReference\":\"SECRET_REFERENCE\"";

        MvcTestResult both = decide(REFUND_CONFIRMATION, MemberRole.OWNER, evidenceBody("OFF_PG", wrong));
        MvcTestResult channelFirst = decide(REFUND_CONFIRMATION, MemberRole.OWNER, evidenceBody("BANK", wrong));

        assertThat(both).bodyJson().extractingPath("$.dataHeader.fieldErrors[*].code").asArray().containsExactly("ORDER_180", "ORDER_181");
        // 확인번호 형식과 함께 계좌번호 · 고객 정보를 넣지 말라고 알린다 — 형식만으로는 계좌번호를 막지 못한다
        assertThat(both.getResponse().getContentAsString(StandardCharsets.UTF_8)).contains("하이픈만으로는 안 됩니다", "계좌번호 · 고객 정보는 입력하지 마세요");
        assertThat(channelFirst).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_175");
        assertThat(both.getResponse().getContentAsString(StandardCharsets.UTF_8)).doesNotContain("SECRET", EVIDENCE_REASON);
        assertThat(output.getAll()).doesNotContain("SECRET", EVIDENCE_REASON);
        verifyNoInteractions(claimAdminUseCase);
    }

    @Test
    @DisplayName("근거를 보내도 권한은 그대로다 — MANAGER · STAFF · 고객 403, 토큰 없으면 401 (#879)")
    void evidenceDoesNotWidenAuthority() {
        String body = evidenceBody("OFF_PG", ",\"refundedOn\":\"2026-01-15\",\"transferReference\":\"SYNTH-01\"");
        for (MemberRole role : List.of(MemberRole.MANAGER, MemberRole.STAFF, MemberRole.CUSTOMER)) {
            SecurityEnvelopeAssertions.assertEnvelope(decide(REFUND_CONFIRMATION, role, body).getResponse(), SecurityErrorCode.FORBIDDEN);
        }
        SecurityEnvelopeAssertions.assertEnvelope(mvc.post().uri(PATH + "/1/" + REFUND_CONFIRMATION).contentType(MediaType.APPLICATION_JSON).content(body)
            .exchange().getResponse(), SecurityErrorCode.UNAUTHORIZED);
        verifyNoInteractions(claimAdminUseCase);
    }

    @Test
    @DisplayName("수동 환불 확정 요청 · 명령의 toString 에는 사유 · 환불일 · 이체 확인번호가 없다 — 근거가 있었는지만 남는다 (#879)")
    void refundConfirmationToStringOmitsEvidence() {
        ClaimRefundConfirmationRequest request = new ClaimRefundConfirmationRequest(3L, EVIDENCE_REASON, "OFF_PG", "2026-01-15", "SYNTH-01");
        ClaimRefundConfirmationRequest absent = new ClaimRefundConfirmationRequest(3L, EVIDENCE_REASON, "OFF_PG", null, null);

        assertThat(request.toString()).contains("expectedVersion=3", "channel=OFF_PG", "evidence=present").doesNotContain(EVIDENCE_REASON, "2026-01-15", "SYNTH-01");
        assertThat(request.toCommand(1L).toString()).contains("claimId=1", "evidence=present").doesNotContain(EVIDENCE_REASON, "2026-01-15", "SYNTH-01");
        assertThat(absent.toString()).contains("evidence=absent").doesNotContain(EVIDENCE_REASON);
        assertThat(absent.toCommand(1L).toString()).contains("evidence=absent").doesNotContain(EVIDENCE_REASON);
        assertThat(absent.toCommand(1L).evidenceBy(TestTokens.MEMBER_ID)).isNull();
    }

    // ---- 반품 승인 · 거절 (#17 B2c-2) ----

    private static final String APPROVAL_BODY = "{\"expectedVersion\":0,\"fault\":\"SELLER\",\"restock\":false,"
        + "\"deductionAmount\":{\"amount\":3000,\"currency\":\"KRW\"},\"expectedRefundAmount\":{\"amount\":27000,\"currency\":\"KRW\"}}";
    private static final String REJECTION_BODY = "{\"expectedVersion\":0,\"reason\":\"검수 결과 사용 흔적이 있어 반품 불가\"}";

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = MemberRole.class, names = {"ADMIN", "OWNER", "MANAGER"})
    @DisplayName("반품 승인 · 거절은 ORDER_MANAGE 라 ADMIN · OWNER · MANAGER 가 유스케이스에 닿고 본문이 명령으로, 관리자 아이디는 토큰에서 온다 (#17 B2c-2)")
    void orderManagersMayDecideReturns(MemberRole role) {
        assertThat(decide("return-approval", role, APPROVAL_BODY)).hasStatusOk();
        assertThat(decide("return-rejection", role, REJECTION_BODY)).hasStatusOk();

        verify(claimAdminUseCase).approveReturn(new ClaimReturnApprovalCommand(1L, 0L, ReturnRefundPolicy.Fault.SELLER, false,
            Money.of(3_000, CurrencyCode.KRW), Money.of(27_000, CurrencyCode.KRW)), TestTokens.MEMBER_ID);
        verify(claimAdminUseCase).rejectReturn(1L, 0L, "검수 결과 사용 흔적이 있어 반품 불가", TestTokens.MEMBER_ID);
    }

    @Test
    @DisplayName("반품 승인의 귀책은 선택이다 — 없으면 null 로 넘겨 서버가 기본 귀책을 쓴다 (#17 B2c-2)")
    void approvalFaultIsOptional() {
        String body = "{\"expectedVersion\":2,\"restock\":true,\"deductionAmount\":{\"amount\":0,\"currency\":\"KRW\"},"
            + "\"expectedRefundAmount\":{\"amount\":1,\"currency\":\"KRW\"}}";

        assertThat(decide("return-approval", MemberRole.MANAGER, body)).hasStatusOk();

        verify(claimAdminUseCase).approveReturn(new ClaimReturnApprovalCommand(1L, 2L, null, true, Money.of(0, CurrencyCode.KRW),
            Money.of(1, CurrencyCode.KRW)), TestTokens.MEMBER_ID);
    }

    @Test
    @DisplayName("STAFF · 고객은 반품 승인 · 거절 403 · SECURITY_005, 토큰 없으면 401 이고 유스케이스를 부르지 않는다 (#17 B2c-2)")
    void readersMayNotDecideReturns() {
        for (String action : List.of("return-approval", "return-rejection")) {
            String body = action.equals("return-approval") ? APPROVAL_BODY : REJECTION_BODY;
            for (MemberRole role : List.of(MemberRole.STAFF, MemberRole.CUSTOMER)) {
                SecurityEnvelopeAssertions.assertEnvelope(decide(action, role, body).getResponse(), SecurityErrorCode.FORBIDDEN);
            }
            SecurityEnvelopeAssertions.assertEnvelope(mvc.post().uri(PATH + "/1/" + action).contentType(MediaType.APPLICATION_JSON).content(body)
                .exchange().getResponse(), SecurityErrorCode.UNAUTHORIZED);
        }
        verifyNoInteractions(claimAdminUseCase);
    }

    @ParameterizedTest(name = "{1}: {0}")
    @org.junit.jupiter.params.provider.CsvSource(delimiter = '|', value = {
        "{\"restock\":true,\"deductionAmount\":{\"amount\":0,\"currency\":\"KRW\"},\"expectedRefundAmount\":{\"amount\":1,\"currency\":\"KRW\"}}|ORDER_169",
        "{\"expectedVersion\":-1,\"restock\":true,\"deductionAmount\":{\"amount\":0,\"currency\":\"KRW\"},"
            + "\"expectedRefundAmount\":{\"amount\":1,\"currency\":\"KRW\"}}|ORDER_169",
        "{\"expectedVersion\":0,\"deductionAmount\":{\"amount\":0,\"currency\":\"KRW\"},\"expectedRefundAmount\":{\"amount\":1,\"currency\":\"KRW\"}}|ORDER_171",
        "{\"expectedVersion\":0,\"restock\":true,\"expectedRefundAmount\":{\"amount\":1,\"currency\":\"KRW\"}}|ORDER_172",
        "{\"expectedVersion\":0,\"restock\":true,\"deductionAmount\":{\"currency\":\"KRW\"},\"expectedRefundAmount\":{\"amount\":1,\"currency\":\"KRW\"}}|ORDER_172",
        "{\"expectedVersion\":0,\"restock\":true,\"deductionAmount\":{\"amount\":-1,\"currency\":\"KRW\"},"
            + "\"expectedRefundAmount\":{\"amount\":1,\"currency\":\"KRW\"}}|ORDER_172",
        "{\"expectedVersion\":0,\"restock\":true,\"deductionAmount\":{\"amount\":0},\"expectedRefundAmount\":{\"amount\":1,\"currency\":\"KRW\"}}|ORDER_172",
        "{\"expectedVersion\":0,\"restock\":true,\"deductionAmount\":{\"amount\":0,\"currency\":\"KRW\"}}|ORDER_173",
        "{\"expectedVersion\":0,\"restock\":true,\"deductionAmount\":{\"amount\":0,\"currency\":\"KRW\"},"
            + "\"expectedRefundAmount\":{\"amount\":0,\"currency\":\"KRW\"}}|ORDER_173",
        "{\"expectedVersion\":0,\"restock\":true,\"deductionAmount\":{\"amount\":0,\"currency\":\"KRW\"},\"expectedRefundAmount\":{\"amount\":1}}|ORDER_173",
        // 모르는 귀책 · 통화는 역직렬화 실패라 폴백 ORDER_100 이다
        "{\"expectedVersion\":0,\"fault\":\"BOTH\",\"restock\":true,\"deductionAmount\":{\"amount\":0,\"currency\":\"KRW\"},"
            + "\"expectedRefundAmount\":{\"amount\":1,\"currency\":\"KRW\"}}|ORDER_100",
        "{\"expectedVersion\":0,\"restock\":true,\"deductionAmount\":{\"amount\":0,\"currency\":\"XYZ\"},"
            + "\"expectedRefundAmount\":{\"amount\":1,\"currency\":\"KRW\"}}|ORDER_100"
    })
    @DisplayName("반품 승인 본문 — expectedVersion ORDER_169, restock ORDER_171, deductionAmount ORDER_172, expectedRefundAmount ORDER_173 이고 유스케이스를 부르지 않는다")
    void approvalBodyValidation(String body, String code) {
        MvcTestResult result = decide("return-approval", MemberRole.ADMIN, body);

        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        verifyNoInteractions(claimAdminUseCase);
    }

    @ParameterizedTest(name = "{1}: {0}")
    @org.junit.jupiter.params.provider.CsvSource(delimiter = '|', value = {
        "{\"reason\":\"확인\"}|ORDER_169",
        "{\"expectedVersion\":0}|ORDER_170",
        "{\"expectedVersion\":0,\"reason\":\"\\u3000\"}|ORDER_170",
        "{\"expectedVersion\":0,\"reason\":\"확인\\n완료\"}|ORDER_151"
    })
    @DisplayName("반품 거절 본문은 확정 · 종결과 같은 DTO 검증이다 — ORDER_169 · 170 · 151 (#17 B2c-2)")
    void rejectionBodyValidation(String body, String code) {
        MvcTestResult result = decide("return-rejection", MemberRole.ADMIN, body);

        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        verifyNoInteractions(claimAdminUseCase);
    }

    // ---- 결제 후 취소 거절 (#17 A4) ----

    private static final String CANCELLATION_REJECTION = "cancellation-rejection";
    private static final String CANCELLATION_REJECTION_BODY = "{\"expectedVersion\":5,\"reason\":\"결제사 화면에서 환불 없음 확인\"}";

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = MemberRole.class, names = {"ADMIN", "OWNER"})
    @DisplayName("취소 거절은 SETTLEMENT_MANAGE 라 ADMIN · OWNER 만 유스케이스에 닿고 버전 · 사유는 본문, 관리자 아이디는 토큰에서 온다 (#17 A4)")
    void settlementManagersMayRejectCancellation(MemberRole role) {
        assertThat(decide(CANCELLATION_REJECTION, role, CANCELLATION_REJECTION_BODY)).hasStatusOk();

        verify(claimAdminUseCase).rejectCancellation(1L, 5L, "결제사 화면에서 환불 없음 확인", TestTokens.MEMBER_ID);
    }

    @Test
    @DisplayName("MANAGER(반품 거절은 가능) · STAFF · 고객은 취소 거절 403 · SECURITY_005, 토큰 없으면 401 이고 유스케이스를 부르지 않는다 (#17 A4)")
    void othersMayNotRejectCancellation() {
        for (MemberRole role : List.of(MemberRole.MANAGER, MemberRole.STAFF, MemberRole.CUSTOMER)) {
            SecurityEnvelopeAssertions.assertEnvelope(decide(CANCELLATION_REJECTION, role, CANCELLATION_REJECTION_BODY).getResponse(),
                SecurityErrorCode.FORBIDDEN);
        }
        SecurityEnvelopeAssertions.assertEnvelope(mvc.post().uri(PATH + "/1/" + CANCELLATION_REJECTION).contentType(MediaType.APPLICATION_JSON)
            .content(CANCELLATION_REJECTION_BODY).exchange().getResponse(), SecurityErrorCode.UNAUTHORIZED);
        verifyNoInteractions(claimAdminUseCase);
    }

    @ParameterizedTest(name = "{1}: {0}")
    @org.junit.jupiter.params.provider.CsvSource(delimiter = '|', value = {
        "{\"reason\":\"확인\"}|ORDER_169",
        "{\"expectedVersion\":-1,\"reason\":\"확인\"}|ORDER_169",
        "{\"expectedVersion\":5}|ORDER_170",
        "{\"expectedVersion\":5,\"reason\":\"\\u3000\"}|ORDER_170",
        "{\"expectedVersion\":5,\"reason\":\"확인\\n완료\"}|ORDER_151",
        "{\"expectedVersion\":5,\"reason\":\"확인\\u200B완료\"}|ORDER_151"
    })
    @DisplayName("취소 거절 본문은 확정 · 종결과 같은 DTO 검증이다 — ORDER_169 · 170 · 151 이고 유스케이스를 부르지 않는다 (#17 A4)")
    void cancellationRejectionBodyValidation(String body, String code) {
        MvcTestResult result = decide(CANCELLATION_REJECTION, MemberRole.OWNER, body);

        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        verifyNoInteractions(claimAdminUseCase);
    }

    @Test
    @DisplayName("취소 거절 사유는 200자까지 받고 201자는 400 · ORDER_148, 양수가 아닌 아이디는 400 · ORDER_166 이다 (#17 A4)")
    void cancellationRejectionReasonLengthAndClaimId() {
        String over = "{\"expectedVersion\":5,\"reason\":\"" + "가".repeat(201) + "\"}";

        MvcTestResult tooLong = decide(CANCELLATION_REJECTION, MemberRole.OWNER, over);
        MvcTestResult nonPositive = mvc.post().uri(PATH + "/0/" + CANCELLATION_REJECTION).header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.OWNER))
            .contentType(MediaType.APPLICATION_JSON).content(CANCELLATION_REJECTION_BODY).exchange();

        assertThat(tooLong).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_148");
        assertThat(nonPositive).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_166");
        verifyNoInteractions(claimAdminUseCase);
    }

    @Test
    @DisplayName("양수가 아닌 클레임 아이디의 반품 승인 · 거절은 400 · ORDER_166 이다 (#17 B2c-2)")
    void returnDecisionRejectsNonPositiveClaimId() {
        MvcTestResult approval = mvc.post().uri(PATH + "/0/return-approval").header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.ADMIN))
            .contentType(MediaType.APPLICATION_JSON).content(APPROVAL_BODY).exchange();
        MvcTestResult rejection = mvc.post().uri(PATH + "/0/return-rejection").header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.ADMIN))
            .contentType(MediaType.APPLICATION_JSON).content(REJECTION_BODY).exchange();

        assertThat(approval).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_166");
        assertThat(rejection).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_166");
        verifyNoInteractions(claimAdminUseCase);
    }

    // ---- '환불 없음' 수동 확정 (#795) ----

    private static final String NO_REFUND_CONFIRMATION = "no-refund-confirmation";
    /** 앞뒤 공백 · 전각 공백을 일부러 넣는다 — 다듬지 않고 그대로 명령에 실리는지 본다. */
    private static final String NO_REFUND_MEMO = "  결제사 관리자 화면에서 환불 내역 없음 확인\u3000 ";
    private static final String NO_REFUND_BODY = "{\"expectedVersion\":3,\"reason\":\"  결제사 관리자 화면에서 환불 내역 없음 확인\\u3000 \","
        + "\"evidenceSource\":\"PG_CONSOLE\",\"irreversibleAcknowledged\":true}";
    private static final Path PAYMENT_EVIDENCE = Path.of("..", "payment-service", "src", "main", "java", "com", "commercefoundry", "domainlayer", "payment",
        "domain", "model", "ManualNoRefundEvidence.java");

    private static String noRefundBody(String reason) {
        return "{\"expectedVersion\":3,\"reason\":\"" + reason + "\",\"evidenceSource\":\"PG_CONSOLE\",\"irreversibleAcknowledged\":true}";
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = MemberRole.class, names = {"ADMIN", "OWNER"})
    @DisplayName("수동 확정은 SETTLEMENT_MANAGE 라 ADMIN · OWNER 만 유스케이스에 닿고 버전 · 메모(다듬지 않은 원문) · 출처는 본문, 관리자 아이디는 토큰에서 온다 (#795)")
    void settlementManagersMayConfirmNoRefund(MemberRole role) {
        assertThat(decide(NO_REFUND_CONFIRMATION, role, NO_REFUND_BODY)).hasStatusOk();

        verify(claimAdminUseCase).confirmNoRefundManually(new ClaimNoRefundConfirmationCommand(1L, 3L, NO_REFUND_MEMO, ManualNoRefundSource.PG_CONSOLE),
            TestTokens.MEMBER_ID);
    }

    @Test
    @DisplayName("본문에 실행자 칸을 끼워 넣어도 무시하고 토큰의 관리자 아이디만 쓴다 — payment 근거의 행위자를 본문으로 바꿀 수 없다 (#795)")
    void noRefundActorComesFromTokenOnly() {
        String forged = "{\"expectedVersion\":3,\"reason\":\"확인\",\"evidenceSource\":\"PG_CONSOLE\",\"irreversibleAcknowledged\":true,"
            + "\"actorId\":\"7\",\"actorMemberId\":7,\"memberId\":7}";

        assertThat(decide(NO_REFUND_CONFIRMATION, MemberRole.OWNER, forged)).hasStatusOk();

        verify(claimAdminUseCase).confirmNoRefundManually(new ClaimNoRefundConfirmationCommand(1L, 3L, "확인", ManualNoRefundSource.PG_CONSOLE), TestTokens.MEMBER_ID);
        assertThat(ClaimNoRefundConfirmationRequest.class.getRecordComponents()).extracting(java.lang.reflect.RecordComponent::getName)
            .containsExactly("expectedVersion", "reason", "evidenceSource", "irreversibleAcknowledged");
    }

    @Test
    @DisplayName("MANAGER · STAFF · 고객은 수동 확정 403 · SECURITY_005, 토큰 없으면 401 이고 유스케이스를 부르지 않는다 (#795)")
    void othersMayNotConfirmNoRefund() {
        for (MemberRole role : List.of(MemberRole.MANAGER, MemberRole.STAFF, MemberRole.CUSTOMER)) {
            SecurityEnvelopeAssertions.assertEnvelope(decide(NO_REFUND_CONFIRMATION, role, NO_REFUND_BODY).getResponse(), SecurityErrorCode.FORBIDDEN);
        }
        SecurityEnvelopeAssertions.assertEnvelope(mvc.post().uri(PATH + "/1/" + NO_REFUND_CONFIRMATION).contentType(MediaType.APPLICATION_JSON)
            .content(NO_REFUND_BODY).exchange().getResponse(), SecurityErrorCode.UNAUTHORIZED);
        verifyNoInteractions(claimAdminUseCase);
    }

    @ParameterizedTest(name = "{1}: {0}")
    @org.junit.jupiter.params.provider.CsvSource(delimiter = '|', value = {
        "{\"reason\":\"확인\",\"evidenceSource\":\"PG_CONSOLE\",\"irreversibleAcknowledged\":true}|ORDER_169",
        "{\"expectedVersion\":-1,\"reason\":\"확인\",\"evidenceSource\":\"PG_CONSOLE\",\"irreversibleAcknowledged\":true}|ORDER_169",
        "{\"expectedVersion\":3,\"evidenceSource\":\"PG_CONSOLE\",\"irreversibleAcknowledged\":true}|ORDER_170",
        "{\"expectedVersion\":3,\"reason\":\"   \",\"evidenceSource\":\"PG_CONSOLE\",\"irreversibleAcknowledged\":true}|ORDER_170",
        "{\"expectedVersion\":3,\"reason\":\"\\u3000\\u3000\",\"evidenceSource\":\"PG_CONSOLE\",\"irreversibleAcknowledged\":true}|ORDER_170",
        "{\"expectedVersion\":3,\"reason\":\"확인\\n완료\",\"evidenceSource\":\"PG_CONSOLE\",\"irreversibleAcknowledged\":true}|ORDER_151",
        "{\"expectedVersion\":3,\"reason\":\"확인\\u2028완료\",\"evidenceSource\":\"PG_CONSOLE\",\"irreversibleAcknowledged\":true}|ORDER_151",
        "{\"expectedVersion\":3,\"reason\":\"확인\\u200B완료\",\"evidenceSource\":\"PG_CONSOLE\",\"irreversibleAcknowledged\":true}|ORDER_151",
        // 출처는 문자열로 받아 정확 일치만 통과시킨다 — enum 역직렬화 폴백 ORDER_100 이 아니다
        "{\"expectedVersion\":3,\"reason\":\"확인\",\"irreversibleAcknowledged\":true}|ORDER_178",
        "{\"expectedVersion\":3,\"reason\":\"확인\",\"evidenceSource\":null,\"irreversibleAcknowledged\":true}|ORDER_178",
        "{\"expectedVersion\":3,\"reason\":\"확인\",\"evidenceSource\":\"\",\"irreversibleAcknowledged\":true}|ORDER_178",
        "{\"expectedVersion\":3,\"reason\":\"확인\",\"evidenceSource\":\"pg_console\",\"irreversibleAcknowledged\":true}|ORDER_178",
        "{\"expectedVersion\":3,\"reason\":\"확인\",\"evidenceSource\":\"PG_CONSOLE \",\"irreversibleAcknowledged\":true}|ORDER_178",
        "{\"expectedVersion\":3,\"reason\":\"확인\",\"evidenceSource\":\"PG\",\"irreversibleAcknowledged\":true}|ORDER_178",
        "{\"expectedVersion\":3,\"reason\":\"확인\",\"evidenceSource\":\"PG_CONSOLE\"}|ORDER_179",
        "{\"expectedVersion\":3,\"reason\":\"확인\",\"evidenceSource\":\"PG_CONSOLE\",\"irreversibleAcknowledged\":null}|ORDER_179",
        "{\"expectedVersion\":3,\"reason\":\"확인\",\"evidenceSource\":\"PG_CONSOLE\",\"irreversibleAcknowledged\":false}|ORDER_179"
    })
    @DisplayName("수동 확정 본문 — expectedVersion ORDER_169, 메모 없음 · 공백 ORDER_170, 금지 문자 ORDER_151, 출처 ORDER_178, 되돌릴 수 없음 확인 ORDER_179 이고 "
        + "유스케이스를 부르지 않는다 (#795)")
    void noRefundConfirmationBodyValidation(String body, String code) {
        MvcTestResult result = decide(NO_REFUND_CONFIRMATION, MemberRole.OWNER, body);

        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        verifyNoInteractions(claimAdminUseCase);
    }

    @Test
    @DisplayName("수동 확정 메모는 200자까지 받고 201자는 400 · ORDER_148, 양수가 아닌 아이디는 400 · ORDER_166 이다 (#795)")
    void noRefundConfirmationMemoLengthAndClaimId() {
        assertThat(decide(NO_REFUND_CONFIRMATION, MemberRole.OWNER, noRefundBody("가".repeat(200)))).hasStatusOk();
        MvcTestResult tooLong = decide(NO_REFUND_CONFIRMATION, MemberRole.OWNER, noRefundBody("가".repeat(201)));
        MvcTestResult nonPositive = mvc.post().uri(PATH + "/0/" + NO_REFUND_CONFIRMATION).header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.OWNER))
            .contentType(MediaType.APPLICATION_JSON).content(NO_REFUND_BODY).exchange();

        assertThat(tooLong).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_148");
        assertThat(nonPositive).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_166");
        verify(claimAdminUseCase).confirmNoRefundManually(new ClaimNoRefundConfirmationCommand(1L, 3L, "가".repeat(200), ManualNoRefundSource.PG_CONSOLE),
            TestTokens.MEMBER_ID);
        org.mockito.Mockito.verifyNoMoreInteractions(claimAdminUseCase);
    }

    @Test
    @DisplayName("메모 검증은 payment ManualNoRefundEvidence 와 같은 패턴 문자열 · 같은 200자다 — 어긋나면 order 가 받은 메모를 payment 가 요청 거절로 막는다 (#795)")
    void memoValidationMatchesPaymentEvidence() throws Exception {
        String payment = Files.readString(PAYMENT_EVIDENCE, StandardCharsets.UTF_8);
        String literal = ClaimNoRefundConfirmationRequest.MEMO_PATTERN.replace("\\", "\\\\").replace("\"", "\\\"");

        assertThat(payment).contains("MEMO_PATTERN = \"" + literal + "\";")
            .contains("MEMO_MAX_LENGTH = " + ClaimNoRefundConfirmationRequest.MEMO_MAX_LENGTH + ";");
        Field reason = ClaimNoRefundConfirmationRequest.class.getDeclaredField("reason");
        assertThat(reason.getAnnotationsByType(jakarta.validation.constraints.Pattern.class)).extracting(jakarta.validation.constraints.Pattern::regexp)
            .contains(ClaimNoRefundConfirmationRequest.MEMO_PATTERN);
        assertThat(reason.getAnnotation(jakarta.validation.constraints.Size.class).max()).isEqualTo(ClaimNoRefundConfirmationRequest.MEMO_MAX_LENGTH);
    }

    @Test
    @DisplayName("환불 근거 검증은 payment UnreconciledRefundEvidence 와 같은 규칙이다 — 어긋나면 payment 의 400 이 운영자에게 '결제 기록 이상'으로 보인다 (#879)")
    void refundEvidenceValidationMatchesPaymentEvidence() throws Exception {
        String evidence = Files.readString(PAYMENT_EVIDENCE.resolveSibling("UnreconciledRefundEvidence.java"), StandardCharsets.UTF_8);
        String memo = Files.readString(PAYMENT_EVIDENCE, StandardCharsets.UTF_8);
        String allowedCharacters = "[^\\p{Cc}\\p{Cs}\\p{Cf}\\p{Zl}\\p{Zp}]*";
        Field reason = ClaimRefundConfirmationRequest.class.getDeclaredField("reason");

        assertThat(evidence).contains("TRANSFER_REFERENCE_PATTERN = \"" + ClaimRefundConfirmationRequest.TRANSFER_REFERENCE_PATTERN + "\";")
            .contains("REASON_PATTERN = ManualNoRefundEvidence.MEMO_PATTERN;")
            .contains("REASON_MAX_LENGTH = ManualNoRefundEvidence.MEMO_MAX_LENGTH;");
        assertThat(memo).contains("MEMO_PATTERN = \"" + allowedCharacters.replace("\\", "\\\\") + "\";")
            .contains("MEMO_MAX_LENGTH = " + reason.getAnnotation(jakarta.validation.constraints.Size.class).max() + ";");
        // 공백만인 사유는 '필수' 문구로 따로 거절하려고 문자 규칙에서는 통과시킨다. 나머지는 payment 규칙과 같다.
        assertThat(reason.getAnnotationsByType(jakarta.validation.constraints.Pattern.class)).extracting(jakarta.validation.constraints.Pattern::regexp)
            .contains(allowedCharacters + "|\\p{javaWhitespace}*");
    }

    @Test
    @DisplayName("수동 확정 요청 · 명령의 toString 에는 메모 원문이 없다 — 로그로 새지 않는다 (#795)")
    void noRefundConfirmationToStringOmitsMemo() {
        ClaimNoRefundConfirmationRequest request = new ClaimNoRefundConfirmationRequest(3L, NO_REFUND_MEMO, "PG_CONSOLE", true);

        assertThat(request.toString()).doesNotContain("결제사 관리자 화면").contains("expectedVersion=3", "evidenceSource=PG_CONSOLE");
        assertThat(request.toCommand(1L).toString()).doesNotContain("결제사 관리자 화면").contains("claimId=1", "expectedVersion=3");
    }

    // ---- 주문 정리 (#695 PR-3) ----

    private static final String ORDER_SETTLEMENT = "order-settlement";
    private static final String SETTLEMENT_BODY = "{\"expectedVersion\":3,\"expectedOrderStatus\":\"PAID\",\"expectedAction\":\"CANCEL_ORDER\","
        + "\"reason\":\"결제 관리 화면에서 환불 확인\"}";

    private MvcTestResult previewSettlement(MemberRole role) {
        return mvc.get().uri(PATH + "/1/" + ORDER_SETTLEMENT).header(HttpHeaders.AUTHORIZATION, bearer(role)).exchange();
    }

    private static ClaimOrderSettlementPreviewResponse preview() {
        return new ClaimOrderSettlementPreviewResponse("9007199254740993", "9007199254740994", 3L, Action.CANCEL_ORDER.toMetadata(), null, true,
            OrderStatus.PAID.toMetadata(), OrderStatus.CANCELED.toMetadata(), true,
            new ClaimOrderSettlementPreviewResponse.RefundCheckItem(MoneyItem.of(30_000, "KRW"), MoneyItem.of(30_000, "KRW"), null, MoneyItem.of(30_000, "KRW"),
                true),
            List.of(Notice.OTHER_UNSETTLED_CANCELLATION.toMetadata()));
    }

    /** 반품 정리 미리보기 (#695 PR-4) — 전량 반품 23,000 = 환불 22,000 + 차감 1,000. */
    private static ClaimOrderSettlementPreviewResponse returnPreview() {
        return new ClaimOrderSettlementPreviewResponse("9007199254740993", "9007199254740994", 3L, Action.COMPLETE_RETURN.toMetadata(), null, true,
            OrderStatus.DELIVERED.toMetadata(), OrderStatus.RETURNED.toMetadata(), false,
            new ClaimOrderSettlementPreviewResponse.RefundCheckItem(MoneyItem.of(23_000, "KRW"), MoneyItem.of(22_000, "KRW"), MoneyItem.of(1_000, "KRW"),
                MoneyItem.of(22_000, "KRW"), true),
            List.of(Notice.RETURN_NOT_RESTOCKED.toMetadata()));
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = MemberRole.class, names = {"ADMIN", "OWNER"})
    @DisplayName("주문 정리 미리보기는 SETTLEMENT_READ 라 ADMIN · OWNER 가 닿고 no-store · 문자열 아이디 · metadata · 돈 대조 모양으로 답한다 (#695 PR-3)")
    void settlementReadersMayPreviewOrderSettlement(MemberRole role) {
        given(claimAdminUseCase.previewOrderSettlement(1L, TestTokens.MEMBER_ID)).willReturn(preview());

        MvcTestResult result = previewSettlement(role);

        assertThat(result).hasStatusOk();
        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
        assertThat(result).bodyJson().extractingPath("$.dataBody").asMap().containsOnlyKeys("claimId", "orderId", "version", "action", "blocker", "settleable",
            "orderStatus", "nextOrderStatus", "restoresStock", "refundCheck", "notices");
        assertThat(result).bodyJson().extractingPath("$.dataBody.claimId").isEqualTo("9007199254740993");
        assertThat(result).bodyJson().extractingPath("$.dataBody.orderId").isEqualTo("9007199254740994");
        assertThat(result).bodyJson().extractingPath("$.dataBody.version").isEqualTo(3);
        assertThat(result).bodyJson().extractingPath("$.dataBody.action.code").isEqualTo("CANCEL_ORDER");
        assertThat(result).bodyJson().extractingPath("$.dataBody.action.name").isEqualTo("주문 취소 완료");
        assertThat(result).bodyJson().extractingPath("$.dataBody.blocker").isNull();
        assertThat(result).bodyJson().extractingPath("$.dataBody.settleable").isEqualTo(true);
        assertThat(result).bodyJson().extractingPath("$.dataBody.orderStatus.code").isEqualTo("PAID");
        assertThat(result).bodyJson().extractingPath("$.dataBody.nextOrderStatus.code").isEqualTo("CANCELED");
        assertThat(result).bodyJson().extractingPath("$.dataBody.restoresStock").isEqualTo(true);
        assertThat(result).bodyJson().extractingPath("$.dataBody.refundCheck").asMap()
            .containsOnlyKeys("paid", "settledRefund", "returnDeduction", "expectedSettledRefund", "matched");
        assertThat(result).bodyJson().extractingPath("$.dataBody.refundCheck.paid.amount").isEqualTo(30000);
        assertThat(result).bodyJson().extractingPath("$.dataBody.refundCheck.paid.currency").isEqualTo("KRW");
        assertThat(result).bodyJson().extractingPath("$.dataBody.refundCheck.returnDeduction").isNull();
        assertThat(result).bodyJson().extractingPath("$.dataBody.notices[0].code").isEqualTo("OTHER_UNSETTLED_CANCELLATION");
        verify(claimAdminUseCase).previewOrderSettlement(1L, TestTokens.MEMBER_ID);
    }

    @Test
    @DisplayName("반품 정리 미리보기는 반품 정리 방법 · 차감액 칸 · 반품 안내를 같은 모양으로 답한다 (#695 PR-4)")
    void previewReturnOrderSettlement() {
        given(claimAdminUseCase.previewOrderSettlement(1L, TestTokens.MEMBER_ID)).willReturn(returnPreview());

        MvcTestResult result = previewSettlement(MemberRole.OWNER);

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.dataBody.action.code").isEqualTo("COMPLETE_RETURN");
        assertThat(result).bodyJson().extractingPath("$.dataBody.action.name").isEqualTo("반품 완료");
        assertThat(result).bodyJson().extractingPath("$.dataBody.nextOrderStatus.code").isEqualTo("RETURNED");
        assertThat(result).bodyJson().extractingPath("$.dataBody.restoresStock").isEqualTo(false);
        assertThat(result).bodyJson().extractingPath("$.dataBody.refundCheck.settledRefund.amount").isEqualTo(22000);
        assertThat(result).bodyJson().extractingPath("$.dataBody.refundCheck.returnDeduction.amount").isEqualTo(1000);
        assertThat(result).bodyJson().extractingPath("$.dataBody.refundCheck.expectedSettledRefund.amount").isEqualTo(22000);
        assertThat(result).bodyJson().extractingPath("$.dataBody.notices[0].code").isEqualTo("RETURN_NOT_RESTOCKED");
    }

    @ParameterizedTest(name = "{0} / {1}")
    @org.junit.jupiter.params.provider.CsvSource({"RETURN_REQUESTED,COMPLETE_RETURN", "DELIVERED,COMPLETE_RETURN", "RETURN_REQUESTED,RESUME_DELIVERED",
        "PURCHASE_CONFIRMED,KEEP_ORDER"})
    @DisplayName("반품 정리 방법(COMPLETE_RETURN · RESUME_DELIVERED)도 본문 검증을 통과해 같은 명령으로 유스케이스에 닿는다 (#695 PR-4)")
    void returnActionsReachUseCase(String orderStatus, String action) {
        String body = "{\"expectedVersion\":3,\"expectedOrderStatus\":\"" + orderStatus + "\",\"expectedAction\":\"" + action
            + "\",\"reason\":\"결제 관리 화면에서 반품 환불 확인\"}";

        assertThat(decide(ORDER_SETTLEMENT, MemberRole.OWNER, body)).hasStatusOk();

        verify(claimAdminUseCase).settleOrder(new ClaimOrderSettlementCommand(1L, 3L, OrderStatus.valueOf(orderStatus), Action.valueOf(action),
            "결제 관리 화면에서 반품 환불 확인"), TestTokens.MEMBER_ID);
    }

    @Test
    @DisplayName("MANAGER · STAFF · 고객은 주문 정리 미리보기 403 · SECURITY_005, 토큰 없으면 401 이고 유스케이스를 부르지 않는다 (#695 PR-3)")
    void othersMayNotPreviewOrderSettlement() {
        for (MemberRole role : List.of(MemberRole.MANAGER, MemberRole.STAFF, MemberRole.CUSTOMER)) {
            SecurityEnvelopeAssertions.assertEnvelope(previewSettlement(role).getResponse(), SecurityErrorCode.FORBIDDEN);
        }
        SecurityEnvelopeAssertions.assertEnvelope(mvc.get().uri(PATH + "/1/" + ORDER_SETTLEMENT).exchange().getResponse(), SecurityErrorCode.UNAUTHORIZED);
        verifyNoInteractions(claimAdminUseCase);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = MemberRole.class, names = {"ADMIN", "OWNER"})
    @DisplayName("주문 정리는 SETTLEMENT_MANAGE 라 ADMIN · OWNER 만 유스케이스에 닿고 버전 · 주문 상태 · 정리 방법 · 사유는 본문, 관리자 아이디는 토큰에서 온다 (#695 PR-3)")
    void settlementManagersMaySettleOrder(MemberRole role) {
        assertThat(decide(ORDER_SETTLEMENT, role, SETTLEMENT_BODY)).hasStatusOk();

        verify(claimAdminUseCase).settleOrder(new ClaimOrderSettlementCommand(1L, 3L, OrderStatus.PAID, Action.CANCEL_ORDER, "결제 관리 화면에서 환불 확인"),
            TestTokens.MEMBER_ID);
    }

    @Test
    @DisplayName("MANAGER · STAFF · 고객은 주문 정리 403 · SECURITY_005, 토큰 없으면 401 이고 유스케이스를 부르지 않는다 (#695 PR-3)")
    void othersMayNotSettleOrder() {
        for (MemberRole role : List.of(MemberRole.MANAGER, MemberRole.STAFF, MemberRole.CUSTOMER)) {
            SecurityEnvelopeAssertions.assertEnvelope(decide(ORDER_SETTLEMENT, role, SETTLEMENT_BODY).getResponse(), SecurityErrorCode.FORBIDDEN);
        }
        SecurityEnvelopeAssertions.assertEnvelope(mvc.post().uri(PATH + "/1/" + ORDER_SETTLEMENT).contentType(MediaType.APPLICATION_JSON)
            .content(SETTLEMENT_BODY).exchange().getResponse(), SecurityErrorCode.UNAUTHORIZED);
        verifyNoInteractions(claimAdminUseCase);
    }

    @ParameterizedTest(name = "{1}: {0}")
    @org.junit.jupiter.params.provider.CsvSource(delimiter = '|', value = {
        "{\"expectedOrderStatus\":\"PAID\",\"expectedAction\":\"KEEP_ORDER\",\"reason\":\"확인\"}|ORDER_169",
        "{\"expectedVersion\":-1,\"expectedOrderStatus\":\"PAID\",\"expectedAction\":\"KEEP_ORDER\",\"reason\":\"확인\"}|ORDER_169",
        "{\"expectedVersion\":3,\"expectedAction\":\"KEEP_ORDER\",\"reason\":\"확인\"}|ORDER_176",
        "{\"expectedVersion\":3,\"expectedOrderStatus\":null,\"expectedAction\":\"KEEP_ORDER\",\"reason\":\"확인\"}|ORDER_176",
        "{\"expectedVersion\":3,\"expectedOrderStatus\":\"\",\"expectedAction\":\"KEEP_ORDER\",\"reason\":\"확인\"}|ORDER_176",
        "{\"expectedVersion\":3,\"expectedOrderStatus\":\"paid\",\"expectedAction\":\"KEEP_ORDER\",\"reason\":\"확인\"}|ORDER_176",
        "{\"expectedVersion\":3,\"expectedOrderStatus\":\"PAID \",\"expectedAction\":\"KEEP_ORDER\",\"reason\":\"확인\"}|ORDER_176",
        "{\"expectedVersion\":3,\"expectedOrderStatus\":\"SHIPPED\",\"expectedAction\":\"KEEP_ORDER\",\"reason\":\"확인\"}|ORDER_176",
        "{\"expectedVersion\":3,\"expectedOrderStatus\":\"PAID\",\"reason\":\"확인\"}|ORDER_177",
        "{\"expectedVersion\":3,\"expectedOrderStatus\":\"PAID\",\"expectedAction\":null,\"reason\":\"확인\"}|ORDER_177",
        "{\"expectedVersion\":3,\"expectedOrderStatus\":\"PAID\",\"expectedAction\":\"cancel_order\",\"reason\":\"확인\"}|ORDER_177",
        "{\"expectedVersion\":3,\"expectedOrderStatus\":\"PAID\",\"expectedAction\":\"CANCEL\",\"reason\":\"확인\"}|ORDER_177",
        "{\"expectedVersion\":3,\"expectedOrderStatus\":\"DELIVERED\",\"expectedAction\":\"complete_return\",\"reason\":\"확인\"}|ORDER_177",
        "{\"expectedVersion\":3,\"expectedOrderStatus\":\"DELIVERED\",\"expectedAction\":\"RESUME_DELIVERED \",\"reason\":\"확인\"}|ORDER_177",
        "{\"expectedVersion\":3,\"expectedOrderStatus\":\"PAID\",\"expectedAction\":\"KEEP_ORDER\"}|ORDER_170",
        "{\"expectedVersion\":3,\"expectedOrderStatus\":\"PAID\",\"expectedAction\":\"KEEP_ORDER\",\"reason\":\"   \"}|ORDER_170",
        "{\"expectedVersion\":3,\"expectedOrderStatus\":\"PAID\",\"expectedAction\":\"KEEP_ORDER\",\"reason\":\"\\u3000\"}|ORDER_170",
        "{\"expectedVersion\":3,\"expectedOrderStatus\":\"PAID\",\"expectedAction\":\"KEEP_ORDER\",\"reason\":\"확인\\n완료\"}|ORDER_151",
        "{\"expectedVersion\":3,\"expectedOrderStatus\":\"PAID\",\"expectedAction\":\"KEEP_ORDER\",\"reason\":\"확인\\u200B완료\"}|ORDER_151"
    })
    @DisplayName("주문 정리 본문 — expectedVersion ORDER_169, expectedOrderStatus 없음 · 정확 일치 아님 ORDER_176, expectedAction ORDER_177, 사유 ORDER_170 · 151 "
        + "(역직렬화 폴백 ORDER_100 이 아니다) 이고 유스케이스를 부르지 않는다 (#695 PR-3)")
    void settlementBodyValidation(String body, String code) {
        MvcTestResult result = decide(ORDER_SETTLEMENT, MemberRole.OWNER, body);

        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        verifyNoInteractions(claimAdminUseCase);
    }

    @Test
    @DisplayName("주문 정리 사유는 200자까지 받고 201자는 400 · ORDER_148, 양수가 아닌 아이디는 미리보기 · 실행 모두 400 · ORDER_166 이다 (#695 PR-3)")
    void settlementReasonLengthAndClaimId() {
        String max = "{\"expectedVersion\":3,\"expectedOrderStatus\":\"DELIVERED\",\"expectedAction\":\"CLOSE_WITHOUT_RESTOCK\",\"reason\":\""
            + "가".repeat(200) + "\"}";
        String over = "{\"expectedVersion\":3,\"expectedOrderStatus\":\"DELIVERED\",\"expectedAction\":\"CLOSE_WITHOUT_RESTOCK\",\"reason\":\""
            + "가".repeat(201) + "\"}";

        assertThat(decide(ORDER_SETTLEMENT, MemberRole.OWNER, max)).hasStatusOk();
        MvcTestResult tooLong = decide(ORDER_SETTLEMENT, MemberRole.OWNER, over);
        MvcTestResult nonPositive = mvc.post().uri(PATH + "/0/" + ORDER_SETTLEMENT).header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.OWNER))
            .contentType(MediaType.APPLICATION_JSON).content(SETTLEMENT_BODY).exchange();
        MvcTestResult previewNonPositive = mvc.get().uri(PATH + "/0/" + ORDER_SETTLEMENT).header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.OWNER)).exchange();

        assertThat(tooLong).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(tooLong).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_148");
        assertThat(nonPositive).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_166");
        assertThat(previewNonPositive).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(previewNonPositive).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_166");
        verify(claimAdminUseCase).settleOrder(new ClaimOrderSettlementCommand(1L, 3L, OrderStatus.DELIVERED, Action.CLOSE_WITHOUT_RESTOCK, "가".repeat(200)),
            TestTokens.MEMBER_ID);
        verify(claimAdminUseCase, org.mockito.Mockito.never()).previewOrderSettlement(anyLong(), anyLong());
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = MemberRole.class, names = {"ADMIN", "OWNER"})
    void settlementReadersCanReadReconciliationObservations(MemberRole role) {
        Instant observed = Instant.parse("2026-12-01T00:00:00Z");
        given(reconciliationQuery.findVisible(0, 20)).willReturn(new PageImpl<>(List.of(new Observation(
            9007199254740993L, 9007199254740994L, null, ManualRefundObservationReason.CORRELATION_ERROR, observed, observed
        ))));
        var result = listReconciliation(role);
        assertThat(result).hasStatusOk();
        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0]").asMap()
            .containsOnlyKeys("claimId", "paymentId", "orderId", "reason", "firstObservedAt", "lastObservedAt");
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].claimId").isEqualTo("9007199254740993");
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].paymentId").isEqualTo("9007199254740994");
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].orderId").isNull();
        assertThat(result).bodyJson().extractingPath("$.dataBody.contents[0].reason.code").isEqualTo("CORRELATION_ERROR");
        verifyNoInteractions(claimAdminUseCase);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = MemberRole.class, names = {"MANAGER", "STAFF", "CUSTOMER"})
    void operatorsWithoutSettlementReadCannotReadReconciliationObservations(MemberRole role) {
        SecurityEnvelopeAssertions.assertEnvelope(listReconciliation(role).getResponse(), SecurityErrorCode.FORBIDDEN);
        verifyNoInteractions(reconciliationQuery);
    }

    @Test
    void anonymousCannotReadReconciliationObservations() {
        assertThat(mvc.get().uri(PATH + "/manual-refund-reconciliations").exchange()).hasStatus(HttpStatus.UNAUTHORIZED);
        verifyNoInteractions(reconciliationQuery);
    }

    @Test
    void rejectsReconciliationOffsetOverflowBeforeQuery() {
        var result = mvc.get().uri(PATH + "/manual-refund-reconciliations").param("page", String.valueOf(Integer.MAX_VALUE))
            .param("size", "2").header(HttpHeaders.AUTHORIZATION, bearer(MemberRole.OWNER)).exchange();
        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.fieldErrors[0].code").isEqualTo("ORDER_167");
        verifyNoInteractions(reconciliationQuery);
    }

    @Test
    void unavailableReconciliationReadDoesNotLookLikeEmptyListOrLeakCause() throws Exception {
        given(reconciliationQuery.findVisible(0, 20))
            .willThrow(new DataAccessResourceFailureException("synthetic-private-order-detail"));
        var result = listReconciliation(MemberRole.OWNER);
        assertThat(result).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_064");
        assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
        assertThat(result.getResponse().getContentAsString()).doesNotContain("synthetic-private-order-detail");
    }

    private MvcTestResult listReconciliation(MemberRole role) {
        return mvc.get().uri(PATH + "/manual-refund-reconciliations").header(HttpHeaders.AUTHORIZATION, bearer(role)).exchange();
    }
}
