package com.commercefoundry.domainlayer.conversation.application.port.in;

import com.commercefoundry.domainlayer.conversation.application.info.CsMessageFeedbackReasonSummaryInfo;
import java.time.Instant;

/**
 * 운영자 피드백 사유별 기간 집계의 support 내부 조회 계약(#472) — 정책 위반 · 잘못된 안내 건수(운영자 표시 기준) 지표의 원천이다.
 * 공개 어드민 API · 인가 · 응답 모양은 이 계약 밖이다 — 진입 어댑터가 운영자 권한을 먼저 확인한다.
 */
public interface CsMessageFeedbackReasonSummaryUseCase {

    /**
     * 작성 시각 {@code [from, to)} 에 저장된 피드백을 사유별로 센다. 두 집계(사유별 · 전체)는 같은 DB 스냅숏에서 읽는다.
     * 시각은 UTC {@code 0001-01-01T00:00:00Z} ~ {@code 9999-12-31T23:59:59.999999Z}, {@code from < to} 여야 한다. 기간 상한은 없다.
     * 위반은 저장소 조회 전에 400 {@code SUPPORT_100}.
     */
    CsMessageFeedbackReasonSummaryInfo read(Instant from, Instant to);
}
