package com.commercefoundry.domainlayer.pagedocument.adapter.in.admin.presenter;

import com.commercefoundry.domainlayer.pagedocument.adapter.in.admin.dto.response.PageImageAdminResponse;
import com.commercefoundry.domainlayer.pagedocument.application.info.PageImageInfo;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageImageAsset;
import org.springframework.stereotype.Component;

@Component
public class PageImageAdminPresenter {
    public PageImageAdminResponse.UploadTicket toResponse(PageImageInfo.Ticket info) {
        return new PageImageAdminResponse.UploadTicket(info.uploadKey(), info.uploadUrl(), info.method(), info.headers(), info.expiresAt());
    }

    /** 객체 키 · 업로드 키 · 확정자는 응답에 싣지 않는다. */
    public PageImageAdminResponse.Confirmed toResponse(PageImageAsset asset) {
        return new PageImageAdminResponse.Confirmed(asset.assetId().toString(), asset.format().contentType(), asset.contentLength());
    }

    /** 동시 읽기 자리는 응답이 닫을 때 돌려준다. */
    public PageImageAdminResponse.Preview toResponse(PageImageInfo.Preview info) {
        return new PageImageAdminResponse.Preview(info.contentType(), info.bytes(), info::close);
    }
}
