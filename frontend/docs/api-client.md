# API Client Guide

백엔드 계약 정본은 `backend/docs/api-design-guide.md` §2 · §4 · §6 이다. 이 문서는 프론트에서 그것을 다루는 법이다.

## 1. 호출

| 어디서 | 무엇으로 |
|--------|----------|
| Client Component | `apiFetch<T>('/api/v1/...', { method, json, idempotencyKey })` (`@cf/api-client`) |
| Client Component(SSE) | `readEventStream('/api/v1/...', { signal, onOpen, onEvent })` (`@cf/api-client`) — 실패는 `ApiError`, 끊기면 호출자가 다시 연다(`architecture.md` §2 SSE 중계) |
| Server Component | `serverFetch<T>('/api/v1/...')` (앱의 `src/lib/server-api.ts`) |
| route handler | `@cf/api-client/server` 의 함수 |

`@cf/api-client/server` 는 클라이언트 컴포넌트에서 import 하지 않는다.

- `serverFetch` 는 기본으로 access 쿠키를 Bearer 로 싣고 캐시하지 않는다(`cache: 'no-store'`).
- **공개 · 사용자 무관 조회를 캐시할 때만** 셋째 인자 `{ anonymous: true }` 로 토큰을 빼고 `init` 에 `cache: 'force-cache'` + `next.revalidate` 를 준다.
  Next 데이터 캐시는 헤더까지 키로 써서 토큰을 실으면 사용자마다 갈린다. 지금 쓰는 곳은 메인 전시(60초, `architecture.md` §10)뿐이다.
  재검증 시간은 BE 응답의 `Cache-Control: max-age` 와 맞춘다. 회원 API 에는 쓰지 않는다.
