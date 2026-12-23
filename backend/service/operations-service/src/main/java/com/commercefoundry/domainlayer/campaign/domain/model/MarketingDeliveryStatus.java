package com.commercefoundry.domainlayer.campaign.domain.model;

import com.commercefoundry.common.dto.metadata.CodeNameDescribable;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Set;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** 마케팅 예약의 자동 실행 상태. 실제 고객 도달을 뜻하는 상태는 없다 — 어드민에 보이는 이름 · 설명도 도달로 읽히지 않게 쓴다. */
@Getter
@RequiredArgsConstructor
public enum MarketingDeliveryStatus implements CodeNameDescribable {
    /** 예약됨 — 예약 시각에 실행한다 */
    SCHEDULED("예약됨", "예약 시각에 실행하도록 등록한 상태입니다. 실행이 늦어지거나 실패해도 이 상태로 남을 수 있습니다."),
    /** 스텁 채널의 정상 반환 */
    STUB_ACCEPTED("모의 채널 접수", "실제 채널 대신 모의 채널이 받은 기록입니다. 고객에게 메시지가 나가지 않았습니다."),
    /** 실행 직전 수신 동의가 없어 멈춤 */
    SKIPPED_NO_CONSENT("수신 미동의로 미발송", "실행 직전에 광고성 정보 수신 동의가 없어 보내지 않았습니다."),
    /** 합성 채널의 성공 응답 */
    TEST_ACCEPTED("시험 채널 접수", "시험용 채널이 받은 기록입니다. 고객에게 메시지가 도달했다는 뜻이 아닙니다."),
    /** 채널이 명시적으로 거절함 */
    CHANNEL_REJECTED("채널 거절", "발송 채널이 요청을 거절했습니다. 자동으로 다시 보내지 않습니다."),
    /** 호출 결과를 확정할 수 없어 자동 재호출을 닫음 */
    OUTCOME_UNKNOWN("결과 미확정", "채널 호출을 시작하려고 기록했지만 결과를 확정하지 못했습니다. 호출 중이거나 호출 전에 중단됐을 수도 있습니다. 고객에게 도달했는지 알 수 없으며, 자동으로 다시 보내지 않습니다."),
    /** 실행 직전 장바구니 회차가 바뀌었거나 비었거나 주문으로 끝나 멈춤 — 장바구니 이탈 시나리오만 */
    SKIPPED_CART_INACTIVE("장바구니 변경으로 미발송", "실행 직전에 장바구니가 바뀌었거나 비었거나 주문으로 이어져 보내지 않았습니다.");

    private final String displayName;
    private final String description;

    public boolean finished() {
        return this != SCHEDULED;
    }

    /**
     * 회원별 발송 빈도 제한이 세는 상태인가 (#230) — 채널 호출을 시작한 예약이다. 결과 미확정({@code OUTCOME_UNKNOWN})도 고객에게 닿았을 수 있어 보수적으로 센다.
     * 명시적 거절 · 미발송 종료 · 예약 중은 세지 않는다. 새 상태를 더하면 여기서 컴파일이 멈춘다 — 셀지 정한다.
     */
    public boolean countsTowardFrequencyCap() {
        return switch (this) {
            case STUB_ACCEPTED, TEST_ACCEPTED, OUTCOME_UNKNOWN -> true;
            case SCHEDULED, SKIPPED_NO_CONSENT, CHANNEL_REJECTED, SKIPPED_CART_INACTIVE -> false;
        };
    }

    /** {@link #countsTowardFrequencyCap()} 가 참인 상태 전부. */
    public static Set<MarketingDeliveryStatus> frequencyCapCounted() {
        EnumSet<MarketingDeliveryStatus> counted = EnumSet.noneOf(MarketingDeliveryStatus.class);
        Arrays.stream(values()).filter(MarketingDeliveryStatus::countsTowardFrequencyCap).forEach(counted::add);
        return counted;
    }
}
