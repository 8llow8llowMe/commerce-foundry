package com.commercefoundry.domainlayer.member.application.port.in;

import com.commercefoundry.domainlayer.member.adapter.in.internal.dto.response.MarketingConsentInternalResponse;
import com.commercefoundry.domainlayer.member.adapter.in.internal.dto.response.MarketingReconfirmTargetsInternalResponse;
import java.util.List;

public interface MarketingConsentInternalUseCase {

    MarketingConsentInternalResponse query(List<Long> memberIds);

    /** 수신 동의 재확인 대상 (#230 C2) — 회원 아이디 오름차순, {@code afterMemberId} 다음부터 {@code size} 명. */
    MarketingReconfirmTargetsInternalResponse reconfirmTargets(long afterMemberId, int size);
}
