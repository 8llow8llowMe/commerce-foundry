package com.commercefoundry.domainlayer.conversation.application.port.in;

import com.commercefoundry.domainlayer.conversation.application.info.CsMessageFeedbackImprovementPageInfo;
import com.commercefoundry.domainlayer.conversation.application.model.CsMessageFeedbackImprovementCursor;
import java.time.Instant;

/**
 * 운영자 피드백 개선 목록의 support 내부 조회 계약(#472). 진입 어댑터가 연결돼 있지 않다 — 어드민 API 는 {@link CsMessageFeedbackAdminUseCase} 가
 * AI 본문 벌크 조회 · 서울 날짜 검증(400 {@code SUPPORT_127}) · 불투명 커서(400 {@code SUPPORT_129})를 더해 같은 Processor 를 직접 부른다.
 * 이 계약은 시각 경계 그대로 읽는 내부 호출자용으로 남긴다.
 */
public interface CsMessageFeedbackImprovementUseCase {

    /**
     * 작성 시각 {@code [from, to)} 에 저장된 피드백을 작성 시각 · 아이디 내림차순으로 {@code size}(1~100) 건 읽는다.
     * 첫 페이지는 {@code after} 를 null 로, 다음 페이지는 직전 결과의 {@code nextCursor} 와 같은 기간으로 부른다.
     * 시각은 UTC {@code 0001-01-01T00:00:00Z} ~ {@code 9999-12-31T23:59:59.999999Z}, {@code from < to} 여야 한다. 위반은 400 {@code SUPPORT_100}.
     */
    CsMessageFeedbackImprovementPageInfo read(Instant from, Instant to, int size, CsMessageFeedbackImprovementCursor after);
}
