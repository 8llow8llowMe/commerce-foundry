package com.commercefoundry.domainlayer.conversation.application.info;

import com.commercefoundry.domainlayer.conversation.application.model.CsMessageFeedbackImprovementCursor;
import java.util.List;

/** 어드민 개선 목록 한 페이지(#472). 마지막 페이지와 빈 페이지의 {@code nextCursor} 는 null 이다. */
public record CsMessageFeedbackAdminPageInfo(List<CsMessageFeedbackAdminItemInfo> items, CsMessageFeedbackImprovementCursor nextCursor) {

    public CsMessageFeedbackAdminPageInfo {
        items = List.copyOf(items);
    }

    @Override
    public String toString() {
        return "CsMessageFeedbackAdminPageInfo[count=" + items.size() + ", hasNext=" + (nextCursor != null) + "]";
    }
}
