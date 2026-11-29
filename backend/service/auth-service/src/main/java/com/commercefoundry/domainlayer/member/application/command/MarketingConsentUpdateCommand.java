package com.commercefoundry.domainlayer.member.application.command;

/**
 * 광고성 정보 수신 동의 저장 (#230 C2). 화면에 보이는 두 값을 그대로 보낸다(PUT).
 *
 * @param marketing 마케팅 정보 수신
 * @param night 야간 광고성 정보 수신 — {@code marketing} 이 false 면 true 일 수 없다
 */
public record MarketingConsentUpdateCommand(boolean marketing, boolean night) {
}
