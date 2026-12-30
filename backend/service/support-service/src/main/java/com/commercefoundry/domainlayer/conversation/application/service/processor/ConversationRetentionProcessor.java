package com.commercefoundry.domainlayer.conversation.application.service.processor;

import com.commercefoundry.domainlayer.conversation.application.info.ConversationRetentionBatchInfo;
import com.commercefoundry.domainlayer.conversation.application.info.ConversationRetentionBatchInfo.Counts;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationRetentionStorePort;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionClass;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionCutoffs;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionSubject;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 상담 본문 보존 정리 한 묶음(#470). 후보 조회는 잠그기 전의 값이므로, 지우기 전에 잠근 행에서 상태 · 종료 시각 · 구분을 모두 다시 판정한다. */
@Component
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class ConversationRetentionProcessor {
    private final ConversationRetentionStorePort store;

    public ConversationRetentionBatchInfo preview(ConversationRetentionCutoffs cutoffs, long afterConversationId, int limit) {
        List<Long> candidates = store.findCandidateIds(cutoffs, afterConversationId, limit);
        List<ConversationRetentionSubject> subjects = store.findSubjects(candidates);
        var expired = expired(subjects, cutoffs);
        long messages = expired.values().stream().flatMap(List::stream).mapToLong(ConversationRetentionSubject::remainingMessages).sum();
        return batch(candidates, afterConversationId, limit, subjects, expired, messages);
    }

    public ConversationRetentionBatchInfo erase(ConversationRetentionCutoffs cutoffs, long afterConversationId, int limit, Instant erasedAt) {
        List<Long> candidates = store.findCandidateIds(cutoffs, afterConversationId, limit);
        List<ConversationRetentionSubject> subjects = store.lockSubjects(candidates);
        var expired = expired(subjects, cutoffs);
        Map<ConversationLocale, List<Long>> idsByLocale = expired.values().stream().flatMap(List::stream).collect(Collectors.groupingBy(
            ConversationRetentionSubject::locale, () -> new EnumMap<>(ConversationLocale.class),
            Collectors.mapping(ConversationRetentionSubject::conversationId, Collectors.toList())));
        long messages = 0;
        // 언어마다 한 문장이다 — 대화 수만큼 돌지 않는다
        for (var entry : idsByLocale.entrySet()) {
            messages += store.eraseContents(entry.getValue(), entry.getKey(), erasedAt);
        }
        return batch(candidates, afterConversationId, limit, subjects, expired, messages);
    }

    public long countUndated() {
        return store.countUndated();
    }

    private Map<ConversationRetentionClass, List<ConversationRetentionSubject>> expired(List<ConversationRetentionSubject> subjects,
                                                                                        ConversationRetentionCutoffs cutoffs) {
        List<Long> undecided = subjects.stream().filter(subject -> needsContents(subject, cutoffs)).map(ConversationRetentionSubject::conversationId).toList();
        Map<Long, List<String>> contents = store.findCustomerContents(undecided);
        Map<ConversationRetentionClass, List<ConversationRetentionSubject>> expired = new EnumMap<>(ConversationRetentionClass.class);
        for (ConversationRetentionSubject subject : subjects) {
            if (!erasable(subject)) {
                continue;
            }
            // 3년이 지났으면 어느 구분이든 만료라 본문을 읽지 않고 가장 긴 구분으로 센다
            var retentionClass = cutoffs.expired(ConversationRetentionClass.DISPUTE_RECORD, subject.lastEndedAt())
                ? ConversationRetentionClass.DISPUTE_RECORD : subject.retentionClass(allRoutine(contents.get(subject.conversationId())));
            if (cutoffs.expired(retentionClass, subject.lastEndedAt())) {
                expired.computeIfAbsent(retentionClass, ignored -> new ArrayList<>()).add(subject);
            }
        }
        return expired;
    }

    /** 본문이 단순 문의일 때만 만료가 되는 대화. 그 밖에는 본문을 읽어도 결과가 같다. */
    private static boolean needsContents(ConversationRetentionSubject subject, ConversationRetentionCutoffs cutoffs) {
        return erasable(subject) && !cutoffs.expired(ConversationRetentionClass.DISPUTE_RECORD, subject.lastEndedAt())
            && cutoffs.expired(subject.retentionClass(true), subject.lastEndedAt());
    }

    private static boolean erasable(ConversationRetentionSubject subject) {
        return subject.ended() && subject.remainingMessages() > 0;
    }

    /** 고객 메시지가 없으면 무엇을 물었는지 확인할 수 없어 단순 문의로 보지 않는다. */
    private static boolean allRoutine(List<String> customerContents) {
        return customerContents != null && !customerContents.isEmpty() && customerContents.stream().allMatch(RetentionInquiry::isRoutine);
    }

    private static ConversationRetentionBatchInfo batch(List<Long> candidates, long afterConversationId, int limit, List<ConversationRetentionSubject> subjects,
                                                        Map<ConversationRetentionClass, List<ConversationRetentionSubject>> expired, long messages) {
        int disputeRecords = expired.getOrDefault(ConversationRetentionClass.DISPUTE_RECORD, List.of()).size();
        int memberInquiries = expired.getOrDefault(ConversationRetentionClass.MEMBER_INQUIRY, List.of()).size();
        int guestInquiries = expired.getOrDefault(ConversationRetentionClass.GUEST_INQUIRY, List.of()).size();
        // 후보를 고른 뒤 다른 실행이 먼저 지운 대화는 어느 쪽에도 세지 않는다
        int remaining = (int) subjects.stream().filter(subject -> subject.remainingMessages() > 0).count();
        var counts = new Counts(messages, disputeRecords, memberInquiries, guestInquiries,
            remaining - disputeRecords - memberInquiries - guestInquiries, candidates.size() - subjects.size());
        return new ConversationRetentionBatchInfo(candidates.isEmpty() ? afterConversationId : candidates.getLast(), candidates.size() == limit, counts);
    }
}
