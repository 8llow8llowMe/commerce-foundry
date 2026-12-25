package com.commercefoundry.domainlayer.order.application.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

/**
 * 주문 도메인 오류 코드 ({@code coding-conventions.md} §8). 번호 대역은 001 주문 조회(#16) · 002~009 주문 항목 검증 · 010 주문 금액 변경 ·
 * 011~015 배송비 견적 · 016~ 생성 · 멱등 · 재고 — 필드별 검증 코드(1xx)는 {@code OrderValidationMessage} 에 둔다.
 * 002~009 중 002 는 상품 서비스 장애(catalog {@code CATALOG_001} 번역, 503) 자리이고 009 는 비워 둔다.
 *
 * <p>주문 항목 검증 코드(003~008)는 {@code OrderQuoteProcessor} 가 판정 순서대로 처음 걸리는 하나만 낸다 ({@code order-flow-guide.md} §2-3).
 * 메시지의 {@code %s} 는 걸린 줄 모두를 고객이 알아볼 이름("상품명(옵션명)")으로 이은 것이다 — SKU 아이디 · product-service 메시지 · 숨긴 상품명은 넣지 않는다.
 *
 * <p>배송비 견적 코드(011~015)는 delivery-service 의 업무 거절({@code DELIVERY_001/002/003/011})을 주문 계약으로 번역한 것이다 —
 * delivery 의 코드는 주문 응답에 그대로 나가지 않는다. 번역은 {@code ShippingFeeInternalResponseSupport} 가 한다.
 * 응답 봉투로 바꾸는 것은 {@code OrderExceptionHandler} 다(주문 진입 API, #13).
 */
@Getter
@RequiredArgsConstructor
public enum OrderErrorCode {

    /** 없거나 다른 회원의 주문 — 존재를 숨기려고 둘 다 404 다 ({@code api-design-guide.md} §2-2). 주문 생성의 재생(같은 키 재요청)도 이 조회를 쓴다. */
    NOT_FOUND_ORDER("ORDER_001", "존재하지 않는 주문입니다.", HttpStatus.NOT_FOUND),
    /**
     * product-service 서킷 오픈 · 전송 실패 · 5xx — catalog 의 {@code CATALOG_001} 을 {@code OrderExceptionHandler} 가 이 코드로 번역한다
     * ({@code architecture-guide.md} §3). SKU 응답이 계약과 다를 때(해외 주문의 SKU 무게가 1 미만)도 이 코드다 — 값을 추측하지 않는다.
     * 주문 생성의 재고 선점 결과 모름(타임아웃 · 5xx · 서킷 · 응답 계약 위반) · 예상하지 못한 거절도 이 코드다 — 같은 키로 다시 보낸다 (#13).
     */
    PRODUCT_SERVICE_UNAVAILABLE("ORDER_002", "상품 정보를 잠시 불러올 수 없습니다. 잠시 후 다시 시도해 주세요.", HttpStatus.SERVICE_UNAVAILABLE),
    /**
     * 없는 SKU · 품절 · 판매 종료 · 숨김({@code purchasable=false}). {@code %s} 는 그 줄들의 이름이고, 없는 SKU 는 "찾을 수 없는 상품",
     * 품절이 아닌 숨김 · 판매 종료는 "판매하지 않는 상품" 이다 — 숨긴 상품명을 내보내지 않는다.
     */
    ITEM_NOT_PURCHASABLE("ORDER_003", "지금은 구매할 수 없는 상품이 있습니다: %s", HttpStatus.CONFLICT),
    /** 맞춤 제작 상품이 아닌데 맞춤 제작 입력이 있다. {@code %s} 는 그 줄들의 이름이다. */
    CUSTOM_OPTION_NOT_ALLOWED("ORDER_004", "맞춤 제작 상품이 아니어서 맞춤 제작 입력을 받을 수 없습니다: %s", HttpStatus.BAD_REQUEST),
    /**
     * 상품 단위 수량 합이 상품의 1회 주문 최대 수량을 넘는다 — 상품 컬럼이라 SKU 별로 세면 S 2 + M 2 로 "1인 2벌" 이 우회된다.
     * 장바구니는 줄 단위로만 막아 여기서 거절될 수 있다. {@code %s} 는 "상품명(최대 N개)" 목록이다.
     */
    QUANTITY_EXCEEDED("ORDER_005", "한 번에 주문할 수 있는 수량을 넘은 상품이 있습니다: %s", HttpStatus.CONFLICT),
    /** SKU 판매가의 통화가 섞였다 — 통화별 상품 가격(#20) 전에는 한 주문이 한 통화다. 환산하지 않는다. */
    CURRENCY_MIXED("ORDER_006", "통화가 다른 상품은 함께 주문할 수 없습니다.", HttpStatus.CONFLICT),
    /**
     * 해외 주문인데 무게 또는 HS 코드가 없는 SKU 가 있다 ({@code order-flow-guide.md} §2-2, #80). 배송할 수 없는 국가({@code ORDER_013})가 이 사유보다 앞선다.
     * {@code %s} 는 그 줄들의 이름이다.
     */
    INTERNATIONAL_SHIPPING_INFO_MISSING("ORDER_007", "해외 배송 정보가 준비되지 않아 해외로 주문할 수 없는 상품이 있습니다: %s", HttpStatus.CONFLICT),
    /** 같은 SKU · 같은 맞춤 제작 입력(정규화한 값)의 줄이 요청 안에 두 번 이상 있다 — 프론트가 한 줄로 합쳐 보낸다. {@code %s} 는 그 줄들의 이름이다. */
    DUPLICATE_LINE("ORDER_008", "같은 상품이 주문에 중복되어 있습니다: %s", HttpStatus.BAD_REQUEST),
    /** 주문 생성 요청의 {@code expectedTotalAmount} 가 지금 계산한 총액과 다르다 — 가격 · 배송비가 그 사이 바뀌었다. 재고를 잡기 전에 거절한다. */
    ORDER_AMOUNT_CHANGED("ORDER_010", "주문 금액이 변경되었습니다. 주문서를 다시 확인해 주세요.", HttpStatus.CONFLICT),
    /**
     * delivery-service 서킷 오픈 · 전송 실패 · 타임아웃 · 5xx, 번역하지 않는 4xx(우리 요청 · 서비스 토큰 설정 문제), 응답 계약 위반
     * ({@code coding-conventions.md} §10). 같은 요청을 다시 보내면 풀릴 수 있다.
     */
    DELIVERY_SERVICE_UNAVAILABLE("ORDER_011", "배송비를 잠시 계산할 수 없습니다. 잠시 후 다시 시도해 주세요.", HttpStatus.SERVICE_UNAVAILABLE),
    /** 배송비 정책이 없다({@code DELIVERY_001}) — 0원 배송으로 열리지 않게 주문을 막는다. 운영자가 정책을 등록해야 풀리므로 error 로그를 남긴다. */
    SHIPPING_UNAVAILABLE("ORDER_012", "지금은 이 배송지로 주문할 수 없습니다. 고객센터에 문의해 주세요.", HttpStatus.CONFLICT),
    /** 배송할 수 없는 국가({@code DELIVERY_002}) — 해외 배송이 꺼져 있거나 어느 해외 국가 그룹에도 없다. */
    DESTINATION_NOT_SUPPORTED("ORDER_013", "배송할 수 없는 국가입니다.", HttpStatus.BAD_REQUEST),
    /** 주문 통화가 그 배송 범위 정책의 통화와 다르다({@code DELIVERY_003}) — 환산하지 않는다. 예: 영문 스토어(USD) 주문 + 국내(KR) 배송지 (#70). */
    DESTINATION_CURRENCY_NOT_SUPPORTED("ORDER_014", "주문 통화로는 이 배송지에 배송할 수 없습니다.", HttpStatus.BAD_REQUEST),
    /**
     * 총 무게가 가장 큰 무게 구간을 넘는다({@code DELIVERY_011}). 총 무게가 int 범위를 넘어 견적을 부르지 않을 때도 같은 코드다
     * ({@code order-flow-guide.md} §2-2).
     */
    SHIPPING_WEIGHT_NOT_SUPPORTED("ORDER_015", "배송할 수 있는 무게를 넘었습니다. 주문 수량을 줄여 주세요.", HttpStatus.BAD_REQUEST),

