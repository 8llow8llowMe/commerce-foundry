package com.commercefoundry.domainlayer.conversation.domain.model;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

/**
 * 대화 하나를 보존 정리에서 빼는 보류 한 번(#470). 풀면 같은 보류에 해제 기록을 한 번만 채우고, 다시 걸면 새 보류다.
 *
 * @param release 해제 기록. 아직 걸려 있으면 null
 * @param version 저장 전이면 null
 */
public record ConversationRetentionHold(long id, long conversationId, ConversationRetentionHoldReason reason, long placedByMemberId, Instant placedAt,
                                        Release release, Long version) {
    public ConversationRetentionHold {
        Objects.requireNonNull(reason);
        Objects.requireNonNull(placedAt);
        if (id <= 0 || conversationId <= 0 || placedByMemberId <= 0) {
            throw new IllegalArgumentException("Invalid conversation retention hold identity");
        }
        if (release != null && release.releasedAt().isBefore(placedAt)) {
            throw new IllegalArgumentException("Conversation retention hold released before it was placed");
        }
    }

    public record Release(ConversationRetentionHoldReleaseReason reason, long releasedByMemberId, Instant releasedAt) {
        public Release {
            Objects.requireNonNull(reason);
            Objects.requireNonNull(releasedAt);
            if (releasedByMemberId <= 0) {
                throw new IllegalArgumentException("Invalid conversation retention hold release actor");
            }
        }
    }

    /** 시각은 저장 칸과 같은 마이크로초로 자른다 — 건 직후의 응답과 다시 읽은 응답이 같다. */
    public static ConversationRetentionHold place(long id, long conversationId, ConversationRetentionHoldReason reason, long actorMemberId, Instant now) {
        return new ConversationRetentionHold(id, conversationId, reason, actorMemberId, now.truncatedTo(ChronoUnit.MICROS), null, null);
    }

    public boolean active() {
        return release == null;
    }

    /** 인스턴스마다 시계가 달라 해제 시각이 건 시각보다 앞서면 건 시각으로 올린다. 이미 푼 보류의 기록은 덮지 않는다. */
    public ConversationRetentionHold release(ConversationRetentionHoldReleaseReason releaseReason, long actorMemberId, Instant now) {
        if (!active()) {
            throw new IllegalStateException("Conversation retention hold is already released");
        }
        Instant releasedAt = now.truncatedTo(ChronoUnit.MICROS);
        return new ConversationRetentionHold(id, conversationId, reason, placedByMemberId, placedAt,
            new Release(releaseReason, actorMemberId, releasedAt.isBefore(placedAt) ? placedAt : releasedAt), version);
    }
}
