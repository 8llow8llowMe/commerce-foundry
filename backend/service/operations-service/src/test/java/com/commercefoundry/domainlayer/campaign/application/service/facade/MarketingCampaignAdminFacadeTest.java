package com.commercefoundry.domainlayer.campaign.application.service.facade;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.campaign.adapter.in.admin.controller.MarketingCampaignAdminController;
import com.commercefoundry.domainlayer.campaign.adapter.in.admin.dto.response.MarketingCampaignAdminResponses;
import com.commercefoundry.domainlayer.campaign.adapter.in.admin.presenter.MarketingCampaignAdminPresenter;
import com.commercefoundry.domainlayer.campaign.application.command.MarketingCampaignCommands;
import com.commercefoundry.domainlayer.campaign.application.command.MarketingDeliveryHistoryQuery;
import com.commercefoundry.domainlayer.campaign.application.exception.CampaignErrorCode;
import com.commercefoundry.domainlayer.campaign.application.exception.CampaignException;
import com.commercefoundry.domainlayer.campaign.application.model.MarketingDeliveryStatusFilter;
import com.commercefoundry.domainlayer.campaign.application.port.out.MarketingCampaignRepositoryPort;
import com.commercefoundry.domainlayer.campaign.application.port.out.MarketingDeliveryHistoryQueryPort;
import com.commercefoundry.domainlayer.campaign.application.port.out.query.MarketingCampaignQueryResult;
import com.commercefoundry.domainlayer.campaign.application.port.out.query.MarketingDeliveryHistoryQueryResult;
import com.commercefoundry.domainlayer.campaign.application.service.processor.CampaignAdminAuditProcessor;
import com.commercefoundry.domainlayer.campaign.application.service.processor.MarketingCampaignProcessor;
import com.commercefoundry.domainlayer.campaign.application.service.processor.MarketingDeliveryHistoryProcessor;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingCampaign;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingCampaignStatus;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingDeliveryStatus;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingScenario;
import com.commercefoundry.global.properties.MarketingDeliveryProperties;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.security.audit.AdminAudited;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** 캠페인 쓰기의 감사 줄과 오류 번역 (#230). 규칙은 진짜 Processor · Presenter 로 돌리고 저장소만 바꿔 낀다. */
@ExtendWith(OutputCaptureExtension.class)
class MarketingCampaignAdminFacadeTest {

    private static final long ACTOR = 7L;
    private static final long CAMPAIGN_ID = 230L;
    private static final long VERSION = 4L;
    private static final Instant NOW = Instant.parse("2026-12-23T03:00:00Z");
    private static final Instant FROM = Instant.parse("2026-12-01T00:00:00Z");
    private static final Instant TO = Instant.parse("2027-01-01T00:00:00Z");
    private static final String NAME = "NAME_SENTINEL";
    private static final String SUBJECT = "SUBJECT_SENTINEL";
    private static final String BODY = "BODY_SENTINEL";

    private final MarketingCampaignRepositoryPort campaigns = mock(MarketingCampaignRepositoryPort.class);
    private final SnowflakeIdGenerator ids = mock(SnowflakeIdGenerator.class);
    private final MarketingDeliveryProperties delivery = mock(MarketingDeliveryProperties.class);
    private final MarketingDeliveryHistoryQueryPort history = mock(MarketingDeliveryHistoryQueryPort.class);
    private final MarketingCampaignAdminFacade facade = new MarketingCampaignAdminFacade(
        new MarketingCampaignProcessor(campaigns, ids), new MarketingDeliveryHistoryProcessor(history), new MarketingCampaignAdminPresenter(),
        new CampaignAdminAuditProcessor(), delivery);

    /** 쓰기 5종 — 감사 행위와, 그 쓰기가 성공하는 시작 상태. */
    private enum Write {
        CREATE("CAMPAIGN_CREATE", null, facade -> facade.create(ACTOR, new MarketingCampaignCommands.Create(NAME, MarketingScenario.RESTOCK, SUBJECT, BODY))),
        UPDATE("CAMPAIGN_UPDATE", MarketingCampaignStatus.DRAFT,
            facade -> facade.update(ACTOR, new MarketingCampaignCommands.Update(CAMPAIGN_ID, VERSION, NAME, SUBJECT, BODY))),
        ACTIVATE("CAMPAIGN_ACTIVATE", MarketingCampaignStatus.DRAFT, facade -> facade.activate(ACTOR, change())),
        PAUSE("CAMPAIGN_PAUSE", MarketingCampaignStatus.ACTIVE, facade -> facade.pause(ACTOR, change())),
        END("CAMPAIGN_END", MarketingCampaignStatus.ACTIVE, facade -> facade.end(ACTOR, change()));

        private final String action;
        private final MarketingCampaignStatus from;
        private final Function<MarketingCampaignAdminFacade, MarketingCampaignAdminResponses.Detail> call;

        Write(String action, MarketingCampaignStatus from, Function<MarketingCampaignAdminFacade, MarketingCampaignAdminResponses.Detail> call) {
            this.action = action;
            this.from = from;
            this.call = call;
        }

        private static MarketingCampaignCommands.ChangeStatus change() {
            return new MarketingCampaignCommands.ChangeStatus(CAMPAIGN_ID, VERSION);
        }
    }

    @BeforeEach
    void store() {
        when(ids.generateId()).thenReturn(CAMPAIGN_ID);
        when(campaigns.insert(any())).thenAnswer(invocation -> saved(invocation.getArgument(0)));
        when(campaigns.update(any())).thenAnswer(invocation -> saved(invocation.getArgument(0)));
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Write.class)
    @DisplayName("성공하면 행위 · 행위자 · 대상 캠페인을 한 줄만 남기고 이름 · 제목 · 본문 · 상태 값은 남기지 않는다")
    void successWritesOneLine(Write write, CapturedOutput output) {
        given(write.from);

        write.call.apply(facade);

        assertThat(auditLines(output)).containsExactly("action=" + write.action + " actorMemberId=7 target=campaign:230 result=SUCCESS");
        assertNoContent(output);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Write.class)
    @DisplayName("저장이 실패하면 FAILURE 한 줄을 남기고 예외를 그대로 던진다. 등록은 아직 캠페인이 없어 대상이 - 다")
    void failureWritesOneLine(Write write, CapturedOutput output) {
        given(write.from);
        var failure = new IllegalStateException("DETAIL_SENTINEL");
        doThrow(failure).when(campaigns).insert(any());
        doThrow(failure).when(campaigns).update(any());

        assertThatThrownBy(() -> write.call.apply(facade)).isSameAs(failure);

        String target = write == Write.CREATE ? "-" : "campaign:230";
        assertThat(auditLines(output)).containsExactly("action=" + write.action + " actorMemberId=7 target=" + target + " result=FAILURE");
        assertNoContent(output);
        assertThat(output.getAll()).doesNotContain("DETAIL_SENTINEL");
    }

    @Test
    @DisplayName("없는 캠페인(404)과 규칙 위반(409)도 FAILURE 로 남는다")
    void rejectedWritesAreAudited(CapturedOutput output) {
        when(campaigns.findById(CAMPAIGN_ID)).thenReturn(Optional.empty());
        assertCode(() -> facade.activate(ACTOR, Write.change()), CampaignErrorCode.CAMPAIGN_NOT_FOUND);
        given(MarketingCampaignStatus.ENDED);
        assertCode(() -> facade.pause(ACTOR, Write.change()), CampaignErrorCode.CAMPAIGN_STATUS_NOT_ALLOWED);

        assertThat(auditLines(output)).containsExactly(
            "action=CAMPAIGN_ACTIVATE actorMemberId=7 target=campaign:230 result=FAILURE", "action=CAMPAIGN_PAUSE actorMemberId=7 target=campaign:230 result=FAILURE");
        verify(campaigns, never()).update(any());
    }

    @Test
    @DisplayName("이미 진행 중이면 낡은 버전으로 다시 활성화해도 저장 없이 성공하고 감사 줄은 남는다")
    void repeatedActivationDoesNotWrite(CapturedOutput output) {
        given(MarketingCampaignStatus.ACTIVE);

        var response = facade.activate(ACTOR, new MarketingCampaignCommands.ChangeStatus(CAMPAIGN_ID, VERSION - 1));

        assertThat(response.status().code()).isEqualTo("ACTIVE");
        assertThat(response.version()).isEqualTo(VERSION);
        verify(campaigns, never()).update(any());
        assertThat(auditLines(output)).containsExactly("action=CAMPAIGN_ACTIVATE actorMemberId=7 target=campaign:230 result=SUCCESS");
    }

    @Test
    @DisplayName("버전 불일치 004 · 보류 시나리오 006 · 다른 진행 중 캠페인 007 로 나눠 거절한다")
    void ruleViolationsAreTranslated() {
        given(MarketingCampaignStatus.DRAFT);
        assertCode(() -> facade.activate(ACTOR, new MarketingCampaignCommands.ChangeStatus(CAMPAIGN_ID, VERSION + 1)), CampaignErrorCode.CAMPAIGN_VERSION_CONFLICT);

        when(campaigns.existsOtherActive(MarketingScenario.RESTOCK, CAMPAIGN_ID)).thenReturn(true);
        assertCode(() -> facade.activate(ACTOR, Write.change()), CampaignErrorCode.CAMPAIGN_SCENARIO_ALREADY_ACTIVE);

        given(MarketingScenario.NEW_PRODUCT, MarketingCampaignStatus.DRAFT);
        assertCode(() -> facade.activate(ACTOR, Write.change()), CampaignErrorCode.CAMPAIGN_SCENARIO_NOT_RESERVABLE);
        verify(campaigns, never()).update(any());
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(booleans = {true, false})
    @DisplayName("상세의 deliveryEnabled 는 캠페인 상태가 아니라 발송 기능 설정이고, 조회는 감사하지 않는다")
    void detailShowsDeliverySetting(boolean enabled, CapturedOutput output) {
        when(delivery.enabled()).thenReturn(enabled);
        given(MarketingCampaignStatus.ACTIVE);

        assertThat(facade.detail(CAMPAIGN_ID).deliveryEnabled()).isEqualTo(enabled);
        assertThat(auditLines(output)).isEmpty();
    }

    @Test
    @DisplayName("발송 이력은 페이지마다 캠페인이 있는지 확인하고 그 캠페인으로만 읽는다. 조회라 감사하지 않는다")
    void deliveriesAreReadWithinTheCampaign(CapturedOutput output) {
        given(MarketingCampaignStatus.ENDED);
        when(history.findHistoryOfCampaign(anyLong(), any())).thenReturn(List.of(delivery(12L), delivery(11L)));

        var first = facade.deliveries(deliveries(FROM, TO, null));

        assertThat(first.deliveries()).extracting(MarketingCampaignAdminResponses.Delivery::deliveryId).containsExactly("12");
        assertThat(first.hasNext()).isTrue();
        verify(history).findHistoryOfCampaign(CAMPAIGN_ID, new MarketingDeliveryHistoryQuery(FROM, TO, MarketingDeliveryStatus.STUB_ACCEPTED, null, 1));

        when(history.findHistoryOfCampaign(anyLong(), any())).thenReturn(List.of(delivery(11L)));
        var last = facade.deliveries(deliveries(FROM, TO, first.nextCursor()));

        assertThat(last.deliveries()).extracting(MarketingCampaignAdminResponses.Delivery::deliveryId).containsExactly("11");
        assertThat(last.hasNext()).isFalse();
        assertThat(last.nextCursor()).isNull();
        verify(history).findHistoryOfCampaign(
            CAMPAIGN_ID, new MarketingDeliveryHistoryQuery(FROM, TO, MarketingDeliveryStatus.STUB_ACCEPTED, new MarketingDeliveryHistoryQuery.Cursor(NOW, 12L), 1));

        when(campaigns.findById(CAMPAIGN_ID)).thenReturn(Optional.empty());
        assertCode(() -> facade.deliveries(deliveries(FROM, TO, first.nextCursor())), CampaignErrorCode.CAMPAIGN_NOT_FOUND);
        verifyNoMoreInteractions(history);
        assertThat(auditLines(output)).isEmpty();
    }

    @ParameterizedTest(name = "{0} ~ {1}")
    @CsvSource({
        "2026-12-02T00:00:00Z, 2026-12-01T00:00:00Z", "2026-12-01T00:00:00Z, 2026-12-01T00:00:00Z",
        "2026-12-01T00:00:00Z, 2027-01-01T00:00:00.000001Z", "2026-12-01T00:00:00.000000001Z, 2026-12-02T00:00:00Z",
        "2026-12-01T00:00:00Z, 2026-12-02T00:00:00.000000999Z",
        "1969-12-31T23:59:59.999999Z, 1970-01-02T00:00:00Z", "9999-12-31T00:00:00Z, +10000-01-01T00:00:00Z",
        "-1000000000-01-01T00:00:00Z, -1000000000-01-02T00:00:00Z", "+1000000000-12-30T00:00:00Z, +1000000000-12-31T00:00:00Z"
    })
    @DisplayName("뒤집힌 기간 · 빈 기간 · 31일 초과 · 마이크로초보다 세밀한 시각 · 저장할 수 없는 시각은 저장소를 읽지 않고 111 이다")
    void deliveryPeriodIsValidated(Instant from, Instant to) {
        assertCode(() -> facade.deliveries(deliveries(from, to, null)), CampaignErrorCode.DELIVERY_PERIOD_INVALID);
        verifyNoInteractions(campaigns, history);
    }

    @ParameterizedTest(name = "{0} ~ {1}")
    @CsvSource({"1970-01-01T00:00:00Z, 1970-01-02T00:00:00Z", "9999-12-31T00:00:00Z, 9999-12-31T23:59:59.999999Z", "2026-12-01T00:00:00Z, 2027-01-01T00:00:00Z"})
    @DisplayName("저장할 수 있는 가장 이른 시작 · 가장 늦은 끝과 정확히 31일은 허용한다")
    void deliveryPeriodBoundariesAreAccepted(Instant from, Instant to) {
        given(MarketingCampaignStatus.ACTIVE);

        facade.deliveries(deliveries(from, to, null));

        verify(history).findHistoryOfCampaign(CAMPAIGN_ID, new MarketingDeliveryHistoryQuery(from, to, MarketingDeliveryStatus.STUB_ACCEPTED, null, 1));
    }

    @Test
    @DisplayName("컨트롤러가 선언한 감사 행위는 실제로 남기는 행위와 같다")
    void declaredAuditActionsMatch() {
        assertThat(Arrays.stream(MarketingCampaignAdminController.class.getDeclaredMethods())
            .filter(method -> method.isAnnotationPresent(AdminAudited.class))
            .map(method -> method.getAnnotation(AdminAudited.class).action()))
            .containsExactlyInAnyOrderElementsOf(Arrays.stream(Write.values()).map(write -> write.action).toList());
    }

    private void given(MarketingCampaignStatus status) {
        given(MarketingScenario.RESTOCK, status);
    }

    private void given(MarketingScenario scenario, MarketingCampaignStatus status) {
        if (status != null) {
            when(campaigns.findById(CAMPAIGN_ID)).thenReturn(Optional.of(saved(new MarketingCampaign(CAMPAIGN_ID, NAME, scenario, status, SUBJECT, BODY, VERSION))));
        }
    }

    private static MarketingCampaignCommands.SearchDeliveries deliveries(Instant from, Instant to, String cursor) {
        return new MarketingCampaignCommands.SearchDeliveries(CAMPAIGN_ID, from, to, MarketingDeliveryStatusFilter.STUB_ACCEPTED, 1, cursor);
    }

    private static MarketingDeliveryHistoryQueryResult delivery(long id) {
        return new MarketingDeliveryHistoryQueryResult(id, MarketingScenario.RESTOCK, NOW, NOW, MarketingDeliveryStatus.STUB_ACCEPTED, NOW);
    }

    private static MarketingCampaignQueryResult saved(MarketingCampaign campaign) {
        long version = campaign.version() == null ? 0L : campaign.version();
        return new MarketingCampaignQueryResult(new MarketingCampaign(campaign.id(), campaign.name(), campaign.scenario(), campaign.status(),
            campaign.messageSubject(), campaign.messageBody(), version), NOW, NOW);
    }

    private static List<String> auditLines(CapturedOutput output) {
        return output.getOut().lines().filter(line -> line.contains("action=CAMPAIGN_")).map(line -> line.substring(line.indexOf("action="))).toList();
    }

    private static void assertNoContent(CapturedOutput output) {
        assertThat(output.getAll()).doesNotContain(NAME, SUBJECT, BODY, "RESTOCK", "DRAFT", "ACTIVE ", "ENDED");
    }

    private static void assertCode(ThrowingCallable call, CampaignErrorCode code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(CampaignException.class, exception -> assertThat(exception.getErrorCode()).isEqualTo(code));
    }
}
