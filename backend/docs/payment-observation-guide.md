# 결제 이상 후보 원천 관측 (#477 A4a)

`GET /internal/v1/payment-observations/anomalies`는 인자 없는 읽기 전용 API다. 실제 서비스 JWT의 수신 대상은 payment-service이며
`SERVICE_operations-service`만 허용한다. `@Hidden`, 공통 응답 봉투의 200, `Cache-Control: no-store`를 사용한다.
결제·메시징·복구 스케줄러 게이트와 독립적으로 읽으며(7번째 버킷만 자동 취소 게이트를 따른다) 원문 결제 정보·식별자·금액·키·사유 문자열을 반환하지 않는다.

응답 `dataBody`는 `observedAt`과 아래 고정 일곱 버킷이다. 각 버킷은 `{count: long, oldestAt: Instant|null}`만 갖는다.
후보가 없으면 `count=0`, `oldestAt=null`이다. Clock은 한 번 읽어 마이크로초로 내리고 같은 시각을 두 질의와 응답에 쓴다.

| 버킷 | 후보 조건 | oldestAt 원천 |
|------|-----------|---------------|
| unknown | UNKNOWN, 모든 사유 | approvalStartedAt |
| manualReviewUnknown | UNKNOWN이며 MANUAL_REVIEW | approvalStartedAt |
| inProgress | IN_PROGRESS | approvalStartedAt |
| returnedReady | READY이며 paymentKey가 있음 | approvalStartedAt |
| lateApproved | LATE_APPROVED | approvedAt |
| doneOrderUnsynced | DONE이며 orderSynced=false | approvedAt |
| autoCancelManualReview | `payment_auto_cancel.state = MANUAL_REVIEW` (자동 취소 게이트 ON일 때만) | next_attempt_at |

`manualReviewUnknown`은 `unknown`의 부분집합이므로 합산하지 않는다. 일반 READY(키 없음)는 제외한다.
`autoCancelManualReview`는 결제 상태가 아니라 자동 취소 의도의 상태라서 `manualReviewUnknown`과 합산·부분집합 관계가 없다.
`oldestAt`은 마지막 승인 요청 시작 또는 PG 승인 시각이며 상태 진입 시각이나 상태 체류시간이 아니다.
`autoCancelManualReview`의 `oldestAt`은 마지막 실행 예정·획득 시각(`next_attempt_at`)의 최솟값이며 MANUAL_REVIEW 진입 시각이 아니다.
준비·수정·생성 시각(`updated_at`·`created_at`·`first_attempt_at` 포함)으로 대체하지 않는다. WAITING_FOR_DEPOSIT·실패·중단·취소 계열과 주문 반영 완료 DONE은 제외한다.
자동 취소의 PENDING·SUCCEEDED도 제외한다.
`doneOrderUnsynced`는 실패 코드 유무와 관계없이 거절 회신·취소 대상도 포함할 수 있으므로 단순 미회신이나 재전송 대기량으로 단정하지 않는다.
0건은 해당 버킷의 현재 후보가 없다는 뜻뿐이며, 다른 상태로 이동해도 빠지므로 PG·주문 정합성·취소 완료·전체 건강을 증명하지 않는다.

`autoCancelManualReview`는 `payment.auto-cancel.enabled`(기본 false)가 꺼져 있으면 `payment_auto_cancel`에 SQL을 한 줄도 보내지 않고
버킷 자체를 JSON `null`(미관측)로 둔다. `{count:0, oldestAt:null}`(후보 없음)과 다르다. 게이트가 꺼진 DB에는 테이블이 없을 수 있고
(ddl-auto none, 스키마 가드는 게이트 ON에서만 돈다), 0으로 보내면 게이트를 되돌린 순간 소비자가 사건을 후보 소멸로 잘못 닫는다.
소비자는 `null`을 "이번 관측에서 판단 불가"로 다뤄 기존 사건 상태를 유지해야 한다.

