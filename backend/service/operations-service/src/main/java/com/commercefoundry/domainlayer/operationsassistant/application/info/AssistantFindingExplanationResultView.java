package com.commercefoundry.domainlayer.operationsassistant.application.info;

import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingOpenSnapshot;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;

/**
 * 요청자에게 확인된 탐지 결과 설명 한 건.
 *
 * @param retryScheduledAt {@link Status#RETRY_WAITING} 일 때만 있다
 * @param failureNotice {@link Status#FAILED} 일 때만 있는 운영자 안내
 * @param explanation 완료했고 저장 결과를 확인한 때만 있다
 * @param notices 설명과 함께 보여 줄 고정 안내. 설명이 없으면 비어 있다
 */
public record AssistantFindingExplanationResultView(AssistantFindingType type, Status status, Instant retryScheduledAt, String failureNotice,
                                                    Explanation explanation, List<String> notices) {

    /** 모델이 고르는 문장 수 상한. 확인이 필요한 건이 있으면 적어도 하나를 고른다. */
    public static final int MAX_SELECTED_SENTENCES = 3;

    public AssistantFindingExplanationResultView {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(status, "status");
        notices = List.copyOf(notices);
    }

    /**
     * 작업 결과로 저장하는 값(v1). 문장은 모두 서버가 만든 것이고, 기준값이 나중에 바뀔 수 있어 문장째 저장한다.
     * 생성자가 칸 사이의 규칙을 지키므로 저장 결과를 다시 읽을 때도 같은 검사를 거친다.
     *
     * @param countedAt 저장된 건수를 읽기 시작한 시각 — 탐지를 실행한 시각이 아니다
     * @param snapshot 건수와 그 건수를 남긴 스캔이 끝까지 갔는지
     * @param sentences 건수 · 기준 문장이 언제나 앞이고, 이어서 모델이 고른 문장이 고른 순서대로 온다. 저장된 결과가 없으면 앞의 둘뿐이다
     */
    public record Explanation(AssistantFindingType type, Instant countedAt, AssistantFindingOpenSnapshot snapshot, List<Sentence> sentences) {

        public Explanation {
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(countedAt, "countedAt");
            Objects.requireNonNull(snapshot, "snapshot");
            sentences = List.copyOf(sentences);
            require(sentences.size() >= 2 && sentences.get(0).code() == SentenceCode.COUNT && sentences.get(1).code() == SentenceCode.RULE);
            int selected = sentences.size() - 2;
            require(snapshot.counts().total() == 0 ? selected == 0 : selected >= 1 && selected <= MAX_SELECTED_SENTENCES);
            var codes = EnumSet.noneOf(SentenceCode.class);
            for (Sentence sentence : sentences) {
                require(codes.add(sentence.code()));
            }
        }

        private static void require(boolean consistent) {
            if (!consistent) {
                throw new IllegalArgumentException("탐지 결과 설명의 칸이 서로 맞지 않습니다.");
            }
        }
    }

    public record Sentence(SentenceCode code, String text) {

        public Sentence {
            Objects.requireNonNull(code, "code");
            if (text == null || text.isBlank()) {
                throw new IllegalArgumentException("설명 문장이 비어 있습니다.");
            }
        }
    }

    /** 앞의 둘은 언제나 보여 주고, 나머지는 모델이 보여 줄 것을 고른다. */
    public enum SentenceCode {
        COUNT, RULE, SEVERITY, WINDOW, UNIT, ALERT, NEXT
    }

    public enum Status {
        QUEUED, RUNNING, RETRY_WAITING, SUCCEEDED, FAILED, CANCELLED, LEASE_EXPIRED
    }
}
