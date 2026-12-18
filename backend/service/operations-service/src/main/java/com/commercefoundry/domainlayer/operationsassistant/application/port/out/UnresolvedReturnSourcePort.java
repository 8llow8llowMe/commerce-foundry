package com.commercefoundry.domainlayer.operationsassistant.application.port.out;

import com.commercefoundry.domainlayer.operationsassistant.domain.model.UnresolvedReturnCandidatePage;
import java.time.Instant;

/**
 * order 의 미처리 반품 검토 후보 한 쪽 (#224 P2, {@code GET /internal/v1/claims/unresolved-return-review-candidates}). 읽기 전용이다.
 * 범위는 반품 접수 시각 {@code [fromInclusive, cutoffExclusive)} 이고 접수 시각 · 클레임 아이디 오름차순으로 최대 {@code limit} 건이다.
 *
 * @throws com.commercefoundry.domainlayer.operationsassistant.application.exception.UnresolvedReturnSourceException 원천 실패 · 서킷 열림 · 계약 위반
 */
public interface UnresolvedReturnSourcePort {

    UnresolvedReturnCandidatePage readCandidates(Instant fromInclusive, Instant cutoffExclusive, int limit);
}