payment 컨텍스트 소유의 별도 읽기 Repository가 정적 JPQL 한 문장으로 여섯 count/min과 내부 시각 오류 건수를 집계한다.
후보 합집합 WHERE로 무관한 종결 이력을 제외한다. 기준 시각이 누락되거나 observedAt보다 미래인 후보가 하나라도 있으면 전체 503이다.
키가 있는 READY의 시각 누락도 오류이며, 정상 과거 최솟값이 있어도 미래·누락 후보를 숨기지 않는다. 동일 시각은 유효하다.
게이트 ON이면 같은 Repository의 두 번째 정적 JPQL 한 문장이 MANUAL_REVIEW의 count·min(next_attempt_at)과 observedAt보다 미래인 건수를 함께 읽는다.
미래 값이 하나라도 있거나 두 번째 질의가 실패하면 앞 여섯 버킷과 같이 전체 503이다(next_attempt_at은 NOT NULL이라 누락 검사는 없다).
여섯 버킷은 단일 DB statement의 스냅샷이고, 7번째는 같은 읽기 트랜잭션의 두 번째 statement라 여섯 버킷과 서로 다른 스냅숏일 수 있다
(READ COMMITTED). 메모리 로딩·PG·원격 호출·상태 전이·새 엔티티·스키마 변경은 없다.

payment Processor는 readOnly 트랜잭션 2초, 질의 timeout 2000ms(두 질의 모두)를 사용하고 payment domain model만 반환한다.
paymentobservation Facade가 자기 Info와 Presenter로 변환하며 다른 컨텍스트의 Entity·Port·QueryResult에 의존하지 않는다.
Facade는 트랜잭션 밖에서 Processor 프록시 전체를 감싸 시작·질의·커밋의 DataAccessException/TransactionException을
고정 503 `PAYMENT_OBSERVATION_001`로 번역한다. 원인 없이 새 예외를 던지고 WARN에는 코드와 예외 타입만 남긴다.

관측 실패는 0건·정상·해소를 의미하지 않는다. 소비자는 실패 시 기존 사고 상태를 유지해야 한다.
관측 Clock 고정 이후 시작된 결제 시도, 또는 관측 Clock 고정 이후 획득한 자동 취소가 질의 전에 MANUAL_REVIEW 로 확정되면 미래 후보로 보여 보수적으로 503이 될 수 있다(인스턴스 간 시계 차도 같다). 재시도 예약은 PENDING 이라 7번째 버킷에 들어오지 않는다.
실제 실행 계획·인덱스 선택·대규모 후보의 응답 시간을 보장하지 않으며 운영 데이터로 확인해야 한다. timeout은 처리 시간의 보장이 아니다.

H2와 PostgreSQL 공통 질의 계약은 빈 결과·모든 버킷·모든 UNKNOWN 사유·부분집합·경계·최솟값·제외 상태·단일 SELECT·미래·누락과
7번째 버킷의 MANUAL_REVIEW 한정·min·미래 1건 실패·게이트 OFF 질의 0회(문장 수 1)·게이트 ON 문장 수 2·같은 observedAt을 확인한다.
H2 전용 시험은 `payment_auto_cancel` 테이블을 지운 DB에서 게이트 OFF가 여섯 버킷을 정상으로 읽고 7번째를 null로 두는지 확인한다.
PostgreSQL Testcontainers는 로컬 Docker 부재 시 건너뛰고 CI에서는 실행을 요구한다. 웹 테스트는 실제 JWT 체인·응답 필드·null·no-store·정밀도와
DB 실패 원문 sentinel 비노출, 7번째 버킷의 필드 한정(식별자·PG 키·금액·사유 비노출)을, 단위 테스트는 Clock 1회·게이트 분기와 트랜잭션 시작·커밋 실패 번역을 확인한다.

operations의 A4b-1 소비기는 기존 internal Feign 서비스 토큰·payment 서킷과 connect 2초/read 3초·HTTP 재시도 없음으로 이 원천만 읽는다.
성공 봉투·여섯 버킷·정수 long·0/null·마이크로초 시각·UNKNOWN 부분집합 관계를 전체 검증하며 실패는 원인 없는 고정 `NOTIFICATION_052`로 바꾼다.
#477 PR 2부터 7번째 버킷도 읽는다. 누락·JSON null은 미관측(그 사건 상태 유지)이고, 객체면 같은 엄격 검증을 받으며 UNKNOWN 부분집합 검증에는 넣지 않는다.
그 밖의 추가 필드는 필드 경로로 읽으므로 무시된다. operations 사건 정책은 [이상 알림](anomaly-notifications.md)의 AUTO_CANCEL_MANUAL_REVIEW를 따른다.
원천 나이와 순수 사건 정책은 [이상 알림](anomaly-notifications.md)의 A4b-1을 따른다. E2에서 영속 상태·알림 원자 저장을,
E3b에서 기본 비활성 주기 수집과 커밋 후 최선 SSE 전달을 연결한다. 기본 플래그를 실제 운영에 켜는 결정은 별도다.
PG 재조회·수동 처리·결제 복구 API를 추가하지 않는다.
새 Vault 키와 운영 DDL은 없고 FE 고객·어드민 계약 영향도 없다. 운영 소비 계약은 [이상 알림](anomaly-notifications.md)에서 연결한다.

