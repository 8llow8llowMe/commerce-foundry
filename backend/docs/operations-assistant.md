# 운영 비서 순매출 질문 (#224)

#1372의 접수 사전 확인은 활성 작업만 반환한다. 후속 내부 조회 `readResult`는 질문 작업 ID로 커밋된 `ASSISTANT_SALES_QUESTION` 행을 읽는다.
현재 `REPORT_READ`를 확인한 뒤 행의 종류, ID, 요청자를 대조한다. 존재하지 않거나 요청자와 종류가 맞지 않는 행은 모두 조회 결과 없음이다.
활성 중복 방지 키는 종료 시 해제되므로, 종료된 질문도 행이 남아 있으면 같은 ID로 읽는다.

| 질문 상태 | 제공하는 값 |
|-----------|---------------|
| `QUEUED`, `RUNNING` | 질문 상태 |
| `RETRY_WAITING` | 질문 상태와 재시도 예약 시각 |
| `FAILED`, `CANCELLED`, `LEASE_EXPIRED` | 질문 종료 상태 |
| `SUCCEEDED` | 질문 종료 상태와 저장 입력으로 검증한 원천 작업 관측. 저장 입력을 확인할 수 없으면 원천 관측은 비운다. |

`LEASE_EXPIRED`는 공용 작업 엔진이 실행 임대 만료를 `FAILED / LEASE_EXPIRED`로 확정했을 때 질문과 원천에서 각각 표시한다. 재시도가 남은 경우는 `RETRY_WAITING`이다.
결과 JSON에는 별도 보관 만료 정책이 없으며 파일 만료 및 행 삭제는 이 상태로 추정하지 않는다.

원천 관측은 #1354의 `SALES_REPORT` 조회를 재사용한다. 저장된 기간·매장 시간대·통화·원천 작업 ID의 정규 형식을 확인한다.
기간은 저장된 시간대에서 질문 완료일 전에 끝났어야 한다.
원천이 성공하면 작업의 포인터가 가리킨 리포트 소속과 근거를 대조한다. 부분 관측은 확인된 날짜별 값만 제공하고 기간 합계를 비운다.
관측된 0은 그대로 유지한다. 원천 실패·부재나 근거 미확증에서는 금액 또는 자연어 답변을 생성하지 않는다.

## 어드민 질문 조회

`GET /api/v1/admin/assistant/questions/{questionId}`는 저장된 작업 ID로 한 질문을 읽는다. 게이트웨이는 이 경로의 GET만 operations-service로 보낸다.
`REPORT_READ`와 요청자 확인을 모두 적용한다. ADMIN·OWNER·MANAGER도 본인 질문만 읽을 수 있으며, REPORT_READ를 잃은 운영자는 403이다.
타인·미존재·종류 불일치는 같은 404(`OPERATIONS_ASSISTANT_001`), 권한을 가진 요청의 양의 십진수 ID 형식 오류는 400(`OPERATIONS_ASSISTANT_101`),
저장소·트랜잭션 조회 실패는 503 `OPERATIONS_ASSISTANT_501`이다. 응답에 `Cache-Control: no-store`를 적용한다.

200 응답의 `dataBody`에는 문자열 `questionId`, 상태 메타데이터 `status`(`code`, `name`, `description`), `retryScheduledAt`, `source`가 있다.
확인된 `source`는 기간·시간대·통화·문자열 원천 작업 ID, 원천 상태와 선택적인 재시도 시각 및 `evidence`를 담는다. 성공한 질문의 저장 입력이 유효하지 않으면 `source`는 null이다.
근거는 `AVAILABLE`, `PARTIAL`, `UNVERIFIED`로 제공한다. 확인된 근거에는 문자열 리포트 ID, 생성 시각, 일별 순매출과 기간 합계가 있다.
`UNVERIFIED`에서는 `reportId`, `generatedAt`, `periodNetSales`가 null이고 `dailyNetSales`는 빈 배열이다.
금액은 `{amount, currency}`로 표현한다. 확정된 0원도 객체로 제공하며, 부분 관측에서 합계는 null이다.
질문이나 원천이 대기·실행 중이면 해당 단계의 상태만 표시한다. 검증된 원천에서만 금액을 제공한다. 작업 원문·오류 원문·내부 실행 정보는 응답에 포함하지 않는다.

