package com.commercefoundry.domainlayer.display.application.port.in;

import com.commercefoundry.domainlayer.display.adapter.in.web.dto.response.DisplayMainResponse;

public interface DisplayWebUseCase {

    /** 지금 보이는 섹션과 아이템 — 고객에게 보이지 않거나 명시한 통화로 팔지 않는 상품은 빠진다. */
    DisplayMainResponse getMain(String currency);
}
