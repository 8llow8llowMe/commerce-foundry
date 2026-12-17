package com.commercefoundry.domainlayer.conversation.domain.model;

import java.util.Optional;

/**
 * 재문의 관측 결과 (#472). 분모는 관측 창 전체에서 소유자를 식별할 수 있었던 최초 종료 대화 수, 분자는 그중 창 안에 같은 소유자의 새 접수가 있었던 수다.
 * {@code excludedGuestTerminalCount} 는 관측이 끝난 최초 종료 중 비회원 세션이 창 끝 전에 만료 · 폐기됐거나 세션 기록이 없어 분모에서 뺀 수다 —
 * 분모 · 분자 밖의 표본 범위 표시이고, 비회원 세션 수명이 발급 후 7일이라 N ≥ 7 이면 비회원 종료는 모두 여기로 간다.
 * 조건을 만족하는 원 대화가 없으면 셋 다 0이다.
 */
public record ConversationRecontactCounts(long eligibleTerminalCount, long recontactedCount, long excludedGuestTerminalCount) {

    public ConversationRecontactCounts {
        if (excludedGuestTerminalCount < 0) {
            throw new IllegalArgumentException("Invalid excluded guest terminal count");
        }
    }

    /** 분모가 0이면 비어 있다. 양수 분모의 분자 0은 계산된 0이다. 건수가 비율을 만들 수 없으면 {@link IllegalArgumentException} 이다. */
    public Optional<ConversationRecontactRate> recontactRate() {
        return ConversationRecontactRate.fromCounts(recontactedCount, eligibleTerminalCount);
    }
}
