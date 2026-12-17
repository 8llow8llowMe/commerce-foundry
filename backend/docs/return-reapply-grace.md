# 반품 거절 후 재접수 유예 (#722)

## 결정 (2026-12-16 승인)

#722 댓글 "S9 설계 검토 (S9-722-1215)" 의 권장안 1~5 를 모두 채택했다. 부분 승인은 하지 않는다.

| 결정 | 내용 |
|---|---|
| 해결 방식 | 유예. 기존 "거절 후 재접수" 흐름(#17 B2)을 그대로 쓴다. 어드민 부분 승인 · 클레임 분리 · 환불 산식 · 결제 멱등 키는 바꾸지 않는다. |
| 기한 산식 | `확정 기한 = max(deliveredAt + P, min(정리 시각 + N, deliveredAt + M))`. P 는 기본 구매 확정 기간(`period`), N 은 유예(기본 7일), M 은 배송 완료 기준 절대 상한(기본 P + 30일). N 과 M 은 설정값이다. |
| 저장 | `orders.auto_confirm_due_at TIMESTAMPTZ NULL` 한 칸. 배송 완료 때 채우지 않는다. 기존 행은 null 로 두고 소급하지 않는다. |
| 적용 범위 | 자동 구매 확정만 미룬다. 고객 직접 구매 확정과 신규 반품 접수 조건(주문이 `DELIVERED` 인 동안)은 그대로다. 상한 시각에 열린 반품이 있으면 주문이 `RETURN_REQUESTED` 라 확정 대상이 아니다(강제 확정 없음). |
| 고객 안내 | 1차는 BE 만 바꾼다. 고객 화면 기한 표시는 FE 후속이다. 공개 API · 오류 코드는 바뀌지 않는다. |

## 동작

### 기한을 정하는 때

`Order#settleReturn(outcome, settledAt, grace)` 가 `RETURN_REQUESTED → DELIVERED` 로 실제 전이할 때만 기한을 계산해 넣는다.
반품 거절(`ClaimReturnDecisionProcessor`), 반품 환불 기록의 일부 환불 정리(`OrderCancellationProcessor`), 운영자 수습(`ClaimAdminRecoveryProcessor`),
어드민 주문 정리(`ClaimOrderSettlementProcessor`, #695 PR-4 — `Order#settleUnsettledReturn` 이 주문이 반품 요청이면 이 메서드에 맡긴다) 네 경로가 모두 이 메서드를 쓴다.
어드민 주문 정리가 배송 완료 주문을 전 수량 반품으로 반품 완료까지 이어 붙일 때(배송 완료 → 반품 요청 → 반품 완료)는 배송 완료로 돌아가지 않으므로 기한 칸을 그대로 둔다.
정리 시각은 각 프로세서의 `Clock` 이고, 상태 전이와 같은 주문 트랜잭션 · 같은 헤더 저장(`@Version`)으로 기록한다.

- `RETURNED`(전량 반품)로 가거나 상태가 그대로(`STILL_REQUESTED`)면 기한을 바꾸지 않는다.
- 반복 거절은 매번 그 정리 시각으로 다시 계산한다. `deliveredAt + M` 을 넘지 못하므로 접수 → 거절을 되풀이해도 확정을 무기한 미룰 수 없다.
- 기본 기한보다 앞당기지 않는다. 일찍 거절해 `정리 시각 + N` 이 기본 기한보다 이르면 기한은 `deliveredAt + P` 다.
- `deliveredAt` 이 null 인 옛 주문은 기한도 null 로 둔다(기존처럼 자동 확정 대상이 아니다).
- 기한은 마이크로초로 자른다(`timestamp(6)`).

### 자동 확정 판정

실행 시작에 `now` 와 `cutoff = now − P` 를 마이크로초로 잘라 고정하고, 후보 조회 · 키셋 다음 페이지 · 건별 확정 직전 검사가 같은 조건을 쓴다.

```text
status = DELIVERED
and delivered_at <= cutoff
and (auto_confirm_due_at is null or auto_confirm_due_at <= now)
```

- 정각 판정은 기존과 같다 — 기한 `<= now` 면 확정이다.
- 기한을 정한 뒤 P 를 바꾸지 않으면 설계 검토안의 `(due is null and delivered_at <= cutoff) or due <= now` 와 같은 뜻이다. 기한이 항상 `deliveredAt + P` 이상이라 `due <= now` 인 행은 `delivered_at <= cutoff` 범위 안에 있다.
  그래서 키셋 정렬키 `(delivered_at, id)` 와 기존 `idx_orders_status_delivered_at_id` 를 그대로 쓰고 새 인덱스를 두지 않는다.
  기한을 정한 뒤 설정 P 를 늘리면 두 조건 중 늦은 쪽을 따른다 — 어느 경우에도 기본 기한보다 앞당겨 확정하지 않는다.
- 유예 중인 주문은 기한까지 매 실행의 키셋 범위 안에서 걸러진다. 유예는 상한 M 안에 끝나므로 걸러지는 행 수는 거절된 주문 수로 제한된다.

### 경합

자동 확정(`REQUIRES_NEW`, 주문 `@Version`)과 신규 반품 접수 · 거절 정리(주문 잠금 + `@Version`)가 같은 주문에서 겹치면 한 전이만 커밋한다.
자동 확정이 지면 버전 충돌 WARN 뒤 다음 실행에서 새 상태 · 새 기한으로 다시 판정한다. 같은 키 · 같은 본문 재접수의 재생 계약은 바뀌지 않는다.

## 설정

`order.purchase-confirmation.auto` 아래에 둔다.

| 키 | 기본값 | 뜻 |
|---|---|---|
| `return-reapply-grace` | `7d` (1d~90d) | N — 정리 시각부터의 유예 |
| `return-reapply-cap-extension` | `30d` (1d~90d) | M − P — 상한 M 은 `period + 이 값` 이다 |

## 운영 DDL · 배포 순서

스키마 정본은 `service/order-service/src/test/resources/ddl/order-schema.sql`, 운영 스크립트는 같은 폴더의 `order-return-reapply-grace.sql` 이다(틀은 `coding-conventions.md` §9-8).
스키마 업그레이드 시험(`ClaimCancellationSchemaUpgradePostgresTest` · `OrderPaymentSchemaUpgradePostgresTest`)이 동결 스냅숏에 이 스크립트까지 적용해 현재 매핑과 `orders` 모양을 대조한다.

```sql
SET client_encoding = 'UTF8';
BEGIN;
SET LOCAL lock_timeout = '5s';
ALTER TABLE orders.orders ADD COLUMN IF NOT EXISTS auto_confirm_due_at timestamp(6) with time zone;

COMMENT ON COLUMN orders.orders.auto_confirm_due_at IS
    '자동 구매 확정 기한 (#722). 반품 정리로 배송 완료에 돌아올 때 채운다. 배송 완료 상태에서만 쓰고 다른 상태에서는 마지막 값이 남는다. null 이면 배송 완료 시각 + 기본 기간만 본다';
COMMIT;
```

- 기존 행은 null 로 남긴다(백필 없음). nullable · 기본값 없는 칸 추가라 테이블을 다시 쓰지 않지만 짧게 ACCESS EXCLUSIVE 잠금을 잡으므로 `lock_timeout` 을 둔다. 다시 적용해도 바뀌지 않는다.
- 값은 `DELIVERED` 일 때만 뜻이 있다. 재접수 · 구매 확정 · 반품 완료로 넘어가도 마지막 값이 남으므로, 운영 SQL 에서 `is not null` 을 "유예 중"으로 읽지 않는다.
- **DDL 적용 → 전 인스턴스 배포** 순서다(`ddl-auto=none`). DDL 없이 새 버전을 띄우면 주문 조회가 칸 없음으로 실패한다.
- 자동 확정 배치에는 ShedLock 이 없다. 롤링 배포 중이거나 옛 버전으로 되돌리면 옛 인스턴스 배치는 기한을 보지 않아, 유예 중인 주문을 기본 기한대로 확정할 수 있다.
  유예 중인 주문이 있는 동안 되돌려야 하면 그동안 `order.purchase-confirmation.auto.enabled=false` 로 둔다. 칸은 되돌릴 때 지우지 않는다.

## 시험

- `OrderReturnReapplyGraceTest` — 기한 직전 · 정각 · 직후, 기본 기한이 더 늦은 경우, 반복 거절의 상한, 기존 행(null), 다른 열린 반품, 전량 반품, 고객 직접 확정, 배송 시각 보존.
- `ReturnReapplyGraceTest` — 산식 · 자름 · 설정 검증.
- 자동 확정 영속성 계약(H2 · PostgreSQL) — 기한 전 제외 · 기한 뒤 포함 · null 행 · 키셋 다음 페이지 · 매핑 왕복.
- 반품 정리 프로세서 시험 — 거절 · 자동 환불 반영 · 운영자 환불 확정 세 경로에서 고정 시계로 저장된 기한(유예 분기 · 상한 분기).
- 반품 환불 파이프라인 계약 — 실제 정리 시각 기준 유예 분기.
- 경합 — 포트 수준 `@Version` 방어(양방향)와, 자동 확정이 먼저 커밋된 뒤 고객 재접수가 상태 전이로 거절되고 클레임이 생기지 않음.
- 스키마 업그레이드 — 동결 스냅숏 + 운영 스크립트 = 현재 스냅숏, 칸을 모르는 이전 앱의 INSERT · UPDATE 호환.

## 남은 일

- 고객 반품 화면 · 주문 상세의 자동 확정 기한 표시(FE 후속, 응답 필드 추가가 필요하면 BE 계약 변경을 함께 정한다). 저장 값은 `DELIVERED` 일 때만 뜻이 있으므로 그 상태에서만 보여 준다.
- 어드민 클레임 상세(#30)의 기한 표시.
