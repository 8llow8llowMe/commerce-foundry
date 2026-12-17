package com.commercefoundry.domainlayer.pagedocument.application.port.in;

import com.commercefoundry.domainlayer.pagedocument.adapter.in.web.dto.response.PageImageWebResponse;

public interface PageImageWebUseCase {
    /** 현재 게시본이 참조하는 이미지. 돌려준 응답은 동시 읽기 자리를 쥔 임대라 호출자가 바이트를 다 쓴 뒤 닫는다. */
    PageImageWebResponse getPublishedImage(String slug, String assetId);
}
