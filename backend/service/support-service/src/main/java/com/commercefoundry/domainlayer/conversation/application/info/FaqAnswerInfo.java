package com.commercefoundry.domainlayer.conversation.application.info;

import com.commercefoundry.domainlayer.conversation.domain.model.Message;

public record FaqAnswerInfo(long id, long seq, long sourceCustomerMessageId, String content, long documentId, int revisionNumber) {

    public static FaqAnswerInfo from(Message stored) {
        return new FaqAnswerInfo(stored.id(), stored.seq(), stored.sourceCustomerMessageId(), stored.content(),
            stored.knowledgeDocumentId(), stored.knowledgeRevisionNumber());
    }

    @Override
    public String toString() {
        return "FaqAnswerInfo[id=" + id + ", seq=" + seq + "]";
    }
}