    /** 재고 부족(PRODUCT_021). product-service 가 선점 전체를 한 트랜잭션으로 되돌려 선점이 남지 않는다. */
    STOCK_INSUFFICIENT("ORDER_016", "재고가 부족한 상품이 있습니다.", HttpStatus.CONFLICT),
    /** 같은 주문 아이디의 활성 선점과 항목이 다르다(PRODUCT_023) — 같은 요청 지문이면 항목도 같아야 하므로 버그 · 데이터 이상이다. error 로그를 남긴다. */
    STOCK_RESERVATION_INCONSISTENT("ORDER_017", "주문을 접수하지 못했습니다. 고객센터에 문의해 주세요.", HttpStatus.INTERNAL_SERVER_ERROR),
    /** 같은 키의 주문 생성이 처리 중이다(lease 안) · 같은 주문의 재고 선점이 동시에 겹쳤다(PRODUCT_026). 같은 키로 잠시 뒤 다시 보낸다. */
    IDEMPOTENCY_IN_PROGRESS("ORDER_018", "같은 주문이 처리 중입니다. 잠시 후 다시 시도해 주세요.", HttpStatus.CONFLICT),
    /** 같은 키를 다른 본문으로 다시 썼다 — 상태와 무관하다. 새 키를 쓴다. */
    IDEMPOTENCY_KEY_REUSED("ORDER_019", "같은 Idempotency-Key 로 다른 주문을 요청할 수 없습니다.", HttpStatus.CONFLICT),
    /** 허용 전이 표 밖 상태 변경 ({@code order-flow-guide.md} §1-1). {@code %s} 는 현재 상태다. */
    ORDER_STATUS_TRANSITION_INVALID("ORDER_020", "현재 주문 상태(%s)에서는 할 수 없는 요청입니다.", HttpStatus.CONFLICT),
    /** DB 가 주문 저장을 거절했다(제약 위반 등 버그 · 데이터 이상). 원인 메시지(제약 위반 행 값)는 싣지 않는다 — 개인정보가 로그 · 응답에 남지 않게. */
    ORDER_SAVE_FAILED("ORDER_021", "주문을 접수하지 못했습니다. 잠시 후 다시 시도해 주세요.", HttpStatus.INTERNAL_SERVER_ERROR),
    /**
     * 회원이 선점 TTL 창 안에 새 키로 시작한 주문 생성 시도가 상한을 넘었다 (#231, {@code order.creation.max-active-requests-per-member}).
     * 시도마다 재고 선점이 생겨 계정 하나로 재고를 묶어 두는 것을 막는다. 원격 호출 전에 거절한다. 같은 키 재시도는 세지 않는다.
     */
    ACTIVE_ORDER_REQUESTS_EXCEEDED("ORDER_022", "주문 시도가 너무 많습니다. 잠시 후 다시 시도해 주세요.", HttpStatus.CONFLICT),
    /**
     * 전이 표에는 있지만 어드민 화면에서 바꾸는 단계가 아니다 (#17) — 결제 완료 · 만료 · 출고(송장 등록) · 취소 · 반품은 각자의 흐름이 바꾼다.
     * {@code %s} 는 바꾸려던 상태 이름이다.
     */
    ADMIN_STATUS_CHANGE_NOT_ALLOWED("ORDER_023", "'%s' 상태는 이 화면에서 바꿀 수 없습니다.", HttpStatus.CONFLICT),
    /** 맞춤 제작 항목이 없는 주문을 제작 중(MAKING)으로 바꾸려 했다 (#17). */
    MAKING_REQUIRES_CUSTOM_ORDER_ITEM("ORDER_024", "맞춤 제작 상품이 없는 주문은 제작 중으로 바꿀 수 없습니다.", HttpStatus.CONFLICT),
    /** 읽은 뒤 다른 곳(고객 · 결제 · 다른 운영자)이 먼저 주문 상태를 바꿨다 — {@code @Version} 충돌 (#17). 새로 읽어 다시 판단한다. */
    ORDER_CONCURRENTLY_CHANGED("ORDER_025", "다른 곳에서 주문이 먼저 바뀌었습니다. 새로고침한 뒤 다시 시도해 주세요.", HttpStatus.CONFLICT),
    /** 상태 변경 저장이 예상하지 못한 이유(DB 장애 등)로 실패했다 — 일괄 변경의 한 건 결과에 쓴다 (#17). 원인 메시지는 싣지 않는다. */
    ORDER_STATUS_CHANGE_FAILED("ORDER_026", "주문 상태를 바꾸지 못했습니다. 잠시 후 다시 시도해 주세요.", HttpStatus.INTERNAL_SERVER_ERROR),
    /** 배송 완료는 고객의 반품 · 구매 확정 기간에 닿는다 — 운영자가 수동으로 바꿀 때는 확인한 근거를 사유로 남긴다 (#17). */
    DELIVERED_REASON_REQUIRED("ORDER_027", "배송 완료로 바꿀 때는 배송을 확인한 근거를 사유로 남겨 주세요.", HttpStatus.BAD_REQUEST),

