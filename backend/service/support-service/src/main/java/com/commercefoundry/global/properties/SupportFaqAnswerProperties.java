package com.commercefoundry.global.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 게시 FAQ 자동 답변 턴 정책 (#471). 비밀이 아니다.
 *
 * @param decisionFailureHandoff FAQ 판정 AI 호출이 예외(타임아웃 · 공급자 오류 · 응답 형식 오류 등, 사용 한도 초과 BUDGET_EXCEEDED 는 제외)로 끝나면 같은 턴이 여전히 최신인 대화를
 *     SYSTEM · AI_FAILURE 로 상담원 대기에 올린다. 비회원 대화는 {@code store.support.guest-handoff} 가 켜진 경우만 올린다. 기본 켜짐 — 값이 비거나
 *     빠지면 켜짐이다. 끄면 고정 안내 문구만 돌려준다
 * @param streamEnabled 저장할 답변을 문장 단위로 검사해 저장 전에 실시간 연결로 먼저 보낸다(#222). 기본 꺼짐 — 값이 비거나 빠지면 꺼짐이다
 */
@ConfigurationProperties(prefix = "support.faq-answer")
public record SupportFaqAnswerProperties(Boolean decisionFailureHandoff, Boolean streamEnabled) {

    public SupportFaqAnswerProperties {
        // 빈 환경변수는 null 로 묶인다 — 안전 쪽(이관)으로 둔다
        decisionFailureHandoff = decisionFailureHandoff == null || decisionFailureHandoff;
        streamEnabled = streamEnabled != null && streamEnabled;
    }
}
