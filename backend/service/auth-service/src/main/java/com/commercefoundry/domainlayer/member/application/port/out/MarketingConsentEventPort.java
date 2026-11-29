package com.commercefoundry.domainlayer.member.application.port.out;

import com.commercefoundry.domainlayer.member.domain.model.MarketingConsentSource;
import com.commercefoundry.domainlayer.member.domain.model.MemberAgreement;
import java.util.List;

/**
 * 광고성 정보 수신 동의 · 거부 · 철회 처리 이벤트 (#230 C3a). 동의 이력과 같은 트랜잭션에서 outbox 에 남긴다 — 이력이 롤백되면 이벤트도 남지 않는다.
 * 받는 쪽(operations)이 법정 처리 결과 통지를 보낸다(#230 C3b).
 */
public interface MarketingConsentEventPort {

    /**
     * 이력 행 가운데 마케팅 · 야간 행마다 한 건을 남긴다. 다른 유형(이용약관 · 개인정보) 행은 거른다. 행이 없으면 아무것도 하지 않는다.
     * 연락처는 싣지 않는다 — 받는 쪽이 발송 직전에 읽는다.
     */
    void changed(List<MemberAgreement> rows, MarketingConsentSource source);
}
