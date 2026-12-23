package com.commercefoundry.domainlayer.migration.adapter.in.admin.presenter;

import com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.response.Cafe24DetailImageTransferRegisteredResponse;
import org.springframework.stereotype.Component;

@Component
public class Cafe24DetailImageTransferPresenter {

    public Cafe24DetailImageTransferRegisteredResponse registered(long jobId) {
        return new Cafe24DetailImageTransferRegisteredResponse(Long.toString(jobId));
    }
}
