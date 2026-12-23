package com.commercefoundry.domainlayer.campaign.domain.model;

import com.commercefoundry.common.dto.metadata.CodeNameDescribable;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 마케팅 캠페인 상태 (#230). 전이는 {@link MarketingCampaign} 의 도메인 메서드로만 일어난다.
 *
 * <pre>
 * DRAFT ──activate──▶ ACTIVE ──pause──▶ PAUSED ──activate──▶ ACTIVE
 * DRAFT · ACTIVE · PAUSED ──end──▶ ENDED (되돌릴 수 없다)
 * </pre>
 *
 * <p><b>상태는 발송을 켜거나 끄지 않는다.</b> 새 예약은 그때 ACTIVE 인 캠페인을 기록만 한다(귀속). 예약할지 · 보낼지는 캠페인 상태로 정하지 않고, 켜고 끄는 스위치는 발송 기능 설정({@code MARKETING_DELIVERY_ENABLED})뿐이다 — ACTIVE 가 발송을 시작하지 않고,
 * PAUSED · ENDED 도 이미 만든 예약과 새 예약을 멈추지 않는다. 운영자가 "중지 = 발송 중단" 으로 읽지 않게 화면 설명에도 적는다.
 */
@Getter
@RequiredArgsConstructor
public enum MarketingCampaignStatus implements CodeNameDescribable {

    DRAFT("초안", "내용을 작성하고 있습니다. 활성화하기 전까지 고칠 수 있습니다."),
    ACTIVE("진행 중", "이 시나리오에서 하나만 둘 수 있는 진행 중 캠페인입니다. 이 상태가 발송을 시작하지는 않으며, 발송 여부는 발송 기능 설정을 따릅니다."),
    PAUSED("일시중지", "진행을 멈추고 내용을 고칠 수 있습니다. 이미 만든 예약과 새 예약은 멈추지 않으며, 발송 여부는 발송 기능 설정을 따릅니다."),
    ENDED("종료", "마친 캠페인이라 다시 열거나 고칠 수 없습니다. 이미 만든 예약과 새 예약은 멈추지 않으며, 발송 여부는 발송 기능 설정을 따릅니다.");

    private final String displayName;
    private final String description;

    /** 이름 · 제목 · 본문을 고칠 수 있다. 진행 중에 고치려면 먼저 일시중지한다. */
    public boolean editable() {
        return this == DRAFT || this == PAUSED;
    }
}
