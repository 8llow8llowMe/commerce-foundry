# Frontend Architecture

## 1. 모노레포

pnpm workspace + Turborepo. 앱 둘과 패키지 넷이다.

| 패키지 | 의존해도 되는 것 | 의존하면 안 되는 것 |
|--------|------------------|---------------------|
| `@cf/api-client` | 표준 Web API(`fetch`, `Request`, `Response`) | React, Next, 다른 `@cf/*` |
| `@cf/ui` | React | Next, `@cf/api-client`, 브랜드 |
| `@cf/sanitize` | `sanitize-html` | React, Next, 다른 `@cf/*` |
| `@cf/theme-<brand>` | `@cf/ui`(타입) | 앱 |
| `apps/*` | 위 전부 | 다른 앱 |

- 패키지는 빌드하지 않는다. TS 소스를 `exports` 로 내보내고 앱이 `transpilePackages` 로 소비한다.
- 공유 의존성 버전은 `pnpm-workspace.yaml` 의 `catalog:` 에만 적는다.
- lint·format·test 는 루트에서 한 번에, typecheck·build·dev 는 turbo 로 패키지별로 돈다.
- TypeScript 는 6.0.x, ESLint 는 9.x 로 고정한다. typescript-eslint 가 TS 7 을, eslint-config-next 플러그인이 ESLint 10 을 아직 지원하지 않는다.

## 2. 요청 흐름 (BFF)

```text
[Client Component] apiFetch('/api/v1/...')        같은 origin
      ↓
[apps/*/src/app/api/[...path]/route.ts]            createProxyHandler (@cf/api-client/server)
  - /api/v1/** 만 전달, 그 외 BFF_001 404
  - Content-Type · Accept · Accept-Language · Idempotency-Key 만 전달
  - X-Forwarded-For 는 브라우저 값을 버리고 클라이언트 IP 한 값으로 덮어쓴다(아래 클라이언트 IP)
  - access 쿠키 → Authorization: Bearer (클라이언트가 보낸 Authorization 은 버린다)
  - POST · PUT · PATCH · DELETE 는 같은 origin 요청만 받는다(아래 CSRF), 아니면 BFF_003 403
  - access 쿠키 없음 + refresh 쿠키 → 보내기 전에 재발급 → 새 토큰으로 1회 (토큰 없는 첫 요청을 만들지 않는다)
  - 401 + refresh 쿠키 → 재발급 1회 → 새 쿠키 → 원 요청 1회 재시도 (재발급 결과별 처리는 §3)
  - 401 + 재발급 거절 또는 refresh 쿠키 없음 → GET 만 토큰 없이 1회 더 (끝난 세션, 아래. 어드민은 하지 않는다)
  - 게이트웨이 Set-Cookie 는 버린다. 연결 실패는 BFF_002 503
  - 그 밖의 상태(429 + Retry-After 포함)는 재발급 · 재시도 없이 그대로 중계한다
      ↓
[API Gateway :8000] → 서비스

[Server Component] serverFetch(...)                게이트웨이 직접 호출. 재발급하지 않는다(401 → 로그인으로).
                                                  스토어프론트의 공개 조회는 `publicRead` 로 토큰 없이 한 번 다시 부른다(api-client.md §1)
```

- 브라우저는 게이트웨이를 직접 부르지 않으므로 운영 게이트웨이 CORS 가 필요 없다.
  어드민 이미지 · 영상 업로드의 presigned 스토리지 PUT 은 쿠키 없이 스토리지로 직접 전송한다(§9 "이미지 업로드"). CORS 는 스토리지 쪽 설정이다(#451, 영상 PUT 에도 필요하다).
  상품 CSV 사전 검증(#19)은 BFF를 통해 로그인 계정의 결과 다운로드 권한을 확인하고 짧게 유효한 서명 URL을 발급받는다.
  브라우저는 그 URL로 정제 결과 JSON을 첨부파일로 내려받는다. 애플리케이션은 URL을 화면에 표시하거나 브라우저 저장소에 보관하지 않는다.
  카페24 상세 이미지의 확인 주소(#678)도 BFF 로 발급받고, 이미지는 `<img>` 가 비공개 저장소에서 바로 GET 한다. 일반 이미지 요청이라 저장소 CORS 도 어드민 CSP 변경도 필요 없다.
  확인 주소는 60초짜리 접근 권한이다. 컴포넌트 메모리에만 두고 저장 · 표시 · 서버 렌더(`serverFetch` · 서버 액션 · `next/image`)에 쓰지 않는다(§9 "카페24 상세 이미지").
  어드민 브랜드 이미지 업로드(#601)는 **PNG 바이트를 본문 그대로 BFF 로** 보낸다(`Content-Type: image/png`, 1 MiB 이하).
  BFF 는 본문을 버퍼링해 넘기므로(재시도용) 화면이 크기를 먼저 막고, 앞단 프록시를 두면 같은 본문 한도를 둔다(§9 "브랜드 이미지").
- 401 은 인증 단계 거절이라 서버가 처리하지 않았다. 쓰기 요청도 재발급 후 1회 재시도가 안전하다.
- 같은 refresh 토큰의 동시 재발급은 인스턴스 안에서 한 번으로 합친다. 성공 결과는 30초(`REISSUE_GRACE_MS`) 동안
  같은 옛 refresh 토큰에 다시 내준다 — 브라우저가 새 쿠키를 반영하기 전에 옛 쿠키로 온 요청(병렬 요청·다른 탭)이
  회전된 refresh 로 재발급을 시도해 로그아웃되는 것을 막는다. 다른 인스턴스로 간 같은 refresh 는 BE 가 30초 유예 안에 3회까지 새 토큰을 내준다(PR #99, 넷째는 AUTH_012 로 family 폐기).
- **세션이 끝난 401 은 GET 만 토큰 없이 한 번 다시 보낸다(#1944).** 게이트웨이는 공개 경로여도 막힌 토큰을 401 로 거절하므로, 그대로 두면 비회원도 볼 수 있는
  상품 목록이 로그인 안내로 끝난다. 재발급이 거절되면 두 쿠키를, refresh 쿠키가 처음부터 없으면 access 쿠키만 지운다 —
  그사이 다른 탭이 로그인했어도 새 refresh 가 남아 다음 요청이 재발급한다. 다시 보낸 답도 401 이거나 연결에 실패하면 처음 받은 401 을 준다.
  쓰기 요청은 다시 보내지 않고, 비회원 상담 자격도 붙이지 않는다. 재발급의 일시 장애는 끝난 세션이 아니다(503, 쿠키 유지).
  refresh 쿠키를 쓰지 않는 어드민은 401 을 그대로 중계한다.
- 일반 프록시는 쓰지 않는 응답 본문을 `await body.cancel()` 로 버리지 않는다. Next 는 `signal` 없이 부른 GET 의 응답 본문을 둘로 갈라 주므로 한쪽만 취소하면 끝나지 않고 요청이 멈춘다. 기다리지 않고 읽어 비운다(`discardBody`). POST 와 `signal` 을 준 GET 은 갈라지지 않는다.
- 재발급이 성공한 뒤 재시도가 연결 실패해도 새 쿠키는 심는다(회전된 refresh 토큰을 잃지 않는다).
- **access 쿠키가 없고 refresh 만 있으면(access 쿠키 만료) 보내기 전에 재발급한다(#134).** 토큰 없이 보내 401 을 받고 재발급하면
  그 첫 요청이 게이트웨이에서 비로그인(IP 단위) 요청 제한에 세이고, 버킷이 비면 401 대신 429 를 받아 재발급 경로를 못 탄다.
  재발급 결과별로: 성공 → 새 토큰으로 1회 보내고 새 쿠키(그 응답이 401 이어도 다시 재발급하지 않는다), 거절 → 쿠키를 지우고 토큰 없이 보낸다
  (공개 조회는 그대로 되고 회원 API 는 401), 일시 장애 → 보내지 않고 BFF_002 503. 동시 요청은 위의 재발급 합치기를 그대로 탄다.

### 운영 비서 질문 결과 (#225)

- 콘솔의 `/assistant/questions/{questionId}`는 발급된 질문 ID의 결과를 같은 출처 BFF의 단건 GET으로 읽는다.
  `REPORT_READ` 화면 진입 규칙을 적용하고, #1403의 서버 인가가 현재 권한과 요청자를 확인한다.
  홈의 질문 접수가 성공하면 이 화면으로 이동한다(아래 질문 접수).
- 질문과 저장 리포트 원천의 진행 상태를 각각 표시한다. 부분 근거는 확인된 날짜만 표시하고 기간 합계는 확인 불가로 표시한다.
  탭이 보이는 동안 질문이 `QUEUED`, `RUNNING`, `RETRY_WAITING`으로 조회되면 응답을 받은 뒤 3초 후에 같은 질문을 다시 읽는다.
  자동 조회와 수동 조회는 한 번에 하나만 실행한다. 질문 종료, 계약에 맞지 않는 응답, 조회 실패, 404, 401, 403에서는 자동 조회를 멈춘다.
  다시 조회 버튼으로 같은 질문을 읽을 수 있다. 재조회 중과 탭을 벗어날 때는 이전 근거와 결과 링크 복사 버튼을 지운다.
  질문이 바뀌거나 화면을 떠나면 예약과 진행 중인 요청을 취소한다. 탭에 돌아오면 현재 세션으로 같은 결과를 다시 읽는다.
  다른 문서로 이동하면 `pagehide`에서 이전 결과를 지운다. 뒤로/앞으로 캐시에서 돌아오면 `pageshow`의 `persisted`와 탭 표시 상태를 확인하고 현재 세션으로 같은 결과를 한 번 다시 읽는다.
  404는 단일 안내를 사용한다.
- 질문이 `SUCCEEDED`이고 근거가 `AVAILABLE`이며 서버의 기간 순매출이 있을 때만 근거 위에 답 문장을 둔다(#224 P4-2, `questionAnswerOf`).
  문장은 기간 · 날짜 · 통화와 서버 합계를 `formatAdminMoney`로 표시만 한다. 일별 값을 더하지 않으며, 그 밖의 상태에서는 답 문장을 만들지 않는다.

### 운영 비서 탐지 결과 목록 (#224)

- 콘솔의 `/assistant/findings`는 BE `GET /api/v1/admin/assistant/findings`를 클라이언트 `apiFetch`로 읽는다. 주소(상태 · 종류 · 페이지)가 조건의 정본이고 한 쪽 20건, 자동 조회는 없다.
- 진입 권한은 `FULFILLMENT_READ` · `ORDER_READ` · `SETTLEMENT_READ` 중 하나다(아래 역할별 메뉴의 any-of). 보이는 종류는 서버가 권한별로 거른다.
- 종류 · 심각도는 서버 `name`을 쓰고 `description`을 title로 단다(표에 상태 열은 없다). `name`이 비어도 코드 값은 보이지 않는다 — 아는 종류는 화면의 이름, 모르는 종류는 "기타 탐지"다.
- `sourceId`는 번호로 표시하지 않는다(결제 결과 미확정은 PG 주문번호와 같은 값이다). 결제 실패 급증(`PAYMENT_FAILURE_SPIKE`)의 `sourceId`는 통화의 고정 값(1 원화 · 2 달러)이라 종류 옆에 통화 이름으로 붙인다. 모르는 값이면 붙이지 않는다.
- BE `AssistantFindingType`에 종류가 늘면 `FINDING_TYPES` · `FINDING_TYPE_LABELS`에 더해야 조건에서 고를 수 있다. 더하기 전에도 목록에는 서버 `name`으로 보인다.
- 업무 화면 링크는 `linkPath`를 `consolePathOf`로 바꾸고, 지금 역할로 들어갈 수 없는 화면이면 링크를 두지 않는다. 링크 이름에는 발생 시각을 붙여 행을 구분한다.
- 정렬은 탐지 결과 행 생성순이므로 이번 회차 첫 탐지 시각을 함께 보여 준다. 닫힌 시각 열은 `RESOLVED` · `EXPIRED`에서만 보인다.

### 운영 비서 질문 접수 (#225)

- 홈의 "새 질문 접수"는 `POST /api/v1/admin/assistant/questions`(정본 `backend/docs/operations-assistant.md` 어드민 질문 접수)를 부른다.
  `REPORT_READ`(ADMIN·OWNER·MANAGER)가 확인된 역할에만 폼을 보이고, 권한이 없는 역할에는 짧은 권한 안내를, 역할이나 회원 ID를 읽지 못하면 다시 로그인 링크를 둔다(`HomeAssistantQuestionEntry`).
- 정해진 질문(어제·지난주·지난달 순매출)과 통화(KRW 기본·USD)만 고른다(`QUESTION_PRESETS`, `lib/assistant/question-intake.ts`). 문장으로 묻는 것은 아래 매출 문장 질문이다.
- 보내기 전에 `scheduled-observation?period=`로 가장 최근 끝난 기간을 읽는다(`readReportObservation`, 기간 단위별 온전한 기간 확인).
  `GENERATED`이고 저장 행의 작업 ID가 형식에 맞을 때만 그 시작일을 `date`, 작업 ID를 `sourceSalesReportJobId`로 보낸다 — `date`를 늘 명시해 경계를 넘긴 재시도가 409가 되지 않게 한다.
  근거가 없으면(다른 상태·작업 ID 없는 예전 행·형식이 틀린 작업 ID) 접수하지 않고 "저장된 매출 리포트가 없어 아직 답할 수 없습니다"를 보인다. 매출 리포트 화면 링크는 `canAccessPath`가 허용할 때만 둔다.
- 202와 응답 형식(질문 ID, 보낸 기간 단위·통화, `startDate ≤ date ≤ endDate`)이 맞으면 결과 화면(`questionResultHref`)으로 이동한다. 아니면 결과를 모르는 실패다.
- 멱등 키는 본문과 한 묶음(시도)이다(`api-client.md` §4). 결과를 모르는 실패(연결 실패·502/504·형식 오류·503 `OPERATIONS_ASSISTANT_503`·그 밖 5xx)와 429 뒤에만 시도를 보관한다.
  결과를 모르면 자동으로 다시 보내지 않고 "접수 결과 다시 확인"으로 관측을 다시 읽지 않은 채 같은 키·같은 본문을 보낸다(진행 중이면 서버가 `replayed: true`로 같은 ID를 준다).
  선택을 바꾸거나 그 밖 4xx(409 `OPERATIONS_ASSISTANT_002` 포함) 뒤에는 시도를 버리고 다음 보내기에서 새 키를 만든다. 429는 `Retry-After`(기본 3초, 1~60초) 동안 같은 버튼을 막는다.
  - 보관은 같은 화면 인스턴스 안에서만이다. 새로 고침하거나 화면을 떠나면 시도가 사라져, 그 뒤 다시 보내면 새 키라 새 질문이 될 수 있다.
  - 처음 질문이 이미 끝났으면 같은 키로 다시 보내도 새 질문이 된다(종료 후 동일 키 정책은 백엔드 미결정).
- 503 `OPERATIONS_ASSISTANT_502`(기능 꺼짐·처리기 미등록)와 403·401은 폼을 지우고 쉬운 안내만 남긴다(401은 계정 바뀜 또는 다시 로그인 링크). 서버 코드·문구는 보이지 않는다.
- 제출 버튼은 하나이고 라벨만 바꾼다("질문 보내기" / "접수 결과 다시 확인") — 다시 확인 중에도 초점이 남는다. `aria-disabled`와 ref 가드(요청 중 · 이동 중 · 429 대기 판정을 렌더 대신 ref로)로 중복 제출을 막는다.
  라디오는 `disabled` 대신 `aria-disabled`와 같은 가드로 요청 중 변경을 막는다. 화면을 떠나면 진행 중인 요청을 취소하며 취소 뒤 상태를 바꾸지 않는다.
- BFF는 이 정확한 컬렉션 경로의 POST에 세션 가드를 둔다. 서버 컴포넌트가 쿠키에서 구한 작업자 ID를 `x-cf-assistant-question-operator`로 싣고,
  BFF가 제출 시점 쿠키의 회원 ID와 다르면 게이트웨이를 부르지 않고 401 `BFF_ASSISTANT_QUESTION_SESSION_CHANGED`를 준다(다른 탭에서 계정이 바뀐 뒤 제출 차단).

### 운영 비서 매출 문장 질문 · 탐지 결과 AI 설명 (#224)

두 화면은 접수(202)한 뒤 요청자가 결과를 조회하는 같은 틀을 쓴다. 계약 정본은 `backend/docs/operations-assistant.md` "매출 문장 문의" · "탐지 결과 설명"이다.
접수 · 진행 조회는 `useAssistantJobRequest` · `useAssistantJobPoll`(`lib/assistant/use-job-request.ts`), 응답 확인과 문구는 `lib/assistant/sales-inquiry.ts` · `lib/assistant/findings/explanation.ts`다.

- 접수 규칙은 위 질문 접수와 같다. 시도(본문 + 키)는 결과를 모르는 실패와 429 뒤에만 메모리에 남고 자동으로 다시 보내지 않는다. "접수 결과 다시 확인"은 같은 키 · 본문을 보내며, 첫 요청이 접수되지 않았거나 이미 끝났으면 새로 접수되어 비용이 들 수 있음을 버튼 아래에 적는다. 앞 작업이 돌고 있어도 이 확인은 막지 않는다.
  BFF 세션 가드(`x-cf-assistant-question-operator`)는 두 컬렉션 경로의 POST에도 적용한다(`ASSISTANT_SUBMIT_PATHS`). 접수가 401 · 403이면 앞서 보인 결과도 지운다.
  두 구역은 작업자 ID를 `key`로 둬, 새로고침 없이 계정이 바뀌면(`router.refresh()` · 목록 이동) 앞 계정의 문장 · 결과 · 보관한 시도를 버린다. 서버를 다시 부르기 전에는 보내지 않은 입력이 그대로 남는다.
- 접수하면 바로 한 번 읽고, 끝나지 않았으면 응답을 받은 뒤 3초 뒤에 다시 읽는다. 자동 조회는 100회에서 멈추고 "다시 확인"(GET만)을 둔다. 탭을 오가도 횟수를 이어 세고, 상한 뒤에 돌아오면 한 번만 읽는다.
  진행 중에는 새 요청을 막고, 상한 · 조회 실패 뒤에는 풀되 앞 요청이 진행 중일 수 있음을 버튼 아래에 적는다.
  장애나 계약과 다른 응답이면 마지막 상태를 남기고, 401 · 403 · 404면 상태와 보낸 문장을 지운다. 401에서 로그인 화면으로 바로 보내지 않고 링크를 둔다(홈 · 목록의 나머지를 계속 쓰게).
  탭이 숨거나 문서를 떠나면 요청과 내용을 지우고, 돌아오면 현재 세션으로 다시 읽는다(`createPageReadStore`, 질문 결과 화면과 공용).
- **매출 문장 질문** — 홈의 "매출을 문장으로 묻기". `REPORT_READ` 역할과 회원 ID를 확인했을 때만 둔다.
  문장은 React 상태에만 둔다. 주소 · 저장소 · 콘솔 · 분석 이벤트에 넣지 않고, 입력 칸에 `name`을 주지 않아 하이드레이션 전에 폼이 GET으로 나가도 주소에 남지 않게 한다.
  NFKC · 앞뒤 공백 제거 뒤 코드 포인트 1~200자를 먼저 확인한다. 보낸 문장은 서버가 본인 문의라고 답한 뒤에만 되보인다.
  답은 서버 문장 → 안내 → 근거 → 통화별 표 순서다. 통화끼리 더하지 않고, 순위표에는 환불을 빼지 않은 주문 금액임을 늘 적는다. 숫자가 없는 근거(`EMPTY` · `TRUNCATED`)와 `UNSUPPORTED`에는 표를 두지 않는다.
  같은 답을 `/assistant/sales-inquiries/{inquiryId}`(`REPORT_READ`)에서 다시 볼 수 있다. 문장은 응답에 없어 그 화면에는 보이지 않는다.
- **탐지 결과 AI 설명** — 탐지 결과 목록의 조건 아래. 같은 노출 조건이라 STAFF에는 없다. 고를 수 있는 종류는 BE `AssistantFindingTypePolicy`의 조회 권한과 맞춘 `explainableTypes`가 거른다.
  BE에 종류가 늘면 `TYPE_PERMISSIONS`도 더한다. 문장 · 안내는 받은 순서 그대로 보이고 모르는 문장 코드도 `text`를 보인다. 심각도별 건수는 0보다 큰 것만 보인다.
  `NEVER_COMPLETED`의 `openCount` 0은 "아직 모름"이라 화면이 건수를 만들지 않는다. 요청이 실패하거나 꺼져 있어도 목록과 조건은 그대로 동작한다.
- 브라우저 시험은 `components/assistant/AssistantJobs.browser.mjs`다(실행법은 파일 머리 주석).

### SSE 중계 (#214)

서버가 밀어 주는 스트림(`text/event-stream`)은 일반 프록시가 아니라 **경로마다 전용 route handler**(`createEventStreamProxyHandler`)로 중계한다.
지금은 어드민 알림 스트림(`app/api/v1/admin/notifications/stream`) 하나다.

- 경로는 handler 에 고정한다(요청 주소로 고르지 않는다 — 열린 중계 금지). GET 만, 쿠키 → Bearer · 클라이언트 IP 규칙은 일반 프록시와 같다(넘기는 요청 헤더는 `Accept: text/event-stream` 하나다).
- **본문을 모으지 않는다** — 게이트웨이 본문을 그대로 흘리고 `Cache-Control: no-cache, no-transform`(Next 의 gzip 이 건너뛴다) ·
  `X-Accel-Buffering: no`(nginx 버퍼링 끔)를 붙인다. 앞단 nginx 를 둘 때 SSE 경로에 `proxy_read_timeout` 을 heartbeat(5초)보다 길게 둔다.
- **연결 직후 SSE 주석 `: connected` 한 줄을 먼저 보낸다** — Next 는 본문 첫 바이트가 나올 때까지 응답 헤더를 보내지 않아, 그대로 두면
  게이트웨이 첫 heartbeat(5초)까지 브라우저가 연결됐는지 모른다.
- **브라우저가 끊으면 게이트웨이 연결도 끊는다** — 요청 `signal` 을 게이트웨이 요청에 넘긴다(BE 구독이 남지 않게).
- 재발급 · 재시도는 하지 않는다. 401 · 403 · 503 은 봉투 그대로이고, 다시 열지 · 따라잡을지는 화면이 정한다.
- 브라우저는 `EventSource` 대신 `readEventStream`(`@cf/api-client`, `fetch` + SSE 해석)으로 연다 — `EventSource` 는 401 · 403 상태를 알려 주지 않고 스스로 다시 연결해서다.

### 익명 이미지 중계 (#75)

게시 페이지 이미지(`<img src="/api/v1/pages/{slug}/assets/{assetId}">`)는 일반 프록시가 아니라 **전용 route handler**
(`app/api/v1/pages/[slug]/assets/[assetId]/route.ts`, `createAnonymousGetProxyHandler`)로 중계한다. BE 계약은
`backend/docs/page-document-guide.md` "익명 게시 이미지 조회"다.

- **쿠키를 읽지 않는다** — Authorization 을 붙이지 않고, 재발급하지 않으며, Set-Cookie 를 심지 않는다. 일반 프록시로 보내면 로그인 고객의
  요청에 토큰이 붙어 만료 토큰이 401, 재발급 일시 장애가 `BFF_002`, 재발급 쿠키 때문에 `private, no-store` 덮어쓰기가 된다.
  이 핸들러는 쿠키를 심지 않으므로 BE 의 `public, max-age=300` · `nosniff` · `CSP: sandbox` 가 그대로 남는다.
- 경로는 원문 `pathname` 에 정확히 맞춘다(`lib/page-document/image-path.ts` — `<img src>` 를 만드는 함수와 같은 파일). 디코드 · 대소문자 접기 ·
  끝 슬래시 정리를 하지 않고, slug 는 80자 이하, 자산 ID 는 소문자 UUID 만 받는다. 안 맞거나 공개 렌더러 플래그
  (`STOREFRONT_PUBLIC_PAGE_RENDERER_ENABLED`)가 꺼져 있으면 게이트웨이를 부르지 않고 404 `BFF_001` + `no-store` 다. 쿼리는 넘기지 않는다.
- 넘기는 요청 헤더는 `Accept` 하나, `X-Forwarded-For` 는 위 클라이언트 IP 규칙과 같다. 본문은 모으지 않고 스트림 그대로 넘기며(`relay`,
  `Content-Length` 는 빠져 chunked 로 나간다) 요청 `signal` 을 넘겨 브라우저가 끊으면 게이트웨이 요청도 끊는다. `cache: 'no-store'` 라 Next 데이터 캐시에 넣지 않는다.
- route 는 GET 만 내보낸다. Next 가 HEAD 를 GET 핸들러로 자동 연결하므로 핸들러가 GET 외 메서드를 게이트웨이 호출 없이 405(`Allow: GET`)로 답한다.
- 2xx 인데 `Content-Type` 이 JPEG · PNG · WebP 가 아니거나 3xx 면 중계하지 않고 502 `BFF_007` + `no-store` 다. 4xx · 5xx(404 `PAGE_DOCUMENT_003`,
  503 `PAGE_DOCUMENT_030` + `Retry-After`)는 봉투 그대로 중계하되 `no-store` 로 둔다. 연결 실패는 `BFF_002` 503 이다.
- 화면은 `next/image` 를 쓰지 않는다 — 최적화기가 BE 의 "현재 게시본 참조" 판정과 무관하게 사본을 보관해 회수 목표(5분)를 깬다.

### 비회원 상담 중계 (#223 · BE #470)

화면 동작은 아래 "비회원 상담 화면"이다. BE 계약은 `backend/docs/support-guest-session-guide.md`, 켜기 전 조건은 `deploy.md` §7 "비회원 상담"이다.
플래그는 `supportGuestEnabled()`(`lib/env.ts`) — `STOREFRONT_SUPPORT_WIDGET_ENABLED` 와 `STOREFRONT_SUPPORT_GUEST_ENABLED` 가 둘 다 정확히 `true` 일 때만 켜지고 요청마다 읽는다.

- **발급** `POST /api/v1/support/guest-sessions` 는 전용 route handler(`createGuestSessionHandler`)다. BE 가 토큰을 응답 본문으로 주므로 `cf_gs` 쿠키(§3)로 심고
  브라우저에는 토큰 없는 성공 봉투(200, `dataBody: null`)만 준다. 판정 순서는 아래와 같고, 게이트웨이는 마지막에만 부른다.

  | 순서 | 조건 | 응답 |
  |------|------|------|
  | 1 | 플래그 꺼짐 | 404 `BFF_001` |
  | 2 | 같은 origin 이 아님 | 403 `BFF_003` |
  | 3 | 인증 쿠키(access · refresh)가 하나라도 있음 | 403 `BFF_003` — access 가 만료된 회원이 비회원 자격을 받지 않게 |
  | 4 | 형식이 맞는 `cf_gs` 가 이미 있음 | 200, 쿠키 그대로 — 다시 발급하면 진행 중인 대화를 잃는다 |
  | 5 | 게이트웨이 201 + 토큰 형식 일치 + 만료가 미래 | 200 + `Set-Cookie` |
  | 6 | 게이트웨이 4xx · 5xx 봉투 | 상태 · `resultCode` · `resultMessage` · `Retry-After` 만 옮긴다(상류 본문을 그대로 넘기지 않는다) |
  | 7 | 그 밖(연결 실패 · 봉투 아님 · 201 아닌 2xx · 만료 과거) | 503 `BFF_002`, 쿠키 없음 |

  `DELETE` 는 1 · 2 를 본 뒤 `cf_gs` 만 지우고 200 이다. BE 에 공개 폐기 API 가 없어 게이트웨이를 부르지 않는다 — 서버의 자격은 만료(발급 + 7일)까지 남는다.
- **사용** — 그 밖의 `/api/v1/support/**` 는 상담 전용 프록시(`app/api/v1/support/[...path]`)가 받는다. 일반 프록시와 같은 `createProxyHandler` · 같은 옵션이라
  회원 상담(재발급 · 쿠키 회전 · 멱등 키)과 공개 FAQ 조회는 그대로고, 다른 것은 `anonymousHeaders` 하나다:
  **인증 쿠키가 둘 다 없는 요청에만** `cf_gs` 를 `X-Support-Guest-Token` 으로 바꿔 싣는다. refresh 만 있는 요청과 재발급이 거절돼 토큰 없이 보내는 요청에는 싣지 않는다.
  브라우저가 보낸 `X-Support-Guest-Token` 은 요청 헤더 허용 목록에 없어 버린다.
- **다시 발급하는 화면의 규칙** — 401 `GUEST_SESSION_001` 을 받으면 진행 중인 상담 요청을 모두 끝내거나 취소한 뒤 발급을 부른다. 옛 자격으로 보낸 요청의 늦은 401 이 새 `cf_gs` 를 지울 수 있다.
  발급이 403 이면 권한 안내가 아니라 다른 탭에서 로그인한 것으로 보고 화면을 다시 읽어 회원 상담으로 바꾼다.

### 비회원 상담 화면 (#223)

상담 위젯(`components/support/SupportWidget.tsx`)은 회원과 비회원이 같은 창을 쓴다. 누구로 여는지는 `useSupportMode()`(`SessionProvider`)가 정한다 —
로그인했으면 `member`, 아니고 `supportGuestEnabled()` 면 `guest`, 그 밖은 위젯을 그리지 않는다. 플래그는 [locale] 레이아웃이 요청마다 읽어 내려 준다.
모드와 세션 버전이 창의 `key` 라서 로그인 · 로그아웃하면 이력 · 초안 · 소켓을 통째로 버린다.

- **열기** — 비회원만 발급(`ensureSupportGuestSession`) → 상담 열기 순서로 부른다. 상담 열기가 401 이면 한 번만 다시 발급해 열고, 또 401 이면 멈춰 "다시 시도"를 보인다.
  대화 중 401 은 이력 · 초안을 지우고 같은 안내를 보일 뿐 스스로 다시 열지 않는다. 회원은 발급 경로를 부르지 않는다.
- **발급 전에 앞 자격으로 보낸 요청을 끝낸다** — 티켓 요청 · 조회 · 폴링은 끊고, 보내던 메시지는 응답을 최대 15초 기다렸다 끊는다. 늦은 401 응답이 새로 심은 `cf_gs` 까지 지우기 때문이다.
  여러 탭의 발급은 Web Locks 가 있으면 한 탭씩 한다. 잠금 대기와 발급 요청은 각각 15초를 넘기면 멈추고 "다시 시도"를 보인다.
- **발급 403** 은 다른 탭에서 로그인한 것일 수 있어 화면을 한 번 다시 읽는다(`router.refresh`). 회원이면 회원 상담으로 바뀌고, 여전히 비회원이면 창에 로그인 안내를 남기고 다시 읽기를 되풀이하지 않는다. 404(플래그 꺼짐)도 로그인을 안내한다.
- **한 번에 하나씩** — BE 는 같은 자격의 요청이 겹치면 409 `GUEST_SESSION_004` 로 거절하고, 메시지를 저장한 뒤 자동 답변을 만드는 동안 조회가 겹치면 그 답변이 사라질 수 있다.
  그래서 비회원 창은 조회 · 티켓 · 구독의 첫 스냅숏 · 쓰기를 차례로 보낸다(`createGuestTurns`). 쓰기는 진행 중인 조회의 응답을 기다리고, 쓰는 동안 온 알림과 폴링은 미뤘다가 끝난 뒤 한 번 읽는다. 기다림은 15초까지다.
  BFF 가 취소를 상류로 전하지 않으므로 창을 닫거나 벗어나도 보낸 메시지 요청은 끊지 않고 결과만 버린다. 회원은 지금처럼 함께 읽는다.
- **다시 보내기** — 그래도 다른 탭과 겹치면 읽기와 상담 열기만 약 250ms 뒤 한 번 다시 보내고, 메시지는 자동으로 다시 보내지 않는다(같은 멱등 키를 남긴다). 실시간 티켓은 일시 실패로 보아 기존 백오프로 다시 받는다.
- **숨기는 것** — 상담원 연결 요청 · 주문 빠른 문의 · 배송 안내 · 주문 내역 링크 대신 로그인 안내를 보인다. 상담원 대기 · 상담 중에는 안내에서 상담원 연결을 뺀다. 대기 중이면 연결 요청 취소는 보인다.
- **이 기기에서 대화 지우기** — 확인 뒤 `DELETE` 로 자격을 지우고 이력 · 초안을 비운 채 창을 닫고 완료를 알린다. 같은 대화를 연 다른 탭도 세션 변경 알림으로 비운다. 서버의 상담 기록은 남는다.
  지우는 중에 창을 닫아도 요청은 끝까지 보내고(`keepalive`), 그사이 다시 열면 지우기가 끝난 뒤에 발급한다. 닫은 뒤 실패하면 다음에 열 때 알린다. 다만 지우는 사이 세션 변경 알림으로 창이 새로 만들어지면 결과를 알리지 못한다.
- **작성 중인 답변** — 전송이 끝날 때까지 이력을 읽지 못하므로, 답변 조각이 오면 보내는 내용을 질문 자리에 함께 보인다. 조각이 없으면 지금처럼 전송이 끝난 뒤에 보인다(아래 "작성 중인 자동 답변").
- **남는 한계** — (가) 여러 탭이 만료된 같은 자격으로 함께 열면 한 탭의 늦은 401 이 다른 탭이 새로 받은 자격을 지워 그 탭의 새 대화가 끊길 수 있다.
  (나) 인증 쿠키가 알림 없이 사라진 회원 화면(만료 · 쿠키 삭제 · BFF 가 끝난 세션의 쿠키를 지움)은 화면을 다시 읽기 전까지 회원 화면으로 남고, 상담을 열면 다시 로그인하라고 안내한다. 다른 탭이 받은 `cf_gs` 가 있으면 그 비회원 대화가 회원 화면에 열린다.
  (다) 앞 요청이 15초를 넘기면 기다리던 요청들이 함께 지나가 겹칠 수 있고, 끊은 조회는 응답을 기다리지 않는다.
  (라) 서버가 소켓의 순번 빈틈을 메우려 스스로 읽는 스냅숏은 화면이 줄 세우지 못한다. `SUPPORT_STREAM_RELAY_ENABLED` 로 여러 인스턴스를 쓰면 자동 답변과 겹칠 수 있으므로, 비회원 상담과 함께 켜기 전에 BE 에서 확인한다.
  (마) 같은 비회원이 두 탭에서 동시에 보내면, 조각만으로는 어느 탭의 질문인지 알 수 없어 전송이 끝날 때까지 다른 탭의 답변 조각이 내 질문 뒤에 보일 수 있다.

### 작성 중인 자동 답변 (#223)

상담 WebSocket 의 `answer.delta` 를 회원 · 비회원 창에서 "자동 답변 (작성 중)" 말풍선으로 보인다. BE 설정이 꺼져 있으면 프레임이 오지 않고 화면은 완성 답변만 보인다.
프레임 해석과 잇는 규칙은 `lib/support-answer.ts` 다.

- **저장된 메시지와 섞지 않는다** — 조각은 이력과 스냅숏에 없다. 메시지 목록 · 커서 · 새 답변 알림 · 해결 확인에 넣지 않는 별도 상태로 두고, 조각이 와도 REST 로 다시 읽지 않는다.
- **질문 뒤에만 보인다** — 원본 질문이 이력의 마지막 메시지일 때 보인다. 질문보다 먼저 온 조각은 질문이 이력에 올 때까지 숨긴다.
- **순번이 0부터 이어질 때만 잇는다** — 빈틈 · 중복 · 역행이 있으면 지우고 완성 답변을 기다린다. 형식이 틀렸거나 다른 대화의 프레임은 무시하고 연결은 유지한다.
- **완성되면 바꾼다** — 완성 답변이 전송 응답이나 이력으로 오면 같은 갱신에서 조각을 지운다. 같은 질문의 늦은 조각은 버린다.
- **지우는 때** — `answer.discarded`, 상태가 `AI_ACTIVE` 가 아니게 됨, 연결 끊김 · 일시중지, 창 닫기, 대화 변경, 다음 전송, 전송 응답 · 실패. 놓친 조각은 다시 오지 않으므로 이어 받지 않는다.
- **읽기** — 조각은 알림 영역 밖에 두어 스크린리더가 문장마다 읽지 않고, 완성되면 새 답변을 한 번 알린다. 조각은 고객이 이력의 끝을 보고 있을 때만 따라 내려간다.
  위로 올려 읽는 중이면 조각도, 말풍선이 보이던 중에 온 완성 답변도 끌어내리지 않는다. 말풍선이 먼저 지워졌으면 완성 답변은 다른 새 메시지처럼 끝으로 내린다. 메시지를 보내면 위로 올려 둔 상태를 풀고 다시 따라간다.
- 조각 본문은 텍스트로만 그리고 로그 · 브라우저 저장소에 남기지 않는다.
- **남는 한계** — 다른 탭에서 보낸 질문은 이 탭에 전송 응답이 오지 않는다. 그 질문의 조각이 온 뒤 완성 답변과 `answer.discarded` 가 모두 오지 않으면 재연결 · 상태 변경 · 다음 전송까지 말풍선이 남는다.

### 클라이언트 IP (#134)

게이트웨이는 토큰 없는 쓰기 요청을 클라이언트 IP 로 센다(`backend/docs/security-guide.md` §7-3, 켜는 일은 #135). BFF 뒤에서는
게이트웨이가 보는 원격 주소가 늘 BFF 라서, BFF 가 클라이언트 IP 를 `X-Forwarded-For` 로 넘긴다.

- **게이트웨이를 부르는 BFF 의 모든 경로**(중계 · 로그인 · 회원가입 · 재발급 · 로그아웃 · 비회원 상담 발급)가 같은 규칙을 쓴다 — `resolveClientIp` · `setClientIp`(`@cf/api-client/server`).
- 브라우저가 보낸 `X-Forwarded-For` 는 **버린다**(누구나 정할 수 있다). 앞단(호스팅 플랫폼 · LB)이 정한 헤더 하나에서 IP 를 읽어
  게이트웨이행 `X-Forwarded-For` 를 **그 한 값으로 덮어쓴다**. 읽을 헤더는 `CLIENT_IP_HEADER`(기본 `x-real-ip`, `none` 이면 끔)다.
- 그 헤더 값에 쉼표가 있으면 맨 오른쪽(바로 앞 프록시가 붙인 값)만 쓴다. 주소가 아닌 값이거나 헤더가 없으면 `X-Forwarded-For` 를 보내지 않는다
  — 게이트웨이는 BFF 주소로 센다(그 BFF 뒤가 한 버킷, 닫힌 쪽).
- **읽는 헤더는 앞단이 반드시 덮어써야 한다.** 그렇지 않으면 브라우저가 그 헤더로 버킷을 고른다.
  Vercel 은 `x-real-ip` 를 플랫폼이 덮어쓴다. nginx 는 `proxy_set_header X-Real-IP $remote_addr;` 를 둔다.
  `X-Forwarded-For` 를 덧붙이는(append) L7 LB 한 단 뒤라면 `CLIENT_IP_HEADER=x-forwarded-for` 로 맨 오른쪽을 쓴다. 앞단 없이 BFF 가 직접 받는 구성이면 `none` 으로 끈다.
- 게이트웨이는 **BFF 송신 주소가 신뢰 프록시(`GATEWAY_TRUSTED_PROXIES`)일 때만** 이 값을 읽는다. 배포 구성별 `CLIENT_IP_HEADER` 와
  BFF 송신 주소(= 그 환경 docker 네트워크 서브넷)는 `docs/deploy.md` §8 이다.
- `serverFetch`(Server Component)는 넘기지 않는다. 조회(GET)만 하고 게이트웨이는 조회를 세지 않는다. 요청 헤더를 읽으면 그 렌더가 동적이 되는 것도 이유다.
  RSC 에서 쓰기를 부르게 되면 이 규칙을 같이 넣는다.

### CSRF

BFF 가 브라우저가 자동으로 싣는 쿠키를 Bearer 로 바꿔 주므로, 게이트웨이·BE 가 아니라 **BFF 가 CSRF 경계**다.

- 안전하지 않은 메서드(GET · HEAD · OPTIONS 외)는 `Sec-Fetch-Site: same-origin` 일 때만 통과한다.
- `Sec-Fetch-Site` 가 없으면(구형 브라우저) `Origin` 이 요청 origin 과 같아야 한다. 둘 다 없으면 브라우저 요청이 아니므로 통과한다.
- SameSite=Lax 쿠키는 이 검사의 보조 수단이다. GET 은 부수 효과가 없어야 한다(BE 규칙).

### 클릭재킹 (iframe 허용 범위, #345)

다른 사이트가 화면을 iframe 으로 감싸 누르게 만드는 것을 막는다. 정본은 CSP `frame-ancestors` 고,
`X-Frame-Options` 는 그걸 모르는 구형 브라우저용으로 같이 싣는다.

| 앱 | 범위 | 값 | 붙이는 곳 |
|----|------|----|-----------|
| 스토어프론트 | 모든 페이지(proxy matcher 안) | `frame-ancestors 'self'` + `X-Frame-Options: SAMEORIGIN` | `src/proxy.ts` → `setFramePolicy`(`lib/frame-policy.ts`) |
| 스토어프론트 | 메인 전시 미리보기(#71) | `frame-ancestors <ADMIN_ORIGIN>`, XFO 없음 | 같은 함수에 `previewFramePolicy` 결과를 넘긴다 |
| 어드민 | 전 경로(`/login` · `/api` 포함) | `frame-ancestors 'none'` + `X-Frame-Options: DENY` | `next.config.ts` `headers()` |

- 스토어프론트를 proxy 에서 붙이는 이유: 미리보기 경로만 다른 값이어야 하는데, 그 경로는 언어 접두어 · 언어 호스트를 푼 뒤의
  앱 경로(`/[locale]/preview/*`)로만 알 수 있다. `next.config` `headers()` 는 바깥 경로로 맞추고 proxy 보다 먼저 돌아 덮어쓰기가 꼬인다.
- XFO 는 특정 출처를 허용할 수 없다. 기본값이 아닌 정책에는 XFO 를 싣지 않는다 — 실으면 CSP 를 모르는 브라우저가 그 출처까지 막는다.
- 스토어프론트 proxy matcher 밖(`/api` · `/_next` · 확장자 있는 정적 파일)은 붙이지 않는다. JSON · JS · CSS · 이미지는 감싸도 누를 화면이 없다.
  matcher 밖에서 HTML 화면을 내게 되면(예: `/api` 아래 HTML 응답) 그 경로에 같은 값을 붙인다.
- 어드민은 자기 화면을 iframe 으로 감싸지 않는다(미리보기는 스토어프론트를 감싼다). proxy matcher 가 `/login` 을 건너뛰므로 `headers()` 로 둔다.
- 전체 CSP(script-src 등)는 아직 없다. 넣을 때 `frame-ancestors` 를 같은 헤더에 합친다 — `Content-Security-Policy` 를 두 번 보내면 둘 다 적용돼 더 좁은 쪽이 된다.

## 3. 쿠키

- `HttpOnly; SameSite=Lax; Path=/`, 운영은 `Secure`. 예외는 비회원 상담 자격 `cf_gs` 하나다(아래).
- 고객 `cf_at` / `cf_rt`, 어드민 `cf_admin_at`(refresh 없음, §9) — 세션을 섞지 않는다.
- **비회원 상담 자격 `cf_gs`**(#223)는 `HttpOnly; SameSite=Strict; Path=/api/v1/support`, 운영은 `Secure` 다. 상담 요청에만 실리고 다른 사이트에서 온 요청에는 실리지 않는다.
  수명은 BE 가 준 `expiresAt` 까지(최대 7일)이고 사용해도 늘지 않는다. 심기와 지우기를 한 함수(`guest-session.ts`)에서 만든다 — Path 가 다르면 지워지지 않는다. 지우는 경우는 넷이다.
  - 로그인 · 가입 · 소셜 로그인 · 회원 탈퇴 **성공** 응답과 로그아웃 응답(`clearsSupportGuest`). 좁은 Path 때문에 이 경로에는 `cf_gs` 가 오지 않아 조건 없이 지운다.
    플래그가 꺼져 있어도 지운다 — 껐다 켠 뒤 예전 비회원 대화가 되살아나지 않게.
  - 상담 프록시에 인증 쿠키와 함께 왔을 때(플래그와 무관).
  - 상담 프록시가 실어 보낸 자격이 401 `GUEST_SESSION_001`(없음 · 만료 · 폐기)로 거절됐을 때. 다른 401 · 409 `GUEST_SESSION_004`(동시 요청) · 429 · 503 은 지우지 않는다.
  - 브라우저가 `DELETE /api/v1/support/guest-sessions` 를 불렀을 때(플래그가 꺼져 있으면 404 다).
- 로그아웃과 비밀번호 재설정(§3-3) · 회원 탈퇴(§3-4) 성공 말고 인증 쿠키를 지우는 조건은 **재발급 명시적 거절**(4xx 또는 `success=false`)뿐이다. 재발급 5xx · 연결 실패 · 봉투 아님 ·
  토큰 누락은 일시 장애로 보고 쿠키를 그대로 둔 채 BFF_002 503 을 준다(일시 장애로 세션을 날리지 않는다).
- **로그인**은 전용 route handler(`app/api/v1/auth/login`, `createLoginHandler`)가 받는다 — 일반 프록시보다 구체적인 경로라 먼저 잡힌다.
  BE 는 토큰을 응답 본문으로 주므로(Set-Cookie 없음) BFF 가 쿠키로 심고, 브라우저에는 토큰을 뺀 성공 봉투(`dataBody: null`)만 준다.
  쿠키 수명은 응답의 `accessTokenExpiresIn` · `refreshTokenExpiresIn`(초)이고, 없으면 앱 설정값이다. 같은 origin 요청만 받는다(login CSRF).
  실패는 게이트웨이 봉투 · 상태를 그대로 중계한다 — 로그인 실패는 401 이 아니라 **400 `AUTH_001`** 이라 화면은 kind 가 아니라 code 로 본다.
  봉투를 다시 만들어 돌려주므로 **429 의 `Retry-After` 는 따로 옮겨 싣는다**(`relayFailure`, 일반 프록시 `relay()` 와 같은 결과).
  시도 제한 **429 `AUTH_040`**(이메일 단위, 비밀번호가 맞아도 · 계정이 없어도 같은 응답. 한도는 BE 문서가 정본, #66)은 화면이 남은 시간 안내와 쿨다운으로 받는다(`api-client.md` §3-1).
- **회원가입**도 전용 route handler(`app/api/v1/auth/sign-up`, `createSignUpHandler`)다. BE 가입(201 `{ memberId }`)은 토큰을 주지 않으므로
  BFF 가 **같은 요청 안에서 같은 이메일 · 비밀번호로 로그인**해 쿠키를 심는다(가입 후 자동 로그인). 로그인 부분은 `attemptLogin` 을 로그인 핸들러와 같이 쓴다.
  가입이 되면 로그인 결과와 무관하게 201 `{ signedIn }` 이다 — 자동 로그인이 실패해도 계정은 만들어졌으니 가입 실패로 보이지 않게 하고,
  화면이 `/login?signedUp=1` 로 보내 가입 완료 안내를 띄운다. 가입 실패(검증 fieldErrors · 409 `AUTH_002` 이메일 중복 · 429 `AUTH_041` 가입 시도 제한)는
  `Retry-After` 까지 그대로 중계한다. 자동 로그인이 429 면 `{ signedIn: false, loginRateLimit: { code, retryAfterSec } }` 로 알리고,
  화면이 `/login?signedUp=1&limited=<초>&reason=<코드>` 로 보내 요청 제한 안내를 덧붙이고 로그인 버튼 쿨다운을 처음부터 건다(#184).
  주소 값은 `readLoginRateLimit` 이 거른다 — 초는 1 ~ 3600 정수, 코드는 사전에 있는 것만(아니면 "잠시 후" · 일반 문구).
  fieldErrors 의 동의 칸은 `agreements.termsOfService` 처럼 중첩 경로다. 비밀번호 확인 칸은 BE 에 없어 화면에서만 본다.
- **소셜 로그인**(카카오 · 네이버, #25 · BE #5)도 전용 route handler(`app/api/v1/auth/oauth/[provider]/login`, `createSocialLoginHandler`)다.
  응답이 이메일 로그인과 같은 토큰 쌍이라 로그인 핸들러와 같은 틀(`loginHandler` · `requestLogin`)로 쿠키를 심고 토큰 없는 성공 봉투만 준다.
  같은 origin 요청만 받고(login CSRF), 제공자는 `kakao` · `naver` 만(허용 목록은 `@cf/api-client` 루트의 `SOCIAL_PROVIDERS` · `isSocialProvider` 하나를 화면과 같이 쓴다) — 그 밖은 게이트웨이를 부르지 않고 404 `BFF_001` 이다. 실패는 봉투 · 상태 · `Retry-After` 그대로 중계한다.
  인가 URL 발급(`GET /api/v1/auth/oauth/{provider}/authorize-url`)은 토큰이 없는 응답이라 일반 프록시가 중계한다. 화면 흐름은 §3-1.
- 고객 쿠키 이름 `cf_at` / `cf_rt` 와 대체 수명(30분 / 14일, BE 설정과 같다)은 `apps/storefront/src/lib/auth-cookies.ts`.
  어드민은 `apps/admin/src/lib/auth-cookies.ts` — `cf_admin_at` 하나, 대체 수명 30분이다(#204, §9).
- **토큰을 주는 경로는 전용 route handler 만 받는다** — 로그인 · 관리자 로그인(2단계 `/login/otp` 포함) · 재발급 · 로그아웃 · 가입 · 비회원 상담 자격 발급(`DEDICATED_PATHS`), 소셜 로그인(`/api/v1/auth/oauth/*/login`, 제공자 값 무관)은 일반 프록시가 404 `BFF_001` 로 막는다
  (대소문자 · 끝 슬래시 · 퍼센트 인코딩 · 마디마다 붙은 경로 매개변수 `;…` · 인코딩으로 숨긴 `..` · 역슬래시 변형 포함). 전용 핸들러가 없는 앱(스토어프론트의 관리자 로그인, 어드민의 고객 로그인 · 재발급 · 비회원 상담 발급)에서 토큰이 JS 로 새지 않게 한다.
- **refresh 쿠키가 없는 설정**(`AuthCookieConfig.refreshName: null`)이면 프록시 · 로그아웃은 refresh 쿠키를 읽지 않고(같은 이름 쿠키가 와도 무시) 재발급하지 않는다
  — 401 은 그대로 중계하고, 로그아웃은 Bearer + 본문 `{}` 로 access 만 막는다(BE `LogoutRequest.refreshToken` 은 선택). 쿠키 정리도 access 하나다.
- 인증 계약은 BE PR #99 기준이다(머지 전): 재발급 `{ refreshToken }` → 로그인과 같은 모양. 로그인 · 재발급 모두 응답의 `*ExpiresIn` 을
  `TokenPair` 에 실어(`readTokenPair`) 쿠키 수명으로 쓴다(`issueCookies`). 없으면 앱 설정값이다.
- **로그아웃**은 전용 route handler(`app/api/v1/auth/logout`, `createLogoutHandler`)다 — refresh 는 httpOnly 쿠키라 일반 프록시로는 본문에 실을 수 없다.
  Bearer(access 쿠키) + `{ refreshToken }` 으로 부르고, **401 이거나 access 쿠키가 없으면 재발급한 뒤 새 토큰 쌍으로 한 번 다시 부른다**
  (그러지 않으면 서버의 refresh family 가 남는다). 서버 결과(503 `AUTH_013` · 연결 실패 · 재발급 거절)와 무관하게 쿠키를 지우고 200 이다.
  같은 origin 요청만 받는다(남이 몰래 로그아웃시키지 못하게).
- **고객 비밀번호 재설정**도 전용 route handler(`app/api/v1/auth/password-reset`, `createPasswordResetHandler`)다 — 기존 세션을 싣지 않고, 성공했을 때만 인증 쿠키를 지운다(§3-3).
- **회원 탈퇴 실행**(`POST /api/v1/members/me/withdrawal`)도 전용 핸들러(`createWithdrawalHandler`)다 — 쿠키의 refresh 를 본문에 넣어야 해서다(§3-4). 같은 경로의 `GET`(미리보기)은 일반 프록시다.
- **로그인 상태 표시**는 레이아웃이 `hasSession()`(`lib/auth/session.ts`, 인증 쿠키 존재 여부)으로 정해 헤더에 넘긴다. 토큰 유효성은 보지 않는다 —
  진입점(로그인 ↔ 마이페이지 · 로그아웃)만 바꾸고, 권한이 걸린 화면은 API 응답으로 판단한다. `[locale]` 화면은 이미 요청마다 렌더링되므로
  쿠키를 읽어도 정적 생성을 잃지 않는다. RSC 는 쿠키를 쓰지 못하므로 여기서 지우거나 재발급하지 않는다.

### 3-1. 소셜 로그인 화면 (#25 · BE #5)

| 단계 | 어디서 | 하는 일 |
|------|--------|---------|
| 시작 | 로그인 · 가입 화면 `SocialLoginButtons` | authorize-url 을 받아 흐름을 **같은 탭 sessionStorage** 키 `cf-social-login` 에 두고 `authorizeUrl` 로 이동 |
| 콜백 | `/login/oauth/{kakao\|naver}` `SocialCallback` | 쿼리 state 를 흐름과 비교 → 맞으면 BFF 소셜 로그인 1회 → 돌아갈 경로로 `router.replace` + `refresh` |

- **redirect URI = `<스토어프론트 origin>/login/oauth/{provider}`** (기본 언어 경로). BE `KAKAO_REDIRECT_URI` · `NAVER_REDIRECT_URI` 와 제공자 콘솔에 같은 값을 넣는다(`local-run.md` §4).
- 흐름 값 `{ provider, state, verifier, returnPath, localePrefix, agreements }` — verifier 는 브라우저 바인딩 비밀이라 URL · 로그에 넣지 않는다(BE security-guide §13).
  `returnPath` 는 `safeReturnPath`(로그인 · 가입 화면과 그 아래 경로 — 콜백 `/login/oauth/*` 포함 — 는 메인으로 바꾼다), `localePrefix` 는 `''` · `/en` 모양만 받는다(읽을 때 다시 거른다). 새로 시작하면 덮어쓴다.
- **수명** — 콜백이 읽자마자(보내기 전에) 지운다. BE 는 요청마다 state 를 먼저 소비하므로 그 뒤의 실패는 모두 인가 URL 부터 다시 시작한다. 콜백까지 가지 않은 흐름은 탭을 닫을 때 사라지고, BE state TTL(기본 5분)이 지나면 AUTH_052 다.
- **콜백 처리** — 서버는 쿼리를 읽지 않는다. 브라우저가 먼저 `history.replaceState` 로 쿼리(code · state)를 주소에서 지워 기록 · 새로고침에 남지 않게 하고,
  StrictMode effect 이중 실행은 ref 로 막아 한 번만 보낸다. 순서(언어 넘기기 → 쿼리 지우기 → 흐름 지우기 → 보내기 → 이동)는 `runSocialCallback`(`lib/auth/social.ts`, 의존성 주입)이 정하고 컴포넌트는 부르기만 한다. 흐름이 없거나 state · 제공자가 다르거나 code 가 없으면 BE 를 부르지 않고 다시 시작 안내다.
  제공자 `error` 쿼리(사용자 취소 `access_denied` 등)도 BE 를 부르지 않는다.
- **언어** — redirect URI 가 하나라 영문 스토어에서 시작해도 기본 언어 콜백으로 돌아온다. 흐름의 `localePrefix` 가 지금 언어와 다르면 같은 쿼리로 그 언어의 콜백으로 `location.replace` 한다(기록을 늘리지 않는다).
  호스트 방식 언어(`LOCALE_HOSTS`)는 origin 이 달라 sessionStorage 가 갈리므로 그 호스트에서 시작한 소셜 로그인은 콜백에서 흐름을 찾지 못한다 — 호스트 방식을 켜면 언어 호스트별 redirect URI 가 필요하다(BE 과제).
- **신규 가입 약관 동의** — 로그인 화면은 동의 없이 시작한다. AUTH_056 이면 콜백이 가입 폼과 같은 동의 칸(`AgreementsFieldset`)을 보이고, 필수 두 칸에 동의하면 동의를 흐름에 담아
  **인가부터 다시 시작**한다(두 번째 콜백이 `agreements` 를 함께 보낸다). 동의 칸보다 앞에 "기존 회원이면 비밀번호로 먼저 로그인해 주세요" 와 `/login?next=/mypage/social` 링크를 누구에게나 보인다 —
  재설정으로 연결이 풀린 회원이 여기서 동의하면 별도 계정이 생긴다(§3-3). 가입 화면의 간편 가입 버튼은 그 화면의 필수 동의를 먼저 요구하고 동의를 담아 시작한다(기존 회원이면 BE 가 무시). 동의 화면을 거치지 않으므로 버튼 위에 같은 안내를 둔다(`MemberLoginNotice`).
- **오류** — 코드별 사전 문구 `dict.auth.social.errors`(AUTH_050 ~ 057, AUTH_150 ~ 152 검증, 같은 이메일의 기존 계정 409 AUTH_002 — 비밀번호로 로그인한 뒤 다시 연결하라는 안내), 429 는 `rateLimitTextOf`, 그 밖은 한 문구.
  콜백 오류 화면의 "로그인 화면으로" 는 돌아갈 경로를 이은 `/login?next=` 다. AUTH_002 만 주 버튼이 "비밀번호로 로그인하고 연결하기"(`/login?next=/mypage/social`)이고 "로그인 화면으로" 는 보조 링크다. AUTH_055 는 제공자 화면에서 이메일 제공에 동의하라는 안내다.
- **버튼 색** — 제공자 브랜드 색 토큰이 없어 중립 보조 버튼(`secondary`)이다. 제공자 디자인 가이드(색 · 로고)를 맞추려면 `tokens.css` 에 제공자 토큰을 더하는 결정이 먼저다(`styling-theme.md` §1).
- 비로그인 장바구니 병합은 로그인 뒤 레이아웃의 `CartMerge` 가 그대로 맡는다(§6). 마이페이지 계정 연결은 §3-2.

### 3-2. 간편 로그인 계정 연결 · 해제 (`/mypage/social`, #356 · #1896 · BE #355 · #1895)

일반(이메일) 계정에 카카오 · 네이버 로그인을 더한다. 이메일이 같아도 자동으로 연결하지 않고, 현재 비밀번호 재인증 → 제공자 인가를 거친다.
연결한 제공자는 현재 비밀번호를 확인하고 해제한다. 제공자별 1개 연결이며 회원 병합 · 간편 로그인 전용 계정의 비밀번호 설정은 범위 밖이다.
간편 로그인으로 가입한 계정(목록의 `passwordEnabled` 가 정확히 `false`)은 가입에 쓴 소셜과 안내만 보이고 버튼 · 폼이 없다.

| 단계 | 어디서 | 하는 일 |
|------|--------|---------|
| 목록 | `SocialAccounts` | `GET /api/v1/members/me/social-accounts` → `{ passwordEnabled, providers }`, 제공자는 아는 코드만(`readSocialAccounts`). 이름은 사전 `dict.auth.socialLink.providers` |
| 연결 시작 | 같은 화면의 비밀번호 확인 폼(`SocialPasswordForm`) | `POST …/{provider}/authorize-url` `{ currentPassword }` → 흐름을 sessionStorage 키 **`cf-social-link`** 에 두고 `authorizeUrl` 로 이동(`startSocialLink`) |
| 콜백 | `/login/oauth/{provider}` `SocialCallback` | 목적 판정(`callbackPurpose`) → 연결이면 state 대조 후 `POST …/{provider}` `{ code, state, verifier }` 1회 → `/mypage/social?linked=<provider>` |
| 해제 | 같은 화면의 비밀번호 확인 폼 | `POST …/{provider}/disconnection` `{ currentPassword }` → 결과별 처리는 아래 "해제" (`lib/auth/social-unlink.ts`) |

- **네 API 모두 고객 access JWT 가 필요하고 응답에 토큰이 없다** — 전용 핸들러 없이 일반 BFF 프록시가 access 쿠키를 Bearer 로 붙여 중계한다(만료면 재발급 · 재시도도 프록시가 한다).
  새 로그인 토큰을 발급하지 않으므로 쿠키는 바뀌지 않는다. 일반 프록시의 토큰 경로 차단(§3 끝)은 그대로다.
- **비밀번호** — 컴포넌트 상태에만 잠깐 두고 요청 본문으로만 보낸다. 보내는 순간 상태를 비운다(실패해도 다시 입력). 입력 칸에 `name` 을 주지 않고 폼은 `method="post"` 라
  스크립트 전에 제출돼도 주소에 실리지 않는다. 흐름 · 로그에 담지 않는다.
- **흐름 값** `{ purpose: 'LINK', provider, state, verifier, localePrefix }` — 로그인 흐름(`cf-social-login`)과 키가 달라 서로 덮어쓰지 않는다. `parseSocialLinkFlow` 는 `purpose` 가 `LINK` 가 아니면 버린다.
- **콜백 목적 판정** — BE 는 로그인과 같은 redirect URI 를 쓴다(제공자 콘솔에 주소를 더 등록하지 않는다). 연결 흐름이 없으면 기존 로그인 콜백 그대로이고,
  있으면 쿼리 state 가 로그인 흐름의 state 와 맞을 때만 로그인, 그 밖은 연결이다. 연결은 저장한 연결 흐름의 state · 제공자와 맞아야만 보낸다 —
  다른 탭(흐름 없음) · 다른 흐름의 state · verifier 없는 콜백은 BE 를 부르지 않는다. 순서(언어 넘기기 → 쿼리 지우기 → 연결 흐름 지우기 → 보내기 → 이동)는
  로그인과 같고 `runSocialLinkCallback`(`lib/auth/social-link.ts`)이 정한다. effect 안에서 판정과 실행을 같이 해(set-state-in-effect 금지) 처리 중 안내는 둘에 맞는 문구다.
- **결과** — 성공은 연결 화면이 목록을 다시 읽고(즉시 반영) `?linked=` 로 완료 안내를 띄운다(목록에 그 제공자가 있을 때만). 실패는 콜백 화면에 안내 + "간편 로그인 연결로 돌아가기"
  (state 는 이미 소비돼 모두 비밀번호 확인부터 다시). 401 은 `SignedOutNotice`(다시 로그인 뒤 `/mypage/social`).
- **오류** — 코드별 사전 `dict.auth.socialLink.errors`: 재인증 실패 `AUTH_058`(원인 구분 없음), 연결 꺼짐 `AUTH_060` · 저장소 장애 `AUTH_013`, 충돌 `AUTH_057`(다른 회원 · 같은 제공자의 다른 계정),
  경합 `AUTH_004`, state 만료 · 재사용 `AUTH_052`, 제공자 `AUTH_050 ~ 054`, 검증 `AUTH_104 · 150 ~ 152`. 시도 제한 429 `AUTH_059` 는 `Retry-After` 가 없어
  "잠시 후" 문구 + 버튼 기본 쿨다운이다(`rateLimitTextOf`). 사용자 취소(`error=access_denied`)는 BE 를 부르지 않는다.
- **해제** — 연결을 지우면 BE 가 그 회원의 refresh 를 모두 끊는다. 이미 받은 access 는 연결 · 해제 API 에서만 `AUTH_011` 이고 일반 API 에서는 만료까지 쓰인다 — 다른 기기는 조금 늦게 로그아웃된다.
  이 기기는 BFF 로그아웃이 쿠키를 지우고 access 도 막아야 끝난다. 폼은 제출 전에 모든 기기에서 로그아웃된다는 것, 제공자의 "연결된 서비스" 목록에는 남는다는 것, 그 소셜로 바로 로그인하면 별도 계정이 생길 수 있다는 것을 알린다.
  해제 문구는 연결과 다른 사전 `dict.auth.socialLink.unlink` 다.

  | 응답 | 화면 |
  |------|------|
  | 200 `sessionsRevoked: true` | 바로 BFF 로그아웃을 부르고 `/login?next=/mypage/social&unlinked=<provider>` 로 replace. 로그인 화면이 해제 안내를 보인다. 로그아웃이 실패하거나 10초를 넘기면 옮기지 않고 "다시 로그아웃" 을 보인다 |
  | 200 `sessionsRevoked: false` | 이미 연결돼 있지 않았다. 로그인을 유지하고 응답의 목록으로 바꾼다 |
  | 401 · `AUTH_013` · 그 밖의 5xx(`BFF_002` 포함) · 연결 끊김 · 모양이 다른 200 | **결과를 모른다.** 해제됐다고 하지 않고 다시 보내지도 않는다. "다시 로그인하고 확인하기" 가 로그아웃한 뒤(실패해도) `/login?next=/mypage/social` 로 보낸다 |
  | 409 `AUTH_070`(연결 시작도 같다) | 목록을 다시 읽어 간편 로그인 전용 계정 화면으로 바꾼다 |
  | 503 `AUTH_060` · 429 `AUTH_059` · 그 밖의 4xx | 폼에 남는다. `AUTH_060` 은 5xx 지만 연결도 로그인도 그대로다. 요청 제한 창은 연결 시작과 같다 |

  세션 변경은 주소를 바꾼 뒤에 알린다(`changing` → 로그아웃 → replace → `changed` → refresh, `lib/auth/use-session-exit.ts` — 회원 탈퇴와 같이 쓴다). 먼저 알리면 상담 위젯이 옛 주소에서 다시 그리기를 시작한다.

  401 을 해제됨으로 보지 않는 이유: 프록시는 401 이면 재발급한 토큰으로 한 번만 다시 보내고, 재발급이 거절되면 처음 401 을 넘기며 쿠키를 지운다.
  다른 곳의 해제 · 비밀번호 변경으로 끊긴 로그인도 같은 401 이라 이 요청의 결과인지 알 수 없다.

### 3-3. 고객 비밀번호 재설정 (#1880 · BE #1879)

계약 정본은 `backend/service/auth-service/docs/customer-password-reset.md`. 규칙은 `lib/auth/password-reset.ts`, 화면은 `components/auth/PasswordReset*.tsx` 다.

| 경로 | 하는 일 |
|------|---------|
| `/password-reset/request` | 이메일을 받아 `POST /api/v1/auth/password-reset-requests`(일반 프록시). 성공하면 응답 내용과 관계없이 같은 안내다 |
| `/password-reset` | 메일 링크가 여는 새 비밀번호 화면. BE `AUTH_CUSTOMER_PASSWORD_RESET_URL` = 스토어프론트 origin + `/password-reset`, 메일이 `#token=` 을 붙인다 |

- 둘 다 noindex 이고 사이트맵에 없다. fragment 는 Referer 에 실리지 않으므로 `referrer` metadata 는 두지 않는다 — `no-referrer` 를 두면 클라이언트 이동으로 떠난 뒤의 화면에도 남는다(Chromium 확인). 로그인 뒤 돌아갈 경로로 쓰지 않는다(`safeReturnPath`).
- **계정을 드러내지 않는다** — 가입 여부 · 계정 종류에 따른 분기가 없다. 간편 로그인 안내와 소셜 연결 해제 안내는 모든 사람에게 같은 문구로 요청 전부터 보인다. 이관 회원 안내(로그인 화면)도 같고 `MIGRATED_MEMBER_NOTICE_ENABLED` 로 켠다(`deploy.md` §2). 막 재설정한 고객일 수 있는 `next=/mypage/social` 에서는 숨긴다.
- **토큰** — fragment 만 받고(query 는 무시) 컴포넌트 ref 에만 둔 채 JSON 본문으로만 보낸다. 성공하거나 폼을 거두면 비운다. 열린 탭에서 다른 메일 링크를 열면 `hashchange` 로 다시 읽는다.
  - App Router 는 시작할 때의 주소를 hash 까지 내부에 보관했다가 `router.refresh()` · 같은 경로로의 이동 때 주소에 되살린다. 그래서 화면의 인라인 스크립트(`RESET_HASH_SCRIPT`)가 하이드레이션 전에 주소에서 떼어 `window.__cfResetHash` 에 잠시 두고, 마운트가 읽으며 지운다.
  - 스크립트가 돌지 못한 진입과 `hashchange` 는 `syncRouterAddress` 가 `replaceState(null, …)` 로 라우터의 내부 주소까지 맞춘다.
  - 읽고 지우는 함수는 `packages/api-client/src/reset-token.ts`(`@cf/api-client`)에 하나만 있고, 어드민의 운영자 재설정 화면(`/password-reset`)도 같은 방식으로 쓴다(#1914).
- **BFF** — `createPasswordResetHandler` 는 쿠키 · Bearer 를 싣지 않고 재발급하지 않는다(오래된 access 때문에 401 로 막히지 않게). 같은 origin · 클라이언트 IP · no-store · `Retry-After` 는 로그인 핸들러와 같다.
  성공하면 이 브라우저의 인증 쿠키를 지우고 실패하면 건드리지 않는다. BE 가 폐기하는 것은 재설정한 고객의 refresh 다 — 다른 계정으로 로그인한 브라우저도 쿠키는 지워지지만 그 계정의 refresh 는 서버에 만료까지 남는다.
  성공 `dataBody` 는 `{ socialAccountsUnlinked }` 만 새로 만들어 준다(모르는 칸은 버린다).

| 화면 상태 | 조건 | 다음 길 |
|-----------|------|---------|
| 폼 | 토큰을 읽음. 429 `AUTH_067` · 503 `AUTH_013` · 칸 오류 `AUTH_104 ~ 106` 도 폼에 남는다 | 다시 제출 |
| 토큰 없음 | 새로 고침, 잘린 주소 | 재설정 메일 다시 요청 |
| 링크를 쓸 수 없음 | `AUTH_066` · `AUTH_069` · `AUTH_166`(원인을 나누지 않는다) | 재설정 메일 다시 요청 |
| 결과를 모름 | 연결 끊김 · `BFF_002` · 그 밖의 5xx | 새 비밀번호로 로그인해 보고, 안 되면 다시 요청. 소셜 연결도 해제됐을 수 있다고 알린다 |
| 기능 꺼짐 | 503 `AUTH_068` | 고객센터(열 수 있을 때만 링크) |
| 완료 | 200 | 새 비밀번호로 로그인 |

- **완료 응답** — `{"socialAccountsUnlinked": true|false}`(#1894). 정확히 `true` 일 때만 먼저 새 비밀번호로 로그인하고 마이페이지에서 다시 연결하는 순서를 안내하고, 로그인 버튼이 `/login?next=/mypage/social` 로 간다.
  이메일이 다른 소셜로 먼저 로그인하면 별도의 소셜 전용 계정이 생기고, 그 소셜은 원래 계정에 다시 연결할 수 없기 때문이다(409 `AUTH_057`).
- **언어** — 메일 링크는 기본 언어 주소 하나다. 헤더의 언어 전환은 토큰을 잃으므로 폼 안에 다른 언어로 여는 버튼을 둔다. 같은 화면 주소에 토큰을 fragment 로만 붙여 `location.replace` 한다.
- **분석** — `visitPageFor` 가 `/password-reset` 을 null 로 두어 이벤트를 보내지 않는다. 요청 화면은 `OTHER` 다.

### 3-4. 회원 탈퇴 (`/mypage/profile`, #1935 · BE #884 · #1934)

계약 정본은 `backend/docs/api-design-guide.md` §2-4 "회원 탈퇴 실행". 규칙은 `lib/auth/withdrawal.ts`, 화면은 `components/account/Withdrawal*.tsx` 다.

- **켜짐** — 미리보기 응답의 `enabled` 가 정확히 `true` 이고 탈퇴할 수 있을 때만 "탈퇴 진행하기" 가 보인다. 칸이 없거나 다른 값이면 꺼짐이고 화면은 미리보기만이다. 프론트에는 스위치가 없다.
- **순서** — 회원(`/members/me` 의 아이디 · 이메일)과 계정 종류(`/social-accounts` 의 `passwordEnabled`) 읽기(boolean 이 아니거나 못 읽으면 추측하지 않고 다시 읽게 한다) → 안내와 본인 확인 → 네이티브 모달 `<dialog>` 로 한 번 더 확인 → 전송.
  비밀번호 계정은 현재 비밀번호를 받고, 간편 로그인 전용 계정은 칸 없이 방금 로그인한 상태여야 한다고 알린다(허용 시간은 BE 설정값이라 숫자를 쓰지 않는다).
  창이 열린 직후 500ms 의 포인터 누름은 무시한다(폼 버튼 더블클릭이 확인으로 떨어지지 않게). 비밀번호를 모르는 회원에게는 재설정 링크를 보인다.
- **탈퇴할 계정** — 다른 탭에서 계정이 바뀌면 지금 쿠키의 계정이 탈퇴된다. 간편 로그인 전용 계정은 비밀번호로도 걸러지지 않아 세 겹으로 막는다.
  1. BFF 가 화면이 읽은 회원 아이디(`x-cf-withdrawal-member` 헤더)와 **실제로 보낼 access 토큰**의 `sub` 를 대조한다. 재발급한 뒤에도 다시 본다.
     다르거나 읽을 수 없으면 게이트웨이를 부르지 않고 409 `BFF_008` 이다(재발급했으면 새 쿠키는 심는다). 헤더는 게이트웨이로 넘기지 않는다.
  2. 폼과 마지막 확인에 "탈퇴할 계정: 이메일" 을 보인다. 위의 회원 정보 폼은 옛 계정을 보이고 있을 수 있다.
  3. 단계가 열린 동안 세션 변경 알림(`watchSessionChanges`)이나 bfcache 복원(`pageshow` 의 `persisted`)을 받으면 단계를 닫는다. 보내는 중이면 그 결과부터 처리한다.
- **비밀번호** — 컴포넌트 상태에만 두고 보내는 순간 · 확인을 취소할 때 · 화면을 떠날 때(`pagehide`) 비운다. 두 번 누름은 상태가 아니라 ref 로 막는다.
- **BFF** — 본문에서는 `currentPassword` 문자열만 읽고 refresh 는 쿠키에서 넣는다. 일반 프록시로 보내면 401 뒤 재발급이 refresh 를 회전시키는데 본문에는 옛 refresh 가 남는다.
  일반 프록시는 이 경로의 `POST` 를 변형 표기까지 404 `BFF_001` 로 막는다. 미리보기 `GET` 은 그대로 중계한다.
  access 가 없으면 먼저 재발급하고, 첫 401 이면 재발급한 뒤 새 토큰 쌍으로 한 번만 다시 보낸다. 그 밖의 응답 · 연결 끊김에는 다시 보내지 않는다.
  200 + `withdrawnAt` 이면 인증 쿠키와 `cf_gs` 를 지우고, 실패하면 재발급으로 받은 쿠키를 심는다. 모양이 다른 2xx 는 `BFF_002` 503 이다. JSON 객체가 아닌 본문은 refresh 를 넣지 않고 `{}` 로 보내 BE 가 거절하게 한다.

| 응답 | 화면 |
|------|------|
| 200 `{ withdrawnAt }` | `/withdrawal/complete` 로 replace |
| 응답 없음(30초) · 401 · 404 · `AUTH_013` · `AUTH_075` · 그 밖의 5xx(`BFF_002` 포함) · 모양이 다른 200 | **결과를 모른다.** 다시 보내지 않는다. "다시 로그인하고 확인하기" 가 로그아웃한 뒤(실패해도) `/login?next=/mypage/profile` 로 보낸다 |
| 400 `AUTH_058` · `AUTH_105` | 비밀번호 칸의 오류 |
| 400 `AUTH_073` | 가입한 간편 로그인으로 다시 로그인하게 한다 |
| 409 `AUTH_072` | 미리보기를 다시 읽어 막는 사유를 보인다 |
| 409 `AUTH_004` · 계정 종류와 맞지 않는 `AUTH_058` · `AUTH_073` | 계정 종류를 다시 읽고 처음부터 |
| 503 `AUTH_071` | 기능 꺼짐 안내, 단계를 닫는다 |
| 409 `BFF_008` | 계정이 바뀌었을 수 있다고 알리고 단계를 닫는다(세션 변경 알림을 받았을 때와 같다) |
| 409 `AUTH_074` · 503 `AUTH_060` · `AUTH_065` · 429 · 그 밖의 4xx | 단계에 남아 알린다. 429 는 버튼 쿨다운 |

- **완료 화면** — `/withdrawal/complete` 는 로그인이 필요 없고 noindex 이며 사이트맵에 없다. 로그인 뒤 돌아갈 경로로 쓰지 않는다(`safeReturnPath`).
  주소만 열어도 완료라고 하면 거짓 안내라, 방금 이 탭에서 성공했다는 표시(모듈 메모리)가 있고 로그인돼 있지 않을 때만 완료를 알린다. 새로 고치거나 떠났다 돌아오면 중립 안내다.
  보내는 중에 앱 안에서 화면을 떠났으면 결과가 온 뒤 이 화면으로 옮긴다 — 성공이면 완료, 결과를 모르면 같은 "결과를 모름" 안내다. 탈퇴하지 않은 것이 확실하면 옮기지 않는다.
- **문구** — 정보 보관 기간, 완료 메일, 카카오 · 네이버 쪽 연결 기록 삭제를 약속하지 않고 모든 정보를 지운다고 하지 않는다(BE 가 정하지 않았다). `withdrawal.test.ts` 가 지킨다.

## 4. 헬스체크

각 앱 `GET /api/health` → 게이트웨이 `/actuator/health` 결과로 `{ app, gateway }`. 게이트웨이 DOWN 이면 503.

## 5. 언어 (i18n, #31)

스토어프론트 화면은 모두 `app/[locale]/...` 아래 하나다. 바깥 URL 은 `src/proxy.ts` 가 `/[locale]/...` 로 바꿔 넣는다(규칙 정본 `src/lib/i18n/routing.ts`).

| 방식 | 국문 | 영문 | 켜는 법 |
|------|------|------|---------|
| 경로 (기본) | `/shop` | `/en/shop` | 그대로 |
| 호스트 | `example.com/shop` | `en.example.com/shop` | env `LOCALE_HOSTS=en=en.example.com` |

- 정식 주소가 아닌 요청은 308 로 보낸다: `/ko/...` → `/...`, 언어 호스트의 `/en/...` → `/...`, 기본 호스트의 `/en/...`(호스트 방식일 때) → 언어 호스트, 영문 전용 호스트의 `/ko/...` → 국문의 정식 호스트.
- 브라우저 언어(Accept-Language)로 자동으로 보내지 않는다. 같은 주소는 누구에게나 같은 언어다(검색 노출 · 공유 링크).
- 언어 목록 · 기본 언어는 브랜드 설정(`brand.locales` · `defaultLocale`), 전용 호스트는 배포 env 다(환경마다 도메인이 다르다).
- 서버는 `getI18n()`(`lib/i18n/server.ts`, `next/root-params`)으로 언어 · 사전 · 브랜드 문구를 읽는다. 클라이언트는 `LocaleProvider` 의 `useLocale()` · `useLocalizedHref()` 를 쓴다.
- 링크는 `next/link` 대신 `@/components/i18n/Link` — 앱 경로('/shop')에 언어 접두어를 붙인다. 언어 전환만 `<a>`(루트 레이아웃이 달라 문서를 새로 받는다).
- 언어 전환(`LanguageLinks`)은 **같은 화면 · 같은 쿼리**의 다른 언어로 간다. 서버는 각 언어 메인 주소로 그리고(JS 전 기본값), 링크를 가리키거나 누를 때 `window.location` 으로 주소를 만든다(`switchLocaleHref`). 렌더 중에 `usePathname()` · `window` 를 읽지 않는다 — rewrite 뒤 브라우저 주소와 다를 수 있고 hydration 이 어긋난다.
- 게이트웨이 요청에 스토어 언어를 `Accept-Language` 로 싣는다(`serverFetch`, 클라이언트 `apiFetch` 호출부). BFF 는 이 헤더를 넘긴다.
- 페이지는 `generateMetadata` 에서 `localeAlternates(path)` 로 canonical · hreflang(+ `x-default`)을 낸다. 절대 주소는 `NEXT_PUBLIC_SITE_URL` 이 기준이다.
- `/sitemap.xml`에는 공개 진입점인 홈과 SHOP의 정식 주소를 싣는다. 경로 방식에서는 한 파일에 양쪽 언어, 전용 호스트 방식에서는 각 호스트의 주소만 `loc`으로 싣는다. 언어별 링크와 `x-default`는 HTML과 같다.
  `/robots.txt`는 같은 호스트의 사이트맵을 알린다. 두 응답은 설정된 주소만 사용한다. 상품 상세는 페이지별 메타를 제공하고 SHOP 첫 목록의 상품 링크로 발견할 수 있다. 전체 상품 목록과 검색·회원·결제 경로는 이 사이트맵의 범위 밖이다.
- UI 문구는 `lib/i18n/dictionaries/{ko,en}.ts`. `en` 은 `Dictionary`(= ko 의 모양) 타입이라 키가 빠지면 typecheck 가 잡는다.
  - 서버 컴포넌트는 `getI18n().dict`, 클라이언트 컴포넌트는 `useDictionary()`(사전이 몇 KB 라 `LocaleProvider` 에 통째로 싣는다). 서버 · 클라이언트 양쪽에서 쓰는 화면 조각(`ProductCard`)은 클라이언트 컴포넌트로 둔다.
  - 값이 들어가는 문구는 함수 대신 `{name}` 자리표시자 + `fill(template, values)` — 사전이 서버 → 클라이언트 props 로 넘어가 직렬화돼야 한다.
  - 서버 오류는 코드로 사전 문구를 고른다. **사전에 없는 코드는 국문 스토어에서 서버 문구, 영문 스토어에서 범용 문구다**(서버 국문을 영문 화면에 보이지 않는다).
    주문서(§6-1) · 주문 액션(§7)과 같이 로그인 · 가입(`loginErrors` · `signUpErrors`), 회원 정보 · 배송지(`profileErrors` · `addressErrors`), 상품 목록 첫 페이지(SHOP `page.tsx`) · 더 보기(`ProductGrid`)도 따른다 —
    칸 오류의 범용 문구는 `auth.fieldInvalid` · `account.fieldInvalid`, 로그인 AUTH_001 은 `auth.failed`, SHOP 첫 페이지는 `shop.loadFailed`, 더 보기는 `shop.loadMoreFailed` 다.
  - 상품명 · 카테고리 · 옵션 · 판매 상태 이름 등 **운영 데이터는 사전에 두지 않는다**. BE 가 `Accept-Language` 로 고른 값을 그대로 보인다(#20).
- `[locale]/not-found.tsx` 는 없는 · 준비 중인 화면을 `notFound` 사전 문구로, `[locale]/error.tsx` 는 예상치 못한 렌더 오류를 언어 사전 문구(`routeError`)로 그리고 오류 메시지 · digest 는 보이지 않는다. 둘 다 언어 레이아웃 안이라 헤더 · 푸터가 남는다.
  언어 레이아웃(루트 레이아웃 — 브랜드 · 메뉴 · 푸터 읽기) 자체가 throw 하면 `app/global-error.tsx` 가 문서 전체를 대신한다. 언어를 알 수 없어(언어 호스트면 경로에 `/en` 이 없고 `LocaleProvider` 도 없다)
  국문 · 영문을 함께 보이고(`<html lang="ko">`, 영문 블록 `lang="en"`, `<title>` 도 병기), 전역 스타일을 직접 import 한다. 문구의 정본은 작은 모듈 `lib/i18n/global-error-copy.ts` 이고(전체 사전을 import 하면 클라이언트 번들이 커진다)
  사전의 `routeError` 는 이 값을 참조한다. 메인 링크는 i18n `Link` 가 아닌 `<a href="/">`(전체 새로 고침으로 레이아웃을 다시 받는다)이고, 오류 메시지 · digest 는 보이지 않는다.
- 금액은 클라이언트에서 `useFormatMoney()`, 서버에서 `formatMoney(money, locale)` — 영문 스토어의 KRW 는 `₩129,000`.

### 국내 시장의 카테고리 진입점 (#893)

국내 구매를 안내하는 국문 화면은 #998의 `GET /api/v1/categories/availability?market=KR`를 인증 없이 서버에서 조회한다.
조회에 성공했고 공개 카테고리 ID에 `hasSellableProducts: false`가 있으면 게시 메뉴, 홈의 해당 SHOP 링크·카테고리 상품 픽,
SHOP의 선택지에서 해당 진입점을 숨긴다. 국제 배송을 안내하는 영문 화면과 시장 판정 실패·ID 누락에는 기존 공개 규칙을 적용한다.
SHOP의 직접 링크는 기존 URL로 상품을 조회하고 선택 경로·제목·정렬을 유지한다.

### 카탈로그 표시 통화 (#20 C3)

홈 · 상품 목록 · 검색 · 상세에서 표시 통화를 고를 수 있다. 서버의 `STORE_SELECTABLE_CURRENCIES`에서 허용한 KRW · USD만 노출한다. 설정이 비어 있으면 선택기를 숨기고 기본 조회를 사용한다. 가격 서비스의 선택 통화 설정과 같은 허용 값을 쓴다. 배포 환경에서 이 값을 스토어프론트 컨테이너에 전달하는 구성은 별도 적용 대상이다.

- 선택은 `cf_catalog_currency` 호스트 범위 쿠키에 저장한다. 같은 호스트의 카탈로그 경로와 언어 전환에서 유지하며, 언어는 계속 URL · 호스트와 `Accept-Language`로 정한다. 스토어 기본값을 고르면 쿠키를 만료한다.
- 선택 통화는 상품 목록 · 검색의 첫 페이지와 후속 페이지, 상세, 메인 전시, 전시의 대체 룩과 상품별 룩·구성품 요청 URL에 `currency`로 싣는다. 미지정 요청은 쿼리를 생략한다. 전시·대체 룩의 공개 데이터 캐시는 해당 URL과 언어로 분리하며, 가격을 다른 통화로 채우거나 환산하지 않는다.
- 명시 통화는 조회 전용이다. 상세 담기, 모바일 구매 진입, 룩 함께 담기를 막는다. 기존 상품 카드는 상세 이동 링크를 제공한다. 구매 가능한 기존 기본 가격 화면으로 전환하려면 스토어 기본값을 선택한다.
- 상품 상세의 명시 통화 응답에서 그 통화로 팔지 않는 SKU의 `salePrice` · `additionalPrice`는 `null`, `soldInCurrency`는 `false`다. 명시 통화로 볼 수 없는 상품에는 통화를 다시 고를 수 있는 경로를 제공한다.

- 타입: `ProductSku.salePrice` · `additionalPrice` 는 `Money | null`, `soldInCurrency?: boolean`. 판정은 `isSoldInCurrency`(`lib/catalog/option-selection.ts`) 한 곳 —
  `soldInCurrency === false` 이거나 가격이 `null` 이면 팔지 않는다.
- 옵션 상태 우선순위(`optionValueState`): 그 통화로 파는 SKU 의 판매중 → `available`, 품절 → `soldOut`, 남은 것이 판매 종료가 아닌 미지원 SKU 면 `notSold`, 그 밖은 `unavailable`.
  `notSold` 만 남은 값은 라디오를 막고 "(이 통화로 판매하지 않음)" 을 붙인다(품절 · 선택 불가와 다른 문구). 상품이 판매중이고 `notSold` 로 보일 SKU(미지원이면서 판매 종료가 아닌 것 —
  `hasNotSoldSkus`는 `optionValueState`와 같은 판정을 쓴다)가 있으면 옵션 아래에 "일부 옵션은 선택한 통화로 판매하지 않습니다."라고 표시한다.
- 가격이 `null` 인 SKU 는 담지 않고(상세 담기 · Shop the Look 줄 · 비회원 장바구니 줄 모두), 표시가 · 가격 범위(`~`) · 추가금 줄에 쓰지 않는다. 다른 통화 값으로 채우거나 환산하지 않는다.

## 6. 장바구니 (#26)

BE 장바구니(`/api/v1/carts/me/**`, `backend/docs/order-flow-guide.md` §2-1)는 **회원 전용**이다. 비회원 줄은 브라우저에 두고 로그인 직후 병합한다.

| | 회원 | 비회원 |
|---|------|--------|
| 저장 | 서버(order-service) | `localStorage` `cf_cart` — SKU · 수량 · 맞춤 제작 입력 · 담은 시각만(`lib/cart/local-cart.ts`) |
| 담기 | `POST /items` 한 줄씩 | 로컬에 더한다. 같은 줄(SKU + 정규화한 입력, BE 와 같은 판정)은 수량을 더하고 상한(1회 최대 수량 · 99)에서 자른다. 50줄 초과는 담지 않는다 |
| 보기 | `GET` — 이름 · 옵션명 · 금액 · 상태 · 합계 모두 서버 값 | 상품마다 상세 API 로 현재 이름 · 옵션 · 단가 · 상태를 읽는다. 구매 가능한 줄의 예상 상품 합계와 로그인 안내를 표시한다 |
| 수량 · 삭제 | `PATCH` · `DELETE` — 갱신된 장바구니 전체로 바꿔 끼운다 | 로컬에서 |

- 로그인 여부는 레이아웃의 `hasSession()` 을 `SessionProvider` 로 내려 `useSignedIn()` 으로 읽는다. 쿠키가 있어도 세션이 끝났을 수 있어
  회원 API 가 401 이면 화면을 다시 그리고(router.refresh) 담기는 남은 줄을 로컬에 담는다 — 로그인하면 병합된다.
  장바구니 화면은 401 이면 다시 로그인 안내로 멈춘다(BFF 가 끝난 세션의 쿠키를 지우므로 화면을 다시 읽으면 비회원 장바구니다).
- **병합**은 레이아웃의 `CartMerge` 가 맡는다. 로그인 상태이고 로컬 줄이 있으면 화면마다 한 번 `POST /merge`(오래 담은 것부터 50줄)를 보낸다.
  병합은 **멱등하지 않다**(BE 에 멱등 키가 없어 다시 보내면 또 더해진다). 결과별 처리는 `mergeLocalCart`(`lib/cart/merge.ts`)가 정한다.
  병합 진행 · 완료는 한 번 쏘는 창 이벤트가 아니라 `lib/cart/merge-signal.ts` 의 공유 상태로 장바구니 화면에 알린다(#876).
  가입 · 로그인 화면에서 시작한 병합이 `/cart` 로 옮겨 가는 사이에 끝나도 완료 횟수(`useSyncExternalStore`)로 마운트 때 읽히고,
  회원 장바구니는 진행 중인 병합이 끝난 뒤 읽으며(`afterCartMerge`) 마지막 요청의 응답만 반영한다 — 병합 전(빈) 응답이 늦게 와 덮지 않게.
  진행 중으로는 실제로 도는 병합만 등록한다(잠금을 못 잡아 건너뛴 실행은 넣지 않는다). 신호는 탭 안에서만 나눈다 — 다른 탭이 병합하면 이 탭은 다음 읽기 때 반영한다.

  | 결과 | 로컬 | 알림 |
  |------|------|------|
  | 성공 | 보낸 만큼만 지운다(보내는 동안 담은 줄 · 늘린 수량은 남긴다) | `skippedItems` 가 있으면 수 |
  | 502 · 504(결과 모름) | **지운다** — 서버가 반영했을 수 있어 다시 보내지 않는다 | 장바구니를 확인하라고 |
  | 400(형식 오류) | 400 이고 `fieldErrors` 의 `items[i]` 가 줄을 가리키면 그 줄을 빼고 나머지를 **한 번** 다시 보낸다(요청 전체가 거절돼 아무것도 반영되지 않았다). 뺀 줄은 다시 보낸 결과가 성공 · 다시 400 일 때만 지우고, 그 밖(401 · 429 · 503 · 연결 실패)이면 남겨 다음 병합에서 다시 판정한다 — 502 · 504 는 다시 보낸 줄만 지운다. 항목을 가릴 수 없거나 다시 보낸 것도 400 이면 보낸 줄을 지운다 | 옮기지 못한 수 |
  | 401 | 둔다, 화면을 다시 그린다 | 없음 |
  | 429 · 503 · 500 · 연결 실패 | 둔다, 다음 화면에서 다시 보낸다 | 없음 |

  연결 실패는 대개 요청이 나가지 않은 경우(오프라인)라 다시 보낸다 — 드물게 두 번 더해질 수 있지만 상한에서 잘린다.
  두 탭이 같은 로컬 줄을 동시에 보내지 않게 **Web Locks**(`cf-cart-merge`, 잡지 못하면 건너뜀)로 한 번만 돌리고 잠금 안에서 로컬을 다시 읽는다.
  로컬 줄은 BE 제약(맞춤 제작 키 형식 · 값 1~500자 · 20개)을 어기면 읽을 때 버린다 — 한 줄 때문에 병합 전체가 400 이 되지 않게.
  맞춤 제작 TEXT 입력은 상품 정의에 상한이 없어도 500자에서 막는다.
- **맞춤 입력 문자(#263)** — BE 는 value 에 제어 문자(`\p{Cc}`, 탭 · 개행 · NUL 포함)나 짝 없는 서로게이트가 있으면 400 `CART_115` 다(`order-flow-guide.md` §2-1).
  같은 판정(`lib/cart/custom-input.ts`)으로 탭 · 개행은 공백 하나로, 그 밖은 지운다. 적용하는 곳은 TEXT 입력 단계(붙여넣기 포함, `CustomOrderFields`),
  줄 정규화(`normalizeOptions` — 로컬 담기 · 줄 판정 · 회원 담기 · 병합 요청), 로컬 장바구니 읽기(규칙 전에 저장된 줄 — 지워서 같은 줄이 되면 합친다)다.
  서식 문자(이모지 ZWJ 등)는 막지 않는다.
- **담기 버튼**(상세 구매 패널 · Shop the Look)은 `useCartAction()` 하나로 진행 중 · 429 쿨다운 · 결과 문구를 다룬다. 담은 뒤에는 버튼 아래에
  결과와 장바구니 링크를 보이고 머무른다. Shop the Look 은 줄마다 차례로 담고, 한 줄이 거절돼도(상한 · 품절) 나머지는 담아 담긴 수와 이유를 함께 알린다.
  429 · 연결 실패면 멈춘다(나머지도 같다).
  429 쿨다운 중에는 선택(옵션 · 수량 · 맞춤 입력)을 바꿔도 요청 제한 안내를 지우지 않는다 — 막힌 버튼의 이유가 보이게(#91).
- 오류 문구는 `CART_*` 코드로 사전(`dict.cart.errors`)에서 고른다. 서버 메시지는 그대로 보이지 않는다(영문 스토어).
- 맞춤 제작 입력은 필수 칸을 채워야 담을 수 있다. 입력값이 상품 정의에 맞는지는 주문 생성(#13)이 본다. 회원 줄 응답에는 입력 항목 이름(label)이
  없어 키(`fieldKey`)를 그대로 보인다 — BE 응답에 생기면 바꾼다. 회원 줄에는 썸네일도 없어 양쪽 모두 이미지 없이 그린다.
- **프리오더 안내(#60)** — 줄의 옵션 아래에 `프리오더 · ○월 ○일부터 순차 발송` 을 보인다. 비회원 줄은 이미 읽는 상품 상세의 `preorder` 로 안다.
  회원 줄은 장바구니 응답(`CartLine`)에 프리오더 정보가 없어 보이지 않는다 — BE 장바구니 응답에 생기면 `memberLineView` 에서 채운다. 주문서도 같다.
- **비회원 예상 상품 합계(#893)** — 공개 상품 상세를 모두 조회하면 현재 SKU 단가(최소 화폐 단위)와 로컬 수량으로 배송비를 제외한 합계를 표시한다.
  판매 중이고 수량이 상한 안인 줄만 포함한다. 조회 실패·통화 혼합·계산 범위 초과 또는 구매 가능 줄이 없으면 금액을 표시하지 않는다.
  이 값은 비회원 화면 안내 전용이다. 최신 가격과 배송비는 로그인 후 서버의 주문서 견적에서 확인한다.
- 주문하기는 구매 가능한 줄이 있을 때 주문서(`/checkout`, §6-1)로 가는 링크다. 없으면 막아 둔다. 비회원 장바구니에는 주문하기가 없다(로그인 링크).

### 6-1. 주문서 (`/checkout`, #26 · BE #13 B2 · C3)

- **진입** — 견적 API 가 로그인 회원만 받으므로 `requireSession('/checkout')`. 장바구니 · 배송지는 이 화면이 브라우저에서 직접 읽는다(장바구니 화면에서 넘겨받지 않는다 — 새로 고쳐도 같은 주문서다).
  401(어느 API 든)이면 다시 로그인 안내로 멈춘다.
- **주문할 줄** — 장바구니에서 구매 가능하고(ON_SALE) 수량이 상한 안인 줄만(`orderLines`, 장바구니 합계와 같은 기준). 판매 불가 줄을 하나라도 보내면 견적 전체가 409 `ORDER_003` 이라 미리 빼고,
  뺀 줄 수를 장바구니 링크와 함께 알린다. 구매 가능한 줄이 없으면 견적하지 않는다.
- **배송지** — 저장된 배송지에서 고르거나(기본 배송지 → 첫 배송지 순으로 먼저 선택), 이 주문에만 쓰는 새 배송지를 입력한다(`AddressForm`, 배송지 목록에 저장하지 않는다).
  저장된 배송지가 없으면 새 배송지 폼이 바로 열리고 취소가 없다(돌아갈 곳이 없다). 새 배송지 입력을 취소하면 직전에 고른 배송지로 돌아간다.
  견적에는 국가 · 우편번호만 간다(`quoteDestination`, 빈 우편번호는 null). 주소 표시는 배송지 관리와 같은 `AddressDetails` 다.
  포커스는 폼이 열리면 첫 칸으로, 닫히면 새 배송지 요약의 "수정" · 돌아간 배송지 라디오로 옮긴다.
- **견적** — `POST /api/v1/orders/quotes` 를 배송지 · 줄이 바뀔 때마다 부른다(본문을 직렬화한 값이 key — 늦게 온 이전 견적은 버린다). 멱등 키는 없다(계산만 하고 저장하지 않는다).
  **금액은 응답 값만 보인다** — 상품 합계 · 배송비 · 총액과 줄 금액(요청 순서). 배송비 근거(무료배송 · 기본 배송비 · 도서산간 추가금 · 해외 무게 요금 · 아직 못 넘은 무료배송 기준)도 서버 값을 옮겨 적을 뿐 계산하지 않는다(`shippingNotes`).
  미리보기는 재고를 보지 않는다 — 재고 부족은 주문 생성에서 난다.
- **실패 자리**(`quoteFailure`) — 배송지 자리: 정책 없음 · 배송 불가 국가 · 통화(`ORDER_012~014`) · 배송지 칸 검증(`destination*`, `ORDER_116` · `121~124`).
  배송지 실패는 새 배송지를 고치는 동안(견적이 멈춰 있어도) 그대로 보이고, 배송지를 바꾸거나 견적이 되면 지운다. 금액 칸은 "배송지를 바꾸거나 고치면 다시 계산합니다" 다.
  장바구니 안내(장바구니 링크): 판매 불가 · 맞춤 입력 · 수량 상한 · 통화 혼합 · 해외 배송 정보 · 중복(`ORDER_003~008`), 무게 초과(`ORDER_015` — 고칠 곳은 수량)와 그 밖의 줄 검증.
  다시 계산 버튼: 503(`ORDER_002` · `ORDER_011`) · 429(`Retry-After` 동안 막음) · 500 · 502/504 · 연결 실패 — 미리보기는 저장하지 않아 다시 보내도 된다.
  429 쿨다운 중에도 배송지를 바꾸면 견적을 보낸다 — 막는 것은 같은 버튼(다시 계산)이고, 배송지 변경은 사용자의 새 요청이라 자동 재시도가 아니다(#91).
  문구는 `checkout.errors` 코드별 문구다. 사전에 없는 코드는 국문 스토어에서 서버 문구, 영문 스토어에서 묶음별 범용 문구다(서버 국문을 영문 화면에 보이지 않는다).
  상품 이름 목록이 붙는 코드(003 · 004 · 005 · 007 · 008)는 국문 사전에서 비워 서버 문구(이름 포함)를 쓰고, 영문 사전은 같은 뜻의 영문 문구를 둔다.
  금액이 바뀌면 스크린리더에는 총액 한 줄만 읽힌다(`role="status"`), 실패는 `role="alert"` 다.
- **주문하기**(`POST /api/v1/orders`, BE #13 C3) — 지금 보이는 견적이 있을 때만 누를 수 있다. 본문은 견적과 같은 줄 · 배송지 전체(`savedShippingAddress` · `draftShippingAddress`) ·
  `expectedTotalAmount`(보이는 견적 총액, `orderRequest`)다. 서버가 다시 계산해 다르면 재고를 잡기 전에 409 `ORDER_010` 이다 — 화면은 금액을 계산하지 않는다.
  - **멱등 키** — 누름 한 번이 시도 하나이고 `createIdempotencyKey()` 로 키를 하나 만든다. 같은 키로 다시 보내도 되는 실패(5xx · 502/504 · 503 · 연결 실패 · 봉투 아님 · 429 · 409 `ORDER_018` 처리 중)로 끝나면
    시도를 남겨 두고, 다음 누름의 본문이 같으면 같은 키를 쓴다(`nextAttempt`). 그 밖의 4xx 는 시도가 끝난 것이라 다음은 새 키다. 본문이 바뀌면(배송지 · 새 견적) 언제나 새 키다 — 같은 키 다른 본문은 409 `ORDER_019`.
    새로 고치면 남겨 둔 시도는 사라진다(미결제 주문은 결제 기한이 지나면 만료된다 — 만료 스케줄러는 BE #96).
  - **더블 클릭** — 요청 중에는 버튼과 배송지 선택을 막는다. 상태 반영 전 두 번째 클릭은 ref 로 막는다. 429 면 주문 쓰기 전용 `useRetryCooldown` 으로 `Retry-After` 동안 막는다(견적 버튼과 따로, #91).
  - **실패**(`orderFailure`) — 금액 변경(`ORDER_010`): 안내 후 견적을 다시 받는다(새 총액 확인 뒤 다시 누름). 재고 부족(`ORDER_016`): 장바구니 링크와 함께 안내.
    활성 주문 시도 상한(409 `ORDER_022`): 잠시 뒤 다시 누르라는 문구에 주문 내역(`/mypage/orders`, §7) 링크를 덧붙인다 — 상한은 30분 창의 모든 시도를 세므로
    결제 대기 주문이 있다고 단정하지 않지만, 있으면 새로 만들지 않고 이어 결제할 수 있다(#425 · #28). 다음 누름은 새 키다.
    장바구니 · 배송지 코드는 견적과 같은 자리로 가르고, 배송지 칸 검증(`shippingAddress.*`, `ORDER_117~128` · `138~140`)은 서버 문구에 필드 이름이 섞여 있어 `checkout.orderErrors` 사전 문구만 쓴다.
    제어 문자 · 짝 없는 서로게이트(400 `ORDER_143`, BE #426 · FE #708)는 칸 오류로 온다 — `shippingAddress.*` 면 칸 이름(`checkout.addressFieldNames`)을 넣은 배송지 문구,
    `items[].customOptions[].value` 면 장바구니 안내(`checkout.errors.ORDER_143`, 견적도 같다)다. 입력 단계에서는 배송지 폼(`AddressForm`, 주문서 새 배송지 · 마이페이지 배송지)의
    모든 텍스트 칸이 맞춤 입력과 같은 판정(`stripRejectedCharacters`)으로 지우고, 보내기 직전 `toAddressBody` 가 한 번 더 지운다. 이미 저장된 배송지는 고치지 않고 보낸다(서버가 정본 — 안내 후 배송지 관리에서 고친다).
    실패 안내는 같은 배송지 · 줄에서만 보이고, 배송지를 바꾸면 사라진다.
  - **주문 뒤** — 결제 화면(`/checkout/payment?orderId=`, §6-2)으로 `router.replace` 한다(뒤로 가기로 주문서에 돌아와 같은 주문을 또 만들지 않게).
    BE 가 장바구니를 비우지 않고, 결제 완료 뒤에도 비우지 않는다(§6-2).

### 6-2. 결제 (`/checkout/payment`, #27 · BE #14)

토스페이먼츠 **결제위젯**(SDK `@tosspayments/tosspayments-sdk`, 클라이언트 키 `test_gck_` · `live_gck_` — `NEXT_PUBLIC_TOSS_CLIENT_KEY`)이다. 계약 정본은 `backend/docs/payment-guide.md` §3-4 · §4.
흐름 · 실패 판정은 `lib/checkout/payment.ts` 한 곳이고, 화면은 `PaymentView` · `PaymentResult` · `PaymentFailed` 다. 세 화면 모두 noindex 이고 결제 · 성공 화면은 `requireSession` 이다.

| 경로 | 하는 일 |
|------|---------|
| `/checkout/payment?orderId=` | 결제 준비 `POST /api/v1/payments {orderId}` → READY 면 위젯(`setAmount` · `renderPaymentMethods` · `renderAgreement`) → 결제하기 `requestPayment({ orderId: pgOrderId, orderName, successUrl, failUrl })` |
| `/checkout/payment/success?paymentKey&orderId&amount&order` | 쿼리 검증 → 승인 `POST /api/v1/payments/confirm` + `Idempotency-Key` → DONE · FAILED · UNKNOWN |
| `/checkout/payment/fail?code&message&orderId&order` | API 없음. 취소 · 실패 안내 + 다시 결제 |

- **금액** — 위젯 · 화면 모두 준비 응답의 금액 그대로다(`formatMoney`). 성공 복귀의 `amount` 는 변조될 수 있어 서버가 결제 시도와 대조한다(400 `PAYMENT_008`).
- **위젯** — `customerKey` 는 `ANONYMOUS`(회원 식별자를 토스에 넘기지 않고 저장 결제수단을 쓰지 않는다). 키가 없거나 결제위젯 키 형식이 아니면(`widgetClientKey` — 시크릿 키를 잘못 넣어도 브라우저로 보내지 않는다) 위젯 없이 결제 불가 안내다.
  StrictMode effect 이중 실행에 같은 자리에 두 번 그리지 않게 ref 로 한 번만 그린다. SDK 로드 · 렌더 실패는 다시 시도 버튼이다(오류 내용은 남기지 않는다). SDK 는 `js.tosspayments.com` 스크립트를 불러온다 — CSP 를 도입하면 이 출처를 허용한다.
- **복귀 주소** — 지금 origin + 지금 언어 접두어 + `?order=<주문 아이디>`(`paymentReturnUrls`, `Link` 와 같은 규칙 — 언어 호스트 방식이면 그 호스트). 토스가 결과 쿼리를 덧붙인다.
- **준비 응답이 READY 가 아니면 위젯을 띄우지 않는다** — DONE 은 결제 완료 안내, IN_PROGRESS · UNKNOWN 은 "다시 결제하지 말고 잠시 후 확인" 안내(이중 결제 방지).
- **준비 실패**(`prepareFailure`) — 401 로그인 안내, `PAYMENT_002` · `003` · `004` · `005` 와 그 밖의 4xx 는 사전 문구 + 장바구니, `PAYMENT_015`(결제 게이트 닫힘)는 결제 불가 안내,
  `PAYMENT_012` · `011` · 5xx · 연결 실패 · 429 는 다시 시도(429 는 `useRetryCooldown`). 결제 준비는 주문당 활성 시도 하나라 멱등 키가 없다.
- **승인 멱등 키** — 결제 시도(pgOrderId)마다 UUID 하나를 이 탭 sessionStorage `cf.pay.confirm.<pgOrderId>` 에 둔다(값은 키뿐, 결제키는 담지 않는다. 저장소를 못 쓰면 메모리).
  새로 고침 · 다시 확인 · 로그인 뒤 같은 주소로 돌아와도 같은 키라 서버가 처음 결과(현재 상태)를 돌려준다. StrictMode 이중 실행은 ref 로 막는다. 성공 뒤 주소는 그대로 둔다.
- **승인 결과** — DONE: 주문 번호 · 주문명 · 결제수단 · 금액(서버 값)과 주문 상세. FAILED: 사전 문구(서버 `failure.message` 를 보이지 않는다) + 그 주문의 다시 결제(새 준비 → 새 pgOrderId).
  UNKNOWN · IN_PROGRESS: `GET /api/v1/payments/{paymentId}` 를 3 · 5 · 8 · 13 · 21초 뒤 조회(GET 이라 자동 조회 허용)한다. 그래도 모르면 다시 확인(조회를 처음부터)과 서버 주문번호로 주문 상세 링크를 제공한다. **다시 결제 버튼을 두지 않는다.**
  수동 조회 중에는 중복 결제 경고와 주문 상세를 유지하고, 다시 확인의 키보드 초점을 유지한 채 중복 활성화를 막는다.
  서버가 결과를 확정하거나 로그인 안내로 바뀌면 결과 영역 안에 있던 초점만 새 안내로 옮긴다.
  상태 조회에서 401을 받으면 로그인 뒤 같은 언어의 주문 상세로 이동한다. 최초 승인 요청의 401은 같은 결제 복귀 주소로 돌아간다.
- **승인 실패**(`confirmFailure`) — 자동으로 다시 보내지 않는다(`api-client.md` §3).

  | 묶음 | 코드 | 화면 |
  |------|------|------|
  | 같은 키로 다시 확인 | 503 `PAYMENT_010`(청구 없음 — 계약의 `Retry-After: 5` 동안 버튼을 막는다. 503 의 Retry-After 는 `ApiError` 에 실리지 않는다) · 409 `PAYMENT_007` · 500 `PAYMENT_013` · 503 `PAYMENT_011` · 5xx · 502/504 · 연결 실패 · 봉투 아님 · 429 | 다시 확인 버튼 |
  | 다시 결제 | 409 `PAYMENT_006`(끝난 시도) | 결제 화면(`order` 쿼리가 없으면 장바구니) |
  | 불일치 | 400 `PAYMENT_008` · `009` · 409 `PAYMENT_014` | 고객센터 안내. 다시 결제 · 다시 확인 없음 |
  | 주문 | `PAYMENT_002` · `003` · `004` · `012`(승인 직전 주문 재확인 실패, 청구 없음) | 사전 문구 + 장바구니 |
  | 끝 | 404 `PAYMENT_001` · 503 `PAYMENT_015` · 그 밖의 4xx | 사전 문구 |
  | 로그인 | 401 | 다시 로그인 → 같은 주소(같은 키) |

- **실패 복귀** — `PAY_PROCESS_CANCELED`(사용자 취소)는 취소 문구, 그 밖은 일반 실패 문구다. 쿼리의 `message` 는 보이지 않는다 —
  누구나 링크로 지어낼 수 있어 우리 도메인에 임의 문구(피싱 안내)를 띄우는 통로가 된다. 다시 결제는 `order` 쿼리가 숫자일 때만 결제 화면으로, 아니면 장바구니로. 결제창 요청 자체의 SDK 오류도 같은 원칙이다(`USER_CANCEL` 은 안내, 그 밖은 국문 SDK 메시지 · 범용 문구).
- **장바구니는 비우지 않는다** — 결제 완료(DONE) → 주문 반영(PAID)은 BE #308 전이라 DONE 이 PAID 를 보장하지 않는다. 비우는 시점은 #308 뒤에 정한다.
- **남은 것** — 영문 스토어 USD 결제(PayPal, `PAYMENT_005`)는 #31, 결제 쓰기 요청 제한은 BE #440, 미확정 결제 확정 스케줄러는 BE #15 다.
- **알려진 한계(되돌린 READY)** — 승인이 503 `PAYMENT_010` 으로 끝나면 결제 시도는 결제키를 가진 채 READY 로 돌아간다(`payment-guide.md` §5).
  고객이 "다시 확인" 대신 결제 화면으로 다시 오면 준비 응답이 같은 READY 라 위젯이 다시 뜨고, 새로 인증한 결제키는 400 `PAYMENT_009`(불일치 안내)로 끝난다.
  청구는 없지만 그 주문은 BE #15 정리 전까지 결제할 수 없다. 준비 응답에 결제키 유무가 없어 FE 만으로는 가를 수 없다 — BE 에 준비 응답 표시 칸을 요청할 대상이다.
- **`PAYMENT_013` 다시 확인** — 승인 결과 기록 실패 뒤 다시 확인은 승인을 같은 키로 다시 보낸다(이 시점에는 paymentId 가 없어 상태 조회를 못 한다). 행이 IN_PROGRESS 로 남으면 BE #15 전까지 `PAYMENT_007` 만 받는다.

## 7. 마이페이지 (#28)

| 경로 | 내용 | API |
|------|------|-----|
| `/mypage` | 하위 화면 메뉴 | — |
| `/mypage/orders` | 주문 내역 — 최신순 조각을 "더 보기"로 이어 붙인다 | `GET /api/v1/orders?page&size=20` (BE #16 PR-1) |
| `/mypage/orders/[orderId]` | 주문 상세 · 결제 이어하기 · 전체 및 일부 취소 · 구매 확정 · 반품 접수 · 배송 조회 · 취소 · 반품 내역 | `GET /api/v1/orders/{orderId}` · `POST .../cancellation` (BE #16 PR-1) · `POST .../partial-cancellations/quotes` · `POST .../partial-cancellations` (BE #895) · `GET /api/v1/deliveries?orderId=` (BE #18 PR-B2) · `GET .../claims` (BE #609) |
| `/mypage/profile` | 회원 정보 수정 — 이메일은 읽기만 | `GET` · `PATCH /api/v1/members/me` |
| `/mypage/addresses` | 배송지 목록 · 추가 · 수정 · 삭제 · 기본 지정 | `/api/v1/members/me/shipping-addresses/**` (BE #7) |
| `/mypage/social` | 카카오 · 네이버 간편 로그인 연결 — 연결 여부 · 비밀번호 재인증 후 연결 · 해제(§3-2) | `/api/v1/members/me/social-accounts/**` (BE #355 · #1895) |

- **진입** — 인증 쿠키가 없으면 서버에서 `/login?next=<경로>` 로 보낸다(`requireSession`, `lib/auth/require-session.ts`).
  쿠키가 있어도 세션이 끝났을 수 있어, 화면의 API 가 401 이면 다시 로그인 안내(`SignedOutNotice`)로 멈춘다.
- **읽기 · 쓰기는 브라우저에서 BFF 로** 한다(`apiFetch`). RSC(`serverFetch`)는 재발급을 못 해 만료된 access 쿠키로는 401 이 난다.
  국가 선택지만 서버에서 읽는다(해외 배송 정책 — 공개 API).
- **주문 내역 · 상세**(`lib/orders/history.ts`, 계약 정본 `backend/docs/api-design-guide.md` §2-17) — 금액 · 상태 · 주문 이름은 서버 값이다.
  상태 이름은 국문 스토어에서 서버 `status.name`, 영문 스토어에서 코드로 사전(`orders.statuses`)을 고른다(서버 이름은 국문 고정).
  상태 설명도 같은 방식이다 — 국문은 서버 `status.description`, 영문은 사전 `orders.statusDescriptions`(사전에 없는 코드는 국문 설명을 섞지 않고 생략, `statusDescription`).
  주문 이름(`"첫 상품명 외 N건"`)은 서버가 국문으로 만들어 영문 스토어에도 그대로 보인다 — BE 가 언어별로 주거나 항목 수를 따로 주면 바꾼다.
  목록은 OFFSET 조각이라 그 사이 새 주문이 생기면 앞 조각의 주문이 다시 올 수 있어 아이디로 거른다(`appendOrders`). 상세 경로의 주문 아이디는 양의 정수 문자열만 받고(그 밖은 not-found), number 로 바꾸지 않는다.
  - **결제 이어하기** — 결제 대기(`PENDING_PAYMENT`)이고 결제 기한(`paymentDueAt`) 전일 때만 결제 화면(`/checkout/payment?orderId=`, §6-2)으로 가는 링크를 둔다.
    시각 비교는 표시 판단이고 결제 가능 여부는 결제 준비 API 가 정한다(기한 임박 · 지남 `PAYMENT_004`).
  - **결제 전 취소** — 버튼은 서버 `cancelable` 일 때만이다. 사유는 BE 코드 네 가지(`CANCEL_REASONS`) 중 라디오로 고르고 자유 입력은 없다.
    BE 에 멱등 키가 없고 취소는 멱등(이미 취소면 200)이다. 응답(취소된 상세)으로 화면을 바꿔 끼운다. 요청 중 버튼을 막고 상태 반영 전 두 번째 클릭은 ref 로 막는다.
    실패(`cancelFailure`): 409 `ORDER_020`(결제 완료 · 만료가 먼저 — `@Version` 경합에서 진 경우 포함) · 404 · 결과 모름(502/504 · 5xx · 연결 실패)은 문구를 보이고 **상세를 다시 읽는다**
    — 아직 취소할 수 있으면 다시 누르면 된다. 429 는 주문 쓰기 버킷이라 `useRetryCooldown` 으로 막고, 503 · 그 밖의 4xx 는 문구만이다. 문구는 사전(`orders.cancelErrors`)만 쓴다(서버 409 문구에 국문 상태 이름이 섞인다).
  - **결제 진행 중 취소** — 결제창을 연 채 · 결제가 `UNKNOWN` · `IN_PROGRESS` 로 남은 채 취소하면 PG 승인이 취소된 주문에 대해 끝날 수 있다(BE #308 이 전액 취소).
    주문 응답에 결제 상태가 없어 화면이 막을 수 없어 취소 패널에 안내만 둔다 — 결제 요약이 생기면(#308) 결제 진행 중에는 취소 버튼을 막는다.
  - **결제 후 일부 취소**(#898 · BE #895) — 결제 완료(`PAID`)이고 상세 `partialCancelable` 이 true 면 남은 수량(`quantity − canceledQuantity`) 안에서 일부 취소할 수 있다.
    환불 금액 확인을 누를 때만 미리보기를 호출한다. 미리보기와 접수에는 같은 주문 쓰기 제한을 적용한다. 확인 단계에서 UUID 키 하나와 서버의 `refund.refundAmount` 를 포함한 접수 본문을 만들고,
    결과 미확정 · 5xx · `ORDER_025` · 429 뒤에는 같은 키와 본문으로 재시도한다. `ORDER_051` 이면 환불 금액을 다시 확인한다. 접수 201 · 재생 200 뒤 주문 상세와 클레임을 다시 읽고,
    `CANCEL_REQUESTED` 면 취소 처리 중으로 안내한다. `ORDER_036` 은 환불이 끝났으므로 주문 반영 여부를 확인한다.
  - **배송 조회**(`lib/orders/delivery.ts`, 계약 정본 `backend/docs/api-design-guide.md` §2-19) — 상세와 함께 `GET /api/v1/deliveries?orderId=` 를 따로 읽는다.
    송장이 없으면(출고 전 · 남의 주문 · 출고 반영 전) 200 + `null` 이라 배송 자리를 그리지 않는다. 배송 완료가 주문에 반영되기 전이면 서버가 배송 중으로 내린다(주문 상세와 맞춘다).
    택배사 · 송장 번호 · 배송 상태 · 출고 · 배송 완료 일시를 보이고, 상태 · 택배사 이름은 주문 상태와 같은 방식(국문 서버 이름, 영문 사전 `orders.deliveryStatuses` · `orders.carriers`)이고,
    상태 설명도 국문 서버 `status.description`, 영문 사전 `orders.deliveryStatusDescriptions`(없는 코드는 생략, `deliveryDescription`)다.
    서버 택배사 추적(`ShipmentTrackingPort`)은 후속이라 택배사 공개 조회 주소에 송장 번호를 붙인 링크를 새 창으로 연다(`trackingUrl`, `OTHER` · 모르는 택배사 · 형식이 어긋난 송장 번호는 링크 없음).
    배송 조회가 실패해도 상세는 그대로 보이고 배송 자리에서만 다시 불러온다(401 · 404 는 상세 쪽이 같이 받아 화면을 바꾼다).
  - **반품 접수** — 항목은 서버가 준 주문 항목 아이디(`items[].orderItemId`, BE #609 — 늘 온다)로 고르고 본문에 그대로 싣는다.
    항목별 남은 수량은 응답에 없어 주문 수량을 상한으로 쓰고, 넘으면 서버가 409 `ORDER_030` 으로 거절한다.
  - **취소 · 반품 내역**(`lib/orders/claims.ts`, BE #609) — 상세와 함께 `GET /api/v1/orders/{orderId}/claims` 를 따로 읽는다(최신순 전체, 없으면 `[]` 라 자리를 그리지 않는다).
    클레임마다 유형 · 상태 · 접수 일시와 항목(주문 항목 아이디로 상세의 상품명 · 옵션을 찾는다) · 수량 · 사유를 보인다.
    유형 · 사유 이름은 주문 상태와 같은 방식(국문 서버 이름, 영문 사전 `orders.claimTypes` · 취소 · 반품 사유 사전)이다.
    상태는 서버 이름이 운영자 말(환불 실패 · 재고 복원 실패)이라 두 언어 모두 고객용 묶음 사전(`orders.claimStatuses`)이다 — `REFUND_FAILED` · `RESTORATION_FAILED` · 모르는 상태는 "처리 중".
    응답 모양이 어긋난 클레임이 하나라도 있으면 실패로 보인다(`parseOrderClaims` — 한 건을 조용히 빼지 않는다). 실패해도 상세는 그대로 보이고 그 자리에서만 다시 불러온다.
    취소 · 반품 접수 뒤, 그리고 실패 뒤 상세를 다시 읽을 때 함께 다시 읽는다. 환불 예정액은 아직 보이지 않는다(부분 취소 · 환불액 표시는 BE #16 PR-2b 뒤).
  - **아직 없는 것** — 결제 후 부분 취소 · 취소 응답의 환불액 표시(BE #16 PR-2b 뒤), 취소 실패 사유 노출(BE #17 뒤).
- **회원 정보** — 바뀐 칸만 `PATCH` 하고, 바뀐 것이 없으면 보내지 않는다(보내면 400 `AUTH_115`). 이름은 앞뒤 공백, 연락처는 하이픈 · 공백을 빼고 비교한다.
  연락처를 비우면 `""`(BE 의 "지우기")를 보낸다. 동시 수정(409 `AUTH_004`)이면 다시 읽어 와 확인 후 다시 저장하게 한다(`lib/account/profile-form.ts`).
- **배송지** — 쓰기가 끝나면 목록을 다시 읽는다. 기본 승격(기본을 지우면 최근 주소) · 정렬(기본 먼저, 최신순)을 화면에서 흉내 내지 않는다.
  - 추가·수정 폼은 목록 재조회가 끝날 때까지 입력과 저장을 잠근다.
  - 전체 교체(`PUT`)는 보내지 않은 선택 칸을 지우므로 언제나 모든 칸을 싣는다. 빈 선택 칸은 null 이다(`toAddressBody`). 기본 여부는 추가에서만 보낸다.
  - 다른 요청이 먼저 바꿨거나(409 `AUTH_022`) 이미 없는 주소(404 `AUTH_020`)면 목록을 다시 읽고 알린다. 상한(409 `AUTH_021`) · 회원 잠금 대기(409 `AUTH_023`)는 문구만이다.
    추가 버튼은 목록의 `maxCount` 에 닿으면 막는다.
  - 결과를 모르는 실패(502 · 504 · 연결 끊김)면 목록을 다시 읽은 뒤 폼을 닫아 반영 여부를 확인하게 한다. 배송지 쓰기에는 멱등 키가 없어
    다시 저장하면 같은 주소가 하나 더 생길 수 있다(`isUnknownOutcome`, `api-client.md` §3).
  - 국내 주소는 도시 · 주 칸을 보이지 않고 null 로 보낸다 — 해외에서 국내로 바꾼 뒤 숨은 값이 저장되지 않게.
  - 오류 문구는 `AUTH_*` 코드로 사전(`dict.account.errors`)에서 고른다. 칸 오류는 `fieldErrors[].field` 로 칸에 붙인다.
  - 형식 검증(연락처 · 우편번호 · 국가별 필수 칸)은 BE 가 정본이다. 화면은 필수 표시(국내 우편번호 · 해외 도시)와 길이만 브라우저에 맡긴다.
- **국가** — 국내(KR)가 맨 앞이고, 나머지는 해외 배송 정책(`/api/v1/shipping-fees/international-policy`)의 `zones[].countryCodes` 다.
  해외 배송을 끄거나 정책을 읽지 못하면 국내만이다. 정책에서 빠진 국가의 옛 주소도 고칠 수 있게 저장된 주소의 국가를 더한다.
  이름은 `Intl.DisplayNames` 로 그 언어의 국가명이다. 새 배송지의 기본 국가는 국문 KR, 영문 US(선택지에 없으면 KR)다(`lib/account/countries.ts`).
- **주소 검색** — 국내 주소는 카카오(다음) 우편번호 서비스로 우편번호 · 도로명 주소를 채운다(`lib/account/postcode.ts`). 키가 필요 없고
  국내 주소 폼이 뜰 때 스크립트(`t1.daumcdn.net`)를 미리 불러 둔다 — 첫 클릭에 스크립트를 기다리면 클릭 흐름이 끊겨 Safari 등이 팝업을 막을 수 있다.
  불러오지 못하면 클릭 때 다시 시도하고, 그래도 안 되면 직접 입력을 안내한다. CSP 를 도입하면 이 출처를 허용한다.
- 연락처는 저장값(숫자만)을 국내만 하이픈을 넣어 보인다(`formatPhone`).

## 8. 배송비 안내 (#171)

배송비 정책은 delivery 의 공개 API 로 읽어 **표시만** 한다. 실제 배송비는 주문서 견적(order-service → delivery internal 견적, #13)이 정한다.

| 스토어 | 정책 | 안내 |
|--------|------|------|
| 국문 | `GET /api/v1/shipping-fees/policy` | 기본 배송비(0 이면 "무료배송") · 무료배송 기준 · 도서산간 추가 배송비(무료배송이어도 붙는다) |
| 영문 | `GET /api/v1/shipping-fees/international-policy` | 기본료 "부터"(무게 요금이 더해진다) · 무료배송 기준 · 관세 안내 문구(`customsNotice`) |

- 서버(`loadShippingNotice`, `lib/catalog/load-shipping-notice.ts`)에서 요청마다 한 번 읽는다. 정책 미설정 · 해외 배송 꺼짐(`dataBody: null`) · 조회 실패 · 모양 불일치면
  안내를 그리지 않는다(`readShippingPolicy` — 틀린 금액을 보이지 않게). 상품 상세는 상품 조회와 함께 읽어 기다림을 늘리지 않는다.
- **상품 상세** — "배송 · 교환" 아코디언 맨 위에 배송비 줄, 그 아래 브랜드 설정의 기간 · 교환 문단(고객사 값, 없으면 숨김).
- **장바구니** — 무료배송 기준이 있으면 그 문구만 더한다(회원 · 비회원). **합계와 비교하거나 남은 금액을 계산하지 않는다** — 클라이언트 금액 계산 금지,
  무료배송 판정 기준(할인 후 상품 합계)도 주문서에서 정해진다.
- 금액은 `formatMoney(money, locale)` 로 정책 통화 그대로 보인다(환산하지 않는다).

### 8-0. 상품 상세 콘텐츠 블록 (#60 · BE #810)

- 상품 상세 응답의 `contentBlocks`(제작 공정 · 소재 · 체형별 착용 정보, `backend/docs/api-design-guide.md` §2-21)를 구매 영역 아래 · 룩 위에 서버 순서대로 그린다(`ProductContentBlocks`).
  **상세 구성은 블록 유무로만 갈린다** — 가격으로 나누지 않는다. 블록이 없으면(빈 배열 · 필드 없음) 아무것도 그리지 않아 룩이 구매 영역 바로 아래로 와서 스타일링 조합으로 구매를 이끈다.
- 언어는 서버가 `Accept-Language` 로 골라 준다. `bodyHtml` 은 서버 정제값이어도 서버 컴포넌트에서 `sanitizeProductHtml` 을 다시 거친 뒤 넣고, 제목 · 유형 이름 · 착용 메모는 텍스트로만 그린다.
- 착용 정보(`fit`)는 모델 키 · 착용 사이즈 사실 줄(`dl`)과 메모로 보인다. 블록 이미지는 4:5 고정 · `altText` 를 `alt` 로(없으면 빈 alt, 섹션이 제목으로 문맥을 준다) · 영상은 거른다.

### 8-1. 상품 사이즈표 (#218 · BE #216)

- 상품 상세는 `GET /api/v1/products/{id}/size-chart` 를 상품 · 배송비 안내와 **함께** 읽는다(`loadSizeChart`). 표가 없거나(null) 실패하면 null 이고 상품 화면을 막지 않는다.
- 표가 있으면 구매 정보 아래 아코디언의 **사이즈 가이드 항목을 이 표로 그린다**(브랜드 공통 가이드 대신). 없으면 기존 표시 그대로다 —
  브랜드 공통 가이드(`content[locale].productInfo.sizeGuide`)와 상세 설명 속 사이즈 이미지(이미지 사이즈표만 있는 상품 · 이관 전).
- 표는 진짜 `<table>` 이고 첫 칸이 사이즈 열이다. 좁은 화면은 표 상자만 가로로 스크롤하고(페이지는 넘치지 않는다) **첫 열은 `sticky left-0 bg-bg`** 로 남는다.
  값은 서버 숫자를 그 언어 숫자 표기로만 바꾼다(`Intl.NumberFormat`, 소수 둘째 자리까지). 단위는 표 아래 안내 첫머리(`단위 cm`), 항목 설명은 "재는 방법" 목록이다.
- **단위 전환은 서버가 한다** — `?unit=CM|INCH` 이면 서버가 바꾼 값과 `displayUnit` 을 준다. 화면은 계산하지 않는다. 언어별 단위는 `sizeChartUnit`(`lib/catalog/size-chart.ts`) 한 곳이고,
  영문 스토어(#31)를 열기 전이라 지금은 모든 언어가 저장 단위다. 영문 inch 기본 · cm/inch 전환 버튼은 #31 에서 이 함수와 같은 API 로 붙인다.

## 9. 어드민 콘솔 (#187)

- **화면 틀** — 콘솔 화면은 `app/(console)/` 아래에 두고 `AdminShell`(상단 바 · 왼쪽 메뉴 · 본문)을 같이 쓴다. 메뉴는 `AdminShell` 의 `NAV` 한 곳에서 더한다
  (화면이 아직 없으면 `href` 없이 "준비 중"). 로그인 화면(`app/login`)은 이 그룹 밖이다. 상단 바에 작업 진행 · 알림(아래 #214) · 도움말 · 계정 메뉴(내 비밀번호 변경 · 2단계 인증 · 로그아웃, #352 · #417)가 있다. 어드민은 국문만이고 i18n 사전을 두지 않는다.
- **읽기 · 쓰기는 클라이언트에서 BFF 로** — 편집 화면은 `apiFetch` 로 같은 origin BFF(`app/api/[...path]`, 어드민 쿠키 `cf_admin_at`)를 부른다.
  CSRF 규칙은 스토어프론트와 같고(§2), 재발급은 하지 않는다(§3 refresh 쿠키가 없는 설정).
- **401 · 403 은 오류가 아니라 상태다** — `accessDeniedOf` 로 가르고 `AccessNotice` 를 그린다. 401(세션 끝 — 만료 · 로그아웃 · 차단)이면
  지금 경로를 `next` 로 붙인 로그인 화면으로 바로 보낸다(이동이 늦어도 누를 수 있게 로그인 링크를 같이 둔다). 403(운영자가 아닌 토큰 · 기능 권한 없음, BE `SECURITY_005`)은
  공통 문구(`FORBIDDEN_TITLE` · `FORBIDDEN_DETAIL` — 대표 관리자에게 요청하거나 권한 있는 계정으로 다시 로그인)와 로그인 링크만 둔다. 칸 · 줄 안의 짧은 403 은 `FORBIDDEN_INLINE` 이다.
  서버 `resultMessage` 대신 이 문구를 써서 화면마다 같은 말을 한다(`lib/api-errors.ts`).
  홈의 독립 업무 조회(#225)는 성공한 항목을 표시한 채 401이 발생한 항목에 로그인 안내를 둔다.
- **역할별 메뉴 · 화면 진입 (#237 · BE #236)** — 콘솔 레이아웃(서버 컴포넌트)이 access 쿠키 JWT 의 `role` claim 만 읽어(`operatorRoleOfToken`, 서명 검증 없음 —
  `memberIdOfToken` 과 같은 규칙) `AdminShell` 에 넘긴다. 토큰은 브라우저로 보내지 않는다. 역할 → 조회 권한 → 화면 경로 표는 `lib/auth/permissions.ts` 에 있고
  BE `AdminPermission.grantedTo` · `security-guide.md` 권한표의 **사본**이다(BE 표가 바뀌면 같이 바꾼다). 권한 없는 메뉴는 빼고(`visibleNav`, 비는 묶음은 제목째),
  그런 화면에 주소로 들어오면 본문 대신 403 안내를 그린다(`RouteGate`). 예: MANAGER 는 결제 확인(정산) · 원가 · 쇼핑몰 설정 · 관리자 계정 · 감사 로그가 안 보인다.
  BE 가 권한에 역할까지 묶은 화면(방문 분석 — `REPORT_READ` + ADMIN · OWNER)은 `ROUTE_ROLES` 로 역할도 가른다.
  BE 가 여러 권한 중 하나를 요구하는 화면(탐지 결과 — `FULFILLMENT_READ` · `ORDER_READ` · `SETTLEMENT_READ`)은 경로 권한을 배열로 적고 그중 하나만 있으면 들어간다.
  **인가의 정본은 서버다** — 숨김은 보조이고, 역할을 읽지 못하면(고객 · 모르는 값 · 모양 다름) 거르지 않고 서버 403 안내에 맡긴다.
  역할 · 권한을 내려주는 BE API 가 생기면 claim 읽기와 사본을 그 응답으로 바꾼다. 버튼 단위(`*_MANAGE`) 숨김은 클레임 상세의 확정 · 종결(`SETTLEMENT_MANAGE`,
  `canManageSettlement` — 대표 ADMIN · OWNER 만)과 반품 승인 · 거절 · 처리 상황의 다시 시도(`ORDER_MANAGE`, `canManageOrders` — STAFF 만 없음),
  상품 옵션 · SKU 화면의 추가 통화 가격(`CATALOG_MANAGE`, `canManageCatalog` — 대표 ADMIN · OWNER 만, 없으면 읽기 전용, #20 B2)이다.
  숨긴 자리에는 권한 안내를 둔다.
  그 페이지(서버 컴포넌트)가 같은 claim 읽기로 정해 넘기고, 역할을 모르면 숨기지 않는다.
  그 밖의 쓰기는 서버 403 → `AccessNotice` 다.
  정산 조회의 대사 불일치 직접 해소(#221, `SETTLEMENT_MANAGE`)는 예외로 '처리' 열을 통째로 빼고 안내를 두지 않는다 —
  정산 화면 자체가 대표만 들어오는 화면(`SETTLEMENT_READ`)이라 역할을 아는데 버튼이 없는 경우가 드물다.
  해소는 `POST /api/v1/admin/settlements/mismatches/{id}/resolve` `{reason}`(멱등 키 없음 — 서버 버전 확인이 겹친 요청을 409 로 막는다)이고 코드는 `lib/settlement/resolve.ts` · `components/settlement/MismatchResolvePanel.tsx` 다.
  미해결(`OPEN`) 행 아래에 패널을 열어 사유(앞뒤 공백을 뺀 1~500자 · 제어 · 서식 문자 불가, 입력칸은 자르지 않고 글자 수 · 초과 안내만)를 받고, 성공하면 불일치 목록과 매출일 요약을 다시 읽는다.
  보내는 중에는 다른 행으로 패널을 바꾸지 않는다. 사유 규칙 400(`SETTLEMENT_115` ~ `117`)은 사유 칸, 그 밖의 400 은 입력을 둔 패널 오류다.
  404 · 409 는 서버 문구 + 목록 다시 불러오기, 결과 모름(연결 끊김 · 5xx · 응답 모양 이상)은 다시 보내지 않고 목록 확인을 먼저 안내한다(다시 불러오면 포커스는 '대사 불일치' 제목으로).
  503 도 서비스가 처리했는지 알 수 없어 결과 모름으로 본다.
  429 는 예외로 `useRetryCooldown` 쿨다운 없이 입력을 둔 패널 오류만 둔다 — 정산 쓰기는 게이트웨이 회원 단위 요청 제한(`api-client.md` §3-1) 대상이 아니다.
  같은 화면 맨 아래 **대사 다시 실행**(#221 · BE #219 PR3c, `SETTLEMENT_MANAGE` — 해소 버튼과 같이 false 면 영역째 빼고 null 이면 보인다)은
  `POST /api/v1/admin/settlement-reconcile-jobs` `{from, to}` 로 지난 매출일 재대사 작업을 등록한다(`lib/settlement/reconcile.ts` · `components/settlement/SettlementReconcileRequest.tsx`).
  기본 기간은 지금 조회 기간이고, 오늘(KST) − 90일보다 앞선 시작일은 입력 아래에 안내한다. 사전 검사(어제까지 · 최근 90일 · 순서)를 지나면 기간 · 예상 작업 수 · 불일치 목록 변경을 한 번 확인한 뒤 보낸다.
  사전 검사는 확인을 누를 때와 보내기 직전에 그 시각의 한국 날짜로 다시 한다(입력 칸 min · max 는 그린 시각 값 — 자정을 넘겨 낡았으면 새로 고침을 덧붙인다). 날짜를 바꾸면 앞선 오류 · 실패 안내를 지운다.
  보내는 동안은 ref 로 바로 잠근다. 멱등 키는 없다 — 서버가 7일 묶음마다 진행 중 작업을 돌려줘 다시 보내도 작업이 늘지 않는다.
  202 · 모양이 맞으면 작업마다 상세 링크("작업 1 · 기간")와 작업 목록 링크를 `role=status` 로 보이고, 최신 묶음 3개만 상단 바 진행 표시(`trackedJobs`)에 더한다(다른 추적 작업을 덜 밀어내게). 작업은 종료일 내림차순으로 정렬해 쓴다.
  400(기간 규칙 — `105` 는 실패 시점의 오늘로 하한을 다시 계산하고 새로 고침을 덧붙인다) · 401 · 409 `002`(동시 등록 — 다시 누르면 먼저 만든 작업) · 503 `501` · 429 는 기간을 둔 채 다시 누르게 하고, 403 · 409 `001`(대사 꺼짐)은 문구만 둔다.
  429 는 서버 문구 대신 고정 문구를 쓰고 `Retry-After` 쿨다운은 두지 않는다 — 해소 패널과 같이 정산 쓰기는 게이트웨이 회원 단위 요청 제한 대상이 아니다.
  그 밖(연결 끊김 · 502 · 504 · 다른 5xx · 202 가 아니거나 모양이 다름)은 접수 여부 불명으로 작업 목록 확인을 먼저 안내한다.
  **저장(쓰기) 중 401 은 예외다** — 세션이 30분뿐이라 폼을 오래 쓰면 생기는데, 로그인 화면으로 보내면 입력이 사라진다. 폼을 그대로 두고
  `SESSION_EXPIRED_ON_SAVE`("새 탭에서 다시 로그인한 뒤 저장해 주세요")를 폼 전체 오류로 둔다. 401 은 서버가 처리하지 않은 요청이라 다시 저장해도 안전하다.

### 홈 대시보드 (#225)

- 콘솔 홈의 시작 체크리스트(#358) 아래에 ‘오늘 할 일’을 둔다. 상단 알림(#214)과 시작 체크리스트는 각 화면에서 운영자에게 기존 안내를 제공한다.
- 오늘 할 일은 현재 상태로 업무를 집계한다. 주문 목록의 `PAID`와 `PREPARING`, 상담 목록의 `WAITING_AGENT`, 재주문 추천 목록의 `REORDER_NOW`, 운영 비서 탐지 결과의 `OPEN`을 각각 읽고 날짜 조건은 두지 않는다.
  `PREPARING`은 상품 준비 중 주문 수이며, 재주문 추천 수는 지금 주문 필요로 계산된 SKU 수다.
- `HomeTasks`는 서버에서 `serverFetch`로 `page=0&size=1`을 병렬 조회한다. 캐시를 쓰지 않고 목록 응답의 전체 건수만 표시한다.
  콘솔에서 사용하는 역할·권한 규칙으로 접근할 수 없는 목록은 호출을 건너뛴다. 401, 403 및 조회 실패는 해당 항목에 표시한다. 401이 있으면 섹션 아래에 로그인 링크를 둔다.
  재주문 추천의 실제 0건, 미계산, 오래된 계산은 따로 안내한다. 목록 링크는 집계와 같은 상태 조건을 적용한다.
- 카드마다 운영자가 왜 확인해야 하는지 한 줄 설명을 둔다(`lib/home/tasks.ts`). 건수를 하나라도 표시하면 섹션 아래에 건수를 읽은 시각을 한국 시간으로 적는다.
  시각은 서버 컴포넌트(`HomeTaskCards`)에서 문자열로 정하므로 클라이언트 컴포넌트로 옮기지 않는다.
- 홈은 비개발자 운영자 화면이라 게이트웨이 상태 같은 기술 정보를 표시하지 않는다. 연결 상태 확인은 §4 의 `GET /api/health` 로 한다.

- **최근 알림** — 홈에서 로그인한 운영자의 수신함 첫 페이지 10건을 서버에서 별도로 읽는다. 응답 순서대로 종류·심각도·시각·제목을 표시하고, 이상 알림은 목록 안에서 이름으로 구분한다.
  시스템 이상·품절 임박·상담 이관·리포트 준비는 현재 대표 관리자(ADMIN·OWNER)에게 표시한다. 현재 조회 권한이 있는 콘솔 화면만 링크로 사용한다.
  알림이 준 쿼리 · 해시는 떼고 연다. 결제 실패 급증의 `/payments?status=FAILED`, 고액 주문의 `/assistant/findings?type=HIGH_VALUE_ORDER`,
  같은 배송지의 `/assistant/findings?type=SHARED_SHIPPING_ADDRESS`만 글자까지 같을 때 조건을 남긴다(`FILTERED_LINKS`).
  종류별 권한을 확인해야 하는 작업 상세는 대표 관리자에게 연결하고, 작업 목록 권한이 있는 다른 운영자는 목록으로 연결한다.
  미구현 매출 리포트 화면의 알림은 제목으로 표시한다. 상단 알림 센터(#214)는 실시간 수신과 읽음 관리를 맡는다.

### 도움말 · 온보딩 투어 (#228)

- **상단 바 도움말(?)** — 지금 화면의 짧은 설명 · 자주 묻는 질문(`<details>`)과 "이 화면 안내 다시 보기" · "처음 안내 다시 보기" · "모든 화면 안내 다시 켜기". 내용은 `lib/tour/tours.ts` 의 경로 → 도움말 표 한 곳이다.
- **투어** — 처음 콘솔에 들어오면 콘솔 투어(메뉴 · 알림 · 도움말), 그다음 화면 투어(재고 · 옵션별 재고 · 사이즈표 고르기 · 사이즈표 입력 · 사이즈표 템플릿 · 국내 배송비 정책 · 상품 목록 · 상품 등록 · 상품 상세 · 상품 기본 정보 수정 · 주문 목록 · 주문 상세 · 결제 확인 · 클레임 목록)를 한 번씩 자동으로 보인다.
  끝내거나(마치기) 닫으면(×, Esc, 바깥 누르기) 본 것으로 남기고 다시 띄우지 않는다. 화면을 옮겨 끊긴 투어는 본 것으로 남기지 않는다. 실행은 콘솔 레이아웃의 `TourRunner` 하나다.
- **가리키는 요소는 `data-tour="<이름>"` 속성**이다 — 클래스 · 문구가 바뀌어도 투어가 깨지지 않게. 목록 · 표는 API 응답 뒤에 그려져 모두 나타날 때까지(최대 4초) 기다리고,
  빈 목록 · 템플릿을 고르기 전의 표처럼 없을 수 있는 요소는 `optional` 단계라 없으면 그 단계만 뺀다. 필수 요소가 없으면(권한 없음 안내 · 불러오기 실패)
  시작하지 않고 본 것으로도 남기지 않는다. **기다리는 동안 운영자가 누르거나 입력하면 이번 방문에는 자동으로 띄우지 않는다**(조작 중에 덮지 않게, 다음에 다시 뜬다).
  같은 투어라도 경로가 바뀌면 닫고 새 화면에서 다시 고른다. 끝나면 투어 전의 포커스로 돌린다.
- **라이브러리** — `driver.js`(MIT, 의존성 없음). React Joyride 는 의존성이 많고 Shepherd.js 는 AGPL 이라 고르지 않았다. 팝오버가 `role=dialog` · Tab 가둠 · Esc · 화살표 키를 지원한다.
  **제목 · 설명을 innerHTML 로 넣으므로 투어 문구는 평문 상수만 쓰고 이스케이프한다**(`driveSteps`). 운영 데이터를 넣지 않는다. 투어 중에는 가리킨 요소를 누를 수 없다(누르면 화면이 바뀌어 끊긴다).
  색은 `globals.css` 의 `.driver-popover.cf-tour` 에서 중립 토큰으로 덮는다(driver.css 가 뒤에 붙어 우선순위를 한 단계 높이고 :hover · :focus 도 덮는다).
  화살표(흰색)와 오버레이(검정 50%)는 라이브러리 기본이다 — 중립 토큰 배경이 흰색이라 맞고, 토큰을 바꾸면 함께 본다. 움직임 줄이기 설정이면 애니메이션 · 부드러운 스크롤을 끈다.
- **진행 상태는 운영자별 서버 기록이 정본이다**(BE #357 `GET /api/v1/admin/onboarding/me` · `PATCH .../me/tours/{guideKey}`, 계약은 `backend/docs/api-design-guide.md`
  "운영자 온보딩 계약"). `lib/tour/progress.ts` 의 `tourProgress` 가 들고, `TourRunner` 가 붙을 때(로그인 직후) 불러온다. BFF 는 공용 프록시(`app/api/[...path]`) 그대로다.
  - 서버 안내 키는 투어 아이디에서 `-v<숫자>` 꼬리를 뗀 것이다(`console-v1` → `console`, 버전 1). 투어 내용을 크게 바꾸면 아이디 버전(`stocks-v1` → `v2`)을 올리고
    서버 허용 목록(`operations.onboarding.guides`)의 버전도 같이 올린다. 투어를 더하면 허용 목록에도 더한다 — 없으면 그 투어는 이 브라우저 기록으로만 간다.
  - 시작하면 `IN_PROGRESS`(단계 0), 마지막 단계에서 마치면(마치기 버튼 · 오른쪽 화살표) `COMPLETED`, Esc · 닫기 · 바깥 누르기는 `SKIPPED`다. 닫기 전에 현재 단계를 읽는다.
    "다시 보기" 는 도움말 버튼에 초점을 돌려 놓고 `NOT_STARTED`(재실행)를 먼저 보낸다.
    "모든 화면 안내 다시 켜기" 는 서버가 아는 투어마다 재실행을 보낸다. 투어마다 기록을 차례로 보내 재실행이 그 뒤 진행보다 먼저 닿게 하고, 아직 못 보낸 진행 기록은 나중 것만 보낸다.
  - 화면에는 먼저 반영하고(낙관적) 보낸 응답으로 상태를 바꾸지 않는다 — 서버가 단조 병합하므로 다음 불러오기에서 맞춰지고, 돌고 있는 투어가 응답 때문에 닫히지 않는다.
  - **불러오기 전 · 불러오지 못하면(5xx · 네트워크 · 401) 자동 시작하지 않는다** — 운영자 입력을 막지 않게. 다시 보기는 된다. 서버 기록이 늦게 와 시작할 때 입력 칸에 포커스가 있어도 띄우지 않는다.
  - 오류 대응 — GET 404(온보딩 API 가 없는 서버)는 예전처럼 이 브라우저 기록으로 간다. PATCH 404 `ONBOARDING_001` · 400 은 그 투어만 이 브라우저 기록으로 돌린다.
    409 `ONBOARDING_020`(옛 번들)은 GET 을 한 번만 다시 불러오고, 서버 버전이 더 새로우면 도움말에 새로 고침을 안내한다(그 세션은 이 브라우저 기록).
    409 `ONBOARDING_021` · 5xx · 네트워크는 화면 기록을 둔 채 30초 뒤 다시 보낸다(연달아 3번 실패하면 다음 기록 때까지 쉰다). 401 · 403 은 못 보낸 기록을 버린다.
- **이 브라우저 기록(localStorage `cf_admin_tour_seen`, 예전 저장 방식)은 힌트다** — 서버 완료로 올리지 않고, 서버가 정하지 못하는 투어(위 폴백)에만 쓴다.
  서버 기록이 있는 투어는 이 브라우저 기록을 보지 않는다. 여러 탭은 저장 직전에 저장소를 다시 읽어 합친다.
- **다른 운영자 기록이 보이지 않게** — 로그인 화면에 오면(로그아웃 · 세션 만료 · 계정 전환, `LoginForm`) 그리고 로그아웃 버튼에서 `signOut` 으로 메모리 기록 · 못 보낸 기록 ·
  이 브라우저 기록을 지운다. 콘솔에 다시 들어오면 새 운영자 기록을 불러온다. 운영자가 바뀌었을 수 있는 때(`refresh` · `signOut`)는 진행 중인 보내기 · 불러오기 결과를 버린다.
- 실제 업무 완료(`tasks`)와 시작 체크리스트는 #358 이다. 투어 완료는 안내를 본 기록이다.
  업무 조회가 401 · 403이면 이전 업무 상태를 지운다. 일시적인 네트워크 · 서버 오류는 마지막으로 확인한 상태와 조회 실패 안내를 함께 보여 준다.
- 배송비 정책 편집 화면은 정책 조회에 성공해 저장된 값이 없을 때 해당 배송지 주문이 막힌다고 경고한다(#891).
  해외는 판매 시작 전에 정책을 저장하도록 안내한다. 시작 체크리스트는 국내 배송비 업무의 `storeStatus=NOT_READY` 를 확인하면
  같은 경고를 표시한다. 상품 등록 화면에는 국내 배송비 정책으로 가는 링크를 둔다.
- **재고 투어** — 상품을 고르는 `/stocks`는 `stocks-v1`, SKU별 판매 가능 수량 · 결제 대기 수량 · 조정 이력을 보는 `/stocks/[productId]`는 `stock-detail-v1`을 쓴다.
  두 투어 모두 화면별 도움말과 운영자별 기록을 지원한다. 리포트 투어에는 실제 정산 · 매출 리포트 화면(#221)의 경로와 안내 대상이 필요하다.
- **주문 투어** — 목록(`orders-v2`: 조건 · 표 · 일괄 변경 · 출고 묶음 만들기(`order-picking`, #364) · 송장 일괄 등록)과 상세(`order-detail-v2`: 현재 상태 · 상태 바꾸기 · 송장 등록 · 상태 이력). 상세의 `order-status-actions` 는
  바꿀 수 있는 상태가 없을 때 버튼 대신 나오는 안내 문구에도 달아 필수 단계로 둔다(종료된 주문에서도 4초를 기다리지 않게).
  상세의 송장 등록(`order-shipment`)은 상품 준비중 주문에만 있어 선택 단계다.
- **상품 등록 투어**(`product-new-v2`, `/products/new`) — 기본 정보 · 이미지 · 통화 · 가격 · 옵션 · 옵션 조합(SKU) · 등록 버튼. 앵커(`product-basic` · `product-images` · `product-price` ·
  `product-options` · `product-skus` · `product-submit`)는 상품 등록 폼 구역에 달려 있고, 폼 테스트가 폼의 `data-tour` 목록이 투어 정의와 같은지 확인한다(어긋나면 필수 요소가 없어 시작하지 않는다).
  앵커는 카테고리를 불러온 뒤에 단다 — 폼은 첫 렌더부터 그려져, 불러오는 중에 투어가 뜨면 그 뒤 403 권한 안내로 바뀐 화면에 투어가 남는다.
  v2 는 이미지 칸(F2)이 열려 이미지 단계를 더하며 버전을 올렸다. 안내는 위치 설명만 하고 등록 버튼을 대신 누르지 않는다.
  시작 체크리스트의 "첫 상품 등록" 업무(`PRODUCT_REGISTERED`)의 "안내와 함께 열기" 가 이 투어를 연다.
- **상품 기본 정보 수정 투어**(`product-edit-v1`, `/products/[productId]/edit`) — 문구(`product-edit-text`) · 판매 상태 · 노출(`product-edit-status`) · 저장 줄(`product-edit-save`).
  폼은 서버에서 상품을 읽은 뒤 그려지고, 권한이 없으면 권한 안내라 필수 요소가 없어 시작하지 않는다. 폼 테스트가 앵커 목록과 정의를 맞춰 본다.
- **출고 작업대 투어**(`picking-v1`, `/picking/[batchId]`, #364) — 피킹 목록(`picking-list`) · 주문별 검수(`picking-checks`) · 일괄 검수(`picking-check-all`) · 송장 등록 안내(가운데).
  묶음을 읽은 뒤에만 그려져 모두 필수 단계다. 주문 목록 투어는 출고 묶음 단계를 더했지만 버전을 올리지 않았다 — 서버 허용 목록의 `orders` 가 v2 라
  올리면 서버 기록을 못 쓴다. 이미 본 운영자는 도움말의 "다시 보기" 로 새 단계를 본다.
- **결제 확인 투어**(`payments-v1`, `/payments`) — 조건(`payment-filters`) · 표(`payment-table`, 빈 목록이면 없어 선택) · 읽기 전용 안내(가운데).
- **상품 목록 투어**(`products-v1`, `/products`) — 상품 등록 시작점(`product-create`) · 조건(`product-filters`) · 표(`product-table`, 빈 목록이면 없어 선택).
  등록 자체는 상품 등록 투어가 안내한다.
- **상품 상세 투어**(`product-detail-v1`, `/products/[productId]`) — 구역별 수정 링크(`product-edit-links`) · 재고 · 원가 · 사이즈표 링크(`product-related`) ·
  SKU 구역(`product-detail-skus`) · 판매 중지 · 삭제(`product-delete`, 권한 안내로 바뀔 수 있어 선택). 투어는 삭제 버튼을 누르지 않는다. 상세 테스트가 앵커 목록과 정의를 맞춰 본다.
- **클레임 목록 투어**(`claims-v1`, `/claims`) — 조건(`claim-filters`) · 표(`claim-table`, 빈 목록이면 없어 선택) · 처리는 상세에서 한다는 안내(가운데).
- **클레임 상세 투어**(`claim-detail-v2`, `/claims/[claimId]`) — 접수 내용(`claim-summary`) · 접수 항목(`claim-items`) · 처리 상황(`claim-recovery`) ·
  다시 시도(`claim-retry`) · 운영자 확정(`claim-decisions`, v2 에서 더함) · 반품 결정 안내(가운데 — 반품 결정 칸 `claim-return-decision` 은 아직 투어 단계가 아니다). 처리 상황 · 다시 시도 · 운영자 확정은 결제 후 취소 · 승인된 반품에만 있고
  버튼은 할 수 있을 때만(확정 · 종결은 대표 관리자에게만) 있어 선택 단계다. 투어는 다시 시도 · 확정을 누르지 않는다(가리킨 요소는 투어 동안 눌리지 않는다).
  클레임 컴포넌트 테스트가 앵커를 맞춰 본다.
- 전시 편집(`/displays/main`)에는 아직 투어가 없다.
- `products` · `product-detail` · `claims` · `claim-detail` · `jobs` · `picking` 및 `size-chart-editor` v2는 operations-service의 새 허용 목록이 배포되면 운영자별 기록을 쓴다.
  이전에 브라우저에서만 본 운영자는 서버에서 미시작으로 조회되어 한 차례 다시 볼 수 있다.

### 샘플 주문 업무 연습 (`/practice`, #365)

- **입구는 도움말(?)의 "샘플 주문으로 연습하기" 하나다** — 메뉴에는 두지 않는다. 시나리오는 "주문 확인 → 상품 준비 → 가짜 송장 입력" 과 "주문 확인 → 취소 → 가짜 환불 결과" 두 개뿐이다.
  처음부터 전 운영 화면을 복제하거나 범용 시뮬레이터로 넓히지 않는다. 실제 주문 · 환불 계약(#30 · #27)이 바뀌면 문구 · 상태를 맞춘다.
- **데이터는 고정 fixture(`lib/practice/fixtures.ts`)와 연습 전용 transport(`lib/practice/transport.ts`)뿐이다** — transport 는 메모리 안에서만 상태를 바꾸고
  네트워크 요청을 보내지 않는다. 처리할 수 없는 요청(샘플이 아닌 주문 · 모르는 동작 · 틀린 입력)은 실패로 돌려주고 **실서비스로 넘기지 않는다**(fallback 없음).
  샘플 주문 번호는 `SAMPLE-` 로 시작하고, 택배사도 실제 코드가 아닌 연습 택배다. 금액은 fixture 값을 `formatMoney` 로 보이기만 한다.
- **연습 본문의 실서비스 요청 0건은 두 겹으로 지킨다** — 범위는 샘플 버튼 · 연습 transport 다. 콘솔 화면 틀(알림 조회 · 투어 진행 기록)은 운영 업무 데이터가 아닌
  운영자 개인 UI 상태라 다른 화면과 같고, 운영 빌드의 링크 prefetch(읽기)도 범위 밖이다.
  - ESLint(`eslint.config.mjs` 의 practice override): 연습 폴더(`{lib,components,app/*}/practice/**`)는 `@/` 중 연습 폴더 것만, `@cf/api-client` 에서는
    `formatMoney` · `Money` 만 들여오고, `../` · 동적 import · `fetch` · `window` · `globalThis` · `navigator` 같은 전역을 쓰지 못한다.
  - 테스트(`components/practice/Practice.test.tsx`): fetch · XMLHttpRequest · EventSource · WebSocket · sendBeacon · `apiFetch` 를 감시한 채
    화면의 샘플 버튼과 같은 길(`runPracticeAction` → `practiceReducer`)로 두 시나리오를 실패 입력까지 섞어 끝까지 돌려 0건인지 보고,
    연습 폴더 소스(하위 폴더 포함)의 모든 import 가 허용 목록 안인지 검사한다.
- **샘플 버튼을 직접 눌러야 다음 단계로 간다** — 라이브 투어와 달리 "다음" 버튼이 없다. 지금 단계의 동작이 성공해야만 넘어가고(`practiceReducer`), 실패하면 이유를 보이고 단계를 둔다.
  단계가 바뀌면 단계 제목으로(처음부터 다시 하면 화면 제목으로) 포커스를 옮긴다. 처리 중에는 `aria-disabled` 로 막아 실패해도 포커스가 버튼에 남고,
  실패 안내는 입력 칸이 `aria-describedby` 로 가리키며 같은 이유로 또 실패해도 다시 읽힌다. 환불 결과는 늘 있는 live region 에 쓴다.
- **진행은 화면 메모리에만 있다** — "처음부터 다시" · "연습 끝내기" · 뒤로가기로 떠나면 샘플 주문은 처음 상태로 돌아간다. 연습을 마쳐도 서버에 기록하지 않는다
  — 시작 체크리스트의 업무 완료(#358) · 투어 기록 · 운영 통계와 별개다. 콘솔 화면 틀(알림 · 투어)은 다른 화면과 같다.

### 로그인 · 세션 (`/login`, #204)

- **세션은 access 토큰 하나다** — 관리자 로그인 `POST /api/v1/auth/admin/login`(BE #191)은 `{ accessToken, accessTokenExpiresIn }` 만 주고 refresh 를 주지 않는다(OTP 등록 관리자는 아래 2단계 뒤에 같은 모양을 받는다).
  BFF 전용 route handler(`app/api/v1/auth/admin/login`, `createAdminLoginHandler`)가 `cf_admin_at` 하나를 응답 수명으로 심고, 브라우저에는 토큰 없는 성공 봉투만 준다.
  만료되면(기본 30분) 다시 로그인한다 — 프록시는 재발급하지 않는다(§3 refresh 쿠키가 없는 설정).
- **OTP 2단계(#414, BE #238 PR-B)** — OTP 를 등록한 관리자의 1단계 200 은 토큰 없이 `otpRequired=true` · `challengeToken` · `challengeExpiresIn`(초, 기본 300)이다.
  `createAdminLoginHandler` 는 이때 쿠키를 심지 않고 그 세 칸만(`readOtpChallenge`, 토큰이 함께 오면 계약 불일치 `BFF_002`) 브라우저에 넘긴다. OTP 미등록 관리자는 지금과 같다.
  `LoginForm` 은 챌린지를 **화면 state 에만** 두고 `OtpForm` 으로 2단계 `POST /api/v1/auth/admin/login/otp`(`createAdminLoginOtpHandler`, 같은 origin · no-store)의 본문에만 싣는다
  — 쿠키 · localStorage · sessionStorage · URL · 폼 칸 · 로그 · 분석 이벤트에 두지 않는다. 새로 고치면 사라져 1단계부터다. 2단계 성공은 access 쿠키 하나를 심고 토큰 없는 봉투를 준다.
  코드 칸 하나가 6자리와 복구 코드를 받는다(최대 32자). `challengeExpiresIn` 이 지나거나 `AUTH_034` · `AUTH_044` · 챌린지 칸 검증이면 1단계로 돌아가 안내하고(이메일은 남긴다),
  `AUTH_035` 는 칸을 비우고 다시 입력, 429 `AUTH_043` 은 1단계와 같은 `useLoginCooldown` 으로 `Retry-After` 동안 막는다(`lib/auth/otp-login.ts`).
  2단계 경로도 일반 프록시의 `DEDICATED_PATHS` 라 전용 핸들러가 없는 스토어프론트에서는 404 `BFF_001` 이다.
- **진입 확인** — `src/proxy.ts` 가 `cf_admin_at` 쿠키가 없으면 `/login?next=<경로>` 로 보낸다(`/api` · `/_next` · 정적 파일 · `/login` 은 제외).
  쿠키 수명이 토큰 수명이라 만료된 세션은 다음 화면 이동에서 여기 걸린다. 쿠키가 있어도 토큰이 무효일 수 있어(로그아웃 · 차단) 그때는 API 401 → `AccessNotice` 가 보낸다.
  토큰 유효성 · 권한의 정본은 게이트웨이 · BE 다.
- **`next`** 는 `safeReturnPath`(`lib/auth/return-path.ts`)로 거른다 — 같은 사이트 경로만, `//` · 역슬래시 · 제어 문자 · `/login` · `/api/` 는 콘솔 홈으로.
  검사는 `resolveSitePath` 로 `.` · `..` · `%2e%2e` 마디를 브라우저처럼 풀어 둔 값으로 한다(`/x/../login` 이 비켜 가지 않게, #347). 이동은 원래 값으로 한다 —
  브라우저가 같은 규칙으로 풀어 도착지가 검사한 경로다. 스토어프론트 `safeReturnPath`(로그인 · 가입 화면 → 메인)도 같은 방식이다.
- **로그인 실패** — 400 `AUTH_030`(이메일 없음 · 비밀번호 틀림 · 고객 계정 모두)은 칸을 짚지 않는 서버 문구 하나, 필드 검증(`AUTH_130~132`)은 그 칸에,
  그 밖은 한 문구다(`loginErrors`). 어드민은 국문만이라 서버 문구를 그대로 쓴다.
- **시도 제한(#407)** — 관리자 로그인도 같은 이메일이 창(BE 기본 15분)의 허용 횟수를 넘으면 429 `AUTH_040` + `Retry-After` 다(BE #66, `security-guide.md` §11-1).
  BFF 는 `relayFailure` 로 상태 · 봉투 · `Retry-After` 를 그대로 넘긴다. 폼은 이유 + 남은 시간(1분 이상은 분으로 올림)을 안내하고,
  `useLoginCooldown`(`lib/auth/use-login-cooldown.ts`)이 `Retry-After` 동안 제출을 막으며 버튼에 남은 시간을 1초마다 센다.
  스토어프론트(`useRetryCooldown`, 최대 60초)와 달리 **창 전체(최대 1시간)를 막는다** — 창이 끝나기 전에 다시 보내도 같은 429 다.
  `Retry-After` 가 없으면 3초, 최소 1초다. 자동 재시도는 없다. 상태는 화면에만 있어 새로 고치면 풀리고, 그때 보내면 서버가 다시 429 로 남은 시간을 알려 준다.
  계수기 장애 503 `AUTH_013`(fail-closed)은 입력 탓이 아니니 막지 않고 잠시 뒤 다시 시도 안내다.
  스토어프론트와 공용으로 옮기지 않았다 — 문구 출처(사전 vs 국문 고정)와 막는 상한이 달라 같은 로직이 아니다.
- **로그아웃** — 상단 바 계정 메뉴의 버튼이 `POST /api/v1/auth/logout`(`createLogoutHandler`, Bearer + `{}`)을 부르고 `/login` 으로 간다.
  BFF 는 서버 결과와 무관하게 쿠키를 지우고 200 이다. 요청 자체가 실패하면(연결 끊김) 쿠키가 남으므로 이동하지 않고 버튼 옆에 알린다.
- **오류를 칸에 붙인다** — 서버 fieldErrors 의 `field`(요청 본문 경로)를 `fieldKey` 로 폼 칸 키로 바꾼다.
  `remoteAreas[0].surcharge.amount` → `remoteAreas.0.surcharge`(금액은 amount · currency 를 한 칸으로), `zones[0].countryCodes[2]` → `zones.0.countryCodes`(목록 원소는 목록 칸으로).
  줄을 알려 주지 않는 도메인 오류는 그 묶음 칸에 붙이고, 문구는 서버 문구를 쓴다. 폼이 그리지 않는 키(`request` 등)와 모르는 오류 · 연결 실패는
  저장 버튼 위 폼 전체 오류 한 문구다. 칸 오류만 있으면 그 자리에 "입력값을 확인해 주세요" 요약을 둔다(오류 칸이 화면 밖일 수 있다).
  오류 키가 줄 순번이라 줄을 더하거나 지우면 오류를 지운다. 저장 중에는 폼을 잠근다(`fieldset disabled`).
- **금액 입력** — 칸은 정책 통화의 주 단위 글자로 받고, 보낼 때 `parseMoneyInput`(`@cf/api-client`)으로 최소 단위 정수로 바꾼다(표기 변환일 뿐 계산이 아니다).
  형식이 틀린 글자(음수 · 소수 자릿수 초과 등)는 보내지 않고 그 칸에 오류를 붙인다. 빈 필수 칸은 amount null 로 보내 서버 검증(정본)에 맡긴다.

### 관리자 계정 · 내 비밀번호 (`/admins` · `/account/password`, #352 · BE #193)

- **목록은 회원 목록의 `role=ADMIN`** 이다(`GET /api/v1/admin/members`, 마스킹 값 · 최신순 · 주소의 `page` 가 정본). 전용 목록 API 가 없고
  **응답에 활성 여부가 없어 비활성화한 계정도 목록에 남는다** — 이번 방문에서 끈 계정만 "비활성화함" 표시를 붙이고 버튼을 거둔다. 다시 끄면 404 `AUTH_033` 이다.
- **추가** — `POST /api/v1/admin/admins` `{email, password, name}`. 폼 칸 이름은 `staffEmail` · `initialPassword` 이고 보낼 때 BE 이름으로 바꾼다
  (브라우저가 남의 처음 비밀번호를 내 로그인 자격 증명으로 저장하자고 하는 일을 줄인다). fieldErrors(`AUTH_130~132` · `140~144`)는 칸에, 409 `AUTH_002` 는 이메일 칸에 서버 문구로.
- **비활성화** — 줄 안 확인("비활성화할까요?") 뒤 `PATCH /api/v1/admin/admins/{memberId}`(본문 없음). 409 `AUTH_031`(마지막 관리자) · 400 `AUTH_146` 은 줄에 서버 문구,
  404 `AUTH_033` 은 "이미 꺼진 계정" 으로 표시한다. **503 `AUTH_013` 은 실패가 아니다** — BE 는 계정을 끈 뒤(커밋) 옛 토큰 컷오프(Redis)를 하므로 꺼진 것으로 표시하고
  "기존 로그인을 끊지 못해 최대 30분 쓸 수 있다" 고 알린다. 연결 실패 · 결과를 모르는 실패는 줄에 알리고 목록을 다시 읽는다. 추가 폼이 열린 동안에는 줄 버튼을 막는다(비활성화 401 이 입력을 지우지 않게).
  자기 계정도 끌 수 있다(BE 허용) — 끄면 토큰이 막혀 다음 조회에서 로그인 화면으로 간다(도움말에 적는다).
  포커스는 카테고리와 같은 규칙이다 — 확인이 열리면 "취소" 로, 취소하면 그 줄 "비활성화" 로, 폼이 열리면 이메일 칸으로, 닫히거나 끄고 나면 "관리자 추가" 로.
- **역할 이름(#894)** — 이행용 `ADMIN` 은 권한이 `OWNER` 와 같아 목록 · 추가 폼에서 같은 "대표 관리자" 로 보인다("(기존)" 같은 이행 용어를 쓰지 않는다, #305).
  `ADMIN` → `OWNER` 행 이행은 운영 데이터 작업이라 화면이 운영자에게 역할을 바꾸라고 하지 않는다. 409 `AUTH_049`(역할 나누기 꺼짐)는 서버 문구("준비 중") 대신
  할 일을 말하는 화면 문구로 바꾼다 — 역할 변경은 "지금은 바꿀 수 없음", 추가는 "고르지 않음으로 두면 대표 관리자 권한".
- **내 비밀번호 변경** — 상단 바 계정 메뉴에서 연다. `PATCH /api/v1/admin/me/password` `{currentPassword, newPassword}` 뒤 BE 가 지금 토큰을 끊으므로
  로그아웃(쿠키 삭제)하고 `/login?reason=password-changed` 로 간다. 로그아웃 요청이 실패해도 토큰은 이미 막혔으니 이동한다. `reason` 은 허용한 이름만 문구로 바꾼다(`loginNotice`).
  400 `AUTH_032`(현재 비밀번호 틀림)는 현재 비밀번호 칸에, `AUTH_141` · `142` · `145` 는 그 칸에. 새 비밀번호 확인 칸은 화면에서만 맞춰 본다.
  503 `AUTH_013` 은 새 비밀번호가 이미 저장된 뒤라 성공과 같이 로그아웃 · 로그인 화면으로 보낸다(실패로 두면 같은 값을 다시 보내 `AUTH_032` 를 받는다).
- **비밀번호는 React 상태 · 주소 · 저장소 · 로그에 두지 않는다** — 두 폼 모두 제어하지 않는 칸이고 제출할 때만 `FormData` 로 읽는다. 보내기 전 규칙 확인(`passwordProblem`, 10~64자 ·
  영문과 숫자 · 공백 없는 ASCII — BE `AdminRequestPatterns` 와 같다)은 고정 문구만 돌려준다. 결과를 모르는 실패(`unknownOutcome`)는 다시 보내기 전에 결과를 확인하게 안내한다.

### 동료 OTP 복구 (`/admins`, #428 · BE #238 PR-C)

- 휴대폰을 잃고 복구 코드도 없는 관리자를 다른 관리자가 복구한다. 계약 정본은 `backend/docs/api-design-guide.md` "동료 관리자 OTP 복구" · `backend/docs/secret-management.md` "OTP 긴급 복구" 다.
  `POST /api/v1/admin/admins/{memberId}/otp/recovery` `{currentPassword, code}` — **행위자 본인의** 현재 비밀번호 + 6자리 또는 복구 코드. catch-all BFF 를 그대로 거친다(`no-store` · `Retry-After` 중계, 재시도 · 저장 · 로그 없음).
- **대상 제한** — 관리자 목록 줄의 "OTP 복구" 는 내 계정 · 이번 방문에 끈 계정 · 서버가 `AUTH_033`(없음 · 비활성 · 고객)으로 거절한 계정에는 두지 않는다(`canRecoverPeer`). 목록은 `role=ADMIN` 이라 고객은 오지 않는다.
  **내 아이디는 페이지(서버 컴포넌트)가 access 쿠키 JWT 의 `sub` 만 읽어(`memberIdOfToken`, 서명 검증 없음) 넘긴다** — 응답에 활성 여부 · 내 정보 API 가 없어서다.
  토큰은 브라우저로 보내지 않고, 읽을 수 없으면 어느 줄에도 두지 않는다. 본인 대상 거절의 정본은 BE `AUTH_045` 다. 목록에 활성 여부가 없어 그 전의 비활성 계정에는 버튼이 보이고, 누르면 `AUTH_033` 뒤 거둔다.
- **실행 전 확인** — 폼(`PeerOtpRecoveryForm`)이 대상 이름 · 이메일(마스킹)과 "기존 인증 앱 등록 · 복구 코드 무효화 · 지금 로그인 끊김 · 새 코드는 한 번만" 을 보이고, 무효화 확인 체크 없이는 보내지 않는다.
  비밀번호 · 코드 칸은 제어하지 않는 칸이다(`FormData`). 추가 폼과 동시에 열지 않는다.
- **알려진 한계** — 코드가 보이는 동안 콘솔 메뉴 · 상단 바 링크로 화면을 옮기면(클라이언트 이동이라 창 닫기 경고가 뜨지 않는다) 코드가 사라지고, 다시 받으려면 한 번 더 교체해야 한다.
  #417 의 내 복구 코드 화면도 같다. 메뉴 이동을 가로채는 확인은 후속으로 둔다.
- **새 복구 코드 8개는 한 번만** — 화면 상태에만 두고 `RecoveryCodesPanel`(`recipient`)로 보인다. 보이는 동안 목록 · 페이지 이동을 그리지 않고 창 닫기 경고를 건다. 닫으면 버린다.
  최소 두 코드를 확인된 별도 경로(대면 · 아는 번호로 전화)로 전하라고, 단체 대화방 · 이메일 · 티켓 · 이슈에 붙이지 말라고 안내한다. 대상의 다음 순서(새 코드 하나로 로그인 → 다른 코드로 "2단계 인증 끄기" → 새 기기로 재등록)를 보인다.
- **오류(`peerRecoveryFailure`)** — `AUTH_032` 는 내 비밀번호 칸, `AUTH_035` · 검증은 코드 칸(본인 OTP 와 같은 문구), 429 `AUTH_043` 은 행위자 시도 창이라 대상과 무관한 `useLoginCooldown` 하나로 막는다.
  409 `AUTH_044` 는 같은 내용으로 다시, 404 `AUTH_036` 은 "나와 대상 모두 2단계 인증을 써야 한다"(응답이 어느 쪽인지 나누지 않는다), 400 `AUTH_045` 는 내 2단계 인증 메뉴 안내, 503 `AUTH_039` 는 시스템 담당자 안내다.
  **503 `AUTH_013`(컷오프 실패) · 500 · 502 · 504 · 연결 끊김 · `BFF_002` · 모양이 틀린 성공 응답은 교체가 끝났는지 모른다** — 기존 코드가 이미 무효일 수 있고 이번 코드는 받지 못했다고 알리고, 코드 칸을 비워 새 코드(다음 30초 또는 다른 복구 코드)로 다시 복구하게 한다. 대상에게는 마지막 성공 화면의 코드만 전한다.

### 2단계 인증 (`/account/otp`, #417 · BE #238 PR-A2)

- 상단 바 계정 메뉴에서 연다. 계약 정본은 `backend/docs/api-design-guide.md` "관리자 본인 OTP" 다. 모두 catch-all BFF 를 거친다(`no-store` · `Retry-After` 를 그대로 중계, 본문을 저장 · 로그하지 않는다).
- **상태** — `GET /api/v1/admin/me/otp` `{enrolled, confirmedAt, remainingRecoveryCodes}` 를 클라이언트에서 읽는다. 사용 중이면 켠 날 · 남은 복구 코드 수(2개 이하면 새로 받으라는 안내).
  확인 전 진행 중 등록은 `enrolled=false` 라 "사용하지 않음" 으로 보인다.
- **등록** — `POST …/enrollment` 의 `otpauthUri` 를 화면에서 QR 로 그린다(`uqr`, 의존성 없음 — 외부 QR 서비스로 보내지 않는다, `qrPath`). 직접 입력 키(`secret`)는 4자씩 띄워 보이고 `expiresAt` 을 마감 시각으로 안내한다.
  이어서 현재 비밀번호 + 6자리로 `POST …/otp`(201) → 복구 코드 8개를 **한 번만** 보인다(`RecoveryCodesPanel`: 모두 복사, "보관했습니다" 체크 뒤 완료, 보이는 동안 창 닫기 경고).
- **해제 · 복구 코드 다시 받기** — `POST …/deactivation` · `POST …/recovery-codes` `{currentPassword, code}`(6자리 또는 복구 코드). 같은 재인증 폼(`OtpVerifyForm`)을 쓴다.
- **비밀 키 · 복구 코드는 화면 상태에만 둔다** — 단계를 떠나면 버린다. 저장소 · 주소 · 로그에 남기지 않고, 비밀번호 · 코드 칸은 제어하지 않는 칸이다(`FormData` 로 읽는다).
- **오류는 운영자 문구다(#305, `otpFailure`)** — `AUTH_032` 는 비밀번호 칸, `AUTH_035` 는 코드 칸, 검증 `AUTH_145` · `147~149` 는 코드로 칸 · 문구를 찾는다.
  429 `AUTH_043` 은 `useLoginCooldown` 으로 `Retry-After` 창 전체 동안 확인 버튼을 막고 남은 시간을 보인다 — 확인 · 해제 · 재발급이 같은 시도 창이라 쿨다운도 하나다.
  409 `AUTH_044` 는 코드가 쓰이지 않았으니 같은 내용으로 다시 시도하게 한다. 404 `AUTH_036`(이미 꺼짐) · 409 `AUTH_037`(이미 켜짐) · 400 `AUTH_038`(등록 시간 지남)은 단계를 접고 상태를 다시 읽는다.
  404 `AUTH_033` 은 다시 로그인 안내, 503 `AUTH_039` 는 시스템 담당자 안내. 결과를 모르는 실패는 상태를 다시 읽고, 등록 확인 · 재발급이면 복구 코드를 다시 받으라고 안내한다.
- **로그인 2단계(#414)가 먼저 머지돼야 한다** — BFF 가 `otpRequired` 를 처리하기 전에 등록하면 그 관리자는 콘솔에 로그인하지 못한다.

### 배송비 정책 (`/shipping-policies/domestic` · `/international`)

- 국내 `GET/PUT /api/v1/admin/shipping-policies/domestic`(기본 배송비 · 무료배송 기준 · 도서산간 우편번호 구간),
  해외 `.../international`(기본료 · 무료배송 기준 · 관세 안내 · 국가 그룹별 무게 구간 요금). 둘 다 **전체 교체 PUT + `version`** 이다(`backend/docs/api-design-guide.md` §6-1).
- GET 이 `null` 이면 처음 만들기 폼(version null)이다. 통화는 처음 만들 때만 고르고, 정책 안의 금액은 모두 그 통화로 보낸다
  (다르면 `DELIVERY_003`, 저장된 통화를 바꾸면 `DELIVERY_012`).
- **409 `DELIVERY_006`(다른 곳에서 먼저 저장)** 이면 덮어쓰지 않는다 — 최신 값을 다시 읽어 폼을 바꾸고 "다시 불러왔습니다" 를 안내한다. 고치던 값은 버린다.
- **502 · 504(`unknownOutcome`)** 는 저장됐을 수도 있어 실패로 단정하지 않는다 — 다시 읽어 폼을 바꾸고 "저장됐는지 확인해 주세요" 를 안내한다(자동 재시도 없음).
- 해외 정책에는 `remoteAreas` 를 보내지 않는다(보내면 `DELIVERY_136`). 국가 코드는 쉼표 · 공백으로 나눠 대문자로 보낸다 — 형식은 서버가 본다.
- 화면은 배송비를 계산하지 않는다. 실제 배송비는 주문서 견적(#13)이 정하고, 고객 화면의 안내는 공개 정책 API 를 쓴다(§8).
- **국내 변경 이력(#319)** — 국내 화면 폼 아래 `GET .../domestic/histories?page=&size=20`(BE #69, 최신순, size 상한 20)을 페이지로 보인다. 해외 이력 API 는 없다.
  한 건은 교체 시각 · 교체한 사람 · 칸(기본 배송비 · 무료배송 기준 · 도서산간 구간)별 이전 → 이후다. 바뀐 칸을 강조하고 구간은 반대쪽에 없는 줄만 굵게 한다(`compareHistory`).
  `before` 가 null 이면 "처음 설정"(설정 값만), 값이 같고 version 만 오른 교체는 "값 변경 없음" 이다. 금액은 `formatMoney` 로 옮겨 적기만 한다.
  교체한 사람은 서버가 마스킹한 `adminDisplayName`(BE #322, #405)을 보이고, null 이면 "관리자" 다(`historyAdminLabel`). 내부 회원 아이디(`adminMemberId`) 원문은 보이지 않는다(#305).
  이름 조회(auth-service)가 실패하면 서버가 이름을 비우지 않고 503 `DELIVERY_013` 을 준다 — "관리자 이름을 불러오지 못했습니다" 와 다시 불러오기로 안내한다(`historyLoadFailure`).
  저장 성공 · 409 · 결과 모름으로 다시 읽은 뒤에는 `usePolicyEditor` 의 `revision` 을 `key` 로 써서 이력을 첫 페이지부터 다시 읽는다.

### 출고 작업대 (`/picking/[batchId]`, #364 · BE #363 · #739 · #740 · #742)

계약 정본은 `backend/docs/api-design-guide.md` §2-20 이다. 화면은 `FULFILLMENT_READ`(경로 권한), 묶음 생성 · 검수 · 닫기는 `FULFILLMENT_MANAGE` 다.

- **묶음 만들기** — 주문 목록에서 고른 주문(1~20건)으로 `POST .../picking-batches` 를 보내고 작업대로 간다(`PickingBatchPanel`).
  담을 수 있는지(상품 준비중 · 국내 · 일반)와 주문 점유(#742 — 한 주문은 열린 묶음 하나에만)는 서버가 정한다. 빠진 주문은 작업대에 이유와 함께 보인다.
  멱등 키가 없는 쓰기라 보내는 중 두 번째 클릭을 막고, 결과를 모르는 실패(연결 끊김 · 5xx)는 자동으로 다시 보내지 않고 안내만 한다.
  같은 주문으로 다시 만들어도 이미 담긴 주문은 `IN_ANOTHER_BATCH`("다른 출고 묶음에 있음")로 빠져 같은 주문의 묶음이 둘 생기지 않는다.
  서버는 상태를 먼저(033), 점유를 나중에(041) 본다. 전부 상태로 빠지면 409 `DELIVERY_033`, 상태를 통과한(담을 수 있는) 주문이 모두 다른 묶음에 있으면 409 `DELIVERY_041` 이다 — 041 이면 고른 주문으로 담긴 묶음 조회
  (`GET .../picking-batches/holdings?orderIds=1,2`)를 한 번 해 주문별 "담긴 묶음 보기" 링크를 보인다(조회가 실패하면 "다시 확인" 으로 그 조회만 다시 — 묶음은 다시 만들지 않는다). 담긴 열린 묶음이 없으면(그사이 닫힘 · 상태로 빠짐 · 없는 주문) 빈 링크 대신
  "지금 담긴 열린 묶음 없음 — 주문 상태를 확인해 주세요" 다(작업대도 같다 — 다시 만들 수 있다고 단정하지 않는다). 409 `DELIVERY_042`(같은 주문으로 동시에 만드는 요청과 부딪힘)는 잠시 뒤 다시 하라고만 안내한다(자동 재시도 없음).
  고른 주문이 바뀌면 앞선 실패 안내 · 담긴 묶음 링크를 비운다.
- **복원** — 묶음 ID 가 주소에 있어 새로고침 · 복귀 때 상세를 다시 읽는다. 센 수량 입력은 메모리에만 두고 브라우저 저장소에 남기지 않는다.
  묶음 목록 API 는 없다. 주소를 잃으면 같은 주문으로 다시 만들어 041 · `IN_ANOTHER_BATCH` 의 담긴 묶음 링크로 돌아간다(검수 기록은 서버에 남는다).
- **점유 표시** — 작업대는 `IN_ANOTHER_BATCH` 로 빠진 주문과 열린 묶음에서 `holding=false` 인 주문(이행 때 밀린 행)을 합쳐(20건 이하) 담긴 묶음 조회를 한 번 한다.
  `holding=false` 주문 카드는 검수하면 409 `DELIVERY_044` 라 입력 · 버튼 대신 "새 출고 묶음에서 작업" 안내와 담긴 묶음 링크를 보이고, 일괄 검수에서도 뺀다.
  조회가 실패하면 링크 없이 사유와 "다시 확인" 을 보인다 — 누르면 담긴 묶음 조회만 다시 하고(상세는 그대로, 읽는 동안 "확인 중"), 여러 행의 버튼은 요청 하나로 묶인다. 자동으로 다시 읽지 않는다.
  401 이면 로그인 화면으로 보내지 않고(입력 보존) "새 탭에서 다시 로그인한 뒤 다시 확인" 으로 안내한다 — 생성 패널의 041 뒤 조회도 같다.
  상세를 다시 읽을 때마다 담긴 묶음도 다시 읽는다(다른 화면에서 담긴 묶음이 닫혔을 수 있다). 다만 "저장이 겹친 N건만 다시 보내기" 처럼 보내기 전 · 뒤로 상세를 두 번 읽으면
  대상 주문이 같을 때 담긴 묶음은 보낸 뒤 한 번만 읽는다(보내지 않았거나 보낸 뒤 다시 읽지 않는 거절이면 그때 읽는다 · 두 읽기 사이 대상이 바뀌면 그때도 읽는다).
  다시 보내기 전에 읽은 상세가 그사이 닫혔으면 보내지 않고 닫힌 묶음으로 보이며, 그사이 밀린 주문은 빼고 보낸다(남는 게 없으면 보내지 않는다).
  밀린 주문의 수량은 합계 · 피킹 목록 · `inspectionComplete` 에 그대로 남아(화면에서 다시 계산하지 않는다) 피킹 목록 위에
  "검수할 수 없는 주문 N건의 수량이 포함돼 있다 — 담긴 묶음에서 꺼내고 검수, 이 묶음은 검수 완료가 되지 않으니 나머지를 마치면 닫아도 된다" 는 한 줄을 보인다.
- **닫기** — 열린 묶음에 "출고 묶음 닫기"(`POST .../{batchId}/closure`, 본문 없음)가 있다. 되돌리지 않아 `FULFILLMENT_MANAGE` 가 없는 역할(STAFF)에는 숨기고
  (`canManageFulfillment`, 서버에서 access 쿠키의 `role` 만 읽어 넘긴다 — 역할을 모르면 숨기지 않고 서버 403 에 맡긴다) 네이티브 `<dialog>` 로 한 번 더 묻는다.
  미검수 · 검수 실패 주문이 남아 있으면(`checkSummary` 의 `pending` · `failed`, 밀린 주문은 미검수로 센다) 대화상자에 "검수하지 않은 주문 N건 · 검수 실패 M건이 남아 있습니다 — 닫으면 더 검수할 수 없다" 는 경고 한 줄을 보이고 `aria-describedby` 에 넣는다.
  200 상세로 바꿔 그린다(다시 닫아도 200). 404 `034` 는 없는 묶음 안내, 409 `037`(같은 묶음이 먼저 바뀜)은 상세를 다시 읽고 아직 열려 있으면 다시 닫게 하며, 403 은 줄 문구다.
  결과를 모르면 자동으로 다시 보내지 않고 상세를 다시 읽어 닫혔는지 보인다(닫혀 있으면 성공처럼 닫힌 묶음 안내로 초점을 옮긴다).
  실패 뒤 묶음이 열린 채면 초점을 다시 켜진 닫기 버튼으로 되돌린다. 버튼 노출 판정(`canManageFulfillment`)은 ADMIN · OWNER · MANAGER 허용 목록이다.
  닫기와 검수는 보내는 중 버튼을 함께 막고, 문구는 누른 쪽만 바꾼다("닫는 중…" · "검수 중…"). 주소의 묶음이 바뀌면 작업대를 `key` 로 새로 시작한다.
- **닫힌 묶음** — `closedAt` 이 있으면 상단에 "닫힌 출고 묶음"과 닫은 시각(KST)을 보이고 조회 · 피킹 목록(인쇄 · CSV)만 둔다.
  검수 입력 · 일괄 검수 · 다시 보내기는 막고, 닫기 버튼과 검수 완료(송장 등록) 배너는 숨긴다. 닫힌 묶음은 모든 주문이 `holding=false` 지만 밀린 행 안내는 하지 않는다.
- **피킹 목록** — 상세의 `pickingQuantities` 를 그대로 보인다(화면에서 합계를 다시 계산하지 않는다). 옵션 이름은 대상 주문 상세(`ORDER_READ`)의 항목에서 모으고,
  못 읽으면 옵션 ID 만 보인다. 인쇄는 브라우저 인쇄(콘솔 머리 · 메뉴 · 검수 구역은 `print:hidden`), 파일은 누를 때마다 `GET .../picking-list` 를
  `Accept: text/csv, application/json` 으로 받아 200 CSV 는 파일로, 오류는 봉투로 푼다(`fetchPickingList`). 둘 다 받는 분 · 주소가 없다.
- **검수** — 주문마다 주문 수량 옆에 센 수량을 넣는다. 비운 · 0 칸은 보내지 않는다(서버가 부족으로 기록). 주문에 없는 옵션이 들어갔으면 묶음의 다른 옵션을 골라
  같이 보낸다(`WRONG_SKU` 판정은 서버). 한 주문은 `POST .../orders/{orderId}/checks`(응답이 상세), 여러 주문은 `POST .../checks`(#740) 뒤 상세를 다시 읽는다.
  성공 여부는 상세의 `checked` 가 정본이다 — 다른 수량으로 다시 확인해 실패해도 이전 성공은 남는다.
- **실패** — 저장 충돌(409 `DELIVERY_037`) · 결과 모름은 상세를 다시 읽고 안내한다. 409 `DELIVERY_043`(닫힌 묶음) · `044`(이 묶음이 점유하지 않는 주문)는
  기록 없는 확정 거절이라 그 안내와 함께 상세를 다시 읽는다(043 이면 닫힌 묶음으로 바뀐다). 일괄의 `044` 는 200 결과의 주문별 사유(`retryable=false`)다.
  일괄의 `043` 은 요청 전체 409 지만 도중에 닫혔으면 앞서 커밋된 주문의 기록이 남는다 — "그 뒤의 검수는 기록되지 않았다, 주문별 결과를 확인" 이라고 안내한다(단건은 "기록하지 않았다"). 일괄 결과의 `retryable` 주문만 "다시 보내기" 로 같은 수량을 다시 보낸다
  (같은 주문 · 수량은 서버가 기존 기록을 쓴다). 부족 · 초과 · 다른 옵션은 수량을 고친 주문만 다시 검수한다. 400 은 서버 문구, 404 `DELIVERY_034` 는 없는 묶음 안내다.
- **송장 등록** — `inspectionComplete` 면 주문 목록(상품 준비중)으로 보낸다. 송장 등록이 출고 시점의 주문 상태를 다시 확인한다(검수 완료가 출고 확정이 아니다).

### 상품 목록 (`/products`, #208)

- 어드민 상품 목록 `GET /api/v1/admin/products`(#9) — 숨김 · 판매 종료까지 전체, 페이지 20개. 위의 "상품 등록" 버튼이 등록 화면(아래)이다. 기본 정보 · 섹션 수정은 상세에서 들어간다(아래).
- 상품명은 상세(`/products/[productId]`, 아래) 링크다. 숨긴 상품도 열린다.
- **조건은 주소(query string)가 정본이다** — 새로고침 · 뒤로 가기 · 링크 공유에도 같은 목록이다. 페이지(`page.tsx`)가 `searchParams` 를 `parseProductQuery` 로 읽어 넘긴다.
  허용 값만 받고 나머지는 "전체" 로 본다(손으로 고친 주소가 400 이 되지 않게 — 카테고리는 Long 범위 양의 정수만). 검색어는 앞뒤 공백을 빼고 100자에서 자른다. 기본값은 주소에서 뺀다(`productsHref`).
  페이지가 범위를 넘으면(상품은 있는데 이 페이지가 빔) "이 페이지에는 상품이 없습니다" 와 첫 페이지 링크를 보인다.
- 필터는 상품명 · 카테고리(하위 포함, 어드민 카테고리 트리에서 숨김 포함으로 고른다) · 판매 상태(저장된 값) · 노출 · 판매 가능(재고 반영) · 정렬(최신순 · 상품명순)이다.
  고친 조건은 "검색" 을 눌러야 주소로 가고 페이지는 처음으로 돌아간다. 폼은 주소가 바뀌면(뒤로 가기 · 페이지 이동) `key` 로 새로 시작한다.
  카테고리 트리는 화면에 한 번만 읽어 폼에 넘긴다(폼이 새로 시작해도 다시 받지 않는다). 못 읽어도 상품 목록은 쓴다(카테고리 칸에 안내). 주소의 카테고리가 트리에 없으면 그 값을 옵션으로 남겨 실제 조건을 보인다.
- 표는 서버 값을 표시만 한다 — 판매가 · 정가(`formatMoney`, 저장된 기본가 그대로), 판매 상태 · 판매 가능은 서버 `name`(설명은 `title`). 재고 · 원가 · 사이즈표 링크는 숨긴 상품에도 있다(§9 재고 · 사이즈표, #837).
  표는 `relative overflow-x-auto` 상자 안에서만 가로로 스크롤된다.

### 상품 상세 (`/products/[productId]`, #418)

- **고객 화면 열기 (#890)** — 서버에서 `STOREFRONT_ORIGIN`의 HTTP(S) 루트 주소와 상품 아이디를 확인한다. 고객 공개 상품의 `/products/{productId}`를 새 탭으로 연다.
  설정한 전용 언어 호스트에서는 그 언어, 그 외 호스트에서는 스토어 기본 언어를 사용한다. 숨긴 상품·설정 누락·유효하지 않은 주소는 각각 안내한다.
  공개된 판매 종료 상품은 고객 화면 링크와 주문 불가 안내를 함께 표시한다.

- 어드민 상품 상세 `GET /api/v1/admin/products/{productId}`(BE #394, `backend/docs/api-design-guide.md` 어드민 상품 상세) — 쓰기는 "기본 정보 수정"(`/edit`) · 섹션 수정(`/edit/{section}`, 아래) 화면과 맨 아래 "판매 중지 · 삭제"(아래)다.
- **서버 컴포넌트에서 `serverFetch` 로 읽는다** — 상세 설명 HTML 을 서버에서 `sanitizeProductHtml`(`@cf/sanitize`, 스토어프론트 상세와 같은 허용 목록)로 거른 뒤 넣어야 해서다(`conventions.md` §2).
  어드민의 다른 화면은 클라이언트 `apiFetch` 지만 여기는 읽기만이라 재발급이 없는 어드민 세션에서도 차이가 없다. 실패하면 "다시 불러오기"(`router.refresh()`)다.
- 상태는 `loadProductDetail` 이 가른다 — 404 `PRODUCT_001` · 경로 검증 400(`PRODUCT_105` · `PRODUCT_198`) · 형식이 틀린 아이디(부르지 않는다, Long 범위 양의 정수만)는 `notFound()` 로
  "삭제됐거나 없는 상품입니다" 와 목록으로 돌아가기(`not-found.tsx`)다. 401 · 403 은 `AccessNotice`, 그 밖은 다시 불러오기다.
- 보이는 것 — 기본 정보(판매 상태 · 노출 · 판매가 · 정가 · 1회 최대 수량 · 카테고리 · 요약), 옵션(영문 이름이 있으면 `이름 / 영문`(#707), 은퇴 그룹 · 값은 "(사용 안 함)", 날짜는 `title`),
  SKU(옵션 조합 이름 · 추가금 · 판매 상태 · 무게 · HS 코드, 판매 종료 SKU 는 흐리게, 은퇴 옵션이 섞이면 표시), 이미지 · 영상(영상은 포스터 + `video`, `preload="none"`),
  프리오더(발송 예정일 — 날짜만이라 시간대 변환 없이 `formatLocalDate`) · 맞춤 제작(소요 일수 · 안내 · 입력 항목과 범위), 상세 콘텐츠(블록 유형 · 제목 · 이미지 수 요약, #826), 상세 설명.
  고객 기능 플래그와 상관없이 저장된 값 그대로다.
- **아이디 · 코드 원문을 보이지 않는다(#305)** — 상태 · 유형은 서버 `name`, SKU 는 아이디 대신 옵션 조합 이름(그룹 진열 순서, 옵션 없는 SKU 는 "기본", 목록에 없는 값은 "알 수 없는 옵션"),
  카테고리는 어드민 카테고리 트리의 경로 이름(대표를 맨 앞, 트리에 없으면 "찾을 수 없는 카테고리", 트리를 못 읽어도 상세는 보인다). 버전 · 등록자 · 맞춤 항목 키는 그리지 않는다.
- 금액은 저장된 값을 `formatMoney` 로 표시만 한다. 재고 · 원가 · 사이즈표 링크는 목록과 같은 규칙이다(숨긴 상품에도 있다).
- **판매 중지 · 삭제**(#29, `DELETE /api/v1/admin/products/{productId}`, `backend/docs/api-design-guide.md` §2-13) — 숨김 · 판매 종료 · 논리 삭제를 한 번에 하고 **되돌릴 수 없다**(복구 API 없음).
  코드는 `lib/product/delete.ts`(`productDeleteFailure`) · `components/product/ProductDeleteAction`(상세 맨 아래, 클라이언트 `apiFetch`) · `ProductDeletedNotice`(목록 안내)다.
  - 되돌릴 수 없다는 안내 뒤 한 번 더 묻는다. 요청은 ref 로 한 번만 보내고, 목록으로 옮기는 동안에도 막아 둔다. 확인 버튼은 `disabled` 대신 `aria-disabled` 다.
    포커스는 확인이 열리면 "취소" 로, 닫히면(취소 · 다시 읽기) 여는 버튼으로 간다(카테고리 삭제와 같다). 결과 문구 live region 은 비어도 남긴다.
  - 본문 · 버전 · 멱등 키가 없다 — 이미 삭제된 상품도 200 이라 다시 눌러도 같은 결과다.
  - 성공하면 상세가 404 가 되므로 `/products?deleted=done` 으로 `replace` 한다. 404 `PRODUCT_001` 은 `?deleted=gone` 으로 같은 길이다.
    목록은 안내(`ProductDeletedNotice`)를 한 번 보이고 `SanitizedNotice` 처럼 주소에서 지운다. 목록은 들어올 때 새로 읽으므로 지운 상품은 빠져 있다.
  - 409 `PRODUCT_010`(읽은 뒤 다른 수정 · 삭제가 먼저 반영) · 502/504(결과 모름)는 확인을 닫고 `router.refresh()` 로 다시 읽은 뒤 안내한다 — 자동으로 다시 지우지 않는다.
    실제로 지워졌으면 다시 읽을 때 not-found 로 바뀐다.
  - 401 은 화면을 두고 다시 로그인 안내(`SESSION_EXPIRED_ON_DELETE`, 저장 401 과 같은 규칙), 403 은 그 자리에 `AccessNotice`, 그 밖의 4xx 는 서버 문구, 5xx · 연결 실패는 일반 문구다.

### 상품 기본 정보 수정 (`/products/[productId]/edit`, #29 · BE #9 후속)

- `PUT /api/v1/admin/products/{productId}/header`(`backend/docs/api-design-guide.md` "어드민 상품 기본 정보 수정 API") — 상품명 · 요약 · 상세 설명 HTML · 판매 상태 · 노출만 **전체 교체**한다.
  카테고리 · 가격 · 옵션 · SKU · 이미지 · 맞춤 제작은 섹션 수정(아래)이다. 상세 위 링크 "기본 정보 수정" 으로 들어온다.
- 코드는 `lib/product/update.ts`(폼 · 본문 · `updateFailure`) · `components/product/ProductHeaderEditForm`(클라이언트 `apiFetch`)이고, 페이지는 상세처럼 서버에서 `loadProductDetail` 로 읽어 넘긴다.
  칸 규칙 · 문구 · 상세 설명 칸(`DescriptionHtmlField`)은 등록과 같다. 빈 요약 · 상세 설명은 `null` 로 보내 지운다. 바뀐 것이 없으면 저장 버튼을 막는다.
- **낙관적 락** — 상세의 `version` 을 되돌려 보낸다. 409 `PRODUCT_010`(읽은 뒤 다른 수정 · 삭제가 먼저 반영) · 결과 모름(502 · 504 · 5xx · 연결 실패)은 폼을 지키고
  "최신 내용 불러오기" 를 낸다 — 누르면 상세를 다시 읽어 폼과 버전을 바꾼다(입력은 최신 값으로 바뀐다). 자동으로 다시 보내지 않는다.
  결과 모름 뒤 같은 버전으로 다시 보내도 저장됐다면 409 라 덮어쓰지 않는다. 상세의 `version` 이 null(이관 · 시드)이면 서버가 받지 않으므로 저장 전에 안내한다.
- 성공하면 상세로 `replace` 한다(옮길 때까지 막아 둔다). `descriptionHtmlSanitized: true` 면 등록과 같이 `?sanitized=1` 로 상세가 한 번 알린다.
  404 `PRODUCT_001` 은 삭제와 같이 `/products?deleted=gone`, 401 은 폼을 지킨다(§9 공통), 403 은 `AccessNotice`.

### 상품 섹션 수정 (`/products/[productId]/edit/{section}`, #29 · BE #9 후속)

- 섹션마다 화면 하나다 — `pricing`(`PUT .../pricing`, #553) · `categories`(`PUT .../categories`, #535) · `images`(`PUT .../images`, #560) ·
  `options`(옵션 · SKU, 아래) · `custom-order`(`PUT .../custom-order`, #580) · `content-blocks`(`PUT .../content-blocks`, #826 · BE #810, 아래).
  상세 위 "○○ 수정" 링크(`productSectionHref`)로 들어온다.
  1회 최대 수량 · 프리오더를 고치는 API 는 아직 없어 화면도 없다(상세가 "준비 중" 으로 알린다).
- 페이지는 `ProductEditGate`(서버 컴포넌트)로 상세를 읽어 폼에 넘긴다(없음 → not-found, 403 → `AccessNotice`, 실패 → 다시 불러오기). 카테고리는 트리도 서버에서 함께 읽는다.
- **공통 저장** — `lib/product/use-section-save.ts`(`useSectionSave`) · `section.ts`(`sectionFailure`) · `components/product/SectionEditFrame`(`SectionForm`).
  상세의 `version` 을 되돌려 보내는 상품 버전 CAS 라 기본 정보 수정과 같은 규칙이다 — 409(`PRODUCT_010` · `SKU_ADMIN_002` · 잠금 `SKU_ADMIN_005`) · 결과 모름은 폼을 지키고
  "최신 내용 불러오기", 없는 상품(`PRODUCT_001` · `SKU_ADMIN_001`)은 `/products?deleted=gone`, 401 은 폼을 지키고, 403 은 `AccessNotice`, 업무 규칙 400 은 서버 문구다.
  응답은 모두 편집용 상세다. 멱등 키가 없다 — 자동으로 다시 보내지 않는다. 입력 칸의 Enter 로 저장하지 않는다. 바뀐 것이 없으면 저장을 막는다.
- **가격** — 판매가 · 정가만, 통화는 상품 통화 그대로(바꾸는 API 없음). 정가를 비우면 `null` 로 지운다. 입력 칸은 `moneyToDecimalString` 으로 채우고 `parseMoneyInput` 으로 읽는다(계산 없음). 표기만 달라지고 최소 단위 금액이 같으면 저장을 막는다.
- **카테고리** — 등록과 같은 `CategoryFields`. 트리에 없는 연결(그사이 삭제)은 폼에서 빼고 개수를 알린다(그대로 보내면 `PRODUCT_012`).
- **이미지** — 대표 한 칸 + 추가 이미지(위 · 아래로 순서, 합쳐 8장). 남길 기존 이미지는 `imageId`, 새로 올린 것은 `uploadKey` 만 싣는다(`imagesRequest`).
  기존 이미지를 빼면 같은 칸이 업로드 칸이 된다. 영상은 보내지 않아도 남는다(안내). 올리는 중에는 저장을 막는다.
- **맞춤 제작** — 사용 여부 · 안내(줄바꿈 허용) · 소요일 · 입력 항목(키 · 이름 · 숫자/글자 · 단위 · 최소 · 최대 · 증분 · 도움말 · 필수, 위 · 아래로 순서).
  **저장한 항목의 키는 읽기 전용이다** — 주문이 키로 입력값을 남긴다. 바꾸려면 지우고 새로 더한다. 글자 입력은 최대 글자 수(1~500)만 보낸다.
- **상세 콘텐츠**(`ProductContentBlocksEditForm` · `ContentBlockFields`, 규칙 `lib/product/content-blocks.ts`) — 제작 공정 · 소재 · 체형별 착용 정보 블록 전체 교체(최대 10개, 위 · 아래 버튼으로 순서, 같은 유형 여러 번 가능).
  블록마다 한 · 영 제목(1~60 · 영문은 비우면 `null`) · 본문 HTML(5000자, 저장할 때 서버가 정제 — 정제됐으면 응답 `sanitized` 로 상세가 `?sanitized=blocks` 안내를 한 번 띄운다) · 이미지(이 상품의 **추가(GALLERY) 이미지**만 체크 목록으로, 4장까지, 고른 순서가 노출 순서, 갤러리가 비면 이미지 수정 링크) ·
  체형별 착용 정보면 모델 키(100~250) · 착용 사이즈 · 한 · 영 메모. **`fit` 은 FIT 블록에만 보낸다** — 유형을 바꿔도 입력은 폼에 남지만 FIT 가 아니면 싣지 않는다(`PRODUCT_005` 방지). 블록 아이디는 저장마다 새로 발급돼 화면 key 는 따로 쓴다.
  **저장 응답이 편집용 상세가 아니다**(`{productId, version, contentBlocks, sanitized}`) — `useSectionSave<Saved>` 가 응답 모양을 받고, 폼 틀은 `SectionState` 만 읽는다. 오류: 칸 검증 `PRODUCT_EDIT_115~123` 은 그 블록 칸에(`blocks.0.title`),
  `PRODUCT_005`(유형 ↔ 착용 정보) · `PRODUCT_006`(갤러리가 아닌 이미지 — 이미지 수정에서 지우거나 대표로 바꾼 경우)는 폼 전체 문구, 409 `PRODUCT_010` 은 공통 "최신 내용 불러오기". 코드 원문은 화면에 내지 않는다. 멱등 키는 다른 섹션과 같이 없다(버전 전체 교체).
- **옵션 · SKU**(`ProductOptionsEditor` · `ProductSkuPanels` · `CurrencyPricesPanel`) — 한 화면에 따로 저장하는 폼 다섯이다(추가 통화 가격은 기능이 켜졌을 때만). 저장마다 버전이 바뀌므로 **한 번에 한 폼만** 고친다(고치는 중인 폼 밖은 잠근다,
  `option-panel.ts`). 저장 · 다시 읽기 뒤 모든 폼이 새 상세로 다시 그려지고 화면에 남는다.
  - 옵션 이름 · 순서(`PUT .../options`, #576) — 은퇴 행까지 기존 그룹 · 값 전체, 더하거나 빼지 않는다.
    **영문 이름(`nameEn`, #707 · BE #620)** — 그룹 · 값마다 선택 칸(그룹 30자 · 값 50자, 제어 · 서식 문자 금지 — BE 와 같은 검사, 서버 `PRODUCT_EDIT_113` · `114` 는 그 칸에 붙인다).
    서버는 칸이 없거나 null 이면 저장된 번역을 두고, 빈 값이면 지운다. 화면은 **불러온 값과 (앞뒤 공백을 빼고) 다를 때만** 싣는다(`optionsRequest`) —
    손대지 않은 칸은 빼서 한국어 이름 · 순서만 고쳐도 번역이 남고, 일부러 비운 칸만 `''` 로 보내 지운다. 영문 칸만 고쳐도 바뀐 것으로 본다.
    등록 · 값 추가 API 는 영문 이름을 받지 않는다 — 등록 화면 옵션 안내에 "등록한 뒤 옵션 · SKU 수정에서 넣는다" 를 적는다.
  - SKU(`PUT .../skus`, #573) — 기존 SKU 전체의 추가금 · 판매 상태 · 무게 · HS 코드. 판매 종료는 판매 상태로 한다. 비운 무게 · HS 코드는 지운다.
    은퇴 옵션 SKU 는 판매중을 고를 수 없다(`SKU_ADMIN_006`). 판매중 중 추가금 0 하나는 비교로만 미리 본다(`SKU_ADMIN_004`).
  - 옵션 값 · 조합 추가(`POST .../skus`, #583) — 기존 옵션에 값을 더하고, 아직 없는 조합(판매 종료 포함 기존 조합 제외, `skuCandidates`) 중 고른 것을 처음 재고와 함께 만든다.
    새 옵션(그룹)은 받지 않고, 옵션이 없거나 은퇴 옵션이 있는 상품은 막는다. 쓰지 않는 새 값은 보내지 않는다.
  - 옵션 은퇴(`POST .../option-retirements`, #585) — 되돌릴 수 없어 확인 체크 뒤에만 누른다. 함께 판매 종료될 판매중 SKU 수와, 남는 판매중 SKU 에 추가금 0 이 없어 막힐지(`SKU_ADMIN_004`)를 미리 알린다.
  - **SKU 저장 · 옵션 은퇴의 `SKU_ADMIN_004`** 는 서버 사유 뒤에 "추가 통화 가격이 원인일 수 있으니 추가 통화 가격을 먼저 고친다" 는 안내를 덧붙인다(`skuPriceHintsOf`, `sectionFailure` 의 `hints`).
    추가 통화 행이 있는 상품은 그 통화에서도 판매중 SKU 중 추가금 0 하나를 지켜야 해 기준통화로는 맞는 요청도 거절된다(BE "상품 추가 통화 가격" 기존 API 불변의 예외).
    **안내는 이 화면이 추가 통화 가격을 읽었고(기능 켜짐) 저장된 추가 통화가 하나 이상일 때만 붙인다** — 기능이 꺼져 섹션이 없거나 추가 통화가 없으면 원인은 기준통화라 서버 사유만 보인다.
    옵션 은퇴는 화면이 기준통화로도 깨진다고 미리 본 경우(`retireBreaksZeroRule`)에도 붙이지 않는다.
  - **추가 통화 가격**(#20 B2, `GET` · `PATCH .../currency-prices`, 규칙 `lib/product/currency-prices.ts`, BE 계약 `backend/docs/api-design-guide.md` "상품 추가 통화 가격") — 기준통화 밖 통화의
    판매가 · 정가와 SKU 별 추가금(옵션 조합 이름 · 판매 상태는 상세에서). 편집 통화는 응답의 `editableCurrencies` 로 정한다(통화를 하드코딩하지 않는다).
    - **기능 꺼짐(409 `PRODUCT_PRICE_001`)은 오류가 아니라 섹션을 숨긴다** — 별도 FE 플래그는 두지 않는다(BE 플래그 하나가 정본). 켜져 있음을 모르는 첫 읽기 중에는 자리도 만들지 않는다.
    - 금액 칸은 통화의 표시 단위(USD 달러 소수 2자리, KRW 정수 — 자릿수는 `currencyFractionDigits`)로 받고 `parseMoneyInput` 으로 글자 그대로 최소 단위 정수로 바꾼다(부동소수 계산 없음).
      음수 · 자릿수 초과 · 최소 단위 1억 초과는 칸에서 막는다. **SKU 칸의 빈 값은 "이 통화로 팔지 않음"(null), 0 은 실제 0** 이다.
    - **PATCH 는 바뀐 것만 싣는다**(`currencyPricesPatch`) — 바뀌지 않은 통화 · SKU 키를 빼 서버가 보존한다. 판매가 · 정가는 한 쌍 교체라 통화를 실으면 둘 다 싣는다(정가를 빼면 지워진다).
      미리 보는 규칙(판정은 서버): 판매가 필수, 정가 > 판매가, 그 통화로 파는 SKU 하나 이상(`PRODUCT_PRICE_004`), 판매중이고 그 통화로 파는 SKU 중 추가금 0 하나(`005`). 바뀌지 않은 통화는 따지지 않는다.
    - 통화 "판매 안 함" 은 확인 대화상자(처음 포커스는 취소) 뒤 `{"<통화>": null}` 만 보낸다. 고친 내용이 있으면 저장하거나 되돌린 뒤에 누른다.
    - **버전** — 응답이 편집용 상세가 아니라 `{version, ...}` 이라 저장 뒤 화면은 상세의 `version` 만 응답 값으로 바꾸고(`ProductOptionsEditor`) 다른 폼을 그 버전으로 다시 그린다.
      섹션은 그려질 때마다 다시 읽는다(다른 폼 저장이 버전 · SKU 를 바꾼다). 마지막 응답과 버전이 같으면 다시 읽지 않는다. 읽은 통화 가격과 상세의 버전이 다르면 저장 · 판매 안 함을 막고 "최신 내용 불러오기" 다
      (`currencyPanelBlock` — 안내와 버튼은 잠긴 칸 묶음 밖이라 읽기 전용 운영자도 누른다. 읽기 전용 문구는 저장 이야기를 뺀다). 상세의 `version` 이 비었으면(이관 · 시드) 다시 불러와도 같아 버튼 없이 `VERSION_MISSING` 이다.
      "판매 안 함" 이 막힌 이유(고친 내용 · 저장 중 · 버전 어긋남 · 버전 없음)는 버튼 아래에 따로 적고 `aria-describedby` 로 잇는다.
    - 오류 — 409 `PRODUCT_010` 은 다른 섹션과 같은 "최신 내용 불러오기", `PRODUCT_PRICE_003`(SKU 목록이 바뀜)도 다시 불러오기를 같이 낸다. `002` · `005` 는 서버 문구, `004` · `101~105` · `PRODUCT_100` 은 화면 문구다.
      칸 검증은 미리 막으므로 서버 경로를 칸에 붙이지 않고 폼 전체에 둔다.
      **나중에 칸별로 붙이려면 경로를 정규화해야 한다** — BE 의 `fieldErrors.field` 는 Bean Validation 이 `currencyPrices[USD].salePrice` · `currencyPrices[USD].skuAdditionalAmounts[11]`(맵 키를 대괄호로),
      역직렬화 오류(`PRODUCT_100`)가 `currencyPrices.USD.salePrice`(점으로)다. 지금 `fieldKey` 는 숫자 대괄호만 점으로 바꾼다.
    - **권한** — `GET` 은 `CATALOG_READ`, `PATCH` 는 `CATALOG_MANAGE`(대표 ADMIN · OWNER). 페이지가 claim 역할로 `canManageCatalog` 를 정해 넘기고, false 면 칸을 잠근 읽기 전용(저장 · 판매 안 함 · 등록 없음)이다.
      역할을 모르면 막지 않고 서버 403 → `AccessNotice` 다. 이 화면의 다른 폼은 지금처럼 서버 403 에 맡긴다.
- 투어는 기본 정보 수정(`product-edit-v1`)만 있다. 섹션 화면은 도움말(`상품 구역 수정`)만 있다.

### 상품 등록 (`/products/new`, #29 · BE #9 E1 · F2 · PR-B)

- **숨김 등록 확인 (#890)** — 수동 등록은 숨김 기본값을 중립적인 안내로 표시한다. 검증을 통과한 숨김 제출만 확인창을 열며 처음에는 취소에 초점을 둔다.
  취소나 Escape는 입력을 유지하고 등록 버튼에 초점을 돌려준다. 확인하면 기존 단일 등록 요청을 보낸다. AI 초안 적용은 기존 검증 본문 전달과 다음 단계를 사용한다.

- `POST /api/v1/admin/products`(`backend/docs/api-design-guide.md` 어드민 상품 등록). 코드는 `lib/product/create.ts`(폼 · 조합 · 본문 · 미리 보는 검증) · `create-errors.ts`(실패 처리),
  화면은 `components/product/ProductCreateForm` · `OptionEditor` · `SkuTable` 이다. 목록 위 "상품 등록" 버튼과 시작 체크리스트의 상품 등록 업무(`PRODUCT_REGISTERED`)가 이 화면으로 온다.
  완료 판정은 그대로 서버 재조회다(체크로 완료하지 않는다) — 등록에 성공하면 상세로 옮기기 전에 `onboardingTasks.invalidate()`(`afterProductCreated`)로
  지난 업무 상태를 버려, 홈의 시작 카드가 다음에 열릴 때 서버에서 다시 읽는다(국내 배송비 저장 뒤와 같은 방식).
- **범위** — 수정 · 삭제는 상세에서 한다(위).
- **맞춤 제작(BE #9 PR-B)** — 섹션 수정과 같은 칸(`components/product/CustomOrderFields`, 규칙 `lib/product/custom-order.ts`)을 "맞춤 제작 (선택)" 에 둔다.
  꺼짐 · 안내 · 소요일 빈칸 · 항목 없음(처음 값)이면 본문에서 `customOrder` 를 뺀다. 켜거나 항목을 더하면 버전 없는 설정(`customOrderBody`)을 싣는다 — 꺼 둔 채 항목만 더해도 싣는다.
  칸 오류 키는 `customOrder.` 로 시작한다(`customOrder.fields.0.label`, 서버 `fieldErrors` 경로와 같다). 검증 `PRODUCT_EDIT_105~109` 는 그 칸, 정의 규칙 위반 `PRODUCT_011` 은 항목 전체에 서버 문구다.
  상품 폼 모듈끼리 서로 가져오지 않게 공용 칸 검사(`isPlainText` · `INTEGER` · `addError`)는 `lib/product/form-text.ts` 에 둔다 — `create` ↔ `custom-order` 처럼 돌면 읽는 순서에 따라 상수가 비어 보인다.
- **이미지(F2)** — `components/product/ProductImagesField` 가 대표 한 칸(`THUMBNAIL`) + 추가 이미지 칸(`GALLERY`, "칸 더하기")을 그린다. 합쳐 8장, 칸마다 업로드 칸(아래 "이미지 업로드")이고
  올린 칸에만 대체 텍스트(선택, 200자 한 줄)가 열린다. 본문 `images` 는 올린 칸만 대표 → 추가 이미지 순서로 `{uploadKey, imageType, altText?}` 를 싣는다(`imageEntries`),
  이미지가 없으면 `images` 를 보내지 않는다. 대체 텍스트 칸 오류 키는 본문 번호(`images.{n}.altText`)라 칸 id → 본문 번호로 찾는다.
  **올리는 중에는 등록을 막는다** — 키 없이 보내면 이미지가 조용히 빠진다. 올린 파일은 하루 안에 등록하지 않으면 지워진다(안내).
  이미지 오류는 BE 가 저장(DB) 전에 검증 · 복사해서 난다 — `018`(구성) · `032`(키 없음 · 남의 키 · 만료) · `033` · `034` 는 이미지 칸, `035`(저장소) · `036`(꺼짐)은 폼 전체 문구이고
  503 이어도 **결과 모름으로 보지 않는다**(상품이 생기지 않았다). 검증 `019` 는 대체 텍스트 칸 또는 이미지 칸 전체다.
- **투어 앵커** — 섹션 · 등록 버튼 줄에 `data-tour`(`product-basic` · `product-images` · `product-price` · `product-options` · `product-skus` · `product-submit`)를 단다. 온보딩 투어 `product-new-v2`(#228)이 가리키는 앵커다 — 이름을 바꾸면 `lib/tour/tours.ts` 정의도 같이 바꾼다(폼 테스트가 둘을 맞춰 본다).
- **폼** — 기본 정보(상품명 · 요약 · 상세 설명), 카테고리(어드민 트리에서 대표 1개 + 진열 여럿, 숨김 포함), 판매 상태 · 노출(기본 숨김), 가격(통화 하나로 판매가 · 정가 · 추가금, `parseMoneyInput`),
  1회 최대 수량, 프리오더 · 발송 예정일, 옵션 그룹(이름 + 값 칩, 입력 순서 = 노출 순서), SKU 표.
  - 등록 통화를 변경하면 판매가·정가와 0 이외의 SKU 추가금을 비운다. 기존 추가금 0과 SKU의 비가격 입력은 유지한다.
  - **SKU 표는 옵션의 조합(카테시안 곱)이다** — 옵션을 바꾸면 다시 만들고 같은 조합(값 이름 배열 키)의 입력은 남긴다. 옵션이 없으면 "기본" 한 줄(`optionValues: []`).
    조합은 SKU 상한과 같은 100개까지라 값을 더할 때 넘으면 막는다. 옵션을 바꾸면 옛 줄 번호에 붙은 서버 오류를 지운다.
  - 처음 재고는 줄마다 "수량"(비우면 재고 없이 = 품절로 생성) · "무제한"(`stockManaged: false`)이다.
  - 미리 보는 검증은 BE 와 같은 규칙이다(제어 · 서식 문자, 길이, 금액 0~1억, 정가 > 판매가, 판매중 SKU 중 하나는 추가금 0, HS 코드 숫자 6~10자리, 발송 예정일 오늘 이후). 판정은 서버다.
    금액은 비교만 하고 합계를 계산하지 않는다.
- **멱등 키가 없다** — 같은 본문을 두 번 보내면 상품이 둘이다. 제출은 ref 로 한 번만 받고 요청 중 버튼 · 칸을 막으며, 성공하면 곧바로 상세로 `replace` 한다(옮길 때까지 막아 둔다).
  결과를 모르는 실패(연결 실패 · 봉투 아님 · 502 · 503 · 504 · 5xx)는 "등록됐을 수 있음 — 목록에서 확인 뒤 없을 때만 다시" 와 목록 링크(새 탭)다. 자동으로 다시 보내지 않고,
  **제출 버튼을 계속 막아 둔다** — 운영자가 "목록에 없었습니다" 를 눌러야 다시 열린다(중복으로 생긴 상품은 상세의 "판매 중지 · 삭제" 로 지운다).
  **입력 칸의 Enter 로 제출하지 않는다** — 옵션 · 재고를 채우다 덜 된 상품이 생기지 않게 제출은 버튼으로만 받는다.
- **오류는 코드별 운영자 문구다**(`createFailure`) — 검증 `PRODUCT_074~099` · `169` · `037` · `038` · `106` · `137` 은 `fieldErrors.field` 경로로 칸을 찾는다(`createFieldKey`:
  `skus[1].additionalPrice.amount` → `skus.1.additionalPrice`, `skus[0].hsCodeValid` → HS 코드 칸, `expectedShipDateWithPreorder` → 발송 예정일, `skus[0].optionValues[1]` → SKU 표 전체, 모르는 경로는 폼 전체).
  업무 `012`(없는 카테고리 — 트리를 다시 읽고 사라진 선택을 뺀다, 아이디 원문은 보이지 않는다) · `013`(옵션 칸) · `014`(SKU 표) · `016`(폼 전체)은 서버의 한국어 사유를 그대로,
  `045` 는 잠시 후 다시, 칸 모르는 `100` 은 "입력값 확인" 이다. 폼 위에 요약(폼 전체 문구 + 칸 오류 수)을 두고 포커스를 옮긴다. 저장 401 은 폼을 지킨다(§9 공통), 403 은 `AccessNotice`.
- **정제 안내** — 응답 `descriptionHtmlSanitized: true` 면 상세 주소에 `?sanitized=1` 을 붙여 옮기고, 상세가 안내를 한 번 보인 뒤 주소에서 지운다(`SanitizedNotice`, `history.replaceState`).
- 입력 중 이탈 경고(beforeunload)는 두지 않는다 — 어드민 폼에 그 규칙이 없다.

- **상세 설명 서식 편집기(#889)** — 일반 상품 등록과 기본 정보 수정에서 문단·제목·굵게·목록·줄바꿈·링크·이미지를 편집한다.
  `contenteditable`을 쓰므로 에디터 패키지를 추가하지 않는다. 서식 버튼과 삽입 필드는 키보드로 조작할 수 있고, 붙여넣기는 줄바꿈이 있는 텍스트만 가져온다.
  기본 정보의 최초 조회와 최신 내용 재조회에서 서버가 `@cf/sanitize`로 편집기에 표시할 HTML을 정제한다. 본문을 건드리지 않으면 기존 폼 원문을 쓴다.
  저장 형식과 글자 제한은 기존 `descriptionHtml` 계약을 따르며, 스토어 DETAILS도 같은 HTML을 정제해 표시한다.
  실행 취소로 본문이 처음 표시한 내용과 같아지면 원래 폼 값으로 복원한다. 이미지 주소가 유효해도 브라우저가 삽입을 거절하면 입력을 보존하고 주소 칸으로 초점을 돌린다.
  이미지 주소와 대체 텍스트를 입력하거나 공용 이미지 업로드(#508)의 발급 · PUT · 확정을 사용한다. 상품 이미지 첨부의 임시 키와 별개이며,
  확정 응답의 `products/media/…` 공개 이미지 주소만 채운다. 상품 본문은 이 관리 이미지 경로를 지원한다(`backend/docs/ai-size-chart-guide.md`).
  발급·업로드·확정 중에는 상품 저장과 이미지 삽입을 막는다. 거절·취소·재확인 중에는 편집 본문을 보존하고, 삽입을 눌렀을 때만 설명이 바뀐다.
  공개 사본은 상품 저장과 별개로 생성되고 자동 삭제 계약은 없다. 대상 환경 스토리지 검증은 #451의 운영 범위를 따른다.

### AI 상품 초안 (`/products/drafts/new` · `/products/drafts/[draftId]` · `/products/drafts/[draftId]/apply` · `/products/drafts/[draftId]/apply-to-product[/{productId}]`, #360 · BE #359 · #797)

- 계약 정본은 `backend/docs/api-design-guide.md` §2-14. 코드는 `lib/product-draft/`(`form.ts` 폼 · 본문 · 미리 보는 검증, `errors.ts` 요청 · 거절 · 생성 · 다시 만들기 · 적용 · 기존 상품 적용 실패 처리, `detail.ts` 응답 타입 · 읽기 · 상태 판정,
  `apply.ts` 적용 흐름 상태 · 본문 · 요약, `apply-to-product.ts` 기존 상품 적용 상태 · 본문 · 비교, `apply-storage.ts` 두 흐름의 입력 보존),
  화면은 `components/product-draft/`(`ProductDraftRequestForm` · `DraftImagesField` · `DraftListField` · `ProductDraftDetailView` · `ProductDraftRejectAction` · `ProductDraftRegenerateAction` · `ProductDraftApplyFlow` · `ProductDraftApplySteps` ·
  `ProductDraftApplyToProductFlow` · `ProductDraftApplyToProductSteps` · `ApplyUnavailable` · `SuggestionWrite`)다.
  상품 등록 화면 머리에 "AI 초안으로 시작" 링크가 있다. 경로 권한은 `/products` 아래라 `CATALOG_READ` 로 열리고, 요청 · 거절은 서버가 `CATALOG_MANAGE` 로 막는다(403 은 `AccessNotice` · 칸 문구).
- **요청(`POST /api/v1/admin/product-drafts`)** — 사진(대표 1 + 추가 7)과 사실(상품명 후보 · 카테고리 · 원산지 · 치수 메모 · 소재 · 세탁 · 인증 · 문구 분위기 · 꼭 넣을/쓰지 않을 표현)이 모두 선택이다.
  목록 칸은 한 줄씩 "더하기"(또는 Enter)로 칩을 더하고 칩마다 "빼기"다(`addListItem` — 1~100자 한 줄, 10개, 같은 항목 한 번). 빈 칸 · 빈 목록 · 사진 없음은 본문에서 뺀다.
  사진 칸에 "고객 정보(이름 · 연락처 · 주소 · 주문 화면 · 송장)를 넣지 마세요"(사진 속 글자는 가려지지 않고 AI 에 간다), 폼 머리에 "여기 적은 값만 사실로 쓰입니다" 를 둔다.
- **사진 업로드는 전시 · 룩과 같은 확정 흐름이다**(`DisplayImageUploadButton` → `uploadDisplayImage`) — 초안은 업로드 확정이 만든 `products/media/...` 공개 주소만 받기 때문이다(`PRODUCT_DRAFT_031`).
  새 업로드 방식은 만들지 않았고, 버튼에 칸별 추가 검사(`checkFile`)와 안내(`hint`)만 더했다 — 초안은 장당 5MB(ai-core 상한)라 전시 상한 10MB 보다 큰 파일은 올리기 전에 막는다.
  미리보기는 그 공개 주소로 그린다. 올리는 중에는 제출을 막는다.
- **문구 검사는 BE `ProductDraftValidationMessage` 와 같다** — 한 줄 칸은 제어 문자(C0 · DEL · C1) · 짝 없는 서로게이트 · 줄/문단 구분자 · 방향 제어 · 태그 문자를 받지 않고(개행 · 탭 포함),
  치수 메모만 개행 · 탭을 더 받는다. 이모지 ZWJ · 변형 선택자는 받는다(상품 폼 `isPlainText` 보다 좁다). 앞뒤 공백을 뺀 값으로 길이를 본다. 판정은 서버다.
- **오류는 코드별 운영자 문구다**(`draftCreateFailure`) — 검증 `PRODUCT_DRAFT_101~126` 은 `fieldErrors.field` 경로의 칸(`materials[1].<list element>` → 소재, `images[0].url` → 사진),
  이미지 `030` · `031` · `033` · `034` · `035` · `036` 은 사진 칸, 503 `032`(저장소 미설정) · `501`(저장소 장애)은 폼 전체 문구이고 저장 전에 난 오류라 **결과 모름으로 보지 않는다**.
  칸 없는 `PRODUCT_100` 은 "새로고침 뒤 다시 입력". 서버 문구는 칸 이름이 영문이라 쓰지 않는다. 401 은 폼을 지키고, 429 는 서버 문구다.
- **멱등 키가 없다** — 다시 보내면 초안이 하나 더 생긴다(상품은 생기지 않고 쓰지 않은 초안은 7일 뒤 만료). 제출은 ref 로 한 번만 받고 성공하면 상세로 `replace` 한다.
  결과 모름(연결 실패 · 봉투 아님 · 502 · 503 · 504 · 5xx, 응답 아이디 모양이 틀림)은 그 사실을 알리고 제출을 막아 두며, "알고 있습니다 — 다시 요청할 수 있게 하기" 로만 다시 연다(초안 목록이 없어 확인할 곳이 없다).
- **상세(`GET .../{draftId}`, 서버 컴포넌트)** — 상태(`status.name` · `description`) · 요청 · 만료 · 거절 시각(한국 시각) · 부족한 입력(`missingRequiredInputs` 의 `name` · `description`) · 입력한 사실(입력한 칸만, 평문) · 사진.
  카테고리는 트리로 찾은 경로 이름이다(못 읽으면 "이름을 불러오지 못함", 없으면 "삭제됐거나 찾을 수 없음"). **초안 · 회원 아이디와 상태 코드는 보이지 않는다**(#305).
  형식이 틀린 주소 · 404 `001` · 400 `127` 은 not-found 다. "새로고침"은 `router.refresh()` 다.
- **거절(`POST .../{draftId}/reject`)** — 한 번 더 확인한 뒤 보낸다. 끝난 초안(적용 · 거절 · 만료)에는 버튼이 없다(`canReject`). 이미 거절한 초안에 다시 보내도 200 이라 결과 모름은 다시 눌러도 된다.
  409 `020`(적용함) · `022`(만료) · `025`(동시 변경)는 문구와 함께 화면을 다시 읽는다(`rejectFailure`).
- **생성 시작 · 결과 확인(BE #359 B1 · B2b, `ProductDraftGenerationAction`)** — `REQUESTED` 에는 "생성 시작"(`POST .../{draftId}/generate`), `GENERATING` 에는 "결과 확인"(`POST .../{draftId}/refresh`)을 둔다
  (`canGenerate` · `canRefreshResult`). 성공하면 `router.refresh()` 로 다시 읽는다. 생성 시작은 같은 회차 재시도(이미 생성 중이면 200), 결과 확인은 작업 결과를 반영할 뿐이라
  결과 모름 뒤 다시 눌러도 생성이 두 번 걸리지 않는다 — 보내는 중 두 번째 클릭만 ref 로 막는다. 결과 확인 응답이 아직 `GENERATING`(작업 `PENDING` — 서버가 저장하지 않는다)이면
  화면이 그대로라 "아직 만들고 있습니다" 를 남긴다. 결과 확인의 503 `502` 는 서버 문구가 생성 등록 실패용이라 "결과를 가져오지 못함 — 생성은 진행 중" 화면 문구를 쓴다. 오류(`generationFailure`)는 `022` · `025` · `037` · `050` · `051` · `052` · `502` · `504` 의
  서버 문구(운영자 한국어)를 쓰고, 상태가 바뀌었을 수 있는 `022` · `025` · `051` · `052` 는 화면을 다시 읽는다. 생성 플래그가 닫혀 있으면 `050` 문구가 보인다.
- **검토(`READY`)** — `result` 의 제안(상품명 · 설명 · 검색 태그 · 검색 노출 제목 · 설명 · 사진 대체 텍스트)을 평문으로 보이고 "검토 전 제안, 상품에 아직 없음" 을 적는다.
  검색 태그 · 검색 노출 제목 · 설명 칸에는 "상품에 저장되지 않는 참고 정보입니다"(`REFERENCE_ONLY`)를 붙인다 — 상품 등록 본문에 그 칸이 없다.
  확인이 필요한 사실(`unconfirmedFacts`)은 따로 묶고, 경고는 `index` 로 운영자가 넣은 꼭 넣을(`MUST_INCLUDE_MISSING`) · 쓰지 않을(`MUST_AVOID_USED`) 표현을 찾아 같이 보인다(`warningPhrase`).
  `FAILED` 는 `failureNotice` 를 보인다.
- **다시 만들기(BE #359 B3, `ProductDraftRegenerateAction`)** — 검토 대기 · 실패이고 응답 `regenerationAvailable` 이 true 일 때만 버튼을 둔다(`canRegenerate`). 응답의 `generationNo`(0~3)로
  "n / 3회 만들었습니다"(`generationLine`)를 보인다. 누르면 "지금 제안은 사라지고 n+1회차가 된다" 를 한 번 더 확인한 뒤 `POST .../{draftId}/regenerate` 본문 `{generationNo}`(화면의 지금 회차)를 보낸다.
  서버는 같은 회차면 다음 회차를, 이미 올랐으면 같은 요청의 재시도로 보고 200 이라 결과 모름(502 · 504 · 연결 끊김) 뒤 다시 눌러도 두 번 만들어지지 않는다. 보내는 중 두 번째 클릭은 ref 로 막고 성공하면 `router.refresh()` 다.
  오류(`regenerateFailure`)는 `054`(횟수 소진) · `055`(새 초안 필요) · `053`(매장 동시 생성 3건) · `051` 을 화면 문구로 쓰고(코드 원문 없음), 나머지는 `generationFailure` 와 같다(`022` · `025` · `037` · `050` · `502` · `504`).
  본문 검증 400 `128` · `129` 는 서버가 받지 않은 확정 실패라 결과 모름 문구가 아니라 "시작하지 않았다 — 다시 불러와 회차 확인" 문구와 화면 다시 읽기다. 확인 문구(n+1회차)는 `regenerateConfirmText` 다.
  확인 상자가 열리면 "다시 만들기 시작" 으로, "그만두기" 뒤에는 "다시 만들기" 로 포커스를 옮긴다.
- **상품으로 등록(BE #359 C2, `/products/drafts/[draftId]/apply`)** — 상세의 "상품으로 등록하기" 링크(`READY` 만, `canApply`)로 연다. 서버 컴포넌트가 초안을 읽어 `READY` 가 아니면(생성 전 · 만료 · 적용됨 · 거절)
  단계 화면 대신 상태 안내와 초안 화면 링크(`ApplyUnavailable` — 서버 페이지가 그리는 별도 파일, 적용됨이면 `appliedProductId` 로 만든 상품 링크도)를 보인다. 클라이언트 흐름(`ProductDraftApplyFlow`)에는 회원 아이디 같은 값을 뺀 초안(`toApplyDraft`)만 넘긴다. 적용으로 만든 상품은 상세가 `appliedProductId` 로 링크한다.
  - **회차가 바뀌면 새로 시작** — 페이지는 흐름을 `applyFlowKey`(초안 · 회차) key 로 마운트한다. 다른 탭에서 다시 만들어 회차가 바뀐 뒤 화면을 다시 읽으면(`062` 등의 `router.refresh`) **이 화면에서 넣은 입력(가격 · 옵션 포함)을 버리고 새로 시작한다** —
    옛 회차의 제안 쓰기 값 · 확인한 사실을 새 회차 제안에 섞지 않기 위해서다. 바꾼 상태도 회차와 함께 들고(`ApplyEdits` · `editsFor`) 저장 effect 는 다른 회차 값을 새 회차 키로 쓰지 않는다(`saveEdits`).
  - **① 검토** — 운영자 입력 사실 · AI 제안 · 직접 확인해야 할 사실을 서로 다른 묶음(테두리 · 배경 토큰)으로 가른다. 미확인 사실마다 "직접 확인했습니다" 체크박스가 있고 **모두 확인해야 다음 단계 버튼이 켜진다**.
    사진마다 대체 텍스트 칸(200자 이하 한 줄)이 있고 AI 제안은 "제안 쓰기" 로 넣는다. 경고는 표시만 한다. 검색 태그 · SEO 제목 · 설명은 읽기 전용 참고 정보다.
  - **② 상품 정보** — 상품 등록 폼(`ProductCreateForm`)을 그대로 쓴다(가격 · 옵션 · SKU · 재고 · 카테고리 · 노출 · 판매 상태 · 설명 · 맞춤 제작). 폼에 선택 props 를 더해 재사용한다 —
    `initialForm` · `initialErrors` · `onFormChange`(값을 바깥에 알려 단계를 오가도 지킴) · `onValid`(있으면 검증 통과 본문을 API 로 보내지 않고 넘김) · `header` · `imagesSection`(이미지 칸을 "초안 사진 n장이 그대로 붙습니다" 로 교체) · `fieldExtras`(상품명 · 상세 설명 아래 제안 칸) · `submitLabel` · `cancel`.
    **props 를 안 주면 기존 등록 화면 그대로**다(테스트로 고정).
  - **③ 확인** — 바뀐 값 요약(상품명 · 판매가 · 판매 상태 · 노출 · 사진 수 · 확인한 사실)과 공개 상태 안내(노출이 켜져 있으면 "고객에게 바로 보일 수 있음") 뒤 "상품 등록". 금액은 운영자가 입력한 값을 `formatMoney` 로 표시만 한다.
  - **운영자 입력 우선** — 처음 상품명은 운영자 `nameHint`, 카테고리는 운영자가 고른 값이고 설명 · 대체 텍스트는 비어 있다(`initialApplyState`). **AI 제안은 어디에도 자동으로 들어가지 않는다.** "제안 쓰기"(`SuggestionWrite`)는
    빈 칸이면 바로 넣고, 같은 값이면 할 일이 없고, **다른 값이 있으면 "바꿀까요?" 확인을 받은 뒤에만** 덮어쓴다(`suggestionWrite` → 클릭 배선 `suggestionClick` · `onSuggestionClick` — 값이 있는 칸에서 쓰기 함수가 바로 불리지 않음을 시험으로 고정).
    제안 설명은 평문(BE 가 꺾쇠 · 링크를 거른다)이라 상세 설명 칸(HTML)에 넣을 때 이스케이프한 문단(`<p>` · `<br>`, 공백만 있는 줄도 문단 사이)으로 바꾼다(`descriptionHtmlOf`).
  - **본문** — `POST .../{draftId}/apply` `{generationNo, product, imageAltTexts, confirmedFacts}`(`applyBody`). `product` 는 상품 등록 본문에서 `images` 를 뺀 것(보내면 400 `PRODUCT_017`), `imageAltTexts` 는 초안 사진과 같은 순서 · 개수(빈 칸은 null),
    `generationNo` 는 화면에서 검토한 초안 회차이고, `confirmedFacts` 는 `unconfirmedFacts` 의 코드 전부다. **같은 회차에 같은 본문을 다시 보내면 같은 상품**을 돌려준다 — 그래서 결과 모름(502 · 504 · 연결 끊김 · 503 · 5xx)이면
    "같은 내용으로 다시 등록" 으로 안내한다(상품 등록 폼처럼 목록 확인을 요구하지 않는다). 확인 체크 순서 · 켰다 끈 이력 · 검증 기준일(today)이 달라도 본문은 같다(시험으로 고정).
    **결과 모름 중에는 ③ 의 "이전" 을 막는다** — 내용을 바꿔 다시 보내면 다른 hash 라 상품이 두 개 생길 수 있어서다. 결과 모름 안내는 결과를 몰랐던 본문과 지금 본문이 다를 때만 거둔다(`stillUncertain`).
    보내는 중 중복 클릭은 ref 와 `saving` 으로 막고, 성공하면 보존한 입력을 지운 뒤 상품 상세로 `replace` 한다(`afterApplied` → `afterProductCreated` · `createdProductHref` 재사용).
    ② 의 폼이 검증 통과 본문을 넘길지(`onValid`) 등록 API 를 부를지는 `handOffValid` 가 고른다.
  - **오류(`applyFailure`)** — `060`(검토 대기 아님) · `061`(다른 값으로 이미 적용) · `022`(만료) · `PRODUCT_015`(초안 사진이 바뀜 — 새 초안 필요) · `001` · `127` 은 이 초안으로 더 등록할 수 없다(`gone` — 초안 화면으로 돌아가는 링크만),
    `025` 는 화면을 다시 읽고 입력을 남긴다. `064`(검토한 뒤 회차가 바뀜)는 최신 초안을 다시 읽고 검토 단계에서 재검토를 안내한다. `062`(확인 안 한 사실)는 검토 단계 확인 칸, `063` · `050` · `PRODUCT_045`(카테고리 잠금) · 사진 저장소 503 `PRODUCT_035` · `036`(저장 전 오류라 결과 모름이 아님)은 확인 단계 문구다.
    상품 등록 검증 오류는 **서버 경로의 `product.` 접두어를 벗겨**(`applyFieldPath`) 상품 폼 칸 키(`createFieldKey`)에 붙이고, 대체 텍스트(`imageAltTexts[n]` · 목록 원소 경로 `imageAltTexts[n].<list element>`)는 검토 단계 그 사진 칸, `confirmedFacts` 는 확인 칸이다.
    이미지 칸 오류(첨부 업무 오류 · 이미지 경로 검증)는 이 화면에 이미지 칸이 없어 상품 단계가 아니라 `PRODUCT_015` 와 같은 "초안 사진이 바뀜"(`gone`)이다.
    화면 상태 전이는 순수 함수 `applyOutcome` 이다 — 검토 칸 키(`isReviewErrorKey`)와 상품 칸 키를 나눠 각 단계 오류에 넣고, 폼 전체 문구는 확인 단계 문구(그 단계가 상품 정보 · 검토면 그 단계에도), `gone` 이면 보존한 입력을 지운다.
    접두어의 근거는 BE `ProductDraftApplyRequest` 가 `@Valid ProductCreateRequest product` 를 품고 `ValidationErrorSupport` 가 Spring `FieldError.getField()`(중첩 경로 `product.name`)를 그대로 싣기 때문이다 —
    접두어 없이 오는 경우도 같은 규칙으로 처리된다. 오류가 난 단계로 돌아가 입력을 지킨 채 칸에 보이고, 코드 원문은 보이지 않는다(`createFailure` 에 `fieldPath` 인자를 더해 재사용).
  - **입력 보존** — 입력은 흐름 컴포넌트의 상태로 단계를 오가며 유지하고, 같은 탭 `sessionStorage` 에 초안마다 한 키(`cf.productdraft.apply.{draftId}`)로 남겨 새로고침 · 다시 열기에서 이어 간다(`apply-storage.ts`).
    일괄 사이즈표 키 장부와 같은 선례라 규칙상 허용이다(금지는 토큰을 JS · localStorage 에 두는 것). 담는 값은 운영자가 입력한 상품 값 · 단계 · 대체 텍스트 · 확인한 사실 코드뿐이고 토큰 · 사진 파일은 없다.
    다시 만들어 회차가 바뀌었거나 사진 수가 다르면 쓰지 않고, 지금 초안에 없는 확인 코드는 버린다. 읽을 때는 `useSyncExternalStore`(서버 · 첫 하이드레이션은 저장 없음)라 서버 렌더와 어긋나지 않는다.
    복원한 값으로 본문을 한 번 만들어 보고 던지면(옛 폼 모양) 버리고 키를 지운다(덜 채워 검증에 걸리는 것은 정상 입력이라 그대로). **상품 등록 폼 모양을 바꾸면 `APPLY_STORAGE_VERSION` 을 올린다** — 폼 칸 목록을 버전과 함께 시험이 고정한다.
    바꾼 입력만 저장하고, 등록 성공 · 더 등록할 수 없는 오류(`gone`) · 쓸 수 없는 저장 값에서 지운다. 저장소를 못 쓰면 메모리 상태로만 동작한다.
  - **접근성** — 단계 표시는 실제 순서라 번호를 쓰고(`<ol>` · `aria-current="step"`), 운영자가 단계를 옮기면 실제로 그리는 단계의 제목(`<h2 tabindex="-1">`)으로 포커스를 옮긴다(첫 렌더 · 저장한 입력 복원으로 바뀐 단계는 옮기지 않는다).
    확인 칸 오류는 아직 확인하지 않은 첫 체크박스(`confirmErrorTarget`)의 `Checkbox` `errors` 로 연결한다. 경고는 화면을 열 때부터 있는 정보라 `role="alert"` 없이 제목을 붙인 목록이다.
    "제안 쓰기" 확인 상자가 열리면 "바꾸기" 로, "그만두기" 뒤에는 "제안 쓰기" 로 포커스를 옮긴다. 375px 에서 넘치지 않게 단계 줄 · 요약 표는 줄바꿈 · `break-words` 다.
- **기존 상품에 적용(#360 PR2 · BE #797, `/products/drafts/[draftId]/apply-to-product` → `/{productId}`)** — 상세의 "상품으로 등록하기" 옆 "기존 상품에 적용하기"(`READY` 만)로 연다.
  적용됨 초안의 상세 · 안내 링크는 "적용한 상품 보기"다(`appliedProductId` 는 만든 상품이거나 덮어쓴 대상 상품 — 응답만으로 어느 쪽인지 모른다). 상태 안내 `statusNote` 도 두 길을 다 적는다.
  READY 가 아니면 두 화면 모두 `ApplyUnavailable`(`mode="existing"` 이면 "상품에 적용" 문구)이다.
  - **① 상품 고르기** — 서버 페이지가 `ProductPicker`(숨김 상품도 고름)를 그대로 쓴다. 고르면 `.../apply-to-product/{productId}` 서버 페이지가 초안과 어드민 상품 상세를 함께 읽어
    `toApplyTarget`(상품 아이디 · `version` · 국문 상품명 · 요약 · 상세 설명 — 만든 회원 아이디는 넘기지 않는다)만 흐름에 넘긴다. 상품이 없거나 삭제됐거나(404 · 형식이 틀린 주소) `version` 이 비었으면
    `ApplyTargetUnavailable`(다른 상품 고르기 · 초안 화면 링크)이다. 흐름은 `applyToProductFlowKey`(초안 · 회차 · 상품)로 마운트한다.
  - **② 검토** — 운영자 사실 · AI 제안 · 확인할 사실 묶음은 새 상품 적용과 같은 컴포넌트(`OperatorFactsBlock` · `AiSuggestionBlock` · `ConfirmFactsBlock` — PR1 `ProductDraftApplySteps` 에서 꺼냈고 PR1 마크업은 그대로)다.
    모든 미확인 사실을 확인해야 다음 단계다. 상품명 · 요약 · 상세 설명 칸의 **처음 값은 지금 상품 값**(`initialApplyToProductState`)이고, AI 제안은 `SuggestionWrite` 로만 들어간다(값이 있으면 확인 — PR1 규칙 그대로).
    상세 설명 제안은 `descriptionHtmlOf` 로 바꾼다. 요약은 대응하는 제안이 없어 직접 쓴다. 검색 태그 · SEO 는 `REFERENCE_ONLY` 와 함께 읽기 전용이고 대체 텍스트 칸은 없다.
  - **운영자 입력 우선 = 바꾼 칸만 지킨다** — 상태(`ApplyToProductState`)는 운영자가 바꾼 칸과 그 값(`edited` — 직접 입력 · 제안 쓰기, 원래 값으로 되돌려 써도 바꾼 칸)만 든다.
    화면 · 본문의 손대지 않은 칸은 언제나 **지금 대상 상품 값**(`textFormFor`)이라, 409 뒤 다시 읽기 · `router.refresh` · 저장한 입력 복원으로 대상이 바뀌면 새 상품 값을 따른다 —
    손대지 않은 칸의 옛 값으로 그사이 다른 사람이 고친 값을 되돌리지 않는다. 바꾼 칸마다 처음 고친 때의 상품 값(`baseline`, 복원한 칸은 화면을 연 때 값 — 메모리에만)을 두고,
    대상의 그 칸이 기준값과 달라졌고 운영자 값과도 다르면 확인 단계 비교 행에 "다른 곳에서도 바뀐 칸입니다"(`changedElsewhere`)를 붙인다. 칸 합치기 · 판정은 순수 함수(`editText` · `textFormFor` · `changedElsewhere` · `pickTarget` · `applyToProductView`)로 시험한다.
  - **③ 확인** — 칸별로 지금 값 → 바뀔 값(`compareRows`, 본문 기준 — 상품명 · 요약은 앞뒤 공백 뺀 값, 빈 칸은 지움)을 보이고 바뀌지 않는 칸은 "그대로"다. 상세 설명 HTML 은 렌더링하지 않고 글자로 보인다.
    앞뒤 공백만 다르면(손대지 않은 칸도 본문은 공백을 뺀다) "앞뒤 공백 정리" 를 붙인다. 확인 단계 문구는 실패 · 충돌 · 결과 모름(`danger` — `role="alert"` · 위험 색)과
    다시 읽기 성공 같은 안내(`info` — `role="status"` · 중립 색)로 나눈다. 단계를 옮기면 결과 모름이 아닐 때 확인 단계 문구를 비운다(`messagesAfterMove`).
    **바뀌지 않는 것**(`UNCHANGED_ITEMS` — 판매 상태 · 스토어 노출 · 영문 문구 · 가격 · 재고 · 옵션 · SKU · 카테고리 · 맞춤 제작 · 예약 판매 · 이미지)과 "대체 텍스트는 이미지 수정 화면에서"(링크)를 적은 뒤 "이 상품에 적용"이다.
    바뀌는 칸이 없어도 막지 않고 "초안만 적용됨이 된다" 고 알린다.
  - **본문** — `{productId, version, name, summary, descriptionHtml, confirmedFacts}`(`applyToProductBody`). 칸 규칙은 상품 기본 정보 수정과 같아 `headerRequest` 를 재사용한다(판매 상태 · 노출 인자는 본문에 싣지 않는다).
    빈 요약 · 설명은 null, `confirmedFacts` 는 `unconfirmedFacts` 전부라 같은 상태 · 같은 버전은 같은 본문이다. 서버가 같은 hash 면 상품을 다시 바꾸지 않고 지금 상품을 돌려주므로
    결과 모름(연결 끊김 · 502 · 503 · 504 · 5xx)은 "같은 내용으로 다시 적용" 이고 그동안 "이전" · "다른 상품 고르기" 를 막는다. 성공하면 보존한 입력을 지우고 그 상품 상세로 `replace`(`afterAppliedToProduct` → `updatedProductHref`).
  - **버전 충돌** — 409 `PRODUCT_010` 은 "적용하는 사이 다른 곳에서 상품이 바뀌었습니다. 지금 값을 다시 불러옵니다" 를 보이고 곧바로 어드민 상품 상세를 다시 읽어 버전 · 비교를 새로 고친다.
    다시 읽으면 "운영자가 고친 칸은 그대로 두고, 나머지는 지금 상품 값으로 바꿨습니다" 를 안내(`info`)로 보인다. 새 버전으로 본문이 달라져 결과 모름 안내도 거둔다.
    다시 읽기가 403 이면 접근 안내, 없음 · 버전 없는 상품이면 "다른 상품 고르기"(보존한 입력을 지운다), 그 밖은 "다시 불러오기"(그동안 적용 버튼을 막는다)다(`productReloadFailure`).
    서버 컴포넌트가 다시 그린 대상(`router.refresh`)이 다시 읽은 대상보다 새 버전이면 그쪽을 쓴다(`pickTarget`).
  - **오류(`applyToProductFailure` → `applyToProductOutcome`)** — `PRODUCT_001` 은 상품 없음(`gone: 'product'` — 다른 상품 고르기), `060` · `061`(다른 상품 · 다른 값 · 이미 새 상품으로 적용) · `022` · `001` 은 초안 끝남(`gone: 'draft'`).
    경로의 초안 아이디 형식 위반은 이 엔드포인트에서 `PRODUCT_017`(필드 `draftId`)이라 `001` 과 같은 초안 없음이다(`PRODUCT_DRAFT_127` 은 이 엔드포인트가 쓰지 않지만 같은 뜻이라 같게 둔다).
    `025` 는 화면 다시 읽기, `062` · `confirmedFacts` 검증은 검토 단계 확인 칸, `050` 은 서버 운영자 문구, 그 밖의 `PRODUCT_017`(대상 · 버전 모양)은 다시 읽기를 권하는 확정 실패,
    상품 문구 검증은 `updateFailure` 의 칸 문구로 검토 단계 칸이다 — `confirmedFacts` · `017` 과 섞여 와도 칸 오류를 함께 붙인다. 이 흐름이 모르는 4xx(429 · 그 밖의 409 등)는 서버 문구 대신 일반 실패 문구다.
    `gone` 이면 보존한 입력을 지운다. 코드 원문은 보이지 않는다.
  - **입력 보존** — `apply-storage.ts` 에 새 상품 적용과 **다른 키** `cf.productdraft.applyToProduct.{draftId}` 로 고른 상품 아이디 · 단계 · **운영자가 바꾼 칸과 그 값**(`edited`) · 확인 코드만 담는다.
    손대지 않은 칸의 값 · 기준값 · 상품 버전 같은 상품 값은 담지 않는다 — 다시 열면 손대지 않은 칸은 새로 읽은 상품 값을 따른다(복원한 칸의 "다른 곳에서도 바뀐 칸" 판정은 화면을 연 뒤의 변경만 안다).
    회차 · 고른 상품이 다르거나 옛 모양이면 버리고 키를 지운다. 버전은 `APPLY_TO_PRODUCT_STORAGE_VERSION`(2 — 세 칸 전부에서 바꾼 칸만으로 바꿨다)이다. 읽기는 PR1 과 같은 `useSyncExternalStore` 다.
  - **시험** — 단계 화면은 정적 렌더(`ProductDraftApplyToProduct.test.tsx`), 흐름 상호작용(성공 · 409 다시 읽기 · 버전 우선 · 결과 모름 잠금 · 저장값 복원/버림 · 다시 읽기 실패)은
    jsdom(`ProductDraftApplyToProductFlow.test.tsx` — `apiFetch` · 라우터 · 링크 mock, 선례 `analytics-wiring.test.tsx`)이다.
- **한계** — 기존 상품 적용은 국문 문구만이고 기존 이미지마다 대체 텍스트를 같이 적용하는 일은 BE 범위 밖이다. 생성 진행 알림(알림 센터) · 초안 목록 API 가 없어
  **다시 찾기는 상세 주소뿐이다**(상세 · not-found 가 안내한다). BE 투어 허용 목록에 초안 화면이 없어 투어는 두지 않았다. 남은 것: 작업 진행 알림 · 다시 열기(목록) · 투어.

### 이미지 업로드 (`components/upload/ImageUploadField`, #29 · BE #9 F1)

- **presigned PUT** — ① `apiFetch` 로 BFF 를 거쳐 업로드 자리를 발급받고(`POST /api/v1/admin/products/image-uploads`, `{ contentType, contentLength }` → `uploadKey` · `uploadUrl` · `method` · `headers` · `expiresAt`)
  ② 받은 주소로 파일을 **스토리지에 직접** 올린다(게이트웨이 · BFF 를 지나지 않는 유일한 브라우저 요청이다). ③ 저장 본문에 `uploadKey` 를 싣는다.
  ② 는 다른 origin 이라 쿠키를 싣지 않고(`credentials: 'omit'`), 받은 헤더를 그대로 보내며(서명에 들어간다), 리다이렉트를 따르지 않는다(`redirect: 'error'`).
  발급 응답은 `usableTicket` 으로 본다 — 메서드는 PUT 만, 주소는 https 절대 주소만(화면이 http 인 로컬 개발에서만 http), 모양이 다르면 일시 오류다.
  서명 주소는 로그 · 화면에 남기지 않는다.
- 코드는 `lib/upload/image-upload.ts`(`uploadImage` · `checkImageFile` · `usableTicket` · `uploadFailure`), 칸은 `ImageUploadField`(파일 하나, 고르면 곧바로 올린다). 발급 경로를 prop 으로 받아 다른 화면도 쓴다.
  - 값은 `{ uploadKey, file }` 이다. 미리보기 object URL 은 `<img>` callback ref 가 `file` 로 만들고 그 정리 함수가 놓는다(React 19, StrictMode 에서도 짝이 맞는다)(서버 주소가 아니다 — `uploads/` 는 공개 읽기가 닫혀 있다).
  - 다른 파일을 고르거나 칸이 사라지면 진행 중인 업로드를 취소한다. 부르는 화면은 `onUploadingChange` 로 **올리는 동안 저장을 막는다**(키 없이 저장되면 이미지가 조용히 빠진다).
- **검사** — 올리기 전 형식(JPEG · PNG · WebP) · 크기(1B ~ 10MB)를 BE 와 같은 규칙으로 본다. 판정은 서버다.
- **오류** — 발급 `PRODUCT_033`(형식) · `034`(크기)는 같은 문구, `035`(스토리지 장애)는 잠시 후 다시, `036`(스토리지 꺼짐)은 "아직 연결되지 않음" — 둘 다 이미지 없이 저장할 수 있다고 안내한다.
  401 은 화면을 지키는 업로드 문구(§9 공통), 403 은 `AccessNotice`, 429 는 서버 문구(어드민 상품 API 는 게이트웨이 요청 제한 대상이 아니라 쿨다운을 두지 않는다), 그 밖 · 예상 못 한 예외는 일시 오류다. 발급은 저장이 아니라 결과를 모르는 실패도 다시 고르면 새 키를 받는다.
  ② 실패(서명 만료 · 스토리지 거절 · 연결 실패)는 "다시 골라 주세요" 다 — 키 하나는 한 번 올리는 자리라 발급부터 다시 한다.
- **전시 · 룩 이미지(#71 · #706 · BE #508)** — 메인 전시 미디어 칸과 룩 대표 이미지(§룩)가 같은 흐름이다. 같은 ①② 뒤에 ③ 확정(`POST /api/v1/admin/displays/image-uploads/{uploadKey}/confirm`, 본문 없음)이 검증한 사본의 `publicUrl` 을 준다.
  전시 · 룩 저장 본문에는 키가 아니라 그 주소를 싣는다(`uploadDisplayImage` · `confirmDisplayImage`, 칸은 `components/upload/DisplayImageUploadButton`). JPEG · PNG · WebP, 10MB 이하만 — 영상의 대표 사진(포스터)도 이 이미지 API 로 올린다.
  전시 영상(#71 · BE #796)은 같은 발급 → PUT → 확정 흐름의 `/api/v1/admin/displays/video-uploads` 다(`lib/upload/video-upload.ts`, MP4 · 100MB 이하).
  브라우저가 type 을 비워 주면 이름이 `.mp4` 일 때만 `video/mp4` 로 보내고, 확정이 파일 앞부분을 다시 본다. 두 종류의 칸은 `components/upload/DisplayMediaUploadButton`(`kind`)이 같이 쓴다.
  칸의 진행 상태(올리는 중 → 마무리 확인 중 · 오류 · "다시 확인" 키 · 취소)는 `lib/upload/media-upload-session.ts` 가 React 밖에서 갖고 컴포넌트는 그리기만 한다 — 저장소 테스트가 node 환경(DOM 없음)이라 흐름을 가짜 fetch 로 시험하려는 구성이다.
  발급 `MEDIA_UPLOAD_003` · `004` · `006` · `007` 은 상품 `PRODUCT_033` ~ `036` 과 같은 문구다. 확정은 같은 키로 다시 불러도 같은 주소를 주므로(멱등),
  결과 모름 · 409 `MEDIA_UPLOAD_005`(확인 중 원본 바뀜) · `007` · 401 은 파일을 다시 고르지 않고 "다시 확인"으로 같은 키를 다시 확정한다(`confirmFailure` 의 `retryKey`, 키는 화면에 없다).
  404 `001` · 잘못된 키(`002` · `106`)는 다시 고르게, `006` 은 "아직 연결되지 않음" 이다. 확정 응답 주소도 업로드 주소와 같은 규칙(https, 로컬 http 화면만 http)으로 본다.
- **페이지 문서 이미지(#75 FE-2, `ADMIN_PAGE_IMAGE_BLOCK_ENABLED`)** — 페이지 편집기(`/displays/pages/{pageId}`)의 이미지 블록도 같은 ①② 를 쓰고 ③ 확정이 **자산 ID** 를 준다
  (BE 계약 `backend/docs/page-document-guide.md` "관리자 이미지 업로드와 미리보기 API"). 발급은 `POST /api/v1/admin/pages/{pageId}/image-uploads` `{ contentType, contentLength }`(JPEG · PNG · WebP, 1B ~ 10MiB),
  확정은 `POST /api/v1/admin/pages/{pageId}/image-uploads/{uploadKey}/confirm`(본문 없음) → `assetId` · `contentType` · `contentLength` 이고 둘 다 BFF 를 지난다. 직접 호출은 ② presigned PUT 하나뿐이다(§2 예외 범위 안).
  코드는 `app/grid-preview-prototype/page-image-upload.ts`(`putPageImage` · `confirmPageImage` · 칸 하나의 진행 `createPageImageUploadSession`)이고, 확정 판독은 `confirmUploadAs`(`lib/upload/image-upload.ts`)로 일반화해 전시의 `confirmUpload`(공개 주소)와 뼈대를 같이 쓴다.
  확정 응답은 소문자 UUID 자산 ID · 허용 형식 · 10MiB 이하 크기일 때만 쓰고, 다르면 결과 모름이다. 결과 모름 · 5xx · 409 `PAGE_DOCUMENT_022` · 401 은 같은 키로 **한 번만** 다시 확정한다("다시 확인" — 서버가 같은 키에 같은 자산을 준다). 429 는 서비스에 닿지 않아 이 횟수에 세지 않는다.
  그것도 실패하면 키를 버리고 파일을 다시 고르게 한다. 404 `002` · 400 `113` 은 다시 고르게, `114` · `115` 는 형식 · 크기 문구, 404 `001` 은 페이지 없음, 403 은 권한 문구다.
  발급 응답의 업로드 키는 BE 형식(소문자 UUID + `.jpg` · `.png` · `.webp`)일 때만 올린다(`issueAndPut` 의 `acceptTicket`, 공용 `usableTicket` 은 그대로).
  429 는 `Retry-After`(1 ~ 60초로 맞춤)를 문구로 알리고 그동안 고르기 · 다시 확인을 막는다(게이트웨이 `admin-page-image-upload` 버킷). 업로드 키는 다시 확정할 때만 세션 닫힘 안에 두고, 서명 주소 · 헤더 · 키를 화면 · 로그 · 브라우저 저장소에 남기지 않는다.
  편집기는 올리는 동안 저장 · 조회 · 게시를 막는다(끝난 자산 ID 가 다른 요청의 잠금에 막혀 버려지지 않게). 미리보기는 기존 관리자 미리보기 저장소(`page-image-preview.ts`)다.
- 스토리지 쪽 CORS(어드민 origin 의 PUT · 헤더 허용)는 인프라 설정이다(#451). 어드민 CSP 는 `frame-ancestors` 만이라 `connect-src` 를 막지 않는다.

### 회원 목록 (`/members`, #241)

- 어드민 회원 목록 `GET /api/v1/admin/members`(BE #6 · #191) — 최신 가입순, 페이지 20개. 조회는 서버 감사 로그에 남는다.
- **개인정보는 서버가 마스킹한 값을 그대로 보인다** — 이메일 · 이름 · 휴대폰(`backend/docs/api-design-guide.md` §2-4). 화면은 원문을 받지도, 볼 길을 두지도 않는다. 휴대폰이 없으면 `—`.
- **조건은 주소가 정본이다**(상품 목록과 같은 규칙) — `parseMemberQuery` 가 역할(`CUSTOMER` · `ADMIN`, 대소문자까지 같을 때만)과 페이지(숫자 글자 6자리까지)를 읽고
  나머지는 "전체" 로 본다(손으로 고친 주소가 400 `AUTH_198` 이 되지 않게). 기본값은 주소에서 뺀다(`membersHref`).
- 조건이 역할 하나라 폼 없이 링크(전체 · 고객 · 관리자)로 고르고, 고르면 페이지는 처음으로 간다. 페이지가 범위를 넘으면 첫 페이지 링크를 보인다.
- 역할은 국문 이름으로 보이고(`roleLabel`), 모르는 값이 오면 이름 그대로 보인다. 역할 링크의 선택 표시는 `aria-current="true"` 다(2페이지 이상이면 링크가 지금 주소와 다르다).

### 카테고리 (`/categories`, #206)

- 어드민 카테고리 API(#9, `backend/docs/api-design-guide.md` §2-5) — `GET /api/v1/admin/categories`(숨김 포함 트리), `POST`(만들기), `PUT /{categoryId}`(**전체 교체** — 이름 · 상위 · 노출 순서 · 노출 여부를 다 보낸다), `DELETE /{categoryId}`(행 삭제).
- **version 이 없어 마지막 쓰기가 이긴다.** 그래서 만들기 · 고치기 · 지우기 뒤에는 늘 트리를 다시 읽어 지금 상태를 보인다. 다시 읽는 동안에는 이전 트리를 그대로 둔다.
- **한 번에 한 가지만 한다** — 폼이 열려 있거나 삭제 중이면 다른 줄의 버튼 · "최상위 추가" 를 막는다. 그래서 폼이 열린 동안에는 트리를 다시 읽지 않고
  (상위 후보 · 편집 대상이 바뀌지 않는다), 삭제 401 로 로그인 화면에 갈 때 잃을 입력도 없다.
- **포커스** — 폼이 열리면 폼 제목으로, 닫히면(저장 · 취소 · 다시 읽기) 연 버튼으로 돌려준다(그 줄이 없어졌으면 화면 제목으로).
  삭제 확인이 열리면 "취소" 로, 확인을 취소하면 그 줄의 "삭제" 로 간다. 삭제 중 확인 버튼은 `disabled` 대신 `aria-disabled` 다(포커스가 body 로 빠지지 않게).
  결과 안내 live region 은 비어도 렌더 트리에 남긴다(`empty:hidden` 을 쓰지 않는다).
- 트리는 깊이 우선으로 펴서(`flattenTree`) 들여쓰기로 보인다. 숨김은 자신(`숨김`)과 숨긴 상위(`상위가 숨김`)를 가른다 — 숨기면 하위까지 고객 메뉴에서 빠지고 상품 노출은 바뀌지 않는다.
- **상위 고르기**는 3단계를 넘지 않고(옮길 카테고리의 하위 높이까지 더한다) 자기 자신 · 하위가 아닌 것만 보인다(`parentCandidates`). 고르기 쉽게 거를 뿐 정본은 서버다 —
  깊이 초과 `PRODUCT_040` · 순환 `PRODUCT_041` · 없는 상위 `PRODUCT_044` 는 상위 칸에 서버 문구로 붙인다. 3단계 카테고리에는 "하위 추가" 가 없다.
- **노출 순서**는 0 이상 정수 글자(Integer 최대값까지)만 숫자로 바꿔 보낸다(형식이 틀리면 보내지 않고 칸 오류, 빈 칸은 null 로 보내 서버 검증). 새로 만들 때 기본값은 형제 중 가장 큰 값 다음이다(맨 뒤).
  이름은 그대로 보낸다 — 앞뒤 공백 정리 · 50자(코드 포인트) · 금지 문자는 서버가 정본이라 `maxLength` 로 자르지 않는다. 같은 이름 · 같은 순서는 서버가 허용한다.
- **오류** — fieldErrors 는 칸에(`fieldKey`), 404 `PRODUCT_004`(다른 곳에서 지움) · 502/504 는 폼을 닫고 다시 읽어 안내, 409 `PRODUCT_045`(다른 변경 처리 중) 등 그 밖의 4xx 는 폼 전체 서버 문구다.
  저장 401 은 폼을 지킨다(위 공통 규칙). 403 은 `AccessNotice`.
- **삭제**는 그 줄에서 한 번 더 확인한다. 하위 있음 409 `PRODUCT_042` · 연결 상품 있음 409 `PRODUCT_043` 은 그 줄 아래 서버 문구다 — 자동으로 풀어 주지 않는다.
  삭제 401 은 잃을 입력이 없어 읽기처럼 로그인 화면으로 보낸다.

### 재고 (`/stocks` · `/stocks/[productId]`, #188)

- **상품 고르기** — 어드민 상품 목록 `GET /api/v1/admin/products`(#9 — 상품명 검색 · 숨김 포함 · 페이지). 옵션 · SKU 는 어드민 상품 상세
  (`GET /api/v1/admin/products/{id}`, `loadProductDetail`)에서 읽어 **숨긴 상품도 고른다**(#837). 판매 종료 SKU 도 표에 나오고, 줄마다 판매 상태 · 옵션 추가금을 보인다
  (SKU 판매가는 응답에 없고 화면에서 더하지 않는다).
- **재고 표** — `GET /api/v1/admin/stocks?skuIds=`(한 번에 100개, 넘으면 나눠 부른다 — `fetchStocks`). 재고 행이 없는 SKU 는 서버가 관리 · 0 · `updatedAt: null`(등록 전)로 준다.
  판매 가능 수량은 결제 전 선점분이 빠진 값이라 선점 수량을 옆에 함께 보인다.
- **조정** — `PATCH /api/v1/admin/stocks/{skuId}`. 수량은 **결과 수량(절대값)** 을 넣고, 화면에서 본 판매 가능 수량을 `expectedQuantity` 로 함께 보낸다(CAS).
  화면은 수량을 계산하지 않는다. 바뀐 것만 보내고(수량 · 관리 여부), 아무것도 안 바꿨으면 보내지 않는다. 사유가 비면 null 로 보내 서버 검증(`PRODUCT_108`)에 맡긴다.
  실사 수량을 넣을 때는 선점분을 뺀 값을 넣으라고 안내한다(초과 판매 방지, `backend/docs/order-flow-guide.md` §3).
- **409 `PRODUCT_020`(그사이 주문 등으로 수량이 바뀜)** 이면 덮어쓰지 않는다 — 그 SKU 만 다시 읽어 표와 폼을 바꾸고 안내한다. 502 · 504 도 다시 읽어 확인을 권한다.
  클래스 수준 검증(`targetPresent` · `expectedQuantityPresent`)처럼 칸을 특정하지 않는 오류는 폼 전체 오류다.
- 조정 · 이력 패널은 열리거나 다시 시작되면(조정 · 충돌 뒤) 제목으로 포커스를 옮긴다. 결과 안내는 늘 있는 live region 에 그 SKU 패널이 열려 있을 때만 쓴다.
  폼이 작아 "입력값을 확인해 주세요" 요약은 두지 않는다(오류 칸이 버튼 바로 위다). 무제한 SKU 를 관리로 켤 때는 수량 칸이 비어 있다(숨은 옛 수량을 보이지 않는다).
- **이력** — `GET /api/v1/admin/stocks/{skuId}/adjustments` 최신순 페이지(20개). 사유는 서버가 준 이름(`reason.name`)을 그대로 쓴다. 조정하면 첫 페이지부터 다시 읽는다.
- 표 머리의 `sr-only` 처럼 absolute 요소가 가로 스크롤 상자(`overflow-x-auto`) 안에 있으면 상자에 `relative` 를 준다 — 없으면 스크롤 상자 밖으로 나가 화면이 가로로 넓어진다.

### 재주문 추천 (`/stocks/reorder-suggestions`, #841)

메뉴 `상품 > 재주문 추천`(`INVENTORY_READ` — 스태프는 메뉴에서 빠진다). 계약 정본은 `backend/docs/api-design-guide.md` · `stock-alert-guide.md` 재주문 절(BE #229 ②).
백엔드가 1시간마다 계산해 둔 결과를 읽기만 하고 자동으로 주문하지 않는다. 금액 · 원가 · 공급처는 화면에 두지 않는다.

- **목록** — `GET /api/v1/admin/stocks/reorder-suggestions?status=&page=&size=20`. 조건(상태 · 페이지)은 주소가 정본이다(`parseReorderQuery`, 허용 값만).
  위쪽에 계산 상태를 가른다 — 계산 전(`calculatedAt: null`, 빈 상태) · 오래됨(`stale`) · 최신. 계산 기준(판매 기간 · 안전 일수 · 보충 주기 · 기본 납기, 없으면 "없음")을 함께 보인다.
- **표** — 서버 순서(상태 → 버틸 일수)를 그대로 그리고, 상태 · 납기 출처 · 확인할 점은 서버 `name`(설명은 title)이다. 영문 코드는 보이지 않는다.
  추천 수량이 이 화면의 답이라 가장 굵게 둔다. 추천 수량이 null(납기 없음)이면 "납기를 입력하면 계산됩니다" 버튼으로 재주문 설정을 연다.
- **옵션 이름(#914)** — 표와 재주문 설정 패널은 추천 목록의 `optionName`을 표시한다. 서버는 현재 카탈로그 이름과 진열 순서를 반영하며 은퇴 옵션 이름과 `알 수 없는 옵션` 표기를 함께 보낸다.
  명시적인 null은 옵션 없는 SKU라 `기본`으로 표시한다. FE를 먼저 배포해 구버전 서버에서 필드가 누락되면 옵션 이름을 확인할 수 없다는 안내를 표시한다. 상품 상세 조회는 추가하지 않으며 `optionValueKey` 원문은 표시하지 않는다.
- **재주문 설정** — 행에서 표 위 패널로 연다. `GET/PUT/DELETE .../{skuId}/reorder-setting`. 둘 다 비우고 저장하면 DELETE(PUT 은 400 `STOCK_REORDER_003`), DELETE 는 본문이 없어 미설정 모양으로 바꿔 그린다.
  저장 · 삭제는 대표 관리자만(`canManageInventory`) — 매니저는 읽기 전용이다. 409 `002` 는 최신 설정을 다시 읽고, 서버 검증 문구(`102` · `103`, 칸 이름 그대로)는 운영자 문구로 바꾼다.
  저장 뒤 목록을 다시 읽지 않고 "다음 정기 계산(최대 1시간) 뒤 반영" 을 안내한다.
- 메뉴는 겹치는 주소 중 가장 긴 것 하나만 켠다(`activeNavHref`) — 이 화면에서 '재고' 가 함께 켜지지 않게. 도움말은 있고 투어는 없다(투어 키는 BE 허용 목록이 필요하다).

### 품절 임박 (`/stocks/low`, #225 · #229)

계약 정본은 `backend/docs/stock-alert-guide.md` 어드민 API · 판매 속도 기반 기준(B안) 절이다. 코드는 `lib/stock/low.ts`(목록) · `lib/stock/low-policy.ts`(기준), 화면은 `components/stock/LowStock*` 다.

- **목록** — `GET /api/v1/admin/stocks/low?page=&size=20`. 기준 칸은 **적용 기준**(`thresholdQuantity`, 판매 속도 반영 후)과 출처를 보인다.
  출처 `SALES_VELOCITY` 는 "판매 속도로 올린 기준" + "직접 정한 기준 N개", `FIXED` 는 "직접 정한 기준", 모르는 코드는 서버 `name` 이다. 코드 문자열은 보이지 않는다.
  FE · BE 는 따로 배포되므로 `configuredThresholdQuantity` · `velocityThresholdQuantity` · `thresholdBasis` 가 없는 이전 응답도 받는다(고정 기준 = 적용 기준, 출처 없음 → 수량만). 칸이 있는데 모양이 다르면 불러오기 실패다.
- **기준 패널** — 목록 행의 "기준 바꾸기"(매니저는 "기준 보기")로 표 위에, 상품별 재고(`/stocks/[productId]`) 행의 "품절 임박 기준" 으로 표 아래에 연다 — 목록에 없는 옵션도 여기서 정한다.
  `GET/PUT/DELETE .../{skuId}/low-stock-policy`. **폼은 정책 GET 응답으로 채운다** — 목록의 적용 기준으로 채우면 판매 속도 값이 고정 기준으로 굳는다.
  응답은 요청한 `skuId` 와 같고 `enabled === (thresholdQuantity !== null)` 일 때만 받는다(아니면 불러오기 실패). `velocityThresholdEnabled` 가 없거나 null 이면 꺼짐이다.
  PUT 은 `{thresholdQuantity, velocityThresholdEnabled}` 를 늘 명시한다(빠지면 서버가 기존 값을 유지). 기준이 있으면 "기준 해제"(DELETE, 본문 없음 → 미설정 모양으로 그린다).
  저장 · 해제 뒤 목록을 다시 읽는다. 판매 속도를 이번에 새로 켤 때만 재주문 추천 계산이 돌아야 반영된다고 안내한다.
  도움말(기준 수량 · 판매 속도 설명)은 `aria-describedby` 로 칸에 잇는다 — `@cf/ui` `TextField` 가 받지 못해 기준 수량 칸은 같은 모양으로 직접 그린다.
  패널을 닫으면 연 행의 버튼으로, 저장으로 행이 목록에서 빠졌으면 화면 제목(h1)으로 포커스를 돌려준다.
- 저장 · 해제는 대표 관리자만(`canManageInventory`, 역할을 모르면 열어 둔다) — 매니저는 읽기 전용과 "대표 관리자만 바꿀 수 있습니다" 를 본다.
  409 `STOCK_ALERT_002` 는 최신 기준을 다시 읽어 저장 · 해제를 나눠 "하지 못했다" 고 안내하고, 404 `001` 은 폼을 닫고 안내, 403 은 `AccessNotice`, 400(`101` · `102` · fieldErrors)은 서버 문구 대신 고정 문구로 칸에 붙인다.
  502 · 504 · 연결 실패(`unknownOutcome` · `network` — 요청이 서버에 닿았을 수 있다, `api-client.md` §4)는 실패로 단정하지 않고 다시 읽은 뒤 목록도 다시 읽고 "반영됐는지 확인" 을 안내한다.
  503 은 처리 전 실패라 저장 실패 문구다.

### 원가 (`/sku-costs` · `/sku-costs/[productId]`, #395)

메뉴 `상품 > 원가`, 상품 목록 줄의 `원가` 링크(숨긴 상품 포함). 계약 정본은 `backend/docs/api-design-guide.md` §2-12(BE #361) — 모두 ADMIN 이다.
코드는 `lib/sku-cost/`(계약 타입 `types.ts` · 폼 · 검증 `form.ts` · 실패 처리 `errors.ts`), 화면은 `components/sku-cost/` 다.
**원가는 어드민 전용이다** — 스토어프론트 코드에서 이 API · 타입을 쓰지 않는다(BE 도 고객 응답에 넣지 않는다).

- **상품 · SKU 고르기** — 재고와 같다(`ProductPicker` → 어드민 상품 상세로 옵션 · SKU). 숨긴 상품도 고른다.
  현재 원가 API 가 SKU 단건이라 표에 다 펼치지 않고(SKU 수만큼 부른다) 줄의 `원가` 버튼으로 SKU 하나의 패널을 연다. 패널이 열리면 제목으로 포커스를 옮긴다.
- **현재 원가** — `GET /api/v1/admin/skus/{skuId}/costs`. 유형은 `GOODS`(매입 · 제작 원가) · `PACKAGING`(포장 변동비)다.
  **응답에 없는 유형은 "미입력"** 으로 보이고 0원(입력한 값)과 다르게 그린다(`currentCostRows`). 금액은 `formatMoney` 로 옮겨 적기만 한다.
- **이력** — `GET .../costs/histories?costType=&page=&size=20`, 적용 시작 내림차순 페이지. 유형으로 거른다(바꾸면 첫 페이지).
  기록한 사람은 내부 회원 아이디뿐이라 "관리자" 로 보인다(배송비 이력과 같은 규칙).
- **추가** — `POST .../costs` `{costType, amount, effectiveFrom?, reason}`. 수정 · 삭제는 없다(append-only). 멱등 키가 없다.
  - **"지금부터" 는 `effectiveFrom` 을 빼고 보낸다** — 화면 시계로 채우면 서버 시각보다 앞서 `SKU_COST_006` 이 날 수 있다.
  - 원가가 이미 있는 유형은 통화를 그 통화로 고정하고(고르는 칸을 막는다) 시작은 "지금부터" 만 둔다. 미입력 유형(첫 원가)만 `datetime-local` 로 지난 시각을 고른다.
    미리 보는 판정(`costRequest`)은 BE 와 같다 — 금액 `parseMoneyInput`(빈 값 · 음수 · 소수 자릿수 초과 거절, 0 은 0원), 시작 1970 이후 · 지금 + 5분 이내,
    사유는 앞뒤 공백을 뺀 코드 포인트 1~200 · 제어 · 서식 문자 금지. 정본은 서버다.
  - 성공하면 현재 원가를 다시 읽고 폼 · 이력을 새로 시작한다.
- **오류는 운영자 문구다**(코드별, `costFailure`) — 검증 `SKU_COST_101~109` 는 그 칸, `110` · `PRODUCT_002`(없는 SKU) · `PRODUCT_100` 은 폼 전체.
  `001`(5분 넘는 미래) 은 시작 칸, `005`(잠금 대기) 는 다시 시도 안내다. 그사이 타임라인이 바뀐 `002` · `003` · `004` · `006` 은 원가 · 이력을 다시 읽고 **폼 입력은 둔다**.
  502 · 504 는 실패로 단정하지 않고 다시 읽어 확인하게 한다 — "지금부터" 로 다시 보내면 행이 하나 더 생긴다. 저장 401 은 폼을 지킨다(위 공통 규칙).

### 사이즈표 (`/size-chart-templates` · `/size-charts` · `/size-charts/[productId]` · `/size-charts/batch`, #218)

메뉴 `상품 > 사이즈표` · `상품 > 사이즈표 템플릿`, 상품 목록 줄의 `사이즈표` 링크. 계약 정본은 `backend/docs/api-design-guide.md` §2-10(BE #216) — 모두 ADMIN 이다.
코드는 `lib/size-chart/`(계약 타입 `types.ts` · 폼 · 검증 · 붙여넣기 `form.ts` · 실패 처리 `errors.ts`), 화면은 `components/size-chart/` 다.

- **템플릿** — 목록 `GET /api/v1/admin/size-chart-templates`(최신순 · 20개 페이지) · 만들기 `POST` · 고치기 `PUT`(전체 교체) · 삭제 `DELETE`(줄에서 한 번 더 확인).
  고칠 때는 상세를 다시 읽는다(요약에는 항목이 없다). 항목 순서는 화면 순서(위 → 아래 = 표 왼쪽 → 오른쪽, 0부터)이고 위 · 아래 버튼으로 옮긴다.
  **기존 항목은 `columnId` 를 늘 싣는다** — 쓰는 중인 템플릿은 그래야 이름 · 설명 · 순서만 바뀌고, 안 쓰는 템플릿은 서버가 무시하고 새로 만든다.
  사용 여부는 서버만 알아서, 고치기 화면에서 단위를 바꾸거나 항목을 더하고 빼면 "쓰는 사이즈표가 있으면 저장되지 않는다"고 미리 알린다(409 `PRODUCT_062` 문구도 같다).
  쓰는 중 삭제는 409 `PRODUCT_063` 안내다. 폼은 한 번에 하나만 열고, 열려 있으면 줄의 고치기 · 삭제를 막는다.
- **상품 사이즈표** — 상품 고르기는 재고와 같은 `ProductPicker`(어드민 상품 목록, `components/product/`)다. 어드민 사이즈표 API 는 숨긴 상품도 받아 **숨긴 상품도 고른다**.
  `GET .../products/{id}/size-chart` 가 null 이면 새 표다. 템플릿(최신 100개)을 고르면 그 항목이 칸이 된다. **다른 템플릿을 고르면 치수는 비우고 사이즈 이름만 남긴다**(항목 아이디가 다르다).
  저장은 `PUT`(전체 교체, 없으면 생성) 하나다. 줄 순서가 `displayOrder`(0부터), 칸은 항목 순서로 보낸다. 삭제 API 는 없다(BE #216 범위 밖).
  상품 이름은 제목에만 쓰고 어드민 상품 상세에서 읽는다(숨긴 상품 포함, #837). 못 읽으면 이름 없이 둔다.
- **붙여넣기** — 엑셀 · 구글 시트에서 복사한 표(칸은 탭, 줄은 개행 · 탭이 없으면 쉼표)를 아무 칸에 붙여넣으면 그 칸부터 오른쪽 · 아래로 채운다(`pasteIntoChart`).
  사이즈 칸이면 첫 칸이 사이즈 이름이다. 첫 줄에 항목 이름과 같은 칸이 있으면 머리줄로 보고 건너뛴다. 줄이 모자라면 더하고(최대 30), 넘치는 줄 · 칸은 버리고 알린다.
  탭 · 개행이 없는 한 칸 값은 입력칸 기본 붙여넣기다. 붙인 값은 저장 때 같은 규칙으로 판정한다(단위 꼬리 `84cm` 는 칸 오류).
- **입력 제약은 BE 와 같다**(`chartRequest` · `templateRequest`, 어기면 보내지 않고 칸에 오류) — 앞뒤 공백을 뺀 코드 포인트 수로 템플릿 이름 50 · 항목 이름 30 ·
  설명 200 · 사이즈 이름 20 · 안내 500. 제어 · 서식 문자(개행 · 탭 · 제로폭 공백 포함) 금지. 항목 1~20, 사이즈 1~30, 템플릿 안 항목 이름 · 상품 표 안 사이즈 이름 중복 금지.
  치수는 0 초과 9999.99 이하 · 소수 둘째 자리까지 숫자이고 JSON number 로 보낸다(금액이 아니다). 빈 칸은 보내지 않는다 — 행마다 모든 항목이 필요하다(`PRODUCT_067`).
- **오류는 운영자 문구다**(메인 전시와 같은 규칙) — `fieldErrors` 는 경로로 칸을 찾는다(`rows[i].cells[j]` 는 보낸 항목 순서의 j 번째 칸). 칸 오류는 표 아래에
  "사이즈 항목: 문구" 로 모아 보이고 그 칸 테두리를 붉게 한다. 항목 불일치(`PRODUCT_066~068` — 그사이 템플릿이 바뀜)는 같은 템플릿을 다시 읽어 아이디가 바뀐 칸은 항목 이름이 같으면 옮겨 남기고, 없어진 항목의 치수가 지워졌으면 그렇다고 안내한다.
  `PRODUCT_073`(다른 템플릿으로 먼저 저장됨) · 결과 모름(502 · 504)은 표를 다시 읽고 안내한다. 잠금 대기 `PRODUCT_072` 는 다시 시도 안내다. 저장 401 은 폼을 지킨다(위 공통 규칙). 편집 중 템플릿 읽기 401 도 같은 이유로 로그인 화면으로 보내지 않고 템플릿 칸 오류로 둔다.
  저장 · 템플릿 읽기 중에는 입력을 막고(`fieldset disabled`), 저장 뒤 줄 key 를 유지해 포커스를 잃지 않는다. 숫자가 아닌 상품 id 는 페이지가 먼저 not-found 다.
- **AI 초안(#218, BE #217)** — 편집기 안 패널(`SizeChartDraftPanel`)에서 입력 방식을 고른다. **치수 텍스트**(`mode:TEXT`) 또는 **상품 이미지**(`mode:IMAGE`).
  이미지 후보(`GET …/size-chart/image-sources`)는 이미지 입력을 고를 때 한 번 읽고, 쓸 수 없는 후보는 서버 사유를 그대로 보인다. 고르면 바로 확인(`…/{sourceId}/inspection`,
  최대 5MiB 를 읽는 관리 권한 GET)해 형식 · 크기를 보이고, 받은 확인값을 `approvedContentHash` 로 보낸다. 1~4장, 고른 순서가 생성 순서, 개인정보 확인 체크(선택이 바뀌면 다시)가 있어야 요청한다.
  멱등 키 지문에 이미지 순서 · 확인값을 넣어 다시 확인으로 값이 바뀌면 새 키다. 기능 닫힘(`SIZE_CHART_DRAFT_011`)이면 안내만 두고 텍스트로 요청하게 하고,
  승인 뒤 바뀜(`015`)은 고른 이미지를 다시 확인, 상품에서 빠짐(`012`)은 후보를 다시 읽는다. 진행 · 검토 · 적용은 TEXT 와 같다.
- **본문 표 후보(BE #737)** — 치수 텍스트 입력의 "상품 본문에서 고르기"는 `GET …/size-chart/text-sources`(`[{sourceId, bodyHash, sourceText}]`, 명확한 표만 · 없으면 빈 배열)를
  누를 때 읽는다(`lib/size-chart/text-source.ts` · `useTextSources` · `TextSourceOptions`). 후보 텍스트는 줄바꿈 그대로(`whitespace-pre`, 그 블록만 안에서 스크롤) 보이고, 이름은
  "국문 설명의 표 1" 처럼 바꿔 아이디 원문을 보이지 않는다. 고른 표를 **고치지 않고** 보내면 `sourceText` 를 다듬지 않고 그대로 + `textSelection:{sourceId, bodyHash}` 를 싣고,
  한 글자라도 고치면 출처를 빼고 직접 입력으로 보낸다(서버는 후보와 정확히 같은 텍스트만 출처로 받는다). 출처는 멱등 지문에 넣지 않는다 — BE 멱등 해시도 텍스트만 봐서
  같은 텍스트면 후보 · 직접 입력이 같은 키 · 같은 초안이다. 그사이 본문이 바뀌면 409 `SIZE_CHART_DRAFT_017` — 고른 텍스트를 비우고 후보를 다시 읽어 다시 고르게 한다(키는 지문 규칙 그대로).
- **여러 상품 일괄 요청**(`/size-charts/batch`, `SizeChartBatch` · `lib/size-chart/draft-batch.ts`) — 상품 고르기 화면 위 링크로 들어간다. 템플릿 하나 → 상품 최대 10개
  (`ProductPicker` 와 같은 검색 · 페이지 `useProductSearch`, 10개면 더 고르지 못하게 막고 이유를 보인다) → 상품마다 본문 표 후보 또는 직접 붙여넣기 → 요청. 치수 텍스트만이다(이미지는 상품별 편집기).
  `POST /api/v1/admin/size-chart-drafts/batches` 본문 `{items:[{productId, idempotencyKey, input}]}` — 키가 항목 안에 있어 `Idempotency-Key` 헤더는 없다. 200 `{items:[…]}` 는 요청 순서이고
  키(소문자)로 요청 항목과 맞춘다. 항목 결과는 접수됨(그 상품 편집기를 **새 탭**으로 여는 "검토하러 가기" — 편집기가 내 최근 초안을 이어 본다, 작업은 상단 작업 표시에 올린다) ·
  다시 시도 가능(5xx · retryable, `002` 는 그 항목만 새 키) · 실패(`017` 후보 다시 읽기 · `030` 치수 고치기 · `001` 상품 · 템플릿 없음 — 입력을 바꾸면 대기로 돌아간다)다.
  항목 등록 불명(`501` · 복구용 draftId 가 온 실패 · 응답에 빠진 항목)은 다시 요청으로 풀릴 때까지 그 항목의 입력 · 빼기와 템플릿 변경을 막고 이유를 보인다.
  재요청 버튼("실패한 n개 다시 요청")은 접수되지 않은 항목만 **같은 키 · 같은 입력**으로 보내고 접수된 항목의 키는 바꾸지 않는다.
- **일괄 요청의 키 장부**(`lib/size-chart/draft-batch-keys.ts`) — 상품마다 "입력 지문 요약 → 키 · 만든 시각" 을 여럿 두고 이 탭 sessionStorage `cf.sizechart.batch.keys` 에 남긴다
  (결제 승인 키와 같은 선례, 치수 원문은 담지 않는다). 같은 탭에서 같은 상품 · 같은 템플릿 · 같은 텍스트면 새로 고침 · 목록에서 뺐다 넣기 · 입력을 바꿨다 되돌리기 뒤에도 같은 키라
  서버가 기존 초안을 돌려준다. 7일(BE 멱등 보관)이 지난 키는 읽을 때 버린다. 저장소를 못 쓰면 메모리로만 동작한다. **보장 범위는 같은 탭이다** — 다른 탭 · 창을 닫은 뒤의 요청은 새 키다.
  그래서 결과를 모르는 동안(요청 중 · 전체 잠금 · 항목 등록 불명)은 창 닫기 · 새로 고침(beforeunload)과 앱 안 링크 이동(문서 클릭 캡처 + 확인, 메뉴 편집과 같은 방식)에서 묻는다.
- **결과를 모르는 실패(연결 실패 · 봉투가 아닌 응답 · 502/504 · 503 · 그 밖의 5xx · 429)는 같은 본문 전체를 그대로 다시 보낸다** — 그때까지 목록 · 치수 · 템플릿을 잠그고 버튼은 "같은 내용으로 다시 요청" 이다.
  잠긴 채 다시 보낸 요청이 401 · 그 밖의 4xx 면 잠금을 그대로 둔다(앞선 요청의 결과를 여전히 모른다). 잠기지 않은 상태의 그 밖의 4xx(필드 오류 없는 400 · 404 · 409 · 413 …)는 처리되지 않은 확정 실패라 안내만 한다(`api-client.md` §3 · §4).
  400(`118` · 항목 필드 오류)은 아무것도 만들어지지 않았으니 표시한 항목을 고치게 하고 잠그지 않는다. 쓰기 401 은 입력을 지키고, 403 은 권한 안내다.
  요청 버튼은 두 번 눌러도 한 번만 보내고(ref), 요청 중에는 `disabled` 대신 `aria-disabled` 다. 결과 요약 live region 은 비어도 렌더 트리에 남긴다.
  행 왼쪽 띠(대기 · 요청 중 · 접수됨 · 실패 · 다시 시도 가능)가 화면의 유일한 강조이고 같은 뜻의 글자를 함께 보인다.

### 메인 전시 (`/displays/main`, #71)

메뉴 `전시 관리 > 메인`. 어드민 메인 전시 API(BE #63, 계약 정본 `backend/docs/api-design-guide.md` §2-9) — 모두 ADMIN 이다.
코드는 `lib/display/`(계약 타입 `types.ts` · 폼 · 검증 `form.ts` · `text.ts` · 순서 `order.ts` · 상품 `products.ts` · 실패 처리 `errors.ts`), 화면은 `components/display/` 다.

| 일 | API | 화면 |
|----|-----|------|
| 목록 | `GET /api/v1/admin/displays/sections` — 숨김 · 기간 밖 포함 전체(최대 50), 배열 순서 = 노출 순서 | 유형 · 제목 · 노출 상태(`liveStatus.name`) · 기간 · 아이템 수 |
| 순서 | `PATCH .../sections/order` `{ sectionIds }` — 지금 있는 아이디 전체를 새 순서대로(일괄) | 화면에서 옮긴 뒤 "순서 저장" 한 번 |
| 노출 켜기 · 끄기 | `PUT .../sections/{id}` — 전체 교체라 응답의 칸 · 아이템을 그대로 싣고 `visible` 만 바꾼다(`unchangedRequest`) | 줄의 스위치, 응답으로 그 줄만 바꾼다 |
| 만들기 · 고치기 | `POST .../sections` · `PUT .../sections/{id}` — 본문이 같다(`sectionRequest`) | 폼 |
| 삭제 | `DELETE .../sections/{id}` | 그 줄에서 한 번 더 확인 |

- **버전이 없어 마지막 쓰기가 이긴다**(BE 계약). 그래서 만들기 · 고치기 · 삭제 뒤에는 목록을 다시 읽고, "다시 불러오기" 를 늘 둔다.
  409 는 버전 충돌이 아니라 잠금 대기(`PRODUCT_058`, 다시 시도 안내) · 섹션 상한(`PRODUCT_056`)뿐이다.
- **첫 노출 확인 (#887)** — 저장된 목록의 서버 `liveStatus`로 기본 메인과 운영자 구성 상태를 표시한다. 누락된 상태는 확인 불가로 보인다.
  검증된 생성 · 수정 · 노출 켜기 요청이 지금 노출 기간에 해당하면 저장 전 기존 목록을 다시 읽는다.
  서버에 `LIVE` 섹션이 없을 때만 기본 메인 전체 대체를 확인하고, 취소하거나 조회에 실패하면 저장 요청을 보내지 않는다.
  제목·본문·미디어가 모두 비어 있는 스토리는 고객 메인이 건너뛰므로 저장 상태와 첫 노출 판정에서 제외한다.
  확인용 조회에서 편집 대상이 바뀐 것을 발견하면 입력을 유지하고 다시 확인하도록 안내한다. 조회와 저장 사이의 동시 쓰기는 서버의 마지막 쓰기 계약을 따른다.
  화면 안내는 서버의 섹션 노출 상태를 기준으로 하며, 숨긴 상품이나 룩 등 고객 메인의 콘텐츠 폴백은 §10의 규칙을 따른다.
- **한 번에 한 가지만 한다** — 폼이 열려 있거나 요청 중이면 다른 줄을 막는다. 순서를 바꾼 동안에는 노출 · 수정 · 삭제 · 추가를 막고 "순서 저장 / 되돌리기" 만 둔다
  (순서 저장은 아이디 전체 집합을 보내므로 그사이 다른 쓰기가 끼면 `PRODUCT_057` 이 된다).
- **순서 바꾸기** — `@dnd-kit/core` · `@dnd-kit/sortable`(#71 에서 추가). 끌기(마우스 · 터치)와 키보드 정렬(손잡이에서 스페이스 · 화살표 · 스페이스, Esc 취소)과
  스크린리더 안내(한국어 `announcements`)를 함께 준다. 직접 만들면 이 셋(특히 키보드 이동 중 안내 · 포커스 복원)을 다시 구현해야 해서 검증된 라이브러리를 쓴다.
  드래그를 모르는 사람 · 보조기기를 위해 줄마다 위 · 아래 버튼도 둔다(옮긴 뒤 같은 버튼으로, 끝에 닿으면 반대 버튼으로 포커스).
  상품 픽의 상품 순서(최대 20개, 폼 안)는 위 · 아래 버튼만 둔다.
- **편집할 수 있는 칸은 메인이 그리는 칸뿐이다**(§10, `FIELDS_BY_TYPE`) — 히어로: 제목 · 부제 · 링크 + 이미지(PC · 모바일 주소), 상품 픽: 제목 · 링크 + 상품,
  스토리: 제목 · 본문 · 링크 + 이미지(주소, 0장 가능), 디테일: 제목 · 본문 + 이미지(주소) · 클로즈업 설명(caption), 룩: 제목 · 본문 · 링크 + 룩 참조(BE #372). 폼에 없는 칸의 저장된 값은 그대로 다시 보낸다(전체 교체라 빼면 지워진다). 모르는 유형은 순서 · 노출만이다("편집 준비 중").
- **입력 제약은 BE 와 같다**(`sectionRequest`, 어기면 보내지 않고 칸에 오류) — 앞뒤 공백을 뺀 UTF-16 길이로 제목 · 부제 200, 본문 2000, 링크 주소 500, 링크 문구 50, 대체 텍스트 200.
  제어 문자 · 짝 없는 서로게이트 금지, 본문만 개행 · 탭 허용. 링크는 `/` 로 시작하는 상대 경로(`//` 제외) 또는 https(호스트 필수, 사용자 정보 금지), 문구만 있는 링크 금지.
  빈 칸은 null 로 보낸다. 정본은 서버다.
- **제목 너비 한도**(#71, #57 §4 2줄 규칙 — 서버는 200자만 보는 화면 규칙) — 한글 · 한자 · 가나 · 전각 1, 영문 · 숫자 · 공백 · 기호 0.5 로 센 너비(`titleWidth`)가
  유형별 한도(`TITLE_WIDTH`)를 넘으면 저장하지 않는다. 한도는 메인에서 그 유형의 제목 칸이 가장 좁을 때(360px 휴대폰 · 1024px PC) 한 줄에 드는 한글 수 × 2 —
  히어로 · 디테일 · 상품 픽 · 룩 16, 스토리 9(curtain PC 칸 220px · 48px). 제목 칸의 글자 수 표시도 이 너비다. 메인 제목 글자 크기 · 칸 폭을 바꾸면 이 표도 같이 바꾼다.
- **노출 기간** — `datetime-local` 두 칸(이 컴퓨터 시간대), 비우면 제한 없음. 보낼 때 UTC ISO 로 바꾸고, 칸을 고치지 않았으면 불러온 값을 그대로 보낸다(초 아래를 잃지 않게).
  0001 ~ 9999년 · 종료가 시작보다 뒤인지 미리 본다. 시작은 포함, 종료는 제외다.
- **새 섹션** — 업로드 없이 만들 수 있는 유형(미디어 하한 0 이거나 미디어를 주소로 넣는 유형 — 지금은 모든 유형)에 추가 버튼을 둔다(`CREATABLE_TYPES`). 처음에는 숨김으로 만든다(내용 확인 뒤 켠다).
  섹션 50개면 추가를 막는다. 서버는 맨 뒤에 둔다.
- **상품 픽** — 어드민 상품 목록(§9 상품 목록과 같은 `GET /api/v1/admin/products`, 숨김 포함)에서 상품명으로 찾아 넣고 · 빼고 · 옮긴다. 1 ~ 20개, 같은 상품은 한 번만.
  숨긴 상품은 넣을 수 있지만 메인에서 빠진다고, 판매중이 아닌 상품(품절 · 판매 종료)은 메인에 보이지만 살 수 없다고 그 줄에 알린다.
  섹션 응답의 상품에는 노출 여부만 있어 판매 상태는 이번에 검색해 넣은 상품만 안다. 상품 아이디는 문자열로 보낸다.
- **미디어** — 미디어를 받는 모든 유형(히어로 · 스토리 · 디테일)이 주소 칸으로 받는다(`MEDIA_URL_TYPES`, #71). 룩 섹션은 미디어를 받지 않는다(아래 룩 섹션).
  주소 칸마다(히어로는 PC · 모바일 각각) 파일 올리기를 둔다 — 전시 업로드(위 "이미지 업로드" 의 전시 이미지, BE #508)가 확정한 공개 주소가 주소 칸에 들어가고, 미리보기 · 권장 비율 안내(#490)는 그 주소로 그린다.
  저장소에 이미 올린 주소를 직접 넣어도 된다. 올리는 동안은 저장과 줄 넣기 · 빼기를 막는다(끝난 업로드가 줄 위치로 주소를 넣는다). 영상 줄은 영상 주소 · 대표 사진 주소(둘 다 필수)와 각각의 올리기 칸을 두고, 모바일 칸은 없다(메인이 쓰지 않는다).
  "영상 추가"는 메인이 영상을 재생하는 히어로에만 있다(`VIDEO_TYPES`). 스토리 · 디테일에 이미 있는 영상은 고칠 수 있고 대표 사진만 보인다고 안내한다.
  영상 주소를 바꾸면 저장된 모바일 영상 주소를, 대표 사진을 바꾸면 모바일 대표 사진을 버린다(이미지 규칙과 같다).
  **영상 확정 실패**(`videoConfirmFailure`): `008` · `002` · `110` · `009` · `010` 은 파일을 다시 고르게, `011` 은 "아직 연결되지 않음" 안내만, `005` · `012` · 401 · 결과 모름은 같은 키로 "다시 확인"이다. 발급 쪽은 `107` ~ `110`(형식 · 크기 요청 검증)이 `009` · `010` 과 같은 문구로 매핑된다(`videoUploadFailure`).
  **줄 key** — 미디어 줄(`MediaFormItem`)은 폼을 만들 때(`editForm` · `createForm` · `newImageItem` · `newVideoItem`) 클라이언트 전용 안정 id 를 받아 React key 로 쓴다(요청 본문에는 싣지 않는다). index key 면 앞 줄을 뺄 때 다음 줄이 그 줄의 업로드 상태("다시 확인" 키 · 오류)를 물려받는다.
  영상 주소 칸 오류(서버 `PRODUCT_152` · `153`)는 영상 줄이면 영상 문구, `054` 는 이미지 · 영상 중립 문구다(`saveFailure` 의 `videoIndexes`). 영상 `<video>` 가 불러오기 오류를 알리면 주소 칸 안내에 보인다 — `preload="none"` 이라 재생 전에는 잘못된 주소여도 오류가 나지 않을 수 있다.
  미디어가 있는 섹션의 저장은 미디어 주소를 다시 판정받으므로, 저장소 공개 주소가 없으면 503 `PRODUCT_055`(개발 담당자 문의), 저장소 밖 주소면 400 `PRODUCT_054`(이미지 · 영상 주소 칸 안내)다.
  **이미지는 대체 텍스트가 있어야 저장한다**(#71 결정 — BE 는 선택값, `ALT_TEXT_REQUIRED`). 영상은 메인이 낭독하지 않아(aria-hidden) 선택이다.
  저장(`sectionRequest`)만 막고, 노출 켜기 · 끄기(`unchangedRequest`)는 대체 텍스트 없는 기존 이미지도 그대로 보낸다 — 켜고 끄려고 문구를 채우게 하지 않는다.
  히어로는 PC · 모바일 주소 칸과 썸네일을 따로 둔다(`MOBILE_MEDIA_TYPES`, 모바일은 선택 — 비우면 "PC 사진을 씀", 메인이 `<picture>` 로 나눠 받는다).
  PC 주소를 바꿔도 모바일 칸 값을 그대로 보낸다. 디테일은 클로즈업마다 설명(caption, 200자 · 한 줄, `CAPTION_TYPES`)을 고친다 — 메인 `CraftZoom` 이 그 줄 제목으로 쓴다.
  설명을 쓰지 않는 유형은 저장된 설명을 그대로 다시 보낸다. 메인은 히어로는 첫 장만, 스토리 · 디테일은 넣은 순서대로 모두 그린다고 안내한다.
- **이미지 권장 비율 · 해상도 안내**(`lib/display/media-spec.ts`) — 비율은 메인이 그리는 칸과 같다: 히어로 PC · 모바일 세로 4:5(PC 1600×2000 · 모바일 1080×1350 이상),
  디테일 클로즈업 3:4(1200×1600). 룩 화보 규격은 룩 관리 화면이 본다. 스토리는 칸이 브랜드 설정의 레이아웃 순서로 정해져(curtain 화면 전체 가로 · panel · asymmetric 3:4 · centered 3:2)
  비율을 정하지 않고 2000×1600 이상과 "중요한 부분은 가운데" 만 안내한다. 미디어 칸 위에 한 줄로 보이고,
  썸네일이 불러온 원본 크기를 재어(`useImageSize`, onLoad) 작거나 비율이 3% 넘게 다르면 그 줄에 안내한다(PC 사진만 — 히어로는 모바일도). 서버는 보지 않아 저장은 막지 않는다.
  스토어프론트 메인 칸의 비율을 바꾸면 이 표도 같이 바꾼다.
- **룩 섹션(BE #372)** — 룩 관리(아래 §룩)의 룩을 **참조**한다. 본문은 `items:[{itemType:"LOOK", lookId}]` 1 ~ 10개뿐이고 미디어 · 상품을 섞으면 400 `PRODUCT_047` 이다.
  화보 · 구성 상품은 룩 관리가 갖고, 전시는 위치 · 노출 기간 · 섹션 문구(제목 · 본문 · 링크)만 갖는다(`backend/docs/display-look-migration.md`).
  `LookPickField` 가 어드민 룩 목록(`GET /api/v1/admin/looks`, 숨김 포함 전부)을 읽어 골라 넣고 · 빼고 · 옮긴다(위 · 아래 버튼). 섹션 응답에는 `lookId` 만 있어 이름 · 노출 여부는 이 목록으로 보인다 —
  목록에 없는 룩은 "찾을 수 없는 룩(지워졌을 수 있음)", 숨긴 룩은 메인에 안 보인다고, 구성 상품이 모두 숨김이면 화보만 보인다고 그 줄에 알린다. 목록을 못 읽으면 다시 불러오기를 둔다(401 이어도 폼을 지킨다).
  수 · 중복은 저장 전에 막고(`lookCountMessage` · `LOOK_DUPLICATED`), 서버 오류 `PRODUCT_048` · `DISPLAY_001`(없는 룩) · `DISPLAY_002`(중복) · 아이템 칸 오류(`DISPLAY_101` · `102`)는 룩 칸에 붙인다.
  **이관 전 룩**(미디어 · 상품으로 저장된 LOOK, `isLegacyLook`)은 고객 메인 · 미리보기에서 빠진다. 목록 요약에 "이관 필요" 를 붙이고, 수정 폼은 미디어 · 상품을 싣지 않고 개수를 세어 경고한다 —
  룩을 골라 저장하면 아이템이 룩 참조로 바뀐다(섹션 아이디 · 순서 · 문구 · 기간은 그대로). 노출 켜기 · 끄기는 받은 아이템을 그대로 보내 047 이 나므로 수정 화면에서 룩을 고르라고 안내한다(`LEGACY_LOOK_TOGGLE`).
  미리보기는 저장된 이관 전 룩을 싣지 않는다(실으면 미리보기 전체가 047 이다).
  아이템은 미디어 → 상품 순으로 보낸다 — 섞인 저장 순서가 바뀌어도 메인은 미디어 · 상품을 따로 읽어 같다. 미리보기 본문은 주소 칸이 빈 이미지(넣는 중)를 뺀다.
- **메인과 어긋나지 않게** — 저장 결과가 메인에서 빠지는 경우를 저장 전에 알린다: 상품이 모두 숨김인 상품 픽, 제목 · 본문 · 미디어가 모두 없는 스토리(§10 "건너뜀").
  여러 장인 히어로는 첫 장만 보인다고 알린다. 메인 반영은 공개 조회 캐시 때문에 최대 약 1분이라 성공 안내에 함께 적는다.
- **오류는 운영자 문구다**(#305) — 서버 검증 문구에는 칸 이름 · 유형 코드가 영문으로 들어 있어 그대로 보이지 않는다. `fieldErrors` 는 코드 · 경로로 칸을 찾아 업무 문구를 붙이고
  (`items[i].media.altText` → 그 미디어의 대체 텍스트 칸, 그 밖의 아이템 오류 → 상품 · 미디어 묶음), 섹션 규칙 오류(`PRODUCT_047~056`)도 코드별 문구다.
  없는 섹션(404 `PRODUCT_046`) · 결과 모름(502 · 504)은 폼을 닫고 다시 읽어 안내한다. 저장 401 은 폼을 지킨다(위 공통 규칙). 순서 저장 401 도 바꾼 순서를 둔 채 안내한다.
  줄의 노출 바꾸기 · 삭제 401 은 지킬 입력이 없어 읽기처럼 로그인 화면으로 보낸다. 순서 저장이 `PRODUCT_057`(그사이 섹션이 추가 · 삭제됨)이면 다시 읽고 순서를 다시 정하라고 안내한다.
- 화면에 섹션 아이디 · 유형 코드 · 상태 코드를 보이지 않는다. 유형 · 상태는 서버 `name` 이다(새로 만들 때의 유형 이름만 `TYPE_LABELS` 사본).
- **미리보기** — "미리보기" 를 누르면 스토어프론트 `/preview/main` 을 iframe 으로 연다(`PreviewPanel`, 넓은 화면에서는 오른쪽에 붙는다). 모바일 390 · PC 1440 폭을 바꿔 보고,
  PC 폭은 칸에 맞춰 줄여 보인다. 저장하지 않은 순서 변경 · 열린 폼 값까지 그대로 BE 미리보기(#340)에 보낸다(`previewSections` — 저장된 섹션은 받은 값, 열린 폼은 검증 없이 `draftRequest`,
  새 섹션은 맨 뒤). 저장하지 않으므로 실제 메인은 바뀌지 않는다. 호출 · 전달 · 오류 · 보안은 §10 미리보기다. `STOREFRONT_ORIGIN` 이 없으면(운영) 버튼을 두지 않는다.

### 룩 (`/displays/looks`, #406)

- 어드민 룩 API(product-service, BE #62 · #370, 계약 정본 `backend/docs/api-design-guide.md` §2-11) — 모두 ADMIN, BFF catch-all 경유(`apiFetch`).
  목록 `GET /api/v1/admin/looks`(숨김 포함 전체, 최대 100, 배열 순서 = 노출 순서), 만들기 `POST`, 고치기 `PUT /{lookId}`(**전체 교체**), 삭제 `DELETE /{lookId}`(구성 상품도 지움),
  순서 `PATCH /order` `{ lookIds }`(지금 있는 아이디 전체). 기능 플래그(`store.features.looks`)와 무관하게 동작한다 — 고객 노출은 플래그가 켜진 쇼핑몰에서만이라고 폼에 안내한다.
- **화면 규칙은 메인 전시와 같다**(`LookManager` · `LookRow` · `LookEditor`) — 순서는 dnd-kit 끌기 · 키보드 · 위 · 아래 버튼으로 바꾼 뒤 "순서 저장" 한 번, 바꾼 순서가 있는 동안 다른 일을 막는다.
  노출 스위치는 응답의 칸 · 상품을 그대로 싣고 `visible` 만 바꾼 PUT(`unchangedLookRequest`)이다. 버전이 없어 마지막 쓰기가 이기므로 만들기 · 고치기 · 삭제 뒤 목록을 다시 읽는다.
  새 룩은 숨김으로 시작한다. 반영은 고객 조회 캐시 때문에 최대 약 1분이라 성공 안내에 적는다.
- **입력 제약은 BE 와 같다**(`lookRequest`) — 제목 필수 · 100, 설명 1000(줄바꿈 · 탭 허용), 이미지 주소 필수 · 500(공백 금지), 대체 텍스트 200, 구성 상품 1 ~ 20개 · 중복 금지 · 삭제된 상품 없음.
  선택 칸(설명 · 대체 텍스트)은 비면 null 이다. 제목 · 설명 · 대체 텍스트는 평문이고 텍스트 노드로만 그린다.
- **대표 이미지**(#706) — 메인 전시 미디어 칸과 같은 `DisplayImageUploadButton` 으로 파일을 올린다(BE #508 전시 · 룩 공용 `POST /api/v1/admin/displays/image-uploads` 발급 → presigned PUT → `/{uploadKey}/confirm` 확정, 이미지만).
  확정한 공개 주소가 주소 칸에 들어가고 저장은 기존 `image.url` 계약 그대로다. 주소 칸은 남겨 둬서 주소로 저장된 기존 룩도 그대로 보이고 고칠 수 있다(저장소에 이미 있는 이미지 주소를 넣어도 된다).
  올리는(확정 포함) 동안은 저장을 막는다. 서버는 크기를 계산하지 않으므로 주소의 이미지를 작게 보이고, 불러오면 원본 크기(`naturalWidth/Height`)를 그 주소와 함께 기억해 보낸다(주소를 바꾸면 버린다).
  저장소 주소인지는 서버가 본다 — 400 `LOOK_005` 는 이미지 주소 칸에 "저장소에 올린 주소만" 안내, 503 `LOOK_006` 은 개발 담당자 문의 안내다.
- **구성 상품** — 메인 전시 상품 픽과 같은 `ProductPickField`(`max` · `surface` 를 받는다)로 찾아 넣고 · 빼고 · 옮긴다. 응답의 `saleStatus`(판매중 · 판매 종료)를 판매 상태로 써서
  숨긴 상품은 룩에서 빠진다고, 판매 종료 상품은 보이지만 살 수 없다고 그 줄에 알린다. 상품이 모두 숨김이면 저장 전에 "함께 담기" 가 없다고 알린다.
- **삭제된 상품**(BE #424) — 응답의 `products[].deleted` 를 폼(`ProductFormItem.deleted`, 메인 전시는 쓰지 않는다)에 옮겨 그 줄에 "삭제된 상품 — 빼야 저장할 수 있습니다" 를 보이고,
  목록 줄에는 삭제된 상품 수를 알린다. 삭제된 상품이 있으면 저장(`lookRequest`)과 노출 스위치(전체 교체 PUT)를 보내지 않고 안내한다.
  그래도 서버가 400 `LOOK_009`(사이에 삭제된 경우)를 주면 메시지의 상품 아이디(`deletedProductIdsOf`)로 폼의 그 상품 줄에 삭제 표시만 하고, 아이디는 화면에 내지 않는다(#305).
- **오류는 운영자 문구다**(#305, `lib/look/errors.ts`) — 검증 코드(`LOOK_101~117`)는 코드로 칸 · 문구를 찾고(모르는 코드는 경로로 칸), 룩 규칙 오류(`LOOK_002~008`)도 코드별 문구다.
  `LOOK_004` · `LOOK_009` 서버 문구에 실린 상품 아이디는 보이지 않는다. 없는 룩(404 `LOOK_001`) · 결과 모름은 다시 읽어 안내, 순서 저장 `LOOK_007` 은 다시 읽고 순서를 다시 정하라고 안내한다.
  401 · 403 처리는 메인 전시와 같다(저장 · 순서 저장 401 은 입력을 지킨다). 룩 아이디 · 상품 아이디는 화면에 보이지 않는다.
- 메인 전시의 `LOOK` 섹션(§10)은 이 화면의 룩을 참조한다(BE #372) — 룩을 고치면 메인 룩 섹션에도 반영된다. 숨긴 룩은 참조해도 메인에 보이지 않는다.

### 백그라운드 작업 (`/jobs` · `/jobs/[jobId]`, #272)

- 어드민 작업 API(operations-service, BE #212 PR-C · #305, 계약 정본 `backend/docs/api-design-guide.md` §2-8 · §7-1). 목록 · 상세 · 결과 내려받기는 `REPORT_READ`(ADMIN · OWNER · MANAGER), 취소는 `REPORT_MANAGE`(ADMIN · OWNER)다.
  - 목록 `GET /api/v1/admin/jobs?status=&type=&page=&size=` — `PageResponse`, 등록 최신순 고정, 페이지 20개
  - 상세 `GET /api/v1/admin/jobs/{jobId}` — **작업 실패도 200** 이고 `status=FAILED` + 서버 안내 문구(`notice`)다
  - 취소 `POST /api/v1/admin/jobs/{jobId}/cancel` — 본문 없음, 응답은 상세와 같다. QUEUED 는 바로 `CANCELLED`,
    RUNNING 은 상태 그대로 `notice`("취소를 요청했습니다") · `cancellable=false` 로 온다(멱등)
- **어드민 사용자는 비개발자 쇼핑몰 운영자다** — 응답 · 화면에 기술 정보(시도 횟수 · 오류 코드 · 오류 원문 · 입력/결과 JSON · 우선순위 · 멱등 키 · 회원 아이디)를 두지 않는다.
  목록 항목 · 상세 · 취소 응답은 같은 칸이다(`JobItem`, `lib/job/types.ts`): `jobId` · `type`(종류 코드, 거르기에만) · `typeName`(화면에 보이는 작업 이름) ·
  `status` · `progressPercent` · `progressMessage` · `notice` · `cancellable` · `requestedAt` · `finishedAt`.
- 각 기능 API 가 `202 + jobId` 로 답하면 그 기능 화면이 `/jobs/{jobId}` 로 보낸다. 범용 등록 화면은 없다. 결과 파일 링크는 #212 PR-E 에서 붙인다(자리를 미리 두지 않는다).
- **작업은 `typeName`, 상태는 서버 `status.name` 을 보인다**(설명은 `title` · 상세 본문). **실패 이유 · 재시도 대기 · 취소 요청됨은 서버 `notice` 문장을 그대로 보인다**(목록 상태 아래 · 상세 진행 아래) —
  화면이 상태 · 칸을 조합해 문구를 만들지 않는다. 필터 선택지 이름만 목록을 읽기 전에 그려야 해서
  서버 `JobStatus` 의 이름을 옮긴 사본(`JOB_STATUS_LABELS`, `lib/job/types.ts`)이다 — BE 가 이름을 바꾸면 같이 고친다.
- **조건은 주소가 정본이다**(상품 목록과 같은 규칙) — `parseJobQuery` 가 상태(enum 이름 그대로)·종류(`[A-Z0-9_]{1,64}`)·페이지(숫자 6자리)만 받고
  나머지는 "전체" 다(손으로 고친 주소가 400 `JOB_103` · `198` 이 되지 않게). 종류 칸은 대문자로 바꿔 보내고, 패턴에 안 맞으면 보내지 않고 칸 오류다.
  작업 아이디가 Long 범위 양의 정수가 아니면 요청 없이 "찾을 수 없음" 이다.
- **상세 주기 갱신** — 읽기 · 갱신 · 취소는 `createJobDetailController`(`lib/job/detail-controller.ts`)가 하고 화면은 그 상태를 그린다.
  - QUEUED · RUNNING 이면 3초 뒤 다시 읽고, 끝나면(SUCCEEDED · FAILED · CANCELLED, 모르는 상태 포함) 멈춘다. 화면을 떠나면 예약을 지우고 진행 중 응답을 버린다.
  - 이미 작업을 보인 뒤 읽기가 일시 오류면 **마지막 상태를 둔 채** 안내하고 계속 읽는다. 연속 실패마다 간격을 두 배로 늘리고 최대 30초다(성공하면 3초로 돌아간다).
    처음 읽기 실패는 "다시 불러오기" 다. 401 · 403 · 404 는 화면을 바꾸고 멈춘다.
  - **숨은 탭**(`document.visibilityState === 'hidden'`)에서는 예약을 지우고, 다시 보이면 곧바로 한 번 읽은 뒤 이어 간다.
  - 읽기마다 세대 번호를 붙여 늦게 온 이전 응답을 버린다. 취소를 보내는 순간 세대를 올리고 취소 중에는 새 읽기를 시작하지 않는다 —
    그 전에 나간 읽기가 취소 결과(CANCELLED)를 예전 상태(QUEUED)로 덮지 못한다.
- **취소** — 버튼은 서버 `cancellable` 하나로 보인다(상태로 추론하지 않는다). 한 번 더 확인한다(`JobCancelControl`).
  성공하면 **응답 본문으로 바로 갱신**한다 — 상태 · `notice` · `cancellable` 이 곧 결과라 화면이 따로 성공 문구를 만들지 않는다. 실행 중이면 주기 갱신이 이어져 최종 상태 · 안내도 서버 값으로 바뀐다.
  아래 실패만 화면 안내다.

| 취소 실패 | 화면 처리 |
|-----------|-----------|
| 409 `JOB_022`(이미 끝남) | 안내 + 곧바로 다시 읽어 최종 상태를 보인다 |
| 409 `JOB_021`(워커와 계속 겹침 — 서버가 3번 시도) | 다시 시도하라는 안내만, 주기 갱신은 이어 간다 |
| 404 `JOB_001` | "작업을 찾을 수 없습니다" 로 바꾸고 멈춘다 |
| 502 · 504(`unknownOutcome`) | **다시 보내지 않고** 다시 읽어 반영됐는지 보인다(취소는 멱등이라 사용자가 다시 눌러도 된다) |
| 401 · 403 | `AccessNotice`(입력할 폼이 없어 401 도 읽기처럼 로그인 화면으로 보낸다) |
| 그 밖 4xx · 5xx · 연결 실패 | 4xx 는 서버 문구, 나머지는 일시 오류 문구 |

- 취소가 401 · 403 · 404 로 끝날 때도 그 전에 나간 읽기는 버린다(세대 번호).

### 카페24 상세 이미지 (`/jobs/cafe24-detail-images` · `/jobs/[jobId]`, #678)

상품 아이디로 취득을 요청하고, 성공한 취득 작업의 상세에서 비공개 이미지를 보고 고른 것만 본문 반영을 요청한다.
계약 정본은 `backend/docs/api-design-guide.md` §7-5 와 `backend/docs/migration-guide.md` D5 다. 취득 · 반영 요청은 ADMIN · OWNER, 이미지 보기와 결과 파일은 MANAGER 까지다.

- **BFF 계정 확인** — 취득 등록 · 확인 주소 발급 · 반영 등록은 `X-CF-Cafe24-Detail-Image-Operator` 가 access 쿠키의 회원과 같을 때만 중계한다.
  다르거나 쿠키가 만료돼 없으면 401 `BFF_CAFE24_DETAIL_IMAGE_SESSION_CHANGED` 다. 응답은 성공과 실패 모두 `private, no-store` 다. 결과 파일은 사전 검증과 같은 헤더 · 가드를 쓴다.
- **발급은 버튼으로만 한다.** 화면 진입 · 타이머 · 포커스로 발급하지 않는다(발급마다 감사 기록이 남는다). 응답이 계약과 하나라도 다르면 한 장도 그리지 않는다.
- **만료되는 것은 주소다.** 불러온 이미지는 60초 뒤에도 화면에 남긴다. 응답이 `no-store` 라 `<img>` 를 다시 마운트하면 만료된 주소로 다시 요청해 깨진다 — 접기 · 가상화 · 조건부 렌더를 쓰지 않는다.
- **`<img>` 규칙** — `referrerPolicy="no-referrer"`, `crossOrigin` · `loading="lazy"` · 링크 없음. `alt` · `title` 에 주소를 넣지 않는다.
- **마감**은 이미지마다 `min(그 주소의 요청 시작 + 60초, expiresAt)` 이고 `Date.now()` 로 판정한다. 다른 이미지를 다시 발급해도 이전 주소의 마감은 밀리지 않는다.
  타이머는 불러오는 중인 이미지의 다음 마감에만 묶고 `visibilitychange` · `pageshow` 에서 다시 본다. 마감이 지나도 진행 중인 이미지는 끊지 않는다.

| 이미지 상태 | 사건 | 다음 |
|---|---|---|
| 불러오는 중 | `load` | 불러옴. 이때부터 고를 수 있다(고르기가 개인정보 확인을 겸한다) |
| 불러오는 중 · 불러옴 | `error` | 실패. 주소와 선택을 버린다 |
| 불러옴 | 마감 경과 | 그대로 |
| 불러오는 중 | 마감 경과 | 그대로. 다시 발급 대상에 든다 |
| 실패 · 마감 지난 불러오는 중 | 다시 발급 | 그 이미지만 새 주소. 해시 목록이 처음과 다르면 선택까지 모두 지운다 |

- **체크 한 칸이 "개인정보 없음 확인 + 이 이미지를 반영" 이다.** 서버의 확인 선언(`privacyReviewed`)도 고른 이미지에 대한 것이라 칸을 나누지 않는다. 전체 선택은 두지 않는다.
  고르지 않은 이미지는 이번 요청으로 공개하지 않는다. 앞서 반영한 이미지와, 고른 이미지와 내용이 같은 이미지는 공개일 수 있어 "모두 비공개" 라고 단정하지 않는다.
  불러온 이미지를 한 장 이상 고르면 요청할 수 있다. 불러오는 중이거나 실패한 이미지는 고를 수 없을 뿐 나머지를 막지 않는다. 고른 해시만 화면 순서로 `sourceSha256s` 에 싣는다.
- **보내기 전에 한 번 더 묻는다.** "반영 요청" 을 누르면 취득 작업을 조회해(`GET …/cafe24-detail-image-transfers/{id}`) 상품 아이디와 고른 장수를 보인다. 상품을 읽지 못하면 묻지 않는다.
  확인 단계는 고른 해시 집합에 묶는다(`sameSelection`). 선택이 바뀌면 닫고 되돌려도 다시 열지 않는다. 고르지 않은 이미지의 load · error · 다시 발급으로는 닫지 않는다.
- **반영 POST 직전마다 취득 작업을 조회하고, 실패하면 보내지 않는다**(`registerApply`, 다시 보내기 포함). 이미지 선택을 모르는 이전 operations-service 는 목록을 버리고 저장된 이미지 **전부를 승인한다.**
  그 서버에는 이 조회도 없다. 조회 중에 화면을 떠나도 보내지 않는다. 목록이 비면 코드가 요청을 만들지 않는다. 이 조회의 실패는 결과 모름이 아니다. 서버가 섞인 동안은 막지 못한다 — 배포 순서는 `deploy.md` §2 "카페24 상세 이미지 선택 반영".
- **더 할 수 없는 오류**(보관 만료 410 `MIGRATION_030`, 기능 꺼짐 `017`, `021` · `022` · `023`, 고른 이미지가 저장된 목록과 맞지 않는 `033` · `111` · `112`, 취득 작업이 없는 조회 `034`, 403)는 발급과 반영 어느 쪽에서 와도 이미지와 선택을 지운다.
- **401** 은 이미지와 선택을 남긴다. 만료와 계정 변경을 화면이 가르지 못하므로, 새 탭에서 화면을 연 계정으로 다시 로그인한 뒤 이어서 하라고 안내한다. 다른 계정이면 BFF 가 계속 막는다.
- **결과 모름** — 서버가 거절한 것이 확실한 400 · 401 · 403 · 404 · 409 · 410 · 429 만 실패로 보고, 나머지(5xx · 연결 실패 · 계약과 다른 202)는 모두 결과 모름이다.
  자동으로 다시 보내지 않는다. 작업 목록을 새 탭으로 연 뒤에만 안내를 닫거나(목록에 있음, 전송 없음) 같은 키로 다시 보낼 수 있다(목록에 없음).
  반영의 시도는 키와 고른 목록의 묶음이고 바뀌지 않는다. 지금 선택이 처음 보낸 목록과 같을 때만 다시 보낼 수 있고, 다르면 처음 보낸 번호를 알린다. 다른 이미지를 보내려면 안내를 닫고 새 요청(새 키)으로 한다.
  다시 보낸 요청이 거절돼도 첫 요청의 결과는 여전히 모른다. 거절 이유를 함께 보이고 같은 키 · 미확인 상태를 유지하며, 목록을 다시 열어야 버튼이 풀린다. 이미지를 닫았으면 안내 닫기만 남는다.
  다시 보낸 반영이 429 여도 같은 안내를 두고 다시 보내기만 기다리게 한다. 결과를 모르는 시도가 아닌 429 는 접수되지 않은 것이 확실하므로, 반영은 기다린 뒤 확인 단계부터 새 키로 다시 한다(취득은 같은 키로 다시 보낸다).
  sessionStorage 에는 계정 · 취득 작업별 미확인 표시 `1` 만 둔다. 결과를 한 번이라도 모르면 안내를 닫거나 202 를 받을 때만 지운다. 새로 고친 뒤에는 키가 없어 안내를 닫고 처음부터 다시 한다.
- **끝난 작업**은 서버 `notice` 를 그대로 보이고 종류별 고정 안내만 덧붙인다(취득 `DetailImageJobNotice`, 반영 `ApplyJobResult`). 화면은 실패 코드를 모르므로 문장에서 코드를 거꾸로 짐작하지 않는다.
- **끝난 반영 작업**은 `GET …/cafe24-detail-image-applications/{id}` 를 한 번 읽어 상품 · 가져오기 작업 · 고른 장수 · 바뀐 장수를 보인다. 결과를 볼 수 없는 역할이면 조회하지 않고, 실행 중에는 구역을 그리지 않는다.
  작업이 성공해도 바뀐 이미지가 없을 수 있다. `outcome` 의 이름과 설명을 서버 문구 그대로 보이고 코드로 나누지 않는다. 바뀐 장수는 `outcome` 과 함께만 숫자로 보이고 "반영 완료" 같은 문장을 만들지 않는다.

| 작업 상태 | 조회 | 보이는 것 |
|---|---|---|
| 성공 | `outcome` 있음 | 값 표 + 이름 · 설명 + "위 작업 상태는 작업이 오류 없이 끝났는지만 알려 줍니다" |
| 성공 | `outcome` 없음 | 값 표(바뀐 이미지 "확인할 수 없음") + 본문을 확인하라는 고정 안내 |
| 실패 · 취소 | 성공 | 값 표(바뀐 이미지 "확인할 수 없음") + 일부가 이미 바뀌었을 수 있다는 고정 안내 |
| 어느 쪽이든 | 실패 | 그 상태의 고정 안내 + 조회 실패 이유 + "다시 불러오기"(429 는 기다린 뒤, `034` · 403 은 버튼 없음) |

- **API 에 없어 화면이 알려 주지 못하는 것** — 어느 이미지가 이미 반영됐는지(확인 주소는 늘 저장된 이미지 전부를 준다), 보관 기한, 기능 켜짐 여부, 이미지를 못 불러온 이유,
  `MIGRATION_023` 의 두 원인(취득 결과의 형식이 다름 · 고른 수가 지금 `max-sources` 를 넘음 — 뒤쪽이면 새로 고쳐 나눠 골라도 된다). 원본별 실패 사유는 1시간 동안 보관되는 결과 파일에만 있다.
- **어드민에 리소스 타이밍 · RUM 수집을 넣을 때는 저장소 호스트를 뺀다.** 브라우저의 리소스 타이밍에는 확인 주소가 남는다.

### 알림 센터 · 작업 진행 표시 (상단 바, #214)

콘솔 레이아웃(`AdminShell`) 상단 바에 붙어 화면을 옮겨도 이어진다(App Router 레이아웃은 화면 이동에 다시 그려지지 않는다).
계약 정본은 `backend/docs/api-design-guide.md` §7-2(알림, BE #213) · §7-1(작업).

- **알림 센터**(`NotificationCenter`, 상태는 `createNotificationCenterController`) — 종 아이콘 · 읽지 않은 수(99+) · 패널(최신 20건, 더 보기, 읽음, 모두 읽음) · 토스트.
  - 읽지 않은 수 `GET /unread-count`, 목록 `GET ?page=&size=20`, 읽음 `POST /{id}/read`(응답으로 그 행을 바꾸고 수를 하나 내린 뒤 서버 수로 맞춘다),
    모두 읽음 `POST /read-all`(응답 `{count}` 로). 읽음 404(`NOTIFICATION_001`, 보존 기간이 지나 지워짐)는 목록에서 빼고, 409(`NOTIFICATION_020`, 그 사이 다른 곳에서 읽음)는 안내 없이 수 · 첫 쪽을 다시 읽고, 그 밖 실패는 패널 안내다.
    모두 읽음은 보내기 전에 나간 수 읽기를 버리고, 보낼 때까지 본 알림만 읽음으로 바꾼다(그 사이 스트림으로 온 알림은 읽지 않음으로 남고 수를 다시 읽는다).
  - 종류 · 심각도는 서버 `name` 을 그대로 보인다. 코드는 꾸밈에만 쓴다 — 안내(INFO)는 심각도를 따로 적지 않고, 긴급(CRITICAL)은 강조색 · 토스트가 저절로 닫히지 않는다.
  - **알림 링크** — BE `linkPath` 는 `/admin/jobs/{jobId}` 처럼 `/admin` 아래로 온다. 콘솔은 자기 origin 루트라 맨 앞 `/admin` 한 마디를 떼어 간다(`consolePathOf`).
    `.` · `..` 마디를 풀어 둔 뒤(`resolveSitePath`) 같은 사이트 경로만 받고(`safeReturnPath` 규칙) 아니면 링크 없이 보인다. 링크를 누르면 읽음으로 바꾸고 패널을 닫는다.
- **새 알림 전달** — 컨트롤러는 옵션 하나(`createNotificationCenterController({ visibility?, onReceive? })`, 예전처럼 `Visibility` 하나만 줘도 된다)를 받는다. `onReceive` 는 스트림으로 처음 본 알림과, 끊긴 사이를 따라잡아 처음 본 알림(기준보다 새 것, 읽음 여부 무관)을 넘긴다. 첫 읽기(기준 잡기)는 넘기지 않는다.
  알림 센터는 이것으로 상담 이관을 상담 화면에 알린다(아래 상담 인박스).
- **실시간 수신**(SSE, 위 §2 SSE 중계) — 이벤트 `notification` 이 오면 목록 맨 위에 넣고, 읽지 않은 알림이면 토스트(8초, 최대 3장)를 띄우고 수를 하나 올린 뒤
  0.5초 뒤 서버 수로 맞춘다(몰려오는 알림은 한 번에). 같은 아이디는 다시 세지 않는다. data 모양이 다르면 버리고 목록으로 맞춘다.
- **다시 연결 · 따라잡기** — BE 는 스트림을 5분마다 닫는다(정상). 정상 종료면 1초 뒤(열린 지 10초가 안 돼 닫혔으면 실패로 센다 — 열리자마자 닫히는 설정 오류에서 1초마다 다시 열지 않게), 연결 실패 · 5xx 면 2초부터 두 배씩 최대 30초 뒤(429 는 `Retry-After` 이상) 다시 연다.
  **끊겼다가 다시 열리면 읽지 않은 수와 첫 쪽을 다시 읽어 놓친 알림을 따라잡는다** — 마지막으로 본 알림 아이디보다 새 읽지 않은 알림은 토스트로 알린다
  (3건까지 한 장씩, 넘치면 "새 알림 N건" 한 장 + 알림 보기). 기준은 따라잡기 요청을 보낼 때 잡고, 그 사이 스트림으로 와 이미 띄운 알림은 뺀다. 처음 읽기는 기준만 잡고 토스트를 띄우지 않는다.
- **토스트 접근성** — 읽어 주는 곳(live region, 긴급은 `alert` · 그 밖은 `status`)에는 "종류: 제목" 문장만 두고 링크 · 닫기는 그 밖에 둔다.
  마우스 · 초점이 토스트 위에 있는 동안은 저절로 닫히지 않고, 떠나면 8초를 다시 센다(WCAG 2.2.1).
- **숨은 탭에서는 스트림을 끊는다** — 탭마다 연결을 붙잡으면 HTTP/1.1 의 origin 당 연결 수 한도(6)를 스트림이 다 쓴다. 다시 보이면 열고 따라잡는다.
- **401 · 403 이면 알림만 멈춘다**(패널에 안내). 로그인 화면으로 보내지 않는다 — 상단 바는 모든 화면에 있고 쓰던 폼을 지켜야 한다(§9 저장 중 401). 화면 자신의 API 가 401 을 처리한다.
- **작업 진행 표시**(`JobTray`) — 이 탭에서 연 실행 중 작업의 진행률 · 진행 문구 · 서버 안내 · 취소 · 결과 이동. 작업마다 상세의 `createJobDetailController` 와
  `JobCancelControl` · `JobProgressBar` 를 그대로 쓴다(3초 갱신, 끝나면 멈춤, 숨은 탭에서 쉼, 취소 처리 표 위와 같다). 패널이 닫혀도 행은 DOM 에 남아 계속 읽는다.
  - **무엇을 지켜보나** — 작업 목록 API 는 요청자로 거르지 못해(모든 관리자 작업) 서버에서 "내 작업" 을 고르지 않는다. 작업 상세 화면이 실행 중 작업을 열면
    `trackedJobs`(`lib/job/tracked-jobs.ts`)에 더한다. 기능 화면은 `202 + jobId` 를 받으면 상세(`/jobs/{jobId}`)로 보내므로 그 흐름이 곧 등록이다.
    탭 세션 저장소(`sessionStorage`, 작업 아이디만, 최근 5건)라 새로 고침해도 남고 다른 탭과 섞이지 않는다(탭 복제는 브라우저가 저장소를 복사해 그 시점 목록을 이어 간다). 저장소를 못 쓰면 메모리에만 둔다.
  - 끝나면 상태와 "결과 보기"(누르면 목록에서 뺀다) · "목록에서 빼기" 를 둔다. 없는 작업(404)은 저절로 뺀다. 화면이 저절로 결과로 이동하지는 않는다 —
    다른 일을 하던 중이라 끼어들지 않고, 요청자에게는 BE 완료 알림이 토스트로 온다(보기 → 결과 화면).

### 주문 · 송장 등록 (`/orders` · `/orders/[orderId]`, #30 · BE #17 PR-1 · #18 PR-B1)

- 주문 목록 · 상세 · 상태 변경(단건 · 일괄)은 `lib/order/status-change.ts`(계약 `backend/docs/api-design-guide.md` §2-16)다.
  전이 가능 여부는 서버가 정한다 — 상세는 `nextStatuses` 만 버튼으로 그리고, 보내기 직전 상세를 다시 읽는다.
- **송장 등록(출고)** — `POST /api/v1/admin/deliveries`(`lib/order/shipment.ts`, 계약 §2-19 · 흐름 `order-flow-guide.md` §4).
  단건도 1건짜리 목록이다. 상세는 **상품 준비중일 때만** 택배사 · 송장 번호 칸을 두고(`ShipmentPanel`), 목록은 송장 일괄 등록 표(`ShipmentBulkPanel`)를 둔다.
  - **멱등 키가 없다** — 주문당 송장 1건이라 같은 본문을 다시 보내면 서버가 수렴한다(이미 반영 → `ALREADY_REGISTERED`, 반영 전으로 남음 → 같은 송장 아이디로 다시 반영).
    그래서 결과를 모르는 실패 뒤에는 입력값을 그대로 두고 **같은 택배사 · 송장 번호로 다시 보내게** 한다. 자동 재시도는 없고, 보내는 중에는 버튼 · 입력을 막는다(ref 로 같은 렌더의 두 번째 클릭까지).
  - **반영 확인은 서버 재조회다** — 상세는 결과가 어떻든 상세를 다시 읽어 안내를 고른다(`shipmentNotice`): 등록 + 배송 중이면 성공, 결과 모름이어도 배송 중이면 반영된 것, 등록됐는데 배송 중이 아니면 경고.
    목록은 보낸 뒤 목록을 다시 읽는다.
  - **일괄** — 줄은 표에서 고른 상품 준비중 주문(다른 상태는 `DELIVERY_015` 라 넣지 않고 수를 알린다) 또는 **엑셀에서 복사한 표 붙여넣기**(탭 · 쉼표, 열: 주문 아이디 · 택배사 이름이나 코드 · 송장 번호, `parseShipmentPaste`)로 넣는다.
    한 번에 100줄까지, **20건씩(서버 상한) 차례로** 보낸다. 요청 하나가 통째로 실패하면 거기서 멈춘다 — 그 요청 줄은 결과 모름(502 · 504 · 연결 끊김) 또는 보내지 않음(400 · 401 · 429 · 503), 뒤 줄은 보내지 않음이다.
  - **행별 결과 · 실패만 다시** — 결과는 줄마다(등록 · 이미 같은 송장 · 실패 · 결과 모름 · 보내지 않음) 서버 문구로 보이고, 요약은 일부 실패를 성공처럼 말하지 않는다.
    보낸 뒤 등록 표에는 **다시 보낼 만한 줄만** 입력값 그대로 남긴다 — 결과 모름 · 보내지 않음 · `DELIVERY_017` · `018` · `020` · `021` · `022`.
    없는 주문(`014`) · 출고할 수 없는 상태(`015`) · 출고 시각 거절(`016`) · 다른 송장으로 이미 출고(`019`)는 다시 보내도 같아 뺀다.
  - **저장 중 401 은 다시 읽지 않는다** — 다시 읽기도 401 이라 `AccessNotice` 가 로그인 화면으로 보내 입력이 사라진다. 입력 · 남은 표를 두고 `SESSION_EXPIRED_ON_SAVE` 만 보인다(앞 요청 일부가 등록됐어도 결과 표로 보인다).
    단건은 등록됐는데 상세 다시 읽기만 실패해도 "등록했습니다" 를 먼저 말한다 — 실패로 보이면 다른 송장으로 다시 보내 `DELIVERY_019` 가 난다.
  - **주문 아이디는 long 범위까지만 넣는다**(`isOrderId`) — 범위를 넘는 한 줄이 400 `DELIVERY_142` 로 같은 요청 20줄을 함께 막는다. 엑셀의 주문 아이디 열은 텍스트 서식이어야 한다(숫자 서식은 19자리 끝을 0으로 바꾼다 — 안내 문구에 둔다).
  - 429 쿨다운(`api-client.md` §3-1)은 두지 않는다 — 게이트웨이 요청 제한은 장바구니 · 주문 쓰기 버킷뿐이라 이 경로에 오지 않는다. 오면 "보내지 않음" 줄로 남아 다시 보낼 수 있다.
  - **엑셀 파일(.xlsx) 업로드는 두지 않는다** — 파일을 읽으려면 xlsx 파서 의존성을 들여야 하는데, 붙여넣기가 같은 일을 의존성 없이 한다(엑셀에서 칸을 복사해 붙인다). CSV 도 붙여넣기로 받는다.
  - 송장 조회 · 배송 상태 변경(배송 완료)은 BE #18 PR-B2 다 — 출고 뒤 어드민 상세에 송장 정보를 보이는 자리는 그때 붙인다. 고객 배송 조회는 스토어프론트 주문 상세에 붙였다(§7).

### 결제 확인 (`/payments`, #30 · BE #484)

메뉴 `주문 > 결제 확인`. payment-service `GET /api/v1/admin/payments?status=&orderId=&orderSynced=&page=&size=20`(ADMIN, 조건 AND, 결제 아이디 내림차순 `PageResponse`) — **읽기만 있다.**
PG 재조회 · 재승인 · 취소 · 환불은 하지 않는다(BE #15 잔여). BFF 는 범용 프록시가 넘긴다. 코드는 `lib/payment/`(계약 `types.ts` · 조건 `query.ts`), 화면은 `components/payment/` 다.

- **조건은 주소가 정본이다**(`parsePaymentQuery`) — 모르는 상태 · long 범위 밖 주문 아이디(`isOrderId`, 서버 `102`)는 "전체" 로 읽는다.
  바로가기로 결제 확인 중(`UNKNOWN`) · 늦은 승인 · 결제 완료 + 주문 회신 없음을 한 번에 건다.
- 취소거절 이력(`REFUND_FAILED`)과 외부 환불 확인(`EXTERNAL_REFUNDED`)은 결제 취소 원장으로 거르는 조회 조건이다. 표에는 실제 결제 상태를 표시한다. 현재 환불 실패의 조치 여부는 클레임에서 확인한다.
  외부 확인 환불 칸은 `externalRefund`의 결제사 · 결제사 밖 금액이다. `unreconciledOffPgAmount`(#879)는 결제사 밖 금액에 이미 들어 있는 몫이라 더하지 않고, 0보다 클 때만 그 아래 "그중 결제사 대조 없음"으로 보인다(칸이 없는 응답이면 표시하지 않는다).
  `UNKNOWN` 목록의 새로고침은 저장된 결제 목록 GET을 다시 보낸다.
- **표** — 생성 시각 · 결제 아이디 · 주문 아이디(주문 상세 링크) · 상태(+ 미확정 사유) · 수단 · 원금(`formatMoney`) · 주문 회신 · 승인 시작 · 완료 시각.
  원금은 결제 시도 금액이지 환불 뒤 잔액이 아니다. 미확정 사유는 DONE · FAILED 에도 과거 원인으로 남을 수 있다. 주문 회신은 수신 · 거절(코드) · 미수신이며, 미수신이 곧 복구 대상은 아니다.
- 결제키 · 멱등 키 · PG 원문 · 회원 정보는 서버가 내려 주지 않고 화면도 다루지 않는다.

### 클레임 (`/claims` · `/claims/[claimId]`, #30 · BE #574 · #687 · #696 · #17 B2c-2)

메뉴 `주문 > 클레임`. order-service `GET /api/v1/admin/claims?type=&status=&orderId=&page=&size=20`(ORDER_READ, 조건 AND, 클레임 아이디 내림차순 `PageResponse`) ·
`GET /api/v1/admin/claims/{claimId}` 와 결제 후 취소의 쓰기 셋 — 다시 시도 `POST .../retries`(ORDER_MANAGE) · 수동 환불 확정 `POST .../refund-confirmation` ·
재고 복원 없이 종결 `POST .../completion`(둘 다 SETTLEMENT_MANAGE, BE #17 A3), 반품 승인 `POST .../return-approval` · 거절 `POST .../return-rejection`(둘 다 ORDER_MANAGE, BE #17 B2c-2).
결제 후 취소는 접수 뒤 서버가 자동으로 환불을 진행한다. 지원하는 운영자 결정은 아래 취소 거절·재시도·수동 확정 계약을 따른다.
BFF 는 범용 프록시가 넘긴다. 코드는 `lib/claim/`(계약 `types.ts` · 조건 `query.ts` · 다시 시도 `retry.ts` · 확정 · 종결 `decision.ts` · 반품 승인 · 거절 `return-decision.ts`), 화면은 `components/claim/` 다.

- **조건은 주소가 정본이다**(`parseClaimQuery`) — 유형 `RETURN` · `CANCELLATION`, 상태는 BE `ClaimAdminFilter.Status` 와 같은 일곱 값(`REQUESTED` · `APPROVED` · `REFUNDED` · `COMPLETED` · `REJECTED` ·
  `REFUND_FAILED` · `RESTORATION_FAILED`)만 받는다(다른 값은 400). 그 밖의 값 · long 범위 밖 주문 아이디는 "전체" 로 읽는다.
  BE 가 상태 · 유형을 늘리면 `CLAIM_TYPES` · `CLAIM_STATUSES` 에 BE enum 이름 그대로 더한다.
- **확인이 필요한 건**(`ClaimQuickFilters`, 목록 위) — 반품 승인 대기(`type=RETURN&status=REQUESTED`) · 환불 실패 · 재고 복원 실패 바로가기(`CLAIM_PRESETS`). 지금 조건과 같으면 `aria-current`.
  결제 확인 화면에 들어갈 수 있으면(`SETTLEMENT_READ`, 역할을 모르면 둔다) 결제 확인 화면의 "결제 확인 중"(`/payments?status=UNKNOWN`)도 둔다. 환불 실패 상세에서는 같은 권한으로 해당 주문의 결제 기록에 들어갈 수 있다.
- **반품 결정**(`ClaimReturnDecision`, 반품에만) — 접수 반품은 상세의 `returnDecision` 으로 그린다. 승인은 귀책(서버 `defaultFault` 가 기본) · 재고로 되돌릴지(서버 필수라
  "되돌림 / 되돌리지 않음" 을 고르기 전엔 승인하지 않는다) · 차감액(비면 0, `parseMoneyInput` 으로 주문 통화 최소 단위 정수, 음수 · 자릿수 초과 막음)을 받고,
  칸의 중심은 "정책 환불액(고른 귀책의 `refundByFault`) − 차감액 = 환불 예정액" 내역이다. **이 뺄셈이 "클라이언트에서 금액을 계산하지 않는다" 의 유일한 예외다** —
  계약이 본문 `expectedRefundAmount` 를 그 값으로 정했고, 서버가 같은 산식으로 다시 계산해 다르면 409 `ORDER_046`, 0 이하면 `ORDER_044` 다(서버가 대조하는 확인 값, `expectedRefundOf`).
  정책 환불액 · 환불 예정액이 0 이하이거나 `approvable=false` 면 승인하지 않고 이유(`reason` name · description)를 그대로 보인다. `rejectable` 이면 거절은 따로 된다.
  승인은 인라인 확인("환불 예정액은 N입니다")에서 확인할 때의 본문을 그대로 보내고, 거절은 사유(필수 · 200자 · 줄바꿈은 띄어쓰기로 바꾼다 · 검사는 확정 · 종결과 같다)를 받는다.
  멱등 키는 없고 `expectedVersion` 으로 겹친 요청을 막는다 — 거절도 확인 단계를 열 때의 화면 버전을 저장해 보낸다. 확인 단계 동안 상세를 다시 읽어 버전 · 금액이 저장한 것과 달라지거나
  버튼이 사라지면 확인 단계를 닫는다(`confirmStillValid`). 실패 뒤 화면 전이는 `failureTransition` 이 정한다.
  오류는 운영자 문구로 바꾸고 원시 코드 · 서버 원문을 보이지 않는다(`returnFailure`). **승인은 결제사 환불까지 이어 가므로** 결과를 확신할 수 없는 실패(500 · 봉투 아님 · 코드 없는 503 · 모르는 코드 등)는
  "처리하지 못했습니다" 가 아니라 결과 모름으로 안내한다. 409 · 503 · 404 · 결과 모름은 상세를 다시 읽고,
  본문 400(`ORDER_171` · `172` · `173` · 사유 `170` · `148` · `151`)은 고칠 칸에 붙인다. **200 이어도 결제사가 환불을 거절했을 수 있어** 응답 `status` 로 결과 문구를 고르고(`approvalOutcome`)
  승인 내용(귀책 · 재고 · 차감액 · 환불액 · 승인 시각)을 읽기 전용으로 다시 그린다(처리 상황은 아래 `ClaimRecovery` 가 그린다). 거절된 반품은 거절 사유(`recovery.lastDecision`)를 보인다.
  버튼은 주문 관리 권한(`canManageOrders`)으로 거르고 STAFF 에게는 안내만 둔다.
- **목록 · 상세** — 유형 · 상태 · 사유는 서버 `name`(설명은 `title`)이다. 예상 환불액은 `formatMoney` 로 표시만 하고, `null` 은 "미산정"(0원과 다르다)이다.
  상세는 접수 항목(주문 항목 아이디 · 수량 · 사유)을 보인다. 상품 이름 · 옵션은 응답에 없고 어드민 주문 상세 응답에도 주문 항목 아이디가 없어
  화면에서 잇지 않는다(순서로 짐작하지 않는다) — 주문 링크로 주문 상세에서 확인한다.
- **처리 상황 · 다시 시도**(`ClaimRecovery`, 결제 후 취소 · 승인된 반품) — 서버 `recovery.situation` 의 name · description, 다음 자동 확인 시각, 결과 미확인 환불의 결제 취소 기한(참고용)을 보인다.
  승인된 반품도 취소와 같은 처리 상황 · 버튼 플래그 · 수습 API 를 쓴다(BE #17 B2b). 기한의 기준만 다르다 — 취소는 **접수**, 반품은 **승인 시각**(`returnApproval.approvedAt`) + 14일이고
  승인 기록이 없으면 보이지 않는다(`refundDeadlineOf`). 반품의 `REFUND_WAITING`(같은 결제의 다른 환불에 막힘)은 결제사 거절이 아니라 다시 시도가 열린 환불 단계라 기한도 보인다.
  칸은 결제 후 취소 · 승인된 반품에 그리고, 접수 · 거절 반품은 서버 플래그가 모두 false 면 그리지 않아 반품 결정 칸과 겹치지 않는다(`showsRecovery`).
  "다시 시도"는 `retryable`일 때만 두고, 확인 단계를 열 때 저장한 버전을 `expectedVersion`으로 보낸다. 응답의 상태·처리 상황으로 완료, 진행 중, 실패를 안내한다.
  한 상세에서 쓰기부터 결과 미확인·충돌 후 재조회까지 한 번에 처리한다. 버전이 바뀌면 열린 확인을 닫아 운영자가 최신 상태를 다시 확인하게 한다.
- **운영자 확정 · 종결**(`ClaimDecisions`, 처리 상황 칸 안) — 실제로 진행한 환불을 확인한 뒤 확정한다. `refund-confirmation`은 `{expectedVersion, reason, channel}`을 받는다.
  경로는 결제사 관리자 화면의 `PG` 또는 송금 등 결제사 밖의 `OFF_PG`다. 서버는 결제 원장에 기록하거나 이미 성공한 환불을 확인한 뒤 주문·클레임을 정리하고 필요한 재고 복원을 잇는다.
  경로가 `OFF_PG`일 때만 환불일(`refundedOn`)·이체 확인번호(`transferReference`)를 선택으로 받는다(#879, `RefundEvidenceFields` · `lib/claim/refund-evidence.ts`). 결제사로 대조할 수 없는 결제(가상계좌 · 외화 · 결제키 없음)용이고, 화면은 그 여부와 서버 기능이 켜졌는지 알 수 없어 `ORDER_062`의 서버 문구를 그대로 보인다.
  두 칸은 함께만 보내고 비었으면 칸을 만들지 않는다. 한 칸만 채움 · 치다 만 날짜 · 형식은 보내기 전에 막고, 미래 날짜는 서버에 맡긴다. 400은 `fieldErrors`의 칸 이름이 아니라 코드(`ORDER_180` 환불일 · `181` 확인번호)로 가른다.
  입력은 화면 상태에만 두며(저장소 · 주소 · 콘솔에 남기지 않음) `062` · `063` · 뒤에는 그대로 남고, `037` · 결과 모름 뒤에는 상세 재조회가 성공하면 남아 경로를 다시 고르면 같은 값으로 다시 확정할 수 있다(재조회까지 실패하거나 새로고침하면 사라진다). 결과 모름 문구에는 근거를 보냈을 때만 같은 값을 쓰라는 안내를 더한다.
  기록한 뒤에는 고칠 수 없어 두 칸의 Enter로는 보내지 않는다. 응답 `pgReconciled`가 false면 "결제사 대조 없이 기록했습니다", true인데 근거를 보냈으면 근거를 저장하지 않았다고 안내하고, null · 칸 없음이면 말하지 않는다. 실제 날짜 칸의 치다 만 값 · Enter는 `RefundEvidence.browser.mjs`로 확인한다.
  서버가 돌려준 경로 또는 `ALREADY_REFUNDED` 판정을 표시한다. 입력과 다른 경로나 이미 성공한 환불은 중복 환불 여부를 확인하도록 안내한다.
  종결은 `{expectedVersion, reason}`으로 요청한다. 재고 이력에서 동일 복원 기록이 있는지 먼저 확인하고, 복원하지 않고 클레임을 닫는다.
  버튼은 서버 플래그(`refundConfirmable` · `completable`)와 대표 관리자 권한을 따른다. 역할을 모르면 서버의 403을 안내한다. 이 관리자 요청의 중복 · 경합은 `expectedVersion`으로 제어한다.
  사유는 필수 · 200자 · 한 줄 입력이며, 보내기 전에 앞뒤 공백을 빼고 빈 값 · 길이 · 제어 · 서식 문자를 미리 본다(정본은 서버 `ORDER_170` · `148` · `151`, 이 셋은 확인 단계를 열어 둔 채 사유 칸에 붙인다).
  보내는 중에는 ref 로 연타를 막고 버튼은 `aria-disabled` 로 둔다(포커스 유지). 409 `ORDER_037`(버전 · 겹친 요청) · `ORDER_041`(지금 상태에서 할 수 없음) · `ORDER_169` · 404 `ORDER_032` ·
  503 `ORDER_040` · 결과 모름 · 연결 끊김은 서버 문구(결과 모름 · 연결 끊김은 고정 문구)를 두고 상세를 다시 읽는다 — `ORDER_041` 뒤 다시 읽은 상세가 `retryable` 이면 다시 시도 버튼이 보인다.
  쓰기 401 은 입력한 사유를 지키려고 로그인 화면으로 보내지 않고 확인 단계 전체 오류(`role="alert"`, 사유 칸의 `aria-invalid` 는 아님)로 둔다. 한글 조합 중 Enter 로는 보내지 않는다. 마지막 결정(`lastDecision` 사유 · 시각)은 처리 상황 표에 보인다(결정자는 내려오지 않는다).
- **결제 후 취소 거절**(#816 · BE #17 A4, `ClaimDecisions` 의 세 번째 결정 — `POST /api/v1/admin/claims/{claimId}/cancellation-rejection` `{expectedVersion, reason}`) — 결제사가 환불을 거절한 취소 접수를 대표가 거절로 닫고 주문을 취소 요청 전 상태로 되돌린다(환불 · 재고 복원 없음, 되돌릴 수 없다고 확인 단계에서 먼저 말한다).
  버튼은 `recovery.cancellationRejectable` 이고 대표일 때만 둔다(`decisionActions`, 대표가 아니면 같은 "대표 관리자만" 안내 — `decisionNeedsOwner` 도 이 플래그를 본다). 결제사 거절 환불 실패에서는 `refundConfirmable` 과 함께 true 라 두 버튼이 같이 보이고, 어느 쪽인지는 운영자가 결제사 관리 화면과 송금 내역을 확인한 뒤 고른다는 안내 한 줄이 붙는다.
  서버가 무환불을 확인했을 때만 거절을 기록한다. 결제사 조회 지원 여부와 선행 상태 확인에 따라 실제 조회 여부가 달라진다. `ORDER_052`는 이미 환불된 건, `ORDER_053`은 무환불을 확인하지 못한 건으로 결제 내역을 확인하도록 안내한다.
  `ORDER_054`, 버전 충돌, 응답 유실·결과 미확인은 상세를 다시 읽는 동안 쓰기를 잠근다. 최신 상세의 거절 상태와 취소 거절 결정 이력으로 기록 여부를 확인한다. 이전 기록은 마지막 운영자 결정을 사용한다. `ORDER_054` 뒤에는 같은 버전의 환불 실패 후보가 확인되고 대표 권한이 있을 때 같은 사유로 다시 요청할 수 있다고 안내한다. 거절 사유는 어드민 클레임 상세에 표시한다.
- **'환불 없음' 수동 확정**(#795 · BE PR #1779, `ClaimNoRefundConfirmation` · `lib/claim/no-refund.ts` — `POST /api/v1/admin/claims/{claimId}/no-refund-confirmation` `{expectedVersion, reason, evidenceSource: "PG_CONSOLE", irreversibleAcknowledged: true}`) — 취소 거절이 409 `ORDER_078`(결제사 조회로 확인할 수 없는 결제, 서버 플래그가 켜졌을 때만 — 꺼져 있으면 기존 `ORDER_053`)이면 서버 안내를 두고 결정 칸 안에 폼을 연다.
  미리보기 플래그는 없어 폼은 이 화면에서 `078` 을 받았거나 결과를 모르는 채 보낸 메모가 남았을 때, 대표(역할 모르면 403 에 맡김)이고 `cancellationRejectable` 인 결제 후 취소에만 그린다(`showsNoRefundConfirmation`).
  메모(필수 · 200자 · 한 줄 입력, 개인정보 · 계좌번호 · 결제키 금지 안내) · 확인 출처(결제사 관리자 화면 고정) · 되돌릴 수 없음과 확정 뒤 결제사 화면에서 환불하지 않음 확인(필수) → 한 번 더 확인 → POST, 버전은 확인 단계를 연 때의 상세 버전이다.
  **메모는 다듬지 않고 보낸다**(결제 쪽이 재요청을 처음 메모와 글자 단위로 대조) — 미리 보기 검사도 원문 길이 · 금지 문자로 한다. `ORDER_080`(폼 오류) · `037` · 500 · 결과 모름(결정 칸 문구 + 상세 다시 읽기) 뒤에는 보낸 메모를 이 탭 sessionStorage `cf.claim.no-refund-memo.<claimId>` 에 남겨(못 쓰면 메모리) 새로고침 · 다시 읽기 뒤에도 다시 채우고 같은 메모로 다시 보내라고 안내한다.
  남은 메모는 덮지 않고(처음 결과를 모른 메모가 남는다), 칸이 남은 메모와 다르면 이유와 "보낸 메모로 되돌리기"를 보이고 확인 단계를 열지도 보내지도 않는다. 성공, `052`, 다시 읽은 상세 · 처음 연 상세에 취소 거절이 기록돼 있으면 지운다. 키에 관리자 아이디는 넣지 않는다(같은 탭을 다른 대표가 이어 쓰면 서버가 `079` 로 막는다).
  `ORDER_079`(서버 문구 그대로) · `081`(기능 꺼짐) · `178` · 쓰기 401 은 폼 오류, 메모 `170` · `148` · `151` 은 메모 칸, `179` 는 확인 칸, 403 은 `AccessNotice`, `052` 는 기존 이미 환불 안내 후 남은 메모를 지우고 폼을 닫는다. 그 밖의 4xx(`041` · `169` · `166` · `032`)는 서버 문구를 두고 다시 읽는다.
- **주문 정리**(#695 · BE PR-3 · 반품 PR-4, `ClaimOrderSettlement`, 처리 상황 칸 아래 — `GET` · `POST /api/v1/admin/claims/{claimId}/order-settlement`) — 환불은 기록됐는데 주문 상태가 맞지 않아 멈춘 취소 · 승인된 반품(`recovery.situation` `ORDER_STATUS_MISMATCH`)을 대표가 정리한다.
  문구는 `claim.type`(취소 · 반품, 모르면 "클레임")에 맞추고(`orderSettlementSubject`), 재고 복원 여부는 정리 방법으로 짐작하지 않고 미리보기 `restoresStock` 만 따른다(반품은 승인 때 고른 `restock`).
  칸은 그 상황에서만 그리고 대표가 아니면 "대표 관리자만" 안내만 둔다(`orderSettlementPanel`). 미리보기는 돈 대조 금액을 보이는 정산 조회라 **버튼으로 열 때만** 부른다.
  정리 방법 · 지금 주문 상태 → 정리 뒤 상태 · 재고 복원 여부 · 돈 대조 금액(`null` 은 "미산정", 정산된 반품이 있으면 "반품 차감" 행 — 일부 반품이라 있어야 할 환불 합이 `null` 이고 `matched` 면 "미산정" 대신 상한만 대조했다고 보인다, `orderSettlementPartialReturnCap`) · 안내 · 막힌 이유를 보이고, 막힌 이유는 `blocker` 로만 판단한다(`matched` 로 판단하지 않는다 — `blocker` 가 있으면 실행 버튼이 없다).
  사유(결정과 같은 검증) → 한 번 더 확인("결제사에 환불을 요청하지 않습니다" · 재고 복원 여부) → POST 이고, 본문은 미리보기의 `version` · `orderStatus.code` · `action.code` 를 그대로 싣는다(`orderSettlementBody`). 멱등 키는 없다.
  상세의 `recovery.version` 이 미리보기와 달라지면 실행 버튼을 거두고 다시 불러오라고 안내한다 — 그때의 다시 불러오기는 어느 쪽이 새로운지 모르니 상세 → 미리보기 순서로 잠금을 쥔 채 읽는다.
  돈 대조가 false 여도 막힌 이유가 없으면 실행할 수 있고, 그때는 결제 관리 화면에서 금액을 확인하라는 보조 문구를 붙인다. 실패 분류는 `orderSettlementFailure` — 사유 `170` · `148` · `151` 은 칸 아래, 쓰기 401 은 확인 단계 오류(입력 유지), 403 은 `AccessNotice`,
  `074` · `075` · 503 `040` · `077` 은 서버 문구를 두고 미리보기만 다시 읽어 실제 막힌 이유를 보인다(실행 버튼은 새 미리보기를 따른다), `037` · `041` · `076` · 본문 400 · `032` 와 결과 모름은 상세를 다시 읽고 아직 정리 대상이면 미리보기도 다시 읽는다(잠금 유지).
  결과를 모를 때는 다시 읽은 상세의 `decisionHistory` 에서 `ORDER_SETTLEMENT` 가 보내기 전보다 늘었으면 "이미 기록됐습니다" 로 알린다.
- **주문 ↔ 클레임** — 클레임 목록 · 상세의 주문 아이디는 주문 상세 링크다. 주문 상세는 아래에 이 주문의 클레임(`?orderId=`)을 클레임 상세 링크로 보인다(`OrderClaims`).
  이 칸이 실패해도 주문 상세는 그대로 두고 이 칸만 안내한다.

### 상담 인박스 (`/support/conversations`, #473 · BE #470 · #471)

- 알림 센터의 `CS_HANDOFF` 토스트와 알림 목록 링크는 수락 대기 목록 첫 페이지로 연결한다. 새 알림으로 들어오면 서버 목록을 다시 읽는다.
- **실시간 전송은 폴링이다** — 어드민 전용 WebSocket · SSE 상담 채널은 BE 에 없다(고객 WebSocket 은 고객 전용). 새 이관은 알림 스트림(§ 알림 센터)으로, 상담 상세 · 메시지는 아래 주기 조회로 받는다.
- **새 이관 알림 → 목록 다시 읽기** — 알림 센터 컨트롤러가 스트림으로 처음 본 알림(끊긴 사이 따라잡은 알림 포함, 첫 읽기 제외)을 `onReceive` 로 넘기고,
  `NotificationCenter` 가 그중 `CS_HANDOFF` 가 있으면 같은 창 이벤트 `CONVERSATION_HANDOFF_RECEIVED`(`lib/support/handoff-events.ts`)를 한 번 보낸다(링크 `/admin/support/conversations/{id}` 에서 읽은 상담 아이디를 싣는다).
  알림을 눌러 같은 목록을 다시 여는 `CONVERSATION_HANDOFF_REOPENED`(바로 다시 읽기)와는 따로 둔다.
  - 목록은 **수락 대기**일 때만 듣고, 첫 알림부터 1초(`HANDOFF_REFRESH_DELAY_MS`) 동안 온 알림을 묶어 한 번만 같은 조건으로 다시 읽는다. 화면 URL(페이지 · 대기 시간 기준 시각)은 바꾸지 않는다 — 기준 시각 갱신은 새로고침 버튼의 몫이다.
    다시 읽는 동안 이전 행을 그대로 두고, 실패해도 이전 행을 지우지 않는다(권한 실패는 안내로 바꾼다). 다시 읽어 초점이 있던 행이 사라지면 목록 제목(`h1`)으로 초점을 옮긴다.
  - **대기 시간 필터가 걸린 목록은 다시 읽지 않는다** — 기준 시각(`waitAsOf`)이 고정이라 다시 읽어도 새 이관이 나타나지 않는다. 대신 늘 두는 `role="status"` 영역에
    "새 이관 상담이 있습니다. 새로고침하면 지금 시각 기준으로 다시 조회합니다."를 넣는다. 새로고침(새 기준 시각 · 첫 페이지)이나 다른 조건으로 옮기면 사라진다.
  - 상세는 같은 상담 아이디가 실려 있으면 아래 상세 재조회를 바로 한 번 요청한다.
- 목록은 기존 서버 상태·담당자 필터, 정렬과 페이징을 사용한다. 대기 행에는 이관 요청 시각과 화면에서 갱신하는 대기 경과를 표시한다. 대기 시간 조건은 서버가 전체 건수와 페이지에 적용한다.
- 대기 시간 선택은 첫 페이지에서 시작한다. 화면 URL의 기준 시각을 페이지 이동과 빈 페이지에서 첫 페이지로 돌아갈 때 재사용한다. 대기 시간을 선택하거나 새로고침하면 기준 시각을 갱신한다. 진행 목록으로 이동하면 대기 시간은 버리고, 이관 알림을 열면 기본 조회 조건을 사용한다.
- **분류 · 긴급도** (#223) — `category` · `urgency` 선택은 수락 대기 · 상담 진행 모두에 있고 다른 필터와 AND 로 걸린다. 화면 URL 이 정본이며 바꾸면 첫 페이지로 간다. 상태 · 담당 전환, 페이지 이동, 새로고침, 상세에서 돌아가기에 유지하고, 모르는 값은 API 로 보내지 않고 전체로 둔다.
  행 · 상담 정보 · 직전 상담은 서버 `name` 을 글자로 보인다(색으로만 구분하지 않는다). null 이거나 키가 없으면(분류 기록 전 대화 · 이전 BE) 행은 `—`, 상담 정보는 "기록 없음", 직전 상담은 항목을 두지 않는다.
- 상담 상세는 권한이 있는 운영자가 마지막 메시지 페이지에 도달하면 기존 관리자 메시지 GET을 10초마다 호출한다. 숨긴 탭과 오프라인에서는 예약한 조회를 멈추고, 탭이 보이거나 연결이 돌아오면 마지막 커서부터 이어 읽는다.
- 조회 응답의 `nextCursor`로만 커서를 전진시킨다. 빠진 페이지는 1초 간격으로 따라잡고 메시지는 순번으로 중복을 제거한다. 답장 POST 결과의 순번은 조회 커서에 반영하지 않는다.
- 상세·메시지 조회와 화면의 수락 요청에 담긴 운영자 ID는 BFF에서 현재 어드민 쿠키와 대조하고 중계 전에 소비한다. 상세·메시지 응답에는 `Cache-Control: private, no-store`를 적용한다. 서비스는 조회에 `CS_READ`, 수락에 `CS_MANAGE`를 검사한다.
- 세션 만료·권한 상실 또는 상담 부재 응답이면 상세와 대화 이력을 지운다. BFF에서 현재 계정을 확인할 수 없거나 화면 계정과 다르면 이전 계정의 답장 양식도 제거한다. 메시지 조회가 429이면 `Retry-After`(기본 3초, 1초~1시간) 동안 다시 읽기 버튼을 막고, 운영자가 직접 조회를 재개할 때까지 자동 조회를 멈춘다.
- **상세 자동 갱신** — 다른 운영자의 수락 · 종료, 고객의 이관 취소를 반영하려고 상세(상태 · 담당자 · 이관 사유 · 요청 시각 · 이력)를 화면 뒤에서 다시 읽는다(`ConversationDetailScreen`).
  - 상세를 보이는 동안 30초(`DETAIL_REFRESH_INTERVAL`)마다, 그리고 메시지 조회가 마지막 페이지를 따라가다 새 메시지를 받아 끝까지 읽었을 때(`onNewMessages`, 첫 읽기 제외) · 같은 상담의 이관 알림이 왔을 때 바로 읽는다.
  - 새 메시지가 모두 이 화면에서 보낸 답장(`sentReplies` 순번)이면 알리지 않는다 — 답장 뒤에는 화면이 이미 상세를 한 번 다시 읽는다.
  - **해결 · 종료된 상담은 다시 읽지 않는다**(`isConversationEnded`, 재개 전이 없음).
  - 메시지 폴링과 같이 탭이 보이고 온라인일 때만 읽는다. 숨김 · 오프라인이 되면 진행 중인 조회를 취소하고 그 사이 밀린 요청도 버리며, 돌아오면 한 번만 읽는다.
  - 한 번에 하나만 읽는다. 읽는 중 들어온 요청은 끝난 뒤 한 번만 더 읽는다. 429 는 `Retry-After`(기본 3초, 1초~1시간)가 지날 때까지 어떤 요청도 미루고, 요청이 없으면 다음 조회는 30초와 그 값 중 늦은 때다.
    이 기한은 쓰기 뒤 재조회로 자동 갱신이 다시 시작돼도 지킨다(쓰기 뒤 재조회 자체는 사용자 동작이라 바로 읽는다). 메시지 조회의 429 일시 중지와는 따로 센다.
  - 일시 실패(5xx · 네트워크)는 화면을 지우지 않고 다음 주기에 조용히 다시 읽는다. 401 · 403 · 404 · 계정 전환은 메시지 조회와 같이 상세와 이력을 지우고 멈춘다.
  - 쓰기(수락 · 답장 · 해결 · 종료)가 진행 중이면 읽지 않고, 그 전에 나간 조회 결과는 버린다(수락 응답을 옛 대기 상태로 덮지 않게). 쓰기 뒤에는 기존처럼 그 쓰기가 상세를 다시 읽는다.
  - **변경 안내** — 늘 두는 빈 `role="status"` 영역(비면 `sr-only`)에, 상태 · 담당자 · 이관 요청 시각이 바뀌었을 때만 바뀐 항목과 새 값을 넣는다
    (예: "다른 곳에서 상담이 바뀌어 최신 정보로 갱신했습니다: 상태 상담원 응대 중, 담당자 다른 운영자 담당."). 초점은 옮기지 않는다. 바뀐 것이 없는 재조회 · 쓰기 시작 · 화면 지움에서는 비운다.
    직전과 같은 문구가 다시 나오면 비웠다가 0.1초(`CHANGE_NOTICE_REFILL_MS`) 뒤 다시 채워 스크린리더가 다시 읽게 한다. 수락 · 답장 · 해결 · 종료 버튼은 409 뒤 다시 읽을 때와 같이 새 상세로 정한다
    (다른 운영자가 수락했거나 고객이 취소했으면 "내가 수락하기"가 사라진다). 사라진 버튼에 초점이 있었으면 제목으로 옮긴다.
- **고객 마지막 문의** — 이관 요청이 있는 상담의 개요에 상담원 첫 메시지 전의 마지막 고객(CUSTOMER) 메시지를 공백을 한 칸으로 줄여 80글자까지 보인다(넘으면 "…", 전체는 대화 이력).
  글자는 `Intl.Segmenter` 문자소 단위(결합 이모지 · 국기를 자르지 않는다)이고, 없으면 코드 포인트 단위다.
  어드민 메시지 응답에 시각이 없어(`id` · `seq` · `authorType` · `content`) 이관 요청 시각과 직접 비교하지 못한다. 상담원 메시지는 수락 뒤에만 생기고 수락된 상담은 대기 · AI 로 돌아가지 않으므로(BE 전이 표) 상담원 첫 메시지를 경계로 삼는다 —
  대기 중 고객이 더 보낸 메시지도 문의로 본다. 정확히 이관 시점으로 자르려면 BE 가 메시지 시각이나 이관 시점 순번을 줘야 한다.
  - 계산은 메시지 조회가 읽은 페이지마다 순번 순으로 이어서 한다(`advanceCustomerInquiry` · `customerInquirySummary`, `lib/support/conversations.ts`). 상담원 메시지가 아직 없고 끝 페이지까지 한 번도 읽지 못했으면 "아래 대화 이력에서 확인해 주세요."를,
    메시지를 아직 못 읽었거나 고객 메시지가 없거나 이관 요청이 없으면 행을 숨긴다. 끝까지 한 번 읽은 뒤의 따라잡기(다음 페이지 남음) 중에는 아는 마지막 값을 그대로 보이고 따라잡으면 바꾼다(문구 깜빡임 방지). 본문은 대화 이력과 같은 `CS_READ` 범위이고 로그 · 토스트 · URL 에 넣지 않는다.
  - 고객 자유 입력 사유 · AI 요약은 BE 데이터가 없어 두지 않는다.
- **이관 세부 사유** (BE #1783) — AI 판단 이관은 `events[].reasonDetail.name` 을 사유 뒤 괄호로 붙인다(예: "AI 판단 (민감 정보)"). 코드 목록은 화면에 두지 않고 서버 이름을 쓴다.
  개요에는 요청 주체와 같은 이력(마지막 이관 요청이고 요청 시각 · 사유가 요약과 같다)의 것만 붙이고, 처리 이력에는 줄마다 붙인다. null 이거나 키가 없으면(이전 BE) 사유만 보인다.
- **직전 상담** (BE #1783) — 상세 `previousConversation` 이 있으면 "같은 고객의 직전 상담"에 상태 · 이관 사유 · 이관 요청 시각 · 메시지 수와 상세 링크를 보인다. 회원 아이디는 보이지 않는다. null 이거나 키가 없으면 영역을 두지 않는다.
  링크는 지금 인박스 조건을 이어(`siblingConversationHref`) 옮긴 뒤에도 "상담 인박스"가 같은 목록으로 돌아간다. 페이지가 상담 아이디를 `key` 로 써서 이력 · 초안 · 폴링을 새로 시작한다.
  비회원은 같은 비회원 세션 안에서만 이어진다 — 세션이 새로 발급됐거나 로그인 전후로 나뉜 상담은 나오지 않으므로, 영역이 없다고 첫 문의는 아니다.
- 세부 사유 · 직전 상담만 달라진 재조회는 화면에는 반영하고 변경 안내는 내지 않는다.
- **본문 삭제 보류** (#223 · BE #470) — 페이지가 `retentionHold` 를 켤 때만 상담 정보와 대화 이력 사이에 보류 상태 · 걸기 · 풀기 · 이력을 둔다. 상담이 열려 있든 끝났든 걸 수 있다.
  코드는 `lib/support/retention-hold.ts`(경로 · 파서 · 실패 분류)와 `components/support/ConversationRetentionHold.tsx` 다.
  - `GET …/{id}/retention-holds` 를 상세 · 메시지와 따로 읽고 **자동 폴링은 두지 않는다**("보류 상태 새로고침"). 화면 계정 헤더를 싣고 BFF 가 쿠키 계정과 대조하며 응답은 `private, no-store` 다.
    401 · 계정 전환과 404 `SUPPORT_010` 은 상세의 처리로 넘긴다. 그 밖의 실패(403 · 429 · 5xx · 모양 다름)는 **이 영역 안에서만** 알리고 이전 상태와 버튼을 모두 거둔다 — 모르는 상태가 "보류 없음"으로 보이지 않게.
    BE 가 보류 테이블 DDL 을 적용하기 전에는 모두 500 이라 이 안내만 보이고 상담 · 답장은 그대로 쓴다.
  - 파서는 `activeHold` 와 이력이 어긋나면 거절한다. 사유는 서버 `name` · `description` 을 보이고 모르는 코드도 받는다. 사람은 "나" 또는 회원 아이디로만 보인다. `contentErased` 면 지운 본문은 되돌릴 수 없다고 늘 알린다.
  - 걸기 · 풀기는 `CS_MANAGE` 이고 고정 사유만 고른다(자유 입력 없음). 풀기는 화면이 보인 `holdId` 로 보낸다. 응답에 보낸 결과가 있을 때만 성공으로 보고, 201 · 200 을 가르지 않는 문구("보류가 걸려 있습니다.")를 쓴다.
    쓰기는 읽기가 끝난 뒤에만 열리고 보내는 동안 새로고침을 막아, 옛 조회가 결과를 덮지 않는다.
    결과 안내로 초점을 옮기는 것은 초점이 이 영역 안이거나 아무 데도 없을 때뿐이다 — 보내는 동안 쓰기 시작한 답장의 초점을 빼앗지 않는다. 보내는 동안에는 `disabled` 대신 `aria-disabled` 로 막아 초점을 남긴다.
  - 409 `SUPPORT_032`(다른 사유로 이미 걸림 · 풀림) · `SUPPORT_013`(낙관 충돌) · 404 `SUPPORT_033`(이 상담의 보류가 아님)은 폼을 닫고 다시 읽는다. 409 `SUPPORT_012`(겹친 처리)는 저장되지 않았으니 폼과 고른 사유를 둔다.
    400 `SUPPORT_135` · `136` 은 사유 칸 오류, 403 은 화면의 쓰기 권한을 함께 거두고, 429 는 `Retry-After` 동안 전송을 막는다. 결과를 모르는 실패(5xx · 연결 끊김 · 모양 다름)는 다시 보내지 않고 다시 읽는다.

#### AI 답변 피드백 · 품질 (#472 · #473, BE 계약 `backend/docs/support-conversation-guide.md` "운영자 피드백 어드민 API")

코드는 `lib/support/ai-feedback.ts`(경로 · 파서 · 끼우기 · 실패 분류), `components/support/AiAnswerFeedback.tsx`(읽기 훅 · 답변 한 건 · 등록 폼), `components/support/SupportQualityScreen.tsx` 다.
플래그 `support.ai-feedback.enabled` 가 꺼지면 경로가 404 다 — 화면은 오류가 아니라 **기능 꺼짐**으로 보고 영역을 숨기거나 짧은 안내만 둔다.

- **상담 상세 대화 이력** — 페이지가 `aiAnswers={{ canFeedback }}` 를 넘길 때만 `GET …/{id}/ai-answers` 를 읽는다(기존 메시지 GET 은 고객 · 상담원만 준다).
  답변은 `sourceCustomerMessageId` 의 고객 메시지 바로 뒤에 순번 순으로 끼우고, 원천 메시지가 아직 보이지 않는 답변은 원천을 읽을 때 나타난다(`interleaveAiAnswers`).
  끼울 메시지가 생긴 뒤 처음 읽고, 새 메시지가 보이거나 운영자가 "새 메시지 확인"을 누르면 마지막 `nextCursor` 부터 이어 읽는다(한 번에 10페이지까지, 남으면 "AI 답변 더 불러오기").
  상세 · 메시지 조회처럼 화면 계정 헤더를 싣고 BFF 가 쿠키 계정과 대조하며 응답은 `private, no-store` 다. 401 · 403 은 상세와 같이 이력을 지운다. 404 `SUPPORT_010`(대화 없음)은 상세의 상담 없음 처리로 넘기고, 그 밖의 404 면 이 상담에서는 더 읽지 않고 기존 이력만 보인다. 그 밖의 실패는 이력을 가리지 않고 "AI 답변 다시 불러오기"만 둔다.
- **등록** — `POST …/messages/{messageId}/feedback` `{reason, memo?}`(`CS_MANAGE`). 사유(잘못된 안내 · 근거 없음 · 정책 위반) + 메모(선택, 500자 카운터, 자르지 않고 초과 안내, 앞뒤 공백만이면 보내지 않음).
  메모는 **원문 기준 500자**로 막는다 — BE 는 마스킹 · 앞뒤 공백 제거 뒤 500자를 보므로(원문은 1000자까지) FE 기준이 더 엄격하지만, 가린 결과 길이를 화면이 미리 알 수 없어 원문 기준이 더 안전하다(정책).
  입력 안내에 "고객 이름 · 주소 · 주문번호를 적지 마세요(자동으로 가려지지 않습니다)"를 둔다. 버튼마다 `aria-label` "AI 답변(작성 시각) 피드백"으로 답변을 가린다. 화면 계정 헤더가 필수이고 다르면 BFF 가 401 `BFF_SUPPORT_SESSION_CHANGED` 로 막는다.
  버튼은 STAFF 에게 두지 않는다(역할을 모르면 두고 서버 403 에 맡긴다). 내 피드백(`myFeedback`)이 있으면 사유 · 메모 · 시각만 보이고 버튼을 두지 않는다.
  201 · 200(`created:false`, 같은 내용)은 응답으로 내 피드백을 바꾼다. 409 `SUPPORT_031` 은 "이미 다른 내용으로 남긴 피드백이 있습니다" + 처음부터 다시 읽어 내 피드백을 맞춘다.
  404 `SUPPORT_030` 은 그 대화의 AI 답변이 아님, 그 밖의 404 는 기능 꺼짐(영역을 숨기고 안내 한 줄). 400 `SUPPORT_125` · `126` 은 사유 · 메모 칸 오류, 403 은 모든 답변의 버튼을 숨기고 권한 안내, 401 은 입력을 둔 채 `SESSION_EXPIRED_ON_SAVE`.
  결과를 모르는 실패(연결 끊김 · 5xx · 모양 다름)는 자동으로 다시 보내지 않고 AI 답변을 처음부터 다시 읽어 확인하게 한다 — 같은 내용 재등록은 서버가 200 으로 돌려줘 다시 눌러도 안전하다.
- **품질 화면** (`/support/conversations/quality`, 인박스 · 일별 지표 머리의 "AI 답변 품질" 링크) — 일별 지표와 기간 규칙(31일)이 달라 따로 둔다. 서울 날짜 `from` 포함 · `to` 제외 1~92일, 기본은 오늘을 포함한 최근 7일.
  `feedback/summary` 는 사유별 **피드백 받은 답변 수**(`flaggedMessageCount`, 대표값)와 운영자 표시 수(`feedbackCount`, 보조)를 순서 · 0 행 그대로 보이고, 전체 행은 서로 다른 메시지 수라 사유 합보다 작을 수 있다.
  `message-feedbacks` 개선 목록은 사유 · 메모 · AI 답변 본문(null 이면 "더 읽을 수 없습니다") · 상담 링크 · 시각이고, 불투명 `nextCursor` 를 그대로 돌려보내 "더 보기"로 잇는다.
  두 조회는 따로 실패를 보이고(`SUPPORT_127` 기간 · `129` 커서 · `504` 일시 장애), 401 · 403 은 `AccessNotice`, 404 는 기능 꺼짐 안내다. 메모 · 본문이 담겨 BFF 가 `private, no-store` 를 붙인다(`isSupportQualityRead`).
- **일별 지표 표** — `days[]` 의 `aiResponse` · `recontact` · `automaticResolution` 을 전용 파서로 읽는다(`parseAiResponse` · `parseRecontact` · `parseAutomaticResolution`). 모두 스냅숏과 무관해 `asOf === null` 인 날에도 붙인다.
  계약 위반(null · 잘못된 모양)은 응답 전체를 버리지 않고 그 칸만 "조회 불가"(AI) · "확인 불가"(재문의 · 자동 해결)로 격리한다. 칸이 아예 없으면(해당 BE 배포 전) "미제공"이다. 비율은 % 소수 1~2자리이고 null 은 0% 가 아니라 "미산출"이다.
  AI 응답 실패율은 `DAY_OPEN` "당일 집계 전" · `UNAVAILABLE` "조회 불가" · `NO_ELIGIBLE_CALLS` "미산출" · `OBSERVED` 비율에 "실패 n / 대상 m", `provisional` 이면 "잠정 (대기 n건)"을 덧붙인다.
  재문의율 열은 "재문의율"이고 값 아래에 `observationDays` 가 7 이상이면 "회원 기준", 7 미만이면 "비회원 일부 포함"을 붙인다 — 관측 창을 덮지 못한 비회원 종료(`excludedGuestTerminalCount`, 없거나 null 이어도 받는다)가 분모에서 빠진다. `DISABLED` "미산출" · `OBSERVING` "관측 중(N일)" · `NO_ELIGIBLE_TERMINALS` "미산출" · `OBSERVED` 비율이다.
  기존 `recontactRate` 는 0~1 이면 받고, `OBSERVED` 일 때 `rate` 와 같아야 한다. 범위를 벗어나거나 다르면 응답 전체가 아니라 재문의 칸만 확인 불가다.
  자동 해결률(BE #1783)은 `DISABLED` "미산출 · 관측 꺼짐" · `BEFORE_EVIDENCE` "미산출 · 고객 확인 기록 전" · `OBSERVING` "관측 중(N일)" · `NO_ELIGIBLE_TERMINALS` "미산출 · 종료 없음" · `OBSERVED` 비율에 "고객 확인 n / 종료 m"이다.
  고객이 확인 버튼을 누르지 않으면 분자에 들지 않으므로 고객이 확인한 하한이라고 표 위에 안내한다. `automaticResolutionRate` 와의 관계와 격리는 재문의율과 같다. `unconfirmedClosureCount` · `abandonedCount` 는 계속 null 이어야 한다.
  **배포 순서** — 이 파서가 든 어드민을 먼저 배포한 뒤 BE 근거 시작일(`support.metrics.automatic-resolution.evidence-from`)을 켠다. 이전 어드민은 `automaticResolutionRate` 가 null 이 아니면 지표 응답 전체를 거절한다.

### 상담 지식 (`/support/knowledge` · `/new` · `/[documentId]` · `/[documentId]/edit`, #473 · BE #469)

메뉴 `CS > 지식 관리`. support-service `/api/v1/admin/support/knowledge`(ADMIN, 계약 정본 `backend/docs/support-knowledge-guide.md` "관리자 계약") — BFF 는 범용 프록시가 넘긴다.
코드는 `lib/knowledge/`(계약 `types.ts` · 조건 `query.ts` · 폼 `form.ts` · 상태별 작업 `actions.ts` · 실패 처리 `errors.ts`), 화면은 `components/knowledge/` 다.
계약 타입은 다른 어드민 화면처럼 앱 `lib/` 에 둔다(`packages/api-client` 는 봉투 · 오류 · 금액처럼 두 앱이 함께 쓰는 것만 둔다).

- **목록** — 유형(`FAQ` · `POLICY` · `TEMPLATE`) · 언어(`KO` · `EN`) 조건, 문서 아이디 내림차순 20개 페이지. 조건은 주소가 정본이다(`parseKnowledgeQuery`, 모르는 값은 "전체").
  줄은 최신 리비전 요약이고, 최신이 게시본이 아니면 "N번 게시 중" 으로 지금 쓰이는 게시본을 따로 알린다.
- **상태 전이** — 초안(DRAFT) → 승인(APPROVED) → 게시(PUBLISHED), 보관(ARCHIVED). 상세는 **최신 리비전만** 주고(지난 리비전 목록 API 는 없다) 버튼도 최신 리비전에만 건다(`knowledgeActions`).
  초안은 고치기(`PUT`, 전체 교체) · 승인 · 보관, 승인 · 게시 · 보관 리비전은 "새 초안 만들기"(`POST /revisions`, 최신 내용 복사 — 기존 게시본은 새 초안을 게시할 때까지 그대로).
  게시는 승인본에만, 유효기간(`validFrom <= 지금 < validTo`) 안일 때만 버튼을 둔다(밖이면 이유 문구). 게시 · 보관은 한 번 더 확인하고, 게시 확인은 지금 게시본이 보관된다고 알린다.
  게시 중인 리비전 보관은 "게시 해제(보관)" 이다. 승인자 아이디 원문은 보이지 않는다(#305).
- **버전 · 경합** — 상세 · 응답의 `documentVersion` · `revisionVersion` 을 그대로 싣는다(고치기 · 승인은 리비전 버전, 새 초안은 문서 버전, 게시 · 보관은 둘 다, 보관은 query).
  409 `SUPPORT_004`(버전) · `SUPPORT_003`(상태 · 기간) · 결과 모름(502 · 504)은 **자동으로 다시 보내지 않고** 최신 상세를 다시 읽어 안내한다(`writeFailure`).
  고치기 화면은 다시 읽어도 입력을 지키고 기준 상세(버전 · 모드)만 바꾼다 — 새 초안이 실제로는 만들어졌으면 다시 눌러도 그 초안을 고치게 되어 초안이 두 번 생기지 않는다.
  생성 `POST` 는 멱등이 아니고 문서 아이디도 모르므로 결과 모름이면 "목록에서 먼저 확인" 안내만 한다. 요청 중에는 버튼 · 폼을 막고 `ref` 로 두 번째 클릭을 버린다.
- **입력** — 제목(앞뒤 공백 뺀 200자) · 본문(8,000자, 그대로 보냄) · 카테고리 · 유효 시작(필수) · 종료(선택, 시작보다 뒤). 기간은 datetime-local(이 컴퓨터 시간대) → UTC ISO(`localInputToIso`).
  필드 오류는 코드(`SUPPORT_104~108`)로 칸을 찾고 요약 문구를 둔다. 제목 · 본문은 plain text 라 React 텍스트로만 보인다(본문은 `whitespace-pre-wrap`).
- **영문(en)** — 같은 문서의 번역이 아니라 언어가 `EN` 인 별도 문서다. 언어 · 유형은 만든 뒤 바꿀 수 없다. 언어 대체(영어 → 한국어)는 BE 후속이다.
- **후속 범위** — 지난 리비전 목록 · 비교, 최신이 초안일 때 이전 게시본만 해제(그 리비전 버전을 상세가 주지 않는다), 상담 품질 지표는 상담 인박스 "AI 답변 피드백 · 품질" 절(#472).

### 약관 · 개인정보처리방침 (`/store/legal-documents`, #570 · BE #569)

메뉴 `쇼핑몰 설정 > 약관 · 개인정보처리방침`. operations-service `/api/v1/admin/store/legal-documents`(ADMIN, 계약 정본 `backend/docs/store-legal-guide.md`) — BFF 는 범용 프록시가 넘긴다.
코드는 `lib/legal/`(계약 `types.ts` · 주소 `query.ts` · 입력 · 상태 판정 `form.ts` · 실패 처리 `errors.ts`), 화면은 `components/legal/` 다.

- **문서 하나 = 유형(`TERMS` · `PRIVACY`) × 언어(`ko` · `en`)** — 주소 `?type=&locale=` 가 정본이다(모르는 값은 이용약관 · 국문). 위 네 칸에 각 조합의 공개 상태(목록 API)를 보이고,
  저장하지 않은 입력이 있으면 다른 문서로 옮기기 전에 묻는다(창 닫기는 `beforeunload`). 문서를 바꾸면 화면 상태를 버리고 새로 읽는다.
- **초안 저장 ≠ 공개** — 초안 저장(`PUT /draft`, 제목 · 본문 전체)은 새 불변 리비전을 더할 뿐 공개 페이지를 바꾸지 않는다. 버튼 문구("초안 저장 (공개 안 됨)") · 상태 줄(`publicStateText`)로 이를 알린다.
  처음 문서는 `expectedVersion: null`, 이후에는 상세의 `document.version` 이다. 입력이 최신 리비전과 같으면 저장 버튼을 막는다.
- **게시** — 저장한 **최신 리비전만** 게시할 수 있다(`publishBlocker`): 저장 안 한 입력 · `{{...}}` 빈칸이 남으면 이유를 보이고 버튼을 두지 않는다. 최신이 이미 공개 중이면 버튼이 없다.
  "게시하기…" → 최종 제목 · 본문(텍스트 미리보기) · 공개 언어 · 공개 주소를 다시 보이고, 검토 확인 체크 뒤에만 `{ expectedVersion, revisionNumber, reviewConfirmed: true }` 를 보낸다.
  지난 번호를 직접 다시 게시할 수 없다 — 이력에서 "편집기로 불러오기" → 새 초안 저장 → 게시.
- **시작 템플릿** — `GET /legal-document-templates/{type}?locale=` 의 제목 · 본문을 편집기에 넣는다. 입력이 있으면 덮기 전에 묻는다(이전 리비전 불러오기도 같다).
  안내(`guidance`) · 확인 항목(`checklist`)을 옆에 두고 "법률 검토를 마친 완성 문서가 아님" 을 함께 보인다. 빈칸(`{{...}}`)은 `PlaceholderNotice` 로 목록을 보이고 미리보기에서 표시한다 — 빈칸이 있어도 초안으로는 저장되지만 게시는 거부된다(`LEGAL_DOCUMENT_022`).
- **미리보기 · 본문** — 단순 텍스트다. 편집기 · 미리보기 · 이력 모두 React 텍스트(`whitespace-pre-wrap`)로만 그리고 HTML 로 해석하지 않는다.
- **경합 · 실패**(`writeFailure`) — 409 `LEGAL_DOCUMENT_020` · 결과 모름(502 · 504)은 **자동으로 다시 보내지 않는다**(초안 저장은 멱등이 아니다 — 같은 본문도 새 리비전).
  입력은 지키고 최신 상세를 다시 읽어 기준(버전)만 바꾸고, 409 면 "내 입력 / 지금 최신본" 을 나란히 보인다(`ConflictCompare`, "최신본으로 바꾸기" 가능). 결과 모름은 이력에서 반영 여부를 확인하게 안내한다.
  400 `021` · `105`(검토 확인) · `022`(빈칸) · `102` · `103`(제목 · 본문)은 업무 문구, 401 은 입력을 지키는 `SESSION_EXPIRED_ON_SAVE` 다.
- **이력** — `GET /revisions` 10개씩, 공개 중 · 최신 · 게시 시각을 보이고 펼치면 본문이다. 관리자 아이디 원문은 보이지 않는다.
- 회원가입 · 주문 동의 증빙 갱신, 예약 게시, AI 초안(#572)은 범위 밖이다.

### 메뉴 (`/store/navigation`, #602 · BE #599)

메뉴 `쇼핑몰 설정 > 메뉴`(`SETTINGS_READ`, 저장 · 게시는 서버가 `SETTINGS_MANAGE` 로 막는다). operations-service `/api/v1/admin/store/navigation`(계약 정본 `backend/docs/store-navigation-guide.md`).
코드는 `lib/store-navigation/`(계약 `types.ts` · 트리 조작 `tree.ts` · 변환 · 검사 · 상태 `form.ts` · 실패 처리 `errors.ts`), 화면은 `components/store/StoreNavigation*` 다. 흐름 · 문구는 푸터 편집기(`StoreFooterEditor`)와 같다.

- **트리** — 응답 `items`(트리 전위 순서의 평평한 목록, `parentKey` 로 잇는다)를 편집기 트리(`MenuNode`)로 바꾸고, 저장 때 다시 전위 순서로 펴며 형제 `displayOrder` 를 화면 순서대로 0 부터 매긴다.
  편집용 `key` 는 화면이 만든다(`item-n`, 운영자에게 묻지 않는다). 상한(3단계 · 한 상위 아래 20 · 전체 60)은 옮기기 · 더하기에서 미리 막는다(`relocate` · `addNode`).
- **정렬** — 손잡이를 끌어 형제 사이 · 다른 항목의 하위로 옮긴다(dnd-kit, `projectDrop` 은 가로로 끈 칸 수로 단계를 정한다). 키보드는 손잡이에서 `Alt+↑/↓`(형제), `Alt+→`(바로 위 형제의 하위), `Alt+←`(상위 밖),
  같은 일을 상세 칸의 위치 버튼으로도 한다. 결과는 `aria-live` 로 "SHOP 아래 2번째로 옮겼습니다" 처럼 알린다. 하위로 옮기면 1차 메뉴 · 바로가기를 끄고 알린다(최상위만 켤 수 있다).
- **링크 유형** — 쇼핑몰 안 페이지(INTERNAL, 언어 접두어 없는 경로) · 카테고리(CATEGORY, 어드민 카테고리 트리에서 고르기, 못 읽으면 번호 입력) · 다른 사이트(EXTERNAL, https 형식만 검사 — 허용 사이트는 서버 배포 설정) · 링크 없는 묶음 제목(NONE).
  유형마다 입력 칸을 따로 들고 있어 유형을 바꿨다 되돌려도 입력이 남고, 저장 본문에는 지금 유형의 칸만 간다.
- **저장 · 게시 · 되돌리기** — 초안 저장 ≠ 공개. 되돌리기는 "저장하지 않은 변경 버리기"(마지막 저장본으로)다 — 리비전 이력 API 가 없어 게시본으로 되돌리기는 없다.
  초안 저장(PUT)의 409 · 결과 모름은 자동으로 다시 보내지 않고 입력을 지킨 채 최신 상세만 다시 읽는다("최신 내용 불러오기").
  게시의 409 · 결과 모름은 다시 읽어(`publishOutcome`) `publishedRevision` 이 요청 번호와 같으면 성공, 아니면 **화면을 다시 읽은 저장본으로 바꾸고**
  "다른 관리자가 새 초안을 저장해 최신 N번을 불러왔습니다" 를 보인다 — 게시는 저장한 초안만 하므로 지킬 입력이 없고, 남기면 "저장하지 않은 변경" 으로 잘못 보인다.
  푸터 편집기(`StoreFooterEditor`)도 같은 판정(`lib/store-footer/errors.ts` `publishOutcome`)을 쓴다.
  URL 거절(`STORE_NAV_109`, 칸 정보 없음)은 보낸 본문의 다른 사이트 항목 주소 칸에 허용 사이트 문구로 붙인다. 칸을 고치면 그 칸의 오류만 지운다(`clearedErrors`).
- **경로 문자** — 쇼핑몰 안 경로 · 다른 사이트 주소의 경로는 BE `StoreNavigationUrlPolicy` 와 같이 영문 · 숫자 · `- . _ ~ /` 만 받는다. `//` 는 위치와 관계없이 막는다(서버보다 엄격할 수 있다).
- **떠나기 확인** — 저장하지 않은 변경이 있으면 창 닫기 · 새로 고침은 `beforeunload`, 셸 메뉴 · 도움말 링크 같은 앱 안 링크 이동은 문서 클릭(캡처)에서 묻는다(`leavesScreen`).
  브라우저 뒤로 · 앞으로 가기(popstate)는 막지 못한다 — 앱 라우터에 이동 차단 API 가 없다.
- **포커스 · 안내** — 옮긴 뒤 같은 버튼(꺼졌으면 그 항목 손잡이), 지운 뒤 다음 형제 → 이전 형제 → 상위 → "메뉴 추가", 버리기 · 최신 불러오기 뒤 트리 첫 항목(없으면 화면 제목)으로 간다.
  이름 버튼은 스크린리더에 "2단계, SHOP 아래 1/3" 처럼 위치를 알리고, 같은 안내가 이어져도 다시 읽히게 aria-live 를 비운 뒤 넣는다.
- **미리보기** — 저장 전 입력으로 스토어프론트 헤더와 같은 구조(PC 1차 메뉴 줄 + 2열 전체 메뉴 / 모바일 바로가기 줄 + 1열)를 그린다. 숨김 항목은 하위째 빠지고, 고른 언어만 쓴다(대체 언어 없음).
- 도움말 · 투어 `store-navigation-v1`(앵커 `nav-tree` · `nav-detail` · `nav-save` · `nav-preview` · `nav-publish`).

### 브랜드 이미지 (`/store/brand-assets`, #601 · BE #598)

메뉴 `쇼핑몰 설정 > 브랜드 이미지`(`SETTINGS_READ`, 업로드 · 저장 · 게시는 서버가 `SETTINGS_MANAGE` 로 막는다 — 권한이 없으면 서버 403 → `AccessNotice`).
operations-service `/api/v1/admin/store/brand-assets`(계약 정본 `backend/docs/store-brand-assets-guide.md`). 코드는 `lib/brand-assets/`
(계약 `types.ts` · 편집기 상태 · 검사 `form.ts` · 업로드 `upload.ts` · 실패 처리 `errors.ts`), 화면은 `components/store/BrandAssets*` 다. 흐름 · 문구는 푸터 · 메뉴 편집기와 같다.

- **칸 셋** — 메인 로고(대체 텍스트 필수) · 어두운 배경용 로고(선택 — 지금 스토어프론트는 밝은 테마뿐이라 쓰이지 않고 어두운 테마를 켤 때 쓴다) · 사이트 아이콘(브라우저 탭 · 홈 화면, 대체 텍스트 선택).
  각 칸은 비울 수 있다. 버전 · 작성자 식별자는 **10진 문자열**이다(메뉴 · 푸터의 숫자 버전과 다르다). 처음은 버전 `"0"` · 빈 초안 · 게시본 null 이고 "먼저 메인 로고를 올려 보세요" 안내를 보인다.
- **권장 크기**(서버 허용 범위 안에서 고른 값, 칸 안내에 같이 보인다) — 로고 · 어두운 로고는 가로 400~800px · 세로 80~200px(허용 16~1024 × 16~512),
  아이콘은 512×512px 정사각형(허용 32~512 정사각형). 모두 PNG · 1 MiB 이하 · **완전히 투명한 픽셀과 보이는 픽셀이 함께** 있어야 한다(배경이 꽉 찬 이미지 · 전부 투명한 이미지는 422 `STORE_BRAND_106`).
- **업로드** — 파일을 고르면 형식 표시(`image/png`, 비었으면 이름 `.png`) · 파일 앞 8바이트 PNG 서명 · 크기(1 ~ 1,048,576바이트)를 먼저 보고(`checkBrandPng`) 곧바로 올린다.
  presigned 가 아니라 `POST /uploads/{LOGO|DARK_LOGO|ICON}` 에 **PNG 바이트를 본문 그대로** BFF 로 보낸다(`uploadBrandImage` — `apiFetch` 가 JSON 본문만 다뤄 fetch + 같은 `unwrap` 으로 봉투 · `ApiError` 를 푼다, 패키지 변경 없음).
  해상도 · 투명도는 서버가 디코딩해 판정한다. 업로드는 초안을 바꾸지 않는다 — 받은 `assetId` 를 칸에 넣고 저장해야 초안이 된다. 올리는 동안 저장 · 게시를 막고, 다른 파일을 고르거나 지우거나 화면을 떠나면 진행 중인 업로드를 취소한다.
  실패(`uploadFailure`): `104`(413) 크기 · `105`(415) 형식 · `106`(422) 칸별 크기 · 투명 조건 문구 · `030`(503) 잠시 후 다시 · 401 다시 로그인 · 403 `FORBIDDEN_INLINE` · 그 밖은 다시 고르기다.
  앞단 프록시가 봉투 없이 413 · 415 를 주어도 상태 코드로 같은 문구를 고른다.
  업로드 403 은 §9 공통 규칙(화면 전체 `AccessNotice`)의 예외로 **칸 안 문구**다 — 업로드는 초안을 바꾸지 않아 지킬 입력 · 다른 칸이 그대로 쓸 수 있다.
- **미리보기** — 칸마다 저장 전 입력으로 그린다. 로고는 스토어프론트 헤더와 같은 크기의 띠 둘(PC 높이 64px · 로고 높이 40px · 폭 상한 320px / 모바일 폭 375px · 높이 56px · 로고 높이 32px · 폭 상한 화면의 45%)에,
  어두운 배경용 로고는 어두운 띠에 올린다. 아이콘은 브라우저 탭(16px) · 32px · 홈 화면(둥근 사각 180px 을 절반 크기로)으로 보인다. 배경은 투명 확인(체커보드) · 밝은 · 어두운 중에 고른다 — 색은 토큰(`bg-bg` · `bg-fg` · `--color-border`)만 쓴다.
  미리보기 주소는 업로드 · 상세가 준 관리자 경로(`/api/v1/admin/store/brand-assets/uploads/...`, 관리자 세션 · `no-store`)만 `<img>` 로 그린다(`safePreviewUrl`).
- **저장 · 게시 · 되돌리기** — 초안 저장(`PUT`, `{ expectedVersion, assets }` 전체 교체 — 빈 칸은 null, 대체 텍스트는 앞뒤 공백을 지운 문자열이고 아이콘은 빈 값 가능) ≠ 공개.
  상태 줄은 "게시본과 같음 · 저장하지 않은 변경 · 게시하지 않은 초안" 을 가른다(`brandStateOf`). 게시는 저장한 초안만(`POST /publication { expectedVersion }`).
  게시 이력(`GET /publications`, 10개씩 · 더 보기)은 게시 시각 · 되돌린 게시본 표시 · 썸네일을 보이고, 지금 공개 중이 아닌 줄의 "이 게시본으로 되돌리기" → 확인 → `{ expectedVersion, restoreVersion }` 로 다시 게시한다.
  되돌려도 초안은 그대로다(입력이 저장본과 같았으면 화면도 그대로, 다르면 입력을 지킨다). 관리자 식별자 원문은 보이지 않는다. "저장하지 않은 변경 버리기" 는 마지막 저장 초안으로 돌린다.
- **경합 · 실패**(`writeFailure`) — 409 `STORE_BRAND_020` · 버전 오류 `101` · 결과 모름(502 · 504)은 **자동으로 다시 보내지 않는다**. 저장은 입력을 지키고 최신 상세만 다시 읽는다("최신 값으로 바꾸기").
  게시 · 되돌리기는 다시 읽어(`publishOutcome`) 공개 중인 게시본이 요청 전 `version` 보다 새 버전(10진 문자열 → BigInt 비교)이고 이미지 · 대체 텍스트가 공개하려던 것과 같으면 성공,
  아니면 안내 — 게시는 화면을 다시 읽은 초안으로 바꾸고, 되돌리기는 입력을 지킨다. 버전 조건은 요청 전부터 같은 내용이 공개 중이던 경우를 성공으로 잘못 보지 않게 한다.
  `102` 대체 텍스트 · `103` 자산(다시 올리기, 되돌리기면 "이 게시본의 이미지를 찾지 못해 되돌릴 수 없음") · `001` 없음 · `030` 저장소는 업무 문구, 401 은 입력을 지키는 `SESSION_EXPIRED_ON_SAVE` 다.
  저장 실패는 저장 버튼 위, 게시 실패는 게시 확인 아래, 되돌리기 실패는 이력 위에 따로 보인다.
- **포커스 · 처리 중** — 버리기 · 게시 · 되돌리기 확인이 열리면 "취소" 로, 닫히면 연 버튼으로(없어졌으면 화면 · 이력 제목) 간다(카테고리 · 상품 삭제와 같은 규칙).
  처리 중 · 잠긴 버튼은 `disabled` 대신 `aria-disabled` + 클릭 무시다(`GuardedButton`) — 요청은 ref 로 한 번만 보낸다. 이력 "더 보기" 는 불러오는 동안 막고, 그 사이 이력을 새로 읽으면 늦게 온 응답을 버린다(세대 번호).
- **떠나기 확인** — 저장하지 않은 변경 · 올리는 중이면 메뉴 편집기와 같이 `beforeunload` · 앱 안 링크 클릭(`leavesScreen`)에서 묻는다.
- 도움말(`lib/tour/tours.ts`)만 두고 투어는 없다.
- **스토어프론트 적용** — `lib/store-brand-assets.ts`(`loadStoreBrandAssets`, 공개 `GET /api/v1/store/brand-assets` — 토큰 없이 · `no-store` · 3초 시간 제한 · React `cache`)가 상태를 가른다:
  게시본(`published`) · 미게시(버전 `"0"` — 404 가 아니다, `unpublished`) · 장애 · 시간 초과 · 모양 불일치(`unavailable`). 레이아웃이 사업자 정보 · 푸터 · 메뉴와 나란히 따로 실패하게 부른다.
  - 응답 검사 — 버전은 10진 문자열, 자산 `url` 은 `/api/v1/store/brand-assets/images/` 로 시작하는 같은 origin 상대 경로(뒤는 영문 · 숫자 · `-` · `_` 마디만)이고 `altText` 는 160자 이하 문자열이어야 한다. 틀리면 그 자산만 버린다.
  - 헤더 가운데 워드마크(`SiteHeader` → `BrandWordmark`, PC · 모바일 공통)는 게시한 `logo` 가 있으면 일반 `<img>`(next/image 아님, CSS 높이 모바일 32px · PC 40px 고정), 대체 텍스트가 비면 `brand.name`.
    없거나 · 장애 · 이미지 로드 실패면 텍스트 워드마크 `brand.name` 이다. 로드 실패 폴백 때문에 이 칸만 클라이언트 컴포넌트이고, hydration 전에 이미 깨진 이미지는 붙는 순간 `complete && naturalWidth === 0` 으로 다시 본다.
    전체 메뉴 패널(`MenuPanel`) 제목은 텍스트 `brand.name` 그대로다 — 대화 상자 이름이라 이미지 로드와 무관하게 읽혀야 한다. 메뉴 폴백(`navigationFor`)은 건드리지 않는다.
  - 사이트 아이콘 — `generateMetadata` 가 게시한 `icon` 이 있으면 `icons: { icon: [{ url, type: 'image/png' }], apple: [{ url }] }` 를 내고, 없으면 지정하지 않는다(기존 동작).
    아이콘 주소는 `metadataBase`(언어 주소)와 합치지 않고 `/api/v1/...` 그대로 나간다.
  - `darkLogo` 는 스토어프론트에 어두운 테마가 없어 읽지 않는다(어두운 테마를 더할 때 `darkLogo` → 없으면 `logo`).
  - 이미지는 BFF 범용 프록시(`app/api/[...path]`, GET)가 바이트 · `Content-Type: image/png` · `Cache-Control: public, max-age=300` 을 그대로 중계한다 — 코드상 확인이다
    (`relay` 는 본문 스트림 · 헤더를 넘기고 인코딩 · 길이 헤더만 버린다. 배포 환경에서 Next · 앞단이 이 헤더를 바꾸지 않는지는 실제 응답으로 확인한다).
    단 BFF 가 쿠키를 심는 응답(access 만료로 먼저 재발급 · 재발급 거절로 쿠키 지우기)은 `relay` 가 `Cache-Control: private, no-store` 로 덮는다 — 공개 이미지가 토큰 Set-Cookie 와 함께 공유 캐시에 저장되지 않게.
    `proxy.ts` matcher 가 `/api` 를 거르므로 언어 접두어가 붙지 않는다. 주소에 게시 버전이 들어 있어 게시 · 되돌리기 뒤에는 다음 요청부터 새 주소가 나가 브라우저 캐시가 저절로 바뀐다
    (이미 열어 둔 화면은 새로 고쳐야 바뀐다. 이전 주소는 원본에서 404 지만 받아 둔 사본은 최대 5분 남을 수 있다).
- **첫 적용 · 운영 절차** — 이미지 파일은 저장소에 넣지 않는다(공개 저장소 · 브랜드 무관 코드). 환경마다 DB · 저장소가 달라 dev 와 prod 를 따로 등록한다.
  1. 고객사가 준 텍스트형 로고 · 원형 아이콘을 **배경이 투명한 PNG** 로 준비한다 — 로고 가로 400~800px · 세로 80~200px, 아이콘 512×512px 정사각형(원 바깥 모서리가 투명). 1 MiB 이하.
  2. dev 어드민 `쇼핑몰 설정 > 브랜드 이미지` 에서 메인 로고 · 사이트 아이콘을 올리고 대체 텍스트(보통 쇼핑몰 이름)를 적은 뒤 PC · 모바일 띠 · 탭 아이콘 미리보기로 크기 · 가독성 · 투명 배경을 확인한다.
  3. 초안 저장 → 게시. dev 스토어프론트를 새로 고쳐 헤더 로고 · 탭 아이콘을 확인한다.
  4. prod 어드민에서 같은 파일로 1~3 을 다시 한다. 문제가 있으면 게시 이력에서 이전 게시본으로 되돌리거나, 로고 칸을 비워 게시하면 텍스트 워드마크로 돌아간다.

### 관리자 감사 로그 (`/audit-logs`, #320 · #329 · #405 · #712)

메뉴 `운영 > 관리자 감사 로그`. auth-service 감사 로그 조회 `GET /api/v1/admin/audit-logs?action=&result=&page=&size=`(BE #192 · #286 · #322, ADMIN,
계약 정본 `backend/docs/api-design-guide.md` §2-4 · 기록 방식 `security-guide.md` §11-4) — 최신순 `PageResponse`, 페이지 20개, 읽기만 있다.
코드는 `lib/audit/`(계약 `types.ts` · 조건 `query.ts` · 문구 `view.ts` · 읽기 `load.ts`), 화면은 `components/audit/` 다.

- **응답 칸** — `auditLogId` · `action`(BE `AdminAuditAction` 15종, 아래) · `actorMemberId`(로그인 실패 · 인증 전 기록은 null) · `actorDisplayName`(마스킹 이름, null 가능) · `target`(원문, null 가능) ·
  `targetDisplayName`(`target` 이 `member:<id>` 일 때만 마스킹 이름, 그 밖 · 이름 없음은 null) · `result`(`SUCCESS` · `FAILURE`) · `createdAt`.
  기록하는 행위는 로그인 · 운영자 계정 · 보안(OTP · 비밀번호) · 회원 목록 조회다. 이 조회 자체는 기록되지 않는다.

  | 묶음(필터 `optgroup`) | 행위 → 화면 이름 |
  |------|------|
  | 로그인 | `ADMIN_LOGIN` 관리자 로그인 · `ADMIN_LOGIN_PASSWORD_VERIFIED` 로그인 1단계(비밀번호) 통과 |
  | 운영자 계정 | `ADMIN_CREATE` 운영자 추가 · `ADMIN_DEACTIVATE` 운영자 비활성화 · `ADMIN_REACTIVATE` 운영자 다시 켜기 · `ADMIN_ROLE_CHANGE` 운영자 역할 변경 · `ADMIN_SEARCH` 운영자 목록 조회 |
  | 보안(OTP · 비밀번호) | `ADMIN_PASSWORD_CHANGE` 비밀번호 변경 · `ADMIN_PASSWORD_RESET_LINK_SEND` 비밀번호 재설정 링크 발송 · `ADMIN_PASSWORD_RESET_USE` 비밀번호 재설정 링크 사용 · `ADMIN_OTP_ENROLL` OTP 등록 · `ADMIN_OTP_DISABLE` OTP 해제 · `ADMIN_OTP_RECOVERY_REGENERATE` OTP 복구 코드 재발급 · `ADMIN_OTP_PEER_RECOVERY` 동료 OTP 복구 |
  | 회원 | `MEMBER_SEARCH` 회원 목록 조회 |
- **운영자 문구만 보인다(#305)** — 행위 · 결과 코드, `target` 원문, 회원 · 감사 로그 아이디를 화면에 내지 않는다(`describeAuditLog`).
  - 행위는 업무 이름(`AUDIT_ACTION_LABELS` — 서버가 이름을 주지 않아 화면 사본이다. BE 가 행위를 더하면 `AUDIT_ACTIONS` · 이름 · 묶음(`AUDIT_ACTION_GROUPS`)을 같이 더한다), 모르는 행위는 "기타" 다. 결과는 성공 · 실패(실패는 `text-danger`), 모르는 값은 "알 수 없음".
  - 대상은 BE `AdminAuditRecord` 가 만드는 두 형식만 문장으로 바꾼다(`targetText`). 그 밖의 형식 · 값(모르는 역할 · 남는 칸 · 겹친 칸)은 원문 대신 "기타", 없으면 `—`.

    | 원문 | 화면 |
    |------|------|
    | `members?role=<ALL\|CUSTOMER\|ADMIN>&page=<0부터>&size=<n>` | `역할: 전체 · 1쪽` (역할은 `roleLabel`, 쪽은 +1) |
    | `admins?active=<ALL\|true\|false>&page=<0부터>&size=<n>` (운영자 목록 조회) | `상태: 사용 중 · 1쪽` (전체 · 사용 중 · 사용 안 함, 쪽은 +1) |
    | `member:<id>` (운영자 행위 — 로그인은 자기 · 노린 계정, 운영자 계정 · OTP · 비밀번호는 바뀐 계정) | `targetDisplayName`(예: `김*수`), null 이면 `관리자 계정`(`MEMBER_SEARCH` · 모르는 행위는 `회원 계정`) |

  - 관리자 칸은 **`actorDisplayName`(마스킹 이름)** 을 보이고, null 이면 "관리자" 다. `actorMemberId` 가 null 이면 "확인 안 됨"(로그인 실패는 누가 시도했는지 모른다, 설명은 `title`).
    단 인증 전 기록 — 로그인 1단계(비밀번호) 통과 · 재설정 링크 사용 — 은 원래 행위자가 없어 "인증 전" 이고, `title` 이 대상 칸이 그 계정임을 알린다.
  - 이름은 서버가 마스킹한 값을 그대로 쓴다(빈 문자열 · 공백은 없는 것으로 본다, `displayNameOf`). 이름이 없어도 아이디 원문으로 대신하지 않는다(#305).
- **관리자 필터는 두지 않는다** — BE #322 는 표시 이름만 더했고, 관리자를 고를 경량 목록 API 를 두지 않았다(어드민 회원 목록은 감사 대상이다). 관리자 조건(`actorMemberId`)을 보내지 않는다.
- **조건은 행위 · 결과 두 가지다**(#329) — 행위(전체 · 업무 이름)와 결과(전체 · 성공 · 실패, `AUDIT_RESULT_LABELS`)를 함께 쓸 수 있다. 실패한 관리자 로그인만 보려면 행위 "관리자 로그인" · 결과 "실패" 다.
  - **대상 조건(`target`, BE #286)은 두지 않는다** — 완전 일치 원문(`member:<id>`)을 입력 · 표시해야 해서 #305(아이디 · 코드 원문을 보이지 않는다)와 맞지 않는다. 보내지도 않는다.
- **조건은 주소가 정본이다**(상품 목록과 같은 규칙) — 화면 주소는 `?action=&result=&page=`, `parseAuditLogQuery` 가 행위(`AUDIT_ACTIONS` 15종) · 결과(enum 이름 그대로, 대소문자까지) · 페이지(숫자 6자리)만 받고
  나머지는 "전체" 다(손으로 고친 주소가 400 `AUTH_198` 이 되지 않게). 모르는 파라미터(옛 주소의 `actor`, `target` 등)는 무시한다.
  조건을 고르고 "검색" 을 눌러야 주소로 가고 1쪽부터 다시 본다. 페이지 이동은 조건을 그대로 둔다.
- **실패** — 401 · 403 은 `AccessNotice`, 그 밖(400 · 5xx · 연결)은 "다시 불러오기" 다(`loadAuditLogs`). 400 서버 문구는 영문 파라미터 이름이 들어 있어 보이지 않는다.
  화면이 `target` 을 보내지 않아 `AUTH_136`(대상 형식)은 서버 계약이 바뀐 경우에만 생기고, 다른 400 과 같이 다룬다.

### 방문 분석 (`/analytics`, #227 · BE #226)

메뉴 `분석 > 방문 분석`. 스토어프론트가 모은 상품 상세 조회와 방문 요약·유입(§12)을 기간별로 본다. 계약 정본은 `backend/docs/visit-analytics.md` "#227 소비 계약" —
`GET /api/v1/admin/analytics/products/top?from=&to=`(`[{productId, views}]`, 최대 20개, 조회수 내림차순) ·
`GET .../products/{productId}/daily?from=&to=`(`[{day, views}]`, 날짜 오름차순, **0 인 날은 빠진다**). 코드는 `lib/analytics/`(기간 `period.ts` · 순위 · 추이 계산 `series.ts` ·
읽기 `load.ts` · 상품 이름 `product-names.ts`), 화면은 `components/analytics/` 다.

- **권한** — BE 가 `REPORT_READ` + ADMIN · OWNER 로 막는다(MANAGER 는 `REPORT_READ` 가 있어도 403). `lib/auth/permissions.ts` 의 `ROUTE_ROLES` 가 역할까지 묶인 화면을 두고,
  `visibleNav` · `RouteGate` 가 역할을 받아 MANAGER · STAFF 에게 메뉴를 숨기고 주소 진입을 403 안내로 바꾼다. 역할을 모르면 서버 403 → `AccessNotice` 다.
- **기간은 주소가 정본이다** — `?from=&to=`(한국 날짜, 양 끝 포함). 없으면 이번 달(1일 ~ 오늘), 검사를 지나지 못하면 이번 달로 보이고 한 줄로 알린다(`parsePeriodQuery`).
  "오늘" 은 페이지(서버 컴포넌트)가 `Asia/Seoul` 로 정해 넘기고, 날짜 계산은 UTC 자정 `Date` 로만 한다 — 브라우저 시간대에 기대지 않는다.
  빠른 선택은 최근 7일 · 최근 30일 · 이번 달 · 지난 달(그 달 1일 ~ 말일)이고, 지금 기간과 같은 것은 모두 눌림이다(매달 7일의 이번 달 = 최근 7일, 30일의 이번 달 = 최근 30일, `matchQuickRanges`).
  기간 적용 뒤 입력과 빠른 선택의 초점을 유지한다. 같은 기간을 다시 선택해도 미적용 날짜와 오류를 지우고 선택한 기간의 정상 주소로 이동한다.
  직접 고르기는 "조회" 전에 검사한다 — 시작 > 끝 · 오늘 이후 · 31일 초과 · 최근 400일 밖(BE `validatePeriod` 사본, 바뀌면 같이 바꾼다). 틀리면 두 날짜 칸에 `aria-invalid` 와 안내를 두고, 날짜를 고치면 안내를 지운다.
  그래도 서버가 400 `VISIT_ANALYTICS_101` 이면 기간 안내를 보인다. 자정을 넘겨 열어 둔 탭은 "오늘" 이 하루 늦다 — 그대로 둔다(새 날짜는 서버 101 안내로 안전하게 막히고, 새로 고치면 맞는다).
- **상품 조회수 순위** — 순위 · 상품 이름(상품 상세 링크) · 조회수 · 1위 대비 가로 막대(`bg-primary`, 끝만 둥글게). 같은 조회수는 같은 순위다. 막대(버튼, `aria-pressed`)를 누르면
  일별 추이가 그 상품으로 바뀌고, 처음 · 고른 상품이 새 순위에 없으면 1위다(있으면 유지). 좁은 화면(`lg` 미만)에서 고르면 추이 절로 스크롤하고 live 영역으로 짧게 알린다(움직임 줄이기면 바로 옮긴다).
  비면 "이 기간에 집계된 상품 조회가 없습니다." 와 동의한 고객이 없거나 집계가 시작되지 않았을 수 있다는 안내 한 줄이다(운영자가 할 수 없는 설정 확인은 권하지 않는다).
- **상품 이름** — 순위 API 는 아이디만 주고 **여러 아이디를 한 번에 읽는 어드민 상품 API 가 없다**. 그래서 상세 `GET /api/v1/admin/products/{id}` 를 동시 4개까지 부른다(`loadProductNames`).
  이름이 없으면(읽는 중 · 없음 · 실패) 링크 글자 · 버튼 이름 · 차트 제목은 "상품 {아이디}" 이고 상태는 보조 설명에만 둔다 — 404 · 400 은 "삭제됐거나 찾을 수 없음"(링크 없음), 그 밖의 실패는 "이름을 불러오지 못함".
  실패한 이름이 있으면 표 아래 "이름 다시 불러오기" 가 실패한 것만 다시 부르고, 다음 순위 읽기 때도 다시 부른다. 읽은 이름은 화면에 머무는 동안 기간을 바꿔도 다시 읽지 않는다.
  일괄 조회 API 가 생기면 `product-names.ts` 만 바꾼다(BE 후속 후보).
- **일별 추이** — 인라인 SVG 세로 막대(`viewBox` 360×200, 폭 100% — 375px 에서도 가로 스크롤 없음). 서버가 뺀 0 인 날을 기간 전체에 걸쳐 0 으로 채운다(`fillDailyViews`).
  계열이 하나라 범례 없이 제목이 상품 이름이다. 막대 간격 2 · 위쪽 끝 반경 4, 0 기준선, 흐린 보조 눈금(`niceTicks`, 0 제외 최대 4개), 날짜 라벨은 최대 6개로 솎는다(`labelStride`).
  양 끝 날짜 라벨은 안쪽으로 맞추고(`dayLabelAnchor` — 31일 기간의 마지막 라벨이 잘리지 않게), 왼쪽 여백은 가장 긴 세로축 라벨에 맞춘다(`axisLeftMargin` — `15,000` 도 잘리지 않게).
  색은 토큰 클래스만(`fill-primary` · `stroke-border` · `text-muted-fg` 의 currentColor). 막대 칸 전체가 맞힘 영역이다. 마우스는 올리면, 키보드는 차트에 포커스 후 ← → · Home · End 로,
  터치는 누르면 "11월 27일 · 4회" 말풍선을 보인다(스크린리더는 같은 문구를 live 영역으로 읽는다). 터치로 고른 말풍선은 손을 떼도 남고 차트 밖을 누르거나 포커스가 나가면 닫힌다.
  "표로 보기" 가 날짜 · 조회수 표로 바꾸며, 상품 · 기간을 바꿔도 유지된다(상태는 `VisitAnalytics` 가 든다). 위에 합계 · 일평균(0 인 날 포함)을 둔다.
- **요청** — 순위 · 일별은 기간(과 상품)이 바뀌면 이전 요청을 취소하고, 취소 뒤에 끝난 응답과 요청 키가 다른 응답(늦게 온 이전 응답)을 버린다. 401 · 403 은 `AccessNotice`, 400 `VISIT_ANALYTICS_102` 는 상품 안내,
  그 밖은 "다시 불러오기" 다. 서버 문구는 보이지 않는다.
- **배치** — 데스크톱(`lg`)은 순위(5칸 중 3) | 일별 추이(2), 모바일은 기간 → 순위 → 추이 순이다. 방문 요약과 유입은 순위·추이 아래 같은 기간의 집계로 표시한다.
- **방문 요약·유입** — 같은 기간의 `GET .../summary`, `GET .../referrers`, `GET .../utm` 을 BFF 에서 각각 캐시 없이 읽는다. 유입 수는 첫 페이지 조회 수다.
  체류 표본이 없는 평균은 대시, 서버가 보낸 0초는 그대로 표시한다. 출처가 null 인 유입은 직접 유입, `*` 는 기타, 누락 UTM 은 대시로 표시한다.
  출처·UTM 은 일반 텍스트로 표시하며 형식이 맞지 않거나 이메일·전화번호·IP 형태인 값은 가린다. 실패한 절만 다시 읽으며, 권한 오류는 화면을 기존 권한 안내로 전환한다.
  유입 경로와 UTM 표는 현재 기간에 서버가 반환한 최대 20개 행에서만 각각 검색한다. 표시용 값만 검색하며 검색어는 서버나 주소에 보내지 않는다.
  검색 일치 행 없음, 집계 없음, 조회 실패를 구분하고 기간 변경 시 검색어를 초기화한다.
- **국가별 유입** — 같은 기간의 `GET /api/v1/admin/analytics/countries?from=&to=`를 기존 BFF에서 캐시 없이 읽는다(계약 정본 `backend/docs/visit-analytics.md`의 "어드민 공개 읽기 계약").
  서버가 보낸 `totalVisits`를 국가별 집계 합계로 표시하고, `rows`는 서버 순서대로 국가 코드와 유입 수를 표시한다. 백엔드 계약에서 미확인으로 부르는 `countryCode: null`은 화면에 "미분류"로 표시한다.
  코드 형식, 중복, 행별 양수 건수와 전체 합의 일치를 확인한다. 국가 코드는 백엔드가 허용 목록으로 확인한다. 요약 유입 수와 국가 집계 합계는 서로 다를 수 있다.
  `200`의 `{totalVisits: 0, rows: []}`는 기간에 집계된 국가별 유입이 없다는 안내만 보인다. 국가 조회의 `404 COMMON_001`은 국가별 집계를 사용할 수 없다는 안내를 보인다.
  응답 형식 오류·`503` 등의 실패는 해당 절만 다시 조회할 수 있다. 인증·권한, 기간 검증, 요청 제한은 기존 방문 분석 처리를 따른다.
- **국가 경계 지도(#227)** — 같은 국가별 집계의 `totalVisits`(미분류 포함) 대비 비중을 고정 구간(10% 미만, 10% 이상 25% 미만, 25% 이상)으로 표시한다.
  집계 행이 없는 나라와 ISO에 연결되지 않는 원본 도형은 중립으로 둔다. `null` 행은 미분류, 유효 국가 코드지만 해당 축척에 경계가 없는 행(예 `VA`, `SG`)은 지도 미표시로 안내한다.
  두 경우 모두 표와 유입 합계에 그대로 둔다. 지도에 칠할 국가가 없으면 그 이유를 표시하고 정확한 건수와 막대는 기존 접근 가능한 표에서 계속 제공한다.
  지도는 비상호작용 SVG이고 런타임 외부 지도 요청은 없다.
- **경계 자산** — Natural Earth 1:110m Admin 0 Countries 레이어 **5.1.1**. 전체 저장소 릴리스는 `v5.1.2`, 커밋은 `f1890d9f152c896d250a77557a5751a93d494776`이다.
  공개 약관 URL이 Cloud에서 403을 반환해 같은 공식 리비전의 퍼블릭 도메인 라이선스 원문을 확인했다. 수정·배포가 허용되며 지도에 출처를 표시한다.
  [공식 약관](https://www.naturalearthdata.com/about/terms-of-use/) · [원문 사본](https://github.com/nvkelso/natural-earth-vector/blob/f1890d9f152c896d250a77557a5751a93d494776/LICENSE.md) ·
  [레이어 버전](https://github.com/nvkelso/natural-earth-vector/blob/f1890d9f152c896d250a77557a5751a93d494776/110m_cultural/ne_110m_admin_0_countries.VERSION.txt) ·
  [공식 레이어 설명](https://github.com/nvkelso/natural-earth-vector/blob/f1890d9f152c896d250a77557a5751a93d494776/110m_cultural/ne_110m_admin_0_countries.README.html).
  원본의 `ISO_A2_EH`는 `FR`·`NO`·`TW`를 포함한 할당 ISO 코드 174개에 연결한다. `XK`와 `-99` 도형은 중립으로 유지하고 주변 국가에 합치지 않는다.
  지도는 1:110m로 일반화한 사실상 지배 경계를 등거리 원통 투영으로 그린 참고 시각화다. 프랑스·노르웨이 도형에는 원본이 묶어 둔 해외 영역이 포함되며 이 화면에서 별도 영토 경계를 추정하지 않는다.
  [공식 GeoJSON](https://github.com/nvkelso/natural-earth-vector/blob/f1890d9f152c896d250a77557a5751a93d494776/geojson/ne_110m_admin_0_countries.geojson)의
  SHA-256은 `6866c877d39cba9c357620878839b336d569f8c662d3cfab4cb1dbe2d39c977f`이다. 다운로드 후 `frontend/`에서
  `node apps/admin/scripts/generate-country-boundaries.mjs <원본 GeoJSON 파일>`을 실행하면 체크섬을 확인해 코드와 0.05° 단위 SVG 경로만 생성하고, 반올림 후 면적이 0인 링은 생략한다.
  번들에 포함한 JSON은 101,958바이트다.
- **시험** — 계산은 `lib/analytics/*.test.ts`, 정적 렌더는 `ProductRanking` · `DailyViewsChart` 테스트, 요청 순서 · 선택 · 이름 캐시 · 기간 검사 · 키보드 · 터치는
  jsdom 연결부 시험 `components/analytics/analytics-wiring.test.tsx` 다.
- **도움말** — `lib/tour/tours.ts` 에서 기간 선택, 상품 순위와 일별 추이, 체류 시간, 유입 경로와 UTM 해석을 안내한다.
  계정별 온보딩 투어 `analytics-v1` 은 `operations.onboarding.guides` 의 `analytics` 버전 1 등록과 API 계약 문서 갱신이 필요하다.

## 10. 메인 전시 (#59 · BE #63)

스토어프론트 메인은 product-service 고객 메인 전시 `GET /api/v1/displays/main`(공개, 계약 정본 `backend/docs/api-design-guide.md` §2-9)을 서버에서 읽어 그린다.
읽기 · 바꾸기는 `lib/display/`(`load-home.ts` · `home-sections.ts`), 타입은 BE DTO 그대로 `lib/display/types.ts` 다.

- **노출 · 순서는 응답이 정본이다.** 응답 순서대로 블록을 그리고, 노출 판정(노출 여부 · 기간 · 숨긴 상품)은 BE 가 한다. 화면은 다시 거르지 않는다.
- **유형별 그리기** — 섹션 유형 code 로 블록을 고른다(`toHomeBlocks`). 아래 "건너뜀" 이면 그 섹션만 그리지 않는다. 모르는 유형도 건너뛴다.

  | 유형 | 그리는 것 | 건너뜀 |
  |------|-----------|--------|
  | `HERO` | 첫 미디어만(여러 장 넘기기는 화보 촬영 후). IMAGE 는 PC · 모바일 사진(`<picture>`), VIDEO 는 PC 주소 재생 + 포스터. 제목은 한 줄 값이라 폭에 맞춰 줄바꿈하고, 없으면 h1 을 그리지 않는다. 링크가 주 버튼, `/shop` 이 아니면 SHOP 보조 버튼을 함께 둔다. 링크가 없으면 SHOP 이 주 버튼이다(모바일 첫 화면 버튼, #59 완료 기준) | 그릴 미디어 없음 |
  | `PRODUCT_PICK` | 응답의 상품 카드를 `ProductCard` 로 그대로(목록 API 를 다시 부르지 않는다 — 상품 카드는 목록 항목과 같은 모양이라 hover 용 `hoverImage` 도 함께 온다). 링크는 VIEW ALL | 상품 0개(숨긴 상품이 빠져 빈 배열로 올 수 있다) |
  | `STORY` | 레이아웃은 브랜드 설정의 STORY 순서를 따른다 — 응답의 n 번째 STORY 가 설정의 n 번째 STORY 레이아웃(curtain · panel …), 넘치면 asymmetric. 사진이 없으면 패널 외에는 centered | 제목 · 본문 · 미디어 모두 없음 |
  | `DETAIL` | 확대 지점(focus)이 API 에 없어 확대 무대 없이 클로즈업 + 캡션을 세로로(`frame: null`) | 미디어 없음 |
  | `LOOK` | 참조 룩(`item.look`, BE #372)마다 블록 하나 — 룩 대표 이미지(대체 텍스트가 없으면 룩 제목) + 구성 상품(룩 순서, 중복 없이 — `LookSection` 이 옵션 · SKU 때문에 상품 상세로 받는다). 섹션 제목 · 본문은 첫 룩에 얹고(없으면 룩 제목 · 설명), 다음 룩은 룩 제목 · 설명, 섹션 링크는 마지막 룩 뒤에 둔다. 상품이 없으면(모두 숨김) 화보 · 문구만. 숨긴 · 지워진 룩과 이관 전 LOOK 은 BE 가 뺀다. **그릴 룩이 없으면 그 자리에 브랜드 설정의 LOOK 을 한 번만** 그린다 | 그릴 룩이 없고 설정 LOOK 이 없거나 이미 썼음 |

- **문구는 평문이다** — 텍스트 노드로만 그리고 본문 개행은 `whitespace-pre-line` 이다. 제목이 없으면 제목 요소와 `aria-labelledby` 를 함께 뺀다(`sectionLabel`).
  부제는 히어로만 쓴다(다른 유형의 부제는 지금 그리지 않는다). 링크 문구가 없으면 사전 `dict.home`(`more` · `viewAll` · `shop`)이다.
- **링크** — 스토어 안 상대 경로 또는 https 만 그린다(`safeHref`, BE 와 같은 규칙을 한 번 더 본다). https 링크에는 `rel="noopener noreferrer"` 를 붙인다(`linkRel`).
- **미디어** — 사진 칸은 기존 고정 비율 그대로다(CLS). 모바일 주소가 따로 있으면 `HomeImage.mobileSrc` 로 1024px 기준 `<picture>` 를 쓴다. 히어로 외 영상은 재생하지 않고 포스터를 보인다.
  대체 텍스트가 없으면 `alt=""`(장식)다.
- **실패 · 빈 응답 — 브랜드 설정(`content.home`)이 안전한 기본이다.** 조회 실패(장애 · 연결 실패 · 봉투 아님) · 모양 불일치 · 그릴 섹션이 하나도 없음이면
  응답 대신 설정 메인을 그린다(`resolveHomeBlocks`). 운영 데이터가 아직 없는 처음 배포 · 장애에도 메인이 비지 않는다. 그릴 섹션이 하나라도 있으면 응답만 그리고 설정 섹션을 섞지 않는다.
  모양이 다른 섹션 · 아이템 하나는 그것만 버린다(`readDisplaySections`).
- **캐시** — 화면은 요청마다 그리고(레이아웃이 세션 쿠키를 읽는다) 전시 응답(과 아래 설정 LOOK 대신 쓰는 룩 목록)만 서버 데이터 캐시에 **60초**(`DISPLAY_MAIN_REVALIDATE_SEC`, BE `Cache-Control: max-age=60` 과 같다) 둔다.
  `serverFetch(path, { cache: 'force-cache', next: { revalidate: 60 } }, { anonymous: true })` — 공개 · 사용자 무관 응답이라 **토큰을 싣지 않는다**(데이터 캐시 키에 헤더가 들어가 토큰을 실으면 사용자마다 갈린다).
  `Accept-Language` 는 싣는다(언어별 키 — BE 가 언어별 응답을 내게 되어도 섞이지 않는다). 200 만 캐시되므로 실패는 다음 요청에서 다시 부른다.
  어드민 변경이 메인에 보이기까지 최대 약 1분(만료 뒤 첫 요청은 이전 값을 받고 뒤에서 새로 받는다)이다. 메인 페이지에 `dynamic = 'force-dynamic'` 을 두지 않는다 — 두면 이 캐시까지 꺼진다.
  설정 기본의 대표 상품 · 룩 구성품 조회는 지금처럼 캐시하지 않는다.
- **설정 LOOK 대신 룩 API(#59 · BE #62)** — 위 규칙으로 브랜드 설정의 LOOK 이 메인에 들어가면(전시 실패 · 그릴 섹션 없음 · 전시 LOOK 에 그릴 룩 없음)
  `loadHomeBlocks` 가 고객 룩 목록 `GET /api/v1/looks?page=0&size=5` 를 부르고, 대표 이미지가 있는 첫 룩으로 그 자리를 바꾼다(`fallbackLookOf` · `replaceFallbackLook` · `lookFromApi`).
  - 사진은 룩 대표 이미지(대체 텍스트가 없으면 룩 제목), 제목은 룩 제목, 구성품은 룩의 상품 순서다. 룩 목록에는 설명이 없어 본문 · 링크는 설정 LOOK 의 것이다.
  - 정규화는 상품 상세 룩과 같은 규칙이다(`normalizeLookSlice` — `product-looks.ts`). 룩 목록도 공개 · 사용자 무관이라 전시와 같이 토큰 없이 60초 캐시한다(`fetchMainLook`).
  - 실패하거나 룩이 없으면(기능 꺼짐 포함) 설정 LOOK 그대로다. 전시 API 가 LOOK 을 그리면 룩 목록을 부르지 않는다. 미리보기(아래)는 바꾸지 않는다 — 편집 중인 전시만 그린다.
- **06 인스타그램 줄** — 브랜드 설정 `content.instagram`(`InstagramLink`: https 계정 주소 · 계정 이름 · 정사각 사진 4장)을 첫 panel 스토리 아래에 한 번 그린다(`InstagramRow`).
  계정은 브랜드 단위 값이라 전시 API(섹션마다 링크 하나)가 아니라 설정에 둔다. 줄 전체가 계정으로 가는 링크 하나이고 사진은 장식(`aria-hidden`)이다.
  null 이거나 주소가 https 가 아니면 그리지 않는다. 사진은 고객사에서 받기 전까지 빈 자리다. 인스타그램 피드를 자동으로 가져오는 일은 하지 않는다.
- 어드민 편집 화면은 §9 메인 전시(#71)다 — 순서 · 노출 · 문구 · 상품 픽. 편집 칸은 이 절이 그리는 칸에 맞춘다.
- 남은 것: 히어로 여러 장 넘기기 · 모바일 영상, 인스타그램 사진(고객사). 어드민 영상 업로드는 #71 로 들어갔다(히어로만, 진행률 %는 없음). 미리보기는 BE 미리보기 API(#340) 응답을 그린다(아래 미리보기).

### 미리보기 (`/preview/main`, #71)

어드민 메인 전시(§9)가 저장 전 편집 상태를 메인과 같은 블록으로 그려 본다. 어드민이 BE 미리보기(`POST /api/v1/admin/displays/preview`, #340,
계약 정본 `backend/docs/api-design-guide.md` §2-9)를 부르고, 스토어프론트는 받은 응답을 그리기만 한다.
코드는 어드민 `lib/display/preview.ts`(요청 · 순서 보장) · `lib/display/errors.ts`(`previewFailure`) · `components/display/PreviewPanel.tsx`,
스토어프론트 `lib/display/preview.ts`(메시지 모양 정본 · 응답 읽기) · `app/[locale]/preview/main/`(페이지 · 서버 액션) · `components/home/MainPreview.tsx` 다.

- **어드민이 부른다** — 관리자 토큰 쿠키는 어드민 origin 에만 있어 스토어프론트(서버 액션 포함)는 이 API 를 부를 수 없다. 스토어프론트 공개 액션으로 관리자 자격을 넘기지 않는다.
  - 편집 상태가 바뀔 때마다(300ms 묶음) 어드민 BFF `apiFetch` 로 `{sections}` 를 보낸다(배열 순서 = 노출 순서, 화면 아이디는 뺀다 — `previewRequest`).
  - **순서 보장**(`createPreviewLoader`) — 새 요청을 보내면 앞 요청을 취소(`AbortSignal`)하고, 요청 번호가 마지막이 아닌 응답(성공 · 실패 모두)은 버린다. 패널을 닫으면 남은 응답도 버린다.
  - 응답의 `sectionId`(`preview-section-<i>`) · `itemId` 는 임시 값이다. 어드민은 응답을 읽지 않고 그대로 넘기며 편집 상태 · 저장 요청에 섞지 않는다.
- **전달은 postMessage 다** — iframe 이 준비됐다고(`cf:main-preview:ready`) 알리면 어드민은 마지막으로 받은 응답을 `cf:main-preview:display`(`{ type, display }`)로 보내고,
  그다음 새 응답이 올 때마다 보낸다. 준비 알림이 다시 오면(새로 고침 · iframe 이 다시 열림) 곧바로 다시 보낸다. 양쪽 모두 상대 origin(`event.origin`)과 창(`event.source` — 부모 · 그 iframe)을 확인하고,
  보낼 때 `targetOrigin` 을 고정한다. 쿠키 · 주소에 싣지 않는다.
- **Next draft mode 는 쓰지 않는다** — draft mode 는 캐시를 건너뛰고 원천에서 초안을 읽는 장치인데 BE 에 초안 저장소가 없다(저장 전 상태는 어드민 화면에만 있다).
- **그리기는 서버 액션이다** — iframe 이 받은 응답을 `renderMainPreview` 로 보내면 서버가 메인과 같은 경로(`resolveHomeBlocks` → `<HomeSections>`, `loadHomeBlocks` 와 같다)로 그려 돌려준다.
  - 노출 판정(노출 여부 · 기간 · 숨긴 상품)과 상품 카드 값은 BE 가 메인과 같게 낸다 — 화면은 다시 거르거나 카드를 만들지 않는다. 그릴 섹션이 없으면 메인처럼 브랜드 설정 메인이다.
  - 액션 자체는 게이트웨이를 부르지 않는다. 다만 응답이 브랜드 설정 메인으로 떨어지면 설정 상품 픽(목록 API)을, LOOK(응답 · 설정 모두)이 있으면 그 구성품(상품 상세)을 메인처럼 따로 받는다 —
    서버 액션은 root params(`locale()`)를 읽을 수 없어 언어를 인자로 받고 토큰 없이 부른다(`HomeSections` 의 `fetchLocale`). 이 조회 수는 브랜드 설정이 정하고 입력과 무관하다.
  - 액션은 페이지(서버)가 prop 으로 넘긴다. 액션이 돌려주는 블록의 클라이언트 컴포넌트(`Reveal` · `ProductCard` …)가 이 페이지의 클라이언트 매니페스트에 들어가려면
    액션 모듈이 페이지의 서버 그래프에 있어야 한다(클라이언트가 직접 import 하면 "Could not find the module … in the React Client Manifest").
  - 누구나 부를 수 있는 POST 라 `readPreviewDisplay` 가 응답 모양을 다시 본다 — BE 상한(섹션 50 · 아이템 30)까지만 읽고, 섹션 아이디는 `[\w-]` 64자 · 상품 아이디는 숫자만,
    미디어 · 상품 사진 주소는 http(s) 만(`<img>` 로만 그리고 서버가 가져가지 않는다), 금액은 정수 · KRW/USD 만, 모양이 다른 섹션 · 아이템 · 상품은 버린다.
    문구는 평문 · 링크는 `safeHref` 그대로라 결과는 부른 브라우저에만 돌아가고 저장 · 캐시되지 않는다.
    다른 사이트의 브라우저 호출은 Next 의 서버 액션 Origin 검사가 막지만 직접 호출은 막지 못한다 — 인증 · 속도 제한이 없다.
    앞단이 원래 Host 를 넘기지 않아도 받도록 이 스토어 자신의 호스트(빌드 env `NEXT_PUBLIC_SITE_URL` · `LOCALE_HOSTS`)만 `serverActions.allowedOrigins` 로 허용한다(#834, `deploy.md` §8). 앞단(Nginx)의 `/preview/*` POST 속도 제한은 배포 구성(#197) 후속이다.
  - 서버 액션 인자가 BE 응답 전체라서 BE 상한을 꽉 채우면(섹션 50, 룩 10개 × 상품 카드 20개) Next 기본 `serverActions.bodySizeLimit` 1MB 에 가까워질 수 있다.
    실제 운영 규모에서는 문제없고, 넘으면 iframe 이 실패 문구를 보인다(설정은 바꾸지 않았다).
- **배포는 두 앱을 함께 한다** — 미리보기 메시지가 `cf:main-preview:draft`(편집 상태)에서 `cf:main-preview:display`(BE 응답)로 바뀌었다(#71 · #340 전환).
  어드민과 스토어프론트를 함께 배포해야 하고, 한쪽만 배포하면 받는 쪽이 모르는 메시지를 버려 미리보기가 "기다리는 중" 문구에 오류 없이 멈춘다.
- **오류**(`previewFailure`) — 어떤 실패든 마지막으로 그린 미리보기를 그대로 두고 패널에 안내한다. 열린 폼 값은 검증 없이 보내므로 400 이 자주 난다.
  - 400 — "입력값을 확인해 주세요" + `fieldErrors` 의 `sections[i]` 로 섹션 위치 · 제목과 칸 문구(저장과 같은 코드별 문구)를 줄마다 보인다. 섹션 규칙 오류(`PRODUCT_047~053` · 룩 참조 `DISPLAY_001~002`)는 어느 섹션인지 응답에 없어 코드별 문구만 보인다. 다시 시도 버튼은 없다(칸을 고치면 다시 부른다).
  - 401 — 저장 401 처럼 폼을 지키고 새 탭에서 다시 로그인하라고 안내한다(로그인 화면으로 보내면 열린 폼 값이 사라진다). 403 — 권한 안내.
  - 503 `PRODUCT_055` · 400 `PRODUCT_054` — 미리보기용 미디어 저장소 안내(저장은 하지 않았다고 알린다, 저장용 문구와 따로다). 055 는 설정을 고친 뒤 입력을 바꾸지 않고 다시 그릴 수 있게 "다시 시도" 를 두고, 054 는 그 미디어 주소가 바뀌어야 풀려 두지 않는다 —
    054 문구는 섹션의 이미지 주소(운영자가 넣는 주소, #71)를 먼저 확인하라고 안내한다(`PREVIEW_MEDIA_URL`).
    미디어 공개 주소(`STORAGE_PUBLIC_BASE_URL`)가 없는 환경이나 공개 주소를 바꾼 뒤에는 미디어 섹션이 하나라도 있으면 BE 가 숨김 섹션까지 다시 검사해 미리보기가 그려지지 않는다.
  - 그 밖(503 · 연결 실패 · 5xx · 모양이 다른 응답)과 429 는 "다시 시도" 버튼을 둔다. 429 는 `Retry-After`(없으면 3초, 1 ~ 60초) 동안 그 버튼을 막는다.
  - 오류 안내의 섹션 제목은 20자에서 줄이고 말줄임표를 붙인다.
- **패널 연결은 `createPreviewSession` 이다** — 로더 · 실패 안내 · iframe 전송을 묶은 작은 컨트롤러라 DOM 없이 테스트한다(준비 전에는 보내지 않음 · 실패하면 마지막 성공 응답을 두고 다시 보내지 않음 · 다시 시도 · 닫으면 취소). `PreviewPanel` 은 이벤트를 넘기기만 한다.
- **캐시** — 초안은 공개 전시 데이터 캐시(60초)를 지나지 않는다. BE 응답은 `no-store` 다. 저장하지 않으면 실제 메인은 그대로다.
- **iframe 허용** — proxy 가 `/[locale]/preview/*` 에만 `Content-Security-Policy: frame-ancestors <ADMIN_ORIGIN>` 을 붙인다(`previewFramePolicy`).
  `ADMIN_ORIGIN` 이 없으면 개발은 `http://localhost:3001`, 운영은 `'none'` 이다. 페이지는 `noindex` 다. 다른 경로는 같은 출처만 감쌀 수 있다(§2 클릭재킹, #345).
- 어드민 iframe 은 `sandbox="allow-scripts allow-same-origin"` 이라 미리보기 안 링크가 어드민 창을 옮기지 못한다. 미리보기 블록 안의 링크 · 버튼은 누르지 않는다
  (`MainPreview` 가 클릭을 막는다 — 실제 페이지 이동 · 장바구니 담기 방지). 머리글 · 바닥글(레이아웃)의 링크는 iframe 안에서 그 페이지로 옮겨 간다.
- 어드민은 기본 언어(국문) 미리보기만 연다. 영문 메인 미리보기는 `/en/preview/main` 이 있지만 어드민에 고르는 칸이 없다.

## 11. 약관 · 개인정보처리방침 공개 페이지 (`/terms` · `/privacy`, #570 · BE #569)

operations-service 공개 API `GET /api/v1/store/legal-documents/{type}?locale=` · `/{type}/revisions/{n}?locale=`(익명, 계약 정본 `backend/docs/store-legal-guide.md`)를 서버 컴포넌트에서 읽는다.
코드는 `lib/legal/`(`document.ts` 계약 · 주소 · 날짜, `load.ts` 조회), `components/legal/`(`LegalPage` · `LegalDocumentView`) 다. 푸터 링크는 브랜드 설정 `footerLinks`(개인정보처리방침은 `emphasis` 로 굵게 구별)다.

- **실제 게시본만** — 현재 게시본, `?revision=N` 이면 그 번호의 지난 게시본이다. 게시하지 않은 초안 번호 · 미게시 · 없는 언어는 BE 가 404 를 주고, 화면은 "게시된 문서 없음" · "게시된 적 없는 버전" 만 알린다.
  **다른 언어로 대신 보이거나 문서를 만들어 채우지 않는다.** 언어는 스토어 언어(`locale` query)다.
- **이전 게시본 고르기** — 공개 API 에 지난 게시본 목록이 없어 번호를 입력받는 GET 폼(`?revision=`, JS 없이 동작)이다. 번호는 1 이상 정수만 읽고(`parseRevision`), 아니면 현재 게시본이다.
- **HTML 을 실행하지 않는다** — 제목 · 본문은 React 텍스트로만 그리고(`whitespace-pre-wrap`) `dangerouslySetInnerHTML` · `@cf/sanitize` 를 쓰지 않는다.
- **캐시 · 게시 직후 갱신** — 데이터 캐시를 쓰지 않는다(`cache: 'no-store'`, 토큰 없이 `anonymous`). BE 가 `no-store` 를 주고 본문 · 버전을 BFF · 브라우저 · 중간 캐시에 두지 말라고 정했기 때문이다.
  화면도 요청마다 그리므로(레이아웃이 세션 쿠키를 읽는다) **게시 직후 다음 요청부터 새 게시본**이 보인다 — 재검증 태그 · 시간이 필요 없다. 메타데이터와 본문은 `react` `cache` 로 한 번만 부른다.
- **검색** — 정식 주소는 현재 게시본(`/terms`) 하나다. 이전 게시본 · 게시본 없음 · 실패 화면은 `noindex` 다.
- 남은 것: 공개 지난 게시본 목록(번호 고르기 대신 목록) — BE 공개 API 가 생기면 바꾼다.

## 12. 방문 분석 수집 (#227 · BE #226)

상품 상세 조회와 페이지 조회·체류를 BE 방문 분석(`POST /api/v1/analytics/events`, 계약 정본 `backend/docs/visit-analytics.md` "#227 소비 계약")에 한 건씩 보낸다.
**명시적으로 동의한 뒤에만** 보낸다. 코드는 `lib/analytics/`(`consent.ts` 동의 · `product-view.ts` 상품 조회 · `page-activity.ts` 페이지 조회·체류), `components/analytics/`(배너 · 푸터 버튼 · 추적기)다.

- **켜기 플래그(기본 꺼짐)** — 서버 런타임 env `VISIT_ANALYTICS_ENABLED`(`lib/env.ts` `visitAnalyticsEnabled`). **정확히 `true` 일 때만 켜고** `TRUE` · `1` · 빈 값 · 없음은 모두 꺼짐이다.
  NEXT_PUBLIC 이 아니라 번들에 박히지 않고, 재빌드 없이 컨테이너 env 를 바꿔 재시작하면 켜고 끈다(`deploy.md` §2). BE `visit-analytics.enabled` 와 짝이며,
  **켜기 전에 개인정보처리방침의 방문 분석 항목과 운영 동의 · 보존 정책을 확인한다.** 꺼져 있으면:
  - 서버(레이아웃 · 상품 상세)가 플래그를 읽어 배너·페이지 추적기(`VisitAnalyticsConsent`) · 푸터 "방문 분석 설정"(`SiteFooter` `analyticsEnabled`) · 조회 전송(`VisitAnalyticsProductView`)을 **아예 그리지 않는다**.
    클라이언트에는 env 를 넘기지 않는다 — 그리느냐는 서버가 정한다.
  - BFF 수집 경로는 아무것도 보지 않고 게이트웨이를 부르지 않은 채 204 다(`createAnalyticsEventHandler` 의 `enabled`).
  - 이미 저장된 동의 쿠키는 건드리지 않는다(다시 켜면 그 선택을 그대로 따른다).
  - 로컬에서 켜려면 `apps/storefront/.env.local` 에 `VISIT_ANALYTICS_ENABLED=true` 를 두고 `pnpm dev` 를 다시 띄운다(BE 도 operations-service 에 `VISIT_ANALYTICS_ENABLED=true`).

- **동의 저장** — 1st-party 쿠키 `cf_analytics_consent=granted-v2|granted-v3|denied` 하나, `Max-Age` 1년(운영 기본값, 해마다 다시 묻는다) · `Path=/` · `SameSite=Lax` · https 면 `Secure`.
  방문자 식별자 · 시각 · 회원 정보는 두지 않는다. 화면이 읽고 쓰는 선택 값이라 httpOnly 가 아니다. 접근은 모두 try/catch 이고 읽지 못하면 "고르지 않음"(보내지 않음)이다.
  쿠키가 막혀 **허용 범위를 저장하지 못하면** 배너를 닫지 않고 저장 실패를 알린다. 새 허용 범위는 저장을 확인한 뒤 적용한다. "허용 안 함" 은 저장하지 못해도 이 화면에서는 따르고 닫는다.
  저장된 선택만 같은 출처의 탭에 알린다. 철회 알림을 받으면 이전 측정을 버리고 현재 쿠키를 다시 읽는다. 채널이 막혔거나 알림을 놓치면 포커스·가시성 복귀 및 전송 직전의 쿠키 확인이 작동한다.
  탭 복귀 때 허용 쿠키가 사라져 있으면 다시 묻는다. 호스트 방식 언어(`LOCALE_HOSTS`)는 호스트마다 따로 묻는다(쿠키 Domain 을 넓히지 않는다).
- **문구** — 저장 기준으로 사실만 쓴다: 페이지 종류·본 상품·체류를 기록한다. 원본 주소와 개인 식별 정보는 저장하지 않는다(BE 는 IP · User-Agent · 회원 id 를 거르는 데만 쓰고 저장하지 않는다). BE 처리가 바뀌면 사전 문구도 바꾼다.
- **배너** — 고르기 전 · 푸터 "방문 분석 설정" 으로 다시 열었을 때만 보인다(서버 렌더에는 없다 — hydration 뒤 쿠키를 읽고 나타난다). `role="region"` + 이름, 한 문장 설명 · `/privacy` 링크 ·
  같은 모양의 "허용" · "허용 안 함". 모바일은 푸터 바로 위 흐름대로 놓여 하단 고정 구매 · 필터 바를 가리지 않고, PC(`lg`)만 왼쪽 아래에 떠 있다. 메인 전시 미리보기(`/preview`)에는 배너 · 설정 버튼을 두지 않는다.
  고르면 사라지고 포커스가 배너 안에 있었으면 푸터 설정 버튼으로 옮긴다(`preventScroll`). 다시 열면 배너로 포커스를 옮긴다.
  - **의도한 대가(배치는 사용자 결정 대기)** — 모바일 배너는 hydration 뒤 흐름에 끼어들어 그 아래(푸터)를 밀어내는 레이아웃 이동이 있다. 보통 첫 화면 밖(본문 끝)이라 CLS 에 거의 잡히지 않지만,
    본문이 짧은 화면에서는 보일 수 있다. 또 첫 화면에 띄우지 않아 끝까지 내린 방문자만 보게 되므로 **동의율이 낮을 것**이다 — 고정 바를 가리지 않는 쪽을 택한 결과다.
- **푸터 설정 버튼** — 푸터 위쪽 고객 안내 목록의 마지막 항목이다(`aria-expanded` · `aria-controls` 로 배너를 가리킨다). 푸터 맨 아래(저작권 줄)에 두면 모바일 하단 고정 바(구매 · 필터)가
  화면 아래를 덮어 끝까지 내려도 가린다. 고정 바가 있는 화면만 푸터 아래 여백을 늘리는 방법은 바마다 표시 · 높이 · safe-area 를 맞춰야 해서, 버튼을 위로 옮기는 쪽이 단순하고 확실하다.
  배너에서 고른 뒤 포커스를 받을 때도 이 버튼은 푸터 첫 묶음이라 사라진 배너 자리로 올라와 보이고 고정 바에 가리지 않는다.
- **보내는 때** — 상세 화면(`ProductViewTracker`)이 동의 상태면 화면이 그려진 뒤 한가할 때(`requestIdleCallback`, 늦어도 2초 · 없으면 짧은 타이머) 한 번 보낸다.
  조회 한 번에 UUID v4 하나 — 같은 상품의 다시 렌더 · StrictMode 이중 effect 는 ref 의 같은 칸으로 한 번만 나간다. 보내기 직전에 쿠키를 다시 읽어 **철회(다른 탭 포함)하면 다음 전송부터 멈춘다.**
  상세에서 처음 동의하면 그 조회를 그때 보낸다. 한가해지기 전에 화면을 떠나면 보내지 않는다. 상품 id 는 양의 64비트 정수 문자열일 때만 보낸다.
- **전송** — `navigator.sendBeacon`(Blob `text/plain;charset=UTF-8`)을 먼저, 없거나 큐에 넣지 못하면 `fetch(..., { keepalive: true })`(`application/json`). 응답 · 실패는 보지 않고 재시도하지 않는다.
- **전용 BFF 경로** `app/api/v1/analytics/events`(`createAnalyticsEventHandler`) — 일반 프록시보다 구체적인 경로라 먼저 잡힌다. 같은 출처만(§2 CSRF), 클라이언트 IP 덮어쓰기(§2), Cookie 미전달, access 쿠키 → Bearer, Set-Cookie 버림은 일반 프록시와 같고,
  **User-Agent 를 이 경로에서만 넘긴다**(BE 가 크롤러를 거른다 — 공용 `FORWARD_REQUEST_HEADERS` 는 그대로다). 본문은 json · text/plain, 압축 없이, UTF-8 바이트로 1KiB 까지
  (Content-Length 가 넘으면 읽기 전에, 아니면 읽다가 넘는 순간 끊고 413 `BFF_005` · 형식은 415 `BFF_004` · 읽다 끊기면 400 `BFF_006`, 모두 게이트웨이를 부르지 않는다). POST 만 내보내 다른 메서드는 Next 가 405 다.
  **회원 조회를 비회원 조회로 바꿔 보내지 않는다** — BE 는 회원 요청의 access 토큰으로 운영자 계정 조회를 거른다. 그래서 재발급하지 않고(수집은 permitAll, beacon 은 새 쿠키를 받을 흐름이 아니다)
  **access 쿠키 없이 refresh 쿠키만 있거나, 토큰을 붙였는데 401 이면 게이트웨이로 (다시) 보내지 않고 204 로 끝낸다.** 토큰 없이 다시 보내면 운영자 거르기가 빠져 운영자 조회가 섞일 수 있다
  — 그 회원 조회 하나를 잃는 쪽을 택한다(집계 정확도보다 섞이지 않는 쪽). 인증 쿠키가 아예 없는 요청만 비회원으로 보낸다. 응답은 상태 그대로(204 는 본문 없이)다.
- **페이지 조회·체류** — 기본 또는 유입 범위의 허용 쿠키(`granted-v2` · `granted-v3`)를 확인한 뒤에만 `PageActivityTracker`를 시작한다. 상품 조회만 허용한 예전 `granted`는 다시 묻고 `denied`는 유지한다.
  - 경로는 전환을 구분하고 고정된 페이지 종류를 확인하는 데만 사용한다. 미리보기 · 로그인 콜백 · 새 비밀번호 화면(§3-3)은 제외한다. 원본 주소·쿼리·국가·회원 식별자는 보내지 않는다.
  - 탭의 첫 전송 시도만 `landing=true`로 표시한다. 탭 저장소에는 확인 가능한 불리언 표식 하나만 둔다. 저장소가 막혔으면 유입을 추정하지 않는다.
  - 화면이 보이고 연결된 동안 한가할 때 조회를 보낸다. 그 시점부터 첫 숨김 · 이탈 · 경로 전환까지의 가시 시간을 초 단위(최대 1800초)로 한 번 보낸다. 1초 미만은 건너뛴다.
    숨김·오프라인이 발생하면 예약을 취소한다. 오프라인 이후 체류 표본은 버리고, 복귀 때 현재 화면이 아직 조회를 보내지 않았고 동의가 유효할 때만 예약한다.
  - 조회와 체류에는 서로 다른 UUID v4를 쓴다. 같은 출처 BFF에 `fetch` keepalive 및 `referrerPolicy: 'origin'`으로 Referer에는 출처만 넣어 보내고 응답 실패는 재시도하지 않는다. 상품 조회는 기존 전송을 유지한다.
- **선택 유입 집계** — 기본 허용(`granted-v2`)은 페이지 종류·상품·체류에만 적용한다. 승인 목록이 있을 때 배너에서 유입을 별도로 선택하고 저장까지 확인하면 `granted-v3`로 기록한다. 유입을 선택하지 않고 다시 허용하면 기본 범위로 돌아간다. 저장 실패 시 이 화면에서는 유입 범위 철회를 따른다.
  - 서버 런타임 키 `VISIT_ANALYTICS_ATTRIBUTION_ALLOWLIST`의 기본값은 빈 목록이다. 배포 설정과 운영 값은 별도 검토 대상이다. JSON 객체의 `hosts`는 승인된 외부 호스트 문자열 배열이고, `campaigns`는 `utmSource`, `utmMedium`, `utmCampaign` 세 소문자 필드가 있는 승인 조합 배열이다. 빈 목록인 범위는 브라우저 입력을 읽지 않는다.
  - 동의가 유효한 탭의 첫 `landing=true` 페이지 조회에서만 평가한다. 유입 호스트는 외부 HTTP(S) referrer의 호스트명과 정확히 일치할 때, 캠페인은 세 승인 UTM 값 조합이 각각 한 번 나타날 때만 보내며 기본·언어별 스토어 호스트는 제외한다. 원본 주소·쿼리·referrer 및 캠페인 입력을 저장하지 않는다. SPA 경로에서 문서 최초 referrer를 읽으며 이전 유입을 재구성하지 않는다.
  - 확정할 수 없는 필드는 생략하며, BE의 출처 미입력 집계에는 유입 범위 미동의도 포함된다. 운영 활성화 전 승인 목록, 개인정보처리방침과 수집 한도를 확인한다.
