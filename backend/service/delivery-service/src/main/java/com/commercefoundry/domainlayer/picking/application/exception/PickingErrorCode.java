package com.commercefoundry.domainlayer.picking.application.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

/**
 * 출고 묶음(피킹 · 포장 검수) 컨텍스트 오류 코드 ({@code coding-conventions.md} §8). delivery-service 의 {@code DELIVERY_} 번호를 컨텍스트별로 나눠 쓴다 —
 * 001~013 배송비, 014~031 · 040 송장, 032~039 · 041~ 이 enum 이다(040 은 송장 근거 조회 불가가 먼저 썼다). 필드별 검증 코드(150~)는
 * {@link PickingValidationMessage} 에 둔다.
 * 번호가 겹치지 않는지는 {@code DeliveryCodeUniquenessTest} 가 본다.
 *
 * <p>문구는 비개발자 운영자가 읽는다 — 출고 묶음 · 상품 옵션 · 상품 준비 중 같은 업무 말로 쓰고, 원격 오류 원문을 싣지 않는다.
 */
@Getter
@RequiredArgsConstructor
public enum PickingErrorCode {

    /** 요청 주문 목록이 비었거나 20건을 넘거나 같은 주문 · 0 이하 번호가 있다(HTTP 검증을 지나 들어온 경우의 방어선). 원격 조회 전에 거절한다. */
    INVALID_BATCH("DELIVERY_032", "출고 묶음에는 서로 다른 주문을 1건 이상 20건 이하로 담아 주세요.", HttpStatus.BAD_REQUEST),
    /**
     * 요청한 주문이 주문 스냅숏(상태 · 배송 국가 · 항목)으로 모두 제외됐다 — 묶음을 만들지 않았고 다른 묶음의 점유는 조회하지 않았다.
     * 주문별 사유는 묶음이 없으니 싣지 않는다.
     */
    NO_ELIGIBLE_ORDER(
        "DELIVERY_033", "출고 묶음에 담을 수 있는 주문이 없습니다. 상품 준비 중인 국내 배송 주문만 담을 수 있고, 제작 상품이 있는 주문은 담을 수 없습니다.",
        HttpStatus.CONFLICT),
    /** 출고 묶음 아이디로 찾지 못했다. */
    BATCH_NOT_FOUND("DELIVERY_034", "존재하지 않는 출고 묶음입니다.", HttpStatus.NOT_FOUND),
    /** 검수 수량이 비었거나 상품 옵션 · 수량이 빠졌다(HTTP 검증을 지나 들어온 경우의 방어선). */
    INVALID_CHECK("DELIVERY_035", "검수할 상품 옵션과 수량을 확인해 주세요.", HttpStatus.BAD_REQUEST),
    /** order 조회가 타임아웃 · 5xx · 서킷 열림 · 계약과 다른 응답이다. 묶음을 만들지 않았다 — 같은 요청을 다시 보내면 된다. */
    SNAPSHOT_UNAVAILABLE("DELIVERY_036", "주문 정보를 불러오지 못했습니다. 잠시 후 다시 시도해 주세요.", HttpStatus.SERVICE_UNAVAILABLE),
    /**
     * 같은 출고 묶음의 검수 · 닫기가 동시에 겹쳐 이 요청은 저장하지 않았다(버전 충돌). 새로고침한 뒤 다시 보내면 같은 수량은 이전 결과를 그대로 쓰고,
     * 먼저 닫혔으면 검수는 {@link #BATCH_CLOSED} 다. 닫기는 다시 시도하지 않는다 — 진 닫기는 점유를 그대로 둔다.
     */
    CONCURRENTLY_CHANGED("DELIVERY_037", "다른 곳에서 같은 출고 묶음을 먼저 바꿨습니다(검수 · 닫기). 새로고침한 뒤 다시 시도해 주세요.", HttpStatus.CONFLICT),
    /** 같은 주문을 두 번 보내거나 묶음의 대상 주문 수를 넘으면 쓰기 전에 요청 전체를 거절한다. */
    INVALID_BULK_CHECK("DELIVERY_038", "서로 다른 주문을 출고 묶음의 대상 주문 수 이하로 보내 주세요.", HttpStatus.BAD_REQUEST),
    BARCODE_LOOKUP_UNAVAILABLE("DELIVERY_039", "상품 바코드를 확인하지 못했습니다. 잠시 후 다시 시도해 주세요.", HttpStatus.SERVICE_UNAVAILABLE),
    /**
     * 주문 상태로는 담을 수 있는 주문이 모두 다른 열린 출고 묶음에 담겨 있다 — 묶음을 만들지 않았다. 다른 사유로 빠진 주문이 섞여도 이 코드다.
     * 담긴 묶음 아이디 · 주문별 사유는 싣지 않는다(실패 봉투의 dataBody 는 null).
     */
    ALL_IN_ANOTHER_BATCH(
        "DELIVERY_041", "담을 수 있는 주문이 모두 다른 출고 묶음에 이미 담겨 있습니다. 기존 출고 묶음에서 이어서 작업해 주세요.", HttpStatus.CONFLICT),
    /**
     * 같은 주문을 담는 다른 생성 요청이 먼저 점유해 저장이 막혔고 다시 시도하지 않았다(최대 시도 소진 또는 요청 마감). 아무것도 저장하지 않았다 — 다시 보내면 그때 점유로 판정한다.
     * Processor 가 점유 유일 키 충돌 한 번마다 던지고, Facade 가 이 코드만 새 트랜잭션에서 다시 시도한다.
     */
    CONCURRENTLY_CREATED("DELIVERY_042", "다른 곳에서 같은 주문으로 출고 묶음을 만들고 있습니다. 잠시 후 다시 시도해 주세요.", HttpStatus.CONFLICT),
    /**
     * 닫힌 출고 묶음에 검수를 보냈다 — 같은 수량의 재요청도 같다. 검수 이력을 저장하지 않았다. 닫힌 묶음은 상세 · 피킹 리스트만 된다.
     * 일괄 검수에서는 요청 전체가 이 코드다(앞서 커밋된 주문의 기록은 남는다).
     */
    BATCH_CLOSED(
        "DELIVERY_043", "닫힌 출고 묶음이라 검수할 수 없습니다. 주문을 다시 포장하려면 새 출고 묶음을 만들어 주세요.", HttpStatus.CONFLICT),
    /**
     * 열린 출고 묶음의 대상 주문이지만 이 묶음이 점유하지 않는다(이행 때 같은 주문의 최신 묶음에 밀린 레거시 행, #742) — 검수 이력을 저장하지 않았다.
     * 점유한 묶음이 열려 있으면 그 묶음에서, 이미 닫혔으면 새 묶음에서 작업한다. 일괄 검수에서는 그 주문만 이 코드로 표시하고(다시 보내도 같다) 다음 주문을 처리한다.
     */
    ORDER_NOT_HELD(
        "DELIVERY_044", "이 출고 묶음에서는 이 주문을 검수할 수 없습니다. 새 출고 묶음에서 작업해 주세요.", HttpStatus.CONFLICT);

    private final String code;
    private final String message;
    private final HttpStatus httpStatus;
}