## 결과 미확정 결제 후보 (#224 P3-1)

`GET /internal/v1/payment-observations/unknown-candidates?fromInclusive=&cutoffExclusive=&limit=`는 결과 미확정(UNKNOWN) 결제를 하나씩 읽는 읽기 전용 API다.
`SERVICE_operations-service`만 허용하고(`@Hidden`), 공통 봉투의 200과 `Cache-Control: no-store`를 쓴다. 첫 쪽에는 필수 인자 세 개를 보내고, 이어지는 쪽에는 같은 범위와 선택적 순회 위치를 보낸다.
위의 일곱 버킷(건수 · 최소시각)과 달리 결제 아이디를 내지만, 결제키 · 금액 · 통화 · 주문/회원 아이디 · 실패 코드 · 사유 원문 · PG 응답은 내지 않는다.
**주의: 결제 아이디 문자열은 PG 주문번호(`pg_order_id`, 토스 `orderId`)와 같은 값이다**(`Payment` 가 아이디로 PG 주문번호를 만든다). 소비자는 이 값을 내부 연속 조회와 어드민 화면 식별에 쓰고,
로그 · 알림 제목 · 외부 AI 입력 · 이슈 · 공개 채널에 원문으로 싣지 않는다(건수로만 드러낸다). 366일보다 오래 남은 UNKNOWN 은 이 목록 창 밖이지만 위 `anomalies` 의 `unknownCount` · `unknownOldestAt` 에는 남는다.

| 인자 | 규칙 |
|------|------|
| `fromInclusive` · `cutoffExclusive` | 마지막 승인 요청 시작 시각(`approval_started_at`) 구간 [from, cutoff). ISO-8601 Instant, 마이크로초 정밀도(나노초 자리가 있으면 400). 1970-01-01Z ≤ from < cutoff ≤ 서버 현재 시각, 기간 최대 366일. 소비자는 cutoff 를 `관측 시각 − 기준 시간`처럼 자기 현재 시각보다 앞당겨 보낸다(시계 차로 400 이 나지 않게) |
| `limit` | 반환 상한 1~50 |
| `afterApprovalStartedAt` · `afterPaymentId` | 둘 다 생략하거나 둘 다 보낸다. 시각은 조회 구간 안의 마이크로초 정밀도 ISO-8601 Instant, 결제 ID는 양의 long이다. 이 두 값으로 지정한 순회 위치는 결과에서 제외한다. |

응답 `dataBody`는 `{candidates: [{paymentId(문자열), approvalStartedAt, unknownReason}], truncated}`다.

- 후보는 `status = UNKNOWN` 전부다. 수동 검토(`MANUAL_REVIEW`)를 포함하고 PG를 가리지 않는다(복구 스캔과 다르다). 재조회로 확정된 DONE · FAILED 계열은 `unknown_reason` 이력이 남아 있어도 빠진다.
- 정렬은 `(approvalStartedAt, paymentId)` 오름차순이다. `limit + 1`건을 읽어 넘치면 `truncated = true`이고 넘친 한 건은 싣지 않는다.
  이어 읽을 때는 `fromInclusive` · `cutoffExclusive`를 유지하고 마지막 반환 후보의 시각과 ID를 함께 보낸다. 이보다 늦은 시각 또는 같은 시각의 더 큰 ID를 읽는다.
  순회 위치를 생략하면 기존 계약대로 구간의 첫 쪽을 반환한다.
- `approvalStartedAt`은 마지막 승인 요청 시작 시각이며 UNKNOWN 진입 시각이나 체류시간이 아니다. 얼마나 지나야 "정체"인지 · 누구에게 알릴지는 호출자가 정한다.
- `unknownReason`은 고정 코드 `TIMEOUT` · `SERVER_ERROR` · `ALREADY_PROCESSED` · `CONTRACT` · `APPROVAL_MISMATCH` · `STALE_IN_PROGRESS` · `MANUAL_REVIEW` 중 하나다.
  결제 내부 `PaymentUnknownReason`과 같은 이름이지만 계약 목록은 paymentobservation `PaymentUnknownCandidateInfo.Reason`이 정한다. 매핑 switch에 default가 없어
  결제 쪽에 사유가 늘면 컴파일이 깨진다 — 응답 코드를 먼저 정하고 소비자(operations)와 맞춘다.
