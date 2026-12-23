package com.commercefoundry.domainlayer.conversation.application.port.out;

import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAutomaticResolutionCounts;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationResolutionEvidence;
import java.time.Instant;
import java.util.List;

public interface ConversationMetricsReadPort {
    /** 최초 고객 메시지의 저장 시각이 [from, to)인 접수 및 이관 집계. asOf는 제외한다. */
    ReceiptQueryResult countReceipts(Instant from, Instant to, Instant asOf);

    /** 최초 종료 전이 시각이 [from, to)인 대화 집계. asOf는 제외한다. */
    TerminalQueryResult countTerminals(Instant from, Instant to, Instant asOf);

    ConversationResolutionEvidence countResolutionEvidence(Instant from, Instant to, Instant asOf);

    /** 최초 종료 전이 시각이 [from, to)이고 {@code latestMatureTerminal} 이하인 대화 수와 그중 고객이 AI 답변으로 해결을 확인한 수. asOf는 제외한다. */
    ConversationAutomaticResolutionCounts countAutomaticResolution(Instant from, Instant to, Instant asOf, Instant latestMatureTerminal);

    List<ResponseSample> findAgentResponseSamples(Instant from, Instant to, Instant asOf, long afterReceiptId, int limit);

    List<ResponseSample> findAiResponseSamples(Instant from, Instant to, Instant asOf, long afterReceiptId, int limit);

    List<RecontactCandidateQueryResult> findRecontactCandidates(Instant from, Instant to, Instant asOf, Instant latestMatureTerminal,
                                                              long windowSeconds, long afterTerminalId, int limit);

    record ResponseSample(long receiptId, Instant receivedAt, Instant replyAt) {
    }

    record RecontactCandidateQueryResult(long terminalId, Long guestSessionId, Instant terminalAt, boolean recontacted) {
    }

    record ReceiptQueryResult(long receivedCount, long handoffRequestedCount) {
    }

    record TerminalQueryResult(long resolvedCount, long closedCount, long unconfirmedAiClosureCandidateCount) {
    }
}
