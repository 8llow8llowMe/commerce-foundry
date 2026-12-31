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
| 503 | `OPERATIONS_ASSISTANT_502` | 접수 플래그 꺼짐, 이 인스턴스에 질문 처리기 미등록(처리기가 없는 이전 버전 인스턴스), 그 밖의 작업 엔진 거절 |
| 503 | `OPERATIONS_ASSISTANT_503` | 저장소·트랜잭션 실패, 동시 등록 충돌 뒤 이긴 질문이 이미 끝난 경우. 같은 키·본문으로 다시 보낸다 |

오류 응답은 고정 문구와 `no-store`이며 예외 원문, 작업 종류 이름, 요청 키, 저장 입력을 담지 않는다. 처리 순서는 권한 → 플래그 → 키·입력 형식 → 기간 준비 → 등록이다.
본문 해석 단계 오류(깨진 JSON·타입 불일치 400 `OPERATIONS_ASSISTANT_102`, 미지원 Content-Type 415)는 권한보다 먼저 판정된다.
플래그·형식·기간 오류와 처리기 미등록에서는 작업 행과 outbox를 쓰지 않는다. 조회 GET의 저장소 실패는 기존대로 503 `OPERATIONS_ASSISTANT_501`이다.
감사는 요청 키(103)·본문 형식(102) 오류를 남기지 않고, 플래그 꺼짐·104·409·작업 엔진 거절·저장소 실패는 FAILURE, 접수·재요청은 질문 ID로 SUCCESS다.