정기 매출 리포트 상태를 읽는 #1394 홈 화면은 기존 리포트 API를 사용한다.

## 어드민 질문 접수

`POST /api/v1/admin/assistant/questions`는 정해진 집계 입력으로 질문 하나를 접수한다. 게이트웨이는 이 정확한 컬렉션 경로의 POST만 operations-service로 보낸다.
`REPORT_READ`(ADMIN·OWNER·MANAGER)가 필요하고 감사 행위는 `ASSISTANT_QUESTION_SUBMIT`이다. 감사 대상은 질문 작업 ID만 남긴다.
내부 `prepare` → `submitPrepared`와 같은 기존 Job 등록·활성 키 경로를 사용하며, 실행 시점 권한 확인은 처리기가 그대로 한다.

| 입력 | 형식 |
|------|------|
| 헤더 `Idempotency-Key` | 필수. 완전한 UUID 36자, 대소문자 무관. 소문자로 정규화해 요청자별 활성 키로 쓴다 |
| `periodType` | `DAILY` · `WEEKLY` · `MONTHLY` |
| `date` | 선택. 매장 시간대 `yyyy-MM-dd`. 없으면 가장 최근에 끝난 기간, 있으면 그 날짜가 속한 기간 |
| `currency` | `KRW` · `USD` |
| `sourceSalesReportJobId` | 근거로 삼을 `SALES_REPORT` 작업 ID. 양의 십진수 문자열 |

성공은 202, `Cache-Control: no-store`, `Location: /api/v1/admin/assistant/questions/{questionId}`다.
`dataBody`는 문자열 `questionId`, `replayed`, `periodType`(`{code, name, description}`), `startDate`, `endDate`, `zone`, `currency`다.
같은 요청자·같은 키·같은 정규 입력의 진행 중 질문이 있으면 새로 만들지 않고 그 ID를 `replayed: true`로 돌려준다. 종료된 질문의 키는 활성 키가 해제돼 새 질문이 된다.
활성 키는 요청자별이라 다른 운영자가 같은 키를 보내면 별도 질문이다. 같은 키가 동시에 들어와 등록에서 지면 이긴 활성 질문을 새 트랜잭션에서 다시 읽어 같은 입력이면 그 ID(`replayed: true`), 다르면 409다.
재시도할 때는 키와 본문을 그대로 보낸다. `date`를 생략하면 기간을 접수 시점에 정하므로 기간 경계를 넘긴 재시도는 다른 입력이 되어 409다 — FE는 `date`를 명시한다.

| 상태 | 코드 | 경우 |
|------|------|------|
| 400 | `OPERATIONS_ASSISTANT_102` | 본문 없음·깨진 JSON·문자열이 아닌 칸(숫자 ID 포함)·알 수 없는 enum·잘못된 날짜·지원 범위 밖 날짜·ID 형식 |
| 400 | `OPERATIONS_ASSISTANT_103` | `Idempotency-Key` 누락·형식 오류 |
| 400 | `OPERATIONS_ASSISTANT_104` | 매장 시간대에서 아직 끝나지 않은 기간 |
| 403 | `SECURITY_005` | `REPORT_READ` 없음. 키·본문 값 형식이나 플래그보다 먼저 판정한다 |
| 409 | `OPERATIONS_ASSISTANT_002` | 같은 키의 진행 중 질문과 입력이 다름. ID를 내지 않는다 |
| 503 | `OPERATIONS_ASSISTANT_502` | 접수 플래그 꺼짐, 이 인스턴스에 질문 처리기 미등록, 그 밖의 작업 엔진 거절 |
| 503 | `OPERATIONS_ASSISTANT_503` | 저장소·트랜잭션 실패, 동시 등록 충돌 뒤 이긴 질문이 이미 끝난 경우. 같은 키·본문으로 다시 보낸다 |

