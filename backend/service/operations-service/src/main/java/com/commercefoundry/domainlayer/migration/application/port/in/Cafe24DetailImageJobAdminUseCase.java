package com.commercefoundry.domainlayer.migration.application.port.in;

import com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.response.Cafe24DetailImageApplyJobResponse;
import com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.response.Cafe24DetailImageTransferJobResponse;

public interface Cafe24DetailImageJobAdminUseCase {

    Cafe24DetailImageTransferJobResponse getTransferJob(long transferJobId, long adminMemberId);

    Cafe24DetailImageApplyJobResponse getApplyJob(long applyJobId, long adminMemberId);
}
