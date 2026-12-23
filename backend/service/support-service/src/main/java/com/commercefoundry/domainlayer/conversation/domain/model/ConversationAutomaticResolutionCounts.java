package com.commercefoundry.domainlayer.conversation.domain.model;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * AI 자동 해결 관측 결과 (#1783). 분모는 관측 창이 끝난 최초 종료 대화 전체(운영자 처리 · 종료 · 비회원 · 근거 미확인 포함), 분자는 그중 고객이
 * 마지막 공개 AI 답변으로 해결됐다고 확인했고 상담원 메시지가 없는 대화 수다.
 */
public record ConversationAutomaticResolutionCounts(long maturedTerminalCount, long confirmedResolutionCount) {

    public ConversationAutomaticResolutionCounts {
        if (confirmedResolutionCount < 0 || confirmedResolutionCount > maturedTerminalCount) {
            throw new IllegalArgumentException("Invalid automatic resolution counts");
        }
    }

    /** 0~1, 소수 넷째 자리 반올림(HALF_UP). 분모가 0이면 {@code null} 이고 양수 분모의 분자 0은 계산된 0이다. */
    public BigDecimal rate() {
        return maturedTerminalCount == 0 ? null
            : BigDecimal.valueOf(confirmedResolutionCount).divide(BigDecimal.valueOf(maturedTerminalCount), 4, RoundingMode.HALF_UP);
    }
}
