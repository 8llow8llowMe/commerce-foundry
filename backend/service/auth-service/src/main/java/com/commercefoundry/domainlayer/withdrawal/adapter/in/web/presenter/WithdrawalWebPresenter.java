package com.commercefoundry.domainlayer.withdrawal.adapter.in.web.presenter;

import com.commercefoundry.domainlayer.withdrawal.adapter.in.web.dto.item.WithdrawalBlockerItem;
import com.commercefoundry.domainlayer.withdrawal.adapter.in.web.dto.response.WithdrawalPreviewResponse;
import com.commercefoundry.domainlayer.withdrawal.adapter.in.web.dto.response.WithdrawalResponse;
import com.commercefoundry.domainlayer.withdrawal.application.info.WithdrawalPreviewInfo;
import java.time.Instant;
import org.springframework.stereotype.Component;

@Component
public class WithdrawalWebPresenter {

    public WithdrawalPreviewResponse toPreviewResponse(WithdrawalPreviewInfo info, boolean enabled) {
        return WithdrawalPreviewResponse.builder()
            .enabled(enabled)
            .withdrawable(info.withdrawable())
            .blockers(info.blockers().stream().map(WithdrawalWebPresenter::toItem).toList())
            .socialProviders(info.socialProviders())
            .build();
    }

    public WithdrawalResponse toResponse(Instant withdrawnAt) {
        return new WithdrawalResponse(withdrawnAt);
    }

    private static WithdrawalBlockerItem toItem(WithdrawalPreviewInfo.Blocker blocker) {
        return WithdrawalBlockerItem.builder().reason(blocker.code().toMetadata()).count(blocker.count()).build();
    }
}
