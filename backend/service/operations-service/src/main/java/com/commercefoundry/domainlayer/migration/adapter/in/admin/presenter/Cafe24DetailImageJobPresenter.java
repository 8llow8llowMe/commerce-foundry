package com.commercefoundry.domainlayer.migration.adapter.in.admin.presenter;

import com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.response.Cafe24DetailImageApplyJobResponse;
import com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.response.Cafe24DetailImageTransferJobResponse;
import com.commercefoundry.domainlayer.migration.application.info.Cafe24DetailImageApplyJobInfo;
import com.commercefoundry.domainlayer.migration.application.info.Cafe24DetailImageTransferJobInfo;
import org.springframework.stereotype.Component;

@Component
public class Cafe24DetailImageJobPresenter {

    public Cafe24DetailImageTransferJobResponse toResponse(Cafe24DetailImageTransferJobInfo info) {
        return new Cafe24DetailImageTransferJobResponse(Long.toString(info.jobId()), idOf(info.productId()));
    }

    public Cafe24DetailImageApplyJobResponse toResponse(Cafe24DetailImageApplyJobInfo info) {
        return new Cafe24DetailImageApplyJobResponse(Long.toString(info.jobId()), idOf(info.productId()), idOf(info.transferJobId()),
            info.approvedImages(), info.outcome() == null ? null : info.outcome().toMetadata(), info.replacedImages());
    }

    private static String idOf(Long id) {
        return id == null ? null : id.toString();
    }
}
