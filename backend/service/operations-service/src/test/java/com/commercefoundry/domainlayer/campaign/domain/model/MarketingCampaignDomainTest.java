package com.commercefoundry.domainlayer.campaign.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.campaign.domain.model.MarketingCampaignRuleException.Reason;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/** 캠페인 상태 전이와 편집 규칙 (#230). 4개 상태 × 4개 작업(수정 · 활성화 · 일시중지 · 종료)을 빠짐없이 본다. */
class MarketingCampaignDomainTest {

    private static final long VERSION = 3L;
    private static final long STALE_VERSION = 2L;

    private enum Action {
        EDIT, ACTIVATE, PAUSE, END;

        private MarketingCampaign apply(MarketingCampaign campaign, long expectedVersion) {
            return switch (this) {
                case EDIT -> campaign.edit(expectedVersion, "새 이름", "새 제목", "새 본문");
                case ACTIVATE -> campaign.activate(expectedVersion);
                case PAUSE -> campaign.pause(expectedVersion);
                case END -> campaign.end(expectedVersion);
            };
        }
    }

    @ParameterizedTest(name = "{0} 에서 {1} → {2}")
    @CsvSource({
        "DRAFT, EDIT, DRAFT", "DRAFT, ACTIVATE, ACTIVE", "DRAFT, PAUSE, REJECTED", "DRAFT, END, ENDED",
        "ACTIVE, EDIT, REJECTED", "ACTIVE, ACTIVATE, UNCHANGED", "ACTIVE, PAUSE, PAUSED", "ACTIVE, END, ENDED",
        "PAUSED, EDIT, PAUSED", "PAUSED, ACTIVATE, ACTIVE", "PAUSED, PAUSE, UNCHANGED", "PAUSED, END, ENDED",
        "ENDED, EDIT, REJECTED", "ENDED, ACTIVATE, REJECTED", "ENDED, PAUSE, REJECTED", "ENDED, END, UNCHANGED"
    })
    @DisplayName("상태마다 허용한 작업만 되고, 이미 목표 상태면 그대로, 나머지는 거절한다")
    void everyStatusAndAction(MarketingCampaignStatus from, Action action, String expected) {
        MarketingCampaign campaign = campaign(MarketingScenario.ABANDONED_CART, from);

        switch (expected) {
            case "REJECTED" -> assertRejected(() -> action.apply(campaign, VERSION), Reason.STATUS_NOT_ALLOWED);
            case "UNCHANGED" -> assertThat(action.apply(campaign, VERSION)).isSameAs(campaign);
            default -> assertThat(action.apply(campaign, VERSION).status()).isEqualTo(MarketingCampaignStatus.valueOf(expected));
        }
    }

    @ParameterizedTest(name = "{0} 에서 {1}")
    @CsvSource({"ACTIVE, ACTIVATE", "PAUSED, PAUSE", "ENDED, END"})
    @DisplayName("이미 목표 상태면 버전이 낡아도 그대로 돌려준다 — 응답을 잃은 재시도가 충돌로 끝나지 않는다")
    void repeatedTransitionIgnoresStaleVersion(MarketingCampaignStatus status, Action action) {
        MarketingCampaign campaign = campaign(MarketingScenario.ABANDONED_CART, status);

        assertThat(action.apply(campaign, STALE_VERSION)).isSameAs(campaign);
    }

