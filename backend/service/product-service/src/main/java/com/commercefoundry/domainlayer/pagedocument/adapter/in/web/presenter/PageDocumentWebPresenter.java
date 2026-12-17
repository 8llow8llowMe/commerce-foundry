package com.commercefoundry.domainlayer.pagedocument.adapter.in.web.presenter;

import com.commercefoundry.domainlayer.pagedocument.adapter.in.web.dto.response.PageDocumentWebResponse;
import com.commercefoundry.domainlayer.pagedocument.adapter.in.web.dto.response.PageImageWebResponse;
import com.commercefoundry.domainlayer.pagedocument.application.info.PageImageInfo;
import org.springframework.stereotype.Component;

@Component
public class PageDocumentWebPresenter {
    public PageDocumentWebResponse toResponse(String documentJson) {
        return new PageDocumentWebResponse(documentJson);
    }

    /** 동시 읽기 자리는 응답이 닫을 때 돌려준다. */
    public PageImageWebResponse toResponse(PageImageInfo.Preview info) {
        return new PageImageWebResponse(info.contentType(), info.bytes(), info::close);
    }
}
