package com.commercefoundry.domainlayer.conversation.application.info;

import com.commercefoundry.domainlayer.conversation.application.model.CsMessageFeedbackImprovementCursor;
import java.util.List;

/** 개선 목록 한 페이지. 마지막 페이지와 빈 페이지의 {@code nextCursor} 는 null 이다. 다음 페이지도 같은 기간으로 요청한다. */
public record CsMessageFeedbackImprovementPageInfo(List<CsMessageFeedbackImprovementInfo> items, CsMessageFeedbackImprovementCursor nextCursor) {

    public CsMessageFeedbackImprovementPageInfo {
        items = List.copyOf(items);
    }

    public boolean hasNext() {
        return nextCursor != null;
    }

    @Override
    public String toString() {
        return "CsMessageFeedbackImprovementPageInfo[count=" + items.size() + ", hasNext=" + hasNext() + "]";
    }
}
