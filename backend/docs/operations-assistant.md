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
저장소·트랜잭션 조회 실패는 503(`OPERATIONS_ASSISTANT_501`)이다. 응답에 `Cache-Control: no-store`를 적용한다.

200 응답의 `dataBody`에는 문자열 `questionId`, 상태 메타데이터 `status`(`code`, `name`, `description`), `retryScheduledAt`, `source`가 있다.
확인된 `source`는 기간·시간대·통화·문자열 원천 작업 ID, 원천 상태와 선택적인 재시도 시각 및 `evidence`를 담는다. 성공한 질문의 저장 입력이 유효하지 않으면 `source`는 null이다.
근거는 `AVAILABLE`, `PARTIAL`, `UNVERIFIED`로 제공한다. 확인된 근거에는 문자열 리포트 ID, 생성 시각, 일별 순매출과 기간 합계가 있다.
`UNVERIFIED`에서는 `reportId`, `generatedAt`, `periodNetSales`가 null이고 `dailyNetSales`는 빈 배열이다.
금액은 `{amount, currency}`로 표현한다. 확정된 0원도 객체로 제공하며, 부분 관측에서 합계는 null이다.
질문이나 원천이 대기·실행 중이면 해당 단계의 상태만 표시한다. 검증된 원천에서만 금액을 제공한다. 작업 원문·오류 원문·내부 실행 정보는 응답에 포함하지 않는다.

정기 매출 리포트 상태를 읽는 #1394 홈 화면은 기존 리포트 API를 사용한다.
질문 접수 API와 작업 등록·실행, 공용 Job 가시성 및 결과 보관 정책은 후속 범위다.
