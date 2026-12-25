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
    UNRESOLVED_RETURN("미처리 반품", "접수 · 승인 뒤 기준 시간이 지나도록 끝나지 않았거나 환불 · 재고 복원에 실패한 반품입니다."),

    /**
     * 승인 요청 뒤 기준 시간이 지나도록 결과가 확정되지 않은(UNKNOWN) 결제 · 수동 검토가 필요한 결제. 원천 아이디는 결제 아이디다(#224 P3-1 PR-C).
     * 결제 아이디는 PG 주문번호와 같은 값이라 로그 · 알림 · 외부 AI 입력에 싣지 않는다 — 탐지 결과 행과 권한 있는 어드민 목록에만 남는다. 알림 없는 목록 전용 종류다.
     */
    PAYMENT_UNKNOWN_STUCK("결제 결과 미확정", "승인 요청 뒤 기준 시간이 지나도록 결과가 확정되지 않았거나 수동 검토가 필요한 결제입니다."),

    /**
     * 최근 기간에 서로 다른 주문 여러 건에 결제 후 취소를 접수한 회원(거절된 접수도 센다). 원천 아이디는 회원 아이디다(#224 P3-2).
     * 회원 아이디는 로그 · 알림에 싣지 않는다 — 탐지 결과 행과 {@code ORDER_READ} 운영자의 어드민 목록에만 남는다.
     */
    REPEATED_CANCELLATION("반복 취소 회원", "최근 기간에 여러 주문에서 결제 후 취소를 접수한 회원입니다. 거절된 취소 접수도 셉니다."),

    /**
     * 결제가 끝났고 아직 출고 전인데 결제 금액(배송비 포함)이 그 통화의 기준 이상인 주문. 원천 아이디는 주문 아이디다(#224).
     * 이상 거래 판정이 아니라 출고 전에 사람이 살펴볼 주문이다. 주문 아이디 · 금액은 로그 · 알림에 싣지 않는다.
     */
    HIGH_VALUE_ORDER("고액 주문", "결제 금액이 기준 이상이고 아직 출고되지 않은 주문입니다. 출고 전에 확인해 주세요."),

    /**
     * 최근 기간에 결제된 주문에서 서로 다른 회원 여러 명이 함께 쓴 배송지. 원천 아이디는 그 배송지의 대표 주문(기간 안 가장 작은 주문 아이디)이다(#224).
     * 가족 · 회사 · 기숙사도 걸리므로 부정 거래 판정이 아니라 사람이 살펴볼 목록이다. 배송지 · 회원 아이디는 order-service 밖으로 나오지 않는다.
     */
    SHARED_SHIPPING_ADDRESS("같은 배송지 여러 계정", "최근 기간에 여러 계정이 같은 배송지로 결제한 주문이 있습니다. 가족 · 회사 주소일 수 있으니 주문을 확인해 주세요."),

    /**
     * 최근 기간에 한 통화의 결제 승인 실패가 기준(실패 주문 수 · 실패율) 이상인 상태(#224). 원천 아이디는 통화의 고정 값이다(원화 1 · 달러 2) — 결제 · 주문 아이디가 아니다.
     * 기준의 절반 아래로 내려가면 닫히고 다시 급증하면 같은 결과가 새 회차로 열린다. 고객 사유 거절도 세므로 결제사 장애 판정이 아니라 살펴보라는 신호다.
     */
    PAYMENT_FAILURE_SPIKE("결제 실패 급증", "최근 기간에 결제 승인 실패가 급증했습니다. 결제 목록에서 실패한 결제를 확인해 주세요.");

    /** 열 길이 상한. */
    public static final int MAX_LENGTH = 48;

    private final String displayName;
    private final String description;
}
