package com.commercefoundry.domainlayer.member.adapter.in.internal.presenter;

import com.commercefoundry.domainlayer.member.adapter.in.internal.dto.item.MarketingConsentInternalItem;
import com.commercefoundry.domainlayer.member.adapter.in.internal.dto.response.MarketingConsentInternalResponse;
import com.commercefoundry.domainlayer.member.adapter.in.internal.dto.response.MarketingReconfirmTargetsInternalResponse;
import com.commercefoundry.domainlayer.member.application.info.MemberMarketingConsentInfo;
import com.commercefoundry.domainlayer.member.application.info.MarketingReconfirmTargetInfo;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class MarketingConsentInternalPresenter {

    public MarketingConsentInternalResponse toResponse(List<MemberMarketingConsentInfo> members) {
        return new MarketingConsentInternalResponse(members.stream()
            .map(member -> new MarketingConsentInternalItem(String.valueOf(member.memberId()), member.marketingAgreed(), member.nightAgreed())).toList());
    }

    /** 다음 커서는 꽉 찬 쪽에서만 준다 — 덜 찼으면 끝이다. */
    public MarketingReconfirmTargetsInternalResponse toReconfirmTargetsResponse(List<MarketingReconfirmTargetInfo> targets, int size) {
        List<MarketingReconfirmTargetsInternalResponse.Target> members = targets.stream()
            .map(target -> new MarketingReconfirmTargetsInternalResponse.Target(String.valueOf(target.memberId()), target.agreedAt())).toList();
        String next = members.size() == size ? members.getLast().memberId() : null;
        return new MarketingReconfirmTargetsInternalResponse(members, next);
    }
}
