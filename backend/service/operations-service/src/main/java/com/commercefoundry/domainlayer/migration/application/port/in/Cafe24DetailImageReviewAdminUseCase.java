package com.commercefoundry.domainlayer.migration.application.port.in;

import com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.response.Cafe24DetailImageReviewResponse;

public interface Cafe24DetailImageReviewAdminUseCase {

    Cafe24DetailImageReviewResponse issueViews(long transferJobId, long actorMemberId);
}
