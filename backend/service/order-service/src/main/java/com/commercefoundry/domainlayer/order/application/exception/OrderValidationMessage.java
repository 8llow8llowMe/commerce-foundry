package com.commercefoundry.domainlayer.order.application.exception;

/**
 * 주문 요청 검증 메시지 — {@code "ORDER_1xx:사용자 메시지"} ({@code coding-conventions.md} §8-2). 컨트롤러 · DTO 는 이 상수만 참조한다.
 * 대역 끝 198 · 199 는 {@link OrderErrorCode} 의 타입 불일치 · 필수 파라미터 누락이다 — {@code Idempotency-Key} 헤더도 그 둘로 답한다.
 */
public final class OrderValidationMessage {

    public static final String ITEMS_REQUIRED = "ORDER_101:items 는 1개 이상이어야 합니다.";
    public static final String ITEMS_SIZE_MAX = "ORDER_102:items 는 최대 50개입니다.";
    public static final String ITEM_REQUIRED = "ORDER_103:items 의 항목은 비어 있을 수 없습니다.";
    public static final String SKU_ID_REQUIRED = "ORDER_104:skuId 는 필수입니다.";
    public static final String SKU_ID_POSITIVE = "ORDER_105:skuId 는 양수여야 합니다.";
    public static final String QUANTITY_REQUIRED = "ORDER_106:quantity 는 필수입니다.";
    public static final String QUANTITY_RANGE = "ORDER_107:quantity 는 1 이상 99 이하여야 합니다.";
    public static final String CUSTOM_OPTIONS_SIZE_MAX = "ORDER_108:customOptions 는 최대 20개입니다.";
    public static final String CUSTOM_OPTION_REQUIRED = "ORDER_109:customOptions 의 항목은 비어 있을 수 없습니다.";
    public static final String CUSTOM_OPTION_KEY_DUPLICATED = "ORDER_110:customOptions 의 fieldKey 가 중복되었습니다.";
    public static final String FIELD_KEY_REQUIRED = "ORDER_111:fieldKey 는 필수입니다.";
    public static final String FIELD_KEY_PATTERN = "ORDER_112:fieldKey 는 영문 소문자로 시작하는 영문 · 숫자 · 밑줄 50자 이하여야 합니다.";
    public static final String VALUE_REQUIRED = "ORDER_113:value 는 필수입니다.";
    public static final String VALUE_LENGTH_MAX = "ORDER_114:value 는 500자 이하여야 합니다.";
    public static final String DESTINATION_REQUIRED = "ORDER_116:배송지는 필수입니다.";
    public static final String RECIPIENT_NAME_REQUIRED = "ORDER_117:recipientName 은 필수입니다.";
    public static final String RECIPIENT_NAME_LENGTH_MAX = "ORDER_118:recipientName 은 50자 이하여야 합니다.";
    public static final String RECIPIENT_PHONE_REQUIRED = "ORDER_119:recipientPhone 은 필수입니다.";
    public static final String RECIPIENT_PHONE_FORMAT = "ORDER_120:recipientPhone 은 공백·하이픈을 제외하고 국내는 0으로 시작하는 9~11자리, 해외는 선택적 +와 숫자 7~15자리여야 합니다.";
    public static final String COUNTRY_CODE_REQUIRED = "ORDER_121:countryCode 는 필수입니다.";
    public static final String COUNTRY_CODE_FORMAT = "ORDER_122:countryCode 는 ISO 3166-1 alpha-2 대문자 2자여야 합니다.";
    public static final String POSTAL_CODE_REQUIRED = "ORDER_123:국내(KR) 배송지는 postalCode 가 필수입니다.";
    public static final String POSTAL_CODE_FORMAT = "ORDER_124:postalCode 형식이 올바르지 않습니다. 국내(KR)는 숫자 5자리, 해외는 영문 · 숫자 · 공백 · 하이픈 20자 이하입니다.";
    public static final String ADDRESS_LINE1_REQUIRED = "ORDER_125:addressLine1 은 필수입니다.";
    public static final String ADDRESS_LINE1_LENGTH_MAX = "ORDER_126:addressLine1 은 200자 이하여야 합니다.";
    public static final String ADDRESS_LINE2_LENGTH_MAX = "ORDER_127:addressLine2 는 200자 이하여야 합니다.";
    public static final String DELIVERY_MEMO_LENGTH_MAX = "ORDER_128:deliveryMemo 는 200자 이하여야 합니다.";
    public static final String EXPECTED_TOTAL_AMOUNT_REQUIRED = "ORDER_129:expectedTotalAmount 를 보낸다면 amount 는 필수입니다.";
    public static final String EXPECTED_TOTAL_AMOUNT_NON_NEGATIVE = "ORDER_130:expectedTotalAmount.amount 는 0 이상이어야 합니다.";
    public static final String EXPECTED_TOTAL_CURRENCY_REQUIRED = "ORDER_131:expectedTotalAmount 를 보낸다면 currency 는 필수입니다.";
    /** 맞춤 제작 필수 항목이 요청에 없다. 입력값은 싣지 않는다. */
    public static final String CUSTOM_ORDER_FIELD_REQUIRED = "ORDER_132:필수 입력입니다.";
    /** 상품 항목 정의에 없는 fieldKey. */
    public static final String CUSTOM_ORDER_FIELD_UNKNOWN = "ORDER_133:정의되지 않은 입력 항목입니다.";
    /** NUMBER 항목인데 값이 숫자가 아니다. */
    public static final String CUSTOM_ORDER_NUMBER_FORMAT = "ORDER_134:숫자를 입력해 주세요.";
    /** NUMBER 최소 · 최대를 벗어났다. */
    public static final String CUSTOM_ORDER_NUMBER_RANGE = "ORDER_135:허용 범위를 벗어났습니다.";
    /** NUMBER 증분에 맞지 않는다. */
    public static final String CUSTOM_ORDER_NUMBER_STEP = "ORDER_136:증분 단위에 맞지 않습니다.";
    /** TEXT 최대 글자 수를 넘었다. */
    public static final String CUSTOM_ORDER_TEXT_LENGTH = "ORDER_137:최대 글자 수를 넘었습니다.";

