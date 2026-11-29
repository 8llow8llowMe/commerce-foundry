package com.commercefoundry.domainlayer.campaign.adapter.in.event.dto;

import java.time.Instant;

/**
 * 마케팅 시나리오 트리거 이벤트의 페이로드 (#230 PR-C1) — 토픽 {@code <ns>.<생산 서비스>.marketing-trigger}, 키는 회원 아이디.
 * 생산은 order(장바구니 이탈 #839) · product(재입고 #229) 가 outbox 로 한다 — 이 PR 은 계약과 소비만 둔다.
 *
 * <p><b>이름 · 연락처 · 이메일 · 주소 · 상품명 · 금액을 싣지 않는다</b> — 아이디 · 시나리오 · 대상 키 · 시각만 둔다. 필드는 추가만 하고, 삭제 · 의미 변경은
 * {@code schemaVersion+1} 이다({@code coding-conventions.md} §12).
 *
 * @param scenario 시나리오 이름 — {@code MarketingScenario}
 * @param memberId 받는 회원 아이디 (문자열 — JS 정밀도)
 * <p>이벤트 아이디는 페이로드에 두지 않는다 — 공통 봉투의 {@code eventId} 로 재전송 · DLT 를 대조한다.
 *
 * @param subjectKey 시나리오 안의 대상 키({@code [A-Za-z0-9:_-]{1,100}}). 같은 시나리오 · 회원 · 대상은 영구히 한 번만 예약된다 — 반복 가능한 시나리오는
 *     회차를 넣는다(예: 재입고 {@code sku:42:r3})
 * @param occurredAt 생산 서비스에서 판정한 시각
 */
public record MarketingTriggerMessage(String scenario, String memberId, String subjectKey, Instant occurredAt) {

    public static final String EVENT_TYPE = "marketing-trigger";
    public static final String PRODUCER_ORDER = "order";
    public static final String PRODUCER_PRODUCT = "product";
    public static final int SCHEMA_VERSION = 1;
}
