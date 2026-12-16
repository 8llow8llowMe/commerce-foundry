package com.commercefoundry.domainlayer.aiusage.adapter.in.internal.presenter;

import com.commercefoundry.domainlayer.aiusage.adapter.in.internal.dto.response.SupportFaqDailyFailureResponse;
import com.commercefoundry.domainlayer.aiusage.adapter.in.internal.dto.response.SupportFaqDailyFailureResponse.Day;
import com.commercefoundry.domainlayer.aiusage.application.info.SupportFaqDailyFailureInfo;
import com.commercefoundry.domainlayer.aiusage.domain.model.SupportFaqDailyFailureObservation;
import org.springframework.stereotype.Component;

@Component
public class SupportFaqDailyFailurePresenter {

    public SupportFaqDailyFailureResponse toResponse(SupportFaqDailyFailureInfo info) {
        var days = info.days().stream().map(SupportFaqDailyFailurePresenter::toDay).toList();
        return new SupportFaqDailyFailureResponse(info.from(), info.to(), info.zone().getId(), info.asOf(), days);
    }

    private static Day toDay(SupportFaqDailyFailureObservation day) {
        var counts = day.observation();
        return new Day(day.calledDate(), counts.completedCount(), counts.unusableCount(), counts.failedCount(), counts.timeoutCount(),
            counts.pendingCount(), counts.notSentCount(), counts.abandonedCount());
    }
}