    public static final String CITY_REQUIRED = "ORDER_138:해외 배송지는 city 가 필수입니다.";
    public static final String CITY_LENGTH_MAX = "ORDER_139:city 는 100자 이하여야 합니다.";
    public static final String STATE_PROVINCE_LENGTH_MAX = "ORDER_140:stateProvince 는 100자 이하여야 합니다.";
    public static final String ORDER_ID_POSITIVE = "ORDER_141:orderId 는 양수여야 합니다.";
    public static final String MEMBER_ID_POSITIVE = "ORDER_142:memberId 는 양수여야 합니다.";
    /** 자유 텍스트(배송지 · 맞춤 입력)의 제어 문자 · 깨진 문자 — PostgreSQL 이 NUL 을 거절해 선점 뒤 저장이 500 이 되는 것을 앞에서 막는다(#426). */
    public static final String TEXT_INVALID_CHARACTER = "ORDER_143:제어 문자(NUL · 개행 · 탭 등)나 깨진 문자를 쓸 수 없습니다.";
    public static final String PAGE_MIN = "ORDER_144:page 는 0 이상이어야 합니다.";
    public static final String SIZE_RANGE = "ORDER_145:size 는 1~100 이어야 합니다.";
    public static final String PERIOD_INVALID = "ORDER_146:기간의 시작(from)은 끝(to)보다 앞이어야 합니다.";
    public static final String STATUS_REQUIRED = "ORDER_147:바꿀 상태(status)를 골라 주세요.";
    public static final String REASON_LENGTH_MAX = "ORDER_148:사유는 200자 이하여야 합니다.";
    public static final String ORDER_IDS_SIZE = "ORDER_149:주문은 1~100개까지 한 번에 바꿀 수 있습니다.";
    public static final String ORDER_IDS_DUPLICATE = "ORDER_150:같은 주문이 두 번 들어 있습니다.";
    public static final String REASON_INVALID_CHARACTER = "ORDER_151:사유에는 줄바꿈 · 탭 같은 제어 문자나 깨진 문자를 쓸 수 없습니다.";
    public static final String ORDER_ID_FORMAT = "ORDER_152:주문 아이디는 숫자 문자열이어야 합니다.";
    public static final String BULK_DELIVERED_NOT_ALLOWED = "ORDER_153:배송 완료는 사유와 함께 한 건씩 바꿉니다.";
    public static final String CANCEL_REASON_REQUIRED = "ORDER_154:취소 사유(reason)를 골라 주세요.";
    /** 출고 · 배송 완료 internal (#18) — delivery-service 의 송장(배송) 아이디. */
    public static final String DELIVERY_ID_REQUIRED = "ORDER_155:deliveryId 는 필수입니다.";
    public static final String DELIVERY_ID_FORMAT = "ORDER_156:deliveryId 는 long 범위의 양수 숫자 문자열이어야 합니다.";
    public static final String SHIPPED_AT_REQUIRED = "ORDER_157:shippedAt 은 필수입니다.";
    public static final String DELIVERED_AT_REQUIRED = "ORDER_158:deliveredAt 은 필수입니다.";
    /** 출고 · 배송 완료 시각 범위 (#18) — {@code OrderFulfillmentProcessor} 가 주문을 바꿀 때만 지금 시각과 견준다(이미 반영된 주문의 재시도는 보지 않는다). */
    public static final String SHIPPED_AT_OUT_OF_RANGE = "ORDER_159:shippedAt 은 지금으로부터 30일 전부터 5분 뒤 사이여야 합니다.";
    public static final String DELIVERED_AT_OUT_OF_RANGE = "ORDER_160:deliveredAt 은 지금으로부터 30일 전부터 5분 뒤 사이여야 합니다.";
    public static final String DELIVERED_AT_BEFORE_SHIPPED = "ORDER_161:deliveredAt 은 주문의 출고 시각(shippedAt)보다 앞설 수 없습니다.";

