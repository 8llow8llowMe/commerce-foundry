package com.commercefoundry.domainlayer.order.domain.model;

import com.commercefoundry.common.dto.metadata.CodeNameDescribable;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 대조 불가 결제의 '환불 없음' 수동 확정에서 운영자가 무환불을 확인한 출처 (#795, {@code manual-no-refund-seal.md}). payment 의 수동 무환불 봉인에 근거로 싣는다 —
 * payment 는 최초 근거(행위자 · 출처 · 메모)를 원장에 남기고, 같은 클레임의 재호출은 이 값까지 정확히 같아야 같은 확정으로 수렴한다(다르면 409 {@code PAYMENT_019}).
 * domain 에 두는 이유: 클레임 결정(취소 거절)의 근거로 order 가 쓰는 개념이고, payment 와는 어댑터의 문자열 계약({@code "PG_CONSOLE"})으로만 나뉜다
 * ({@link ManualRefundChannel} 선례).
 */
@Getter
@RequiredArgsConstructor
public enum ManualNoRefundSource implements CodeNameDescribable {

    /** 결제사(PG) 관리자 화면에서 이 클레임으로 나간 환불이 없음을 확인했다. */
    PG_CONSOLE("결제사 관리자 화면 확인", "결제사(PG) 관리자 화면에서 이 클레임으로 나간 환불이 없음을 확인했습니다.");

    private final String displayName;
    private final String description;
}
