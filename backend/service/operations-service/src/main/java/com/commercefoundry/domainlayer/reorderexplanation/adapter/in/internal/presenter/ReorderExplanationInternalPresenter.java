package com.commercefoundry.domainlayer.reorderexplanation.adapter.in.internal.presenter;

import com.commercefoundry.domainlayer.reorderexplanation.adapter.in.internal.dto.response.ReorderExplanationRegistrationResponse;
import org.springframework.stereotype.Component;

@Component
public class ReorderExplanationInternalPresenter {

    public ReorderExplanationRegistrationResponse registration(long jobId) {
        return new ReorderExplanationRegistrationResponse(Long.toString(jobId));
    }
}
