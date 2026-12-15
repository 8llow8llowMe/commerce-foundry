package com.commercefoundry.domainlayer.conversation.application.port.in;

import com.commercefoundry.domainlayer.conversation.application.info.CsMessageFeedbackImprovementPageInfo;
import com.commercefoundry.domainlayer.conversation.application.model.CsMessageFeedbackImprovementCursor;
import java.time.Instant;

/**
 * 운영자 피드백 개선 목록의 support 내부 조회 계약(#472). 공개 어드민 API · 인가 · 목록 모양(D1)은 이 계약 밖이다 — 진입 어댑터가
 * 운영자 권한을 먼저 확인한다.
 */
public interface CsMessageFeedbackImprovementUseCase {

    /**
     * 작성 시각 {@code [from, to)} 에 저장된 피드백을 작성 시각 · 아이디 내림차순으로 {@code size}(1~100) 건 읽는다.
     * 첫 페이지는 {@code after} 를 null 로, 다음 페이지는 직전 결과의 {@code nextCursor} 와 같은 기간으로 부른다.
     * 시각은 UTC {@code 0001-01-01T00:00:00Z} ~ {@code 9999-12-31T23:59:59.999999Z}, {@code from < to} 여야 한다. 위반은 400 {@code SUPPORT_100}.
     */
    CsMessageFeedbackImprovementPageInfo read(Instant from, Instant to, int size, CsMessageFeedbackImprovementCursor after);
}
