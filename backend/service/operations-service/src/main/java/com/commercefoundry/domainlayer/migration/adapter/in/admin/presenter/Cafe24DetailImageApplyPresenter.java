package com.commercefoundry.domainlayer.migration.adapter.in.admin.presenter;

import com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.response.Cafe24DetailImageApplyRegisteredResponse;
import org.springframework.stereotype.Component;

@Component
public class Cafe24DetailImageApplyPresenter {

    public Cafe24DetailImageApplyRegisteredResponse registered(long jobId) {
        return new Cafe24DetailImageApplyRegisteredResponse(Long.toString(jobId));
    }
}
