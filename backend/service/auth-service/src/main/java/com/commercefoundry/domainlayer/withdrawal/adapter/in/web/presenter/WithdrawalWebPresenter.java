package com.commercefoundry.domainlayer.withdrawal.adapter.in.web.presenter;

import com.commercefoundry.domainlayer.withdrawal.adapter.in.web.dto.item.WithdrawalBlockerItem;
import com.commercefoundry.domainlayer.withdrawal.adapter.in.web.dto.response.WithdrawalPreviewResponse;
import com.commercefoundry.domainlayer.withdrawal.application.info.WithdrawalPreviewInfo;
import org.springframework.stereotype.Component;

@Component
public class WithdrawalWebPresenter {

    public WithdrawalPreviewResponse toPreviewResponse(WithdrawalPreviewInfo info) {
        return WithdrawalPreviewResponse.builder()
            .withdrawable(info.withdrawable())
            .blockers(info.blockers().stream().map(WithdrawalWebPresenter::toItem).toList())
            .socialProviders(info.socialProviders())
            .build();
    }

    private static WithdrawalBlockerItem toItem(WithdrawalPreviewInfo.Blocker blocker) {
        return WithdrawalBlockerItem.builder().reason(blocker.code().toMetadata()).count(blocker.count()).build();
    }
}