오류 응답은 고정 문구와 `no-store`이며 예외 원문, 작업 종류 이름, 요청 키, 저장 입력을 담지 않는다. 처리 순서는 권한 → 플래그 → 키·입력 형식 → 기간 준비 → 등록이다.
본문 해석 단계 오류(깨진 JSON·타입 불일치 400 `OPERATIONS_ASSISTANT_102`, 미지원 Content-Type 415)는 권한보다 먼저 판정된다.
플래그·형식·기간 오류와 처리기 미등록에서는 작업 행과 outbox를 쓰지 않는다. 조회 GET의 저장소 실패는 기존대로 503 `OPERATIONS_ASSISTANT_501`이다.
감사는 요청 키(103)·본문 형식(102) 오류를 남기지 않고, 플래그 꺼짐·104·409·작업 엔진 거절·저장소 실패는 FAILURE, 접수·재요청은 질문 ID로 SUCCESS다.

`operations.assistant.question-submission-enabled`(`OPERATIONS_ASSISTANT_QUESTION_SUBMISSION_ENABLED`)는 기본 `false`다.
켜기 전에 같은 Kafka 그룹에서 실행 신호를 받는 모든 워커가 질문 처리기를 등록했는지 확인한다. 플래그를 켜도 처리기가 없는 인스턴스는 502로 거절한다.

남은 결정: 자연어 질문 해석은 후속이다. 현재는 위의 정해진 집계 입력만 받는다. 완료 알림 링크, 종료 후 동일 키, 질문 쿼터와 보관 정책도 아래 릴리스 경계의 결정을 따른다.

## 접수 전 합성 실행 검증

실행 준비 경계는 #1372의 저장 입력 형식을 재사용한다. 엔진이 가져간 질문의 종류·ID·시도·저장 입력과 요청자 존재를 커밋된 `RUNNING` 행에서 대조한다.
실행 임대가 만료됐거나 취소 요청이 저장돼 있으면 원천을 읽기 전에 중단한다.
매장 시간대와 기간은 저장값을 사용한다. 그 시간대에서 실행 시작일 전에 끝난 기간만 읽는다.

같은 `SALES_REPORT` 작업을 관측한 뒤 질문을 완료한다. 원천의 대기·실행·실패와 근거 미확증은 별도 관측이며 질문 완료가 매출 확정을 뜻하지 않는다.
원천 작업이 없거나 종류가 다르면 재시도 없이 실패 처리한다. 리포트 포인터나 기간의 불일치는 근거 미확증으로 남는다.
저장소 장애는 엔진 설정의 시도 상한까지 재시도한다. 유효하지 않은 질문 입력은 재시도하지 않는다.
새 매출 리포트를 등록하거나 결과 원문을 복제하지 않는다. 기존 어드민 GET은 원천 상태를 다시 읽고 요청자의 현재 권한을 확인한다.

## 내부 접수와 워커 릴리스 경계

내부 `submitPrepared`는 현재 `REPORT_READ`와 준비된 입력의 요청자를 확인한 뒤 기존 Job 등록 경로에 넘긴다.
현재 인스턴스에 질문 처리기가 등록되지 않았으면 새 접수와 활성 키 재접수, 직접 실행 신호 처리를 `UNKNOWN_JOB_TYPE`으로 거절한다.
해당 호출에서는 작업 행을 만들거나 전이하지 않으며 outbox에도 쓰지 않는다.
같은 요청자·키의 활성 작업은 정규 입력이 같을 때만 기존 ID를 반환하며, 입력이 다르면 ID 없이 충돌을 반환한다.
동시 INSERT가 공용 유니크 키에 걸리면 등록 트랜잭션이 롤백되고 재호출에서 활성 작업을 다시 확인한다.

질문 처리기는 각 시도에서 유효한 저장 작업의 요청자 ID를 읽고, 읽기 트랜잭션이 끝난 뒤 해당 ID의 현재 `REPORT_READ`를 확인한다.
명시적 권한 거부는 재시도 없는 실패이고, 권한 원천을 확인할 수 없으면 원천 리포트를 읽기 전에 기존 Job 상한 안에서 재시도한다.
권한 조회가 끝나면 결과를 반영하기 전에 워커·시도·요청자·임대·취소 상태를 다시 대조한다.

