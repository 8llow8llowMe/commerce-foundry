package com.commercefoundry.domainlayer.supportquality.application.port.out;

import com.commercefoundry.domainlayer.supportquality.application.model.SupportDailyQualityRebuildPayload;

public interface SupportDailyQualityRebuildPort {

    void rebuild(SupportDailyQualityRebuildPayload payload);
}
