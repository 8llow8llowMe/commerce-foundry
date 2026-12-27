# Order Flow Guide

저장된 최초 결제 반영 결과 조회(#14 · #308 C1a)는 [order-payment-result-guide.md](order-payment-result-guide.md)를 따른다.
현재 주문 상태와 독립적인 읽기 전용 원천 API이며, 주문 상태 전이·재고 복원·회신 소비를 추가하지 않는다.

> 주문 · 재고 · 배송 · 클레임의 **상태 전이** 정본이다. order-service / product-service(재고) / delivery-service 가
> 이 문서를 따르고, `/order-flow-guard` 스킬이 이 문서로 점검한다. 결제 상태는 `payment-guide.md` §5.

#20 A [USD 고정 가격 정책](usd-pricing-guide.md)은 확정했지만 가격행·명시 통화·nullable SKU는 구현 전 목표다.
현재 주문은 통화 없는 SKU 조회에서 통화를 추론하며 결제는 KRW만 허용한다. 미지정 요청을 KRW 기본값으로 재정의하지 않는다.
주문 생성은 v1 지문과 완료 재생을 유지하며 SKU 판매가에서 추론된 USD를 409 `ORDER_065`로 차단한다. 신규 USD 기능 개방은 별도 승인을 따른다.
배송 정책 통화 불일치 거절과 과거 거래 스냅숏·원승인 통화/금액은 유지한다.

## 1. 주문 상태

```text
PENDING_PAYMENT ──▶ PAID ──▶ PREPARING ──▶ SHIPPING ──▶ DELIVERED ──▶ PURCHASE_CONFIRMED
      │               │  └─▶ MAKING ─┘(주문 제작)            │
      ▼               ▼                                       ▼
   EXPIRED      CANCEL_REQUESTED ──▶ CANCELED         RETURN_REQUESTED ──▶ RETURNED

EXPIRED ──▶ PAID (결제 확인 + 재선점 + 확정 200 CONFIRMED)
PENDING_PAYMENT ──▶ CANCELED (결제 전 고객 취소, #16 — 선점 해제는 order-canceled 이벤트)
CANCEL_REQUESTED ──▶ PAID (취소 정리 — 열린 취소 없이 일부 수량만 환불, #684 §1-4. Order#settleCancellation 만)
CANCEL_REQUESTED ──▶ PAID · MAKING · PREPARING (결제 후 취소 거절 — 무환불이 확정된 거절만, 이력의 직전 상태로, #17 A4. Order#rejectCancellation 만)
RETURN_REQUESTED ──▶ DELIVERED (반품 정리 — 열린 반품 없이 일부만 환불 · 전부 거절, #17 B1. Order#settleReturn 만)
```

| 상태 | 뜻 | 누가 바꾸나 |
|------|-----|-------------|
| `PENDING_PAYMENT` | 주문 생성, 결제 대기 (재고 선점 중) | 고객 |
| `EXPIRED` | 결제 없이 선점 시간 초과 | 스케줄러 |
| `PAID` | 결제 완료 | payment-service (internal) |
| `MAKING` | 맞춤 제작 중 — `store.features.custom-order` 가 켜진 상품만 | 어드민 |
| `PREPARING` | 출고 준비 | 어드민 |
| `SHIPPING` | 송장 등록, 배송 중 | delivery-service (internal 출고 반영, #18 — §4) |
| `DELIVERED` | 배송 완료 | delivery-service (internal 배송 완료 반영, #18 — §4). 어드민 수동 완료(사유 필수, #17)는 예외 경로 |
| `PURCHASE_CONFIRMED` | 구매 확정 (고객 확정 또는 N일 경과 자동) | 고객 / 스케줄러 |
| `CANCEL_REQUESTED` → `CANCELED` | 출고 전 취소 (환불 포함) — 환불이 기록된 취소 수량이 주문 전 수량일 때 | 고객 요청 → 환불 확정 시 자동(#16 PR-2, 어드민 승인 단계 없음). 환불 실패 · 미확정은 운영자(#17) |
| `CANCEL_REQUESTED` → `PAID` | 취소 정리 — 열린 취소(환불 대기 · 환불 실패) 없이 일부 수량만 환불됐을 때. 남은 수량을 출고한다 | 부분 취소 처리(#684, §1-4) — `Order#settleCancellation` 만. `changeStatus(PAID)` 는 도메인이 거절하고 어드민 상태 변경(PATCH)은 `ORDER_023` |
| `CANCEL_REQUESTED` → `PAID` · `MAKING` · `PREPARING` | 결제 후 취소 거절 — 환불이 결제사에서 종결 거절됐고 payment 무환불 판정이 `NO_REFUND_CONFIRMED` 일 때만, 상태 이력 최신 행의 직전 상태로 돌아간다 | 대표(#17 A4) — `Order#rejectCancellation` 만. `changeStatus` 는 도메인이 거절하고 어드민 상태 변경(PATCH)은 `ORDER_023` |
| `PENDING_PAYMENT` → `CANCELED` | 결제 전 취소 (환불 없음, 선점 해제) | 고객 (#16) |
| `RETURN_REQUESTED` → `RETURNED` | 배송 후 반품 (회수 후 환불) — 환불이 기록된 반품 수량이 주문 전 수량일 때 | 고객 요청 → 어드민 승인 · 환불(#17 B2) |
| `RETURN_REQUESTED` → `DELIVERED` | 반품 정리 — 열린 반품(접수 · 승인 · 환불 실패) 없이 일부만 환불됐거나 전부 거절됐을 때. 배송 완료 시각은 그대로다 | 반품 처리(#17 B2) — `Order#settleReturn` 만. 어드민 상태 변경(PATCH)은 `ORDER_023` |

### 1-1. 전이 규칙 (필수)

- **상태는 도메인 메서드로만 바꾼다** — `order.markPaid(...)`, `order.startPreparing()`, `order.ship(...)`.
  허용 전이 표를 도메인 안에 두고, 표에 없는 전이는 `ORDER_STATUS_TRANSITION_INVALID` 로 거절한다.
- 엔티티에 `setStatus()` 를 두지 않는다. 어드민의 "상태 변경" API 도 도메인 메서드를 거친다 — `Order.changeStatus`(표 검사) 앞에서 `AdminStatusChangePolicy` 가
  어드민이 직접 바꾸는 전이만 허용한다(결제 완료 → 제작 중 · 상품 준비중, 제작 중 → 상품 준비중, 배송 중 → 배송 완료). 결제 · 만료 · 출고(송장) · 취소 · 반품은
  각자의 흐름이 바꾸고, 어드민 화면에서 누르면 `ORDER_023` 이다 (#17, `api-design-guide.md` §2-16).
- **고객 취소 가능 범위**: 결제 전 `PENDING_PAYMENT`(바로 `CANCELED`, #16 PR-1) · 결제 뒤 `PAID` · `PREPARING` · `MAKING`(`order.cancellation.allow-while-making=true`
  일 때만, 기본 false) → `CANCEL_REQUESTED`(환불 · 재고 복원과 함께, #16 PR-2). `SHIPPING` 부터는 반품 경로다. 만료(`EXPIRED`)는 취소할 것이 없어 409 `ORDER_020` 이다.
  **결제 후 취소는 재시도 스케줄러가 켜져 있을 때만 받는다**(`order.cancellation.retry.enabled`, 기본 false) — 꺼진 채 받으면 미확정 환불 · 복원이 영영 따라오지 않아
  "돈은 나갔는데 주문 · 재고가 남는" 상태가 된다. 닫혀 있으면 결제 후 상태의 취소는 접수 전에 503 `ORDER_035` 이고, 결제 전 취소와 이미 접수된 취소의 재요청(현재 상세 200)은 그대로다.
  고객 응답의 `cancelable`(주문 내역 · 상세)은 같은 판정 `OrderStatus#isCancelableByCustomer(allowWhileMaking, paidCancellationOpen)` 이다 — 결제 대기는 늘,
  결제 완료 · 상품 준비중은 게이트가 열렸을 때, 제작 중은 게이트 + 설정. 여기에 **거절된 결제 후 취소가 있으면 false** 다(#17 A4 PR-3) — 재취소 409 `ORDER_055` 와 같은
  판정 `Claim#blocksCustomerCancellation`(결정적 전체 취소 키의 거절된 취소)을 `OrderHistoryProcessor` 가 쓴다. 상태 판정이 false 거나 결제 대기면 클레임을 읽지 않고,
  상세는 주문 하나로, 내역은 상태 판정이 true 인 결제 후 주문만 모아 같은 한 질의(`ClaimRepositoryPort#findOrderIdsBlockingCustomerCancellation`)로 묻는다.
- **결제 후 취소** (#16 PR-2, 같은 `POST .../cancellation`): 어드민 승인 단계 없이 자동이다. 접수(tx1: 주문 행 잠금 · 클레임 목록 · 결제 완료 기록 대조 · 클레임 REQUESTED ·
  `CANCEL_REQUESTED` · `CUSTOMER` 이력) → 트랜잭션 밖 환불 → 환불이 확정되면 주문을 잠그고 취소 정리(`CANCELED` + `SERVICE` 이력 `CANCELLATION_REFUNDED`) → 재고 복원
  순서다(§5). 전체 취소는 **남은 수량 전부를 취소하는 클레임**이다(#684 PR-2, §1-4) — 선행 부분 취소가 없으면 전 항목 · 전 수량 · 결제 총액으로 전과 같다.
  응답은 그 시점 상세다 — 환불 확정이면 `CANCELED`, 미확정 · 거절이면 `CANCEL_REQUESTED`(200). 이미 취소 요청 · 취소 완료이고 전체 취소 클레임(결정적 키)이 있으면 다시 돌리지 않고
  현재 상세 200 이다(더블 클릭 — 잠금 · 버전 · 결정적 키에서 진 쪽도 다시 읽어 같으면 200, 다시 판정할 수 없으면 409 `ORDER_025`). 부분 취소만 열려 있는 취소 요청이면
  전체 취소를 받지 않는다(409 `ORDER_020`). 결제 완료 기록(`order_payment` PAID)이 없으면 500 `ORDER_033`, **정산된 취소 환불 합 + 이번 환불**이 승인 금액과 다르거나
  클레임 데이터 이상(결제 완료 주문의 열린 취소 · 수량 초과)이면 500 `ORDER_034` 로 접수하지 않는다.
  환불 거절 주문은 `CANCEL_REQUESTED` 로 남고 출고하지 않는다. 출구는 운영자 수동 환불 확정 · 재시도(#17 A1 · §5)와 **결제 후 취소 거절**(#17 A4)이다.
  취소 거절은 payment 무환불 판정이 `NO_REFUND_CONFIRMED` 일 때만 `Order#rejectCancellation` 으로 상태 이력의 직전 상태(결제 완료 · 제작 중 · 상품 준비중)로 돌린다
  — 돈이 나갔을 수 있으면(결과 미확인 `REFUND_UNCONFIRMED` 포함) 돌아가는 길은 없다. 표의 `CANCEL_REQUESTED → PAID` 중 부분 취소 정리(`Order#settleCancellation`)는
  **환불이 확정된 뒤**의 정리다(§1-4). 거절 API · 조건(R1~R8) · 순서 · 실패 코드는 §5 "결제 후 취소 거절 (#17 A4)" 이다. 거절된 취소가 있는 주문을 고객이 다시
  취소하면 409 `ORDER_055` 다(주문 상태 판정 뒤, 게이트 503 `ORDER_035` 앞).
- **결제 전 취소** (`Order#cancelBeforePayment`): 상태 · `CUSTOMER` 이력(사유 = 취소 사유 코드) · `order-canceled` outbox 를 한 트랜잭션으로 쓴다(§3-5).
  이미 취소됐으면 아무것도 쓰지 않고 성공이다. 읽은 뒤 결제 완료 · 만료가 먼저 커밋하면 `@Version` 비교로 롤백하고 다시 읽는다 — 취소 완료면 200,
  결제 완료 · 상품 준비중 · 제작 중이면 결제 후 취소로 넘기고(#16 PR-2), 그 밖(만료 등)은 409 `ORDER_020` 이다.
  **남는 경합**: payment-service 가 승인 직전 주문을 다시 확인한 뒤(`payment-guide.md` §6) 고객이 취소하면 PG 승인이 취소된 주문에 대해 끝날 수 있다 —
  PG 타임아웃으로 결제가 `UNKNOWN` · `IN_PROGRESS` 로 남은 채(주문은 결제 대기) 주문 내역에서 취소해도 같다 — 창이 분 단위다. 결제 → 주문 반영(#308)이
  `CANCELED` 주문의 결제 완료를 받으면 확정 · 재선점 없이 거절하고 전액 취소해야 한다(재선점은 결제 대기 · 만료 주문만, §3-4). 확정 뒤 `markPaid` 가 `CANCELED` 에 지면
  결제 후 복원(`stock-restorations`)으로 재고를 되돌린다 — product 는 확정된 선점의 해제 이벤트를 무시한다(§3-5).
- 결제 기한이 지났지만 만료 스윕 전인 결제 대기 주문도 고객이 취소할 수 있다 — `CANCELED` · 고객 사유로 남고, 이미 풀린 선점의 해제는 product 가 그대로 둔다(§3-5).
- 고객 구매 확정(`#16`)은 `PATCH /api/v1/orders/{orderId}/purchase-confirmation` 으로 본인 주문의 `DELIVERED → PURCHASE_CONFIRMED` 만 허용한다. 이미 확정된 주문의 반복 요청은 200 이고 이력을 더하지 않는다. 그 밖의 상태는 `ORDER_020` 409, 없거나 남의 주문은 `ORDER_001` 404 다. 상태와 `CUSTOMER` 이력은 한 트랜잭션으로 기록하고 재고·결제·배송에는 새 요청을 보내지 않는다. 자동 확정과 경합하면 버전 충돌 뒤 다시 읽어 확정됐으면 200 으로 돌려준다.
- 결제 전 취소는 #231 활성 시도 수를 돌려주지 않는다(창이 지나야 풀린다 — 취소 · 재주문 반복을 막는다). #426 결제 대기 수량 합은 취소 커밋과 함께 빠지지만,
  product 의 실제 선점 해제는 이벤트(비동기)라 그 사이 다시 주문하면 잠깐 재고 부족(`ORDER_016`)일 수 있다.
- 어드민의 결제 전 취소(#17 PR-2)도 `Order#cancelBeforePayment` 와 같은 트랜잭션의 `order-canceled` 를 쓴다 — 전이 표만 보는 일반 상태 변경으로 `CANCELED` 를
  만들지 않는다(선점이 TTL 까지 묶인다).
- **출고 · 배송 완료** (`Order#ship(shippedAt)` · `Order#deliver(deliveredAt)`, #18): 상품 준비중 → 배송 중은 `ship`, 배송 중 → 배송 완료는 `deliver` 로만 바꾸고
  `orders.shipped_at` · `orders.delivered_at`(timestamptz, nullable, 마이크로초로 자름)을 함께 채운다. `changeStatus(SHIPPING)` · `changeStatus(DELIVERED)` 는 도메인이 거절한다
  — 시각 없이 배송 중 · 배송 완료가 되지 않게. 어드민 수동 배송 완료(#17)도 `deliver(now)` 를 거쳐 `delivered_at` 을 채운다. 이미 그 뒤 상태면(`ship` 은 배송 중 ·
  배송 완료 · 구매 확정 · 반품, `deliver` 는 배송 완료 · 구매 확정 · 반품 — 전이 표에서 배송 중 · 배송 완료로부터 닿는 상태와 같고 `OrderTest` 가 표로 계산해 맞춘다)
  바꾸지 않은 값을 돌려주고 처음 시각을 덮지 않는다. 그 밖은 `ORDER_020` 이다 — 상품 준비중에서 바로 배송 완료하지 않는다. 취소 요청(`CANCEL_REQUESTED`) 주문도
  출고하지 않는다 — 먼저 취소를 처리한다. 취소 거절(취소 요청 → 직전 상태)은 `Order#rejectCancellation` 만 한다(위 "결제 후 취소"). 부분 취소가 정리돼 결제 완료로 돌아간 주문은
  남은 수량만 출고한다(§1-4).
  `delivered_at` 은 자동 구매 확정(#18 PR-C)의 기준이고 `idx_orders_status_delivered_at_id(status, delivered_at, id)` 로 읽는다.
  두 칸이 생기기 전에 배송 중 · 배송 완료가 된 주문은 **배포 전 운영 SQL(PR 본문)** 로 상태 이력 시각을 채운다 — 채우지 못한 행은 null 로 남을 수 있어
  상태와 묶는 check 를 두지 않는다.
- **출고 보류 취소가 있으면 주문 상태와 무관하게 출고 · 진행하지 않는다** (#695 PR-1) — 판정은 `Claim#holdsFulfillment()`: 열린 취소(환불 대기 `REQUESTED` · 환불 실패
  `REFUND_FAILED`)이거나 정리 불가로 닫힌 취소(`RESTORATION_FAILED` + `ORDER_STATUS_UNEXPECTED`, 상수 `Claim.ORDER_STATUS_UNEXPECTED` — 엔진의
  `OrderCancellationProcessor.ORDER_STATUS_UNEXPECTED` 와 같은 값을 `ClaimTest` 가 대조)다. 정상 흐름에서는 이런 취소의 주문이 취소 요청에 머물러 이미 막히지만, 엔진 밖 변경
  (운영 SQL 로 주문 상태를 고침)이나 회귀로 주문이 결제 완료 · 제작 중 · 상품 준비중에 있으면 **환불된 수량이 출고될 수 있어** 상태와 따로 본다.
  **보류 클레임(열린 취소 · 정리 불가)이 있을 때만** 막는다 — 정상 정산이 끝난 뒤(클레임 완료 · 주문 취소 완료) 운영 SQL 로 주문을 되돌린 경우는 잡지 못한다(후속 —
  "정산된 취소 수량 = 주문 수량인데 취소 완료 아님"도 보류에 넣는 안). 판정은 잠금 없이 읽으므로 판정 직후 정상 취소 접수가 커밋되면 `ORDER_025` 대신 020
  (환불 확인 필요)으로 보일 수 있다 — 어느 쪽이든 출고되지 않는다.
  - 출고 반영(`OrderFulfillmentProcessor#ship`): 상품 준비중 → 배송 중을 **실제로 바꿀 때만** 묻는다 — 이미 출고된 뒤의 재요청 200(멱등)은 그대로다. 보류면 409 `ORDER_020` 이고
    상태 이름 자리가 "환불 확인 필요"다(`OrderFulfillmentProcessor.FULFILLMENT_HOLD_STATUS_NAME`). 판정 순서는 상태 020 → 보류 020 → 시각 400 → 저장이다.
  - 어드민 상태 변경(`OrderAdminProcessor#changeStatus`, 단건 PATCH · 일괄이 같은 메서드): 목표가 제작 중 · 상품 준비중이면 같은 판정으로 409 `ORDER_020`(같은 문구)이다.
    정책 판정(023 · 024 · 표 밖 020 · 배송 완료 사유 027) 뒤, 이미 목표 상태(200 그대로)면 묻지 않는다. 배송 중 → 배송 완료는 이미 나간 물건이라 막지 않는다.
  - 질의는 `ClaimRepositoryPort#existsFulfillmentHoldingCancellation(orderId)` 한 번(항목 없음, `uk_claim_order_id_request_key` 앞 열 order_id)이고 상태 집합 ·
    코드는 도메인(`Claim.openCancellationStatuses()` · `Claim.ORDER_STATUS_UNEXPECTED`)이 준다 — 영속 계약(`ClaimCancellationPersistenceContract`, H2 · PostgreSQL)이 주문마다
    질의 결과 = 도메인 판정을 대조한다. 잠그지 않는다 — 판정 뒤 취소 접수 · 정리가 먼저 커밋하면 주문 버전 비교(409 `ORDER_025`)가 가른다.
  - 반품의 같은 실패(반품 `RESTORATION_FAILED(ORDER_STATUS_UNEXPECTED)`)는 넣지 않는다 — 반품은 이미 출고된 주문이라 출고와 무관하다(`holdsFulfillment` 은 취소 전용).
    수습은 같은 "주문 정리" API 다(#695 PR-4, §5 "반품 주문 정리").
  - 보류를 푸는 길은 클레임을 정리하는 것뿐이다. 정리 불가 취소의 어드민 수습은 #695 "주문 정리"(§5, PR-2 규칙 · PR-3 API)이고, API 가 켜지기 전에는 개발자 런북(`deploy-guide.md` "결제 후 취소 정리 불가
    수습 (#695)")을 따른다. **`orders.status` 를 SQL 로 고쳐 풀지 않는다** — 이 판정은 주문 상태를 보지 않으므로 고쳐도 풀리지 않고 돈 · 주문 · 재고만 더 갈라진다.
- 맞춤 제작 상품은 **제작 착수 후 단순 변심 취소 불가**가 일반적이다 — 정책 문구와 함께 스토어 설정으로 둔다.
- 상태 변경 이력은 `order_status_history` 에 남긴다 (언제, 누가, 이전 → 이후, 사유). 어드민이 바꾼 것은 관리자 ID 를 남긴다.

### 1-2. 동시성

- `EXPIRED → PAID`는 만료 후 결제 확인, 같은 주문의 재선점, 선점 확정의 **200 · CONFIRMED 응답**을 모두 확인한 경우에만 허용한다. 위 도식의 만료에서 PAID로 복귀하는 조건부 경로다 (`payment-guide.md` §6 · 이 문서 §3-4). 재선점 실패 시 전액 취소한다.
- **결제로 인한 결제 완료 전이는 `Order#markPaid(reservationId)` 하나다 (#308 PR-B1).** 결제 대기 · 만료 → `PAID` 이고 재고 선점 아이디를 확정 200 을 받은 선점으로 바꾼다 —
  그 밖의 상태(이미 결제 완료 · 취소 등)는 `OrderStatusTransitionException` 이다. 부르기 전에 진위 확인(payment 재조회) · 결제 대조 · 확정 200 을 끝낸다(§3-4).
  이력은 `OrderStatusHistory.changedByService(…, PAYMENT_APPROVED)`(주체 `SERVICE`), 결제 연결은 주문 행이 아니라 `orders.order_payment`(아래)에 남긴다.
  취소 요청 → `PAID` 는 결제가 아니라 부분 취소 정리이고 `Order#settleCancellation` 만 한다(§1-4) — 선점 · `order_payment` 를 건드리지 않는다.
  부르는 컨슈머(`payment-approved`)는 PR-B2 다 — 주문 상태 · 이력 · `order_payment` · inbox · 회신 outbox 를 한 트랜잭션으로 쓴다.
- **결제 반영 기록 `orders.order_payment`** (#308 PR-B1, `OrderPaymentRepositoryPort`) — 결제당 한 행(`uk_order_payment_payment_id`), 주문당 결제 완료 하나
  (`paid_order_id` 는 결과 `PAID` 일 때만 주문 아이디, 아니면 null — `uk_order_payment_paid_order_id`). 결과는 `PAID` 또는 거절 `REJECTED_*`(회신 reason
  `ORDER_CANCELED` · `ORDER_NOT_FOUND` · `PAYMENT_MISMATCH` · `STOCK_UNAVAILABLE` · `ALREADY_PAID` · `PAYMENT_NOT_DONE` 와 일대일)이고 금액 · 통화 · 승인 시각 ·
  확정 선점 · eventId 를 남긴다. `PAYMENT_NOT_DONE` 은 재조회가 DONE 이 아닌 경우(부분 취소 등 돈이 남은 상태 포함)용 값이고 판정은 PR-B2 다.
  **확정 선점(`stock_reservation_id`)은 `PAID` · `REJECTED_ORDER_CANCELED` 에만 기록한다**(`ck_order_payment_reservation_scope`) — 이중 결제에서 진 쪽(`ALREADY_PAID`)이
  이긴 결제가 확정한 같은 선점을 가리키면 PR-C 복원이 이긴 주문의 재고를 되돌려 초과 판매가 된다. `restoration_claim_id` · `restored_at` 은 확정 선점이 있는
  `REJECTED_ORDER_CANCELED`(확정 뒤 취소가 이긴 경합)에만 있고(`ck_order_payment_restoration_consistent`), PR-C1 은 `restoration_claim_id` 를 거절 기록 INSERT 때
  함께 넣고 `restored_at` 만 조건부 UPDATE(`… and restoration_claim_id is not null and restored_at is null`, 영향 행 수 확인)로 채운다(§3-6). 유니크 위반은 `OrderPaymentSaveException`(`PAYMENT_ALREADY_RECORDED` · `ORDER_ALREADY_PAID`, 같은 트랜잭션에 먼저 넣은 inbox 의
  중복은 `EVENT_ALREADY_PROCESSED`)으로 나오고 그 트랜잭션은 rollback-only 다 — 새 트랜잭션에서 다시 읽어 판정한다. 컨슈머 권장 순서는 주문 저장(`@Version` flush) →
  `order_payment` insert → inbox record → 회신 outbox 다.

- 주문 행에 `@Version` 을 둔다. 고객 취소와 어드민 출고 처리가 동시에 오면 하나만 성공해야 한다.
- **반품 상태를 바꾸는 트랜잭션은 주문 행을 먼저 잠근다 (#17 B2a)** — 고객 반품 접수(`findByIdAndMemberIdForUpdate`)와 같게, 반품 환불 기록(B2a) · 승인 · 거절(B2c) ·
  반품 수동 확정(B2b)은 `OrderRepositoryPort#findByIdForUpdate(orderId)`(NOWAIT)로 주문을 잡은 뒤 클레임 목록을 읽고 바꾼다. 클레임 행마다의 `@Version` 만으로는
  write skew 를 못 막는다 — "열린 반품이 없는데 `RETURN_REQUESTED` 에 멈춘 주문", "열린 `REQUESTED` 반품이 있는데 `DELIVERED` 로 돌아간 주문"이 생긴다.
  잠금에서 지면 기다리지 않고 잠금 예외다(반품 환불 기록은 503 `ORDER_036` → 같은 클레임 재전송, §5 B2a).
  **결제 후 취소도 같다(#684 PR-2)** — 한 주문에 취소 클레임이 여럿일 수 있어 환불 기록(tx2) · 수동 환불 확정이 주문을 먼저 NOWAIT 으로 잠근 뒤 클레임 목록으로 정리를
  판정한다. 접수(tx1)는 원래 주문 잠금이다. tx2 가 잠금에서 지면 503 `ORDER_036`(클레임은 lease 로 남아 스케줄러가 같은 클레임으로 다시 보낸다)이고, 수동 확정은 409 `ORDER_037` 이다.
  **결제 후 취소 거절(#17 A4)** 의 거절 기록(tx2)도 같은 순서다 — 주문을 먼저 NOWAIT 으로 잠근 뒤 같은 주문의 클레임 · 이력 · 결제 기록을 다시 읽어 판정한다(지면 409
  `ORDER_037`). 자격 확인(tx1)은 잠그지 않는다. 수동 환불 확정과 거절이 같은 순서(주문 → 클레임)로 잠가 서로 교착하지 않는다.
- 같은 결제 승인 이벤트는 다시 올 수 있다(릴레이 재발행 · 컨슈머 재전달) — inbox(`orders.processed_event`)가 같은 eventId 를 거르고, 다른 eventId 의 같은 결제는
  `order_payment.payment_id` 유니크가 막는다. 이미 그 결제로 `PAID` 이후 상태면 아무것도 바꾸지 않는다. 재전송 스케줄러는 없다(`payment-guide.md` §6).

### 1-3. 미결제 주문 만료 스윕 (#96)

- `OrderExpiryScheduler → OrderSchedulerUseCase → OrderSchedulerFacade → OrderExpiryProcessor` 순서다. `order.payment-expiry.sweep`의 기본값은 `enabled=true`, `interval=30s`, `batch-size=100`, `max-batches-per-run=10`이다. 간격은 양수 밀리초 이상, 건수는 각각 1–100·1–10이며 잘못된 설정은 기동을 막는다. 끄는 env 스위치는 두지 않고(product 선점 만료 스윕과 같다) 테스트 프로파일만 `enabled: false` 로 스케줄러를 끈다.
- 만료 스윕은 ShedLock을 쓰지 않는다 — 인스턴스마다 훑어도 같은 주문은 `@Version` 검사로 한 건만 커밋한다(product `StockReservationExpiryScheduler` 선례). `orders.shedlock`은 outbox 릴레이·정리와 결제 반영 재고 복원 전용 락에 쓰인다.
- 실행 시작 시각 하나(마이크로초로 자름 — DB `timestamp(6)` 판정과 도메인 `expire(now)` 판정을 같은 값으로)로 기한을 판정하고 `(payment_due_at, id)` 오름차순 키셋을 읽는다. 첫 배치와 다음 배치는 쿼리를 나눈다(null 커서를 `:after is null or …` 로 넘기면 PostgreSQL 이 파라미터 타입을 정하지 못한다). 다음 배치 쿼리는 OR 키셋 조건에 뜻이 같은 하한 `payment_due_at >= :afterDueAt` 을 더해 인덱스 range 시작점으로 쓴다. 조회는 아이디·기한만 투영해 out-port 가 `OrderExpiryCandidateQueryResult` 로 돌려주고, Processor 가 Facade 용 커서(`OrderExpiryCandidate`)로 바꾼다 — 다음 배치는 Processor 가 커서의 (기한, 아이디)를 풀어 넘긴다. `idx_orders_status_payment_due_at_id(status, payment_due_at, id)`를 사용한다. 처리 실패도 커서를 전진시켜 뒤 주문을 계속 처리하고, 다음 실행은 처음부터 읽어 실패 주문을 재시도한다.
- Facade는 트랜잭션 밖이고 각 주문은 별도 `REQUIRES_NEW`, 제한 5초다. 건별 트랜잭션에서 주문 전체를 재조회하고 도메인 `expire(now)`를 호출한다. 이는 서로 다른 주문을 배치 조립하는 N+1 조회가 아니라 주문별 원자적 전이 경계이며, 각 주문은 기존 집계 조회(주문·배송지·항목·입력) 4문장을 사용한다.
- 저장은 만료 전용 `OrderRepositoryPort.saveExpiry`다. 주문 헤더만 `@Version`을 포함해 `saveAndFlush`(merge의 `UPDATE … where version = ?`가 실제 보호)한 뒤 `SYSTEM`·`PAYMENT_TIMEOUT` 이력과 `order-expired` outbox를 같은 트랜잭션으로 넣는다. 배송지·항목·맞춤 입력을 다시 저장하지 않는다. 이미 만료·결제 완료·미래 기한이면 건너뛰고 동시 결제·중복 만료는 버전 충돌로 한쪽만 커밋한다. 이력·outbox 실패도 주문 상태와 함께 롤백한다. 버전 충돌(정상 경합)은 WARN, 그 밖의 실패는 ERROR 로 남기고 다음 주문으로 간다. ERROR 는 주문 아이디 · 예외 타입 · 루트 원인 타입과 `RedactedThrowable` 사본(타입 · 스택 프레임 · SQLState)만 남긴다 — 원래 예외를 넘기면 원인 사슬의 메시지(PostgreSQL `Failing row contains (...)` 같은 행 값)가 찍힌다(`coding-conventions.md` §8).
- 이벤트 계약은 §3-5다. `MESSAGING_ENABLED=false`여도 outbox를 저장하며 릴레이만 멈춘다. order-service가 `orders.outbox`·`orders.shedlock`과 미발행 수·나이 지표를 소유한다. inbox(`orders.processed_event`)는 결제 승인 컨슈머용으로 #308 PR-B1 에서 생겼다(만료 발행과 무관). 직접 HTTP 해제·커밋 후 보상·product 선점 TTL 유예 변경은 이 범위에 없다. 현재 product TTL 스윕은 안전망으로 유지한다.
- 운영 배포 전 Hibernate PostgreSQL 17 생성 스냅숏(`service/order-service/src/test/resources/ddl/order-schema.sql`)의 신규 인덱스·outbox·shedlock DDL을 적용한다. 신규 토픽과 DLT는 인프라가 미리 만들고, 메시징을 켜면 존재 여부를 확인한다. 이 변경에 FE HTTP 계약 영향은 없다.
- #308 PR-B1 이 더한 `orders.processed_event`(inbox) · `orders.order_payment` 도 같은 스냅숏에서 가져와 **DDL 적용 → 배포** 순서로 넣는다(`ddl-auto=none` 이라 앱이 만들지 않는다).
  order 의 `MESSAGING_ENABLED` 가 켜진 환경이면 `processed_event` 가 배포 전에 있어야 한다 — inbox 빈이 생겨 messaging-core 정리가 이 테이블을 지우려 하고, 없으면 주기마다
  정리 WARN 이 난다. `order_payment.result` 의 값 목록 check 는 Hibernate 가 이름 없이 만든다 — 결과 값을 더하면 그 check 를 지우고 다시 만드는 운영 DDL 이 필요하다.

### 1-4. 결제 후 부분 취소 (#684)

결제 완료 · 출고 전 주문에서 고객이 일부 항목 · 수량만 취소한다. 설계 정본은 #684 댓글 "설계 확정 (2026-11-27)" 이다. product-service 는 바꾸지 않는다 —
부분 취소 한도(`PAYMENT_017`) · 겹침(`PAYMENT_016`) · 클레임 아이디 멱등 복원이 이미 있다. payment-service 는 결제수단의 부분 취소 가능 여부를 저장 · 조회로 내보내는 것만
더한다(PR-3b, 결정 2026-11-28 — 불가 수단은 접수 때 거절). DDL 은 그 칸 하나(`payment.payment.partial_cancelable`, nullable)뿐이고 order DDL 은 없다.

PR 분할과 이 절의 범위:

| PR | 범위 | 상태 |
|----|------|------|
| PR-1 | 도메인 · 저장 기반 — 아래 상태 모델 · 산식 · 정리 판정 · 취소 수량 합 질의 | 완료 |
| PR-2 | 취소 엔진 일반화 — 부분 취소 뒤 전체 취소는 남은 금액만 환불, 클레임 아이디 재조회, tx2 가 `completeCancellation` 대신 정리 판정 → `settleCancellation`, 어드민 수동 확정 · 복원 생략 종결의 `PAID` 복귀(아래 "취소 엔진") | 완료 |
| PR-3 | 하류 수량 보정 — 반품 산식 · 반품 가능 수량(주문 − 취소 − 반품) · 피킹 스냅숏 잔여 수량 · 어드민 상세 `canceledQuantity` · 반품 정리 판정 입력 바꿔 넣기의 정책 오버로드(아래 "하류 수량"). **PR-4 보다 먼저 머지한다**(뒤집히면 초과 출고) | 완료 |
| PR-3b | 부분 취소 가능 여부 — payment 가 승인 응답의 토스 `isPartialCancelable` 을 `payment.partial_cancelable`(nullable, 운영 DDL 칸 추가 1건 · 백필 없음)에 저장하고 기존 internal 결제 조회 `GET /internal/v1/payments/{paymentId}` 의 `partialCancelable` 로 낸다. order 는 `PaymentQueryResult#partialCancelable` · `allowsPartialCancellation()`(null = 불가, fail-closed)까지만 — 호출부 · 접수 거절 · 오류 코드는 PR-4. 이벤트 · `order_payment` 에 싣지 않는다(order DDL 을 만들지 않으려고). 계약은 `payment-guide.md` §8 "부분 취소 가능 여부". **PR-4 보다 먼저 머지 · 배포한다** | 완료 |
| PR-4a | 접수 엔진 — UseCase `OrderPartialCancellationWebUseCase`(컨트롤러 없음) · 판정 · 결제수단 확인 · 접수 tx1 · 같은 키 재생 · 기존 엔진 진행, 플래그 `order.cancellation.partial-enabled`(기본 false), 오류 `ORDER_047`~`051` · `056`, 부분 취소 전용 전이 `Order#requestPartialCancellation`, 환불액을 직접 계산하는 팩토리 `Claim.requestPartialCancellation`, **머지 조건 ① 취소의 016 = 막힘 · ② 정리 불가 경보**(아래 "접수"). **PR-2 · PR-3 · PR-3b 뒤에 머지한다** — PR-2 전의 전체 취소 엔진은 총액 환불 · 결정적 키 재조회 · 무판정 취소 완료라 그 위에 부분 취소가 들어오면 돈 · 주문 · 재고가 갈라진다. 플래그 기본값만으로 막지 않는다 | 완료 |
| PR-4b | 고객 API `POST /api/v1/orders/{orderId}/partial-cancellations`(신규 201 · 재생 200, `Idempotency-Key` 는 반품 접수와 같은 UUID 36자, 요청 DTO 검증 `ORDER_174` 하나 신설 — 항목은 반품 접수 코드 재사용) · `.../quotes`(환불 미리보기 — 접수와 같은 판정 · 같은 산식, 쓰기 없음), 주문 상세 `partialCancelable`(결제수단은 보지 않음) · `items[].canceledQuantity`, 결제 검토 LOW-1(판정 · 결제수단 확인의 020 · 055 · 056 뒤 같은 키 재생), `ORDER_030` 문구에 취소 수량, `api-design-guide.md` §2-17 "고객 일부 취소" · FE 이슈(아래 "미리보기" · "고객 API"). **#684 를 닫는다** | 이 PR |

**상태 모델**

- 기존 `CANCEL_REQUESTED` 를 "취소 진행 중"으로 쓴다. 부분 취소 접수도 주문을 `CANCEL_REQUESTED` 로 바꾸고, 그동안 주문 전체의 출고가 보류된다(사용자 결정 Q3).
- 환불이 확정되면 **취소 정리**를 한다 — `CancellationRefundPolicy#outcome(order, claims)` 가 다음 상태를 판정하고 `Order#settleCancellation(outcome)` 이 바꾼다.
  - 환불이 기록된 취소(`Claim#isSettledCancellation` — `REFUNDED` · `RESTORATION_FAILED` · `COMPLETED`)의 수량 합이 모든 주문 수량이면 `CANCELED`
  - 열린 취소(`Claim#isOpenCancellation` — `REQUESTED` · `REFUND_FAILED`)가 남아 있으면 `CANCEL_REQUESTED` 유지(`STILL_REQUESTED`)
  - 그 밖(열린 취소 없이 일부만 환불)이면 `PAID` 로 돌아간다 — 이력 `SERVICE` · `PARTIAL_CANCELLATION_REFUNDED`(`OrderStatusHistory#cancellationSettled`).
    전량이면 기존과 같은 `CANCELLATION_REFUNDED` 다.
- `CANCEL_REQUESTED → PAID` 는 `settleCancellation` 만 한다. `changeStatus(PAID)` 는 도메인이 거절하고, 어드민 직접 전이 표(`AdminStatusChangePolicy`)에도 없어
  PATCH 는 `ORDER_023` 이다(전에는 표 밖이라 `ORDER_020`). 이미 목표 상태면 바꾸지 않은 값을 돌려준다 — 확정 반영 재시도가 안전하다.
  단 `PAID` 는 끝 상태가 아니다 — 정리 뒤 운영자가 상품 준비중으로 넘긴 주문에 같은 클레임의 복원 재시도 · 수동 확정이 정리를 다시 부르면 전이 예외다.
  그래서 정리는 **환불이 기록되는 전이**(환불 대기 · 환불 실패 → 환불 완료 — 자동 환불 확정 반영 · 수동 환불 확정)에서만 부르고, 복원 단계(환불 완료 → 완료 ·
  복원 실패 → 환불 완료 다시 시도 · 복원 생략 종결)에서는 부르지 않는다.
- `outcome` 은 데이터 이상을 판정하지 않고 `IllegalStateException` 을 던진다 — 취소에 잡힌 수량이 주문 수량을 넘음, 주문에 없는 항목, 열린 취소도 환불이 기록된
  취소도 없음(전부 거절은 취소 거절 전이 A4 몫이라 원래 상태를 알 수 없다). 다른 주문의 클레임은 `IllegalArgumentException` 이다.
  자동 반영은 반품 정리(§5 B2a · B2c-2 "fail-closed")와 같게 한다 — 예외로 tx2 를 통째로 되돌리지 않는다(환불은 이미 나갔다). 환불 기록은 남기고 클레임을
  `RESTORATION_FAILED`(`ORDER_STATUS_UNEXPECTED`)로, 주문은 그대로(`CANCEL_REQUESTED`) 둔다. 정리 전이 예외(예: 취소 완료 주문에 일부 수량 정리)도 같다.
  운영자 수동 확정은 운영자 앞이라 저장하지 않고 409 `ORDER_041` 이다.
- 판정 입력은 **주문 잠금 뒤 읽은 클레임 목록에 이번 클레임의 갱신 결과(환불 완료)를 바꿔 넣은 것**이다. 갱신 전 목록으로 판정하면 이번 클레임이 열린 취소로 보여
  `STILL_REQUESTED` 가 나오고, 열린 취소 없이 `CANCEL_REQUESTED` 에 멈춘 주문(남은 수량을 출고하지 못함)이 생긴다. 바꿔 넣기는 정책 오버로드
  `CancellationRefundPolicy#outcome(order, stored, recorded)`(목록에서 이번 클레임을 빼고 갱신 결과를 넣는다) 한 곳이 한다 — 부르는 쪽이 빠뜨릴 수 없게.
- 부분 취소 접수는 `PAID` 만 받는다(`OrderStatus#acceptsPartialCancellation`, 사용자 결정 Q1). 상품 준비중은 피킹 묶음이 수량을 스냅숏하고, 제작 중은 전체 취소만 받는다.

**항목 수량**

- 항목 상태 칸은 두지 않는다. 항목의 취소 수량 = 거절이 아닌 취소 클레임(`Claim#reservesCancellationQuantity`)의 `claim_item` 수량 합이다.
  열린 취소도 넣는다 — 빼면 같은 수량을 다시 접수해 이중 환불이 된다.
- 질의는 `ClaimRepositoryPort#sumCanceledQuantities(orderId)`(부분 취소 접수 · 반품 접수 · 어드민 상세) · `#sumCanceledQuantitiesByOrderIds(orderIds)`(피킹 잔여 수량,
  한 질의 · `OrderItemClaimQuantityQueryResult`)다. 빈 입력은 질의 없이 빈 맵이고, IN 절 길이는 부르는 쪽이 제한한다 — 피킹은 요청 상한 20건
  (`OrderPickingReadProcessor.MAX_ORDERS`, delivery 출고 묶음 상한과 같다) 안에서 찾은 주문만 묶는다.
- 수량 맵 팩토리 `Claim.requestCancellation(id, order, requestKey, quantities, …)` 로 항목별 수량을 받는다. 기존 전체 취소 팩토리는 이 팩토리에 위임한다.
- 고객 멱등 키가 결정적 전체 취소 키(`Claim.cancellationRequestKey(orderId)`)와 같으면 부분 취소로 받지 않는다(`Claim.isReservedCancellationKey`) — 같은 행
  (`uk_claim_order_id_request_key`)을 가리켜 전체 취소 재요청이 부분 취소 클레임을 "이미 접수된 전체 취소"로 읽는다.

**불변식 · 동시성**

- 주문당 열린 취소 클레임은 하나다. 접수는 주문 행 잠금(NOWAIT)과 상태 전이(`PAID → CANCEL_REQUESTED`, `@Version`)로 보장한다 — 열린 취소가 있으면 주문이 이미
  `CANCEL_REQUESTED` 라 두 번째 부분 취소는 접수 상태 판정에서 막힌다.

**환불 산식** (`CancellationRefundPolicy`, 주문 시점 스냅숏만 — §2 "클레임의 배송비 재부과는 주문 스냅숏으로")

- `refund(order, alreadyCanceled, toCancel) = due(before) − due(after)` 이고, `due` 는 남은 수량으로 받아야 할 금액(상품 + 배송비)이다. 원주문의 배송비는
  `총액 − 상품 합계`, 전부 취소면 0 이다.
- `breakdown(...)` 은 같은 값을 `RefundBreakdown(itemsAmount, shippingFeeRefund, shippingFeeRecharge, currency)` 로 나눈다 — `itemsAmount = items(before) − items(after)`,
  배송비 차이가 양수면 재부과(`shippingFeeRecharge`), 음수면 배송비 환불(`shippingFeeRefund`)이다. 내역 합은 늘 `refund` 와 같다.
- 부분 취소를 순서대로 다 하면 환불 합은 결제 총액과 같다(망원 합). 소액 항목 취소로 재부과가 취소 금액 이상이면 0 이하다 — `isPayable()` 이 false 이고 접수하지 않는다
  (PR-4 409 `ORDER_050`, 사용자 결정 Q2). 0 으로 깎거나 추가 결제를 받지 않는다.

**취소 엔진 (PR-2)** — `OrderCancellationProcessor` · `OrderCancellationPipelineProcessor` · `ClaimAdminRecoveryProcessor`. 새 오류 코드 · DDL 은 없다.

- **전체 취소 = 남은 수량 전부** — 접수(tx1)가 주문 잠금 뒤 이 주문의 클레임 목록을 읽어 `CancellationRefundPolicy#remaining` 으로 거절 밖 취소에 잡히지 않은 수량 전부 ·
  환불액 `due(before)` · 정산된 취소 환불 합을 낸다. 키는 그대로 결정적 전체 취소 키다(주문당 하나 — 남은 수량 전부라 그 뒤 결제 완료로 돌아가지 않는다).
  결제 대조(`ORDER_034`)는 `정산된 취소 환불 합 + 이번 환불 = 승인 금액`이다(망원 합). 결제 완료 주문에 열린 취소가 있거나 수량 초과 · 남은 수량 없음이면
  데이터 이상으로 `ORDER_034` 다. 예: A 40,000 · B 10,000 × 2(무료배송, 결제 60,000)에서 A 부분 취소 37,000(B 20,000 이 기준 아래라 배송비 3,000 재부과) 뒤
  전체 취소는 B × 2 · 23,000 이고, 재고는 그 클레임 항목(B × 2)만 복원한다(claimId 멱등).
- **환불 확정 반영(tx2)** — 주문 NOWAIT 잠금(지면 짧은 재시도 3번 뒤 503 `ORDER_036`, #788 — §5) → `markConfirmedRefund` → 판정 입력(위) → `outcome` → `settleCancellation` → 바뀌었으면 `SERVICE` 이력
  (`OrderStatusHistory#cancellationSettled` — 전량 `CANCELLATION_REFUNDED`, 일부 `PARTIAL_CANCELLATION_REFUNDED`). 주문이 취소 요청 · 취소 완료가 아니거나 정리가 불가능하면
  fail-closed(위). 운영자 로그는 클레임 저장이 이긴 뒤에만 남긴다 — 낡은 클레임으로 온 늦은 반영은 버전 대조에서 지고 로그 없이 재조회로 멈춘다.
  무판정 취소 완료 전이(`Order#completeCancellation`)와 그 이력(`cancellationRefunded`)은 없앴다 — 결제 후 취소의 취소 완료 · 결제 완료 복귀는 `settleCancellation` 만 한다.
- **재조회 · 실패 횟수는 클레임 아이디** — 2-CAS 의 재조회(`findClaimById`)와 `recordAttemptFailure` 가 두 유형 모두 클레임 아이디로 읽는다(전에는 취소만 주문의 결정적 키).
  payment 의 환불 멱등 키도 claimId 라 같은 클레임 재전송은 PG 없이 200 이고, 이미 정리된 클레임의 늦은 재전송은 저장 버전에서 져 정리 · 복원을 다시 하지 않는다.
  잠금 TX(2-CAS 소진 뒤)의 잠금 순서는 취소가 A2a 그대로 클레임 → 주문, 반품이 주문 → 클레임이다(둘 다 NOWAIT 라 교착 없이 진 쪽이 잠금 예외).
- **운영자 수습** — 수동 환불 확정은 취소도 주문을 먼저 잠그고 같은 정리를 한다(부분 취소면 결제 완료 복귀 + `ADMIN` 이력 · 사유). 주문 다음에 클레임을 NOWAIT 으로
  잠가 다시 읽고 화면 버전을 다시 대조한다(주문 → 클레임, 다르거나 잠금에서 지면 409 `ORDER_037`). 복원 생략 종결은 주문 전 항목 ·
  전 수량을 담은 취소만 주문 취소 완료를 요구하고, 일부 수량 취소는 반품처럼 주문 상태를 보지 않는다(§5 표).
- **동작 변화** — tx2 가 주문을 잠그므로 같은 주문의 다른 짧은 잠금(고객 더블 클릭의 tx1 등)과 겹칠 수 있다. 잠금에서 지면 파이프라인이 클레임 아이디로 다시 읽어
  다른 쪽이 이 환불을 이미 기록했으면 이미 반영된 경우처럼 조용히 끝내고(복원은 그쪽이 잇는다), 기록되지 않았으면 503 `ORDER_036` 이다 — 클레임은 lease 로 남아
  스케줄러가 같은 클레임으로 잇는다(반품 B2a 와 같다). 선행 부분 취소가 없는 주문의 값 · 키 · 이력은 전과 같다.
- 시험 — `OrderCancellationEngineTest`(가짜 저장소로 실제 Processor · 파이프라인: 부분 뒤 전체 취소의 남은 금액 · 남은 수량 복원 · 취소 완료, 접수 순서, `ORDER_034`
  합 불일치 · 열린 취소, 부분 정리 `PAID` · 이력, 판정 입력 바꿔 넣기, fail-closed 2종, 미확정 재시도 · 클레임 아이디 재조회 · 재전송 멱등 · 실패 횟수, 정리 뒤 상품 준비중의
  복원 재시도 · 운영자 다시 시도, 수동 확정 `PAID` · 취소 완료 · 409, 일부 수량 종결), `CancellationRemainderPolicyTest`, `ClaimAdminRecoveryPolicyPartialCancellationTest`.
  기존 취소 시험은 스텁만 바꿨다(주문 조회 → 주문 잠금, 결정적 키 재조회 → 클레임 아이디). 부분 취소 접수의 DB 동시성 계약 시험은 PR-4a 다(아래 "접수").

**하류 수량 (PR-3)** — 부분 취소된 수량이 출고 · 반품 · 어드민 화면에 남지 않게 한다. 새 오류 코드 · DDL 은 없다.

- **반품 산식 · 정리** — 정산된 취소(`Claim#isSettledCancellation`)의 수량 · 환불액을 "이미 빠진 수량 · 금액"으로 반품 정산(`ReturnRefundPolicy.Settled#of`)에
  더한다. 열린 취소(`Claim#isOpenCancellation`)가 있으면 계산 · 정리 판정을 하지 않는다(fail-closed — 그 주문은 취소 요청이라 반품 경로에 오지 않는다). §5 "환불 산식".
- **반품 접수 가능 수량** = 주문 수량 − 취소에 잡힌 수량(`sumCanceledQuantities`, 거절 밖 전부) − 반품에 잡힌 수량. 넘으면 기존 409 `ORDER_030`이다(§5 "수량 합산").
- **피킹 스냅숏** — 항목 수량은 취소 뒤 남은 수량이고 0 인 줄은 내지 않는다(§4 "피킹 스냅숏"). 부분 취소는 결제 완료에서만 받으므로 상품 준비중 주문의
  취소 수량은 묶음 생성 뒤 바뀌지 않는다(전체 취소는 출고 시점의 주문 상태 재확인이 막는다).
- **어드민 주문 상세** `items[].canceledQuantity` — 처리 중 · 환불 실패 취소까지 넣은 취소 수량(없으면 0, `api-design-guide.md` §2-16). 목록에는 없다.
- **반품 정리 판정 입력** — `ReturnRefundPolicy#outcome(order, stored, recorded)` 가 잠금 뒤 읽은 목록에 이번 반품의 갱신 결과를 바꿔 넣는다(취소의 같은 오버로드와 대칭).
  자동 환불 반영(`OrderCancellationProcessor`) · 수동 환불 확정(`ClaimAdminRecoveryProcessor`) · 반품 거절(`ClaimReturnDecisionProcessor`)이 이것만 쓴다.
  fail-closed(자동 반영 — `RESTORATION_FAILED`) · 409(운영자 앞) 차이는 각 Processor 에 남긴다.

**접수 (PR-4a)** — `OrderPartialCancellationWebUseCase` → `OrderPartialCancellationWebFacade`(트랜잭션 없음) → `OrderPartialCancellationProcessor`.
고객 진입(컨트롤러 · 요청 DTO · Presenter)은 PR-4b 다(아래 "고객 API"). 입력은 회원 · 주문 · `Idempotency-Key`(UUID) · 사유 · 항목(`orderItemId`, 수량) ·
`expectedRefundAmount`(선택 — 금액 · 통화, PR-4b 에서 금액만에서 `Money` 로 바꿨다. 통화가 주문 통화와 달라도 409 `ORDER_051`)다.

- **순서** — ① 판정(읽기, 잠금 없음): 본인 주문(404 `ORDER_001`) → 예약 키(결정적 전체 취소 키) 409 `ORDER_049` → 같은 키 클레임이 있으면 같은 본문은 **재생**
  (원격 · 쓰기 없이 그 클레임, PR-4b 200), 다른 본문(항목 · 수량 · 사유 · 보낸 예상 환불액, 같은 키의 반품 포함)은 409 `ORDER_049` → 게이트(부분 취소 플래그 + 결제 후 취소
  재시도 스케줄러 — 닫히면 503 `ORDER_035`) → 결제 완료만(409 `ORDER_020`) → 운영자가 거절한 전체 취소가 있는 주문 409 `ORDER_055`(고객 `cancelable=false` 와 같은 판정
  `Claim#blocksCustomerCancellation` — 결제사가 이 결제의 환불을 거절했다) → 결제 완료 기록(없으면 500 `ORDER_033`). ② **결제수단 확인(원격 · 트랜잭션 밖)** — payment 결제
  조회(`PaymentQueryPort`)의 `allowsPartialCancellation()`(null = 불가)이 참이고 결제가 `DONE` · `PARTIAL_CANCELED` 여야 한다. 아니면 409 `ORDER_056`. 조회 실패(장애 · 인증 ·
  계약 위반)는 503 `ORDER_035`(다시 시도), 결제가 없거나 다른 주문 · 회원의 결제면 500 `ORDER_033`. ③ 접수 tx1: 본인 주문 NOWAIT 잠금 → 재생 · 049 를 다시 본다(판정 뒤 같은
  키가 먼저 접수했을 수 있다) → ①의 게이트 · 상태 · 055 → 결제 완료 기록이 ②에서 확인한 결제인가(아니면 409 `ORDER_025`) → 항목(비었음 · 50 초과 · 주문에 없음 · 1 미만 ·
  중복 400 `ORDER_047`) → 누적 수량(이미 취소에 잡힌 수량 `sumCanceledQuantities` — 거절 밖 전부 + 이번 > 주문 409 `ORDER_048`. 결제 완료 주문에는 반품이 없어 반품 수량은
  빼지 않는다) → `CancellationRefundPolicy#breakdown` → 0 이하 409 `ORDER_050` → 예상 환불액 불일치 409 `ORDER_051` → `Claim.requestPartialCancellation`(REQUESTED) ·
  `Order#requestPartialCancellation`(결제 완료 → 취소 요청) · `CUSTOMER` 이력(사유 코드). ④ 접수했으면 전체 취소와 같은 엔진(`OrderCancellationPipelineProcessor#progress`)을
  태운다. ⑤ 응답 시점의 주문 상태 · 클레임 · 환불 내역을 다시 읽는다(`OrderPartialCancellationInfo`).
- **재생이 판정보다 먼저인 이유** — 접수 뒤 주문은 취소 요청 · 결제 완료(정리) · 취소 완료로 바뀌고 결제는 부분 취소 · 전액 취소가 된다. 같은 요청의 재시도가 상태 ·
  결제수단 판정에 걸리면 처음 결과 대신 409 를 받는다. 게이트가 닫혀도 재생은 된다(전체 취소의 재요청과 같다).
- **멱등 · 본문 비교** — 키는 주문 안에서 클레임 하나다(`uk_claim_order_id_request_key`). 예상 환불액은 저장하지 않으므로 재생 요청에 없으면 대조하지 않고, 있으면 저장된
  환불액과 같아야 같은 본문이다. 응답 환불 내역(`CancellationRefundPolicy#breakdownOf`)은 클레임 항목 · 저장된 환불액 · 주문 스냅숏만으로 다시 나눈다 — 상품 금액은 수량에
  선형이고 배송비 환불 · 재부과는 둘 중 하나만 0보다 커서 접수 때 내역과 같다(그 뒤 다른 취소가 정산돼도 바뀌지 않는다).
- **불변식 · 동시성** — "주문당 열린 취소 하나"는 주문 NOWAIT 잠금과 **부분 취소 전용 전이** `Order#requestPartialCancellation`(결제 완료만, 멱등 분기 없음 — 전체 취소의
  `requestCancellation` 은 취소 요청에서 그대로 돌려준다)이 지킨다. 같은 주문의 다른 키 두 건이 겹치면 진 쪽은 잠금에서 지면 409 `ORDER_025`(Facade 가 같은 키 · 같은
  본문이 먼저 접수됐는지 다시 읽어 그렇다면 재생), 이긴 쪽 커밋 뒤면 취소 요청이라 409 `ORDER_020` 이다. 결제 취소 호출은 한 번이다
  (`ClaimCancellationPersistenceContract` H2 · PostgreSQL). 결제수단 확인은 잠금 밖에서 하고 tx1 이 결제 완료 기록의 결제 아이디를 다시 대조한다.
  같은 키 재시도가 판정 · 결제수단 확인에서 상태성 거절(`ORDER_020` · `055` · `056`)을 받으면 Facade 가 같은 키 · 같은 본문의 클레임을 한 번 더 찾아 있으면 재생한다
  (결제 검토 LOW-1, PR-4b — tx1 잠금 패배와 같은 방식, `REPLAY_ON_REJECTION`). 판정의 재생 조회 뒤 처음 요청이 접수 · 환불을 마치면 주문은 취소 요청 · 결제 완료(정리) ·
  취소 완료로, 결제는 부분 · 전액 취소로 바뀌어 재시도가 처음 결과 대신 409 를 받기 때문이다(돈 영향은 없고 응답만 바뀐다). 찾지 못하면 처음 거절, 다른 본문이면 049 다.
  게이트(035) · 데이터 이상(033) · 404 는 다시 찾지 않는다.
- **수량 맵 팩토리 보강 (payment M1)** — `Claim.requestPartialCancellation(id, order, key, alreadyCanceled, toCancel, …)` 은 환불액을 받지 않고 안에서
  `breakdown` 으로 계산한다. 누적 수량 초과 · 0 이하 환불 · 0 수량 · 예약 키는 `IllegalArgumentException` 이다 — 오류 코드는 Processor 가 먼저 판정하고, 팩토리는 그 판정이
  빠졌을 때의 불변식이다. 기존 환불액을 받는 팩토리는 전체 취소(남은 수량 전부 — `remaining` 이 이미 검증)만 쓴다. 예약 키면 "전 항목 · 전 수량"이어야 한다는 거부
  (reviewer L2)는 넣지 않았다 — PR-2 부터 결정적 키는 "남은 수량 전부"라 이미 취소된 수량 없이는 판정할 수 없고, 대신 부분 취소 팩토리가 예약 키를 거부한다.
- **취소의 `PAYMENT_016` = 막힘 (PR-4 머지 조건 ①)** — `Claim#isRefundWaiting` 을 취소에도 적용한다(#17 B2b 반품과 같다). 처리 상황 `REFUND_WAITING`, 운영자 다시 시도는
  환불 대기(`REQUESTED`)로 다시 열고, 수동 환불 확정은 결제 취소 키 기한(접수 + 14일)이 닫힌 뒤에만 받는다 — 앞 부분 취소의 payment 원장이
  `PENDING` 으로 남은 채 다음 취소가 016 을 받아도 환불 없이 취소 완료로 가는 길이 없다. 기한 뒤 확정은 결과 미확인과 같이 대표가 PG 를 확인한 뒤다(§5 "반품 수습" 표).
  **취소 거절(A4) 후보에는 남긴다**(결제 검토 HIGH-1) — payment 는 결제사 진짜 거절(`REJECTED` 원장)도 016 으로 답해 order 가 겹침과 가르지 못한다. 거절 후보에서 빼면
  진짜 거절은 14일 출고 보류 뒤 수동 확정(환불 없이 정리)만 남는다. 거절은 payment 무환불 판정(`NO_REFUND_CONFIRMED`)을 실행 조건으로 요구하므로 016 이어도 돈과 기록이
  갈라지지 않는다(`Claim#rejectCancellation` · `ClaimAdminRecoveryPolicy#isCancellationRejectionCandidate`). 처리 상황 안내도 "다시 시도해도 같으면 결제 관리 화면 확인 뒤
  대표 처리"를 더했다.
- **정리 불가 경보 (PR-4 머지 조건 ②)** — 환불 확정 반영(tx2)이 취소 클레임을 `RESTORATION_FAILED(ORDER_STATUS_UNEXPECTED)` 로 닫으면(주문이 취소 요청에 갇혀 출고 보류)
  파이프라인이 고정 표지 ERROR 로그 `CANCELLATION_UNSETTLED … claimId=…, orderId=…, paymentId=…, partial=…`(아이디만)와 카운터
  `commerce.order.cancellation.unsettled.total{scope=partial|full}`(`CancellationMetricsAdapter`, 없으면 무시 · 실패 삼킴)를 남긴다. 0 이 아니면 경보한다. 수습 절차는 #695 다.
  그 주문은 #695 PR-1 부터 주문 상태와 무관하게 출고 · 제작 중 · 상품 준비중 전환이 409 `ORDER_020`(환불 확인 필요)이다(§1-1 "출고 보류 취소").
- **판정 · 오류 코드 정리** — `ORDER_047`(400 항목 무효) · `048`(409 수량 초과) · `049`(409 키 재사용 · 예약 키) · `050`(409 환불 0 이하) · `051`(409 환불액 변경) ·
  `056`(409 부분 취소 불가 결제수단 — "이 결제수단은 일부 취소가 안 됩니다. 전체 취소하거나 고객센터에 문의해 주세요."), 기존 `001` · `020` · `025` · `033` · `034`
  (이미 취소에 잡힌 수량이 int 를 넘음 · 정책 거부 — 데이터 이상) · `035` · `055`.
- 시험 — `OrderPartialCancellationEngineTest`(실제 Facade · Processor · 엔진 + 가짜 저장소: 각 오류 분기, 재생, 결제 완료 복귀, 연속 세 번의 합 = 총액 · 마지막 수량 취소 완료,
  열린 취소 중 두 번째 020, 잠금 패배 재생 · 025, 016 막힘, 정리 불가 경보, 전이 · 팩토리 · 플래그 바인딩), `OrderCancellationPipelineProcessorTest`(경보 범위),
  `ClaimCancellationPersistenceContract`(동시 접수), 016 단언을 바꾼 기존 시험 5개(`ClaimTest` · `ClaimAdminRecoveryPolicyTest` · `ClaimRecoverySituationTest` ·
  `ClaimAdminRecoveryProcessorTest` · `ClaimCancellationRejectionProcessorTest` — 거절의 예시 코드를 016 에서 017 로 옮기고 016 막힘 단언을 더했다).

**미리보기 (PR-4b)** — `OrderPartialCancellationWebFacade#quote` → `OrderPartialCancellationProcessor#prepareQuote`(읽기) → `#requirePartiallyCancelablePayment`(원격 · 트랜잭션
밖) → `#quote`(읽기). 쓰기 · 잠금 · 이력 · 키가 없다.

- **같은 판정 · 같은 산식** — 접수에서 키 · 재생 · 예상 환불액 대조만 뺀 같은 순서다: 본인 주문(404) → 게이트 · 결제 완료만 · 거절된 전체 취소(503 035 · 409 020 · 055) →
  결제 완료 기록(500 033) → 결제수단 확인(409 056 · 503 035 · 500 033 — 접수와 같은 메서드, 요청마다 payment 조회 한 번) → 결제 완료 기록이 확인한 결제인가(409 025) →
  항목(400 047) → 누적 수량(409 048) → `CancellationRefundPolicy#breakdown` → 0 이하(409 050). 판정 · 금액은 접수와 같은 private 메서드(`requireAcceptable` ·
  `requireCheckedPayment` · `requireItems` · `payableRefund`)를 불러 갈라질 수 없다 — 같은 시점 · 같은 항목이면 미리보기 환불액이 접수의 `expectedRefundAmount` 대조값(051)과
  같다. 결제수단까지 확인하는 이유는 "미리보기에서 통과하면 접수도 같은 이유로 거절되지 않는다"를 지키려고다(결정: 결제수단 판정 포함 여부는 접수와 같게).
- **응답** — 항목(아이디 오름차순 — 접수된 클레임 항목과 같은 순서)과 `RefundBreakdown`(상품 금액 · 배송비 환불 · 재부과 · 환불액). 금액은 잠금 없이 읽은 값이라 그 사이 다른 취소가
  정산되면 접수가 051 로 다시 미리보기를 요구한다(돈은 늘 접수의 잠금 안 계산이 정한다).

**고객 API (PR-4b)** — `OrderPartialCancellationWebController`(`/api/v1/orders/{orderId}/partial-cancellations`, `/quotes`) → UseCase(응답 DTO) → Facade(Presenter
`OrderPartialCancellationWebPresenter`). 계약 · 오류 표 · 화면 흐름의 정본은 `api-design-guide.md` §2-17 "고객 일부 취소" 다.

- **키 · 본문** — `Idempotency-Key` 는 반품 접수와 같은 완전한 UUID 36자 문자열(대소문자 무관)이고 (주문, 키) 범위다. 본문 `{reason, items[{orderItemId, quantity}],
  expectedRefundAmount?}` 의 필드 검증은 1xx(새 코드는 `ORDER_174` — 예상 환불액, 항목은 반품 접수 코드)이고 값 판정(주문에 있는가 · 남은 수량)은 Processor 의 047 · 048 이다.
  경로 · 헤더 제약 때문에 본문 검증도 메서드 검증으로 오는데 `OrderExceptionHandler` 가 반품 접수와 같이 본문 필드 경로를 살린다.
- **201 · 200** — Facade 의 Info(`created`)로 고른다. 재생은 처음 응답과 같은 클레임을 지금 상태(주문 상태 · 클레임 상태)로 내고 환불 내역은 접수 때 값이다(`breakdownOf`).
- **주문 상세 칸** — `OrderHistoryProcessor#detail` 이 `cancelable` · `partialCancelable` · 항목별 취소 수량을 한 읽기 트랜잭션에서 낸다. `partialCancelable` = 부분 취소 열림
  (플래그 + 게이트) AND 결제 완료 AND 거절된 결제 후 취소 없음 — 접수 판정의 앞 세 단계다. **결제수단 · 결제 상태는 보지 않는다**: 상세 · 취소 · 구매 확정 응답마다 payment 를
  부르면 원격 비용이 들고 payment 장애가 주문 상세로 번진다. 그래서 true 여도 미리보기 · 접수가 056 일 수 있고, 화면은 미리보기의 056 으로 안내한다. 취소 수량은 어드민 상세와
  같은 `sumCanceledQuantities`(거절 밖 취소 — 처리 중 포함)이고 결제 대기 · 만료는 묻지 않는다. 거절 확인 질의는 `cancelable` 과 한 번 공유한다.
- **열린 결정(사용자 대기)** — 거절된 전체 취소가 있는 주문의 409 `ORDER_055`, 결제 조회 실패 503 `ORDER_035`, 결제 없음 · 다른 주문 결제 500 `ORDER_033` 은 지금 설계대로 두고
  `api-design-guide.md` §2-17 "고객 일부 취소" 의 "열린 결정" 에 바꿀 곳을 적었다.
- 시험 — `OrderPartialCancellationWebControllerTest`(WebMvc: 고객만 · 201/200 · 키 198/199 · 본문 검증 코드 · 항목 필드 경로 · 업무 거절 전달), `OrderPartialCancellationEngineTest`
  (미리보기 = 접수 금액 세 번 연속 · Presenter 응답 대조 · 같은 판정 코드 · LOW-1 재생 두 경로와 게이트 비대상), `OrderHistoryProcessorTest`(상세 칸 판정 · 질의 생략),
  `OrderHistoryWebPresenterTest`(상세 0 이상 · 생성 · 미리보기 null). 새 `@SpringBootTest` 는 만들지 않았다 — 영속성 계약 구성(`OrderReturnTestConfig`)에 Presenter 만 더했다.

**알려진 한계**

- 취소 거절(A4)의 어드민 API 는 #17 A4 PR-2 로 들어왔다(§5 "결제 후 취소 거절"). 거절은 같은 주문에 다른 열린 취소가 없고(R5) 이력 최신 행이 직전 상태 → 취소 요청(R6)일
  때만이다 — 부분 취소가 정리돼 결제 완료로 돌아간 뒤의 새 전체 취소도 같은 조건으로 판정한다. 거절된 취소가 있는 주문의 고객 재취소는 결정적 전체 취소 키의
  클레임으로 막는다(409 `ORDER_055`). 고객 부분 취소도 같은 판정으로 409 `ORDER_055` 다(PR-4a). 고객 키로 접수한 부분 취소의 거절은 막지 않는다(`blocksCustomerCancellation` 그대로).
- 취소의 016 을 막힘으로 바꾸면서 진짜 거절(`REJECTED` · `VOIDED` 원장 — payment 가 016 으로 답한다)도 처리 상황은 `REFUND_WAITING` 으로 보인다 — 다시 시도는 같은
  016 이라 무해하고, 운영자는 결제 관리 화면을 확인한 뒤 취소 거절(A4, 무환불 판정 필요) 또는 기한 뒤 수동 확정으로 닫는다.
- 정리 불가(`ORDER_STATUS_UNEXPECTED`)의 수습은 [#695](https://github.com/8llow8llowMe/commerce-foundry/issues/695) 다 — 경보만 있고 자동 수습은 없다. 그동안 그 주문은
  취소 요청에 남아 출고가 보류되고 고객 화면은 "취소 처리 중"이다. PR-1 이 **주문 상태와 무관한 출고 · 진행 차단**을 더했다(§1-1 "출고 보류 취소") — 보류 클레임이 남아 있는 한
  운영 SQL 로 주문 상태를 바꿔도 출고되지 않는다(정산이 끝난 뒤의 되돌림은 범위 밖, §1-1). 어드민 수습은 §5 "주문 정리 (#695 PR-2)"(API `…/claims/{claimId}/order-settlement` 는 PR-3)이고, API 가 켜지기 전에는 개발자 런북(`deploy-guide.md` "결제 후 취소 정리 불가 수습 (#695)")이다.
  어드민 상세의 `nextStatuses` 는 보류를 보지 않는다 — 보류 주문도 상품 준비중 버튼이 보이고 누르면 409 `ORDER_020`(환불 확인 필요)이다.
- 상세 `partialCancelable` 은 결제수단을 보지 않는다(위 "고객 API") — 일부 취소가 안 되는 결제수단의 주문은 버튼이 보이고 미리보기에서 409 `ORDER_056` 을 받는다.
- 환불 미리보기도 게이트웨이 `ORDER_WRITE` 버킷(분당 12)을 쓴다 — 주문서 미리보기처럼 따로 세려면 게이트웨이 `RateLimitPolicy` 에 경로를 더한다(후속).
- 반품 산식은 열린 취소가 있는 주문만 계산하지 않는다(PR-3 — 정산된 취소는 합산). 열린 취소는 주문이 취소 요청이라 반품 경로에 오지 않으므로 운영 흐름에서는 닿지 않는다.

## 2. 주문 금액

### 주문 생성 API (#13 C3)

- `POST /api/v1/orders`는 CUSTOMER만 호출한다. UUID `Idempotency-Key`는 필수이며 누락은 `ORDER_199`, 형식 오류는 `ORDER_198`이다. 새 주문은 201, 동일 회원·키·정규화 본문은 저장된 현재 주문으로 200을 반환한다. 식별자는 Presenter에서 문자열로 바꾼다.
- Facade는 외부 트랜잭션을 거절한다(`NEVER`). 요청 기록 확인(완료 재생은 원격 호출 없이 반환) → 활성 시도 수 사전 검사 → 카트 회차 조회 → SKU 벌크 조회 →
  항목·상품 수량·통화 판정 → USD 신규 접수 차단 → 배송비 견적·선택적 기대 총액 대조 → 기록 획득(상품별 수량 항목과 함께) → 활성 시도 수 재검사(#231) →
  **상품 수량 재검사(#436)** → 동일 주문 ID로 재고 단일 선점 → 주문 저장 순서다. 배송지의 도시·주를 포함한 모든 필드와 항목·맞춤 입력·기대 총액은
  지문에 포함한다. 주소록은 조회하지 않는다.
- SKU 판매가의 유효 통화가 USD이면 배송 조회·요청 기록 생성 또는 lease 인수·재고 선점·장바구니 회차 중단 전에 409 `ORDER_065`로 거절한다.
  거절 직전 같은 회원·키·v1 지문으로 기록을 다시 읽는다. 그 사이 완료되면 200, 다른 지문이면 `ORDER_019`, 활성 lease면 `ORDER_018`,
  기록이 없거나 lease가 만료됐으면 `ORDER_065`다. `expectedTotalAmount.currency`는 계산 결과를 대조할 때만 사용한다.
- 새 주문을 저장하는 DB 트랜잭션은 원격 호출 전에 읽은 회원 장바구니 회차만 함께 중단한다(#839). 잠금 뒤 기존 선점 만료·lease 조건을 검사한다.
  자세한 회차 규칙은 [마케팅 수신 동의 가이드](marketing-consent-guide.md#주문-생성과-회차-중단-839-세-번째-조각)를 따른다.
- `OrderProcessor#create`는 `OrderCheckoutCommitFacade`의 독립된 5초 트랜잭션에 참여해 현재 시각의 선점 유효성·요청 바인딩을 확인하고 `completeOwned`를 먼저 호출한다. C1 주문·스냅숏·생성 이력까지 같은 트랜잭션에서 커밋하며 뒤쪽 저장 실패는 요청 완료도 롤백한다. 오래된 주인·만료된 lease는 주문을 넣지 못한다.
- 선점 실패·UNKNOWN·저장 실패는 해당 버전의 lease만 조용히 끝낸다. 동일 키 재시도는 기록의 동일 주문 ID를 인수한다. 자동 재전송·보상 해제·새 주문 ID 발급을 하지 않는다. 주문 PK 중복만 소유 주문 재생으로 처리하며 다른 저장 거절은 `ORDER_021`이다.
- **회원별 활성 시도 상한 (#231).** 그 회원이 창(`order.creation.active-request-window`, 기본 30분 = product 선점 TTL) 안에 움직인(만들거나 이어받거나 끝낸 — `updated_at`) 다른 `order_request` 수(이 시도의 기록 제외)를
  기록 확인 직후 · 원격 호출 전에 한 번, 기록을 잡은 뒤 · 재고 선점 전에 한 번 센다. 상한(`order.creation.max-active-requests-per-member`, 기본 5) 이상이면 409 `ORDER_022` 다 —
  앞의 거절은 아무것도 쓰지 않고, 뒤의 거절은 기록의 lease 를 끝낸다(선점 없음). 완료 재생은 세지 않는다. 뒤의 판정이 동시 새 키의 넘침을 막는다
  (인덱스 `idx_order_request_member_id_updated_at`, 세부는 `security-guide.md` §7-3).
  이 상한은 시도 수만 묶는다 — 수량 축은 §2-3 의 상품 수량 상한(비어 있으면 엔진 기본값, 진행 중 시도 · 결제 대기 주문 수량 합산, #426 · #436)이 묶는다.
  수량도 같은 "기록 먼저 커밋 → 그 뒤 세기" 순서로 기록을 잡은 뒤 · 선점 전(시도 수 재검사 바로 뒤)에 다시 판정한다 — 넘치면 409 `ORDER_005` 이고 기존 실패 경로가 기록의 lease 를 끝낸다(선점 없음).
  **운영 권고** — 재고가 적은 상품(맞춤 · 핸드메이드 · 한정)은 상품 등록 때 `maxQuantityPerOrder` 를 기본값(10)보다 작게 둔다.
- 배송지는 입력 앞뒤 공백과 빈 선택 칸을 정규화하고 연락처의 공백·하이픈을 제거한다. 국내 연락처는 0으로 시작하는 9~11자리, 해외는 선택적 +와 숫자 7~15자리이며 해외 도시는 필수다. 형식 오류는 원격 호출 전에 `ORDER_1xx`로 반환한다. 배송지 자유 텍스트와 맞춤 입력 value 에 제어 문자 · 짝 없는 서로게이트가 있으면 400 `ORDER_143` 이다(#426 — 장바구니 `CART_115` 와 같은 `NoControlCharacters` 검증기, NUL 이 선점 뒤 저장을 500 으로 깨뜨려 주문 없는 선점을 남기는 경로를 막는다). 요청·응답·command 문자열은 개인정보·맞춤 입력을 가린다.
- 장바구니 자동 비우기는 제공하지 않는다. 결제 준비/승인 연동은 후속 범위다. 미결제 만료 스케줄러(#96)는 `paymentDueAt <= now`인 `PENDING_PAYMENT` 주문을 `EXPIRED`로 바꾼다.

### 주문 저장 기반 (#13 C1)

- `orders`, `order_shipping_address`, `order_item`, `order_item_custom_option`, `order_status_history` 다섯 테이블을 주문 하나의 저장 단위로 둔다. 주소 · SKU · 맞춤 입력 · 배송비는 주문 시점의 불변 스냅숏이며 이력은 추가만 한다. raw FK만 저장하고 JPA 연관관계는 쓰지 않는다.
- 저장은 신규 `PENDING_PAYMENT` 주문과 같은 주문 · 회원의 `null → PENDING_PAYMENT` 생성 이력만 받는다. 어댑터는 기존 트랜잭션을 필수로 요구한다(`MANDATORY`). 후속 Processor가 주문 · 스냅숏 · 이력을 한 번에 커밋하며 뒤쪽 저장 실패도 모두 롤백한다. 외부 호출은 그 트랜잭션 밖에서 한다.
- `orders.version`으로 동시 수정을 검출한다. 조회는 주문 · 회원 아이디를 함께 제한하며 스냅숏은 묶음 조회한다. 주문 PK 중복만 `ALREADY_SAVED`, 다른 주문의 선점 중복 등은 `REJECTED`다. 로그는 주문 아이디 · 예외 타입만 남기고 원인 예외 · 행 값 · 제약 문자열은 싣지 않는다.
- 요청 기록은 아래 C2a, 재고 선점 클라이언트는 C2b, 주문 생성·복구 조합은 위 C3가 제공한다. 결제 확정 연동은 후속 단계다. 운영 DDL 정본은 `service/order-service/src/test/resources/ddl/order-schema.sql`이며 C3에는 DDL 변경이 없다.

### 주문 요청 기록 기반 (#13 C2a)

- `orders.order_request`는 회원 × UUID 멱등 키마다 한 행이다. 최초 생성한 주문 ID와 요청 SHA-256 소문자 hex 지문을 보존하며 주소·맞춤 입력 원문은 저장하지 않는다. 회원·키·지문·주문 ID는 갱신하지 않는다. 기록 정리 작업은 아직 없으며 임의로 삭제해 멱등 재시도 이력을 잃지 않는다.
- `OrderRequestProcessor`는 외부 트랜잭션을 거절한다(`NEVER`). 획득·인수·기한 종료는 어댑터의 독립된 짧은 트랜잭션(`REQUIRES_NEW`, 5초 상한)이다. INSERT 유니크 충돌을 실패 트랜잭션 종료 뒤 판정하므로 후속 조회가 중단된 PostgreSQL 트랜잭션을 재사용하지 않는다.
- 같은 키·다른 지문은 기존 `ORDER_019`, 유효한 처리 기한은 `ORDER_018`이다. 정확히 기한이 되는 시각부터 동일 주문 ID로 인수할 수 있다. 완료된 같은 지문은 기한과 무관하게 재생 대상이다. 시각은 PostgreSQL timestamp(6)에 맞춰 마이크로초로 절삭한다.
- 설정 `order.creation.processing-lease`는 기본 30초, 1초~5분이다. `order.creation.active-request-window` 는 이 값 이상, `order.creation.completion-margin`(기본 10초, #436)은 0 초과 · 이 값 미만이어야 기동한다. 처리 중 중복 호출을 줄이는 기한이며 원격 재고 작업의 소유권을 보장하지 않는다. C2b/C3에서 원격 호출 시간과 대조한다. 기한만 갱신해도 버전을 올리고, 인수·종료·완료 UPDATE는 회원·키·지문·주문 ID·버전·상태를 함께 대조한다.
- `completeOwned`는 기존 쓰기 트랜잭션을 필수로 요구한다(`MANDATORY`). 완료 시점에도 유효한 기한과 동일 버전이어야 한다. **C3는 소유권 검증/완료를 먼저 하고 C1 주문 저장을 같은 트랜잭션에서 수행해야 한다.** 호출자 Processor가 짧은 트랜잭션 시간 상한을 설정한다(MANDATORY 자체는 기존 트랜잭션의 시간 상한을 바꾸지 않는다). 요청 완료만 단독 커밋하거나 실패를 잡고 부분 주문을 커밋하면 안 된다. 저장 실패 시 요청 상태·주문·스냅숏·이력을 모두 롤백한다.
- 기한을 잃은 옛 시도는 다른 시도의 기한을 끝내거나 완료할 수 없다. 저장 장애로 자신의 기한 종료에 실패하면 원래 오류를 유지하고 고정 기한 만료 뒤 같은 키·주문 ID로 재시도한다. 원격 결과 미확정에는 새 주문 ID 발급이나 자동 선점 해제를 하지 않는다. 이후 C3에서도 옛 시도가 공유 선점을 해제하지 않도록 해야 한다.
- **상품별 수량 항목 (#436).** `orders.order_request_item` 은 기록 하나의 상품별 수량 합(기록 아이디 · 상품 아이디 · 수량, `uk_order_request_item_order_request_id_product_id`, `quantity >= 1`)이다. 원문 · SKU · 맞춤 입력 · 개인정보는 두지 않는다. 새 기록을 넣는 같은 `REQUIRES_NEW` 트랜잭션에서 기록 → 항목 순으로 넣고, 키 유니크 충돌이면 항목도 함께 롤백된다. 인수 · 기한 종료 · 완료는 항목을 건드리지 않는다(같은 본문이라 같은 값이다). 진행 중 수량 계수(`sumInFlightQuantitiesByProduct`)는 기록 × 항목 theta join JPQL 한 문장으로, 회원 · 처리 중 · lease 가 살아 있음 · #231 창 안(`idx_order_request_member_id_updated_at` 범위) · 자기 기록 제외 조건이다.
- HTTP API·재고 호출·주문 생성 조합은 위 C3가 담당한다. 미결제 만료 스케줄러는 아래 #96 계약을 따른다. C2a 신규 테이블 운영 DDL은 Hibernate 생성 스냅숏 중 `order_request` 부분이며 사용자 적용 후 배포한다. #436 의 `order_request_item` 도 같은 스냅숏의 해당 부분을 배포 전에 적용한다.

### 재고 선점 호출 기반 (#13 C2b)

- `StockReservationPort` · `OrderStockProcessor`는 선점만 제공한다. 동일 SKU 줄은 `Math.addExact`로 수량을 합치고 SKU 아이디 오름차순으로 한 번 보낸다. Processor는 `NEVER`로 기존 트랜잭션을 거절하므로 원격 호출을 DB 트랜잭션에 포함하지 않는다.
- Feign은 클라이언트별 `contextId`와 서비스 토큰을 쓰며 기존 connect 2초/read 3초, `product-service` 서킷(4xx 제외)을 따른다. 전용 설정의 `Retryer.NEVER_RETRY`와 기본 `Client.Default`의 고정 길이 스트리밍 POST를 전제로 자동 재전송하지 않는다. 전송 구현을 바꾸면 재시도 전략을 다시 확인한다. HTTP 로그는 끈다.
- HTTP **409**의 `PRODUCT_021/022/023/026`만 각각 `ORDER_016/003/017/018`로 번역한다. `022`는 이후 숨겨진 상품명도 노출하지 않도록 일반 문구를 쓴다. 그 밖의 4xx는 `REJECTED`, 타임아웃 · 전송 실패 · 5xx · 서킷 오픈 · 디코딩 실패는 `UNKNOWN`이며 둘 다 `ORDER_002`다. 로그에는 정제한 resultCode · 상태 · 예외 타입만 싣고 원격 본문 · 메시지 · 원인 throwable은 싣지 않는다.
- 성공 봉투, 양수 선점/주문 아이디, 요청과 같은 주문 아이디, `RESERVED`, null이 아닌 미래 만료 시각, 요청과 정확히 같은 SKU/수량(오름차순 · 중복/누락/추가/null/비양수 없음)을 확인한다. `deducted`는 product의 재고 관리 정보라 주문은 판단하지 않는다. 계약 위반은 `UNKNOWN` → `ORDER_002`이며 선점이 생겼을 가능성을 보존한다.
- 결과 불명에 자동 재시도 · 자동 해제 · 새 주문 ID 발급을 하지 않는다. **C3는 request-record의 같은 orderId로 재선점하여 복구한다.** 확정/해제 호출은 후속 범위다.

- 주문 금액은 **order-service 가 서버에서 계산한다**: Σ(SKU 판매가(기본 판매가 + 옵션 추가금) × 수량) − 할인 + 배송비.
  SKU 판매가에 옵션 추가금이 이미 들어 있다(product-service `SkuInternalProcessor` · order `CatalogSku.salePrice`) — 추가금을 따로 더하지 않는다.
- 가격·옵션 추가금은 주문 시점에 product-service 에서 조회하고 **주문 항목에 스냅숏으로 저장**한다.
  나중에 상품 가격이 바뀌어도 지난 주문은 바뀌지 않는다. 상품명·옵션명도 스냅숏한다.
- 프론트가 보낸 금액·가격은 쓰지 않는다. 주문서 미리보기(`POST /api/v1/orders/quotes`)와 실제 주문 생성은
  같은 계산 코드를 쓴다 (§2-3).
- 배송비는 delivery-service 의 정책(국내 기본/도서산간/무료배송 기준, 해외 국가·무게별)으로 계산한다.
  order-service 는 `POST /internal/v1/shipping-fees/quotes` 의 `shippingFee` 를 더하고 주문에 스냅숏한다. 계산 계약(국내 #11 · 해외 #22):

  | 항목 | 규칙 |
  |------|------|
  | 범위 | `countryCode` 가 KR 이면 국내 정책, 그 밖이면 해외 정책. 응답 `scope` 가 `DOMESTIC` / `INTERNATIONAL` 이다 |
  | 기준 금액(`orderAmount`) | **할인 후 상품 합계(배송비 제외)**. delivery 는 받은 값을 비교만 한다 |
  | 무료배송 | 기준 금액 **이상**이면 국내는 기본 배송비 0, 해외는 기본료 + 무게 요금 0. 기준이 없으면(null) 무료배송 없음 |
  | 도서산간 추가금 (국내) | 우편번호(5자리, KR 필수) 구간에 들면 **무료배송이어도 별도 부과**. 해외에는 없다 |
  | 해외 배송비 | **기본료 + 무게 요금**. 국가가 든 국가 그룹에서 상한(`maxWeightGrams`)이 무게 이상인 가장 작은 구간의 요금 — **상한 포함**, 상한 + 1g 은 다음 구간 |
  | 해외 무게(`weightGrams`) | KR 외 국가면 **필수**(1g 이상, 없으면 400 `DELIVERY_118`). order-service 가 SKU 무게 × 수량 합으로 보낸다(#13). KR 이면 무시한다. 해외 우편번호는 선택(비거나 공백뿐이면 없는 값)이고 계산에 쓰지 않는다 |
  | 가장 큰 구간 초과 | 400 `DELIVERY_011` — 그 그룹으로는 배송할 수 없는 무게다 |
  | 정책 미설정 | 409 `DELIVERY_001` — 0원 배송으로 열리지 않게 주문을 막는다 |
  | 국가 코드 형식 오류 | 400 `DELIVERY_105`(없음) · `DELIVERY_106`(대문자 두 글자가 아님) — 본문 검증 |
  | 배송할 수 없는 국가 | 400 `DELIVERY_002` — 형식은 맞지만 배송할 수 없는 국가: 해외 배송 플래그(`store.features.international-shipping`)가 꺼졌거나, 어느 국가 그룹에도 없는 국가 |
  | 검증 순서 | 본문 검증(`105` · `106` · `118` · `119` · `120` 등)이 플래그 · 정책 확인보다 먼저다 — 플래그가 꺼져 있어도 무게 없는 해외 요청은 `118` 이다 |
  | 통화 불일치 | 400 `DELIVERY_003` — 아래 #70 결정 |

  **정책 통화가 견적 통화다 (#70).** 주문 통화가 그 범위 정책의 통화와 다르면 견적하지 않는다(`DELIVERY_003`) — **환산하지 않는다**.
  영문 스토어(USD) 주문 + 국내(KR) 배송지는 국내 정책(KRW)과 통화가 달라 거절된다. 국내 배송은 국내 정책 통화의 주문만 받는다.
  환율 기준(시점 · 출처)을 delivery 가 정하면 주문 금액을 다시 만들 수 없기 때문이다. 통화별 상품 가격은 #20 이 다룬다.
  같은 이유로 **저장된 정책의 통화는 PUT 으로 바꾸지 않는다**(409 `DELIVERY_012`) — 어드민 실수 한 번에 그 통화의 모든 주문이 003 으로 막히지 않게.
  통화를 바꾸려면 운영 절차(DDL)로 한다. 엔진 재사용을 위해 통화를 KRW 로 고정하지는 않는다 — 정책을 처음 만들 때 고른다.

  order-service 는 견적 응답의 기본 배송비 · 무료배송 기준 · 도서산간 추가금 · 정책 버전(해외는 국가 그룹 이름 · 무게 요금도)을 **주문에 스냅숏한다**.
  §5 의 "무료배송 기준 미달 시 재부과" 는 이 스냅숏(주문 시점 기준 · 기본 배송비)으로 order-service 가 계산하고,
  **현재 정책으로 다시 견적하지 않는다** — 주문 뒤 정책이 바뀌어도 지난 주문의 환불액은 바뀌지 않는다. 배송지가 그대로면 도서산간 추가금은 다시 매기지 않는다.

### 2-1. 장바구니 (#12)

장바구니는 주문 금액의 입력이 아니다 — 가격 · 상품명을 저장하지 않고, 조회할 때마다 product-service 의 현재 SKU 로 보여 준다. 주문 생성은 위 규칙대로 다시 조회 · 스냅숏한다.

| 항목 | 규칙 |
|------|------|
| 소유 | 로그인 회원 전용, 회원당 하나 (`/api/v1/carts/me/**`). 회원은 JWT 주체로만 정한다. 비로그인 장바구니는 프론트 로컬에 둔다 |
| 저장 | PostgreSQL `orders.cart_item` · `orders.cart_item_custom_option` (Redis 아님) |
| 줄 동일성 | (회원, SKU, 맞춤 제작 입력 해시). 같은 줄을 다시 담으면 수량을 더한다. 키 · 값은 앞뒤 공백을 자르고 Unicode NFC 로 정규화한다(저장값과 해시 모두 — NFD 로 온 한글도 같은 줄). 해시는 fieldKey 순으로 정렬한 정규화 입력의 SHA-256, 입력이 없으면 빈 문자열. 회원별 이탈 회차 행을 잠근 뒤 줄을 대조한다. 기존 유니크 키와 409 `CART_007` 충돌 처리를 유지한다 |
| 상한 | 줄 50개, 줄당 수량 1~99 이고 상품의 `maxQuantityPerOrder`(1회 주문 최대 수량 — 상품 컬럼)가 더 작으면 그것. 장바구니는 **줄 단위로만** 막는다 — 같은 상품의 다른 SKU(S · M) · 다른 맞춤 입력 줄의 합은 보지 않으므로, 담긴 그대로 주문하면 상품 단위 상한(§2-3 `ORDER_005`)에서 거절될 수 있다. 상품 상한이 비어 있을 때 장바구니는 99 지만 주문은 엔진 기본값(#426, 기본 10)이다. 같은 회원의 담기 · 병합은 회차 행 잠금 아래 줄 수를 확인한다. SKU 조회는 100개씩 나눠 불러 넘어도 조회 · 쓰기 응답 · 삭제가 막히지 않는다 |
| 담기 거절 | 없는 SKU 404, `purchasable=false`(품절 · 판매 종료 · 숨김 · 삭제) 409, 맞춤 제작이 아닌데 입력이 있음 400, 수량 · 줄 상한 초과 409. 입력값이 상품 입력 항목 정의에 맞는지는 주문서 계산(#13 · #97)이 본다. 장바구니 담기에는 같은 대조를 하지 않는다 — 담긴 뒤 정의가 바뀌거나 치수가 빠지면 주문서에서 400 으로 거절된다 |
| 입력 문자 | 맞춤 제작 value 에 제어 문자(`\p{Cc}` — C0 · DEL · C1, NUL · 개행 · 탭 포함)나 짝 없는 서로게이트가 있으면 위치와 상관없이 400 `CART_115` 다(#232). 앞뒤 공백을 자르기 전 원문으로 본다 — `strip()` 은 탭 · 개행은 지우지만 NUL 은 남긴다. NUL 은 PostgreSQL text 가 거절해(22021) 저장이 500 이 되고, 짝 없는 서로게이트는 pgjdbc 가 `?` 로 바꿔 입력과 다른 값이 저장된다. 서식 문자(`\p{Cf}`)는 막지 않는다 — 이모지 ZWJ 시퀀스가 여기 든다. fieldKey 는 형식(`CART_109`)이 이미 막는다. 판정은 요청 DTO 검증기 `NoControlCharacters` 이고 도메인 `CustomOption` 은 다시 보지 않는다(길이 · fieldKey 형식과 같은 요청 형식 규칙). 병합도 요청 전체 400(`items[i].customOptions[j].value`)이고 항목 단위로 건너뛰지 않는다. **주문 생성(#13)의 맞춤 입력에는 아직 이 검사가 없다** |
| 수량 변경 · 삭제 | 품절 · 판매 종료 줄도 허용한다. 수량 변경은 트랜잭션 두 구간(소유 확인 → 원격 상한 조회 → 다시 읽어 쓰기)이라 사이의 변경은 마지막 쓰기가 이긴다. 회원별 회차 행이 쓰기 구간의 충돌을 줄이며 `@Version`과 409(`CART_007`) 처리는 유지한다 |
| 조회 상태 | SKU 없음 → `STOP_SELLING`, `purchasable` → `ON_SALE`, 판매 상태 `SOLD_OUT` → `SOLD_OUT`(숨긴 상품이라도 품절이면 품절), 그 밖(판매 종료 · 품절이 아닌 숨김) → `STOP_SELLING`. 삭제(soft delete)된 상품의 SKU 도 행이 오고 숨김 + 판매 종료와 같은 결이라 `STOP_SELLING` 이다 — "없는 SKU" 가 되지 않아 줄의 이름 · 가격이 남는다(`api-design-guide.md` §2-13). 합계는 `ON_SALE` 이고 수량이 현재 상한 안인 줄만 더한다(없으면 null) |
| 병합 | 로그인 직후 로컬 장바구니를 한 번 보낸다(최대 50개, 오래 전에 담은 것부터 — 새 줄은 요청 순서로 아이디가 커져 나중 항목이 위에 보인다). 담을 수 없는 항목은 **항목 단위로** 건너뛰어 `skippedItems: [{index, skuId, reason}]` 로 알린다 — reason 은 `SKU_NOT_FOUND` · `NOT_PURCHASABLE` · `CUSTOM_OPTION_NOT_ALLOWED` · `LINE_LIMIT_EXCEEDED` · `QUANTITY_LIMIT_EXCEEDED`(1회 주문 최대 수량 0) 순으로 판정한다. 같은 SKU 라도 항목마다 따로 판정한다. 같은 줄은 더한 뒤 상한에서 자른다(거절하지 않는다, 이미 넘은 줄을 줄이지 않는다). **멱등하지 않다** — 재전송하면 한 번 더 더해진다. 결제 · 재고와 무관하고 상한이 피해를 제한해 멱등 키를 두지 않는다 |
| 원격 호출 | SKU 는 `catalog` 컨텍스트(`CatalogSkuProcessor`, 주문 생성과 공용)가 `GET /internal/v1/skus` 로 몇 줄이든 100개씩 묶어 부른다(보통 한 번, 장바구니가 비면 호출하지 않는다). Facade 에 트랜잭션을 걸지 않고 DB 구간만 Processor 에서 좁힌다. product-service 장애는 503 `CART_008` 이다(`CATALOG_001` 을 `CartExceptionHandler` 가 번역) — 쓰기 뒤 장바구니 재조회가 실패해도 쓰기는 커밋돼 있다 |
| 회원 탈퇴 (#1926) | auth 의 `auth.member-withdrawn` v1 을 그룹 `<ns>.order.member-withdrawn` 으로 받아 그 회원의 줄 · 맞춤 제작 입력 · 이탈 상태를 처리 기록(`processed_event`)과 한 트랜잭션에서 지운다. 주문 · 결제 스냅숏 · 클레임은 건드리지 않는다. 장바구니 쓰기와 같은 회차 행을 먼저 잠가 진행 중이던 담기까지 지우고(정리를 기다리던 변경은 409 `CART_007`), 데이터가 없거나 같은 이벤트가 다시 와도 성공한다. **기본 꺼짐**(`ORDER_MEMBER_WITHDRAWAL_CONSUMER_ENABLED`, `deploy-guide.md` §4-4). **남는 위험** — 다른 기기의 만료 전 access 토큰(기본 30분, 최대 1시간 + 시계 오차 기본 1분)으로 정리 뒤에 다시 담은 줄은 지워지지 않는다. 다시 로그인할 수 없어 그 뒤로는 늘지 않고, 이탈 알림은 auth 동의 조회가 탈퇴 회원을 빼서 나가지 않는다 |

### 2-2. 해외 주문의 SKU 무게 · HS 코드 (#80)

해외 배송비 견적(무게 구간)과 통관 신고(HS 코드 · 신고 금액)의 입력은 SKU 의 **배송 무게**와 **HS 코드**다. 둘 다 해외 판매 상품만 필수라 비어 있을 수 있다.
**비어 있는 값을 거절하는 쪽은 order-service 다** — product-service 는 null 을 그대로 내리고, 배송비 견적에서 delivery-service 는 order-service 가 만든 총 무게만 받는다(통관 품목은 아래 "통관 정보").

| 항목 | 규칙 |
|------|------|
| 저장 (product-service) | `product.sku.weight_grams` integer(그램, 1 이상) · `hs_code` varchar(10)(숫자 6~10자리), 둘 다 null 허용 — null 은 미입력이다. 도메인(`Sku` · `HsCode`)과 DB check(무게 양수 `ck_sku_weight_grams_positive`, HS 코드 숫자 6~10자리 `ck_sku_hs_code_format`)가 같은 규칙을 막는다 — 운영 SQL 로 형식이 틀린 값이 들어가 그 SKU 를 읽는 상세 · internal 조회 · 재고 선점(국내 주문 포함)이 500 이 되지 않게. 점 · 하이픈 · 공백(`6211.42.00`)은 고쳐 받지 않는다 — 정규화는 입력 쪽(#9 · #19)이 한다 |
| 내려주기 | `GET /internal/v1/skus` 항목의 `weightGrams`(number, nullable) · `hsCode`(string, nullable). 미입력이면 키를 빼지 않고 `null` 이다. 기본값으로 채우지 않고 거절하지도 않는다 — 국내 주문에는 필요 없는 값이다. 고객 API(상품 상세)에는 내리지 않는다 |
| 해외 주문 | **배송 국가 ≠ KR** 인 주문 하나로 판정한다(통화는 보지 않는다). delivery 견적이 해외 정책(응답 `scope` = `INTERNATIONAL`, #22)으로 계산하는 주문과 같다. 통화와 배송 국가의 관계는 #22 · #70 을 따른다 |
| 거절 (order-service, #13) | 해외 주문의 주문서 미리보기 · 주문 생성에서 항목 중 **무게 또는 HS 코드가 null 인 SKU 가 하나라도 있으면 거절**한다 — 장바구니 `purchasable=false` 와 같은 결의 409, 어느 SKU 인지 알 수 있게 한다(`ORDER_007`, §2-3). delivery 견적을 부르기 **전에** 거절한다 — 무게 없이 부르면 delivery 의 무게 필수 오류(`DELIVERY_118` 400, #22)가 나와 원인이 흐려진다. 다만 **배송할 수 없는 국가**(해외 배송 꺼짐 · 정책에 없는 국가 — delivery `DELIVERY_002`)라는 사유가 무게 미입력보다 앞선다 — 해외 판매 전에는 대부분의 SKU 가 미입력이라 순서가 바뀌면 엉뚱한 사유가 보인다. 판정 순서는 배송 가능 국가 → 무게 · HS 코드 미입력 → 총 무게 → 견적이고, 국가 판정은 미입력 SKU 가 있을 때만 확인용 견적(1g)으로 먼저 한다(§2-3). 국내 주문은 두 값이 비어 있어도 거절하지 않고 견적에 무게를 싣지 않는다 — 값이 있으면 형식은 위 저장 규칙대로 늘 맞다 |
| 총 무게 (#13 · #22) | order-service 가 **Σ(SKU `weightGrams` × 수량)** 을 `long` 으로 더해 견적 요청 `weightGrams`(Integer)로 보낸다. int 범위를 넘으면 견적을 부르지 않고 배송할 수 없는 무게로 거절한다 — delivery 의 가장 큰 구간 초과(`DELIVERY_011`)를 받았을 때와 같은 응답(`ORDER_015`)이다. 포장재 무게는 따로 더하지 않는다 |
| 스냅숏 (#13) | 주문 항목에 단위 무게 · HS 코드를 **주문 시점 값으로 저장**한다(가격 · 상품명과 같은 규칙, 국내 주문은 null 일 수 있다). 총 무게는 배송 견적 스냅숏과 함께 주문에 저장한다. 주문 뒤 SKU 값을 고쳐도 지난 주문은 바뀌지 않는다 |
| 통관 정보 (#18) | 송장 · 출고는 통관 신고 품목(HS 코드 · 수량 · 단위 무게 · **신고 금액 = 주문 항목의 주문 시점 금액**, 주문 통화)을 **주문 항목 스냅숏에서** 만든다 — delivery-service 가 order-service internal 로 읽고 product-service SKU 를 다시 읽지 않는다. 할인 반영 금액으로 신고할지는 후속 이슈(통관 품목 internal)가 정한다 — 신고 금액은 실거래가가 원칙이다 |
| 입력 | 어드민 상품 등록 · 수정(#9)에 입력 칸을 추가한다 — 그 전에는 운영 SQL 로 넣는다. 카페24 이관(#19)의 원천 필드는 **미정**이다 — 카페24 상품 무게 필드의 단위 · HS 코드 유무를 #19 에서 확인해 매핑하고, 없으면 이관 뒤 어드민이 채운다 |

### 2-3. 주문서 계산 (#13)

주문서 미리보기와 주문 생성은 **같은 계산**(`OrderQuoteProcessor`)으로 금액을 만든다. SKU 는 Facade 가 `catalog`(`CatalogSkuProcessor#findSkus`)로 한 번 읽어
넘기고(컨텍스트 간 Processor 주입 금지 — `architecture-guide.md` §3), 계산 Processor 는 배송비 견적(delivery)만 부른다. DB 를 쓰지 않아 트랜잭션이 없다.

판정은 아래 순서로 **처음 걸리는 단계 하나**로 거절하고, 그 단계에 걸린 줄은 모두 모아 고객이 알아볼 이름("상품명(옵션명)", 옵션이 없으면 상품명, 없는 SKU 는
"찾을 수 없는 상품")으로 메시지에 싣는다. SKU 아이디 · product-service 메시지는 넣지 않는다. 품절이 아닌데 `purchasable=false` 인 SKU(숨김 · 판매 종료 · 삭제 —
응답으로는 가를 수 없다)는 "판매하지 않는 상품" 이다 — 아이디만 넣은 요청으로 숨긴 상품명이 새지 않게. 품절은 이름을 알린다(§2-1 조회 상태와 같은 경계).
중복 줄(1)이 판매 가능(2)보다 먼저라 중복 메시지도 이 규칙을 거친다.

1. 맞춤 제작 입력을 정규화(§2-1 "줄 동일성" 과 같은 규칙 — order 의 `OrderCustomOptions`)한 뒤 같은 (SKU, 입력 해시) 줄이 두 번 이상 → `ORDER_008`
2. 없는 SKU · `purchasable=false` → `ORDER_003`
3. 맞춤 제작 상품이 아닌데 입력이 있다 → `ORDER_004`
4. 맞춤 제작 상품이면 입력을 그 상품의 항목 정의와 대조한다(#97). 정의는 `GET /internal/v1/skus` 의 `customOrderFields`
   (`fieldKey` · `inputType` · `required` · `min` · `max` · `step`)이고, 맞춤 제작이 아니면 빈 배열이다. product-service 는 그 페이지의 맞춤 제작 상품 아이디로
   in 절 한 번만 읽는다. 거절은 400 이고 `fieldErrors[].field` 는 `items[i].customOptions[j].value` 다. 빠진 필수 항목은 그 줄에 있던 입력 개수 다음 칸 번호다.
   필수 누락 `ORDER_132`, 모르는 fieldKey `ORDER_133`, NUMBER 가 숫자 아님 `ORDER_134`, 범위 `ORDER_135`, step `ORDER_136`, TEXT 길이 `ORDER_137`.
   대표 코드는 요청 줄 순서 → 입력 순서 → 빠진 필수(정의 순서)의 첫 위반이다. 입력값(치수 · 메모)은 메시지 · 로그에 넣지 않는다. 장바구니는 이 단계를 하지 않는다(§2-1).
5. **상품 단위** 수량 합 > 상품의 `maxQuantityPerOrder` → `ORDER_005`. 상한이 상품 컬럼이라 SKU 별로 세면 S 2 + M 2 로 "1인 2벌" 이 우회된다.
   - **비어 있으면(null) 엔진 기본값** `order.quantity-limit.default-per-product`(기본 10, 1–99)이다 (#426) — 비어 있다고 무제한이면 회원 한 명이 시도 하나로
     재고가 적은 상품을 전부 선점한다. 상품에 값을 두면 그 값이 이긴다(기본값보다 커도 된다 — 대량 구매 상품).
   - **주문 생성은 그 회원이 이미 쥔 같은 상품 수량을 더한다** — (1) 진행 중인 다른 시도의 요청 기록 수량(`order_request_item` — 처리 중 · lease 가 살아 있음 · #231 창 안,
     이 시도의 기록 제외) → (2) 결제 대기(`PENDING_PAYMENT`) 주문 수량 **순서로** 읽어 합친다(#436). 둘 다 선점을 쥐었거나 쥐려는 수량이라, 주문을 나누거나 새 키로 동시에 몰아
     상한을 넘지 못한다. 메시지는 "상품명(최대 N개, 결제 대기 주문에 M개)" 이고 M 에 진행 중 수량이 합쳐진다(문구는 그대로 — FE 영향 없음).
     결제 완료 주문은 세지 않는다(재고를 묶지 않는다 — 1인 누적 구매 제한이 아니다).
   - **판정은 두 번이다** — 견적 단계(1차, 인수면 자기 기록 제외)와 기록을 잡은 뒤 · 선점 전(확정, #231 시도 수 재검사 바로 뒤, 자기 기록 제외).
     #231 과 같은 "기록 먼저 커밋 → 그 뒤 세기" 순서라 잠금 없이 직렬화된다 — 통과한 시도 중 마지막으로 센 시도는 다른 통과 시도의 기록(또는 그 주문)을 반드시 보므로
     통과 합 ≤ 상한이다. 동시 몰림에서 서로를 세어 함께 거절될 수 있다(#231 과 같은 허용). 확정 판정에서 넘치면 기존 실패 경로가 lease 를 끝낸다(선점 없음).
   - **(1) → (2) 순서는 규칙이다.** 완료는 기록 COMPLETED 와 주문 INSERT 가 한 트랜잭션이라 기록을 먼저 읽으면 그 사이 완료된 시도는 어느 한쪽에 반드시 보인다
     (둘 다 보이면 과잉 거절 쪽). 반대로 읽으면 어느 쪽에도 안 세는 구멍이 생긴다. 두 문장은 각자 짧은 읽기 트랜잭션이다(`OrderProcessor#heldQuantitiesByProduct`).
   - **lease 가 끝난 기록은 세지 않는다** — 실패한 시도는 lease 를 바로 끝내므로 고객이 새 키로 곧바로 다시 주문할 수 있다. 배포 전에 만든 기록(항목 없음)은 0 으로 센다(30분 창 안 한정).
     남는 틈은 **선점 뒤 실패 잔여** — 저장 실패 · 선점 결과 불명(UNKNOWN) · lease 를 넘긴 선점(lease 가 끝난 뒤 돌아온 선점 응답)으로 기록은 세지 않는데 선점은 TTL 까지 남는 것 —
     뿐이고 #231 시도 상한으로 유계다. 전제: 원격 호출 타임아웃 합 + 저장 트랜잭션 timeout(5초) < `order.creation.processing-lease`(기본 30초).
   - **완료는 lease 가 `order.creation.completion-margin`(기본 10초) 넘게 남았을 때만 한다** — 완료 커밋이 lease 끝 뒤로 밀리면 다른 시도의 (1) 은 이 시도를 lease 끝남으로 빼고
     (2) 는 커밋 전 주문을 못 봐 둘 다 통과할 수 있다. margin 은 저장 timeout(5초) + 인스턴스 간 시계 차보다 크게 두고, 0 초과 · `processing-lease` 미만이어야 기동한다.
     margin 안이면 완료가 인수당한 것과 같이 거절돼 저장 전체가 롤백되고 lease 를 끝낸 뒤 409 `ORDER_018` 이다 — 같은 키 재시도가 같은 주문 아이디로 이어받아
     기존 선점(200)으로 다시 저장한다.
   - **주문서 미리보기는 진행 중 · 결제 대기 수량을 더하지 않는다**(회원 조회 없이 같은 계산 코드를 쓴다) — 미리보기를 통과해도 주문 생성이 `ORDER_005` 일 수 있다.
   같은 SKU 를 다른 맞춤 입력으로 나눈 줄도 더한다. 장바구니는 줄 단위로만 막으므로(§2-1) 여기서 거절될 수 있다
6. SKU 판매가 통화가 섞였다 → `ORDER_006`. 주문 통화 = SKU 판매가 통화다(#20 전에는 단일 통화)
   - 주문 생성에서 이 통화가 USD이면 → `ORDER_065`. 주문서 미리보기는 기존 배송 정책으로 계속 계산한다.
7. 줄 금액 = 단가 × 수량, 상품 합계 = Σ 줄 금액 (`Money.times` · `plus`)
8. 배송 국가로 국내 · 해외를 가른다(KR 이면 국내, 통화는 보지 않는다 — 판정은 shared-commerce `ShippingScope.ofCountry` 한 곳, #144).
   형식이 아니면 빈 값인데, 요청 검증이 먼저 거르므로 빈 값은 조립 버그(`IllegalArgumentException`)다. 해외면 §2-2 순서대로:
   1. 무게 또는 HS 코드가 null 인 SKU 가 있으면 **확인용 견적**(아래)으로 배송 가능 국가를 먼저 본다 — 배송할 수 없으면 `ORDER_013`, 있으면 `ORDER_007`.
      국가 판정 전 사유(정책 미설정 · 통화 불일치)로 거절되면 그 코드(`ORDER_012` · `ORDER_014`)다
   2. 무게 < 1 은 product-service 응답 계약 위반이라 error 로그 + `ORDER_002`(503). 모든 줄을 본 뒤 다음 단계로 간다
   3. Σ(무게 × 수량)을 `long` 으로 더해 int 를 넘으면 견적을 부르지 않고 `ORDER_015`

   국내면 무게 · HS 를 보지 않고(비어 있어도 통과) 견적에 무게를 싣지 않는다(SKU 에 값이 있어도).
9. 배송비 견적 — 기준 금액은 상품 합계. 국내는 우편번호, 해외는 총 무게와 (있으면) 우편번호를 싣는다. 견적 결과는 주문 배송비 스냅숏 값(`ShippingFeeQuote`, 해외는 총 무게 포함)으로 바꾼다.
   응답의 배송비가 delivery 산식(국내 (무료면 0, 아니면 기본 배송비) + 도서산간, 해외 무료면 0, 아니면 기본료 + 무게 요금)과 다르거나, 무료배송 판정이
   "기준이 있고 기준 금액 ≥ 기준" 과 맞지 않으면 계약 위반 `ORDER_011`(503)이다 — 배송비를 추측하지 않는다(`ShippingFeeInternalResponseSupport`, domain 생성자도 산식을 다시 본다)
10. 총액 = 상품 합계 + 배송비

**해외 국가 판정을 확인용 견적으로 하는 이유** — 해외 배송 플래그 · 국가 그룹은 delivery 에만 있고, delivery 견적은 본문 검증(`DELIVERY_118` 무게 필수)이 플래그 · 정책 확인보다
먼저라(§2 "검증 순서") 무게 없이 국가만 물을 수 없다. 그래서 **미입력 SKU 가 있을 때만** 같은 견적 엔드포인트에 총 무게 **1g** 으로 한 번 묻는다.
delivery 해외 견적의 판정 순서는 해외 배송 플래그(`002`) → 정책 없음(`001`) → 통화 불일치(`003`) → 국가 그룹(`002`) → 무게 구간(`011`)이다. 그래서
`DELIVERY_002`(→ `ORDER_013`)면 배송할 수 없는 국가, `DELIVERY_011` · 200 이면 국가는 배송할 수 있어 미입력(`ORDER_007` 409)으로 답한다.
`DELIVERY_001` · `003` 은 국가를 판정하기 전 사유라 그 코드(`ORDER_012` · `ORDER_014`)로 답한다 — SKU 를 채워도 실제 견적이 같은 이유로 실패한다.
그 밖의 실패(`ORDER_011` 503)는 그대로 던진다 — 배송 가능 여부를 추측하지 않는다. 해석은 `ShippingFeeClientAdapter#isDestinationSupported` 한 곳에 있고 Processor 는 1g 사실을 모른다.
delivery 의 번역 대상(`ShippingFeeInternalResponseSupport`)이 늘면 이 분류도 같이 본다.
무게 · HS 가 모두 있으면 확인 없이 바로 견적한다 — 앞 단계 사유가 없으니 배송할 수 없는 국가는 그 견적의 `DELIVERY_002` 로 드러난다.
무게 · HS 가 모두 있으면 무게 계약 위반(< 1, 503) · 총 무게 int 초과(`ORDER_015`)를 견적 전에 판정한다 — §2-2 순서의 "총 무게" 단계라 배송할 수 없는 국가(견적의 `002`)보다 앞선다.
delivery 에 배송 가능 국가 조회를 새로 여는 안(서비스 변경 · PR 추가)과 해외 배송 플래그를 order 에 복제하는 안(정책 외 국가를 못 가린다)은 쓰지 않았다.

| 코드 | HTTP | 뜻 |
|------|------|----|
| `ORDER_002` | 503 | product-service 장애(catalog `CATALOG_001` 번역) · SKU 응답 계약 위반(해외 주문의 무게 1 미만) |
| `ORDER_003` | 409 | 없는 SKU · 구매할 수 없는 SKU(품절 · 판매 종료 · 숨김) — 이름 목록 |
| `ORDER_004` | 400 | 맞춤 제작 상품이 아닌데 맞춤 제작 입력이 있다 — 이름 목록 |
| `ORDER_005` | 409 | 상품 단위 수량 합(주문 생성은 진행 중 시도 · 결제 대기 주문 수량 포함 — 기록을 잡은 뒤 · 선점 전에 다시 판정, #436)이 상품 상한(비어 있으면 엔진 기본값)을 넘는다 — "상품명(최대 N개)" · "상품명(최대 N개, 결제 대기 주문에 M개)" 목록 |
| `ORDER_006` | 409 | 판매가 통화가 섞였다 |
| `ORDER_007` | 409 | 해외 주문에 무게 · HS 코드 미입력 SKU 가 있다 — 이름 목록 |
| `ORDER_008` | 400 | 같은 (SKU, 맞춤 제작 입력) 줄이 요청 안에 중복 — 이름 목록 |
| `ORDER_011` | 503 | delivery 장애 · 번역하지 않는 4xx · 견적 응답 계약 위반 |
| `ORDER_012` | 409 | 배송비 정책 미설정 (`DELIVERY_001`) |
| `ORDER_013` | 400 | 배송할 수 없는 국가 (`DELIVERY_002`, 확인용 견적 포함) |
| `ORDER_014` | 400 | 주문 통화가 배송 범위 정책 통화와 다르다 (`DELIVERY_003`, #70) |
| `ORDER_015` | 400 | 배송할 수 있는 무게 초과 (`DELIVERY_011`, 총 무게 int 초과 포함) |
| `ORDER_065` | 409 | SKU 판매가의 유효 통화가 USD인 신규 주문을 접수할 수 없다 (주문 생성 전용) |

- `009` 는 비워 두고 `010` 은 주문 금액 변경(주문 생성의 `expectedTotalAmount`)이다. 요청 형식(줄 1~50 · 수량 1~99 · 배송지 형식, `ORDER_1xx`)은 진입 API 의 요청 DTO 가 본다 —
  배송지 형식이 delivery 견적 본문 규칙보다 느슨하면 고객 입력 오류가 503 `ORDER_011` 로 보인다.
- 로그에 배송지(우편번호) · 맞춤 제작 입력 값을 남기지 않는다 — 우편번호를 싣는 값(`ShippingFeeQuoteQuery` · `OrderQuoteCommand`)과 맞춤 입력(`OrderCustomOption`)의 `toString` 이 가린다.

### 2-5. 결제용 주문 요약 internal (#14)

payment-service 가 결제 준비 때 금액 · 주문명 · 상태를 order-service 에서 읽는다 — 결제 금액은 프론트가 아니라 이 응답(서버가 계산해 스냅숏한 총액)이 정본이다
(`payment-guide.md`). 진입은 `OrderPaymentSummaryInternalController → OrderInternalUseCase → OrderInternalFacade(readOnly) → OrderProcessor#getOwned →
OrderPaymentSummaryProcessor` 다.

- **계약**: `GET /internal/v1/orders/{orderId}/payment-summary?memberId={memberId}` (`@Hidden`). 허용 호출자는 `SERVICE_payment-service` 하나다 —
  서비스 토큰 없음 · 사용자 토큰 · `aud` 불일치는 401 `SECURITY_007`, 다른 서비스는 403 `SECURITY_005` (`security-guide.md` §9).
  사용자 토큰이 internal 로 오지 않으므로 `memberId` 는 payment-service 가 access 토큰으로 확인한 값을 넘긴다.
- **응답** `{orderId, memberId, status, totalAmount: {amount, currency}, orderName, paymentDueAt}` — 아이디는 문자열, `status` 는 `OrderStatus` 제어 코드,
  `paymentDueAt` 은 UTC ISO-8601(재고 선점 만료 시각). 재고 선점 아이디는 내리지 않는다 — 결제는 선점을 직접 다루지 않는다.
- **상태 판정은 payment 몫이다.** `PENDING_PAYMENT` 가 아니어도(`EXPIRED` · `PAID` 등) 200 으로 지금 상태를 낸다. 결제를 열지 · 막을지는 payment-service 가 정한다.
- **404 `ORDER_001`**: 없는 주문과 다른 회원의 주문을 가르지 않는다(고객 조회와 같은 `getOwned`).
- **검증**: `orderId` · `memberId` 양수 아님 `ORDER_141` · `ORDER_142`, 숫자가 아님 `ORDER_198`, `memberId` 누락 `ORDER_199` — 모두 400 이고 유스케이스에 닿지 않는다.
- **주문명(`orderName`) 규칙** — `OrderPaymentSummaryProcessor` 한 곳에 있다.
  - 줄 1개 → 그 줄의 주문 시점 상품명(스냅숏). 줄 N개 → `"{첫 줄 상품명} 외 {N-1}건"`. 첫 줄은 저장 순서(`line_no` 오름차순)의 첫 줄이다.
  - 상품명 앞뒤 공백은 지운다. 비었거나 공백뿐이면 `"주문 {orderId}"` 로 대신한다.
  - 상한 100자는 **코드포인트**로 센다(토스페이먼츠 `orderName` 상한). 넘으면 **첫 줄 상품명을 먼저 잘라** 접미사 `" 외 N건"` 을 지키고, 자른 끝 공백은 지운다.
    서로게이트 쌍(이모지) 가운데서 자르지 않는다. 결합 문자 · ZWJ 이모지 같은 자소 묶음은 코드포인트 경계에서 갈릴 수 있다.

### 2-6. 리포트용 주문 매출 집계 internal (#220)

operations-service 가 하루 단위로 불러 일별 매출 요약에 쌓는 읽기 전용 집계다. 진입은 `OrderSalesSummaryInternalController → OrderSalesSummaryInternalUseCase →
OrderSalesSummaryInternalFacade → OrderSalesSummaryProcessor → OrderSalesSummaryQueryPort(OrderSalesSummaryQueryAdapter · QueryDSL)` 다.
계약 · 오류 코드는 `api-design-guide.md` §1-3 "주문 매출 집계", 허용 호출자는 `security-guide.md` §9 다.

정의 v1 (`definitionVersion = "v1"` — 아래 정의가 바뀌면 올린다):

- **대상 주문(코호트)은 결제 승인 시각으로 정한다.** `order_payment.result = PAID` 이고 `approved_at ∈ [from, to)`(UTC) 인 결제 반영 기록의 주문이다.
  `paid_order_id` 유니크라 주문당 한 행이다. 거절 기록(`REJECTED_*`)은 승인 시각이 구간 안이어도 대상이 아니다.
- **현재 주문 상태로 판정하지 않는다.** `orders.status = PAID` 로 거르면 결제 뒤 상품 준비 · 배송 · 구매 확정 · 취소 · 반품으로 넘어간 주문이 그날 매출에서 빠진다.
  결제가 승인된 날의 매출로 세고, 돌려준 돈은 환불액으로 따로 뺀다.
- **금액은 주문 스냅숏이다.** `items_amount` · `shipping_fee_amount` · `total_amount`(= gross) 를 (통화, 배송 범위)별로 DB 에서 decimal 로 합산하고
  long 으로 정확히 바꾼다. 통화는 환산하지 않고 섞지 않는다 — KRW · USD 는 다른 그룹이다.
- **환불액(`refundedAmount`)** 은 코호트 주문의 클레임 중 환불이 기록된 상태(`REFUNDED` · `RESTORATION_FAILED` · `COMPLETED`, `Claim#refundRecordedStatuses`)의
  `expected_refund_amount` 합이다. 접수 · 승인(환불 대기) · 환불 실패 · 거절은 0 이다. `netAmount = grossAmount − refundedAmount`.
  환불 통화가 주문 통화와 다르면(도메인상 불가능한 기록) 빼거나 섞지 않고 요청 전체를 500 `ORDER_060` 으로 실패시킨다. 그룹의 환불액 합이 그룹 gross 를 넘을 때도 같다
  — 그룹 단위 검사라 한 주문의 과다 환불을 다른 주문 매출이 가릴 수 있다. 주문당 환불 상한은 클레임 쓰기 경로(환불 산식)가 지킨다.
  환불액은 예상 환불액(`expected_refund_amount`) 기준이다 — PG 실제 취소액과의 대사는 정산(#219) 몫이다.
- **취소 · 반품 주문 수**는 코호트 주문 중 거절(`REJECTED`)이 아닌 그 유형의 클레임이 하나라도 있는 주문 수다(주문 기준 distinct — 한 주문의 클레임 둘은 하나).
- **코호트 지표라 과거 수치가 바뀔 수 있다.** 환불 · 취소 · 반품은 "그 날 결제된 주문에 지금까지 쌓인 클레임"이다. 나중에 클레임이 생기거나 환불이 확정되면
  같은 과거 구간을 다시 읽은 값이 달라진다. 소비자는 다시 읽어 덮어쓰거나 버전과 함께 저장한다.
- **상품 행**은 코호트 주문 항목의 (상품, 줄 통화)별 수량 합 · 줄 금액 합 · 주문 수(distinct)이고, 상품명은 그 묶음에서 가장 최근(아이디가 가장 큰) 주문 항목의
  주문 시점 이름이다. **통화마다 따로** 줄 금액 합 내림차순 · 상품 아이디 오름차순으로 **최대 1000행**을 읽고 통화 코드순으로 잇는다 — 원 · 센트 금액을 한 정렬에
  섞으면 상한에서 USD 행이 체계적으로 먼저 빠지기 때문이다. 카테고리 합산에 전 상품이 필요해 상위 N 이 아니라 안전 상한이고, 어느 통화든 넘으면
  그 통화는 1000행만 싣고 `productsTruncated = true` 다(한 행 더 읽어 판정). 주문 식별자는 싣지 않는다.

질의는 그룹 · 환불 합계 · 유형별 클레임 주문 수 · 통화별 상품(+ 상품명 벌크 1회) 문장이고, 모두 `Processor` 의 읽기 전용
`REPEATABLE_READ` 트랜잭션(timeout 5초)에서 같은 스냅숏으로 읽는다. 행마다 읽는 질의는 없다. DB · 트랜잭션 실패는 503 `ORDER_059` 이고 0 원으로 바꾸지 않는다.

**스캔 주의** — `order_payment.approved_at` 에는 인덱스가 없어 결제 반영 기록을 훑는다. 31일 상한은 스캔 행 수를 줄이지 못한다. 이 PR 은 스키마를 바꾸지 않는다 —
운영 데이터로 실행계획 · 지연 · timeout 빈도를 본 뒤 `(result, approved_at)` 인덱스를 검토한다.

시험 — `OrderSalesSummaryInternalControllerTest`(operations 만 200 · no-store · 응답 모양, 31일 허용, 같은 시각 · 역순 · 31일 초과 058, 누락 199 · 형식 198, 060 봉투,
다른 서비스 403 · 무토큰 · 사용자 토큰 401), `OrderSalesSummaryInternalFacadeTest`(그룹 · 환불 · 클레임 수 조합, 통화별 1000행 상한 · 잘림 표시, 환불 통화 불일치 · 환불 초과 · 그룹 없는 클레임 060,
DB · 트랜잭션 실패 059), `OrderSalesSummaryQueryContract`(H2 · PostgreSQL: 승인 구간 경계 · 현재 상태 무관 · 거절 기록 제외, KRW · USD · 국내 · 해외 분리,
상태별 환불 포함 여부 · 클레임 주문 distinct, 환불 통화 불일치 060, 상품 합산 · 정렬 · 최근 이름 · limit).

## 3. 재고

재고는 product-service 의 SKU(상품 × 옵션 조합) 단위로 관리한다.

```text
available (판매 가능) ──선점──▶ reserved (결제 대기) ──결제 완료──▶ 차감 확정
                     ◀──해제── (만료 · 취소)
```

| 시점 | 동작 | 방법 |
|------|------|------|
| 주문 생성 | 선점 | `available -= qty` 조건부 UPDATE (`available >= qty`) + 선점 행(만료 시각) 생성 |
| 결제 완료 | 확정 | 선점 행을 `CONFIRMED` 로 |
| 결제 없이 만료 · 결제 전 취소 | 해제 | 선점 행을 `RELEASED` 로, `available += qty` |
| 결제 후 취소 · 반품 입고 | 복원 | 선점은 `CONFIRMED` 그대로, 클레임마다 복원 기록(`stock_restoration`)을 남기고 차감했던 SKU 만 `available += qty` (반품은 검수 후 어드민이 복원을 고른 경우만, #85) |

- **조회 후 차감(read-modify-write)을 쓰지 않는다** — 동시 주문에서 초과 판매가 난다. 조건부 UPDATE 한 문장으로 한다.
  영향 행 수가 0 이면 재고 부족(`STOCK_INSUFFICIENT`)이다.
- 선점 만료 시간은 **PG 결제 인증 제한 시간보다 길게** 잡는다 (결제창을 열어 둔 고객의 재고가 먼저 풀리지 않게).
  설정 키는 product-service 의 `stock.reservation.ttl` 이고 기본값 `30m` 은 **결제창 제한 시간을 확인하기 전 임시값**이다.
  **바꿀 때는 order-service 의 `order.creation.active-request-window`(회원별 활성 시도 상한의 창, #231)도 같은 값으로 바꾼다** — 창이 TTL 보다 짧으면 아직 선점 중인 시도가 세지지 않아 상한이 느슨해진다.
- 해제·복원은 **멱등**이어야 한다. 해제는 선점 행의 상태로, 결제 후 복원은 클레임 아이디(복원 기록의 유니크 키)로 이미 처리됐는지 판단한다 —
  같은 해제 · 복원이 두 번 오면 재고가 늘어난다.
- 여러 SKU 를 선점할 때는 **SKU ID 오름차순**으로 처리한다 (교착 방지). 하나라도 실패하면 앞서 잡은 것을 해제한다.
- 맞춤 제작 상품은 재고 무제한(`stock_managed = false`) 옵션을 둔다.

### 3-1. 재고 데이터 (product-service, #10)

| 테이블 | 내용 |
|--------|------|
| `stock` | SKU 와 1:1 (`sku_id` PK) — `stock_managed`, `available_quantity >= 0`. **행이 없는 SKU 는 품절**이다(닫힌 기본값). `@Version` 없음 — 모든 쓰기가 조건부 UPDATE |
| `stock_reservation` | 주문 하나에 한 행 — `status`, `expires_at`, `confirmed_at` · `released_at` · `release_reason`, `@Version`. `active_order_id` 는 RESERVED · CONFIRMED 동안만 `order_id` 이고 RELEASED 면 null — 유니크 키가 **주문당 활성 선점을 하나**로 막는다 |
| `stock_reservation_item` | 선점 × SKU — `quantity > 0`, `deducted`. 무제한 SKU 는 `deducted = false` 로 차감하지 않고 해제 때 되돌리지 않는다 |
| `stock_adjustment_history` | 어드민 조정 이력 (append-only) |
| `stock_restoration` | 결제 후 재고 복원 — 클레임 하나에 한 행(append-only, #85). `claim_id` 유니크(`uk_stock_restoration_claim_id`)가 **클레임당 복원을 하나**로 막는 멱등 키, `reservation_id`(확정 선점) · `order_id`(선점에서 복사) · `reason`(`CANCELLATION` / `RETURN`) |
| `stock_restoration_item` | 복원 × SKU — `quantity > 0`, `restored` = **되돌릴 대상(선점 때 차감)이었는가**. 선점 항목이 `deducted = true` 였던 SKU 만 `true` 이고 재고를 되돌린다 — 재고 행이 없으면 WARN 만 남기고 수량은 늘지 않는다(`true` 그대로). 무제한 SKU 는 `false` 로 기록만 남긴다. 기록 합이 복원 상한을 정한다 |

- 어드민 재고 조정(`PATCH /api/v1/admin/stocks/{skuId}`)은 수량 **절대값 + 기대 수량 CAS**(`expectedQuantity`) 다 — 그 사이 주문이 차감했으면 409 `PRODUCT_020`.
  재고 행이 없는 SKU 의 첫 등록은 INSERT 이고, 동시 첫 등록은 PK 충돌로 409 다.
  조정이 품절 → 판매 가능 전이면 같은 트랜잭션에서 재입고 알림 신청자에게 마케팅 트리거를 outbox 로 쓰고 신청을 지운다(#229 ③-2b,
  [stock-alert-guide.md](stock-alert-guide.md) 재입고 알림 트리거 절). 재고 수량 · CAS 판정은 바뀌지 않는다. 결제 후 복원 경로는 트리거하지 않는다(#856).

#### 어드민 재고 조회 · 조정 이력 (#86)

| 경로 | 동작 |
|------|------|
| `GET /api/v1/admin/stocks?skuIds=1,2,3` | SKU 재고 목록 — `{ stocks: [{ skuId: String, stockManaged, availableQuantity, reservedQuantity, updatedAt }] }`. 항목은 PATCH 응답과 같은 모양이다 |
| `GET /api/v1/admin/stocks/{skuId}/adjustments?page=&size=` | 조정 이력 `PageResponse` — 최신순(아이디 내림차순). 항목 `{ id, beforeQuantity, afterQuantity, delta, beforeStockManaged, afterStockManaged, reason{code,name,description}, memo, adminMemberId, createdAt }` |

- **SKU 목록 방식이다 — 상품 단위 조회는 하지 않는다.** 어드민 상품 상세(`GET /api/v1/admin/products/{productId}`, #9)가 내려 주는
  `skus[].skuId` 묶음으로 화면이 이 API 를 부른다. 상품 단위 재고 API 가 필요해지면 그때 따로 연다.
- skuIds 는 1~100개 · 양수(`PRODUCT_124` 필수 · `PRODUCT_125` 상한 · `PRODUCT_126` 양수), 중복은 첫 등장 한 번이고 요청 순서대로 낸다.
  **없는 SKU 는 응답에서 빠진다** — 서비스 간 SKU 조회와 같은 관례이고, 지워진 SKU 하나 때문에 나머지 SKU 조정까지 막지 않는다.
- **재고 행이 없는 SKU 는 품절로 낸다** — `stockManaged=true · availableQuantity=0 · updatedAt=null`. `reservedQuantity` 는 재고 행이 없으면
  차감 선점이 생길 수 없어 정상이면 0 이다 (읽은 값을 그대로 낸다). 화면은 조회한
  `availableQuantity` 를 **그대로 PATCH 의 `expectedQuantity` 로 보낸다** — 행 없는 SKU 의 첫 등록이 기대 수량 0 을 요구하는 규칙과 맞물린다.
- 재고 목록은 `REPEATABLE_READ` 읽기 전용 트랜잭션이다 — 재고 행과 선점 합을 한 스냅숏으로 읽어 "실물 = 판매 가능 + 선점" 계산이 엇갈리지 않게 한다.
- 쿼리는 재고 목록이 SKU 존재(in 1) · 재고 행(in 1) · 선점 합(SKU 묶음 group by 1) 3번(SKU 수와 무관), 조정 이력이 SKU 존재 1 · 목록 1 ·
  전체 건수는 필요할 때만 1번(최대 3번 — Spring Data 는 첫 페이지가 size 보다 짧으면 count 를 생략한다)이다.
  선점 합은 PATCH 도 같은 묶음 쿼리를 SKU 하나로 부른다. 이력은 `idx_stock_adjustment_history_sku_id_id` 를 탄다.
- 조정 이력의 `adminMemberId` 는 내부 회원 아이디라 그대로 낸다(개인정보 아님). 어드민 이름 표시는 auth-service 조회가 필요해 범위 밖이다.
- 이력 조회의 없는 SKU 는 404 `PRODUCT_002`, 이력이 없는 SKU 는 빈 목록이다. 두 조회 모두 `AdminAuthority.INVENTORY_READ`(조정 PATCH 는 `INVENTORY_MANAGE`), Facade 는 `@Transactional(readOnly = true)` 다.

#### 어드민 조정 운영 규칙

- **`availableQuantity`(요청의 `quantity`)는 선점분을 뺀 판매 가능 수량이다 — 실물 수량이 아니다.** 응답의 `reservedQuantity` 는 그 SKU 의
  RESERVED 선점 중 실제로 차감한(`deducted = true`) 수량 합이다. **실사 수량을 입력할 때는 `quantity = 실물 − reservedQuantity`** 로 보낸다.
  실물을 그대로 넣으면 결제 대기 중인 선점분만큼 초과 판매된다. 결제 완료(CONFIRMED) 뒤 아직 출고하지 않은 수량도 실물에 있으므로 함께 빼야 한다 —
  배송 연동 전까지는 운영자가 확인한다. `reservedQuantity` 는 응답 순간의 참고치이고 CAS 판정에는 쓰지 않는다.
- **무제한 → 관리 전환 직후의 선점** — 무제한일 때 만든 선점은 항목이 `deducted = false` 다. 그 선점이 RESERVED 로 남아 있는 동안 관리로 바꾸면,
  그 선점은 재고를 차감하지 않은 채 확정될 수 있다(확정은 재고를 다시 보지 않는다). 전환할 때는 **그 SKU 의 결제 대기 주문이 끝난 뒤(최대 `stock.reservation.ttl`)
  실사 수량을 다시 맞춘다.** 반대로 관리 → 무제한 전환 뒤 풀리는 선점은 차감했던 수량을 무제한 SKU 에 되돌린다 — 판매 판정에는 영향이 없다.
- **확정 선점 · 복원 행은 재주문 추천의 판매 집계 원천이다(#229 ②).** 확정 시각이 판매 기간 안인 선점 항목에서 그 선점의 복원 수량을 뺀 값을
  판매 수량으로 쓴다([stock-alert-guide.md](stock-alert-guide.md) 재주문 추천 절). 선점 · 복원 행을 정리(삭제)하는 작업을 만들 때는
  확정 선점과 그 복원 행을 재주문 판매 기간(설정 최대 365일)보다 오래 보존한다.

### 3-2. 서비스 간 API (호출자 order-service)

| 경로 | 동작 |
|------|------|
| `POST /internal/v1/stock-reservations` | 선점 — 요청 `{ orderId, items: [{ skuId, quantity }] }` (항목 1~100개, 수량 1~10000) |
| `POST /internal/v1/stock-reservations/{reservationId}/confirmation` | 확정 (결제 완료) |
| `POST /internal/v1/stock-reservations/{reservationId}/release` | 해제 (주문 생성 실패 보상. 만료는 `order-expired` 이벤트(#96, §3-5), 결제 전 취소는 `order-canceled` 이벤트(#16, §3-5)라 order-service 는 부르지 않는다) |
| `POST /internal/v1/stock-restorations` | 결제 후 복원 (결제 후 취소 · 반품 입고, #85) — 아래 "결제 후 복원" |

선점 · 확정 · 해제 응답은 같은 모양이고 신규 · 기존 모두 200 이다 —
`{ reservationId: String, orderId: String, status, expiresAt(UTC ISO-8601), items: [{ skuId: String, quantity, deducted }] }`. 항목은 SKU 아이디 오름차순이다.

선점 처리 순서 (Facade 트랜잭션 하나, 기본 격리 READ COMMITTED):

1. 같은 `skuId` 는 수량을 합치고 SKU 아이디 오름차순으로 놓는다.
2. 같은 주문의 활성 선점이 있으면 — SKU 별 수량이 같으면 그 선점을 그대로 200(멱등), 다르면 409 `PRODUCT_023`.
3. SKU · 상품(숨김 · 삭제 포함)을 in 절로 읽어 판매 가능 조건(상품 삭제 안 됨 · 노출 · 판매중 && SKU 판매중 — internal SKU 조회의 `purchasable` 과 같은 규칙에서
   재고만 뺀 것, `SaleAvailability.isOpenForSale`)을 확인한다. 없는 SKU · 숨긴 상품 · 삭제된 상품 · 판매 종료는 모두 모아 409 `PRODUCT_022`.
4. 선점 **헤더만** INSERT 하고 flush 한다(RESERVED, `expires_at = now + ttl`) — 같은 주문의 동시 생성은 유니크 키에서 먼저 커밋된 쪽을 기다렸다가
   409 `PRODUCT_026` 로 끝나 **재고를 건드리지 않는다**. 차감을 먼저 하면 재고가 빠듯할 때 중복 요청이 409 대신 `PRODUCT_021` 을 받는다.
5. **모든 항목**에 SKU 오름차순으로 조건부 차감(`stock_managed = true and available_quantity >= qty`)을 시도한다. 1행이면 `deducted = true`.
6. 0행인 SKU 만 재고 행을 in 절로 **다시 읽는다**(같은 트랜잭션, READ COMMITTED 라 최신 커밋 값). 무제한이면 `deducted = false` 로 선점하고,
   관리 중 부족이거나 **행이 없으면(품절)** 부족이다. 차감 여부를 미리 읽은 스냅숏으로 정하지 않는다 — 읽은 뒤 어드민이 관리 여부를 바꾸면
   관리 SKU 를 차감 없이 선점하거나 무제한 SKU 를 부족으로 거절한다(TOCTOU).
7. 부족한 SKU 가 하나라도 있으면 모두 모아 409 `PRODUCT_021`("…: [1001, 1003]") — **예외가 같은 트랜잭션을 롤백해 앞서 차감한 재고와 헤더가 함께 사라진다(전체 해제)**.
   따로 보상 해제를 부르지 않는다. 없으면 `deducted` 가 정해진 항목을 INSERT 한다.

#### 결제 후 복원 (#85)

요청 `{ claimId, reservationId, reason: CANCELLATION | RETURN, items: [{ skuId, quantity }] }` (항목 1~100개, 수량 1~10000 — 선점과 같은 상한).
응답 200 `{ restorationId: String, claimId: String, reservationId: String, reason, items: [{ skuId: String, quantity, restored }] }` — 신규 · 같은 클레임의
재요청 모두 같은 모양이다. `reason` 은 선점 응답의 `status` 처럼 분기용 제어 코드 문자열이다. 항목은 SKU 아이디 오름차순이다.

- **확정된 선점의 상태는 바꾸지 않는다** (`CONFIRMED` 그대로 — 상태 전이 없음). 복원은 클레임마다 append-only 기록(`stock_restoration` · `_item`)으로 남기고,
  그 기록으로 멱등(클레임 아이디)과 상한(선점 수량 − 이미 복원한 수량)을 판정한다. **부분 클레임**(3개 중 1개 반품)이 한 선점에 여러 번 온다.
- **반품 복원 여부는 product-service 가 판단하지 않는다.** 검수 뒤 어드민이 "재고로 되돌림" 을 고른 반품만 order-service 가 `reason = RETURN` 으로 부르고,
  되돌리지 않는 반품(파손 · 불량)은 **부르지 않는다**.

처리 순서 (Facade 트랜잭션 하나, 기본 격리 READ COMMITTED):

1. 같은 `skuId` 는 수량을 합치고 SKU 아이디 오름차순으로 놓는다.
2. 선점 헤더를 **비관적 쓰기 잠금**(`@Lock(PESSIMISTIC_WRITE)` 정적 JPQL, PostgreSQL 에서는 `for no key update`)으로 읽는다. 없으면 404 `PRODUCT_003`.
   잠금 대기는 2000ms(호출자 Feign read timeout 3000ms 보다 짧게)까지이고, 넘으면 아무것도 바꾸지 않고 409 `PRODUCT_031`(재시도)이다.
   복원은 상태 전이가 없어 `@Version` 이 경합을 잡지 못한다 — 잠금이 없으면 같은 선점의 서로 다른 클레임 둘이 "이미 복원한 수량" 을 각자 읽고 함께 상한을 넘긴다.
   같은 클레임의 동시 재요청도 여기서 줄을 서 늦은 쪽이 3단계에서 먼저 커밋된 복원을 본다. 잠금 순서는 선점 헤더 → 재고 행(SKU 오름차순)으로
   해제 · 만료(헤더 UPDATE → 재고 오름차순)와 같아 교착이 없다.
3. 같은 `claimId` 의 복원이 있으면 — 선점 · 사유 · SKU 별 수량이 같으면 그 복원을 그대로 200(멱등, 선점 상태와 무관), 다르면 409 `PRODUCT_029`.
4. 선점이 `CONFIRMED` 가 아니면 409 `PRODUCT_027` — 결제 전(`RESERVED`) · 이미 해제(`RELEASED`)는 복원이 아니라 해제 경로다.
5. 이 선점에서 SKU 별로 이미 복원한 수량을 group by 한 번으로 읽는다(`idx_stock_restoration_reservation_id` → 항목 유니크 키 접두).
   재고를 되돌리지 않은 무제한 항목도 합에 들어간다 — 상한은 선점 수량 기준이다.
6. 항목마다 (선점 항목 수량 − 이미 복원한 수량)을 넘으면 — 선점에 없는 SKU 포함 — 모두 모아 409 `PRODUCT_028`("…: [1001, 9999]"). 아무것도 쓰지 않는다.
7. 복원 기록(헤더 · 항목)을 INSERT 하고 flush 한다. 클레임 유니크 키 위반(2단계 잠금을 비켜 간 동시 생성 — 다른 `reservationId` 로 온 경우)은 409 `PRODUCT_030`.
8. 선점 항목이 `deducted = true` 였던 SKU 만 **SKU 오름차순 가산 UPDATE**(`available_quantity += qty` — 관리 여부 무관, 해제와 같은 쿼리)를 한다 —
   무제한 SKU 는 `restored = false` 로 기록만 남는다.
   재고 행이 없어 0행이면 해제 경로와 같이 WARN 로그만 남기고 막지 않는다(재고 행은 지우지 않으므로 데이터 오류다).

### 3-3. 선점 상태 전이

```text
RESERVED ──확정──▶ CONFIRMED
   └──────해제 · 만료──▶ RELEASED (release_reason = RELEASED_BY_CALLER / EXPIRED / ORDER_EXPIRED / ORDER_CANCELED)
```

| `release_reason` | 누가 |
|------------------|------|
| `RELEASED_BY_CALLER` | internal 해제 API (주문 생성 실패 보상) |
| `EXPIRED` | 만료 스윕 (안전망) |
| `ORDER_EXPIRED` · `ORDER_CANCELED` | 주문 만료 · 결제 전 취소 이벤트 컨슈머 (§3-5) |

| 현재 | confirm | release |
|------|---------|---------|
| `RESERVED` (만료 시각 전 · 후, 스케줄러가 풀기 전 모두) | `CONFIRMED` 200 | `RELEASED` + 재고 복원 200 |
| `CONFIRMED` | 200 (그대로) | 409 `PRODUCT_024` |
| `RELEASED` | 409 `PRODUCT_025` | 200 (그대로) |
| 없음 | 404 `PRODUCT_003` | 404 `PRODUCT_003` |
| 동시 변경 (`@Version`) | 409 `PRODUCT_026` | 409 `PRODUCT_026` |

- 전이는 도메인 `StockReservation.confirm(now)` · `release(now, reason)` 만 한다. 상태를 저장(merge · 버전 검사 · flush)한 **뒤** `deducted` 항목을 SKU 오름차순으로
  복원한다 — 같은 해제가 동시에 와도 버전에서 진 쪽은 복원까지 가지 않아 재고가 한 번만 늘어난다.
- 만료 스케줄러(`StockReservationExpiryScheduler`)는 `stock.reservation.expiry-sweep.*`(기본 fixed-delay 60s · batch-size 100 · max-batches-per-run 10) 주기로
  `RESERVED && expires_at <= now` 를 `(expires_at, id)` 순으로 읽고(`idx_stock_reservation_status_expires_at_id`), **건마다 트랜잭션**으로 다시 읽어
  아직 만료 대상일 때만 `release(EXPIRED)` + 복원한다. 한 실행 안에서는 배치의 마지막 건 다음부터 이어 읽는다(keyset) — 실패한 건이 RESERVED 로 남아도
  같은 실행이 그 건으로 배치를 다시 채우지 않는다(head-of-line blocking 없음). 실패한 건은 다음 실행이 다시 읽는다.
  한 건의 실패는 로그만 남기고 다음 건으로 간다 — 409 `PRODUCT_026`(확정 · 다른 인스턴스와 경합)은 WARN, 그 밖의 업무 오류 · 예상 못 한 예외는 ERROR 이고
  업무 오류면 오류 코드를 남긴다. 확정과 만료가 겹치면 `@Version` 이 하나만 통과시킨다. 인스턴스가 여럿이어도 분산 락을 두지 않는다.
  **메시징이 켜져 있으면 역할은 안전망이다 (#309)** — 주문 만료 이벤트(§3-5)가 먼저 풀고, 스윕은 만료 시각 + `stock.reservation.expiry-sweep.event-grace`(기본 2분)가
  지나도 RESERVED 인 선점만 푼다. 주문 결제 기한이 선점 만료 시각과 같으므로(#13 C3) grace 가 없으면 스윕이 이벤트와 같은 기한에 돌아 상당수를 먼저 푼다 —
  grace 는 order 만료 스윕(30s) + 릴레이(1s) + 컨슈머 재시도 총 시간(`commerce.messaging.retry.*` 기본 약 15초) + 호스트 간 시계 오차보다 넉넉히 둔다 —
  짧으면 재시도 중인 이벤트보다 스윕이 먼저 풀어 WARN 오탐이 는다(재고는 틀어지지 않는다). 조회와 건별 재확인이 같은 기준 시각(`StockReservationProcessor.sweepCutoff`)을 쓴다.
  - 켜는 순서는 order(outbox 릴레이) → product, 끌 때는 반대다. product 만 켜져 있으면 모든 만료 선점이 grace 만큼 늦게 풀리고 WARN 이 매 실행 나온다 —
    WARN 이 계속되면 order 의 `MESSAGING_ENABLED` · 릴레이 상태부터 본다. order 쪽 발행이 아직 없는 과도기에 product 만 켜야 하면 `event-grace: 0s` 로 둔다.
  - 회원별 활성 시도 상한(#231)의 창은 선점 TTL 과 같게 두지만, 이벤트가 오지 않은 선점은 TTL + grace + 스윕 주기까지 남아 그 꼬리(약 3분)만큼 한 회원이
    묶는 재고가 상한을 조금 넘을 수 있다. 이벤트가 정상이면 TTL + 약 30초 안에 풀려 차이가 없다.
  - 안전망이 실제로 풀면 WARN(`released by safety-net sweep`, 건수 · grace)이다 — 이벤트가 오지 않은 신호다(발행 전 과도기 · order 릴레이 지연 · DLT · 컨슈머 정지).
    ERROR 가 아닌 이유: 주문 저장 실패로 **주문 없이 남은 선점**(#13 C3 — 같은 키 재시도가 없으면 스윕이 푼다)은 만료 이벤트가 나올 수 없어 늘 이 경로다.
    WARN 이 평소보다 늘면 order 릴레이 · DLT · `commerce.messaging.consumer.dlt.total` 을 본다.
  - 이벤트가 오지 않은 선점은 grace 동안 만료 시각이 지난 RESERVED 로 남는다. 확정은 만료 시각을 보지 않으므로 이 사이에 온 결제 확정은 200 `CONFIRMED` 다 —
    order 의 만료 후 결제(§3-4)는 재선점이 기존 선점을 200 으로 받고 확정한다. 재고가 grace 만큼 늦게 돌아오는 것이 비용이다.
    이때 재선점 응답의 `expiresAt` 은 이미 지난 기존 값일 수 있다 — 결제 기한으로 쓰지 말고, 재선점 뒤 곧바로 확정한다(§3-4).
  - **메시징이 꺼져 있으면(기본) 주 경로다** — grace 를 쓰지 않고 만료 시각에 바로 풀며 INFO 다.
- **만료 후 확정** — 스케줄러가 먼저 풀었으면 확정은 409 `PRODUCT_025` 다. order-service 의 처리는 아래 §3-4 를 따른다.
- 허용 전이 표 밖의 요청은 도메인이 `StockReservationTransitionException`(현재 상태 · 시도한 동작)으로 알리고, `StockReservationProcessor` 가
  `PRODUCT_024` · `PRODUCT_025` 를 붙인다 — domain 은 application 의 오류 코드를 모른다 (`coding-conventions.md` §8-1).

| 코드 | HTTP | 뜻 |
|------|------|----|
| `PRODUCT_003` | 404 | 없는 재고 선점 |
| `PRODUCT_021` | 409 | 재고 부족 (행 없는 SKU 포함) — 메시지에 SKU 아이디 목록 |
| `PRODUCT_022` | 409 | 판매 불가 SKU (없는 SKU · 숨긴 상품 · 삭제된 상품 · 판매 종료) — 메시지에 SKU 아이디 목록 |
| `PRODUCT_023` | 409 | 같은 주문의 활성 선점과 항목이 다르다 |
| `PRODUCT_024` | 409 | 이미 확정된 선점의 해제 |
| `PRODUCT_025` | 409 | 이미 해제 · 만료된 선점의 확정 |
| `PRODUCT_026` | 409 | 동시 변경(`@Version`) · 같은 주문의 동시 선점 생성 — 다시 시도한다 |
| `PRODUCT_027` | 409 | 결제 후 복원 — 선점이 확정(`CONFIRMED`)이 아니다 |
| `PRODUCT_028` | 409 | 결제 후 복원 — (선점 수량 − 이미 복원한 수량)을 넘는 SKU(선점에 없는 SKU 포함) — 메시지에 SKU 아이디 목록 |
| `PRODUCT_029` | 409 | 결제 후 복원 — 같은 클레임의 기존 복원과 선점 · 사유 · 항목이 다르다 |
| `PRODUCT_030` | 409 | 결제 후 복원 — 같은 클레임의 동시 복원 생성 — 다시 시도한다 |
| `PRODUCT_031` | 409 | 결제 후 복원 — 선점 헤더 잠금 대기 상한 초과(같은 선점을 처리 중) — 다시 시도한다 |
| `PRODUCT_112`~`PRODUCT_130` | 400 | 요청 검증 (`ProductValidationMessage`) — 선점 수량 상한 `PRODUCT_122`, 어드민 조정 · 이력 경로의 `skuId` 양수 `PRODUCT_123`, 어드민 재고 조회 `skuIds` `PRODUCT_124`~`PRODUCT_126`, 복원 `claimId` 필수 · 양수 `PRODUCT_127` · `PRODUCT_128`, `reservationId` 필수 `PRODUCT_129`, `reason` 필수 `PRODUCT_130`. 복원의 `reservationId` 양수와 `items` 이하는 선점 코드(`PRODUCT_121` · `PRODUCT_114`~`PRODUCT_120` · `PRODUCT_122`)를 그대로 쓴다 |

- 확정된 선점은 해제하지 않는다(`PRODUCT_024`). 결제 후 취소 · 반품의 재고는 위 "결제 후 복원" 경로로 되돌린다 — 선점 상태는 `CONFIRMED` 그대로다.

### 3-4. order-service 호출 규칙

- **주문을 PAID 로 확정하기 전에 선점 확정(`/confirmation`)의 200 · `CONFIRMED` 응답을 받아야 한다.** 확정 응답 없이 PAID 로 두면 만료 스케줄러가 선점을 풀어
  돈은 받았는데 재고는 다른 주문에 팔린다. 같은 결제 승인 이벤트가 다시 와도(릴레이 재발행 · 컨슈머 재전달) 확정을 **멱등으로 다시 부른다** — 이미 CONFIRMED 면 200 이다.
- **만료 후 확정(409 `PRODUCT_025`)** — 같은 `orderId` 로 다시 선점하고(해제된 주문은 활성 유니크 키에 걸리지 않는다) **곧바로 같은 흐름에서 확정**한다.
  재선점과 확정 사이를 비우면 새 선점도 `ttl` 뒤 다시 만료돼 같은 경합이 되풀이된다. 재선점이 `PRODUCT_021`(재고 부족) · `PRODUCT_022`(판매 불가)면
  `STOCK_UNAVAILABLE` 로 거절 회신하고 payment 가 전액 취소 대상으로 넘긴다 (`payment-guide.md` §6).
- **구현 (#308 PR-B1, `OrderStockProcessor#confirmOrReReserve(order)`)** — 트랜잭션 없음(`NEVER`), 주문을 바꾸지 않고 결과(`StockConfirmation`)만 돌려준다.
  결제 대기 · 만료 주문만 받는다(결제 전 취소된 주문은 부르는 쪽이 확정 · 재선점 없이 거절한다).
  1. 주문의 `stockReservationId` 를 확정한다 — 200 · `CONFIRMED` 이고 응답의 주문 아이디가 같으면 `CONFIRMED`.
  2. 확정이 409 `PRODUCT_025`(해제 · 만료) · 404 `PRODUCT_003`(없음)이면 같은 `orderId` · **주문 항목 스냅숏**의 SKU 별 수량 합(주문 생성과 같은 `quantitiesBySkuId`)으로
     재선점(`StockReservationPort#reReserve`)하고 곧바로 그 선점을 확정한다 — `RE_RESERVED_AND_CONFIRMED`. 재선점 응답은 같은 주문의 이미 확정된 선점(`CONFIRMED`,
     앞선 처리가 반영 전에 끊긴 재전달)도 받고 만료 시각은 보지 않는다.
  3. 재선점 `PRODUCT_021` · `PRODUCT_022` 는 예외가 아니라 `STOCK_UNAVAILABLE` 결과다.
  4. 그 밖은 예외다 — `PRODUCT_026` · 타임아웃 · 5xx · 서킷 · 모르는 4xx · 읽을 수 없는 응답 · 재선점 직후 확정이 다시 해제는 503 `ORDER_002`(재전달로 다시 부른다),
     `PRODUCT_023`(같은 주문의 다른 항목) · 다른 주문의 선점이 확정됨은 500 `ORDER_017`(다시 해도 같다, error 로그). 여기서 다시 보내지 않는다.
  확정 · 재선점이 모두 멱등이라 재전달이 처음부터 다시 불러도 재고가 두 번 움직이지 않는다.
- **409 는 `resultCode` 로 분기한다.** `PRODUCT_026`(동시 변경 · 동시 생성) · `PRODUCT_030`(같은 클레임의 동시 복원 생성) ·
  `PRODUCT_031`(선점 잠금 대기 초과)만 재시도 대상이고 **새 트랜잭션(새 요청)** 으로 다시 부른다 — 다시 부르면 바뀐 상태를 기준으로 답한다.
  재시도는 **상한을 둔다(예: 3회, 간격을 늘려 가며)** — 넘으면 영속 재전송(아래 복원 보장)으로 넘긴다.
  `PRODUCT_030` 재시도는 같은 본문이면 먼저 끝난 복원으로 200, 다른 선점으로 보냈으면 `PRODUCT_029`(같은 claimId 를 두 선점에 쓴 호출자 버그 — 종결)다.
  `PRODUCT_021` · `PRODUCT_022` · `PRODUCT_023` · `PRODUCT_024` · `PRODUCT_025` · `PRODUCT_027` · `PRODUCT_028` · `PRODUCT_029` 는 재시도해도 결과가 같은 종결 오류다.
- **결제 후 복원(`/internal/v1/stock-restorations`)은 클레임이 확정될 때 부른다** — 결제 후 취소는 취소 확정(환불 요청과 같은 흐름), 반품은 검수 뒤
  어드민이 "재고로 되돌림" 을 고른 경우만(`reason = RETURN`). 되돌리지 않는 반품은 부르지 않는다. **`claimId` 가 멱등 키**다 — 타임아웃 · 재시도는
  같은 `claimId` · 같은 본문으로 다시 부른다(재고는 한 번만 늘고 200). 같은 클레임에 다른 수량을 보내면 `PRODUCT_029` 이므로, 클레임 수량을 바꿔야 하면
  새 클레임으로 다룬다. 항목 수량은 그 클레임의 SKU 별 수량이고 선점의 `reservationId` 는 주문에 저장한 확정 선점이다.
  `PRODUCT_028` 은 호출한 쪽의 클레임 수량 계산 오류(확정 · 이미 복원한 수량 초과)다 — 조용히 완료 처리하지 않는다.
- **복원의 클레임 아이디는 order-service 가 먼저 만든 클레임 행의 아이디다** (#16 · #17 이 지킬 호출자 계약).
  - 결제 후 취소는 **경로와 상관없이** — 고객 취소 · 어드민 취소 · PG 웹훅 / PG 콘솔 취소 · 자동 전액 취소(재선점 실패 등) — order-service 가 먼저 클레임 행을
    만들고 그 `claimId` 로 복원한다. 재시도마다 새 아이디를 만들지 않는다 — 새 아이디면 멱등이 깨져 재고가 두 번 는다(상한 안이면 409 도 나지 않는다).
  - **복원 호출은 영속적으로 보장한다.** 클레임에 "재고 복원 대기" 표시를 두고 200 을 받으면 지운다. 실패(타임아웃 · 서킷 오픈 · 재시도 대상 409 상한 초과)하면
    스케줄러가 **같은 claimId · 같은 본문**으로 다시 보낸다(클레임 쪽 재전송이다 — 결제 반영은 재전송 대신 이벤트 재전달 · DLT 를 쓴다, `payment-guide.md` §6).
    종결 409 는 어드민에 노출한다. 결제 반영 경합(확정 뒤 취소가 이김)의 복원은 클레임 행 대신 `order_payment.restoration_claim_id` 를 claimId 로 쓴다(#308 PR-C1).
    이 claimId 는 거절 기록 INSERT 때 한 번 만들고 재시도 · 재전달은 그 값을 다시 쓴다. `PRODUCT_028` 은 일부 수량만 외부 복원돼도 반환되므로
    전량 복원 성공으로 간주하지 않는다. 의도는 미종결로 유지하고 DLT · 운영 확인으로 넘긴다. `PRODUCT_027` · `PRODUCT_029` · 복원의 404 `PRODUCT_003` 도
    DLT(버그 신호), 그 밖은 이벤트 재전달로 다시 부른다(§3-6).
- **해제(`/release`) 프로브 (#308 PR-C1)** — order-service 가 해제를 부르는 곳은 결제 승인 소비가 **취소 주문**을 만나 확정 · 재선점 없이 거절하기 전 하나다.
  후보 선점(재선점 증거 `order_stock_confirmation.stock_reservation_id` → 주문의 `stock_reservation_id`)마다 해제를 부른다 — 200 은 RESERVED 를 풀었거나 이미 RELEASED
  (취소 주문이니 풀린 것이 맞다), 409 `PRODUCT_024` 는 **확정 선점 증거**(그 선점을 복원한다), 404 `PRODUCT_003` 은 후보 아님, `PRODUCT_026` · `PRODUCT_031` · 5xx ·
  타임아웃은 재전달로 다시 한다. 확정 선점이 둘이면 데이터 이상(DLT)이다. **재선점(reserve)을 조회 대용으로 쓰지 않는다** — 취소 주문에 새 선점을 만든다.
  - **복원을 부른 클레임은 철회하지 않는다.** 환불이 실패(`REFUND_FAILED`)해도 환불만 재시도한다 — 재고를 다시 빼는(복원을 되돌리는) API 는 없다.
- **409 를 같은 트랜잭션 안에서 잡고 계속하지 않는다.** product-service 안에서도 어댑터가 409 로 바꾼 시점에는 flush 가 이미 실패해 트랜잭션이 rollback-only 다 —
  잡고 계속하면 커밋에서 실패한다. order-service 도 Feign 409 를 받은 트랜잭션에서 주문 상태를 바꾸고 재시도까지 하지 말고, 재시도는 새 트랜잭션에서 한다.
- **확정 · 해제 · 복원은 `reservationId` 로 대상 선점을 식별한다** — 서비스 토큰(`SERVICE_order-service`)을 가진 호출자를 신뢰한다는 전제다. order-service 는 자기 주문의
  `reservationId` 만 저장 · 사용한다.
- **주문 만료 · 결제 전 취소의 해제는 이벤트다** (§3-5) — #96이 주문 만료 전이와 같은 트랜잭션으로 `order-expired`를 outbox에 넣는다.
  `order-canceled` 는 #16 의 결제 전 고객 취소(`PENDING_PAYMENT → CANCELED`, §1-1)가 전이와 **같은 트랜잭션으로** `OrderEventPort` 를 거쳐 outbox 에 넣는다
  (payload 는 §3-5 와 같고 `reason` 은 취소 사유 코드). 결제 뒤 취소(PAID · MAKING · PREPARING)의 재고는 선점 해제가 아니라 결제 후 복원(§3-4)이라 이 이벤트 대상이 아니다.
  어드민이 결제 전 취소를 더하면(#17 PR-2) 같은 이벤트를 같은 방식으로 낸다.
  C3 주문 생성 실패는 공유 선점의 보상 해제를 호출하지 않는다. 같은 키·주문 ID로 복구하며 재시도가 없으면 product의 선점 만료 스윕이 푼다. internal 해제(`/release`) API 자체는 product-service 계약으로 유지한다.
- **오류 메시지를 고객 응답에 그대로 넘기지 않는다.** `PRODUCT_021` · `PRODUCT_022` · `PRODUCT_028` 메시지에는 SKU 아이디 목록이 실린다 — order-service 는 자기 오류 코드
  (예: `ORDER_*`)와 고객용 문구로 바꾸고, 필요한 SKU 정보는 자기 주문 항목에서 골라 보여 준다.

### 3-5. 주문 만료 · 취소 이벤트 → 선점 해제 (#309)

order-service 가 낸 주문 만료 · 결제 전 취소를 product-service 컨슈머(`OrderStockReleaseEventListener`)가 받아 선점을 푼다. 공통 규칙은 `coding-conventions.md` §12 ·
`core/messaging-core/README.md` 다. `MESSAGING_ENABLED=false`(기본)면 컨슈머가 뜨지 않고 지금처럼 internal 해제 · 만료 스윕이 푼다.
메시징이 꺼져 있으면 order-service 는 이벤트를 outbox(`orders.outbox`)에 쌓기만 하고, 켜면 쌓인 것부터 나간다.

| 항목 | 값 |
|------|----|
| 토픽 | `<ns>.order.order-expired` · `<ns>.order.order-canceled` (+ `.dlt`, `docker/kafka/topics.txt`) — 파티션 키는 주문 아이디 문자열 |
| 봉투 | `eventType` = `order-expired` / `order-canceled`, `aggregateType` = `order`, `aggregateId` = 주문 아이디, `schemaVersion` = 1, `producer` = `order`. 발생 시각은 봉투 `occurredAt` |
| 컨슈머 그룹 | `<ns>.product.order-stock-release` (두 토픽을 한 그룹이 받는다). `order-expired` 는 payment 도 별도 그룹 `<ns>.payment.order-expiry` 로 받아 결제키 없는 결제 대기를 버린다(#892, `payment-guide.md` §5-1 — 게이트 기본 OFF) |
| 해제 사유 | `order-expired` → `ORDER_EXPIRED`, `order-canceled` → `ORDER_CANCELED` |
| `reason` 코드 | `order-expired` → `PAYMENT_TIMEOUT`, `order-canceled` → 고객 취소 사유 `CHANGE_OF_MIND` · `ORDER_MISTAKE` · `PAYMENT_ISSUE` · `OTHER` (`OrderCancelReason`, 더하기만 한다) |

payload (두 이벤트 모두 같은 모양 — **이 JSON 이 계약 정본이다**. product-service 리스너 테스트가 이 블록을 읽어 역직렬화한다):

```json
{ "orderId": "1840000000000000001", "reservationId": "1840000000000000002", "reason": "PAYMENT_TIMEOUT" }
```

- 아이디는 문자열이다(JS 정밀도, `JobRunMessage` 와 같다). **`reservationId` 가 해제 키**이고 `orderId` 는 교차 검증이다 — 주문 아이디로 풀면 §3-4 "만료 후 확정 → 같은 `orderId` 로 재선점"
  뒤에 늦게 온 옛 `order-expired` 가 새 RESERVED 선점을 푼다. `reason` 은 order-service 소유 코드이고 product-service 는 읽지 않는다(모르는 필드는 무시).
  SKU · 수량은 싣지 않는다 — product-service 가 선점 항목을 갖고 있다.
- 처리 — 처리 기록(`processed_event`)과 해제 · 재고 복원이 한 트랜잭션이다(`IdempotentEventProcessor.process`). 전이 · 저장 순서는 §3-3 과 같다(상태 먼저 저장 → 복원).

  | 결과 | 처리 |
  |------|------|
  | RESERVED → RELEASED + 재고 복원 | 정상 |
  | 이미 RELEASED (스윕 · internal 해제가 먼저 풂, 같은 이벤트 재전달) | 정상 — 아무것도 바꾸지 않는다 |
  | CONFIRMED (결제가 먼저 끝남) | WARN(eventId · reservationId · orderId) 후 정상 — 기록을 남기고 풀지 않는다 |
  | 선점 없음 · `orderId` 불일치 · 아이디 형식 오류 · 모르는 새 버전 · 읽을 수 없는 봉투 | 계약 위반 — 재시도 없이 DLT, 기록 롤백 |
  | 동시 변경 `PRODUCT_026` · DB 오류 | 컨슈머 안 재시도(`commerce.messaging.retry.*`) 뒤 DLT |
- **internal 재조회를 하지 않는다** — `coding-conventions.md` §12 "재고를 바꾸는 컨슈머는 원본 서비스로 재조회" 의 예외다. 이 컨슈머는 RESERVED 를 푸는 일만 해 효과가 TTL 만료와 같고,
  CONFIRMED 는 건드리지 않는다. 위조 이벤트의 최대 피해는 결제 대기 재고가 TTL 보다 일찍 풀리는 것이고, 그 주문의 확정은 `PRODUCT_025` → 재선점(§3-4)으로 흡수된다.
  클러스터는 PLAINTEXT · ACL 없음이다. 결제 이벤트(#308)도 봉투 서명 · SASL · ACL 을 더하지 않기로 했다 — 돈 · 재고를 바꾸는 결제 승인 컨슈머는
  payment internal 재조회로 진위를 확정한다(`payment-guide.md` §6). 클러스터 인증 · ACL 은 운영 인프라 과제로 따로 본다.
- DLT 재처리는 사람이 한다(messaging-core README). DLT 에 남은 선점은 만료 스윕(안전망, §3-3)이 TTL 뒤 푼다.

### 3-6. 결제 승인 소비 (#308 PR-B2 · PR-C1)

`PaymentApprovedEventListener` → `OrderPaymentEventUseCase` → `OrderPaymentEventFacade`가 `payment-approved` v1을 처리한다.
토픽은 `<ns>.payment.payment-approved`, 그룹은 `<ns>.order.payment-approved`, Kafka key와 aggregateId는 payload.orderId다.
원격 I/O가 있어 Facade는 `NEVER`, DB 쓰기만 `OrderPaymentProcessor.complete`의 `REQUIRES_NEW(timeout=10s)`다.

1. 봉투 종류/생산자/aggregate/version, 양수 문자열 ID, 통화·양수금액·승인시각·수단 코드를 검증한다. inbox에 있으면 건너뛴다.
2. `PaymentApprovalProcessor`만 payment internal을 조회하고 이벤트와 ID/회원/금액/통화/승인시각/수단을 대조한다. 승인시각은 timestamp(6)에 맞춰 마이크로초로 자른다.
   Facade에는 `VerifiedPayment` application model만 넘긴다. 404/400/계약위반/알림↔원본 불일치는 즉시 DLT, 401/403/5xx/timeout은 재시도다.
3. 원본↔주문의 소유/금액/통화 불일치는 `PAYMENT_MISMATCH` 회신이다. 주문 없음은 `ORDER_NOT_FOUND`, 다른 결제로 이미 결제완료면 `ALREADY_PAID`다.
   CANCELED는 확정·재선점 없이 `ORDER_CANCELED`(그 전에 해제 프로브 — 아래 "확정 뒤 취소 복구"). PENDING_PAYMENT/EXPIRED만 §3-4의 확정·재선점→즉시확정을 호출한다.
   재선점이 새 선점 ID를 주면 확정 **전에** `orders.order_stock_confirmation`에 REQUIRES_NEW(timeout=5s)로 upsert하고, 실패하면 확정을 부르지 않는다.
4. DONE이 아닌 결제는 WARN + `REJECTED_PAYMENT_NOT_DONE` 기록/inbox를 남긴다. CANCELED(전액취소)는 회신 없이 끝내고,
   PARTIAL_CANCELED 등 잔액이 남을 수 있는 상태는 `PAYMENT_NOT_DONE` 거절 회신을 낸다. 조회 amount는 원승인 총액이므로 잔액을 계산하지 않는다.
5. DB 쓰기 순서는 **주문 @Version flush → order_payment INSERT → inbox → 회신 outbox**다. 성공 회신 `order-paid`는
   `{orderId,paymentId,stockReservationId,paidAt}`, 거절 `order-payment-rejected`는 `{orderId,paymentId,reason}`(모든 ID 문자열)다. 한 트랜잭션에 커밋/롤백한다.
6. 주문 버전·결제/주문/inbox 유니크 경합은 롤백된 tx 밖에서 잡고 새 tx로 최대3회 재판정한다. 소진은 Kafka 재시도다.
   이미 받은 확정선점 ID는 이 로컬 재시도 동안 유지한다. 취소가 이겼으면 `REJECTED_ORDER_CANCELED.stock_reservation_id`에 남겨 복원한다(아래 PR-C1).
   다른 결제가 이겼으면 `REJECTED_ALREADY_PAID`에 선점을 넣지 않는다(이긴 주문의 재고를 복원하면 안 된다).
7. inbox 보존7d가 지난 재처리/서로 다른 eventId의 같은 payment도 영구 `order_payment.payment_id` 기록으로 회신 중복을 막는다.
   기존 회신은 outbox가 전달하며 중복 알림 때 새 회신을 만들지 않는다. DB 커밋 뒤 ack 전 재시작은 같은 inbox로 거른다.

**배포 gate** — `MESSAGING_ENABLED=true`와 `ORDER_PAYMENT_APPROVAL_CONSUMER_ENABLED=true`(기본 false)가 모두 필요하다.
전용 소비 gate를 켤 때만 `OrderPaymentConsumerConfig`가 승인/성공회신/거절회신 토픽과 각 `.dlt` 6개를 확인한다. 없거나 Kafka 불통이면 기동 실패다.
gate OFF에서는 기존 required-topics(만료 토픽)만 확인하므로 기존 만료 outbox 릴레이를 계속 운영할 수 있다.
**PR-C2 · PR-C3 · #15 완료 전에는 소비 gate와 운영 payment.enabled를 열지 않는다** — 아래 "남은 복구창(PR-C2)" 이 아직 열려 있다.

**확정 뒤 취소 복구 (#308 PR-C1)** — 확정 성공 뒤 DB 기록 전에 프로세스가 끊기고 그 사이 고객 취소가 커밋되면 재전달은 CANCELED부터 보고,
메모리의 확정선점 ID는 사라졌다. 확정 대상은 두 곳 중 하나로 영속돼 있다 — 첫 확정은 `orders.stock_reservation_id`, 재선점 확정은 확정 **전에** 커밋한
`orders.order_stock_confirmation(payment_id PK)`. 재전달이 CANCELED를 만나면 그 두 후보로 해제 프로브(§3-4)를 부른다.

| 프로브 결과 | 처리 |
|------|------|
| 모두 200 · 404 | 확정 전 취소 — 지금처럼 `REJECTED_ORDER_CANCELED`(선점 없음) 기록 + inbox + 회신. 복원 없음 |
| 409 `PRODUCT_024` 하나 | 그 선점으로 아래 복원 |
| `PRODUCT_026` · `PRODUCT_031` · 5xx · 타임아웃 · 서킷 | 503 `ORDER_002` — Kafka 재시도. product 장애가 재시도 예산(아래 "재시도와 liveness")보다 길면 DLT |
| 409 `PRODUCT_024` 둘 | 500 `ORDER_017` — DLT(재선점은 앞 선점이 풀렸을 때만 하므로 데이터 이상) |

**결제 전 취소 거절과 product 가용성 (#582)** — 프로브가 503 `ORDER_002`(위 표의 장애 행)로 끝나면 스윕 켜짐 여부로 갈린다.

- 스윕 켜짐(`order.payment-restoration.sweep.enabled=true`) — 확정 없음으로 보고 일반 `REJECTED_ORDER_CANCELED` 거절을 기록 · 회신한다(WARN 한 줄).
  환불이 product 장애를 기다리지 않는다. #582 C 이후 원격 확정은 모두 `CONFIRMATION_ATTEMPT` 행을 먼저 커밋하므로, 프로브가 못 본 확정 선점은
  스윕이 그 행을 "결제 기록은 있으나 이 선점을 책임지지 않음"으로 판정해 `ABANDONED_CONFIRMATION` 으로 바꾸고, product 가 돌아오면 같은 claim 으로 복원한다.
  복원은 원장에만 남고 회신을 더 내지 않는다 — 회신은 이 거절 한 번이다.
- 스윕 꺼짐 — 복원할 주체가 없으므로 기존처럼 재시도 · DLT 다.
- `ORDER_017`(확정 둘) 등 다시 해도 같은 불일치는 스윕 여부와 무관하게 DLT 다.
- 남는 틈: #582 C 이전 버전이 남긴 확정(작업 행 없음)은 프로브만 찾을 수 있다. 그 시기의 DLT 는 product 가 정상일 때 재처리한다(`deploy-guide.md` #582 체크리스트).

복원(멱등) — 이번 처리가 확정 200을 받은 경합(버전 충돌 → 다시 읽어 CANCELED)도 같은 경로다. 최종 짧은 트랜잭션은 기존 주문 소유 NOWAIT 잠금을 재사용하며
`orders → order_payment → inbox/outbox` 순서로 처리한다. PAID 기록 선행이면 복원하지 않고, 같은 주문·선점의 모든 payment 복원 의도(대기/완료)가 있으면 claim을 복제하지 않는다.
초기 선점과 재선점 반환 ID 각각 confirm 전에 의도를 검사하고, 잠금 후 최종 PAID 판정에서 다시 검사한다. 늦게 돌아온 confirm 200도 fence를 넘지 못한다.
다른 DONE 결제의 차단 결과는 기존 `REJECTED_STOCK_UNAVAILABLE`다. 의도 INSERT가 주문 버전을 바꾸지 않아 `@Version`만으로는 상호 배제가 되지 않는다.
조건부 버전 증가/별도 fence 컬럼 대안은 추가 규약이 필요하므로 기존 단기 잠금을 사용한다. 원격 I/O는 잠금 밖이며 충돌은 최대 3회 새 트랜잭션 후 Kafka 예산으로 넘긴다.

1. REQUIRES_NEW — `order_payment(REJECTED_ORDER_CANCELED, stock_reservation_id, restoration_claim_id = 새 Snowflake)` INSERT. inbox · 회신은 아직 쓰지 않는다.
2. tx 밖 — `POST /internal/v1/stock-restorations {claimId = restoration_claim_id, reservationId, reason = CANCELLATION, items = 주문 스냅숏 SKU 별 수량 합}`.
   200 → 3. `PRODUCT_028` → 미종결 의도 유지 · ERROR/DLT · 운영 확인. `PRODUCT_027` · `PRODUCT_029` · 404 `PRODUCT_003` → DLT.
   `PRODUCT_026` · `PRODUCT_030` · `PRODUCT_031` · 5xx · 타임아웃 → 재시도.
3. REQUIRES_NEW — `restored_at` 조건부 UPDATE(`… and restored_at is null`, 영향 행 수 확인) → inbox → 영향 1행일 때만 `order-payment-rejected(ORDER_CANCELED)` outbox.
   0행이면(같은 결제의 다른 처리가 먼저 마무리) inbox만 남긴다.

재전달은 inbox가 없으므로 다시 들어와 `order_payment`가 `awaitsRestoration()`(취소 거절 · 선점 · claimId 있음 · `restored_at` 없음)이면 프로브 · 확정 없이 2부터 같은
claimId로 재개한다. 회신은 3의 한 번뿐이다. 재전달 때 결제가 이미 전액 취소(CANCELED)면 일반 거절과 같이 회신하지 않는다.

확정 200을 받았으나 다른 처리가 결제 반영을 먼저 커밋한 경우, 결제 기록이나 #582 C 작업 원장의 선점 소유 근거를 확인한 뒤 inbox를 남긴다.
두 곳 모두 근거가 없으면 ERROR 로그(orderId · paymentId · reservationId · eventId)를 남기고 DLT로 보낸다.

거절 회신을 커밋하기 전에 프로브 장애나 복원 오류로 DLT에 도달하면 payment는 회신을 기다린다.
미기록 확정이 DLT에 도달하면 다른 처리의 기존 거절 회신 유무부터 확인한다. 재처리 담당은 원인을 고친 뒤 재전송하고 재고 복원·회신·환불을 확인한다.
DLT · 복원 대기 행의 자동 재처리 스윕은 #582 이고, **소비 게이트를 열기 전에 닫아야 한다.** 그 전까지 아래 쿼리로 점검한다.

**#582 A 저장 기반:** `orders.order_stock_restoration`에 확정 선점·claim마다 유니크 작업 한 행을 둔다.
출처는 PAYMENT_RECORD, 상태는 RESTORE_PENDING·HELD·RESTORED만 지원한다. 다음 시각 이하의 대기를 시각·id 순으로 제한 조회하고,
상태·마이크로초 다음 시각 CAS로 선점과 HELD를 갱신한다. 같은 claim 복원 증거는 HELD에서도 RESTORED로 마무리할 수 있다.
쓰기 전체는 호출자 트랜잭션에 참여하며 저장 뒤 merge는 금지한다(`coding-conventions.md` §9-4a).
A 저장 기반 위에 B1이 결제 반영 producer와 인라인 완료를 연결한다. 새 CANCELED·승인 근거가 있는 NOT_DONE 복원 의도와 작업원장은 같은 커밋이다.
기존 pending 재전달에서 작업이 없으면 동일 claim으로 보충하고, 있으면 claim·order·payment·reservation·origin을 모두 대조한다.
불일치는 재시도 불가로 중단하며 덮어쓰거나 새 claim으로 우회하지 않는다. 기존 작업의 attempts·next_attempt_at·상태는 보존한다.
`order.payment-restoration.min-age`는 기본 5분, 0~1일이며 최초 등록 시각 + min-age를 다음 시각으로 한 번 저장한다. created_at 필터는 쓰지 않는다.
product 복원 성공 뒤 결제 restored_at·작업 RESTORED·inbox·필요한 거절 outbox를 한 커밋으로 마무리한다.
결제 restored_at 조건부 UPDATE 승자만 회신하며 이미 전액 취소된 결제는 회신하지 않는다. 완료 실패는 같은 claim의 재전달로 수렴한다.
#582 소비·운영 결제 게이트는 계속 닫는다. B2-E2는 PAYMENT_RECORD 범위에서 기본 OFF 스윕을 연결한다.
작업 `created_at`은 작업 등록 시각이다. 과거 결제 대기 나이는 `order_payment.created_at`으로 계산한다.
운영 DDL `ddl/order-stock-restoration.sql`은 미복원 C1·NOT_DONE 기록을 backfill하며 같은 claim의 기존 작업 상태·시각은 보존한다.
원천 중복 claim이나 기존 작업과 주문·결제·선점이 다른 claim, 중복 reservation은 전체 트랜잭션을 실패시킨다.
backfill 중 두 테이블 쓰기 잠금이 필요하다. 후속 producer 배포와 구버전 트랜잭션 drain 뒤 재실행하여 혼합 배포 누락을 채운 후 스윕을 켠다.

**#582 B2-E1 복원 실행:** 내부 유스케이스가 due PAYMENT_RECORD 대기를 순서대로 최대 10건 읽는다.
각 건의 출처 조회는 독립 CAS, 원격 효과, 실패 격리를 위해 분리한다.
선점은 상태·다음 시각 CAS와 독립 커밋으로 확정하며, 원장·주문 스냅숏·작업 출처와 PAID 충돌을 확인한다.
첫 결제 재조회에서 출처·금액·통화·승인 근거를 대조한 뒤 저장한 claim·선점·SKU 수량으로 product를 호출한다.
product 성공 뒤에 회신 판정용 결제 재조회를 한 번 더 한다. 두 조회와 상품 호출은 DB 트랜잭션 밖이다.
상품의 003·027·028·029 및 출처 불일치는 해당 선점이 그대로일 때만 HELD로 기록한다. 전송·응답 장애는 다음 시각부터 같은 claim으로 재시도한다.
검증된 같은 claim의 늦은 성공은 HELD에서도 완료할 수 있다. 동일 출처의 이미 완료된 결제는 기존 restored_at으로 작업행을 맞춘다.
완료는 결제 CAS → 작업 갱신 → 필요한 거절 outbox 순서로 한 커밋이다. 마지막 원천이 CANCELED면 회신은 0건이다.
스윕은 inbox를 쓰지 않는다. 최종 조회 뒤 전액취소되거나 이전 원천을 읽은 B1 인라인 실행이 CAS를 먼저 이기면 회신이 남을 수 있다.
payment의 회신 처리와 자동 취소 획득이 자체 원장 상태·잔액·기존 작업을 다시 확인한다. #591 재대조는 복원 전에 거절 원장을 볼 수 있다.

**#582 B2-E2 스케줄러:** 스윕을 켠 경우 전용 ShedLock 아래 한 배치를 실행한다. 기본 fixed delay와 첫 지연은 1분(1초~1일),
배치 크기는 5건(1~10), 행 재시도는 초기 1분 이상·최대 기본 1시간(1일 이내)이다. 락 기본 5분이며 최대 1시간이다.
락 최저 명목 예산은 due 조회 5초 + 행당 45초 × 배치 크기 + 락 I/O·여유 60초다. 행당 45초에는 DB 30초(선점·재검증·완료와 보류 갱신)
및 HTTP 15초(PAYMENT_RECORD의 결제 GET 두 번·상품 POST 한 번)가 포함된다. C 처리의 HTTP는 상품 해제와 복원 두 번까지다. 기동 시 해당 Feign 설정의 연결 2초·읽기 3초 상한을 확인하고 `Retryer` 속성 덮어쓰기를 거절한다.
명목 예산은 정상 단일 HTTP 요청 기준이다. 연결 풀 획득·DNS·리다이렉트·드라이버·스케줄러 및 JVM 정지의 벽시계 시간을 보증하지 않는다. 락과 행 lease가 먼저 만료될 수 있다. 행 CAS와 동일 claim으로 중복 효과를 막는다.
기존 스케줄러가 스윕을 기다리지 않도록 order 스케줄러 풀을 4개로 둔다. 실제 DLT 복구는 PAYMENT_RECORD가 커밋된 사건을 대상으로 한다.

**#582 C**에서는 최초·재선점 확정 전에 주문 잠금 아래 B2 원장에 선점별 `CONFIRMATION_ATTEMPT`와 claim을 커밋한다.
PAID는 자기 선점의 후보를 같은 트랜잭션에서 인수한다. B1 복원 의도가 인수하는 경우 동일 claim으로 `PAYMENT_RECORD`를 기록한다.
원격 확정 결과가 모호하거나 반영 커밋이 실패한 경우 후보를 보존한다. 확정의 PRODUCT_003/025가 확인되면 해당 후보를 제거하고 기존 재선점·오류 흐름을 따른다.

다른 결제가 같은 후보를 공유하면 원격 확정 전에 그 결제 ID도 커밋한다. 스윕은 참여 결제 중 하나의 유효한 결과 또는 주문의 PAID가 커밋된 후에 후보를 판정한다. 이미 PAID·결제 복원 의도가 책임지는 선점에는 원격 호출 없이 추적을 끝낸다.
책임지는 기록이 없는 후보는 같은 주문 잠금으로 `ABANDONED_CONFIRMATION`을 커밋한다. 이후 이 선점은 재시도 확정과 최종 PAID 검사에서 차단한다.
다음 실행은 상품 해제 결과로 원격 확정 경합을 판정한다. 해제가 이기면 RELEASED를 확인하고 후보를 제거한다. 확정이 이긴 PRODUCT_024라면
주문 스냅숏 수량과 후보의 같은 claim으로 복원한다. 복원 완료는 원장에만 기록하며 결제 결과·주문 상태·inbox·outbox를 바꾸지 않는다.
상품이 CONFIRMED 상태를 보존하는 선점은 같은 주문에서 다시 사용할 수 없다. 구매를 계속하려면 새 주문이 필요하다.
오류와 복원 뒤 커밋 실패는 B2의 lease·재시도·HELD 정책을 따른다. 아직 결제 결정이 없는 후보는 나중에 다시 조회하며 원격 효과를 내지 않는다.
배포 전에 원장 출처 제약은 `ddl/order-abandoned-confirmation.sql`로 적용한다. 이전 소비자가 남긴 미기록 선점은 복원 근거를 별도로 확인한다.

**#582 지표 · 적체 경고:** order 가 아래 게이지를 단다. 조회 실패는 NaN 과 `commerce.order.payment-restoration.observation.failed.total` 이다(정상 0 과 구분).

| 지표 | 뜻 |
|------|-----|
| `commerce.order.payment-restoration.pending.count` | `RESTORE_PENDING` 작업 수(확정 시도 후보 포함 — 정상 결제에서도 잠깐 생긴다) |
| `commerce.order.payment-restoration.held.count` | `HELD` 작업 수 — 0 이 아니면 사람이 볼 대상 |
| `commerce.order.payment-restoration.pending.oldest.age` | 가장 오래된 대기 작업의 등록 뒤 시간(초) |
| `commerce.messaging.consumer.dlt.total{topic=…payment.payment-approved.dlt}` | 결제 반영 DLT 건수(messaging-core). #477 A2 가 같은 DLT 를 어드민 CRITICAL 알림으로 낸다 |

스윕 틱마다 가장 오래된 대기 나이가 `order.payment-restoration.backlog-warn-age`(기본 30분) 이상이면 WARN
`payment restoration backlog aging`, `backlog-error-age`(기본 2시간) 이상이면 ERROR `payment restoration backlog too old`,
HELD 가 있으면 WARN `payment restoration held for manual review` 를 남긴다(건수 · 나이만, 같은 심각도는 1분에 한 번). 운영 알림 규칙은 이 문구를 잡는다.
스윕이 꺼져 있으면 경고도 없으므로 게이지를 함께 본다. HELD 해제는 원인을 고친 뒤 운영 SQL 로 `RESTORE_PENDING` 으로 되돌린다.
어드민 화면 알림(HELD · 장기 대기)은 후속 #808 이다.

payment의 #591 재대조는 order 원천 `order_payment` 결과가 이미 존재하지만 회신 전달이 유실·DLT로 끝난 경우에만 payment 기록을 복구한다. 승인 소비가 DLT로 가 원천 결과가 없거나 재고 복원 처리가 멈춘 경우를 해결하지 않으며, 이 경로는 #582 복원과 재전달이 담당한다. 원천 거절 기록만으로 복원 완료를 추정하지 않고 실제 자동 PG 취소는 #579가 실행 직전 상태·잔액을 다시 검증한다.

```sql
-- 복원 대기(awaitsRestoration) 행 수 · 가장 오래된 나이
select count(*), now() - min(created_at) as oldest_age
from orders.order_payment
where result = 'REJECTED_ORDER_CANCELED' and stock_reservation_id is not null and restoration_claim_id is not null and restored_at is null;

-- B2 형식 행(확정 선점은 있는데 복원 클레임이 없음) — PR-C1 은 복원하지 않는다. 0 이어야 한다
select count(*) from orders.order_payment
where result = 'REJECTED_ORDER_CANCELED' and stock_reservation_id is not null and restoration_claim_id is null;
```

`PRODUCT_028` 진단은 위 복원 대기와 DLT를 order/payment/reservation/claim 식별자로 대조한다. 소비 OFF · 영향 주문 차단 후 product의 claim별/SKU별 복원 원장과
남은 수량을 확인하고, 책임자와 승인된 보정 경로를 협의한다. 실제 복원 증거를 확인한 뒤 재처리/종결을 결정한다. 수량 10 중 3만 복원돼도 10 요청은 028이므로
028만 무한 재전송하거나 근거 없이 `restored_at`을 채우지 않는다. 오류에서는 `restored_at` · inbox · 회신 outbox를 쓰지 않는다.

이 fence는 **product 호출 전에 order 의도를 남긴 복원 경로**에 한정된다. 인라인 주문 반영과 B2-E1 내부 실행 모두 이 fence 안에서 같은 복원 포트를 호출한다.
order 기록 없는 외부 복원은 기존 confirm 200으로 구별하지 못한다(product는 복원 뒤에도 CONFIRMED). 외부 복원까지 원자적으로 보호하려면 별도 소유권/조건부 확정 계약이 필요하다.
구 consumer는 fence 규약을 모르므로 소비 OFF · 기존 consumer drain 후 모든 order 인스턴스를 적용한다. C2a는 스키마 변경이 없으며 게이트 활성화 승인이 아니다.

**C2b가 다루는 복구창** — 확정→DB실패/프로세스종료 뒤 payment가 CANCELED/PARTIAL_CANCELED가 되어 재전달되면, 주문이 CANCELED가 아니어도
`REJECTED_PAYMENT_NOT_DONE` 기록이 확정선점 ID 없이 영구히 남을 수 있다(B1의 도메인/DB check는 NOT_DONE에 선점참조를 허용하지 않는다).
취소 결제의 원천 상태 보존/검증 · NOT_DONE 내부 복원 모델/DDL · 외부 null 계약은 아래 C2b를 따른다. C2a는 기존 C1 의도의 fence와 028 정책을 보강했다. payment 회신 컨슈머는 PR-C3 다.

**취소 원천의 확정 복구 (#14 C2b)** — payment 조회의 statusCode를 보존한다. DONE/CANCELED/PARTIAL_CANCELED는 원승인 시각·수단이 필수이며 승인 이벤트와 대조한다.
그 밖의 상태(OTHER)는 기존 NOT_DONE 거절이고 신규 재고 프로브를 하지 않는다. 명시 취소 원천은 주문 존재·회원·금액·통화를 먼저 검증하고, 정상 소유 주문이면
현재 주문이 CANCELED여도 `PAYMENT_NOT_DONE` 사유를 유지한다. 복원 자격은 사유와 별개로 PENDING_PAYMENT/EXPIRED/CANCELED와 PAID 기록 없음에 한정한다.
MAKING 등 기결제 상태인데 PAID 기록이 없는 legacy는 DLT로 보내며 자동 복원하지 않는다. 자기 PAID 기록과 타 PAID 소유 선점도 복원하지 않는다.

확정 후보는 기존과 같은 최초 선점·선행 커밋된 재선점 증거다. 해제 프로브가 확인한 확정 선점 하나만 NOT_DONE 복원 의도에 남긴다. 후보 둘이 확정되거나
PRODUCT_028이면 성공 종결하지 않는다. 부모 주문 NOWAIT 잠금 안에서 타 의도/PAID를 재검사하고 의도를 커밋한 뒤, 트랜잭션 밖에서 같은 claim·같은 주문 스냅숏 수량으로 복원한다.
NOT_DONE 내부 선점 참조는 원승인 시각과 claim이 필수다. 기존 C1의 ORDER_CANCELED+선점/claim/승인시각 nullable 형태는 DB에서 불필요하게 강화하지 않는다.

이미 저장한 pending 의도는 이벤트·조회 원천·저장된 payment/order/member/amount/승인시각을 대조하고 주문 소유도 재검증한다. 원천이 OTHER로 바뀌어도 같은 의도로 재개하며
최초 result/amount/approvedAt/reservationId/claimId는 바꾸지 않는다. OTHER 조회에 승인 정보가 없으면 저장된 원승인 시각을 원 이벤트와 대조한다. 기존 일반 nullable 거절은 멱등 재전달을 유지한다.
회신은 마지막으로 검증한 원천이 CANCELED면 0건, 그 밖에는 markRestored를 성공한 처리만 저장된 사유로 최대 1건이다. 부분취소 잔액을 원승인 금액으로 추정하거나 PG 취소를 직접 실행하지 않는다.

운영 전 읽기 전용 진단은 `service/order-service/src/test/resources/ddl/order-payment-c2b-preflight.sql`, 실제 ALTER는 같은 디렉터리의
`order-payment-c2b-restoration.sql`이다. 구 C2a 스냅숏→실제 ALTER→새 매핑 validate와 SQL CHECK 시험을 수행한다. child JVM 시험은 실제 order PostgreSQL과
부모 생존 HTTP fake로 중단 재개를 확인하며 실제 product DB 수량이나 실제 PG 취소 검증을 뜻하지 않는다. 원천 조회 직후 원격 상태 변경의 분산 원자성·외부 수동복원·추가 미기록 선점은 보장 범위 밖이다.

**재시도와 liveness** — attempts8, initial2s, multiplier2, max60s. 7대기의 합은 **182s 순수대기**이며 성공시간 보장이 아니다.
DefaultErrorHandler의 기본 seek 방식은 실패 레코드로 되돌린 뒤 poll해 재호출한다. 따라서 전체182s를 한 번의 poll 간격으로 합산하지 않는다.
한 번의 backoff 최대60s에 한 처리의 원격/DB 대기가 더해진다. max.poll.records=1, max.poll.interval.ms=300000으로 배치 처리량을 제한한다.
원격 호출의 명목 connect2s+read3s, 재고 최초확정/재선점/즉시확정 최대3회(15s)와 payment조회(5s), 읽기/쓰기 DB구간은 각10s timeout이다.
초기 inbox읽기+최대3회 inspect/complete의 명목 DB70s에 확정 후보 커밋·정리 최대20s를 더하고, 원격20s와 backoff60s를 합쳐도 poll interval300s보다 작다.
다만 커넥션풀 획득 대기/드라이버·OS·DNS가 이 명목 계산에 포함되지 않고 JDBC tx timeout도 벽시계 강제종료가 아니다. 무조건 liveness를 보장하지 않는다.
운영에서 poll 지연/rebalance/DB pool timeout을 관찰하고 조정한다. 재시도 동안 같은 파티션의 뒤 주문도 지연되며 상한 뒤 DLT는 사람이 원인 해결 후 재전송한다.

## 4. 배송

송장(배송)은 **delivery-service 소유**다 — 컨텍스트 `domainlayer/shipment`, **주문당 1건**. 주문 상태 반영은 **동기 internal 명령**(Feign)이다.
outbox 이벤트로 하지 않는다 — 출고할 수 있는지를 운영자가 송장 등록 응답에서 바로 알아야 하고, `MESSAGING_ENABLED=false` 기본에서 출고가 막히면 안 된다 (#18 설계 확정).

| 배송 상태 | 뜻 | 주문 상태 |
|-----------|-----|-----------|
| `SHIPPED` | 송장 등록 · 출고 | `SHIPPING` |
| `IN_TRANSIT` | 택배사 이동 중 | `SHIPPING` (주문은 바꾸지 않는다) |
| `DELIVERED` | 배송 완료 | `DELIVERED` |

출고 대기(`READY`) 상태는 두지 않는다 — 주문 `PREPARING` 이 곧 출고 대기이고, 송장 행은 등록할 때 생긴다. 송장 행은 주문 반영 여부 `order_synced` 를 갖는다.

**피킹 스냅숏** (출고 묶음 #363 · 잔여 수량 #684 PR-3) — delivery 의 출고 묶음 생성이 `GET /internal/v1/orders/picking-snapshots?orderIds=`(1~20건)로 주문 상태 · 배송 국가 ·
항목(상품 · SKU · 수량 · 제작 여부)을 읽고 대상 판정은 delivery 가 한다(`api-design-guide.md` §2-20).

- **항목 수량은 취소 뒤 남은 수량이다** — 주문 수량 − 거절 밖 취소에 잡힌 수량(정산된 취소 + 열린 취소, §1-4 "항목 수량")이고 0 인 줄은 내지 않는다.
  스냅숏 한 질의 뒤 찾은 주문의 취소 수량 합을 한 질의로 읽는다(`OrderPickingReadProcessor`, IN 절 20건 이하). 전량 취소된 제작 줄이 빠지면 남은 주문은 일반 출고 대상이 된다.
- **주문은 빼지 않는다** — 줄이 다 빠진 주문도 빈 줄 스냅숏 하나로 남아 delivery 가 "상품이 없는 주문"으로 뺀다(응답에 없으면 "찾을 수 없는 주문"이 되므로).
  delivery 의 주문 단위 규칙(요청 안 중복 거절 · 묶음 안 `uk_picking_order_batch_id_order_id` · 스냅숏 중복 = 계약 위반)은 줄 보정과 무관하게 그대로다.
  열린 묶음 사이의 동시 담김은 주문 점유(#742 PR-A)가 막는다 — 대상 행만 `picking_order.open_order_id = order_id` 로 점유하고 유일 키 `uk_picking_order_open_order_id` 가
  주문당 점유 하나를 DB 에서 보장한다(사전 조회는 제외 사유 `IN_ANOTHER_BATCH` 안내용, 이행 때 밀린 레거시 행은 `deploy-guide.md` "출고 묶음 주문 점유 배포"). 이것도 주문 아이디 단위라 이 보정과 겹치지 않는다.
  점유는 운영자가 묶음을 닫을 때(#742 PR-B1, `closed_at`) 같은 트랜잭션에서 풀리고, 그 뒤에야 그 주문을 새 묶음(새 스냅숏)에 다시 담는다 — 닫기도 주문 상태는 바꾸지 않는다.
  주문이 지금 어느 묶음에 담겼는지는 담긴 묶음 조회(#742 PR-B2, `GET …/picking-batches/holdings?orderIds=`)가 같은 점유 칸으로 답한다.
  결정과 검증 기준은 [출고 묶음 중복 방지와 재편입 결정](picking-batch-reentry-decision.md), 계약은 `api-design-guide.md` §2-20 이다.
- **데이터 이상** — 취소 수량이 주문 수량을 넘는 줄이 있으면 그 주문은 줄을 하나도 내지 않고(잘못된 수량으로 꺼내지 않음) 주문 · 항목 아이디만 error 로그로 남긴다.
  delivery 화면에는 "상품이 없는 주문"으로만 보이므로, 운영자는 그 주문 아이디로 order-service error 로그 `picking snapshot canceled quantity exceeds ordered quantity`
  를 찾아 원인(취소 클레임 수량)을 확인한다(#684 PR-3 결제 검토 LOW).
- 스냅숏 → 취소 수량 순서로 두 문장을 읽는다. 상품 준비중 주문에 그 사이 생길 수 있는 변경은 새 전체 취소(주문이 취소 요청으로 바뀜)뿐이라 갈라져도
  덜 꺼내는 쪽이고, 묶음 생성 뒤의 취소는 송장 등록이 주문 상태를 다시 확인해 막는다.

**송장 등록 (출고)** — 어드민 단건 · 일괄(1~20건, 건별 결과, 요청 처리 마감 8초)

1. delivery tx1 — 송장 INSERT(`order_synced=false`) + 배송 이력
2. Feign `POST /internal/v1/orders/{orderId}/shipment {deliveryId, shippedAt}` — order 가 `Order#ship` 으로 `PREPARING → SHIPPING`, `shipped_at`, `SERVICE` 이력
   (사유 `SHIPMENT_REGISTERED`). 이미 출고된 뒤면 바꾸지 않고 200
3. 200 이면 delivery tx2 — `order_synced=true`, 응답의 `memberId` · 배송 국가 스냅숏

구현(#18 PR-B1) — `POST /api/v1/admin/deliveries`(계약 `api-design-guide.md` §2-19). `ShipmentAdminFacade`(트랜잭션 `NEVER`)가 주문마다
`ShipmentRegisterProcessor#prepare`(tx1, `REQUIRES_NEW` 5초) → `OrderShipmentProcessor#ship`(트랜잭션 밖, `OrderShipmentCommandPort` · 서킷 `order-service`) →
`#confirm`(tx2) 또는 `#discard`(대기 송장 · 이력 삭제, tx2)를 부른다. 출고 시각은 처음 등록 시각(서버 `Clock`, 마이크로초)이고 `deliveryId` 는 송장 아이디다.

- **이미 송장이 있는 주문** — `order_synced=false` 면 이번 요청의 택배사 · 송장 번호로 바꿔 같은 송장 아이디로 다시 보낸다(재시도 경로). **출고 시각은 처음 값 그대로다** —
  반영 전 송장은 결과 모름으로 남은 것이라 order 가 처음 값을 이미 커밋했을 수 있고, 그러면 order 의 `shipped_at` 이 정본이다(멱등 200 은 바꾸지 않는다).
  처음 값이 30일을 넘긴 뒤의 재시도는, order 가 커밋하지 않았다면 400 `ORDER_159` → `DELIVERY_016` 으로 대기 송장이 지워지고 그다음 요청이 새 송장(새 아이디 · 그때 시각)으로 등록된다.
  `true` 면 같은 택배사 · 송장 번호는 `ALREADY_REGISTERED`(order 를 부르지 않는다), 다르면 `DELIVERY_019` 다. 같은 주문의 동시 INSERT(유일 키) · 버전 충돌은 `DELIVERY_020` 이다.
- **재시도는 이력을 더하지 않는다** — 상태가 그대로라 배송 이력의 등록자는 처음 등록한 관리자이고, 재시도한 관리자는 감사 줄(`SHIPMENT_REGISTER`)에 남는다.
- **삭제는 버전 비교다** — tx1 뒤 다른 요청이 같은 송장을 바꿨으면 지우지 않는다(`deletePending` 0건) — 그 요청의 결과가 남는다.
- **반영 완료 저장의 충돌은 지금 행에 맞춘다** — order 200 은 "주문은 출고됐다" 의 증거라 송장을 반영 전으로 남기지 않는다. `#confirm` 이 낙관적 락으로 실패하면(행 없음 포함)
  `#reconcile`(새 트랜잭션)이 주문 아이디로 다시 읽어: 행 없음 → 이번 요청 값 · 같은 송장 아이디로 반영 완료 행 + 등록 이력 INSERT, 반영 전 행 → 그 행을 반영 완료로 표시(그 행의
  송장 번호 유지), 반영된 행 → 그대로. 결과는 남은 송장이 이번 요청과 같은 택배사 · 송장 번호면 `REGISTERED`, 다른 요청의 송장이면 `DELIVERY_019`(주문은 출고됐고 이번 번호는 남지 않았다 —
  다시 보내도 같은 결과라 "성공" 으로 감추지 않는다). 다시 만들 때 유일 키 경합이면 PostgreSQL 이 실패한 트랜잭션에서 다시 읽지 못하므로 새 트랜잭션으로 한 번 더 맞추고,
  두 번 다 겹치면 `DELIVERY_020`(행 유지)이다. 남은 행이 다른 요청의 대기 송장이면 그 행의 출고 시각을 유지하므로 order 의 `shipped_at` 과 다를 수 있다 — 지운 뒤 새 등록과 늦은 order 200 이 겹치는 드문 경합이라 남은 위험으로 둔다.
- **요청 처리 마감** — 게이트웨이 `response-timeout` 10초 안에 응답하도록 상한은 20건이고, 요청 시작 + 8초(서버 `Clock`)가 지나면 남은 건은 prepare 없이 `DELIVERY_022` 다
  (`api-design-guide.md` §2-19).
- **order 응답 번역** (`OrderShipmentInternalResponseSupport`, 아래 표) — 404 `ORDER_001` → `DELIVERY_014`, 409 `ORDER_020` → `DELIVERY_015`(order 메시지의 상태 이름을 짧은 한글일 때만 옮긴다),
  400 `ORDER_159~161` → `DELIVERY_016`(이 셋은 행 삭제, 시계 차이 · 30일 지난 재시도라 error 로그), 409 `ORDER_025` → `DELIVERY_017`, 그 밖 → `DELIVERY_018`(행 유지).
  상태와 코드가 함께 맞아야 한다 — 다른 상태로 온 같은 코드 · 본문 없는 4xx 는 결과 모름이다. 200 의 배송 국가를 읽지 못하면 범위(`shipping_scope`) 없이 반영 완료로 둔다.
  회원 아이디 형식 등 **계약과 다른 200** 은 결과 모름(행 유지)이고 error 로그다 — 다시 보내도 같은 200 이 오므로 **코드를 고치기 전까지 미반영으로 남는다**.
- 응답 `status` 가 `SHIPPING` 이 아니면(이미 배송 완료 · 구매 확정 · 반품) 경고 로그만 남기고 송장은 `SHIPPED` 로 둔다 — 아래 "상태가 갈라지는 경우".
- 저장: `delivery.shipment`(`uk_shipment_order_id`, `idx_shipment_status_id` · `idx_shipment_order_synced_id`, check `ck_shipment_synced_member` · `ck_shipment_delivered_at_status`, `@Version`,
  B2 가 더한 컬럼 · 제약은 아래 "배송 완료") ·
  `delivery.shipment_status_history`(`idx_shipment_status_history_shipment_id_id`, 변경 주체 `ADMIN` · `SYSTEM`). 택배사는 `CarrierCode` enum 이다.

**배송 완료** — `PATCH /api/v1/admin/deliveries/{deliveryId}/status {DELIVERED}` → Feign `POST /internal/v1/orders/{orderId}/delivery-completion {deliveryId, deliveredAt}`
→ order 가 `Order#deliver` 로 `SHIPPING → DELIVERED`, `delivered_at`, `SERVICE` 이력(사유 `DELIVERY_COMPLETED`). 이미 배송 완료된 뒤면 200. 실패 규칙은 아래 표와 같다.

| order 응답 | delivery 처리 |
|------------|---------------|
| 200 | 응답 `status` 와 상관없이 반영 완료(등록 `order_synced=true` · 배송 완료 `completion_pending=false`). 멱등 재요청도 200 이다. `status` 는 판정용이 아니라 정보다 — 출고 응답의 `status` 가 `DELIVERED` 이상(구매 확정 · 반품 포함)이어도 송장은 자동으로 맞추지 않고 경고만 남긴다 |
| 400 `ORDER_159` · `160` · `161`(시각 범위 · 순서) | 보낸 시각이 틀렸다 — 등록이면 대기 송장 행을 지우고, 배송 완료면 송장을 직전 상태로 되돌리고(되돌림 이력 `SYSTEM`) 운영자에게 오류를 낸다(`DELIVERY_016` · `028`). 같은 값으로 다시 보내도 같은 결과다 — 배송 완료는 되돌렸으므로 다시 누르면 그때 시각으로 보낸다 |
| 404 `ORDER_001` · 409 `ORDER_020`(출고 · 완료할 수 없는 상태 — 취소 요청 · 취소 · 출고 전 등. 출고는 상품 준비중이어도 출고 보류 취소가 있으면 020 · 상태 이름 "환불 확인 필요", #695 PR-1 · §1-1) | 등록이면 대기 송장 행을 지우고 운영자에게 오류를 낸다(보류면 "환불 확인 필요 상태라 출고할 수 없습니다." — delivery 코드 변경 없음). 배송 완료면 직전 상태로 되돌리고 오류(`DELIVERY_014` · `027`) |
| 409 `ORDER_025`(버전 충돌) · 타임아웃 · 5xx · 서킷 오픈 | 행을 남긴다(등록 `order_synced=false`, 배송 완료 `status=DELIVERED` · `completion_pending=true`). 같은 등록 · 완료 요청을 다시 보내면 처음 시각 그대로 다시 보내 order 멱등으로 수렴한다 |
| 계약과 다른 200(회원 아이디 형식 · 다른 주문 아이디 · 상태 코드 모양 · 성공 봉투 아님) | 행을 남기고(등록 `order_synced=false` · 배송 완료 `completion_pending=true`) error 로그. 다시 보내도 같은 응답이라 **코드 수정 전까지 미반영으로 남는다** |

구현(#18 PR-B2) — `PATCH /api/v1/admin/deliveries/{deliveryId}/status`(계약 `api-design-guide.md` §2-19). `ShipmentAdminFacade#changeStatus`(트랜잭션 `NEVER`)가
`ShipmentStatusChangeProcessor#begin`(tx1, `REQUIRES_NEW` 5초) → 배송 완료면 `OrderShipmentProcessor#completeDelivery`(트랜잭션 밖, 같은 Feign 클라이언트 · 서킷 `order-service`) →
`#confirmCompletion`(tx2) 또는 `#revertCompletion`(tx2)을 부르고, 끝난 뒤 다시 읽은 상세를 돌려준다.

- **전이 표** (`ShipmentStatus#canTransitTo`) — `SHIPPED → IN_TRANSIT`, `SHIPPED → DELIVERED`, `IN_TRANSIT → DELIVERED`. 그 밖은 409 `DELIVERY_024`, 없는 송장 404 `DELIVERY_023`.
  같은 상태 요청은 바꾸지 않고 200(이력을 더하지 않는다) — 단 반영 대기 배송 완료면 아래 재시도다. 판정 순서는 404 → 같은 상태 → 출고 미반영 409 `DELIVERY_025` → 전이 표 → 저장(버전 충돌 409 `DELIVERY_026`).
- **배송 중은 delivery 안의 전이다** — 주문은 배송 중 그대로라 order 를 부르지 않는다. 이력은 `ADMIN`(토큰 memberId · 사유).
- **배송 완료 tx1** — `status=DELIVERED`, `delivered_at` = 서버 `Clock`(마이크로초), `completion_pending=true`, `previous_status` = 바꾸기 전 상태(`SHIPPED` · `IN_TRANSIT`), 이력 `ADMIN`.
  200 이면 tx2 가 다시 읽어 `completion_pending=false` · `previous_status=null`.
- **완료 반영 대기는 새 컬럼 `completion_pending` 이다 (결정)** — `order_synced` 를 "지금 상태가 order 에 반영됐는가" 로 바꿔 쓰면 B1 규칙과 부딪힌다:
  `order_synced=false` 송장은 등록 재시도가 택배사 · 송장 번호를 바꾸고(`Shipment#retarget`) 404 · 020 · 시각 거절이면 행을 지운다(`deletePending` 조건이 `order_synced = false`) —
  배송 완료 대기 송장에 그 규칙이 걸리면 출고된 송장이 지워지거나 번호가 바뀐다. 고객 노출의 "미동기 `SHIPPED` 는 null" 규칙과 등록 결과(`ALREADY_REGISTERED` 판정)도 흐려진다.
  그래서 `order_synced` 는 출고 반영만 뜻하고, 배송 완료 반영 대기는 `completion_pending` 이 따로 든다. check 제약: `ck_shipment_completion_pending_status`(대기는 `DELIVERED` 에만),
  `ck_shipment_unsynced_shipped`(출고 반영 전 송장은 `SHIPPED` — 반영 전 송장은 배송 중 · 배송 완료로 바꾸지 않는다),
  `ck_shipment_previous_status_pending`(직전 상태는 반영 대기에만, `SHIPPED` · `IN_TRANSIT` 로). 인덱스 `idx_shipment_completion_pending_id`.
  `completion_pending` 은 DDL 기본값 `false` 를 둔다(`@ColumnDefault`) — dev `ddl-auto: update` 가 행이 있는 테이블에 `not null` 컬럼을 더할 때 기존 행을 채우게.
- **재시도는 처음 배송 완료 시각을 다시 보낸다** — 반영 대기(`completion_pending=true`)에 같은 `DELIVERED` 를 보내면 tx1 은 아무것도 바꾸지 않고(이력 없음) 저장된 `delivered_at` 으로
  order 를 다시 부른다. order 가 처음 값을 이미 커밋했을 수 있어서다(B1 출고 시각과 같은 원칙). 처음 값이 30일을 넘긴 뒤의 재시도는, order 가 커밋하지 않았다면 400 `ORDER_160` 으로
  되돌려지고 다음 요청이 그때 시각으로 보낸다.
- **되돌림은 지우지 않고 줄을 더한다** — 확실한 거절(404 · 020 · 시각)이면 tx2 가 다시 읽어 지금 행이 이번에 보낸 배송 완료(반영 대기 · 같은 `delivered_at`)일 때만
  tx1 이 저장한 `previous_status` 로 되돌리고(`delivered_at` · `previous_status` 지움 · 버전 비교) `DELIVERED → 직전 상태` 이력(`SYSTEM`)을 더한다. 운영자가 누른 배송 완료는 일어난 일이라
  B1 의 대기 송장 삭제와 달리 이력을 지우지 않는다. 그 사이 다른 요청이 바꿨으면 되돌리지 않는다(결과는 order 의 거절 이유 그대로).
  직전 상태를 이력 줄(마지막 배송 완료 줄의 `fromStatus`)에서 고르지 않는 이유 — 이력 순서는 Snowflake 아이디 · 생성 시각이라 인스턴스 시계가 어긋나면 줄을 잘못 고를 수 있고,
  이력이 없으면 되돌리지 못한다. 반영 대기와 같은 행에 두면 같은 트랜잭션 · 같은 버전으로 움직인다. 되돌림 저장이 실패하면 반영 대기로 남고, 같은 변경 재시도가 다시 판정받아 되돌린다.
- **반영 완료 저장의 충돌** — order 200 뒤 tx2 가 버전 충돌 · 다른 배송 완료로 지면 새 트랜잭션으로 한 번 더 다시 읽는다(B1 `#reconcile` 과 같은 원칙 — order 200 은 반영의 증거다).
  그 사이 같은 배송 완료의 재시도가 반영을 끝냈으면(`DELIVERED` · 대기 아님) 성공이다. 두 번 다 겹치거나 행이 없거나 다른 배송 완료로 바뀌었으면 409 `DELIVERY_026` 이고
  송장은 반영 대기로 남는다(같은 요청 재시도가 수렴). 저장의 예상 못 한 오류는 `DELIVERY_031` 이고 역시 반영 대기로 남는다.
- **실패 코드** — 404 `ORDER_001` → `DELIVERY_014`(등록과 같다), 409 `ORDER_020` → `DELIVERY_027`(상태 이름은 짧은 한글일 때만), 400 시각 → `DELIVERY_028`(error 로그),
  409 `ORDER_025` → `DELIVERY_029`, 그 밖 → `DELIVERY_030`, 저장 오류 · 상태 변경 뒤 응답용 다시 읽기 실패 → `DELIVERY_031`.
- **사유** — 앞뒤 공백을 자르고 비면 `null` 로 이력에 남긴다(어드민 주문 상태 변경 사유와 같은 규칙, `ShipmentStatusChangeCommand`).
- **감사** — `SHIPMENT_STATUS_CHANGE`(대상 `delivery:<id>`, 바꿈 · 그대로 둠 `SUCCESS`, 업무 오류 `FAILURE`, `security-guide.md` §11-4). 상세 · 목록 조회는 개인정보가 없어 남기지 않는다.
  `FAILURE` 는 "요청이 오류로 끝남" 이다 — 상태 변경 여부(결과 모름 029 · 030 은 반영 대기로 남는다, 031 은 바꾼 뒤일 수 있다)의 정본은 배송 이력이다.

**상태가 갈라지는 경우 (B2 결정)** — order 어드민의 수동 배송 완료(#17)와 등록 재시도의 멱등 200(이미 배송 완료 이후)은 delivery 를 거치지 않아 송장이 `SHIPPED` · `IN_TRANSIT` 로 남을 수 있다.
조회 응답(어드민 · 고객)은 **송장 상태 그대로**이고(고객 응답의 배송 완료 반영 대기만 예외 — 아래 "고객 노출"), 어드민 상세 · 목록의 Swagger 에 주문 상태와 다를 수 있다고 적는다.
운영자가 그 송장을 `DELIVERED` 로 바꾸면 order 는 이미 배송 완료라 멱등 200 이고 송장만 맞춰진다.
**어드민 수동 배송 완료 뒤에는 delivery `delivered_at` 이 order 와 다를 수 있다** — delivery 값은 운영자가 송장을 맞춘 시각이다. 효력(구매 확정 · 반품 기간)은 order 값이 정본이고,
order 주문 응답에 `deliveredAt` 을 실어 화면이 그 값을 쓰게 맞추는 정렬은 후속이다.
order → delivery 역방향 호출은 두지 않는다(`service-inventory.md` 순환 금지). 갈라짐을 자동으로 찾는 대조 작업 · 수동 완료를 delivery 쪽으로 옮기는 일은 후속에서 본다.

- **409 는 `code` 로 나눈다** — 같은 409 라도 `ORDER_020` 은 행을 지우고 `ORDER_025` 는 행을 남긴다. HTTP 상태만 보고 처리하지 않는다.
- **시각 검증** — order 는 주문을 실제로 바꿀 때만 `shippedAt` · `deliveredAt` 을 지금 시각(order 의 `Clock`)과 견준다. 판정 순서는 404 → 이미 반영(멱등 200) →
  바꿀 수 없는 상태 409 `ORDER_020` → (출고만) 출고 보류 취소 409 `ORDER_020`(#695 PR-1, §1-1) → 범위(지금 − 30일 ~ 지금 + 5분, 밖이면 400 `ORDER_159` · `160`)
  → 배송 완료가 주문의 출고 시각보다 앞섬(400 `ORDER_161`, 같은 시각은 받는다 · 출고 시각이 없는 옛 주문은 보지 않는다) → 저장(409 `ORDER_025`). 이미 반영된 주문의
  재시도는 시각 · 보류를 보지 않는다 — 그 사이 30일이 지나거나 취소 클레임이 생겨도 200 이다.
  미래 5분은 서비스 간 시계 차이, 과거 30일은 택배사 실제 시각 지연 · 밀린 등록의 상한이다 — 먼 미래는 반품 기간 · 자동 구매 확정 시작을 늦추고,
  너무 오래된 배송 완료 시각은 등록 즉시 자동 구매 확정 기간(최대 30일)을 지나 고객이 반품할 틈이 없다.
- **주문당 송장 1건 (B1 전제)** — 주문당 송장 1건(삭제 · 재등록 포함)은 delivery 가 유니크로 보장하는 전제다. order 는 `deliveryId` 를 저장하지 않으므로(추적 로그만)
  다른 송장의 재등록을 구분하지 못한다 — 다른 송장으로 출고를 보내도 이미 배송 중이면 멱등 200 이다. 그래서 **delivery 는 `order_synced=true` 인 송장을 지우거나
  다른 송장으로 바꾸지 않는다.**
- **출고 미반영 송장의 배송 상태 변경은 delivery 가 막는다(B2, 409 `DELIVERY_025`)** — `order_synced=false` 송장은 배송 중 · 배송 완료로 바꾸지 않는다. 먼저 출고 재시도로 반영한다
  (order 쪽에서도 상품 준비중 주문의 배송 완료는 `ORDER_020` 이다).
- **어드민 수동 배송 완료는 예외 경로다** — order 어드민의 `SHIPPING → DELIVERED`(#17, 사유 필수)는 delivery 를 거치지 않아 송장 상태(`SHIPPED` · `IN_TRANSIT`)와
  갈라질 수 있다. 위 "상태가 갈라지는 경우" 대로 조회는 송장 상태 그대로이고 운영자의 배송 완료로 수렴한다. 수동 완료도 `shipped_at` 은 그대로 둔다.
- **자동 재전송하지 않는다** — 주문 반영 실패로 남은 송장(출고 `order_synced=false` · 배송 완료 `completion_pending=true`)은 어드민 목록 `?synced=false` 가 둘 다 고르고,
  같은 요청 재시도(등록 다시 보내기 · 배송 완료 다시 보내기)로 복구한다. **반영 대기는 운영자가 찾아야 남지 않는다** — 송장 관리 화면은 `?synced=false` 를 따로 보여 준다(FE).
  - 가시성(B2) — 대기로 끝나는 요청은 warn(결과 모름 · 충돌) 또는 error(예상 못 한 오류) 로그(`... left pending`)를 남기고, 대기가 10분(`ShipmentAdminFacade.LONG_PENDING_THRESHOLD`)
    넘게 남은 송장의 재시도는 `shipment completion pending for long` warn 을 남긴다. 정상 경로는 order 호출 한 번(read timeout 3초) 안에 대기를 내리므로 10분은 즉시 재시도 ·
    서킷 반열림을 넘긴 "장애 뒤 방치된 대기" 만 고른다. 건수는 운영 확인 쿼리로 본다:
    `select count(*) from delivery.shipment where completion_pending and delivered_at < now() - interval '10 minutes';`
    (출고 미반영은 `not order_synced and shipped_at < now() - interval '10 minutes'`).
  - 후속 — 오래 남은 대기의 건수 지표 · 알림과 자동 재전송 스윕(대기 송장을 `(delivered_at, id)` · `(shipped_at, id)` 키셋으로 읽어 처음 시각 그대로 다시 보내는 스케줄러, order #96 스윕 패턴)은
    delivery 에 스케줄러가 처음 생기는 일이라 따로 이슈로 연다.
- **동시성** — 고객 취소와 출고가 겹치면 주문 `@Version` 비교로 한쪽만 성공한다(§1-2). order 의 출고 · 완료 반영은 주문마다 `REQUIRES_NEW`(5초)이고, 바뀌었을 때만 헤더 · 이력을 쓴다.
- **고객 노출** — 고객 `GET /api/v1/deliveries?orderId=` 는 송장의 `memberId` 스냅숏으로 delivery 가 로컬에서 소유를 판정한다. 송장이 없거나 남의 것 · 미동기 `SHIPPED` 면
  200 + `null` 이다 — 주문 존재 · 소유 404 는 주문 상세(order-service) 몫이다 (`api-design-guide.md` §2-2). ADMIN 토큰은 403 이다(구현 #18 PR-B2).
  보이는 상태는 송장 상태 그대로다 — **단 배송 완료 반영 대기(`completion_pending=true`)는 배송 중(`IN_TRANSIT`) · `deliveredAt=null` 로 보인다**(`ShipmentWebPresenter`).
  주문이 아직 배송 중이라 반품 · 구매 확정을 할 수 없는데 배송 완료로 보이면 고객 화면이 주문 상세와 어긋나고, order 가 거절하면 되돌려질 수도 있다. 어드민 응답은 송장 그대로다.
- **자동 구매 확정** (#18 PR-C) — `OrderAutoConfirmationScheduler → OrderAutoConfirmationUseCase → OrderAutoConfirmationFacade → OrderAutoConfirmationProcessor` 순서다.
  `order.purchase-confirmation.auto` 기본값은 `enabled=true`, `period=7d`(1d~30d, 양 끝 포함), `interval=1h`(1ms 이상), `batch-size=100`(1~100),
  `max-batches-per-run=10`(1~10), 재접수 유예(#722) `return-reapply-grace=7d`(1d~90d) · `return-reapply-cap-extension=30d`(1d~90d, 상한 M = period + 이 값)이며 잘못된 설정은 기동을 막는다. test 프로파일은 `enabled=false`다. 첫 실행도 interval 뒤에 시작하고 실행 종료 뒤 같은 간격을 둔다.
  실행 시작에 `now` 와 `cutoff = now - period`를 마이크로초로 잘라 고정한다.
  `status = DELIVERED and delivered_at <= cutoff and (auto_confirm_due_at is null or auto_confirm_due_at <= now)`를 `(delivered_at, id)` 오름차순 키셋으로 읽는다(#722 — 반품 재접수 유예, 아래 §5).
  첫 배치 · 다음 배치를 분리하고 다음 배치는 같은 뜻의 하한 `delivered_at >= afterDeliveredAt`도 적어 기존 `idx_orders_status_delivered_at_id`를 재사용한다.
  유예 기한은 `delivered_at + period` 이상으로만 정해지므로(아래 산식) 기한이 지난 행은 항상 `delivered_at <= cutoff` 범위 안에 있다 — 새 인덱스를 두지 않는다.
  배송 완료 시각이 null인 옛 주문 · 기간 전 주문 · 구매 확정 · 반품 요청/완료 등 다른 상태는 제외한다. 실패한 건도 커서를 전진시키고 다음 실행에서 처음부터 재시도한다.
  Facade는 트랜잭션 밖(`NEVER`), 조회는 읽기 전용 5초, 주문마다 `REQUIRES_NEW` 5초다. 건별 집계 재조회(기존 4문장)는 배치 조립 N+1이 아닌 전이 경계다.
  `Order.autoConfirmPurchase(now, cutoff)`가 상태와 시각(같은 조건)을 다시 확인하고 `PURCHASE_CONFIRMED`로 바꾼다. `saveStatusChange`는 헤더만 merge/flush해 `@Version`을 검사한 뒤
  `SYSTEM` · `AUTO_PURCHASE_CONFIRMATION` 이력을 같은 트랜잭션에 쓴다. 이력 실패도 상태와 함께 롤백하고 배송지 · 항목 · 금액 · 배송 완료 시각은 보존한다.
  이미 확정되었으면 저장하지 않으며 동시 확정 · 반품 경합은 하나만 커밋한다. ShedLock · 결제/재고 호출 · outbox 이벤트는 없다.
  버전 충돌은 WARN, 그 밖의 건별 실패는 ERROR(아이디 · 예외 타입 · 루트 타입 · `RedactedThrowable`, 행 값/개인정보 원문 없음) 뒤 다음 주문을 처리한다.
  **배포 전** `delivered_at` 백필은 여전히 필요하다(§1-1). 최초 배송 완료 이력의 `created_at`을 쓰고, 이력이 없는 주문은 null로 남겨 운영 확인한다.
  자동 확정 활성화 전에 백필 결과와 보류 건수를 확인한다. #18 PR-C 는 새 스키마 변경이 없고 기존 nullable 컬럼 · 인덱스를 사용했다.
  #722 가 `orders.auto_confirm_due_at`(timestamptz, nullable) 한 칸을 더했다 — 기존 행은 null 로 두고 소급하지 않는다(**DDL 적용 → 배포**).
- **택배사 추적** (`ShipmentTrackingPort`) — 결정만 둔다: 추적 결과로 `IN_TRANSIT` · `DELIVERED` 를 바꾸고, 실패해도 주문 흐름을 막지 않으며, 어드민 수동 변경이 남는다.
  포트 · 어댑터는 후속 이슈다. 택배사 코드는 enum 으로 관리한다.
- 통관 품목 internal(해외 출고) · 송장 출력용 배송지 원문 · 주문 상세의 배송 요약 합성은 후속 이슈다.
- 해외 배송비는 국가 그룹 · 무게 구간으로 정한다(§2, #22). 무게는 견적 요청이 싣고(SKU 무게 × 수량 합 — §2-2), 무게 · HS 코드는 product-service SKU 에 있다(#80).
  통관 정보(HS 코드, 신고 금액 = 주문 항목의 주문 시점 금액)는 **주문 항목 스냅숏**에서 송장 · 출고(#18)로 넘긴다 — §2-2.
- 배송지 정보는 주문 시점 스냅숏이다. 회원 주소록을 바꿔도 지난 주문 배송지는 바뀌지 않는다.
- **주문 생성 요청은 배송지 값 자체를 싣는다** (FE 가 주소록에서 골라 채우거나 새로 입력한다). order-service 는 그 값을 스냅숏으로 저장하고
  auth-service 주소록을 조회하지 않는다 (#7 결정). 그래서 지금은 auth-service 에 배송지 internal API 를 만들지 않는다 — 필요해지면 주문 생성(#13)에서 이슈로 연다.
  주문 화면의 "주소록에 저장" 은 FE 가 주소록 API(`POST /api/v1/members/me/shipping-addresses`, `api-design-guide.md` §2-4)를 따로 부른다.
  스냅숏의 형식 검증은 주소록과 같은 규칙(국가 코드 · 우편번호 · 연락처 · 해외 도시)을 order-service 가 다시 건다 — 클라이언트 값을 그대로 믿지 않는다.
- **미결 — 프리오더 상품 (#61 에서 상품 데이터만 추가, 주문 쪽은 구현하지 않음)**: 프리오더(`product.preorder` · 발송 예정일)는 지금 판매 · 재고 판정에 영향이 없다.
  아래는 주문 생성(#13) 이후 정한다.
  - 프리오더 + 일반 상품이 한 주문에 섞일 때 배송을 나누는가(분리 출고 · 배송비 이중 부과), 아니면 섞어 담지 못하게 막는가
  - 주문 항목 스냅숏에 프리오더 여부 · 발송 예정일을 남기는가
  - 발송 예정일이 바뀌면 이미 주문한 고객에게 알리는가

## 5. 클레임 (취소 · 반품 · 교환)

### 환불 결과 파이프라인 호환 보완 (#17 A2a)

관리자 재시도 API(A2b) 이전의 기존 고객 취소·스케줄러 보완이다. 새 API·권한·관측 응답·관리자 재개 전이는 추가하지 않는다.
기존 스케줄러의 일반 실패 계수는 실행 당시 `Claim`의 id/version/status가 현재 대기 단계와 일치할 때만 CAS로 저장한다.
새 선점·lease·단계·결정 또는 다른 실행의 성공을 오래된 실패가 덮어쓰지 않는다.

동일 id/type/orderId/requestKey/paymentId/환불 금액·통화의 확정 성공은 최신 `REQUESTED` 또는 `REFUND_FAILED`에 실패 코드와 관계없이 반영한다.
일반 `markRefunded`의 제한은 유지하고 확정 성공 전용 도메인 메서드를 사용한다. 두 번의 낙관적 기록이 충돌하면 별도 5초 트랜잭션에서
claim→order 순서로 NOWAIT 잠금을 잡아 최신 값을 확인한다. 잠금 중 원격 호출은 없고, 실제 환불 전이 승자의 커밋 뒤에만 복원을 이어간다.
이미 `REFUNDED/RESTORATION_FAILED/COMPLETED`면 기존 성공과 복원 소유권을 유지하고 현재 실행은 복원을 다시 호출하지 않는다.
주문 상태가 모순이면 기존 `RESTORATION_FAILED(ORDER_STATUS_UNEXPECTED)` 경계를 유지하며 재고를 복원하지 않는다.

| 실패 지점 | 관측 결과 | 다음 처리 |
|---|---|---|
| 늦은 일반 실패 | 최신 세대·단계 유지 | 현재 소유 실행 또는 스케줄러 |
| 확정 성공의 CAS 소진 | 짧은 행 잠금 경계로 이동 | 최신 동일 요청에 확정 반영 |
| 잠금·DB·flush·commit 실패 | 전용 503 `ORDER_036` | 성공 원장과 주문 상태 대조 |
| 이미 환불 이후 단계 | 현재 실행의 복원 재진입 없음 | 기존 소유 실행 또는 lease 이후 복원 재시도 |

`ORDER_036`은 취소 접수의 롤백이나 환불 실패가 아니다. 고객 Facade는 이 오류만 재전파하고 기존 generic Runtime 처리 계약은 유지한다.
스케줄러는 이를 처리 실패로 진단하되 일반 원격 미확정 횟수를 올리지 않는다. 고객은 주문 상태를 확인하며 같은 요청 재전송도 기존 claim을 조회할 뿐
새 claim이나 환불을 만들지 않는다. 이 고객 재생 응답 자체가 환불 결과 동기화 완료를 뜻하지 않는다(FE 계약 검토: `seonghoho`).

운영 수습은 원 payment의 `SUCCEEDED`와 동일 claim/payment/원금액·통화·멱등 키를 대조하고 DB 복구·다른 claim의 `PENDING` 해소·게이트 조건을 확인한 뒤
기존 원격 계약으로 결과를 다시 회수하는 순서다. payment는 확정 성공 커밋 뒤 응답하지만 `prepare`의 다른 PENDING 검사가 기존 성공 재사용보다 앞서므로
재전송의 즉시 200을 보장하지 않는다. 대기 claim은 lease 이후 기존 스케줄러가 잇고, 종결 실패의 관리자 재개 경로는 A2b까지 미연결이다.
DB 불가 중 주문 기록의 즉시 보존·자동 무손실 복구를 보장하지 않는다. 스키마·원장·payment/core·운영 게이트 기본값을 바꾸지 않는다.

검증은 실제 PostgreSQL 독립 TX/latch·실제 Feign/adapter와 loopback HTTP fake를 사용한다. fake의 성공 기억과 멱등 계약 검증은 실제 PG 환불 증거가 아니다.

### 운영자 수습 저장 기반 (#17 A1)

`Claim.Decision`은 마지막 운영자 결정의 사유(1~200자)·관리자 양수 아이디·마이크로초 시각·결정 직전 실패 코드(1~40자)를 묶는다.
사유에 개인정보를 넣지 않는다. nullable 네 열(`decision_reason`, `decided_by_member_id`, `decided_at`, `decision_failure_code`)은 모두 없거나
취소 클레임에 완전하게 있어야 한다(`ck_claim_admin_decision`). 기존 `failure_code`의 실패 상태 제약은 그대로이며 결정 이전 원인을 별도 열에 보존한다.
기존 생성자는 결정 없이 동작하며 저장 반환·재조회·기존 후속 전이는 결정을 유지한다. 누적 감사 이력은 후속 구현 범위다.

`ClaimAdminRecoveryPolicy`는 상태를 바꾸지 않는 신규 실행 자격 검사다. 저장된 취소만 대상으로 활성 lease(`next_attempt_at > now`)와
`ORDER_STATUS_UNEXPECTED` 재시도를 막는다. 환불 수동 확정 대상은 같은 저장 주문이 `CANCEL_REQUESTED` · `CANCELED` 인 `REFUND_FAILED` 중 결제사 거절이거나,
다시 시도가 결제 취소 키 기한으로 닫힌 결과 미확인(`REFUND_UNCONFIRMED`)뿐이다(#17 A3). 수동 종결 대상은 클레임이 `RESTORATION_FAILED`이며 코드가
`PRODUCT_027/028/029/003`, `RESTORATION_DATA_INVALID` 중 하나이고, 주문 전 항목 · 전 수량을 담은 취소면 같은 저장 주문이 `CANCELED`일 때뿐이다
(일부 수량 취소는 주문 상태를 보지 않는다 — #684 PR-2, 아래 표).
`RESTORATION_UNCONFIRMED`·알 수 없는 코드는 수동 종결할 수 없다. `ORDER_STATUS_UNEXPECTED` 도 종결 후보에서 뺐다(#17 A3) — 주문이 `CANCELED` 로 갈 경로가 없어
버튼만 보이고 늘 409 였다. 그 건의 수습 경로는 #695 다. `PAYMENT_016/017/019`만으로 무환불을 확정하거나 거절을 허용하지 않는다.
정책은 이미 처리됨의 멱등 성공 판정기가 아니므로 `COMPLETED`도 신규 실행 자격이 없다.

A1에는 호출부·관리자 상태 전이·새 enum·HTTP 응답·권한 변경·PG/재고 호출 연결이 없다. A2에서 기능권한·원천 증거·현재 주문 상태·결정 감사와
멱등 재호출 및 늦은 결과 경계를 갖춘 처리 흐름을 별도 구현한다 — `requireRetry` 의 호출부는 A2b 어드민 다시 시도(아래 §5 표 다음 "어드민 다시 시도")다. 이 기반으로 #17 전체 완료나 운영 결제 개방 조건 충족을 주장하지 않는다.
배포 DDL과 구 앱의 결정 보존 제한은 `deploy-guide.md`의 운영자 수습 기반 절을 따른다.

### 반품 저장 기반 · 환불 산식 (#17 B1)

호출부 없는 저장 기반과 순수 도메인이다(A1 과 같은 방식). 엔드포인트 · 응답 모양 · 고객 반품 접수 동작은 바꾸지 않고, 새 상태 행을 만들지 않는다.
기존 전이(`markRefunded` 등)의 반품 해제 · 스케줄러 · 파이프라인의 반품 분기 · 재고 복원 연결은 B2a(아래 "반품 환불 · 복원 엔진"), 반품 수습 확장은 B2b,
승인 · 거절 API 는 B2c(준비 B2c-1, API B2c-2 — 아래 "반품 승인 · 거절 API")다.

| 반품 상태 | 뜻 | 칸 | 다음 |
|-----------|----|----|------|
| `REQUESTED` | 고객 접수 · 검수 대기 | 결제 아이디 · 승인 칸 · 다음 시각 · 실패 코드 없음, 환불액 null(미산정) | 운영자 승인 `Claim#approveReturn` → `APPROVED`, 거절 `Claim#rejectReturn(Decision)` → `REJECTED` (결정 대기 판정 `Claim#isAwaitingReturnDecision`, B2c) |
| `APPROVED` | 승인 · 환불 대기 | 결제 아이디 · 환불액(> 0) · 승인 기록(귀책 `return_fault`(B2c) · `restock` · 차감액 · 승인자 · 승인 시각) · 다음 시각(lease) | (B2a) 환불 200 → `REFUNDED`(+ 주문 정리), 종결 거절 → `REFUND_FAILED`, 미확정 → 백오프 재시도 — 취소의 `REQUESTED` 와 같은 자리 |
| `REJECTED` | 거절(끝) | 결제 · 승인 칸 없음, 거절 결정(사유 · 결정자 · 시각, 직전 실패 코드 없음 — B2c) | 없음. 수량 합산에서 빠진다 |
| `REFUNDED` · `COMPLETED` · `REFUND_FAILED` · `RESTORATION_FAILED` | 취소와 같은 뜻 | 승인 칸은 그대로 남는다 | (B2a) 취소와 같은 전이. `restock=false` 면 환불 기록 때 복원 없이 `COMPLETED`. 다시 시도 · 수동 확정 · 종결은 B2b |

- **대기 판정은 유형을 본다** — 환불 대기는 취소 `REQUESTED` · 반품 `APPROVED`, 복원 대기는 둘 다 `REFUNDED` 다(`Claim.Type#isAwaitingAttempt`,
  `Claim#isAwaitingAttempt` · `#isAwaitingRefund`). `Claim.Status` 의 상태만 보는 대기 판정은 없앴다 — 취소 결과는 그대로다.
  취소 클레임은 `APPROVED` · 승인 기록을 두지 않는다(`ck_claim_cancellation_not_approved`). `REJECTED` 는 취소 거절(A4)에도 쓴다 — `Claim#rejectCancellation` 은 결제사 종결 거절(`REFUND_FAILED`, 결과 미확인 제외)에서만 가고
  직전 실패 코드를 결정 칸에 남긴다(실패 코드 · 다음 시각은 비운다). 거절된 취소는 수량 합산 · 열린 취소에서 빠진다.
- **결제 취소 키 기한(14일)의 기준** — `Claim#refundDeadlineBase()`: 취소는 접수 시각, 반품은 **승인 시각**이다(검수 뒤 승인할 때 처음 환불을 보낸다).
  어드민 다시 시도 · 수동 확정의 기한 판정(`ClaimAdminRecoveryProcessor`)이 이 값을 쓰고, 환불 단계 판정도 `Claim#isAwaitingRefund` 로 바꿨다 — 승인 전 반품은 환불 단계가 아니다.
- **어떤 반품이 수량 · 환불 · 정리에 잡히나 — `Claim` 술어 한 곳** — `reservesReturnQuantity()`(거절만 뺀 전부) = `isSettledReturn()`(환불 기록:
  `REFUNDED` · `RESTORATION_FAILED` · `COMPLETED`) + `isOpenReturn()`(`REQUESTED` · `APPROVED` · `REFUND_FAILED`), 그중 승인 뒤 환불 미완은
  `isReturnRefundInFlight()`(`APPROVED` · `REFUND_FAILED`). 정책 · 판정 · 영속 어댑터가 이것만 쓴다.
- **수량 합산** — 고객 반품 접수의 "이미 반품에 잡힌 수량"(`ClaimRepositoryPort#sumRequestedReturnQuantities`, 이름은 그대로)은 **거절(`REJECTED`)만 빼고** 반품의 모든 상태를 더한다
  — 어댑터는 도메인이 준 상태 집합(`Claim.returnQuantityReservingStatuses()`)으로 `in` 질의한다.
  `REFUND_FAILED` 는 수동 확정으로 환불될 수 있고 `RESTORATION_FAILED` 는 환불이 이미 나갔다 — 빼면 같은 수량을 다시 접수해 이중 환불이 된다. 취소 클레임은 넣지 않는다.
  **반품 접수 가능 수량 = 주문 수량 − 취소에 잡힌 수량 − 반품에 잡힌 수량**(#684 PR-3) — 취소 수량은 `ClaimRepositoryPort#sumCanceledQuantities`(거절 밖 취소 전부)로
  같은 주문 잠금 안에서 따로 읽는다(`OrderReturnProcessor`). 넘으면 409 `ORDER_030` 이다.
- **주문 정리** — `ReturnRefundPolicy.outcome(order, claims)` 이 다음 상태를 정한다: 정산된 반품의 항목 수량이 모든 주문 항목에서 정산된 취소 뒤 남은 수량과 같으면
  `RETURNED`, 아니고 열린 반품이 있으면 `RETURN_REQUESTED` 유지(`STILL_REQUESTED`), 그 밖(일부만 환불 · 전부 거절)이면 `DELIVERED`. 결과 타입은 `ReturnOutcome` 셋뿐이다.
  환불 기록 · 거절 전이의 판정 입력은 오버로드 `outcome(order, stored, recorded)` 가 잠금 뒤 읽은 목록에 이번 반품의 갱신 결과를 바꿔 넣어 만든다(#684 PR-3, §1-4 "하류 수량").
  `Order#settleReturn(ReturnOutcome, 정리 시각, ReturnReapplyGrace)` 만 `RETURN_REQUESTED` → `RETURNED` · `DELIVERED` 를 하고 배송 완료 · 출고 시각을 보존한다 — 주문은 클레임을 읽지 않는다.
  어드민 반품 주문 정리(#695 PR-4)의 `Order#settleUnsettledReturn` 도 주문이 반품 요청이면 이 메서드에 맡긴다(§5 "반품 주문 정리").
  `changeStatus(DELIVERED)` 는 여전히 거절이고 어드민 직접 전이(`AdminStatusChangePolicy`)에도 넣지 않았다 — 어드민 PATCH 로 `RETURN_REQUESTED` → `DELIVERED` 는 이제 표 안이라 `ORDER_020` 대신 `ORDER_023` 이다.
  **배송 완료로 돌아가면 자동 구매 확정 기한을 다시 정한다(#722 재접수 유예)** — 같은 주문 트랜잭션에서
  `auto_confirm_due_at = max(delivered_at + period, min(정리 시각 + 유예 N, delivered_at + 상한 M))` 를 채운다(N 기본 7일, M = period + 30일, 둘 다 설정값).
  거절 · 일부 환불 정리 모두 해당하고(정리 시점은 반품 환불 기록 · 거절 · 운영자 수습 트랜잭션 — 아래 B2a), 반복 거절은 매번 새 정리 시각으로 다시 계산하되 상한 M 을 넘지 않는다.
  자동 확정만 미룬다 — 고객 직접 구매 확정과 신규 반품 접수 조건은 그대로다. 산식 · 경계 · 시험은 [#722 재접수 유예](return-reapply-grace.md)가 정본이다.

**환불 산식 `ReturnRefundPolicy`** — 주문 스냅숏만 쓴다(§2 "클레임의 배송비 재부과는 주문 스냅숏으로"). `R = 남은 결제액 = 결제 총액 − 정산한 반품의 정책 금액 합
− 정산된 취소의 환불액 합`(정산 = 정산된 반품 + 정산된 취소(#684 PR-3), 반품 정책 금액 = 환불액 + 차감액 — `ReturnRefundPolicy.Settled#of(order, claims, target)`),
`before` · `after` = 이번 반품 전 · 뒤에 남는 수량(주문 수량에서 정산된 취소 · 반품 수량을 뺀 것)이다.
정산된 취소의 환불액은 클레임의 `expected_refund` 다 — **"취소 expectedRefund = PG 실제 환불"** 을 전제한다(자동 환불은 이 금액으로 결제 취소를 부르고, 수동 환불 확정은
금액을 받지 않는다). 수동 확정에 금액 입력(PG 와 다른 금액으로 확정)이 생기면 이 산식의 "정산된 취소의 환불액 합"을 실제 환불액으로 바꾸도록 다시 본다(#684 PR-3 결제 검토 LOW).

| 귀책 | 정책 금액 |
|------|-----------|
| 고객(단순 변심) | `min(R, max(R − due(after), due(before) − due(after)))` — `due` 는 취소 산식(`CancellationRefundPolicy`)과 같다. 앞선 반품이 모두 변심이면 `R = due(before)` 라 취소 산식 `due(before) − due(after)` 와 같다 |
| 판매자(불량 · 오배송) | 반품 항목 금액. 남는 수량이 0 이면 남은 결제액 전부(남아 있던 배송비 포함). 재부과 없음 |

- **변심 전량 반품은 처음 배송비까지 돌려준다**(사용자 결정 — 산식 유지). 원주문의 `due` 가 결제 총액이라서다. 반품 배송비(왕복 등)는 운영자가 승인 때
  **차감액**(`deduction`, 0 이상)으로 뺀다 — 고객사별 예외 플래그는 두지 않는다. 환불액 = 정책 금액 − 차감액.
- **판매자 귀책이 만든 재부과는 판매자가 진다**(사용자 결정 11-13) — 판매자 귀책 반품으로 무료배송 기준 아래로 내려가도 그 재부과를 다음 변심 반품 고객에게 넘기지 않는다.
  변심 반품은 적어도 그 반품이 만든 차이(`due(before) − due(after)`)를 돌려주고, `min(R, …)` 로 남은 결제액을 넘지 않는다.
  예: A 40,000 · B 10,000 · C 10,000(결제 60,000, 무료배송 기준 50,000, 기본 배송비 3,000). A 불량 → 40,000. 이어 B 변심 → `due(B,C) 23,000 − due(C) 13,000` = **10,000**
  (`R − due(after)` 만 쓰면 `20,000 − 13,000 = 7,000` 으로 고객이 3,000 을 떠안는다). 마지막 C 변심 → 남은 결제액 10,000. 합 60,000 = 결제 총액.
- 귀책 기본값은 항목 사유가 모두 `DEFECTIVE` · `WRONG_ITEM` 이면 판매자, 하나라도 `CHANGE_OF_MIND` 면 고객이다(`Fault#defaultOf`). 운영자가 검수 뒤 인자로 덮어쓴다.
- 매 단계 정책 금액이 남은 결제액 이하라 귀책 · 순서가 섞인 순차 반품도 환불 합이 결제 총액을 넘지 않고, 전부 반품하면 환불 합은 결제 총액이다(`ReturnRefundPolicyTest` 가
  국내 무료 · 유료 · 해외 무료배송 주문에서 모든 순서 · 귀책 조합으로 확인).
- **진행 중 반품이 있으면 계산하지 않는다(fail-closed)** — `Settled#of` 는 대상이 아닌 반품 중 `APPROVED` · `REFUND_FAILED`(`isReturnRefundInFlight`)가 있으면
  `IllegalStateException` 이다. 그 정책 금액이 아직 `R` 에서 빠지지 않아 겹쳐 승인하면 상점 손실(재부과 누락)이나 고객 과소 환불(전량인데 처음 배송비 누락)이 난다.
  대상은 `REQUESTED` 여야 하고 이미 정산에 들어간 클레임은 다시 계산하지 않는다. B2 는 이 예외를 409 로 바꾸고, 주문 FOR UPDATE 뒤 클레임 목록을 읽는다.
- **정산된 부분 취소는 이미 빠진 수량 · 금액이다**(#684 PR-3) — 환불이 기록된 취소(`Claim#isSettledCancellation`)의 수량 · 환불액(차감액 없음)을 정산에 더한다.
  취소 환불도 `due` 산식이라 취소만 앞섰으면 `R = due(취소 뒤 남은 수량)` 이고, 이어서 남은 수량을 다 반품하면 취소 + 반품 환불 합은 결제 총액이다(망원 합).
  예: A 40,000 · B 10,000 × 2(무료배송) — A 취소 37,000 → B 변심 `due(B,B) 23,000 − due(B) 13,000` = 10,000 → 마지막 B 13,000. 합 60,000.
  `ReturnRefundPolicyTest` 가 위 주문들에서 앞 k 개 취소 + 나머지 반품의 모든 순서 · 귀책 조합으로 확인한다. 거절된 취소는 보지 않는다.
- **열린 취소가 있는 주문은 계산 · 정리 판정을 하지 않는다(fail-closed)** — 환불 대기 · 환불 실패 취소(`Claim#isOpenCancellation`)는 환불이 나갈지 모른다.
  그 주문은 취소 요청이라 반품 경로에 오지 않는다(취소는 출고 전, 반품은 배송 완료 뒤). 정산된 취소 + 반품이 주문 수량을 넘거나 취소 뒤 남은 수량이 없어도 데이터 이상이다.
- **환불액이 0 이하면 승인을 거부한다**(사용자 결정, B2 에서 409 오류 코드) — 소액 변심 반품의 재부과가 상품 금액보다 크거나 차감액이 정책 금액 이상인 경우다.
  B1 정책은 `Refund#isPayable()` 로 드러낸다. 도메인 `Claim#approveReturn(order, paymentId, refund, restock, memberId, now, lease)` 는 `Refund` 하나에서 환불액(정책 − 차감) ·
  차감액 · 통화 · 귀책(B2c — `Refund#fault`, 계산에 쓴 귀책)을 꺼내고(0 이하는 `Refund#toMoney` 가 거부), 주문 통화 · 결제 총액 · 항목을 대조하며, 다음 시각을 `now + lease` 로 둔다(`requestCancellation` 과 대칭).

**DB 와 도메인** — `ClaimEntity` 의 check 는 도메인 생성자와 같다(`ck_claim_return_approval` · `ck_claim_return_next_attempt` · `ck_claim_return_failure_code` ·
`ck_claim_cancellation_not_approved` · `ck_claim_admin_decision`). 결정 check 는 B2 를 위해 운영 DDL 한 번으로 넓혔다 — 취소 또는 접수가 아닌 반품의 결정을 받고,
거절(`REJECTED`) 결정은 직전 실패 코드 없이 받는다. B1 도메인은 이 결정을 **읽기만** 한다(`Claim.Decision` 의 직전 실패 코드는 거절일 때만 null) — 만드는 전이는 B2 다.
B2 가 쓴 행을 B1 이 읽을 수 있어 B2 → B1 롤백 때 매퍼가 깨지지 않는다. 거절 사유를 싣는 전이 모양은 B2 가 정한다. 배포 DDL 은 `deploy-guide.md` 의 반품 기반 절이다.

- 클레임은 `claim` 엔티티로 따로 둔다 (유형, 대상 주문 항목, 수량, 사유, 상태, 환불 예정 금액).
- **부분 클레임**을 전제로 설계한다 — 주문 3개 중 1개만 반품.
- 환불 금액 계산(배송비 차감, 무료배송 기준 미달 시 재부과)은 order-service 가 하고, 실행은 payment-service 가 한다.
- 환불 실행이 실패하면 클레임은 `REFUND_FAILED` 로 남기고 어드민에 노출한다. 조용히 완료 처리하지 않는다.
- **재고 복원은 클레임당 한 번이다** — `claimId` 가 product-service 복원 API 의 멱등 키다(§3-2 "결제 후 복원"). 결제 후 취소는 취소 확정 때,
  반품은 검수 뒤 어드민이 재고로 되돌림을 고른 경우만 부른다. 확정 수량을 넘는 복원은 product-service 가 409 로 거절한다.
  - 결제 후 취소는 경로(고객 · 어드민 · PG 웹훅 / 콘솔 취소 · 자동 전액 취소)와 상관없이 **클레임 행을 먼저 만들고** 그 아이디로 복원한다. 재시도마다 새 아이디를 만들지 않는다.
  - 클레임에 **"재고 복원 대기"** 를 두고, 복원이 실패하면 스케줄러가 같은 claimId · 같은 본문으로 다시 보낸다 (클레임 쪽 영속 재전송이다 — 결제 반영은 재전송 대신 이벤트 재전달 · DLT, `payment-guide.md` §6).
  - 복원을 부른 클레임은 **철회하지 않는다** — `REFUND_FAILED` 면 환불만 재시도한다. 복원을 되돌리는 API 는 없다. 상세는 §3-4.
- **결제 후 고객 전체 취소 클레임** (#16 PR-2, 유형 `CANCELLATION`) — 주문당 하나(결정적 `request_key = UUID.nameUUIDFromBytes("cancellation:" + orderId)`, `uk_claim_order_id_request_key`),
  항목은 남은 수량 전부(선행 부분 취소가 없으면 주문 전 항목 · 전 수량), 환불액은 `CancellationRefundPolicy#remaining` 의 `due(before)`(선행 부분 취소가 없으면 배송비 포함
  총액), `payment_id` 는 `order_payment` 결제 완료 기록의 결제다(#684 PR-2, §1-4 "취소 엔진"). 부분 취소 클레임(#684 PR-4)도 아래 상태 · 전이를 같이 쓴다.
  **환불 먼저 → 재고 복원** 순서다 — 복원은 되돌릴 수 없으므로 환불이 종결 거절되면 복원하지 않는다.

  | 클레임 상태 | 뜻 | 다음 |
  |-------------|----|------|
  | `REQUESTED` | 환불 대기 | 환불 200 → `REFUNDED`(+ 주문 잠금 뒤 취소 정리 — 전량 `CANCELED`, 일부 `PAID`, §1-4), 종결 거절 → `REFUND_FAILED`(원격 코드), 미확정 → 백오프 재시도. 환불 200 인데 주문이 취소 요청 · 취소 완료가 아니거나 정리 판정이 불가능하면(데이터 이상) 복원 없이 `RESTORATION_FAILED`(`ORDER_STATUS_UNEXPECTED`) — 환불 기록은 남고 주문은 그대로 |
  | `REFUNDED` | 환불 확정, 재고 복원 대기 | 복원 200 → `COMPLETED`, 종결 409 → `RESTORATION_FAILED`(`PRODUCT_027/028/029/003` — 원격 코드, 환불의 `PAYMENT_*` 와 같은 방식), 클레임 항목이 주문 스냅숏과 안 맞으면 `RESTORATION_DATA_INVALID`, 그 밖 → 백오프 재시도 |
  | `COMPLETED` | 끝 | — |
  | `REFUND_FAILED` | 운영자 확인(#17) — 주문은 `CANCEL_REQUESTED` 그대로 | 같은 원 claim/payment/금액·통화의 확정 환불 성공은 실패 코드보다 우선하여 `REFUNDED`로 반영한다. 두 CAS 소진 뒤에는 A2a 행 잠금 경계를 사용하며, 이미 환불 이후 단계면 복원에 재진입하지 않는다. 어드민 다시 시도(#17 A2b, 기한 안의 `REFUND_UNCONFIRMED` 만) → `REQUESTED`. 대표의 수동 환불 확정(#17 A3, 결제사 거절 · 기한이 지난 `REFUND_UNCONFIRMED`) → `REFUNDED`(+ 주문 잠금 뒤 취소 정리 — 전량 `CANCELED`, 일부 `PAID`, PG 호출 없음). 대표의 취소 거절(#17 A4, 결제사 거절 + payment 무환불 확정) → `REJECTED`(+ 주문 잠금 뒤 이력의 직전 상태, 환불 · 복원 없음) |
  | `RESTORATION_FAILED` | 운영자 재고 확인(#86) — 주문은 정리된 상태(전량 `CANCELED`, 일부 수량이면 `PAID` 로 돌아간 뒤 진행 중인 상태. `ORDER_STATUS_UNEXPECTED` 면 정리 전 그대로) | 어드민 다시 시도(#17 A2b) → `REFUNDED`(정리를 다시 부르지 않는다). `ORDER_STATUS_UNEXPECTED` 는 다시 시도 · 종결하지 않는다(수습 경로는 #695 — PR-1 부터 이 클레임이 있는 주문은 상태와 무관하게 출고 · 진행 차단, §1-1). 대표의 복원 생략 종결(#17 A3, 확정 실패 코드 + 주문 전 수량 취소면 주문 `CANCELED`, 일부 수량 취소는 주문 상태 무관) → `COMPLETED` |

  - **종결 실패 수습** — 종결 실패를 저장할 때마다 클레임 · 주문 · 결제 아이디 · 실패 코드를 error 로그로 남기고(금액 제외), 운영자는 어드민 클레임 목록
    (`GET /api/v1/admin/claims?status=`)으로 `REFUND_FAILED` · `RESTORATION_FAILED` 를 매일 확인한다. 상세의 `recovery.situation` 이 업무 언어로 원인을 보인다.
    `*_UNCONFIRMED` 는 결과를 끝내 확인하지 못한 것이라 PG 거래 · 재고의 실제 상태를 먼저 본다(`deploy-guide.md` 결제 개방 순서).
  - **어드민 다시 시도 (#17 A2b, `POST /api/v1/admin/claims/{claimId}/retries`)** — `ClaimAdminRecoveryProcessor.prepareRetry` 가 짧은 트랜잭션에서
    화면 버전(`expectedVersion`)을 대조하고 `ClaimAdminRecoveryPolicy.requireRetry` 를 통과한 클레임만 선점한다. 종결 실패는 `Claim#reopen`(그 단계의 대기 상태 ·
    실패 코드 지움), lease 가 끝난 대기 상태는 `holdUntil` 이고 둘 다 다음 시각을 `now + lease` 로 미뤄 커밋한다. 결제사가 거절한 환불(`Claim#isRefundRejected`)은
    다시 열지 않는다(도메인이 막는다 — 같은 claimId 는 늘 `PAYMENT_016` 이라 진짜 사유 코드만 지워진다). 환불 단계의 다시 열기는 시작 횟수를
    `maxAttempts − ⌊(접수 + 14일 − now) / maxBackoff⌋` 로 둬 설정의 "`max-backoff × max-attempts ≤ 14일`" 불변식을 지키고, 기한이 lease 안에 끝나면 받지 않는다(038).
    재고 복원 단계는 product 에 기한이 없어 0 부터다. 그 뒤 트랜잭션 밖에서 같은
    `OrderCancellationPipelineProcessor.progress` 를 돌린다 — 저장된 클레임 아이디 · 결제 · 금액이라 payment · product 는 멱등이다(재계산하지 않는다).
    lease 안(자동 처리 중)은 409 `ORDER_039`, 버전 불일치 · 저장 경합은 409 `ORDER_037` 이라 스케줄러 · 고객 · 다른 운영자와 겹쳐도 원격은 한 번만 나간다.
    재시도 스케줄러가 꺼져 있으면 503 `ORDER_040` 이다(다시 연 뒤 미확정을 따라갈 쪽이 없다). 원격 단계가 반영 없이 끊기면 스케줄러처럼 미확정 한 번으로 센다.
    다시 시도는 무환불을 확정하지 않는다. CAS 경합(저장 직전에 멈춘 쪽이 다른 운영자 · 스케줄러의 커밋 뒤 지는 경로)은 `ClaimAdminRetryWebIntegrationTest` 가 래치로 직접 만든다.
    결제사가 거절한 환불 실패의 또 다른 출구인 취소 거절(A4)은 아래 "결제 후 취소 거절 (#17 A4)" 절이다(도메인 전이 · 무환불 판정 포트 PR-1, 어드민 API PR-2).
  - **수동 환불 확정 (#17 A3, `POST /api/v1/admin/claims/{claimId}/refund-confirmation`, `SETTLEMENT_MANAGE` — 대표만)** — 대표가 결제사 관리자 화면 · 계좌 송금 등으로
    실제 환불한 `REFUND_FAILED` 를 확정한다. 본문 `{expectedVersion, reason, channel(PG | OFF_PG)}` + 대조 불가 결제의 선택 근거 `{refundedOn, transferReference}`(#879, 아래). **payment 를 order 트랜잭션 밖에서 먼저 부르고, 기록됐을 때만 order 를
    커밋한다(#693, outbox 없음)** — `ClaimAdminFacade`(`NEVER`)가 다음을 잇는다.
    1. 자격 확인(tx1, 읽기 전용 · 잠금 없음) `ClaimAdminRecoveryProcessor.prepareRefundConfirmation` — 게이트 503 `ORDER_040` → 없음 404 `ORDER_032` · 버전 409 `ORDER_037` →
       클레임만 본 후보 → 주문 상태 → 결제 아이디 · 환불액 → 주문 정리 드라이런(아래 tx2 와 같은 판정을 저장 없이), 미달은 모두 409 `ORDER_041`. payment 는 원장에 행이
       없는 claimId 도 PG 검증 뒤 기록하므로 이 안전장치를 통과한 클레임에만 부른다.
    2. payment 외부 확인 환불 기록 1회(트랜잭션 밖) `ClaimRefundConfirmationPaymentProcessor`(`NEVER`) — 클레임에 저장된 결제 아이디 · 주문 아이디 · 클레임 아이디 ·
       환불액(통화 포함)과 신고 `channel` 로 `PaymentCancelPort.recordExternalRefund` 를 부른다(다시 계산하면 payment 409 `PAYMENT_019`). 근거를 싣는 조건도 이 Processor 가
       정한다. 결과 매핑은 아래 표다.
    3. 확정(tx2) `ClaimAdminRecoveryProcessor.confirmRefund`(시그니처 그대로) — 아래 설명. 여기서 지면 Facade 가 예외를 그대로 내고, 클레임을 다시 읽어
       (`findCurrent`, 읽기 전용) 로그만 가른다 — 환불 기록 상태(REFUNDED · RESTORATION_FAILED · COMPLETED)면 다른 요청이 먼저 확정한 동시 요청의 진 쪽이라 info
       `order already confirmed by another request`, 여전히 REFUND_FAILED 면 warn `retry the same action to converge`(같은 동작으로 수렴), 그 밖(그 사이 커밋된 취소 거절
       REJECTED 등) · 클레임 없음이면 error `records diverged permanently`(영구 갈라짐 — 대사), 다시 읽기마저 실패하면 warn `claim state unknown`. 결제 · 클레임 아이디만 남긴다.
    4. `progress`(재고 복원) → 감사 → 다시 읽은 상세 + `refundConfirmation{outcome, channel, pgReconciled}`(이 응답에만, 저장하지 않음).

    | payment 결과 | 응답 | order |
    |--------------|------|-------|
    | `RECORDED`(이번 기록 `PG_VERIFIED` · 이미 기록 `CLAIM_ALREADY_RECORDED`) | 확정 → 200, `refundConfirmation.channel` 은 **원장 경로**(신고와 다르면 이중 환불 의심 warn) | tx2 확정 |
    | `RECORDED`(`UNRECONCILED_EVIDENCE` — 대조 불가 결제를 근거로 기록, `OFF_PG` · `pgReconciled=false` 일 때만) | 확정 → 200, `refundConfirmation.pgReconciled` false | tx2 확정 |
    | `ALREADY_REFUNDED`(이 claimId 의 우리 PG 취소 `SUCCEEDED`) | 확정 → 200, `channel` null. 신고 경로와 무관하게 이중 환불 의심 warn | tx2 확정 |
    | `UNCONFIRMED`(묶음: 대기 중 · 다른 환불 진행 중 · 환불 방법 불일치 · 봉인 · 결제 기록 이상 · 대조 불가 · 근거 불일치 · 환불일 범위 밖) | 409 `ORDER_062` — 메시지가 묶음별 할 일(기술 코드 없음). 근거 불일치는 이중 환불 의심 warn | 그대로 |
    | `UNAVAILABLE`(PG 조회 장애 · 시간 초과 · 5xx · 서킷 · 계약 위반) · 결과 없음 · 호출 예외(서비스 토큰 등) | 503 `ORDER_063` — 결제 쪽에는 기록됐을 수 있으니 같은 동작을 다시 | 그대로 |

    로그는 결제 · 클레임 아이디 · 경로 · 묶음 · 사유 코드 · 근거를 실었는지(`evidence=present|absent`)만 남긴다(주문번호 · 금액 · 근거 값 없음). 수동 확정의 경로는 이 order
    로그에만 있고 감사(`claim:{id}`)는 그대로다.

    **대조 불가 결제의 근거 (#879)** — 가상계좌 · KRW 외 · 결제키 없는 결제를 **결제사 밖으로**(계좌 송금 등) 환불했을 때, 대표가 환불일 · 이체 확인번호를 함께 내면 payment 가 PG 대조
    없이 기록한다. 권한 · 환불액(클레임에 저장된 값, 한도는 payment 가 판정)은 그대로다.
    - **싣는 조건은 셋 다일 때뿐이다** — `order.claim.unreconciled-refund.enabled`(`ORDER_CLAIM_UNRECONCILED_REFUND_ENABLED`, 기본 false) · `channel=OFF_PG` · 두 칸이 모두 있음.
      그때 JWT 관리자 아이디 · 사유 원문(다듬지 않음)과 함께 네 칸을 싣는다. 하나라도 아니면 payment 요청 본문이 이 칸이 생기기 전과 바이트까지 같다. order 는 결제가 대조 가능한지
      모른다 — 대조 가능한 결제면 payment 가 근거를 버리고 지금처럼 PG 잔액으로 검증한다.
    - **형식 검증은 플래그 · 경로와 무관하다** — 하나만 오면 빠진 칸, 형식이 틀리면 그 칸의 코드로 400(`ORDER_180` 환불일 · `ORDER_181` 이체 확인번호). 둘 다 없으면 400 이 아니다.
      확인번호는 영문 · 숫자 · 하이픈 1~50자이고 하이픈만으로는 안 된다(payment 와 같은 패턴). 계좌번호는 형식으로 막지 못해 문구로 막는다.
    - **062 가 입력할 것을 안내한다** — 플래그가 켜져 있고 근거를 싣지 않은 요청이 대조 불가면 "결제사 관리자 화면에서 이 취소가 처리되지 않았는지 먼저 확인(이미 환불돼 있으면
      시스템 관리자 문의) → 결제사 밖 환불을 고르고 환불일과 이체 확인번호를 함께 입력, 계좌번호 · 고객 정보 입력 금지"라고 답한다. 꺼져 있으면 기존 문장
      (시스템 관리자 문의)이다. 근거로 하는 기록은 PG 잔액을 대조하지 않아 이 확인을 사람이 한다. 봉인된 클레임의 문장은 결제사 화면 환불을 안내한 뒤 "계속 막히면 시스템 관리자에게
      문의"로 끝난다 — 대조 불가 결제가 봉인됐으면 안내한 방법으로도 끝나지 않는다.
    - **근거는 고칠 수 없다** — 이미 기록된 클레임에 다른 환불일 · 이체 확인번호로 다시 오면 409 `ORDER_062`(근거 불일치)이고, 처음 값으로 또는 두 칸을 비우고 다시 하면 끝난다.
      **두 번째 송금의 신호이기도 하다** — 문장은 "이번에 따로 송금했다면 이중 환불인지 먼저 확인"을 앞에 두고, 이중 환불 의심 warn(`refund confirmation possible double refund,
      payment already recorded different evidence`)을 남긴다. 근거 값은 싣지 않는다.
      플래그를 끈 뒤에도 근거 없는 재요청으로 끝나므로 끄는 데 별도 절차가 없다.
    - order 는 근거를 저장하지 않는다(사유만 클레임 결정 사유로 남는다). 사유 · 이체 확인번호는 로그 · 감사 · 예외 · `toString` 에 싣지 않는다.
    - **남는 막힘** — 대조 불가 결제를 결제사 관리자 화면에서 환불한 경우(`channel=PG`)는 여전히 `ORDER_062` 다.

    확정(tx2)은 `ClaimAdminRecoveryProcessor.confirmRefund` 가 한 트랜잭션에서 바꾼다 — 화면 버전 대조 → 주문 조회 →
    `ClaimAdminRecoveryPolicy.requireRefundConfirmation(claim, order, refundRetryClosed)`(같은 저장 주문 · 주문 `CANCEL_REQUESTED`|`CANCELED` · 결제사 거절이거나
    다시 시도가 기한으로 닫힌 결과 미확인 — 기한 판정은 다시 시도의 038 과 같은 `isRefundRetryClosed`) → `Claim#confirmRefundByAdmin`(→ `REFUNDED`, 횟수 0,
    다음 시각 `now + lease`, 실패 코드는 비우고 직전 실패 코드 · 사유 · 결정자 · 시각은 `decision` 칸에) → 취소 정리(#684 PR-2 — 클레임만으로 후보면 주문을 NOWAIT
    으로 먼저 잠그고(지면 409 `ORDER_037`), 잠금 뒤 클레임 목록에 확정 결과를 바꿔 넣어 `outcome` → `settleCancellation`: 전량이면 `CANCELED`, 일부 수량이면 `PAID` 복귀,
    이미 `CANCELED` 면 클레임만) + 바뀌었으면 `ADMIN` 이력(사유). 자격이 없거나 정리 판정이 불가능하면 저장 전에 409 `ORDER_041` 이다. 정리는 자동 환불 확정 반영
    `OrderCancellationProcessor#applyCancellationRefunded` 와 같다(이력만 `SERVICE` 대신 `ADMIN` · 사유). 클레임 · 주문 저장은 한 트랜잭션이라 주문 저장이 낙관락에서 지면
    클레임 확정 · 결정도 함께 롤백된다(`ClaimAdminDecisionWebIntegrationTest`). tx2 는 원격을 부르지 않는다. 커밋 뒤 Facade 가 트랜잭션 밖에서 다시 시도와 같은
    `progress` 로 재고 복원을 잇고, 끊기면 미확정 한 번으로 세 스케줄러에 넘긴다 — 그래서 스케줄러가 꺼져 있으면 503 `ORDER_040` 이다.
    시간 순서상 확정 버튼(기한 기준 + 14일 − lease)이 payment 의 기록 시작(이 클레임의 결제 취소가 처음 만들어진 때 + 14일 + 여유)보다 먼저 열린다 — 그 사이는 `ORDER_062`
    (대기 중)이다. 결제 취소가 처음 만들어진 때는 재시도 백오프로 접수보다 늦을 수 있어 그 차이는 건마다 다르므로, 안내 문구는 시간을 적지 않고 "대기 기간이 끝난 뒤 다시"라고만 한다.
  - **복원 생략 종결 (#17 A3, `POST /api/v1/admin/claims/{claimId}/completion`, `SETTLEMENT_MANAGE`)** — `ClaimAdminRecoveryPolicy.requireCompletion`(A1 자격 —
    `RESTORATION_FAILED` + 확정 실패 코드, 주문 전 항목 · 전 수량 취소면 같은 저장 주문 `CANCELED`. 일부 수량 취소(#684)는 정리 뒤 주문이 `PAID` 로 돌아가 상품 준비중 ·
    배송 · 다음 취소로 넘어갈 수 있어 주문 상태를 보지 않는다)을 통과한 클레임만 `Claim#completeByAdmin` 으로 `COMPLETED` 로 닫는다. 재고는 운영자가
    재고 조정으로 먼저 맞춘다 — 그 전에 product 의 복원 기록을 확인한다(`PRODUCT_029` 는 같은 선점에 다른 복원 기록이 이미 있다는 뜻이라 재고가 돌아갔을 수 있다).
    원격 · 주문 변경이 없다. `RESTORATION_UNCONFIRMED` 는 실제로 복원됐을 수 있어 종결하지 않는다(다시 시도로 확인). `ORDER_STATUS_UNEXPECTED` 는 후보가 아니다(#695).
  - **상세 버튼 (#17 A3)** — `retryable` · `refundConfirmable` · `completable` 은 모두 `ClaimAdminRecoveryProcessor`(`isRetryable` · `isRefundConfirmable` ·
    `isCompletable`)가 실행과 같은 클레임 조건으로 판정해 `ClaimAdminDetailInfo.from` 에 넘긴다. 확정 · 종결 판정은 주문을 읽지 않는 정책 후보
    (`isRefundConfirmationCandidate` · `isCompletionCandidate`)라 주문 상태가 맞지 않으면 실행 때 409 일 수 있다.
  - **A3 의 경합 · 멱등** — 두 결정 모두 대상이 종결 실패 상태라 자동 처리 lease 가 없다(다음 시각 null). 그래서 다시 시도의 `ORDER_039` 검사는 두지 않고, 늦게 끝난
    파이프라인 · 다른 운영자의 다시 시도 · 늦은 환불 성공과의 경합은 클레임 · 주문 `@Version` 저장으로 가린다 — 확정이 먼저 커밋되면 늦은 환불 성공 반영은
    `hasRecordedRefund` 로 복원에 재진입하지 않고, 늦은 쪽이 먼저 커밋되면 운영자 요청이 409 `ORDER_037` 이다. 이미 바뀐 뒤 같은 화면 버전으로 다시 온 요청도 409 `ORDER_037` 이다
    (헤더 멱등 키 없음). 감사는 `CLAIM_REFUND_CONFIRM` · `CLAIM_COMPLETE` 한 줄(성공 · 거절 모두, 사유 원문 제외)이다.
    **수동 확정의 수렴 (#693)** — 이미 바뀐 뒤의 재요청은 tx1 에서 037 이라 payment 를 부르지 않는다. 동시 두 요청이 모두 tx1 을 지나면 payment 는 둘 다 `RECORDED`
    (기록 1건 — 두 번째는 `CLAIM_ALREADY_RECORDED`)이고 tx2 의 주문 NOWAIT 잠금 · 버전에서 한쪽만 이긴다(진 쪽 037).
    - **payment 기록 뒤 tx2 잠금 패배(037)** — 같은 버전으로 다시 하면 payment 가 PG 재조회 없이 같은 기록으로 답해 확정이 끝난다. 이 경로는
      `CancellationRefundRecoveryPostgresTest` 가 order 끝까지 고정한다(잠금 패배 037 → 같은 버전 재시도 → 루프백 payment 호출 2회 · 기록 1건 → `REFUNDED`).
    - **시간 초과(063 — order read timeout 10초 &lt; payment 최악 약 18초)** — payment 에는 기록됐을 수 있고, 다시 하면 payment 가 같은 기록(`CLAIM_ALREADY_RECORDED`)으로 답해 확정이 끝난다.
      `CancellationRefundRecoveryPostgresTest` 가 근거로 기록한 건(#879)을 실제 read timeout 부터 order 확정까지 고정한다(payment 는 루프백 스텁). 운영자가 다시 누르지 않으면
      갈라짐이 남는다(아래 한계 · 주기 대사 #910).
  - **A3 한계** — payment 기록과 order 확정 사이에 다른 대표가 같은 취소를 거절(A4)해 커밋했다면 다시 해도 order 는 041 이라 payment 원장(외부 확인 환불)과 order(`REJECTED`)가
    갈라진 채 남는다 — 대사 경로는 `payment-guide.md` §8 "order 의 수동 환불 확정과 결제 장부"다. 063(시간 초과 등) 뒤 운영자가 다시 누르지 않아 payment 에만 기록이 남은
    건은 주기 대사(#910)를 켜기 전 수동 대사로 찾는다. 가상계좌 · USD · 결제키 없는 결제는 payment 가 대조하지 못해
    (`PG_CHECK_UNSUPPORTED`) 근거 없는 확정이 늘 `ORDER_062`(대조 불가)이다 — '환불 없음' 출구는 #795 수동 확정(§5 "'환불 없음' 수동 확정"), '환불함' 출구는 결제사 밖 환불의
    근거(#879, 위)이고, 둘을 켜기 전에는 운영 개방 게이트에서 막는다(`deploy-guide.md` 게이트 ⑧). 기존 클레임 결정 칸은 마지막 결정을 표시한다. 감사 로그에는 행위 · 관리자 · 시각이 남고, 주문 상태를 바꾼 확정은 주문 이력에도 사유를 남긴다.
    #694부터 수동 환불 확정, 복원 생략 종결, 취소 거절, 반품 거절은 클레임 갱신과 같은 트랜잭션에서 `orders.claim_decision`에 한 행을 추가한다.
    반품 승인은 기존 승인 기록을 사용한다. 배포 전 마지막 결정은 종류와 과거의 덮인 결정을 복원할 수 없어 이관하지 않는다.
    정산 대사는 payment 원장의 `claimId`를 `orders.claim_decision.claim_id`와 직접 대조한다. `paymentId`만 있으면
    `orders.claim.payment_id`로 모든 대상 클레임을 찾고 `claim.id = claim_decision.claim_id`로 연결한 뒤 `claim_id, id` 순서로 읽는다.
    결제 연결 전에 거절한 반품은 `payment_id`가 비어 있어 `claimId`로만 찾을 수 있다.
  - **주기 대사 (#910)** — order가 payment의 [수동 환불 대사 후보 원장](payment-guide.md#수동-환불-대사-후보-원장-910)을 고정 상한으로 한 번에 최대 100건 읽는다.
    원격 호출이 끝난 뒤 클레임과 주문을 각각 PK로 일괄 조회하고, 관측과 커서를 한 트랜잭션에 저장한다. 다음 커서가 없으면 다음 실행은 처음부터 시작한다.
    원천 오류 또는 유효하지 않은 페이지에서는 같은 커서를 유지한다. DB 실패는 해당 페이지 전체를 롤백한다. 커서 세대로 지연 응답을 폐기하며, 빈 페이지에서 순회가 끝나도 세대를 전진시킨다.
    - 결제 아이디가 일치하고 주문이 존재하는 거절된 취소는 주문이 출고됐어도 영구 갈라짐이다. 식별자가 맞지 않거나 주문을 찾지 못하면 연결 확인 대상으로 표시한다.
    - `REFUNDED`·`COMPLETED`는 양쪽 식별자를 재확인했을 때 관측을 해소한다. `RESTORATION_FAILED`는 환불 이후 재고 복원 실패로 구분하며 취소의 `ORDER_STATUS_UNEXPECTED`는 주문 정리 실패로 기록한다.
    - 환불 반영 대기는 유예(기본 1분) 뒤 성공한 재관측에서 공개한다. 페이지에서 빠졌다는 이유만으로 저장된 관측을 해소하지 않는다. 두 시각은 order가 각각 처음과 마지막에 확인한 시각이다.
    - 수집기는 기본 OFF다. [배포·검증 순서](deploy-guide.md#수동-환불-대사-배포-910-b)를 따른다. 기존 주문·클레임 상태 전이와 환불 처리 경로는 관측에서 호출하지 않는다.
  - **A3 시험 (#693)** — `ClaimRefundConfirmationPaymentProcessorTest`(outcome 별 매핑 · 묶음별 문장 · 경로 불일치 · 이중 환불 의심 warn · 포트 예외 063 · `NEVER`),
    `ClaimAdminFacadeTest`(tx1 → payment → tx2 순서 · tx1 거절이면 payment 미호출 · 062 · 063 면 tx2 미호출 · tx2 실패 재전파 · 실패 뒤 다시 읽은 상태별 info · warn · error ·
    다시 읽기 실패), `ClaimAdminRecoveryProcessorTest`(tx1 판정 순서 · 결제 아이디 없음 · 환불액 0 · 쓰기 없음),
    `ClaimAdminControllerTest`(channel 없음 · 형식 오류 400 `ORDER_175`), `ClaimAdminDecisionWebIntegrationTest`(응답 `refundConfirmation` · 062 · 063 · `ALREADY_REFUNDED` ·
    실제 프록시에서 payment 호출 때 트랜잭션 없음), `CancellationRefundRecoveryPostgresTest`(위 잠금 패배 수렴), `OrderServiceArchitectureTest`(외부 확인 환불 기록의 유일 호출자).
    근거(#879) — Processor(플래그 × 경로 × 근거 유무 행렬 · 안내 문장 · 비노출), `PaymentCancelClientAdapterTest`(근거 없는 본문 바이트 동일 · 네 칸 · 대조 여부 조합), 컨트롤러(180 · 181 ·
    권한), 웹 통합(플래그 켬 · 끔), `CancellationRefundRecoveryPostgresTest`(잠금 패배 · 시간 초과 뒤 같은 근거 · 빈 근거 · 플래그 끔 수렴, 다른 근거 거절).

  - **트랜잭션 경계** — 접수(tx1) · 환불 결과 반영(tx2) · 복원 결과 반영(tx3)은 각각 짧은 트랜잭션이고 환불 · 복원 호출은 그 사이 트랜잭션 밖이다
    (`OrderCancellationProcessor` · `OrderCancellationPipelineProcessor`). 각 반영은 클레임 · 주문 `@Version` 으로 진 쪽을 가려 조용히 멈춘다(다른 워커가 처리).
    tx2 의 환불 확정은 주문을 먼저 NOWAIT 으로 잠근다(#684 PR-2, §1-2) — 잠금에서 지면 클레임을 다시 읽어 다른 쪽이 이미 기록했으면 재생으로 끝내고, 아니면
    트랜잭션 밖에서 50 · 100 · 200ms 를 쉬며 최대 3번 다시 잡는다(#788 — 주문을 쥔 쪽은 같은 주문의 접수 · 재생 판정 · 반품 결정 같은 짧은 트랜잭션이다).
    소진하면 503 `ORDER_036` 이고 같은 클레임으로 다시 보낸다. 잠금 경합은 환불 시도 횟수로 세지 않는다. tx3 은 주문을 보지 않는다.
    tx1 뒤 끊기면 클레임이 남아 재시도가 잇고, 원격 200 뒤 반영이 실패해도 같은 클레임으로 다시 부르면 payment · product 가 멱등 200 을 준다.
  - **재시도 · lease** — `attempt_count`(단계별, 환불 확정 때 0 으로) · `next_attempt_at`(대기 상태에만) · `failure_code`(종결 실패에만). 접수 · 환불 확정은
    `next_attempt_at = now + lease`(`order.cancellation.retry.lease`, 기본 2분)로 두어 요청이 직접 잇는 동안 스케줄러가 겹쳐 집지 않는다. 미확정이면
    `now + min(max-backoff, initial-backoff × 2^횟수)`(기본 1분 → 1시간 상한). 한 단계는 **첫 시도 + 재시도 `max-attempts`(기본 48) 회**까지 하고, 그다음
    미확정이면 환불은 `REFUND_FAILED`(`REFUND_UNCONFIRMED`), 복원은 `RESTORATION_FAILED`(`RESTORATION_UNCONFIRMED`)다. 원격 호출의 Feign 밖 예외도 미확정이다.
  - **재시도 스케줄러** `ClaimCancellationRetryScheduler` — `order.cancellation.retry.enabled`(기본 **false**, 결제 개방과 함께 켠다 — 꺼져 있으면 결제 후 취소도
    받지 않는다, §1-1) · `interval` · `batch-size`. `(type = CANCELLATION and status in (REQUESTED, REFUNDED)) or (type = RETURN and status in (APPROVED, REFUNDED))`
    (반품 포함 #17 B2a — 설정 키 · 클래스 이름은 그대로, batch · 시간 예산을 두 유형이 나눠 쓴다), `next_attempt_at <= now` 를 집어 행마다
    **원격 호출 전에** `next_attempt_at = now + lease` 를 먼저 커밋한다(`@Version` 선점, ShedLock 없음) — 진 행은 건너뛰고, 이긴 행만 같은 클레임 · 저장된 금액으로
    남은 단계를 다시 실행한다. 낙관적 락이 아닌 예외(DB 장애 · 버그)로 그 행이 실패하면 짧은 트랜잭션으로 다시 읽어 그 단계의 미확정 한 번으로 센다 —
    같은 실패가 횟수 없이 영영 반복되지 않는다. 한 행의 실패는 배치를 멈추지 않고, 한 번 실행이 lease 의 절반을 넘기면 남은 행은 다음 실행으로 넘긴다.
    스케줄링 스레드는 3개다(`spring.task.scheduling.pool.size`) — 긴 재시도 배치가 미결제 만료 · 자동 구매 확정을 막지 않는다.
- 교환은 v1 에서 "반품 + 재주문" 으로 운영하고, 전용 흐름은 필요해질 때 만든다.

**반품 미처리 검토 원천 (#224)** — `UnresolvedReturnReviewUseCase`는 접수 시각(`claim.created_at`)의 `[fromInclusive, cutoffExclusive)`에 속한 반품을 현재 상태로 조회한다.
범위는 1970년 이후의 마이크로초 정밀도로 최대 31일, 상한은 조회 시각 이하다. 접수(`REQUESTED`), 환불 대기(`APPROVED`), 복원 대기(`REFUNDED`),
운영 검토가 필요한 종결 실패(`REFUND_FAILED` · `RESTORATION_FAILED`)만 조회한다. 반환값은 클레임·주문 ID, 현재 상태, 접수·승인 시각과 원장의 `attemptCount` · `nextAttemptAt`이다.
`nextAttemptAt`에는 예약·선점 기한·백오프가 반영된다. 종결 실패의 원격 결과와 다음 조치는 별도 근거로 확인한다.
접수 시각·클레임 ID 오름차순으로 최대 50건과 잘림 여부를 제공한다. 운영 데이터의 검색 성능은 별도 검증 범위다.
v1 교환에서 반품과 재주문을 연결할 근거는 이 조회에 없으므로 각각의 기록을 독립적으로 다룬다.
operations-service 는 internal `GET /internal/v1/claims/unresolved-return-review-candidates`(`api-design-guide.md` §1-5f)로 읽는다. 입력 오류 400 `ORDER_072`, 조회 불가 503 `ORDER_073`.

**반복 취소 회원 원천 (#224)** — `RepeatedCancellationMemberUseCase`는 접수 시각(`claim.created_at`)의 `[fromInclusive, cutoffExclusive)`에 속한 `CANCELLATION` 클레임을
주문의 회원(`orders.member_id`)으로 묶어, 서로 다른 주문 수가 하한(2~100) 이상인 회원을 회원 아이디 오름차순 keyset 으로 최대 50명 읽는다. 범위 규칙은 위 반품 원천과 같다.
결제 전 취소는 클레임 없이 주문 상태만 바꾸므로 세지 않는다 — 이 수는 결제 후 취소 접수만의 수다. 상태는 거르지 않아 거절(`REJECTED`)된 취소 요청도 접수로 센다.
부분 취소로 한 주문에 클레임이 여럿이어도 주문 하나다(`count(distinct order_id)`). 반환은 회원 아이디 · 취소 주문 수 · 마지막 접수 시각뿐이고 판정 · 알림은 호출자가 한다.
`claim.created_at` 인덱스가 없어 조회 비용은 전체 취소 클레임 수에 비례하고 keyset 쪽마다 반복된다 — 운영 규모 실행 계획 확인과 필요 시 인덱스 DDL 은 호출 연결 전 범위다(`api-design-guide.md` §1-5g 한계).
operations-service 는 internal `GET /internal/v1/claims/repeated-cancellation-members`(`api-design-guide.md` §1-5g)로 읽는다. 입력 오류 400 `ORDER_082`, 조회 불가 503 `ORDER_083`.

**고액 주문 원천 (#224)** — `HighValueOrderReviewUseCase`는 주문 생성 시각(`orders.created_at`)의 `[fromInclusive, cutoffExclusive)`에 속하고 결제가 끝났으나 아직 출고 전인
주문(`PAID` · `MAKING` · `PREPARING`) 가운데 결제 금액(`total_amount`, 배송비 포함)이 그 주문 통화의 하한 이상인 것을 주문 아이디 keyset 으로 최대 50건 읽는다. 범위 규칙은 위 원천들과 같다.
취소 요청(`CANCEL_REQUESTED`) · 취소 · 출고 뒤 상태는 들어가지 않는다. 읽기만 하며 주문을 막거나 상태를 바꾸지 않는다. 반환은 주문 아이디 · 주문 생성 시각뿐이고 판정 · 알림은 호출자가 한다.
하한은 통화마다 하나(KRW · USD)라 통화를 늘리면 하한도 함께 늘린다(`HighValueOrderReviewQueryTest` 가 먼저 깨진다).
operations-service 는 internal `GET /internal/v1/orders/high-value-review-candidates`(`api-design-guide.md` §1-5i)로 읽는다. 입력 오류 400 `ORDER_084`, 조회 불가 503 `ORDER_085`.

**같은 배송지 묶음 원천 (#224)** — `SharedShippingAddressGroupUseCase`는 주문 생성 시각(`orders.created_at`)의 `[fromInclusive, cutoffExclusive)`에 속하고 결제가 확인된 적 있는 주문을
배송지 스냅숏(`order_shipping_address`)의 국가 · 우편번호 · 기본 · 상세 주소 · 도시 · 주/도로 묶어, 서로 다른 회원이 하한(3~100) 이상인 묶음을 대표 주문(가장 작은 주문 아이디) keyset 으로 최대 500건 읽는다.
하한이 3부터인 까닭은 어드민이 가리는 상세 주소를 본인 계정 하나로 맞혀 보지 못하게 하려는 것이다.
범위 규칙은 위 원천들과 같다. 결제 대기 · 만료 · 취소 완료는 넣지 않는다 — 주문 상태를 늘리면 어느 쪽인지 정한다(`SharedShippingAddressGroupQueryContract` 가 먼저 깨진다).
비교는 DB 질의 안에서만 하고 반환은 대표 주문 아이디 · 회원 수 · 마지막 주문 시각뿐이다 — 배송지 · 받는 분 · 회원 아이디를 애플리케이션으로 올리지 않는다. 읽기만 하며 주문을 막거나 상태를 바꾸지 않는다.
operations-service 는 internal `GET /internal/v1/orders/shared-shipping-address-groups`(`api-design-guide.md` §1-5j)로 읽는다. 입력 오류 400 `ORDER_086`, 조회 불가 503 `ORDER_087`.

### 반품 환불 · 복원 엔진 (#17 B2a)

승인된 반품(`APPROVED`)의 환불 → 기록 · 주문 정리 → 재고 복원을 **결제 후 취소와 같은 파이프라인**(`OrderCancellationPipelineProcessor` · `OrderCancellationProcessor` ·
재시도 스케줄러)으로 돌린다. 새 파이프라인 · 2-CAS · 잠금 TX · 503 `ORDER_036` 을 복제하지 않고 유형 분기는 아래 다섯뿐이다. 반품 `APPROVED` 행을 만드는 승인 API 는
B2c-2 라 그 전까지 호출부는 스케줄러뿐이고 실제로 도는 행은 없었다(시험은 도메인 승인으로 만든 시드 행). B2c-2 부터는 승인 API 가 승인 커밋 뒤 같은 요청에서
이 파이프라인을 부르고(`ClaimAdminFacade#approveReturn`), 끊기면 스케줄러가 잇는다.

| 분기 | 취소 | 반품 |
|------|------|------|
| 환불 대기 (`Claim#isAwaitingRefund` · `awaitingRefundStatus`) | `REQUESTED` | `APPROVED` — 승인 전 `REQUESTED` 반품이 파이프라인에 들어오면 아무것도 하지 않는다 |
| 재조회(2-CAS 의 두 번째 · 실패 횟수 세기) | 클레임 아이디(`findClaimById`) — #684 PR-2 부터(전에는 주문의 결정적 키 `findClaim(orderId)`). 부분 취소가 있으면 한 주문에 취소가 여럿이다 | 클레임 아이디(`findClaimById`) — 한 주문에 반품이 여럿이다 |
| 환불 확정 반영(tx2) | `applyCancellationRefunded` — 주문 잠금 → 취소 정리(전량 `CANCELED` · 일부 `PAID`, #684 PR-2 · §1-4) | `applyReturnRefunded` — 아래 |
| 잠금 TX(`recordConfirmedRefundWithLock`)의 잠금 순서 | 클레임 → 주문(기존 그대로) | 주문 → 클레임(`lockOrder`, 잠근 주문을 반영에 넘겨 한 번만 잠근다) |
| 재고 복원 | `StockRestorationPort#restoreCancellation`(사유 `CANCELLATION`) | `restoreReturn`(사유 `RETURN`). `restock=false`(`Claim#requiresRestoration` 아님)면 부르지 않는다 |

- **도메인 전이** — `markRefunded` · `markConfirmedRefund` · `complete` · `failRefund` · `failRestoration` · `retryLater` · `holdUntil` 의 취소 전용 제한을 풀고,
  `REQUESTED` 고정 자리를 유형별 환불 대기 상태로 바꿨다. `hasSameRefundRequest` 는 유형이 같아야 같은 요청이고, `isRefundRejected` 는 유형을 보지 않는다.
  `reopen` · `confirmRefundByAdmin` · `completeByAdmin` 의 반품 확장은 B2b 다(아래 "반품 수습").
- **반품 환불 기록(tx2, `applyReturnRefunded`)** — 주문 FOR UPDATE(NOWAIT, §1-2) → `markConfirmedRefund`(`restock=false` 면 이어서 `complete` — `ck_claim_return_next_attempt`
  가 `REFUNDED` 에 다음 시각을 요구하므로 복원하지 않는 반품은 같은 커밋에서 `COMPLETED` 로 닫는다) → 주문의 클레임 목록에서 이 행을 메모리로 바꿔 넣어
  `ReturnRefundPolicy.outcome` → `Order#settleReturn` → 바뀌었으면 `SERVICE` 이력(사유 `RETURN_REFUNDED`)까지 **한 커밋**이다. 정리 결과는 `RETURNED`(전량 환불) ·
  `DELIVERED`(열린 반품 없이 일부) · 그대로 `RETURN_REQUESTED`(열린 반품 있음, 이력 없음) 셋이다.
- **주문이 `RETURN_REQUESTED` 가 아니면(또는 정리 판정이 불가능하면) fail-closed** — 환불은 이미 나갔으니 클레임을 `RESTORATION_FAILED`(`ORDER_STATUS_UNEXPECTED`)로
  닫고 재고 · 주문은 건드리지 않는다. 잠금 규칙상 도달하지 않는 데이터 이상이라 운영자 조사 몫이고, 수습은 어드민 "주문 정리"다(#695 PR-4, §5 "반품 주문 정리").
- **주문 잠금에서 지면** 기록 트랜잭션이 잠금 예외로 롤백되고 파이프라인이 503 `ORDER_036` 으로 바꾼다 — 클레임은 `APPROVED` + lease 그대로라 스케줄러가 같은
  클레임 아이디 · 같은 본문으로 다시 보내고, payment 는 같은 claimId 의 성공 원장을 보고 PG 없이 200 이다(`payment-guide.md` §8). 실패 횟수로 세지 않는다.
- **환불 기록 연속 실패 경보 (#727)** — `ORDER_036` 을 실패 횟수로 세지 않으므로 결정적 원인(주문 행 없음 등)이면 클레임이 환불 대기 + lease 로 끝없이 재전송된다.
  재시도 스케줄러(`ClaimCancellationRetrySchedulerFacade`, 취소 · 반품 공통)는 한 클레임을 다시 보낸 결과마다 관측 전용 기록 `orders.claim_refund_recording_failure`
  (클레임당 한 행)를 고친다. `ORDER_036` 이면 연속 횟수를 올리고, 성공 · 다른 실패면 행을 지운다. 연속 횟수가 `order.claim-refund-recording-alert.threshold`
  (기본 3, 2~100)에 **닿은 그 한 번** ERROR `claim refund recording keeps failing, operator check needed. claimId=…, type=…, consecutive=…` 를 남긴다(주문 · 고객 · 금액 없음).
  재전송 간격이 1분부터 두 배라 기본 3이면 수 분 이상 이어진 실패만 걸리고, 잠금 경합 한 번은 다음 재전송에서 성공해 지워진다.
  관측은 자기 짧은 트랜잭션(REQUIRES_NEW)이고 실패를 삼키므로 클레임 상태 · 실패 횟수 · lease · 503 계약은 그대로다. 고객 · 운영자 화면에서 부른 재시도는 세지 않는다.
  operations 는 internal 관측(`api-design-guide.md` §1-5b)으로 아직 재시도 중인 기준 이상 클레임 수를 읽어 어드민 알림 센터에 WARNING 을 낸다(#727 PR-B, `anomaly-notifications.md`). 클레임이 다른 경로로
  종결되면(다음 시각 null) 남은 행은 관측에서 빠진다.
- **주문 잠금 없이 바꾸는 반품 전이는 열림 · 정산 분류를 넘지 않는다** — 선점(`holdUntil`, 상태 그대로), 미확정 실패(`APPROVED` → `REFUND_FAILED`, 둘 다 열림),
  복원 기록(`REFUNDED` → `COMPLETED` · `RESTORATION_FAILED`, 모두 정산)은 주문을 잠그지 않는다. 열림 → 정산(또는 그 반대)으로 넘는 전이 — 환불 기록 · 승인 · 거절 ·
  수동 확정 · 종결 — 는 반드시 주문을 먼저 잠근다(§1-2). 새 전이를 더할 때 이 분류를 넘으면 주문 잠금을 붙인다.
- **스케줄러 질의는 유형마다 따로** — `idx_claim_type_next_attempt_at_id`(type, next_attempt_at, id)를 유형별 정렬 범위 스캔으로 `batch-size` 건까지 읽고
  어댑터가 `(next_attempt_at, id)` 순으로 병합해 앞의 `batch-size` 건을 쓴다. 유형을 OR 로 섞은 한 질의는 BitmapOr 뒤 전체 정렬이라 장애 뒤 대기 행이 쌓이면 조기 종료를 잃는다.
- **반품의 `REFUND_FAILED(PAYMENT_016)` 는 환불이 나가지 않은 상태일 수 있다** — 같은 결제에 다른 claimId 의 `PENDING` 원장이 있으면
  payment 는 이 클레임 행을 만들지 않고 016 을 준다(일시적 겹침). 엔진은 이것을 종결 실패로 닫고, B2b 는 이것을 거절이 아니라 **막힘**으로 다룬다(아래 "반품 수습").
- **복원은 주문 상태를 보지 않는다** — `REFUNDED` · `RESTORATION_FAILED` 반품의 복원은 주문이 정리 뒤 `DELIVERED` → `PURCHASE_CONFIRMED` 로 갔어도 진행한다.
  복원 사유는 클레임 유형에서만 나온다 — product 는 같은 claimId 의 사유 · 수량이 다르면 `PRODUCT_029` 다.
- **귀책은 `claim.return_fault` 칸에 저장한다**(#17 B2c, 사용자 결정) — 승인 때 운영자가 고른 귀책(`Fault`)을 승인 기록(`Claim.ReturnApproval#fault`)에 싣고,
  승인 칸과 함께 있거나 함께 없다(`ck_claim_return_fault`). 환불액 계산 근거를 나중에 확인하는 용도이고, 엔진은 여전히 저장된 환불액 · 결제만 보낸다.
- **로그 문구는 그대로다** — 파이프라인 · 스케줄러의 `cancellation …` 로그를 반품도 같이 쓴다(취소 문구를 바꾸지 않으려고). 반품 정리 실패만 `return refunded but …` 다.
  클레임 아이디로 유형을 가린다.
- 시험 — `ClaimTest`(반품 전이 전수), `ReturnRefundPipelineContract`(H2 · PostgreSQL: 승인 전 무동작, 정리 3결과 · `SERVICE` 이력, `restock=false` 복원 미호출,
  같은 주문 반품 둘의 아이디 재조회, 구매 확정 뒤 복원, `ORDER_STATUS_UNEXPECTED`(`restock=false` 포함), 거절 · 미확정 · 실패 횟수, 두 유형 섞인 스케줄러 질의),
  `ReturnRefundPipelinePostgresTest`(주문 잠금 경합 → NOWAIT 으로 2초 안에 503 → 같은 클레임 재전송). 취소 시험은 바꾸지 않았다.
  시험하지 않은 경로: 반품의 잠금 TX(2-CAS 소진 뒤) 경로, 같은 주문 반품 둘의 동시 기록, 미확정 상한 도달 — 잠금 TX 는 취소와 같은 코드에 잠금 순서만 다르다.

### 반품 수습 (#17 B2b)

결제 후 취소의 운영자 수습(다시 시도 A2b · 수동 환불 확정 · 복원 생략 종결 A3)을 **승인된 반품**에도 연다. API · 권한(다시 시도 `ORDER_MANAGE`, 확정 · 종결
`SETTLEMENT_MANAGE`) · 오류 코드 · 화면 버전 대조는 취소와 같다(`api-design-guide.md` 클레임 어드민 절). 유형마다 다른 점만 적는다.

| 수습 | 취소 | 반품 |
|------|------|------|
| 다시 시도 — 환불 실패 | `REFUND_UNCONFIRMED` · **`PAYMENT_016`(막힘, #684 PR-4a)** → `REQUESTED` | `REFUND_UNCONFIRMED` · **`PAYMENT_016`(막힘)** → `APPROVED` |
| 다시 시도 — 복원 실패 | `RESTORATION_FAILED` → `REFUNDED` | 같다 |
| 결제 취소 키 기한 기준 | 접수 시각 + 14일 | 승인 시각 + 14일(`Claim#refundDeadlineBase`) |
| 수동 환불 확정 후보 | 결제사 거절은 늘, 미확인 · **막힘(016, #684 PR-4a)** 은 기한이 닫힌 뒤 | 같다 + **막힘(016)도 기한이 닫힌 뒤에만** |
| 취소 거절(#17 A4) 후보 | 결제사 거절만 — 미확인 · 막힘(016)은 아니다 | 없다 |
| 수동 확정 때 주문 | `CANCEL_REQUESTED`(→ 취소 정리 — 전량 취소 완료 · 일부 결제 완료 복귀) · `CANCELED` — **주문 FOR UPDATE NOWAIT 먼저**(#684 PR-2), 같은 커밋에서 취소 정리 + `ADMIN` 이력 | `RETURN_REQUESTED` 만 — **주문 FOR UPDATE NOWAIT 먼저**, 같은 커밋에서 반품 정리 + `ADMIN` 이력 |
| 복원 생략 종결 때 주문 | 주문 전 항목 · 전 수량 취소는 `CANCELED` 여야 한다. 일부 수량 취소(#684)는 보지 않는다 | 보지 않는다(정산 → 정산 전이, 주문 잠금 없음) |

- **막힘(`Claim#isRefundWaiting`, 처리 상황 `REFUND_WAITING`) — 첫 완료 기준** — 반품의 `REFUND_FAILED(PAYMENT_016)` 는 같은 결제의 다른 환불이 처리 중이라
  이 반품의 결제 취소가 만들어지지 않았을 수 있다. order 는 payment 원장을 읽지 못해 겹침과 이 클레임 자체의 거절을 가르지 못하므로 **돈이 나가지 않았다고 보고**
  다시 시도를 정본 경로로 둔다 — 같은 claimId 로 다시 보내므로 겹침이 풀렸으면 환불되고, 진짜 거절이면 다시 016 이라 무해하다. 수동 환불 확정은 결과 미확인과 같이
  다시 시도가 기한으로 닫힌 뒤에만 열린다 — 그 전에 확정하면 주문이 정리되고 재고가 돌아가는데 고객 환불이 빠질 수 있다. **취소 클레임의 016 도 같다**(#684 PR-4a,
  PR-4 머지 조건 ① · 결정 2026-11-29) — 부분 취소로 한 결제에 취소 클레임이 여럿이라 "한 주문에 결제 후 취소는 하나라 겹침이 없다"는 전제가 깨졌다. 거절로 두면 기한 안에
  수동 확정만 열려 환불 없이 취소 완료가 될 수 있고, 취소 거절(A4) 후보에서도 빠진다(§1-4 "접수").
- **반품 수동 환불 확정** — 열림 → 정산 전이라 주문을 먼저 잠근다(§1-2). 대표가 확정하면 `confirmRefundByAdmin`(재고로 되돌리지 않는 반품은 이어서 `complete`) →
  `ReturnRefundPolicy.outcome` → `Order#settleReturn` → 바뀌었으면 `ADMIN` 이력(운영자 사유)까지 한 커밋이다(자동 반영과 같은 정리, 이력만 다르다). 정리 판정이 불가능하면
  자동 반영처럼 fail-closed 로 저장하지 않고 409 `ORDER_041` 로 거절한다(운영자 앞이라). 주문 잠금에서 지면 409 `ORDER_037` 이다. 커밋 뒤 Facade 가 트랜잭션 밖에서 복원을 잇는다.
  확정 전에 취소와 같이 payment 에 외부 확인 환불을 먼저 기록한다(#693, §5 "수동 환불 확정") — 확정된 반품의 payment 원장 행이 외부 확인 환불로 정리되므로 같은 결제의
  다음 반품을 016 막힘으로 남기지 않는다.
- **반품 복원 생략 종결** — 확정 복원 실패 코드(`PRODUCT_027/028/029/003` · `RESTORATION_DATA_INVALID`)만 받는다. 주문 상태를 보지 않는다 — 반품 복원이 주문 상태와 무관하기 때문이다.
- **수습 대상이 아닌 것** — 승인 전(`REQUESTED`) · 거절(`REJECTED`) 반품, 반품의 `ORDER_STATUS_UNEXPECTED`(환불은 됐는데 주문 정리 불가 — 취소의 #695 와 같은 계열)는
  다시 시도 · 확정 · 종결 모두 받지 않는다. 반품의 `ORDER_STATUS_UNEXPECTED` 수습은 어드민 "주문 정리"다(#695 PR-4, §5 "반품 주문 정리").
- 시험 — `ClaimTest`(반품 수습 전이), `ClaimAdminRecoveryPolicyTest`(막힘 · 거절 · 주문 상태 · 종결), `ClaimRecoverySituationTest`(`REFUND_WAITING`),
  `ReturnRefundPipelineContract`(H2 · PostgreSQL: 거절 확정 → 반품 완료 + `ADMIN` 이력, `restock=false` 확정 → 완료 · 열린 반품이면 주문 그대로, 막힘은 확정 409 → 다시 시도 → 환불,
  주문이 반품 요청이 아니면 409, 구매 확정 주문의 복원 종결). 바꾼 기존 단언 4곳(`ClaimTest` 2 · `ClaimRecoverySituationTest` 1 · `ClaimAdminRecoveryPolicyTest` 1)은 모두 "반품은 아직 수습 대상이 아니다" · "반품의 016 은 거절"이었다.

### 반품 결정 준비 · 결정 미리보기 (#17 B2c-1)

승인 · 거절 API(B2c-2) 앞의 도메인 · 저장 준비와 어드민 상세의 미리보기다. 반품 `APPROVED` · `REJECTED` 행을 만드는 호출부는 B2c-2(아래)다.

- **결정 대기** — `Claim#isAwaitingReturnDecision()` = 반품 ∧ `REQUESTED`. 미리보기와 승인 · 거절 전이가 이 자리에서만 출발한다.
- **거절** — `Claim#rejectReturn(Decision)` 은 거절 사유 · 결정자 · 시각을 결정 칸에 싣는다. 직전 실패 코드가 있는 결정은 `IllegalArgumentException` 이다
  (`ck_claim_admin_decision` 이 B1 DDL 로 이미 "거절 + 직전 실패 코드 없음" 만 받는다 — 거절에는 DDL 이 없다). 주문 정리(`Order#settleReturn`)는 B2c-2 호출부가 같은 커밋에서 한다.
- **승인 귀책 저장** — `ReturnRefundPolicy#refund(…, fault)` 가 계산에 쓴 귀책을 결과 `Refund#fault` 에 싣고(`withDeduction` 도 보존), `Claim#approveReturn` 이 그 귀책을 `ReturnApproval#fault` → `claim.return_fault`(nullable `varchar(16)`, 값 check `CUSTOMER` · `SELLER`)로 저장한다.
  `ck_claim_return_fault` = `(approved_at is null) = (return_fault is null)` — 승인 칸이 승인 이후 반품에만 있으므로 귀책도 그렇다. 귀책을 따로 넘기지 않으므로 저장된 귀책과 환불액이 갈라지지 않는다.
  운영 DDL 은 `deploy-guide.md` 의 반품 결정 준비 절이다.
- **미리보기(`ClaimReturnDecisionProcessor#preview`, 읽기 전용 · 잠금 없음)** — 판정 순서는 승인 API 의 409 와 같다: 반품 접수가 아님(읽은 클레임 목록에서 그 사이 승인 · 거절된 경우 포함,
  error 로그 없음) · 주문 없음 · 주문이 `RETURN_REQUESTED` 가 아님(둘 다 error 로그) → `NOT_DECIDABLE`, 같은 주문의 다른 반품이 `isReturnRefundInFlight` → `RETURN_IN_FLIGHT`,
  결제 완료 기록 없음 · 결제 금액 ≠ 주문 총액(고객 취소와 같은 대조) · 산식 예외 → `NOT_CALCULABLE`(error 로그, 금액 제외). 주문 없음은 B2c-1 에서 `NOT_CALCULABLE` 이었으나
  거절도 주문을 정리할 수 없어 B2c-2 에서 `NOT_DECIDABLE` 로 옮겼다. 승인 가능하면 귀책별 정책 금액(`Settled#of` → `ReturnRefundPolicy#refund`, 차감 전)을 낸다 — 음수일 수 있어 `Money` 가 아니다.
  승인 가능(`approvable`)과 거절 가능(`rejectable`)을 나눈다 — 거절은 반품 접수 + 주문 반품 요청만 보므로 `NOT_DECIDABLE` 만 거절을 막는다.
  어드민 상세(`ClaimAdminProcessor#getDetail`)는 결정 대기 반품에만 붙이고, 그때만 주문(주문이 반품 요청이면 클레임 목록 · 결제 기록까지)을 더 읽는다.
- 시험 — `ClaimTest`(거절 결정 · 직전 실패 코드 거부 · 결정 대기 판정 · 승인 귀책), `ClaimReturnDecisionProcessorTest`(가능 · 고객 귀책 음수 금액 · 그 사이 결정됨 · 정산 반영 · 진행 중 반품 · 결제 없음 · 금액 불일치 ·
  산식 예외 · 주문 상태 · 비대기), `ClaimAdminQueryContract`(H2 · PostgreSQL: 미리보기 JSON · 고정 쿼리 수 · 저장된 귀책 노출), `OrderReturnPersistenceContract`(귀책 · 거절 결정
  저장 · 복원, 승인 뒤 전이에서 귀책 유지, `ck_claim_return_fault`), `ReturnRefundPolicyTest`(결과의 귀책 · 차감 뒤 보존), `ClaimCancellationSchemaUpgradePostgresTest`(B2c ALTER 뒤 스냅숏 일치 · B2b 앱 모양 쓰기 · 귀책 check).

### 반품 승인 · 거절 API (#17 B2c-2)

`POST /api/v1/admin/claims/{claimId}/return-approval` · `/return-rejection`(권한 `ORDER_MANAGE`, 감사 `CLAIM_RETURN_APPROVE` · `CLAIM_RETURN_REJECT`).
요청 · 응답 · 오류 코드는 `api-design-guide.md` 클레임 어드민 절이다. 둘 다 `ClaimReturnDecisionProcessor` 의 짧은 트랜잭션(5초)이고 Facade 는 트랜잭션을 걸지 않는다.

- **판정은 미리보기와 한 메서드다** — `decidable`(주문 없음 · 주문이 반품 요청이 아님 · 읽은 목록에서 대상이 결정 대기가 아님) → `assessApproval`(진행 중 반품 · 결제 대조 ·
  `Settled#of`) → `calculate`(`ReturnRefundPolicy#refund`)를 미리보기와 승인이 같이 부른다. 막는 이유 → 오류 코드는 `NOT_DECIDABLE` 409 `ORDER_042` ·
  `RETURN_IN_FLIGHT` 409 `ORDER_043` · `NOT_CALCULABLE` 409 `ORDER_045` 로 1:1 이다. 다른 점은 주문을 읽는 방식(미리보기 `findById`, 결정 `findByIdForUpdate` NOWAIT)과
  주문 상태 이상의 로그 수준(잠금 아래 결정은 데이터 이상이라 error, 잠그지 않은 미리보기는 그 사이 거절 · 정리가 끼는 경쟁으로도 보여 warn)이다.
- **미리보기의 게이트** — 데이터 판정이 모두 통과해도 재시도 스케줄러가 꺼져 있으면(`paidCancellationOpen()` false, 운영 기본값) 미리보기는 `REFUND_NOT_OPEN` 이다 —
  `approvable` false · `rejectable` true, 귀책별 금액은 표시용으로 그대로 싣는다. 승인의 503 `ORDER_040`(①)과 짝이고, 다시 시도 · 수동 확정 플래그
  (`ClaimAdminRecoveryProcessor#isRetryable` · `#isRefundConfirmable`)와 같은 방식이다. 데이터 이유(042 · 043 · 045)가 있으면 그쪽을 먼저 보인다.
- **같은 클레임의 동시 결정은 037 로 막힌다** — 승인 · 거절은 버전 대조로 대상 클레임을 먼저 읽어 영속성 컨텍스트에 올리므로, 주문 잠금 뒤 `findAllByOrderId` 가
  돌려주는 대상도 그 (먼저 읽은) 상태다. 그래서 다른 결정이 그 사이 커밋했으면 "목록의 대상이 결정 대기가 아님(042)"이 아니라 저장의 `@Version` 대조에서
  409 `ORDER_037` 이다 — 두 번째 결정은 저장되지 않는다. 목록의 대상 재확인은 잠그지 않는 미리보기에서만 실제로 걸린다.
- **승인 순서** — ① 재시도 스케줄러 꺼짐 503 `ORDER_040`(다시 시도 · 수동 확정과 같은 게이트 — 승인 뒤 미확정 환불을 따라갈 쪽이 있어야 한다) ② 클레임 없음 404 `ORDER_032` ·
  `expectedVersion` 불일치 409 `ORDER_037` ③ 결정 대기 반품이 아님 → 주문을 잠그지 않고 `ORDER_042` ④ **주문 NOWAIT 잠금**(지면 `ORDER_037`) ⑤ 판정(위)
  ⑥ 귀책 = 요청 ?? `Fault#defaultOf` → 정책 금액, 산식 거부 `ORDER_045` ⑦ `Refund#withDeduction` — 차감액 통화 ≠ 주문 통화면 그 예외를 `ORDER_046` 으로
  ⑧ `Refund#isPayable` false(정책 금액 ≤ 차감액, 환불액 0 이하) `ORDER_044` — 도메인 판정이 빼지 않고 비교해 음수 정책 금액 − 큰 차감액의 넘침이 없다 ⑨ 환불액(정책 − 차감) · 통화 ≠ 화면의 `expectedRefundAmount` `ORDER_046` ⑩ `Claim#approveReturn`(결제 아이디는
  `order_payment` 결제 완료 기록, `now + lease`) → 저장(낙관락 실패 `ORDER_037`). payment-service 는 부르지 않는다. 주문 상태는 바꾸지 않는다(반품 요청에 머문다).
  ⑩ 의 도메인 예외 → `ORDER_045` 분기는 지금 도달하지 않는 방어선이다(③ · ④ · ⑥ · ⑧ 과 산식 "총액 = 상품 합계 + 배송비" · lease 설정 검증이 먼저 막는다, 이유는 코드 주석).
- **승인 커밋 뒤(Facade)** — 성공 감사를 바로 남기고, 승인한 클레임으로 파이프라인(`OrderCancellationPipelineProcessor#progress`)을 잇는다 — 다시 시도 · 수동 확정과 같다.
  확정 환불 미기록 503 `ORDER_036` 만 전달하고, 그 밖의 예외는 미확정 한 번으로 센 뒤(`recordAttemptFailure`) 현재 상세 200 이다(클레임은 `APPROVED` + lease → 스케줄러).
- **거절 순서** — ②③④ 같음(게이트 없음 — 원격 단계가 없다) → 주문 없음 · 반품 요청 아님 · 목록에서 대상이 결정 대기 아님 `ORDER_042` → `rejectReturn(Decision(사유, 관리자,
  now, null))` → 목록의 대상을 바꿔 `ReturnRefundPolicy#outcome`(거부 → `ORDER_042` + error 로그, 저장 없음) → 클레임 저장 → `Order#settleReturn` → 바뀌었으면
  `ADMIN` 이력(사유) → 낙관락 실패 `ORDER_037`. 진행 중 다른 반품 · 결제 기록은 보지 않는다 — 다른 반품이 열려 있으면 주문은 반품 요청에 머물고, 열린 반품이 없으면
  배송 완료(정산한 반품이 전량이면 반품 완료)다.
- **로그** — 승인 · 거절 WARN 은 아이디 · 귀책 · 재고 되돌림 · 주문 상태만 남긴다(금액 · 사유 없음). 데이터 이상 ERROR 는 미리보기와 같은 문구다.
- 시험 — `ClaimReturnDecisionProcessorTest`(오류 코드별 · 미리보기와 승인 금액 일치 · 잠금 경합 · 넘침 · 거절 정리), `ClaimAdminFacadeTest`(커밋 직후 감사 · 036 전달 · 그 밖 미확정 기록),
  `ClaimAdminControllerTest`(권한 · 본문 검증 171~173), `OrderAdminAuthorizationMappingTest`, `ClaimAdminDecisionWebIntegrationTest`(실제 체인: 승인 → 환불 · 복원 → 주문 배송 완료,
  금액 불일치 046, 거절 → `ADMIN` 이력, 재전송 037), `ClaimReturnDecisionContract`(H2 · PostgreSQL: 승인 칸 저장 · 주문 그대로, 낡은 버전 · 이미 결정 · 진행 중 반품,
  거절 결정 칸 · 주문 정리 · 이력, 결제 기록 없음), `ClaimReturnDecisionPostgresTest`(주문 잠금 경합 → 2초 안에 037 → 풀린 뒤 같은 화면으로 성공).

### 결제 후 취소 거절 (#17 A4)

결제사가 환불을 종결 거절해 멈춘 결제 후 취소(`REFUND_FAILED`)를 대표가 끝내고, 주문을 취소 요청 전 상태로 되돌려 다시 출고하게 한다. 설계 정본은 #17 댓글
"A4 결제 후 취소 거절 — 설계 확정 · 결정 (2026-11-28)" 이다. PR-1 은 도메인 전이(`Claim#rejectCancellation` · `Order#rejectCancellation`) · 자격 정책
(`ClaimAdminRecoveryPolicy`) · payment 무환불 판정 포트(`PaymentCancelPort#confirmNoRefund`), PR-2 는 어드민 API · 오류 코드 · 고객 재취소 차단, PR-3 은 고객
`cancelable` 반영(거절된 주문은 false)이다. DDL 은 없다 — 취소 + `REJECTED` + 결정의 직전 실패 코드는 기존 check 제약(`ck_claim_admin_decision` 등)이 이미 받는다.

`POST /api/v1/admin/claims/{claimId}/cancellation-rejection` `{expectedVersion, reason}` — 권한 `SETTLEMENT_MANAGE`(대표만, `security-guide.md` §3-1), 감사
`CLAIM_CANCELLATION_REJECT`, 응답은 다시 읽은 상세 200 이다(`api-design-guide.md` §2-16). 반품 거절(`return-rejection`, `ORDER_MANAGE`)과 권한이 달라 경로를 나눈다.

**거절 조건** — 모두 만족해야 한다. R1 · R2 는 상세의 `recovery.cancellationRejectable` 과 같은 판정이다(상세는 payment 를 부르지 않는다).

| 조건 | 내용 | 판정 |
|------|------|------|
| R1 | 저장된 취소 클레임이 `REFUND_FAILED` 이고 실패 코드가 결과 미확인(`REFUND_UNCONFIRMED`)이 아니다 — 결제사 종결 거절 또는 막힘(`PAYMENT_016`, #684 PR-4a) | `ClaimAdminRecoveryPolicy#isCancellationRejectionCandidate` |
| R2 | 다음 시도 시각이 없다(자동 처리가 쥐고 있지 않다) | 같다 |
| R3 | 화면 버전(`expectedVersion`)이 지금 저장된 클레임 버전과 같다 | Processor(tx1 · tx2 모두) |
| R4 | 같은 저장 주문이 `CANCEL_REQUESTED` 다 | `requireCancellationRejection` |
| R5 | 같은 주문에 이 클레임 밖의 열린 취소(환불 대기 · 환불 실패)가 없다 | 같다 |
| R6 | 주문 상태 이력의 최신 행(`findHistories` 아이디 오름차순의 마지막)이 결제 완료 · 제작 중 · 상품 준비중 → 취소 요청이다 — 되돌릴 상태가 이 행의 이전 상태다 | 같다 |
| R7 | 주문의 결제 완료 기록(`order_payment` PAID)의 결제 아이디가 클레임의 결제 아이디와 같다 | 같다 |
| R8 | payment 무환불 판정(void)의 `outcome` 이 `NO_REFUND_CONFIRMED`(payment 가 봉인)다 — 결제사 거절 코드(016 · 017 · 019)는 무환불 증거가 아니다 | `ClaimCancellationVoidProcessor` |

**순서** — Facade(`ClaimAdminFacade#rejectCancellation`)는 트랜잭션을 걸지 않는다. void 는 PG 잔액 조회를 기다리는 원격 호출이라 DB 커넥션 · 주문 잠금을 쥔 채 부르지 않는다.

1. **tx1 자격 확인**(`ClaimCancellationRejectionProcessor#prepare`, 읽기 전용 · 잠금 없음) — 클레임 없음 404 `ORDER_032` → 버전 불일치 409 `ORDER_037` → R1 · R2 →
   주문(없으면 데이터 이상 error) R4 → 같은 주문 클레임 목록 R5 → 결제 완료 기록(없으면 데이터 이상 error) R7 → 이력 최신 행 R6. 자격 미달은 모두 409 `ORDER_041` 이다.
   클레임만으로 후보가 아니면 주문을 읽지 않고, 주문이 취소 요청이 아니면 클레임 목록 · 결제 기록 · 이력을 읽지 않는다. R5 · R6 · R7 은 읽은 값을 정책에 한 번에 넘긴다.
   **이 단계를 통과한 뒤에만 void 를 부른다** — 결과 미확인 클레임에 void 를 부르면 payment 가 봉인해 다시 시도 경로(같은 claimId 의 결제 취소)가 막힌다.
2. **void 1회**(`ClaimCancellationVoidProcessor`, `Propagation.NEVER`) — 본문은 클레임에 저장된 결제 · 주문 · 클레임 아이디 · 환불액이다. 분기는 `outcome` 만 보고 사유 코드는
   로그 전용이다 — **예외는 어댑터가 사유를 `outcome` 으로 옮기는 둘뿐이다**: `PG_UNAVAILABLE` → `UNAVAILABLE`, `PG_CHECK_UNSUPPORTED` → `UNVERIFIABLE`(#795, 결제사 조회로
   무환불을 확인할 수 없는 결제라 '환불 없음' 수동 확정으로 안내한다). application 은 사유 문자열을 읽지 않는다. `NO_REFUND_CONFIRMED` 가 아니면 tx2 를 부르지 않는다.
   이 포트를 부르는 main 클래스는 이 Processor 하나다(`OrderServiceArchitectureTest` ArchUnit).
   포트 결과에 `sealed` 가 없어 "미확인인데 봉인" 은 order 가 따로 로그로 가르지 않는다(#693 대상, `payment-guide.md` §8-1 "실패 · 수습").
3. **tx2 거절 기록**(`ClaimCancellationRejectionProcessor#reject`, 5초) — 클레임을 다시 읽어 버전 · R1 · R2 를 다시 본다(tx1 결과에 기대지 않는다) → **주문 NOWAIT 잠금**
   (`findByIdForUpdate`, 지면 409 `ORDER_037`) → R4~R7 재판정(정본) → `Claim#rejectCancellation(Decision(사유, 관리자, now, 직전 실패 코드))` 저장(낙관락 037) →
   `Order#rejectCancellation(정책 반환값)` + `OrderStatusHistory.changedByAdmin(…, 관리자, 사유)` 저장(낙관락 037). 한 트랜잭션이라 주문 저장이 지면 클레임 거절도 롤백된다.
   잠금 순서 · 방식은 반품 결정과 같다(§1-2). Processor 는 정책이 돌려준 상태만 주문 복귀에 넘긴다. tx2 가 실패하면 Facade 가 warn(결제 · 클레임 아이디,
   "무환불 봉인됨 · 거절 미기록")을 남기고 예외를 그대로 낸다 — 상세를 다시 읽어 다시 거절하면 payment 가 같은 판정을 다시 주어 끝난다. 그 사이 다른 대표가
   환불 완료로 확정했다면(다시 읽어도 041) 결제 관리 화면과 대조한다(payment 는 `VOIDED` 이거나, 그 확정이 PG 증거로 외부 확인 환불을 기록했으면 `EXTERNAL_PG_REFUNDED` —
   아래 "한계").
4. 감사 한 줄(성공 · 실패) → 상세 재조회 200.

거절은 재고 복원 · 환불을 하지 않는다 — 거절 Processor 는 재고 복원 포트를 주입받지 않고 결제 취소(`PaymentCancelPort#cancel`)도 부르지 않는다. 거절된 취소는
취소 수량 합(`Claim#reservesCancellationQuantity`)에서 빠지고, 재시도 스케줄러는 다음 시각이 없어 집지 않는다. 다시 시도는 409 `ORDER_038`, 수동 환불 확정 · 다시 거절은
409 `ORDER_041` 이다(주문이 취소 요청이 아니고 클레임이 후보가 아니다). 재시도 스케줄러 게이트(`ORDER_040`)는 걸지 않는다 — 이어지는 자동 단계가 없다.

**실패 표**

| 경우 | 응답 | 클레임 · 주문 |
|------|------|---------------|
| 없는 클레임 | 404 `ORDER_032` | 그대로 |
| 버전 불일치(같은 화면 재전송 포함) · 주문 잠금 경합 · 저장 낙관락 | 409 `ORDER_037` | 그대로(tx2 롤백) |
| R1 · R2 · R4~R7 미달(결과 미확인 · 자동 처리 중 · 주문 상태 · 다른 열린 취소 · 이력 · 결제 기록) | 409 `ORDER_041` — void 를 부르지 않는다 | 그대로 |
| void `REFUNDED` — order 는 환불 실패, payment 는 환불 확정(이미 갈라진 상태, warn) | 409 `ORDER_052` — 결제 관리 화면에서 확인 뒤 환불 완료로 확정 | 그대로 |
| void `UNCONFIRMED` | 409 `ORDER_053` — 잠시 뒤 다시, 계속되면 결제 관리 화면 확인 | 그대로 |
| void `UNVERIFIABLE`(결제사 조회로 확인할 수 없는 결제 — 가상계좌 · USD · 결제키 없음, `PG_CHECK_UNSUPPORTED`) | '환불 없음' 수동 확정이 켜져 있으면 409 `ORDER_078` — 수동 확정 안내(아래), 꺼져 있으면 409 `ORDER_053` | 그대로 |
| void `UNAVAILABLE` · 호출 예외(서비스 토큰 등) | 503 `ORDER_054` — 잠시 뒤 다시 | 그대로 |
| 본문 검증 | 400 `ORDER_169` · `170` · `148` · `151`, claimId `ORDER_166` | 그대로 |

**고객 재취소 차단 (055)** — `OrderCancellationProcessor#request` 는 주문 잠금 · 상태 판정 뒤, 게이트(503 `ORDER_035`) · 결제 대조 앞에서 이 주문의 취소 클레임
(결정적 전체 취소 키)이 거절된 취소(`Claim#blocksCustomerCancellation`)면 409 `ORDER_055` 를 낸다. 전에는 같은 결정적 키의 INSERT 가 충돌해 409 `ORDER_025`(동시 변경)가
영구히 나왔다. 고객에게는 클레임 상태 "거절"만 보이고 사유는 보이지 않으며 알림은 없다.

**고객 `cancelable` (PR-3)** — 같은 판정 `Claim#blocksCustomerCancellation` 으로 고객 주문 상세 · 내역의 `cancelable` 이 false 다(§1-1). 그래서 취소 버튼이 나오지 않고,
버튼을 누를 수 있는 낡은 화면에서만 055 를 만난다. 상태 판정이 true 인 결제 후 주문만 묻는다 — 상세는 그 주문 하나, 내역은 그런 주문 아이디를 모아
`findOrderIdsBlockingCustomerCancellation` 한 질의로 묻는다(상세 · 내역이 같은 질의라 값이 갈리지 않는다, 항목은 읽지 않는다) —
`order_id in (…) and request_key in (주문별 결정적 키) and type = CANCELLATION and status = REJECTED` 로
`uk_claim_order_id_request_key`(order_id, request_key) 두 열을 Index Cond 로 타고(PostgreSQL 17 배열 SAOP 기준), 주문 아이디 × 키 교차로 걸린 남의 키는 어댑터가 같은 도메인 판정으로 거른다(결정적 키는 MD5 이름 기반 UUID 라
질의로 옮기지 않는다). 고객 멱등 키로 접수한 부분 취소의 거절은 055 · `cancelable` 어느 쪽도 막지 않는다.

**늦은 환불 성공** — 거절된 취소에 환불 성공이 도착하면(봉인 뒤라 오면 안 된다 — 거절 전에 이미 나가 있던 결제 취소 응답 등) 확정 환불 기록 경로
(`OrderCancellationProcessor#applyRefunded`)가 고정 코드 `CANCELLATION_REFUND_AFTER_REJECTION` 으로 error 로그(클레임 · 주문 · 결제 아이디)를 남기고 기록하지 않는다
(전이 예외 → 파이프라인 503 `ORDER_036`). 운영자는 그 코드로 찾아 결제 관리 화면과 대조한다.

**한계** — 대조할 수 없는 결제(가상계좌 · USD · 결제키 없음)는 void 가 늘 `UNVERIFIABLE`(`PG_CHECK_UNSUPPORTED`)라 일반 거절로 닫을 수 없고, 근거 없는 수동 환불 확정도 같은
이유로 늘 409 `ORDER_062`(대조 불가)이다(#693). 대표가 결제사 화면에서 확인한 "환불 없음" 출구는 #795 수동 확정(아래), 결제사 밖 "환불함" 출구는 근거를 붙인 수동 환불
확정(#879, 위 "대조 불가 결제의 근거")이다 — 켜기 전에는 운영 개방 게이트에서 막는다(`deploy-guide.md` 게이트 ⑧).
같은 클레임에 수동 환불 확정과 거절이 겹치면 대개 payment 에서 먼저 갈린다 — 확정이 먼저 기록되면 void 가 `REFUNDED`(052), 거절이 먼저 봉인되면 PG 밖 환불 기록은 봉인(062)이다.
다만 봉인된 클레임도 PG 증거(결제사 관리자 화면 환불)로는 기록되므로, 두 요청이 모두 payment 를 지난 뒤 order 의 클레임 · 주문 잠금 · `@Version` 에서 거절이 이기면 payment 에는
외부 확인 환불, order 는 `REJECTED` 로 갈라진다(확정 쪽은 041 · 037) — 대사 경로는 `payment-guide.md` §8 "order 의 수동 환불 확정과 결제 장부"다. 클레임의 마지막 결정 칸과 누적 결정 이력(`orders.claim_decision`, #694)을 함께 확인한다.

시험 — `ClaimCancellationRejectionProcessorTest`(판정 순서 · 읽기 범위, 이력 불일치 · 다른 열린 취소 · 결제 기록 불일치 041, 잠금 · 낙관락 037, 정책 반환값 전달, 복원 · 결제 취소
포트 미주입), `ClaimCancellationVoidProcessorTest`(outcome 다섯 가지 · `UNVERIFIABLE` 은 플래그에 따라 078 · 053, 포트 예외 매핑, `NEVER`),
`OrderServiceArchitectureTest`(무환불 판정 유일 호출), `ClaimAdminFacadeTest`(자격 실패면 void 무호출, 확정이 아니면
tx2 무호출, 감사 성공 · 실패, 복원 · 결제 취소 무호출), `ClaimAdminControllerTest`(ADMIN · OWNER 200, MANAGER · STAFF · 고객 403, 무토큰 401, 본문 400),
`OrderAdminAuthorizationMappingTest`, `ClaimAdminDecisionWebIntegrationTest`(PAID · PREPARING · MAKING 복귀 · ADMIN 이력, void 052 · 053 · 054 불변, 결과 미확인 041 + void 무호출,
주문 저장 낙관락 → 클레임 롤백, 재전송 037, 거절 뒤 038 · 041, MANAGER 403), `OrderCancellationWebIntegrationTest`(어드민 거절 뒤 고객 재취소 055 · 사유 비노출 · 상세 · 내역 `cancelable=false`),
`OrderHistoryProcessorTest`(PR-3: 상태 false · 결제 대기면 클레임 무조회, 거절이면 false, 내역은 후보만 한 번 묻기), `ClaimTest`(`blocksCustomerCancellation`),
`ClaimCancellationPersistenceContract`(H2 · PostgreSQL: 거절된 전체 취소만 잡히고 고객 키 부분 취소 거절 · 열린 취소 · 반품 거절 · 남의 키는 빠짐),
`OrderCancellationProcessorTest`(055 가 게이트 앞 · 상태 판정 뒤, 늦은 환불 성공 미기록), `ClaimCancellationRejectionContract`(H2 · PostgreSQL: 거절 행 check 제약 통과 ·
취소 수량 제외 · 재전송 037 · 재거절 041 · 고객 재취소 055), `ClaimCancellationRejectionPostgresTest`(주문 잠금 경합 → 2초 안에 037 → 풀린 뒤 성공).

#### '환불 없음' 수동 확정 (#795)

결제사 조회로 무환불을 확인할 수 없는 결제(일반 거절이 `ORDER_078` · `053`)의 `REFUND_FAILED` 취소를, 대표가 결제사 관리자 화면에서 이 취소의 환불이 없었음을 확인하고
거절로 닫는다. payment 가 그 확인을 근거로 되돌릴 수 없게 봉인한다(`manual-no-refund-seal.md`). 설계 정본은 #795 설계(권장안 A, 결정 D1~D15)다. DDL 은 없다 —
결정 이력 종류는 일반 취소 거절과 같은 `CANCELLATION_REJECTION` 이라 기존 check 제약을 그대로 통과한다(D11, 수동과 자동은 payment 근거 행 · 감사 행위로 가른다).

`POST /api/v1/admin/claims/{claimId}/no-refund-confirmation` `{expectedVersion, reason, evidenceSource: "PG_CONSOLE", irreversibleAcknowledged: true}` — 권한
`SETTLEMENT_MANAGE`(대표만), 감사 `CLAIM_NO_REFUND_CONFIRM`, 응답은 다시 읽은 상세 200 이다. 기능 플래그 `order.claim.manual-no-refund.enabled`(기본 false,
`ClaimManualNoRefundProperties`)가 꺼져 있으면 503 `ORDER_081` 이고 payment 를 부르지 않는다. 실행자는 JWT 의 관리자 아이디만 쓰고 본문 칸이 없다.

- **메모는 한 칸이다** — `reason` 이 payment 근거 메모이자 클레임 결정 사유 · 주문 이력 사유다. **다듬지 않고(trim · 정규화 없이) 그대로 보낸다** — payment 가 같은
  클레임의 재호출을 최초 근거(행위자 · 출처 · 메모)와 정확히 대조하기 때문이다. 검증은 payment `ManualNoRefundEvidence` 와 같은 패턴 문자열 · 같은 200자다(일치는
  `ClaimAdminControllerTest` 가 payment 소스와 대조해 고정한다). 메모 원문은 로그 · 감사에 남기지 않는다(요청 DTO · 명령 `toString` 에서도 뺀다).
- **순서** — 일반 거절(A4)과 같은 3단계이고 Facade(`ClaimAdminFacade#confirmNoRefundManually`)는 트랜잭션을 걸지 않는다.
  1. 플래그 확인(꺼지면 081) → **tx1** `ClaimCancellationRejectionProcessor#prepare`(R1~R7, 재사용).
  2. **수동 봉인 1회**(`ClaimManualNoRefundProcessor#confirm`, `Propagation.NEVER`) — `PaymentCancelPort#confirmNoRefundManually(결제, 주문, 클레임, 접수 금액, 실행자,
     PG_CONSOLE, 메모)`. 이 포트를 부르는 main 클래스는 이 Processor 하나이고, 이 Processor 를 쓰는 클래스는 `ClaimAdminFacade` 하나다(`OrderServiceArchitectureTest`).
     확정은 payment 가 `NO_REFUND_CONFIRMED` · `sealed=true` · 이유 `MANUAL_CONFIRMATION` 으로 답했을 때뿐이다(어댑터 분류, `manual-no-refund-seal.md` "order 연결 계약").
  3. **tx2** — 일반 거절과 같은 `ClaimCancellationRejectionProcessor#reject`(R1~R7 재판정 · 주문 NOWAIT 잠금 · 결정 이력 · ADMIN 이력). 실패하면 Facade 가 같은 warn
     ("무환불 봉인됨 · 거절 미기록", 아이디만)을 남기고 예외를 그대로 낸다.
  4. 감사 한 줄 — SUCCESS 는 tx2 커밋 뒤에만, 플래그 꺼짐을 포함한 업무 실패는 FAILURE(본문 검증 400 은 감사 없음) → 상세 재조회 200.

**실패 표**

| 경우 | 응답 | 남는 상태 · 수습 |
|------|------|------------------|
| 플래그 꺼짐 | 503 `ORDER_081` | 변화 없음, payment 미호출 — 플래그를 켠다. **끄기 · 롤백 전에** 봉인 뒤 거절 미기록 클레임(SUCCESS 없는 `CLAIM_NO_REFUND_CONFIRM` FAILURE · Facade warn)을 같은 메모 재요청으로 먼저 닫는다 — 꺼진 뒤에는 같은 메모 재요청이 081, 일반 거절이 053 이라 결제는 봉인 · 주문은 미기록인 채 제품 안 출구가 없다(`deploy-guide.md` "끄기 · 롤백") |
| 본문 검증 | 400 `ORDER_169` · `170` · `148` · `151` · `178`(출처) · `179`(되돌릴 수 없음 확인), claimId `ORDER_166` | 변화 없음 |
| tx1 자격(없음 · 버전 · R1~R7) | 404 `ORDER_032` · 409 `ORDER_037` · `041` | 변화 없음, payment 미호출 — 상세 재조회 |
| payment `REFUNDED` | 409 `ORDER_052` | 양쪽 그대로 — 결제 관리 화면 확인 뒤 환불 완료로 확정 |
| payment 미확정 | 409 `ORDER_079` + 묶음별 안내(아래) | order 그대로 |
| 결과 확인 불가(서킷 · 연결 실패 · 시간 초과 · 5xx · 계약 위반 · 포트 예외) | 503 `ORDER_080` — 결제 쪽에는 기록됐을 수 있으니 메모를 바꾸지 말고 같은 내용으로 다시 | order 그대로 — 같은 대표 · 같은 메모로 재요청 |
| 봉인 뒤 tx2 충돌(주문 잠금 · 낙관락) | 409 `ORDER_037` + Facade warn | payment 는 봉인, order 는 `REFUND_FAILED` — 상세 재조회 뒤 최신 버전 · 같은 메모로 재요청하면 payment 가 같은 확정을 주어 수렴한다 |
| 봉인 뒤 tx2 상태 변화(R1~R7 재판정 실패) | 409 `ORDER_041` + Facade warn | payment 는 봉인, order 는 미기록. 재요청도 tx1 `prepare` 에서 같은 041 로 멈추고 payment 를 부르지 않는다 — R1 · R2 · R4~R7 이 다시 성립한 뒤에만 같은 메모 재요청으로 수렴한다. 다시 성립하지 않으면(지속) 개발자 대사 |
| 봉인 뒤 업무 밖 tx2 실패(DB 오류 등) | 500 + Facade warn | payment 는 봉인, order 는 `REFUND_FAILED` — 원인이 풀린 뒤 상세 재조회 · 같은 메모로 재요청 |
| 다른 대표 · 다른 메모로 재요청 | 409 `ORDER_079`(`PAYMENT_019`) | 변화 없음 — 처음 확정한 대표가 같은 메모로. 메모를 잃었으면 개발자가 payment 근거 행을 읽기 전용으로 조회해 전달한다(`manual-no-refund-seal.md` 런북) |

- **`ORDER_079` 안내 묶음** — 어댑터가 payment 이유 · 코드를 묶음으로 옮기고(`manual-no-refund-seal.md` 분류 표), Processor 가 묶음별 업무 문구를 `%s` 에 넣는다.
  사유 코드는 응답에 싣지 않는다.
  - 환불 진행 중(`REFUND_IN_PROGRESS`) — 잠시 뒤 같은 메모로 다시.
  - 결제사 조회가 되는 결제(`PG_VERIFIABLE`) — 수동 확정 대신 일반 취소 거절을 쓴다.
  - 결제 쪽 기록과 요청이 다름(`EVIDENCE_CONFLICT`, `PAYMENT_019`) — 처음 확정한 대표가 같은 메모로 다시 해도 풀리지 않으면 개발자 확인. `PAYMENT_019` 는 근거 충돌 말고도
    주문 · 금액 불일치 등에서 나므로 문구가 "근거가 다르다"로 단정하지 않는다.
  - 요청 거절(`REQUEST_REJECTED`, payment 400 검증) · 결제 기록 이상(`PAYMENT_RECORD_ANOMALY`) — 개발자 확인.
  - payment 가 `sealed=true` 로 답하면 "결제 쪽에 이 취소의 환불 재요청을 막는 기록(결제사 거절 또는 봉인)이 있다"를 덧붙인다. payment 의 `sealed` 는 클레임 행이
    `REJECTED`(결제사 거절) 또는 `VOIDED`(봉인)라는 뜻이라 수동 근거 없는 결제사 거절 취소에서도 대개 true 다 — '환불 없음' 봉인 · 환불 경로 닫힘으로 단정하지 않는다.
- **수습은 같은 대표 · 같은 메모 재요청 하나다**(D8) — 대표 계정이 바뀌었거나 비활성이면 제품 안에 출구가 없다("최초 근거 우선" 완화는 후속).
- **송신 전후 외부 환불은 시스템이 막지 못한다**(D7) — 확정 뒤에는 그 결제를 결제사 화면에서 환불하지 않는다. 확정 뒤 발견된 환불은 수동 대사이고
  제품 출구가 없다 — #879 의 근거는 결제사 밖 환불만 받고, payment 는 '환불 없음'으로 봉인된 클레임에 그것을 기록하지 않는다(409 `ORDER_062` 봉인).
- 발견 신호 — 응답 `ORDER_080`, Facade warn, 같은 `claim:{id}` 에 SUCCESS 없이 남은 `CLAIM_NO_REFUND_CONFIRM` FAILURE, 목록에 계속 남는 `REFUND_FAILED`.
- 켜는 순서는 `deploy-guide.md` "'환불 없음' 수동 확정 켜기"(payment 근거 DDL 확인 → order 배포(꺼짐) → FE → 플래그).

시험 — `ClaimManualNoRefundProcessorTest`(플래그 꺼짐 포트 0회 081, 인자 위치 · 메모 원문, 052 · 079 묶음별 문구(근거 충돌로 단정하지 않음) · 봉인 덧붙임 · 080(결과 없음 · 예외),
`NEVER`, 로그에 메모 없음), `ClaimAdminFacadeTest`(순서 · 자격 실패면 봉인 무호출 · 미확정이면 tx2 무호출 · tx2 실패 warn · 감사), `ClaimAdminControllerTest`(ADMIN · OWNER 200 ·
메모 원문 전달, MANAGER · STAFF · 고객 403, 무토큰 401, 본문 178 · 179 · 170 · 151 · 148, 메모 패턴 = payment 소스, `toString`), `OrderAdminAuthorizationMappingTest`,
`OrderServiceArchitectureTest`(호출자 · 사용자 제한), `PaymentCancelClientAdapterTest`(`PG_CHECK_UNSUPPORTED` → `UNVERIFIABLE`), `ClaimAdminDecisionWebIntegrationTest`(대표 200 ·
포트 인자 · 결정 행 · ADMIN 이력 · 감사 · 로그에 메모 없음, MANAGER · STAFF 403, 플래그 꺼짐 503, 052 · 079 · 080 불변, tx2 충돌 뒤 같은 메모 재요청 수렴, 일반 거절 078 · 053),
`ClaimAdminDecisionPostgresTest`(실제 Feign: `PAYMENT_019` → 079, 응답 유실 → 080, 같은 메모 재요청 바이트 동일 → 200, 결정 행 check 통과). tx2 규칙은
`ClaimCancellationRejectionContract` 가 그대로 고정한다.

### 결제 후 취소 정리 불가 — 출고 · 진행 차단 (#695 PR-1)

설계 정본은 #695 설계안 댓글 §2 다. 환불은 나갔는데 주문을 정리하지 못한 취소(`RESTORATION_FAILED(ORDER_STATUS_UNEXPECTED)`)는 정상 코드 경로로는 생기지 않는다 —
취소 요청에서 나가는 전이(`settleCancellation` · `rejectCancellation`)가 둘 다 주문 NOWAIT 잠금 아래에서만 일어나고, 취소 요청 주문의 어드민 변경 · 출고 · 경합은 이미
막힌다. 원인은 엔진 밖 변경(운영 SQL)이나 회귀이고, 가장 위험한 것은 **전 수량이 환불된 주문이 결제 완료 · 제작 중 · 상품 준비중으로 남아 출고되는 것**이다.

- **차단 (PR-1)** — 열린 취소 · 정리 불가 취소가 있으면 주문 상태와 무관하게 출고 반영과 어드민의 제작 중 · 상품 준비중 전환을 409 `ORDER_020`(상태 이름 "환불 확인 필요")으로
  거부한다(§1-1 "출고 보류 취소"). DDL · delivery 코드 변경이 없고 배포 순서 조건도 없다 — delivery 는 020 을 받으면 이미 대기 송장을 지우고 운영자에게
  "환불 확인 필요 상태라 출고할 수 없습니다." 를 보인다(`OrderShipmentInternalResponseSupport` 가 한글 · 공백 20자까지 상태 이름을 옮긴다). 오류 코드는 새로 만들지 않았다
  (사용자 결정 D6 — 새 코드면 delivery 가 먼저 배포돼야 결과 모름이 아니라 행 삭제로 번역된다).
- **수습 (PR-2 도메인 · 정책 · Processor, PR-3 어드민 API)** — 어드민 "주문 정리" API(`POST /api/v1/admin/claims/{claimId}/order-settlement`, 미리보기 `GET` 같은 경로,
  계약은 `api-design-guide.md` "어드민 클레임 … 주문 정리 (#695)")가 클레임 전부로 정리 판정을 다시 하고 주문 · 클레임을 정리한 뒤 재고 복원을 잇는다.
  규칙은 아래 "주문 정리 (#695 PR-2)" 다. API 가 켜지기 전(운영 DDL · 기능 플래그)에는
  개발자 런북(`deploy-guide.md` "결제 후 취소 정리 불가 수습 (#695)")만 쓴다. `orders.status` 수동 SQL 로 풀지 않는다.
- **반품** — 반품의 같은 실패(반품 `ORDER_STATUS_UNEXPECTED`)는 PR-4 부터 같은 API 로 정리한다(아래 "반품 주문 정리 (#695 PR-4)"). 출고 보류에는 넣지 않는다.
- **범위 밖** — 열린 취소가 있는데 주문이 취소 요청이 아닌 이상(환불 전)도 PR-1 이 출고는 막지만 수습은 후속 후보다. 재고를 손으로 조정 · SQL 보정한 건에는 주문 정리를 쓰지 않는다
  (정리는 클레임 기준으로 재고를 다시 복원한다 — 개발자 런북).
- 시험 — `ClaimTest`(판정 표: 상태 × 실패 코드 · 반품 제외 · 엔진 상수와 같은 값), `OrderFulfillmentProcessorTest`(보류 409 · 시각보다 먼저 · 멱등 재요청은 클레임 무조회 ·
  보류 아님 정상 · 배송 완료 무관), `OrderAdminProcessorTest`(결제 완료 → 제작 중 · 상품 준비중, 제작 중 → 상품 준비중 거부 · 보류 아님 허용 · 배송 완료 무조회 허용 ·
  이미 목표 상태와 정책 거부는 무조회), `ClaimCancellationPersistenceContract`(H2 · PostgreSQL: 주문마다 질의 = 도메인 판정), `OrderAdminPersistenceContract`
  (H2 · PostgreSQL: 실제 질의로 출고 · 어드민 전환 거부, 출고된 주문의 멱등 200 · 배송 완료 허용). 새 `@SpringBootTest` 는 만들지 않았다.

### 주문 정리 (#695 PR-2)

정리 불가 취소(`RESTORATION_FAILED(ORDER_STATUS_UNEXPECTED)`)를 운영자가 사유와 함께 닫는다(반품은 PR-4 — 아래 "반품 주문 정리"). **새 환불을 부르지 않는다** — 환불은 이미 기록돼 있고, 정리 Processor 는
결제 취소 · 재고 복원 포트에 닿지 않는다(ArchUnit). 판정은 순수 정책 `ClaimOrderSettlementPolicy.plan` 하나이고 미리보기와 실행이 같은 메서드를 쓴다.
주문 전이 표와 `AdminStatusChangePolicy` 는 바꾸지 않는다.

| 주문 상태 | 클레임 전부로 다시 한 취소 판정 | 정리 방법(`expectedAction`) | 주문 | 클레임 | 재고 |
|---|---|---|---|---|---|
| 배송 중 · 배송 완료 · 구매 확정 · 반품 요청 · 반품 완료, 또는 출고 · 배송 완료 시각이 있는 주문 | 결과는 쓰지 않음(수량 이상은 막음) | `CLOSE_WITHOUT_RESTOCK` | 그대로 | `COMPLETED` | 복원하지 않음(회수 안내) |
| 결제 완료 · 제작 중 · 상품 준비중 · 취소 요청 | 전 수량 취소 | `CANCEL_ORDER` | 취소 완료 | `REFUNDED` → 복원 | 복원 |
| 취소 요청 | 일부 수량 취소 | `RESUME_ORDER` | 결제 완료 | `REFUNDED` → 복원 | 복원 |
| 결제 완료 · 제작 중 | 일부 수량 취소 | `KEEP_ORDER` | 그대로 | `REFUNDED` → 복원 | 복원 |
| 취소 완료 | 전 수량 취소 | `KEEP_ORDER` | 그대로 | `REFUNDED` → 복원 | 복원 |
| 상품 준비중 | 일부 수량 취소 | 불가 | — | — | — |
| 결제 대기 · 만료, 취소 완료인데 일부 수량 | — | 불가 | — | — | — |
| 아무 상태 | 다른 열린 취소 · 판정 예외 | 불가 | — | — | — |

- **상품 준비중의 일부 수량은 막는다(자체 결정)** — delivery 피킹 묶음이 상품 준비중 주문의 수량을 스냅숏하므로, 남은 수량 출고를 다시 열면 취소된 수량이 출고될 수 있다.
  정상 부분 취소도 결제 완료에서만 받는다(§1-4). 개발자 런북으로 정리한다.
- **(취소) 이미 출고된 주문은 재고를 복원하지 않는다** — 취소 정리에만 적용한다(반품은 승인 기록 `restock` 을 따른다 — 아래 PR-4). 배송 중 이후 상태, 그리고 상태와 무관하게 출고 시각(`shippedAt`)이나 배송 완료 시각(`deliveredAt`)이 있는 주문(배송 완료 시각만 남은
  옛 주문 포함)은 같은 커밋에서 `COMPLETED` 로 닫는다. `REFUNDED` 로 두면 재시도 스케줄러가 주문 상태를 보지 않고 복원한다. 정책과 `Order#settleUnsettledCancellation` 이
  같은 근거를 쓴다.
- **정리 불가 취소가 둘 이상이면 하나씩** — 대상 밖의 다른 정리 불가 취소가 있으면 안내 `OTHER_UNSETTLED_CANCELLATION` 을 붙이고 대상만 정리한다(대상이 반품이어도 같다 —
  PR-4, 정리 불가 반품이 남아 있으면 `OTHER_UNSETTLED_RETURN`). 출고 보류는 남은 건까지 정리해야 풀린다. 돈 대조는 정산된 취소 전부를 보므로 두 번째 건도 같은 규칙으로 차례로 정리된다(`ClaimOrderSettlementH2Test` 순차 정리 시험).
- **돈 대조(원격 없음, 저장 값만, `ClaimOrderSettlementPolicy.RefundCheck`)** — 결제 완료 기록(`findPaidByOrderId`)이 있고 정산된 취소 전부의 결제 아이디가 그 기록과 같다 ·
  통화가 모두 같다 · 결제 총액 P = 주문서 총액 Q · 정산된 취소(대상 포함)의 환불 예정액 합 S = Q − D(D = `CancellationRefundPolicy.due(주문서, 정산된 취소 뒤 남은 수량)`).
  정상 취소 정리와 같은 규칙이다(정산 환불 합 + 남은 수량 금액 = 결제 총액). 하나라도 어긋나거나 넘침 · 모르는 항목이면 저장 없이 409 `ORDER_075` 다. 모든 정리 방법에 적용한다.
  출고된 주문도 수량 판정은 검증용으로 다시 하고, 수량이 맞지 않으면 막는다.
- **잠금 · 버전** — 주문 → 클레임 NOWAIT 잠금(지면 409 `ORDER_037`), 잠근 클레임 버전 재대조, 서버 판정이 화면의 `expectedAction` 과 다르거나 잠근 주문 상태가
  화면의 `expectedOrderStatus` 와 다르면 409 `ORDER_076`(같은 정리 방법이어도 주문이 바뀌었으면 다시 미리보기한다).
  막힘 이유별 코드: 정리 대상 아님(`NOT_TARGET`) 409 `ORDER_041` · 환불 합계 불일치 409 `ORDER_075` · 그 밖(판정 불가 · 다른 열린 취소 · 허용 조합 밖 전이) 409 `ORDER_074`.
  복원이 이어지는 정리인데 재시도 스케줄러가 꺼져 있으면 503 `ORDER_040`.
- **미리보기** — 잠금 없는 읽기이고 대상이 아니어도 막힘 이유와 함께 답한다(없는 클레임만 404 `ORDER_032`). 막힘 이유의 우선순위는 Processor 가 정한다:
  기능 꺼짐(`FEATURE_OFF`) → 데이터 판정(정리 대상 아님 · 도메인 막힘, 주문이 없으면 `NOT_TARGET` → `ORDER_NOT_SETTLEABLE`) → 판정이 통과하고 재고를 복원하는 정리에서만
  스케줄러 꺼짐(`AUTO_PROCESSING_OFF`). 응답의 주문 상태(`orderStatus`)는 실행 요청의 `expectedOrderStatus` 로 그대로 돌려보낸다.
  `FEATURE_OFF` · `AUTO_PROCESSING_OFF` 는 도메인 정책이 아니라 application 의 미리보기 막힘 이유다. 안내(`notices`)는 출고 뒤 회수 안내 · 남은 수량 출고 안내 ·
  다른 정리 불가 취소 · 반품 안내다(반품 안내는 아래 PR-4). 안내는 표시 전용이다 — 실행 요청에 싣지 않고 409 `ORDER_076` 재대조에도 들지 않는다.
- **기록** — 클레임 마지막 결정 칸 · 누적 결정 이력 1행(새 종류 `ORDER_SETTLEMENT`, 직전 실패 코드 `ORDER_STATUS_UNEXPECTED`) · 주문이 바뀌면 `ADMIN` 이력 1행(직전 상태 → 결과, 사유).
- **기능 플래그** — `order.claim.order-settlement.enabled` 기본 `false`. 꺼져 있으면 실행은 503 `ORDER_077`, 미리보기는 막힘 이유로 보인다.
  결정 이력의 새 종류는 check 제약을 바꾸는 운영 DDL(`ddl/claim-decision-order-settlement.sql`)이 먼저 적용돼야 저장되므로, **DDL 적용 → 배포 → 플래그 켜기** 순서다.
  DDL 없이 켜면 이력 저장이 제약 위반으로 실패하고, Processor 가 트랜잭션 안에서 flush 해 저장 없이 503 `ORDER_077` 로 바꾸며 ERROR 로그(아이디만)를 남긴다.
  `ClaimDecisionHistoryAdapter#append` 는 Hibernate 제약 위반을 스스로 `DataIntegrityViolationException` 으로 바꾼다(`@Repository` 프록시 번역에 기대지 않는다).
  화면 메시지는 기능 꺼짐과 같아 둘은 서버 로그로만 구분된다.
  정리 이력이 생긴 뒤에는 PR-2 이전 버전으로 롤백하지 않는다(`deploy-guide.md` "주문 정리 켜기").
- **관측** — #910 대사의 `ORDER_CLEANUP_FAILED` 관측은 정리 뒤 다음 순회에서 해소된다. 지표 `unsettled.total` 은 누적 카운터라 정리해도 줄지 않는다.
- **어드민 API (PR-3)** — 미리보기 `GET /api/v1/admin/claims/{claimId}/order-settlement`(`SETTLEMENT_READ` — 돈 대조를 보이는 정산 조회, `Cache-Control: no-store`,
  감사 `CLAIM_ORDER_SETTLEMENT_VIEW`), 실행 `POST` 같은 경로 `{expectedVersion, expectedOrderStatus, expectedAction, reason}`(`SETTLEMENT_MANAGE` — 대표만, 감사
  `CLAIM_ORDER_SETTLE`). 둘 다 성공 · 실패를 남기고 사유 원문 · 정리 방법 · 금액은 감사 줄에 넣지 않는다. 화면은 미리보기의 `version` · `orderStatus.code` · `action.code` 를
  그대로 보낸다 — 두 enum 값은 문자열로 받아 정확 일치가 아니면 400 `ORDER_176` · `ORDER_177` 이다(역직렬화 폴백 `ORDER_100` 이 아니다). 응답은 다시 읽은 클레임 상세다.
- **커밋 뒤 재고 복원 (PR-3, `ClaimAdminFacade#settleOrder`)** — Facade 는 트랜잭션을 걸지 않는다(복원 원격). 정리(tx)가 커밋되면 성공 감사를 남기고, 저장된 클레임이
  `REFUNDED`(취소 완료 · 결제 완료 복귀 · 그대로)일 때만 기존 `OrderCancellationPipelineProcessor#progress` 를 부른다 — `REFUNDED` 는 환불 대기(`isAwaitingRefund`)가 아니라
  파이프라인이 결제 취소를 부르지 않고 재고 복원만 한다(`OrderCancellationPipelineProcessorTest` 가 고정). 출고 뒤 종결(`COMPLETED`)은 부르지 않는다 — 출고된 주문의 재고를
  되돌리지 않는다(취소). 반품은 승인 기록 `restock=true` 면 `REFUNDED` 라 같은 길로 `restoreReturn` 을 부른다(PR-4). 복원이 끊기면 다시 시도와 같이 미확정 한 번으로 세고 그 시점 상세 200 이며(클레임은 `REFUNDED` + lease) 재시도 스케줄러가 같은 클레임으로 잇는다.
  `REFUNDED` 는 환불 기록 단계를 지나지 않으므로 기록 미확정 503 `ORDER_036` 은 이 API 에서 나오지 않는다(공용 `progress` 의 전달 분기는 방어용으로만 남는다).
  Facade 는 결제 취소 · payment 기록을 직접 부르지 않는다.
- 시험 (PR-3) — `ClaimAdminControllerTest`(권한: 실행 ADMIN · OWNER 만 · 미리보기 SETTLEMENT_READ, MANAGER · STAFF · 고객 403 · 무토큰 401, 본문 169 · 176 · 177 · 170 · 148 · 151 ·
  아이디 166, 미리보기 응답 모양 · no-store), `ClaimOrderSettlementRequestTest`(허용 정규식 = enum 값 전체), `ClaimAdminFacadeTest`(REFUNDED → 복원 1회, COMPLETED → 0회,
  정리 거절 → 실패 감사 · 전파 · 복원 0회, 복원 중단은 미확정 세기 · 036 만 전파), `OrderCancellationPipelineProcessorTest`(정리로 연 REFUNDED 는 결제 취소 없이 복원만),
  `OrderAdminAuthorizationMappingTest`(표 2행), `ClaimAdminDecisionWebIntegrationTest`(H2 왕복 — 미리보기 → 실행 → 취소 완료 · ADMIN 이력 · `ORDER_SETTLEMENT` 이력 ·
  복원 1회 · 재전송 037 · 감사 줄. 세 웹 통합 시험이 컨텍스트를 같이 쓰도록 기능 플래그를 셋 다 켠다).

### 반품 주문 정리 (#695 PR-4)

반품 승인의 환불은 나갔는데 주문을 정리하지 못한 반품(`RESTORATION_FAILED(ORDER_STATUS_UNEXPECTED)`, 위 B2a "fail-closed")을 같은 API · 같은 정책
(`ClaimOrderSettlementPolicy.plan`) · 같은 Processor 로 닫는다. **새 환불을 부르지 않는다**, 주문 전이 표 · `AdminStatusChangePolicy` · 출고 보류(`holdsFulfillment`, 취소 전용)는
바꾸지 않는다. 다시 시도 · 확정 · 종결(`ClaimAdminRecoveryPolicy`)은 여전히 받지 않는다 — 수습은 이 정리뿐이다.
목표 상태는 클레임 전부로 다시 한 `ReturnRefundPolicy.outcome`(정산된 반품 · 정산된 취소 뒤 남은 수량) 이고, 다음 상태는 `Order#settleUnsettledReturn(outcome, 정리 시각, 유예)` 가 정본이다
(정책 미리보기도 같은 판정 `Order#unsettledReturnStatus` 를 쓴다).

| 주문 상태 | 다시 한 반품 판정 | 정리 방법(`expectedAction`) | 주문 |
|---|---|---|---|
| 반품 요청 | 전 수량 환불(`RETURNED`) | `COMPLETE_RETURN` | 반품 완료 |
| 반품 요청 | 열린 반품 없이 일부(`DELIVERED`) | `RESUME_DELIVERED` | 배송 완료 + 자동 구매 확정 기한(#722) |
| 반품 요청 | 열린 반품 있음(`STILL_REQUESTED`) | `KEEP_ORDER` + 안내 `OTHER_RETURN_OPEN` | 그대로 |
| 배송 완료 | 전 수량 환불 | `COMPLETE_RETURN` — 표의 두 전이(배송 완료 → 반품 요청 → 반품 완료)를 이어 붙인다, `ADMIN` 이력은 한 줄(배송 완료 → 반품 완료) | 반품 완료(배송 완료 · 기한 칸 보존) |
| 배송 완료 | 열린 반품 없이 일부 | `KEEP_ORDER` | 그대로 |
| 배송 완료 | 열린 반품 있음 | 불가(409 `ORDER_074`) — 아래 "배송 완료 + 열린 반품" | — |
| 구매 확정 | 전 수량 환불 | `KEEP_ORDER` + 안내 `PURCHASE_CONFIRMED_KEPT` — 확정을 되돌리지 않는다 | 그대로 |
| 구매 확정 | 열린 반품 없이 일부 | `KEEP_ORDER` | 그대로 |
| 반품 완료 | 전 수량 환불 | `KEEP_ORDER` | 그대로 |
| 그 밖(구매 확정 · 반품 완료의 다른 판정, 결제 단계 · 취소 상태 등) | — | 불가(409 `ORDER_074`) | — |
| 아무 상태 | 열린 취소 · 주문에 없는 항목 · 판정 예외 | 불가(409 `ORDER_074`) | — |

- **재고는 승인 기록(`restock`)을 따른다** — 반품 물건은 이미 돌아와 검수됐으므로 출고 여부가 아니라 승인 때 운영자가 고른 값이다(취소의 "출고된 주문은 복원하지 않음"은
  반품에 적용하지 않는다). `restock=true` → `settleOrderByAdmin`(`REFUNDED` + lease, 커밋 뒤 Facade 가 기존 `progress` 로 `restoreReturn`), `restock=false` →
  `closeUnsettledByAdmin`(같은 커밋에서 `COMPLETED`, 안내 `RETURN_NOT_RESTOCKED`). 재시도 스케줄러 꺼짐 503 `ORDER_040` 은 `restock=true` 에서만이다.
  `restoresStock` 은 정리 방법이 아니라 판정(Plan)의 값이다(취소: `CLOSE_WITHOUT_RESTOCK` 이 아닌 방법, 반품: `restock`).
- **배송 완료 + 열린 반품(설계 D4)** — 그 반품의 상태로 갈린다. 승인 전(`REQUESTED`)이면 승인 · 거절도 주문 `RETURN_REQUESTED` 를 요구해
  (`ClaimReturnDecisionProcessor`) 409 `ORDER_042` 로 막히므로 어드민으로 풀 길이 없다 — 개발자 런북 대상이다(`deploy-guide.md` 반품 절).
  승인됨(`APPROVED`) · 환불 실패(`REFUND_FAILED`)면 재시도(스케줄러 · 어드민 다시 시도)가 환불을 기록하고, 주문이 반품 요청이 아니라 같은 fail-closed
  (`RESTORATION_FAILED(ORDER_STATUS_UNEXPECTED)`)로 닫힌다 — 그 뒤에는 열린 반품이 없어 두 반품을 하나씩 정리한다.
- **돈 대조(`RefundCheck.of` 일반화)** — P 결제 총액 · Q 주문서 총액 · Sc 정산된 취소 환불 합 · Sr 정산된 반품 환불 합 · D 정산된 반품 차감 합(승인 기록 `deduction_amount`).
  취소 규칙(같은 결제 아이디 · 통화, P = Q, Sc = Q − due(정산된 취소 뒤 남은 수량)) 그대로에 더해 **Sc + Sr + D ≤ P**, 정산된 반품이 취소 뒤 남은 수량을 모두 덮으면
  **Sc + Sr + D = P** 다. 반품 정책은 마지막 반품이 남은 금액 전부를 받으므로(`ReturnRefundPolicy`) 정상 흐름에서 항상 성립한다 — `ReturnRefundPolicyTest` 가
  고객 귀책 · 판매자 귀책 · 혼합 · 부분 취소 뒤 · 차감 포함 전량 반품에서 고정한다. 어긋나면 409 `ORDER_075`. 정산된 반품이 없는 주문은 결과가 취소 규칙과 완전히 같다.
  미리보기 `refundCheck` 에 `returnDeduction`(D, 정산된 반품이 없으면 null)이 더해지고 `settledRefund` = Sc + Sr, `expectedSettledRefund` 는 반품이 없으면 기존 값,
  전량 반품이면 Q − D(대조가 맞으면 P − D), 일부 반품이면 null(상한만 본다)이다.
  **취소를 정리할 때도 같은 주문에 정산된 반품이 있으면 Sc + Sr + D 를 대조한다** — 취소 환불만 보던 PR-3 보다 엄격해진 것은 의도다(반품 환불이 넘친 주문을 취소 정리로
  덮지 않는다, `ClaimOrderSettlementPolicyTest#cancellationWithSettledReturnChecksWholeSum`).
- **안내 다섯(표시 전용)** — `MANUAL_RESTOCK_CHECK`(수동 재고 조정 확인 — `restock=true` 반품에 붙는다. 이 클레임 수량을 어드민 재고 조정 등으로 이미 재고에 넣었다면
  정리가 한 번 더 되돌리므로 정리 전에 확인한다) · `RETURN_NOT_RESTOCKED`(재고 미복원 반품, `restock=false`) · `OTHER_RETURN_OPEN`(다른 반품 진행 중) ·
  `PURCHASE_CONFIRMED_KEPT`(구매 확정 주문 상태 유지) · `OTHER_UNSETTLED_RETURN`(정리할 반품 더 있음 — 하나씩 정리한다). "정리할 클레임 더 있음" 안내는 대상 유형과
  무관하다 — 반품을 정리할 때 정리 불가 취소가 남아 있으면 `OTHER_UNSETTLED_CANCELLATION`, 취소를 정리할 때 정리 불가 반품이 남아 있으면 `OTHER_UNSETTLED_RETURN` 이다.
  안내는 실행 요청에 싣지 않고 409 `ORDER_076` 재대조(주문 상태 · 정리 방법)에 들지 않는다. 새 막힘 이유 · 새 오류 코드는 없다(`ORDER_074` 문구에 "반품"만 더했다).
- **기록 · 플래그 · DDL** — 결정 이력 종류 `ORDER_SETTLEMENT` 와 플래그 `order.claim.order-settlement.enabled` 를 그대로 쓴다. 새 DDL 은 없다 — 반품 `REFUNDED` 는
  lease(`next_attempt_at`)를 두고 승인 칸은 그대로라 `ck_claim_return_next_attempt` · `ck_claim_return_approval` · `ck_claim_admin_decision` 을 통과한다.
  **플래그가 이미 켜진 환경은 이 배포로 반품 정리가 열린다**(`deploy-guide.md` "주문 정리 켜기").
- **남은 것** — 정리 불가 지표(`unsettled.total`) · #910 대사 분류는 취소만 센다. 구매 확정 주문을 그대로 둔 전 수량 반품의 후속(정산 · 적립 등)은 정하지 않았다.
  자동 구매 확정(`Order#autoConfirmPurchase` · 후보 질의)은 정리 불가 반품을 보지 않아, 배송 완료에 남은 주문이 정리 전에 구매 확정될 수 있다(그러면 구매 확정 줄로
  정리된다) — 막는 것은 후속 범위다.
- 시험 (PR-4) — `ReturnRefundPolicyTest`(전량 반품 합 = 결제 총액), `ClaimOrderSettlementPolicyTest`(반품 표 · 재고 · 안내 · 유형을 넘는 "더 있음" 안내 · 돈 대조 ·
  정산된 반품이 있는 취소 정리의 Sc + Sr + D 대조 · 반품 없는 대조 모양 불변),
  `OrderTest`(`settleUnsettledReturn` 상태 × 판정 전부, 반품 요청 줄 = `settleReturn`), `ClaimTest`(반품 정리 전이 · 출고 보류 아님),
  `ClaimOrderSettlementProcessorTest`(반품 완료 · 배송 완료 복귀 · 구매 확정 유지 · 반품 요청 + 다른 반품 진행 중 유지 · 040 은 `restock=true` 만 · 거절),
  `ClaimAdminFacadeTest`(`restock=false` 반품 정리 뒤 복원 미호출), `ClaimAdminControllerTest`(반품 미리보기 모양 · 새 정리 방법 · 177),
  `ClaimOrderSettlementContract`(H2 · PostgreSQL: 실제 파이프라인으로 만든 정리 불가 반품 → 반품 완료 `REFUNDED` + lease, 배송 완료 복귀가 `auto_confirm_due_at` 저장,
  구매 확정 유지, 배송 완료 + 열린 반품 074, 반품 클레임의 주문 잠금 경합 037), `ClaimAdminDecisionWebIntegrationTest`(반품 승인 → 정리 불가 → 미리보기(안내
  `MANUAL_RESTOCK_CHECK`) → 반품 완료 → `restoreReturn` 1회 왕복).

## 6. 어드민 운영 화면이 보는 것

어드민 API 는 위 상태를 그대로 다룬다. 최소 범위:

- 주문 목록(상태·기간·결제수단 필터, `PageResponse`), 주문 상세(항목·결제·배송·이력) — #17 PR-1 이 상태 · 기간 필터와 상세(이력 · 다음 상태)를 연다.
  결제수단 필터 · 결제 정보는 결제 연동(#14) 뒤다
- 상태 일괄 변경(`PAID → PREPARING`) — #17 PR-1(`POST /api/v1/admin/orders/status-changes`, 주문마다 따로 · 건별 결과), 송장 일괄 등록(#18)
- 취소·반품 요청 처리(승인/거절, 환불 실행)
- 결제 `UNKNOWN`·`REFUND_FAILED`·대사 불일치 건 목록 — **사람이 봐야 하는 건을 모아서 보여준다**
