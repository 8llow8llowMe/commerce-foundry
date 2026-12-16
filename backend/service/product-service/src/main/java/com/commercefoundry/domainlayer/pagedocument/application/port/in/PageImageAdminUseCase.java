package com.commercefoundry.domainlayer.pagedocument.application.port.in;

import com.commercefoundry.domainlayer.pagedocument.adapter.in.admin.dto.response.PageImageAdminResponse;

public interface PageImageAdminUseCase {
    PageImageAdminResponse.UploadTicket issue(long pageId, long actorId, String contentType, long contentLength);

    PageImageAdminResponse.Confirmed confirm(long pageId, long actorId, String uploadKey);

    PageImageAdminResponse.Preview preview(long pageId, String assetId);
}