실행 권한 어댑터는 auth-service의 `GET /internal/v1/assistant-sales-question-execution-access/{memberId}`를 호출한다.
서비스 토큰을 사용하는 operations-service 전용 조회이며, auth-service가 현재 활성 운영자와 `AdminPermission.REPORT_READ`를 확인한다.
200 성공 봉투의 `allowed: true`는 실행 허용, `allowed: false`는 명시적 거부다. 리다이렉트를 따르지 않으며, 비정상 응답·전송 오류·시간 초과·열린 auth-service 서킷은 원천 확인 불가로 처리한다.
질문 처리기는 합성 구성에서 명시적으로 등록한다. 공개 접수 POST는 [어드민 질문 접수](#어드민-질문-접수)이고 기본 OFF 플래그 뒤에 있다. 배포 구성의 처리기 등록은 후속이다.
공개 접수 전에는 같은 Kafka 그룹에서 실행 신호를 받는 모든 워커가 이 종류를 처리하는지 확인해야 한다.
공용 Job은 질문을 요청자 전용 종류로 분류해 목록의 행과 전체 건수, 상세·다운로드·취소에 같은 소유 범위를 적용한다.
목록·상세·다운로드는 질문 처리기 등록과 `REPORT_READ`를 요구한다. 취소는 저장 행의 요청자와 기존 `REPORT_MANAGE`를 대조한다.
합성 PostgreSQL은 접수 트랜잭션의 커밋 전 Job/outbox 비가시성, 동시 유니크 충돌 후 분리된 재호출, 정상 접수 실행 신호 1건을 검증한다.
완료 알림 링크, 종료 후 동일 키, 질문 쿼터와 보관 정책은 공개 접수 전 별도 확정이 필요하다.
배포 롤백 중에도 공용 임대 만료 처리는 기존 질문 행을 재예약할 수 있으므로, 이미 대기·실행 중인 질문과 실행 신호의 처리 순서를 함께 정해야 한다.

## 탐지 결과 저장 (P1-2, 미연결)

업무 할 일 탐지(첫 종류 `OVERDUE_FULFILLMENT` — 결제 승인 뒤 오래 출고되지 않은 주문)의 저장 기반이다. **아직 아무 실행 경로도 부르지 않는다** — 스캔 스케줄러 ·
원천 조회 · 알림 발송 연결은 P1-3 이다. 기능 플래그가 없고 기존 동작은 바뀌지 않는다. 운영 DDL 은 [deploy-guide.md](deploy-guide.md) "운영 비서 탐지 결과 테이블".

| 테이블 | 한 행의 뜻 | 핵심 열 |
|--------|------------|---------|
| `operations.assistant_finding` | 종류 · 원천 아이디(`uk_assistant_finding_type_source_id`)마다 한 행 | `status`(OPEN · RESOLVED · EXPIRED), `stage` · `severity`, `alerted_stage`, `observed_count`, `occurred_at`(원천 기준 시각), `first_detected_at` · `last_seen_at` · `resolved_at`, `@Version` |
| `operations.assistant_finding_scan` | 종류마다 한 행 | `last_scan_at`(마지막 반영 관측 시작), `last_complete_scan_at`, `incomplete_reason`, `last_alert_at`, `@Version` |

OPEN 조회(종류 · 상태, 아이디 순)는 `idx_assistant_finding_status_type_id (status, type, id)` 를 탄다. 스캔 행 CHECK 는 완전 스캔(사유 없음)이면
`last_complete_scan_at` 이 null 이 아니고 `last_scan_at` 과 같아야 한다 — null 비교가 UNKNOWN 으로 통과하지 않게 `is not null` 을 따로 건다.

- 저장 경계는 `AssistantFindingStateProcessor` 이고 세 메서드 모두 호출자 트랜잭션에 합류한다(MANDATORY). 먼저 그 종류의 스캔 행을 **NOWAIT 비관 락**으로 잡는다 —
  겹친 스캔은 기다리지 않고 바로 실패(PostgreSQL `55P03`)해 롤백된다. 그 실패 뒤 트랜잭션은 중단 상태라 호출자는 같은 트랜잭션에서 다른 쿼리를 이어 가지 말고
  롤백한 뒤 다음 주기에 다시 한다.
- 첫 스캔(스캔 행 없음)은 결과 행보다 **스캔 행을 먼저 INSERT · flush** 한다. 동시 첫 스캔의 경합이 스캔 PK 하나에 모인다 — 진 쪽은 결과 행을 쓰기 전에
  PK 충돌(`23505`)로 끝나 롤백되고, 결과 행 유니크(`uk_assistant_finding_type_source_id`) 대기 · 교착(`40P01`)이 생기지 않는다(upsert · 재조회 없음).
  이후 스캔은 결과 행을 저장한 뒤 잠근 스캔 행을 갱신한다.
- 스캔 행 갱신은 이 트랜잭션이 잠갔거나(NOWAIT 조회) 쓴(INSERT · UPDATE flush) 행만 받는다 — 같은 트랜잭션에서 `record` 뒤 `markAlerted` 를 불러도 된다.
  잠금 없이 읽은 행이면 `IllegalStateException` 이다. 결과 행 저장은 이미 영속성 컨텍스트에 올라온 행을 다시 읽지 않고, 버전 비교(merge)로 낙관적 락을 건다.
- `record(관측)` — 관측 시작이 로컬 시각보다 미래이거나 마지막 반영보다 늦지 않으면 아무것도 쓰지 않고 거절을 돌려준다. 본 원천은 OPEN 으로 upsert 하고
  (`stage` · `severity` · `occurred_at` · `last_seen_at` · `observed_count` 갱신), 닫혀 있던 원천이 다시 보이면 같은 행을 **새 회차**로 연다(`alerted_stage` · 횟수 초기화).
  보이지 않은 OPEN 중 기준 시각이 조회 창 시작보다 이른 것은 더 관측할 수 없어 `EXPIRED`, **완전 스캔**이면 창 안의 나머지를 `RESOLVED` 로 닫는다.
  잘린 스캔(쪽 수 상한 등, 사유 코드 `[A-Z][A-Z0-9_]{0,31}`)은 보이지 않은 결과를 그대로 둔다. 한 스캔의 원천은 5,000건 이하다.
- 알림 대상은 OPEN 이고 `alerted_stage` 가 null 이거나 지금 `stage` 보다 낮은 결과다 — 같은 단계는 다시 알리지 않고 단계가 오르면 다시 알린다.
  `markAlerted(종류, 대상)` 는 같은 트랜잭션의 `record` 가 돌려준 대상(저장 뒤 버전)에만 `alerted_stage = stage` 를 표시하고 스캔 행에 `last_alert_at` 을 남긴다.
  버전이 다르면 낙관적 락 실패로 상태 반영 · 알림 저장까지 모두 롤백된다.
- `recordSourceFailure(종류, 관측 시작, 사유)` — 원천을 읽지 못한 스캔은 결과 행을 건드리지 않고 스캔 행의 관측 시각 · 사유만 남긴다.
- 시각은 주입한 `Clock` 을 마이크로초로 잘라 쓴다(저장 열 정밀도). `type` 열에는 CHECK 가 없어 종류를 더해도 DDL 이 필요 없다.
  로그에는 종류 · 건수 · 고정 사유만 남기고 원천 아이디(주문 아이디)를 넣지 않는다.
- 알림은 notification 컨텍스트의 수신자별 요약 알림으로 보낸다([anomaly-notifications.md](anomaly-notifications.md) "운영자 권한별 수신자 · 수신자별 요약 알림").
- 닫힌 결과(`RESOLVED` · `EXPIRED`) 보존 정책은 아직 없다 — 행은 원천마다 하나라 다시 보이면 같은 행을 새 회차로 쓰고, 정리 작업은 후속 과제다.
  정리를 더할 때는 그 종류의 스캔 행 잠금(NOWAIT) 아래에서 지운다 — 잠금 없이 지우면 같은 원천을 다시 여는 `record` 와 엇갈린다. 스캔 행 자체는 지우지 않는다.
