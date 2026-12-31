# Secret Management

> 저장소가 public 이라 이 문서의 규칙은 예외 없이 지킨다.
> 키 목록의 정본은 [`backend/.env.example`](../.env.example) 이다.

## 1. 원칙

- 비밀의 실제 값은 **Vault 에만** 둔다. 저장소에는 키 **이름**만 둔다. 공개 사업자 정보의 런타임 저장 위치는 아래 표를 따른다.
- **Vault 키 이름 = 환경변수 이름 = `.env.example` 변수명.** 이름이 셋으로 갈라지지 않게 한다.
  예외는 배포 compose 가 서비스 전용 값을 앱의 공통 이름으로 넘기는 때뿐이다. 그때도 Vault 키 이름과 `.env.example` 변수명은 같다(예: `SUPPORT_AI_*` → `AI_*`, `OPERATIONS_STORAGE_*` → `STORAGE_*`).
- `application*.yml` 은 `${TOSS_SECRET_KEY}` 같은 플레이스홀더만 쓴다. 기본값(`${KEY:기본값}`)에도 실값을 넣지 않는다.
- Jasypt 처럼 **저장소 안에 암호문을 두는 방식은 쓰지 않는다.** 복호화 키가 새면 히스토리 전체가 같이 새고,
  값이 두 곳(Vault·yml)에 생겨 어느 쪽이 정본인지 흐려진다.

## 2. 무엇을 어디에 두는가

