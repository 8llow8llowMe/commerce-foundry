# 대조 불가 결제의 수동 무환불 봉인 (#795)

## 주문 재처리 검증 범위

대표 권한(`SETTLEMENT_MANAGE`)의 기존 취소 거절은 일반 `/void`를 호출한다. 첫 호출부터 구조적 대조 불가로 `PG_CHECK_UNSUPPORTED`가 오면 409 `ORDER_053`으로 차단하고 클레임·주문·이력을 유지한다. 수동 봉인 명령은 payment 내부에 있다. order 에는 이를 부르는 포트·어댑터만 있고([order 연결 계약](#order-연결-계약)), 이를 부르는 어드민 동작과 화면은 아직 없다. [#17 A4 결정](https://github.com/8llow8llowMe/commerce-foundry/issues/17#issuecomment-7240745045) · [#1071](https://github.com/8llow8llowMe/commerce-foundry/pull/1071)

H2와 PostgreSQL 17 주문 웹 시험은 payment 포트 대역이 첫 무환불 확정을 반환한 뒤 실제 주문 버전 충돌로 거절 기록이 롤백되는 상황을 만든다. 같은 클레임 버전으로 다시 보내면 payment 결과를 다시 판정한다. 다시 확정되면 클레임은 `REJECTED`가 되고, 주문은 이력의 직전 상태로 복귀한다. 결정과 성공 감사는 한 번 남는다. 같은 결제의 다른 클레임이 대기 또는 거절 정착 유예 중이면 `ORDER_053`으로 차단한다.

`REFUNDED`와 `LOCAL_LEDGER_MISMATCH`는 포트 대역이 반환하는 방어적 합성 결과다. order가 각각 `ORDER_052`와 `ORDER_053`으로 차단하고 기록을 유지하는지 검증한다. HTTP 대역은 #1071이 사용하는 공통 판정 봉투의 역직렬화를 검증한다. 두 시험의 범위는 order의 판정 응답 처리와 저장 경계까지다.

어드민에서 대표가 실행할 명시적 동작과 업무 감사 범위, 인정할 외부 증빙과 유효 기간·보존, 비가역 확인, 외부 화면 확인 뒤 새 환불이 생겼을 때의 차단·대사 규칙을 정해야 한다. 봉인 뒤 응답 유실 또는 order 커밋 실패를 발견하고 수습하는 절차도 미결이다. 재처리에서 현재 환불·차단 조건을 먼저 판정한다. 이 검사를 통과한 뒤 최초 근거와 비교하며, 다른 대표나 다른 근거의 재호출은 `PAYMENT_019`로 거절되므로 인계 절차가 필요하다. [#795의 기존 차단 사유](https://github.com/8llow8llowMe/commerce-foundry/issues/795#issuecomment-7454766170)

## 주문 관리자 합성 시험 가이드

합성 주문과 Payment 대역에서 기존 A4 취소 거절을 시험한다. 수동 봉인 응답 유실은 payment 계약 시험에서 재현한다. 두 시험은 서비스 경계를 따로 검증한다. 실제 PG나 결제 취소를 호출하는 운영 절차로 사용하지 않는다.

| 합성 상황 | 운영자 안내와 확인 근거 |
|---|---|
| 취소 거절 응답이 유실됐거나 결과가 불명확하다 | “클레임 상세를 다시 열어 거절이 기록됐는지 확인하세요.” `GET /api/v1/admin/claims/{claimId}`는 `ORDER_READ`(ADMIN·OWNER·MANAGER·STAFF)로 조회한다. `status`, `recovery.lastDecision`, `decisionHistory`, `recovery.version`을 확인한다. 조회는 주문·클레임을 변경하거나 payment에 문의하지 않으며, 성공한 조회는 `CLAIM_VIEW`로 기록한다. |
| 상세에 `REJECTED`와 취소 거절 결정이 보인다 | “취소 거절이 이미 기록됐습니다.” 조회에서 결과를 확인했으면 시험을 마친다. PostgreSQL 시험에서는 주문이 직전 상태 `PREPARING`으로 돌아가고 결정과 주문 상태 이력이 한 건씩 추가된다. 이전 버전으로 다시 보내면 `ORDER_037`이며, 상세를 다시 읽어 결과를 확인한다. |
| 대역이 일시 장애를 반환했다 | `ORDER_054`(503) 뒤에도 상세가 `REFUND_FAILED`이고 `recovery.cancellationRejectable`이 true이며 버전이 그대로인 합성 사례에서는 대표(`SETTLEMENT_MANAGE`, ADMIN·OWNER)가 같은 `expectedVersion`과 사유로 `POST /api/v1/admin/claims/{claimId}/cancellation-rejection`을 다시 보낸다. 서버는 일반 `/void`로 현재 판정을 확인하고 봉인된 무환불 확정 뒤에만 거절을 기록한다. `/retries`는 환불·재고 복원 처리를 이어가는 별도 API다. 조회 후보 플래그는 권한이나 무환불 확정을 보증하지 않는다. |
| 이미 환불됐거나 무환불을 확인하지 못했다 | `ORDER_052` 또는 `ORDER_053`에서는 거절 결정을 기록하지 않는다. 대조 불가(`PG_CHECK_UNSUPPORTED`)가 `ORDER_053`으로 반복되는 합성 사례에서는 기존 경로의 차단을 확인하고 시험을 종료한다. |
| 수동 봉인 응답만 유실됐다 | payment 시험에서 같은 결제·주문·클레임·금액·통화와 최초 행위자·출처·메모로 내부 수동 명령을 재확인한다. 현재 차단 조건을 먼저 검사하므로 `sealed=true`만으로 현재 무환불 확정을 판단할 수 없다. 원장 차단 조건이 없으면 일반 `/void`는 `PG_CHECK_UNSUPPORTED`를 반환한다. 다른 클레임의 `PENDING`이 생기면 두 경로 모두 `OTHER_CANCEL_PENDING`을 먼저 반환한다. 주문 상세에서는 수동 봉인 여부를 확인할 수 없으며, 다른 행위자·근거의 충돌(`PAYMENT_019`)을 운영 인계 절차로 해석하지 않는다. |

**감사 판독.** 기존 A4 쓰기에 대한 `CLAIM_CANCELLATION_REJECT`는 JWT 관리자, `claim:{id}`, 성공·실패를 남긴다. `SUCCESS`는 주문 거절 기록이 커밋된 뒤 응답용 상세를 읽기 전에 남으므로, 응답이 유실돼도 주문 거절은 이미 기록됐을 수 있다. `FAILURE`만으로 payment 봉인 여부를 판단할 수 없다. MANAGER·STAFF의 쓰기는 403으로 차단되며, #1330에서는 이 요청에 해당하는 결제 호출과 업무 감사 줄이 없음을 확인했다. 거절 사유는 `ORDER_READ`가 볼 수 있는 클레임 결정에 남는다. 감사 줄에는 사유 원문과 payment 판정 결과가 없으며, payment의 최초 확인 근거(행위자·출처·메모)는 별도 원장 기록이다.

기존 시험 근거는 [#1053 일반 판정의 대조 불가](https://github.com/8llow8llowMe/commerce-foundry/pull/1053), [#1071 수동 봉인과 근거 저장](https://github.com/8llow8llowMe/commerce-foundry/pull/1071), [#1296 응답 유실과 동일 근거 재확인](https://github.com/8llow8llowMe/commerce-foundry/pull/1296), [#1234 주문 커밋 실패와 재판정](https://github.com/8llow8llowMe/commerce-foundry/pull/1234), [#1330 일반 A4의 권한·재시도·감사](https://github.com/8llow8llowMe/commerce-foundry/pull/1330)다. 상세 조회 근거는 [클레임 조회 계약](../service/order-service/src/test/java/com/commercefoundry/domainlayer/order/support/ClaimAdminQueryContract.java)에서 확인한다. 수동 봉인과 관리자 거절의 운영 연결 및 수습 정책은 [#795 미결 사항](https://github.com/8llow8llowMe/commerce-foundry/issues/795#issuecomment-7454766170)에 남아 있다.

## 이번 payment 경계

#17 A4에서 취소 거절은 payment의 무환불 확정을 요구한다. #691은 PG 잔액이 원장과 일치해야 봉인한다. #693의 외부 확인 환불도 PG 증거가 필요한 별도 흐름이다. #879의 대조 불가 외부 환불 신고는 환불이 있었다는 반대 방향의 결정이다.

기존 무환불 명령에서 결제 수단·통화·결제키로 알 수 있는 구조적 대조 불가를 결제 행 잠금 안의 원장 검사 뒤에 구분한다. 가상계좌, 비KRW 또는 결제키 없음은 잔액 조회를 지원하지 않는다. 결제·클레임 귀속, 대기·거절 유예, 환불된 행, 잔여액 판정은 먼저 적용한다. 로컬 검사 후 구조적 대조 불가면 기존 `UNCONFIRMED / PG_CHECK_UNSUPPORTED`를 반환한다. 동일 claimId 요청도 결제 및 원장 행을 변경하지 않는다. 승인 상태에서 결제키가 없는 데이터는 기존 도메인 검증에서 거절되며, 이 판정은 승인 데이터의 복구 경로를 제공하지 않는다.

## 봉인 명령의 계약 검토

- **권한과 기록**. 어드민 권한은 #17 A4의 `SETTLEMENT_MANAGE`다. 후속 order 호출에서는 인증된 관리자 식별자와 검증된 결제·주문·클레임·금액·통화를 전달하고, payment 진입은 신뢰된 서비스 호출로 제한한다. 허용할 확인 출처, 메모의 범위·보존·마스킹, 비가역 판정의 확인 절차, 근거의 유효 기간과 증빙 보관 요건은 제품·운영 검토가 필요하다.
- **차단 조건**. 구조적 대조 불가만 수동 확인 대상으로 검토한다. 일시 장애·원장 불일치는 별도 차단 상태다. 같은 클레임의 `PENDING`은 오래된 요청도 차단하고, `REJECTED`는 기존 정착 유예가 지나야 한다. 같은 결제의 다른 `PENDING`과 정착 중인 거절, 활성 자동 취소, 잔여액 부족 또는 같은 클레임의 확정 환불이 있으면 봉인 후보에서 제외하는 방향을 검토한다. #693의 오래된 대기 행 예외는 PG에서 실제 환불을 확인하는 흐름에 해당한다.
- **원자성과 재시도**. 새 명령은 결제 행 잠금 아래 최신 상태와 두 원장 합계를 대조한 뒤, 봉인과 검증된 행위자·근거를 한 트랜잭션에 기록해야 한다. 기존 `VOIDED`나 `REJECTED` 행만으로 수동 확인을 재생할 수 있는 근거가 생기지 않는다. 동일 결제·주문·클레임·금액·통화의 재시도에서 최초 근거를 보존하고 이미 환불된 결과를 우선하는 계약과, 근거가 다른 재요청의 처리 방식을 정해야 한다.
- **기존 계약 보존**. 수동 무환불 봉인은 두 환불 합계와 결제 상태를 바꾸지 않아야 한다. #693에서 기존 `VOIDED` 뒤 실제 PG 환불 증거가 확인되면 외부 PG 환불을 기록할 수 있는 경로와 충돌하지 않아야 한다. payment 기록과 order 상태 복귀 사이의 실패는 별도 수습 경로가 필요하다.

## payment 내부 저장 계약

- `POST /internal/v1/payments/{paymentId}/cancellations/{claimId}/manual-no-refund`는 payment 대상 서비스 토큰으로 인증된 order-service만 호출한다. 본문은 `orderId`, 최소 단위 `amount`, `currency`, `actorId`, `source`(`PG_CONSOLE`), `memo`를 받는다. 메모는 공백만으로 채울 수 없고 최대 200자이며 제어·서식 문자를 받지 않는다. 고객 정보, 계좌번호, 결제키는 확인 메모에 넣지 않는다.
- `actorId`는 order-service가 인증과 `SETTLEMENT_MANAGE` 인가를 마친 관리자의 식별자로 전달해야 한다. payment가 인증하는 주체는 호출 서비스다. 응답은 기존 판정 봉투를 사용하며 수동 확정은 `NO_REFUND_CONFIRMED / MANUAL_CONFIRMATION`이다. 행위자와 메모는 응답과 일반 로그에 노출하지 않는다.
- 결제 행 잠금 아래 동일 클레임의 완료 환불과 미확정 처리, 다른 클레임의 대기·거절 유예, 확정된 주문 반영 실패 또는 미해결 자동 취소, 원장 합계와 잔여액을 재확인한다. 원장 불일치의 응답 잔액 0은 봉인할 수 없다는 뜻이며 대사 결과가 아니다. 클레임 행이 없으면 기존 방식으로 `VOIDED`를 추가하고, 정착된 `REJECTED`·기존 `VOIDED`는 그대로 둔다. 최초 수동 근거는 같은 트랜잭션에서 추가한다.
- 같은 클레임에서 환불이 확정됐거나 현재 원장에 차단 조건이 있으면 그 결과를 먼저 반환한다. 이 검사를 통과한 동일 결제·주문·클레임·금액·통화의 재호출은 최초 행위자·출처·메모와 대조한다. 일치하면 최초 근거를 보존하고 불일치하면 409 `PAYMENT_019`다. 다른 대표가 이어서 재처리할 때의 권한과 사용자 안내는 order 연동에서 결정한다.
- 운영 적용은 [payment-manual-no-refund-evidence.sql](../service/payment-service/src/test/resources/ddl/payment-manual-no-refund-evidence.sql)을 새 payment-service 기동 전에 한 번 실행한다. 기존 원장 행과 상태 제약을 유지하며 앱 롤백 시에도 근거 테이블을 보존한다.

운영자가 외부 화면을 확인한 시점과 요청 시점 사이의 외부 변경은 결제 행 잠금으로 확인할 수 없다. 근거 유효성·보존과 비가역 결정 안내, 어드민 권한·주문 상태 전이·서비스 간 재처리 UI는 후속 범위다.

## order 연결 계약

order-service 는 `PaymentCancelPort#confirmNoRefundManually(paymentId, orderId, claimId, amount, actorId, source, memo)` 로 수동 봉인을 부른다. 구현은 `PaymentCancelClientAdapter` → Feign `PaymentCancelClient#sealManualNoRefund` 이다. **이 PR(#795 PR-A)에는 호출부가 없어 동작 변화가 없다.** 어드민 엔드포인트와 흐름, 오류 코드, 호출자 제한 ArchUnit 규칙은 다음 PR(PR-B)에서 추가한다.

- **요청.** `POST /internal/v1/payments/{paymentId}/cancellations/{claimId}/manual-no-refund` 를 payment 대상 서비스 토큰으로 보낸다. 본문은 `PaymentManualNoRefundInternalRequest` 다. 칸 이름은 payment `PaymentManualNoRefundRequest` 와 같은 `orderId`, `amount`, `currency`, `actorId`, `source`(`PG_CONSOLE`), `memo` 이고, 결제·클레임 아이디는 경로에만 싣는다. `Idempotency-Key` 헤더는 없다.
- **메모.** 다듬지 않고 원문 그대로 보낸다(trim·정규화 없음). payment 가 재호출의 메모 문자열을 최초 근거와 정확히 대조하기 때문이다. 요청 DTO 의 `toString` 에는 `memo`·`actorId` 가 없고, 응답 분류 support 에는 메모와 행위자가 전달되지 않으므로 로그에 남을 수 없다.
- **행위자.** `actorId` 는 order 가 인증하고 `SETTLEMENT_MANAGE` 로 인가한 관리자의 JWT 식별자다. 본문으로 받은 값은 쓰지 않는다.
- **서킷·시간 제한.** void 와 같은 `payment-cancellation-void` 인스턴스와 `paymentCancelClient` read timeout 10초를 쓴다. payment 는 PG 를 부르지 않고 트랜잭션 제한이 5초라서 대개 읽기 제한 안에 끝난다. 다만 트랜잭션 제한은 DB 연결 대기를 덮지 않는다. 연결 풀 대기가 길면 order 가 10초에 끊은 뒤 payment 가 늦게 커밋할 수 있다. 그래서 `UNAVAILABLE` 이어도 봉인됐을 수 있다. void 서킷 `payment-cancellation-void` 를 공유하므로 수동 봉인의 연속 5xx(예: 근거 테이블 DDL 미적용)는 일반 취소 거절도 60초 막는다. 플래그를 켜기 전에 [근거 DDL](../service/payment-service/src/test/resources/ddl/payment-manual-no-refund-evidence.sql) 적용을 반드시 확인한다.
- **응답.** void 와 같은 판정 봉투(`PaymentCancelVoidInternalResponse`)를 `PaymentCancelVoidInternalResponseSupport#sealManualNoRefund` 가 `PaymentManualNoRefundQueryResult` 로 분류한다. 원격 본문·메시지·cause 는 밖으로 내보내지 않는다. 판정 이유는 `PaymentManualNoRefundQueryResult.isReasonCode` 를 통과할 때만 싣고, 그 밖은 `UNRECOGNIZED` 다. 결과 생성자와 같은 식이라 원격 이유 문자열 때문에 생성자 예외가 나지 않는다.
- **봉인 여부(`paymentSealed`).** 결과는 payment 응답의 `sealed` 를 `paymentSealed` 로 싣는다. `CONFIRMED` 는 항상 true 다. 200 `UNCONFIRMED` 는 응답 값을 그대로 옮기고, 값이 없으면 null 이다. 4xx 미확정·`REFUNDED`·`UNAVAILABLE` 은 null 이다. 거절 허락은 `CONFIRMED` 로만 판단하고 이 값은 쓰지 않는다.
- **봉인은 되돌릴 수 없다.** 클레임 행이 없던 결제는 봉인으로 `VOIDED` 행이 생긴다. 그 뒤 이 클레임의 환불 실행과 외부 환불 기록이 모두 닫힌다. 미확정이어도 `paymentSealed=true` 면 결제 쪽은 이미 봉인된 것이다. PR-B 는 이 값으로 "결제 쪽은 이미 봉인됐다"를 안내한다.

| payment 응답 | order 결과 | 안내 묶음(`unconfirmedReason`) |
|---|---|---|
| 200 성공 봉투, 같은 결제·클레임, `NO_REFUND_CONFIRMED`, `sealed=true`, 이유 `MANUAL_CONFIRMATION` | `CONFIRMED` (거절을 허락하는 유일한 값) | — |
| 200 `NO_REFUND_CONFIRMED` 인데 이유가 `MANUAL_CONFIRMATION` 이 아니거나(`PG_REJECTED`·`CLAIM_NEVER_REQUESTED`·없음 포함) `sealed` 가 true 가 아님 | `UNAVAILABLE` · `CONTRACT_VIOLATION` | — |
| 200 다른 결제·클레임, 모르는 `outcome`, 실패 봉투, 본문 없음(빈 본문·`dataBody` null), JSON 아님 | `UNAVAILABLE` · `CONTRACT_VIOLATION` | — |
| 200 `REFUNDED` | `REFUNDED` | — |
| 200 `UNCONFIRMED` · `CLAIM_REFUND_PENDING`, `REJECTION_SETTLING`, `OTHER_CANCEL_PENDING`, `OTHER_CANCEL_SETTLING` | `UNCONFIRMED` | `REFUND_IN_PROGRESS` |
| 200 `UNCONFIRMED` · `PG_CHECK_SUPPORTED` | `UNCONFIRMED` | `PG_VERIFIABLE` (일반 취소 거절을 쓴다) |
| 200 `UNCONFIRMED` · `LOCAL_LEDGER_MISMATCH`, `RETAINED_SHORT`, `AUTO_CANCEL_UNRESOLVED`, `PAYMENT_STATE_UNSUPPORTED`, `CLAIM_STATE_UNSUPPORTED` | `UNCONFIRMED` | `PAYMENT_RECORD_ANOMALY` |
| 200 `UNCONFIRMED` · 표 밖 이유(null·키 없음·빈 문자열은 `UNSPECIFIED`, 코드 모양이 아니면 `UNRECOGNIZED`, `PG_UNAVAILABLE` 등 자동 판정 전용 이유, 모르는 이유) | `UNCONFIRMED` (error 로그) | `PAYMENT_RECORD_ANOMALY` |
| 4xx `PAYMENT_012` | `UNCONFIRMED` | `REFUND_IN_PROGRESS` |
| 4xx `PAYMENT_019` | `UNCONFIRMED` | `EVIDENCE_CONFLICT` (근거 충돌일 수도 있고 주문·금액 불일치일 수도 있다) |
| 400 `PAYMENT_100`·검증 `PAYMENT_1xx`(근거 `128`~`130` 포함) | `UNCONFIRMED` (error 로그) | `REQUEST_REJECTED` (아무것도 기록되지 않았다. 입력을 고치거나 order·payment 검증 차이를 확인한다) |
| 그 밖의 4xx `PAYMENT_*` (`001`·`017`·400 `008`, 400 이 아닌 상태의 `1xx`) | `UNCONFIRMED` (error 로그) | `PAYMENT_RECORD_ANOMALY` |
| `PAYMENT_` 코드가 없는 4xx(401·403·408·429·봉투 없음·다른 도메인 코드) | `UNAVAILABLE` · `CLIENT_ERROR` | — |
| 5xx, 시간 초과, 전송 실패(연결 거부 포함), 서킷 열림 | `UNAVAILABLE` · `SERVER_ERROR` / `TRANSPORT_FAILURE` / `CIRCUIT_OPEN` | — |

`UNAVAILABLE` 은 "봉인되지 않음"을 뜻하지 않는다. payment 에는 이미 봉인과 근거가 기록됐을 수 있다. 수습은 같은 행위자가 같은 메모로 다시 요청하는 것이다. 다른 행위자나 다른 메모로 보내면 `PAYMENT_019`(`EVIDENCE_CONFLICT`)가 된다. 운영자 안내 문구와 order 오류 코드 매핑은 호출부와 함께 PR-B 에서 정한다. 분류 시험은 `PaymentCancelClientAdapterTest` 의 `manual*` 시험과 `PaymentManualNoRefundQueryResultTest` 다.
