# Frontend Local Run Guide

## 1. 준비

- Node 24 (`frontend/.nvmrc`): `nvm use` (없으면 `nvm install`)
- pnpm 10.30.3: `corepack enable` 이면 `packageManager` 버전을 자동으로 쓴다

```bash
cd frontend
pnpm install
```

`Ignored build scripts: unrs-resolver` 경고는 무시해도 된다(ESLint import resolver 의 선택적 네이티브 빌드다).

## 2. 환경변수

키 목록은 `frontend/.env.example`. 기본값으로 로컬에서 그대로 뜬다. 바꿀 때만 앱 디렉터리에 `.env.local` 을 만든다
(예: `apps/storefront/.env.local` 에 `GATEWAY_URL=http://localhost:8000`). `.env.local` 은 커밋되지 않는다.

메인 전시 미리보기(#71)는 어드민(:3001)이 스토어프론트(:3000) `/preview/main` 을 iframe 으로 연다. 개발에서는 두 origin(`ADMIN_ORIGIN` · `STOREFRONT_ORIGIN`)이
기본값이라 따로 넣지 않는다. 포트를 바꿔 띄우면 두 값을 짝으로 넣는다.

영문 스토어는 `http://localhost:3000/en` 이다. 호스트 방식(`LOCALE_HOSTS=en=en.localhost`)을 로컬에서 보려면 `http://en.localhost:3000` 으로 연다(`*.localhost` 는 브라우저가 자기 자신으로 푼다).

### 회원 고객 상담 위젯 (#223)

스토어프론트 런타임에 구성하는 `STOREFRONT_SUPPORT_WIDGET_ENABLED`는 정확히 `true`일 때 회원에게 위젯을 표시한다. 기본값은 꺼짐이다.
비회원에게도 열려면 `STOREFRONT_SUPPORT_GUEST_ENABLED`가 더 필요하다. 위젯 플래그와 **둘 다** `true`여야 하며 기본값은 꺼짐이다. 꺼져 있으면 비로그인 화면에는 위젯이 없고 고객센터에 로그인 링크만 보인다.
개발에서 켜려면 `apps/storefront/.env.local`에 값을 지정하고 앱을 재시작한다. 이력과 상담 상태는 위젯에서 새로고침할 수 있다.
상담 쓰기에는 게이트웨이의 `support-write` 정책이 필요하다. 로컬에서도 Redis와 클라이언트 IP 해석이 준비되어야 한다.
회원 대상 미리보기에서 위젯을 다시 열면 진행 중인 대화의 이력이 복원된다.
고객센터의 국문·영문 배송 기간 또는 교환·반품 안내가 게시되어 있으면 각 안내에서 기존 상담 위젯을 열 수 있다. 닫으면 문의 버튼에 초점이 돌아간다.
로그인 전에는 해당 안내의 위치만 로그인 복귀 주소에 포함한다. 로그인 뒤 안내 제목에 키보드 초점이 오며, 검색어는 복귀 주소에 싣지 않는다.
국문·영문 빠른 문의에서 사이즈·교환/환불·주문을 고르면 빈 메시지 칸에 예시를 넣는다. 고객이 내용을 확인하고 보내기를 눌러야 상담에 기록된다.
배송은 조회 요청 없이 주문 내역에서 확인할 수 있는 방법을 안내한다. 주문 내역 링크로 이동하면 상담 창을 닫으며 링크는 미리 읽지 않는다.
메시지 저장 응답을 받은 뒤 접수를 알리고 기존 상담 상태와 마지막 커서 이후 메시지를 읽어 자동 이관과 답장을 반영한다. 저장 뒤 조회에 실패하면 메시지 접수는 유지하고 새로고침을 안내한다.
메시지는 항상 `includeFaqAnswer: true`로 보낸다. BE에서 FAQ 자동 답변(`support.ai.enabled`)을 켜면 전송 응답의 답변을 자동 답변 말풍선으로, 고정 안내를 상태 문구로 보인다. 끄면 접수 안내만 보인다. FAQ 답변은 같은 순번으로 이력 조회에도 있어 창을 다시 열거나 새로고침해도 남고, 고정 안내는 전송 응답에만 있어 사라진다. 실시간 상담에서 응답을 기다리는 중 탭을 벗어나면 전송 요청이 끊겨 접수 여부를 응답으로 확인하지 못하므로, 돌아왔을 때 같은 내용을 다시 보내도록 안내하고 자동으로 재전송하지 않는다.
자동 상담의 마지막 메시지가 자동 답변이면 `해결됐어요(상담 종료)`로 상담을 끝낼 수 있다. 상담이 이미 바뀌었거나 마지막 답변이 아니라는 409를 받으면 요청을 반복하지 않고 현재 상태를 다시 읽는다.
BE에서 상담 영업시간(`store.support.business-hours`)을 켜면 상담원 대기 문구에 상담 시간 안내를 덧붙인다. 시각은 고객 브라우저의 시간대로 보이고 시간대 이름을 함께 적는다. 화면에 영업시간 값을 두지 않는다.
비회원 상담을 켜면 로그인하지 않은 고객도 같은 위젯으로 자동 상담을 한다. 창을 열 때 자격 발급(`POST /api/v1/support/guest-sessions`) 뒤 상담을 연다. 로컬 게이트웨이에는 `support-write`와 `support-guest-session` 정책이 모두 필요하다.
상담원 연결 요청, 주문 빠른 문의, 배송 안내, 주문 내역 링크는 보이지 않고 로그인 안내로 대신한다. 로그인하면 비회원 대화는 이어지지 않는다. `이 기기에서 대화 지우기`는 브라우저의 자격과 화면만 비우며 서버의 상담 기록은 지우지 않는다. 동작은 [아키텍처](architecture.md#비회원-상담-화면-223)를 따른다.
종료되거나 해결된 대화의 내역 재진입, 위젯 안의 FAQ 검색은 후속 범위다.

실시간 갱신을 로컬에서 검증하려면 같은 출처의 `/ws/v1/support` 업그레이드를 개발 게이트웨이로 보내는 앞단과 BE 허용 Origin을 먼저 구성한다. 위젯 플래그와 `STOREFRONT_SUPPORT_REALTIME_ENABLED=true`를 함께 설정한다. 일반 `next dev`에는 WebSocket 중계가 없으므로 앞단이 없는 환경에서는 실시간 플래그를 끄고 수동 새로고침을 사용한다. 운영 조건은 [배포 문서](deploy.md#회원-상담-websocket-223)를 따른다.

실시간 상담 중 탭이 비활성화되면 이력과 입력을 숨긴다. 탭으로 돌아오면 REST로 소유권과 이력을 확인한 뒤 복원하고, 일시 실패 시 자동 재시도와 `다시 시도`를 제공한다. 읽기 재시도는 `Retry-After`를 지킨다. 모달에 초점이 있는 입력이나 재시도 버튼이 숨겨지면 닫기 버튼으로 초점을 옮긴다.

실시간 상담에서 BE가 답변 조각을 보내면 완성 전 문장을 `자동 답변 (작성 중)` 말풍선으로 보인다. BE 설정의 기본값은 꺼짐이며 프런트 플래그는 따로 없다. 동작은 [아키텍처](architecture.md#작성-중인-자동-답변-223)를 따른다.

## 3. 실행

```bash
pnpm dev                              # storefront :3000 + admin :3001
pnpm --filter @cf/storefront dev      # 하나만
```

| 주소 | 기대 |
|------|------|
| `http://localhost:3000` | 브랜드명과 게이트웨이 상태 |
| `http://localhost:3000/api/health` | `{"app":"UP","gateway":"UP"}` (게이트웨이가 없으면 503 + `DOWN`) |
| `http://localhost:3001/api/health` | 같음 |

## 4. 게이트웨이와 함께

게이트웨이는 DB · Redis 없이 뜬다 (`backend/docs/local-run-guide.md`).

```bash
cd backend
./gradlew :cloud:service-discovery:bootRun   # 8761
./gradlew :cloud:api-gateway:bootRun         # 8000
```

BFF 구조라 브라우저가 게이트웨이를 직접 부르지 않는다. 게이트웨이 CORS 설정은 로컬 개발에 영향이 없다.

소셜 로그인(카카오 · 네이버)을 로컬에서 보려면 BE env 와 제공자 콘솔의 콜백 주소를 스토어프론트 콜백 경로로 맞춘다 —
**redirect URI = `<스토어프론트 origin>/login/oauth/{provider}`**(예: `KAKAO_REDIRECT_URI=http://localhost:3000/login/oauth/kakao`,
`NAVER_REDIRECT_URI=http://localhost:3000/login/oauth/naver`). 기본 언어 경로 하나만 등록한다 — 영문 스토어에서 시작한 흐름은 콜백이 `/en/...` 으로 넘긴다(`architecture.md` §3-1).

고객 비밀번호 재설정 메일의 링크 주소는 BE env `AUTH_CUSTOMER_PASSWORD_RESET_URL` 하나다 — **스토어프론트 origin + `/password-reset`**(기본 언어 경로, `architecture.md` §3-3).
켜는 순서와 나머지 키는 `backend/service/auth-service/docs/customer-password-reset.md` 가 정본이다.

결제(#27)를 로컬에서 보려면 토스페이먼츠 개발자센터의 **결제위젯 연동 키**(테스트 클라이언트 키 `test_gck_…`)를 `apps/storefront/.env.local` 의
`NEXT_PUBLIC_TOSS_CLIENT_KEY` 에 넣고 dev 서버를 다시 띄운다(빌드 시점 값이라 실행 중에 바꿔도 반영되지 않는다). 짝인 시크릿 키(`test_gsk_…`)는 BE payment-service 의
`TOSS_SECRET_KEY` 이고 local 프로파일은 결제 게이트(`payment.enabled`)가 켜져 있다(`backend/docs/payment-guide.md` §2 · §3-4). 키 값은 커밋 · 로그 · 이슈에 쓰지 않는다.
결제창 인증 뒤 토스가 `<origin>/checkout/payment/success` · `/fail` 로 돌려보낸다 — 지금 연 origin 그대로라 콘솔에 따로 등록하지 않는다.

## 5. 검사

```bash
pnpm format:check && pnpm lint && pnpm typecheck && pnpm test && pnpm build
```