- **토큰을 싣는 공개 조회에는** 셋째 인자 `{ publicRead: true }` 를 준다(스토어프론트, #1941). 게이트웨이는 공개 경로여도 막히거나 만료된 토큰을
  401 로 거절하므로, 그 쿠키가 남은 기기에서도 화면이 비회원과 같게 보이도록 GET 의 401 에만 토큰 없이 한 번 다시 부른다. 다시 부른 결과(성공 · 실패)를 그대로 쓴다.
  회원에 따라 답이 달라지는 조회에는 쓰지 않는다 — 401 을 그대로 올려야 로그아웃 상태의 답이 회원 정보처럼 보이지 않는다.
  서버 화면은 쿠키를 지울 수 없다. 브라우저의 다음 BFF 요청이 401 이고 재발급이 거절되거나 refresh 쿠키가 없으면 BFF 가 지운다(`architecture.md` §2).

## 2. 성공

- `dataBody` 를 그대로 돌려준다. 선택적 하위 리소스 부재는 `null` 이 정상이다.
- `204 No Content` 는 `null` 이다.
- 목록 타입: 스토어프론트 `SliceResponse<T>`, 어드민 `PageResponse<T>`(page 는 0 부터, 화면은 +1).

## 3. 실패 — `ApiError`

`kind` · `status` · `code`(resultCode) · `message` · `fieldErrors` 를 갖는다. 판정은 위에서부터 먼저 맞는 것이다.

| kind | 조건 | 화면 기본 처리 |
|------|------|----------------|
| `network` | fetch 자체 실패 | 일시 오류 안내 |
| `invalidResponse` | 봉투가 아닌 응답 | 일시 오류 안내 |
| `validation` | `fieldErrors` 가 비어 있지 않다 | `messagesFor(error, field)` 로 필드별 표시 |
| `unauthorized` | 401 (BFF 재발급까지 실패) | 로그인 이동. 비회원 상담의 `GUEST_SESSION_001`(#223)은 로그인이 아니라 자격을 다시 발급한다 — `cf_gs` 는 BFF 가 이미 지웠다(`architecture.md` §2 "비회원 상담 화면") |
| `forbidden` | 403 | 권한 없음 안내 |
| `notFound` | 404 | not-found |
| `conflict` | 409 (같은 멱등 키 처리 중, 비회원 상담 동시 요청 `GUEST_SESSION_004`) | 잠시 후 결과 조회 |
| `unknownOutcome` | 502 · 504 | **쓰기는 자동 재시도 금지.** 같은 키로 재시도하거나 조회 |
| `unavailable` | 503 | 잠시 후 재시도 안내 |
| `rateLimited` | 429 (`GATEWAY_006` 등 요청 제한) | 안내 + 같은 버튼을 `retryAfterSec` 동안 막는다 (§3-1). 자동 재시도 금지 |
| `server` | 그 밖 | `message` 표시 |

회원 상담의 연결용 1회 티켓 발급(#223)은 예외다. 소켓을 다시 열 때마다 `Retry-After`와 제한된 백오프를 지켜 발급하되, 메시지 송신과 이관 요청은 자동으로 재전송하지 않는다.
비회원 상담의 읽기(GET)와 상담 열기(`POST /support/conversations`, 열린 대화를 돌려주거나 만든다)가 409 `GUEST_SESSION_004` 면 약 250ms 뒤 한 번만 다시 보낸다.

- `message` 는 서버 `resultMessage` 가 있으면 그것, 없으면 kind 별 기본 문구다.
  단 서버 문구가 기술 용어인 공통 코드(`TECHNICAL_MESSAGE_CODES` — 경로 없음 `COMMON_001` · `GATEWAY_001` · `BFF_001`,
  `COMMON_002` 메서드 · `COMMON_003` 본문 형식)는 kind 기본 문구로 바꾼다(#902). `code` 는 그대로라 코드 판정은 영향이 없다.
  화면이 `message` 를 그대로 보여도 고객 · 운영자에게 "경로" 같은 기술 문구가 나가지 않는다.
- 요청을 취소하면(`signal` abort) `ApiError` 가 아니라 취소 reason(기본 `AbortError`)이 그대로 던져진다.
  응답 본문을 읽는 중에 취소돼도 같다. 오류 안내를 띄우지 않는다.
- `retryAfterSec` 은 429 의 `Retry-After`(초)다. 헤더가 없거나 읽을 수 없으면 `null`, 429 가 아니면 항상 `null` 이다.
- BFF 자체 코드: `BFF_001`(404, `/api/v1` 밖 경로 · 전용 핸들러만 받는 경로 · 꺼진 기능), `BFF_002`(503, 게이트웨이 연결 실패·재발급 일시 장애·계약과 다른 토큰 응답·탈퇴 응답),
  `BFF_003`(403, 다른 origin 에서 온 쓰기 요청 — CSRF. 로그인한 브라우저의 비회원 상담 발급도 이 코드다). 방문 분석 전용 경로(`architecture.md` §12)만 `BFF_004`(415, json · text/plain 이 아니거나 압축 본문) ·
  `BFF_005`(413, 본문 1KiB 초과) · `BFF_006`(400, 본문을 읽다 끊김)을 더 쓴다 — 모두 게이트웨이를 부르지 않고 돌려준다.
  그 경로는 route 가 POST 만 내보내므로 다른 메서드는 핸들러에 닿지 않고 Next 가 405 로 답한다.
  게시 페이지 이미지 익명 중계(`architecture.md` §2 "익명 이미지 중계")만 `BFF_007`(502, 2xx 인데 허용 이미지 형식이 아니거나 3xx)을 더 쓴다.
  회원 탈퇴 실행(`architecture.md` §3-4)만 `BFF_008`(409, 화면이 보인 회원과 보낼 access 토큰의 회원이 다르거나 읽을 수 없음)을 더 쓴다. 탈퇴 요청은 게이트웨이로 가지 않는다.

### 3-1. 요청 제한 (429)

게이트웨이는 장바구니 · 주문 쓰기를 회원 단위로 제한하고, 넘으면 **429 `GATEWAY_006`** + `Retry-After`(초)를 준다
(정책·한도 정본은 `backend/docs/security-guide.md` §7-3). 요청은 서비스에 닿지 않았다.
auth 서비스도 로그인 · 회원가입 시도를 이메일 단위로 제한한다 — **429 `AUTH_040`**(로그인) · **`AUTH_041`**(가입) + `Retry-After`(#66 — 한도 · 절 번호는 #66 이 `backend/docs/security-guide.md` 에 적는 것이 정본).
고객 비밀번호 재설정은 메일 요청 · 새 비밀번호 제출 모두 **429 `AUTH_067`** + `Retry-After` 다(#1880, 정본 `backend/service/auth-service/docs/customer-password-reset.md`).

- BFF 는 429 를 그대로 넘긴다. 재발급 · 재시도 · 쿠키 변경을 하지 않는다 — 로그아웃되지 않는다.
  봉투를 다시 만드는 로그인 · 가입 · 비밀번호 재설정 · 회원 탈퇴 전용 핸들러도 `Retry-After` 를 함께 넘긴다(`relayFailure`, `architecture.md` §3).
- 토큰 없는 요청은 클라이언트 IP 로 센다(게이트웨이에서 켰을 때). 그래서 BFF 는 access 쿠키가 만료된 회원의 요청을 토큰 없이 보내지 않고
  **먼저 재발급**하며, 게이트웨이행 `X-Forwarded-For` 를 클라이언트 IP 한 값으로 덮어쓴다(`architecture.md` §2).
- 화면은 `message`(기본 "요청이 너무 많습니다. 잠시 후 다시 시도해 주세요.")를 보여 주고, 스토어프론트의
  `useRetryCooldown()`(`apps/storefront/src/lib/use-retry-cooldown.ts`)으로 **같은 버튼**을 `Retry-After` 동안 막는다.
  `Retry-After` 가 없으면 3초, 최소 1초 · 최대 60초다. 한도가 정책(장바구니 쓰기 · 주문 쓰기)마다 따로라서 훅도 버튼마다 하나다.
- **로그인 · 가입 · 비밀번호 재설정 · 간편 로그인 연결 화면**은 범용 실패 문구 대신 이유 + 남은 시간 안내를 보인다(`rateLimitText`, `apps/storefront/src/lib/auth/rate-limit.ts`).
  이유는 코드로 고르고(`AUTH_040` · `AUTH_041` · `AUTH_059` · `AUTH_067`, 그 밖은 일반 요청 제한), 남은 시간은 `Retry-After` 를 1분 이상이면 분으로 올려 보인다.
  버튼 쿨다운은 위 상한(60초)을 그대로 쓴다 — 안내 시간보다 짧을 수 있고, 다시 누르면 서버가 남은 시간을 다시 알려 준다.
  가입 직후 자동 로그인이 429 면 로그인 화면이 `useRetryCooldown({ retryAfterSec })` 로 쿨다운을 이어받는다.
- **어드민 로그인**은 `useLoginCooldown`(`apps/admin/src/lib/auth/use-login-cooldown.ts`)으로 `Retry-After` 창 전체(최대 1시간)를 막고
  버튼에 남은 시간을 센다(#407, `architecture.md` 어드민 로그인 · 세션).
- **자동 재시도하지 않는다.** 쿨다운이 끝나면 사용자가 다시 누른다. 주문하기는 다시 눌러도 같은 의도이므로 같은 멱등 키를 쓴다(§4).
- **장바구니 병합(로그인 직후 1회)이 429 면** 사용자를 막지 않는다. 안내 없이 넘어가고 비회원 장바구니를 지우지 않은 채
  다음 화면 진입 때 다시 시도한다(`CartMerge`, `architecture.md` §6).

## 4. 멱등 키

- 주문 생성·결제 승인·취소·환불은 `idempotencyKey` 를 보낸다.
- `createIdempotencyKey()` 로 "사용자 의도 한 번"(버튼 한 번)에 하나 만들고, 그 의도의 재시도에는 같은 키를 쓴다.
- 버튼은 요청 중 비활성화해 더블 클릭을 막는다.
- 같은 키로 다시 보낼 때는 **본문도 같아야 한다**(다르면 409). 그래서 키는 "본문 + 키" 묶음(시도)으로 들고, 본문이 바뀌면 새 키를 만든다.
  같은 키로 다시 보내는 것은 결과를 모르는 실패(5xx · 502/504 · 연결 실패)와 처리 중(409) · 429 뒤뿐이다. 그 밖의 4xx 뒤에는 새 키다.
  카페24 상세 이미지 작업 등록(#678)의 키는 결과를 다시 받는 키가 아니다. 진행 중인 같은 작업에 합류할 뿐이고, 그 작업이 끝난 뒤에는 같은 키도 새 작업을 만든다.
  그래서 결과를 모르면 작업 목록을 먼저 확인하게 한다(`architecture.md` §9 "카페24 상세 이미지").
  반영 등록의 본문에는 고른 이미지 목록도 든다. 결과 모름 뒤의 재전송만 같은 키 · 같은 목록이고, 429 뒤에는 확인 단계를 다시 거쳐 새 키를 쓴다.
  주문서의 예는 `nextAttempt` · `orderFailure`(`apps/storefront/src/lib/checkout/order.ts`, `architecture.md` §6-1)다.

## 5. 금액

- `Money = { amount, currency }`, amount 는 최소 화폐 단위 정수(KRW 원, USD 센트).
- 최소 단위 자릿수는 `currencyFractionDigits(code)`(Intl 표 — KRW 0, USD 2)다. 어드민 입력 칸은 `moneyToDecimalString` 으로 채우고 `parseMoneyInput(text, code)` 로
  읽는다 — 둘 다 글자로만 자릿수를 옮겨(부동소수 계산 없음) 왕복해도 같은 정수다. 셋 다 서버가 준 ISO 4217 코드면 `Currency`(KRW · USD) 밖의 통화도 받는다(어드민 추가 통화 가격, #20 B2).
  **자릿수의 정본은 BE `CurrencyCode` 다** — FE 는 지금 Intl 표를 쓰므로, 새 통화를 열기 전에 BE 의 최소 단위 자릿수와 Intl 값이 같은지 확인한다(다르면 서버가 자릿수를 내려 주게 바꾼다).
- 표시는 `formatMoney(money, locale)` 만 쓴다: 국문 스토어 KRW `129,000원`, 영문 스토어 KRW `₩129,000`, USD `$89.50`. 스토어프론트 클라이언트 컴포넌트는 `useFormatMoney()` 로 지금 언어를 넣는다.
- 회원 장바구니, 주문서, 결제의 합계·할인·배송비는 서버 값을 표시한다.
  비회원 장바구니는 화면 안내용 상품 예상 합계만 공개 SKU 단가와 로컬 수량으로 계산한다.
  예외: 어드민 반품 승인의 `expectedRefundAmount`(정책 환불액 − 차감액) — 서버가 다시 계산해 대조하는 확인 값이다(`architecture.md` 클레임 절).
