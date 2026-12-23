package com.commercefoundry.domainlayer.campaign.adapter.in.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.campaign.adapter.in.admin.presenter.MarketingCampaignAdminPresenter;
import com.commercefoundry.domainlayer.campaign.application.command.MarketingCampaignCommands;
import com.commercefoundry.domainlayer.campaign.application.exception.CampaignErrorCode;
import com.commercefoundry.domainlayer.campaign.application.exception.CampaignException;
import com.commercefoundry.domainlayer.campaign.application.info.MarketingCampaignInfo;
import com.commercefoundry.domainlayer.campaign.application.info.MarketingDeliveryHistoryPage;
import com.commercefoundry.domainlayer.campaign.application.model.MarketingCampaignStatusFilter;
import com.commercefoundry.domainlayer.campaign.application.model.MarketingDeliveryStatusFilter;
import com.commercefoundry.domainlayer.campaign.application.port.in.MarketingCampaignAdminUseCase;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingCampaign;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingCampaignStatus;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingDeliveryStatus;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingScenario;
import com.commercefoundry.security.error.SecurityErrorCode;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.resourceserver.ResourceServerSecurityConfigurer;
import com.commercefoundry.security.support.SecurityEnvelopeAssertions;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** 어드민 캠페인 관리 API 의 권한 · 검증 · 응답 계약 (#230). 저장과 전이는 {@code MarketingCampaignPersistencePostgresTest}, 감사는 Facade 시험이 본다. */
@WebMvcTest(MarketingCampaignAdminController.class)
@Import({ResourceServerSecurityConfigurer.class, JwtVerificationPropertiesConfig.class})
class MarketingCampaignAdminControllerTest {

    private static final String CAMPAIGNS = "/api/v1/admin/campaigns";
    /** 자바스크립트 안전 정수(2^53)를 넘는 값 — 문자열이 아니면 브라우저에서 깨진다. */
    private static final long CAMPAIGN_ID = 9_007_199_254_740_993L;
    private static final String CAMPAIGN = CAMPAIGNS + "/" + CAMPAIGN_ID;
    private static final String DELIVERIES = CAMPAIGN + "/deliveries";
    private static final String PERIOD = "?createdFrom=2026-12-01T00:00:00Z&createdTo=2027-01-01T00:00:00Z";
    private static final long DELIVERY_ID = 9_007_199_254_740_995L;
    private static final Instant CREATED_AT = Instant.parse("2026-12-23T03:00:00Z");
    private static final Instant UPDATED_AT = Instant.parse("2026-12-23T03:10:00Z");
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final MarketingCampaignInfo INFO = new MarketingCampaignInfo(
        new MarketingCampaign(CAMPAIGN_ID, "캠페인", MarketingScenario.ABANDONED_CART, MarketingCampaignStatus.PAUSED, "제목", "첫 줄\n둘째 줄", 4L), CREATED_AT, UPDATED_AT);

    @Autowired private MockMvcTester mvc;
    @MockitoBean private MarketingCampaignAdminUseCase useCase;

    @BeforeEach
    void answerWithCampaign() {
        var presenter = new MarketingCampaignAdminPresenter();
        var detail = presenter.toDetail(INFO, false);
        when(useCase.search(any())).thenReturn(presenter.toPage(new PageImpl<>(List.of(INFO), PageRequest.of(0, 20), 1)));
        when(useCase.detail(anyLong())).thenReturn(detail);
        when(useCase.deliveries(any())).thenReturn(presenter.toDeliveryPage(deliveryPage(MarketingDeliveryStatus.OUTCOME_UNKNOWN), "next-cursor"));
        when(useCase.create(anyLong(), any())).thenReturn(detail);
        when(useCase.update(anyLong(), any())).thenReturn(detail);
        when(useCase.activate(anyLong(), any())).thenReturn(detail);
        when(useCase.pause(anyLong(), any())).thenReturn(detail);
        when(useCase.end(anyLong(), any())).thenReturn(detail);
    }

    @ParameterizedTest(name = "{0}: 조회 {1}, 등록 · 수정 {2}, 상태 변경 {3}")
    @CsvSource({"ADMIN, true, true, true", "OWNER, true, true, true", "MANAGER, true, true, false", "STAFF, true, false, false", "CUSTOMER, false, false, false"})
    @DisplayName("STAFF 는 조회만, MANAGER 는 등록 · 수정까지, 대표(ADMIN · OWNER)만 상태를 바꾼다")
    void rolesOpenOnlyTheirCapabilities(MemberRole role, boolean read, boolean write, boolean transition) {
        assertAccess(get(CAMPAIGNS, role), read, HttpStatus.OK);
        assertAccess(get(CAMPAIGN, role), read, HttpStatus.OK);
        assertAccess(get(DELIVERIES + PERIOD, role), read, HttpStatus.OK);
        assertAccess(post(CAMPAIGNS, createBody().toString(), role), write, HttpStatus.CREATED);
        assertAccess(put(updateBody().toString(), role), write, HttpStatus.OK);
        for (String path : List.of("/activation", "/suspension", "/termination")) {
            assertAccess(post(CAMPAIGN + path, "{\"expectedVersion\": 4}", role), transition, HttpStatus.OK);
        }
        if (!read) {
            verifyNoInteractions(useCase);
        }
    }

    @Test
    void anonymousIsUnauthorized() {
        SecurityEnvelopeAssertions.assertEnvelope(mvc.get().uri(CAMPAIGNS).exchange().getResponse(), SecurityErrorCode.UNAUTHORIZED);
        SecurityEnvelopeAssertions.assertEnvelope(mvc.get().uri(DELIVERIES + PERIOD).exchange().getResponse(), SecurityErrorCode.UNAUTHORIZED);
        SecurityEnvelopeAssertions.assertEnvelope(
            mvc.post().uri(CAMPAIGNS).contentType(MediaType.APPLICATION_JSON).content(createBody().toString()).exchange().getResponse(), SecurityErrorCode.UNAUTHORIZED);
        SecurityEnvelopeAssertions.assertEnvelope(
            mvc.post().uri(CAMPAIGN + "/activation").contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\": 4}").exchange().getResponse(),
            SecurityErrorCode.UNAUTHORIZED);
        verifyNoInteractions(useCase);
    }

    @Test
    @DisplayName("상세는 아이디를 문자열로, 시나리오 · 상태를 코드 · 이름 · 설명으로 내보낸다")
    void detailContract() {
        JsonNode body = body(get(CAMPAIGN, MemberRole.STAFF)).get("dataBody");

        assertThat(body.propertyNames()).containsExactlyInAnyOrder("campaignId", "name", "scenario", "status", "messageSubject", "messageBody", "version",
            "editable", "activatable", "deliveryEnabled", "createdAt", "updatedAt");
        assertThat(body.get("campaignId").isString()).isTrue();
        assertThat(body.get("campaignId").stringValue()).isEqualTo("9007199254740993");
        assertThat(body.at("/scenario/code").stringValue()).isEqualTo("ABANDONED_CART");
        assertThat(body.at("/scenario/name").stringValue()).isEqualTo("장바구니 이탈");
        assertThat(body.at("/status/code").stringValue()).isEqualTo("PAUSED");
        assertThat(body.at("/status/name").stringValue()).isEqualTo("일시중지");
        assertThat(body.at("/status/description").stringValue()).contains("이미 만든 예약과 새 예약은 멈추지 않");
        assertThat(body.get("messageBody").stringValue()).isEqualTo("첫 줄\n둘째 줄");
        assertThat(body.get("version").longValue()).isEqualTo(4);
        assertThat(body.get("editable").booleanValue()).isTrue();
        assertThat(body.get("activatable").booleanValue()).isTrue();
        assertThat(body.get("deliveryEnabled").booleanValue()).isFalse();
        assertThat(body.get("createdAt").stringValue()).isEqualTo("2026-12-23T03:00:00Z");
        assertThat(body.get("updatedAt").stringValue()).isEqualTo("2026-12-23T03:10:00Z");
    }

    @Test
    @DisplayName("목록은 PageResponse 이고 항목에 메시지 내용을 싣지 않는다. 조건이 없으면 전체 · 0쪽 · 20건이다")
    void searchContract() {
        JsonNode body = body(get(CAMPAIGNS, MemberRole.STAFF)).get("dataBody");

        assertThat(body.get("totalElements").longValue()).isEqualTo(1);
        assertThat(body.at("/contents/0").propertyNames()).containsExactlyInAnyOrder("campaignId", "name", "scenario", "status", "createdAt", "updatedAt");
        assertThat(body.at("/contents/0/campaignId").isString()).isTrue();
        verify(useCase).search(new MarketingCampaignCommands.Search(null, 0, 20));

        assertThat(get(CAMPAIGNS + "?status=ACTIVE&page=2&size=100", MemberRole.STAFF)).hasStatusOk();
        verify(useCase).search(new MarketingCampaignCommands.Search(MarketingCampaignStatusFilter.ACTIVE, 2, 100));
    }

    @Test
    @DisplayName("발송 이력 항목은 허용한 여섯 칸뿐이다 — 회원 · 대상 키 · 메시지 · 작업 상태가 없다")
    void deliveriesContract() {
        JsonNode body = body(get(DELIVERIES + PERIOD, MemberRole.STAFF)).get("dataBody");

        assertThat(body.propertyNames()).containsExactlyInAnyOrder("deliveries", "hasNext", "nextCursor");
        assertThat(body.get("hasNext").booleanValue()).isTrue();
        assertThat(body.get("nextCursor").stringValue()).isEqualTo("next-cursor");
        assertThat(body.get("deliveries")).hasSize(1);
        JsonNode delivery = body.at("/deliveries/0");
        assertThat(delivery.propertyNames()).containsExactlyInAnyOrder("deliveryId", "scenario", "status", "createdAt", "scheduledAt", "finishedAt");
        assertThat(delivery.get("deliveryId").isString()).isTrue();
        assertThat(delivery.get("deliveryId").stringValue()).isEqualTo("9007199254740995");
        for (String metadata : List.of("scenario", "status")) {
            assertThat(delivery.get(metadata).propertyNames()).containsExactlyInAnyOrder("code", "name", "description");
        }
        assertThat(delivery.at("/scenario/code").stringValue()).isEqualTo("RESTOCK");
        assertThat(delivery.at("/status/code").stringValue()).isEqualTo("OUTCOME_UNKNOWN");
        assertThat(delivery.at("/status/name").stringValue()).isEqualTo("결과 미확정");
        assertThat(delivery.get("createdAt").stringValue()).isEqualTo("2026-12-23T03:00:00Z");
        assertThat(delivery.get("scheduledAt").stringValue()).isEqualTo("2026-12-23T03:10:00Z");
        assertThat(delivery.get("finishedAt").isNull()).isTrue();
    }

    @Test
    @DisplayName("발송 이력 조건을 그대로 넘긴다. 상태 · 커서가 없으면 null, 크기는 20 이다")
    void deliveriesParametersReachTheUseCase() {
        Instant from = Instant.parse("2026-12-01T00:00:00Z");
        Instant to = Instant.parse("2027-01-01T00:00:00Z");

        assertThat(get(DELIVERIES + PERIOD, MemberRole.STAFF)).hasStatusOk();
        verify(useCase).deliveries(new MarketingCampaignCommands.SearchDeliveries(CAMPAIGN_ID, from, to, null, 20, null));

        assertThat(get(DELIVERIES + PERIOD + "&status=STUB_ACCEPTED&size=100&cursor=opaque", MemberRole.STAFF)).hasStatusOk();
        verify(useCase).deliveries(new MarketingCampaignCommands.SearchDeliveries(CAMPAIGN_ID, from, to, MarketingDeliveryStatusFilter.STUB_ACCEPTED, 100, "opaque"));
    }

    @ParameterizedTest(name = "{0} → {1}")
    @CsvSource({
        "'', CAMPAIGN_199", "createdFrom=2026-12-01T00:00:00Z, CAMPAIGN_199", "createdTo=2026-12-01T00:00:00Z, CAMPAIGN_199",
        "createdFrom=&createdTo=2026-12-01T00:00:00Z, CAMPAIGN_199",
        "createdFrom=2026-12-01&createdTo=2026-12-02T00:00:00Z, CAMPAIGN_198", "createdFrom=2026-12-01T00:00:00Z&createdTo=soon, CAMPAIGN_198",
        "createdFrom=2026-12-01T00:00:00Z&createdTo=2026-12-02T00:00:00Z&status=DELIVERED, CAMPAIGN_198",
        "createdFrom=2026-12-01T00:00:00Z&createdTo=2026-12-02T00:00:00Z&size=many, CAMPAIGN_198",
        "createdFrom=2026-12-01T00:00:00Z&createdTo=2026-12-02T00:00:00Z&size=0, CAMPAIGN_110",
        "createdFrom=2026-12-01T00:00:00Z&createdTo=2026-12-02T00:00:00Z&size=101, CAMPAIGN_110"
    })
    @DisplayName("발송 이력의 필수 기간 누락은 199, 형식 오류는 198, 크기는 110 이다")
    void deliveriesParametersAreValidated(String query, String code) {
        assertBadRequest(get(DELIVERIES + "?" + query, MemberRole.STAFF), code);
        verifyNoInteractions(useCase);
    }

    @ParameterizedTest(name = "{0} → {1} {2}")
    @CsvSource({"CAMPAIGN_NOT_FOUND, 404, CAMPAIGN_003", "DELIVERY_PERIOD_INVALID, 400, CAMPAIGN_111", "DELIVERY_CURSOR_INVALID, 400, CAMPAIGN_112"})
    void deliveriesErrorsKeepTheirStatus(CampaignErrorCode errorCode, int status, String code) {
        when(useCase.deliveries(any())).thenThrow(new CampaignException(errorCode));

        MvcTestResult result = get(DELIVERIES + PERIOD, MemberRole.STAFF);

        assertThat(result).hasStatus(status);
        assertThat(body(result).at("/dataHeader/resultCode").stringValue()).isEqualTo(code);
        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
    }

    @Test
    @DisplayName("쓰기는 토큰의 회원과 경로의 캠페인으로 유스케이스를 부르고, 성공 응답은 모두 no-store 다")
    void writesReachUseCaseAndAreNotStored() {
        long actor = TestTokens.MEMBER_ID;
        var change = new MarketingCampaignCommands.ChangeStatus(CAMPAIGN_ID, 4L);

        for (MvcTestResult result : List.of(
            get(CAMPAIGNS, MemberRole.OWNER), get(CAMPAIGN, MemberRole.OWNER), get(DELIVERIES + PERIOD, MemberRole.OWNER),
            post(CAMPAIGNS, createBody().toString(), MemberRole.OWNER), put(updateBody().toString(), MemberRole.OWNER),
            post(CAMPAIGN + "/activation", "{\"expectedVersion\": 4}", MemberRole.OWNER),
            post(CAMPAIGN + "/suspension", "{\"expectedVersion\": 4}", MemberRole.OWNER),
            post(CAMPAIGN + "/termination", "{\"expectedVersion\": 4}", MemberRole.OWNER))) {
            assertThat(result).hasStatus2xxSuccessful();
            assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
        }

        verify(useCase).create(actor, new MarketingCampaignCommands.Create("이름", MarketingScenario.RESTOCK, "제목", "본문\n둘째 줄"));
        verify(useCase).update(actor, new MarketingCampaignCommands.Update(CAMPAIGN_ID, 4L, "이름", "제목", "본문\n둘째 줄"));
        verify(useCase).activate(actor, change);
        verify(useCase).pause(actor, change);
        verify(useCase).end(actor, change);
    }

    @ParameterizedTest(name = "{0} {1} → {2}")
    @CsvSource({
        "name, NULL, CAMPAIGN_104", "name, BLANK, CAMPAIGN_104", "name, 101, CAMPAIGN_104", "name, LINE_BREAK, CAMPAIGN_104",
        "name, LINE_SEPARATOR, CAMPAIGN_104", "name, LONE_SURROGATE, CAMPAIGN_104",
        "messageSubject, NULL, CAMPAIGN_106", "messageSubject, BLANK, CAMPAIGN_106", "messageSubject, 201, CAMPAIGN_106", "messageSubject, LINE_BREAK, CAMPAIGN_106",
        "messageSubject, LINE_SEPARATOR, CAMPAIGN_106", "messageSubject, LONE_SURROGATE, CAMPAIGN_106",
        "messageBody, NULL, CAMPAIGN_107", "messageBody, BLANK, CAMPAIGN_107", "messageBody, 2001, CAMPAIGN_107", "messageBody, TAB, CAMPAIGN_107",
        "messageBody, LONE_SURROGATE, CAMPAIGN_107"
    })
    @DisplayName("이름 · 제목 · 본문의 길이와 제어문자는 등록과 수정에서 같은 코드로 거절한다")
    void textFieldsAreValidated(String field, String invalid, String code) {
        String value = switch (invalid) {
            case "NULL" -> null;
            case "BLANK" -> "  ";
            case "LINE_BREAK" -> "한 줄\n두 줄";
            case "LINE_SEPARATOR" -> "한 줄\u2028두 줄";
            case "LONE_SURROGATE" -> "앞@@뒤";
            case "TAB" -> "본문\t탭";
            default -> "가".repeat(Integer.parseInt(invalid));
        };

        // 짝 없는 서로게이트는 UTF-8 로 보낼 수 없어 JSON 이스케이프로만 들어온다
        assertBadRequest(post(CAMPAIGNS, createBody().put(field, value).toString().replace("@@", "\\ud800"), MemberRole.OWNER), code);
        assertBadRequest(put(updateBody().put(field, value).toString().replace("@@", "\\ud800"), MemberRole.OWNER), code);
        verifyNoInteractions(useCase);
    }

    @Test
    void longestTextIsAccepted() {
        String body = createBody().put("name", "가".repeat(100)).put("messageSubject", "가".repeat(200)).put("messageBody", "가".repeat(2000)).toString();

        assertThat(post(CAMPAIGNS, body, MemberRole.OWNER)).hasStatus(HttpStatus.CREATED);
    }

    @Test
    @DisplayName("시나리오가 없으면 105, 모르는 이름이면 100 이다")
    void scenarioIsValidated() {
        assertBadRequest(post(CAMPAIGNS, createBody().putNull("scenario").toString(), MemberRole.OWNER), "CAMPAIGN_105");
        assertBadRequest(post(CAMPAIGNS, createBody().put("scenario", "SUMMER_SALE").toString(), MemberRole.OWNER), "CAMPAIGN_100");
        verifyNoInteractions(useCase);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"{}", "{\"expectedVersion\": null}", "{\"expectedVersion\": -1}"})
    @DisplayName("편집 버전이 없거나 음수면 수정 · 상태 변경 모두 108 이다")
    void expectedVersionIsRequired(String body) {
        for (String path : List.of("/activation", "/suspension", "/termination")) {
            assertBadRequest(post(CAMPAIGN + path, body, MemberRole.OWNER), "CAMPAIGN_108");
        }
        assertBadRequest(put(updateBody().putNull("expectedVersion").toString(), MemberRole.OWNER), "CAMPAIGN_108");
        verifyNoInteractions(useCase);
    }

    @ParameterizedTest(name = "{0} → {1}")
    @CsvSource({"page=-1, CAMPAIGN_109", "page=1000001, CAMPAIGN_109", "size=0, CAMPAIGN_110", "size=101, CAMPAIGN_110", "status=DONE, CAMPAIGN_198", "page=first, CAMPAIGN_198"})
    void searchParametersAreValidated(String query, String code) {
        assertBadRequest(get(CAMPAIGNS + "?" + query, MemberRole.STAFF), code);
        verifyNoInteractions(useCase);
    }

    @Test
    void nonNumericCampaignIdIsBadRequest() {
        assertBadRequest(get(CAMPAIGNS + "/abc", MemberRole.STAFF), "CAMPAIGN_198");
        assertBadRequest(post(CAMPAIGNS + "/abc/activation", "{\"expectedVersion\": 4}", MemberRole.OWNER), "CAMPAIGN_198");
        verifyNoInteractions(useCase);
    }

    @Test
    void malformedJsonIsBadRequest() {
        assertBadRequest(post(CAMPAIGNS, "{", MemberRole.OWNER), "CAMPAIGN_100");
    }

    @ParameterizedTest(name = "{0} → {1} {2}")
    @CsvSource({
        "CAMPAIGN_NOT_FOUND, 404, CAMPAIGN_003", "CAMPAIGN_VERSION_CONFLICT, 409, CAMPAIGN_004", "CAMPAIGN_STATUS_NOT_ALLOWED, 409, CAMPAIGN_005",
        "CAMPAIGN_SCENARIO_NOT_RESERVABLE, 409, CAMPAIGN_006", "CAMPAIGN_SCENARIO_ALREADY_ACTIVE, 409, CAMPAIGN_007"
    })
    void businessErrorsKeepTheirStatus(CampaignErrorCode errorCode, int status, String code) {
        when(useCase.activate(anyLong(), any())).thenThrow(new CampaignException(errorCode));

        MvcTestResult result = post(CAMPAIGN + "/activation", "{\"expectedVersion\": 4}", MemberRole.OWNER);

        assertThat(result).hasStatus(status);
        assertThat(body(result).at("/dataHeader/resultCode").stringValue()).isEqualTo(code);
        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(MarketingCampaignStatus.class)
    @DisplayName("상태 조건은 도메인 상태와 이름이 같다")
    void statusFilterCoversEveryStatus(MarketingCampaignStatus status) {
        assertThat(MarketingCampaignStatusFilter.valueOf(status.name()).toStatus()).isEqualTo(status);
        assertThat(MarketingCampaignStatusFilter.values()).hasSameSizeAs(MarketingCampaignStatus.values());
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(MarketingDeliveryStatus.class)
    @DisplayName("발송 이력의 상태 조건은 도메인 상태와 이름이 같고, 상태마다 이름과 설명이 있다")
    void deliveryStatusFilterCoversEveryStatus(MarketingDeliveryStatus status) {
        assertThat(MarketingDeliveryStatusFilter.valueOf(status.name()).toStatus()).isEqualTo(status);
        assertThat(MarketingDeliveryStatusFilter.values()).hasSameSizeAs(MarketingDeliveryStatus.values());
        assertThat(status.getDisplayName()).isNotBlank();
        assertThat(status.getDescription()).isNotBlank().isNotEqualTo(status.getDisplayName());
    }

    @Test
    @DisplayName("채널이 받은 상태의 설명은 고객 도달이 아니라고, 결과 미확정은 도달 여부를 모른다고 적는다")
    void deliveryStatusDescriptionsDoNotClaimReceipt() {
        assertThat(MarketingDeliveryStatus.STUB_ACCEPTED.getDescription()).contains("고객에게 메시지가 나가지 않았습니다");
        assertThat(MarketingDeliveryStatus.TEST_ACCEPTED.getDescription()).contains("고객에게 메시지가 도달했다는 뜻이 아닙니다");
        assertThat(MarketingDeliveryStatus.OUTCOME_UNKNOWN.getDescription()).contains("확정하지 못했습니다", "도달했는지 알 수 없");
    }

    private static MarketingDeliveryHistoryPage deliveryPage(MarketingDeliveryStatus status) {
        return new MarketingDeliveryHistoryPage(
            List.of(new MarketingDeliveryHistoryPage.Item(DELIVERY_ID, MarketingScenario.RESTOCK, CREATED_AT, UPDATED_AT, status, null)), null);
    }

    private static ObjectNode createBody() {
        return JSON.valueToTree(Map.of("name", "이름", "scenario", "RESTOCK", "messageSubject", "제목", "messageBody", "본문\n둘째 줄"));
    }

    private static ObjectNode updateBody() {
        return JSON.valueToTree(Map.of("expectedVersion", 4, "name", "이름", "messageSubject", "제목", "messageBody", "본문\n둘째 줄"));
    }

    private static void assertAccess(MvcTestResult result, boolean allowed, HttpStatus success) {
        if (allowed) {
            assertThat(result).hasStatus(success);
        } else {
            SecurityEnvelopeAssertions.assertEnvelope(result.getResponse(), SecurityErrorCode.FORBIDDEN);
        }
    }

    private static void assertBadRequest(MvcTestResult result, String code) {
        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(body(result).at("/dataHeader/resultCode").stringValue()).isEqualTo(code);
    }

    private static JsonNode body(MvcTestResult result) {
        return JSON.readTree(result.getResponse().getContentAsByteArray());
    }

    private static String bearer(MemberRole role) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue();
    }

    private MvcTestResult get(String uri, MemberRole role) {
        return mvc.get().uri(uri).header(HttpHeaders.AUTHORIZATION, bearer(role)).exchange();
    }

    private MvcTestResult post(String uri, String body, MemberRole role) {
        return mvc.post().uri(uri).header(HttpHeaders.AUTHORIZATION, bearer(role)).contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    private MvcTestResult put(String body, MemberRole role) {
        return mvc.put().uri(CAMPAIGN).header(HttpHeaders.AUTHORIZATION, bearer(role)).contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }
}
