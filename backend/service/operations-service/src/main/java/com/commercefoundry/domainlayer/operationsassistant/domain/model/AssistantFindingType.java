package com.commercefoundry.domainlayer.operationsassistant.domain.model;

import com.commercefoundry.common.dto.metadata.CodeNameDescribable;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 운영 비서 탐지 종류 (#224). {@code assistant_finding.type} · {@code assistant_finding_scan.type} 에 이름 그대로 저장한다.
 *
 * <p>두 열에는 CHECK 를 두지 않는다 — 종류를 더해도 운영 DDL 이 필요 없다. 저장 경계는 언제나 한 종류만 읽고 쓰므로
 * 다른 버전이 남긴 모르는 종류의 행을 읽지 않는다. 이름은 {@link #MAX_LENGTH} 자 이하로 둔다.
 *
 * <p>어드민 탐지 결과 목록(#224 P3-1)이 종류를 {@code {code, name, description}} 으로 내린다 ({@code coding-conventions.md} §11).
 */
@Getter
@RequiredArgsConstructor
public enum AssistantFindingType implements CodeNameDescribable {

    /** 결제 승인 뒤 기준 시간이 지나도록 출고되지 않은 주문. 원천 아이디는 주문 아이디다(탐지기 연결은 #224 P1-3). */
    OVERDUE_FULFILLMENT("출고 지연 주문", "결제 승인 뒤 기준 시간이 지나도록 출고되지 않은 주문입니다."),

    /** 접수 · 승인 뒤 기준 시간이 지나도록 끝나지 않았거나 환불 · 재고 복원에 실패한 반품. 원천 아이디는 클레임 아이디다(#224 P2). */
    UNRESOLVED_RETURN("미처리 반품", "접수 · 승인 뒤 기준 시간이 지나도록 끝나지 않았거나 환불 · 재고 복원에 실패한 반품입니다.");

    /** 열 길이 상한. */
    public static final int MAX_LENGTH = 48;

    private final String displayName;
    private final String description;
}
