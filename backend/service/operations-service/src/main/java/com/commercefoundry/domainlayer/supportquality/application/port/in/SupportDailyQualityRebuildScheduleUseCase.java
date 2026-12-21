package com.commercefoundry.domainlayer.supportquality.application.port.in;

public interface SupportDailyQualityRebuildScheduleUseCase {

    /** @return 이 주기에 새 작업이 등록됐으면 true */
    boolean registerDue();
}
