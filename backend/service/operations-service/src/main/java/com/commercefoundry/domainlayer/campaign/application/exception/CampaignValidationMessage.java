package com.commercefoundry.domainlayer.campaign.application.exception;

public final class CampaignValidationMessage {
    public static final String MEMBERS_REQUIRED = "CAMPAIGN_101:memberIds 는 한 개 이상 필요합니다.";
    public static final String MEMBERS_LIMIT = "CAMPAIGN_102:memberIds 는 중복을 포함해 최대 100개입니다.";
    public static final String MEMBER_POSITIVE = "CAMPAIGN_103:memberId 는 null 이 아닌 양수여야 합니다.";
    public static final String NAME = "CAMPAIGN_104:캠페인 이름은 제어문자가 없는 1~100자여야 합니다.";
    public static final String SCENARIO = "CAMPAIGN_105:시나리오는 필수입니다.";
    public static final String MESSAGE_SUBJECT = "CAMPAIGN_106:메시지 제목은 제어문자가 없는 1~200자여야 합니다.";
    public static final String MESSAGE_BODY = "CAMPAIGN_107:메시지 본문은 1~2000자이며 줄바꿈 외 제어문자를 포함할 수 없습니다.";
    public static final String EXPECTED_VERSION = "CAMPAIGN_108:조회한 캠페인 버전(0 이상)이 필요합니다.";
    public static final String PAGE = "CAMPAIGN_109:page 는 0~1000000 이어야 합니다.";
    public static final String SIZE = "CAMPAIGN_110:size 는 1 이상 100 이하여야 합니다.";

    private CampaignValidationMessage() {
    }
}