| 구분 | 예 | 위치 |
|------|----|------|
| 시크릿 | PG 시크릿 키, JWT 개인키(auth 전용), 서비스 토큰 비밀(`INTERNAL_JWT_SECRET` · `_PREVIOUS` — 서비스 전부 공통, 게이트웨이 제외), 클라이언트 IP HMAC 키(`GATEWAY_CLIENT_IP_HASH_KEY` — 게이트웨이 전용, 인스턴스 공통, `gateway.client-ip.enabled` 를 켤 때만 필요), 로그인 · 가입 시도 이메일 HMAC 키(`AUTH_LOGIN_GUARD_HASH_KEY` — auth 전용, 인스턴스 공통, `auth.login-guard.enabled` 기본 켬이라 필수), DB·Redis 비밀번호, 소셜 client secret, 스토리지 키, 초기 관리자 시드(`ADMIN_SEED_*` — auth 전용), 관리자 OTP 비밀 암호화 키(`AUTH_OTP_SECRET_KEY` · `_PREVIOUS` — auth 전용, 인스턴스 공통, 항상 필수) | Vault |
| 배포용 공개값 | JWT 공개키(전 서비스 · 게이트웨이). 비밀은 아니지만 교체를 한 곳에서 하려고 Vault 로 배포한다 | Vault |
| 공개 사업자 정보 | 쇼핑몰 이름, 상호, 대표자, 사업자 식별 번호, 통신판매 신고 번호, 공개 주소, CS 연락처 | operations-service 런타임 DB (`store_profile`, #566). ADMIN 저장 즉시 공개 |
| 일반 설정 | 포트, 타임아웃, `store.features.*`, 로케일, 통화 | `application*.yml` |
| 프론트 공개 키 | 토스 클라이언트 키 | 프론트 환경변수 (`frontend/` 담당) |

- 공개 사업자 정보는 ADMIN이 공개를 의도해 저장하는 런타임 데이터다. 저장소·픽스처·이슈에는 실정보를 넣지 않는다.
  기존 `STORE_*`·FE `BUSINESS_*` 환경변수는 프로필 DB로 이행한다. 비밀·PG 가맹점 설정·정산 계좌는 이 API로 받지 않는다.
  프로필 등록에는 새 Vault 키가 필요하지 않다. DB 자체의 접근 비밀은 기존 Vault 원칙을 유지한다.
- 정산 계좌는 우리 시스템이 다루지 않는다 (PG 상점관리자에서 고객사가 관리).
- `store.features.*` 같은 고객사별 기능 플래그는 비밀이 아니다 — 기본값은 yml, 고객사별 값은 환경변수(배포 설정, Vault 등록 불필요)로 넣는다.
  `.env.example` 에 이름이 있지만 Vault 키는 아니다.
- 오브젝트 스토리지(#9, `storage.*`)는 `STORAGE_ENDPOINT` · `STORAGE_REGION` · `STORAGE_BUCKET` · `STORAGE_ACCESS_KEY` · `STORAGE_SECRET_KEY` ·
  `STORAGE_PUBLIC_BASE_URL` 여섯을 Vault 에 둔다. 비밀은 두 키뿐이지만 제공자 · 계정이 드러나는 값이라 같이 둔다.
  `STORAGE_ENABLED` 는 비밀이 아니라 설정 스위치다 — `store.features.*` 처럼 배포 설정의 환경변수로 넣고 Vault 에 등록하지 않는다.
  기본값은 꺼짐이고, 켜면 여섯 값이 다 있어야 기동한다 (`bootstrap-conventions.md` Storage).
  배포에서 이 이름은 product-service 의 공개 미디어 버킷만 가리킨다.
- operations-service 의 작업 결과 · 브랜드 이미지 저장소(#678 · #1881)는 비공개 버킷이고 전용 이름으로 둔다 — `OPERATIONS_STORAGE_ENDPOINT` · `OPERATIONS_STORAGE_REGION` ·
  `OPERATIONS_STORAGE_BUCKET` · `OPERATIONS_STORAGE_ACCESS_KEY` · `OPERATIONS_STORAGE_SECRET_KEY` · `OPERATIONS_STORAGE_PUBLIC_BASE_URL` 여섯을 Vault 에 둔다.
  compose 가 컨테이너의 `STORAGE_*` 로 넘긴다. 위 product 키와 버킷 · 접근 키를 같이 쓰지 않는다. `OPERATIONS_STORAGE_ENABLED` 는 비밀이 아닌 스위치이고 기본은 꺼짐이다.
  Jenkins 가 compose 에 넘기는 값은 환경별 Vault 경로에서만 오므로, 켤 때는 이 스위치도 여섯 값과 같은 경로에 넣는다.
  이미 `STORAGE_*` 로 켜 둔 환경의 전환은 [job-result-storage-guide.md](job-result-storage-guide.md#전용-키로-바꾸는-순서)를 따른다.
- 카페24 상세 이미지 반영 작업(#678, operations-service)은 공개 미디어 버킷에 쓰므로 위 `OPERATIONS_STORAGE_*`(비공개 버킷)와 다른 키를 쓴다 —
  `CAFE24_DETAIL_IMAGE_STORAGE_ENDPOINT` · `CAFE24_DETAIL_IMAGE_STORAGE_REGION` · `CAFE24_DETAIL_IMAGE_STORAGE_BUCKET` ·
  `CAFE24_DETAIL_IMAGE_STORAGE_ACCESS_KEY` · `CAFE24_DETAIL_IMAGE_STORAGE_SECRET_KEY` 다섯을 Vault 에 둔다. 키의 권한은 `products/migrated/*` 객체의
  `s3:GetObject`(HEAD 포함) · `s3:PutObject` 와 버킷 수준의 `s3:ListBucket`(`products/migrated/` 접두어 조건)으로 좁힌다.
  `s3:ListBucket` 이 없으면 없는 객체의 HEAD 가 404 가 아니라 403 이라 새 이미지가 하나도 저장되지 않는다. 접두어 조건을 건 채로 404 가 오는지 켜기 전에 확인한다(`migration-guide.md` D5 운영 이관 전제).
  취득 작업은 비공개 준비 버킷에만 쓰고, 운영자 확인 주소도 같은 키로 서명한다 — `CAFE24_DETAIL_IMAGE_STAGING_STORAGE_ENDPOINT` · `CAFE24_DETAIL_IMAGE_STAGING_STORAGE_REGION` ·
  `CAFE24_DETAIL_IMAGE_STAGING_STORAGE_BUCKET` · `CAFE24_DETAIL_IMAGE_STAGING_STORAGE_ACCESS_KEY` · `CAFE24_DETAIL_IMAGE_STAGING_STORAGE_SECRET_KEY` 다섯을 Vault 에 둔다.
  공개 버킷과 이름이 달라야 하고, 키의 권한은 `cafe24-detail-image-staging/*` 의 `s3:GetObject` · `s3:PutObject` 와 같은 접두어 조건의 `s3:ListBucket` 으로 좁힌다. 삭제 권한은 주지 않는다.
  서명 주소에 access key ID 가 실리므로 이 키는 준비 접두어 밖의 권한을 갖지 않는다.
  `CAFE24_DETAIL_IMAGE_ENABLED` · `CAFE24_DETAIL_IMAGE_ALLOWED_HOSTS` · `CAFE24_DETAIL_IMAGE_MEDIA_BASE_URL` 은 비밀이 아닌 배포 설정이다.
  결과 파일을 비공개 버킷에 남기므로 켤 때 위 `OPERATIONS_STORAGE_ENABLED` 와 `OPERATIONS_STORAGE_*` 도 있어야 한다.
- OpenAI를 선택하는 서비스는 전용 `AI_OPENAI_API_KEY`를 Vault에 등록한다 (#468). `AI_OPENAI_MODEL`은 비밀이 아니며 배포 설정으로 명시한다.
  Anthropic 키와 공유하지 않으며 SDK의 개인 환경변수 `OPENAI_API_KEY`를 자동으로 읽지 않는다. 설정은 [ai-provider-guide.md](ai-provider-guide.md)를 따른다.
- Claude API 키(#215, `ai.*`)는 `AI_API_KEY` 하나를 Vault 에 둔다 — AI 를 쓰는 서비스(operations)에만 넣는다. 툴링이 자동으로 읽는
  `ANTHROPIC_API_KEY` 이름을 쓰지 않는다(개발 PC 셸의 개인 키가 서비스로 섞이지 않게). `AI_ENABLED` 는 비밀이 아니라 설정 스위치다 —
  배포 설정의 환경변수로 넣고 Vault 에 등록하지 않는다. 기본값은 꺼짐이고, 켜면 키 · 타임아웃이 있어야 기동한다 (`bootstrap-conventions.md` AI).
- 공유 Kafka(#979) 주소 `KAFKA_BOOTSTRAP_SERVERS`, 환경별 SASL 계정 `KAFKA_SASL_USERNAME` · `KAFKA_SASL_PASSWORD`, 서버 신뢰 자료 `KAFKA_SSL_CA_BASE64` 는
  기존 `kv/commerce-foundry/backend/<env>/env` 에 둔다. CA 값은 Infra에서 받은 서버 CA PEM 전체를 표준 Base64 한 줄로 인코딩한다.
  dev와 prod 계정은 따로 발급하고 해당 환경의 토픽·그룹 권한만 부여한다. 주소·계정·CA 값은 저장소에 기록하지 않으며 배포 설정 원문은 출력하지 않는다.
  `MESSAGING_ENABLED` · `KAFKA_NAMESPACE` · `KAFKA_SECURITY_PROTOCOL` · `KAFKA_SASL_MECHANISM` 은 비밀이 아닌 배포 설정이다. `KAFKA_PORT` 는 로컬 Compose 전용이다.
  인증 접속의 전환 순서와 검증 방법은 [deploy-guide.md](deploy-guide.md#4-4-kafka-공유-클러스터-310--979)를 따른다.
- JWT 키 만들기 · 환경변수 한 줄 변환 · 교체 순서는 [security-guide.md](security-guide.md) §6 이 정본이다.
- 서비스 토큰 비밀(`INTERNAL_JWT_SECRET`)은 `openssl rand -base64 32` 로 만들고 서비스 전부에 **같은 값**을 넣는다. 게이트웨이에는 넣지 않는다.
  교체는 `INTERNAL_JWT_SECRET_PREVIOUS` 로 3단계를 밟는다 — 정본은 [security-guide.md](security-guide.md) §9-6 · §9-7.
- **클라이언트 IP HMAC 키(`GATEWAY_CLIENT_IP_HASH_KEY`, 게이트웨이 전용, #89 · #135)는 Vault 등록 필요(dev/prod)다.** `openssl rand -base64 32` 로 만들고
  게이트웨이 인스턴스 전부에 같은 값을 넣는다. 비로그인 버킷 키와 하류 `X-Client-Subject` 값(security-guide.md §7-3)을 만든다 — 서비스에는 넣지 않는다.
  스위치 `GATEWAY_CLIENT_IP_ENABLED` 와 `GATEWAY_TRUSTED_PROXIES`(BFF · LB 송신 주소)는 비밀이 아니라 배포 설정의 환경변수다 — Vault 에 등록하지 않는다.
- 방문 국가 판정(#226)의 `GATEWAY_VISIT_COUNTRY_ENABLED` · `GATEWAY_VISIT_COUNTRY_DATABASE_PATH` · `GATEWAY_VISIT_COUNTRY_DATABASE_DIR` 도 비밀이 아닌 배포 설정이다.
  GeoIP 데이터 파일은 이용 조건이 있는 외부 데이터라 저장소 · 이미지에 넣지 않는다. 공급자의 내려받기 키가 생기면 게이트웨이가 아니라 파일을 내려받는 배포 작업의 비밀로 다룬다.
- **Eureka 레지스트리 비밀번호(`EUREKA_PASSWORD`, #248)는 Vault 등록 필요(dev/prod)다.** `openssl rand -hex 32` 로 만들고 service-discovery · 게이트웨이 · 서비스 전부에
  **같은 값**을 넣는다(환경마다 다른 값). 클라이언트 URL 에 실리는 값이라 영문 · 숫자 · `. _ ~ -` 만 쓴다 — 다른 문자가 있으면 Eureka 가 뜨지 않는다.
  호스트 `EUREKA_HOST` 는 비밀이 아니지만 배포 env 로 같이 넣는다. 교체 순서는 [security-guide.md](security-guide.md) §12-4.
- **로그인 · 가입 시도 이메일 HMAC 키(`AUTH_LOGIN_GUARD_HASH_KEY`, auth 전용, #66)는 Vault 등록 필요(dev/prod)다.** `openssl rand -base64 32` 로 만들고
  auth 인스턴스 전부에 **같은 값**을 넣는다. `auth.login-guard.enabled` 가 기본 켬이고 yml 에 기본값이 없어(`${AUTH_LOGIN_GUARD_HASH_KEY}`) 비었거나 32바이트 미만이면
  auth 가 뜨지 않는다. 바꾸면 진행 중인 시도 창이 모두 초기화된다 — 교체 · 운영 주의는 [security-guide.md](security-guide.md) §14-4.
  다른 키(`INTERNAL_JWT_SECRET` · `GATEWAY_CLIENT_IP_HASH_KEY`)를 재사용하지 않는다.
  시도 제한을 끄는 운영 kill switch 는 **`AUTH_LOGIN_GUARD_ENABLED=false`(`.env` 또는 OS 환경변수) 하나**다 — 비밀이 아니라 설정 스위치라 Vault 에 등록하지 않는다.
  넣지 않으면 켬이고, `.env.example` 에는 빈 값 줄 없이 주석 예시만 둔다(빈 문자열은 기본값으로 가지 않고 바인딩에 실패해 auth 가 뜨지 않는다).
  끄면 모든 이메일의 무차별 대입이 열리므로 승인자 · 최대 시간을 정해 짧게만 쓴다 — 절차는 [security-guide.md](security-guide.md) §14-4 비상 절차.
- **관리자 OTP 비밀 암호화 키(`AUTH_OTP_SECRET_KEY` · `AUTH_OTP_SECRET_KEY_PREVIOUS`, auth 전용, #238)는 Vault 등록 필요(dev/prod)다.** `openssl rand -base64 32` 로 만들고
  auth 인스턴스 전부에 **같은 값**을 넣는다. 관리자 TOTP 비밀을 DB(`auth.admin_otp_credential.secret_ciphertext`)에 AES-256-GCM 으로 저장하는 키다 — AAD 는 용도 · 회원 · 자격(`admin-otp:v1:credential:{memberId}:{credentialId}`,
  미확정 등록은 `admin-otp:v1:enrollment:{memberId}`)이라 다른 관리자 행 · 같은 관리자의 옛 자격 행 · 다른 용도로 옮겨 붙인 암호문은 복호화되지 않는다.
  행마다 그 행을 암호화한 키의 식별자(`key_id` = base64url(SHA-256(키) 앞 8바이트), 11자)를 같이 둔다. OTP 를 쓰는 관리자가 없어도 **항상 필수**다 —
  yml 에 기본값이 없어(`${AUTH_OTP_SECRET_KEY}`) 비었거나 base64 로 정확히 32바이트가 아니면 auth 가 뜨지 않는다. 다른 키를 재사용하지 않는다.
  **테스트 키를 재사용하지 않는다** — `application-test.yml` · 테스트 코드의 키는 공개 저장소에 있어 누구나 안다. 디코드한 값에 `test-only` 가 들어 있으면 auth 가 기동하지 않고,
  이 검사를 끄는 `auth.admin-otp.allow-test-only-key` 는 테스트 설정에만 둔다(운영 · 개발 yml · 환경변수 · Vault 에 넣지 않는다).
  **키를 잃으면 등록된 OTP 를 모두 읽지 못한다**(로그인 2단계가 `AUTH_039` 503) — Vault 백업 대상이다. 발급자 이름 `AUTH_OTP_ISSUER` 는 비밀이 아닌 설정이라 Vault 에 넣지 않는다.

  회전은 서비스 토큰 비밀과 같은 3단계다. `_PREVIOUS` 는 복호화에만 쓰고, 현재 키와 같은 값이면 기동하지 않는다.

  1. `AUTH_OTP_SECRET_KEY_PREVIOUS` = **새 키**(현재 키는 그대로) → auth 전부 재기동. 모든 인스턴스가 새 키를 읽을 수 있게 된다(아직 옛 키로 쓴다)
  2. `AUTH_OTP_SECRET_KEY` = 새 키, `AUTH_OTP_SECRET_KEY_PREVIOUS` = **옛 키** → auth 전부 재기동. 이후 OTP 로그인이 성공할 때마다 그 행을 새 키로 다시 암호화한다
     (같은 조건부 UPDATE 에서 `secret_ciphertext` · `key_id` 를 바꾼다). 순서를 지키면 롤링 재기동 중에 어느 인스턴스도 다른 쪽 암호문을 못 읽는 순간이 없다.
     롤링 재기동 중에는 아직 옛 설정(현재 = 옛 키)인 인스턴스가 새 키 행을 "이전 키" 로 보고 옛 키로 되돌려 암호화할 수 있다 — 읽기는 양쪽 다 되고, 재기동이 끝난 뒤의 로그인이 다시 새 키로 옮기므로 3단계 count 확인으로 수렴한다
  3. `select count(*) from auth.admin_otp_credential where key_id <> '<새 키의 key_id>'` 가 0 이 되면 `AUTH_OTP_SECRET_KEY_PREVIOUS` 를 비우고 재기동한다.
     새 키의 `key_id` 는 `printf '%s' "$KEY" | base64 -d | openssl dgst -sha256 -binary | head -c 8 | base64 | tr '+/' '-_' | tr -d '='` 로 구한다.
     0 이 되기 전에 비우면 남은 관리자는 OTP 로그인이 `AUTH_039` 다 — 오래 로그인하지 않은 관리자는 OTP 초기화(#238 PR-C)로 다시 등록하게 한다

  키가 새면 새 키로 회전한다. **DB 와 키가 함께 새면 재암호화만으로는 이미 노출된 TOTP 비밀을 폐기할 수 없다.** 영향받은 관리자마다 동료 OTP 복구 API 로 새 자격 ID·새 무작위 비밀·새 복구 코드로 교체하고, 각자가 새 기기에 재등록해야 한다. 이전 access·챌린지는 컷오프로 끊는다. 교체 전까지 관리자 API 접근을 제한하고, 고객 정보 접근·감사 로그를 조사한다.

  **OTP 긴급 복구 (#238 PR-C)**

  1. 기기 분실·복구 코드 분실이면 다른 활성 관리자가 본인 비밀번호+OTP로 `POST /api/v1/admin/admins/{memberId}/otp/recovery` 를 호출한다. 반환된 새 복구 코드 중 최소 두 개를 대상에게 별도 확인된 채널로 전달한다. 대상은 하나로 로그인하고 다른 하나로 본인 OTP를 해제해 새 기기에 등록한다. 응답·코드 원문은 티켓·채팅·로그에 남기지 않는다.
  2. API 가 503을 냈다면 DB 자격 교체와 행위자 코드 소비는 끝났으나 Redis 컷오프만 실패했을 수 있다. **새 TOTP step 또는 다른 미사용 복구 코드**로 다시 호출하고, 쓸 코드가 없으면 다른 동료 관리자 또는 3번 비상 절차로 넘어간다. **마지막 성공 응답의 코드만** 전달하고, `auth:admin-access-cutoff:{memberId}` 가 새 시각으로 기록됐는지 확인한다. 성공 전에는 대상의 이전 access가 살아 있을 수 있다.
  3. 옛 암호화 키를 잃었어도 동료에게 미사용 복구 코드가 있으면 코드 검증은 비밀 복호화 없이 가능하다. 동료와 대상의 코드가 모두 없거나 모든 키를 잃어 어떤 관리자도 재인증할 수 없으면 API 로 복구하지 못한다. 이때는 승인자 둘이 신원을 별도로 확인하고 유지보수 창에서 Vault 백업을 먼저 복구한다. 백업도 없으면 관리자 로그인·쓰기 API를 외부에서 차단하고 운영 DB의 대상 OTP 자격·복구 코드 삭제 및 비밀번호 재설정 절차를 별도로 승인·기록한 뒤, 제한된 접속에서 즉시 OTP를 다시 등록한다. **외부 차단을 해제하기 전에** 대상의 `auth:admin-access-cutoff:{memberId}` 를 현재 초 다음 값 이상으로 올려 옛 access·챌린지가 거절되는지 확인하고, OTP 재등록도 확인한다. Redis 가 복구되지 않았다면 관리자 API 차단을 유지한다. OTP가 삭제된 동안은 비밀번호만으로 로그인할 수 있다. 운영 DB 작업은 서비스가 자동 실행하지 않는다.
- **초기 관리자 시드(`ADMIN_SEED_EMAIL` · `ADMIN_SEED_PASSWORD` · `ADMIN_SEED_NAME`, auth 전용, #6)는 Vault 등록 필요(dev/prod)다.**
  실제 관리자 이메일 · 비밀번호를 yml · 테스트 픽스처 · 이슈 · PR 에 쓰지 않는다 — yml 은 `${ADMIN_SEED_EMAIL:}` 플레이스홀더만 둔다.
  비밀번호는 10~64자, 영문 · 숫자 포함 공백 없는 ASCII 이고(`openssl rand -base64 24` 로 만들고 영문 · 숫자가 모두 들었는지 본다), 같은 이메일의 관리자가 이미 있으면 덮어쓰지 않으므로
  첫 배포로 관리자를 만든 뒤 Vault 값을 지워도 된다. 운영자 본인 비밀번호 변경(#193)과 분실 시 대표 발송 재설정(#589)은 별도 API다.
  고객 회원의 분실 복구(#1879)도 이 흐름과 나뉜 별도 API다. 규칙 정본은 [security-guide.md](security-guide.md) §11-3.
- **운영자 비밀번호 재설정 SMTP(#589)**: `AUTH_ADMIN_PASSWORD_RESET_SMTP_USERNAME`·`AUTH_ADMIN_PASSWORD_RESET_SMTP_PASSWORD`는
  auth-service 전용 Vault 키로 dev/prod에 등록해야 한다. 실제 발신 주소·호스트·재설정 화면 URL도 저장소에 쓰지 않고
  `AUTH_ADMIN_PASSWORD_RESET_SENDER`·`_SMTP_HOST`·`_URL` 런타임 환경변수로 주입한다. 포트는 `_SMTP_PORT`(기본 587),
  기능 스위치는 `_ENABLED`(기본 false)다. 모든 이름은 `.env.example`·auth Compose·application.yml에서 같아야 한다.
  Vault 등록만으로 메일 도착을 증명하지 못하므로 발신 주소 검증·SMTP STARTTLS·실수신을 활성화 전에 확인한다.
- **고객 비밀번호 재설정(#1879)은 새 비밀이 없다.** 위 SMTP 값과 발신 주소, 이메일 횟수 제한용 `AUTH_LOGIN_GUARD_HASH_KEY` 를 함께 쓴다. 운영자 재설정이 꺼져 있어도 이 값들은 필요하고,
  로그인 시도 제한을 꺼 둔 환경에서도 HMAC 키는 필수다. 새 이름은 비밀이 아닌 `AUTH_CUSTOMER_PASSWORD_RESET_ENABLED`(기본 false) · `AUTH_CUSTOMER_PASSWORD_RESET_URL` 둘이다.
  SMTP 자격을 교체하면 두 기능에 함께 적용되고, HMAC 키를 교체하면 재설정 이메일 창도 함께 초기화된다.

## 3. 환경별 값의 출처

| 환경 | 출처 | 토스 키 |
|------|------|---------|
| local | `backend/.env` — `.env.example` 을 복사해 채운다 (커밋 금지) | `test_sk_` 또는 `test_gsk_`(결제위젯) 만 |
| dev | Vault | `test_sk_` 또는 `test_gsk_` 만 |
| prod | Vault | `live_sk_` 또는 `live_gsk_` 만 |

- **주입 방식(#32)**: Jenkins 배포 agent가 AppRole로 Vault KV v2를 읽고, 해당 Compose가 요구하는 키만 권한 600의 임시 `.env.runtime`에 기록한다. Compose가 컨테이너 환경변수로 전달하며, 배포 셸의 종료 처리에서 임시 파일과 Vault 토큰을 지운다. 애플리케이션은 Vault에 직접 접속하지 않는다([jenkins-cicd-guide.md](jenkins-cicd-guide.md) §6).
- **경로 규칙(#32)**: 현재 공통 키와 서비스 키를 환경당 하나의 secret `kv/commerce-foundry/backend/<env>/env`에 키 이름 그대로 둔다. 배포 시에는 모듈별 Compose 환경변수 목록으로 전달 범위를 제한한다. 서비스별 Vault 경로와 DB 계정 분리는 #258에서 정하며, 그 전까지 공통 AppRole에 환경 내 모든 서비스 키의 읽기 권한이 필요하다.
- Jenkins credential은 현재 dev·prod 모두 `commerce-foundry-vault-role-id` / `commerce-foundry-vault-secret-id`를 참조하고, Vault 주소는 Jenkins 전역 env `VAULT_ADDR`다. **prod 배포 전** 환경별 AppRole·credential 범위·배포 노드 분리 결정을 적용하고 접근 범위를 확인한다([jenkins-cicd-guide.md](jenkins-cicd-guide.md) §3·§10).
- **DB 접속 정보(`DB_URL` · `DB_USERNAME` · `DB_PASSWORD`)는 환경 축으로 나눈다** — 키 이름은 모든 환경에서 같고 값만 환경별 secret 에 다르게 둔다.
  환경은 DB 서버로 나뉘고 database · 스키마 이름은 같으므로(`service-inventory.md` §4-2), 환경마다 바뀌는 것은 호스트 · 계정 · 비밀번호뿐이다.
  지금 경로는 환경당 secret 하나(`kv/commerce-foundry/backend/<env>/env`)다. 서비스별 DB 계정으로 나누면(#258) 서비스 축을 더할지(`.../<env>/<service>`) 또는 서비스별 키 이름으로 둘지를
  #258 에서 정한다. dev 와 prod 의 DB 계정 · 비밀번호를 같은 값으로 두지 않는다.
- **개발자 계정은 테스트 키만 다룬다.** 라이브 키는 고객사 계정 소유이고 Vault 에만 있다.
- 키가 뒤바뀐 채로 기동하면 실패시킨다 (`payment-guide.md` §2 — `TossPaymentsStartupGuard`).
- payment-service `application-test.yml` 의 `test_sk_dummyForContextTestsOnly000` · 테스트 코드의 `test_sk_abc123XYZ` 같은 값은 **형식만 맞춘 더미**다 —
  §5 가 금지하는 "실제 테스트 키" 가 아니다. 실제 테스트 키는 테스트 · yml 어디에도 넣지 않는다.

## 4. 키를 추가·변경할 때

1. `backend/.env.example` 에 이름과 설명 주석을 추가한다. **값은 비운다** (로컬 기본 호스트·포트처럼 비밀이 아닌 값만 예외).
2. 쓰는 서비스의 `application*.yml` 에 플레이스홀더를 추가한다.
   같은 PR 에서 그 모듈의 배포 compose(`docker-compose-<module>.yml`) environment 에도 키를 더한다 — 빠뜨리면 배포 컨테이너에 값이 들어가지 않는다 ([deploy-guide.md](deploy-guide.md) §8).
   게이트웨이는 `GatewayDeploymentEnvironmentTest`가 공통·dev/prod 설정의 환경변수와 실제 Compose의 앵커·병합을 해석한 environment를 대조한다.
   누락·다른 이름·불필요한 키 전달·YAML 중복 키·필수 키의 빈 값 허용을 검사하며, Compose 변경도 Gradle test 입력에 포함한다.
   이 검사는 YAML 계약 검증이며 실제 `docker compose config`·Vault 주입·컨테이너 기동을 대신하지 않는다.
3. PR 본문에 `Vault 등록 필요: KEY_NAME (dev/prod)` 를 적는다. **값은 적지 않는다.**
4. 머지 전에 Vault 에 dev 값을, 배포 전에 prod 값을 등록한다.
5. 이름을 바꾸면 위 세 곳을 같은 PR 에서 바꾼다.

## 5. 하지 말 것

- yml · 테스트 픽스처 · Swagger 예시 · 로그에 실값 — 테스트 키(`test_sk_`)도 마찬가지다
- 이슈 · PR · 커밋 메시지 · 리뷰 코멘트에 키를 일부라도 붙여넣기
- `.env` 를 다른 이름으로 복사해 두기 — `.gitignore` 가 `.env.*` · `*.env` · `.env-*` · `.env_*` 까지 막지만
  `env.txt` · `.envrc`(direnv) 같은 이름은 못 막는다. 커밋 전에 `git status` 로 확인한다

## 6. 유출됐을 때

1. **키를 먼저 폐기·재발급한다** (토스 상점관리자, 카카오·네이버 개발자 콘솔, DB·스토리지).
   서비스 토큰 비밀은 새 값으로 바꾸고 `INTERNAL_JWT_SECRET_PREVIOUS` 를 비운 채 서비스 전부를 바로 재기동한다 (`security-guide.md` §9-7).
2. Vault 값을 갱신하고 서비스를 재기동한다.
3. 커밋 히스토리 정리는 그다음이다. public 저장소에 한 번 올라간 값은 지워도 **이미 공개된 것으로 본다.**

### 소셜 로그인 자격 증명 (#5)

KAKAO_CLIENT_SECRET · NAVER_CLIENT_SECRET은 Vault에서 auth-service에만 주입한다.
CLIENT_ID · REDIRECT_URI도 환경마다 Vault 배포 설정으로 관리하며 .env.example에는 키 이름과 빈 값만 둔다.
AUTH_SOCIAL_ENABLED 및 제공자 LOGIN_ENABLED는 기본 false다. 켠 제공자는 ID · secret · 고정 redirect URI가 모두 있어야 기동한다.
provider access/refresh 토큰, 인가 code, state, verifier는 DB/로그/감사로그에 저장하지 않는다.
Redis에는 state SHA-256 지문과 provider/verifier SHA-256 바인딩만 5분 동안 둔다.