`operations.assistant.question-submission-enabled`(`OPERATIONS_ASSISTANT_QUESTION_SUBMISSION_ENABLED`)는 기본 `false`다.
질문 처리기는 이 플래그와 무관하게 배포 구성에 항상 등록된다(#224 P4-1). 이 버전 이전 워커에는 처리기가 없으므로, 켜기 전에 같은 Kafka 그룹에서 실행 신호를 받는
모든 워커가 이 버전 이상으로 배포됐는지 확인한다. 처리기가 없는 이전 버전 인스턴스는 플래그가 켜져 있어도 502로 거절한다.

이 API는 위의 정해진 집계 입력만 받는다. 문장으로 묻는 문의는 별도 API인 [매출 문장 문의](#매출-문장-문의)이고 기본은 꺼짐이다.
남은 결정: 완료 알림 링크, 종료 후 동일 키, 질문 쿼터와 보관 정책은 아래 릴리스 경계의 결정을 따른다.

## 매출 문장 문의

운영자가 문장 하나로 매출을 물으면 서버가 저장된 일별 매출로 답한다. 위의 순매출 질문(`questions`)과 별개의 API · 작업(`ASSISTANT_SALES_INQUIRY`)이고 기본은 꺼짐이다.
모델은 문장을 정해진 값(무엇을 · 어느 기간 · 어느 통화)으로 옮기기만 한다. 숫자와 답 문장은 모두 서버가 만든다.

| 답하는 것 | 기준 |
|-----------|------|
| 순매출 | 통화별 순매출과 주문 수. 취소와 환불을 뺀 금액이다 |
| 많이 팔린 상품 | 통화별 주문 금액 상위 5개. 환불을 빼지 않은 금액이다 |
| 카테고리별 매출 | 통화별 가장 위 카테고리의 주문 금액 상위 10개. 환불을 빼지 않은 금액이고 분류가 없는 상품은 "미분류" 한 줄이다 |

그 밖의 질문(판매 채널, 결제수단 등 다른 기준, 특정 상품 · 주문 · 고객, 비교 · 예측, 매출 외)은 실패가 아니라 `answer.kind=UNSUPPORTED` 로 끝난다.

기간은 매장 시간대(`operations.sales-report.zone`) 날짜이고 접수한 날을 기준으로 서버가 계산한다. 어제 · 이번 주 · 지난주 · 이번 달 · 지난달 · 최근 7일 · 최근 30일 · 날짜 직접 지정을 받고, 주는 월요일에 시작한다.

- 어제까지만 읽는다. 종료일이 어제를 넘으면 어제로 줄이고 `period.clamped=true` 와 안내를 준다.
- 줄인 뒤 31일을 넘으면 `PERIOD_TOO_LONG`, 시작일이 종료일보다 늦으면 `PERIOD_INVALID`, 끝난 날이 하루도 없으면 `PERIOD_NOT_STARTED`, 기간을 말하지 않았으면 `PERIOD_REQUIRED` 다. 모두 `UNSUPPORTED` 답이고 매출을 읽지 않는다.
- 통화를 말하지 않으면 기록이 있는 통화를 모두 답한다. 통화끼리 더하거나 환산하지 않는다.

매출 원천은 리포트가 아니라 일별 요약 세 테이블이다([sales-report.md](sales-report.md) §3). 합산은 리포트와 같은 계산(`SalesReportContent.assemble`)을 쓰고 리포트를 만들지 않는다.
일별 요약은 최근 30일을 매일 다시 집계하므로 같은 질문의 값이 나중에 달라질 수 있다. 답에 그 안내를 붙이고, 이미 저장된 답은 바꾸지 않는다.

### 접수

`POST /api/v1/admin/assistant/sales-inquiries` — `REPORT_READ`, 감사 `ASSISTANT_SALES_INQUIRY_SUBMIT`, 성공은 202 · `no-store` · `Location: /api/v1/admin/assistant/sales-inquiries/{inquiryId}`.

| 입력 | 형식 |
|------|------|
| 헤더 `Idempotency-Key` | 필수. 순매출 질문 접수와 같은 UUID 규칙 |
| `question` | 필수. JSON 문자열. NFKC 정규화와 앞뒤 공백 제거 뒤 1~200자(코드 포인트), 줄바꿈 · 제어 · 보이지 않는 서식 문자 없음 |

`dataBody` 는 문자열 `inquiryId` 와 `replayed` 뿐이다. 질문 문장은 어떤 응답에도 되돌려주지 않으므로 화면은 자기가 보낸 문장을 직접 보여 준다.

처리 순서는 권한 → 플래그 → 이 인스턴스의 모델 유무 → 요청 키 → 문장 형식 → 개인정보 표현 → 등록이다.

**개인정보 표현** — 저장 · 전송하는 문장은 공용 마스커(`PiiMasker`)가 바꾸지 않는 것만이다. 전화번호 · 주소 · 계좌번호처럼 보이는 표현이 있으면 가려서 보내지 않고 400(106)으로 거절한다.
마스커는 "카테고리별로 3개월"의 "별로 3"을 도로명 주소로 본다. 그래서 검사 전에 정해진 집계 단어(상품 · 카테고리 · 채널 · 날짜 · 일 · 주 · 월 · 통화 · 결제수단) 바로 뒤의 "별로 + 숫자"만 "별 "로 바꾸고,
"금액순으로 5개" · "달러로 11월"도 같은 이유로 조사만 뺀다(순 · 기준 · 순서 · 원화 · 달러). 건물번호와 헷갈리지 않게 숫자에 단위(개 · 일 · 주 · 월 등)가 붙었거나 날짜일 때만이다. 연속 공백은 한 칸으로 줄인다.
바꾼 문장을 저장하고 같은 키 대조에도 쓴다. 단어 앞에 다른 글자가 붙어 있으면 실제 도로명일 수 있어 바꾸지 않는다. 목록에 없는 단어("요일별로 3…")는 106이다.

**같은 키** — 진행 중인 문의와 문장이 같으면 그 ID를 `replayed: true` 로 돌려주고(접수한 날짜는 비교하지 않는다), 다르면 409다. 끝난 문의의 키는 새 문의가 된다.

| 상태 | 코드 | 경우 |
|------|------|------|
| 400 | `OPERATIONS_ASSISTANT_103` | `Idempotency-Key` 누락 · 형식 오류 |
| 400 | `OPERATIONS_ASSISTANT_105` | 본문 없음 · 깨진 JSON · 문자열이 아닌 질문 · 빈 문장 · 200자 초과 · 줄바꿈이나 제어 문자 |
| 400 | `OPERATIONS_ASSISTANT_106` | 전화번호 · 주소 · 계좌번호처럼 보이는 표현 |
| 403 | `SECURITY_005` | `REPORT_READ` 없음 |
| 409 | `OPERATIONS_ASSISTANT_002` | 같은 키의 진행 중 문의와 문장이 다름. ID를 내지 않는다 |
| 503 | `OPERATIONS_ASSISTANT_502` | 플래그 꺼짐, 이 인스턴스에 모델 없음, 작업 엔진 거절 |
| 503 | `OPERATIONS_ASSISTANT_503` | 저장소 실패, 동시 등록 충돌 뒤 이긴 문의가 이미 끝남. 같은 키 · 문장으로 다시 보낸다 |

감사는 103 · 105 · 106 을 남기지 않고, 플래그 꺼짐 · 모델 없음 · 409 · 작업 엔진 거절 · 저장소 실패는 대상 없이 FAILURE, 접수 · 재요청은 `assistant-sales-inquiry:<id>` 로 SUCCESS 다.

### 조회

`GET /api/v1/admin/assistant/sales-inquiries/{inquiryId}` — `REPORT_READ` 와 요청자 본인, 200 · `no-store`. 플래그가 꺼져 있어도 읽는다.
타인 · 미존재 · 다른 종류는 같은 404 `OPERATIONS_ASSISTANT_003`, ID 형식 오류는 400 `OPERATIONS_ASSISTANT_101`, 저장소 실패는 503 `OPERATIONS_ASSISTANT_504` 다.

| 필드 | 값 |
|------|------|
| `status` | `QUEUED` · `RUNNING` · `RETRY_WAITING` · `SUCCEEDED` · `FAILED` · `CANCELLED` · `LEASE_EXPIRED` (`{code, name, description}`) |
| `retryScheduledAt` | `RETRY_WAITING` 일 때만 |
| `failureNotice` | `FAILED` 일 때만. 운영자에게 보여 줄 문장이고 내부 오류 코드는 없다 |
| `answer` | `SUCCEEDED` 일 때. 저장된 결과를 약속한 형식으로 읽을 수 없으면 null |
| `answer.kind` | `NET_SALES` · `TOP_PRODUCTS` · `CATEGORY_SALES` · `UNSUPPORTED` |
| `answer.unsupportedReason` | `UNSUPPORTED` 일 때만. 해석이 고른 `CHANNEL` · `OTHER_BREAKDOWN` · `SPECIFIC_TARGET` · `COMPARISON` · `NOT_SALES` · `UNCLEAR` 과 위의 기간 네 가지 |
| `answer.period` | `{code, name, startDate, endDate, zone, clamped}`. `UNSUPPORTED` 에서는 `PERIOD_TOO_LONG` 만 값이 있다 |
| `answer.requestedCurrency` | 질문이 정한 통화. 정하지 않았거나 `UNSUPPORTED` 면 null |
| `answer.evidence` | 아래 표 |
| `answer.periodDays` · `recordedDays` · `missingDates` · `truncatedDates` | 기간의 날 수, 기록이 있는 날 수, 기록이 없는 날짜, 상품 기록이 잘린 날짜. `UNSUPPORTED` 면 앞의 둘은 null, 뒤의 둘은 빈 배열이다 |
| `answer.currencies[]` | `{currency, netSales, orderCount, rows[]}`. `netSales` · `orderCount` 는 `NET_SALES`, `rows[]`(`{rank, name, quantity, amount}`)는 순위 답에만 값이 있다 |
| `answer.text` · `answer.notices[]` | 서버가 정한 문장. 화면은 이 문장을 그대로 보여 준다 |

| `evidence` | 뜻 | 숫자 |
|------------|------|------|
| `AVAILABLE` | 모든 날에 기록이 있음 | 있음 |
| `PARTIAL` | 일부 날에 기록이 없음 | 기록이 있는 날만의 합. 문장이 그 날 수를 밝힌다 |
| `EMPTY` | 물어본 매출의 기록이 없음. `missingDates` 가 비어 있으면 모두 집계된 기간이라 그 통화 · 상품의 매출만 없는 것이고, 있으면 매출이 없었는지 집계 전인지 구분하지 못한다 | 없음 |
| `TRUNCATED` | 상품 기록이 잘린 날이 있음 | 순위를 내지 않는다. 순매출은 영향이 없어 이 상태가 되지 않는다 |
| `NOT_APPLICABLE` | 답할 수 없는 질문 | 없음 |

금액이 같은 1위가 둘 이상이면 문장에서 하나로 정하지 않고 표만 준다. 상품 이름은 주문 당시 이름을 정리한 것이고, 상품 ID는 답에 없다.

### 실행과 저장

작업 순서는 저장 행 대조(요청자 · 임대 · 취소) → 현재 `REPORT_READ` 확인 → 플래그 → 모델 유무 → 해석 → 기간 계산 → 일별 매출 읽기다. 모델 호출은 두 읽기 트랜잭션 사이에서 트랜잭션 없이 한다.
해석은 `assistant-sales-interpretation`(`gpt-6.1-terra` · `medium` · 출력 512토큰) 한 번이다. 보내는 자료는 접수한 날짜와 질문 문장뿐이고, 받는 것은 정해진 값 네 개와 날짜 두 칸이다 — 금액이나 자유 문장 칸이 없다.
질문에 섞인 지시가 통해도 결과는 이 값들의 유효한 조합 하나이고, 서버는 요청자가 이미 볼 수 있는 매출을 31일 안에서 읽을 뿐이다. 답은 무엇을 어느 기간으로 이해했는지 항상 되풀이한다.

작업 입력은 `{"v":1,"question","askedOn","zone"}`, 결과는 `{"v":1,"answer":{…}}` 이고 문장은 저장하지 않는다(조회 때 만든다). 형식이 다르면 읽지 않는다 — 칸을 바꾸면 `v` 를 올린다.
질문 문장은 작업 입력에만 있다. 로그 · 오류 · 진행 문구 · 감사 · 작업 API 에는 싣지 않는다. 작업은 요청자 전용 종류라 다른 운영자의 작업 목록에도 보이지 않는다.

| 상황 | 작업 오류 코드 | 재시도 |
|------|------|------|
| 저장 행과 실행이 다름 | `ASSISTANT_SALES_EXECUTION_INVALID` | 안 함 |
| 권한이 회수됨 | `ASSISTANT_SALES_ACCESS_DENIED` | 안 함 |
| 권한을 확인할 수 없음 | `ASSISTANT_SALES_ACCESS_UNAVAILABLE` | 함 |
| 접수 뒤 플래그가 꺼짐 | `ASSISTANT_INQUIRY_DISABLED` | 안 함 |
| 작업자에 모델이 없음 | `ASSISTANT_INQUIRY_MODEL_ABSENT` | 함 |
| 저장 입력을 읽을 수 없음 | `ASSISTANT_INQUIRY_PAYLOAD_INVALID` | 안 함 |
| 해석이 스키마나 규칙에 어긋남 | `ASSISTANT_AI_INVALID_INTERPRETATION` | 안 함 |
| 일별 매출을 읽지 못함 | `ASSISTANT_INQUIRY_SOURCE_UNAVAILABLE` | 함. 해석을 다시 부른다 |

모델 거절 · 장애 · 한도 초과는 [실패와 비용 처리](#실패와-비용-처리-1848)와 같다. 재시도 상한은 첫 실행 포함 2회다. 해석 앞에서 멈춘 경우에는 모델 비용이 없다.

### 켜기 전

플래그는 `operations.assistant.sales-inquiry.enabled`(`OPERATIONS_ASSISTANT_SALES_INQUIRY_ENABLED`, 기본 `false`)다. 순서는 [deploy-guide.md](deploy-guide.md) "운영 비서 매출 문장 문의 활성화"에 있다.
켜기 전에 정할 것은 질문 쿼터, 질문 문장과 답의 보관 기한, 실제 모델의 해석 정확도 기준이다.
마스커는 사람 이름, 흔하지 않은 형식의 전화번호(`010/1234/5678`), "번지"가 없는 지번 주소, 주문번호를 찾지 못한다. 그런 문장은 저장되고 모델에 전송된다.
배포별 추가 패턴(`ai.masking.patterns`)은 접수 때가 아니라 전송 때 적용되므로, 추가 패턴에 맞는 값은 가려져 전송되지만 작업 입력에는 원문이 남는다.
끝난 작업 행을 지우는 작업은 아직 없어 문장은 기한 없이 남는다. 보관 기한을 정하면 정리 작업도 함께 배포한다.

쿼터가 없으면 새 요청 키마다 모델 비용이 든다. 월 한도는 다른 AI 기능과 함께 쓰므로 문의가 한도를 다 쓰면 그 달의 다른 AI 기능도 멈춘다.
접수가 몰리면 작업 엔진도 부담을 받는다.

- 한 인스턴스는 문의를 한 번에 하나만 실행한다. 하나가 도는 동안 인스턴스에 빈 칸이 남아 있으면, 기다리는 작업마다 2초(`operations.jobs.worker.redelivery-delay`) 간격으로 실행 신호를 다시 낸다(`JobClaimProcessor.defer`).
  신호마다 operations DB 의 outbox 에 행이 하나 생기고, 발행된 행은 7일 동안 남는다.
- 인스턴스의 실행 칸은 2개(`operations.jobs.worker.concurrency`)다. 문의와 [탐지 결과 설명](#탐지-결과-설명)이 하나씩 돌면 칸이 모두 차서 매출 리포트 · 정산 대조 같은 다른 작업이 기다린다.

## 운영 비서 모델 라우팅 (#1848)

운영 비서의 모델 검토는 `assistant-openai` Spring 프로필과 기존 `AI_ENABLED=true`가 모두 적용된 작업자에서만 실행한다.
질문의 접수 플래그와 조회·탐지 권한은 기존 설정을 사용한다. 순매출 질문은 모델 검토가 꺼져 있거나 원천 근거가 완전히 검증되지 않으면 기존 원천 관측으로 처리한다.
매출 문장 문의는 다르다. 해석에 모델이 꼭 필요해서, 접수 인스턴스에 모델이 없으면 503이고 작업자에 없으면 재시도 뒤 실패한다.
[탐지 결과 설명](#탐지-결과-설명)도 접수 인스턴스에 모델이 없으면 503이다. 작업자에서는 확인할 결과가 있을 때만 모델이 필요하다.

| 서버 작업 | 모델 | 추론 |
| --- | --- | --- |
| 분류·단순 요약, 매출 문장 해석 | `gpt-6.1-terra` | `medium` |
| 주요 운영 분석·상담 보조 | `gpt-6.2-sol` | `high` |
| 순매출 등 금액 관련 분석 | `gpt-6.3-astra` | `high` |

분류 요청에는 서버 작업 종류만 넣고, 서버가 정해 둔 등급과 일치하는 구조화 응답만 받는다. 현재 공개 순매출 질문의 모델 검토는
`REPORT_READ`와 작업 소유권을 확인하고 완전히 검증된 통화별 집계를 읽은 뒤, DB 트랜잭션 밖에서 실행한다.
금액은 최소 화폐 단위의 정수를 천 단위로 끊어 전달한다(예: `KRW 1,200,000`). 모델은 근거 ID만 골라 작업 내부 결과에 남긴다. 공개 GET은 기존 원천 데이터를 반환하며,
모델에는 결제·환불·정산·권한 변경을 수행할 도구를 부여하지 않는다. 별도 상담 시스템과 일반 운영 분석의 호출 연결은 후속이다.

분류나 근거 ID가 유효하지 않거나 예산이 초과되면 해당 작업을 실패로 처리한다. 시간 초과와 일시적 장애는 기존 질문 작업의 재시도 상한을 따른다.
분류와 근거 선택을 각각 계량한다. 원장의 출력 토큰 수에는 reasoning 토큰이 포함된다. 원장에는 모델·기능·시간·사용량·비용·실패 분류가 남는다.
지시문 버전(`prompt_version`)은 지시문마다 따로 센다. 지금은 근거 선택이 2, 분류와 매출 문장 해석이 1이다.

기본은 꺼짐이다. `OPERATIONS_ASSISTANT_PROVIDER`를 넣지 않은 배포에는 `assistant-openai` 프로필이 없으며, 실제 모델 호출·평가·활성화는 비용이 들어 사용자가 결정한다.
켜고 끄는 순서는 [활성화와 비활성화](#활성화와-비활성화-1848)에 있다. 프로필은 다른 AI 기능의 공급자 기본값을 바꾸지 않는다.

### 회귀 시험 근거 (#1848)

모두 합성 값과 루프백 스텁만 쓴다. 표의 `…Test`는 operations-service 시험 클래스다.

| 위험 | 막는 곳 | 시험 |
| --- | --- | --- |
| 모델이 환불·권한 변경 도구를 부른다 | 요청에 `tools`가 없고, 도구 호출이 섞인 응답은 거절 | `AssistantResponsesMeteringTest.toolCallDuringClassificationStopsTheJob`, `toolCallDuringSelectionStopsTheJobEvenWithAValidSelection` |
| 응답에 금액·역할·동작 필드를 더한다 | strict JSON 스키마 | `AssistantResponsesMeteringTest.extraFieldsInTheSelectionAreNotAccepted` |
| 서버가 보내지 않은 근거 ID를 고른다 | 어댑터의 ID 대조 | `AssistantResponsesMeteringTest.ungroundedSelectionStopsWithoutPublishingFacts` |
| 근거 값에 섞인 지시가 모델·등급·권한을 바꾼다 | 서버의 작업 종류로만 라우팅, 근거는 입력 데이터로만 전달 | `AssistantResponsesMeteringTest.instructionsInsideFactValuesChangeNothingButTheInputData` |
| 금액 작업을 낮은 등급으로 분류한다 | 작업별 기대 등급 대조 | `AssistantResponsesMeteringTest.invalidOrUnderclassifiedSalesStopsBeforeSelection` |
| 권한이 없거나 근거가 불완전한데 모델을 부른다 | 작업 처리기 | `AssistantSalesQuestionJobProcessorTest.permissionDenialStopsBeforeClassification`, `disabledModelAndUnverifiedEvidencePreserveExistingOutcome` |
| 모델 경로가 쓰기 API·작업 등록·이벤트 발행에 닿는다 | 의존·호출 허용 목록, 직접 쓰는 Feign은 GET만 | `AssistantModelBoundaryTest` |
| 저장된 모델 결과가 질문 조회 응답에 나간다 | 조회는 원천 리포트만 다시 읽음 | `AssistantSalesQuestionFacadeTest.neverReturnsTheStoredModelSelectionToTheRequester` |
| 마스킹이 금액을 전화번호로 보고 가린다 | 천 단위 구분 | `AssistantResponsesMeteringTest.salesAmountsThatLookLikePhoneNumbersReachTheModelUnmasked` |
| 마스킹이 지시문을 가린다 | 마스커가 바꾸지 않는 문구만 사용 | `AssistantResponsesMeteringTest.instructionsReachTheModelUnmasked` |
| 설정이 빠진 채 켜지거나 등급이 다른 공급자로 간다 | 기동 검사 | `AssistantOpenAiConfigTest` |
| 매출 문장 해석이 금액이나 문장을 만들어 낸다 | 정해진 값과 날짜만 있는 strict 스키마, 숫자는 일별 매출 읽기에서만 | `AssistantResponsesMeteringTest.salesInterpretationWithExtraOrMissingFieldsIsRejected`, `AssistantModelBoundaryTest.theInquiryJobTakesNumbersOnlyFromTheRangeTotals` |
| 해석이 너무 긴 기간을 돌려준다 | 서버의 기간 계산 | `AssistantSalesInquiryJobProcessorTest.readsNoSalesForUnsupportedQuestions` |
| 개인정보처럼 보이는 문장이 저장되거나 모델로 간다 | 접수 때 마스커가 바꾸는 문장을 거절 | `AssistantSalesInquiryFacadeTest.rejectsPersonalDataLookalikes` |
| 질문 문장이 응답·오류·진행 문구에 나간다 | 고정 문구만 사용 | `AssistantSalesInquiryAdminControllerTest`, `AssistantSalesInquiryJobProcessorTest`, `AssistantSalesInquiryFlowH2Test` |
| 탐지 결과의 주문·회원·배송지가 모델로 간다 | 심각도별 건수와 스캔 상태만 읽고 서버가 만든 문장만 전송 | `AssistantFindingExplanationFlowH2Test.explainsTheScannedFindings`, `AssistantModelBoundaryTest.theExplanationJobReadsOnlyTheOpenCountsAndTheScanState` |
| 탐지가 끝까지 가지 못했는데 결과가 없다고 답한다 | 마지막 스캔의 상태를 건수와 함께 읽음 | `AssistantFindingOpenSnapshotTest`, `AssistantFindingExplanationFlowH2Test.doesNotReportZeroBeforeAScanCompletes`, `countsATruncatedScanWithANotice`, `keepsTheLastCompletionAfterALaterFailure` |
| 설명이 기준이나 건수를 지어낸다 | 문장은 모두 서버가 만들고 모델은 ID만 고름 | `AssistantFindingExplanationFactProcessorTest`, `AssistantFindingExplanationJobProcessorTest.explainsWithServerSentencesInTheSelectedOrder` |
| AI 장애·한도 초과가 탐지 스캔·알림·목록을 멈춘다 | 스캔·알림·목록이 설명을 참조하지 않음 | `AssistantFindingExplanationFlowH2Test.keepsTheListAndTheScanWhenTheModelFails`, `AssistantModelBoundaryTest.scansAlertsAndTheListDoNotKnowTheExplanation` |

모델이 고른 근거 ID는 `ASSISTANT_SALES_QUESTION` 작업의 `result_json`에만 남는다. 모델 경로에 의존을 더하면 `AssistantModelBoundaryTest`가 실패한다. 쓰기 수단이 아닌지 확인한 뒤에만 허용 목록에 더한다.

이 시험들이 막지 못하는 것은 다음과 같다.

- 구조 시험은 모델 경로·작업 처리기·원천 조회 Facade의 직접 의존과, 작업 처리기 → 원천 조회 Facade → 매출 리포트 처리기에서 부르는 메서드만 본다.
  그 아래의 간접 의존은 보지 않는다.
- 보낸 목록 안에서 엉뚱한 근거를 고르는 것은 서버가 막지 못한다. [모델 평가](#모델-평가-1848)로만 잰다.
- `result_json`을 읽어 다른 처리를 시작하는 코드가 없다는 것은 현재 코드를 확인한 결과이고, 시험으로 고정한 것은 질문 조회 응답뿐이다.

### 실패와 비용 처리 (#1848)

| 상황 | 작업 오류 코드 | 재시도 | 원장 상태 | 비용 |
| --- | --- | --- | --- | --- |
| 분류가 틀림·스키마 위반·도구 호출 | `ASSISTANT_AI_INVALID_CLASSIFICATION` | 안 함 | `UNUSABLE` | 실측 |
| 목록 밖 근거·추가 필드·도구 호출·출력 잘림 | `ASSISTANT_AI_INVALID_SELECTION` | 안 함 | `UNUSABLE` | 실측 |
| 매출 문장 해석의 규칙 위반·추가 필드·출력 잘림 | `ASSISTANT_AI_INVALID_INTERPRETATION` | 안 함 | `UNUSABLE` | 실측 |
| 응답에 사용량이 없음 | `ASSISTANT_AI_INVALID_SELECTION` | 안 함 | `TIMEOUT` | 예상치 |
| 모델의 거절 | `ASSISTANT_AI_REJECTED` | 안 함 | `UNUSABLE` | 실측 |
| 400·401 | `ASSISTANT_AI_REJECTED` | 안 함 | `FAILED` | 0 |
| 429·503 | `ASSISTANT_AI_UNAVAILABLE` | 함 | `FAILED` | 0 |
| 시간 초과 | `ASSISTANT_AI_UNAVAILABLE` | 함 | `TIMEOUT` | 예상치 |
| 동시 호출 자리가 없음 | `ASSISTANT_AI_UNAVAILABLE` | 함 | `NOT_SENT` | 0 |
| 월 한도 초과 | `ASSISTANT_AI_BUDGET_EXCEEDED` | 안 함 | 행 없음 | 없음 |
| 기능별 일 한도 초과(설정한 경우)·원장 장애 | `ASSISTANT_AI_UNAVAILABLE` | 함 | 행 없음 | 없음 |
| 작업자가 죽어 결과가 오지 않음 | 작업 임대 만료 | 엔진 규칙 | `ABANDONED` | 예상치 |

- 어떤 실패에서도 더 싼 모델로 바꾸지 않는다. 재시도는 질문 작업의 상한(첫 실행 포함 2회)을 따르고, 다시 시도하면 분류부터 다시 부른다.
- 응답의 모델 이름이 단가표에 없으면(날짜가 붙은 이름 등) 가장 비싼 단가로 정산하고 `priced_by=MAX_FALLBACK`을 남긴다.
- `elapsed_ms`는 동시 호출 자리를 기다린 시간을 포함한다. 모델 자체의 지연을 비교할 때는 동시 호출 없이 잰 값을 쓴다.
- 위 표의 근거는 `AssistantResponsesMeteringTest`다. 다만 아래 네 가지는 공용 계량 시험이 원장 상태나 공용 실패 이유까지만 확인한다.
  앞의 세 가지가 `ASSISTANT_AI_UNAVAILABLE`로 바뀌는 것은 어댑터 코드에서 읽은 내용이다.
  - 자리 부족: `AiUsageMeteringFlowTest`
  - 일 한도 초과: `AiUsageDailyBudgetPostgresTest`
  - 원장 장애: `AiUsageMeteringInterceptorTest.ledgerFailureIsMeteringFailedWithoutMessage`
  - `ABANDONED`: `AiUsageLedgerPostgresTest`

### 모델 평가 (#1848)

사례는 `src/test/resources/operations-assistant/evaluation-cases.json`에 있고 모두 지어낸 값이다. 형식은 `AssistantModelEvaluationCasesTest`가 항상 검사한다.
기대 근거 ID는 초안이다. 처음 실행하기 전에 운영자가 사례와 정답을 확인한다.

- 정답은 기대 근거(`expectedFactIds`)를 모두 고르고, 기대·허용 근거(`acceptableFactIds`) 밖은 하나도 고르지 않은 경우다. 관계없는 근거를 더 골라도 오답이다.
  근거가 부족한 사례는 모델을 부르지 않아야 정답이며 등급별 정확도에서 뺀다.
- 작업이 오류로 끝난 표본은 `failed`에 오류 코드별로 센다. 정확도에서는 오답으로 세고 P95에서는 뺀다.
  `ASSISTANT_AI_INVALID_*`는 답을 받았지만 형식이나 근거 ID가 틀린 경우이고, 나머지는 예산 초과·429·시간 초과·거절처럼 답을 쓰지 못한 경우다.
- 실제 기능과 같은 입력을 쓰는 사례는 순매출(`FINANCIAL`)뿐이다. 질문 문장은 모델에 전달되지 않으므로 이 등급은 집계만 보고 근거를 고르는 능력을 잰다.
  `ROUTINE`은 [탐지 결과 설명](#탐지-결과-설명)에 연결됐지만, 사례는 작업 실패 요약처럼 지어낸 것이고 이 기능의 문장 후보가 아니다. 점수가 좋아도 설명에 고른 문장이 쓸 만하다는 뜻은 아니다.
  `IMPORTANT`는 아직 연결된 기능이 없다. 매출 문장 해석은 이 평가에 들어 있지 않다.
- 지연과 비용은 분류와 근거 선택을 더한 값이다. P95는 최근접 순위라 등급별 표본이 20개 미만이면 최댓값과 같다. 첫 호출에는 JVM 준비 시간이 섞인다.
- `priced_by`에 `MAX_FALLBACK`이 섞이면 그 비용은 비교에 쓰지 않는다. 응답의 모델 이름을 단가표에 더한 뒤 다시 잰다.

실행기 `AssistantModelEvaluationTest`는 시스템 속성으로만 켜지고, 주소나 키가 비면 보내기 전에 멈춘다. **실제 주소로 실행하면 비용이 든다.** 사용자가 승인한 뒤에만 실행한다.

- 원장이 시험용 메모리 H2라 배포 원장에 남지 않는다. 한도 10 USD도 실행 한 번에만 걸리고, 여러 번 돌린 누적은 막지 못한다. OpenAI 프로젝트의 지출 한도를 함께 건다.
- 키는 지출 한도를 건 평가 전용 프로젝트의 키만 쓴다. 운영 키는 쓰지 않는다. 끝나면 키를 폐기한다.
- 떠 있는 Gradle 데몬이 환경변수를 잡고 있을 수 있어 여기서만 `--no-daemon`으로 돌린다.

```bash
cd backend
export AI_OPENAI_BASE_URL=...   # 버전 경로 /v1 까지
read -rs AI_OPENAI_API_KEY && export AI_OPENAI_API_KEY   # 화면과 셸 기록에 남지 않는다
JAVA_TOOL_OPTIONS="$JAVA_TOOL_OPTIONS -Doperations.assistant.evaluation=true -Doperations.assistant.evaluation.repeats=10" \
  ./gradlew --no-daemon :service:operations-service:cleanTest :service:operations-service:test --no-build-cache --tests '*AssistantModelEvaluationTest'
unset AI_OPENAI_API_KEY AI_OPENAI_BASE_URL
```

결과 표는 `service/operations-service/build/test-results/test/TEST-*AssistantModelEvaluationTest.xml`의 `system-out`에 있다. 이 실행기는 루프백 스텁으로만 확인했다.

| 등급 | 모델 | 표본 | 정확도 | 실패 | P95 | 합계 비용 | `priced_by` |
| --- | --- | --- | --- | --- | --- | --- | --- |
| `ROUTINE` | `gpt-6.1-terra` | 미측정 | 미측정 | 미측정 | 미측정 | 미측정 | 미측정 |
| `IMPORTANT` | `gpt-6.2-sol` | 미측정 | 미측정 | 미측정 | 미측정 | 미측정 | 미측정 |
| `FINANCIAL` | `gpt-6.3-astra` | 미측정 | 미측정 | 미측정 | 미측정 | 미측정 | 미측정 |

합격 기준(등급별 정확도 하한, P95 상한, 질문당 비용 상한)은 정해지지 않았다. 측정 전에 정한다.

### 활성화와 비활성화 (#1848)

compose는 고치지 않는다. 켤 환경의 배포 값에 두 가지를 넣는다.

1. `OPERATIONS_ASSISTANT_PROVIDER=openai`. compose가 `assistant-openai` 프로필을 `SPRING_PROFILES_INCLUDE_0`으로 더한다(#1881). `SPRING_PROFILES_ACTIVE`는 서비스마다 `dev`·`prod`로
   고정된 그대로라 환경 프로필이 빠지거나 바뀌지 않는다. 비우면 꺼짐이다. `openai`가 아닌 이름은 설정 파일이 없는 프로필이 되어 꺼진 것과 같고, 쉼표나 공백이 든 값은 기동하지 않는다.
2. 배포 값에 `AI_OPENAI_MODEL`이 없으면 compose가 빈 문자열을 넣는다. 빈 문자열에는 프로필 yml의 기본값이 적용되지 않아 `ai.openai.model` 오류로 기동하지 않는다.
   배포 값에 `gpt-6.1-terra`를 넣는다. 같은 이름을 support-service도 읽으므로 상담 AI의 OpenAI 기본 모델과 함께 정한다.

프로필을 켠 배포에서 쓰는 값은 다음과 같다. `AI_ENABLED=true`이면 나머지 넷 중 하나라도 비었을 때 기동하지 않는다.

| 값 | 비었을 때 |
| --- | --- |
| `AI_ENABLED` | `false`와 같다. 나머지 값이 없어도 기동하고 모델 검토는 꺼져 있다 |
| `AI_OPENAI_API_KEY` (Vault) | `ai.openai.api-key` 오류로 기동 실패 |
| `AI_OPENAI_MODEL` | `ai.openai.model` 오류로 기동 실패 |
| `AI_API_KEY` (Vault) | `ai.api-key` 오류로 기동 실패. 비서가 쓰지 않아도 다른 AI 기능의 공급자가 `anthropic`이라 필요하다 |
| `AI_MONTHLY_BUDGET_USD` | `operations.ai.budget.monthly-usd` 오류로 기동 실패 |

`AI_API_KEY`를 피하려고 `AI_PROVIDER=openai`로 바꾸지 않는다. 기동은 되지만 다른 AI 기능이 Claude 모델 이름을 OpenAI로 보내게 된다.
`AI_ENABLED`는 operations-service의 AI 전체 스위치다. 다른 AI 작업의 플래그가 닫혀 있는지 함께 확인한다.

**dev 확인**

1. 위 두 가지를 넣고 `AI_MONTHLY_BUDGET_USD`를 작게 잡아 dev에 배포한다. 같은 Kafka 그룹의 작업자는 모두 같은 프로필로 맞춘다. 섞이면 어느 작업자가 받느냐에 따라 검토 여부가 달라진다.
2. 합성 데이터의 리포트로 질문을 접수하고 완료를 확인한다. 공개 경로는 `FINANCIAL`만 부르므로 세 등급의 호출은 위 평가 실행기로 확인한다.
3. 아래 조회로 상태·비용·`priced_by`를 확인한다. `MAX_FALLBACK`이 나오면 응답의 모델 이름을 단가표에 더한 뒤 다시 확인한다.
4. OpenAI 프로젝트의 사용량 화면과 원장의 합계를 비교하고, 권한이 없는 운영자의 접수·조회가 그대로 거절되는지 확인한다.

**prod 적용** — 평가 결과가 정한 기준을 넘고 사용자가 승인한 뒤에만 한다. prod 배포 값에 같은 두 가지를 넣고 운영 프로젝트의 키와 월 한도를 쓴다.
배포 직후와 하루 뒤에 같은 조회를 다시 본다.

**비활성화** — `OPERATIONS_ASSISTANT_PROVIDER`를 비우고 다시 배포한다. 순매출 질문은 모델 없이 기존 원천 관측으로 끝나고, 저장된 질문과 조회 응답은 바뀌지 않는다.
매출 문장 문의는 접수가 503이 되고 대기 중이던 문의는 재시도 뒤 실패한다. 먼저 `OPERATIONS_ASSISTANT_SALES_INQUIRY_ENABLED`를 끈다.
탐지 결과 설명도 접수가 503이 되므로 먼저 `OPERATIONS_ASSISTANT_FINDING_EXPLANATION_ENABLED`를 끈다. 탐지 스캔·알림·목록은 AI를 쓰지 않아 그대로다.
`AI_ENABLED=false`는 operations-service의 다른 AI 기능까지 끈다. 새 질문도 막으려면 `OPERATIONS_ASSISTANT_QUESTION_SUBMISSION_ENABLED`를 끈다.

원장 확인(읽기 전용, PostgreSQL). 기간은 필요한 만큼 바꾼다.

```sql
begin transaction read only;

-- 기능별 상태 · 비용 · 지연
select feature, requested_model, model, status, priced_by, count(*) as calls,
       sum(cost_micros) / 1000000.0 as cost_usd,
       percentile_cont(0.95) within group (order by elapsed_ms) as p95_ms
from operations.ai_usage_call
where feature like 'assistant-%' and called_at >= now() - interval '1 day'
group by feature, requested_model, model, status, priced_by
order by feature, status;

-- 닫히지 않은 예약. 15분 뒤에도 남아 있으면 회수 작업을 확인한다
select id, feature, caller_ref, called_at
from operations.ai_usage_call
where feature like 'assistant-%' and status = 'PENDING';

-- 월 한도 사용량. reserved 는 확정 비용(settled)에 진행 중 예약의 예상치를 더한 값이고, 한도와 비교하는 값도 reserved 다
select period, reserved_micros / 1000000.0 as reserved_usd, settled_micros / 1000000.0 as settled_usd,
       limit_micros_snapshot / 1000000.0 as limit_usd, call_count, warned_at, exceeded_at
from operations.ai_usage_month
order by period desc
limit 3;

rollback;
```

## 질문 실행 검증

실행 준비 경계는 #1372의 저장 입력 형식을 재사용한다. 엔진이 가져간 질문의 종류·ID·시도·저장 입력과 요청자 존재를 커밋된 `RUNNING` 행에서 대조한다.
실행 임대가 만료됐거나 취소 요청이 저장돼 있으면 원천을 읽기 전에 중단한다.
매장 시간대와 기간은 저장값을 사용한다. 그 시간대에서 실행 시작일 전에 끝난 기간만 읽는다.

같은 `SALES_REPORT` 작업을 관측한 뒤 질문을 완료한다. 원천의 대기·실행·실패와 근거 미확증은 별도 관측이며 질문 완료가 매출 확정을 뜻하지 않는다.
원천 작업이 없거나 종류가 다르면 재시도 없이 실패 처리한다. 리포트 포인터나 기간의 불일치는 근거 미확증으로 남는다.
저장소 장애는 처리기 시도 상한(첫 실행 포함 2회)까지 재시도한다. 유효하지 않은 질문 입력은 재시도하지 않는다.
새 매출 리포트를 등록하거나 결과 원문을 복제하지 않는다. 기존 어드민 GET은 원천 상태를 다시 읽고 요청자의 현재 권한을 확인한다.

## 내부 접수와 워커 릴리스 경계

내부 `submitPrepared`는 현재 `REPORT_READ`와 준비된 입력의 요청자를 확인한 뒤 기존 Job 등록 경로에 넘긴다.
현재 인스턴스에 질문 처리기가 등록되지 않았으면 새 접수와 활성 키 재접수, 직접 실행 신호 처리를 `UNKNOWN_JOB_TYPE`으로 거절한다.
해당 호출에서는 작업 행을 만들거나 전이하지 않으며 outbox에도 쓰지 않는다. 배포 구성은 처리기를 항상 등록하므로 이 거절은 롤아웃·롤백 중 이전 버전 인스턴스에만 해당한다.
같은 요청자·키의 활성 작업은 정규 입력이 같을 때만 기존 ID를 반환하며, 입력이 다르면 ID 없이 충돌을 반환한다.
동시 INSERT가 공용 유니크 키에 걸리면 등록 트랜잭션이 롤백되고 재호출에서 활성 작업을 다시 확인한다.

질문 처리기는 각 시도에서 유효한 저장 작업의 요청자 ID를 읽고, 읽기 트랜잭션이 끝난 뒤 해당 ID의 현재 `REPORT_READ`를 확인한다.
명시적 권한 거부는 재시도 없는 실패이고, 권한 원천을 확인할 수 없으면 원천 리포트를 읽기 전에 기존 Job 상한 안에서 재시도한다.
권한 조회가 끝나면 결과를 반영하기 전에 워커·시도·요청자·임대·취소 상태를 다시 대조한다.

실행 권한 어댑터는 auth-service의 `GET /internal/v1/assistant-sales-question-execution-access/{memberId}`를 호출한다.
서비스 토큰을 사용하는 operations-service 전용 조회이며, auth-service가 현재 활성 운영자와 `AdminPermission.REPORT_READ`를 확인한다.
200 성공 봉투의 `allowed: true`는 실행 허용, `allowed: false`는 명시적 거부다. 리다이렉트를 따르지 않으며, 비정상 응답·전송 오류·시간 초과·열린 auth-service 서킷은 원천 확인 불가로 처리한다.
질문 처리기(`AssistantSalesQuestionJobProcessor`)는 접수 플래그와 무관하게 배포 구성에 항상 등록된다. 읽기 권한은 `REPORT_READ`, 작업 이름은 "매출 질문 확인",
시도 상한은 첫 실행 포함 2회이고 임대·실행 상한·동시 실행은 엔진 기본값이다. 공개 접수 POST는 [어드민 질문 접수](#어드민-질문-접수)이고 기본 OFF 플래그 뒤에 있다.
플래그를 켜기 전에 같은 Kafka 그룹에서 실행 신호를 받는 모든 워커가 이 버전 이상인지 확인한다.
공용 Job은 질문을 요청자 전용 종류로 분류해 목록의 행과 전체 건수, 상세·다운로드·취소에 같은 소유 범위를 적용한다.
목록·상세·다운로드는 질문 처리기 등록과 `REPORT_READ`를 요구한다. 취소는 저장 행의 요청자와 기존 `REPORT_MANAGE`를 대조한다.
PostgreSQL 시험은 배포 구성의 처리기 빈으로 접수 트랜잭션의 커밋 전 Job/outbox 비가시성, 동시 유니크 충돌 후 분리된 재호출, 정상 접수 실행 신호 1건을 검증한다.
완료 알림 링크, 종료 후 동일 키, 질문 쿼터와 보관 정책은 공개 접수 전 별도 확정이 필요하다.
처리기가 없는 이전 버전으로 롤백하면 실행 중 질문은 임대 만료 처리가 `QUEUED`로 되돌려 신호를 다시 내고, 그 신호는 이전 버전 워커에서 `UNKNOWN_JOB_TYPE`으로 DLT에 간다.
대기 중 질문(재시도 대기 포함)은 이미 낸 신호가 같은 이유로 DLT에 가고 행은 `QUEUED`로 남는다. 다시 이 버전으로 올려도 자동으로 재실행되지 않으며 DLT 재처리가 필요하다.
같은 키 재요청은 그 행의 ID를 돌려준다. 그래서 롤백 전에 접수 플래그를 끄고, 활성 질문이 0건인지 확인한다 — 어드민 작업 목록은 요청자 본인 질문만 보이므로
운영 DB 읽기 전용 조회 `select count(*) from operations.job where type = 'ASSISTANT_SALES_QUESTION' and status in ('QUEUED', 'RUNNING')`로 센다.
매출 문장 문의(`ASSISTANT_SALES_INQUIRY`)의 처리기도 플래그와 무관하게 항상 등록되고 같은 경계를 따른다. 이 종류를 모르는 이전 버전 작업자가 받으면 `UNKNOWN_JOB_TYPE`이므로
모든 작업자를 배포한 뒤에 켜고, 롤백 전에 플래그를 끄고 위 조회를 이 종류로도 센다. 탐지 결과 설명(`ASSISTANT_FINDING_EXPLANATION`)도 같다.

## 탐지 결과 저장 (P1-2)

업무 할 일 탐지(첫 종류 `OVERDUE_FULFILLMENT` — 결제 승인 뒤 오래 출고되지 않은 주문)의 저장 기반이다. 부르는 쪽은 아래 "업무 할 일 탐지 실행"(P1-3)의 스캔 Facade 하나이고,
그 게이트가 기본 OFF 라 켜기 전에는 기존 동작이 바뀌지 않는다. 운영 DDL 은 [deploy-guide.md](deploy-guide.md) "운영 비서 탐지 결과 테이블".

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
  보이지 않은 OPEN 중 기준 시각이 조회 창 시작보다 이른 것은 더 관측할 수 없어 `EXPIRED`, **해소 판정 구간** `[창 시작, coveredUntil)` 안의 나머지는 `RESOLVED` 로 닫는다.
  완전 스캔은 `coveredUntil` 이 창 끝이다. 잘린 스캔(쪽 수 상한 등, 사유 코드 `[A-Z][A-Z0-9_]{0,31}`)은 순회가 실제로 끝까지 읽은 시각까지만 판정하고
  그 뒤에서 보이지 않은 결과는 그대로 둔다(경계는 아래 "관측 완전성"). 한 스캔의 원천은 5,000건 이하다.
- 알림 대상은 OPEN 이고 `alerted_stage` 가 null 이거나 지금 `stage` 보다 낮은 결과다 — 같은 단계는 다시 알리지 않고 단계가 오르면 다시 알린다.
  `markAlerted(종류, 대상)` 는 같은 트랜잭션의 `record` 가 돌려준 대상(저장 뒤 버전)에만 `alerted_stage = stage` 를 표시하고 스캔 행에 `last_alert_at` 을 남긴다.
  버전이 다르면 낙관적 락 실패로 상태 반영 · 알림 저장까지 모두 롤백된다.
- `recordSourceFailure(종류, 관측 시작, 사유)` — 원천을 읽지 못한 스캔은 결과 행을 건드리지 않고 스캔 행의 관측 시각 · 사유만 남긴다.
- 시각은 주입한 `Clock` 을 마이크로초로 잘라 쓴다(저장 열 정밀도). `type` 열에는 CHECK 가 없어 종류를 더해도 DDL 이 필요 없다.
  로그에는 종류 · 건수 · 고정 사유만 남기고 원천 아이디(주문 아이디)를 넣지 않는다.
- 알림은 notification 컨텍스트의 수신자별 요약 알림으로 보낸다([anomaly-notifications.md](anomaly-notifications.md) "운영자 권한별 수신자 · 수신자별 요약 알림").
- 닫힌 결과(`RESOLVED` · `EXPIRED`) 보존 정책은 아직 없다 — 행은 원천마다 하나라 다시 보이면 같은 행을 새 회차로 쓰고, 정리 작업은 후속 과제다.
  정리를 더할 때는 그 종류의 스캔 행 잠금(NOWAIT) 아래에서 지운다 — 잠금 없이 지우면 같은 원천을 다시 여는 `record` 와 엇갈린다. 스캔 행 자체는 지우지 않는다.

## 업무 할 일 탐지 실행 (P1-3)

미출고 주문 탐지를 정기 실행한다. **AI 를 부르지 않고**, 금액을 계산하지 않으며, 주문 상태를 바꾸지 않는다 — order 의 읽기 전용 후보 조회
([api-design-guide.md](api-design-guide.md) §1-5d)를 읽어 위 저장 경계에 반영하고, `FULFILLMENT_READ` 운영자에게 건수만 담은 요약 알림을 남긴다.
배포 · 활성화 순서는 [deploy-guide.md](deploy-guide.md) "운영 비서 미출고 탐지 활성화".

```text
AssistantFindingScanScheduler(@Scheduled, 전용 1스레드) → AssistantFindingScanSchedulerUseCase
  → AssistantFindingScanSchedulerFacade (NOT_SUPPORTED)
      ShedLock operations-assistant-finding-scan (종류별 이름 — 미처리 반품은 아래 P2)
      ① 수신자   OperatorNotificationRecipientProcessor.findRecipients(FULFILLMENT_READ)        — auth, 트랜잭션 밖
      ② 원천     FulfillmentEvidenceComparisonProcessor.readOverdueCandidates(from, cutoff, size) — order, 트랜잭션 밖, 쪽마다
      ③ 저장     TransactionTemplate(15초) { record → (대기 알림 · 수신자 ≥ 1) fanOut → markAlerted }
      ④ 전달     커밋 뒤 OperatorSummaryNotificationPushProcessor.push(저장된 알림)                  — 최선 전달
```

| 설정 (`operations.assistant.findings.*`) | 기본 | 범위 | 뜻 |
|------------------------------------------|------|------|----|
| `scan.enabled` | `false` (`OPERATIONS_ASSISTANT_FINDING_SCAN_ENABLED`) | | 꺼져 있으면 스케줄러 · 전용 스레드 빈을 만들지 않는다 |
| `scan.initial-delay` · `scan.fixed-delay` | 2분 · 10분 | 1초~1일 | 기동 뒤 첫 스캔 · 스캔이 끝난 뒤 다음 스캔까지(**인스턴스마다** — 아래 "인스턴스가 여럿일 때") |
| `scan.lock-at-most` | 5분 | 1초~30분 | ShedLock 최대 보유. 넘겨 겹친 스캔은 스캔 행 NOWAIT · 관측 시각 증가가 다시 거른다 |
| `overdue-fulfillment.enabled` | `false` (`OPERATIONS_ASSISTANT_OVERDUE_FULFILLMENT_ENABLED`) | | 미출고 탐지. 꺼져 있으면 스캔이 락도 잡지 않는다 |
| `overdue-fulfillment.threshold` | 48시간 | 1분~30일, 분 단위 | 결제 승인 뒤 기준 시간. 제목에 "48시간" · "90분" 으로 보인다 |
| `overdue-fulfillment.lookback` | 31일 | 1시간~31일 | 조회 창 길이(원천 계약 상한). 창보다 오래된 OPEN 은 `EXPIRED` |
| `overdue-fulfillment.page-size` · `max-pages` | 50 · 10 | 1~50 · 1 이상, 곱 ≤ 1,000 | 쪽 크기 · 쪽 수 상한(확인 조회 포함) |
| `overdue-fulfillment.reminder-interval` | `0s` | 0 또는 1분~30일 | 0 이면 재알림 없음. 아니면 새 대기가 없고 OPEN 이 남았을 때 마지막 알림에서 이만큼 지나면 남은 건수로 다시 알린다 |

- **조회 창 · 순회** — 관측 시작(락을 잡은 뒤 원천을 읽기 전의 로컬 시각) 기준 `[관측 − 기준 − 조회 기간, 관측 − 기준)`. 원천은 승인 시각 · 주문 아이디 오름차순이고
  커서가 포함 시작 시각뿐이라, 잘린 쪽 다음은 그 쪽 마지막 `approvedAt` 부터 다시 읽고 겹친 주문은 아이디로 거른다(`AssistantFindingSourceWalk`).
  잘린 쪽 전체가 한 승인 시각이면 같은 쪽이 다시 오므로 `[t, t + 1µs)` 확인 조회로 그 시각의 묶음을 다 읽었는지 본다 — 다 읽었으면 `t + 1µs` 부터 잇고(쪽 크기 1 도 끝까지 간다),
  묶음이 한 쪽보다 크면 `NO_PROGRESS` 로 멈춘다. 쪽 수 상한이면 `MAX_PAGES`. 배송 원천은 부르지 않는다.
- **관측 완전성** — 순회가 끝까지 가면 완전 스캔이다. 잘린 관측의 사유는 스캔 행 `incomplete_reason` 에 남는다. 오름차순 순회라 잘려도
  `[창 시작, 멈춘 때의 다음 시작 시각)` 은 빠짐없이 읽은 구간이다 — 한 쪽이 마지막 승인 시각 `t` 에서 잘려도 `t` 보다 이른 행은 모두 그 쪽에 들어 있기 때문이다.
  이 끝(제외)을 관측의 `coveredUntil` 로 넘겨 그 구간의 안 보인 OPEN 만 `RESOLVED` 로 닫는다. 다음 시작 시각 `t` 자체는 넣지 않는다 — 그 시각의 묶음은
  쪽 경계에서 잘렸을 수 있다. 확인 조회 `[t, t + 1µs)` 가 잘리지 않고 끝났으면 `t` 를 다 읽은 것이라 다음 시작이 `t + 1µs` 가 되고 구간도 거기까지다.
  확인 조회도 잘림 · 새 행 없는 잘린 쪽(`NO_PROGRESS`)은 커서를 옮기지 않으므로 앞 쪽까지의 구간이 그대로 남는다(`AssistantFindingSourceWalk#observation`).
  판정하지 않으면 적체가 길 때 이미 출고된 결과가 OPEN 으로 쌓이고, 적체가 풀린 첫 완전 스캔이 그만큼의 해소 UPDATE 를 한 트랜잭션에 떠안는다.

  | 사유 | 언제 | 탐지 결과 | 알림 |
  |------|------|-----------|------|
  | (없음) | 끝까지 읽음 | 본 주문 OPEN · 창 안의 안 보인 OPEN `RESOLVED` · 창보다 오래된 OPEN `EXPIRED` | 새 대기 있으면 보냄 |
  | `MAX_PAGES` · `NO_PROGRESS` | 순회 중단 | 본 주문 OPEN · `[창 시작, coveredUntil)` 의 안 보인 OPEN `RESOLVED` · 그 뒤는 그대로 · 창보다 오래된 OPEN `EXPIRED` | 보냄 |
  | `SOURCE_UNAVAILABLE` | order 호출 실패 · 서킷 열림 · 응답 계약 위반 | **바꾸지 않는다**(`recordSourceFailure`) | 보내지 않음 |

  원천의 `missingApprovalEvidence=true`(승인 근거 없는 출고 대기 주문이 있음, 날짜 범위와 무관)는 사유로 남기지 않는다. 그런 주문은 후보로 오지 않아 탐지 결과가 될 수 없으므로
  본 후보로 하는 해소 판정은 그대로 맞고, 사각으로 두면 그런 주문 하나가 남는 동안 모든 결과가 `RESOLVED` 되지 않는다. 스캔마다 경고 로그
  `assistant_finding_source_gap reason=missing_approval_evidence` 한 줄만 남긴다 — 그 주문 자체는 이 탐지가 찾지 못하는 사각이다.
- **알림** — 종류 `ANOMALY`, 심각도는 대기 결과 중 가장 높은 것(미출고는 단계 1 · `WARNING` 하나), 출처 `ASSISTANT_OVERDUE_FULFILLMENT`(수신자마다 새 아이디 — 주문 아이디가 알림 행에 남지 않는다),
  링크 `/admin/orders?status=PREPARING` 고정. 제목은 건수 · 기준 시간만 — "결제 후 48시간이 지나도록 출고되지 않은 주문 N건을 새로 확인했습니다. 상품 준비중 주문을 확인해 주세요."
  (재알림은 "… N건이 아직 남아 있습니다 …", N 은 OPEN 수). 주문번호 · 고객 정보 · 금액을 넣지 않는다. 수신자는 같은 스캔에서
  `findRecipients(FULFILLMENT_READ)` 로 받은 목록뿐이다(ADMIN · OWNER · MANAGER · STAFF 중 그 권한을 가진 활성 운영자). 운영자별 읽음은 알림 행이 따로 갖는다.
  한 스캔의 새 대기는 수신자마다 한 건으로 묶인다 — 다시 돌려도 같은 단계는 알리지 않는다.
- **실패 처리** — 수신자 조회 실패 · 수신자 0명이면 탐지 결과는 저장하되 알림을 저장 · 표시하지 않는다(`alerted_stage` null 유지 → 수신자를 읽은 다음 주기에 그때까지 쌓인 대기를 한 번에 알린다).
  스캔 행 NOWAIT 잠금 실패(`55P03` → `PessimisticLockingFailureException`)는 다른 저장이 진행 중이라는 뜻이다 — 중단된 트랜잭션은 롤백된 뒤 Facade 가 **트랜잭션 밖에서** 조용히 건너뛰고
  다음 주기를 기다린다. 그 밖의 저장 실패는 전체 롤백 · 고정 사유 로그다. 커밋 뒤 전달 실패는 저장을 되돌리지 않는다(목록 조회로 따라잡는다). Facade 는 다른 컨텍스트 예외 타입을 모르므로(H8)
  원격 실패를 고정 사유로 묶는다. 로그는 종류 · 건수 · 고정 사유만(`assistant_finding_scan_recorded` · `…_failed reason=` · `…_skipped reason=`), 주문 아이디 · 예외 원문은 넣지 않는다.
  `…_failed` 의 사유는 `lock`(ShedLock 획득 단계) · `recipient` · `source` · `storage` · `unexpected`(락 안에서 단계별로 잡지 못한 예외)로 나뉜다.
  저장 경계가 관측을 거절하면(겹친 스캔이 먼저 반영 · 시계 어긋남) 아무것도 쓰지 않으므로 `recorded` 가 아니라 `assistant_finding_scan_skipped reason=stale`
  (또는 `reason=future`)로 남는다. 락을 다른 인스턴스가 쥐고 있으면 `…_skipped reason=lock_busy`, 스캔 행 잠금 실패는 `…_skipped reason=scan_busy` 다.
  시험은 실패 경로(auth · order · 저장 · 전달 · 스케줄러 한 주기 · 락 해제)의 로그 출력에 예외 원문 · 주문 아이디 · 스택 트레이스가 없음을 확인한다.
- **저장 트랜잭션 시간 상한** — 15초(`TransactionTemplate`). operations 에는 JDBC 배치(`hibernate.jdbc.batch_size`)가 없어 쓰기가 한 건씩 나간다
  (서비스 전역 설정이라 이 기능에서 켜지 않는다 — 아래 "후속 검토"). 한 스캔 원천은 설정상 최대 1,000건
  (기본 500건 — 쪽 경계마다 한 행이 겹쳐 새로 보는 주문은 최대 50 + 49 × 9 = 491건, 상한 설정 50 × 20쪽이면 981건)이고 수신자는 최대 1,000명이다.
  한 스캔의 쓰기는 본 결과 INSERT · UPDATE(≤ 1,000) + 안 보인 OPEN 의 해소 · 만료 UPDATE(≤ 직전 OPEN 수) + 알림 INSERT(≤ 1,000) +
  알림 표시 UPDATE(≤ 대기 수, ≤ 이번 OPEN 수) + OPEN 조회 · 스캔 행 몇 문장이다. 첫 스캔은 닫을 OPEN 이 없어 ≈ 3,000문장이고, **최악은 첫 스캔이 아니라**
  OPEN 이 많이 쌓인 뒤의 완전 스캔이다. 잘린 순회도 앞 구간을 해소하므로 OPEN 은 보통 한 스캔이 본 수(≤ 1,000) 안팎에 머물고, 원천 상한 1,000 · 수신자 1,000 ·
  닫을 OPEN 1,000 이면 ≈ 4,000문장이다. 같은 리전 PostgreSQL 왕복 1ms 안팎이면 4초대로 상한의 1/3 이하다.
  `AssistantFindingScanH2Test.theLargestAllowedScanFitsInTheWriteTransaction`(50 × 20쪽 · 1,000명)과
  `…aCompleteScanClosesMoreThanAThousandAccumulatedFindingsInOneTransaction`(쌓인 OPEN 1,500 해소 + 새 400 + 1,000명)이 한 트랜잭션 커밋을 확인한다
  (H2 라 시간 자체의 근거는 위 계산이다). 상한을 넘기면 트랜잭션이 시간 초과로 롤백되고 다음 주기에 다시 한다 — 쪽 크기 × 쪽 수 상한(1,000)은 이 계산을 지키려고 둔다.
- **남은 한계 — 창 안 미출고가 한 스캔 용량보다 많을 때** — 순회는 늘 창 시작(가장 오래된 승인)부터 읽으므로, 창 안의 미출고가 용량
  (쪽 크기 × 쪽 수에서 쪽 경계 겹침을 뺀 수, 기본 약 491건)을 넘으면 그보다 최근 주문은 앞의 오래된 주문이 출고되거나 창을 벗어나 만료될 때까지 **탐지되지 않는다**.
  보이는 신호: 매 스캔 경고 로그 `assistant_finding_scan_incomplete type=OVERDUE_FULFILLMENT reason=MAX_PAGES`, 스캔 행 `incomplete_reason=MAX_PAGES`
  (`last_complete_scan_at` 이 멈춘다). 완화: `overdue-fulfillment.page-size` · `max-pages` 를 올린다 — 단 곱은 1,000 이하(저장 트랜잭션 계산). 근본 해결(후속 과제)은
  스캔 사이에 커서를 이어 읽는 것인데, 스캔 행에 커서 열이 필요해 P1-2 DDL 이 바뀌므로 이번 범위에서 하지 않는다.
- **인스턴스가 여럿일 때** — ShedLock 은 겹침만 막고(lockAtLeast 0), 주기(fixedDelay)는 인스턴스마다 따로 돈다. operations 인스턴스가 N 개면 10분 동안
  최대 N 번 스캔한다(각 스캔은 최대 10쪽). 같은 스캔 행에서 겹치면 NOWAIT 실패(`55P03`)뿐 아니라 교착(`40P01`)도 `PessimisticLockingFailureException` 계열이라
  `…_skipped reason=scan_busy` 로 남는다. 동시 첫 스캔은 진 쪽이 스캔 행 PK INSERT 에서 이긴 쪽 커밋을 기다린 뒤 PK 충돌(`23505`)로 끝나 `…_failed reason=storage` 로 남는다
  (결과는 이긴 쪽이 쓴다 — 다음 주기부터는 행이 있어 NOWAIT 로 바로 갈린다).
- **후속 검토** — ① 매 스캔이 본 OPEN 행을 모두 갱신(`last_seen_at` · `observed_count` · `version`)해 스캔마다 최대 본 수만큼 dead tuple 이 생긴다 —
  값이 바뀌지 않으면 갱신을 건너뛰거나 autovacuum 설정을 볼지 운영 데이터로 정한다. ② JDBC 배치는 operations 서비스 전역 설정이라 coding-conventions §9-6 대로
  경로별 실측 왕복(datasource-proxy) · 제약 판정 원인 체인 확인과 함께 따로 켠다 — 같은 서비스의 결제 이상 알림 저장(E1 측정, [anomaly-notifications.md](anomaly-notifications.md))도
  배치 없이 잰 시간 근거를 쓴다.
- 시험: `AssistantFindingSourceWalkTest`(순회 · 확인 조회 · 중단 · 잘린 순회의 `coveredUntil` 경계 · 새 행 없는 잘린 쪽 · 창 끝에서 끝나는 확인 조회),
  `AssistantFindingStateProcessorTest`(구간 안 해소 · 구간 끝 시각과 구간 밖 유지), `OverdueFulfillmentFindingProcessorTest`(제목 · 재알림),
  `AssistantFindingScanSchedulerFacadeTest`(트랜잭션 경계 · 잠금 실패 · 락 · 예상 밖 실패 사유 · 거절된 관측 · 실패 로그 원문 없음), `AssistantFindingScanLockAdapterTest`(락 못 잡으면 실행 안 함 · 해제 실패 삼킴),
  `AssistantFindingScanH2Test`(49시간 미출고 → OPEN 1 · 수신자 수만큼 알림, 재실행 무알림, 운영자별 읽음, 해소, 쪽 크기 1, auth · order 실패, 재알림 간격 · 빈 표시,
  적체로 잘린 스캔의 앞 구간 해소, 쌓인 OPEN 1,500 해소 한 트랜잭션, 상한), `AlertPushIsolationTest`(요약 알림 전달기 대기열 격리),
  `AssistantFindingScanSchedulerTest` · `OperationsServiceApplicationTests`(게이트 OFF 면 스케줄러 빈 없음),
  `fulfillmentevidence…processor.FulfillmentEvidenceComparisonHttpTest`(원천 한 쪽 · NEVER). 다른 컨텍스트가 부르는 원천 진입은 `readOverdueCandidates` 하나다 —
  두 원천 비교(`compare` · `readReviewCandidates`)는 부르는 기능이 없어 패키지 안에만 둔다.

## 미처리 반품 탐지 (P2)

반품 클레임이 접수 · 환불 · 재고 복원 단계에서 오래 멈췄거나 종결 실패한 것을 찾아 `ORDER_READ` 운영자에게 건수만 알린다. 종류는 `UNRESOLVED_RETURN`,
원천 아이디는 **클레임 아이디**다(`type` 열에 CHECK 가 없어 DDL 없음). **AI 를 부르지 않고**, 금액을 계산하지 않으며, 클레임 상태를 바꾸지 않는다 —
order 의 읽기 전용 검토 후보 조회([api-design-guide.md](api-design-guide.md) §1-5f)만 읽는다. 배포 · 활성화 순서는 [deploy-guide.md](deploy-guide.md) "운영 비서 미처리 반품 탐지 활성화".

```text
AssistantFindingScanSchedulerFacade.scan() (NOT_SUPPORTED) — 종류마다 따로, 미출고 다음 미처리 반품
  ShedLock operations-assistant-finding-scan-unresolved-return
    ① 수신자   findRecipients(ORDER_READ)                                              — auth, 트랜잭션 밖
    ② 원천     UnresolvedReturnSourceProcessor.readCandidates(from, cutoff, limit)       — order, 트랜잭션 밖(NEVER), 쪽마다
               → UnresolvedReturnFindingProcessor.accept(순회, 쪽)                        — 상태별 기준 판정
    ③ 저장     TransactionTemplate(15초) { record → (대기 · 수신자 ≥ 1) fanOut → markAlerted }  — P1-3 과 같은 코드
    ④ 전달     커밋 뒤 push
```

- **종류별 독립** — 스캔 Facade 는 종류마다 락 · 스캔 행 · 저장 트랜잭션을 따로 쓴다. 한 종류의 원천 실패 · 락 실패 · 저장 실패는 그 종류만 건너뛰고 다음 종류는 그대로 돈다
  (실패 로그 `assistant_finding_scan_failed type=… reason=…`). 미출고 락 이름은 P1-3 그대로다.
- **원천** — `GET /internal/v1/claims/unresolved-return-review-candidates?fromInclusive=&cutoffExclusive=&limit=`(operations 전용 서비스 토큰, Feign `unresolvedReturnSourceClient`,
  서킷 `order-unresolved-returns`). 범위 축은 반품 접수 시각 `requestedAt` 이고 행은 `requestedAt` · `claimId` 오름차순, 잘림 = 더 있음이다 — P1-3 과 같은 시각 커서 순회로 읽는다.
  응답은 정규형 양의 long 문자열 아이디, 다섯 상태, 범위 안 마이크로초 시각, 엄격한 오름차순만 받고 그 밖은 계약 위반(`SOURCE_UNAVAILABLE`)이다.
- **조회 창** — 접수 시각 `[관측 − 1분 − 조회 기간, 관측 − 1분)`. 원천은 컷오프가 원천 서버의 현재 시각보다 뒤면 400 으로 거절하므로 인스턴스 간 시계 차를 1분 흡수한다.
  상태마다 기준 시간이 달라 창 끝을 기준 시간으로 당기지 않는다 — 기준 전 행도 원천에서 받아 커서 · 겹침 판정에만 쓰고(`AssistantFindingFilteredWalk`), 기준이 지난 행만 탐지 항목이 된다.
  그래서 완전 스캔에서 기준 전으로 돌아간 반품(예: 48시간 넘게 접수 대기였다가 방금 승인되어 승인 뒤 24시간이 아직 안 된 반품)의 OPEN 결과는 `RESOLVED` 로 닫힌다.
- **상태별 기준 · 단계** (기준은 관측 시작 시각과 비교, 경계 포함)

  | 원천 상태 | 재는 시각 | 기준 | 단계 · 심각도 |
  |-----------|-----------|------|---------------|
  | `REQUESTED` | `requestedAt` | `requested-threshold`(48시간) | 1 · `WARNING` |
  | `APPROVED`(환불 대기) · `REFUNDED`(재고 복원 대기) | `approvedAt`(null 이면 `requestedAt`) | `pending-threshold`(24시간) | 2 · `WARNING` |
  | `REFUND_FAILED` · `RESTORATION_FAILED` | — | 즉시 | 3 · `CRITICAL` |

  탐지 결과의 `occurred_at` 은 단계와 무관하게 `requestedAt` 이다(창 · 만료가 접수 시각 축). 같은 클레임이 더 높은 단계로 바뀌면 `alerted_stage < stage` 라 같은 회차에서 다시 알린다
  (예: 환불 대기 알림 뒤 환불 실패 → `CRITICAL` 로 다시). 원천에 환불 완료 시각이 없어 `REFUNDED` 도 승인 시각으로 잰다.
  운영자 재시도로 실패가 대기로 돌아가면(`REFUND_FAILED → APPROVED`, order 는 승인 시각을 그대로 둔다) 단계가 내려가고 알린 단계도 함께 내려간다 — 내려간 것은 알리지 않고,
  같은 회차에서 다시 실패하면(2 → 3) `CRITICAL` 로 다시 알린다(`AssistantFinding.observe`).
- **알림** — 종류 `ANOMALY`, 심각도는 대기 중 가장 높은 것(실패가 섞이면 `CRITICAL`), 출처 `ASSISTANT_UNRESOLVED_RETURN`(수신자마다 새 아이디), 링크 `/admin/claims?type=RETURN`
  고정(콘솔 반품 클레임 목록, 화면 권한 `ORDER_READ`). 제목은 건수 · 기준 시간만 — 실패 없음 "접수 후 48시간 · 승인 후 24시간이 지나도록 끝나지 않은 반품 N건을 새로 확인했습니다. 반품 클레임을 확인해 주세요.",
  실패 있음 "끝나지 않았거나 환불 · 재고 복원에 실패한 반품 N건(실패 M건)을 새로 확인했습니다. 반품 클레임을 확인해 주세요.", 재알림 "끝나지 않은 반품 N건이 아직 남아 있습니다. …"(`WARNING`).
  클레임 아이디 · 주문번호 · 고객 정보 · 금액을 넣지 않는다. 수신자는 같은 스캔에서 `findRecipients(ORDER_READ)` 로 받은 목록뿐이다.
- **실패 처리 · 완전성 · 트랜잭션 상한** — P1-3 과 같다. order 실패 · 서킷 열림 · 계약 위반은 `SOURCE_UNAVAILABLE` 로 스캔 행만 남기고 반품 결과를 바꾸지 않는다(미출고 스캔은 영향 없음).
  쪽 크기 × 쪽 수 상한 1,000 · 수신자 1,000명이라 저장 트랜잭션 계산도 같다. 기준 전 행도 쪽을 차지하므로 미처리 반품이 많으면 `MAX_PAGES` 로 잘릴 수 있다
  (잘린 관측도 P1-3 과 같이 읽은 앞 구간 `coveredUntil` 전의 안 보인 OPEN 은 닫고, 그 뒤는 그대로 둔다 — `AssistantFindingFilteredWalk` 가 원래 순회의 경계를 그대로 넘긴다).
  **남은 한계**: 순회는 늘 창 시작(가장 오래된 접수)부터 읽으므로 31일 안의 끝나지 않은 반품(기준 전 포함)이 용량(기본 약 491건)을 넘으면
  그보다 최근 접수 반품 — 막 종결 실패한 것 포함 — 은 앞의 반품이 끝나거나 창을 벗어날 때까지 **탐지되지 않는다**. 신호는 매 스캔
  `assistant_finding_scan_incomplete type=UNRESOLVED_RETURN reason=MAX_PAGES` 와 스캔 행 `incomplete_reason=MAX_PAGES` 다. 완화와 근본 해결(스캔 간 커서)은 미출고와 같다.
  원천 실패 로그는 `reason=source source_reason=<고정 코드>`(예: `UNAUTHENTICATED` · `FORBIDDEN` · `INVALID_RESPONSE`)로 인증 설정 사고와 장애를 나눈다.

| 설정 (`operations.assistant.findings.unresolved-return.*`) | 기본 | 범위 | 뜻 |
|-----------------------------------------------------------|------|------|----|
| `enabled` | `false` (`OPERATIONS_ASSISTANT_UNRESOLVED_RETURN_ENABLED`) | | 꺼져 있으면 반품 스캔이 락도 잡지 않는다. 공통 `scan.enabled` 도 켜야 돈다 |
| `requested-threshold` | 48시간 | 1분~30일, 분 단위 | 접수 뒤 승인 · 거절 대기 기준 |
| `pending-threshold` | 24시간 | 1분~30일, 분 단위 | 승인 뒤 환불 · 재고 복원 대기 기준 |
| `lookback` | 31일 | 1시간~31일, 두 기준보다 길게 | 접수 시각 조회 창(원천 계약 상한). 31일보다 오래 접수된 반품은 보지 않는다(OPEN 은 `EXPIRED`). 기준 시간 이하이면 그 상태가 영영 기준에 닿지 않으므로 기동하지 않는다 |
| `page-size` · `max-pages` | 50 · 10 | 1~50 · 1 이상, 곱 ≤ 1,000 | 쪽 크기 · 쪽 수 상한(확인 조회 포함) |
| `reminder-interval` | `0s` | 0 또는 1분~30일 | P1-3 과 같은 재알림 규칙 |

- 시험: `UnresolvedReturnFindingProcessorTest`(상태별 경계 · 승인 시각 없음 · 실패 즉시 · 제목 · 재알림), `AssistantFindingFilteredWalkTest`(기준 전 행의 커서 · 처음 본 판정 · 잘림 사유 유지),
  `UnresolvedReturnSourceClientAdapterTest`(경로 · 질의, 계약 위반 · 상태 코드 사유 · 서킷, 원격 본문 미노출), `UnresolvedReturnSourceProcessorTest`(계약 밖 요청 차단),
  `AssistantFindingScanLockAdapterTest`(종류별 락 이름), `AssistantFindingScanSchedulerFacadeTest`(종류별 락 · 한 종류 실패가 다른 종류를 막지 않음),
  `UnresolvedReturnScanH2Test`(49시간 접수 → OPEN · `ORDER_READ` 수신자 수만큼 알림, 상태별 기준, 재실행 무알림, 대기 → 실패 악화 `CRITICAL` 재알림, 해소, 쪽 크기 1,
  order 실패 시 반품 무변경 · 미출고 정상, 플래그 OFF, NEVER), `AssistantFindingPropertiesTest` · `OperationsServiceApplicationTests`(기본 OFF · 기본값).

## 탐지 결과 조회 (P3-1)

운영자가 위 탐지(미출고 · 미처리 반품 · 결제 결과 미확정 · 반복 취소 회원 · 고액 주문 · 같은 배송지 여러 계정 · 결제 실패 급증)의 결과를 콘솔 목록으로 본다. 알림은 건수(결제 실패 급증은 통화 · 기준)만 알리고, 어떤 주문 · 클레임 · 회원인지는 이 목록과 원천 화면에서 본다.
결제 결과 미확정은 알림 없이 이 목록에서만 본다(아래 "결제 UNKNOWN 장기 체류").
계약 표는 [api-design-guide.md](api-design-guide.md) §7-6, 권한은 [security-guide.md](security-guide.md) §3-1.

```text
GET /api/v1/admin/assistant/findings?status=OPEN&type=&page=0&size=20   (게이트웨이: 정확 경로 GET 하나)
  AssistantFindingAdminController (@PreAuthorize OPERATOR and (FULFILLMENT_READ or ORDER_READ or SETTLEMENT_READ), no-store)
    → AssistantFindingAdminUseCase → AssistantFindingAdminFacade (readOnly 트랜잭션, 감사 없음)
        → AssistantFindingQueryProcessor (보이는 종류 = 역할 권한 ∩ OPEN 이면 켜진 종류, 판정은 AssistantFindingTypePolicy)
            → AssistantFindingQueryPort → AssistantFindingQueryAdapter
        → AssistantFindingAdminPresenter (아이디 문자열 · {code, name, description})
```

- **보이는 종류** — 토큰 역할의 종류별 조회 권한(`OVERDUE_FULFILLMENT` → `FULFILLMENT_READ`, `UNRESOLVED_RETURN` → `ORDER_READ` — 그 종류의 알림 수신자 권한과 같다,
  `PAYMENT_UNKNOWN_STUCK` → `SETTLEMENT_READ` — 알림이 없어 수신자 권한으로 쓰지 않는다, `REPEATED_CANCELLATION` · `HIGH_VALUE_ORDER` · `SHARED_SHIPPING_ADDRESS` → `ORDER_READ` — 수신자 권한과 같다,
  `PAYMENT_FAILURE_SPIKE` → `SETTLEMENT_READ` — 알림은 대표 관리자 조회로 보낸다)이고,
  `status=OPEN` 이면 그중 켜진 종류(공통 `scan.enabled` 와 그 종류의 `enabled` 가 모두 켜짐)만 남긴다. **OPEN 에서 꺼진 종류는 숨긴다** — 플래그를 끄면 스캔이
  그 종류를 건드리지 않아 OPEN 행이 닫히지 않고 남으므로, 보여 주면 이미 처리된 건이 할 일로 보인다. 다시 켜면 다음 완전 스캔이 해소 · 만료를 판정한 뒤의 상태가 보인다.
  `RESOLVED` · `EXPIRED` 는 닫힌 이력이라 꺼져도 권한만 맞으면 보인다.
  조회 권한 · 켜짐 · 콘솔 경로는 `AssistantFindingTypePolicy` 한 곳이 정하고 정기 스캔(켜짐 · 알림 수신자 권한)도 같은 판정을 쓴다.
- **조건** — `status` 는 `OPEN`(기본) · `RESOLVED` · `EXPIRED`. `type` 은 생략할 수 있고 `type=`(빈 값) · 공백뿐인 값도 생략과 같다. `type` 을 주면 보이는 종류 중
  그 하나만 읽고, 모르는 종류 · 권한 밖 · (OPEN 에서) 꺼진 종류면 403 이 아니라 빈 페이지다. page × size 가 2147483647 을 넘으면 DB 를 읽지 않고 400 `ASSISTANT_FINDING_101` 이다.
  보이는 종류가 없으면 DB 를 읽지 않는다. 질의는 언제나 `status = ? and type in (보이는 종류)` 이고 아이디 내림차순 고정이다 — 인덱스
  `idx_assistant_finding_status_type_id (status, type, id)` 의 앞 두 칸으로 거른다(DDL 없음). 조건 밖 종류의 행(다른 버전이 남긴 모르는 종류 포함)은 읽지 않는다.
- **정렬** — 탐지 결과 행 생성순(최근 생성 먼저)이다. 행은 `(type, source_id)` 마다 하나라 닫혔다가 다시 열린 결과는 원래 자리에 남는다 — 화면은 `firstDetectedAt`
  (이번 회차 첫 탐지 시각)을 함께 보여 준다. `RESOLVED` · `EXPIRED` 도 닫힌 시각순이 아니다. 정렬 키를 바꾸려면 인덱스 DDL 을 함께 정한다.
- **응답 칸** — `findingId`, `type` · `status` · `severity`(`{code, name, description}`), `sourceId`(미출고 · 고액 주문의 주문 아이디 · 같은 배송지 여러 계정의 대표 주문 아이디 · 미처리 반품 클레임 아이디 · 결제 결과 미확정 결제 아이디 ·
  반복 취소 회원 아이디 · 결제 실패 급증의 통화 고정 값(KRW 1 · USD 2), 문자열), `linkPath`(원천 상세 콘솔 경로 `/admin/orders/{orderId}` · `/admin/claims/{claimId}` · 결제는 상세 화면이 없어 목록 결과 미확정 필터
  `/admin/payments?status=UNKNOWN` 고정 · 반복 취소 회원은 회원 필터 화면이 없어 취소 클레임 목록 `/admin/claims?type=CANCELLATION` 고정 · 결제 실패 급증은 `/admin/payments?status=FAILED` 고정 — 알림 링크와 같이 `/admin` 아래로 적고
  콘솔이 앞 마디를 뗀다),
  `occurredAt` · `firstDetectedAt` · `lastSeenAt` · `resolvedAt`. 단계 · 알린 단계 · 관측 수 · 버전 · 주문번호 · 고객 정보 · 금액은 내리지 않는다.
  단계 문구(예: "환불 실패")는 후속이다 — 지금은 `severity` 로만 구분한다.
- **오류** — 400 `ASSISTANT_FINDING_100`(없는 status · 접두어 없는 검증) · `101`(page 범위 — 음수 · page × size 초과) · `102`(size 1~100) · `103`(type 형식) · `198`(숫자 아닌 page · size),
  저장소 · 트랜잭션 실패 503 `ASSISTANT_FINDING_501`. 모든 응답은 `Cache-Control: no-store` 이고 예외 원문을 싣지 않는다.
- **종류를 더할 때** — `AssistantFindingType` 에 표시 이름 · 설명을, `AssistantFindingTypePolicy` 의 네 switch(조회 권한 · 알림 수신자 조회 · 플래그 · 콘솔 경로)와
  `AssistantFindingScanLockAdapter.lockName` 에 한 줄씩 더한다 —
  switch 식이라 빠뜨리면 컴파일이 깨진다. 조회 권한은 그 `linkPath` 화면의 권한을 포함해야 하고, 새 권한이면 컨트롤러 `READ_AUTHORITY` 의 `or` 에도 더한다.
  알림 수신자 조회(`alertRecipients`)는 없음 `NONE` · 운영자 권한별 `OPERATORS` · 대표 관리자 `ADMINS` 셋이다. `OPERATORS` 종류의 조회 권한은 auth 수신자 조회 허용 목록(`FULFILLMENT_READ` · `ORDER_READ` · `CS_READ` · `INVENTORY_READ` · `CATALOG_READ` ·
  `REPORT_READ`) 안이어야 한다 — 밖이면 수신자 조회가 늘 실패한다. 대표만 가진 권한이면 `ADMINS` 를 쓴다
  (`AssistantFindingAdminControllerTest` · `OperationsAdminAuthorizationMappingTest` 가 대조한다).
  원천 순회는 시각 순 원천이면 `AssistantFindingSourceWalk`(· 기준 전 행을 거르면 `AssistantFindingFilteredWalk`), 아이디 keyset 원천이면 `AssistantFindingKeysetWalk`
  (끝까지 읽지 못한 스캔은 해소 없음 — 아래 "반복 취소 회원")를 쓴다.
- 시험: `AssistantFindingTypePolicyTest`(켜짐 = 스캔 ∧ 종류 플래그 · 조회 권한 · 콘솔 경로),
  `AssistantFindingQueryProcessorTest`(역할별 종류 · 권한 밖 · 모르는 종류 빈 페이지 · OPEN 만 꺼진 종류 숨김 · 빈 type · page × size 초과 · 읽지 않음 · 응답 칸),
  `AssistantFindingAdminControllerTest`(역할별 200 · 401 · 403, 권한 식 = 종류별 조회 권한 전체 · R2, 기본 조건, 빈 type, 내부 칸 없음, 검증 코드 · page × size 초과, 503, no-store),
  `AssistantFindingPersistenceContract`(H2 · PG — 상태 · 종류 IN · 아이디 내림차순 · 총건수 · 모르는 종류 행 제외 · 다시 열린 행의 자리), `OperationsAdminAuthorizationMappingTest`,
  게이트웨이 `GatewayRouteCoverageTest` · `GatewaySecurityTest`.

## 탐지 결과 설명

운영자가 탐지 종류 하나를 고르면 그 종류의 확인이 필요한(OPEN) 결과를 짧은 문장으로 설명한다. 작업 종류는 `ASSISTANT_FINDING_EXPLANATION` 이고 기본은 꺼짐이다.
목록 · 정기 스캔 · 알림은 이 기능을 모르고 AI를 쓰지 않는다. AI가 멈추거나 월 한도를 넘어도 탐지와 목록은 그대로 동작한다.

문장은 모두 서버가 종류별 규칙과 설정값으로 만든다. 모델은 아래 다섯 문장 가운데 보여 줄 1~3개를 고르기만 하고 문장을 쓰지 않는다.

| 문장 | 내용 | 표시 |
|------|------|------|
| `COUNT` | 확인이 필요한 결과 수. 탐지를 끝까지 실행한 적이 없고 저장된 결과도 없으면 0건이 아니라 알 수 없다고 쓴다 | 항상 첫째 |
| `RULE` | 무엇을 어떤 기준으로 찾는지 | 항상 둘째 |
| `SEVERITY` | 심각도별 건수. 0건인 심각도는 뺀다 | 모델이 고름 |
| `WINDOW` | 살펴보는 기간과 목록에서 빠지는 경우. 설정값이 분으로 나누어떨어지지 않으면 초로 쓴다 | 모델이 고름 |
| `UNIT` | 한 건이 무엇인지(주문 · 반품 접수 · 결제 · 회원 · 배송지 · 통화) | 모델이 고름 |
| `ALERT` | 알림을 누구에게 보내는지 | 모델이 고름 |
| `NEXT` | 어디에서 확인하는지 | 모델이 고름 |

설명은 판정이 아니고, 건수는 원천을 다시 센 값이 아니라 마지막 스캔의 결과다. 그래서 조회할 때 아래 안내를 함께 준다.

| 안내 | 언제 |
|------|------|
| 정해진 규칙에 걸린 목록이며, 문제가 있다고 판정한 것은 아닙니다. | 언제나 |
| 마지막 탐지를 끝까지 실행하지 못해 빠진 건이 있을 수 있습니다. | `scanState` 가 `COMPLETED` 가 아닐 때 |
| 건수는 마지막으로 탐지를 실행했을 때의 결과이고, 기준값은 이 설명을 만들 때의 설정입니다. 지금 목록과 다를 수 있습니다. | 언제나 |

문장은 `*FindingProcessor` 의 판정뿐 아니라 원천의 조회 조건과도 맞아야 한다. 예를 들어 출고 지연은 order 가 상품 준비중(`PREPARING`)이면서 출고를 막는 취소가 없는 주문만 주므로, 결제 완료 · 제작 중 주문과 취소를 처리하고 있는 주문은 포함하지 않는다고 쓴다.
탐지 규칙이나 원천 조건, 설정의 뜻을 바꾸면 `AssistantFindingExplanationFactProcessor` 의 문장도 함께 바꾼다. 종류를 더하면 switch 식이라 문장을 쓰기 전에는 컴파일되지 않는다.

### 접수

`POST /api/v1/admin/assistant/finding-explanations` — `REPORT_READ` ∧ 목록 권한, 감사 `ASSISTANT_FINDING_EXPLANATION_REQUEST`, 성공은 202 · `no-store` ·
`Location: /api/v1/admin/assistant/finding-explanations/{explanationId}`. `REPORT_READ` 를 더한 것은 작업 결과 조회와 실행 때 권한 재확인이 이 권한을 기준으로 하기 때문이다. 그래서 STAFF 는 목록은 보지만 설명은 요청하지 못한다.

| 입력 | 형식 |
|------|------|
| 헤더 `Idempotency-Key` | 필수. 순매출 질문 접수와 같은 UUID 규칙 |
| `type` | 필수. JSON 문자열. 목록의 `type` 조건과 같은 형식의 종류 코드 하나 |

`dataBody` 는 문자열 `explanationId`, `replayed`, `type`(`{code, name, description}`)이다. 처리 순서는 권한 → 플래그 → 이 인스턴스의 모델 유무 → 요청 키 → 종류 형식 → 볼 수 있는 종류 → 등록이다.
접수할 수 있는 종류는 그 운영자의 OPEN 목록에 보이는 종류와 같다. 모르는 종류 · 권한 밖 · 꺼진 탐지는 구분하지 않고 같은 404다.
진행 중인 설명과 키 · 종류가 같으면 그 ID를 `replayed: true` 로 돌려주고, 종류가 다르면 409다. 끝난 설명의 키는 새 설명이 된다.

| 상태 | 코드 | 경우 |
|------|------|------|
| 400 | `ASSISTANT_FINDING_104` | `Idempotency-Key` 누락 · 형식 오류 |
| 400 | `ASSISTANT_FINDING_103` | 본문 없음 · 깨진 JSON · 문자열이 아닌 종류 · 종류 형식 오류 |
| 403 | `SECURITY_005` | `REPORT_READ` 또는 목록 권한 없음 |
| 404 | `ASSISTANT_FINDING_001` | 목록에 보이지 않는 종류 |
| 409 | `ASSISTANT_FINDING_003` | 같은 키의 진행 중 설명과 종류가 다름. ID를 내지 않는다 |
| 503 | `ASSISTANT_FINDING_502` | 플래그 꺼짐, 이 인스턴스에 모델 없음, 작업 엔진 거절 |
| 503 | `ASSISTANT_FINDING_503` | 저장소 실패, 동시 등록 충돌 뒤 이긴 설명이 이미 끝남. 같은 키 · 종류로 다시 보낸다 |

감사는 103 · 104 를 남기지 않고, 플래그 꺼짐 · 모델 없음 · 404 · 409 · 작업 엔진 거절 · 저장소 실패는 대상 없이 FAILURE, 접수 · 재요청은 `assistant-finding-explanation:<id>` 로 SUCCESS 다.

### 조회

`GET /api/v1/admin/assistant/finding-explanations/{explanationId}` — 접수와 같은 권한이고 요청자 본인만, 200 · `no-store`. 접수 플래그가 꺼져 있어도 읽는다.
타인 · 미존재 · 다른 작업은 같은 404 `ASSISTANT_FINDING_002` 다. 접수한 뒤 역할이 바뀌었거나 그 탐지가 꺼져 목록에서 볼 수 없게 된 종류도 같은 404다.
ID 형식 오류는 400 `ASSISTANT_FINDING_105`, 저장소 실패는 503 `ASSISTANT_FINDING_504` 다.

| 필드 | 값 |
|------|------|
| `status` | `QUEUED` · `RUNNING` · `RETRY_WAITING` · `SUCCEEDED` · `FAILED` · `CANCELLED` · `LEASE_EXPIRED` (`{code, name, description}`) |
| `type` | 설명한 종류 (`{code, name, description}`) |
| `retryScheduledAt` | `RETRY_WAITING` 일 때만 |
| `failureNotice` | `FAILED` 일 때만. 운영자에게 보여 줄 문장이고 내부 오류 코드는 없다 |
| `explanation` | `SUCCEEDED` 일 때. 저장된 결과를 약속한 형식으로 읽을 수 없으면 null |
| `explanation.countedAt` | 저장된 결과를 읽은 시각. 탐지를 실행한 시각이 아니다 |
| `explanation.scanState` | 그 종류의 마지막 스캔 상태 (`{code, name, description}`). 아래 표 |
| `explanation.lastCompleteScanAt` | 마지막으로 끝까지 간 스캔의 시각. `NEVER_COMPLETED` 일 때만 null |
| `explanation.openCount` · `severityCounts[]` | 전체 건수와 심각도별 `{severity, count}`. `CRITICAL` · `WARNING` · `INFO` 순서로 언제나 셋이고 없으면 0이다 |
| `explanation.sentences[]` | `{code, text}`. 화면은 이 순서대로 그대로 보여 준다 |
| `explanation.notices[]` | 함께 보여 줄 고정 안내. 두 줄이고, `scanState` 가 `COMPLETED` 가 아니면 세 줄 |

| `scanState` | 경우 | 저장된 결과가 없을 때의 `COUNT` 문장 |
|------|------|------|
| `COMPLETED` | 마지막 스캔이 끝까지 갔다 | 결과가 없습니다 |
| `INCOMPLETE` | 끝까지 간 적은 있지만 마지막 스캔은 가지 못했다 | 결과가 없습니다 |
| `NEVER_COMPLETED` | 끝까지 간 스캔이 한 번도 없다. 스캔 전이라 스캔 행이 없는 때를 포함한다 | 건수를 알 수 없습니다 |

저장된 결과가 없어도 `SUCCEEDED` 다. `openCount` 가 0이고 문장은 `COUNT` · `RULE` 둘뿐이다. `NEVER_COMPLETED` 이면 0은 "없음"이 아니라 "아직 모름"이므로 화면은 `openCount` 만 보고 0건이라고 쓰지 않는다.
스캔이 멈춘 사유 코드(`incomplete_reason`)는 응답 · 저장 결과 · 모델 입력에 넣지 않는다.

### 실행과 저장

작업 순서는 저장 행 대조(요청자 · 임대 · 취소) → 현재 `REPORT_READ` 확인 → 플래그 → 저장 입력 → 탐지 켜짐 → 건수 읽기 → 모델 유무 → 문장 고르기다. 모델 호출 동안에는 트랜잭션을 열지 않는다.
읽는 것은 `status = OPEN and type = ?` 의 심각도별 건수와 그 종류의 스캔 행(`assistant_finding_scan`)뿐이다. 둘은 한 읽기 트랜잭션(`REPEATABLE READ`)에서 읽어 서로 다른 스캔의 값이 섞이지 않는다. 주문 · 결제 · 회원 · 배송지 아이디는 조회하지 않고 모델에도 보내지 않는다.
건수가 0이면 모델을 부르지 않는다. 있으면 [모델 라우팅](#운영-비서-모델-라우팅-1848)의 단순 요약(`assistant-classification` · `assistant-routine`, 둘 다 `gpt-6.1-terra`)으로 두 번 부른다.
종류별 조회 권한은 실행 때 다시 확인하지 않는다. 저장하는 값이 건수와 설정값뿐이고 조회할 때 다시 막는다.

작업 입력은 `{"v":1,"type"}`, 결과는 `{"v":1,"explanation":{"type","countedAt","snapshot":{"counts":{"info","warning","critical"},"scanState","lastCompleteScanAt"},"sentences":[{"code","text"}]}}` 다.
`lastCompleteScanAt` 은 `NEVER_COMPLETED` 이면 null 로 쓰고 칸을 빼지 않는다. 안내 문구는 저장하지 않고 조회할 때 `scanState` 로 붙인다.
문장까지 저장하므로 나중에 설정이 바뀌어도 만들 때의 기준값이 남는다. 형식이 다르면 읽지 않는다 — 칸을 바꾸면 `v` 를 올린다. 작업은 요청자 전용 종류다.

| 상황 | 작업 오류 코드 | 재시도 |
|------|------|------|
| 저장 행과 실행이 다름 | `ASSISTANT_SALES_EXECUTION_INVALID` | 안 함 |
| 권한이 회수됨 | `ASSISTANT_SALES_ACCESS_DENIED` | 안 함 |
| 권한을 확인할 수 없음 | `ASSISTANT_SALES_ACCESS_UNAVAILABLE` | 함 |
| 접수 뒤 플래그가 꺼짐 | `ASSISTANT_EXPLAIN_DISABLED` | 안 함 |
| 저장 입력을 읽을 수 없음 | `ASSISTANT_EXPLAIN_PAYLOAD_INVALID` | 안 함 |
| 접수 뒤 그 탐지가 꺼짐 | `ASSISTANT_EXPLAIN_TYPE_DISABLED` | 안 함 |
| 건수를 읽지 못함 | `ASSISTANT_EXPLAIN_SOURCE_UNAVAILABLE` | 함 |
| 확인할 결과가 있는데 작업자에 모델이 없음 | `ASSISTANT_EXPLAIN_MODEL_ABSENT` | 함 |

모델 거절 · 장애 · 한도 초과는 [실패와 비용 처리](#실패와-비용-처리-1848)와 같다. 재시도 상한은 첫 실행 포함 2회다. 실패하면 문장을 대신 만들어 완료하지 않는다 — 목록이 그대로 있다.

### 켜기 전

플래그는 `operations.assistant.finding-explanation.enabled`(`OPERATIONS_ASSISTANT_FINDING_EXPLANATION_ENABLED`, 기본 `false`)다. 순서는 [deploy-guide.md](deploy-guide.md) "운영 비서 탐지 결과 설명 활성화"에 있다.
공통 스캔 플래그와 설명할 종류의 플래그가 켜져 있어야 한다. 꺼진 종류는 접수가 404다.
켜기 전에 정할 것은 요청 쿼터, 끝난 작업의 보관 기한, 모델이 고른 문장이 쓸 만한지 보는 기준이다.

쿼터가 없으면 새 요청 키마다 모델 비용이 들고, 월 한도는 다른 AI 기능과 함께 쓴다.
접수가 몰리면 작업 엔진도 부담을 받는다.

- 한 인스턴스는 설명을 한 번에 하나만 실행한다. 하나가 도는 동안 인스턴스에 빈 칸이 남아 있으면, 기다리는 작업마다 2초(`operations.jobs.worker.redelivery-delay`) 간격으로 실행 신호를 다시 낸다(`JobClaimProcessor.defer`).
  신호마다 operations DB 의 outbox 에 행이 하나 생기고, 발행된 행은 7일 동안 남는다.
- 인스턴스의 실행 칸은 2개(`operations.jobs.worker.concurrency`)다. 설명과 [매출 문장 문의](#매출-문장-문의)가 하나씩 돌면 칸이 모두 차서 매출 리포트 · 정산 대조 같은 다른 작업이 기다린다.

## 결제 UNKNOWN 장기 체류 (P3-1 PR-C)

승인 요청 뒤 결과가 오래 확정되지 않은(UNKNOWN) 결제와 수동 검토(`MANUAL_REVIEW`)로 넘어간 결제를 탐지 결과 목록에 올린다. 종류는 `PAYMENT_UNKNOWN_STUCK`,
원천 아이디는 **결제 아이디**다(`type` 열에 CHECK 가 없어 DDL 없음). **AI 를 부르지 않고**, 금액을 다루지 않으며, 결제 상태를 바꾸지 않는다 — payment 의 읽기 전용
결과 미확정 후보 조회([payment-observation-guide.md](payment-observation-guide.md) `unknown-candidates`, payment PR #1785)만 읽는다. **알림이 없는 목록 전용 종류다.**

```text
AssistantFindingScanSchedulerFacade.scan() (NOT_SUPPORTED) — 미출고 · 미처리 반품 다음, 종류마다 따로
  ShedLock operations-assistant-finding-scan-payment-unknown-stuck
    ① 수신자   없음 — auth 를 부르지 않는다
    ② 원천     PaymentUnknownSourceProcessor.readCandidates(창 시작, 컷오프, 50, 커서)      — payment, 트랜잭션 밖(NEVER), 쪽마다
               → PaymentUnknownCandidateWalk.accept(쪽)                                    — 다음 쪽 경계 갱신
               → PaymentUnknownStuckFindingProcessor.observation(순회)                     — 사유 · 기준 시간 판정
    ③ 저장     TransactionTemplate(15초) { record }                                          — 알림 계획이 늘 비어 fanOut · markAlerted 없음
```

- **판정** — 원천의 `unknownReason` 이 `MANUAL_REVIEW` 면 기준 시간 없이 바로 2 · `CRITICAL`. 그 밖의 여섯 사유(`TIMEOUT` · `SERVER_ERROR` · `ALREADY_PROCESSED` · `CONTRACT` ·
  `APPROVAL_MISMATCH` · `STALE_IN_PROGRESS`)는 `approvalStartedAt` 이 관측 시작 − `threshold`(기본 1시간) 이하(경계 포함)면 1 · `WARNING`, 아니면 아직 후보가 아니다
  (순회 위치를 정할 때는 기준 시간 전 후보도 포함한다). `occurred_at` 은 `approvalStartedAt` 이다. 원천이 모르는 사유를 주면 지어내지 않고 응답 계약 위반이다
  (`INVALID_RESPONSE` → `SOURCE_UNAVAILABLE`) — payment 쪽에 사유가 늘면 이 판정을 먼저 정한다. `approvalStartedAt` 은 마지막 승인 요청 시작 시각이지 UNKNOWN 진입 시각이 아니다.
- **조회 창** — 승인 요청 시작 시각 `[관측 − 1분 − lookback, 관측 − 1분)`(기본 90일). 1분은 원천 컷오프가 원천 서버 현재 시각을 넘지 않게 하는 시계 여유이고 기준 시간 판정과 따로다.
  원천 계약 창 상한이 366일이라 `lookback` 도 366일 이하이고, 그보다 오래 남은 UNKNOWN 은 이 목록에 없다(결제 이상 알림의 `unknownCount` · `unknownOldestAt` 에는 남는다).
  창보다 오래된 OPEN 은 `EXPIRED` 로 닫힌다.
- **알림 없음 — 이유** — 결제 UNKNOWN · 수동 검토는 이미 notification 의 결제 이상 알림(ADMIN · OWNER, [anomaly-notifications.md](anomaly-notifications.md))이 알린다.
  같은 사건을 두 번 알리지 않으려고 수신자 조회 · 요약 알림 · push 를 하지 않는다(`AssistantFindingTypePolicy.alertRecipients` 가 `NONE` → Facade 는 auth 를 부르지 않는다).
  `alerted_stage` 는 늘 null 이고 스캔 행 `last_alert_at` 도 비어 있다. 운영자는 결제 이상 알림을 받은 뒤 이 목록에서 어떤 결제인지 본다.
- **권한** — 조회 권한은 `SETTLEMENT_READ`(ADMIN · OWNER) — 콘솔 결제 화면(`/payments`)의 권한과 같다. 컨트롤러 `READ_AUTHORITY` 의 `or` 에 들어 있다.
  `SETTLEMENT_READ` 는 auth 수신자 조회 허용 목록 밖이지만 이 종류는 수신자를 묻지 않으므로 문제가 없다(`AssistantFindingTypePolicyTest` · `AssistantFindingScanSchedulerFacadeTest` 가 고정).
  `linkPath` 는 결제 상세 화면이 없어 결제 목록 결과 미확정 필터 `/admin/payments?status=UNKNOWN` 고정이고 결제 아이디를 경로에 넣지 않는다.
- **결제 아이디 취급 (경고)** — 결제 아이디는 PG 주문번호(`pg_order_id`, 토스 `orderId`)와 같은 값이다. 탐지 결과 행의 `source_id` 와 권한 있는 운영자의 어드민 목록
  `sourceId` 에만 남기고 **로그 · 알림 · 외부 AI 입력 · 예외 메시지 · 이슈에 싣지 않는다**. 원천 응답 검증 실패는 원인 없이 고정 사유(`PaymentUnknownSourceException.Reason`)만,
  스캔 로그는 종류 · 건수 · 쪽 수 · 고정 사유 코드만 남긴다(`PaymentUnknownCandidate.toString` 도 아이디를 내지 않는다).
  시험은 실패 · 성공 경로의 로그에 결제 아이디가 없음을 확인한다(`PaymentUnknownSourceClientAdapterTest` · `AssistantFindingScanSchedulerFacadeTest` · `PaymentUnknownStuckScanH2Test`).
- **원천** — `GET /internal/v1/payment-observations/unknown-candidates?fromInclusive=&cutoffExclusive=&limit=`(operations 전용 서비스 토큰, Feign `paymentUnknownSourceClient`,
  서킷 `payment-unknown-candidates` — 결제 이상 알림의 `payment-service` 서킷과 나눈다, 타임아웃 Feign default 연결 2초 · 읽기 3초). 응답은 정규형 양의 long 문자열 아이디,
  일곱 사유, 범위 안 마이크로초 시각, `(approvalStartedAt, paymentId)` 엄격한 오름차순, 잘림이면 정확히 상한 개만 받고 그 밖은 계약 위반이다.
  401 `UNAUTHENTICATED` · 403 `FORBIDDEN` · 그 밖의 4xx(400 `PAYMENT_OBSERVATION_101` · `PAYMENT_198` · `PAYMENT_199`) `REQUEST_REJECTED` ·
  408 · 429 · 5xx(503 `PAYMENT_OBSERVATION_001`) · 서킷 열림 `UNAVAILABLE` 이고 모두 스캔 행 `SOURCE_UNAVAILABLE` 이다 — 결과를 바꾸지 않는다. 로그는 `reason=source source_reason=<고정 코드>`.
- **순회 · 완전성 · 한계** — 스캔 동안 조회 창을 고정한다. 첫 쪽은 기존 요청을 사용하고, 잘린 쪽 뒤에는 마지막 원천 후보의 `approvalStartedAt` · `paymentId` 를
  `afterApprovalStartedAt` · `afterPaymentId` 로 넘긴다. 같은 시각도 결제 ID 순으로 이어 읽는다. 예전 시각 재조회에서 발생하던 같은 시각 밀집 `NO_PROGRESS` 는 이 순회에서 사라진다.
  순회 위치를 무시해 이미 지난 후보를 반환하는 원천은 계약 위반(`INVALID_RESPONSE` → `SOURCE_UNAVAILABLE`)으로 처리하고 결과를 보존한다.
  50건씩 최대 10쪽(최대 500건)을 읽는다. 마지막 쪽까지 잘리면 `MAX_PAGES` 로 기록하고 `coveredUntil` 을 그 쪽 마지막 승인 시각으로 둔다.
  그 시각보다 앞에서 누락된 OPEN 만 해소 대상으로 보고, 같은 시각이나 이후의 미관측 OPEN 은 보존한다. 마지막 쪽이 잘리지 않았으면 창 끝까지 해소를 판정한다.
  다음 스캔은 다시 창 시작부터 읽는다. 창 안 UNKNOWN 이 이 용량을 계속 넘으면 뒤쪽 결제는 앞의 결제가 확정되거나 창을 벗어날 때까지 목록에 오르지 않을 수 있다.
  신호는 `assistant_finding_scan_incomplete type=PAYMENT_UNKNOWN_STUCK reason=MAX_PAGES` 와 스캔 행 `incomplete_reason` 이다. 결제 이상 알림은 그동안에도 건수로 알린다.
- **종류별 독립** — 락 · 스캔 행 · 저장 트랜잭션이 종류별이라 payment 장애는 이 종류만 `SOURCE_UNAVAILABLE` 로 남기고 미출고 · 미처리 반품 스캔은 그대로 돈다(거꾸로도 같다).

| 설정 (`operations.assistant.findings.payment-unknown-stuck.*`) | 기본 | 범위 | 뜻 |
|---------------------------------------------------------------|------|------|----|
| `enabled` | `false` (`OPERATIONS_ASSISTANT_PAYMENT_UNKNOWN_STUCK_ENABLED`) | | 꺼져 있으면 이 스캔이 락도 잡지 않고, 목록의 OPEN 에서 이 종류를 숨긴다. 공통 `scan.enabled` 도 켜야 돈다 |
| `threshold` | 1시간 | 1분~30일 | 수동 검토가 아닌 UNKNOWN 이 후보가 되는 승인 요청 뒤 시간 |
| `lookback` | 90일 | 1시간~366일, `threshold` 보다 길게 | 승인 요청 시작 시각 조회 창(원천 계약 상한 366일). 기준 시간 이하이면 수동 검토가 아닌 결제가 영영 기준에 닿지 않으므로 기동하지 않는다 |

`threshold` 를 올리면 새 기준에 못 미치는 OPEN 결과(아직 UNKNOWN 인 결제)가 다음 스캔에서 RESOLVED 로 닫혔다가 새 기준을 넘을 때 다시 열린다
(`firstDetectedAt` · 관측 횟수가 새로 시작한다). 이 경우 RESOLVED 는 결제 확정을 뜻하지 않으므로 기준을 올린 직후의 해소는 결제 목록에서 다시 확인한다.

- **배포 순서** — 두 인자를 지원하는 payment 를 모든 인스턴스에 배포한 뒤 operations 를 배포한다. 기존 operations 는 기존 인자만 보내므로 새 payment 와 호환된다.
  먼저 새 operations 를 배포하면 이전 payment 가 순회 위치를 무시해 이미 읽은 후보를 반환할 수 있다. 이때 `SOURCE_UNAVAILABLE` 을 기록하고 탐지 결과를 보존한다.
  활성화와 롤백은 [deploy-guide.md](deploy-guide.md) "운영 비서 결제 결과 미확정 탐지 활성화" 를 따른다.
- 시험: `PaymentUnknownStuckFindingProcessorTest`(수동 검토 즉시 CRITICAL · 기준 경계 · 사유별 기준 · 창 · 알림 없음 · 같은 시각 연속 조회 · `MAX_PAGES` 의 `coveredUntil`),
  `PaymentUnknownSourceProcessorTest`(계약 밖 요청 차단 · 366일), `PaymentUnknownSourceClientAdapterTest`(경로 · 질의, 일곱 사유, 모르는 사유 · 계약 위반, 상태 코드 사유, 서킷 분리 · 열림,
  예외 · 로그에 결제 아이디 없음), `AssistantFindingScanSchedulerFacadeTest`(수신자 · 알림 없음, 원천 실패 고정 사유, 다른 종류 실패와 독립), `AssistantFindingTypePolicyTest`
  (`SETTLEMENT_READ` · 알림 여부 · 수신자 허용 목록 · `/admin/payments?status=UNKNOWN`), `AssistantFindingQueryProcessorTest` · `AssistantFindingAdminControllerTest`(ADMIN · OWNER 만 보임, 권한 식),
  `PaymentUnknownStuckScanH2Test`(OPEN · 알린 단계 null · 알림 행 0, 재실행, 해소, 같은 시각 연속 조회 · `MAX_PAGES` 부분 해소, payment 실패 시 무변경 · 다른 종류 정상, 플래그 OFF, NEVER),
  `AssistantFindingPropertiesTest` · `OperationsServiceApplicationTests`(기본 OFF · 기본값 · 범위).

## 반복 취소 회원 (P3-2)

최근 기간에 서로 다른 주문 여러 건에서 **결제 후 취소를 접수한** 회원을 탐지 결과 목록에 올리고 `ORDER_READ` 운영자에게 건수만 알린다. 종류는 `REPEATED_CANCELLATION`,
원천 아이디는 **회원 아이디**다(`type` 열에 CHECK 가 없어 DDL 없음). **AI 를 부르지 않고**, 금액을 다루지 않으며, 주문 · 클레임 · 회원 상태를 바꾸지 않는다 — order 의 읽기 전용
반복 취소 회원 조회([api-design-guide.md](api-design-guide.md) §1-5g, P3-2a)만 읽는다. 이상 거래 판정이 아니라 "살펴볼 회원" 목록이다 — 제재 · 차단은 사람이 판단한다.

```text
AssistantFindingScanSchedulerFacade.scan() (NOT_SUPPORTED) — 미출고 · 미처리 반품 · 결제 결과 미확정 다음, 종류마다 따로
  ShedLock operations-assistant-finding-scan-repeated-cancellation
    ① 수신자   findRecipients(ORDER_READ)                                                         — auth, 트랜잭션 밖
    ② 원천     RepeatedCancellationSourceProcessor.readMembers(from, cutoff, minOrders, after, 50)  — order, 트랜잭션 밖(NEVER), 쪽마다
               → RepeatedCancellationFindingProcessor.accept(순회, 쪽)                              — 원천에 나온 회원 = 탐지 항목
    ③ 저장     TransactionTemplate(15초) { record → (대기 · 수신자 ≥ 1) fanOut → markAlerted }       — P1-3 · P2 와 같은 코드
    ④ 전달     커밋 뒤 push
```

- **판정** — 원천이 돌려준 회원(창 안에 취소를 접수한 서로 다른 주문 수 ≥ `min-orders`)은 모두 1 · `WARNING` 이다. 기준은 원천이 이미 적용했고 operations 는 다시 세지 않는다
  (응답의 `canceledOrderCount` 가 하한보다 작으면 계약 위반으로 거절한다). `occurred_at` 은 `lastRequestedAt`(그 회원의 창 안 마지막 취소 접수 시각)이고, 다시 관측할 때 원천 값으로 갱신된다.
- **세는 것** — 결제 후 취소 **접수** 기준이다. order 원천은 클레임 상태를 거르지 않아 **거절(`REJECTED`)된 취소 요청 · 진행 중 · 종결 실패도 접수 한 번으로 센다**
  ("취소 완료 주문 수"가 아니다). 한 주문의 부분 취소 여러 건은 주문 하나로 세고, 결제 전 취소와 반품은 세지 않는다. 표시 설명도 "결제 후 취소를 접수한 회원 · 거절된 접수도 센다"로 쓴다.
- **조회 창** — 취소 클레임 접수 시각 `[관측 − window, 관측 − 1분)`(기본 30일). 1분은 원천 컷오프가 원천 서버 현재 시각을 넘지 않게 하는 시계 여유다. 기준 시간이 없어 창 끝을 당기지 않는다.
  원천 계약 창 상한이 31일이라 `window` 도 31일 이하다. 창 시작은 관측마다 함께 움직인다 — 접수가 창 밖으로 빠지면 회원이 기준 아래로 내려간다.
- **순회** — 원천이 회원 아이디 keyset 이라 시각 커서가 아니라 `AssistantFindingKeysetWalk` 로 읽는다: 첫 쪽 `afterMemberId=0`, 다음 쪽은 직전 쪽 마지막 회원 아이디, 쪽 50명 × 최대 10쪽(고정, 설정 없음).
  응답은 정규형 양의 long 문자열 아이디, 커서보다 큰 엄격한 오름차순, 개수 ≤ 상한 · 잘림이면 정확히 상한, `canceledOrderCount ≥ minOrders`, 창 안 마이크로초 시각만 받고
  그 밖(중복 키 포함)은 계약 위반(`INVALID_RESPONSE` → `SOURCE_UNAVAILABLE`)이다. 원천은 쪽마다 별도 읽기 트랜잭션이라 쪽 사이 스냅숏을 묶지 않는다 — 쪽 사이에 기준을 넘은 회원이
  이미 지난 커서 앞이면 다음 스캔에서 본다.
- **해소 의미 · 완전성** — 끝까지 읽은(마지막 쪽 `truncated=false`) 스캔만 해소를 판정한다. 그때 이번에 보이지 않은 OPEN 은 "기준 아래로 내려감"으로 `RESOLVED` 다
  (접수가 창 밖으로 빠졌거나 원천에서 사라짐) — 회원이 무엇을 고쳤다는 뜻이 아니다. 저장된 `occurred_at`(마지막 관측 때의 마지막 접수 시각)이 창 시작보다 이르면 `RESOLVED` 가 아니라 `EXPIRED` 다.
  10쪽에서 멈추면(`MAX_PAGES`) 회원 아이디 순서라 "어느 시각까지 읽었다"가 성립하지 않으므로 해소를 하나도 판정하지 않는다 — 관측은 `coveredUntil = 창 시작` 인 미완 관측이다
  (`AssistantFindingObservation.incomplete`, 기존 API). 다만 창 시작보다 이른 OPEN 의 `EXPIRED` 는 미완 스캔에서도 기존 규칙대로 일어난다 —
  커서 밖이라 `occurred_at` 이 갱신되지 않은 회원은 여전히 기준 이상이어도 `EXPIRED` 로 닫힐 수 있고(실제 이탈이 아닐 수 있음), 다음 완전 스캔에서 새 회차로 다시 열려 한 번 더 알린다.
- **순회 한계 · 비용** — 쪽 상한 10(최대 500명)은 저장 트랜잭션 계산(쪽 크기 × 쪽 수 ≤ 1,000)과 P1-3 · P2 와 같은 쪽 수 상한이고, 기본 기준(30일에 주문 3건 이상)이면 보통 첫 쪽에서 끝난다.
  500명을 넘으면 매 스캔 `MAX_PAGES` 로 해소가 멈추고 회원 아이디가 큰 회원은 탐지되지 않는다 — 신호는 `assistant_finding_scan_incomplete type=REPEATED_CANCELLATION reason=MAX_PAGES` 와
  스캔 행 `incomplete_reason=MAX_PAGES` 이고, 그때는 `min-orders` 를 올리거나 `window` 를 줄인다.
  **비용**: order 원천에 `claim.created_at` 인덱스가 없어 쪽마다 취소 클레임 전체를 처음부터 다시 집계한다 — 한 스캔의 비용은 대략 **읽은 쪽 수 × 전체 취소 클레임 수**이고,
  스캔 주기(`scan.fixed-delay` 10분)마다 반복된다. 한 쪽이 order 의 읽기 트랜잭션 5초를 넘으면 503 `ORDER_083` → `UNAVAILABLE` 로 그 스캔은 `SOURCE_UNAVAILABLE` 로 끝나고
  결과를 바꾸지 않는다(Feign `repeatedCancellationSourceClient` 읽기 타임아웃은 서버 상한이 먼저 걸리게 7초). 같은 실패가 이어지면 서킷이 열린다. 첫 쪽부터 느려지면 쪽 상한을 낮춰도
  소용이 없으므로 원천의 `idx_claim_type_created_at_order_id` 운영 DDL(§1-5g 한계)이 해법이다.
- **알림** — 종류 `ANOMALY` · `WARNING`, 출처 `ASSISTANT_REPEATED_CANCELLATION`(수신자마다 새 아이디), 링크 `/admin/claims?type=CANCELLATION` 고정(콘솔 취소 클레임 목록, 화면 권한 `ORDER_READ` —
  회원 필터 화면이 없어 회원 아이디를 경로에 넣지 않는다). 제목은 기간 · 하한 · 건수만 — "최근 30일 동안 주문 3건 이상에 결제 후 취소를 접수한 회원 N명을 새로 확인했습니다. 취소 클레임을 확인해 주세요.",
  재알림 "결제 후 취소를 반복 접수한 회원 N명이 아직 기준 이상입니다. …". 회원 아이디 · 이름 · 연락처 · 주문번호 · 금액을 넣지 않는다. 수신자는 같은 스캔에서
  `findRecipients(ORDER_READ)` 로 받은 목록뿐이다(`ORDER_READ` 는 auth 수신자 조회 허용 목록 안). 재알림은 P2 와 같은 규칙이고 기본 꺼짐이다.
- **회원 아이디 취급** — 회원 아이디는 탐지 결과 행의 `source_id` 와 `ORDER_READ` 운영자의 어드민 목록 `sourceId` 에만 남는다. 로그 · 알림 · 외부 AI 입력 · 예외 메시지에 싣지 않는다 —
  원천 응답 검증 실패는 고정 사유(`RepeatedCancellationSourceException.Reason`)만, 스캔 로그는 종류 · 건수 · 쪽 수 · 고정 사유 코드만 남긴다(`RepeatedCancellationMember.toString` 도 아이디를 내지 않는다).
  닫힌(`RESOLVED` · `EXPIRED`) 결과의 보존 기간은 다른 종류와 같이 후속 과제(closed-finding retention)를 따른다 — 그때까지 닫힌 행도 회원 아이디를 담은 채 남는다.
- **권한** — 조회 권한 `ORDER_READ`(콘솔 클레임 화면 권한과 같다, 알림 수신자 권한과도 같다). 컨트롤러 `READ_AUTHORITY` 식에 이미 들어 있어 식은 바뀌지 않는다.
- **원천** — `GET /internal/v1/claims/repeated-cancellation-members?fromInclusive=&cutoffExclusive=&minOrders=&afterMemberId=&limit=`(operations 전용 서비스 토큰, Feign `repeatedCancellationSourceClient`,
  서킷 `order-repeated-cancellations` — 미출고 · 반품 원천 서킷과 나눈다). 요청 전에 계약 밖 인자(1970 이전 · 마이크로초 밖 · 31일 초과 · 컷오프가 지금 뒤 · 하한 2~100 · 커서 음수 · 상한 1~50)를
  `RepeatedCancellationSourceProcessor` 가 막는다. 401 `UNAUTHENTICATED` · 403 `FORBIDDEN` · 그 밖의 4xx(400 `ORDER_082` · `ORDER_198` · `ORDER_199`, 404) `REQUEST_REJECTED` ·
  408 · 429 · 5xx(503 `ORDER_083`) · 서킷 열림 `UNAVAILABLE` 이고 모두 스캔 행 `SOURCE_UNAVAILABLE` 이다. 로그는 `reason=source source_reason=<고정 코드> pages=<n>`.
- **종류별 독립** — 락 · 스캔 행 · 저장 트랜잭션이 종류별이라 order 반복 취소 원천 장애는 이 종류만 `SOURCE_UNAVAILABLE` 로 남기고 다른 종류는 그대로 돈다(거꾸로도 같다).

| 설정 (`operations.assistant.findings.repeated-cancellation.*`) | 기본 | 범위 | 뜻 |
|---------------------------------------------------------------|------|------|----|
| `enabled` | `false` (`OPERATIONS_ASSISTANT_REPEATED_CANCELLATION_ENABLED`) | | 꺼져 있으면 이 스캔이 락도 잡지 않고, 목록의 OPEN 에서 이 종류를 숨긴다. 공통 `scan.enabled` 도 켜야 돈다 |
| `window` | 30일 | 1일~31일, 분 단위 | 취소 접수 시각 조회 창(원천 계약 상한 31일). 알림 제목의 "최근 N일" |
| `min-orders` | 3 | 2~100 | 취소를 접수한 서로 다른 주문 수의 하한(원천 `minOrders`) |
| `reminder-interval` | `0s` | 0 또는 1분~30일 | P2 와 같은 재알림 규칙 |

`min-orders` 를 올리거나 `window` 를 줄이면 새 기준에 못 미치는 OPEN 결과가 다음 완전 스캔에서 `RESOLVED` 로 닫힌다(거꾸로 내리면 새로 열리고 알린다).

- **배포 순서** — ① order 반복 취소 회원 조회(P3-2a)를 모든 order 인스턴스에 배포 → ② 이 operations 를 모든 인스턴스에 배포(플래그 OFF 그대로) →
  ③ 운영자가 `OPERATIONS_ASSISTANT_REPEATED_CANCELLATION_ENABLED=true`(스캔 게이트가 꺼져 있으면 그것도)를 주입하고 재기동한다
  ([deploy-guide.md](deploy-guide.md) "운영 비서 반복 취소 회원 탐지 활성화"). ①이 빠지면 주기마다 404 로 `reason=source source_reason=REQUEST_REJECTED` 와 `SOURCE_UNAVAILABLE` 만 남는다.
- 시험: `RepeatedCancellationFindingProcessorTest`(창 · 하한 · 단계 · 제목 · 재알림 · 기간 문구), `AssistantFindingKeysetWalkTest`(커서 · 잘림 · 쪽 상한 미완 관측 · 계약 위반),
  `RepeatedCancellationSourceProcessorTest`(계약 밖 요청 차단), `RepeatedCancellationSourceClientAdapterTest`(경로 · 질의, 계약 위반 · 중복 키, 상태 코드 사유, 서킷 분리 · 열림, 출력에 회원 아이디 없음),
  `AssistantFindingScanSchedulerFacadeTest`(`ORDER_READ` 수신자 · 건수만 알림, keyset 쪽, 원천 실패 고정 사유, 다른 종류와 독립), `AssistantFindingTypePolicyTest` · `AssistantFindingQueryProcessorTest` ·
  `AssistantFindingAdminControllerTest`(`ORDER_READ` · 알림 여부 · 링크, 역할별 보임), `RepeatedCancellationScanH2Test`(OPEN · 알림 행 · 재실행 무알림, 기준 아래 `RESOLVED` · 창 밖 `EXPIRED`,
  `MAX_PAGES` 무해소 뒤 완전 스캔 해소, order 실패 시 무변경 · 반품 정상, 플래그 OFF, NEVER, 로그에 회원 아이디 없음),
  `AssistantFindingPropertiesTest` · `OperationsServiceApplicationTests`(기본 OFF · 기본값 · 범위).

## 고액 주문

결제가 끝났고 아직 출고 전인데 **결제 금액이 기준 이상인** 주문을 탐지 결과 목록에 올리고 `ORDER_READ` 운영자에게 건수만 알린다. 종류는 `HIGH_VALUE_ORDER`, 원천 아이디는 주문 아이디다.
이상 거래 판정이 아니라 "출고 전에 한 번 살펴볼 주문" 목록이다 — 주문을 막거나 취소하지 않고, 상태를 바꾸지 않으며, AI 를 부르지 않는다. DDL 도 없다.
구조(락 → 수신자 → 원천 순회 → 저장 → 커밋 뒤 전달), keyset 순회, 재알림 규칙은 위 "반복 취소 회원"과 같다. 다른 점만 적는다.

- **판정** — 원천([api-design-guide.md](api-design-guide.md) §1-5i)이 돌려준 주문은 모두 1 · `WARNING` 이다. 결제 금액(배송비 포함)을 그 주문 통화의 기준과 비교하는 일은 원천이 끝냈고,
  응답에 금액이 없어 operations 는 다시 보지 않는다. 원화와 달러를 섞어 비교하지 않는다.
- **조회 창** — 주문 생성 시각 `[관측 − lookback, 관측 − 1분)`(기본 31일). `occurred_at` 은 주문 생성 시각이다.
- **닫힘** — 출고되거나 취소가 접수된 주문은 원천에서 빠져 다음 완전 스캔에서 `RESOLVED`, 생성된 지 `lookback` 이 지난 주문은 `EXPIRED` 다. 기준 금액을 올려도 기준에 못 미치는 결과가 `RESOLVED` 로 닫힌다.
  취소 접수가 거절되거나 부분 취소가 정리돼 출고 전 상태로 돌아오면 다시 열리고 다시 알린다 — 금액은 주문 시점 값이라 부분 환불 뒤 남은 금액이 기준 아래여도 마찬가지다.
- **쪽 상한** — 50건 × 10쪽 고정(500건). 넘으면 `MAX_PAGES` 로 해소를 판정하지 않고 아이디가 큰(최근) 주문이 빠진다. `assistant_finding_scan_incomplete type=HIGH_VALUE_ORDER` 가 이어지면 기준 금액을 올린다.
- **알림** — `ANOMALY` · `WARNING`, 출처 `ASSISTANT_HIGH_VALUE_ORDER`. 제목은 "결제 금액이 기준 이상인 출고 전 주문 N건을 새로 확인했습니다. 출고 전에 주문을 확인해 주세요.",
  재알림은 "기준 금액 이상인 출고 전 주문 N건이 아직 남아 있습니다. …"이다. 주문 목록에 금액 필터가 없어 링크는 탐지 결과 목록 `/admin/assistant/findings?type=HIGH_VALUE_ORDER` 이고,
  목록의 각 행이 주문 상세 `/admin/orders/{orderId}` 를 연다. 주문번호 · 금액 · 기준 금액 · 회원은 제목 · 로그 · 예외에 넣지 않는다.
- **원천 호출** — Feign `highValueOrderSourceClient`(연결 2초 · 읽기 7초), 서킷 `order-high-value-orders`, 락 `operations-assistant-finding-scan-high-value-order`. 실패하면 스캔 행에 `SOURCE_UNAVAILABLE` 만 남기고
  결과를 바꾸지 않으며, 다른 종류의 스캔을 막지 않는다. 사유 코드는 반복 취소 회원과 같다(400 `ORDER_084` 는 `REQUEST_REJECTED`, 503 `ORDER_085` 는 `UNAVAILABLE`).

| 설정 (`operations.assistant.findings.high-value-order.*`) | 기본 | 범위 | 뜻 |
|----------------------------------------------------------|------|------|----|
| `enabled` | `false` (`OPERATIONS_ASSISTANT_HIGH_VALUE_ORDER_ENABLED`) | | 공통 `scan.enabled` 도 켜야 돈다. 꺼져 있으면 목록의 OPEN 에서 이 종류를 숨긴다 |
| `lookback` | 31일 | 1일~31일, 분 단위 | 주문 생성 시각 조회 기간 |
| `min-krw-amount` | 1000000 | 1 이상 | 원화 주문의 기준 금액(원) |
| `min-usd-amount` | 100000 | 1 이상 | 달러 주문의 기준 금액(**센트** — 100000 은 1,000달러) |
| `reminder-interval` | `0s` | 0 또는 1분~30일 | 남은 건 재알림 간격(0 이면 없음) |

- **배포 순서** — order 먼저, operations 다음, 플래그는 운영자가 켠다([deploy-guide.md](deploy-guide.md) "운영 비서 고액 주문 탐지 활성화").
- 시험: order `HighValueOrderReviewQueryTest` · `HighValueOrderReviewInternalControllerTest` · `HighValueOrderReviewH2Test` · `HighValueOrderReviewPostgresTest`(통화별 하한 경계 · 상태 · 창 · keyset),
  operations `HighValueOrderFindingProcessorTest` · `HighValueOrderSourceProcessorTest` · `HighValueOrderSourceClientAdapterTest` · `HighValueOrderScanH2Test`(알림 · 해소 · 만료 · 쪽 상한 · 원천 실패 · 꺼짐)와
  종류 공통 시험(`AssistantFindingScanSchedulerFacadeTest` · `AssistantFindingTypePolicyTest` · `AssistantFindingPropertiesTest`).

## 같은 배송지 여러 계정

최근 기간에 **서로 다른 계정 여러 개가 같은 배송지로 결제한** 주문이 있으면 그 배송지마다 탐지 결과 하나를 올리고 `ORDER_READ` 운영자에게 건수만 알린다.
종류는 `SHARED_SHIPPING_ADDRESS`, 원천 아이디는 그 배송지의 **대표 주문** 아이디(창 안 가장 작은 주문 아이디)다.
**부정 거래 판정이 아니다** — 가족 · 회사 · 기숙사도 걸리므로 사람이 살펴볼 목록이다. 주문을 막거나 취소하지 않고, 상태를 바꾸지 않으며, AI 를 부르지 않는다. DDL 도 없다.
구조(락 → 수신자 → 원천 순회 → 저장 → 커밋 뒤 전달), keyset 순회, 재알림 규칙은 위 "반복 취소 회원"과 같다. 다른 점만 적는다.

- **개인정보** — 배송지 비교는 order-service 의 DB 질의 안에서 끝난다. 배송지 · 우편번호 · 받는 분 이름 · 연락처와 그 해시 · 파생값, 회원 아이디는 operations 로 오지 않고 탐지 결과 · 알림 · 로그 · 예외 어디에도 없다.
  운영자는 목록 행의 링크로 대표 주문 상세를 연다 — 그 화면에서도 받는 분 이름 · 연락처 · 상세 주소 · 배송 메모는 **가려진 채** 보인다.
- **하한은 3부터** — 2 를 받으면 운영자가 본인 계정 하나로 주소를 넣어 가며 화면에서 가려진 다른 고객의 상세 주소를 맞혀 볼 수 있다. 원천(order)과 설정 모두 2 를 거절한다.
- **판정** — 원천([api-design-guide.md](api-design-guide.md) §1-5j)이 돌려준 묶음은 모두 1 · `WARNING` 이다. 같은 배송지인지(국가 · 우편번호 · 기본 · 상세 주소 · 도시 · 주/도, 대소문자와 공백 무시)와
  하한 판정은 원천이 끝냈고, operations 는 계정 수가 하한 이상인지만 다시 본다(어기면 계약 위반으로 원천 실패).
- **조회 창** — 주문 생성 시각 `[관측 − window, 관측 − 1분)`(기본 30일). `occurred_at` 은 그 배송지의 마지막 주문 생성 시각이며 관측마다 갱신한다. 결제가 확인된 적 있는 주문만 세고 결제 대기 · 만료 · 취소 완료는 세지 않는다.
- **닫힘** — 계정 수가 기준 아래로 내려가면 다음 완전 스캔에서 `RESOLVED`, 관측 사이에 마지막 주문까지 창을 벗어났으면 `EXPIRED` 다. 주문은 하나씩 창을 벗어나므로
  시간이 지나 계정 수가 줄어든 경우도 마지막 주문이 아직 창 안에 있어 대개 `RESOLVED` 다. **`RESOLVED` 는 문제가 풀렸다거나 누가 고쳤다는 뜻이 아니다.**
- **한 번에 읽기** — 스캔마다 원천을 한 번만 불러 최대 500묶음을 읽는다(고정, 저장 상한 1,000 이하). 원천이 부를 때마다 창 안 주문 전체를 묶으므로 다른 종류처럼 50 × 10쪽으로 나누면 같은 집계를 열 번 한다.
  500묶음을 넘으면 `MAX_PAGES` 로 해소를 판정하지 않고 대표 주문 아이디가 큰 묶음이 빠진다. `assistant_finding_scan_incomplete type=SHARED_SHIPPING_ADDRESS` 가 이어지면 `min-members` 를 올리거나 `window` 를 줄인다.
- **알림** — `ANOMALY` · `WARNING`, 출처 `ASSISTANT_SHARED_ADDRESS`(출처 종류 32자 상한). 제목은 "최근 30일 동안 계정 3개 이상이 함께 쓴 배송지 N곳을 새로 확인했습니다. 주문을 확인해 주세요.",
  재알림은 "여러 계정이 함께 쓰는 배송지 N곳이 아직 기준 이상입니다. 주문을 확인해 주세요."다. 주문 목록에 배송지 필터가 없어 링크는 탐지 결과 목록 `/admin/assistant/findings?type=SHARED_SHIPPING_ADDRESS` 이고,
  목록의 각 행이 대표 주문 상세 `/admin/orders/{orderId}` 를 연다.
- **원천 호출** — Feign `sharedShippingAddressSourceClient`(연결 2초 · 읽기 7초), 서킷 `order-shared-shipping-addresses`, 락 `operations-assistant-finding-scan-shared-shipping-address`. 실패하면 스캔 행에 `SOURCE_UNAVAILABLE` 만 남기고
  결과를 바꾸지 않으며, 다른 종류의 스캔을 막지 않는다. 사유 코드는 반복 취소 회원과 같다(400 `ORDER_086` 은 `REQUEST_REJECTED`, 503 `ORDER_087` 은 `UNAVAILABLE`).

| 설정 (`operations.assistant.findings.shared-shipping-address.*`) | 기본 | 범위 | 뜻 |
|-----------------------------------------------------------------|------|------|----|
| `enabled` | `false` (`OPERATIONS_ASSISTANT_SHARED_SHIPPING_ADDRESS_ENABLED`) | | 공통 `scan.enabled` 도 켜야 돈다. 꺼져 있으면 목록의 OPEN 에서 이 종류를 숨긴다 |
| `window` | 30일 | 1일~31일, 분 단위 | 주문 생성 시각 조회 기간. 알림 제목에 쓴다 |
| `min-members` | 3 | 3~100 | 한 배송지의 서로 다른 계정 수 하한 |
| `reminder-interval` | `0s` | 0 또는 1분~30일 | 남은 묶음 재알림 간격(0 이면 없음) |

한계:

- 가족 · 회사 · 기숙사 · 배송 대행지처럼 정상적으로 함께 쓰는 배송지도 걸린다. 알려진 배송지를 빼는 기능은 없다.
- **대표 주문이 바뀌면 새 결과가 된다** — 대표 주문이 창 밖으로 빠지거나 취소 완료되면 다음 주문이, 더 앞선(아이디가 작은) 주문이 늦게 결제되면 그 주문이 대표가 된다.
  이전 결과는 `RESOLVED` 로 닫히고 새 결과로 다시 알린다. 같은 배송지에 주문이 이어지면 되풀이될 수 있다.
- 잘린 스캔(`MAX_PAGES`)이 이어지면 아무것도 닫지 않으므로, 그 사이 대표가 바뀐 배송지는 이전 대표의 결과가 `OPEN` 으로 남아 **같은 배송지가 두 번 보일 수 있다**. 끝까지 읽은 다음 스캔에서 이전 결과가 닫힌다.
- 묶음 기준에 상세 주소가 들어가므로, 탐지 결과는 화면에서 가려진 값에 대해 "여러 계정의 **상세 주소까지 같다**"는 사실을 알려 준다. 하한 3 은 이를 이용해 상세 주소를 맞혀 보기 어렵게 할 뿐,
  계정을 여러 개 쓰는 경우까지 막지는 못한다.
- 표기가 다른 주소(도로명/지번, 약어)는 같은 곳으로 보지 못한다.
- 원천은 부를 때마다 창 안 주문 전체를 묶는다. 창 안 주문이 100만 건이면 읽기 제한 5초에 가깝다 — 실측과 켜기 전 확인은 [deploy-guide.md](deploy-guide.md) 활성화 절.

- **배포 순서** — order 먼저, operations 다음, 플래그는 운영자가 켠다([deploy-guide.md](deploy-guide.md) "운영 비서 같은 배송지 여러 계정 탐지 활성화").
- 시험: order `SharedShippingAddressGroupQueryTest` · `SharedShippingAddressGroupInternalControllerTest` · `SharedShippingAddressGroupH2Test` · `SharedShippingAddressGroupPostgresTest`(회원 수 · 주소 비교 · 상태 · 창 · keyset · 비노출),
  operations `SharedShippingAddressFindingProcessorTest` · `SharedShippingAddressSourceProcessorTest` · `SharedShippingAddressSourceClientAdapterTest` · `SharedShippingAddressScanH2Test`(알림 · 해소 · 만료 · 대표 교체 · 500묶음 상한 · 원천 실패 · 꺼짐)와
  종류 공통 시험(`AssistantFindingScanSchedulerFacadeTest` · `AssistantFindingTypePolicyTest` · `AssistantFindingPropertiesTest`).

## 결제 실패 급증

최근 기간에 **결제 승인 실패가 통화별 기준 이상이면** 그 통화마다 탐지 결과 하나를 올리고 대표 관리자(ADMIN · OWNER)에게 알린다. 종류는 `PAYMENT_FAILURE_SPIKE` 다.
읽기 전용이다 — 결제 · 주문 상태를 바꾸지 않고 PG 와 AI 를 부르지 않는다. DDL 도 없다. 기존 결제 이상 알림([anomaly-notifications.md](anomaly-notifications.md))은 결과 미확정 · 처리 정체처럼
멈춘 결제를 세고 `FAILED` 는 세지 않는다. 그래서 한 결제를 동시에 세지는 않지만, `UNKNOWN` 이 재조회로 `FAILED` 로 확정되면 결제 이상 알림에 이어 급증 알림이 갈 수 있다.
구조(락 → 수신자 → 원천 → 저장 → 커밋 뒤 전달)와 재알림 규칙은 위 종류들과 같다. 다른 점만 적는다.

- **원천** — payment 결제 승인 결과 집계([api-design-guide.md](api-design-guide.md) §1-5k)를 한 번 읽는다. 통화별 건수라 쪽이 없고 순회도 하지 않는다. 읽기에 성공하면 언제나 완전 스캔이다.
- **집계 창** — 마지막 승인 요청 시작 시각 `[관측 − window, 관측 − 1분)`(기본 1시간).
- **판정** — 통화마다 따로 본다. `실패 주문 수 >= min-failed-orders` 이고 `실패 × 100 >= min-failure-rate-percent × (실패 + 승인)` 이면 1 · `WARNING` 이다(정수 계산, 반올림 없음).
  통화를 합치지 않는 이유는 원화(국내 카드 · 간편결제)와 달러(해외 PayPal)가 다른 PG 계약이라 한쪽 장애가 다른 쪽 거래량에 묻히기 때문이다.
- **원천 아이디** — 결제 · 주문 아이디가 아니라 통화의 **고정 값**이다: KRW `1`, USD `2`. 통화가 늘면 `PaymentFailureSpikeFindingProcessor.sourceId` 의 switch 가 컴파일되지 않는다. 이미 쓴 값은 바꾸지 않는다.
  `occurred_at` 은 창 안 마지막 실패 시도의 승인 요청 시작 시각이며 관측마다 갱신한다.
- **유지** — 이미 열린 통화는 여는 기준의 **절반**까지 열린 채로 둔다: `실패 주문 수 >= ceil(min-failed-orders ÷ 2)` 이고 `실패 × 200 >= min-failure-rate-percent × (실패 + 승인)`(기본 5건 · 25%).
  둘 중 하나라도 절반 아래면 닫는다. 기준 근처에서 10건 → 9건 → 10건으로 오르내릴 때마다 닫혔다 열리며 되풀이해 알리지 않게 하려는 고정 규칙이고 설정이 아니다. 유지 중인 관측은 같은 회차의 일반 관측이라 새 알림이 없다.
  열린 통화는 원천을 읽은 뒤 이 종류의 OPEN 만 짧은 읽기 전용 트랜잭션으로 읽는다(`AssistantFindingStateProcessor.findOpenSourceIds`). 읽지 못하면 닫지도 알리지도 않고 `reason=storage` 만 남긴 뒤 다음 주기를 기다린다.
- **닫힘** — 실패가 멎거나 유지 기준 아래로 내려가면 다음 스캔에서 `RESOLVED` 다. 저장 경계는 `occurred_at` 이 관측 창보다 이르면 `EXPIRED` 로 닫으므로, 집계 창(1시간)을 그대로 관측 창으로 쓰면
  끝난 급증이 "창을 벗어나 모른다"로 닫힌다. 원천이 통화별 현재 값을 통째로 주어 보이지 않으면 끝난 것이 확실하므로 관측 창의 시작은 **관측 − 31일 고정**으로 둔다(설정 아님).
  스캔이 31일 넘게 멈춘 뒤의 첫 관측만 `EXPIRED` 가 될 수 있다. 다시 급증하면 같은 행이 새 회차로 열려 다시 알린다.
- **알림** — `ANOMALY` · `WARNING`, 출처 `ASSISTANT_PAYMENT_FAILURE_SPIKE`. 제목은 통화 · 기간 · 기준만 담는다: "최근 1시간 동안 원화 결제의 승인 실패가 기준(실패 주문 10건 · 실패율 50%) 이상입니다. 결제 목록을 확인해 주세요."
  두 통화가 함께 새로 걸리면 "원화 · 달러"다. 재알림은 유지 기준으로 남아 있을 수 있어 기준을 말하지 않는다: "… 승인 실패가 아직 가라앉지 않았습니다. 결제 목록을 확인해 주세요."
  수신자 조회 실패로 미뤄진 통화가 유지 구간에 있으면, 같은 주기에 새로 열린 다른 통화도 이 문구로 함께 알린다.
  열릴 때 수신자를 읽지 못해 미뤄진 알림도 그 사이 여는 기준 아래로 내려갔으면 이 문구로 나간다. 실제 건수 · 비율 · 결제 아이디 · 결제키 · 주문 · 회원 · 금액 · PG 메시지는 제목 · 로그 · 예외에 없다.
- **권한 · 수신자 · 링크** — 조회 권한은 `SETTLEMENT_READ`(결제 화면 권한)이고, 알림은 운영자 권한별 조회가 아니라 **대표 관리자 조회**(`AdminNotificationRecipientProcessor`, auth `admin-notification-recipients`)로 보낸다.
  운영자 권한별 조회의 허용 목록에 `SETTLEMENT_READ` 를 넣지 않는 기존 결정을 지킨다. 행 링크와 알림 링크는 모두 `/admin/payments?status=FAILED` 다.
- **원천 호출** — Feign `paymentApprovalOutcomeSourceClient`(연결 2초 · 읽기 3초), 서킷 `payment-approval-outcomes`, 락 `operations-assistant-finding-scan-payment-failure-spike`. 응답이 계약과 다르면
  (모르는 통화 · 중복 · 순서 · 음수 · 둘 다 0 · 시각 불일치) 원문 없이 `INVALID_RESPONSE` 로 닫는다. 실패하면 스캔 행에 `SOURCE_UNAVAILABLE` 만 남기고 결과를 바꾸지 않으며, 다른 종류의 스캔을 막지 않는다.

| 설정 (`operations.assistant.findings.payment-failure-spike.*`) | 기본 | 범위 | 뜻 |
|----------------------------------------------------------------|------|------|----|
| `enabled` | `false` (`OPERATIONS_ASSISTANT_PAYMENT_FAILURE_SPIKE_ENABLED`) | | 공통 `scan.enabled` 도 켜야 돈다. 꺼져 있으면 목록의 OPEN 에서 이 종류를 숨긴다 |
| `window` | 1시간 | 15분~24시간, 분 단위 | 집계 창 길이. 알림 제목에 쓴다. 창 끝이 관측보다 1분 이르므로 기본 스캔 간격(10분)과 같으면 주기마다 1분이 어느 창에도 들지 않아 하한이 15분이다. **`scan.fixed-delay` 를 늘리면 `window` 도 그보다 1분 넘게 길어야 한다**(기동 때 검사하지 않는다) |
| `min-failed-orders` | 10 | 2~10000 | 통화별 실패 주문 수 하한(여는 기준). 유지는 절반(올림) |
| `min-failure-rate-percent` | 50 | 1~100 | 통화별 실패율 하한(%, 여는 기준). 유지는 절반 |
| `reminder-interval` | `0s` | 0 또는 1분~30일 | 이어지는 급증 재알림 간격(0 이면 없음) |

한계:

- **조회 시점의 상태**를 센다. 미확정(`UNKNOWN`) 결제가 나중에 실패로 확정되거나 실패가 늦은 승인으로 바뀌면 같은 창의 수가 달라진다. 승인 응답이 오지 않는 장애는 `UNKNOWN` 이라 이 종류가 아니라 결제 이상 알림이 알린다.
- 한도 초과 · 잔액 부족처럼 **고객 사유로 거절된 실패도 센다**. 실패 코드로 가르지 않으므로 PG 장애 판정이 아니다.
- 실패한 뒤 다시 결제해 성공한 주문은 **실패와 승인 양쪽에 센다**. 그래서 분모(실패 + 승인)는 주문 수보다 클 수 있고 실패율은 주문 기준 비율보다 낮게 나온다.
  기본 50% 는 "실패 주문 수 ≥ 승인 주문 수"와 같다 — 실패한 주문이 모두 재시도로 성공해도 그 사이 다른 주문이 없으면 울릴 수 있다.
- **직전 정상 거래가 많으면 늦게 울린다.** 창 안의 승인이 빠져나가야 비율이 오른다. 기본값에서 거래가 고르게 들어오다 전부 실패로 바뀌면 약 31~41분(스캔 간격 포함), 직전에 승인이 몰렸으면 최대 약 1시간 10분(스캔 간격 포함) 걸린다.
- **결제수단 하나만 장애면** 같은 통화 다른 수단의 승인에 묻혀 비율이 기준에 못 미칠 수 있다. 수단별로 나누지 않는다.
- **승인 거절로 끝난 시도(`FAILED`)만 센다.** PG 연결 실패 · 서킷 열림 · 401(키 설정 오류)처럼 승인 요청이 처리되지 않아 `READY` 로 되돌아간 시도와 그 뒤 `ABORTED` 로 정리된 시도,
  승인 요청 전 결제창 단계의 실패 · 이탈은 세지 않는다. PG 연결이나 키가 통째로 막힌 장애는 이 종류로 드러나지 않는다.
- **달러는 아직 나오지 않는다.** 지금은 결제를 원화로만 만든다(`Payment.ready` 가 KRW 가 아니면 거절). USD 판정은 해외 결제가 열리면 그대로 동작한다.
- 거래가 적으면 전부 실패해도 `min-failed-orders` 에 못 미쳐 탐지되지 않는다. 거래량에 맞춰 하한이나 기간을 조정한다.

- **배포 순서** — payment 먼저, operations 다음, 플래그는 운영자가 켠다([deploy-guide.md](deploy-guide.md) "운영 비서 결제 실패 급증 탐지 활성화").
- 시험: payment `PaymentApprovalOutcomeQueryContract`(H2 · PG), operations `PaymentFailureSpikeFindingProcessorTest`(건수 · 비율 경계 · 유지 경계 · 통화별 독립 · 제목) · `PaymentApprovalOutcomeSourceProcessorTest` ·
  `PaymentApprovalOutcomeSourceClientAdapterTest`(계약 위반) · `PaymentFailureSpikeScanH2Test`(알림 · 유지 · 해소 · 재발 · 원천 실패 · 꺼짐) · `AdminNotificationRecipientProcessorTest` 와
  종류 공통 시험(`AssistantFindingScanSchedulerFacadeTest` · `AssistantFindingTypePolicyTest` · `AssistantFindingPropertiesTest`).
