package com.commercefoundry.domainlayer.operationsassistant.application.port.out;

import com.commercefoundry.domainlayer.operationsassistant.domain.model.RepeatedCancellationMemberPage;
import java.time.Instant;

/**
 * order 의 반복 취소 회원 한 쪽 (#224 P3-2, {@code GET /internal/v1/claims/repeated-cancellation-members}). 읽기 전용이다.
 * 범위는 취소 클레임 접수 시각 {@code [fromInclusive, cutoffExclusive)} 이고, 서로 다른 주문 수가 {@code minOrders} 이상인 회원을
 * {@code afterMemberId} 뒤부터 회원 아이디 오름차순으로 최대 {@code limit} 명이다.
 *
 * @throws com.commercefoundry.domainlayer.operationsassistant.application.exception.RepeatedCancellationSourceException 원천 실패 · 서킷 열림 · 계약 위반
 */
public interface RepeatedCancellationSourcePort {

    RepeatedCancellationMemberPage readMembers(Instant fromInclusive, Instant cutoffExclusive, int minOrders, long afterMemberId, int limit);
}