- 사유가 null인 UNKNOWN 행은 DB 제약 `ck_payment_unknown_fields`가 막는다. 그래도 읽히면 사유를 지어내거나 그 행만 빼지 않고 조회 전체를 503 `PAYMENT_OBSERVATION_001`로 실패시킨다
  (원인 · 결제 아이디를 메시지 · 로그에 싣지 않는다). 승인 시작 시각이 없는 UNKNOWN도 DB 제약(`ck_payment_in_progress_fields`)이 막으며, 있더라도 범위 조건에서 빠진다 —
  그런 행은 위 `anomalies`의 시각 누락 검사가 503으로 드러낸다.

오류는 바인딩 단계와 계약 검증을 나눈다.

| 상황 | 응답 |
|------|------|
| 시각 · ID · 상한 형식 오류 | 400 `PAYMENT_198` (서비스 공용, 인자 이름을 `fieldErrors`로) |
| 인자 누락 | 400 `PAYMENT_199` (서비스 공용) |
| 범위 · 정밀도 · 기간 · 미래 컷오프 · 상한 · 순회 위치 계약 오류 | 400 `PAYMENT_OBSERVATION_101` — DB를 읽지 않는다 |
| DB · 트랜잭션 시작 · 질의 timeout · 커밋 실패, 사유 누락 행 | 503 `PAYMENT_OBSERVATION_001` (원인 없음, WARN에는 코드와 예외 타입만) |

바인딩 오류는 인자 해석 단계라 `@PreAuthorize`보다 먼저다(허용되지 않은 서비스도 형식 오류면 400). 범위 검증은 Facade라 인가 뒤다(403이 먼저).
정상 빈 결과는 200의 `candidates: []` · `truncated: false`다. 실패는 0건 · 해소를 뜻하지 않으며 소비자는 기존 상태를 유지해야 한다.

계층은 `anomalies`와 같다. paymentobservation Facade가 계약 검증(`PaymentUnknownCandidateQuery` · Clock)과 503 번역 · 고정 코드 매핑을 하고,
payment `PaymentUnknownCandidateProcessor`(readOnly 트랜잭션 2초)가 `PaymentUnknownCandidatePort`로 정적 JPQL 한 문장(`PaymentUnknownCandidateRepository`, `Limit`, 질의 timeout 2000ms)을 읽어
payment domain `PaymentUnknownCandidates`만 돌려준다. 첫 쪽과 다음 쪽 모두 `UNKNOWN`과 고정 창으로 제한하고, 다음 쪽은 마지막 시각과 ID보다 뒤의 후보만 읽는다.
정렬은 기존 인덱스 `idx_payment_status_approval_started_at_id`의 순서 그대로다. 상태 전이 · PG 호출 · outbox · 쓰기 · 새 엔티티 · DDL · Vault 키는 없고 FE 계약 영향도 없다.
실행 계획은 운영 규모 데이터로 확인하지 않았다(인덱스 선택을 보장하지 않는다). 요청마다 독립된 읽기라 두 요청 사이에 확정 · 수동 검토 전환이 끼면 결과가 달라진다.

시험: H2 · PostgreSQL 공통 질의 계약(`PaymentUnknownCandidateQueryContract` — 빈 범위 · 시작 포함 · 컷오프 제외 · 모든 사유 · 동률 아이디 정렬 · 같은 시각 50건 초과 연속 조회 · 다른 상태와 사유 이력 제외 · 한 문장 · 상한 · 잘림),
Processor · 어댑터 단위(한 건 더 읽기 · 방어 검사 · 사유 누락 실패), Facade 단위(범위 경계 · 고정 코드 매핑 · 실패 번역 · 로그 sentinel),
웹(`PaymentUnknownCandidateWebTest` — 실제 JWT 체인 · 호출자 제한 · 검사 순서 · 필드 한정 · 문자열 아이디 · no-store · 오류 코드 · 원문 비노출).
operations 소비(PAYMENT_UNKNOWN_STUCK 탐지)는 #224 P3-1 PR-C다.

## 결제 승인 결과 집계 (#224)

