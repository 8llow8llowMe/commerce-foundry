package com.commercefoundry.domainlayer.conversation.domain.model;

import com.commercefoundry.common.dto.metadata.CodeNameDescribable;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** 보존 보류를 푼 사유(#470). 자유 입력을 받지 않는다. */
@Getter
@RequiredArgsConstructor
public enum ConversationRetentionHoldReleaseReason implements CodeNameDescribable {
    REASON_ENDED("보류 사유 종료", "분쟁 · 요청 · 조사가 끝나 더 남길 까닭이 없습니다."),
    PLACED_BY_MISTAKE("잘못 등록", "보류할 대화가 아니거나 사유를 잘못 골랐습니다.");

    private final String displayName;
    private final String description;
}