    /** 결제 반영 기록이 없다. 현재 주문의 존재 · 상태와는 별개다 (#308 C1a). */
    ORDER_PAYMENT_RESULT_NOT_FOUND("ORDER_028", "저장된 결제 반영 결과가 없습니다.", HttpStatus.NOT_FOUND),
    RETURN_ITEM_INVALID("ORDER_029", "반품 항목이 주문에 없거나 중복되었습니다.", HttpStatus.BAD_REQUEST),
    /** 반품 가능 수량(주문 − 거절 밖 취소 − 거절 밖 반품, #684 PR-3)을 넘는다 — 결제 뒤 일부 취소한 수량도 빠지므로 문구에 취소를 함께 적는다(#684 PR-4b). */
    RETURN_QUANTITY_EXCEEDED("ORDER_030", "이미 취소했거나 반품을 접수한 수량을 포함하면 주문 수량을 넘습니다. 남은 수량을 확인해 주세요.", HttpStatus.CONFLICT),
    RETURN_KEY_REUSED("ORDER_031", "같은 Idempotency-Key 로 다른 반품을 요청할 수 없습니다.", HttpStatus.CONFLICT),
    NOT_FOUND_CLAIM("ORDER_032", "존재하지 않는 클레임입니다.", HttpStatus.NOT_FOUND),
    /** 결제 완료 계열 주문인데 결제 반영 기록(order_payment PAID)이 없다 — 데이터 이상이라 취소를 접수하지 않는다 (#16 PR-2). */
    CANCELLATION_PAYMENT_MISSING("ORDER_033", "결제 정보를 확인할 수 없어 취소를 접수하지 못했습니다. 고객센터에 문의해 주세요.", HttpStatus.INTERNAL_SERVER_ERROR),
    /** 전체 취소 환불액(주문 스냅숏 총액)과 결제 반영 기록의 승인 금액 · 통화가 다르다 — 데이터 이상이라 취소를 접수하지 않는다 (#16 PR-2). */
    CANCELLATION_AMOUNT_MISMATCH("ORDER_034", "결제 금액을 확인할 수 없어 취소를 접수하지 못했습니다. 고객센터에 문의해 주세요.", HttpStatus.INTERNAL_SERVER_ERROR),
    /**
     * 결제 후 취소가 닫혀 있다 — 환불 · 재고 복원 재시도({@code order.cancellation.retry.enabled})가 꺼진 동안은 결제 후 취소를 접수하지 않는다 (#16 PR-2).
     * 이미 접수된 취소의 재요청(현재 상세)과 결제 전 취소는 그대로 된다.
     */
    CANCELLATION_UNAVAILABLE("ORDER_035", "지금은 결제 후 취소를 처리할 수 없습니다. 고객센터에 문의해 주세요.", HttpStatus.SERVICE_UNAVAILABLE),
    /** 환불 성공 응답은 받았지만 주문 DB 반영을 확정하지 못했다. 환불 실패나 취소 접수 롤백을 뜻하지 않는다. */
    CANCELLATION_REFUND_RECORDING_UNAVAILABLE("ORDER_036", "결제 취소 결과를 주문에 반영하지 못했습니다. 잠시 후 주문 상태를 확인해 주세요.",
        HttpStatus.SERVICE_UNAVAILABLE),
    /** 운영자가 본 클레임 버전(expectedVersion)과 지금 저장된 버전이 다르다 — 스케줄러 · 고객 · 다른 운영자가 먼저 바꿨다 (#17 A2b). */
    CLAIM_CONCURRENTLY_CHANGED("ORDER_037", "다른 곳에서 클레임이 먼저 바뀌었습니다. 새로고침한 뒤 다시 확인해 주세요.", HttpStatus.CONFLICT),
    /** 재시도할 수 없는 클레임 — 처리 완료 · 반품 · 주문 상태 확인이 필요한 접수 (#17 A2b). */
    CLAIM_RETRY_NOT_ALLOWED("ORDER_038", "이 클레임은 지금 다시 시도할 수 없습니다. 처리 상황을 확인해 주세요.", HttpStatus.CONFLICT),
    /** 자동 처리(고객 요청 · 재시도 스케줄러)가 아직 이 클레임을 쥐고 있다 — 겹쳐 보내면 같은 환불 · 복원이 동시에 나간다 (#17 A2b). */
    CLAIM_AUTO_PROCESSING("ORDER_039", "자동 처리가 진행 중입니다. 다음 자동 시도 시각 뒤에 다시 확인해 주세요.", HttpStatus.CONFLICT),
    /**
     * 재시도 스케줄러가 꺼져 있다 — 다시 열거나(A2b) 수동 환불을 확정해도(A3) 이어지는 미확정 결과를 따라갈 쪽이 없다. 고객 접수의 {@code ORDER_035} 와 같은 게이트다.
     */
    CLAIM_RETRY_UNAVAILABLE("ORDER_040", "지금은 자동 환불 처리가 꺼져 있어 이 처리를 할 수 없습니다. 시스템 관리자에게 확인해 주세요.", HttpStatus.SERVICE_UNAVAILABLE),
    /**
     * 수동 환불 확정 · 복원 생략 종결의 자격이 없다 — 상태 · 실패 코드 · 주문 상태가 맞지 않거나, 결과 미확인 환불이 아직 다시 시도 기한 안이다(#17 A3).
     * 화면은 상세를 다시 읽어 {@code retryable} 이면 다시 시도를 안내한다.
     */
    CLAIM_DECISION_NOT_ALLOWED("ORDER_041", "이 클레임은 지금 이 처리를 할 수 없습니다. 처리 상황과 주문 상태를 확인하고, 다시 시도할 수 있으면 다시 시도해 주세요.", HttpStatus.CONFLICT),
    /**
     * 반품 승인 · 거절 대상이 아니다 — 반품 접수(REQUESTED)가 아니거나(그 사이 승인 · 거절됨 포함) 주문이 반품 요청이 아니거나 없다(#17 B2c-2).
     * 상세 미리보기의 {@code NOT_DECIDABLE} 과 짝이다.
     */
    RETURN_NOT_DECIDABLE("ORDER_042", "이 반품은 지금 승인하거나 거절할 수 없습니다. 반품 상태와 주문 상태를 다시 확인해 주세요.", HttpStatus.CONFLICT),
    /** 같은 주문의 다른 반품 환불이 끝나지 않았다 — 겹쳐 승인하면 환불액이 틀어진다(#17 B2c-2). 미리보기의 {@code RETURN_IN_FLIGHT} 와 짝이다. 거절은 된다. */
    RETURN_REFUND_IN_FLIGHT("ORDER_043", "같은 주문의 다른 반품 환불이 아직 끝나지 않았습니다. 그 반품을 먼저 마무리한 뒤 승인해 주세요.", HttpStatus.CONFLICT),
    /** 환불액(정책 금액 − 차감액)이 0 이하 — 0 원 반품 승인을 두지 않는다(#17 B2c-2). 차감액을 줄이거나 귀책을 다시 고른다. */
    RETURN_REFUND_NOT_PAYABLE("ORDER_044", "환불할 금액이 0원 이하라 승인할 수 없습니다. 차감액이나 귀책을 다시 확인해 주세요.", HttpStatus.CONFLICT),
    /** 결제 기록 없음 · 결제 금액 ≠ 주문 총액 · 산식 거부 — 데이터 이상이다(#17 B2c-2). 미리보기의 {@code NOT_CALCULABLE} 과 짝이다. */
    RETURN_REFUND_NOT_CALCULABLE("ORDER_045", "주문 · 결제 기록이 맞지 않아 환불액을 계산할 수 없습니다. 시스템 관리자에게 확인을 요청해 주세요.", HttpStatus.CONFLICT),
    /** 서버가 다시 계산한 환불액 · 통화가 운영자가 화면에서 본 값과 다르다 — 그 사이 다른 반품이 정산됐거나 통화가 다르다(#17 B2c-2). */
    RETURN_REFUND_CHANGED("ORDER_046", "환불액이 화면에서 본 금액과 다릅니다. 새로고침해 환불액을 다시 확인한 뒤 승인해 주세요.", HttpStatus.CONFLICT),
    /**
     * 결제 후 부분 취소 (#684) — 취소할 항목이 없거나, 주문에 없는 항목 · 0 이하 수량 · 같은 항목이 두 번 있다. 요청 본문을 고쳐 다시 보낸다.
     * 판정은 주문 잠금 안에서 한다({@code order-flow-guide.md} §1-4 "접수").
     */
    PARTIAL_CANCELLATION_ITEM_INVALID("ORDER_047", "취소할 상품이 주문에 없거나 수량이 올바르지 않습니다. 취소할 상품과 수량을 다시 확인해 주세요.", HttpStatus.BAD_REQUEST),
    /** 결제 후 부분 취소 (#684) — 이미 취소했거나 취소 중인 수량(거절 밖 전부)에 이번 수량을 더하면 주문 수량을 넘는다. 주문 상세를 다시 읽어 남은 수량을 확인한다. */
    PARTIAL_CANCELLATION_QUANTITY_EXCEEDED("ORDER_048", "이미 취소한 수량을 포함하면 주문 수량을 넘습니다. 남은 수량을 확인해 주세요.", HttpStatus.CONFLICT),
    /**
     * 결제 후 부분 취소 (#684) — 같은 {@code Idempotency-Key} 로 이미 다른 내용(항목 · 수량 · 사유 · 예상 환불액)의 요청을 받았다. 이 주문의 전체 취소에 쓰는
     * 예약 키(결정적 키)도 이 코드다. 새 키로 다시 보낸다.
     */
    PARTIAL_CANCELLATION_KEY_REUSED("ORDER_049", "같은 Idempotency-Key 로 다른 취소를 요청할 수 없습니다.", HttpStatus.CONFLICT),
    /**
     * 결제 후 부분 취소 (#684) — 돌려받을 금액이 0 원 이하다. 무료배송 기준 아래로 내려가 다시 받는 배송비가 취소 금액 이상인 경우다(사용자 결정 Q2 —
     * 0 으로 깎거나 추가 결제를 받지 않는다). 전체 취소는 된다.
     */
    PARTIAL_CANCELLATION_REFUND_NOT_PAYABLE("ORDER_050", "이 상품만 취소하면 다시 부과되는 배송비 때문에 돌려받을 금액이 없습니다. 함께 취소할 상품을 고르거나 전체 취소해 주세요.",
        HttpStatus.CONFLICT),
    /** 결제 후 부분 취소 (#684) — 요청의 {@code expectedRefundAmount} 가 서버가 다시 계산한 환불액과 다르다 — 그 사이 다른 취소가 정산됐다. 미리보기를 다시 받는다. */
    PARTIAL_CANCELLATION_REFUND_CHANGED("ORDER_051", "환불 예정 금액이 바뀌었습니다. 환불 금액을 다시 확인한 뒤 취소해 주세요.", HttpStatus.CONFLICT),
    /**
     * 결제 후 취소 거절 (#17 A4) — payment 무환불 판정이 "이 클레임으로 환불이 확정됐다(REFUNDED)"고 답했다. order 는 환불 실패인데 결제는 환불된, 이미 갈라진 상태라
     * 거절하면 돈이 나간 주문이 다시 출고된다. 대표는 결제 관리 화면에서 환불을 확인하고 환불 완료로 확정한다(warn 로그).
     */
    CANCELLATION_REJECTION_REFUND_FOUND("ORDER_052", "결제사에서 이 취소의 환불이 이미 처리된 것으로 확인돼 취소를 거절할 수 없습니다. 결제 관리 화면에서 환불을 확인한 뒤 "
        + "'환불 완료로 확정'으로 마무리해 주세요.", HttpStatus.CONFLICT),
    /** 결제 후 취소 거절 (#17 A4) — payment 가 환불이 없었음을 지금은 확정하지 못했다(UNCONFIRMED). 다시 시도하면 결제사 잔액까지 새로 대조한다. */
    CANCELLATION_REJECTION_UNVERIFIED("ORDER_053", "결제사에서 환불이 없었다는 것을 확인하지 못해 지금은 취소를 거절할 수 없습니다. 잠시 뒤 다시 시도하고, "
        + "계속되면 결제 관리 화면에서 환불 여부를 확인해 주세요.", HttpStatus.CONFLICT),
    /** 결제 후 취소 거절 (#17 A4) — payment 무환불 판정을 받지 못했다(UNAVAILABLE — 결제사 조회 장애 · 전송 실패 · 서킷 열림 · 계약 위반 · 호출 예외). */
    CANCELLATION_REJECTION_CHECK_UNAVAILABLE("ORDER_054", "지금은 결제사에서 환불 여부를 확인할 수 없습니다. 잠시 뒤 다시 시도해 주세요.", HttpStatus.SERVICE_UNAVAILABLE),
    /**
     * 고객 결제 후 취소 (#17 A4) — 이 주문의 취소 요청은 이미 거절됐다. 거절 뒤 같은 주문의 재취소는 받지 않는다(결정적 키 충돌 {@code ORDER_025} 대신 이 코드).
     * 고객에게는 상태 "거절"만 보이고 거절 사유는 보이지 않는다.
     */
    CANCELLATION_ALREADY_REJECTED("ORDER_055", "취소 요청이 거절된 주문은 다시 취소할 수 없습니다. 고객센터에 문의해 주세요.", HttpStatus.CONFLICT),
    /**
     * 결제 후 부분 취소 (#684, 결정 2026-11-28) — 결제사가 이 결제수단의 부분 취소를 받지 않거나(토스 {@code isPartialCancelable=false}) 값을 알 수 없다(null —
     * fail-closed), 또는 결제가 승인 · 부분 취소 상태가 아니다. 접수하면 환불이 거절돼 주문 전체가 취소 요청에 멈추므로 접수 전에 거절한다. 전체 취소는 된다.
     */
    PARTIAL_CANCELLATION_NOT_SUPPORTED("ORDER_056", "이 결제수단은 일부 취소가 안 됩니다. 전체 취소하거나 고객센터에 문의해 주세요.", HttpStatus.CONFLICT),
    /** 결제 반영 재고 복원 현황 관측(#808, operations internal)의 DB 조회 · 트랜잭션 실패 — 관측 불가이지 0 건이 아니다(056 은 #684 부분 취소). */
    PAYMENT_RESTORATION_OBSERVATION_UNAVAILABLE("ORDER_057", "재고 복원 현황을 확인할 수 없습니다. 잠시 후 다시 시도해 주세요.", HttpStatus.SERVICE_UNAVAILABLE),
    /** 리포트용 주문 매출 집계(#220, operations internal)의 기간 위반 — 시작이 종료보다 앞서지 않거나 31일을 넘는다(정확히 31일은 허용). */
    SALES_SUMMARY_PERIOD_INVALID("ORDER_058", "집계 기간이 올바르지 않습니다. 시작은 종료보다 앞서야 하고 기간은 31일 이하여야 합니다.", HttpStatus.BAD_REQUEST),
    /** 리포트용 주문 매출 집계(#220)의 DB 조회 · 트랜잭션 실패 — 집계 불가이지 0 원이 아니다. */
    SALES_SUMMARY_UNAVAILABLE("ORDER_059", "주문 매출 집계를 지금은 불러올 수 없습니다. 잠시 후 다시 시도해 주세요.", HttpStatus.SERVICE_UNAVAILABLE),
    /**
     * 리포트용 주문 매출 집계(#220)가 합칠 수 없는 기록을 만났다 — 합계가 long 범위를 넘거나, 환불 통화가 주문 통화와 다르거나, 그룹 환불액이 그룹 결제 총액을
     * 넘거나, 결제 그룹 없는 클레임 묶음이 나오거나, 방금 센 상품의 이름을 같은 스냅숏에서 못 읽었다. 부분 그룹을 내지 않고 요청 전체가 실패한다.
     */
    SALES_SUMMARY_INCONSISTENT("ORDER_060", "주문 매출을 집계할 수 없는 기록이 있습니다. 시스템 관리자에게 확인을 요청해 주세요.", HttpStatus.INTERNAL_SERVER_ERROR),
    /** 환불 기록 연속 실패 관측(#727, operations internal)의 DB 조회 · 트랜잭션 실패 — 관측 불가이지 0 건이 아니다. */
    CLAIM_REFUND_RECORDING_OBSERVATION_UNAVAILABLE("ORDER_061", "환불 기록 현황을 확인할 수 없습니다. 잠시 후 다시 시도해 주세요.", HttpStatus.SERVICE_UNAVAILABLE),
    /**
     * 수동 환불 확정 (#17 A3 · #693) — payment 가 이 클레임의 외부 확인 환불을 지금은 기록하지 못했다(UNCONFIRMED). 확정하지 않는다. 코드는 하나이고 {@code %s} 는
     * 안내 묶음(대기 중 · 다른 환불 진행 중 · 환불 방법 불일치 · 봉인 · 결제 기록 이상 · 대조 불가 · 근거 불일치 · 환불일 범위 밖)별 운영자 문장이다 —
     * {@code ClaimRefundConfirmationPaymentProcessor} 가 고른다. 결제 쪽 사유 코드는 싣지 않는다. 가상계좌 · USD · 결제키 없는 결제(대조 불가)도 이 코드로 막히고,
     * {@code order.claim.unreconciled-refund} 가 켜져 있으면 문장이 결제사 밖 환불의 근거(환불일 · 이체 확인번호) 입력을 안내한다 (#879).
     */
    REFUND_CONFIRMATION_UNVERIFIED("ORDER_062", "결제 기록에서 이 환불을 확인하지 못해 환불 완료로 확정하지 않았습니다. %s", HttpStatus.CONFLICT),
    /**
     * 수동 환불 확정 (#17 A3 · #693) — payment 판정을 받지 못했다(UNAVAILABLE — 결제사 조회 장애 · 전송 실패 · 시간 초과 · 서킷 열림 · 계약 위반 · 호출 예외). 확정하지 않는다.
     * 시간 초과는 payment 에 이미 기록됐을 수 있다(order read timeout 10초 &lt; payment 최악 약 18초) — 같은 동작을 다시 하면 payment 가 기록된 결과로 답해 확정이 끝난다.
     */
    REFUND_CONFIRMATION_CHECK_UNAVAILABLE("ORDER_063", "지금은 결제 기록을 확인할 수 없어 환불 완료로 확정하지 않았습니다. 결제 쪽에는 기록됐을 수 있으니 잠시 뒤 같은 동작을 "
        + "다시 해 주세요.", HttpStatus.SERVICE_UNAVAILABLE),

