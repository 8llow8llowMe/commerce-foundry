package com.commercefoundry.domainlayer.knowledge.application.port.in;

import com.commercefoundry.domainlayer.knowledge.adapter.in.web.dto.response.KnowledgeFaqResponses;
import com.commercefoundry.domainlayer.knowledge.application.model.KnowledgeFaqQuery;
import com.commercefoundry.persistence.dto.PageResponse;

/** 고객(비로그인 포함)이 보는 게시 FAQ 목록. AI·원격 호출 없이 DB 만 읽는다. */
public interface KnowledgeFaqUseCase {

    PageResponse<KnowledgeFaqResponses.Faq> list(KnowledgeFaqQuery query);
}
