package com.commercefoundry.domainlayer.knowledge.adapter.in.web.presenter;

import com.commercefoundry.domainlayer.knowledge.adapter.in.web.dto.response.KnowledgeFaqResponses;
import com.commercefoundry.domainlayer.knowledge.application.info.KnowledgeFaqInfo;
import com.commercefoundry.persistence.dto.PageResponse;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Component;

@Component
public class KnowledgeFaqWebPresenter {

    public PageResponse<KnowledgeFaqResponses.Faq> toPage(Page<KnowledgeFaqInfo> infos) {
        return PageResponse.of(infos.map(info -> new KnowledgeFaqResponses.Faq(
            Long.toString(info.documentId()), info.revisionNumber(), info.category().toMetadata(), info.question(), info.answer())));
    }
}
