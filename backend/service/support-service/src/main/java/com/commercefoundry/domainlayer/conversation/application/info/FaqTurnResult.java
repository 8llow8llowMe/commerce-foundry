package com.commercefoundry.domainlayer.conversation.application.info;

public record FaqTurnResult(FaqAnswerInfo answer, String notice) {

    public static final FaqTurnResult NONE = new FaqTurnResult(null, null);
}
