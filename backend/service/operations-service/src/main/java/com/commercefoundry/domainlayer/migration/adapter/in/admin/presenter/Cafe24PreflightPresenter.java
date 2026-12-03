package com.commercefoundry.domainlayer.migration.adapter.in.admin.presenter;

import com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.response.Cafe24PreflightRegisteredResponse;
import org.springframework.stereotype.Component;

@Component
public class Cafe24PreflightPresenter {

    public Cafe24PreflightRegisteredResponse registered(long jobId) {
        return new Cafe24PreflightRegisteredResponse(Long.toString(jobId));
    }
}
