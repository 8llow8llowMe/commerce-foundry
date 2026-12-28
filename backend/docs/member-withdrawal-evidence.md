# 회원 탈퇴 전 주문·클레임·환불 관측 설계 (#884)

[이슈의 설계 댓글][design]은 Order 내부 조회를 BE-2로 두고, Auth 호출 연결과 공개 미리보기(BE-3a), 실행(BE-3b)을 분리한다.
[PR #983][state]은 `withdrawnAt`을 저장해 인증과 어드민 조회에 반영했고, [#990][admin]과 [#1343][auth-test]은 각각 운영자 표시와
저장된 탈퇴 상태의 로그인·재발급·간편 로그인 경계를 검증했다. 기준 develop `b3da37dc`에서 Auth가 호출할 수 있는 회원별
주문·클레임·환불 조회는 확인되지 않았다. 아래는 해당 조회를 승인하기 위한 제안이다.

## 관측의 소유권과 정본

| 관측 | 소유 서비스와 출처 | 제안하는 관측 사실 |
|------|-------------------|------------------|
| 회원 | Auth의 [Member][member] | 현재 회원 행의 `CUSTOMER` 역할과 `withdrawnAt`. `isActiveCustomer()`를 재사용한다. 운영자 정지 시각 `deactivatedAt`은 별개다. |
| 주문 | Order의 [OrderRepository][orders]와 [OrderStatus][order-status] | `orders.member_id`로 한 회원의 주문을 한정하고, 저장된 주문 상태별 주문 수를 반환한다. `PENDING_PAYMENT`·`DELIVERED` 등의 탈퇴 정책은 이후 결정한다. `EXPIRED → PAID` 전이가 가능하다. |
| 클레임 | Order의 [ClaimEntity][claim-row]와 [Claim][claim] | `claim.order_id → orders.id`로 연결한 뒤 주문의 회원 소유권으로 거른다. 취소·반품과 저장 상태별 **클레임 수**를 센다. 기존 열린 취소는 `REQUESTED`·`REFUND_FAILED`, 열린 반품은 `REQUESTED`·`APPROVED`·`REFUND_FAILED`다. 이 집합은 현재 클레임 흐름의 의미를 설명하며 탈퇴 조건은 후속이다. |
| 금전 환불 | Payment의 [PaymentEntity][payment-row], [PaymentCancelEntity][refund-row], [PaymentCancel.Status][refund-status] | `payment_cancel.payment_id → payment.id`와 `payment.member_id`로 회원을 한정한다. `PENDING`은 원장에서 관측된 미확정 결과다. `SUCCEEDED`·`EXTERNAL_PG_REFUNDED`·`OFF_PG_REFUNDED`는 서로 다른 확정 경로다. `REJECTED`·`VOIDED`도 보존된 상태 그대로 구별한다. |

- 주문 상태와 클레임 상태는 따로 읽는다. 같은 주문의 여러 부분 취소·반품은 클레임별로 세고 주문 수에 중복 반영하지 않는다.
  Order의 `REFUND_FAILED`는 결과 미확인(`REFUND_UNCONFIRMED`), 다른 환불에 막혔을 수 있음(`Claim#isRefundWaiting()`), 그 밖으로
  건수를 구분한다. 저장된 실패 코드 원문은 반환하지 않는다.
  `REFUNDED`·`RESTORATION_FAILED`·`COMPLETED`는 Order에 환불이 기록된 상태이며, 재고 복원이나 결제 원장의 상태는 각각 확인한다.
- 자동 취소의 claim ID는 Payment에서 발급할 수 있다. Order 클레임과 일치하는 원장 행만 세면 자동 취소가 빠진다.
  현행 `payment.status`로는 개별 취소의 `PENDING` 또는 PG 밖 환불을 모두 볼 수 없다.
  자동 취소가 원장 준비 전이면 실행 의도만 저장돼 있을 수 있다. 주문 만료 뒤에도 `IN_PROGRESS`·`UNKNOWN`이나 결제키가 있는 `READY`가 남을 수 있다.
  승인 시도와 자동 취소 의도까지 관측할지는 별도 계약으로 정한다.
  [결제 자동 취소와 만료 이후 승인](payment-guide.md)
- 응답 후보는 원천별 상태 집계와 관측 시각이다. 주문·클레임·결제 키, 금액, 고객 정보, PG 응답 원문은 내부 조회 응답에서 제외한다.
  Order의 주문·클레임은 한 DB 읽기 스냅숏으로 묶는다. Payment는 자기 DB에서만 관측하며
  서로 다른 서비스의 관측 시각은 교차 서비스 스냅숏이나 이후 상태의 보장이 아니다.

## 기존 내부 조회와 선행 승인

| 기존 조회 | 현재 호출자와 범위 |
|----------|-------------------|
| [Order 배송 상태][shipment] | `SERVICE_support-service`. 주문 ID와 회원 ID가 모두 필요한 단건 조회다. |
| [Order 결제용 요약][order-payment] | `SERVICE_payment-service`. 주문 ID와 회원 ID로 결제용 주문 한 건을 읽는다. |
| [Order 환불 기록 실패 관측][refund-recording] | `SERVICE_operations-service`. 회원과 무관한 연속 실패 경보용 건수·시각이다. |
| [Payment 결제 단건][payment-api] | `SERVICE_order-service`. 결제 ID를 알고 호출하며 응답은 결제 시도 상태다. 회원별 환불 원장을 조회하지 않는다. |
| [Payment 수동 환불 대사 후보][reconciliation] | `SERVICE_order-service`. 커서로 [외부 확인 환불 두 상태][reconciliation-source]를 순회한다. 회원 스코프·`PENDING` 관측이 없다. |

BE-2의 회원 범위 Order 읽기는 주문·클레임 사실을 먼저 제공하는 후속 승인 대상이다. Auth 연결 단계에서 현재 인증된 고객의
저장 회원 상태를 확인한 뒤 양수 회원 ID를 전달한다. Order는 해당 회원의 행만 집계한다. 후속 Payment 읽기도 별도 승인한 회원 범위 계약으로, Order가 Payment의 저장 경계를 통해
금전 사실을 모으는 방안을 검토한다. 조회는 독립된 서비스 토큰과 대상 audience를 사용한다. 첫 경로의 호출자는 `SERVICE_auth-service`,
둘째 경로를 채택할 경우에는 `SERVICE_order-service`로 좁힌다. 새 응답은 `Cache-Control: no-store`를 사용한다.
호출자 요청에서 회원 ID를 받는 공개 경로를 가정하지 않는다. DB 읽기는 짧은 읽기 전용 트랜잭션에서 닫고 그 밖에서 원격 호출을 한다. 조회의 부수 효과로 PG 호출이나 환불 실행을 일으키지 않는다.
[서비스 간 인증](security-guide.md#9-서비스-간-인증-internal-api-1단계) · [Facade 트랜잭션 경계](architecture-guide.md#facade)

## BE-2 구현: Order 회원 범위 관측

Order는 `GET /internal/v1/members/{memberId}/order-observation`을 `SERVICE_auth-service` 전용(`@Hidden`, `no-store`)으로 제공한다.
계약은 [API 설계 §1-5e](api-design-guide.md#1-5e-회원-범위-주문클레임-상태-관측-order-service-884-be-2)를 따른다.

- 응답은 `observedAt`(마이크로초 UTC), `orderStatusCounts`([`status`, `count`]), `claimStatusCounts`([`type`, `status`, `refundFailure`, `count`])다.
  주문 상태는 전 값을 enum 순서로 0건까지 싣고, 클레임은 0건이 아닌 조합만 싣는다.
- `refundFailure`는 `REFUND_FAILED`에서만 값이 있다. `UNCONFIRMED`는 `REFUND_UNCONFIRMED`, `WAITING`은 `Claim#isRefundWaiting()`과 같은 `PAYMENT_016`, 나머지는 `OTHER`다.
  분류의 정본은 도메인 `Claim.refundFailureKindOf(status, failureCode)`(`UNCONFIRMED`·`WAITING`·`REJECTED`)다. `isRefundWaiting()`·`isRefundRejected()`와
  관측 Processor가 이 한 메서드를 쓰고, 응답은 `REJECTED`를 `OTHER`로 옮긴다. 도메인·응답 분류의 대응은 단위 시험이 대조한다.
- 두 집계는 Processor의 `REPEATABLE READ` 읽기 전용 트랜잭션(2초) 한 스냅숏이다. 조회는 쓰기를 하지 않는다.
- 조회 · 트랜잭션 실패는 503 `ORDER_071`이다. 관측 불가를 0건으로 보이게 하지 않는다.
- 응답에 탈퇴 허가 · 거절 판정은 없다. Payment 원장 관측은 아직 연결하지 않았다. Auth의 호출 연결과 판정은 BE-3a(아래)다.

## 결과의 완결성과 조회 실패

| 관측 결과 | 후속 소비자가 보존할 의미 |
|-----------|------------------------|
| 조회를 끝냈고 대상 상태가 없음 | 그 원천과 관측 범위에서 0건이다. 다른 원천 결과는 독립적으로 기록한다. |
| 조회를 끝냈고 진행·미확정 상태가 있음 | 저장된 상태별 수를 전달한다. 예를 들어 Payment `PENDING` 1건은 성공적으로 관측한 결과다. |
| 아직 연결하지 않은 원천 | 미조회로 남긴다. Order만 읽었으면 Payment의 수는 비워 둔다. |
| 시간 초과·연결 실패·서킷 오픈·일시 5xx | 해당 원천은 일시 조회 불가다. 호출자가 받은 완결된 다른 원천의 사실은 유지한다. 누락한 집계는 0으로 채우지 않는다. |
| 오류 봉투·필드 누락·집계 불완전, 내부 401·403 | 해당 원천은 조회 불가이며 수치를 만들지 않는다. 인증·권한 오류와 계약 불일치는 일시적인 전송 실패와 구별해 운영에서 진단한다. |

Auth에서 Order의 묶음 응답을 받지 못하면, 그 하위의 Payment 조회 실행 여부도 판단할 수 없다.
서로 다른 원천이 같은 요청에서 일치하지 않을 수 있다. 예를 들어 Payment에 확정된 환불이 있어도 Order의 기록 반영은 지연될 수 있다.
반대로 금전 원장에서 아직 확정되지 않은 행이 있어도 Order에는 별도의 복구 상태가 표시될 수 있다.
정책 후속 단계에서 재관측과 동시 상태 변경 위험을 다룬다. 소비자는 관측 실패 · 누락을 0건 · 탈퇴 허가로 바꾸지 않는다. 집계로 하는 판정은 Auth BE-3a(아래, [API 설계 §2-4](api-design-guide.md#2-4-회원--인증-auth-service))만 한다.

## BE-3a 구현: 탈퇴 가능 여부 미리보기

Auth는 고객 API `GET /api/v1/members/me/withdrawal`(`hasRole('CUSTOMER')`, `no-store`)로 탈퇴 가능 여부를 미리 보여 준다.
계약은 [API 설계 §2-4](api-design-guide.md#2-4-회원--인증-auth-service)를 따른다. 아무것도 바꾸지 않는다. 탈퇴를 실행하는 API는 아래 [BE-3b](#be-3b-구현-탈퇴-실행)다.

- 위치는 auth의 새 컨텍스트 `withdrawal`이다(BE-3b 실행도 여기에 있다). 미리보기에서 `WithdrawalWebFacade`는 member 컨텍스트의 `MemberWithdrawalProcessor`만 불러
  회원 확인과 간편 로그인 제공자를 받는다 — 다른 컨텍스트의 포트 · 리포지토리를 쓰지 않는다([컨텍스트 간 의존](architecture-guide.md#컨텍스트-간-의존-규칙-같은-서비스-안)).
- 순서: 회원 확인(짧은 읽기 트랜잭션) → Order 관측(트랜잭션 밖 Feign) → 판정. 회원이 없거나 · 탈퇴했거나 · 운영자면 404 `AUTH_003`이고 Order를 부르지 않는다.
  회원 ID는 access 토큰의 값만 쓰고 요청에서 받지 않는다. Facade에는 트랜잭션을 걸지 않는다.
- 호출은 `MemberOrderObservationClient`(서비스 토큰, `contextId` `memberOrderObservationClient`, 연결 1초 · 응답 3초)와 서킷 `order-service`(4xx 제외)다.

| 사유 (`blockers[].reason.code`, 이 순서) | 고객 표시명 (`reason.name`) | 세는 것 | 비고 |
|---|---|---|---|
| `ORDER_IN_PROGRESS` | 진행 중인 주문 | `EXPIRED` · `CANCELED` · `PURCHASE_CONFIRMED` · `RETURNED` · `DELIVERED` 밖의 주문 수 | Auth가 모르는 주문 상태도 센다 |
| `ORDER_AWAITING_PURCHASE_CONFIRMATION` | 구매 확정 전 주문 | `DELIVERED` 주문 수 | `auth.withdrawal.block-delivered-orders`(기본 `true`)일 때만. 끄면 막지 않는다 |
| `CLAIM_IN_PROGRESS` | 처리 중인 취소 · 반품 | `REFUNDED` · `COMPLETED` · `REJECTED` · `RESTORATION_FAILED` · `REFUND_FAILED` 밖의 클레임 수 | `REQUESTED` · `APPROVED`, 모르는 상태 · 모르는 유형도 센다 |
| `REFUND_UNRESOLVED` | 확인이 필요한 환불 | `REFUND_FAILED` 클레임 수 | `refundFailure`(`UNCONFIRMED` · `WAITING` · `OTHER` · null · 모르는 값)와 무관하다. 운영자 수습 전까지 막는다 |

`reason` 은 `{code, name, description}` enum metadata다. 표시명 · 설명의 정본은 `WithdrawalBlocker` 이고 아이디 · 금액 · 개인정보를 담지 않는다.

- 0건인 사유는 싣지 않고, `withdrawable`은 `blockers`가 비었을 때만 `true`다. 주문 수와 클레임 수는 따로 센다(같은 주문의 클레임이 주문 사유와 함께 잡힐 수 있다).
- **fail-closed** — 판정 기준인 상태 사본(`ObservedOrderStatus` · `ObservedClaimStatus` · `ObservedClaimType`)은 Order enum의 사본이다.
  Order가 새 상태를 추가하고 Auth 사본이 아직 갱신되지 않았다면 그 상태는 막는 쪽으로 센다.
- **관측 불가는 판정하지 않는다** — 위 "결과의 완결성과 조회 실패" 표의 실패 행(시간 초과 · 연결 실패 · 서킷 오픈 · 5xx · 모든 4xx · 실패 봉투 · 계약 위반)은
  모두 503 `AUTH_065`다. 0건이나 `withdrawable=true`로 바꾸지 않는다. 계약 위반은 목록 · 항목 없음, 상태 · 유형 공백, 건수 없음 · 음수, 주문 상태 중복,
  Auth가 아는 12개 주문 상태 중 하나라도 빠짐(완결 목록 계약), 클레임 건수 1 미만, 모든 건수의 합이 `long` 을 넘음이다. 분류(전송 실패 · HTTP 상태와 resultCode · 계약 위반 사유)는 warn 로그로만 나누고 응답 본문 원문은 남기지 않는다.
  계약 위반도 5xx · 읽지 못한 본문처럼 서킷 `order-service` 실패로 센다. 4xx 만 세지 않는다.
- **Payment 원장은 연결하지 않았다** — Order 사실만으로 판정한다. 결제 원장의 `PENDING`, Order 클레임에 연결되지 않은 자동 취소 원장, PG 밖 환불은 이 판정에 없다(위 "관측의 소유권과 정본").
  잔여 위험: `EXPIRED` 는 막지 않지만 늦은 결제 승인으로 `PAID` 가 될 수 있다. 실행(BE-3b)도 Order 사실만으로 다시 판정하므로 이 위험은 실행에도 남는다. 결제 원장 연결은 후속 조각이다.
- 미리보기는 그 시점의 관측이다. 실행(BE-3b)은 같은 판정을 다시 하며 미리보기 결과를 실행 허가로 쓰지 않는다.

## BE-3b 구현: 탈퇴 실행

Auth는 `POST /api/v1/members/me/withdrawal`(`hasRole('CUSTOMER')`, `no-store`)로 탈퇴시킨다. 되돌릴 수 없다.
**기본은 꺼짐이다**(`AUTH_WITHDRAWAL_ENABLED`). 꺼져 있으면 DB · Redis · Order를 건드리지 않고 503 `AUTH_071`이며, 미리보기는 `enabled=false`로 알리고 판정은 그대로 답한다.
요청 · 응답 · 오류는 [API 설계 §2-4](api-design-guide.md#2-4-회원--인증-auth-service), 잠금 순서와 세션 폐기는 [보안 §13-3](security-guide.md#13-3-회원-탈퇴-884),
켜기 전 조건은 [배포 §4-1](deploy-guide.md#4-1-모듈별-키) "회원 탈퇴 스위치"가 정본이다.

1. **본인 재확인** — 비밀번호를 쓰는 계정은 현재 비밀번호, 간편 로그인 전용 계정은 최근 10분 안의 로그인으로 확인한다. 재확인하지 않은 요청은 Order를 부르지 않는다.
2. **주문 관측 판정** — 미리보기와 같은 Processor로 다시 판정한다. 막는 사유가 있으면 409 `AUTH_072`, 관측 불가면 503 `AUTH_065`이고 트랜잭션을 열지 않는다.
3. **트랜잭션 하나(최대 5초)** — 회원 행 잠금 · 재확인 → 배송지 삭제 → 회원 익명화 → 탈퇴 이벤트(outbox) → 간편 로그인 연결 삭제 → refresh 전체 폐기. 하나라도 실패하면 DB는 모두 되돌린다.
4. **커밋 뒤** — 지금 기기의 access를 차단하고 refresh family를 지운다. 여기서 실패해도 탈퇴는 끝났으므로 200이고 warn 로그만 남긴다.

| 대상 | 탈퇴 뒤 |
|---|---|
| `auth.member` | 행과 아이디는 남긴다(주문의 `member_id`가 가리킨다). 이메일 `withdrawn-<회원 아이디>@withdrawn.invalid`, 비밀번호 해시 `!withdrawn`, 이름 `탈퇴한 회원`, 전화 null, `password_enabled` `true`, `withdrawn_at` 탈퇴 시각 |
| `auth.shipping_address` · `auth.social_identity` | 모두 삭제 |
| `auth.member_agreement` | 그대로 둔다. 지금 구현은 탈퇴를 동의 철회 이력으로 남기지 않는다(보관 · 철회 결과 통지는 미정). 마케팅 대상 판정은 회원 상태를 보고 제외한다 |
| 로그인 시도 계수기(이메일 HMAC) | 지우지 않는다. 지우면 한도를 초기화하는 데 쓰일 수 있고, 창이 끝나면 사라진다 |
| 다른 서비스의 회원 데이터 | 그대로다. 아래 남은 조각이 맡는다 |

- 같은 이메일이나 같은 간편 로그인 계정으로 바로 다시 가입할 수 있다. 새 회원이고 이전 회원과 이어지지 않는다.
- `password_enabled`를 `true`로 통일한다. 간편 로그인 전용 회원을 `false`로 남기면 연결이 없어 #1894 백필의 점검 질의가 0이 되지 않는다. 로그인 · 재설정은 탈퇴 여부를 먼저 보므로 권한을 주지 않는다.
- 묘비 이메일을 다른 회원이 이미 쓰고 있으면 500(`COMMON_000`)이고 DB는 그대로다. 가입은 이 도메인을 받지 않으므로 이관 · 수동 SQL로 들어온 행이다. 켜기 전 점검 SQL로 찾는다.
- 이벤트는 `auth.member-withdrawn`이고 payload는 `memberId` · `withdrawnAt` 두 칸뿐이다.
- **보존 기간과 파기 대상은 정하지 않았다.** 동의 이력, 익명화한 회원 행, 거래 기록의 분리 보관은 전문가 확인 뒤 정한다.

회원 행 잠금으로 같은 회원의 변경을 한 줄로 세운다. 아래는 `MemberWithdrawalConcurrencyIntegrationTest`가 고정한 결과다.

| 겹치는 요청 | 탈퇴가 먼저 | 상대가 먼저 |
|---|---|---|
| 탈퇴 두 건 | 둘째는 404 `AUTH_003`. 이벤트는 1건이다 | — |
| 배송지 추가 | 추가가 404 `AUTH_003` | 새 배송지까지 지운다 |
| 배송지 수정 | 수정이 409 `AUTH_022`. 지운 행이 되살아나지 않는다 | 수정한 배송지까지 지운다 |
| 프로필 · 수신 동의 변경 | 변경이 409 `AUTH_004`. 익명화한 행을 덮지 못한다 | 바뀐 최신 행을 익명화한다. 동의 이력은 남는다 |
| 비밀번호 · 소셜 로그인 | 로그인이 400 `AUTH_001` | 받은 refresh는 재발급에서 401 `AUTH_011` |
| refresh 재발급 | 재발급이 401 `AUTH_011` | 새로 받은 refresh도 401 `AUTH_011` |
| 소셜 연결 완료 | 연결이 404 `AUTH_003` | 새 연결까지 지운다 |
| 소셜 연결 해제 · 비밀번호 재설정 | 해제는 404 `AUTH_003`, 재설정은 400 `AUTH_066` | 탈퇴가 401 `AUTH_011`. 회원은 그대로다 |

남는 위험

- **관측과 커밋 사이에 새 주문이 생길 수 있다.** 게이트웨이 고객 접속 차단(#1939)이 꺼져 있으면 탈퇴 뒤에도 다른 기기의 access는 만료까지 유효해 주문할 수 있다. Order는 Auth를 부르지 않으므로 Auth만으로 닫지 못한다.
- 결제 원장을 보지 않는다(위 BE-3a 잔여 위험과 같다).
- 커밋 중에 DB 연결이 끊기면 500 `AUTH_075`이고 탈퇴됐는지 알 수 없다. 이미 탈퇴했으면 다시 보낸 요청은 401(`SECURITY_004` · `AUTH_011`)이나 `AUTH_003`이다. 거꾸로 `AUTH_011`은 탈퇴의 증거가 아니다. 커밋에 실패해 탈퇴하지 않은 회원도 로그인은 끊겨 같은 응답을 받는다.
- 비밀번호를 모르는 이관 회원은 재설정을 먼저 해야 한다. 소셜 로그인이 꺼진 환경의 간편 로그인 전용 회원은 탈퇴할 수 없다. 이 경우와 기능이 꺼진 동안의 처리 절차는 정하지 않았다.

| 남은 조각 | 소유 | 순서 |
|---|---|---|
| 고객 접속 차단 켜기(BE-4 · #1939, 구현됨 · 기본 꺼짐) | api-gateway | 스위치를 켜기 전 |
| 장바구니 정리 컨슈머 켜기(#1926, 구현됨 · 기본 꺼짐) | order-service | 스위치를 켜기 전 |
| 재입고 신청 정리 컨슈머 켜기(#1927, 구현됨 · 기본 꺼짐) | product-service | 스위치를 켜기 전 |
| 열린 상담 종료 컨슈머 켜기(#1932, 구현됨 · 기본 꺼짐) | support-service | 스위치를 켜기 전 |
| 재확인 · 완료 화면, BFF의 refresh 전달과 쿠키 삭제 | storefront | 스위치를 켜기 전 |
| 결제 원장 관측, 탈퇴와 주문 생성의 틈 닫기 | order-service · payment-service | 후속 |
| 거래 기록 · 상담 내용 분리 보관 | support-service · 각 서비스 | 후속. 보관은 전문가 확인이 먼저다 |

## 후속 합성 검증

- 다른 회원의 주문과 클레임을 섞은 상태에서 대상 회원만 집계하고, 주문 한 건에 부분 클레임이 여럿 있어도 주문 수는 한 건으로 센다.
- `PENDING_PAYMENT`·`DELIVERED`·`EXPIRED`의 저장 상태를 각각 볼 수 있게 한다. Order 클레임 연결이 없는 Payment 자동 취소 원장 행, 부분 환불,
  PG 밖 환불, `REFUND_UNCONFIRMED`·`PAYMENT_016` 및 기록 지연도 포함한다.
- 완전한 빈 결과, 관측된 원장 `PENDING`, 아직 연결되지 않은 원천, 호출 시간 초과·5xx·401/403·잘못된 응답을 각각 대조한다.
  Auth에서 활성 고객이 아님을 확인했으면 원격 호출을 생략한다. 승인된 서비스와 사용자 토큰·다른 서비스 토큰의 권한을 대조한다.
  각 조회 후 주문·클레임·결제 및 환불 기록의 쓰기가 없었는지 확인한다.

[design]: https://github.com/8llow8llowMe/commerce-foundry/issues/884#issuecomment-7304517861
[state]: https://github.com/8llow8llowMe/commerce-foundry/pull/983
[admin]: https://github.com/8llow8llowMe/commerce-foundry/pull/990
[auth-test]: https://github.com/8llow8llowMe/commerce-foundry/pull/1343
[member]: ../service/auth-service/src/main/java/com/commercefoundry/domainlayer/member/domain/model/Member.java
[orders]: ../service/order-service/src/main/java/com/commercefoundry/domainlayer/order/adapter/out/persistence/repository/OrderRepository.java
[order-status]: ../service/order-service/src/main/java/com/commercefoundry/domainlayer/order/domain/model/OrderStatus.java
[claim-row]: ../service/order-service/src/main/java/com/commercefoundry/domainlayer/order/adapter/out/persistence/entity/ClaimEntity.java
[claim]: ../service/order-service/src/main/java/com/commercefoundry/domainlayer/order/domain/model/Claim.java
[payment-row]: ../service/payment-service/src/main/java/com/commercefoundry/domainlayer/payment/adapter/out/persistence/entity/PaymentEntity.java
[refund-row]: ../service/payment-service/src/main/java/com/commercefoundry/domainlayer/payment/adapter/out/persistence/entity/PaymentCancelEntity.java
[refund-status]: ../service/payment-service/src/main/java/com/commercefoundry/domainlayer/payment/domain/model/PaymentCancel.java
[shipment]: ../service/order-service/src/main/java/com/commercefoundry/domainlayer/order/adapter/in/internal/controller/OrderSupportShipmentStatusInternalController.java
[order-payment]: ../service/order-service/src/main/java/com/commercefoundry/domainlayer/order/adapter/in/internal/controller/OrderPaymentSummaryInternalController.java
[refund-recording]: ../service/order-service/src/main/java/com/commercefoundry/domainlayer/order/adapter/in/internal/controller/ClaimRefundRecordingObservationInternalController.java
[payment-api]: ../service/payment-service/src/main/java/com/commercefoundry/domainlayer/payment/adapter/in/internal/controller/PaymentInternalController.java
[reconciliation]: ../service/payment-service/src/main/java/com/commercefoundry/domainlayer/payment/adapter/in/internal/controller/ManualRefundReconciliationInternalController.java
[reconciliation-source]: ../service/payment-service/src/main/java/com/commercefoundry/domainlayer/payment/adapter/out/persistence/ManualRefundCandidateQueryAdapter.java