    public static final String PAYMENT_ID_POSITIVE = "ORDER_162:paymentId 는 양수여야 합니다.";

    private OrderValidationMessage() {
    }
    public static final String RETURN_ITEM_ID_REQUIRED = "ORDER_163:orderItemId 는 필수입니다.";
    public static final String RETURN_ITEM_ID_POSITIVE = "ORDER_164:orderItemId 는 양수여야 합니다.";
    public static final String CLAIM_PAGE_OFFSET_RANGE = "ORDER_167:page 와 size 의 곱은 2147483647 이하여야 합니다.";
    public static final String CLAIM_ID_POSITIVE = "ORDER_166:claimId 는 양수여야 합니다.";
    public static final String RETURN_REASON_REQUIRED = "ORDER_165:반품 사유(reason)는 필수입니다.";
    /** 반품 접수는 반품 사유 3종만 받는다 — 결제 후 취소 사유(ORDER_MISTAKE · PAYMENT_ISSUE · OTHER)는 클레임 사유에 함께 있지만 반품 API 로 받지 않는다 (#16 PR-2). */
    public static final String RETURN_REASON_INVALID = "ORDER_168:반품 사유(reason)는 CHANGE_OF_MIND, DEFECTIVE, WRONG_ITEM 중 하나여야 합니다.";
    /** 어드민 클레임 재시도의 화면 버전 (#17 A2b) — 상세 조회 응답의 {@code recovery.version} 을 그대로 보낸다. */
    public static final String CLAIM_EXPECTED_VERSION = "ORDER_169:expectedVersion 은 필수이며 0 이상이어야 합니다.";
    /** 수동 환불 확정 · 복원 생략 종결의 사유 (#17 A3). 길이는 {@link #REASON_LENGTH_MAX}, 제어 문자는 {@link #REASON_INVALID_CHARACTER} 다. */
    public static final String CLAIM_DECISION_REASON_REQUIRED = "ORDER_170:처리 사유(reason)를 적어 주세요.";
    /** 반품 승인 (#17 B2c-2) — 검수 뒤 재고로 되돌릴지 운영자가 반드시 고른다. */
    public static final String RETURN_RESTOCK_REQUIRED = "ORDER_171:재고로 되돌릴지(restock)를 골라 주세요.";
    /** 반품 승인 차감액 (#17 B2c-2) — 차감이 없으면 0 으로 보낸다. */
    public static final String RETURN_DEDUCTION_AMOUNT = "ORDER_172:deductionAmount 는 필수이며 amount 는 0 이상, currency 가 있어야 합니다.";
    /** 반품 승인 예상 환불액 (#17 B2c-2) — 화면에서 본 환불액(정책 금액 − 차감액)이다. */
    public static final String RETURN_EXPECTED_REFUND_AMOUNT = "ORDER_173:expectedRefundAmount 는 필수이며 amount 는 양수, currency 가 있어야 합니다.";
    /**
     * 고객 일부 취소 접수의 예상 환불액 (#684 PR-4b) — 미리보기(quotes)의 {@code refund.refundAmount} 를 그대로 보낸다(선택). 보낸다면 금액 · 통화가 다 있어야 한다.
     * 항목 칸은 반품 접수와 같은 코드를 쓴다 — items 101~103, orderItemId 163 · 164, quantity 106 · 107, 사유 154(전체 취소와 같다).
     */
    public static final String PARTIAL_CANCEL_EXPECTED_REFUND_AMOUNT = "ORDER_174:expectedRefundAmount 를 보낸다면 amount 는 1 이상, currency 가 있어야 합니다.";
    /**
     * 수동 환불 확정의 실제 환불 경로 (#693) — 문자열로 받아 검증한다(없음 · 형식 오류 모두 이 코드, enum 역직렬화 폴백 {@code ORDER_100} 으로 새지 않게).
     */
    public static final String CLAIM_REFUND_CHANNEL = "ORDER_175:환불 방법(channel)은 PG 또는 OFF_PG 중 하나를 골라 주세요.";
    /**
     * 주문 정리의 화면 주문 상태 (#695 PR-3) — 미리보기의 {@code orderStatus.code} 를 그대로 보낸다. 문자열로 받아 검증한다(없음 · 형식 오류 모두 이 코드,
     * enum 역직렬화 폴백 {@code ORDER_100} 으로 새지 않게 — {@link #CLAIM_REFUND_CHANNEL} 과 같다).
     */
    public static final String CLAIM_ORDER_SETTLEMENT_EXPECTED_ORDER_STATUS = "ORDER_176:주문 상태(expectedOrderStatus)는 미리보기에서 받은 주문 상태 코드를 그대로 보내 주세요.";
    /** 주문 정리의 화면 정리 방법 (#695 PR-3) — 미리보기의 {@code action.code} 를 그대로 보낸다. 검증 방식은 {@link #CLAIM_ORDER_SETTLEMENT_EXPECTED_ORDER_STATUS} 와 같다. */
    public static final String CLAIM_ORDER_SETTLEMENT_EXPECTED_ACTION = "ORDER_177:정리 방법(expectedAction)은 CANCEL_ORDER, RESUME_ORDER, KEEP_ORDER, "
        + "CLOSE_WITHOUT_RESTOCK, COMPLETE_RETURN, RESUME_DELIVERED 중 하나여야 합니다.";
    /**
     * '환불 없음' 수동 확정의 확인 출처 (#795) — 문자열로 받아 검증한다(없음 · 형식 오류 모두 이 코드, enum 역직렬화 폴백 {@code ORDER_100} 으로 새지 않게 —
     * {@link #CLAIM_REFUND_CHANNEL} 과 같다). 지금은 결제사 관리자 화면 확인({@code PG_CONSOLE}) 하나다.
     */
    public static final String CLAIM_NO_REFUND_EVIDENCE_SOURCE = "ORDER_178:확인 출처(evidenceSource)는 PG_CONSOLE 이어야 합니다.";
    /** '환불 없음' 수동 확정의 비가역 확인 (#795) — 결제 쪽 봉인은 되돌릴 수 없어 화면의 확인 체크를 true 로 보낸다. 없음 · false 모두 이 코드다. */
    public static final String CLAIM_NO_REFUND_IRREVERSIBLE_ACKNOWLEDGED = "ORDER_179:되돌릴 수 없다는 확인(irreversibleAcknowledged)에 동의해 주세요.";
    /**
     * 수동 환불 확정의 선택 근거 (#879) — 결제사 잔액으로 확인할 수 없는 결제를 결제사 밖으로 환불했을 때의 환불일 · 이체 확인번호다. 둘 다 없거나 둘 다 있어야 한다 —
     * 하나만 오면 빠진 칸의 코드로, 형식이 틀리면 그 칸의 코드로 답한다. 입력값을 메시지에 넣지 않는다.
     */
    public static final String CLAIM_REFUNDED_ON = "ORDER_180:환불일(refundedOn)은 이체 확인번호와 함께, 실제로 환불한 날짜를 YYYY-MM-DD 형식으로 입력해 주세요.";
    public static final String CLAIM_TRANSFER_REFERENCE = "ORDER_181:이체 확인번호(transferReference)는 환불일과 함께, 영문 · 숫자 · 하이픈(-) 1~50자로 "
        + "입력해 주세요(하이픈만으로는 안 됩니다). 계좌번호 · 고객 정보는 입력하지 마세요.";
    public static final String IDEMPOTENCY_KEY_FORMAT ="ORDER_198:Idempotency-Key 는 완전한 UUID 형식이어야 합니다.";
}
