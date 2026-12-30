package com.commercefoundry.domainlayer.migration.adapter.in.admin.presenter;

import com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.response.Cafe24DetailImageReviewResponse;
import com.commercefoundry.domainlayer.migration.application.info.Cafe24DetailImageReviewInfo;
import org.springframework.stereotype.Component;

@Component
public class Cafe24DetailImageReviewPresenter {

    public Cafe24DetailImageReviewResponse present(Cafe24DetailImageReviewInfo info) {
        return new Cafe24DetailImageReviewResponse(Long.toString(info.transferJobId()), info.expiresAt(), info.images().stream()
            .map(image -> new Cafe24DetailImageReviewResponse.Image(image.sourceSha256(), image.contentType(), image.url())).toList());
    }
}
