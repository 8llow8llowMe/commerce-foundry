package com.commercefoundry.domainlayer.knowledge.application.service;

import com.commercefoundry.domainlayer.knowledge.adapter.in.web.dto.response.KnowledgeFaqResponses;
import com.commercefoundry.domainlayer.knowledge.adapter.in.web.presenter.KnowledgeFaqWebPresenter;
import com.commercefoundry.domainlayer.knowledge.application.model.KnowledgeFaqQuery;
import com.commercefoundry.domainlayer.knowledge.application.port.in.KnowledgeFaqUseCase;
import com.commercefoundry.domainlayer.knowledge.application.service.processor.KnowledgeProcessor;
import com.commercefoundry.persistence.dto.PageResponse;
import java.time.Clock;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** 요청당 한 번 읽은 시각을 게시 유효기간 기준으로 넘긴다. 트랜잭션은 Processor 가 연다. */
@Service
@RequiredArgsConstructor
public class KnowledgeFaqFacade implements KnowledgeFaqUseCase {

    private final KnowledgeProcessor processor;
    private final KnowledgeFaqWebPresenter presenter;
    private final Clock clock;

    @Override
    public PageResponse<KnowledgeFaqResponses.Faq> list(KnowledgeFaqQuery query) {
        return presenter.toPage(processor.listPublishedFaqs(
            query.locale(), query.category(), query.keyword(), query.page(), query.size(), clock.instant()));
    }
}