`GET /internal/v1/payment-observations/approval-outcomes?fromInclusive=&cutoffExclusive=`는 기간 안 결제 승인 결과를 통화별 주문 수로 세는 읽기 전용 API다.
`SERVICE_operations-service`만 허용하고(`@Hidden`), 공통 봉투의 200과 `Cache-Control: no-store`를 쓴다. "결제 실패 급증" 판정 · 기준 · 알림은 호출자가 한다.

두 인자는 필수다. 범위는 마지막 승인 요청 시작 시각(`approval_started_at`) [from, cutoff)이며 ISO-8601 Instant, 마이크로초 정밀도,
1970-01-01Z ≤ from < cutoff ≤ 서버 현재 시각, 기간 최대 **24시간**이다. 소비자는 시계 차로 400이 나지 않게 cutoff를 자기 현재 시각보다 앞당겨 보낸다.

응답 `dataBody`는 `{currencies: [{currency, failedOrderCount, approvedOrderCount, lastFailedAttemptAt}]}`다. 통화 코드 오름차순이고 범위 안에 실패나 승인이 하나라도 있는 통화만 싣는다.

| 필드 | 뜻 |
|------|----|
| `failedOrderCount` | `FAILED` 시도가 있는 서로 다른 주문 수. 같은 주문에서 여러 번 실패해도 1이다 |
| `approvedOrderCount` | 정상 승인된 시도가 있는 서로 다른 주문 수. `DONE` · `PARTIAL_CANCELED` · `CANCELED`이고 `failure_code`와 `abort_reason`이 모두 null인 시도다 |
| `lastFailedAttemptAt` | 실패 시도의 승인 요청 시작 시각 최댓값. 실패가 확정된 시각이 아니다. 실패가 0이면 null |

- 실패한 뒤 다시 결제해 성공한 주문은 양쪽에 센다. 두 값의 합은 서로 다른 주문 수가 아니다. operations "결제 실패 급증"은 이 점을 알고 합을 분모로 쓴다 — 재시도로 성공한 주문만큼
  분모가 커져 실패율이 주문 기준보다 낮게 나온다([operations-assistant.md](operations-assistant.md) "결제 실패 급증" 한계).
- `UNKNOWN` · `IN_PROGRESS` · `READY` · `WAITING_FOR_DEPOSIT` · `ABORTED` · `LATE_APPROVED`와 늦은 승인을 취소한 `CANCELED`(`failure_code` 또는 `abort_reason`이 남음)는 어느 쪽에도 세지 않는다.
- 이력이 아니라 **조회 시점의 상태**를 센다. 같은 범위라도 `UNKNOWN`이 확정되면 늘고, `FAILED`가 `LATE_APPROVED`로 바뀌면 실패 쪽이 준다.
- 결제키 · 주문/회원/결제 아이디 · 금액 · 실패 코드 · PG 메시지는 싣지 않는다.

오류는 바인딩 400 `PAYMENT_198`(형식) · `PAYMENT_199`(누락), 범위 400 `PAYMENT_OBSERVATION_102`(DB를 읽지 않는다), 조회 · 트랜잭션 실패 503 `PAYMENT_OBSERVATION_001`이다.
로그 · 응답에 입력값과 원인 메시지를 싣지 않는다. 정상 빈 결과는 200의 `currencies: []`이며, 실패(503)는 0건을 뜻하지 않는다.

계층 · 검사 순서는 위 `unknown-candidates`와 같다. payment `PaymentApprovalOutcomeProcessor`(readOnly 트랜잭션 2초)가 QueryDSL 한 문장(질의 timeout 2000ms)으로
통화가 몇 개든 함께 집계한다. status 목록과 시각 범위 조건은 기존 인덱스 `idx_payment_status_approval_started_at_id`에 맞췄다 —
PostgreSQL 17 · 합성 결제 100만 건 · 24시간 창에서 이 인덱스를 탔고 약 1.4ms였다(운영 데이터 아님).
상태 전이 · PG 호출 · outbox · 쓰기 · DDL · Vault 키는 없고 FE 계약 영향도 없다.

시험: H2 · PostgreSQL 공통 질의 계약(`PaymentApprovalOutcomeQueryContract`), Processor · Facade 단위, 웹(`PaymentApprovalOutcomeWebTest` — 실제 JWT 체인 · 필드 한정 · 읽기 전용 트랜잭션 · 오류 코드 · 원문 비노출).
operations 소비는 운영 비서 `PAYMENT_FAILURE_SPIKE` 탐지다([operations-assistant.md](operations-assistant.md) "결제 실패 급증").
