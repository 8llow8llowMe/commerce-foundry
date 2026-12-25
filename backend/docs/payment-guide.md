# Payment Guide

결제 이상 후보 원천 조회는 [결제 관측 계약](payment-observation-guide.md)을 따른다(#477 A4a).
관측은 결제 상태를 바꾸지 않으며 임계값·소비 알림·해소 판정은 후속 작업이다.

> 결제는 실수 비용이 가장 큰 영역이다. **돈이 오갔는데 기록이 없거나, 기록은 있는데 돈이 안 오간** 상태를
> 만들지 않는 것이 이 문서의 목적이다. `payment-service` 의 정본이고 `/payment-guard` 스킬이 이 문서로 점검한다.
>
> PG 의 구체 값(제한 시간, 필드 규칙, 엔드포인트)은 **연동 이슈에서 공식 문서로 재확인**하고 이 문서를 고친다.
> 공식 문서: <https://docs.tosspayments.com>

## 1. 구성

| 결제수단 | 경로 | 통화 | 계약 |
|----------|------|------|------|
| 국내 카드 · 계좌이체 | 토스페이먼츠 | KRW | PG 기본 계약 |
| 카카오페이 · 네이버페이 | 토스페이먼츠 (간편결제) | KRW | PG 계약 + 간편결제 활성화 |
| PayPal | 토스페이먼츠 해외간편결제 | **USD** | **별도 계약** |

- PG 를 **토스페이먼츠 하나로 통합**한다. 결제사별 직접 연동은 하지 않는다 — 2인 팀이 결제사마다
  승인·취소·웹훅·정산을 따로 운영할 수 없다.
- 그래도 PG 교체 가능성은 열어 둔다. application 은 `PaymentGatewayPort` 만 알고 토스는
  `adapter/out/client/pg/toss/TossPaymentGatewayAdapter` 에만 나온다.
- 카드번호 등 결제수단 정보는 **우리 서버를 지나가지 않는다.** 토스 결제위젯/결제창이 받는다.

## 2. 키 관리

| 키 | 위치 | 노출 |
|----|------|------|
| 클라이언트 키 (`test_ck_` / `live_ck_`, 결제위젯 `test_gck_` / `live_gck_`) | 프론트 환경변수 | 공개돼도 된다 |
| 시크릿 키 (`test_sk_` / `live_sk_`, 결제위젯 `test_gsk_` / `live_gsk_`) | Vault `TOSS_SECRET_KEY` → payment-service | **절대 커밋·로그 금지** |
| 웹훅 시크릿 (사용 시) | Vault `TOSS_WEBHOOK_SECRET` → payment-service | 절대 커밋·로그 금지 |

- 키 이름·등록 절차는 `secret-management.md` 를 따른다.

- **prod 프로파일에서 `test_` 키로 기동하면 실패시킨다.** 반대로 local/dev 에 `live_` 키가 들어와도 실패시킨다.
  키가 뒤바뀐 배포는 "결제는 되는데 돈이 안 들어오는" 사고가 된다.
  - `TossPaymentsStartupGuard`(payment `*BeansConfig` 의 static `@Bean`, `RedisStartupGuard` 와 같은 방식)가 기동 전에 본다(#14).
    비었거나 플레이스홀더가 남으면 실패, 시크릿 키 형식(`(test|live)_g?sk_…`)이 아니면 실패(클라이언트 키 `ck` · `gck` 를 넣는 실수 포함).
  - **활성 프로파일이 모두 local · dev · test 일 때만 `test_` 키를 받고, 그 밖(prod · 다른 프로파일 · 프로파일 없음 · 혼합)은 `live_` 키만 받는다** — 프로파일을 빠뜨린 배포가 테스트 키로 뜨지 않게 닫힌 쪽이 기본이다.
  - 토스 Feign 타임아웃(`spring.cloud.openfeign.client.config.toss-payments.*`)이 없거나 read 가 10s(게이트웨이 응답 타임아웃) 이상이어도 실패한다.
    가드는 read 타임아웃만 본다 — DNS · TLS · DB 시간까지 더한 승인 API 전체가 10s 안이라는 보장은 아니다. 게이트웨이 504 는 FE 가 "확인 중 → 상태 조회" 로 다룬다.
  - Feign `logger-level` 이 `default` 나 `toss-payments` 어느 쪽에서든 `HEADERS` · `FULL` 이면 실패한다 — Basic 인증 헤더(시크릿 키)가 로그에 남는다.
  - `live_` 키일 때 base-url 은 정확히 `https://api.tosspayments.com` 이어야 한다 — 다른 호스트 · http 로 라이브 키가 나가지 않게 한다.
  - 위반은 모아서 한 번에 알리고 메시지에는 값이 아니라 키 이름만 싣는다. 키 본문은 영문 · 숫자 · 밑줄을 받는다(문서용 키 `test_gsk_docs_…` 포함).
  - `test` 프로파일과 `application-test.yml` 의 더미 키는 **자동 테스트 전용**이다. 로컬 기동 · 배포에 쓰지 않는다.
  - 결제위젯(`gsk`)과 API 개별 연동(`sk`) 중 무엇을 쓸지는 FE 연동에서 정한다 — 가드는 둘 다 받는다. 키 출처: <https://docs.tosspayments.com/reference/using-api/api-keys> (2026-10-21 확인).
- 계약 주체(사업자)와 키 소유는 고객사(MOKOYURI) 계정이다. 개발자 계정은 테스트 키만 다룬다.

### 배포 Compose에서 기동 가드까지의 합성 검증 (#32)

`backend/`에서 Docker Compose CLI로 아래 명령을 실행한다. `version` 명령으로 실행 가능 여부를 확인하고, 실제 `config --no-env-resolution --format json` 실행으로 렌더링을 검증한다. 로컬에서 독립 CLI를 사용하면 `TEST_DOCKER_COMPOSE_BINARY`에 실행 파일을 지정한다. CLI가 없으면 로컬은 건너뛰며 CI는 실패한다.

```bash
./gradlew :service:payment-service:cleanTest :service:payment-service:test --tests '*PaymentDeploymentTossStartupGuardTest' --no-build-cache
```

합성 env 파일로 dev·prod의 `docker compose config`를 렌더링한 뒤 선택 서비스의 환경변수를 실제 Spring YAML과 최소 기동 컨텍스트에 전달한다. `TOSS_SECRET_KEY`가 누락되거나 비면 Compose에서 거절한다. dev의 테스트 키와 prod의 라이브 키는 기존 가드를 통과하고 반대 조합은 Spring 시작 단계에서 거절한다. 오류에는 합성 키 원문이 포함되지 않는지 확인한다.

최소 컨텍스트는 결제 서비스의 기존 빈 팩터리 메서드로 Toss 기동 가드를 등록하고 설정 프로퍼티를 바인딩한다. Compose 컨테이너, 실제 Vault, DB, 결제사 클라이언트와 API는 실행하지 않는다.

## 3. 결제 승인 흐름 (필수)

```text
[FE] 주문서                [order-service]            [payment-service]                 [Toss]
  │ POST /orders ─────────────▶ 주문 생성(PENDING_PAYMENT)
  │                            금액 서버 계산 · 재고 선점
  │ POST /payments ─────────────────────────────────▶ 결제 준비(READY)
  │                                                    주문 금액 조회(internal) · pgOrderId 발급
  │ ◀──────────────── pgOrderId, amount, orderName ──┘
  │ 결제위젯 requestPayment(pgOrderId, amount) ─────────────────────────────────────▶ 인증
  │ ◀── successUrl?paymentKey&orderId&amount ──────────────────────────────────────┘
  │ POST /payments/confirm ─────────────────────────▶ ① 소유자·금액·상태 검증
  │                                                   ② READY → IN_PROGRESS (낙관적 락)
  │                                                   ③ 승인 요청 (Idempotency-Key) ───▶ 승인
  │                                                   ④ DONE 기록 + payment-approved outbox ◀──┘  (같은 트랜잭션, #308 PR-A1)
  │                            ◀── Kafka payment-approved ──┘  (릴레이 · 키 orderId)
  │                            ⑤ 결제 재조회(internal) · 선점 확정 · PAID 전이 (#308 PR-B · C1 · C2)
  │                            ⑥ order-paid / order-payment-rejected 회신 ──▶ order_synced 기록 (#308 PR-C3)
```

### 3-1. 금액은 서버가 정하고 서버가 검증한다

- 결제 금액은 **order-service 가 계산한 주문 금액**이다. 프론트가 보낸 금액을 믿지 않는다.
- successUrl 로 돌아온 `amount` 는 **변조될 수 있다.** 승인 요청 전에 `payment.amount` 와 `currency` 가 일치하는지
  확인하고, 다르면 **승인 요청을 보내지 않고** 거절한다 (400 `PAYMENT_008`). 이 경우는 보안 경고 로그(결제 · 회원 아이디만)로 남긴다.
- 쿠폰·배송비·할인이 바뀌어 주문 금액이 달라졌으면 결제 준비를 새로 받는다 (기존 READY 는 ABORTED).

### 3-1-1. 토스 승인 계약 확인 (2026-11-02)

- `POST /v1/payments/confirm` 요청 본문은 `paymentKey`(최대 200자), `orderId`(6~64자), `amount`가 필수다. 결제 인증 후 **10분 안에** 승인하지 않으면 인증이 만료된다. 이 10분은 HTTP read timeout 10초나 우리 주문의 `paymentDueAt`과 다른 제한이다.
- 토스 `orderId`는 영문 대소문자·숫자·`-`·`_`·`=`를 허용한다. 현재 `pgOrderId`는 결제 시도 ID의 숫자 문자열이므로 허용 범위 안에 있다. `successUrl`의 `paymentKey`·`orderId`·`amount`는 서버에 저장한 시도와 대조한 뒤 승인한다.
- 토스 `Idempotency-Key`는 최대 300자이고 최초 요청일부터 15일간 유효하다. 같은 승인 시도에서는 같은 키를 유지하고, 그 뒤의 복구는 PG 조회와 우리 결제 기록으로 판정한다. 주문번호 조회 `GET /v1/payments/orders/{orderId}`는 결제위젯 키(`gsk`)로 호출할 수 없다. 현재 `TossPaymentGatewayAdapter#inquire`는 주문번호 조회를 사용하므로 #15 재조회 구현에서는 키 종류를 확인하고 `gsk`일 때 결제키 조회를 사용해야 한다.

근거: [토스 코어 API](https://docs.tosspayments.com/reference), [인증 및 멱등키](https://docs.tosspayments.com/reference/using-api/authorization).

### 3-2. 중복 승인 방지 — 두 겹으로 막는다

1. **우리 상태**: `READY → IN_PROGRESS` 전이를 낙관적 락(`@Version`) 또는 조건부 UPDATE 로 한 번만 성공시킨다.
   이미 `IN_PROGRESS`/`DONE` 이면 PG 를 다시 부르지 않는다 — `DONE` 은 현재 상태를 돌려주고, `IN_PROGRESS` 는 409 `PAYMENT_007`(처리 중) 이다(§3-4).
2. **PG 멱등 키**: 승인·취소 요청에 `Idempotency-Key` 헤더를 싣는다. 값은 우리 결제 시도 ID 처럼 재시도해도
   같은 값이어야 한다 — 요청마다 새 UUID 를 만들면 멱등이 아니다.

### 3-3. 트랜잭션 경계

- **PG 호출을 DB 트랜잭션 안에 두지 않는다** (`architecture-guide.md` §3 Facade 예외).
  - ② 상태 전이 → 커밋 → ③ PG 호출(트랜잭션 밖) → ④ 결과 기록 → 커밋
- PG 승인 성공 후 ④ 의 DB 저장이 실패해도 결제는 이미 일어났다. 그래서 ② 에서 남긴 `IN_PROGRESS` 기록이
  복구의 단서가 된다 (§5).

### 3-4. 고객 API 계약 (#14 c2)

고객 전용(`hasRole('CUSTOMER')`)이고 회원은 토큰 주체다. 구현은 `PaymentWebController` → `PaymentWebFacade`(트랜잭션 `NEVER`) →
`OrderSummaryProcessor`(order-service, 트랜잭션 없음) · `PaymentProcessor`(메서드마다 트랜잭션) · `PaymentGatewayProcessor`(토스, 트랜잭션 없음)다.

**운영 결제 게이트** — `payment.enabled`(기본 **false**, 닫힌 기본값). 공통 `application.yml` 은 false, `application-local.yml` · `application-dev.yml`(토스 테스트 키 환경)만 true 이고
prod 는 프로파일 yml 이 없어 false 다. 꺼져 있으면 결제 준비 · 승인 모두 DB · PG · order 를 부르기 전에 503 `PAYMENT_015`("지금은 결제를 받을 수 없습니다.")다 —
상태 조회는 막지 않는다. **운영에서 켜는 조건은 #308(결제 완료 → 주문 반영)과 #15(UNKNOWN 재조회 · IN_PROGRESS 정체 복구 · 되돌린 READY 정리)가 모두 들어온 뒤**다.
그 전에 열면 돈은 빠졌는데 주문은 결제 대기로 남고, 미확정 결제를 확정할 경로도 없다(§4 · §6).
게이트를 켠 인스턴스는 outbox 테이블(`payment.outbox` · `payment.shedlock`)이 없으면 기동하지 않는다(#308, §6) — 운영 DDL 이 먼저다.
환경변수 `PAYMENT_ENABLED=true` 로도 켤 수 있지만, 운영(prod)에서는 위 두 이슈가 머지되기 전에 넣지 않는다 — 배포 env · Vault 에 이 키를 두지 않는다.
승인 직전 주문 재확인(아래 3번 표 뒤)과 PG 승인 사이에 주문이 만료 · 취소되는 좁은 경합은 남는다 — 재선점 · 자동 전액 취소로 받는 것은 #308 의 몫이다.
재선점은 `EXPIRED` 주문만 한다 — 고객이 결제 전 취소한 `CANCELED` 주문(#16)은 확정 · 재선점 없이 거절하고 전액 취소한다. 확정 뒤 주문 반영이 `CANCELED` 에 지면
결제 후 복원(`stock-restorations`)으로 재고를 되돌린다(`order-flow-guide.md` §1-1).

| API | 성공 | 응답 |
|-----|------|------|
| `POST /api/v1/payments` `{orderId}` | 201 새 결제 시도 · 200 기존 활성 시도 | `PaymentPrepareResponse` — 아래 칸 + 주문의 `paymentDueAt` |
| `POST /api/v1/payments/confirm` + `Idempotency-Key`(UUID) `{paymentKey, pgOrderId, amount{amount, currency}}` | 200 — DONE · FAILED · UNKNOWN | `PaymentResponse` |
| `GET /api/v1/payments/{paymentId}` | 200 | `PaymentResponse` |

`PaymentResponse` 칸: `paymentId` · `orderId` · `pgOrderId`(문자열), `status`(metadata), `amount`, `orderName`, `method`(metadata | null), `easyPayProvider` | null,
`approvedAt` | null, `failure{code, message}` | null(FAILED 만).
`failure.code`는 기존 결제사 코드이고 `failure.message`는 코드·PG 원문·저장 시점과 무관하게 "결제를 완료하지 못했습니다. 다른 결제 수단으로 다시 시도해 주세요."다(#440).
과거 저장된 원문도 고객 준비·승인·조회 응답에는 싣지 않는다. 저장된 진단 정보는 바꾸지 않으며 FAILED 외에는 failure가 null이다.
 결제키 · 미확정 이유 · 주문 반영 여부 · 승인 시작 시각 · 고객 멱등 키는 내리지 않는다.

**결제 준비** — 업무 키는 주문 아이디 + 주문당 활성 결제 시도 하나(`uk_payment_active_order_id`)라 `Idempotency-Key` 를 받지 않는다.

1. order-service 주문 요약(`GET /internal/v1/orders/{orderId}/payment-summary?memberId=`, 서비스 토큰)을 트랜잭션 밖에서 받는다.
   없거나 남의 주문 404 `PAYMENT_002` → 결제 대기(`PENDING_PAYMENT`) 아님 409 `PAYMENT_003` → **KRW 아님 409 `PAYMENT_005`**(USD 는 #20) →
   **결제 기한까지 `payment.prepare.min-remaining`(기본 10분)보다 적게 남음 409 `PAYMENT_004`** — 고객이 인증을 마치기 전에 주문이 정리되는 창을 줄인다.
2. 활성 시도 규칙:
   - 없음 → 새 READY(201).
   - READY 이고 금액 · 주문명이 요약과 같다 → 그대로(200, 저장 없음). 결제키가 있는 되돌린 READY 는 금액만 같으면 그대로다.
   - READY · 결제키 없음 · 금액이나 주문명이 다르다 → 같은 트랜잭션에서 ABORTED(`AMOUNT_CHANGED` · 주문명만 다르면 `REPREPARED`) + 새 READY(201).
   - READY · 결제키 있음 · 금액이 다르다 → 409 `PAYMENT_012` — 이전 결제키가 승인됐을 수 있어 조회 없이 버리지 않는다(§5 되돌린 READY).
   - IN_PROGRESS · UNKNOWN · DONE 등 → 그 시도를 그대로(200).
3. 저장이 활성 슬롯 · 버전에서 겹치면 새 트랜잭션에서 다시 읽어 위 규칙으로 답할 수 있으면 200, 아니면 409 `PAYMENT_012`(잠시 뒤 재시도).

**결제 승인** — 멱등은 `api-design-guide.md` §6 그대로다: **고객 `Idempotency-Key` 를 결제 행(`approval_idempotency_key`)에 기록**하고 `(member_id, approval_idempotency_key)`
유니크 키(`uk_payment_member_approval_key`)가 키의 결과를 가리킨다. 별도 멱등 테이블을 두지 않는다 — 결과가 곧 결제 행의 현재 상태다. 토스에 싣는 PG 멱등 키(결제 시도 아이디, §3-2)와 다르다.

1. PG 주문번호로 회원의 결제 시도를 읽는다 — 없거나 남의 것 404 `PAYMENT_001`.
2. 이 회원이 이 키로 **다른** 결제 시도의 승인을 시작했으면 409 `PAYMENT_014`.
3. READY 가 아니면 저장 없이 답한다.

   | 현재 상태 | 같은 키 | 다른 키 |
   |-----------|---------|---------|
   | DONE · UNKNOWN (취소 계열 PARTIAL_CANCELED · CANCELED · WAITING_FOR_DEPOSIT 도 이 줄) | 같은 결제키 · 같은 금액 · 통화 → 200 현재 상태 · 다른 결제키 → 409 `PAYMENT_014` · 같은 결제키인데 금액 · 통화가 다름 → 409 `PAYMENT_014` + 보안 경고 | 같은 결제키 → 200 현재 상태(새 키로 재확인) · 다른 결제키 → 400 `PAYMENT_009` + 보안 경고 |
   | FAILED | 같은 결제키 → 200 현재 상태 · 다른 결제키 → 409 `PAYMENT_014` | 409 `PAYMENT_006` — 결제 준비부터 다시 |
   | IN_PROGRESS | 409 `PAYMENT_007` | 409 `PAYMENT_007` |
   | ABORTED · LATE_APPROVED | 409 `PAYMENT_006` | 409 `PAYMENT_006` |
4. READY 면 금액 · 통화를 대조한다 — 다르면 PG 를 부르지 않고 400 `PAYMENT_008` + 보안 경고(§3-1).
   이어서 **주문을 다시 확인한다**(order-service, 트랜잭션 밖) — 결제 준비 뒤 주문이 취소 · 만료 · 결제됐을 수 있다. 없음 404 `PAYMENT_002` · 결제 대기 아님 409 `PAYMENT_003` ·
   `now >= paymentDueAt` 409 `PAYMENT_004`(여기서는 `min-remaining` 이 아니라 기한 경과만) · order 장애 503 `PAYMENT_011` · 주문 금액 · 통화가 결제 시도와 다름 409 `PAYMENT_012` + error 로그
   (주문 금액은 불변이라 결함 신호). 어느 쪽이든 PG 를 부르지 않고 결제 행을 바꾸지 않는다 — READY 그대로 두고 정리는 #15 다. 3번에서 끝나는 요청(READY 가 아님)은 order 를 부르지 않는다.
5. READY → IN_PROGRESS + 결제키 + 고객 키를 저장해 커밋한다. 되돌린 READY 에 다른 결제키 · 다른 시도의 결제키(`uk_payment_payment_key`)는 400 `PAYMENT_009` + 보안 경고,
   키 유니크 충돌은 409 `PAYMENT_014`, 버전 충돌(동시 승인)은 새 트랜잭션에서 다시 읽어 3번 표대로(대개 409 `PAYMENT_007`).
6. 트랜잭션 밖에서 토스 승인(§4-1).
7. 결과를 새 트랜잭션에서 기록한다 — Approved → DONE(금액 · 결제키가 어긋나면 UNKNOWN `APPROVAL_MISMATCH`), Rejected → FAILED, Unknown → UNKNOWN, NotSent → READY 로 되돌림.
   버전 충돌(재조회 · 웹훅이 먼저)은 다시 읽은 현재 상태 200, 그 밖의 저장 실패는 500 `PAYMENT_013`(상태 조회로 확인 — IN_PROGRESS 행이 복구 단서다).
8. DONE · FAILED · UNKNOWN 은 200, READY(보내지 못함)는 503 `PAYMENT_010` + `Retry-After: 5` — 청구가 없었으니 같은 본문으로 다시 보낸다.
   되돌린 READY 는 같은 결제키면 새 키로 와도 다시 시작한다(5번이 키를 새로 기록한다).

| 코드 | HTTP | 뜻 |
|------|------|----|
| `PAYMENT_001` | 404 | 결제 정보 없음(타인 소유 포함) |
| `PAYMENT_002` | 404 | 주문 없음(타인 소유 포함) |
| `PAYMENT_003` | 409 | 결제할 수 없는 주문 상태 |
| `PAYMENT_004` | 409 | 결제 기한이 임박했거나 지남 |
| `PAYMENT_005` | 409 | 지원하지 않는 통화(KRW 만) |
| `PAYMENT_006` | 409 | 이미 끝난 결제 시도(FAILED · ABORTED · LATE_APPROVED) — 다시 준비 |
| `PAYMENT_007` | 409 | 승인 처리 중 |
| `PAYMENT_008` | 400 | 결제 금액 불일치 |
| `PAYMENT_009` | 400 | 결제키 불일치 |
| `PAYMENT_010` | 503 + `Retry-After` | 결제사에 연결하지 못함(청구 없음, 같은 요청 재시도) |
| `PAYMENT_011` | 503 + `Retry-After: 10` | 주문 정보를 잠시 불러올 수 없음 |
| `PAYMENT_012` | 409 | 결제 요청이 겹침 — 잠시 후 재시도. 번역되지 않은 도메인 예외의 마지막 안전망도 이 코드다(error 로그) |
| `PAYMENT_013` | 500 | 승인 결과 기록 실패 — 상태 조회로 확인 |
| `PAYMENT_014` | 409 | 같은 `Idempotency-Key` 로 다른 결제 승인을 요청할 수 없음 |
| `PAYMENT_015` | 503 | 운영 결제 게이트가 닫혀 있음(`payment.enabled=false`) — 지금은 결제를 받을 수 없음 |
| `PAYMENT_100` | 400 | 요청 값 오류(폴백) |
| `PAYMENT_101` · `102` | 400 | `orderId` 필수 · 양수 |
| `PAYMENT_103` · `104` | 400 | `paymentKey` 필수 · 1~200자 |
| `PAYMENT_105` · `106` · `107` | 400 | `pgOrderId` 필수 · 6~64자 · 영문 · 숫자 · `-` · `_` |
| `PAYMENT_108` | 400 | `amount` 필수 |
| `PAYMENT_109` · `110` | 400 | `amount.amount` 필수 · 양수 |
| `PAYMENT_111` · `112` | 400 | `amount.currency` 필수 · 대문자 3자 |
| `PAYMENT_113` · `114` | 400 | `Idempotency-Key` 헤더 필수 · UUID 형식 (`fieldErrors[0].field` = 헤더 이름) |
| `PAYMENT_115` | 400 | internal 결제 조회(`GET /internal/v1/payments/{paymentId}`)의 `paymentId` 양수 아님 (§6) |
| `PAYMENT_123` | 400 | internal 무환불 판정(`.../cancellations/{claimId}/void`)의 `claimId` 양수 아님 (§8-1). 같은 요청의 본문 `orderId` 는 `101` · `102`, 금액 · 통화는 `110` · `111` |
| `PAYMENT_124` | 400 | internal 외부 확인 환불 기록(`.../cancellations/{claimId}/external-refund`)의 `channel` 누락 · `PG` · `OFF_PG` 밖의 값 (§8). 나머지 필드 · 경로는 `123` 과 같은 코드 |
| `PAYMENT_198` · `199` | 400 | 파라미터 형식(결제 아이디 등) · 필수 파라미터 누락 |

- 응답 메시지는 언제나 오류 코드의 고정 문구다 — 핸들러는 예외 메시지가 아니라 `errorCode.getMessage()` 를 싣는다.
- **운영 DDL** (#14 — `approval_idempotency_key` 칸 · `uk_payment_member_approval_key` · `ck_payment_approval_key_payment_key`)은 배포 전에 적용한다. dev 도 수동 적용한다 —
  `ddl-auto=update` 는 칸은 더하지만 기존 테이블에 check · unique 제약을 만들지 않는다.
- #440: 게이트웨이 결제 쓰기는 회원당 기본 분당 6회 · 순간 3회이며 초과 시 하류 호출 전에 429 `GATEWAY_006` + `Retry-After: 10`이다 (`security-guide.md` §7-3).
  웹훅 경로는 이 버킷에서 제외하고 결제 상태 GET 폴링은 세지 않는다. `PAYMENT_011`의 `Retry-After: 10`은 클라이언트 재요청 간격 안내이며
  서킷 복구나 승인 성공을 보장하지 않는다. 자동 승인 재시도를 추가하지 않으며 `PAYMENT_010`의 기존 Retry-After 처리와 별개다.
- order-service 요약 호출은 서킷 `order-service`(4xx 는 `ignore-exceptions`)로 감싸고, 404 `ORDER_001` 만 "주문 없음" 이다. 다른 4xx · 401 `SECURITY_007` · 응답 계약 위반
  (아이디 불일치 · 금액 0 이하 · 모르는 통화 · 주문명 비었거나 100자 초과 · 기한 없음) · 5xx · 타임아웃 · 서킷 오픈은 503 `PAYMENT_011` 이다(`OrderInternalResponseSupport`).
- 도메인 예외 메시지 · 결제키 · 원인 예외 메시지는 응답 · 로그에 싣지 않는다. 5xx 로그는 코드와 `causeType` 만이다(`coding-conventions.md` §8). 요청 DTO · 명령의 `toString` 은 결제키 앞 8자만 남긴다.

### 어드민 결제 목록 (#15)

운영자는 `GET /api/v1/admin/payments`로 기존 결제 상태(UNKNOWN 포함) · 주문 아이디 · 주문 성공 회신 여부를 조합해 페이지 조회한다.
계약은 `api-design-guide.md` §2-15이며 `AdminAuthority.SETTLEMENT_READ`(ADMIN · OWNER)만 연다 — MANAGER · STAFF 는 게이트웨이를 지나도 메서드에서 403 이다(`security-guide.md` §3-1). 결제 시도 원금·상태·시각과 미확정 이유·주문 회신 거절 코드를 읽기만 하고, 결제키·고객 멱등 키·PG 원문·회원 개인정보를 싣지 않는다.
미확정 이유는 해결된 결제에도 이력으로 남을 수 있다. `orderSynced=false` 전체가 복구 대상은 아니며 DONE + false 중 null 거절 코드는 회신 미확인, 코드가 있으면 주문 거절 회신이다.
`status=REFUND_FAILED`는 조회 전용 **취소거절 이력** 필터다. PG 취소가 확정 거절된 원장(`payment_cancel.status=REJECTED`)이 하나 이상 있는 결제를 조회한다.
실제 결제 상태를 새로 만들지 않으며 응답의 `status`는 DONE · CANCELED 등 저장된 결제 상태 metadata 그대로다. PENDING 미확정은 이 필터에 포함하지 않는다.
다른 클레임의 후속 취소가 성공해 CANCELED가 되어도 거절 이력이 있으면 포함한다. 현재 미처리 환불이나 재시도 필요 여부를 판정하지 않는다.
중복 거절 원장이 있어도 결제는 한 번만 반환하며 `orderId` · `orderSynced`와 AND로 조합한다. 기존 목록 · count 두 질의에 같은 상관 EXISTS를 적용하고
`idx_payment_cancel_payment_id`를 사용 가능한 기존 인덱스로 유지한다. 새 DDL · PG 조회 · 승인/취소 재시도 · 주문 이벤트 재발행은 없다.
FE는 새 필터를 "취소거절 이력"으로 표시하고 응답 상태를 그대로 사용한다. 계약 검토자는 `seonghoho`다. 자동 복구 · 웹훅 · 알림은 후속이다.

**외부 확인 환불 표시 (#693 PR C)** — 우리 PG 취소 호출 밖에서 확인해 기록한 환불(`EXTERNAL_PG_REFUNDED` · `OFF_PG_REFUNDED`, 아래 "취소 원장 상태와 두 합계")을 목록에서 본다.

- `status=EXTERNAL_REFUNDED` 는 `REFUND_FAILED` 와 같은 조회 전용 **이력 필터**다. 외부 확인 환불 원장이 하나 이상 있는 결제를 조회한다. 실제 결제 상태가 아니며
  응답 `status` 는 저장된 결제 상태 그대로다 — `OFF_PG_REFUNDED` 는 결제 상태에 반영하지 않으므로 PG 밖 환불만 있는 결제는 DONE 으로 보인다.
  상태 집합은 도메인 `PaymentCancel.Status#refundedExternally()` 하나로만 정한다. 같은 상관 EXISTS 를 목록 · count 에 적용한다.
- **`REFUND_FAILED` 의 예외** — 거절 원장(`REJECTED`)이 외부 확인 환불로 바뀌면 그 행은 더 이상 거절 이력이 아니므로 `REFUND_FAILED` 에서 **저절로 빠진다.**
  "거절 이력은 지우지 않는다"는 위 규칙은 다른 클레임의 후속 성공 · 현재 결제 상태에 대한 것이고, 같은 원장 행의 상태가 바뀐 경우는 예외다.
  같은 결제에 거절 행이 남아 있으면(다른 클레임) 두 필터에 모두 나온다.
- 항목 `externalRefund` = `{pgAmount, offPgAmount, unreconciledOffPgAmount}`(각각 `{amount, currency}`), 외부 확인 환불 원장이 없으면 null. `pgAmount` 는 `EXTERNAL_PG_REFUNDED` 합(PG 잔액이
  줄었다), `offPgAmount` 는 `OFF_PG_REFUNDED` 합(PG 잔액 · 결제 상태 무관)이고 없는 채널은 0 이다. 우리 PG 취소 성공(`SUCCEEDED`)은 넣지 않는다 — §8-1 의
  `pgCanceled` · `refundedTotal` 과 다른 값이며, `amount`(결제 시도 원금)에서 빼지 않는다. 필터와 무관하게 모든 항목에 싣는다.
  `unreconciledOffPgAmount` 는 `offPgAmount` 가운데 **결제사 대조 없이** 기록한 몫이다(#879, 아래 "대조 없는 환불 기록"). `offPgAmount` 에 이미 들어 있으므로 더하지 않는다.
- 집계는 **페이지 단위 한 번**이다 — 목록의 결제 아이디(최대 100개)로 `payment_cancel` 을 `payment_id IN (...)` · 외부 확인 환불 상태로 거르고
  결제 · 상태 · 통화별 GROUP BY 한 문장(`idx_payment_cancel_payment_id`, 대조 없는 기록의 근거는 claimId PK 로 LEFT JOIN). 빈 페이지면 질의하지 않는다. 그래서 목록은 최대 3회 질의(목록 · count · 집계)이며 같은
  읽기 스냅숏(REPEATABLE_READ)이다. 원장 통화가 결제 통화와 다르면 데이터 오류라 조용히 넘기지 않고 실패한다(`PaymentCancelLedger` 와 같은 태도).

### 리포트용 정상 승인 집계 internal (#550)

`GET /internal/v1/payments/approval-summary?from=&to=`는 `SERVICE_operations-service`만 호출한다(`@Hidden`, `Cache-Control: no-store`).
필수 시각은 Instant로 바인딩하며 UTC `[from, to)`를 조회한다. `from < to`, 최대 31일(정확히 31일 허용)이다.
응답 봉투의 `dataBody`는 `{from, to, groups:[{method(metadata), approvalCount, grossApprovedAmount:{amount, currency}}]}`다.
통화 · 결제수단 코드 오름차순이며 빈 결과는 `groups:[]`다. 금액은 최소 화폐 단위 long이고, 통화는 금액 객체 안에 한 번만 둔다.
결제키 · 주문/회원/결제 식별자 · 원문 진단값을 포함하지 않는다. FE 직접 계약 변경은 없다.

- `approvedAt >= from AND approvedAt < to`, `status IN (DONE, PARTIAL_CANCELED, CANCELED)`, `failureCode IS NULL AND abortReason IS NULL`인
  결제 시도를 통화 · 결제수단별 단일 SQL로 센다. `createdAt` · `updatedAt` · 주문 반영 여부는 조건이 아니다.
- `grossApprovedAmount`는 최초 정상 승인 원금의 합계다. 부분 · 전액 취소 뒤에도 유지하며 `LATE_APPROVED`와 늦은 승인 뒤 `CANCELED`는 두 원인 경로 모두 제외한다.
  현재 취소 시각이 없어 취소일 집계는 제공하지 않는다. 이 값은 주문 매출 · 순매출 · 환불액 · 정산액이 아니다.
- DB에서 decimal로 합산하고 `BigDecimal.longValueExact()`로 변환한다. long 합계 범위를 넘으면 요청 전체가 500 `PAYMENT_020`으로 실패하며 부분 그룹은 반환하지 않는다.
  고정 조건 조회지만 decimal 합계 · 건수 · 그룹 키의 타입을 같은 표현식으로 선택하고 추출하기 위해 이 집계는 QueryDSL custom 저장소를 유지한다.
  정적 JPQL 우선 규칙의 국소 예외이며 H2 · PostgreSQL에 같은 집계 계약을 실행해 DB별 합산 타입 차이를 검증한다.
- 시작 필수/형식은 400 `PAYMENT_118/119`, 종료 필수/형식은 `PAYMENT_120/121`, 역순 · 같은 시각 · 31일 초과는 `PAYMENT_122`다.
  다른 서비스는 403, 사용자 토큰 · 익명은 internal 인증 단계에서 401이다.
- 읽기 전용 트랜잭션 timeout 2초와 query timeout 2,000ms를 사용한다. 새 락 · 엔티티 · DDL은 없다.
  `approvedAt` 인덱스가 없어 31일 제한이 스캔 행 수를 제한하지는 않는다. 운영 데이터로 실행계획 · 지연 · timeout 빈도를 측정한 뒤 후속 인덱스를 검토한다.
  UNKNOWN 복구 등으로 정상 승인 사실이 나중에 확정되면 같은 과거 구간 결과가 달라질 수 있다. operations 리포트 연결은 #220 후속이다.

## 4. 결과 미확정(UNKNOWN) 처리

PG 호출이 **타임아웃·5xx·서킷 오픈**으로 끝나면 승인 여부를 모른다. 이것을 "실패" 로 처리하면 안 된다 —
고객 카드에서는 돈이 빠졌는데 우리는 실패로 보고 주문을 취소하게 된다.

| PG 응답 | 우리 상태 | 고객 응답 |
|---------|-----------|-----------|
| 승인 성공 | `DONE` | 결제 완료 |
| 명확한 거절 (4xx, 한도 초과·카드 거절 등) | `FAILED` (+ PG 오류 코드) | 실패 사유 표시, 재시도 가능 |
| 타임아웃 · 5xx · 서킷 오픈 | **`UNKNOWN`** | "결제 확인 중" — 몇 초 뒤 상태 조회 |

- `UNKNOWN` 은 스케줄러가 **PG 조회 API 로 재조회**해서 `DONE` 또는 `FAILED` 로 확정한다.
  - 재조회 · 오래된 IN_PROGRESS 복구 · 되돌린 READY 정리는 아래 §4-2의 별도 복구 게이트로 켠다. 기본 비활성이며 운영 결제 개방 조건(#308 · 취소/이상 조치 경로)은 별도다.
- 서킷이 열렸을 때 confirm 을 아예 보내지 않았다면 `READY` 로 되돌릴 수 있다. **보냈는지 모르면 UNKNOWN 이다.**

### 4-1. 토스 승인 응답 분류 (#14 — `TossPaymentsResponseSupport` 가 정본)

어댑터는 예외를 던지지 않고 `PgApprovalQueryResult` 네 가지 중 하나를 돌려준다. 애매하면 언제나 `Unknown` 쪽이다.

| 토스 결과 | 포트 결과 | 결제 상태 |
|-----------|-----------|-----------|
| 2xx + `status=DONE` + 주문번호 · 통화 · 금액 · `approvedAt` 해석 성공 | `Approved` | `DONE` (금액 · 결제키 대조는 도메인) |
| 2xx 인데 위 조건 중 하나라도 어긋남(형식 오류 포함) | `Unknown(CONTRACT)` | `UNKNOWN` |
| 승인 오류표의 "처리 전 거절" 코드(4xx — 카드 거절 · 한도 초과 · 잘못된 요청 · `FORBIDDEN_REQUEST` 등) | `Rejected` | `FAILED` |
| 오류표에 없는 4xx 코드 · 코드 없는 4xx | `Unknown(CONTRACT)` | `UNKNOWN` |
| 409 · `ALREADY_PROCESSED_PAYMENT` · `ALREADY_PROCESSING_REQUEST` · `DUPLICATED_ORDER_ID` | `Unknown(ALREADY_PROCESSED)` | `UNKNOWN` |
| 일시 오류 코드(`PROVIDER_ERROR` · `CARD_PROCESSING_ERROR`) · 429 · 5xx · 타임아웃 · 보낸 뒤 연결 끊김 | `Unknown(SERVER_ERROR / TIMEOUT)` | `UNKNOWN` |
| 401 · `UNAUTHORIZED_KEY` · `INVALID_API_KEY` · `INCORRECT_BASIC_AUTH_FORMAT` · 연결 거부 · DNS 실패 · 서킷 오픈 | `NotSent` | `READY` 로 되돌림(결제키 유지) |

- 거절 코드 목록은 `TossPaymentsResponseSupport.REJECTION_CODES` 한 곳이고, 토스 core API "결제 승인" 오류표(2026-10 스크랩)에서 뽑았다.
  판정은 HTTP status 가 아니라 코드로 한다. 토스가 오류표에 코드를 더하면 그 코드는 목록에 넣기 전까지 `UNKNOWN` 으로 쌓인다 — 돈 쪽으로 안전한 기본값이다.
- 조회(`GET /v1/payments/{paymentKey}` · `/v1/payments/orders/{orderId}`)는 `ABORTED` · `EXPIRED` 만 `Failed`, `READY` · `IN_PROGRESS` 는 `Pending`,
  404 `NOT_FOUND_PAYMENT` 는 `NotFound`, 취소 · 입금 대기 계열은 `Unknown(MANUAL_REVIEW)` 다. 403 `FORBIDDEN_CONSECUTIVE_REQUEST` · 429 · 5xx 는 `Unknown(SERVER_ERROR)`,
  응답의 결제키 · 주문번호가 요청과 다르면 `Unknown(CONTRACT)` 다.
- 승인 · 조회의 `Approved` 는 토스 `isPartialCancelable` 을 `PaymentApproval.partialCancelable` 로 옮긴다(#684, §8 "부분 취소 가능 여부"). 승인 판정에 쓰지 않는 칸이라
  DTO 는 타입을 고정하지 않고(`Object`), boolean 이 아니거나 칸이 없으면 null(모름) · WARN(타입만)이다 — 이 칸 때문에 승인이 `Unknown(CONTRACT)` 로 가지 않는다.

- Feign 재시도는 끈다(`Retryer.NEVER_RETRY`). 같은 결제 시도는 언제나 같은 `Idempotency-Key`(결제 시도 id)로 보내므로,
  토스는 15일 동안 첫 응답을 그대로 돌려준다 — 재승인에 `Approved` 가 다시 와도 오류가 아니라 멱등 성공이다.
- 서킷은 5xx · 429 · 타임아웃 · 연결 실패만 실패로 센다. 4xx 거절은 세지 않는다.
- **되돌린 `READY` 를 버릴 근거는 결제키 단위 조회(`GET /v1/payments/{paymentKey}`)의 `Failed` 뿐이다.** 주문번호 조회는 같은 주문번호로 재인증한
  다른 결제키를 돌려줄 수 있고, `NotFound` 는 미승인 증거가 아니다.
  `PaymentInquiry.Failed` 는 결제키를 싣고, `abortAfterInquiry` 는 결제키가 다르면 전이 예외, `resolve(Failed)` 는 결제키가 다르면 `PaymentApprovalMismatchException` 이다
  — 다른 결제키의 실패로 `FAILED` 를 확정하면 이 결제키의 승인을 놓친다. 불일치는 Processor 가 사람 확인(`flagForManualReview`)으로 돌린다.

### 4-2. 결제 미확정 복구 (#15, S2)

복구는 `payment.recovery.enabled=false`가 기본이다. 신규 결제 게이트(`payment.enabled`)와 독립이므로 새 청구를 닫고 기존 기록만 복구할 수 있다.
복구를 켜면 승인 결과 저장에 필요한 outbox 스키마도 기동에서 검사한다. 스케줄러는 UseCase만 부르고, Facade는 트랜잭션을 열지 않는다.
짧은 건별 트랜잭션 → PG 결제키 조회(트랜잭션 밖) → 새 결과 기록 트랜잭션 순서다. 승인 API·주문 호출·DONE 미회신 재전송은 하지 않는다.

| 설정 (`payment.recovery`) | 기본 | 규칙 |
|---|---|---|
| `initial-delay` · `fixed-delay` | 각 1분 | 양수, 완료 뒤 지연이므로 PG가 느리면 실제 주기도 길어진다 |
| `unknown-inquiry-after` | 1분 | approval_started_at 기준 최초 대기 |
| `stale-in-progress-after` | 5분 | 이 시각까지 IN_PROGRESS인 건을 UNKNOWN(STALE_IN_PROGRESS)으로 커밋하고 조회 |
| `returned-ready-after` | 10분 | 결제키가 있는 READY의 조회 시작 |
| `manual-review-after` | 24시간 | 세 상태별 조회 대기 이상인 양수. 조회 횟수 제한이 아닌 자동 복구 시간 예산 |
| `page-size` · `max-pages-per-status-per-tick` | 10 · 1 | 각각 1~100 · 1~10 |

- UNKNOWN(MANUAL_REVIEW 제외), IN_PROGRESS, READY(결제키 있음)를 각각 `(approval_started_at, id)` 오름차순 keyset으로 읽는다.
  cutoff는 tick 시작에 고정한다. 상태별 커서는 다음 tick에도 유지하고 끝이면 다음 tick에서만 처음으로 돌아간다. 한 tick에서 wrap해 같은 행을 반복 조회하지 않는다.
  기본 tick당 후보·PG 조회는 각각 최대 30건(설정 상한은 3 × page-size × max-pages)이다. 재시도 행이 앞에 남아도 뒤 후보가 굶지 않게 한다.
- 로컬 중복 실행을 막는다. 다중 인스턴스의 PG 읽기 중복은 가능하며 한도는 인스턴스별이다. 저장·승인 이벤트의 중복은 @Version과 동일 트랜잭션으로 막는다.
- 건별로 상태·시간·수동확인 제외를 다시 검사한다. PG 조회 후 현재 기록이 조회 전 스냅숏(버전·상태·키·주문번호·금액/통화·주문/회원 등)과 달라지면 오래된 응답은 버린다.
  이미 DONE이면 저장·이벤트 0건이다. PG에는 회원 ID가 없으므로 회원 소유를 PG가 검증한다고 주장하지 않는다. 저장된 시도와 동일 버전의 대응을 확인한다.
- `inquireByPaymentKey`가 요청 결제키·주문번호와 응답을 대조하고 도메인이 키·금액·통화를 검증한다. DONE은 반드시 `PaymentProcessor.saveApproved`를 거쳐 outbox와 원자적으로 저장한다.
  기록/outbox 실패 시 함께 롤백하며 다음 스캔에서 조회로 복구한다. 낙관적 락 충돌은 롤백된 트랜잭션 밖에서 처리하고 뒤 후보는 계속 진행한다.
- READY에서 승인 확인 시 원래 승인 시작 시각·키·nullable 고객 멱등 키를 보존해 UNKNOWN(ALREADY_PROCESSED) → resolve → DONE으로 한 번에 기록한다.
  복구를 위해 `startApproval`을 호출하거나 새 고객 멱등 키·승인 시작 시각을 만들지 않는다.

| PG 결제키 조회 결과 | 처리 |
|---|---|
| Approved | 키·금액·통화 검증 후 DONE + 승인 outbox 1건 |
| Failed(ABORTED/EXPIRED만) | UNKNOWN은 FAILED, 되돌린 READY는 abortAfterInquiry로 ABORTED(RECOVERY_NOT_APPROVED) |
| Pending · NotFound · TIMEOUT · SERVER_ERROR | 상태를 유지하고 다음 tick. 이번 조회까지 불확정이고 24시간 예산을 넘으면 UNKNOWN(MANUAL_REVIEW) |
| CONTRACT · MANUAL_REVIEW · 키/금액 불일치 | 즉시 UNKNOWN(MANUAL_REVIEW), 자동 스캔 제외 |

24시간을 넘겼어도 이번 조회가 확정 결과면 먼저 확정한다. `NotFound`는 미승인 증거가 아니므로 실패·중단으로 바꾸지 않는다.
후보 인덱스는 `(status, approval_started_at, id)`다. 새 중단 사유의 enum check 확장과 인덱스는 운영 DDL을 먼저 적용하며, PostgreSQL CONCURRENTLY 인덱스는 트랜잭션 밖에서 만든다.

#### 배포 DDL과 검증

기존 DB에는 다음 순서로 수동 적용한다. 신규 DB의 전체 스키마는 `service/payment-service/src/test/resources/ddl/payment-schema.sql`이 정본이다.
Hibernate `update`가 기존 enum check를 바꾼다고 가정하지 않는다.

1. 복구를 끈 채 `service/payment-service/src/test/resources/ddl/payment-recovery-abort-reason.sql` 전체 DO 문을 한 번에 실행한다.
   `pg_attribute.attnum`과 `pg_constraint.conkey`가 abort_reason 단일 열인 check만 찾고, 단순 enum 표현식 및 기존 네 값 또는 알려진 새 다섯 값을 검증한다.
   예상 밖 정의·개수는 변경 없이 중단한다. 임의 생성된 기존 제약 이름을 추측하지 않으며 교차 필드 check를 보존한다.
   새 명명 제약 `ck_payment_abort_reason_values`가 같은 다섯 값을 가지면 재실행은 no-op이다.
2. 트랜잭션 밖의 autocommit 연결에서 `service/payment-service/src/test/resources/ddl/payment-recovery-index.sql`을 실행한다.
   `pg_index.indisvalid`와 `indisready`가 모두 true인지, `pg_get_indexdef(indexrelid)`가 payment.payment의
   `(status, approval_started_at, id)` B-tree인지 확인한다. 같은 이름의 인덱스가 있다고 검증을 생략하지 않는다.
   CREATE INDEX CONCURRENTLY 실패 후 INVALID 인덱스가 남으면 복구를 끈 상태에서 그 정의를 확인하고
   `DROP INDEX CONCURRENTLY payment.idx_payment_status_approval_started_at_id`를 트랜잭션 밖에서 실행한 뒤 인덱스 SQL을 재실행한다.
   `IF NOT EXISTS`는 같은 이름의 INVALID 인덱스를 복구하거나 다른 정의를 교정하지 않는다.
3. CI의 `PaymentRecoveryPostgresTest`에서 PostgreSQL 17의 실제 keyset 질의·롤백·기존 enum check 교체·교차 필드 제약 보존·재실행·인덱스 유효성을 확인한 뒤 활성화한다.
   로컬 Docker가 없는 환경의 skip은 PostgreSQL 실행 증거가 아니다. 실제 PG 접속·운영 데이터 EXPLAIN·운영 DDL 적용은 이 테스트로 대체하지 않는다.

구현은 `PaymentRecoveryFacade`의 NEVER 경계, `PaymentRecoveryScanProcessor`의 후보별 격리,
`PaymentRecoveryProcessor.prepare/finish`의 REQUIRES_NEW로 나뉜다. 스캔의 건별 재조회는 동시 요청의 상태·버전을 검사하기 위한 트랜잭션 경계이며 목록 부가정보를 채우는 N+1 조회가 아니다.

#### 운영자 수동 확인

- MANUAL_REVIEW는 재승인 허가가 아니다. 복구를 잠시 끄고 어드민 결제 목록의 내부 결제/주문 ID로 대상을 좁힌 뒤 토스 상점관리자의 주문번호·키·원금·통화·승인/취소 상태를 안전한 접근 경로로 확인한다.
- 승인됐으면 결제·주문·재고 상태와 이벤트 존재를 대조한다. 이 PR에는 수동 확정·전액 취소 API가 없으므로 임의 SQL로 DONE을 쓰지 않는다(outbox를 누락할 수 있다).
  확인 증거를 남기고 별도 운영 승인/복구 절차로 처리하며, 취소가 필요하면 승인된 취소 경로가 준비될 때까지 운영 결제 개방을 보류한다.
- PG 자체가 미확정이거나 응답 계약/금액이 다르면 사람 확인을 유지한다. 단순 404·재시도 횟수만으로 주문을 버리거나 새 결제를 받지 않는다.
- 과거 SQL/이관으로 READY에 결제키만 있고 approval_started_at이 없는 행은 시간 기반 자동 후보에서 제외된다. 시각을 추측해 채우지 말고 별도로 찾아 상점관리자 증거로 확인한다.
- 알림 전달은 #477, 주문 회신은 #308 PR-C, 취소·웹훅은 #15 후속이다. 이번 복구만으로 운영 결제 게이트를 자동으로 열지 않는다.

## 5. 결제 상태 모델

```text
READY ──▶ IN_PROGRESS ──▶ DONE ──▶ PARTIAL_CANCELED ──▶ CANCELED   (취소 전이는 취소 이슈에서 연다)
  │   ◀──────┘ │  │  └────────────────────────────────▶ CANCELED
  │  (되돌림)  │  └──▶ FAILED ──┐
  │            └──▶ UNKNOWN ──▶ DONE | FAILED   (재조회로 확정 · UNKNOWN 안에서 사람 확인 표시)
  └──▶ ABORTED ──────────────────┴──▶ LATE_APPROVED   (종결 뒤 PG 승인 확인 — 전액 취소 대상)
      (금액 변경 · 재준비 · 주문 만료로 버려진 시도)
```

- 상태 전이는 `Payment` 의 도메인 메서드로만 한다 — `startApproval` · `abort` · `abortAfterInquiry` · `approve` · `reject` · `markUnknown` · `revertToReady` ·
  `resolve` · `recoverReturnedReady` · `flagForManualReview` · `recordLateApproval` · `markOrderSynced` · `markOrderSyncFailed`(#14). 표 밖 전이는 `PaymentTransitionException`(현재 상태 · 시도한 동작)이고
  Processor 가 PAYMENT 오류 코드로 바꾼다. 같은 상태 재호출이 멱등인 것은 주문 반영 기록 · `flagForManualReview` 뿐이다. 승인 · 거절의 재호출은 예외다 — 중복 승인 경로를 조용히 통과시키지 않는다.
  멱등 no-op(같은 인스턴스 반환)이면 저장하지 않는다(쓸데없는 버전 증가 · 충돌 방지).
- **되돌린 READY** — `revertToReady`(IN_PROGRESS → READY)는 승인 요청을 **보내지 않은 것이 확실할 때만** 쓴다(서킷 오픈 · 연결 전 실패 · 키 설정 오류).
  결제키 · `approval_started_at` 을 흔적으로 남긴다. 이 READY 는 **같은 결제키로만** 다시 승인을 시작하고(다른 키면 `PaymentApprovalMismatchException`),
  버릴 때는 PG 조회로 미승인을 확인한 뒤 `abortAfterInquiry` 로만 버린다 — `abort` 는 결제키가 없는 READY 만이다.
  "보내지 않았다" 는 판정이 틀려 이전 키가 이미 승인됐는데 바로 버리면, 슬롯이 풀려 새 시도가 또 승인되어 **이중 결제**가 된다.
- **LATE_APPROVED** — FAILED · ABORTED 로 종결한 시도를 PG 가 승인했다고 알려 오면(웹훅 · 재조회 · 대사) `recordLateApproval` 로 남긴다.
  돈이 빠졌으니 승인 칸(`payment_key` · `method` · `approved_at`)을 기록하고, 종결 이유(`failure_code` 또는 `abort_reason`)는 이력으로 둔다.
  주문에 반영하지 않고 활성 슬롯도 다시 잡지 않는다 — **전액 취소 대상**이다(취소 전이는 취소 이슈, "허용되지 않은 전이라 무시" 로 버리지 않는다).
- 결제 1건 = 결제 시도 1건 = `payment` 행 1건. 실패 후 재시도는 **새 결제 시도**(새 `pgOrderId`)로 만든다.
  `pgOrderId` 는 결제 시도 아이디(Snowflake) 문자열이다 — 토스 규칙(6~64자, 영문 · 숫자 · `-` · `_`, 승인 · 취소된 번호 재사용 불가 `DUPLICATED_ORDER_ID`)을 만족한다.
  출처: <https://docs.tosspayments.com/reference> (주문번호 · 결제 승인, 2026-10-21 확인).
- **주문당 활성 결제 시도는 하나다** — `active_order_id` 유니크 키(FAILED · ABORTED · LATE_APPROVED 면 null, 그 밖이면 반드시 `order_id` — check 가 NULL 도 막는다).
  같은 주문의 READY 둘이 동시에 결제창에 올라 두 번 승인되는 길을 DB 가 막는다. UNKNOWN 은 돈이 빠졌을 수 있어 슬롯을 놓지 않는다.
  같은 주문에 새 시도를 만들려면 기존 READY 를 먼저 ABORTED 로 둔다(되돌린 READY 는 위 규칙대로 조회 뒤에만).
- 저장 충돌은 포트가 `PaymentPersistenceConflictException`(kind = `ACTIVE_SLOT` · `PAYMENT_KEY` · `VERSION`) 하나로 알린다 — 원인 예외는 싣지 않는다(#173).
  충돌 뒤 다시 읽기는 **새 트랜잭션**에서 한다(PostgreSQL 트랜잭션이 aborted 라 같은 트랜잭션에서 읽으면 실패한다). `PAYMENT_KEY` 충돌은 다른 시도의 결제키를 붙인 것이라 변조 신호다.
- 승인 결과의 금액 · 결제키가 결제 시도와 다르면 `PaymentApprovalMismatchException`(어긋난 항목만, 값은 싣지 않음)이고 승인으로 기록하지 않는다.
  승인 응답이면 UNKNOWN(`APPROVAL_MISMATCH`), 재조회 결과면 UNKNOWN 그대로 `flagForManualReview(MANUAL_REVIEW)` — 재조회 스케줄러는 MANUAL_REVIEW 를 건너뛰고 알림한다.
  IN_PROGRESS 로 오래 남은 행(승인 뒤 기록 실패 · 프로세스 종료)은 복구 스케줄러가 `markUnknown(STALE_IN_PROGRESS)` 로 재조회 대상에 넣는다.
- PARTIAL_CANCELED · CANCELED · WAITING_FOR_DEPOSIT(가상계좌, §7)는 enum · check 제약에 미리 둔다(status check 를 나중에 drop/add 하지 않게). 지금은 들어오는 전이가 없다.
- 금액 컬럼은 `total_amount` + `total_currency` 짝이다(`coding-conventions.md` §9-3).
- `partial_cancelable`(nullable boolean, #684)은 승인 칸이다 — `approve` · `resolve` · `recordLateApproval` 이 PG 값을 남기고, 취소 · 주문 반영 기록 전이는 그대로 옮긴다.
  "승인된 결제에만" 불변식은 도메인 생성자만 보고 DB check 에는 넣지 않았다(운영 DDL 을 칸 추가 1건으로 묶은 결정, §8 "부분 취소 가능 여부").
- 취소는 `payment_cancel` 행으로 누적한다. **남은 취소 가능 금액 = 승인 금액 − 환불 합계(`refundedTotal`)**이며 이를 넘는 취소를 거절한다(§8 "취소 원장 상태와 두 합계").
- **`payment.status` 는 PG 상태의 거울이다** — 취소 전이(`recordCancellation`)는 PG 에서 실제로 취소된 누계(`pgCanceled`)로만 하고,
  PG 밖 환불(`OFF_PG_REFUNDED`, #693)은 넣지 않는다. 그래서 OFF_PG 로 전액을 돌려줘도 결제는 `DONE` · `PARTIAL_CANCELED` 로 남는다 — 환불 사실은 원장에 있다.

### 5-1. 주문 만료 → 결제 시도 정리 (#892)

결제하지 않아 주문이 결제 기한으로 만료되면(`order-flow-guide.md` §1-3, 사유 `PAYMENT_TIMEOUT`) payment 가 order 의 `order-expired` 이벤트를 받아 그 주문의 결제 시도를 정리한다.
그 전에는 만료된 주문의 결제가 `READY` 로 남아 어드민 결제 확인 목록에 "결제 대기"로 쌓이고 활성 슬롯도 비지 않았다.

| 활성 결제 시도 | 처리 |
|----------------|------|
| 없음 (결제 준비 전 만료 · 이미 종결 · 같은 이벤트 재수신) | 아무것도 하지 않는다 |
| `READY` · 결제키 없음 | `abort(ORDER_EXPIRED)` → `ABORTED`, 활성 슬롯이 빈다. 한 트랜잭션 · PG 호출 없음 |
| 결제키 있음 (되돌린 `READY` · `IN_PROGRESS` · `UNKNOWN`) | 건드리지 않는다 — 승인됐을 수 있어 조회 없이 버리지 않는다. 복구 스윕(§4-2)이 PG 재조회로 확정한다(미승인이면 `abortAfterInquiry(RECOVERY_NOT_APPROVED)`) |
| 승인됨 (`DONE` 등) | 건드리지 않는다 — order 가 만료된 주문의 승인을 거절 회신하고(§6), 늦은 승인 · 자동 취소 경로가 맡는다 |

- **경합** — 만료 정리와 고객 승인 시작(`startApproval`, READY → IN_PROGRESS)은 같은 행의 `@Version` 으로 한쪽만 커밋한다. 승인 요청은 IN_PROGRESS 커밋 **뒤**에만 나가므로,
  정리가 먼저면 승인 시작이 버전 충돌 → 다시 읽어 `ABORTED` → 409 `PAYMENT_006` 으로 PG 를 부르지 않는다. 승인 시작이 먼저면 정리가 버전 충돌 → 새 트랜잭션에서 다시 읽어
  결제키가 있으니 건드리지 않는다(`OrderExpiredEventFacade`). 재준비(새 READY)와 겹치면 다시 읽은 새 READY 를 버린다 — 만료된 주문이라 결제할 수 없다.
- **늦은 승인** — 결제키 없이 버린 시도는 승인 요청(confirm)을 보낸 적이 없어 정상 경로로는 승인될 수 없다. 그래도 PG 웹훅이 승인을 알려 오면 웹훅 inbox 가
  `MANUAL_REVIEW`(`PAYMENT_MISSING`)로 사람 확인에 넘긴다 — 복구 스윕은 결제키 없는 행을 고르지 않는다. 확인 뒤 LATE_APPROVED · 전액 취소 대상이다(§7).
- **남는 READY** — DLT 로 간 이벤트, 게이트가 꺼져 있던 기간, 결제 준비가 주문 확인 뒤 오래 멈췄다가 만료 소비 뒤에 커밋한 경우의 READY 는 남는다. 무해하다 — confirm 이 와도
  주문 상태 확인(`OrderSummaryProcessor`)이 409 로 막아 PG 를 부르지 않는다. 어드민 "결제 대기" 목록에만 남는다.
- **멱등** — inbox 를 두지 않는다. 결제 상태가 정본이라 같은 이벤트를 다시 받으면 활성 시도가 없어 끝난다.
- **소비** — `OrderExpiredEventListener`, 토픽 `<ns>.order.order-expired`, 그룹 `<ns>.payment.order-expiry`(product 선점 해제 컨슈머와 따로 받는다). 봉투 · 페이로드 검증은 §6-4 회신 소비와 같은 방식이고
  (UUID v1 봉투 · producer/aggregate `order` · 키 = aggregateId = 문자열 `orderId` · `reservationId` 형식 · `reason` 비어 있지 않음 — 값은 order 소유라 읽지 않는다), 어긋나면 바로 DLT,
  저장 충돌 · DB 오류는 공용 컨테이너 재시도 뒤 DLT 다. DLT 는 order 소유 `order.order-expired.dlt` 를 product 컨슈머와 같이 쓴다 — 원본 토픽으로 재전송하면 두 컨슈머가 다시 받아도
  둘 다 멱등이다.
- **게이트** — `commerce.messaging.enabled` 와 `payment.order-expiry.consumer.enabled`(`PAYMENT_ORDER_EXPIRY_CONSUMER_ENABLED`, 기본 false)가 모두 true 일 때만 리스너와
  토픽 확인(`order.order-expired` · `.dlt`, 없으면 기동 거절)이 등록된다. 새 DDL 은 없다. 처음 켜면 새 그룹이 `earliest` 로 시작해 토픽에 남아 있는 만료 이벤트(보존 기간 안)부터
  정리한다. 보존 기간보다 오래된 만료 주문의 `READY` 는 남는다 — 그 건수는 운영 결제 개방 전이면 dev 데이터뿐이라 따로 이관하지 않는다.

## 6. 서비스 간 정합성

#14 C2b는 주문 반영 전 프로세스 종료 뒤 결제가 CANCELED/PARTIAL_CANCELED로 바뀐 경우에도, 원승인 정보와 주문 소유를 검증하고 이미 확정한 선점을 복원한다.
최초 거절 reason은 PAYMENT_NOT_DONE으로 유지하며 내부 선점·claim을 외부 조회에 노출하지 않는다(기존 7필드, NOT_DONE의 stockReservationId=null).
pending 의도는 같은 claim으로 재개하고 전액취소 원천에는 추가 거절 회신을 보내지 않는다. 주문 PAID 소유·기결제 legacy는 자동 복원하지 않는다.
자세한 자격·재전달·운영 DDL/중단시험 범위는 `order-flow-guide.md` §3-6, `deploy-guide.md`의 C2b 절을 따른다. 소비/운영 결제 게이트 활성화 승인은 포함하지 않는다.

**C1a 원천 조회 API**: order-service의 `GET /internal/v1/order-payments/{paymentId}`는 저장된 최초 반영 결과만 반환한다.
정확한 7필드·인가·오류 계약은 [order-payment-result-guide.md](order-payment-result-guide.md)를 따른다.
이 API 추가는 ACK 소비·inbox·회신 outbox·재고 확정 뒤 중단 창 복구를 완료하지 않는다. #308 C·#15 운영 개방 조건과 기존 게이트는 유지한다.

**C1b1 호출 경계**: payment의 `OrderPaymentResultQueryPort`가 C1a를 서비스 토큰으로 조회하고 결과별 응답 계약을 검증한다.
미반영(`ORDER_028`)·인증/통신 실패·응답 계약 위반을 구분하며, 원격 본문·Feign 원인을 전파하거나 어댑터·Feign 재시도를 추가하지 않는다.
정확한 실패 분류는 위 가이드의 "payment 호출 경계"를 따른다. 아직 이벤트/로컬 결제 대조·ACK 소비·inbox·플래그 저장은 연결하지 않는다.
`order-paid.paidAt`는 주문 처리 시각이고 원천 `approvedAt`는 PG 승인 시각이므로 서로 같다고 비교하지 않는다.
C3b의 `OrderPaymentReplyEventUseCase`가 원천과 로컬 결제의 승인 시각을 마이크로초 정밀도로 대조하고 payment/inbox를 원자 기록한다. Kafka 진입은 C3c 후속이다.

결제 승인(DONE)을 주문의 결제 완료(PAID)로 반영하는 단계는 **Kafka 이벤트**다(#304 · #308, `architecture-guide.md` §8-1). 동기 internal 호출 + 재전송 플래그 + 스케줄러로 하던 이전 설계는
쓰지 않는다 — 전달은 outbox 릴레이(적어도 한 번)와 컨슈머 재시도 · DLT 가 보장하고(order 소비 PR-B · C1 · C2, payment 회신 소비 PR-C3), 중복은 inbox · 유니크 키 · `@Version` 이 막는다.
**payment 에 재전송 스케줄러를 두지 않는다.** **#308 이 끝나기 전에는 운영 결제를 열지 않는다(`payment.enabled=false`, §3-4).**

| 이벤트 | 토픽 · 키 | 생산 → 컨슈머 그룹 | 페이로드 (v1, 아이디는 문자열) | 상태 |
|--------|-----------|--------------------|-------------------------------|------|
| `payment-approved` | `<ns>.payment.payment-approved` · orderId | payment → `<ns>.order.payment-approved` | `paymentId` · `orderId` · `memberId` · `amount`(최소 단위 정수) · `currency` · `approvedAt` · `method`(수단 코드) | 발행 구현(PR-A1) · 소비 구현(PR-B2, 게이트 `order.payment-approval.consumer.enabled` 기본 OFF) |
| `order-paid` | `<ns>.order.order-paid` · orderId | order → `<ns>.payment.order-payment-result` | `orderId` · `paymentId` · `stockReservationId` · `paidAt` | 발행 구현(PR-B2) · 소비 구현(PR-C3, 게이트 `payment.order-result.consumer.enabled` 기본 OFF) |
| `order-payment-rejected` | `<ns>.order.order-payment-rejected` · orderId | order → `<ns>.payment.order-payment-result` | `orderId` · `paymentId` · `reason`(`ORDER_CANCELED` · `ORDER_NOT_FOUND` · `PAYMENT_MISMATCH` · `STOCK_UNAVAILABLE` · `ALREADY_PAID` · `PAYMENT_NOT_DONE`) | 발행 구현(PR-B2 · C1 · C2) · 소비 구현(PR-C3, 같은 게이트) |
| `order-expired` | `<ns>.order.order-expired` · orderId | order → `<ns>.payment.order-expiry` (product 선점 해제와 별도 그룹) | `orderId` · `reservationId` · `reason`(`PAYMENT_TIMEOUT`) | 발행 구현(#96) · 소비 구현(#892 §5-1, 게이트 `payment.order-expiry.consumer.enabled` 기본 OFF) |

- **발행(payment, 구현)** — `PaymentProcessor` 가 DONE 저장과 `PaymentEventPort.approved` 를 한 트랜잭션에서 한다(`saveApproved` 하나로 묶었다 — #15 의 UNKNOWN 재조회 확정도
  이 메서드로 DONE 을 저장해야 한다). 전이가 멱등 no-op(이미 DONE, 같은 인스턴스)이면 저장도 발행도 하지 않는다 — 같은 결제의 승인 이벤트가 두 번 나가지 않는다.
  발행이 실패하면 DONE 저장도 롤백돼 IN_PROGRESS 로 남고 500 `PAYMENT_013` 이다 — 복구는 §4-2의 별도 게이트 재조회가 담당한다. DONE 이 아닌 결과(FAILED · UNKNOWN ·
  READY 되돌림 · 금액 불일치 UNKNOWN)는 발행하지 않는다. 페이로드에 PG 결제키 · 카드 정보 · 주문명 · 개인정보를 싣지 않는다(messaging-core 코덱의 금지 필드가 이름으로도 막는다).
  금액은 통화의 최소 단위 정수다(KRW 원 · USD 센트).
  메시징이 꺼져 있어도(`MESSAGING_ENABLED=false`) outbox(`payment.outbox`)에는 쌓이고 릴레이만 멈춘다.
  **결제 게이트(`payment.enabled`) 또는 복구 게이트(`payment.recovery.enabled`)가 열려 있으면 `payment.outbox` · `payment.shedlock` 이 없을 때 기동하지 않는다**(`PaymentOutboxSchemaGuard`) — 운영 DDL 을 빠뜨린 채
  PG 승인 뒤 매 결제가 500 이 되는 것을 막는다. 게이트가 닫혀 있으면 WARN 만 남긴다.
- **진위 확인(order, PR-B2 구현)** — 봉투에는 서명이 없다. order 컨슈머는 이벤트를 알림으로만 보고 payment internal 결제 조회(`GET /internal/v1/payments/{paymentId}`, PR-A2 구현)로
  재조회해 상태 · 금액 · 통화 · 주문 · 회원을 확정한다. 두 불일치를 나눈다 — **이벤트 ↔ 재조회** 불일치(이벤트가 말한 주문 · 금액이 payment 원본과 다름 — 위조 · 버그)와
  재조회 404 는 DLT 로 보내고 주문을 바꾸지 않는다. **재조회 ↔ 주문** 불일치(payment 원본의 금액 · 통화 · 회원이 주문과 다름)는 `PAYMENT_MISMATCH` 거절 회신이다.
  재조회가 DONE 이 아니면(이미 취소 · 부분 취소 등) WARN 과 `order_payment` 기록(`REJECTED_PAYMENT_NOT_DONE`)을 남긴다(판정은 PR-B2).
  - **조회 계약(payment, 구현)** — `PaymentInternalController`, 허용 호출자 `SERVICE_order-service` 하나(`security-guide.md` §9-4). 회원을 거르지 않는다(서비스 간 조회).
    응답 `{paymentId, orderId, memberId, status{code, name, description}, amount{amount, currency}, method{code, name, description} | null, approvedAt | null,
    partialCancelable | null}` — 아이디는 문자열, `status.code` 가 `PaymentStatus` 제어 코드다. `partialCancelable`(#684)은 저장값 그대로이고 모르면 키를 빼지 않고 null 이다
    (불가 판정은 order `PaymentQueryResult#allowsPartialCancellation`). 결제키 · 고객 멱등 키 · 주문명 · PG 원문 상태 · 간편결제 제공자 · 실패 사유 · 미확정 이유 ·
    주문 반영 기록은 내리지 않는다.
    없으면 404 `PAYMENT_001`, `paymentId` 가 양수가 아니면 400 `PAYMENT_115`, 숫자 · long 범위가 아니면 400 `PAYMENT_198`. 결제 게이트(`payment.enabled`)를 보지 않는다.
  - **호출(order, PR-B1 구현)** — `PaymentClient`(서비스 토큰, `contextId=paymentClient`) · `PaymentInternalResponseSupport`(서킷 `payment-service`, 4xx 는 세지 않음,
    timeout 은 Feign 기본 connect 2s · read 3s) · `PaymentQueryPort#findPayment`. 404 `PAYMENT_001` 은 빈 결과, 타임아웃 · 5xx · 서킷 오픈은 `UNAVAILABLE`(재시도),
    401 · 403 은 `UNAUTHORIZED`(재시도 — 키 교체 · 허용 호출자 설정 실수 시간대의 승인이 바로 DLT 로 가 "돈 받고 주문 만료" 가 되지 않게),
    그 밖의 4xx(400 등)는 `REJECTED`(비재시도), 다른 결제 · 아이디 · 금액 · 통화 · 상태 형식 · DONE 의 승인 시각 없음은 `CONTRACT_VIOLATION` 이다(`PaymentQueryException`).
    결과의 주문 · 회원 · 금액 · 통화 대조는 컨슈머(PR-B2)가 한다.
- **재고(order, 확정 · 재선점 PR-B1 구현 · 컨슈머 연결 PR-B2)** — 재고 선점이 만료된 뒤 결제가 완료되는 경우(고객이 결제창을 오래 열어 둠)가 있다. 확정이 409 `PRODUCT_025`(이미 해제 · 만료)면 같은 주문으로
  재선점(`POST /internal/v1/stock-reservations`)하고 **곧바로 확정**한다. 재선점이 `PRODUCT_021`(재고 부족) · `PRODUCT_022`(판매 불가)면 `STOCK_UNAVAILABLE` 로 거절 회신한다.
  **주문은 선점 확정 200(`CONFIRMED`)을 받은 뒤에만 PAID 로 둔다** — 같은 이벤트를 다시 받아도 확정을 멱등으로 다시 부른다 (`order-flow-guide.md` §3-4).
  재선점은 결제 대기 · 만료 주문만 한다(선점이 이미 풀린 결제 대기 주문 포함). 결제 전 취소된 `CANCELED` 주문은 거절(`ORDER_CANCELED`)이다.
  확정 뒤 취소가 이긴 경합(확정 뒤 끊긴 복구창 포함)은 해제 프로브로 확정 선점을 찾아 `order_payment.restoration_claim_id` 로 재고를 복원한 **뒤에**
  `ORDER_CANCELED` 를 회신한다(#308 PR-C1, `order-flow-guide.md` §3-6).
  C2a는 같은 order/reservation의 모든 복원 의도(대기/완료)를 confirm 전 · 최종 PAID 전에 검사하고 기존 주문 NOWAIT 잠금 아래 의도/PAID 결정을 직렬화한다.
  `PRODUCT_028`은 부분 복원일 수도 있어 의도 유지 · DLT · 운영 확인이며 restored_at/inbox/회신을 쓰지 않는다. 확인 절차는 위 가이드 §3-6을 따른다.
  order 의도 없는 외부 복원은 기존 confirm 응답으로 판별할 수 없다. 소비 OFF/drain 뒤 모든 order 인스턴스에 적용하고 게이트는 유지한다.
  취소/부분취소 재전달의 NOT_DONE 복구와 내부/외부 계약 정렬은 C2b이며 C2a만으로 전체 결제 복구 완료를 뜻하지 않는다.
- **회신과 `order_synced`(payment, PR-C3a · C3b · C3c 구현)** — 두 칸은 그대로 두고 뜻을 **"주문의 회신 이벤트를 받았는가"** 로 바꾼다(DONE 계열만 쓴다 — LATE_APPROVED 는 주문에 반영하지 않는다, #14):

  | `order_synced` | `order_sync_failure_code` | 뜻 | 처리 |
  |----------------|---------------------------|----|------|
  | false | null | 아직 회신을 받지 않았다 | 릴레이·컨슈머 재시도 뒤 유실/DLT는 §6-3 재대조 또는 수동 처리 |
  | true | null | `order-paid` 를 받았다(주문 PAID 확정) | 없음 |
  | false | 코드 | `order-payment-rejected(reason)` 를 받았다 — 다시 보내도 바뀌지 않는다 | ERROR 로그 · 지표 + **자동 전액 취소 · 어드민 확인** 대상 |
  | true | 코드 | 금지(check) — 반영 성공 뒤 늦게 온 거절은 무시한다 | — |
- **전액 취소** — C3b의 최초 유효 거절·잔액 존재 시 커밋 후 비PG `PaymentCancelPolicy` 훅을 최대 1회 시도한다. DB 거절 재시도는 §6-3, 실제 PG 취소는 #579다.

#### C3b 기록·빠른 훅 경계

Facade는 외부 TX를 거절한다. 원천 조회와 훅은 TX 밖, 로컬 원승인 금액·회원·주문·통화·시각 대조 및 payment/inbox 기록은 하나의 짧은 TX다.
원격 조회·저장소 실패 분류·정책 포트는 Processor만 호출한다. QueryResult는 Processor 안에서 application 스냅숏으로 바꾸고 Facade에는 노출하지 않는다.
정상 DONE 기원의 DONE/PARTIAL_CANCELED/CANCELED만 기록하고 성공 단조성·같은 결과 no-op을 유지한다. inbox 정리 뒤에도 업무 멱등성으로 훅을 재시도하지 않는다.
훅 후보는 최초 거절 기록이며 CANCELED가 아니고 PG 취소 누계(`pgCanceled` = `SUCCEEDED` + `EXTERNAL_PG_REFUNDED`, #693)를 뺀 잔액이 양수인 경우다.
PG 밖 환불(`OFF_PG_REFUNDED`)은 PG 잔액을 줄이지 않으므로 빼지 않는다 — 그런 결제도 후보로 넘겨 자동 취소 획득이 `MANUAL_REVIEW` 로 드러낸다(§8 "취소 원장 상태와 두 합계").
후보는 실행 권한이 아니며 #579는 실행 직전 상태·잔액을 다시 확인해야 한다.
기본 정책은 PG를 호출하지 않는다. 고정 enum 로그만 남기며 훅·관측 예외는 기록 커밋을 되돌리지 않는다. 커밋 후 훅 전 중단과 훅 예외의 실행 유실은 #591이 복구한다.
commit/unique/version 실패는 TX 밖에서 분류하며 원문·식별자·cause를 전파하지 않는다. 정확 inbox 제약+23505만 중복이고 다른 무결성 위반은 영구 계약 실패다.
기록 계약은 PR #654로 완료했다. Kafka 진입은 아래 C3c가 연결하며 운영 게이트 활성화는 별도다.
  돈만 받고 상품이 없는 주문을 남기지 않는다.

### 6-1. payment 회신 저장소 기반 (#308 C3a-1)

정상 DONE 기원의 DONE · PARTIAL_CANCELED · CANCELED는 회신 기록을 허용한다. LATE_APPROVED와 FAILED/ABORTED에서 늦게 승인된 뒤 CANCELED가 된 시도는 거절한다.
같은 성공·같은 거절 코드는 no-op이며 성공 뒤 늦은 거절은 성공을 덮지 않는다. 원승인 금액·통화·시각과 기존 생성자/DB 제약은 유지한다.
이 단계에는 생산 회신 Processor·리스너가 없다. payment 저장과 inbox를 묶는 시험은 저장소 계약이며 실제 소비 완료를 뜻하지 않는다.

`payment.processed_event`의 `(consumer_group,event_id)` unique가 동시 중복의 최종 방어다. `record`는 MANDATORY로 업무 tx에 INSERT하며,
tx 밖 호출은 실패한다. 중복 INSERT나 후속 업무 실패는 같은 tx 전체를 롤백한다. `exists` 선조회만으로 경합을 막지 않는다.
정리는 `< cutoff`를 `(processed_at,id)` 순으로 batch 제한 조회한 뒤 해당 ID만 bulk 삭제한다. 이전 batch가 커밋된 뒤 실패하면 실패 batch만 롤백되고 다음 주기에 재개한다.

현재 core는 messaging 또는 relay OFF면 relay·cleanup을 모두 정지한다. 둘 ON이고 cleanup OFF면 relay만 가능하며, 모두 ON이면 outbox와 inbox를 정리한다.
listener OFF는 cleanup OFF가 아니다. **cleanup OFF라도 배포 전 `ddl/payment-processed-event.sql` 적용이 필수**다(`deploy-guide.md` C3a-1 절).
기본 inbox 보존 7d 이후의 재전달은 inbox가 막지 못한다. C3c 소비 활성화 전에 토픽·DLT 보존/재시도/수동 재처리 창과 후속 도메인 멱등성을 함께 확인한다.
C3a-2 지표와 기존 #616 A4a 관측 API는 별도 범위이며 #550은 approval-summary다. 기존 관측 API의 의미는 유지한다.
실제 회신 소비·PG 취소 #579 및 소비/결제 게이트 활성화는 후속 범위다. 재대조 구현은 §6-3을 따른다.

### 6-2. 주문 회신 지연 관측 (#308 C3a-2)

`PaymentOrderSyncMetrics`는 스케줄러·캐시 없이 scrape 때 세 질의를 각각 실행한다. `payment.order-result.pending-after`는 기본 5m이며 0은 허용하고 음수는 기동을 거절한다.

| 지표 (`commerce.payment.order-sync.` 접두사) | 모집단·단위 |
|---|---|
| `pending.count` | DONE/PARTIAL_CANCELED + orderSynced=false + 거절 코드 없음 + approvedAt < observedAt-pendingAfter |
| `pending.oldest.age` | 같은 모집단의 최소 approvedAt부터 observedAt까지 전체 경과 초(baseUnit=seconds), 기준 시간을 뺀 초과분 아님 |
| `rejected.count` | DONE/PARTIAL_CANCELED + orderSynced=false + 거절 코드 있음, 시간 제한 없음 |
| `observation.failures` | 실패한 Gauge callback 횟수(셋 모두 실패하면 3 증가) |

strict `<`이므로 동등·미래 승인 행은 pending에서 제외한다. 정상 빈 집합은 0, DB 실패나 불가능한 반환값은 해당 Gauge만 NaN이며 다음 관측에서 재조회한다.
콜백마다 Clock을 한 번 읽고 count/min은 같은 조건을 사용하지만 독립 트랜잭션이므로 원자 snapshot·상호 합산·업무 상태 판정 근거로 쓰지 않는다.
각 질의는 read-only tx timeout 2초와 JPA query timeout 2000ms를 사용하며 풀 대기·전체 scrape의 2초 상한은 보장하지 않는다. 예외 원문/cause·ID를 로그/태그에 넣지 않는다.
기존 #616 A4a의 `doneOrderUnsynced`는 DONE+false(거절 포함)를 유지하며 미래 시각 오류 검출도 그대로다. #550 approval-summary는 바뀌지 않는다.
PostgreSQL 시험은 ACCESS EXCLUSIVE 잠금으로 실제 취소·rollback·같은 풀 연결 회복을 확인하고, PG17 합성 10k/100k의 정상·미회신/거절 backlog에서
ANALYZE 후 실제 Hibernate 생성 SQL·동일 바인딩의 EXPLAIN(ANALYZE,BUFFERS)을 first/repeat로 기록한다. 운영 분포 효율이나 cold cache를 보장하지 않으며 생산 인덱스를 추가하지 않는다.
이 절은 구현 계약이며 실제 시험 실행·로컬 Docker skip·CI PG 실행 결과는 PR 검증 근거로 구분한다.

### 6-3. 회신 재대조와 DB 거절 재시도 (#591 payment 범위)

`payment.order-result.reconciliation.enabled`는 기본 **false**다. 메시징/listener/운영 결제 게이트와 독립이며 이번 변경으로 어느 게이트도 열지 않는다.
DLT 또는 회신 유실 뒤 기존 `OrderPaymentResultQueryPort` 원천으로 결과를 재대조한다. 원천에 결과가 없거나 실패하면 다음 cycle에서 재시도하며 운영자가 수동으로 원인을 확인할 수 있다.

| lane | DB 후보 |
|---|---|
| RECONCILE | DONE/PARTIAL_CANCELED + order_synced=false + 거절 코드 없음 + approved_at < cycle 시작 시각 - 기존 pending-after(기본 5m) |
| REJECTED | DONE/PARTIAL_CANCELED + order_synced=false + 거절 코드 있음. 시간 cutoff 없음 |

두 lane은 `payment.order_reconciliation_cursor`의 별도 행으로 순회한다. cycle 시작에 전체 결제의 최대 ID와 승인 cutoff를 고정하고
`last_id < id <= cycle_upper_id`를 ID 오름차순·limit으로 읽는다. 신규/나중에 자격을 얻은 행은 다음 cycle에서 방문한다.
후보가 없으면 cursor를 0으로 되돌리고 해당 tick의 lane을 끝낸다. 마지막 페이지 뒤 빈 조회가 cycle을 닫으므로 작은 backlog는 빈 tick이 하나 생길 수 있다.
실패한 앞부분/계속 유입되는 큰 ID/재시작이 뒤 후보를 계속 굶기지 않도록 **배치 예약 cursor를 먼저 별도 TX로 커밋**한다.
예약 커밋 뒤 작업 중 중단되면 그 배치는 다음 cycle에서 재방문한다. 프로세스가 살아 있고 DB 예약이 성공하는 동안 유한한 cycle을 순회하며, 처리 완료 큐나 exactly-once 실행을 뜻하지 않는다.

기본 initial-delay/fixed-delay는 각 1m, page-size=10(1~100), max-pages-per-lane=1(1~10), lock-at-most-for=10m이다.
lane별 예산과 실패 처리는 독립이다. 건별 작업에서 기존 단건 원천 API를 재사용하며 새 벌크 API를 추가하지 않는다.
기존 connect/read timeout·서킷과 record TX timeout을 유지한다. 배치 한도는 작업 수의 상한이며 전체 tick의 벽시계 시간 상한은 아니다.

ShedLock 이름은 `payment-order-reconciliation`, 테이블은 서비스 운영 계약상 **payment.shedlock**으로 고정한다.
`commerce.messaging.outbox.relay.lock-table`도 같은 값이어야 하며 스위퍼 ON에서 다른 값이면 기동을 거절한다.
core 릴레이/cleanup의 락 이름과 다르고 LockProvider 빈을 새로 노출하지 않아 core의 provider 선택을 바꾸지 않는다.
실행이 lock-at-most-for를 넘으면 동시 실행 가능성이 있으므로 호출 timeout·페이지 예산에 맞춰 lease를 설정한다. 예약 행 잠금과 payment @Version/inbox unique는 겹친 실행에도 최종 기록을 보호한다.

원천 조회는 한 후보당 한 번, TX 밖에서 수행한다. `payment-order-reconcile:v1:<paymentId>`의 UTF-8 바이트로 만든 name UUID를
기존 `order-payment-result` inbox 그룹에 기록한다. 같은 C3b record를 사용해 원천/로컬 주문·회원·원승인 금액/통화/마이크로초 시각·승인 기원을 재검증하고
payment/inbox를 같은 TX로 커밋한다. 실제 이벤트와의 경합은 @Version/unique로 롤백하고 후속 진입에서 판정한다. 성공 단조성과 같은 결과 no-op을 유지한다.

REJECTED lane은 inbox/빠른 훅 성공 이력을 보지 않고 `PaymentCancelPolicy.onRejected(paymentId)`를 TX 밖에서 반복 호출한다.
#579의 기본 OFF 정책은 취소 의도만 기록한다. 실제 PG 호출은 별도 자동 취소 실행자가 맡는다. 같은 tick의 빠른 훅과 DB lane이 중복 호출할 수 있다.
원천 거절은 재고 복원 진행 중에도 존재할 수 있다. 거절 기록/정책 전달만 수행하고 복원 완료·실행 권한을 추정하지 않는다.
#579는 실제 실행 직전 상태·잔액·멱등성을 재검증해야 하며, 이번 변경은 재고 복원 API나 그 완료 신호를 추가하지 않는다.

`commerce.payment.order-sync.reconciled{result}` counter는 재대조가 **커밋 후 changed=true**인 경우만 증가한다.
result는 PAID/여섯 REJECTED의 고정 enum이며 ID·원문·cause를 로그/태그에 넣지 않는다. 중복/no-op/롤백/정책 재시도는 세지 않는다.
커밋 직후 프로세스 종료로 counter 증가를 놓칠 수 있어 회계 원장이 아니다. 기존 `pending.oldest.age`와 core의 실제 DLT counter를 재사용하고,
재대조 실패를 DLT 발행 횟수에 합산하지 않는다. operations의 기본 OFF DLT 관리자 알림은 `order-paid`·`order-payment-rejected` DLT 두 토픽도 CRITICAL로 구독한다. 토픽 생성·ACL을 확인한 뒤 별도 활성화하며, 알림은 복구 완료 증거가 아니다.

운영 DDL은 `service/payment-service/src/test/resources/ddl/payment-order-reconciliation.sql`이다. 새 cursor 테이블의 CREATE·comment·check와 기존 payment 테이블의 후보 복합 인덱스는
Hibernate 7.2.24/PostgreSQL 17 출력에서 추출했다. lane PK가 두 행 조회 인덱스를 겸하며 기존 인덱스·payment 행은 보존한다.
PG17의 추가 인덱스 전 10만 행 편향 계획은 `payment_pkey`로 99,980행을 필터링했다(약 17ms/26ms, shared hit 3,598/3,391). 인덱스 추가 후 같은 CI 합성 분포의 첫 페이지는 두 lane 모두 새 인덱스를 선택하고 필터 제거 0행이었다. RECONCILE은 Index Scan·shared hit 25·실행 0.096ms, REJECTED는 Index Only Scan·shared hit 1,378·실행 1.529ms였다(CI run 42374033251). REJECTED의 버퍼 사용은 계속 관찰하며 이 합성 측정은 운영 분포의 성능 보장이 아니다.
구 DB에 **스케줄러 OFF → DDL 전체 트랜잭션 적용(기존 payment 후보 인덱스와 두 lane seed 포함) → validate/배포 → 운영 선행 조건 확인 후 별도 활성화** 순서다. 인덱스 생성은 기존 payment 쓰기를 막을 수 있으므로 결제 게이트를 닫고 진행 중인 승인·취소·복구·웹훅 쓰기를 drain한 작업 창에서 적용한다.
기존 payment 행·컬럼·제약 변경은 없고 인덱스만 추가한다. 새 DB 전체 스냅숏은 별도로 적용한 뒤 운영 스크립트의 seed INSERT만 적용한다.
Hibernate create/update는 seed를 만들지 않는다. 스위퍼 ON의 schema guard는 cursor 칼럼·두 seed·inbox·shedlock을 확인하고 누락이면 원문 없이 기동 실패한다.
DDL 중간 실패는 rollback하고 catalog/기존 행을 확인한 뒤 재적용한다. 성공 뒤 스크립트를 다시 실행하거나 진행 cursor를 초기화하지 않는다.
배포 rollback은 스위퍼 OFF와 구 버전 재배포로 수행하고 추가 테이블/진행값을 보존한다.

H2/PG 계약·동시 lock/실제 이벤트 경합·구 스키마→추가 DDL→validate 시험을 추가했다. 이 slice의 Gradle 실행은 공유 build.lock을 소유한 main이 수행한다.
현재 컴파일/시험 성공을 주장하지 않으며, adapter 재생성 시험은 실제 JVM 종료·재기동 시험을 대신하지 않는다. FE/HTTP 계약 영향은 없다.

### 6-4. Kafka 회신 소비 (#308 C3c)

`OrderPaymentReplyEventListener`는 `TopicNames`의 `order.order-paid`·`order.order-payment-rejected` 두 원본 토픽만 소비한다.
그룹은 기존 inbox와 같은 `<ns>.payment.order-payment-result`다. producer/aggregate는 order, 키는 aggregateId 및 payload의 문자열 orderId와 같아야 한다.
UUID/v1 봉투·문자열 양수 long 식별자·PAID 선점/시각·여섯 거절 사유를 검증한다. `paidAt`는 주문 처리 시각이므로 PG 승인 시각과 비교하지 않는다.
이벤트는 알림이며 기존 C3b `handle`이 서비스 토큰 원천 7필드와 로컬 payment를 다시 대조한다. 새 API·스키마·PG 정책은 없다.

`commerce.messaging.enabled`와 `payment.order-result.consumer.enabled`가 모두 true일 때만 등록한다. 전용 소비자는 기본 false다.
두 원본 토픽·두 `.dlt`가 없으면 기동을 거절하며 앱은 토픽을 생성하지 않는다. 기존 메시징만 켜진 인스턴스에는 회신 토픽을 새로 요구하지 않는다.
운영 결제·재대조·자동취소 게이트 값은 그대로 유지한다. 소비자 구현 완료만으로 운영 활성화나 #308 전체 완료를 뜻하지 않는다.

공용 컨테이너의 자동 커밋 OFF·RECORD ACK·지수 재시도·DLT를 재사용한다. `handle`의 DB 커밋과 커밋 후 훅 시도가 끝나고 정상 반환한 뒤 offset을 커밋한다.
기존 `Reason.retryable()`의 일시 실패는 제한 재시도한다. 영구 실패와 잘못된 봉투는 즉시 DLT다. SOURCE_UNAUTHORIZED도 키 교체/배포 복구 시간을 위한 제한 재시도다.
기본 재시도는 총 5회, 1/2/4/8초 대기이며 동일 파티션의 후속 주문 처리가 지연될 수 있다. 시간 상한에는 원격 호출·DB 대기 시간이 추가된다.
DB 커밋 뒤 ACK 전 중단은 같은 그룹의 재전달로 복구한다. inbox가 있으면 중복 반환하고, 정리 뒤에는 원천 재검증과 업무 no-op·성공 단조성에 의존한다.
훅 전 중단/훅 예외에서 빠른 훅은 복구되지 않을 수 있다. 기존 #591의 DB 재방문과 #579의 의도 발견·별도 PG 실행이 보완한다.

DLT 진단은 공용 정책의 토픽·partition·offset·정규 event UUID·예외 타입만 허용한다. payment/order/member ID·record key·금액·payload·원격 본문·cause는 로그에 추가하지 않는다.
DLT 본문/키는 재처리를 위해 원본을 보존하지만 예외 메시지·stack 헤더는 제거한다. Kafka 접근 ACL과 기존 개인정보 없는 이벤트 계약이 전제다.

수동 재처리는 다음 순서로 수행한다. DLT는 자동 소비하지 않으며 #591도 DLT 레코드를 재발행하지 않는다.

1. 원인·원천 결과·현재 payment와 inbox를 확인하고 계약/인증/장애 원인을 먼저 해결한다. DLT의 토픽·partition·offset을 운영 원장에 남긴다.
2. 같은 namespace의 대응 원본 토픽으로 **동일 eventId·key·봉투**를 재전송한다. 새 eventId 생성이나 DB 플래그 직접 변경으로 우회하지 않는다.
3. 새 원본 offset의 처리와 payment/inbox·실제 취소 원장을 확인한다. 재전송 성공 자체를 업무 완료 또는 환불 완료로 보지 않는다.

기본 원본·DLT 보존은 각각 7d, inbox 보존은 processedAt 기준 7d다. 순차 대기한 두 Kafka 창의 합이 inbox 보존보다 길 수 있어 중복 제거를 항상 보장하지 않는다.
운영 활성화 전에 실제 topic retention·재시도·수동 처리 목표 시간을 확인한다. 창 초과/영구 불일치는 수동 조사하고 보존시간만 늘려 자동 해결로 간주하지 않는다.
listener OFF와 cleanup OFF는 독립이다. cleanup은 기존 messaging/relay/cleanup 조건을 유지한다.

## 7. 웹훅

수신·영속 inbox·PG 재조회·재시도·수동 확인 및 활성화 절차는 [payment-webhook-guide.md](payment-webhook-guide.md)를 따른다 (#15).

## 8. 취소 · 환불

- 환불 금액(배송비 차감, 부분 반품)은 **order-service 의 클레임 정책이 계산**하고 payment-service 는 실행만 한다.
- 취소 요청도 `Idempotency-Key` 를 싣는다. 키는 클레임 ID 처럼 재시도해도 같은 값이어야 한다.
- PayPal 환불은 수수료가 돌려받아지지 않을 수 있다 — 환불 정책 문구와 어드민 화면에 반영한다.

### order → payment 결제 후 취소 호출 (#16 PR-2)

- **경로** — 고객 결제 후 취소(`POST /api/v1/orders/{orderId}/cancellation`)가 클레임을 접수(tx1)한 뒤 트랜잭션 밖에서
  `POST /internal/v1/payments/{paymentId}/cancellations` 를 부른다(`PaymentCancelPort` → `PaymentCancelClientAdapter`). 미확정이면 재시도 스케줄러
  (`ClaimCancellationRetryScheduler`, `order.cancellation.retry.*`)가 같은 경로로 다시 부른다. 흐름 · 상태는 `order-flow-guide.md` §5 가 정본이다.
  재시도 스케줄러가 꺼져 있으면(`order.cancellation.retry.enabled=false`, 기본) 결제 후 취소 자체를 받지 않는다(503 `ORDER_035`) — 미확정 환불이 영영 따라오지 않는 창을 막는다.
- **본문 · 키** — `Idempotency-Key` = 클레임 아이디, 본문 `{claimId, amount, currency}`. 결제 아이디 · 금액은 **접수 때 클레임에 저장한 값만** 보낸다 — 재시도에서 다시 계산하지
  않는다(키가 같은데 금액이 바뀌면 `PAYMENT_019`). 전체 취소는 남은 수량 전부라(#684 PR-2) 접수 때 **정산된 취소 환불 합 + 이번 환불액**이 `order_payment` 승인 금액과
  다르면 접수하지 않는다(500 `ORDER_034` — 선행 부분 취소가 없으면 "전체 취소액 = 주문 총액 = 승인 금액" 그대로), 결제 완료 기록이 없으면 500 `ORDER_033` 이다.
  결과 미확정 · 반영 경합의 재조회도 같은 클레임 아이디다 — 한 주문에 취소 클레임이 여럿이어도 payment 의 claimId 멱등(성공 원장 200)과 맞물린다.
- **분류** (`PaymentCancelInternalResponseSupport`) — 200 → 환불 확정(같은 클레임의 기존 성공 포함). `PAYMENT_016` · `017` · `019` · `001` · 400 `PAYMENT_1xx` → 종결 거절
  (클레임 `REFUND_FAILED` + 그 코드, 운영자 확인). 그 밖(503 `PAYMENT_018` · `PAYMENT_012` · 타임아웃 · 5xx · 모르는 4xx · 401/403 · 서킷 오픈 · 계약 위반 ·
  Feign 밖 예외) → 미확정 — 같은 클레임 · 같은 본문으로 백오프 재시도, `max-attempts` 를 넘으면 `REFUND_FAILED`(`REFUND_UNCONFIRMED`). 키 유효 기간(14일) 안에서
  끝나도록 `max-backoff × max-attempts ≤ 14d` 를 기동 때 검사한다.
  - **`PAYMENT_016` 은 order 가 막힘으로 본다** — 클레임은 `REFUND_FAILED(PAYMENT_016)` 로 닫히지만 반품(#17 B2b)과 결제 후 취소(#684 PR-4a — 부분 취소로 한 결제에 취소가
    여럿)는 "같은 결제의 다른 claimId 가 `PENDING`"인 겹침일 수 있어 결제사 거절로 다루지 않는다(`Claim#isRefundWaiting`). 운영자 다시 시도(같은 claimId · 같은 본문 —
    겹침이 풀렸으면 환불, 진짜 거절이면 다시 016)가 정본 경로이고, 수동 환불 확정은 키 기한이 닫힌 뒤에만 받는다. 결제 후 취소는 취소 거절(§8-1 무환불 판정)
    대상으로 남는다 — 결제사 진짜 거절도 016 이라 order 가 가르지 못하고, 겹침(원장 `PENDING`)이면 무환불 판정이 거절을 막는다.
- **반품 환불도 같은 호출이다 (#17 B2a)** — 승인된 반품(`APPROVED`)은 같은 `POST /internal/v1/payments/{paymentId}/cancellations` 를 같은 본문 · 키(`Idempotency-Key`
  = 반품 클레임 아이디, `{claimId, amount, currency}`)로 부른다 — 금액은 승인 때 저장한 환불액(정책 금액 − 차감액)이고 결제의 부분 취소다. 분류 · 재시도 · 상한 ·
  14일 기한(반품은 **승인 시각** 기준, `Claim#refundDeadlineBase`)도 취소와 같다. payment 쪽 변경은 없다. 흐름은 `order-flow-guide.md` §5 "반품 환불 · 복원 엔진".
  - **한계 — 같은 결제에 다른 claimId 의 `PENDING` 이 있으면 409 `PAYMENT_016`** (아래 판정 순서) — 앞선 반품의 결과 미확인이 남은 결제의 다음 반품은 결제사 종결
    거절처럼 `REFUND_FAILED`(`PAYMENT_016`)로 닫힌다. order 는 같은 주문에 `APPROVED` · `REFUND_FAILED` 반품이 있으면 승인을 받지 않아(B2c-2, 409 `ORDER_043`) 정상 흐름에서는
    겹치지 않는다. 반품 수동 확정도 payment 에 외부 확인 환불을 먼저 기록해야 커밋되므로(#693 PR-2) 확정된 반품의 원장이 `PENDING` 으로 남아 다음 반품을 막는 연쇄는
    없다 — 그 원장 행이 14일 + 여유 안의 `PENDING` 이면 확정이 `ORDER_062`(대기 중)로 먼저 막힌다.
  - 이미 환불된 claimId 의 재요청은 PG 없이 200 이다 — 취소 · 반품 환불 기록이 주문 잠금에서 짧은 재시도(50 · 100 · 200ms, #788)까지 져 503 `ORDER_036` 으로 끝난 뒤
    스케줄러가 같은 클레임을 다시 보낼 때의 수습 경로다. 잠금 경합은 환불 시도 횟수로 세지 않는다.
  - `LATE_APPROVED` 결제는 대상이 아니다 — 반품의 결제 아이디는 order 의 결제 완료 기록(`order_payment` `PAID`)에서 오고, `LATE_APPROVED` 는 주문에 반영하지 않는다(§6).
    order 가 사전 차단할 필요가 없다.
- **타임아웃 · 서킷** — `paymentCancelClient`(contextId) read timeout **10초**(PG 취소 대기, 조회 3초와 따로), 서킷 `payment-cancellation` 은 조회 서킷
  `payment-service` 와 분리한다 — PG 취소 장애가 승인 반영 재조회를 막지 않게. 클레임 lease(`order.cancellation.retry.lease`, 기본 2분)는 read timeout 보다 충분히 길어야 한다.
- **order 의 수동 환불 확정과 결제 장부 (#17 A3 · #693)** — 대표가 order 어드민에서 환불 실패 클레임을 수동 확정(`refund-confirmation`, 본문 `channel` `PG` · `OFF_PG`)하면
  order 가 **먼저 이 결제에 외부 확인 환불을 기록하고**(아래 "외부 확인 환불 기록 명령", order 트랜잭션 밖 1회) `RECORDED` · `ALREADY_REFUNDED` 일 때만 order 를 커밋한다
  (#693 — PR A 원장 상태 · 두 합계 · 이중 환불 차단, PR B 받는 쪽 명령, order PR-1 호출 계층, PR-2 흐름 연결. outbox 없음). 기록되면 그 claimId 의 `payment_cancel` 은
  `EXTERNAL_PG_REFUNDED`(PG 채널 — 결제 상태도 `PARTIAL_CANCELED` · `CANCELED` 로 옮긴다) · `OFF_PG_REFUNDED`(PG 밖 — 결제 상태 그대로)가 되고, 어드민 결제 목록의
  `status=EXTERNAL_REFUNDED`(외부 확인 환불 이력)에 나온다. 기록하지 못하면(`UNCONFIRMED` · `UNAVAILABLE`) order 는 409 `ORDER_062` · 503 `ORDER_063` 로 확정하지 않는다.
  가상계좌 · KRW 외 · 결제키 없는 결제는 `PG_CHECK_UNSUPPORTED` 라 근거 없는 확정이 늘 `ORDER_062` 이다 — '환불 없음'이면 #795 수동 확정(아래 void 절 "order 쪽 구현"),
  PG 밖으로 '환불함'이면 대표가 근거를 넣어 기록한다(#879, 아래 "대조 없는 환불 기록"). 결제사 화면에서 한 환불(`PG` 채널)은 이 결제에서 여전히 기록하지 못한다. 운영 규칙:
  - **PG 상점관리자(콘솔)에서 다시 취소하지 않는다** — order 는 이미 환불 완료로 보고 재고를 돌렸다. 콘솔 재취소는 이중 환불이 되거나 우리 장부에 없는 취소를 만든다.
  - **대사 기준** — 클레임 아이디(= 결제 취소 멱등 키 · `payment_cancel` 의 클레임 아이디) · 결제 아이디로 맞춘다. 정상이면 payment `status=EXTERNAL_REFUNDED` 의 원장 행과
    order 클레임 `REFUNDED` 이후 상태가 claimId 로 짝을 이룬다. order-service 가 확정 때 남기는 warn 로그
    `cancellation refund confirmed by admin without PG call. claimId=…, orderId=…, paymentId=…, previousFailureCode=…, adminId=…`(tx2 — order 자신은 PG 를 부르지 않는다는 뜻)와
    payment 기록 결과 로그 `refund confirmation recorded in payment. claimId=…, paymentId=…, channel=…`(경로가 신고와 다르거나 이미 환불이면 대신 이중 환불 의심 warn),
    감사 행위 `CLAIM_REFUND_CONFIRM` 이 수동 확정 목록의 근거다.
    PG 거래 내역에서 그 결제의 취소가 실제로 있는지 대조한다(§10).
  - **대사로 찾는 갈라짐** — payment 에는 외부 확인 환불이 있는데 order 클레임이 `REFUND_FAILED` 로 남은 건(`status=EXTERNAL_REFUNDED` ↔ order 환불 실패). order 의 확정(tx2)이
    잠금 · 버전에서 졌거나 응답 전에 끊긴 경우로, 대개 같은 동작을 다시 하면 payment 가 PG 재조회 없이 같은 기록(`CLAIM_ALREADY_RECORDED`)으로 답해 맞춰진다 — order warn
    `refund confirmation recorded in payment but order not confirmed, retry the same action to converge. claimId=…, paymentId=…` 가 단서다. 다만 **tx2 전에 다른 대표의 취소 거절(A4)이
    커밋됐다면** 다시 해도 order 는 `REJECTED` 라 041 이고 갈라짐이 남는다 — 봉인(`VOIDED`)된 클레임도 PG 채널은 PG 증거로 기록되기 때문이다. 이때 order 는 error
    `refund confirmation recorded in payment but order closed otherwise, records diverged permanently` 를 남긴다. 그 건은 PG 거래 내역으로 실제 환불 여부를 확인해 운영자가 처리한다.
    (다른 요청이 먼저 확정한 동시 요청의 진 쪽은 info `order already confirmed by another request` 라 갈라짐이 아니다 — 문장 기준은 `deploy-guide.md` "운영 알림 (#693)".)
    503 `ORDER_063`(시간 초과 등) 뒤 운영자가 다시 누르지 않으면 payment 에만 기록이 남을 수 있다 — order 로그에는 기록됐는지 모르는 warn(`payment record unavailable`)만 있어
    주기 대사(#910)를 켜기 전에는 이 수동 대사로 찾는다.
  - 응답 `channel` 이 원장 정본이다 — 이미 기록된 claimId 면 신고와 다를 수 있고, order 는 원장 경로로 확정한다. 이 경우와 `ALREADY_REFUNDED`(신고 경로 무관) 모두 같은 환불이
    두 번 나갔을 수 있어 order 가 이중 환불 의심 warn(`refund confirmation possible double refund`)을 남긴다.

### 수동 환불 대사 후보 원장 (#910)

`payment_cancel`에서 외부 확인 환불 두 상태를 읽고, 같은 claimId를 `payment_auto_cancel`이 소유하는 행은 제외한다.
order-service는 [internal 조회 계약](api-design-guide.md#1-3-서비스-간-벌크-조회-internalv1)을 사용해 claimId 오름차순으로 읽는다.
한 순회에서 상한을 유지하되 마지막 페이지 다음에는 처음부터 다시 훑는다. 이미 지나간 낮은 claimId가 외부 확인 환불로 전이하거나 뒤늦게 커밋되면 다음 순회에서 발견할 수 있다.
이 API는 페이지 조회 시점의 원장을 제공한다. 운영 전에는 페이지 상한과 호출 간격에서 전체 순회 시간과 원장 조회 비용을 측정한다.

#219는 매출일 기준 PG 정산, #691은 단건 결제의 PG 잔액 판정이므로 order가 별도 주기로 원장 후보를 대조한다.
order 수집은 `order-flow-guide.md` §5의 주기 대사를 따른다. operations 알림과 실제 환경 활성화는 후속 단계에서 진행한다.

### 부분 취소 가능 여부 (#684 PR-3b)

결제사가 부분 취소를 받지 않는 결제수단(토스 `isPartialCancelable=false`)에 부분 취소를 보내면 `NOT_PARTIAL_CANCELABLE_PAYMENT` 로 종결 거절되고, 주문 전체가 취소 요청
(환불 실패)에 멈춘다. 그래서 order 가 부분 취소를 **접수할 때** 거절한다(결정 2026-11-28, #684). payment 는 판정에 쓸 값을 저장하고 내보내기만 한다.

- **저장** — 승인 응답(조회 응답 포함)의 `isPartialCancelable` 을 `payment.partial_cancelable`(nullable boolean)에 남긴다(§4-1 · §5). 값은 PG 가 준 그대로다 —
  칸이 없거나 boolean 이 아니면 null 이다. 이 칸을 더하기 전에 승인된 결제도 null 이고 **백필하지 않는다.**
- **전달** — 기존 internal 결제 조회 `GET /internal/v1/payments/{paymentId}`(§6) 응답의 `partialCancelable` 이다. 새 경로 · 이벤트 칸을 만들지 않았다 —
  `payment-approved` 에 실어 `order_payment` 에 복사하면 order DDL 이 하나 더 생긴다. order 는 부분 취소 접수(#684 PR-4a) 때 이 조회로 읽는다.
- **해석은 order 한 곳** — `PaymentQueryResult#allowsPartialCancellation()` 은 `true` 만 허용이고 null(모름)은 **불가**다(fail-closed). payment 는 null 을 다른 값으로 바꾸지 않는다.
- **접수 판정 (#684 PR-4a, `OrderPartialCancellationProcessor`)** — order 는 주문 잠금 **전**, 트랜잭션 밖에서 주문의 결제 완료 기록(`order_payment` `PAID`)의 결제 아이디로
  이 조회를 부른다. `allowsPartialCancellation()` 이 참이고 결제 상태가 `DONE` · `PARTIAL_CANCELED` 일 때만 접수하고, 아니면 409 `ORDER_056`("이 결제수단은 일부 취소가 안
  됩니다. 전체 취소하거나 고객센터에 문의해 주세요.")이다. 조회 실패(타임아웃 · 5xx · 서킷 · 401/403 · 계약 위반 — `PaymentQueryException`)는 503 `ORDER_035`(다시 시도),
  결제가 없거나(404) 다른 주문 · 회원의 결제면 데이터 이상이라 500 `ORDER_033` 이다. 전체 취소는 이 조회를 부르지 않는다(결제수단과 무관하게 받는다). 접수 뒤 환불은 위
  "order → payment 결제 후 취소 호출" 그대로다 — 금액은 order 가 정책(`CancellationRefundPolicy#breakdown`)으로 계산해 클레임에 저장한 값이다.
  고객 환불 미리보기(`POST .../partial-cancellations/quotes`, #684 PR-4b)도 같은 메서드 · 같은 코드로 요청마다 한 번 부른다(미리보기를 통과하면 접수도 결제수단으로 거절되지
  않게). 고객 주문 상세의 `partialCancelable` 은 이 조회를 부르지 않는다 — 결제수단을 보지 않는 표시용 값이다(`api-design-guide.md` §2-17 "고객 일부 취소").
- **PG** — 결제 게이트는 토스 하나다(PayPal 도 토스 결제수단). 해외 간편결제 · 가상계좌 등에서 토스가 이 칸을 주는지는 저장소에 근거가 없다(미확인) — 주지 않으면 null 이라 불가다.
- **운영 DDL** — 칸 추가 1건이다. **앱 배포 전에** 적용한다(`ddl-auto=none`, `coding-conventions.md` §9-8) — 엔티티가 이 칸을 읽으므로 칸 없이 배포하면 결제 행 조회가
  전부 실패한다. 기존 행은 null 로 남는다. 정본 스크립트는 `payment-service/src/test/resources/ddl/payment-partial-cancelable.sql` 이고
  `PaymentSchemaSnapshotTest` 가 Hibernate 출력(칸 타입 · 코멘트)과 대조한다. 구 스키마 업그레이드 시험 셋은 이 스크립트를 먼저 적용한 뒤 각자의 스크립트를 검증한다.

  ```sql
  set client_encoding = 'UTF8';
  begin;
  set local lock_timeout = '2s';
  alter table payment.payment add column partial_cancelable boolean;
  comment on column payment.payment.partial_cancelable is
      '승인 때 PG 가 알려 준 부분 취소 가능 여부 (토스 isPartialCancelable). 승인 전 · PG 가 주지 않음 · 이 칸 추가 전 승인이면 null — order 는 null 을 불가로 본다';
  commit;
  ```

### 취소 원장 상태와 두 합계 (#691 · #693)

`payment_cancel.status` 는 여섯 값이다. 상태는 `PaymentCancel` 의 도메인 메서드로만 바뀌고, 허용 전이 표는 `PaymentCancel.Status.canBecome` 한 곳이다.
저장 어댑터(`PaymentCancelPersistenceAdapter.save`)도 기존 행의 상태 변경을 이 표로 거르고, 표 밖이면 409 `PAYMENT_016` 이다.
외부 확인 환불 상태는 일반 `save` 로 쓰지 않는다(`IllegalArgumentException`) — 결제 행 잠금 아래의 `recordExternalRefund` 가 유일한 경로다. 부르는 곳은 둘이다:
PG 검증을 통과한 기록(#693)과, 대조할 수 없는 결제에 근거를 함께 남기는 기록(#879 — `OFF_PG_REFUNDED` 만).

| 기존 | 갈 수 있는 상태 | 누가 |
|------|-----------------|------|
| `PENDING` | `SUCCEEDED` · `REJECTED` | 결제 후 취소의 PG 결과(`complete` · `reject`) |
| `PENDING` | `EXTERNAL_PG_REFUNDED` · `OFF_PG_REFUNDED` | 외부 확인 환불 기록 — 생성 14일 + 여유가 지난 뒤, PG 검증을 통과할 때만(대조할 수 없는 결제의 `OFF_PG_REFUNDED` 는 #879 근거) |
| `REJECTED` | `EXTERNAL_PG_REFUNDED` · `OFF_PG_REFUNDED` | 외부 확인 환불 기록 — 거절 유예가 지난 뒤 |
| `VOIDED` | `EXTERNAL_PG_REFUNDED` | 외부 확인 환불 기록 — PG 증거가 있을 때만. PG 밖 신고는 받지 않는다 |
| `SUCCEEDED` · `EXTERNAL_PG_REFUNDED` · `OFF_PG_REFUNDED` | 없음(종결) | |

`updated_at` 은 마지막 전이 시각이다 — `REJECTED` 에서는 거절을 기록한 시각이고(무환불 판정 · 외부 환불 기록의 유예 기준), `REJECTED` 에서 나가는 전이는 외부 확인 환불 하나뿐이다.

| 상태 | 뜻 | `pgCanceled` | `refundedTotal` | 같은 claimId 의 결제 후 취소 |
|------|----|:---:|:---:|------|
| `PENDING` | PG 취소를 보냈거나 보낼 참, 결과 미확정 | | | 같은 키 · 금액으로 재시도(14일 안) |
| `SUCCEEDED` | 우리 PG 취소가 성공 | O | O | 200, PG 안 부름 |
| `REJECTED` | PG 가 확정 거절 | | | 409 `PAYMENT_016` |
| `VOIDED` | 무환불 봉인(§8-1) | | | 409 `PAYMENT_016` |
| `EXTERNAL_PG_REFUNDED` | 우리 취소 호출 밖에서 PG 가 환불(상점관리자 콘솔 등) — PG 잔액이 줄었다 | O | O | 200, PG 안 부름 |
| `OFF_PG_REFUNDED` | PG 밖(계좌 송금 등)으로 환불 — PG 잔액은 그대로다 | | O | 200, PG 안 부름 |

- **두 합계는 `PaymentCancelLedger` 한 곳에서만 낸다** — 상태를 직접 골라 더하지 않는다(`Status.reducesPgBalance()` · `countsAsRefunded()`).
  - `pgCanceled` = Σ(`SUCCEEDED` + `EXTERNAL_PG_REFUNDED`) — PG 에서 실제로 빠진 돈. PG 기대 잔액(결제액 − 이 값), PG 취소 요청의 누계, `recordCancellation` 결제 상태 전이,
    자동 취소 남은 금액, 자동 취소 후보 판정(`OrderPaymentReplyProcessor`)에 쓴다.
  - `refundedTotal` = `pgCanceled` + Σ `OFF_PG_REFUNDED` — 고객에게 돌려준 돈. 결제 후 취소 한도(017), 무환불 판정의 `retainedAmount` · `RETAINED_SHORT` 에 쓴다.
- **외부 확인 환불은 PG 를 다시 부르지 않는다** — 결제 후 취소 준비(`prepare`)는 이 claimId 행이 `SUCCEEDED` · `EXTERNAL_PG_REFUNDED` · `OFF_PG_REFUNDED` 면
  원장 · 결제를 쓰지 않고 그대로 넘기고, Facade 는 PG 없이 200 으로 답한다. 이 200 이 order 재시도의 수습 경로다 — PG 를 부르면 이중 환불이 된다.
  Facade 는 준비가 `PENDING` 도 환불 확정도 아닌 행을 넘기면 PG 를 부르지 않고 016 으로 닫는다(새 상태가 생겨도 PG 쪽으로 새지 않게).
- **판정 순서** — 준비는 claimId(019) → 결제 없음(001) → 자동 취소 claimId(019) → 금액 · 통화(017) → 이 claimId 행과 결제 · 금액 대조(019) → **환불 확정 행이면 200**
  → 결제 상태 → 다른 claimId 의 `PENDING`(016) → … 순서다. 200 을 다른 `PENDING` 검사보다 앞에 둔 것은, 확정된 환불의 재요청을 016 으로 돌리면
  order 가 클레임을 `REFUND_FAILED` 로 보내기 때문이다. 기존 `SUCCEEDED` 도 같은 규칙이다 — #693 전에는 같은 결제에 다른 클레임의 `PENDING` 이 있으면
  `SUCCEEDED` 재요청도 016 이었다(`PaymentCancelProcessorTest.refundedClaimAnswersBeforeOtherPendingCheck`).
- **자동 취소(#579)** — 결제에 `OFF_PG_REFUNDED` 행이 하나라도 있으면 획득(acquire)이 PG 를 부르지 않고 `MANUAL_REVIEW` 로 보낸다. PG 잔액 전부를 자동 취소하면
  이미 송금한 돈을 한 번 더 돌려주게 되기 때문이다. 완료(finish)도 같은 가드로 `MANUAL_REVIEW` 다(획득 뒤 OFF_PG 가 생긴 경우의 이중 방어).
  `EXTERNAL_PG_REFUNDED` 는 `SUCCEEDED` 처럼 남은 금액에서 뺀다.
- **기록 명령** — 새 두 상태를 쓰는 경로는 아래 internal `.../external-refund` 하나다(PR B). DDL 은 [취소 DDL 문서](payment-cancellation-ddl.md)
  "#693 외부 확인 환불 상태" — PR B 는 DDL 을 더하지 않는다(6값 check 는 PR A 에서 적용).

#### 외부 확인 환불 기록 명령 (#693 PR B)

`POST /internal/v1/payments/{paymentId}/cancellations/{claimId}/external-refund` — `SERVICE_order-service` 만(`@Hidden`). order 어드민이 환불 실패 클레임을
수동 환불 확정하기 **전에** 부른다(order 2단계 — payment 먼저, order 커밋 나중, outbox 없음. order 호출 계층 #693 PR-1 · 흐름 연결 PR-2 완료 — order
`ClaimRefundConfirmationPaymentProcessor` 가 자격 확인 tx1 뒤 어드민 동작 1회당 1회 부르고, `OrderServiceArchitectureTest` 가 유일 호출자로 고정한다).

- **본문** `{orderId, amount, currency, channel}` — 주문 · 금액 · 통화는 접수 때 클레임에 저장한 값이다(`orderId` 는 문자열로 보내도 된다).
  `channel` 은 운영자가 신고한 경로 `PG`(상점관리자 콘솔 환불) | `OFF_PG`(계좌 송금 등)이고, 없거나 그 밖의 값(소문자 포함)이면 400 `PAYMENT_124` 다.
  대조할 수 없는 결제의 근거 네 칸(`actorId` · `reason` · `refundedOn` · `transferReference`, #879)은 선택이다 — 아래 "대조 없는 환불 기록".
  확정 시각 · 거래키는 받지 않는다 — 감사는 order 의 몫이고, 거래키 저장은 별도 이슈다. 멱등 키 헤더는 없다(경로 claimId 가 키).
- **응답** 200 `{paymentId, claimId, outcome, reason, channel, pgReconciled, paymentStatus(metadata), refundedAmount, retainedAmount}`.
  - `outcome` — `RECORDED`(외부 확인 환불로 원장에 있음) · `ALREADY_REFUNDED`(우리 PG 취소가 이미 성공) · `UNCONFIRMED`(지금은 기록 못 함).
    order 는 `RECORDED` · `ALREADY_REFUNDED` 일 때만 수동 확정한다.
  - `channel` 은 `RECORDED` 에만 있고 그 밖은 null 이다. **응답 `channel` 이 원장의 정본이다** — 이미 기록된 claimId 면 요청 채널이 아니라 기록된 채널을 답하므로
    요청과 다를 수 있다. order 는 응답 `channel` 을 어드민 확정 응답 `refundConfirmation.channel` 로 내고, 요청 채널과 다르면 warn(운영자 확인)을 남긴다.
    order 의 매핑 — `UNCONFIRMED` 는 운영자 안내 묶음별 409 `ORDER_062`, `PG_UNAVAILABLE` · 전송 실패 · 시간 초과 · 서킷 · 계약 위반 · 호출 예외는 503 `ORDER_063`
    (`order-flow-guide.md` §5 "수동 환불 확정" 표).
  - `pgReconciled` 도 `RECORDED` 에만 있다 — PG 잔액과 대조해 기록했으면 true, 결제사 대조 없이 근거로 기록했으면 false. 이미 기록된 claimId 는 저장된 근거 유무로 답한다.
  - `refundedAmount` = 이 결제의 `refundedTotal`, `retainedAmount` = 결제액 − `refundedTotal`. 기록됐으면 기록 뒤 값, 아니면 판정에 쓴 원장 값이다.
  - `paymentStatus` 는 응답 시점의 결제 상태다 — PG 채널 기록이면 전이 뒤 값, PG 밖 채널은 그대로다.

오류는 결제 후 취소 준비 · 무환불 판정과 같은 순서로 본다.

| 순서 | 오류 | 코드 |
|------|------|------|
| 1 | claimId 양수 아님(검증을 지나친 호출) | 409 `PAYMENT_019` — DB · PG 전(Facade) |
| 2 | 결제 없음 | 404 `PAYMENT_001` |
| 3 | 결제의 주문이 본문 `orderId` 와 다름 | 409 `PAYMENT_019` |
| 4 | 자동 취소(#579)가 가진 claimId | 409 `PAYMENT_019` |
| 5 | 금액 0 · 통화가 결제와 다름 | 409 `PAYMENT_017` |
| 6 | 이 claimId 행과 결제 · 금액 · 통화가 다름(상태 무관) | 409 `PAYMENT_019` |
| — | 기록 INSERT 가 같은 claimId 의 **다른 결제** 행과 부딪침 · UPDATE 가 낙관 락에서 짐(tx2) | 409 `PAYMENT_012` — 다시 부르면 새로 판정한다 |

Facade 는 `NEVER` 다. tx1(결제 행 `PESSIMISTIC_WRITE`) 스냅숏 → PG 조회(트랜잭션 밖) → tx2(재잠금) 재확인 · 기록 순서다 — 무환불 판정과 같은 골격이고,
결제 후 취소 준비 · 확정 · 거절 · void 와 같은 잠금으로 줄을 선다. **잠금 없이 기록하지 않는다** — 동시에 들어온 준비가 한도를 넘겨 초과 환불할 수 있다.
tx1 · tx2 는 `@Transactional(timeout = 5)` 다(자동 취소 스캔 · 회신 처리와 같은 수준) — 잠금 대기가 길어지면 끊고 order 가 다시 부른다.
tx1 판정은 위에서부터 처음 맞는 행이다.

| 순서 | 조건 (tx1) | outcome | reason | PG |
|------|------------|---------|--------|----|
| 1 | 이 claimId 행 `EXTERNAL_PG_REFUNDED` · `OFF_PG_REFUNDED` | `RECORDED`(기록된 채널) | `CLAIM_ALREADY_RECORDED` | 안 부름 |
| 2 | 이 claimId 행 `SUCCEEDED` | `ALREADY_REFUNDED` | `CLAIM_REFUND_SUCCEEDED` | 안 부름 |
| 3 | 결제 상태가 `DONE` · `PARTIAL_CANCELED` 가 아님(`CANCELED` · `LATE_APPROVED` · 승인 전 · 실패 등) | `UNCONFIRMED` | `PAYMENT_STATE_UNSUPPORTED` | 안 부름 |
| 4 | 이 claimId 행 `PENDING`, 생성 뒤 14일 + 여유(기본 1시간) 안(또는 생성 시각 모름) | `UNCONFIRMED` | `CLAIM_REFUND_PENDING` | 안 부름 |
| 5 | 이 claimId 행 `REJECTED`, 거절 기록 뒤 유예 안(또는 시각 모름) | `UNCONFIRMED` | `REJECTION_SETTLING` | 안 부름 |
| 6 | 이 claimId 행 `VOIDED` 이고 채널 `OFF_PG` — 전이 표(`canBecome`)에 없음 | `UNCONFIRMED` | `CLAIM_VOIDED` | 안 부름 |
| 7 | 이 claimId 행에서 신고 채널 상태로 가는 전이가 표에 없음 — 닫힌 쪽 | `UNCONFIRMED` | `CLAIM_STATE_UNSUPPORTED` | 안 부름 |
| 8 | 같은 결제에 다른 claimId 의 미정착 취소 — `PENDING`(오래된 것 포함), 또는 거절 유예 안(시각 모름 포함)의 `REJECTED` | `UNCONFIRMED` | `OTHER_CANCEL_PENDING` | 안 부름 |
| 9 | `refundedTotal` + 금액 > 결제액 | `UNCONFIRMED` | `RETAINED_SHORT` | 안 부름 |
| 10 | 후보 — 행 없음(INSERT) · 14일 + 여유가 지난 `PENDING` · 유예 지난 `REJECTED` · PG 채널의 `VOIDED`(UPDATE) | PG 검증으로 | | 부름 |

멱등 판정(1 · 2)을 결제 상태(3)보다 앞에 둔 것은, PG 채널 전액 기록으로 결제가 `CANCELED` 가 된 뒤에도 같은 요청이 같은 답(`RECORDED`)을 받게 하려는 것이다.
전이 가능 여부(6 · 7)는 도메인 표에 묻고, Processor 는 시간 규칙(4 · 5 · 8 의 REJECTED 유예)만 본다.
8 에 유예 안의 `REJECTED` 를 넣은 것은, PG 조회 즈음 다른 claim 의 취소가 PG 에 실제로 반영된 채 거절로 끝났다면 그 금액이 "원장에 없는 환불액"으로 보여
이 claim 이 흡수할 수 있기 때문이다.

- **운영 — 오래 남은 다른 `PENDING`** — 같은 결제에 오래 남은 다른 claim 의 `PENDING`(PG 키 기한이 지난 결제 후 취소, 키 만료로 멈춘 자동 취소 등)이 있으면
  이 결제의 외부 환불 기록은 계속 `OTHER_CANCEL_PENDING` 이다. 먼저 그 행을 정리한다 — 결제 후 취소 claim 이면 그 claimId 로 외부 확인 환불을 기록하고(14일 + 여유 뒤),
  자동 취소 행이면 자동 취소 수동 검토 절차(아래 "자동 취소와 영속 실행")로 닫은 뒤 다시 부른다.

**PG 검증** — 후보는 `inquireRetention(payment, 결제액 − pgCanceled)` 를 한 번 부른다(OFF_PG 는 빼지 않는다).
**원장에 없는 환불액 = (결제액 − `pgCanceled`) − PG 관측 잔액**이다. 관측 잔액은 `MATCHED` · `MISMATCHED` 에만 있다.

| PG 결과 · 관측 | `PG` 채널 | `OFF_PG` 채널 |
|----------------|-----------|---------------|
| `UNKNOWN` | `PG_UNAVAILABLE` | `PG_UNAVAILABLE` |
| `UNSUPPORTED`(가상계좌 · KRW 외 · 결제키 없음) | `PG_CHECK_UNSUPPORTED` | `PG_CHECK_UNSUPPORTED`(근거 네 칸이 있으면 이 표 대신 아래 "대조 없는 환불 기록") |
| 관측 잔액 > 기대 잔액(원장의 PG 취소가 PG 에 없음) | `PG_LEDGER_MISMATCH` | `PG_LEDGER_MISMATCH` |
| 원장에 없는 환불액 = 금액 | 기록 → `EXTERNAL_PG_REFUNDED` | `PG_LEDGER_MISMATCH`(0 이 아님) |
| 원장에 없는 환불액 > 금액 | 기록 → `EXTERNAL_PG_REFUNDED` + WARN `code=PAYMENT_EXTERNAL_REFUND_PG_SURPLUS` | `PG_LEDGER_MISMATCH`(0 이 아님) |
| 0 < 원장에 없는 환불액 < 금액 | `PG_LEDGER_MISMATCH` | `PG_LEDGER_MISMATCH` |
| 원장에 없는 환불액 = 0(`MATCHED`) | `PG_LEDGER_MISMATCH` | 기록 → `OFF_PG_REFUNDED` |

이 산술은 도메인 `PaymentCancelLedger.externalRefundEvidence`(`EXACT` · `SURPLUS` · `NONE`) 한 곳에 있다. 후보의 `resolve(retention)` 가 PG 결과를 판정 · 기록 여부로 바꾸고,
Facade 는 순서만 잇는다.

- **원장에 없는 환불액 > 금액(SURPLUS)** — 기록하되 WARN(결제 · 클레임 아이디만, 금액 없음)을 남긴다. PG 에서 원장 밖으로 빠진 돈이 이 신고보다 많다는 뜻이라
  다른 claim 의 콘솔 환불이 섞였을 수 있다. **claim 별 귀속은 거래키 저장 이슈 후속**이다 — 그 전에는 합계로만 검증하고, 같은 결제의 다른 claim 이
  같은 잔액을 두 번 흡수하는 것은 tx2 재확인(아래)이 막는다(동시 두 건이면 하나만 `RECORDED`, 나머지는 `LEDGER_CHANGED` · `PG_LEDGER_MISMATCH`).

- **기록(tx2)** — 결제 행을 다시 잠그고 스냅숏(이 claimId 행 상태 · 두 합계 · 결제 상태 · 다른 미정착 취소 없음 · 남은 금액 ≥ 금액)이 tx1 과 같은지 본다.
  다르면 `UNCONFIRMED` · `LEDGER_CHANGED` 이고 쓰지 않는다 — PG 조회 사이 다른 claim 이 `PENDING` → `REJECTED`(유예 안)로 끝난 경우도 합계가 같아도 여기다.
  그 사이 이 claimId 의 환불이 확정됐으면 쓰지 않고 그 상태로 답한다 — 같은 요청이 먼저 기록했으면 `RECORDED` · `CLAIM_ALREADY_RECORDED`,
  우리 PG 취소가 `SUCCEEDED` 가 됐으면 `ALREADY_REFUNDED` · `CLAIM_REFUND_SUCCEEDED` 다.
  같으면 행이 없을 때 엄격 INSERT, 있으면 전이 표대로 버전 확인 UPDATE(`PaymentCancelPersistencePort.recordExternalRefund`) 한다.
  - `PG` 채널은 결제 상태를 `recordCancellation(pgCanceled + 금액)` 으로 옮긴다(`DONE` → `PARTIAL_CANCELED` · `CANCELED`).
  - `OFF_PG` 는 결제 상태를 바꾸지 않는다 — `payment.status` 는 PG 상태의 거울이다.
- **오래된 PENDING 기준** — 결제 후 취소 준비는 생성 14일(`PaymentCancel.PG_RETRY_WINDOW`) 안의 `PENDING` 에만 PG 취소를 다시 보내고, 그 PG 호출은 준비 직후 시작해
  토스 클라이언트 타임아웃(연결 2초 + 읽기 6초, `Retryer.NEVER_RETRY`)이면 끝난다. 기록은 그보다 넉넉한 **14일 + `payment.cancellation.external-refund.pending-call-margin`**
  (기본 1시간, 1시간 미만은 기동 실패) 뒤에만 한다 — 그 안에서는 우리 PG 취소가 진행 중일 수 있어 기록하면 이중 환불이 된다.
- **거절 유예** — 무환불 판정과 같은 `payment.cancellation.void.rejection-settle-grace`(기본 60초)를 쓴다.
- **기록 뒤** — 같은 claimId 의 결제 후 취소는 PG 없이 200(위 "외부 확인 환불은 PG 를 다시 부르지 않는다"), void 는 `REFUNDED` · `CLAIM_REFUNDED_EXTERNALLY` 다.
  PG 채널 기록 뒤의 void · 다음 기록은 기대 잔액에 이 금액이 빠져 PG 와 다시 맞는다.
- **확정 이상 신호** — 결제 후 취소의 PG 성공 뒤 확정(`complete`)이 외부 확인 환불 행을 만나면 응답은 그대로 409 `PAYMENT_016` 이고,
  WARN `code=PAYMENT_CANCEL_EXTERNAL_REFUND_CONFLICT` 를 결제 · 클레임 아이디와 상태만으로 남긴다. PG 에서 두 번 빠졌을 수 있어 운영자가 PG 거래와 대조한다.
  기록이 14일 + 여유 뒤에만 `PENDING` 을 바꾸므로 정상 흐름에서는 나오지 않는다.
- **로그** — 기록 · `LEDGER_CHANGED` 로그는 결제 · 클레임 아이디 · 채널 · 상태만 남긴다. 금액 · 사유는 남기지 않는다.
- **재호출** — 같은 claimId 로 다시 부르면 기록된 상태에서는 PG 를 다시 조회하지 않는다. 미확정(`UNCONFIRMED`)은 쓰지 않았으므로 원인을 해소한 뒤 다시 부른다.
  이 조회는 승인과 같은 `toss` 서킷을 쓴다 — 어드민 동작 1회당 1회로 부르고 자동 재시도 루프를 만들지 않는다.
- **롤백** — 이 명령으로 외부 환불 행이 한 건이라도 생기면 이전 앱으로 롤백할 수 없다([취소 DDL 문서](payment-cancellation-ddl.md) "#693").

#### 대조 없는 환불 기록 (#879)

PG 잔액으로 대조할 수 없는 결제(가상계좌 · KRW 외 · 결제키 없음)를 PG 밖으로 환불했을 때, 대표가 낸 근거로 `OFF_PG_REFUNDED` 를 기록한다. 같은 internal 명령에 선택 네 칸을 더한 것이고
PG 는 부르지 않는다. 돈을 보내는 명령이 아니라 **이미 보낸 돈의 기록**이다. 대표 권한은 order 가 확인한다.

| 칸 | 규칙 | 코드 |
|----|------|------|
| `actorId` | 양의 정수. order 가 인증 · 인가한 관리자 아이디 | 400 `PAYMENT_132` |
| `reason` | 공백만은 안 됨, 1~200자, 제어 · 서식 문자 금지(#795 메모와 같은 규칙). 다듬지 않는다 | 400 `PAYMENT_133` |
| `refundedOn` | `YYYY-MM-DD` 문자열, 실제로 있는 날짜 | 400 `PAYMENT_134` |
| `transferReference` | 영문 · 숫자 · 하이픈 1~50자, 영문이나 숫자를 하나 이상(`(?=.*[A-Za-z0-9])[A-Za-z0-9-]{1,50}`). 계좌번호 · 고객 정보를 넣지 않는다 | 400 `PAYMENT_135` |

네 칸은 모두 있거나 모두 없어야 한다. 일부만 오면 빠진 칸의 코드로 400 이다. 모두 없으면 위 판정 그대로이고 답도 바뀌지 않는다.
네 칸이 있으면 위 오류 · tx1 판정을 먼저 거치고, 그 결과에 따라 아래로 간다. 결제 행 잠금 하나로 판정부터 기록까지 끝낸다(`PaymentUnreconciledRefundProcessor`).

| 조건 | outcome | reason |
|------|---------|--------|
| 이미 외부 확인 환불 행이고 저장된 근거와 `refundedOn` · `transferReference` 가 다름 | `UNCONFIRMED` | `EVIDENCE_CONFLICT` |
| 이미 외부 확인 환불 행이고 위가 아님(PG 대조로 기록한 행 포함) | `RECORDED` | `CLAIM_ALREADY_RECORDED` |
| 후보인데 `PG` 채널이거나 PG 로 대조할 수 있는 결제 | 위 PG 검증 표 | 근거는 저장하지 않는다 |
| 같은 claimId 에 #795 '환불 없음' 근거가 있음(정착한 `REJECTED` 행을 그대로 둔 봉인 포함) | `UNCONFIRMED` | `CLAIM_VOIDED` |
| 결제 상태가 `pgCanceled` 와 맞지 않음(`DONE` ↔ 0, `PARTIAL_CANCELED` ↔ 0 과 결제액 사이), 또는 외부 환불이 아닌 행에 이 근거가 있음 | `UNCONFIRMED` | `LOCAL_LEDGER_MISMATCH` |
| `refundedOn` 이 오늘(UTC+14)보다 뒤이거나 승인일(UTC−12)보다 앞 | `UNCONFIRMED` | `EVIDENCE_DATE_INVALID` |
| 그 밖 — 원장 행과 근거 행을 한 트랜잭션에 기록 | `RECORDED`(`OFF_PG`, `pgReconciled=false`) | `UNRECONCILED_EVIDENCE` |

- **근거** — `payment_unreconciled_refund_evidence`(claimId PK). 이 행이 있다는 것이 곧 '결제사 대조 없음' 표시다. INSERT 만 하고 고치거나 지우는 경로는 없다(엔티티 `@Immutable`).
  재요청에서 사유 · 행위자가 달라도 처음 근거를 그대로 두고 `CLAIM_ALREADY_RECORDED` 로 답한다. 근거 INSERT 가 실패하면 원장 행도 롤백된다.
- **한도** — 금액 ≤ 결제액 − `refundedTotal` 은 tx1 의 `RETAINED_SHORT` 가 결제 행 잠금 아래에서 본다. 준비 · 확정 · void · 수동 봉인 · 자동 취소와 같은 잠금이라 동시에 와도 합계를 넘지 않는다.
- **이미 넘은 원장** — `refundedTotal` 이 벌써 결제액보다 큰 원장은 `LOCAL_LEDGER_MISMATCH` 가 아니라 업무 코드 없는 오류(5xx)로 끝난다. 남은 금액을 음수로 만들 수 없어 공용 판정에서
  멈추는 것이고, #879 이전부터의 동작이라 근거가 없는 요청과 재요청도 같다. 아무것도 기록하지 않으며 개발자가 원장을 대사한다.
- **결제키 없는 결제** — 승인된 결제에는 결제키가 있어야 해서(도메인 · DB 제약) 실제로는 결제 상태에서 `PAYMENT_STATE_UNSUPPORTED` 로 멈춘다. 기록되는 것은 가상계좌와 KRW 외 결제다.
- **오래된 `PENDING`** — 생성 14일 + 여유가 지난 `PENDING` 도 기록 대상이다. 우리 PG 취소가 실제로 성공했는지는 시스템이 확인할 수 없으므로,
  **결제사 화면에서 그 취소가 없음을 먼저 확인한 뒤** 기록한다. 확인하지 않으면 이미 환불된 돈을 한 번 더 보낸 것을 놓친다.
- **남은 한계** — 대조할 수 없는 결제를 결제사 화면에서 환불한 경우(`PG` 채널)와 #795 봉인 뒤 발견한 환불은 여기서 기록하지 못한다. 결제사 거래 내역과 수동 대사한다.
- **이상 신호** — WARN 두 가지를 남긴다. `code=PAYMENT_EXTERNAL_REFUND_EVIDENCE_CONFLICT` 는 기록된 클레임에 다른 환불일 · 확인번호가 온 것으로, 같은 환불을 두 번 송금했을 수 있다.
  `code=PAYMENT_EXTERNAL_REFUND_UNRECONCILED_PENDING` 은 결과를 모르는 `PENDING` 을 대조 없이 바꾼 것으로, PG 에서도 환불됐을 수 있다. 둘 다 운영자가 송금 내역 · 결제사 화면과 대조한다.
- **로그** — 결제 · 클레임 아이디와 상태만 남긴다. 사유 · 확인번호 · 행위자는 로그 · 예외 · 응답 · `toString` 어디에도 원문이 없다.
- **배포** — [근거 테이블 DDL](payment-cancellation-ddl.md)이 먼저다. 테이블이 없으면 이 기록뿐 아니라 어드민 결제 목록과 `OFF_PG` 재요청도 실패한다.

### 전액 취소 실패 필드 제약 보정 (#551)

배포 전 `service/payment-service/src/test/resources/ddl/payment-canceled-failed-fields.sql`을 운영자가
`psql -v ON_ERROR_STOP=1 -f <파일>`로 적용한다. 기존 `ck_payment_failed_fields`의 CANCELED 허용 누락만 고친다.
정상 전액 취소와 FAILED/ABORTED 기원의 늦은 승인 전액 취소를 허용하며 원 승인액 · 승인 시각 · 실패/중단 원인을 보존한다.
FAILED 실패 코드 필수 · 메시지/코드 쌍 · 다른 상태 제약은 유지한다. 공개 API · PG 호출 · 금액 · 멱등 · 락 정책은 바뀌지 않는다.

제약 교체는 한 트랜잭션에서 기존 이름으로 즉시 검증한다. `ACCESS EXCLUSIVE` 잠금과 전체 기존 행 검사가 필요하므로 쓰기 트래픽이 낮을 때 적용한다.
잠금 대기는 2초, 문장은 30초 상한이며 실패하면 롤백된다. 제약이 없으면 실패하고, 정상 적용 뒤 같은 스크립트를 다시 실행할 수 있다.
적용 뒤 `pg_constraint`에서 해당 제약이 하나이고 `convalidated=true`인지 확인한다. Hibernate 스냅숏은 `ddl/payment-schema.sql`이다.
이전 제약 때문에 PG 취소 성공 후 DB 기록이 실패한 건은 원장이 PENDING일 수 있다. 임의 SQL로 성공 처리하거나 새 키로 재청구하지 않는다.
PG 거래 · 취소 내역과 기존 클레임 멱등 키를 대조한 뒤, 키 유효기간 안에서 기존 취소 조회/재시도로 복구하며 불명확하면 수동 확인한다.

### 자동 취소와 영속 실행 (#579)

`payment.auto-cancel.enabled`는 기본 false다. 거절 회신 뒤 빠른 `PaymentCancelPolicy`는 PG를 부르지 않고 의도만 커밋한다.
결제 행을 잠가 현재 주문 반영 거절이 있는 DONE/PARTIAL_CANCELED 또는 LATE_APPROVED인지 다시 확인하며, 일반 DONE과 전액 취소는 새 의도를 만들지 않는다.

금전 원장은 기존 `payment.payment_cancel` 하나다. 자동 취소 claimId는 **양수 Snowflake**이며 메타데이터 `payment_auto_cancel.claim_id`에 한 번 저장한다.
의도 생성 시 claimId·금액·통화는 null이다. 결제에 `OFF_PG_REFUNDED` 행이 있으면 acquire 와 finish 모두 PG 를 부르지 않고 `MANUAL_REVIEW` 로 보낸다(#693).
최초 acquire는 결제 행 잠금 아래 PG 취소 누계(`pgCanceled` = `SUCCEEDED` + `EXTERNAL_PG_REFUNDED`)를 원승인액에서 뺀 잔액을 동결하고,
새 양수 claim을 **INSERT 전용 + flush**로 저장한 뒤 claimId·금액·lease를 같은 짧은 트랜잭션에 저장한다. 다른 PENDING claim은 준비를 막는다.
사전 ID 충돌 또는 동시 PK 충돌은 전체 롤백하며, Executor가 최대 3회 새 트랜잭션으로 재시도한다. 성공 커밋 전에는 PG를 부르지 않는다.
한 번 커밋한 claimId는 바꾸지 않는다. 원장이 없거나 식별자·금액이 어긋나면 수동 확인이며 대체 claim을 만들지 않는다.
기존 `save`도 paymentId·금액·통화 불일치 시 기존 원장을 변경하지 않고 거절한다. 외부 0·음수 claim은 DB/PG 호출 전에 거절한다.
양수 전용 구버전 원장 독자와 같은 형식을 유지하며 #591의 lane·커서·두 seed·가드는 수정하지 않는다.

PG 키는 claimId와 독립적인 `payment-auto-cancel-v1-<paymentId>`다. 의도 생성부터 정확한 문자열을 저장하고 헤더와 cancelRequestId에 그대로 쓴다.
작은 테스트 ID도 토스 길이 제한을 만족한다. 미확정 결과·재시도·재배포에서 키·금액·통화·커밋된 claimId를 재발급하지 않는다.
명시 실행 `PaymentAutoCancelUseCase.execute`는 NEVER이며 Processor의 준비 커밋 뒤 PG Processor(NEVER)를 호출한다.
attempts·nextAttemptAt·firstAttemptAt·2분 lease·token은 영속화한다. 재시도는 실행 시도 후 60초부터 최대 1시간까지 증가한다.
증거 저장과 완료는 유효 token 소유자만 할 수 있고, 결제 상태·SUCCEEDED 원장·완료 의도는 한 트랜잭션으로 커밋한다.

취소 전용 paymentKey GET은 결제키·주문번호·원금·통화·잔액·중복 없는 DONE 취소 이력과 이력합+잔액=원금을 검증한다.
검증된 준비 잔액이 그대로인 OPEN만 같은 키의 POST를 허용한다. POST 2xx만으로 완료하지 않는다.
정확한 고정 사유 `PAYMENT_AUTO_CANCEL:<pgKey>`·금액·선택적 requestId·마지막 transactionKey가 요청별 취소를 가리켜야 증거로 저장하고,
별도 GET에서 같은 거래와 잔액 0을 확인한다. 일반결제의 cancelRequestId는 null일 수 있어 단독 식별 근거로 쓰지 않는다.
POST 직후 증거 저장 전 중단도 GET 이력에 정확한 사유·동결 금액·DONE·마지막 거래키가 하나로 일치하면 거래 증거를 먼저 저장해 복구한다.
외부 같은 금액 취소·표식 부재·모순은 잔액만으로 귀속하지 않고 MANUAL_REVIEW로 남기며 POST하지 않는다.

최초 시도 후 14일부터 POST를 금지한다(토스 15일 유효기간 안의 보수적 여유). 만료 후에도 GET 확정을 먼저 허용한다.
만료된 키의 GET이 timeout/5xx 등 RETRY를 포함해 미확정이면 메타데이터는 수동 확인으로 종결하고 금전 원장은 PENDING으로 보존한다.
유효기간 안의 timeout·5xx·429·서킷·전송 불명은 PENDING/nextAttemptAt으로 재시도한다. 종결 거절·계약 모호성은 고정 사유
`AUTO_CANCEL_MANUAL_REVIEW`만 저장하며 PG 원문을 로그·메타데이터에 싣지 않는다.

운영 적용은 [취소 DDL 문서](payment-cancellation-ddl.md)와 실제 `ddl/payment-auto-cancel.sql`을 따른다.
양수 claimId 보정과 스케줄러·관측 변경은 대상 모듈 컴파일/시험, 생성 스냅숏 일치, 실제 PostgreSQL 이행 시험으로 검증한 뒤 배포한다.
이 문서는 운영 게이트 활성화 승인이 아니다.
#213 어드민 알림은 구현하지 않았다. 자동 취소 MANUAL_REVIEW 는 [관측 API](payment-observation-guide.md) 7번째 버킷 `autoCancelManualReview`로
노출하며(게이트 OFF면 null), operations 소비는 #477 PR 2다. FE/HTTP 응답 계약은 유지한다.

#### 자동 발견·재시도 스케줄러

게이트는 **`payment.auto-cancel.enabled` 하나**이며 기본 false다. ON이면 빠른 훅·실행기·스케줄러·스키마 가드가 함께 활성화된다.
`payment.auto-cancel.scheduler`에는 주기·락 기간·페이지 예산만 둔다. 별도 scheduler.enabled는 사용하지 않으며 남아 있어도 단일 게이트를 우회하거나 스케줄러만 끌 수 없다.

`PaymentAutoCancelScheduler → UseCase → SchedulerFacade → Processor → Port/Adapter` 순서다.
새 `payment.auto_cancel_cursor`는 REJECTED(DONE/PARTIAL_CANCELED 거절), LATE_APPROVED, PENDING(기한 도래·lease 없음/만료)을 독립 순회한다.
이미 의도가 있는 결제는 발견에서 제외한다. cycle 시작 시 payment/intent ID 상한과 due cutoff를 동결하고 제한된 ID keyset만 예약한다.
예약은 5초 REQUIRES_NEW에서 커서 진행까지 커밋하며 PG I/O나 의도 생성을 하지 않는다. 커밋 뒤 발견은 enqueue, PENDING은 명시 실행 UseCase를 호출한다.
후보 실패는 다음 후보, lane 조회 실패는 다음 lane으로 격리한다. 처리 전 프로세스가 중단된 후보도 다음 유한 cycle에서 다시 발견한다.
PENDING은 만료 lease를 다시 획득해 저장된 claimId·PG 키·금액으로 중단 복구한다.

기본 초기/반복 주기는 각 1분, page-size 5·lane당 최대 1페이지다. page-size 1~50·페이지 수 1~10·곱 100 이하를 검사한다.
ShedLock은 `payment.shedlock` 테이블을 공유하되 락 이름 `payment-auto-cancel`과 전용 provider로 분리한다. 기본 락 기간은 15분이다.
명목 예산은 `(발견 2×10초 + PENDING 실행 90초)×page-size×페이지수 + 커서 3×5초×페이지수 + 여유 60초`다.
PENDING은 최대 3회의 충돌 acquire·증거/결과 TX·최대 3회 PG 호출을 포함한다. 더 짧은 락 설정은 기동 실패다.
이는 벽시계 완료 보장이 아니다. JVM 정지 등으로 락이 만료돼 실행자가 겹쳐도 원장 INSERT·고정 ID/키·의도 lease/token fencing이 정합성을 지킨다.

단일 게이트 ON의 가드는 ddl-auto=none에서도 새 커서 컬럼·정확한 세 seed·양수 claim 메타데이터·공용 원장·payment.shedlock을 검사한다.
DB 원문/cause는 보존하지 않는다. #591 커서·두 seed·가드는 변경하지 않는다.
배포는 metadata DDL → scheduler DDL(기존 payment의 status,id 인덱스 포함) → 매핑 validate/생성 DDL 검증 → 전체 실행자 배포 → 별도 활성화 승인 순서다.
전체 스냅숏으로 새 DB를 만들면 CREATE를 반복하지 말고 운영 스크립트의 세 seed INSERT만 적용한다.
롤백은 단일 게이트 OFF·실행자 drain 후 구버전을 배포하고 양수 원장·의도·커서 진행값·PG 키를 보존한다. seed/claimId/키를 초기화하지 않는다.
#213 어드민 알림은 구현하지 않았다. MANUAL_REVIEW 는 관측 API 7번째 버킷으로 노출하고, operations 소비는 #477 PR 2다.

수동 확인은 MANUAL_REVIEW 영속 상태와 고정 사유 `AUTO_CANCEL_MANUAL_REVIEW`로 남긴다.
최초 전이 커밋 후 같은 고정 코드 로그와 태그 없는 `commerce.payment.auto-cancel.manual-review` counter를 기록한다.
롤백·같은 완료의 재호출은 counter를 늘리지 않는다. 커밋 직후 프로세스 중단으로 로그/counter가 유실될 수 있으므로 정확한 누적 사건 원장으로 쓰지 않는다.
gauge 질의는 read-only 트랜잭션 timeout 2초와 JPA query timeout 2000ms를 함께 적용한다. 풀 대기나 전체 scrape의 2초 벽시계 상한을 보장하지 않는다.
`commerce.payment.auto-cancel.manual-review.pending` gauge는 DB의 MANUAL_REVIEW 건수를 다시 조회해 재기동 후에도 대상을 보여 준다.
조회 실패는 0 대신 NaN이며 ID·PG 키·원문·cause를 metric 태그나 로그에 넣지 않는다. 이는 **#213 어드민 알림 전달이 아니다**.

토스 계약 확인: [코어 API](https://docs.tosspayments.com/reference), [취소 안내](https://docs.tosspayments.com/guides/v2/cancel-payment).
고정 사유 표식은 취소 귀속을 보수적으로 판단하기 위한 애플리케이션 규칙이다.

### 8-1. PG 잔액 대조 (#691)

결제 후 취소를 **거절**하면 주문이 다시 출고된다(#17 A4). 그래서 거절하려면 payment 가 "이 클레임으로 환불이 없었다"를 원천에서 확정해야 한다.
`PAYMENT_016` · `017` · `019` 같은 종결 거절 코드는 그 증거가 아니다.

- `016` 에는 여러 경우가 섞여 있다: 콘솔 취소, 같은 결제의 다른 PENDING, PG 성공 뒤 이미 REJECTED.
- `017` 은 이미 일부 환불됐다는 뜻이다.

콘솔 취소는 로컬에 반영되지 않는다(`payment-webhook-guide.md` 취소 웹훅 = MANUAL_REVIEW). 따라서 로컬 결제 상태가 `DONE` 이라도 PG 잔액이 그대로라고 볼 수 없다.
**`016` · `017` · `019` 는 무환불 증거가 아니다.** 거절 전에는 아래 무환불 판정(void)을 부르고 `NO_REFUND_CONFIRMED` 일 때만 거절한다.
이 절은 PG 교차 확인 포트(1a)와 그 포트를 쓰는 무환불 판정 계약(1b)을 함께 적는다.

- **포트** — `PaymentGatewayPort.inquireRetention(payment, expectedBalance)` 는 토스 결제키 GET 을 한 번 부르고, `MATCHED` · `MISMATCHED` · `UNKNOWN` · `UNSUPPORTED` 중 하나로 답한다.
  - `expectedBalance` 는 결제액 − `pgCanceled`(`SUCCEEDED` + `EXTERNAL_PG_REFUNDED`)다. PG 밖 환불(`OFF_PG_REFUNDED`)은 PG 잔액을 줄이지 않으므로 빼지 않는다.
  - 응답의 신원 · 총액 · 통화 · 취소 이력 검증은 자동 취소 조회(`inquireCancellation`)와 같다. 이력은 전부 `DONE`, 거래키 중복이 없어야 하고, 이력 합 + 잔액 = 결제액이어야 한다.
  - **관측 잔액(#693)** — `PgRetentionQueryResult.observedBalance` 는 PG 가 답한 잔액이다. 응답 계약을 지켰고 결제 상태가 잔액과 맞을 때(`MATCHED` · `MISMATCHED`)만 있고,
    `UNKNOWN` · `UNSUPPORTED` 는 근거가 없어 언제나 null 이다(생성자가 강제). 외부 확인 환불 기록(§8)이 "원장에 없는 환불액 = (결제액 − `pgCanceled`) − 관측 잔액"을 계산하는 데 쓴다.
    `PaymentGatewayProcessor.inquireRetention` 이 `Retention(outcome, observedBalance)` 로 올려 준다.
    무환불 판정(void)은 지금처럼 `state` 만 본다.

| 조회 결과 | 판정 |
|-----------|------|
| 4xx · 5xx · 429 · 타임아웃 · 서킷 열림 · 연결 실패 | `UNKNOWN` |
| 응답 계약 위반(신원 · 총액 · 이력 · 잔액) | `UNKNOWN` |
| 결제 상태가 잔액과 맞지 않음 — 잔액 = 결제액 ↔ `DONE`, 0 ↔ `CANCELED`, 그 사이 ↔ `PARTIAL_CANCELED`. 그 밖의 상태(`WAITING_FOR_DEPOSIT` 등)와 상태 누락도 여기 | `UNKNOWN` |
| 상태는 잔액과 맞는데 잔액 ≠ `expectedBalance` | `MISMATCHED` — 원장에 없는 환불이 PG 에 있다 |
| 상태가 잔액과 맞고 잔액 = `expectedBalance` | `MATCHED` |
| 대조 대상이 아닌 결제(가상계좌 · KRW 외 · 결제키 없음) — PG 를 부르지 않음 | `UNSUPPORTED` |
| 호출자 입력 오류(`expectedBalance` 통화가 결제와 다르거나 결제액보다 큼) — PG 를 부르지 않음 | `UNKNOWN` |

- **근거는 `MATCHED` 만** — 무환불 확정의 근거는 `MATCHED` 하나다. 나머지 셋은 모두 거절 금지 쪽으로 닫힌다. `MISMATCHED` 만 "외부 환불 감지"로 읽을 수 있다.
  `UNKNOWN` 은 다시 물으면 바뀔 수 있고, `UNSUPPORTED` 는 다시 물어도 바뀌지 않는다(자동 확정 불가 — '환불 없음'은 #795 수동 봉인(`manual-no-refund-seal.md`),
  PG 밖으로 '환불함'은 근거를 넣은 수동 환불 확정(#879). 근거 없는 #693 수동 환불 확정은 PG 증거가 필요해 이 결제에서는 `ORDER_062` 다).
- **대상** — 카드 · 간편결제처럼 취소가 동기로 잔액에 반영되는 **KRW 결제만** 대조한다. 아래는 PG 를 부르지 않고 `UNSUPPORTED` 다.
  - 가상계좌: 환불이 환불 계좌 송금이라, 끝나지 않은 환불이 조회에 보이지 않을 수 있다.
  - USD(PayPal 비동기 환불)
  - 결제키가 없는 결제
- **합계 판정의 전제(#693 에서 다시 씀)** — 합계 대조는 "로컬 PG 취소 집합 = PG 가 실제로 취소한 것" 일 때만 성립한다.
  - PG 취소 집합 = `SUCCEEDED` ∪ `EXTERNAL_PG_REFUNDED`. `SUCCEEDED` 는 PG 취소가 `Succeeded` 를 돌려준 뒤에만 `complete()` 가 기록하고,
    `EXTERNAL_PG_REFUNDED` 는 PG 관측 잔액으로 "원장에 없는 환불액 ≥ 금액"을 확인한 뒤에만 기록한다(PR B).
  - 기대 잔액 = 결제액 − `pgCanceled`. `OFF_PG_REFUNDED` 는 PG 잔액에 보이지 않으므로 여기에 넣지 않는다 — 넣으면 OFF_PG 가 있는 모든 결제가 `MISMATCHED` 가 된다.
  - 남은 금액(retained) = 결제액 − `refundedTotal`. 이미 고객에게 돌려준 돈은 PG 경로든 아니든 다시 환불할 여지에서 뺀다.
  - PG 거래 없이 `SUCCEEDED` 를 기록하는 경로는 만들지 않는다. PG 밖 환불은 반드시 `OFF_PG_REFUNDED` 로 남긴다 — `SUCCEEDED` 로 적으면 이 전제가 깨진다.
    PG 채널 기록의 근거를 거래 단위로 묶어야 하면(거래키 저장) 합계 대조 대신 로컬 거래키 집합을 `cancels[]` 와 맞추는 방식으로 바꾼다(별도 이슈).
- **경합** — `MATCHED` 는 GET 시점의 사실이다. 이 결과를 쓰는 쪽은 결제 행 잠금 아래에서 두 가지를 다시 확인한 뒤 봉인한다.
  - 대상 claim 이 PENDING 이 아니다
  - 두 합계(`PaymentCancelLedger` — `pgCanceled` · `refundedTotal`)가 GET 직전과 같다. PG 합계가 같아도 OFF_PG 기록이 새로 생겼으면 바뀐 것이다
- **서킷** — 승인과 같은 `toss` 서킷을 쓴다. 이 조회는 어드민 동작 1회당 한 번이다. 자동 재시도 스케줄러에 붙이지 않는다 — 토스 장애 때 이 GET 의 타임아웃이 쌓여 서킷이 열리면 승인 요청을 보내지 못한다.

#### 무환불 판정 · 봉인 계약 (#691 PR 1b)

`POST /internal/v1/payments/{paymentId}/cancellations/{claimId}/void` — `SERVICE_order-service` 만(`@Hidden`).
본문 `{orderId, amount, currency}` 는 **접수 때 클레임에 저장한 값**이다(`orderId` 는 문자열로 보내도 된다).
**paymentId 는 클레임이 속한 주문의 결제 기록에서 서버(order)가 직접 꺼낸다** — 어드민 입력을 그대로 싣지 않는다. payment 는 결제의 주문이 `orderId` 와 같은지 다시 본다.
멱등 키 헤더는 없다 — 경로 claimId 가 키다. 검증 400 은 `orderId` 필수 `PAYMENT_101` · 양수 `102`, 금액 0 이하 `110`, 통화 누락 `111`, claimId 양수 아님 `123`,
`paymentId` 양수 아님 `115` · 숫자 아님 `198` 이다.

판정은 오류가 아니라 **200 데이터**다. 응답 `{paymentId, claimId, outcome, reason, paymentStatus(metadata), retainedAmount({amount, currency}), sealed}`.
`retainedAmount` = 결제액 − 이 결제의 환불 합계(`refundedTotal` = `SUCCEEDED` + `EXTERNAL_PG_REFUNDED` + `OFF_PG_REFUNDED`)다 — PG 결과와 무관하게 같은 식이다.
order 는 **`outcome` 이 `NO_REFUND_CONFIRMED` 일 때만** 클레임을 거절한다.
`sealed` 는 outcome 과 따로, 판정에 쓴 스냅숏 시점(PG 대조가 확정되지 않았으면 tx1, 확정이면 tx2)에 이 claimId 가 payment 에서 영구 거부되는 상태(`VOIDED` 또는 `REJECTED` 행이 있음)인지다. `NO_REFUND_CONFIRMED` 이면 언제나 true 이고,
`UNCONFIRMED` 여도 true 일 수 있다(예: `VOIDED` 뒤 PG 장애, 유예 중인 `REJECTED`). 거절 판단에 쓰지 않는다.

오류는 결제 후 취소 준비(`PaymentCancelProcessor.prepare`)와 같은 순서로 본다. 위에서부터 처음 걸리는 것이 답이다.

| 순서 | 오류 | 코드 |
|------|------|------|
| 1 | claimId 양수 아님(검증을 지나친 호출) | 409 `PAYMENT_019` — DB · PG 전 |
| 2 | 결제 없음 | 404 `PAYMENT_001` |
| 3 | 결제의 주문이 본문 `orderId` 와 다름 — 다른 주문의 결제를 가리킴 | 409 `PAYMENT_019` |
| 4 | 자동 취소(#579)가 가진 claimId | 409 `PAYMENT_019` |
| 5 | 통화가 결제와 다름 | 409 `PAYMENT_017` |
| 6 | 이 claimId 행과 결제 · 금액 · 통화가 다름 | 409 `PAYMENT_019` |
| — | 봉인 INSERT 가 같은 claimId 의 **다른 결제** 행과 부딪침(tx2) | 409 `PAYMENT_012` — 다시 부르면 6 의 `019` 다 |

Facade 는 `NEVER` 다. tx1(결제 행 `PESSIMISTIC_WRITE`) 스냅숏 → PG 조회(트랜잭션 밖) → tx2(재잠금) 재확인 · 봉인 순서다. 위에서부터 처음 맞는 행이 판정이다.

| 순서 | 조건 (tx1) | outcome | reason | PG |
|------|------------|---------|--------|----|
| 1 | 결제 상태가 `DONE` · `PARTIAL_CANCELED` · `CANCELED` 가 아님(`LATE_APPROVED` · 승인 전 · 실패 등) | `UNCONFIRMED` | `PAYMENT_STATE_UNSUPPORTED` | 안 부름 |
| 2 | 이 claimId 행 `SUCCEEDED` | `REFUNDED` | `CLAIM_REFUND_SUCCEEDED` | 안 부름 |
| 2' | 이 claimId 행 `EXTERNAL_PG_REFUNDED` · `OFF_PG_REFUNDED`(외부 확인 환불, #693) | `REFUNDED` | `CLAIM_REFUNDED_EXTERNALLY` | 안 부름 |
| 3 | 이 claimId 행 `PENDING` | `UNCONFIRMED` | `CLAIM_REFUND_PENDING` | 안 부름 |
| 4 | 이 claimId 행 `REJECTED`, 거절 기록(`updated_at`) 뒤 유예 안(또는 시각 모름) | `UNCONFIRMED` | `REJECTION_SETTLING` | 안 부름 |
| 5 | 이 claimId 행이 판정 규칙이 모르는 상태 — `switch default`, 닫힌 쪽 | `UNCONFIRMED` | `CLAIM_STATE_UNSUPPORTED` | 안 부름 |
| 6 | 같은 결제에 다른 claimId 의 `PENDING` | `UNCONFIRMED` | `OTHER_CANCEL_PENDING` | 안 부름 |
| 7 | 남은 금액(결제액 − `refundedTotal`) < 요청 환불액. 요청액이 결제액보다 큰 경우도 여기다 | `UNCONFIRMED` | `RETAINED_SHORT` | 안 부름 |
| 8 | 후보 — 행 없음 · `VOIDED` → `CLAIM_NEVER_REQUESTED`, 유예 지난 `REJECTED` → `PG_REJECTED` | PG 결과로 | | 부름 |

`RETAINED_SHORT` 는 이 클레임이 환불될 여지가 원장으로 설명되지 않는 경우다(다른 클레임 전액 환불 등). 남은 금액 = 환불액이면 통과한다.

후보는 `inquireRetention(payment, 결제액 − pgCanceled)` 로 대조한다(OFF_PG 는 빼지 않는다).

| PG 결과 | 판정 |
|---------|------|
| `UNKNOWN` | `UNCONFIRMED` · `PG_UNAVAILABLE` — 봉인하지 않음 |
| `UNSUPPORTED` | `UNCONFIRMED` · `PG_CHECK_UNSUPPORTED` — 봉인하지 않음. 다시 불러도 같다(가상계좌 · KRW 외 · 결제키 없음). order 는 이 사유만 `UNVERIFIABLE` 로 옮겨 '환불 없음' 수동 확정(#795)으로 안내한다 |
| `MISMATCHED` | `UNCONFIRMED` · `PG_LEDGER_MISMATCH` — 봉인하지 않음 |
| `MATCHED` | tx2 재확인으로 |

tx2 는 결제 행을 다시 잠그고 스냅숏(이 claimId 행 상태 · 두 합계(`PaymentCancelLedger`) · 결제 상태 · 다른 `PENDING` 없음 · 남은 금액 ≥ 환불액)이 tx1 과 같은지 본다.
다르면 `UNCONFIRMED` · `LEDGER_CHANGED` 이고 아무것도 쓰지 않는다. 같으면 행이 없을 때만 `VOIDED` 를 **엄격 INSERT**(saveAndFlush)하고,
`REJECTED` · `VOIDED` 는 쓰지 않은 채 `NO_REFUND_CONFIRMED` · `sealed=true` 다. 확인이 먼저, 봉인이 뒤다 — 미확정인데 봉인만 남는 상태를 만들지 않는다.
스냅숏이 "행 없음"이었는데 지금 같은 결제 · 금액 · 통화의 `VOIDED` 가 있으면 동시 void 가 먼저 봉인한 것이다 — INSERT 없이 `NO_REFUND_CONFIRMED` 다.
같은 결제의 void 들은 결제 행 잠금으로 줄을 서므로 뒤 void 는 앞 void 의 `VOIDED` 를 본다. 그래서 INSERT 유니크 위반(409 `PAYMENT_012`)은
같은 claimId 를 **다른 결제**로 쓴 경우에만 난다 — 그 트랜잭션은 이미 롤백 전용이라 재조회로 바꾸지 않고 012 로 답한다.

- **봉인 효과** — `VOIDED` 는 `REJECTED` 와 같이 결제 후 취소 준비가 409 `PAYMENT_016` 으로 영구 거절하고 PG 를 부르지 않는다. 확정 · 거절 경로는 `PENDING` 이 아니라 손대지 않는다.
  `VOIDED` 금액은 어떤 취소 합계(누계 한도 · 자동 취소 잔액 · PG 기대 잔액)에도 넣지 않고, 어드민 환불 실패 필터(`REJECTED` 존재)에도 잡히지 않는다.
  `VOIDED` 에서 나가는 길은 하나다 — PG 증거로 검증한 외부 확인 환불(`EXTERNAL_PG_REFUNDED`, §8 "외부 확인 환불 기록 명령"). 그 밖에는 봉인이 영구다.
- **유예** — `payment.cancellation.void.rejection-settle-grace`(기본 60초, 0 이하는 기동 실패). `REJECTED` 의 거절 시각은 `payment_cancel.updated_at` 이다 —
  `REJECTED` 에서 나가는 전이는 외부 확인 환불 하나뿐이고, 그 뒤 행은 `REJECTED` 가 아니라 이 판정의 2' 행(`CLAIM_REFUNDED_EXTERNALLY`)이다.
- **재호출 멱등** — 같은 claimId 로 다시 부르면 `VOIDED` 가 있어도 매번 PG 를 다시 대조하고 그때의 판정을 답한다. `VOIDED` 뒤 PG 가 `MATCHED` 가 아니면
  `UNCONFIRMED`(`PG_LEDGER_MISMATCH` · `PG_UNAVAILABLE` · `PG_CHECK_UNSUPPORTED`) · `sealed=true` 로 답하고 `VOIDED` 행은 그대로 둔다.
- **재호출 상한** — order 의 void 재호출은 백오프 · 상한을 둔다. 어드민 동작 1회당 1회이며 자동 재시도 루프를 만들지 않는다 — 이 조회는 승인과 같은 `toss` 서킷을 쓴다.
  - **order 쪽 구현 (#17 A4 PR-2)** — 대표의 취소 거절 `POST /api/v1/admin/claims/{claimId}/cancellation-rejection` 한 번이 void 한 번이다. 부르는 곳은
    `ClaimCancellationVoidProcessor` 하나뿐이고(트랜잭션 밖 `NEVER`, ArchUnit 시험으로 고정), order 자격 확인(tx1)을 통과한 클레임에만 부른다 — 결과 미확인
    (`REFUND_UNCONFIRMED`) 클레임은 부르지 않아 봉인으로 다시 시도 경로가 막히지 않는다. 어드민 상세 · 재시도 스케줄러 · 고객 요청은 부르지 않고, 다시 부르는 것은
    운영자가 다시 누를 때뿐이다(자동 재시도 없음). 위 "백오프 · 상한" 은 order 의 전용 서킷 `payment-cancellation-void`(환불 실행 `payment-cancellation` 과 분리,
    연속 3회 실패면 60초 열림)가 맡는다 — 열린 동안 거절은 503 `ORDER_054` 로 막히고 payment 를 부르지 않는다. 대표만 누르는 동작이라 연타 제한은 따로 두지 않는다.
    order 는 `outcome` 만 보고(`REFUNDED` 409 `ORDER_052` · `UNCONFIRMED` 409 `ORDER_053` · `UNAVAILABLE` · 호출 예외 503 `ORDER_054`), `reason` 은 로그에만 남긴다 —
    예외는 어댑터가 `outcome` 으로 옮기는 둘뿐이다: `PG_UNAVAILABLE` → `UNAVAILABLE`(054), `PG_CHECK_UNSUPPORTED` → `UNVERIFIABLE`(#795 — '환불 없음' 수동 확정이
    켜져 있으면 409 `ORDER_078` 로 수동 확정을 안내하고, 꺼져 있으면 기존 053).
  - **order 쪽 수동 확정 (#795 PR-B)** — 대조 불가 결제의 '환불 없음'은 대표의 `POST /api/v1/admin/claims/{claimId}/no-refund-confirmation` 한 번이 수동 봉인
    (`manual-no-refund`) 한 번이다. 부르는 곳은 `ClaimManualNoRefundProcessor` 하나뿐이고(트랜잭션 밖 `NEVER`, ArchUnit), 기능 플래그
    `order.claim.manual-no-refund.enabled` 가 켜져 있고 tx1 자격(일반 거절과 같은 R1~R7)을 통과한 클레임에만 부른다. 실행자는 JWT 관리자, 출처는 `PG_CONSOLE`,
    메모는 다듬지 않은 원문이다. 확정(`MANUAL_CONFIRMATION`)이면 일반 거절과 같은 tx2 로 거절을 기록한다. `REFUNDED` 409 `ORDER_052`, 미확정 409 `ORDER_079`(안내 묶음별 문구),
    결과 확인 불가 · 호출 예외 503 `ORDER_080` 이다. 흐름 · 실패 표는 `order-flow-guide.md` §5 "'환불 없음' 수동 확정", 분류 표는 `manual-no-refund-seal.md` 다.
    응답의 `sealed` 는 order 포트 결과에 싣지 않아 "미확정 + 봉인" 막다른 상태(아래 표)를 order 가 따로 알리지 않는다 — #693 몫이다.
    봉인 뒤 order 의 거절 기록(tx2)이 지면(주문 잠금 · 낙관락 409 `ORDER_037`) payment 는 봉인됐고 order 는 환불 실패 그대로다. 상세를 다시 읽어 다시 거절하면
    같은 판정(`NO_REFUND_CONFIRMED`)을 다시 받아 끝난다(order warn 로그: 결제 · 클레임 아이디). 그 사이 다른 대표가 환불 완료로 확정했다면 `VOIDED` 와 order
    `REFUNDED` 가 갈라져 #693 탈출 경로로 맞춘다.
- **경합** — void 와 같은 클레임의 결제 후 취소 준비가 겹치면 결과는 둘 중 하나다: `VOIDED` + 준비 016, 또는 `PENDING` + void `UNCONFIRMED`(`CLAIM_REFUND_PENDING` · `LEDGER_CHANGED`).
  같은 클레임의 void 둘이 겹치면 둘 다 `NO_REFUND_CONFIRMED` 이고 `VOIDED` 행은 하나다. 모두 결제 행 잠금으로 줄을 선다(`PaymentCancelVoidContract`).
- **PENDING 14일 막다른 길** — 생성 14일이 지난 `PENDING` 은 PG 재전송을 막으므로(§8 #16 PR-2) void 도 영영 `CLAIM_REFUND_PENDING` 이다. 출구는 수동 확정(#693)이다 —
  외부 확인 환불 기록이 생성 14일 + 여유(기본 1시간)가 지난 `PENDING` 을 PG 검증을 통과할 때 바꾼다(§8 "외부 확인 환불 기록 명령").

| 실패 · 수습 | 결과 |
|-------------|------|
| 봉인 커밋 뒤 응답 유실 | order 가 같은 claimId 로 다시 부르면 PG 를 다시 대조한다. 원장 · PG 가 그대로면 같은 판정(`NO_REFUND_CONFIRMED`)이다. 그 사이 다른 환불(다른 claim 의 `SUCCEEDED` · 콘솔 환불 · 다른 PENDING)이 생기면 `UNCONFIRMED` + `sealed=true` 다 — 거절도, 환불 준비(016)도 안 되는 막다른 상태이고, 이 클레임은 수동 확정(#693) 대상이다 |
| PG 장애 · 서킷 열림 | `PG_UNAVAILABLE` — 봉인하지 않는다. order 는 거절을 막고 나중에 다시 부른다 |
| 운영 DDL(`VOIDED` check) 미적용 | 봉인 INSERT 가 check 위반으로 500 — 원장은 그대로, order 는 거절을 막는다(안전 쪽 실패). [취소 DDL 문서](payment-cancellation-ddl.md) "#691 VOIDED 상태" |
| 대조 불가 결제(`PG_CHECK_UNSUPPORTED`)의 무환불 | 대표의 '환불 없음' 수동 확정(#795)으로 근거와 함께 봉인한 뒤 거절한다. 응답 유실(`ORDER_080`) · order 기록 실패는 같은 대표 · 같은 메모로 다시 보낸다(다르면 `PAYMENT_019` → `ORDER_079`) — `manual-no-refund-seal.md` 런북 |
| 봉인 뒤 운영자가 환불을 원함 | payment 는 그 claimId 로 `016` 이다. 토스 콘솔에서 환불하고 수동 확정(#693)으로 원장을 맞춘다 — 그 전까지 이 결제의 PG 대조는 `PG_LEDGER_MISMATCH` 다 |

## 9. 해외 결제 (USD · PayPal)

- 금액은 **USD 센트(minor unit) 정수**로 저장하고, PG 요청 시 adapter 가 소수 표현(`89.50`)으로 바꾼다.
  이 변환은 `shared-commerce` 의 `CurrencyCode.fractionDigits` 를 쓴다 — 서비스마다 다시 계산하지 않는다.
- USD 가격 정책은 **관리자 수동 고정 가격**으로 확정했다(#20 A). 상품×통화 기본가·정가와 SKU×통화 추가금을 사용하며 환율 환산은 하지 않는다.
  정본은 [usd-pricing-guide.md](usd-pricing-guide.md)다. 가격행·명시 통화·nullable SKU 가격은 구현 전 목표이며 현재 결제는 KRW만 허용한다.
  B~E 구현과 신규 구매 gate 검증·별도 개방 승인 전에는 신규 명시 통화 USD 기능을 노출·활성화할 수 없다.
  기존 USD 상품도 이행 시 실제 통화로 보존하며, 취소·환불은 현재 가격이 아닌 원승인 통화·금액을 따른다.
- 해외 주문은 국내 주문서와 결제수단 목록이 다르다 (USD → PayPal·해외카드만).

### 샌드박스 전 합성 검증 (#21)

| 검증 경계 | 합성 시험에서 확인하는 결과 |
|---|---|
| 준비 · 승인 전 대조 (#1264 · #1349) | USD 주문 준비는 `PAYMENT_005`다. 승인 본문의 금액·통화 또는 서버 주문 요약의 금액·통화·주문 ID가 어긋나면 승인 호출 전에 거절한다. 같은 고객 멱등 키로 정정한 KRW 간편결제의 승인은 1회 기록된다. |
| 승인 보류 · PG 재확인 (#1277) 및 고객 재요청 | 승인 응답의 최소 단위 숫자가 같아도 통화가 다르면 `UNKNOWN(APPROVAL_MISMATCH)`이다. 같은 결제키와 원래 본문을 재전송하면 고객 멱등 키를 유지하거나 바꿔도 `UNKNOWN`이다. 단건 PG 조회의 `EXPIRED`로 `FAILED`를 확정한 뒤에는 같은 고객 멱등 키에 `FAILED`, 새 키에 409 `PAYMENT_006`을 반환한다. 고객 재요청으로 인한 추가 승인·조회·주문 요청과 승인 이벤트는 0건이다. |
| USD 조회 · 부분취소 응답 정밀도 (#1264 · #1277) | 조회의 1센트와 `long` 최대값을 정확히 읽고 센트 미만 금액과 범위 초과를 거절한다. 89.50 USD에서 1센트를 부분취소한 합성 응답은 잔액 89.49를 성공으로, 89.4901을 미확정으로 해석한다. |
| USD 부분취소 재시도 | 합성 승인 USD 행에서 잔액 89.4901을 받으면 원장은 `PENDING`이다. 같은 클레임의 1센트 요청을 재시도해 잔액 89.49를 받으면 원장 한 건을 `SUCCEEDED`로 바꾼다. 확정된 요청을 재전송해도 추가 취소 호출은 없다. |

근거는 `PaymentConfirmWebIntegrationTest`, `TossPaymentsResponseSupportTest`, `TossCancelResponseTest`다.
KRW 간편결제 응답의 수단·제공자 기록과 `해외간편결제` 표시명의 `OTHER` 변환은 응답 매핑 증거다. 샌드박스의 해외 수단 허용 여부와 실제 승인·부분환불은 별도 검증 항목이다.

## 10. 대사 (reconciliation)

PG 정산 내역을 우리 결제 기록과 매일 대조한다(#219). **수집 · 대사는 payment-service 의 `settlement` 컨텍스트**가 하고, 정기 실행은 operations 작업 엔진(#212)의
정기 작업이 internal API 를 부른다(PR2 — 시간 기준 트리거 예외, `architecture-guide.md` §8). 어드민 조회는 PR3a, 불일치 직접 해소는 PR3b, 재대사 진입은 PR3c, CSV 는 PR4 다.
별도 batch 서비스는 두지 않는다.

- **기능 플래그 `payment.settlement.enabled`(env `PAYMENT_SETTLEMENT_ENABLED`) 기본 OFF.** 꺼져 있으면 대사 요청을 DB · PG 전에 409 `SETTLEMENT_001` 로 거절한다.
  아래 미확인 가정을 고객사 · 토스와 확인하고 운영 DDL(새 표 셋)을 적용한 뒤에만 켠다. 켜면 기동 때 표 · 칼럼을 확인한다(`PaymentSettlementSchemaGuard`).
- **진입** — `POST /internal/v1/settlements/reconcile` 본문 `{soldDate: "yyyy-MM-dd"}`, `SERVICE_operations-service` 만(`@Hidden`, `Cache-Control: no-store`).
  매출일은 필수(`SETTLEMENT_101`)이고 **어제(KST) 이전 · 90일 전까지만** 받는다 — 오늘(KST) 이후는 400 `SETTLEMENT_102`다. 오늘은 PG 정산 자료가 일부라 오탐(PG 누락 · 금액 불일치)을 만든다.
  형식 오류는 `PAYMENT_100` 이다. 응답 `{soldDate, itemCount, pgAmountTotal{amount, currency}, mismatchCount, newMismatchCount, autoClearedCount, graceDeferredCount,
  approvalUncollectedCount, netZeroSkippedCount, staleDeletedCount, status(metadata)}` — 결제키 · 주문/회원/결제 식별자는 싣지 않는다. `pgAmountTotal` 은 승인 + · 취소 − 합이라 음수일 수 있다.
- **기준일** — PG 매출일(soldDate, KST 날짜). 같은 매출일을 몇 번 불러도 결과가 같다(멱등) — 정기 실행은 매일 07:00 에 최근 7일을 다시 부른다(PR2).
- **매출일 리스 · 실행 아이디(runId)** — 매출일(통화)마다 `settlement_day` 한 행이다. 실행은 **PG 를 부르기 전에** 그 행을 잡는다(`claim` — Snowflake runId · 시작 시각, 상태 COLLECTING,
  `for no key update nowait` 잠금). 이후의 저장 · 대사 · 실패 기록은 모두 그 runId 가 맞아야 한다 — 리스가 풀려 다른 실행이 넘겨받은 뒤 늦게 끝난 실행이
  새 요약을 덮거나, 늦게 실패한 실행이 대사 완료를 FAILED 로 되돌리지 못한다(불일치는 409).
  리스 안의 COLLECTING 을 다시 잡으려 하면 PG 호출 없이 409 `SETTLEMENT_002` 다. 리스는 15분이고, 리스가 끝난 COLLECTING 은 끝을 기록하지 못한 죽은 실행으로 보고 넘겨받는다.
- **흐름** — Facade 는 트랜잭션을 걸지 않는다. ① 플래그 · 날짜 확인 → ② claim(짧은 트랜잭션 5초) → ③ PG 수집(트랜잭션 밖, 모든 페이지) → ④ 짧은 트랜잭션(30초): 매출일 COLLECTED +
  거래(`pg_settlement_item`) 거래키 upsert + **이번 응답에 없는 같은 매출일의 기존 거래 삭제**(PG 가 정산 내역에서 뺀 거래가 다음 대사에 남지 않게 — 지운 수는 `staleDeletedCount`) →
  ⑤ 대사 트랜잭션(30초): 매출일 행 재잠금(이 실행의 COLLECTED 인지 확인) · payment 원장 조회(`PaymentLedgerProcessor` — 결제키 IN · 승인 기간 · 취소 IN) · 판정 ·
  불일치(`settlement_mismatch`) 기록 · RECONCILED. 원장 조회와 기록은 한 트랜잭션(READ COMMITTED — 문장 단위 스냅숏)이라 질의 사이에 커밋된 취소는 다음 재대사가 바로잡는다.
  ③~⑤ 가 실패하면 이 runId 로 매출일을 FAILED 로 남기고 원래 오류를 올린다 — PG 수집 실패는 503 `SETTLEMENT_003`, 시간 초과(쿼리 타임아웃 · 트랜잭션 시간 초과)는 503 `SETTLEMENT_004`,
  그 밖의 계약 위반 · 데이터 오류는 500 이다. 다른 실행이 매출일을 넘겨받아 생긴 409 는 그 실행의 행이라 FAILED 로 바꾸지 않는다. 실패 기록이 실패해도 원래 오류를 가리지 않는다.
- **시간 상한 · 호출자 timeout** — 어댑터의 수집 전체 상한은 10분(넘으면 `UNAVAILABLE`)이고, JDK `HttpURLConnection` 이 끊긴 GET 을 한 번 더 보낼 수 있어 최악은 10분 + 2분이다.
  서버 최악 처리 시간 = claim 5초 + 수집 12분 + 저장 30초 + 대사 30초 ≈ **13분**, 리스 15분은 그보다 길다(남는 2분은 인스턴스 간 시계 차이 · 실패 기록 몫).
  **호출자(operations) Feign read timeout 은 13분 이상 · 15분 이하**로 둔다 — 더 짧으면 호출자가 포기한 뒤에도 서버 실행이 이어져 재호출이 409 가 되고,
  리스보다 길면 죽은 실행의 리스가 풀린 뒤에도 기다린다.
- **PR2 플래너 규칙** — 날짜를 **하나씩 차례로(최신 날짜부터)** 부른다. 병렬로 부르지 않는다 — 다른 날짜의 대사가 같은 결제의 불일치 행을 두고 겹치면 교착(409)이 날 수 있고,
  PG 호출이 겹쳐 429 가 늘어난다. **409 를 "끝난 것"으로 보지 않는다** — 그 날짜는 아직 진행 중이거나 다른 실행이 넘겨받은 것이라 다음 주기 · 백오프 재시도로 다시 확인한다.
  503 `003` · `004` 도 재시도 대상이다.
- **operations 호출 작업 (#219 PR2)** — operations-service `settlementreconcile` 컨텍스트의 작업 종류 **`SETTLEMENT_RECONCILE`**(어드민 작업 이름 "정산 대사", 조회 권한 `SETTLEMENT_READ`).
  핸들러 `SettlementReconcileJobProcessor` 가 **오늘(KST) 기준 어제부터 7일 전까지**를 최신부터 하나씩 차례로 위 internal 에 요청한다(병렬 없음, 날짜마다 checkpoint "n/7일 확인").
  - **날짜별 결과** — 성공이면 `newMismatchCount` 를 합산한다. 409 `002` · 503 `003`/`004` · 연결 실패 · 읽기 시간 초과 · 서킷 열림은 **그 날짜만 미완료**로 세고 다음 날짜를 계속한다.
    끝에 미완료가 있으면 재시도 가능한 실패(백오프 재시도, 시도 상한 3)다 — 날짜별 멱등이라 전체를 다시 돌려도 안전하다(확인한 날짜는 같은 결과로 한 번 더, 못 한 날짜는 새로 채운다).
    409 `001`(payment 기능 꺼짐)과 그 밖의 4xx(`101`/`102` · 인가 · 형식) · 계약과 다른 2xx 는 **즉시 재시도 불가 실패**다. 이 서비스의 플래그가 꺼져 있어도 같다("정산 대사가 꺼져 있습니다").
  - **플래그 · 정기 실행 기본 OFF** — `operations.settlement-reconcile.enabled`(env `SETTLEMENT_RECONCILE_ENABLED`, 기본 false, 비밀 아님). 플래너
    `operations.jobs.planner.schedules` 에는 **기본 등록하지 않는다** — `application.yml` 에 주석 예시만 있다
    (`type: SETTLEMENT_RECONCILE` · `cadence: DAILY` · `time: "07:00"` · `zone: Asia/Seoul` · `payload-json: "{}"`).
  - **호출 설정** — Feign `settlementReconcileClient`(connect 2초 · **read 15분**, 위 13분 이상 · 15분 이하), 서킷 전용 인스턴스 **`payment-settlement`**(결제 관측 조회의 `payment-service` 서킷과
    분리 — 15분짜리 호출이 관측 서킷을 흔들지 않게. 4xx 는 `ignore-exceptions`). 하루 7번만 부르는 작업이라 서킷은 열릴 일이 드물다.
  - **시간 상한 · 리스** — 한 시도의 `maxRunDuration` 은 2시간(7일 × 호출 한 번 최악 15분 = 105분보다 길다). 리스는 엔진 기본(5분)이다 — 호출 스레드가 15분 막혀도 heartbeat 는
    전용 스케줄러가 1분마다 리스를 연장하므로 같은 작업이 두 워커에서 돌지 않는다(`architecture-guide.md` §10). 인스턴스당 동시 실행 1건.
  - **불일치 알림** — 시도가 끝날 때(성공 · 실패 · 취소 · 리스 상실) 이미 확인한 날짜의 신규 불일치 합계가 1 이상이면 `ANOMALY` · 주의 알림을 **수신자(ADMIN · OWNER, `SETTLEMENT_READ` 보유 역할과 같다)마다 1건**
    남기고(`sourceType=SETTLEMENT_MISMATCH`, 링크 `/admin/jobs/{작업 아이디}`) 커밋 뒤 SSE 로 민다. 제목은 건수만("정산 대사에서 맞지 않는 거래 N건이 새로 나왔습니다") — 거래키 · 결제키 · 주문번호 · 금액을 싣지 않는다.
    알림 실패는 작업을 실패시키지 않는다. 시도마다 알려도 같은 건이 두 번 가지 않는다 — `newMismatchCount` 는 새로 열리거나 다시 열린 불일치만 세므로 이미 열린 건은 다음 시도에서 0 이다.
  - **켜는 순서** — ① payment 운영 DDL(새 표 셋) 적용 · 미확인 가정 확인 → ② payment `PAYMENT_SETTLEMENT_ENABLED=true` → ③ operations `SETTLEMENT_RECONCILE_ENABLED=true` →
    ④ 플래너 `schedules` 에 위 항목을 더해 재배포 → ⑤ (처음 한 번) 90일 백필. 거꾸로 켜면 첫 호출이 409 `001` 로 즉시 실패한다.
  - **날짜 범위 payload · 90일 백필(#219 PR3c)** — payload 가 `{}` 면(플래너) 위처럼 어제부터 7일 전이고, `{"from":"yyyy-MM-dd","to":"yyyy-MM-dd"}` 면 그 범위(포함)를 종료일부터 최신순으로 대사한다.
    **한 작업은 7일 이하**다 — 실행 시간 상한 2시간이 날짜당 최악 약 15분 × 7일 기준이라서다. 어드민이 `POST /api/v1/admin/settlement-reconcile-jobs`(`api-design-guide.md` §2-15, 권한 `SETTLEMENT_MANAGE`)로 기간을 등록하면
    종료일부터 7일씩 끊은 묶음마다 작업이 하나 생긴다(90일 = 13개). 작업은 인스턴스당 동시 1건이라 묶음이 차례로 돈다. 형식 오류 · 7일 초과 · 종료일이 오늘 이후인 payload 는 재시도 없는 실패이고,
    **등록 뒤 날이 바뀌어 오늘 − 90일보다 앞선 날짜는 건너뛰며**(payment 가 어차피 거절할 날짜) 요약에 "기간이 지나 건너뜀 n일" 로 남는다. 요약의 분모는 그 작업이 실제로 대사하는 일수다.
- **동시 실행** — 같은 매출일은 claim 의 잠금(NOWAIT) · 리스로 둘째가 PG 호출 전에 409 `SETTLEMENT_002` 다. 첫 실행 경합은 매출일 유니크 키(매출일, 통화), 다른 날짜 대사의
  같은 결제 경합은 불일치 (결제키, 종류) 유니크 키 · `@Version` · 교착 감지가 409 로 막는다. 불일치는 (결제키, 종류) 순서로 읽고 저장해 잠금 순서를 맞춘다.
- **대상** — (a) 그 매출일에 수집된 KRW 거래의 결제키 전부 ∪ (b) 승인 시각이 매출일 KST 하루 `[00:00, 다음 날 00:00)` 안인 KRW 결제 전부. 결제키마다 판정한다.
  기존 수집 흐름은 응답에 포함되어 검증을 통과한 USD 거래를 저장할 수 있다. **USD 결제 · 거래는 대사 · 요약 대상에서 제외한다.** `settlement_day`의 키는 (매출일, 통화)이며 현재는 KRW 행만 생성한다.
  USD 대사 선행 조건은 [별도 USD 정산 자료원 계약](#별도-usd-정산-자료원-계약-738)을 따른다.
- **판정** — 결제키 단위 누계로 맞춘다(우리 취소 원장에 PG 거래키가 없어 건별 매칭은 하지 않는다). 그 결제키의 **수집된 모든** 거래(매출일 무관)를 본다.
  PG 승인합 = Σ 승인 금액, PG 취소합 = Σ |취소 금액|, 우리 쪽은 결제 금액 · `PaymentCancelLedger.pgCanceled`(SUCCEEDED + EXTERNAL_PG_REFUNDED, PENDING · REJECTED · VOIDED ·
  OFF_PG 제외) · 마지막 PG 취소 기록 시각(`PaymentLedgerEntry.lastPgCancelAt` — 그 행들의 `updatedAt` 중 가장 늦은 것)이다. 정본은 `SettlementReconciliation`.

| 종류 | 조건 | 유예 | 기대(우리) | 실제(PG) |
|------|------|------|-----------|----------|
| `MISSING_IN_LEDGER` | 결제 기록에 결제키가 없다 | 없음 | 0 | PG 순액 |
| `STATUS` | PG 승인 거래가 있는데 결제 기록이 결제됨 계열(`PaymentStatus.hasApproval` — DONE · PARTIAL_CANCELED · CANCELED · LATE_APPROVED)이 아니다 | 없음 | 0 | PG 승인합 |
| `AMOUNT` | PG 승인 거래가 있고 승인합 ≠ 결제 금액 | 없음 | 결제 금액 | PG 승인합 |
| `CANCEL_TOTAL` (PG 가 앞섬) | PG 취소합 > `pgCanceled` — **PG 승인 거래가 수집되지 않았어도** 판정한다(외부 환불 놓침 방지) | 없음(바로 기록) | `pgCanceled` | PG 취소합 |
| `CANCEL_TOTAL` (원장이 앞섬) | PG 승인 거래가 있고 PG 취소합 < `pgCanceled` | 마지막 PG 취소 기록 시각의 KST 날짜 + 3일 ≤ 오늘(KST) 일 때만 기록, 그 전은 `graceDeferredCount` | `pgCanceled` | PG 취소합 |
| `MISSING_IN_PG` | 결제됨 계열 · 승인 시각이 매출일인데 PG 승인 거래가 없고 원장 순액(결제 금액 − `pgCanceled`)이 0 보다 크다 | 오늘(KST) ≥ 매출일 + 3일 일 때만 기록, 그 전은 `graceDeferredCount` | 원장 순액 | 0 |

- STATUS · AMOUNT 와 원장이 앞선 CANCEL_TOTAL 은 PG 승인 거래가 수집된 결제에만 판정한다 — 승인 거래가 없으면 결제 기록만 있을 때 PG 누락만 보고(유예 포함),
  취소 거래만 수집됐으면(승인이 수집 범위 밖 날짜) PG 가 앞선 취소만 기록하고 나머지는 미룬다 — 미룬 결제 수는 `approvalUncollectedCount` 다. 그러지 않으면 PG 반영이 늦은 결제마다 유예 없이 AMOUNT 가 쌓인다.
- 원장 순액이 0(전액 취소)인 결제는 PG 누락으로 기록하지 않고 `netZeroSkippedCount` 로 센다(미확인 가정 3). 판정은 한 것이라 기존 MISSING_IN_PG 불일치는 자동으로 닫는다.
- **불일치 행** — (결제키, 종류)마다 한 행이다. 다시 찾으면 금액 · 발견 시각만 바꾸고 RESOLVED 였으면 OPEN 으로 되돌린다(처음 발견 매출일은 그대로).
  판정했는데 더는 어긋나지 않으면 OPEN → RESOLVED(`AUTO_CLEARED`) — **실제로 판정한 종류에만** 한다. 판정할 근거가 없던 종류(유예 중 · 승인 미수집)의 기존 불일치는 그대로 둔다.
  `mismatchCount` 는 이번 대사가 본 결제들의 OPEN 수, `newMismatchCount` 는 새로 열리거나 다시 열린 수다.
  **운영자가 직접 닫은 불일치(RESOLVED · `MANUAL`, #219 PR3b)** 는 재대사가 다시 찾은 기대 · 실제 금액이 해소 때와 **같으면 그대로 둔다**(바꾸지 않고 저장 · 새 불일치 알림 대상도 아니며
  `mismatchCount` 에 넣지 않는다 — 운영 로그의 `manualKept` 로만 센다), **하나라도 달라지면 다시 연다**(OPEN · `newMismatchCount` 로 센다 · 새 불일치 알림 대상).
  다시 열 때 행의 해소한 관리자 · 사유는 비우지만 해소 이력 표에는 남는다. 자동 해소(`AUTO_CLEARED`)는 금액이 같아도 다시 열린다 — 같은 금액 유지는 사람이 본 판단에만 준다.
- **토스 정산 조회** — `GET {toss.base-url}/v1/settlements?startDate=D&endDate=D&dateType=soldDate&page=N&size=5000`(Basic 인증은 승인과 같은 시크릿 키).
  별도 Feign 클라이언트 `toss-settlements`: connect 2s · **read 60s**(토스 권고) — `TossSettlementsStartupGuard` 가 없거나 0 이하 · 60s 미만 · 로그 HEADERS/FULL 이면 기동을 막는다.
  승인 클라이언트(`toss-payments`)의 10초 상한과 섞지 않는다. Feign 재시도는 끄고, **429 만** 어댑터가 최대 3회 1s → 2s → 4s(Retry-After 초가 있으면 그 값, 상한 30s) 다시 부른다.
  5xx · 타임아웃 · 연결 실패는 다시 부르지 않고 수집 실패다. 결제 승인용 `toss` 서킷을 같이 쓰지 않는다(정산 실패가 결제 서킷을 열면 안 된다) — 하루 몇 번 부르는 배치라 별도 서킷도 두지 않는다.
- **미확인 가정 — 운영 켜기 전 고객사 · 토스 확인** (`TossSettlementGatewayAdapter#parsePage` 한 메서드에 모았다)
  1. 응답 최상위는 JSON 배열(항목 목록)이고 `page` 는 1부터, 마지막 페이지 = 받은 건수 < size 다. 래퍼 객체면 그 메서드만 바꾼다.
  2. 취소 거래는 항목에 `cancel` 객체가 있거나 `amount` 가 음수다. 양수로 와도 취소면 음수로 정규화한다.
  3. 매입 전(당일) 전액 취소는 승인 · 취소가 정산 내역에서 아예 빠질 수 있다 — 빠지면 우리 원장(순액 0)과 PG 내역이 어긋난다. 그래서 순액 0 은 PG 누락으로 기록하지 않는다.
  4. 즉시할인 · 프로모션 결제는 `amount` 가 할인 뒤 금액일 수 있다 — 그러면 우리 결제 금액(할인 전)과 PG 정산 금액이 달라 AMOUNT 가 쌓인다. 대사 기준 금액 확인이 필요하다.
  5. 수수료 칸 해석(#362) — **운영에서 켜기 전에 실제 정산 응답으로 `amount − payOutAmount` 와 저장한 수수료(Σ `fees[].supplyAmount`)를 대조한다.**
     표본은 승인 · 부분취소 · 전액취소 각 1건이다 — 취소 거래의 `fees[]` 부호(환급이면 음수여야 순수수료가 맞다)와 `fees` 가 빠진 거래(지금은 수수료 0 으로 저장된다)를 함께 본다.
     차이가 부가세(또는 다른 공제)로 설명되지 않으면 `feeTotal` 해석부터 고친다. 공헌이익은 이 값을 공급가 기준 수수료로 표시한다(`basis`).
     USD 거래의 `fees[]` 단위(거래 통화인가)도 #738 에서 확인한다 — 그 전까지 USD 수수료는 `PROVISIONAL` 이다.
  - 수수료 합 = Σ `fees[].supplyAmount`, 지급 금액 = `payOutAmount` — 대사 판정에는 쓰지 않는다(수수료 계산 검증은 범위 밖). 거래마다 저장한 수수료는
    **#362 공헌이익이 결제별 순수수료로 읽는다**(아래 "결제별 수수료 조회").
  - 필수 칸(거래키 · 결제키 · 통화 · 금액 · 매출일) 누락, 요청과 다른 매출일, 통화 자릿수 초과, 같은 거래키의 다른 내용은 계약 위반 — 부분 결과 없이 수집 실패다.
- **로그** — 시크릿 · Authorization · 결제키 · 주문번호를 남기지 않는다(매출일 · 페이지 · 상태 코드 · 예외 타입 · 건수만).
- **인덱스** — 원장 쪽 승인 기간 조회는 `payment.approved_at` 인덱스가 없어 표를 훑는다(쿼리 타임아웃 5초). 하루 범위를 하루 몇 번 읽는 배치라 받아들이고 운영 실행계획을 본 뒤 검토한다.
  나중에 만들 때는 `create index concurrently` 를 **`begin`/`commit` 밖에서** 실행한다(트랜잭션 안에서는 concurrently 를 쓸 수 없다).
- **운영 DDL** — 새 표 `payment.pg_settlement_item` · `payment.settlement_day` · `payment.settlement_mismatch`(기존 표 변경 없음). 스냅숏 `ddl/payment-schema.sql` 에서 옮겨
  플래그를 켜기 전에 적용한다. 수동 점검은 어드민 정산 조회(`GET /api/v1/admin/settlements` · `/mismatches`, #219 PR3a — 아래 "어드민 정산 조회")로 불일치 목록을 보고
  어드민 결제 목록 + 토스 상점관리자로 확인한 뒤, 확인한 불일치를 어드민 직접 해소(`POST /api/v1/admin/settlements/mismatches/{mismatchId}/resolve`, #219 PR3b — 아래 "불일치 직접 해소")로 닫는다.
  어드민 조회용 인덱스 `idx_settlement_mismatch_status_detected_at` 는
  PR3a 운영 DDL(`create index concurrently`, `begin`/`commit` 밖)이며 조회가 이 인덱스 없이도 동작하므로 플래그 ON 과 순서 의존은 없다.
  **PR3b 운영 DDL**(PR 본문)은 `settlement_mismatch` 에 칼럼 2개(`resolved_by` · `resolution_note`)와 check 2개(`resolution` 값에 `MANUAL` — 이름 없는 Hibernate check 를 조회해 drop / add,
  새 `ck_settlement_mismatch_manual_fields`), 새 표 `payment.settlement_mismatch_resolution` · 인덱스 `idx_settlement_mismatch_resolution_mismatch_id` 다. **플래그가 켜져 있으면 이 DDL 을
  앱 배포보다 먼저 적용한다** — `PaymentSettlementSchemaGuard` 가 새 칼럼 · 표가 없으면 기동을 멈춘다(엔티티가 새 칼럼을 읽으므로 대사도 멈춘다).
- **플래그를 켤 때 90일 백필 절차** — 대사는 정기 실행이 보는 최근 7일만 자동으로 채운다. 켠 직후 과거 승인 · 취소는 수집된 PG 거래가 없어 한쪽만 보이므로 아래 순서로 한다.
  ① 운영 DDL 적용 · 미확인 가정 확인 → ② 플래그 ON(payment · operations) → ③ **어드민에서 기간을 등록한다 — 시작일 = 오늘 − 90일, 종료일 = 어제**
  (`POST /api/v1/admin/settlement-reconcile-jobs`, #219 PR3c. 7일 묶음 작업 13개가 만들어져 최신부터 하루에 하나씩 차례로 대사한다. 409 · 503 이 난 날짜가 있으면 그 작업이 재시도 가능한 실패로 끝나고 자동으로 다시 돈다 —
  같은 기간을 다시 등록해도 안전하다) → ④ 작업 목록 · 상세(`/admin/jobs/{id}`)로 진행을 보고, `approvalUncollectedCount` · 불일치 목록(어드민 정산 조회 `GET /api/v1/admin/settlements/mismatches`, #219 PR3a)을 확인.
  일부 날짜만 채우면 취소만 수집된 결제가 `approvalUncollectedCount` 로 남는다 — 90일 전체를 채워야 줄어든다.
- **PG 가 정산 내역에서 뺀 거래** — 재수집 응답에 없는 같은 매출일의 기존 거래는 같은 트랜잭션에서 삭제한다(다음 대사에 남지 않게). 응답이 비면 그 매출일 거래를 모두 지운다 —
  빈 응답을 믿을지는 호출자(PR2 플래너)가 정하며, `staleDeletedCount` 가 갑자기 크면 PG 응답 이상을 의심한다.
- **어드민 정산 조회 (#219 PR3a)** — `GET /api/v1/admin/settlements`(매출일 요약, KRW) · `GET /api/v1/admin/settlements/mismatches`(불일치 목록). 계약은 `api-design-guide.md` §2-15 이고
  권한은 `SETTLEMENT_READ`(ADMIN · OWNER)다. 읽기만 하며 PG · 다른 서비스를 부르지 않고 쓰기 어댑터(`Settlement*RepositoryAdapter`)와 분리된 `SettlementAdminQueryPort` 로 읽는다.
  요약은 행이 있는 날짜만 내리고(기간 92일 이하 · 어제까지) 빈 날짜는 FE 가 "아직 수집하지 않음"으로 표시한다. 불일치 응답에는 주문번호 · 고객 정보가 없고 결제키는 앞 8자만 남긴다
  (`PgSettlementItem.maskPaymentKey` 재사용, Processor 가 가려 Info 로 넘긴다). 실행 아이디 같은 내부 실행 정보는 내리지 않는다. 직접 해소로 닫은 건은 운영자 메모 `resolutionNote` 를
  함께 내린다(해소한 관리자 아이디는 내리지 않는다 — 이름은 auth 소관이라 감사 로그로 추적한다). 재대사 진입은 PR3c 다.
  - **지급 예정일 관측 (#221)** — 요약과 거래를 같은 읽기 스냅숏에서 본다. 수집 성공 매출일(최대 92일)·통화에 대해 `pg_settlement_item` 을 매출일·`paid_out_date` 로 묶어
    건수를 센다. 거래의 `collected_at` 은 내용이 그대로면 재수집해도 보존되므로 조회 조건에 쓰지 않는다. 표시 시각은 매출일 요약의 마지막 성공 시각이다.
    유일한 거래키가 다른 매출일로 옮겨 가면 기존 매출일 요약과 거래 수가 어긋날 수 있다. 집계 건수가 요약의 `itemCount` 와 다를 때는 그날의 지급 예정일 관측을 null로 둔다.
    금액과 시각은 기존 요약을 제공한다. 지급 예정일은 수집 당시 PG가 알려 준 값이며 실제 입금 확인은 별도다.
- **불일치 직접 해소 (#219 PR3b)** — `POST /api/v1/admin/settlements/mismatches/{mismatchId}/resolve` `{reason}`, 권한 `SETTLEMENT_MANAGE`(ADMIN · OWNER — 대표만, `security-guide.md` §3-1),
  감사 `SETTLEMENT_MISMATCH_RESOLVE`(§11-4). 계약은 `api-design-guide.md` §2-15 다. 운영자가 PG 정산서 · 어드민 결제 목록으로 직접 확인한 불일치를 OPEN → RESOLVED(`MANUAL`)로 닫는다.
  - **전이** — `SettlementMismatch#resolveManually` 만(OPEN 만 허용, 이미 닫힌 건은 409 `SETTLEMENT_006`). 금액 · 발견 시각은 그대로 두고 해소한 관리자(`resolvedBy`) · 사유(`resolutionNote`) ·
    닫은 시각을 남긴다. 둘은 MANUAL 일 때만 있다(생성자 불변식 + `ck_settlement_mismatch_manual_fields`).
  - **재대사와의 관계(중추 결정 2026-11-30)** — 같은 (결제키, 종류)를 재대사가 다시 찾았을 때 기대 · 실제 금액이 해소 때와 같으면 닫힌 채로 둔다(`SettlementMismatch#keepsManualResolution`,
    Processor 는 저장 · 알림 대상에서 뺀다). 금액이 바뀌면 다시 열고 새 불일치로 센다. 운영자가 그 금액을 보고 닫았으므로 같은 금액의 재발견이 알림을 다시 울리지 않는다.
  - **이력 보존** — 해소할 때마다 `settlement_mismatch_resolution` 에 한 행을 **더하기만** 한다(id · mismatchId · resolvedBy · note · expected/actual 금액 · currency · resolvedAt, 수정 · 삭제 없음).
    다시 열면 불일치 행의 관리자 · 사유는 비워지므로 이 표가 "누가 · 언제 · 어떤 금액을 보고 · 어떤 사유로 닫았는지" 의 원본이다. 이력 조회 API 는 후속이다(지금은 DB 로 본다). FK 는 두지 않는다(raw 참조).
  - **동시성** — 읽은 뒤 저장하는 한 트랜잭션(Processor)이고 저장은 `@Version` 확인 UPDATE 다. 그 사이 재대사(또는 다른 운영자)가 같은 행을 바꿨으면 409 `SETTLEMENT_007` 이고 이력도 남기지 않는다
    (잠금을 잡지 않아 재대사를 막지 않는다). 운영자는 목록을 다시 보고 판단한다. 외부 호출이 없으므로 PG · 다른 서비스를 부르지 않는다.
  - **로그 · 감사** — 사유(자유 입력)에는 주문번호 · 개인정보가 섞일 수 있어 **로그 · 감사 줄 · `toString` 에 싣지 않는다**(DB 와 응답에만 있다). 감사는 order-service 선례대로 트랜잭션 밖 Facade 가
    `SettlementAdminAuditProcessor` 로 성공 · 실패(404 · 409 포함) 모두 남기며 대상은 `settlement-mismatch:<아이디>` 뿐이다. 처리 로그는 불일치 아이디 · 종류 · 관리자 아이디만 남긴다.
- **결제별 수수료 조회 (#362 PR-A)** — `GET /internal/v1/settlements/payment-fees?ids=`, `SERVICE_operations-service` 만(`@Hidden`, `Cache-Control: no-store`).
  operations 공헌이익 리포트(#362 C2)가 결제 아이디(payment.id) 묶음으로 결제별 PG 수수료를 읽는다. 계약은 `api-design-guide.md` §1-3.
  - **입력** — 벌크 규칙(§1-3) 그대로: 원문 1~100개, 중복은 첫 등장 순서로 한 번, 빈 목록 400 `SETTLEMENT_118` · 101개 400 `119` · 0 · 음수 · 빈 원소 400 `120`,
    숫자가 아니면 `PAYMENT_198`, 파라미터가 없으면 `PAYMENT_199`.
  - **플래그 OFF** — `payment.settlement.enabled` 가 꺼져 있으면 결제 · 정산 표를 읽지 않고 200 `{settlementEnabled: false, items: []}` 다(운영에 정산 표가 아직 없을 수 있다).
    호출자는 이것을 "수수료 0" 이 아니라 "모름" 으로 본다.
  - **응답** — `{settlementEnabled: true, items: [{paymentId(문자열), feeStatus(metadata), feeAmount: {amount, currency} | null}]}`. 요청 순서(중복 제거)이고 **없는 결제 아이디는 뺀다**
    (sku-costs 선례 · §1-3 — 404 로 전체를 실패시키지 않는다). 있는 결제는 정산 거래가 없어도 `UNAVAILABLE` 로 한 항목이다. 결제키 · PG 주문번호 · 거래키 · 회원 정보 ·
    거래 금액 · 지급 금액 원문은 싣지 않는다. `feeAmount` 는 취소 거래의 수수료 환급으로 음수일 수 있어 `Money`(음수 불가)가 아닌 부호 있는 정수 + 통화(§2-3 모양)다.
  - **순수수료** — 그 결제의 결제키로 수집된 PG 거래 전부(승인 · 취소, 매출일 무관)의 `feeAmount` 합, 부호 그대로다. 통화는 결제 통화다.
  - **확정 판정** (`SettlementPaymentFee#assess`, 위에서부터 먼저 맞는 것)

    | 조건 | `feeStatus` | `feeAmount` |
    |------|-------------|-------------|
    | 수집된 PG 거래가 없다(승인 전 결제, 매입 전 당일 전액 취소 — 미확인 가정 3 — 포함. 호출자는 원장 순액 0 결제를 따로 다룬다) | `UNAVAILABLE` | null |
    | 거래 하나라도 통화가 결제 통화와 다르다 | `UNAVAILABLE` | null |
    | 결제 통화가 KRW 가 아니다 — USD 는 대사 미지원(#738) | `PROVISIONAL` | 합 |
    | 그 결제키에 미해결(OPEN) 불일치가 있다 | `PROVISIONAL` | 합 |
    | 승인 거래가 수집되지 않았다(취소 거래만 있다 — 대사가 `approvalUncollected` 로 미루는 경우) | `PROVISIONAL` | 합 |
    | PG 취소합 < 원장 `pgCanceled` — 우리 취소가 PG 정산에 아직 없다(대사가 3일 유예 동안 불일치를 쓰지 않는 경우) | `PROVISIONAL` | 합 |
    | PG 결과를 모르는 취소(`PENDING`)가 있다 — 합계에 넣지 않지만 PG 에서는 이미 취소됐을 수 있다(§8-1) | `PROVISIONAL` | 합 |
    | 거래 매출일 중 하나라도 `settlement_day`(KRW) 가 `RECONCILED` 가 아니다(행 없음 포함) | `PROVISIONAL` | 합 |
    | 그 밖 | `CONFIRMED` | 합 |

    승인 미수집 · 취소 미반영 · PENDING 취소 세 줄은 대사가 불일치를 남기지 않는 틈이라 더했다 — 이 경우 수수료가 아직 바뀔 수 있다. 운영자가 직접 닫은(MANUAL) 불일치는 OPEN 이 아니라
    확정을 막지 않는다. 단 원장이 앞선 취소(PG 취소합 < 원장)를 MANUAL 로 닫아도 취소 미반영 줄에 걸려 계속 `PROVISIONAL` 이다(보수적으로 둔다).
    **`CONFIRMED` 는 조회 시점 기준이다** — 이후 취소 · 반품이 생기면 같은 결제가 다시 `PROVISIONAL` 이 된다. 결과를 저장하는 호출자(#362 operations 리포트)는 최근 기간을 다시 받는 규칙을 둔다.
  - **질의** — 읽기 전용 · REPEATABLE READ 트랜잭션 하나(Facade)에서 — 대사가 불일치와 `RECONCILED` 를 한 트랜잭션에서 커밋하므로 문장마다 다른 시점을 읽으면 틀린 확정이 나간다 — 결제 IN · 취소 IN(payment `PaymentLedgerProcessor#findByPaymentIds`) · 거래 IN · 불일치 IN · 매출일 IN(`SettlementDayRepositoryPort#findBySoldDates`,
    잠금 없음 · KRW 거래가 있을 때만) 각 한 번이다. 결제가 하나도 없으면 이어지는 질의를 보내지 않는다. 로그를 남기지 않는다(결제키 원문 없음).

### 별도 USD 정산 자료원 계약 (#738)

토스 [PayPal 연동 가이드](https://docs.tosspayments.com/guides/v2/payment-widget/integration-paypal)는 PayPal 정산 API 미지원을 명시한다.
[토스 PayPal 출시 안내](https://www.tosspayments.com/notice/20169)는 토스가 계약 주기에 따라 정산금을 지급한다고 설명한다.
[코어 API의 Settlement 객체](https://docs.tosspayments.com/reference)는 `currency`, `amount`, `cancel`을 제공하지만 PayPal 행이나 USD 필드별 금액 단위를 보장하지 않는다.
[토스 상점관리자 이용 가이드](https://static.tosspayments.com/docs/file/%E1%84%90%E1%85%A9%E1%84%89%E1%85%B3%E1%84%91%E1%85%A6%E1%84%8B%E1%85%B5%E1%84%86%E1%85%A5%E1%86%AB%E1%84%8E%E1%85%B3-%E1%84%89%E1%85%A1%E1%86%BC%E1%84%8C%E1%85%A5%E1%86%B7%E1%84%80%E1%85%AA%E1%86%AB%E1%84%85%E1%85%B5%E1%84%8C%E1%85%A1-%E1%84%8B%E1%85%B5%E1%84%8B%E1%85%AD%E1%86%BC-%E1%84%80%E1%85%A1%E1%84%8B%E1%85%B5%E1%84%83%E1%85%B3_230810.pdf#page=57)는 해외정산 요약의 엑셀 내보내기와 KRW 지급 예시를 보여 준다.
해당 PayPal 계약에서 내보내기에 거래별 행이 포함되는지와 필드 명세는 확인되지 않았다.
[PayPal Settlement Report](https://developer.paypal.com/reports/settlement/)는 별도 승인과 SFTP 계정이 필요하며 현재 토스 계약의 자료원으로 확인되지 않았다.

| 검증 항목 | 자료원 확정에 필요한 근거와 합성 검증 기준 |
|---|---|
| 포함 범위 | 해당 계약의 PayPal 승인·부분취소·전액취소 행, 조회 구간·완결성 및 재발행 규칙을 확인한다. 빈 자료와 자료 미수신·불완전 수신을 구분하고, 재수집 시 자료원·가맹점·통화별 교체 범위 밖의 행을 보존하는지 검증한다. |
| 거래 식별자 | 결제 원장 `paymentKey`에 연결할 공식 키와 승인·취소 건별 고유 키, 키의 유효 범위(자료원·가맹점)를 확인한다. 한 결제의 복수 부분취소, 동일 자료 재수집, 한 자료 안의 키 충돌, 공급자의 공식 정정·재발행을 구분해 검증한다. |
| 기준일 | 매출일·지급일·승인/취소 시각의 의미, 시간대와 일자 경계를 확인한다. #219의 KST 매출일에 매핑하는 근거와 승인 다음 날 취소·지연 반영 사례가 필요하다. |
| 통화·금액 단위 | 승인·취소·수수료·지급 금액 각각의 통화, 주/최소 단위, 소수 자릿수, 부호를 확인한다. 지급 통화가 거래 통화와 다르면 두 금액을 각각의 통화로 보존한다. USD 주 단위 `12.34`는 `1234`센트로 정확히 변환하고, 이미 센트인 입력은 한 번만 해석한다. 자릿수 초과·오버플로를 거절하고 KRW와 USD를 교차 매칭하거나 합산하지 않는다. |
| 취소·불일치 | 확정/미확정 취소 표기, 부호, 취소 금액, 원거래 참조, 승인 행 미수집·당일 전액취소 누락 규칙을 확인한다. 같은 결제·통화에서 PG 잔액을 줄인 확정 취소만 누계에 넣고 승인 금액·취소합 차이와 누락을 각각 검증한다. #219의 KRW 유예 기간과 순액 0 누락 제외 규칙을 적용할 근거도 확인한다. |

해당 계약에 적용되는 공식 필드 명세와 공급자 제공 합성 샘플은 현재 확보되지 않았다. 위 항목의 근거가 확인될 때까지 별도 자료원 어댑터와 USD 대사를 보류한다.
거래 조회 기록으로 정산 행을 추정하지 않는다. #219의 토스 어댑터는 `amount`, `fees[].supplyAmount`, `payOutAmount`를 응답의 단일 `currency`에 해당하는 주 단위로 해석해 최소 단위로 정규화한다.
별도 자료원에는 이 통화·단위 가정을 적용할 근거가 필요하다.
`payment_cancel` 원장에는 PG 취소 거래키가 없어 기존 판정은 결제별 누계를 사용한다. 자료원 수집·정규화·판정은 payment 정산 컨텍스트가 소유한다.
operations는 매출일로 내부 대사 작업을 요청하고 응답에서 매출일과 건수를 읽는다. 향후 통화별 작업이 필요하면 원천과 통화 식별을 포함한 서비스 간 계약을 먼저 합의한다.

#### Operations 정산 작업 결과 검증

`SettlementReconcileClientAdapterTest`는 이틀의 WireMock 응답에서 기존 `pgAmountTotal`에 각각 KRW 원과 USD 센트를 넣는다.
테스트 전용 `usdObservation` 필드에는 별도의 USD 센트 금액과 합성 불일치 건수를 넣는다. Operations 작업은 기존 응답의 날짜별 `newMismatchCount`(2건과 3건)만 합쳐 5건을 기록한다.
시험은 H2에 저장된 작업 결과 JSON의 전체 내용, 어드민 작업 상세의 상태·진행 정보, 수신자의 불일치 알림 제목과 작업 링크를 확인한다.
USD 금액과 관측 필드는 소비자 경계를 확인하기 위한 합성 입력이다. USD 거래의 대사와 불일치 기록은 위 자료원 계약의 후속 범위다.

```bash
cd backend
./gradlew :service:operations-service:test --tests '*SettlementReconcileClientAdapterTest'
```

#### 공개 자료의 필드와 단위 (2026-12-06 확인)

토스는 PayPal 연동의 정산 API 미지원을 안내한다. 공개 수수료 안내의 PayPal 항목은 결제 통화를 USD, 정산 통화를 KRW로 표기하고 USD 정산을 지원 예정으로 표기한다.
토스 경유 정산금을 받기 위한 별도 PayPal 계정 가입은 필요 없다고 안내한다. 가맹점 계약의 거래별 자료 제공 범위, 지급 통화, 환불·수수료 필드와 토스 `paymentKey` 연결은 별도 확인이 필요하다. [토스 PayPal 연동](https://docs.tosspayments.com/guides/v2/payment-widget/integration-paypal) · [토스 PG 수수료 안내](https://www.tosspayments.com/about/fee) · [토스 출시 안내](https://www.tosspayments.com/notice/20169)

| 후보 | 확인한 공식 계약 |
|---|---|
| PayPal Transaction Search | PayPal 계정의 거래 검색이다. `transaction_amount`와 선택적 `fee_amount`는 각각 `currency_code`와 주 단위 문자열 `value`를 가진다. 검색 조건 `transaction_amount` 범위는 최소 단위다. `transaction_initiation_date`는 처리 시작, `transaction_updated_date`는 마지막 변경 시각이며 계정 측 오프셋이 포함된다. 최대 조회 구간은 31일이고 반영까지 최대 3시간 걸릴 수 있다. 같은 `transaction_id`의 잔액 영향 행과 잔액 비영향 행이 함께 올 수 있다. [검색 API](https://developer.paypal.com/api/transaction-search/v1/search-get) · [응답 필드](https://developer.paypal.com/api/transaction-search/v1/definitions/transaction_detail_list/) |
| PayPal Settlement SFTP | 승인받은 가맹점의 보고서다. 계정별 보고 구간 안의 잔액 변동 이벤트가 `SB`에 실린다. USD `gross_transaction_amount`는 소수점 없는 크기와 별도 `CR`/`DR`로 읽는다. 거래와 수수료에는 각각 통화와 방향 열이 있다. `transaction_initiation_date`와 `transaction_completion_date`는 GMT 오프셋이 붙은 시작·완료 시각이며, 보고 구간과 파일 생성 시각과 별개다. [Settlement 보고서 명세](https://developer.paypal.com/reports/settlement/) |
| PayPal Balance Reconciliation | 거래·수수료·인출과 PayPal 잔액 대사에 쓰는 별도 보고서다. 금액은 주 단위이며 계정에서 빠져나간 환불은 음수로 표현한다. 은행 거래 명세가 있으면 보고서의 `Transfer ID`를 대조 키로 사용할 수 있다. 가맹점 은행 입금 확인에는 수취 계좌의 입금 증빙과 지급분 연결이 필요하다. [Balance 보고서 명세](https://developer.paypal.com/reports/balance) |

공개 필드 정의는 PayPal 자체 계정 자료의 해석 근거다. 토스 경유 가맹점의 PayPal 계정·보고서 접근과 해당 결제 연결 키는 미확인이다.
Settlement SFTP는 파일 순번과 각 파일의 `FF` 행 수를 대조한다. 다중 계정 보고서는 파일명의 `totalFiles`도 확인한다.
`RC`와 `RF`가 있는 버전은 마지막 파일에서 보고서 전체 행 수와 푸터를 확인한다.
단일 계정 v001은 파일명 총수와 `RC`/`RF`가 없으므로 공급자가 전체 파일 수신을 확인할 근거를 제공할 때까지 저장 자료 교체를 보류한다. [Settlement 보고서 명세](https://developer.paypal.com/reports/settlement/)
PayPal의 거래 상태나 잔액 변동·인출 기록으로 은행 입금 상태를 산출할 근거는 없다. #219의 `soldDate`는 토스 매출일이다.
PayPal의 보고 구간이나 거래 시각을 KST로 표시할 수 있어도, 어느 날짜를 매출일로 채택할지는 자료원 계약에서 확정한다.
기존 원장 교체는 토스 매출일 전체에서 누락 거래키를 제거하므로, 별도 자료원은 가맹점·자료원·통화별 저장 및 교체 경계가 먼저 필요하다.

| 합성 입력 | 검증할 결과 |
|---|---|
| Transaction Search `{"currency_code":"USD","value":"12.34"}`, Settlement SFTP `gross_transaction_amount=1234` · `gross_transaction_currency=USD` · `transaction_debit_or_credit=CR` | 둘 다 양의 `1234`센트로 읽는다. `DR`은 음의 방향이다. 별도 수수료 통화가 다르면 금액을 각 통화로 보존한다. 주 단위 `12.345`와 `long` 범위를 넘는 값은 반올림 없이 거절한다. |
| `balance_affecting_records_only=N` 조회에서 같은 `transaction_id`의 두 행, 같은 원거래를 참조하는 서로 다른 부분환불, 별도 인출 행 | 행의 계정·이벤트·원거래 참조를 보존한다. 잔액 영향 분류에는 확인된 조회 조건과 이벤트 의미를 사용한다. 중복 ID나 음수 금액만으로 취소 판정을 내리지 않는다. 토스 원장 키와 연결할 근거가 없으면 미확인 상태로 남긴다. |
| 시작 `2026/11/30 06:59:59 -0800`, 완료 `2026/11/30 07:00:00 -0800`, 후속 정정·분할 누락·지연 도착 | 시작은 KST 11월 30일, 완료는 12월 1일이다. 원본 오프셋·보고 구간·버전을 구분한다. 불완전 자료는 확정 빈 자료와 구분하고 다른 자료원이나 기존 성공분을 삭제하지 않는다. 입금 증빙이 없으면 은행 입금 상태는 미확인이다. |

이 표는 후보 형식을 구분하기 위한 합성 명세다. 어댑터 채택과 실제 USD 대사는 기존 보류 조건을 따른다.
별도 자료원의 검증에는 숫자 원문이 중간 표현에서 반올림되지 않는지 확인하는 사례도 포함한다.
토스 정산 어댑터는 전용 Jackson reader의 `USE_BIG_DECIMAL_FOR_FLOATS`로 JSON 소수를 `BigDecimal`로 읽고 통화별 최소 단위와 `long` 범위를 검증한다.
`TossSettlementGatewayAdapterTest`는 거래·수수료·지급 금액 각각에서 `90071992547409.91`과 같은 큰 합성 금액의 센트 보존과
`12.340000000000000001`과 같은 센트 미만 값의 거절을 확인한다.

## 11. 테스트

- PG 는 adapter 단위에서 가짜 서버(WireMock 등)로 성공·거절·타임아웃·5xx 를 모두 재현한다.
- **UNKNOWN 경로와 중복 승인 경로는 반드시 테스트한다** — 평소에는 절대 지나가지 않는 길이라 운영에서 처음 터진다.
  - payment-service `TossPaymentGatewayAdapterWireMockTest` 가 §4-1 표의 행마다 한 번 이상 지나간다. POST 가 재전송되지 않는지 `verify(1, ...)` 로 본다
    — 기본 `Client.Default`(요청 버퍼링 끔) 전제라 feign-hc5 · okhttp 를 넣으면 다시 확인한다.
  - 중복 승인은 토스 실제 동작대로 "같은 멱등 키 → 같은 200 DONE" 을 재현한다. READY→IN_PROGRESS 원자성은 승인 Processor 테스트가 본다.
- 테스트 키로 실제 토스 샌드박스 승인 → 취소까지 한 번 돌린 결과를 PR 검증 내역에 남긴다.
