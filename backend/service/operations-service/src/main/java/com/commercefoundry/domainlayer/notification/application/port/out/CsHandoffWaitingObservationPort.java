package com.commercefoundry.domainlayer.notification.application.port.out;

import com.commercefoundry.domainlayer.notification.domain.model.CsHandoffWaitingPage;

/**
 * support 장기 미수락 상담 관측 한 페이지 (#471 PR-2b, {@code GET /internal/v1/support/handoff-observations}).
 * 원천 장애 · 서킷 열림 · 응답 계약 위반은 모두 예외다 — 빈 페이지나 정상 결과로 바꾸지 않는다. 재시도하지 않는다.
 */
public interface CsHandoffWaitingObservationPort {

    /** @param after 다음 페이지 커서(직전 페이지 마지막 item). 첫 페이지는 {@code null} */
    CsHandoffWaitingPage observe(int minWaitMinutes, int size, CsHandoffWaitingPage.Cursor after);
}
