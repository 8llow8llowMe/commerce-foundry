package com.commercefoundry.domainlayer.conversation.application.service.processor;

import java.util.function.Predicate;
import org.springframework.stereotype.Component;

/** 운영자가 승인한 게시 본문을 그대로 흘린다(#222). 모델을 부르지 않고 일부러 늦추지도 않는다. */
@Component
public class PublishedFaqAnswerSource implements AnswerTextSource {

    @Override
    public void stream(String evidence, Predicate<String> sink) {
        // 줄바꿈으로 마지막 문장까지 끝맺어 본문 전체의 검사가 끝난 뒤에 첫 문장이 나가게 한다. 끝의 공백은 문장이 되지 않는다
        sink.test(evidence + "\n");
    }
}
