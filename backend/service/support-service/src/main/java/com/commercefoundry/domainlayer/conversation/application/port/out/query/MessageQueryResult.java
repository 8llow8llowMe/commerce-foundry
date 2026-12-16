package com.commercefoundry.domainlayer.conversation.application.port.out.query;

import com.commercefoundry.domainlayer.conversation.domain.model.Message;
import java.time.Instant;

/** 저장된 메시지와 DB 저장 시각(UTC, 마이크로초). 도메인 {@link Message} 는 시각을 갖지 않아 읽기 결과에만 붙인다. */
public record MessageQueryResult(Message message, Instant createdAt) {

    @Override
    public String toString() {
        return "MessageQueryResult[message=" + message + ", createdAt=" + createdAt + "]";
    }
}