    MANUAL_REFUND_OBSERVATION_UNAVAILABLE("ORDER_064", "수동 환불 대사 목록을 확인할 수 없습니다. 잠시 후 다시 시도해 주세요.",
        HttpStatus.SERVICE_UNAVAILABLE),
    /** 고객 주문 생성에서 SKU 판매가의 유효 통화가 USD다 (#20). */
    USD_CHECKOUT_UNAVAILABLE("ORDER_065", "현재 USD 주문을 접수할 수 없습니다.", HttpStatus.CONFLICT),

    CONTRIBUTION_SOURCE_QUERY_INVALID("ORDER_066", "공헌이익 원천 조회의 기간, 페이지 크기 또는 커서가 올바르지 않습니다.", HttpStatus.BAD_REQUEST),
    CONTRIBUTION_SOURCE_INCONSISTENT("ORDER_067", "공헌이익 원천으로 제공할 수 없는 주문 기록이 있습니다.", HttpStatus.INTERNAL_SERVER_ERROR),
    CONTRIBUTION_SOURCE_UNAVAILABLE("ORDER_068", "공헌이익 주문 원천을 지금은 불러올 수 없습니다.", HttpStatus.SERVICE_UNAVAILABLE),

    OVERDUE_FULFILLMENT_QUERY_INVALID("ORDER_069", "출고 후보의 승인 시각 범위 또는 반환 상한이 올바르지 않습니다.", HttpStatus.BAD_REQUEST),
    OVERDUE_FULFILLMENT_QUERY_UNAVAILABLE("ORDER_070", "출고 후보를 지금은 불러올 수 없습니다. 잠시 후 다시 시도해 주세요.",
        HttpStatus.SERVICE_UNAVAILABLE),
    /** 회원 범위 주문 · 클레임 상태 관측(#884 BE-2) 조회 · 트랜잭션 실패 — 관측 불가를 0 건으로 보이지 않게 503 으로 낸다. */
    MEMBER_ORDER_OBSERVATION_UNAVAILABLE("ORDER_071", "회원의 주문 · 클레임 현황을 지금은 확인할 수 없습니다. 잠시 후 다시 시도해 주세요.",
        HttpStatus.SERVICE_UNAVAILABLE),
    /** 미처리 반품 검토 후보 internal 조회(#224)의 접수 시각 범위 · 반환 상한 오류. */
    UNRESOLVED_RETURN_REVIEW_QUERY_INVALID("ORDER_072", "반품 검토 후보의 접수 시각 범위 또는 반환 상한이 올바르지 않습니다.", HttpStatus.BAD_REQUEST),
    /** 미처리 반품 검토 후보 조회 · 트랜잭션 실패 — 조회 불가를 0 건으로 보이지 않게 503 으로 낸다. */
    UNRESOLVED_RETURN_REVIEW_QUERY_UNAVAILABLE("ORDER_073", "반품 검토 후보를 지금은 불러올 수 없습니다. 잠시 후 다시 시도해 주세요.",
        HttpStatus.SERVICE_UNAVAILABLE),
    /**
     * 주문 정리 (#695 PR-2) — 정리 방법을 정할 수 없다. 주문이 결제 대기 · 만료이거나, 상품 준비중 · 취소 완료인데 일부 수량만 취소됐거나, 출고 전 상태에 출고 증거(출고 · 배송 완료 시각)가 있거나,
     * 취소 수량이 맞지 않거나(데이터 이상), 같은 주문의 다른 취소가 아직 열려 있다. 반품(#695 PR-4)은 주문이 반품 요청 · 배송 완료 · 구매 확정 · 반품 완료 밖이거나,
     * 배송 완료 · 구매 확정인데 다른 반품이 열려 있거나, 반품 완료인데 일부 수량만 환불됐거나, 반품 수량이 맞지 않을 때다.
     * 미리보기의 {@code ORDER_NOT_SETTLEABLE} · {@code OTHER_CANCELLATION_OPEN} 과 짝이다.
     * 개발자 런북({@code deploy-guide.md} "결제 후 취소 정리 불가 수습 (#695)")으로 정리한다.
     */
    CLAIM_ORDER_SETTLEMENT_NOT_DECIDABLE("ORDER_074", "이 주문은 정리 방법을 정할 수 없습니다. 같은 주문의 다른 취소 · 반품이 끝났는지 확인하고, 계속되면 시스템 관리자에게 확인을 요청해 주세요.",
        HttpStatus.CONFLICT),
    /**
     * 주문 정리 (#695 PR-2) — 결제 기록 · 주문 금액 · 기록된 환불 합계가 맞지 않는다(결제 기록 없음 · 결제 아이디 · 통화 · 금액 불일치). 저장하지 않는다.
     * 미리보기의 {@code REFUND_TOTAL_MISMATCH} 와 짝이다.
     */
    CLAIM_ORDER_SETTLEMENT_REFUND_MISMATCH("ORDER_075", "결제 기록과 환불 합계가 맞지 않아 주문을 정리할 수 없습니다. 시스템 관리자에게 확인을 요청해 주세요.",
        HttpStatus.CONFLICT),
    /**
     * 주문 정리 (#695 PR-2) — 잠근 주문의 상태가 화면에서 본 주문 상태({@code expectedOrderStatus})와 다르거나, 서버가 다시 판정한 정리 방법이 화면에서 본 정리 방법
     * ({@code expectedAction})과 다르다 — 그 사이 주문 · 클레임이 바뀌었다. 미리보기를 다시 받는다.
     */
    CLAIM_ORDER_SETTLEMENT_ACTION_CHANGED("ORDER_076", "정리 방법이 화면에서 본 것과 달라졌습니다. 새로고침해 정리 방법을 다시 확인해 주세요.", HttpStatus.CONFLICT),
    /**
     * 주문 정리 (#695 PR-2) — 기능 플래그({@code order.claim.order-settlement.enabled})가 꺼져 있거나, 결정 이력 저장이 DB 제약에 막혔다(운영 DDL
     * {@code claim-decision-order-settlement.sql} 미적용 의심 — 저장 0건, ERROR 로그). 운영 DDL 적용 → 배포 → 플래그 켜기 순서다.
     */
    CLAIM_ORDER_SETTLEMENT_UNAVAILABLE("ORDER_077", "주문 정리를 지금 사용할 수 없습니다. 시스템 관리자에게 확인해 주세요.", HttpStatus.SERVICE_UNAVAILABLE),
    /**
     * 결제 후 취소 거절 (#17 A4 · #795 D5) — payment 무환불 판정이 "결제사 잔액으로 대조할 수 없는 결제(가상계좌 · 해외 통화 · 결제키 없음)"라고 답했다
     * ({@code PG_CHECK_UNSUPPORTED} → 어댑터가 {@code UNVERIFIABLE} 로 옮긴다). '환불 없음' 수동 확정이 켜져 있을 때만 이 코드이고 화면은 수동 확정 폼을 연다.
     * 꺼져 있으면 기존 {@code ORDER_053} 그대로다({@code order.claim.manual-no-refund.enabled}).
     */
    CANCELLATION_REJECTION_UNVERIFIABLE("ORDER_078", "이 결제는 결제사 조회로 환불 여부를 확인할 수 없는 결제(가상계좌 · 해외 통화 등)라 일반 취소 거절로 닫을 수 없습니다. "
        + "결제사 관리자 화면에서 이 취소의 환불이 없었음을 확인한 뒤 '환불 없음 수동 확정'으로 거절해 주세요.", HttpStatus.CONFLICT),
    /**
     * '환불 없음' 수동 확정 (#795) — payment 가 수동 무환불 봉인을 지금은 하지 못했다(UNCONFIRMED). 취소를 거절하지 않는다. 코드는 하나이고 {@code %s} 는 안내 묶음
     * (환불 진행 중 · 결제사 조회 가능 · 결제 쪽 기록과 다름 · 요청 거절 · 결제 기록 이상)별 운영자 문장이다 — {@code ClaimManualNoRefundProcessor} 가 고르고, 결제 쪽이 이미
     * 봉인했으면 그 사실을 덧붙인다. 결제 쪽 사유 코드는 싣지 않는다({@code ORDER_062} 선례).
     */
    NO_REFUND_CONFIRMATION_UNVERIFIED("ORDER_079", "'환불 없음'으로 확정하지 못해 취소를 거절하지 않았습니다. %s", HttpStatus.CONFLICT),
    /**
     * '환불 없음' 수동 확정 (#795) — payment 봉인 결과를 받지 못했다(UNAVAILABLE — 전송 실패 · 시간 초과 · 5xx · 서킷 열림 · 계약 위반 · 호출 예외). 거절하지 않는다.
     * <b>결제 쪽에는 봉인과 근거가 이미 기록됐을 수 있다</b> — payment 는 재호출을 최초 근거(행위자 · 출처 · 메모)와 정확히 대조하므로 같은 대표가 메모를 바꾸지 않고
     * 다시 보내야 수렴한다. 메모를 바꾸면 {@code ORDER_079}(결제 쪽 기록과 다름)다.
     */
    NO_REFUND_CONFIRMATION_CHECK_UNAVAILABLE("ORDER_080", "지금은 결제 쪽 결과를 확인할 수 없어 취소를 거절하지 않았습니다. 결제 쪽에는 기록됐을 수 있으니 메모를 바꾸지 말고 "
        + "같은 내용으로 잠시 뒤 다시 시도해 주세요.", HttpStatus.SERVICE_UNAVAILABLE),
    /**
     * '환불 없음' 수동 확정 (#795) — 기능 플래그({@code order.claim.manual-no-refund.enabled})가 꺼져 있다. payment 를 부르지 않고 아무것도 바꾸지 않는다.
     * payment 근거 DDL 확인 → order 배포 → FE 배포 → 켜기 순서다.
     */
    NO_REFUND_CONFIRMATION_DISABLED("ORDER_081", "'환불 없음' 수동 확정을 지금 사용할 수 없습니다. 시스템 관리자에게 확인해 주세요.", HttpStatus.SERVICE_UNAVAILABLE),
    /** 반복 취소 회원 internal 조회(#224)의 접수 시각 범위 · 취소 주문 수 하한 · 회원 커서 · 반환 상한 오류. 값은 싣지 않는다. */
    REPEATED_CANCELLATION_MEMBER_QUERY_INVALID("ORDER_082", "반복 취소 회원 조회의 접수 시각 범위, 취소 주문 수 하한, 커서 또는 반환 상한이 올바르지 않습니다.",
        HttpStatus.BAD_REQUEST),
    /** 반복 취소 회원 조회 · 트랜잭션 실패 — 조회 불가를 0 명으로 보이지 않게 503 으로 낸다. */
    REPEATED_CANCELLATION_MEMBER_QUERY_UNAVAILABLE("ORDER_083", "반복 취소 회원을 지금은 불러올 수 없습니다. 잠시 후 다시 시도해 주세요.",
        HttpStatus.SERVICE_UNAVAILABLE),
    /** 고액 주문 검토 후보 internal 조회(#224)의 주문 생성 시각 범위 · 통화별 금액 하한 · 주문 커서 · 반환 상한 오류. 값은 싣지 않는다. */
    HIGH_VALUE_ORDER_REVIEW_QUERY_INVALID("ORDER_084", "고액 주문 검토 후보의 주문 시각 범위, 금액 하한, 커서 또는 반환 상한이 올바르지 않습니다.", HttpStatus.BAD_REQUEST),
    /** 고액 주문 검토 후보 조회 · 트랜잭션 실패 — 조회 불가를 0 건으로 보이지 않게 503 으로 낸다. */
    HIGH_VALUE_ORDER_REVIEW_QUERY_UNAVAILABLE("ORDER_085", "고액 주문 검토 후보를 지금은 불러올 수 없습니다. 잠시 후 다시 시도해 주세요.",
        HttpStatus.SERVICE_UNAVAILABLE),
    /** 같은 배송지 묶음 internal 조회(#224)의 주문 생성 시각 범위 · 회원 수 하한 · 주문 커서 · 반환 상한 오류. 값은 싣지 않는다. */
    SHARED_SHIPPING_ADDRESS_GROUP_QUERY_INVALID("ORDER_086", "같은 배송지 묶음의 주문 시각 범위, 회원 수 하한, 커서 또는 반환 상한이 올바르지 않습니다.", HttpStatus.BAD_REQUEST),
    /** 같은 배송지 묶음 조회 · 트랜잭션 실패 — 조회 불가를 0 건으로 보이지 않게 503 으로 낸다. */
    SHARED_SHIPPING_ADDRESS_GROUP_QUERY_UNAVAILABLE("ORDER_087", "같은 배송지 묶음을 지금은 불러올 수 없습니다. 잠시 후 다시 시도해 주세요.",
        HttpStatus.SERVICE_UNAVAILABLE),

    /** 코드 접두어 없는 검증 메시지 · 역직렬화 실패의 폴백. */
    INVALID_REQUEST("ORDER_100", "요청 값이 올바르지 않습니다.", HttpStatus.BAD_REQUEST),
    /** 타입 불일치 — {@code Idempotency-Key} 가 UUID 가 아닌 경우도 여기다. */
    PARAMETER_TYPE_INVALID("ORDER_198", "요청 파라미터 형식이 올바르지 않습니다.", HttpStatus.BAD_REQUEST),
    /** 필수 파라미터 · 헤더 누락 — {@code Idempotency-Key} 헤더가 없는 경우도 여기다. */
    PARAMETER_REQUIRED("ORDER_199", "필수 요청 파라미터가 없습니다.", HttpStatus.BAD_REQUEST);

    private final String code;
    private final String message;
    private final HttpStatus httpStatus;
}
