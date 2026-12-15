package com.commercefoundry.domainlayer.campaign.application.port.out;

/** 장바구니 이탈 예약의 회차가 지금도 유효한지 order-service 에 묻는다 (#230). DB 트랜잭션 밖에서 부른다. */
public interface CartAbandonmentEligibilityQueryPort {

    /**
     * @param expectedGeneration 예약 {@code subjectKey} 의 회차 UUID
     * @return 조회 시점에 커밋된 회원 회차가 같고, 장바구니가 남아 있으며, 주문으로 끝나지 않았으면 true
     * @throws com.commercefoundry.domainlayer.campaign.application.exception.CampaignException {@code CAMPAIGN_002} 확인하지 못했다
     */
    boolean isActive(long memberId, String expectedGeneration);
}