    @ParameterizedTest(name = "{0} 에서 {1}")
    @CsvSource({"DRAFT, EDIT", "DRAFT, ACTIVATE", "DRAFT, END", "ACTIVE, EDIT", "ACTIVE, PAUSE", "ENDED, EDIT", "ENDED, ACTIVATE"})
    @DisplayName("바꾸려는 작업의 버전이 다르면 상태보다 먼저 버전 충돌로 거절한다")
    void staleVersionIsRejectedBeforeStatus(MarketingCampaignStatus status, Action action) {
        MarketingCampaign campaign = campaign(MarketingScenario.ABANDONED_CART, status);

        assertRejected(() -> action.apply(campaign, STALE_VERSION), Reason.VERSION_CONFLICT);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = MarketingScenario.class, names = {"NEW_PRODUCT", "BIRTHDAY_COUPON", "FIRST_PURCHASE_COUPON", "REPURCHASE_COUPON"})
    @DisplayName("발송 조건이 정해지지 않은 시나리오는 초안을 만들고 고치고 종료할 수 있지만 활성화는 거절한다")
    void heldScenarioCannotBeActivated(MarketingScenario scenario) {
        MarketingCampaign draft = campaign(scenario, MarketingCampaignStatus.DRAFT);

        assertRejected(() -> draft.activate(VERSION), Reason.SCENARIO_NOT_RESERVABLE);
        assertThat(draft.activatable()).isFalse();
        assertThat(draft.edit(VERSION, "새 이름", "새 제목", "새 본문").status()).isEqualTo(MarketingCampaignStatus.DRAFT);
        assertThat(draft.end(VERSION).status()).isEqualTo(MarketingCampaignStatus.ENDED);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(MarketingScenario.class)
    @DisplayName("활성화할 수 있는 시나리오는 트리거가 예약하는 시나리오와 같다 — 신상품과 쿠폰 전제 시나리오는 예약하지 않는다")
    void reservableMatchesTriggerRule(MarketingScenario scenario) {
        assertThat(scenario.reservable()).isEqualTo(scenario != MarketingScenario.NEW_PRODUCT && !scenario.requiresCouponIssuance());
    }

    @ParameterizedTest(name = "{0} → editable {1}, activatable {2}")
    @CsvSource({"DRAFT, true, true", "ACTIVE, false, false", "PAUSED, true, true", "ENDED, false, false"})
    void capabilitiesFollowStatus(MarketingCampaignStatus status, boolean editable, boolean activatable) {
        MarketingCampaign campaign = campaign(MarketingScenario.RESTOCK, status);

        assertThat(campaign.editable()).isEqualTo(editable);
        assertThat(campaign.activatable()).isEqualTo(activatable);
    }

    @Test
    @DisplayName("새 캠페인은 초안이고, 수정은 이름 · 제목 · 본문만 바꾼다")
    void draftAndEditKeepIdentity() {
        MarketingCampaign draft = MarketingCampaign.draft(1L, "이름", MarketingScenario.RESTOCK, "제목", "본문");
        assertThat(draft).isEqualTo(new MarketingCampaign(1L, "이름", MarketingScenario.RESTOCK, MarketingCampaignStatus.DRAFT, "제목", "본문", null));

        MarketingCampaign saved = campaign(MarketingScenario.RESTOCK, MarketingCampaignStatus.PAUSED);
        assertThat(saved.edit(VERSION, "새 이름", "새 제목", "새 본문"))
            .isEqualTo(new MarketingCampaign(1L, "새 이름", MarketingScenario.RESTOCK, MarketingCampaignStatus.PAUSED, "새 제목", "새 본문", VERSION));
    }

    @Test
    @DisplayName("저장하지 않은 캠페인은 버전이 없어 고치거나 전이할 수 없다")
    void unsavedCampaignCannotChange() {
        MarketingCampaign draft = MarketingCampaign.draft(1L, "이름", MarketingScenario.RESTOCK, "제목", "본문");

        assertRejected(() -> draft.activate(0L), Reason.VERSION_CONFLICT);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = MarketingCampaignStatus.class, names = {"PAUSED", "ENDED"})
    @DisplayName("일시중지 · 종료 설명은 예약을 멈추지 않는다고 분명히 적는다")
    void stoppedStatusDescriptionsSayReservationsContinue(MarketingCampaignStatus status) {
        assertThat(status.toMetadata().description()).contains("이미 만든 예약과 새 예약은 멈추지 않");
    }

    private static MarketingCampaign campaign(MarketingScenario scenario, MarketingCampaignStatus status) {
        return new MarketingCampaign(1L, "이름", scenario, status, "제목", "본문", VERSION);
    }

    private static void assertRejected(ThrowingCallable call, Reason reason) {
        assertThatThrownBy(call).isInstanceOfSatisfying(MarketingCampaignRuleException.class, exception -> assertThat(exception.reason()).isEqualTo(reason));
    }
}
