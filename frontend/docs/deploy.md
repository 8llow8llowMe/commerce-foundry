# Frontend Deploy Guide

스토어프론트 · 어드민을 컨테이너로 배포하는 규칙이다. PR 게이트는 GitHub Actions(`frontend-ci`), 머지 후 빌드 · 배포는
Jenkins 멀티브랜치 파이프라인이 맡는다(#199). **백엔드 규약을 그대로 따른다** — 이름 · 포트 키 · `.env.runtime` · compose 명령은
`backend/docs/deploy-guide.md`(#196), 브랜치 → 환경 · 라벨 게이트 · FORCE_DEPLOY · 승인은 `backend/docs/jenkins-cicd-guide.md`(#198)와 같다.
이 문서는 프론트가 다른 점과 프론트에만 있는 것을 적는다.

> **공개 저장소다.** 서버 주소 · 호스트 이름 · 도메인 · 포트 실값 · 서브넷 · 시크릿을 이 문서와 compose · Jenkinsfile 에 쓰지 않는다.
> Infra 등록(#197)에서 정할 값은 `⏳ #197` 로 표시했다. 값을 미리 지어 넣지 않는다.

## 1. 산출물 · 이름

| 항목 | 규칙 | storefront | admin |
|------|------|------------|-------|
| Dockerfile | `apps/<app>/<app>.Dockerfile` | `storefront.Dockerfile` | `admin.Dockerfile` |
| 빌드 컨텍스트 ignore | `apps/<app>/<app>.Dockerfile.dockerignore` | | |
| compose 파일 | `apps/<app>/docker-compose-<app>.yml` | | |
| compose 서비스 | `<app>-{dev\|prod}` | `storefront-dev` | `admin-dev` |
| 이미지 | `commerce-<app>:{dev\|prod}` | `commerce-storefront:dev` | `commerce-admin:dev` |
| 컨테이너 · compose 프로젝트 | `commerce-<app>-{dev\|prod}` (`-p` 로 반드시 준다) | `commerce-storefront-dev` | `commerce-admin-dev` |
| Jenkins 잡 · Script Path | `commerce-foundry-<app>` · `Jenkinsfile-<app>` | | |
| 배포 라벨 | `frontend-<app>` | `frontend-storefront` | `frontend-admin` |
| SSR 확인 경로 | Jenkinsfile 의 `smokePath` | `/` | `/login` |

- 두 앱 모두 `next.config.ts` 에 `output: 'standalone'` 이고, 추적 루트(`outputFileTracingRoot`)는 `frontend/` 다.
  번들 안 서버 진입점은 `apps/<app>/server.js` 다.
- **이미지 안에서 빌드하지 않는다.** 빌드 agent 가 만든 아래 세 경로만 담는다. 빌드 컨텍스트는 `frontend/`(배포 경로에서는 그 배치를 그대로 옮긴 디렉터리)이고,
  `<app>.Dockerfile.dockerignore` 가 이 세 경로 말고는 아무것도 보내지 않는다(소스 · `node_modules` · `.env*` 차단).
  - `apps/<app>/.next/standalone` → `/app`
  - `apps/<app>/.next/static` → `/app/apps/<app>/.next/static`
  - `apps/<app>/public` → `/app/apps/<app>/public` — 디렉터리가 없으면 COPY 가 실패하므로 파이프라인이 `mkdir -p` 한다.
- **이미지 이름은 dev · prod 가 같고 환경은 태그로 가른다.** `NEXT_PUBLIC_*` 가 박힌 번들이라 dev 이미지를 prod 로 쓰면 안 된다.
- 실행 사용자는 공식 node 이미지의 `node`(uid 1000)다. 코드는 root 소유(읽기 전용)이고 `.next/cache` 만 쓸 수 있다.
- 컨테이너 포트는 두 앱 모두 `3000`(`PORT`), `HOSTNAME=0.0.0.0` 이다. 호스트 포트는 compose 가 env 로 받는다(§3).

### 빌드 agent 와 배포 호스트의 조건

standalone 의 `node_modules` 에는 `sharp`(이미지 최적화) 네이티브 바이너리가 들어간다. 그냥 `pnpm install` 하면 **빌드 머신의 OS · CPU 것만** 받는다.

- 런타임 베이스는 glibc 계열 `node:24-bookworm-slim` 이다. 빌드 agent 도 glibc 리눅스여야 한다(alpine · macOS 빌드 산출물 금지).
  파이프라인이 빌드 전에 확인한다(Node 메이저 = `frontend/.nvmrc`, glibc).
- 배포 호스트는 dev backend-1 이 aarch64, prod backend-server 가 x86_64 다. 그래서 빌드는 `pnpm install --frozen-lockfile --os=linux --libc=glibc --cpu=x64 --cpu=arm64` 로
  **두 CPU 의 sharp(`@img/sharp-linux-<cpu>` · libvips)를 함께 받고**, Next 의 standalone 추적이 둘 다 담는다(묶음 +약 20MB).
  lockfile 에는 모든 플랫폼이 이미 있어 lockfile 은 바뀌지 않는다. CPU 목록은 `Jenkinsfile.frontend-common.groovy` 의 `sharpTargetCpus()` 다.
- 빌드 단계가 standalone 에 목록의 sharp 가 모두 있는지 확인하고, 배포 단계가 **배포 호스트 CPU 용 sharp 가 묶음에 있는지** 확인해 없으면 멈춘다.
  그래서 dev · prod · PR 모두 공용 x86_64 빌더(`buildAgentLabel` = `builder-frontend`)에서 돈다(#618).
  예전(#438)에는 빌드 머신 = 배포 호스트 아키텍처로 묶어 dev 를 backend-1 의 arm64 빌더(`builder-frontend-arm64`)에서 빌드했다.
  `buildAgentLabels`(환경별 빌더)는 선택 항목으로 남아 있다.
- 검증(2026-11-04): x86_64 빌더에서 storefront 를 위 플래그로 빌드한 standalone 을 backend-1 의 `node:24-bookworm-slim`(arm64)에서 띄워
  `require('sharp')` → libvips 8.18.7 로드 · webp 변환 성공. 빌드 메모리 피크 약 1.9GiB(빌더 상한 3Gi).
- 두 CPU의 패키지 실파일과 `/_next/image` 응답을 함께 재현하는 절차는 [대상 CPU 검증](#9-1-standalone의-대상-cpu와-이미지-최적화-검증)을 따른다.

### 어드민 호스트와 검색 차단 (#235)

어드민과 스토어프론트는 별도 HTTPS origin으로 배포한다. 브라우저는 각 앱의 같은 출처 BFF를 호출하며, 어드민 쿠키 `cf_admin_at`은 `Domain`을 지정하지 않아 어드민 호스트에만 설정된다. 운영 이미지는 `Secure`를 사용하고 쿠키는 `HttpOnly` · `SameSite=Lax`다. [운영 게이트웨이 CORS 범위](architecture.md#2-요청-흐름-bff)

어드민은 `apps/admin/public/robots.txt`를 그대로 배포한다. `GET /robots.txt`가 로그인 없이 HTTP 200으로 열리고 모든 사용자 에이전트에 `Disallow: /`를 안내하는지 확인한다. 어드민 페이지의 `noindex` 메타와 운영 프록시의 `X-Robots-Tag`도 확인한다. 접근 제어는 관리자 인증과 권한 검사에서 담당한다.

## 2. 환경변수 — 빌드 시점 vs 런타임

키 이름은 `frontend/.env.example` 이 정본이다. 실값은 Vault `kv/commerce-foundry/frontend/{dev,prod}/env` 에 있다 — **환경당 secret 하나**,
두 앱이 같이 쓴다. 백엔드 secret(`kv/commerce-foundry/backend/...`)과 나눠 프론트 잡이 백엔드 시크릿을 읽지 못하게 한다.
**Vault 키 이름 = 환경변수 이름 = compose 의 키 이름**이다.

| 키 | 앱 | 빌드 | 런타임(compose) | 비고 |
|----|----|:---:|:---:|------|
| `NEXT_PUBLIC_SITE_URL` | storefront | **필수** | - | 번들에 박힌다. 비면 canonical · hreflang 이 localhost 가 되므로 storefront 배포 빌드는 없으면 멈춘다. 이 호스트는 Server Action 허용 호스트로도 빌드에 박힌다(§8, #834) |
| `NEXT_PUBLIC_TOSS_CLIENT_KEY` | storefront | O | - | 결제위젯 클라이언트 키(`test_gck_` · `live_gck_`, 공개 키). 번들에 박힌다. 비면 결제 화면이 결제 불가 안내만 보인다 — 운영 결제 게이트(BE `payment.enabled`)가 닫혀 있는 동안은 필수 빌드 키(`buildRequiredKeys`)로 두지 않는다. dev 이미지는 `test_`, prod 이미지는 `live_` 키 |
| `LOCALE_HOSTS` | storefront | O | `:-` | proxy 가 읽는다. 빌드 · 실행에 같은 값. 호스트는 Server Action 허용 호스트로도 빌드에 박힌다(§8, #834) — 바꾸면 재시작이 아니라 다시 빌드한다 |
| `ADMIN_ORIGIN` | storefront | O | `:-` | 메인 전시 미리보기(#71)를 iframe 으로 여는 어드민 origin. proxy · 미리보기 화면이 읽어 빌드 · 실행에 같은 값. 비면 운영에서는 미리보기를 닫는다(`frame-ancestors 'none'`) |
| `STOREFRONT_ORIGIN` | admin | - | `:-` | 미리보기가 여는 스토어프론트 origin(요청 시점에 읽어 빌드에는 쓰지 않는다). 비면 운영에서는 미리보기 버튼이 없다 |
| `ADMIN_LEGAL_DRAFT_GENERATION_ENABLED` | admin | - | `:-false` | `true`에서만 대표 권한에 법률 문서 AI 초안 화면을 표시한다(#572). 운영 생성에는 백엔드의 `OPERATIONS_LEGAL_DRAFT_GENERATION_ENABLED`와 `AI_ENABLED`도 필요하다. 각 서비스 재시작으로 반영하며 수동 작성·게시는 기존대로 동작한다 |
| `ADMIN_PAGE_IMAGE_BLOCK_ENABLED` | admin | - | `:-false` | 정확히 `true`일 때만 페이지 편집기(`/displays/pages/{pageId}`)에 이미지 블록 추가 · 교체 · 장식 여부 · 국문 · 영문 대체 텍스트 편집을 보인다(#75 FE-2). 꺼져 있어도 스키마 2 문서 열기 · 이미지 미리보기는 동작하고 이미지는 읽기 전용 정보로 보인다. 저장 · 게시는 product-service 스키마 2 쓰기 게이트(`page-document.schema-v2-write-enabled`)가 따로 정하므로 게이트를 연 환경에서만 켠다 — 게이트가 닫힌 채 켜면 업로드는 되지만 저장이 400 `PAGE_DOCUMENT_105`다. 끌 때는 재시작만 하면 되고 저장된 이미지 블록은 그대로 읽힌다. 화면 표시 플래그일 뿐 권한 · 업로드 차단 경계가 아니다. 플래그가 꺼져도 발급 · 확정 API는 BFF로 부를 수 있고, 권한은 product-service `CATALOG_MANAGE`, 스키마 2 저장 허용은 `page-document.schema-v2-write-enabled`가 정본이다. 추가한 이미지는 편집기의 블록 삭제(FE-3, 플래그와 무관)로 빼고 새 버전을 게시해 회수한다. 게이트를 닫은 상태에서는 이미지를 지운 문서도 스키마 2라 저장이 400 `PAGE_DOCUMENT_105`로 거절된다. 그때 회수는 스키마 1 게시본 복원이다 |
| `VISIT_ANALYTICS_ENABLED` | storefront | - | `:-false` | 방문 분석 수집(#227) — 동의 배너 · 푸터 "방문 분석 설정" · 상품 조회 전송 · BFF 수집 경로. **정확히 `true` 일 때만 켜고 그 밖은 꺼짐**(기본 꺼짐). 서버가 요청 시점에 쓰는 런타임 키라 다시 빌드하지 않고 재시작으로 켜고 끈다. BE `visit-analytics.enabled` 와 짝이며, 켜기 전에 개인정보처리방침의 방문 분석 항목과 운영 동의 · 보존 정책을 확인한다(`architecture.md` §12) |
| `MIGRATED_MEMBER_NOTICE_ENABLED` | storefront | - | `:-false` | 로그인 화면의 이관 회원 비밀번호 재설정 안내(#1880, 모든 방문자에게 같은 문구). **정확히 `true` 일 때만 켜고 그 밖은 꺼짐**(기본 꺼짐). 요청마다 읽는 런타임 키라 재시작으로 켜고 끈다. BE 고객 비밀번호 재설정을 켜고 `AUTH_CUSTOMER_PASSWORD_RESET_URL`(= 스토어프론트 origin + `/password-reset`)을 넣은 뒤에 켠다(`architecture.md` §3-3) |
| `AUTH_SIGNUP_EMAIL_VERIFICATION_ENABLED` | storefront | - | `:-false` | 이메일·비밀번호 가입 인증(#1957, #1958). 정확히 `true`일 때만 가입 화면과 BFF에서 증표를 요구하고 발송·확인 BFF를 연다. auth-service와 storefront 런타임에 같은 값을 설정한다. 아래 전환 절차를 따른다. |
| `STOREFRONT_PUBLIC_PAGE_RENDERER_ENABLED` | storefront | - | `:-false` | 게시 페이지 공개 렌더러(#75) — `/pages/{slug}` 화면과 그 이미지 BFF 경로(`/api/v1/pages/{slug}/assets/{assetId}`)를 함께 연다. **정확히 `true` 일 때만 켜고 그 밖은 꺼짐**(기본 꺼짐) — 꺼져 있으면 게이트웨이를 부르기 전에 404다. 서버가 요청마다 읽는 런타임 키라 다시 빌드하지 않고 재시작으로 켜고 끈다. 스키마 2(이미지) 게시본을 공개하려면 이 앱을 product-service 스키마 2 쓰기 게이트(`page-document.schema-v2-write-enabled`)보다 먼저 배포하고, 게시된 뒤에는 스키마 2를 읽지 못하는 이전 이미지로 되돌리지 않는다(`page-builder-public-renderer.md`) |
| `STOREFRONT_SUPPORT_GUEST_ENABLED` | storefront | - | `:-false` | 비회원 상담 자격(쿠키 `cf_gs`)의 발급 · 사용 BFF(#223). **정확히 `true` 일 때만 켜지고 `STOREFRONT_SUPPORT_WIDGET_ENABLED` 도 `true` 여야 유효하다**(기본 꺼짐). 서버가 요청마다 읽는 런타임 키라 재시작으로 켜고 끈다. 켜기 전에 §7 "비회원 상담"의 조건을 갖춘다. 켜면 로그인하지 않은 고객에게도 상담 위젯이 보이고 발급 경로가 열린다 |
| `GATEWAY_URL` | 둘 다 | O | **`:?` 필수** | `http://commerce-api-gateway-<env>:8000` (같은 네트워크의 게이트웨이 컨테이너 이름, §3) |
| `CLIENT_IP_HEADER` | 둘 다 | - | `:-` | 앞단 구성에 맞춘다(§8). 비면 앱 기본값 `x-real-ip` |
| `COMMERCE_DOCKER_NETWORK` · 포트 · 바인드 · 메모리 | 둘 다 | - | 네트워크 · 자기 포트 `:?` | §3 |
| `NODE_ENV` | 둘 다 | - | 이미지가 `production` 으로 고정 | 어드민 쿠키가 `Secure` 가 된다 — **HTTPS 앞단 없이 http 로 열면 어드민 로그인이 안 된다** |

푸터 사업자 · 고객센터 정보와 쇼핑몰 표시 이름은 env 가 아니다 — 어드민이 저장하는 쇼핑몰 공개 정보(#566 · #568)를 스토어프론트가
요청마다 `GET /api/v1/store/profile` 로 읽는다(`styling-theme.md` §4). 예전 `BUSINESS_*` 키는 Vault 에서 지워도 된다.

**빌드 시점 키** — `turbo.json` 의 `build.env` 가 목록의 정본이다. turbo 는 strict env 모드라 여기 없는 변수는 `next build` 에 전달되지 않는다.
배포 빌드(develop · main 의 배포 대상 빌드)만 빌드 agent 의 sh 하나에서 Vault 를 읽어 이 목록에 맞는 키를 그 셸의 env 로 넘긴다.
PR · CI 빌드는 Vault 를 읽지 않는다(앱 기본값으로 빌드, 배포하지 않음). 빌드 시점 키를 추가하면 `turbo.json` · `.env.example` · 이 표를 같이 고친다.
storefront 의 필수 빌드 키는 `Jenkinsfile-storefront` 의 `buildRequiredKeys` 다.

**런타임 키** — compose 의 `environment` 가 읽는 키만 `.env.runtime` 에 쓴다(백엔드 `planRuntimeKeys` 와 같다). 그래서 admin 배포에는
`NEXT_PUBLIC_*` · `LOCALE_HOSTS` 처럼 storefront compose 만 읽는 키가 내려가지 않는다. 앱이 새 서버 env 를 읽기 시작하면 그 앱 compose 의 `x-<app>-environment` 에 같이 더한다 —
빠뜨리면 컨테이너에는 그 키가 없다. 보간 규칙은 백엔드와 같다(`deploy-guide.md` §4-2: 필수는 `:?`, 기본값이 빈 값이면 `:-`).

- `.env.runtime` 은 `KEY='value'`(작은따옴표) · 권한 600 이고, 배포 경로가 아니라 **워크스페이스의 700 디렉터리**에 만든다
  (compose 는 `--env-file` 절대 경로로 읽는다). 백엔드와 달리 프론트 배포 경로는 docker 빌드 컨텍스트라서다. 성공 · 실패와 무관하게 지운다.
- 파이프라인과 로그에 값을 찍지 않는다. 필수 키 검사는 **이름만** 출력한다.

### 개발 어드민 멀티파트 검증

개발 Vault의 어드민 환경 변수에 `ADMIN_MULTIPART_LAB_ENABLED=true`를 지정하면 카탈로그 관리 권한을 가진 운영자가 `/displays/multipart-lab`에서 격리 저장을 확인할 수 있다. 이 값은 런타임에 읽으며 운영 Compose에서는 `false`다.

개발 제품 서비스의 업로드 발급과 전용 TLS·CORS 경로를 검증한 뒤 화면을 켠다. 브라우저는 제어 요청을 BFF로 보내고 파일 조각만 발급된 URL로 전송한다. 재개에는 세션 ID와 같은 원본 파일을 사용한다. 중단 요청은 현재 전송을 멈추고, 세션 취소는 서버의 저장소 정리를 요청한다. 성공 결과는 비공개 격리 완료로 표시한다. [개발 연결 조건](https://github.com/8llow8llowMe/infra/blob/main/security-gateway/docs/multipart-rollout.md)

완료 요청의 응답이 유실된 경우에는 같은 탭에서 완료 요청을 다시 보낼 수 있다. 새로고침 뒤에도 서버 상태를 조회할 수 있으며, 완료 요청을 복구할 기록이 없으면 서버 세션 취소를 요청할 수 있다.

### 가입 이메일 인증 전환 (#1957, #1958)

1. storefront와 모든 auth-service 인스턴스에 호환 버전을 배치할 때 양쪽 플래그를 `false`로 둔다. 기존 이메일 가입과 자동 로그인을 확인한다. 격리 환경에서 SMTP 수신, Redis 쓰기, `AUTH_LOGIN_GUARD_HASH_KEY`, 신뢰 BFF를 통한 게이트웨이 주체 전달을 검증한다.
2. 전환 전에 모든 공개 이메일 가입 경로를 잠시 중단한다. 같은 릴리스에서 storefront와 모든 auth-service 인스턴스의 런타임 플래그를 함께 `true`로 바꾸고 재시작한다. 프론트엔드와 백엔드 Vault 설정은 각각 반영해야 한다.
3. 국·영문 코드 발송·수신·확인 및 증표 포함 가입과 미인증·이메일 변경 거절을 확인한 뒤 공개 경로를 다시 연다. `AUTH_081`이나 SMTP·Redis 장애가 발생해도 증표 없는 가입으로 전환하지 않는다.
4. 롤백도 공개 이메일 가입을 먼저 중단하고 양쪽 설정을 함께 바꾼 뒤 검증한다. 상세 선행 조건은 [백엔드 보안 가이드 §10-1](../../backend/docs/security-guide.md#10-1-회원가입-이메일-인증-1957)을 따른다.

### 카페24 상세 이미지 선택 반영 (#678, #1997)

선택을 모르는 이전 operations-service 는 고른 목록을 버리고 **저장된 이미지 전부를 승인한다.** 공개는 되돌릴 수 없다. 순서의 정본은 [이관 가이드 D5](../../backend/docs/migration-guide.md#d5-상세-이미지-반영-작업)다.

1. 올릴 때는 product-service → operations-service 전 인스턴스 → 어드민 순서다.
2. 내릴 때는 어드민을 먼저 되돌린다. 그래도 열려 있던 탭은 새 코드로 목록을 계속 보낸다. operations-service 를 되돌리기 전에 `operations.cafe24-detail-image.enabled` 를 반드시 끈다. 열린 탭을 닫게 하는 것은 확인할 수 없어 대신할 수 없다.
3. 어드민은 반영을 보내기 직전에 취득 작업 조회가 되는지 확인한다. 모든 인스턴스가 이전 버전일 때만 확실히 막고, 버전이 섞인 동안에는 보조 수단이다.

## 3. 포트 · 네트워크 · 메모리

| 앱 | 컨테이너 포트 | 호스트 포트 키 (값 ⏳ #197) | 바인드 키 (기본 루프백) | 메모리 상한 키 (기본) |
|----|---------------|-----------------------------|-------------------------|-----------------------|
| storefront | 3000 | `STOREFRONT_PORT_{DEV,PROD}` | `STOREFRONT_BIND_{DEV,PROD}` | `STOREFRONT_MEM_LIMIT_{DEV,PROD}` (512m) |
| admin | 3000 | `ADMIN_PORT_{DEV,PROD}` | `ADMIN_BIND_{DEV,PROD}` | `ADMIN_MEM_LIMIT_{DEV,PROD}` (512m) |

- **키 이름은 백엔드와 같은 `<APP>_PORT_<ENV>` 형식이다.** 한 compose 에 dev · prod 가 같이 있고 파일 전체가 보간되므로, 파이프라인이 반대 환경
  포트만 `'0'` 자리값으로 채운다. **Vault 에는 자기 환경 포트만 넣는다.** `_BIND_` · `_MEM_LIMIT_` 은 compose 기본값이 있어 채우지 않는다.
- **바인드 기본값은 루프백(닫힌 쪽)이다.** 같은 호스트의 Nginx 가 앞단이면 그대로 둔다. 다른 호스트의 LB 가 앞단이면 LB 가 닿는 사설 주소만 넣는다.
  BFF 포트를 외부에 직접 열면 안 된다 — BFF 는 앞단이 덮어쓴 헤더로 클라이언트 IP 를 정하므로(§8), 앞단을 거치지 않고 닿는 요청은 그 헤더를 마음대로 정한다.
  Docker 게시 포트는 ufw · firewalld 를 우회한다(`deploy-guide.md` §6).
- 메모리 기본 512m 은 로컬 측정(유휴 약 50MiB) 기준 출발점이다.
- **네트워크** — 프론트 컨테이너는 **같은 환경의 백엔드 외부 네트워크(`COMMERCE_DOCKER_NETWORK`)** 에 붙어 게이트웨이를 컨테이너 이름으로 부른다
  (`GATEWAY_URL=http://commerce-api-gateway-<env>:8000`). 게이트웨이 호스트 포트를 거치지 않으므로 게이트웨이 바인드는 루프백 그대로 둔다.
  - dev · prod 는 네트워크를 공유하지 않는다. 배포 단계가 반대 환경 컨테이너(`commerce-*-<반대 env>`)가 붙어 있으면 멈춘다.
  - **프론트 파이프라인은 네트워크를 만들지 않는다.** 없으면 게이트웨이도 없다는 뜻이라 "백엔드를 먼저 배포" 로 멈춘다.
    게이트웨이 컨테이너가 네트워크에 없으면 경고만 남기고 배포한다(SSR 첫 화면은 게이트웨이 없이도 뜨고, BFF 요청만 503).
  - 같은 네트워크라 BFF 는 Eureka · 서비스에도 닿는다. [백엔드 네트워크 계약](../../backend/docs/deploy-guide.md#6-네트워크--외부-노출)
    컨테이너 이름이 `commerce-*-<env>` 라 백엔드 배포 검사에도 걸리지 않는다. 더 좁히려면 게이트웨이 · BFF 만 붙는 별도 네트워크가 필요하고
    게이트웨이 compose 변경이 따른다 — #135 코멘트(§8)에 후속으로 적었다.

## 4. 배포 라벨 (`.github/labeler.yml`)

| 라벨 | 붙는 경로 | 배포 라벨인가 |
|------|-----------|:---:|
| `frontend-web` | `frontend/**` | 아니다(영역 라벨 — 이슈 · PR 분류) |
| `frontend-storefront` | `frontend/apps/storefront/**` · `frontend/packages/**` · `frontend/*`(빌드 설정) — `*.md` · `.env.example` 제외 | O |
| `frontend-admin` | `frontend/apps/admin/**` · `frontend/packages/**` · `frontend/*` — 같은 제외 | O |

- 머지 빌드는 **이전 성공 빌드 이후 이 잡의 범위에 닿은 커밋마다** 머지된 PR 의 라벨을 합치고, 그중 `frontend-<app>` 이 있어야 배포한다(fail-closed).
  상황별 결과(라벨 없음 · 직접 push · 조회 실패 UNSTABLE)는 `jenkins-cicd-guide.md` §5 와 같다.
- **공용 패키지 · 빌드 설정 변경은 두 라벨이 모두 붙는다.** 백엔드 `backend-core` 와 다르다 — 공용 패키지는 두 앱 번들에 모두 들어가고,
  다시 올리지 않으면 앱이 옛 패키지로 남는다. 한 앱만 올리려면 PR 에서 다른 라벨을 손으로 뺀다.
- `label.yml` 은 PR 을 **열 때만** 돈다. 연 뒤 다른 앱을 건드렸으면 라벨을 손으로 더한다. 릴리스 PR(develop → main)의 라벨이 prod 배포 대상이다.
- 빌드 범위(변경 경로) 판정도 라벨과 같은 경로 규칙이다 — `frontend/apps/<app>/**` · `frontend/packages/**` · `frontend/` 바로 아래 파일은 `own`,
  `Jenkinsfile.frontend-common.groovy` · 자기 `Jenkinsfile-<app>` 은 `pipeline`, 그 밖(`*.md` · `frontend/docs/**` · `.env.example` · 다른 앱 · `backend/**` · `.github/**`)은 `none`.

## 5. Jenkins 파이프라인

```text
작업 PR → develop
  Actions frontend-ci (필수)   Jenkins PR-N: 영향 있는 앱 잡만 검사 + build, 배포 없음
develop 에 Rebase and merge
  Jenkins develop 잡 (앱마다)
    배포 문맥 확인 (builder-frontend)  브랜치 → 환경, 이전 성공 커밋, 변경 경로, 머지된 PR 라벨, turbo.json 빌드 키 이름
    검사 · 빌드    (builder-frontend)  도구 확인 → pnpm install --frozen-lockfile (x64 · arm64 sharp) → format:check · lint · typecheck · test:ci · 테스트 건수
                                        → sh 하나: Vault 빌드 키 → turbo run build --filter=@cf/<app> → standalone 확인 · public · 아키텍처 기록 · sharp 확인
                                        → 묶음(tar.gz) stash
    dev 환경 배포  (deploy-frontend-dev2, lock commerce-foundry-frontend-deploy)
      sh 하나: 배포 호스트용 sharp 확인 → Vault kv/commerce-foundry/frontend/dev/env → 검사 → .env.runtime → 배포 경로 rsync
               → 네트워크 확인 → compose config -q → up -d --build --wait → 재시작 확인 → SSR 첫 화면 200 → 정리
릴리스 PR develop → main (merge commit)
  Jenkins main 잡 — 같은 단계로 prod (deploy-frontend-prod)
```

| 역할 | agent 라벨 ⏳ #197 | 필요한 것 |
|------|--------------------|-----------|
| 빌드 | `builder-frontend`(x86_64 — PR · dev · prod) | glibc 리눅스, git, Node 24(`.nvmrc`) + corepack, curl, jq. 배포 호스트와 아키텍처가 달라도 된다(§1, #618) |
| 배포 dev | `deploy-frontend-dev2` | docker, docker compose v2(`--wait` 지원), rsync, tar, curl, jq 1.6+, bash 4 — **같은 환경 게이트웨이와 같은 docker 호스트** |
| 배포 prod | `deploy-frontend-prod` | 위와 같다 |

배포 agent 는 백엔드 배포 노드에 라벨을 더 붙여도 된다(같은 docker 호스트여야 하므로 보통 그렇다).

### 백엔드 파이프라인과 다른 점

| 항목 | 백엔드 | 프론트 | 이유 |
|------|--------|--------|------|
| 빌드 | Gradle test + bootJar | pnpm 검사 4종 + 테스트 건수 + `turbo run build --filter` | frontend-ci 와 같은 검사 |
| 빌드 시 Vault | 읽지 않음 | **배포 빌드만** 빌드 시점 키를 읽음(sh 하나 안) | `NEXT_PUBLIC_*` 는 빌드에 박힌다 |
| Vault 경로 · AppRole | `kv/commerce-foundry/backend/*`, `commerce-foundry-vault-*` | `kv/commerce-foundry/frontend/*`, `commerce-foundry-frontend-vault-*` | 프론트 잡이 백엔드 시크릿을 읽지 않게 |
| 배포 lock | `commerce-foundry-backend-deploy` | `commerce-foundry-frontend-deploy` | 프론트는 네트워크를 만들지 않고 백엔드 컨테이너를 건드리지 않는다 |
| 산출물 전달 | jar · Dockerfile · compose stash | tar.gz 하나 stash | pnpm standalone 의 심볼릭 링크를 그대로 옮긴다 |
| 배포 경로 | `$HOME/deploy/commerce-foundry/<group>/<module>` | `$HOME/deploy/commerce-foundry/frontend/<app>` (`frontend/` 배치) | compose 빌드 컨텍스트가 `../..` |
| `.env.runtime` 위치 | 배포 경로 | 워크스페이스 700 디렉터리 | 배포 경로가 docker 빌드 컨텍스트다 |
| 네트워크 | 없으면 만든다 | 없으면 멈춘다 | 게이트웨이가 먼저다 |
| 기동 확인 | `--wait` healthy + 60초 뒤 재확인 | healthy + 30초 뒤 재확인 + **SSR 첫 화면 200**(컨테이너 안에서) | healthcheck 는 프로세스만 본다 |
| 아키텍처 | 확인 없음(jar) | 빌드 · 배포 호스트 `uname -m` 비교 | sharp 네이티브 바이너리 |
| 의존 좁히기 | `build.gradle` 의존 계산 | 공용 패키지 변경은 두 앱 모두 | 두 앱이 패키지를 모두 쓴다 |

파라미터(`RUN_TESTS` · `SKIP_DEPLOY` · `FORCE_DEPLOY` · `FORCE_DEPLOY_REASON` · `DEPLOY_COMMIT`), 강제 배포 조건, prod 강제 배포 승인
(`COMMERCE_PROD_DEPLOY_APPROVERS`, 확인 입력은 앱 이름), 되돌리기, 멀티브랜치 소스 설정, PR 빌드의 credential 범위는 `jenkins-cicd-guide.md` §3 · §7 과 같다.

## 6. 첫 실행 체크리스트 (#197)

값은 저장소에 쓰지 않는다. 백엔드 체크리스트(`jenkins-cicd-guide.md` §10)에 더해 프론트에 필요한 것만 적는다.

- [ ] Jenkins credential `commerce-foundry-frontend-vault-role-id` · `commerce-foundry-frontend-vault-secret-id` (Secret text, AppRole) —
      정책은 `kv/commerce-foundry/frontend/*` 읽기만. 빌드 agent 도 이 credential 을 쓴다(빌드 시점 키). prod 를 나누면 `vaultCredentialIds` 의 prod ID 만 바꾼다
- [ ] Vault secret `kv/commerce-foundry/frontend/dev/env` · `.../prod/env` — §2 · §3 의 키. `COMMERCE_DOCKER_NETWORK` 는 같은 환경 백엔드 secret 과 **같은 값**,
      `GATEWAY_URL` 은 `http://commerce-api-gateway-<env>:8000`, 자기 환경 포트 2개(`STOREFRONT_PORT_<ENV>` · `ADMIN_PORT_<ENV>`) ⏳ 포트 대역
- [ ] agent `builder-frontend` · `deploy-frontend-dev2` · `deploy-frontend-prod` — §5 도구 · 아키텍처 · 같은 docker 호스트 ⏳
- [ ] 앞단(Nginx · LB · TLS) 구성과 `CLIENT_IP_HEADER` — §8 ⏳. 어드민은 HTTPS 필수
- [ ] GitHub 라벨 `frontend-storefront` · `frontend-admin` 생성(설명 · 색) — 없으면 labeler 가 기본값으로 만든다
- [ ] 멀티브랜치 잡 2개(`commerce-foundry-storefront` · `commerce-foundry-admin`) — 소스 설정은 `jenkins-cicd-guide.md` §3 표, **Suppress automatic SCM triggering** 을 켠 채 등록
- [ ] **첫 배포** — 같은 환경 백엔드(최소 service-discovery · api-gateway)를 먼저 올린 뒤, 각 잡의 `develop` 을 **FORCE_DEPLOY** 로 한 번씩 실행한다.
      첫 빌드는 이전 성공 커밋이 없어 자동 배포하지 않는다. 끝나면 트리거 억제를 풀어 webhook 빌드를 받는다
- [ ] 첫 배포 뒤 확인 — SSR 첫 화면 응답(#199 완료 기준), Pipeline Steps · `build.xml` 에 Vault 값 없음, 배포 경로 · 워크스페이스에 `.env.runtime` · `.build-secrets` · `.deploy-secrets` 없음

## 7. 실패 시 대응

백엔드 표(`jenkins-cicd-guide.md` §8)와 같은 메시지는 같은 대응이다. 프론트에만 있는 것:

| 증상 | 원인 · 대응 |
|------|-------------|
| `빌드 agent 의 Node 메이저 ... 가 frontend/.nvmrc ... 와 다릅니다` · `glibc 리눅스여야 합니다` | 빌드 agent 의 도구를 맞춘다(§5) |
| `빌드 필수 키가 없거나 비어 있습니다: NEXT_PUBLIC_SITE_URL` | 그 환경 Vault secret 에 넣고 다시 실행한다 |
| `turbo.json build.env 의 ... 를 해석할 수 없습니다` | `build.env` 는 대문자 키 또는 끝 와일드카드(`NEXT_PUBLIC_*`)만 쓴다 |
| `standalone 에 sharp-linux-<cpu> 가 없습니다` · `묶음에 배포 호스트용 sharp-linux-<cpu> 가 없습니다` | 새 배포 호스트 CPU 면 `sharpTargetCpus()` 에 더한다. 아니면 pnpm install 의 `--cpu` 플래그와 lockfile 을 본다(§1) |
| `네트워크 ... 가 없습니다. 같은 환경의 백엔드(api-gateway)를 먼저 배포합니다` | 백엔드를 먼저 배포하거나 `COMMERCE_DOCKER_NETWORK` 값을 백엔드 secret 과 맞춘다 |
| 경고 `commerce-api-gateway-<env> 가 없습니다` | 배포는 됐다. BFF 요청은 게이트웨이가 뜰 때까지 503 이다 |
| `SSR 첫 화면 ... 가 200 이 아닙니다` | 아래 가린 로그를 본다. 307/308 이면 `smokePath` 가 리다이렉트 경로다 |
| 테스트 건수 0 으로 실패 | `frontend-test-count.mjs` 가 필수 패키지 테스트를 찾지 못했다. frontend-ci 와 같은 원인이다 |

### 회원 상담 WebSocket (#223)

`STOREFRONT_SUPPORT_WIDGET_ENABLED=true`와 `STOREFRONT_SUPPORT_REALTIME_ENABLED=true`를 모두 앱 런타임에 전달해야 회원 상담의 실시간 갱신이 켜진다. 표준 storefront compose는 두 키를 전달하며 기본값은 모두 `false`다.

- REST와 WebSocket 티켓 발급은 기존 인증 BFF가 중계한다. 스토어프론트의 **같은 HTTPS 출처**, 고정 `/ws/v1/support` 경로만 운영 앞단이 게이트웨이에 WebSocket으로 업그레이드한다. `Origin`과 업그레이드 헤더는 유지하고, 업스트림으로 `Cookie`와 `Authorization`을 전달하지 않는다. Next standalone 및 개발 서버에는 WebSocket 업그레이드 라우트가 없다.
- 접속 URI의 티켓은 BE 계약상 필요하다. 1회 사용하며 기본 60초 후 만료한다. 브라우저 네트워크 도구에서 핸드셰이크 URI를 확인할 수 있다. 활성화 전에 CDN·LB·Nginx·게이트웨이의 접근·오류 로그 및 APM에서 URI의 쿼리와 티켓 응답 본문이 제외되는지 검증한다. 앱은 연결 URI, 원시 프레임, 티켓을 기록하거나 브라우저 저장소에 저장하지 않는다.
- BE의 `SUPPORT_STREAM_ALLOWED_ORIGINS`에 실제 스토어프론트 Origin을 추가한다. support-service를 여러 대 운영하면 인스턴스 간 전달 설정을 확인한다. 상세 계약은 [상담 대화 가이드](../../backend/docs/support-conversation-guide.md#실시간-연결-470-pr-1a--pr-1b)를 따른다.
- 브라우저에서 계정을 전환하거나 창을 벗어나면 위젯이 연결을 닫는다. 돌아올 때 현재 세션의 소유권을 확인한 뒤 이력을 다시 표시한다. 서버에서 세션을 강제 폐기해도 이미 열린 WebSocket은 즉시 폐기되지 않으며, 이후 REST 조회에서 접근 실패를 확인하면 위젯이 닫는다.
- 소켓은 변경 신호로 사용한다. 신호를 모아 현재 세션으로 대화 상세와 커서 이력을 REST 조회하며, 변경 묶음당 상세와 이력 요청이 한 번씩 발생한다. 이력이 여러 페이지면 페이지를 추가로 읽는다. 실시간을 사용할 수 없는 경우 수동 새로고침으로 확인할 수 있다.

### 비회원 상담 (#223 · BE #470)

`STOREFRONT_SUPPORT_GUEST_ENABLED` 와 `STOREFRONT_SUPPORT_WIDGET_ENABLED` 가 둘 다 `true` 여야 비회원 자격 발급 · 사용 경로와 비회원 위젯이 열린다.
동작은 `architecture.md` §2 "비회원 상담 중계"다. 아래를 모두 확인하기 전에는 켜지 않는다 — 근거는
[security-guide §15 · §7-3](../../backend/docs/security-guide.md) 와 [비회원 세션 가이드](../../backend/docs/support-guest-session-guide.md)다.

- [ ] **서비스 자체 계수기**(#470-C) — 아래 client-ip 를 켜기 **전에** 준비돼야 한다. BE 가 운영에서 client-ip 를 켜는 선행 조건으로 둔 항목이다.
- [ ] **게이트웨이 요청 제한** — 전역 `gateway.rate-limit` 과 `GATEWAY_CLIENT_IP_ENABLED` 가 켜져 있고 `GATEWAY_TRUSTED_PROXIES` · `GATEWAY_CLIENT_IP_HASH_KEY` · Redis 가 준비됐다.
      상담 두 정책(`support-guest-session` · `support-write`)은 필수라 하나라도 빠지면 발급과 상담 쓰기가 503 `GATEWAY_002` 다.
      신뢰 프록시 없이 켜면 비회원 전체가 BFF 주소 한 버킷을 나눠 쓴다.
- [ ] **클라이언트 IP 헤더** — `CLIENT_IP_HEADER` 가 앞단이 덮어쓰는 헤더와 같다(§8). 어긋나면 BFF 가 IP 를 넘기지 못해 같은 한 버킷이 되거나, 브라우저가 버킷을 고른다.
- [ ] **비회원 행 정리와 보존 기간**(#470) — 만료된 비회원 자격 · 대화를 지우는 스케줄러와 보존 기간이 정해졌다. 지금은 없고, 발급 한도가 주체(IP)마다라 분산된 주소로 발급 행이 늘 수 있다.
      BE 는 이것도 운영에서 client-ip 를 켜기 위한 선행 조건으로 둔다.
- [ ] **사설망** — support-service 포트가 외부에 열려 있지 않고 게이트웨이를 거쳐서만 닿는다.
- [ ] **로그** — CDN · LB · APM 이 `Cookie` · `Set-Cookie` · `X-Support-Guest-Token` 과 비회원 발급 응답 본문을 남기지 않는다.
- [ ] **실시간을 함께 켤 때** — support-service `SUPPORT_STREAM_ALLOWED_ORIGINS` 에 스토어프론트 Origin 이 있다. 비어 있으면 브라우저 연결을 받지 않는다(위 "회원 상담 WebSocket"과 같은 조건).
- [ ] **개인정보처리방침** — 비회원 상담의 수집 항목 · 보존 기간 · 쿠키(`cf_gs`) 안내를 운영자가 검토해 게시했다.

끄면 재시작 뒤 발급은 404 이고 상담 요청에 비회원 자격을 싣지 않는다. 브라우저에 남은 `cf_gs` 는 만료(최대 7일)까지 있다가 사라지고, 그 전에 로그인 · 로그아웃하면 지워진다 —
만료 전에 다시 켜면 그 브라우저는 예전 비회원 대화로 이어진다.

## 8. 앞단 · 클라이언트 IP · `GATEWAY_TRUSTED_PROXIES` (#134 → #135)

```text
브라우저 ─TLS─▶ 앞단(Nginx · LB) ─▶ BFF(commerce-<app>-<env>, 호스트 포트) ─docker 네트워크─▶ commerce-api-gateway-<env>:8000
                X-Real-IP 를 덮어씀     X-Forwarded-For 를 그 한 값으로 덮어씀           소켓 원격 주소 = BFF 컨테이너 IP
```

**BFF 가 믿는 헤더 (`CLIENT_IP_HEADER`)** — 앞단이 **반드시 덮어쓰는** 헤더여야 한다(`docs/architecture.md` §2).

| 앞단 구성 | `CLIENT_IP_HEADER` | 앞단 설정 |
|-----------|--------------------|-----------|
| 같은 호스트의 Nginx 가 TLS 를 받는다 (기본 권장) | 비움(= `x-real-ip`) | `proxy_set_header X-Real-IP $remote_addr;` |
| L7 LB → Nginx → BFF | 비움(= `x-real-ip`) | Nginx `set_real_ip_from <LB 대역>; real_ip_header X-Forwarded-For; real_ip_recursive on;` 뒤 위 줄 |
| `X-Forwarded-For` 를 덧붙이는 L7 LB 한 단 → BFF | `x-forwarded-for` (맨 오른쪽을 쓴다) | LB 가 덧붙이게 둔다 |
| 앞단 없이 BFF 가 직접 받는다 | `none` | 쓰지 않는다 — §3 바인드 규칙 위반이다 |

- 어느 구성이든 **BFF 포트는 앞단에서만 닿게 둔다**(§3 바인드). 앞단을 우회해 BFF 에 닿으면 누구나 그 헤더를 정해 버킷을 고른다.

**원래 호스트 (`Host` · `X-Forwarded-Host`)** — 앞단은 브라우저가 보낸 호스트를 넘긴다(Nginx `proxy_set_header Host $host;`
또는 `proxy_set_header X-Forwarded-Host $host;`). 넘기지 않으면 앱은 업스트림 주소(`127.0.0.1:<포트>`)를 호스트로 본다.

- 스토어프론트 `LOCALE_HOSTS`(언어 전용 호스트)는 이 호스트로 언어를 고른다 — 넘기지 않으면 언어 전용 호스트가 동작하지 않는다.
- Server Action(메인 전시 미리보기 `/preview/main`, #71)은 Next 의 CSRF 검사가 `Origin` 호스트와 이 호스트를 비교한다. 어긋나면 500 이다(#834).
  스토어프론트는 빌드 env 의 자기 호스트(`NEXT_PUBLIC_SITE_URL` · `LOCALE_HOSTS`)를 `serverActions.allowedOrigins` 로 허용해 앞단 설정과 무관하게 받는다
  (`next.config.ts`). 그래서 앞단이 Host 를 넘기지 않는 구성에서는 이 두 값이 브라우저 주소창의 호스트와 같아야 한다 — 다르면 미리보기가 500 이다.
- 기본 포트가 아닌 주소로 열면 Nginx `$host` 는 포트를 빼므로 `$http_host` 를 넘긴다.
- BFF 의 CSRF 검사(`Sec-Fetch-Site` 가 없는 구형 브라우저에서 요청 URL origin 과 비교)도 같은 원인으로 403 이 날 수 있다 — 근본 해결은 앞단의 Host 전달이다.

**BFF 송신 주소 → `GATEWAY_TRUSTED_PROXIES`** — BFF 와 게이트웨이는 같은 docker 네트워크라 NAT 없이 붙는다. 게이트웨이가 보는 원격 주소는
**BFF 컨테이너의 그 네트워크 IP** 다. 컨테이너를 다시 만들 때마다 바뀔 수 있으므로 값은 **그 환경 `COMMERCE_DOCKER_NETWORK` 의 서브넷(CIDR)** 이다.

- 네트워크를 **서브넷을 지정해 미리 만든다**(`docker network create --subnet <CIDR> <이름>`). 파이프라인이 자동으로 만들면 docker 가 서브넷을 고르고,
  네트워크를 다시 만들 때 바뀐다. 서브넷 값은 Infra 에서 정한다 ⏳ #197.
- 그 서브넷에는 백엔드 컨테이너도 있다. 백엔드는 게이트웨이를 부르지 않지만, 그 네트워크의 컨테이너는 누구든 `X-Forwarded-For` 로 버킷을 고를 수 있다 —
  네트워크에 이 프로젝트 컨테이너만 둔다는 전제(`deploy-guide.md` §6)가 이 위험을 막는다. 더 좁히려면 BFF 고정 IP(`/32` 두 개)나 게이트웨이 · BFF 전용 네트워크를 쓴다.
- 이 값은 게이트웨이 env 다(#135). 게이트웨이 compose 는 `GATEWAY_CLIENT_IP_ENABLED` 를 전달한다. 신뢰 프록시 대역과 HMAC 키를 준비한 뒤 dev 부터 켠다.

## 9. 로컬에서 이미지 확인

macOS 에서 바로 빌드한 standalone 은 리눅스 컨테이너에서 쓸 수 없다(§1). 리눅스 컨테이너에서 빌드한다. 저장소 밖 복사본에서 한다
(호스트의 `node_modules` 를 리눅스용으로 덮어쓰지 않게).

```bash
# frontend/ 복사본(node_modules · .next 제외)에서
docker run --rm -v "$PWD":/w -w /w node:24-bookworm-slim \
  sh -c 'corepack enable && pnpm install --frozen-lockfile && pnpm build'
mkdir -p apps/storefront/public apps/admin/public
docker network create cf-local
# env 파일은 저장소 밖에 새로 만든다. 값은 작은따옴표로 감싼다
printf "%s\n" "COMMERCE_DOCKER_NETWORK='cf-local'" "GATEWAY_URL='http://commerce-api-gateway-dev:8000'" \
  "STOREFRONT_PORT_DEV='13000'" "STOREFRONT_PORT_PROD='0'" > /tmp/cf-storefront.env
docker compose -p commerce-storefront-dev --env-file /tmp/cf-storefront.env \
  -f apps/storefront/docker-compose-storefront.yml up -d --build --wait storefront-dev
curl -s -o /dev/null -w '%{http_code}\n' http://127.0.0.1:13000/   # 200 (게이트웨이 없이도 SSR 첫 화면)
```

- admin 은 `ADMIN_PORT_DEV` · `ADMIN_PORT_PROD` 로 같은 명령이다(확인 경로 `/login`).
- 정리: `docker compose -p commerce-storefront-dev -f apps/storefront/docker-compose-storefront.yml down`, `docker network rm cf-local`.

### 9-1. standalone의 대상 CPU와 이미지 최적화 검증

x86_64 glibc Linux의 독립 체크아웃에서 Jenkins의 설치 플래그로 두 앱을 한 번 빌드한다. 같은 앱의 동일 번들을
linux/amd64와 linux/arm64에서 사용한다. 아래 명령은 `frontend/`에서 실행한다.

```bash
umask 022
pnpm install --frozen-lockfile --os=linux --libc=glibc --cpu=x64 --cpu=arm64
NEXT_PUBLIC_SITE_URL=http://localhost:3000 GATEWAY_URL=http://127.0.0.1:1 pnpm build --force
```

빌드 호스트에서 Jenkins가 전달하는 세 경로를 타르로 묶는다.

```bash
check_dir=$(mktemp -d)
for app in storefront admin; do
  mkdir -p "apps/$app/public"
  tar -cf "$check_dir/$app.tar" "apps/$app/.next/standalone" "apps/$app/.next/static" "apps/$app/public"
done
```

별도 ARM64 호스트에서 실행할 경우 이 타르 두 개를 전송하고, 빌드에 사용한 것과 같은 리비전의 `frontend/`에서
`check_dir`를 타르를 옮긴 디렉터리로 지정한다. 타르를 Dockerfile과 같은 배치로 풀고 복사본의 public에 합성 PNG를 추가한다.

```bash
install -m 0644 browser-tests/standalone-sharp.test.mjs "$check_dir/cf-probe.mjs"
for app in storefront admin; do
  mkdir -p "$check_dir/$app"
  tar -xf "$check_dir/$app.tar" -C "$check_dir/$app"
  unpacked="$check_dir/$app/apps/$app"
  runtime="$unpacked/.next/standalone/apps/$app"
  mkdir -p "$runtime/.next/cache" "$runtime/public"
  cp -a "$unpacked/.next/static" "$runtime/.next/"
  cp -a "$unpacked/public/." "$runtime/public/"
  install -m 0644 browser-tests/fixtures/standalone-sharp.png "$runtime/public/cf-standalone-sharp.png"
  chmod -R a+rX "$unpacked/.next/standalone"
done
```

아래 명령을 각 앱과 플랫폼 조합에 실행한다. Docker가 해당 플랫폼을 실행할 수 있어야 한다. ARM64 네이티브 호스트 또는
이미 마련된 에뮬레이션을 사용할 수 있다. x86_64에서 정적 QEMU 사용자 공간 실행기로 검증하려면
`CF_SHARP_QEMU`에 해당 `qemu-aarch64-static`의 절대 경로를 지정한다.

```bash
(
  set -eu
  app=storefront           # storefront 또는 admin
  platform=linux/amd64     # linux/amd64 또는 linux/arm64
  bundle="$check_dir/$app/apps/$app/.next/standalone"
  entry=(--entrypoint /usr/local/bin/node)
  node_cmd=(/usr/local/bin/node)
  if [ "$platform" = linux/arm64 ] && [ -n "${CF_SHARP_QEMU:-}" ]; then
    entry=(--entrypoint /cf-qemu --mount "type=bind,src=$CF_SHARP_QEMU,dst=/cf-qemu,readonly")
    node_cmd=(/cf-qemu -cpu max /usr/local/bin/node)
  fi
  docker pull --platform "$platform" node:24-bookworm-slim
  cid=$(docker run -d --platform "$platform" --network none --user node -w /app \
    -e NODE_ENV=production -e NEXT_TELEMETRY_DISABLED=1 -e HOSTNAME=127.0.0.1 -e PORT=3000 \
    --mount "type=bind,src=$bundle,dst=/app,readonly" \
    --mount "type=bind,src=$check_dir/cf-probe.mjs,dst=/cf-probe.mjs,readonly" \
    --tmpfs "/app/apps/$app/.next/cache:uid=1000,gid=1000,mode=0700" \
    "${entry[@]}" node:24-bookworm-slim "${node_cmd[@]:1}" "apps/$app/server.js")
  trap 'docker rm -f "$cid" >/dev/null' EXIT
  ready=false
  for attempt in $(seq 1 30); do
    if docker logs "$cid" 2>&1 | grep -q 'Ready'; then
      ready=true
      break
    fi
    sleep 1
  done
  if [ "$ready" != true ]; then
    docker logs "$cid"
    exit 1
  fi
  docker exec "$cid" "${node_cmd[@]}" /cf-probe.mjs "$app" "$platform"
)
```

linux/amd64는 Node `x64`와 ELF64 `e_machine=62`, linux/arm64는 Node `arm64`와 ELF64 `e_machine=183`으로
대조한다. 프로브는 각 번들의 Next 이미지 최적화기 기준으로 두 CPU의 sharp 네이티브 모듈과 libvips를 찾아 실파일과
ELF 헤더와 실행 중 로드한 파일을 검사한다. `/_next/image`의 HTTP 200, `image/webp`, RIFF/WEBP 시그니처와 64×48 디코딩 결과까지
확인한다.

합성 결과로 실제 개발·운영 호스트의 이미지 응답이나 Jenkins 빌드 전후 시간을 판정하지 않는다.

Cloud 합성 검증(2026-12-06, 기준 `d1cafdd6`)에서는 Linux x86_64의 Node 24.22.3·pnpm 10.30.3으로 두 앱을
빌드했다. 각 번들에 위 두 아키텍처의 ELF가 포함됐다. 공식 Node 24.23.0 Bookworm 컨테이너에서 libvips 8.18.7을
로드했으며, 다음 네 조합 모두 이미지 최적화 응답 HTTP 200과 64×48 WebP를 확인했다.

| 앱 | linux/amd64 네이티브 | linux/arm64 QEMU 사용자 공간 |
| --- | --- | --- |
| storefront | 통과 | 통과 |
| admin | 통과 | 통과 |
