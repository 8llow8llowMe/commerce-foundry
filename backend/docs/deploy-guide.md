# Deploy Guide

> 백엔드 9개 모듈(cloud 2 + service 7)을 컨테이너로 배포하는 규칙이다. Dockerfile · compose 는 모듈 디렉터리에 있다.
> 파이프라인은 #198, Infra 등록(포트 값 · 네트워크 이름)은 #197, Vault 주입 방식·경로는 #32 에서 확정했다(`secret-management.md` §3). 실제 Vault 등록과 prod 권한 분리는 배포 전에 확인한다.
> **공개 저장소다.** 서버 주소 · 호스트 이름 · 도메인 · 포트 실값 · 시크릿을 이 문서와 compose 에 쓰지 않는다. 값은 env 로만 받는다.

## 1. 배포 모델

```text
GitHub (develop / main)
-> Jenkins 빌드 agent   ./gradlew :<group>:<module>:bootJar
-> Jenkins 배포 agent   모듈 디렉터리 + jar 를 배포 경로로 옮기고 jar 를 app.jar 로 둔다
                         Vault 값 → .env.runtime (KEY='value', chmod 600, up 뒤 삭제)
                         docker compose -p commerce-<module>-<env> --env-file .env.runtime \
                           -f docker-compose-<module>.yml up -d --build --wait <module>-<env>
-> 헬스 확인             --wait 가 healthcheck 가 healthy 가 될 때까지 기다린다(§5)
```

- 레지스트리를 쓰지 않는다. 이미지는 배포 호스트에서 `--build` 로 만든다. Dockerfile 은 `app.jar` 하나만 복사한다(싱글 스테이지, 이미지 안에서 Gradle 을 돌리지 않는다).
- bootJar 산출물은 `backend/<group>/<module>/build/libs/<module>-<version>.jar` 하나다(예: `service-discovery-0.0.1-SNAPSHOT.jar`). `-plain.jar` 는 만들지 않는다.
- 빌드 컨텍스트는 모듈 디렉터리다. `.dockerignore` 가 `app.jar` 말고는 보내지 않는다.
- 애플리케이션은 `.env` 파일을 읽지 않는다(local 프로파일만 읽는다). 값은 compose 의 `environment` 로만 들어간다.
- **`.env.runtime` 규칙** (#198 파이프라인도 이 형식으로 쓴다)
  - 값은 작은따옴표로 감싼다 — `KEY='value'`. compose 는 따옴표 없는 값의 `$` 를 보간하고 ` #` 뒤를 주석으로 잘라, 시크릿에 그 문자가 들면 값이 조용히 바뀐다.
    작은따옴표 안에서는 보간 · 주석 처리가 없다. 값에 작은따옴표가 들면 안 된다(만들 때 거른다).
  - 파일은 `chmod 600` 으로 만들고 `up` 이 끝나면(성공 · 실패 모두) 지운다. 배포 경로에 시크릿 파일을 남기지 않는다.
- **시크릿 노출 한계** — 값이 컨테이너 환경변수로 들어가므로 호스트에서 docker 권한이 있으면 `docker inspect` 로 보인다.
  배포 호스트의 docker 그룹 · sudo 권한을 시크릿 열람 권한으로 다룬다. docker secrets · 파일 마운트로 바꿀지는 #32 에서 검토한다.

## 2. 이름 규칙

| 항목 | 규칙 | 예 |
|------|------|----|
| Dockerfile | `<module>.Dockerfile` (모듈 디렉터리) | `service/auth-service/auth-service.Dockerfile` |
| compose 파일 | `docker-compose-<module>.yml` (모듈 디렉터리) | `service/auth-service/docker-compose-auth-service.yml` |
| compose 서비스 | `<module>-{dev\|prod}` | `auth-service-dev` |
| 이미지 | `commerce-<module>:{dev\|prod}` | `commerce-auth-service:dev` |
| 컨테이너 | `commerce-<module>-{dev\|prod}` | `commerce-auth-service-dev` |
| compose 프로젝트 | `commerce-<module>-{dev\|prod}` (`-p` 로 반드시 준다) | `commerce-auth-service-dev` |

- dev · prod 는 다른 서버에 올릴 수도, 한 호스트에 함께 올릴 수도 있다. 아래 규칙은 둘 다에서 안전하게 정했다.
- **이미지 이름은 dev · prod 가 같고 환경은 태그로 가른다.** 같은 호스트에 dev · prod 가 함께 있어도 dev 빌드가 prod 가 쓰는 이미지를 덮지 않는다
  (태그까지 같으면 prod 를 `--build` 없이 다시 올릴 때 dev jar 로 뜬다).
- **compose 프로젝트는 환경마다 다르다.** `up --remove-orphans` 가 다른 환경 · 다른 모듈의 컨테이너를 지우지 않는다.
  `-p` 를 빼면 디렉터리 이름(`auth-service`)이 프로젝트가 돼 같은 호스트의 다른 compose 와 섞인다 — compose 파일에 `name:` 을 두지 않으므로 반드시 준다.
- 프로파일은 서비스 이름에 묶여 있다(`<module>-dev` → `SPRING_PROFILES_ACTIVE=dev`, `-prod` → `prod`). env 파일 값에 맡기지 않는다 —
  prod 컨테이너가 dev 프로파일(`ddl-auto: update` · Swagger 열림)로 뜨는 일을 막는다. prod 프로파일 yml 은 없어 공통 `application.yml` 의 닫힌 기본값으로 뜬다.

## 3. 포트 · 메모리

개발·운영 호스트 포트 대역의 정본은 Infra의 배치 원칙에 있다. 각 모듈이 읽는 호스트 포트 키는 아래 표를 따른다. [Infra `README.md`의 포트 대역](https://github.com/8llow8llowMe/infra/blob/facc68e562d08aea14e519c46017a65d6752f4a8/README.md#L174-L182)

컨테이너 안 포트는 `application.yml` 의 `server.port` 로 고정이고 dev · prod 가 같다(`service-inventory.md`). 호스트 포트만 env 로 다르다.

| 모듈 | 컨테이너 포트 | 호스트 포트 키 (값은 #197) | 호스트 바인딩 | 메모리 상한 키 | 기본값 dev / prod |
|------|---------------|----------------------------|----------------|----------------|-------------------|
| service-discovery | 8761 | `SERVICE_DISCOVERY_PORT_{DEV,PROD}` | 루프백 | `SERVICE_DISCOVERY_MEM_LIMIT_{DEV,PROD}` | 384m / 512m |
| api-gateway | 8000 | `API_GATEWAY_PORT_{DEV,PROD}` | `API_GATEWAY_BIND_{DEV,PROD}` (기본 루프백) | `API_GATEWAY_MEM_LIMIT_{DEV,PROD}` | 512m / 768m |
| auth-service | 8081 | `AUTH_SERVICE_PORT_{DEV,PROD}` | 루프백 | `AUTH_SERVICE_MEM_LIMIT_{DEV,PROD}` | 768m / 1g |
| product-service | 8082 | `PRODUCT_SERVICE_PORT_{DEV,PROD}` | 루프백 | `PRODUCT_SERVICE_MEM_LIMIT_{DEV,PROD}` | 768m / 1g |
| order-service | 8083 | `ORDER_SERVICE_PORT_{DEV,PROD}` | 루프백 | `ORDER_SERVICE_MEM_LIMIT_{DEV,PROD}` | 768m / 1g |
| payment-service | 8084 | `PAYMENT_SERVICE_PORT_{DEV,PROD}` | 루프백 | `PAYMENT_SERVICE_MEM_LIMIT_{DEV,PROD}` | 768m / 1g |
| delivery-service | 8085 | `DELIVERY_SERVICE_PORT_{DEV,PROD}` | 루프백 | `DELIVERY_SERVICE_MEM_LIMIT_{DEV,PROD}` | 768m / 1g |
| operations-service | 8086 | `OPERATIONS_SERVICE_PORT_{DEV,PROD}` | 루프백 | `OPERATIONS_SERVICE_MEM_LIMIT_{DEV,PROD}` | 768m / 1g |
| support-service | 8087 | `SUPPORT_SERVICE_PORT_{DEV,PROD}` | 루프백 | `SUPPORT_SERVICE_MEM_LIMIT_{DEV,PROD}` | 768m / 1g |

- **외부에는 게이트웨이만 연다**(`architecture-guide.md` §6). Eureka · 서비스는 호스트 루프백(`127.0.0.1`)에만 포트를 연다 — 게이트웨이 라우팅 ·
  Eureka 등록 · 서비스 간 호출은 같은 docker 네트워크 안에서 닿으므로 호스트 포트는 호스트 안 점검용이다. Eureka 레지스트리는 HTTP Basic 이다(#248, `security-guide.md` §12).
  평문 HTTP 라 모듈을 다른 호스트로 나눠야 하면 바인딩과 전송 암호화를 같이 정한다(#197 · #32).
- 게이트웨이 바인드 주소는 `API_GATEWAY_BIND_{DEV,PROD}` 로 받고 기본값은 루프백이다(닫힌 쪽). 앞단(BFF · LB)이 닿아야 하는 주소만 넣는다 — 외부 노출 규칙은 §6.
- **한 compose 파일에 dev · prod 가 같이 있고 compose 는 파일 전체를 보간한다.** 포트 키는 `:?`(비면 실패)라 dev 배포의 env 에도 `_PROD` 키가 있어야 한다(반대도 같다).
  파이프라인(#198)은 반대 환경의 `<MODULE>_PORT_{DEV|PROD}` 를 `'0'` 자리값으로 채운다 — 그 서비스는 올리지 않아 포트를 잡지 않으므로
  **Vault 에는 자기 환경 포트만 넣는다.** `_BIND_` · `_MEM_LIMIT_` 은 compose 기본값이 있어 채우지 않는다(`jenkins-cicd-guide.md`). 손으로 배포할 때도 같은 방식으로 채운다.
- 힙은 Dockerfile 의 `-XX:MaxRAMPercentage=70.0` 이 메모리 상한의 70% 로 정한다. 나머지 30% 는 메타스페이스 · 스레드 · 다이렉트 버퍼 몫이다.
  기본값은 출발점이다 — 실제 RSS 를 보고 조정하고, 상한을 줄이면 비율 때문에 non-heap 이 같이 줄어드는 것을 감안한다. OOM 이면 `-XX:+ExitOnOutOfMemoryError` 로 끝나 `restart` 가 다시 띄운다.

## 4. 환경변수 계약

`backend/.env.example` 이 키 이름의 정본이다. **Vault 키 이름 = 환경변수 이름 = compose 의 키 이름**이다(`secret-management.md`).
compose 의 `environment` 에는 **그 모듈이 실제로 읽는 키만** 넘긴다. 아래 표는 각 모듈 `application.yml` · `application-dev.yml` 의 `${KEY}` 를 추출한 것이다.

개발 상품 스토리지(#451)는 Jenkins 전역 환경변수 `COMMERCE_PRODUCT_DEV_STORAGE_ENABLED`로 선택한다.
이 값이 `true`인 `develop`의 product-service 배포는 개발 전용 Compose 파일을 함께 사용한다.
Jenkins는 개발 Vault 경로에서 오버레이의 여섯 필수 `STORAGE_*` 키를 검사하고, 오버레이가 컨테이너에 `STORAGE_ENABLED=true`를 전달한다.
개발 버킷·서비스 계정·CORS·수명 규칙을 확인한 뒤 이 스위치를 켠다. 값은 다음 개발 배포에 반영되며, 미설정 또는 `false`면 기본 Compose로 배포한다.
오버레이가 없는 이전 커밋으로 개발 배포를 되돌릴 때는 스위치를 먼저 끈다. 배포 방법은 [Jenkins CI/CD 가이드](jenkins-cicd-guide.md)를 따른다. [스토리지 준비 조건](bootstrap-conventions.md#storage-오브젝트-스토리지를-쓰는-서비스만)

대용량 멀티파트 업로드(#1820)는 전용 격리 버킷·자격증명과 별도의 발급 스위치를 사용한다. 개발 환경의 적용 순서는 [멀티파트 개발 배포 준비](display-media-upload-guide.md#개발-배포-준비)를 따른다.

### 4-1. 모듈별 키

| 키 | 시크릿 | compose 보간 | discovery | gateway | auth | product | order | payment | delivery | support |
|----|--------|--------------|:---:|:---:|:---:|:---:|:---:|:---:|:---:|:---:|
| `EUREKA_HOST` | - | `:?` 필수 (§4-2) | | O | O | O | O | O | O | O |
| `EUREKA_PASSWORD` | O | `:?` 필수 | O | O | O | O | O | O | O | O |
| `DB_URL` · `DB_USERNAME` | - | `:?` 필수 | | | O | O | O | O | O | O |
| `DB_PASSWORD` | O | `:?` 필수 | | | O | O | O | O | O | O |
| `REDIS_PORT` | - | `:?` 필수 | | O | O | | | | | O |
| `REDIS_HOST` | - | `:-` 빈 값, standalone 기동에 필수 | | O | O | | | | | O |
| `REDIS_CONNECTION_PROFILE` · `REDIS_SENTINEL_MASTER` · `REDIS_SENTINEL_NODES` | - | `:-` 빈 값, Sentinel 선택 시 설정 | | O | O | | | | | O |
| `REDIS_SENTINEL_USERNAME` · `REDIS_SENTINEL_PASSWORD` | O (인증 사용 시) | `:-` 빈 값 | | O | O | | | | | O |
| `REDIS_PASSWORD` | O | `:?` 필수 | | O | O | | | | | O |
| `SNOWFLAKE_DATACENTER_ID` | - | `:?` 필수 | | | O | O | O | O | O | O |
| `JWT_PUBLIC_KEY` | - (Vault 배포) | `:?` 필수 | | O | O | O | O | O | O | O |
| `JWT_PUBLIC_KEY_PREVIOUS` | - | `:-` 빈 값 | | O | O | O | O | O | O | O |
| `JWT_PRIVATE_KEY` | O | `:?` 필수 | | | O | | | | | |
| `INTERNAL_JWT_SECRET` | O | `:?` 필수 | | | O | O | O | O | O | O |
| `INTERNAL_JWT_SECRET_PREVIOUS` | O | `:-` 빈 값 | | | O | O | O | O | O | O |
| `GATEWAY_CORS_ALLOWED_ORIGINS` · `GATEWAY_TRUSTED_PROXIES` | - | `:-` 빈 값 | | O | | | | | | |
| `GATEWAY_CLIENT_IP_ENABLED` | - | `-false` (미설정만 기본값, 빈 값은 기동 거절) | | O | | | | | | |
| `GATEWAY_CLIENT_IP_HASH_KEY` | O | `:-` 빈 값 | | O | | | | | | |
| `GATEWAY_CUSTOMER_ACCESS_CUTOFF_ENABLED` | - | `-false` (미설정만 기본값, 빈 값은 기동 거절. 켜기 전 조건은 아래 "게이트웨이 고객 접속 차단 켜기") | | O | | | | | | |
| `GATEWAY_VISIT_COUNTRY_ENABLED` | - | `-false` (미설정만 기본값, 빈 값은 기동 거절) | | O | | | | | | |
| `GATEWAY_VISIT_COUNTRY_DATABASE_PATH` | - | `:-` 빈 값 (켤 때만 필수, 컨테이너 안 절대 경로) | | O | | | | | | |
| `GATEWAY_VISIT_COUNTRY_DATABASE_DIR` | - | `volumes` 전용, `:-geoip` (비우면 빈 이름 볼륨) | | O | | | | | | |
| `ADMIN_SEED_EMAIL` · `ADMIN_SEED_PASSWORD` | O | `:-` 빈 값 | | | O | | | | | |
| `ADMIN_SEED_NAME` | - | `:-` 빈 값 | | | O | | | | | |
| `AUTH_LOGIN_GUARD_HASH_KEY` | O | `:-` 빈 값 | | | O | | | | | |
| `AUTH_LOGIN_GUARD_ENABLED` | - | `-false` (미설정만 기본값, 빈 값은 기동 거절) | | | O | | | | | |
| `AUTH_CUSTOMER_PASSWORD_RESET_ENABLED` | - | `:-false` (켜면 URL · `AUTH_ADMIN_PASSWORD_RESET_SMTP_*` · `_SENDER` · `AUTH_LOGIN_GUARD_HASH_KEY` 필수) | | | O | | | | | |
| `AUTH_CUSTOMER_PASSWORD_RESET_URL` | - | `:-` 빈 값 | | | O | | | | | |
| `AUTH_WITHDRAWAL_ENABLED` | - | `:-false` (켜기 전 조건은 아래 "회원 탈퇴 스위치") | | | O | | | | | |
| `AUTH_OTP_SECRET_KEY` | O | `:?` 필수 | | | O | | | | | |
| `TOSS_SECRET_KEY` | O | `:?` 필수 | | | | | | O | | |
| `PAYMENT_SETTLEMENT_ENABLED` | - | `:-false` (정산 대사 #219 — 운영 DDL 적용 · 정산 응답 계약 확인 뒤에만 true) | | | | | | O | | |
| `AUTH_OTP_SECRET_KEY_PREVIOUS` | O | `:-` 빈 값 | | | O | | | | | |
| `AUTH_OTP_ISSUER` | - | `:-Commerce Foundry Admin` | | | O | | | | | |
| `AUTH_SOCIAL_ENABLED` · `KAKAO_LOGIN_ENABLED` · `NAVER_LOGIN_ENABLED` | - | `:-false` | | | O | | | | | |
| `KAKAO_CLIENT_ID` · `NAVER_CLIENT_ID` · `KAKAO_REDIRECT_URI` · `NAVER_REDIRECT_URI` | - | `:-` 빈 값 | | | O | | | | | |
| `KAKAO_CLIENT_SECRET` · `NAVER_CLIENT_SECRET` | O | `:-` 빈 값 | | | O | | | | | |
| `STORE_FEATURES_CUSTOM_ORDER` · `STORE_FEATURES_PREORDER` · `STORE_FEATURES_PRODUCT_VIDEO` · `STORE_FEATURES_LOOKS` | - | `:-false` | | | | O | | | | |
| `PRODUCT_DETAIL_IMAGE_MIGRATION_ENABLED` | - | `:-false` (켜기 전 조건은 아래 #678 설명) | | | | O | | | | |
| `STORE_FEATURES_INTERNATIONAL_SHIPPING` | - | `:-false` | | | | | | | O | |
| `TIME_ZONE` | - | `:-UTC` | O | O | O | O | O | O | O | O |
| `COMMERCE_DOCKER_NETWORK` · 포트 · 메모리 (§3) | - | 네트워크 · 포트 `:?`, 메모리 `:-` | O | O | O | O | O | O | O | O |

api-gateway 의 GeoIP(MMDB) 파일(#226)은 저장소 · 이미지에 넣지 않고 배포 호스트의 디렉터리를 컨테이너 `/app/geoip` 에 읽기 전용으로 붙인다.
`GATEWAY_VISIT_COUNTRY_DATABASE_DIR` 에 호스트 디렉터리의 절대 경로를, `GATEWAY_VISIT_COUNTRY_DATABASE_PATH` 에 `/app/geoip/<파일>` 을 넣는다. 둘 다 비우면 빈 이름 볼륨이 붙고 기능은 꺼진 채 뜬다.
- 컨테이너의 `app` 사용자가 읽을 수 있어야 한다(디렉터리 `o+rx`, 파일 `o+r`).
- **교체는 같은 디렉터리에 새 파일을 다 쓴 뒤 `mv` 로 이름을 바꾼다.** 재기동은 필요 없고 5분 안에 반영된다. 제자리에 덮어쓰면 쓰는 도중의 파일을 읽을 수 있다. 디렉터리 자체를 바꿔치우면 컨테이너에 보이지 않는다.
- 켜는 순서는 `GATEWAY_CLIENT_IP_*` · `GATEWAY_TRUSTED_PROXIES` → 파일 배치 → `GATEWAY_VISIT_COUNTRY_ENABLED=true` 다. 켠 뒤 `visit country database ready` 로그로 확인한다. 헬스는 파일 상태를 보지 않는다(`security-guide.md` §7-3).

**결제 · 주문 기능 스위치 (#1881)** — 모두 비밀이 아니고 기본은 꺼짐이다. compose 가 넘기므로 환경별 배포 값(Vault)에 `true` 를 넣고 그 서비스를 다시 배포하면 켜진다. 선행 조건 없이 켜면 기동이 실패하거나 요청이 실패한다.

| 키 | 서비스 | 켜기 전 |
|----|--------|---------|
| `ORDER_MEMBER_WITHDRAWAL_CONSUMER_ENABLED` | order | 토픽과 `orders.processed_event` — §4-4 "회원 탈퇴 → 장바구니 정리 켜는 순서" |
| `ORDER_PAYMENT_APPROVAL_CONSUMER_ENABLED` | order | 스윕 `ORDER_PAYMENT_RESTORATION_SWEEP_ENABLED` 와 토픽 — §4-4 "결제 → 주문 반영 켜는 순서" |
| `ORDER_CANCELLATION_PARTIAL_ENABLED` | order | "결제 후 부분 취소 켜기 (#684 PR-4)" |
| `ORDER_MANUAL_REFUND_RECONCILIATION_ENABLED` · `_INTERVAL` · `_GRACE` | order | payment 조회 API 와 DDL 선배포, 그 뒤 order 를 꺼진 채 배포 |
| `ORDER_CLAIM_ORDER_SETTLEMENT_ENABLED` | order | "주문 정리 켜기 (#695 PR-2 · PR-3)" 의 DDL |
| `ORDER_CLAIM_MANUAL_NO_REFUND_ENABLED` | order | "'환불 없음' 수동 확정 켜기 (#795 PR-B)" |
| `ORDER_CLAIM_UNRECONCILED_REFUND_ENABLED` | order | "대조 불가 결제의 환불 확정 켜기 (#879)" — payment 근거 테이블 DDL 이 먼저다 |
| `PAYMENT_RECOVERY_ENABLED` | payment | `payment.outbox` · `payment.shedlock` DDL (`payment-guide.md`) |
| `PAYMENT_AUTO_CANCEL_ENABLED` | payment | 자동 취소 DDL 과 커서 seed 3행 (`payment-cancellation-ddl.md`) |
| `PAYMENT_ORDER_EXPIRY_CONSUMER_ENABLED` · `PAYMENT_ORDER_RESULT_CONSUMER_ENABLED` | payment | `MESSAGING_ENABLED` 와 토픽 — §4-4 |
| `PAYMENT_ORDER_RESULT_RECONCILIATION_ENABLED` | payment | 재대조 DDL 과 커서 seed (`payment-order-reconciliation.sql`) |
| `PAYMENT_WEBHOOK_ENABLED` | payment | inbox DDL 과 PG 웹훅 등록 (`payment-webhook-guide.md`) |

**compose 에 키를 처음 더한 버전을 배포하기 전에 환경별 Vault 에 그 키가 이미 있는지 확인한다.** Jenkins 는 compose 가 보간하는 키만 컨테이너에 넘기므로,
지금까지 무시되던 `true` 가 있으면 그 배포에서 바로 켜진다. 선행 조건을 끝내지 않은 키는 `false` 로 바꾸거나 지운 뒤 배포한다.

**회원 탈퇴 스위치 (#884)** — `AUTH_WITHDRAWAL_ENABLED` 는 비밀이 아니고 기본은 꺼짐이다. 꺼져 있으면 실행 API 가 503 `AUTH_071` 이고 미리보기는 `enabled=false` 로 알리며 판정은 그대로 답한다. 새 DDL · Vault 비밀은 없다.
탈퇴는 되돌릴 수 없으므로 아래를 모두 마친 뒤에만 켠다.

1. **토픽** — `<ns>.auth.member-withdrawn` · `.dlt` 와 ACL 을 Infra 에 반영한다(§4-4). `MESSAGING_ENABLED` 와 이 스위치가 둘 다 켜지면 기동 때 확인하고, 없으면 auth 가 뜨지 않는다.
2. **auth 배포** — 스위치를 끈 채 모든 인스턴스를 이 버전으로 교체한다. order 의 회원 범위 관측 API(#884 BE-2)가 떠 있어야 한다. 없으면 503 `AUTH_065` 다.
3. **점검 SQL** — `api-design-guide.md` "#884 회원 탈퇴 켜기 전 점검" 을 읽기 전용으로 실행한다. #1894 의 백필 대상이 0명이고 어긋난 회원의 판정도 끝나 있어야 한다.
4. **로그인 시도 제한** — `AUTH_LOGIN_GUARD_ENABLED=true` 와 `AUTH_LOGIN_GUARD_HASH_KEY` 가 필요하다. compose 기본은 꺼짐이고, 꺼져 있으면 비밀번호를 쓰는 회원의 탈퇴가 503 `AUTH_060` 이다.
5. **게이트웨이 고객 접속 차단 `GATEWAY_CUSTOMER_ACCESS_CUTOFF_ENABLED` 를 이 스위치보다 먼저 켠다**(아래 "게이트웨이 고객 접속 차단 켜기"). 꺼져 있으면 탈퇴한 회원의 다른 기기가 access 만료까지 주문 · 결제를 부를 수 있다(`security-guide.md` §13-3).
6. **메시징과 정리 컨슈머를 이 스위치보다 먼저 켠다** — auth · order · product 의 `MESSAGING_ENABLED`, 장바구니 `ORDER_MEMBER_WITHDRAWAL_CONSUMER_ENABLED`(#1926, §4-4), 재입고 신청 `PRODUCT_MEMBER_WITHDRAWN_CONSUMER_ENABLED`(#1927, "탈퇴 회원 신청 정리 켜기"). 토픽과 발행한 outbox 의 보존이 7일이라 그보다 늦게 붙으면 앞선 탈퇴를 놓친다. 먼저 켜지 못했으면 auth 의 `withdrawn_at` 을 기준으로 다시 채운다.
   상담 종료 `SUPPORT_MEMBER_WITHDRAWN_CONSUMER_ENABLED`(#1932, "탈퇴 회원 상담 종료 켜기")도 같은 이유로 먼저 켠다. support 의 `MESSAGING_ENABLED` 가 함께 필요하다.
7. **화면** — 재확인 · 완료 화면과, BFF 가 refresh 를 넣고 200 에서 쿠키를 지우는 처리를 배포한다.
8. **전문가 확인** — 탈퇴 뒤 남는 정보의 보존 · 파기 기준을 확인한다. 이 문서는 기간과 대상을 정하지 않는다.
9. **켜기** — 모든 auth 인스턴스에서 함께 켠다. 인스턴스마다 다르면 요청에 따라 `AUTH_071` 과 미리보기의 `enabled` 가 엇갈린다.

되돌릴 때는 스위치만 끈다. 이미 끝난 탈퇴는 되돌리지 못하고, 쌓인 이벤트는 계속 나가므로 토픽을 지우지 않는다.
메시징을 끈 채 탈퇴를 켰던 환경은, 나중에 탈퇴를 끄고 메시징만 켤 때도 토픽이 있어야 한다. 미발행 `member-withdrawn` 이벤트가 outbox 에 남아 있으면 기동 확인은 지나가고 발행만 계속 실패해 다른 이벤트까지 밀린다.
메시징이 꺼진 채 이 스위치만 켜면 이벤트가 `auth.outbox` 에 쌓이고 정리 컨슈머는 받지 못한다. 메시징을 먼저 켠다.

**게이트웨이 고객 접속 차단 켜기 (#1939)** — `GATEWAY_CUSTOMER_ACCESS_CUTOFF_ENABLED` 는 비밀이 아니고 기본은 꺼짐이다. 켜면 탈퇴 · 비밀번호 재설정 · 소셜 연결 해제 전에 발급한 고객 access 를 게이트웨이가 401 `SECURITY_004` 로 막는다(`security-guide.md` §7-1-1).
새 DDL · Vault 비밀은 없다. **재설정과 연결 해제에서도 다른 기기가 바로 로그아웃되므로 고객 응대 담당자에게 먼저 알린다.** 순서:

1. 스위치를 끈 채 모든 게이트웨이 인스턴스를 이 버전으로 교체한다.
2. **화면 — #1941 배포 뒤에 켠다.** 스토어프론트 서버 화면이 막힌 토큰의 401 을 받으면 공개 조회를 비로그인으로 다시 부르게 하는 변경이다. 없으면 다른 기기의 상품 화면이 access 쿠키 만료(기본 30분)까지 오류로 보일 수 있다.
3. auth 의 `auth.token.refresh-family-max-lifetime` 이 access 최대 수명(1시간 + 시계 오차)보다 긴지 확인한다. 기본 30일이면 충분하다.
4. dev 에서 켜고 비밀번호 재설정과 소셜 연결 해제를 각각 해 본다. 폐기 전 토큰은 거절되고 다시 로그인한 토큰과 다른 회원의 토큰은 통과해야 한다. 탈퇴는 dev 에서 탈퇴 스위치를 켠 뒤 같은 방법으로 확인한다.
5. 운영의 모든 게이트웨이 인스턴스에서 함께 켠다. 일부만 켜면 꺼진 인스턴스로 간 요청이 통과한다.

되돌릴 때는 스위치를 끄고 게이트웨이를 다시 띄운다. 게이트웨이는 값을 읽기만 하므로 되돌릴 데이터가 없다. 끄면 폐기 전 access 가 만료까지 다시 통과한다.

`payment.enabled` 와 `order.cancellation.retry.enabled` 는 compose 가 넘기지 않는다. dev 는 `application-dev.yml` 이 켜는데, 환경 변수가 프로파일 yml 보다 우선하므로
기본값 `false` 를 넘기면 dev 결제가 꺼진다. 운영에서 켤 때는 dev 배포 값도 함께 정하고 넘긴다.

product-service 의 `REORDER_SUGGESTION_ENABLED`(#229)와 `ADDITIONAL_CURRENCY_PRICING_ADMIN_EDIT_ENABLED`(#20 B2 어드민 추가 통화 가격 편집, 꺼지면 GET · PATCH `/currency-prices` 409 `PRODUCT_PRICE_001`)도
compose 가 `:-false` 로 넘긴다(비밀 아님). 추가 통화 편집은 FE 화면 준비를 확인한 뒤 켠다(`usd-pricing-guide.md` §4-1 · §7-2).

`PRODUCT_MEMBER_WITHDRAWN_CONSUMER_ENABLED`(#1927 고객 탈퇴 → 재입고 알림 신청 삭제)도 compose 가 `:-false` 로 넘긴다(비밀 아님). `MESSAGING_ENABLED` 와 토픽이 먼저다 — "탈퇴 회원 신청 정리 켜기 (#1927)".

`SUPPORT_MEMBER_WITHDRAWN_CONSUMER_ENABLED`(#1932 고객 탈퇴 → 열린 상담 종료 · 실시간 연결 끊기)도 compose 가 `:-false` 로 넘긴다(비밀 아님). 켜는 순서는 "탈퇴 회원 상담 종료 켜기 (#1932)".
`SUPPORT_RETENTION_ENABLED`(`:-false`) · `SUPPORT_RETENTION_MODE`(`:-PREVIEW`)(#470 상담 메시지 본문 보존 정리)도 compose 가 넘긴다(비밀 아님). 켜는 순서는 "상담 메시지 본문 보존 정리 켜기 (#470)".

product-service 의 `PRODUCT_DETAIL_IMAGE_MIGRATION_ENABLED`(#678 본문 관리 이미지 교체 internal API, 비밀 아님)도 compose 가 `:-false` 로 넘긴다. dev·prod 모두 값을 생략하면 꺼짐(두 API 409 `PRODUCT_DETAIL_IMAGE_001`)이다.
켜려면 이관 리허설 승인과 함께 product-service 의 `STORAGE_*` 주입이 필요하고, 호출자가 교체를 겹쳐 부르지 않아야 한다(동시 실행 1). `STORAGE_PUBLIC_BASE_URL` 은 `store.media.public-base-url` 도 채운다 — 비면 출처 조회(GET)도 503 `PRODUCT_DETAIL_IMAGE_002` 다. 스토리지가 꺼져 있으면
본문에 맞는 승인이 있는 교체만 503 이고, 출처 조회와 맞는 승인이 없는 교체는 그대로 200 이다(`migration-guide.md` D5).

operations-service 의 `CAFE24_DETAIL_IMAGE_*`(#678 상세 이미지 취득 · 반영 작업)는 **compose 가 넘기지 않는다** — 모든 환경에서 꺼짐(등록 409 `MIGRATION_017`)이다.
저장된 비공개 이미지는 운영자가 확인 주소 발급 API(`api-design-guide.md` §7-5)의 서명 주소로 보고, 반영할 것만 골라 승인한다.
켜려면 위 product-service 플래그와 함께 허용 호스트 · 미디어 기준 주소 · 공개 버킷 키 다섯(`CAFE24_DETAIL_IMAGE_STORAGE_*`) · 비공개 준비 버킷 키 다섯(`CAFE24_DETAIL_IMAGE_STAGING_STORAGE_*`)을
operations-service 의 compose environment 에 더하고 작업 결과 저장소(`STORAGE_ENABLED` 와 `STORAGE_*`)를 켠다.
하나라도 비었거나, 결과 저장소가 꺼져 있거나, 준비 버킷이나 결과 저장소의 버킷 이름이 공개 버킷과 같거나, 준비 버킷과 공개 버킷의 access key 가 같거나, 실행 시간 예산을 넘으면 기동하지 않는다(`migration-guide.md` D5).
켜기 전에 실제 버킷에서 확인한다.

- 준비 버킷: 익명 GET 이 403 인지, `cafe24-detail-image-staging/` 만료 규칙(기본 4일)이 걸려 있는지, 없는 객체의 HEAD 가 404 인지.
- 확인 주소: 운영자 브라우저에서 서명 주소가 열리고 응답의 `Cache-Control` 이 `private, no-store` 인지. 주소의 호스트가 준비 버킷의 endpoint 라 운영자 망에서 접속할 수 있어야 한다.
- 되돌리기: #678 의 비공개 준비가 들어가기 전 이미지로 롤백하려면 `CAFE24_DETAIL_IMAGE_ENABLED` 를 먼저 끈다. 이전 버전의 취득 작업은 확인 전 이미지를 공개 버킷에 바로 쓴다.
- 결과 파일 버킷: compose 는 지금 operations-service 에 product-service 와 같은 `STORAGE_*` 키를 넘긴다. 결과 파일에 원본 주소가 들어가므로 공개 미디어 버킷과 다른 비공개 버킷으로 먼저 나눈다.

product-service 의 `STORE_SELECTABLE_CURRENCIES`(#20 C1 · C2a 고객 상세 · 목록 `?currency=` 허용 통화, 쉼표 구분 · 비밀 아님)는 `application.yml` 이 `${…:}`(빈 목록 = 꺼짐)로 읽고
**compose 가 넘기지 않는다**. dev 는 `application-dev.yml` 이 `KRW,USD` 로 켠다. prod 는 항상 꺼짐(`?currency=` → 400 `PRODUCT_009`)이다.
yml 값은 compose 가 이 키를 넘기지 않는 동안만 적용된다. compose 에 키를 더하면 env 가 프로파일 yml 을 덮으므로 dev .env.runtime 에도 값이 필요하다(Spring 은 OS 환경 변수를 프로파일 yml 보다 먼저 본다).
prod 에서 켜는 조건은 C3 FE 가 통화 선택 UI 와 구매 차단을 **같은 배포**로 냈고, 명시 통화일 때 상세 장바구니 담기 · 바로 구매 · Shop the Look 담기 ·
C2 목록 · 카드 빠른 담기가 막히는 것을 FE 브라우저 시험이 고정했는지다(`usd-pricing-guide.md` §7-3 C 완료 기준).
확인한 뒤 INFRA 승인으로 §4-2 규칙(`:-` 빈 값)에 맞춰 product compose environment 에 더하고 이 표에 행을 올린다(`usd-pricing-guide.md` §7 "C1 구현 범위").
prod 에서 켜기 전에 함께 확인한다(#20 C2a 목록).
- **CDN · 리버스 프록시 캐시 키** — 고객 상품 API 앞에 캐시가 있으면 쿼리 문자열 전체(`currency` 포함)가 키에 들어가는지 확인한다(§6 "CDN · 리버스 프록시 캐시 키").
  목록도 통화를 URL 쿼리로만 가르고 통화용 `Vary` 가 없다.
- **두 유니크 제약이 운영 DB 에 있는가** — `uk_product_price_product_id_sale_price_currency`(product_price) · `uk_sku_price_sku_id_additional_price_currency`(sku_price).
  명시 통화 목록 · SKU 집계는 그 통화 가격행을 상품 · SKU 에 left join 하므로 행이 늘지 않는다는 전제를 이 둘에 기댄다 — 없으면 같은 상품이 두 번 나오거나 집계가 틀린다.
  `select conname from pg_constraint where conname in ('uk_product_price_product_id_sale_price_currency', 'uk_sku_price_sku_id_additional_price_currency');` 가 두 행이어야 한다.
- **은퇴 옵션을 쓰는 판매중 SKU 가 0 인가** — 명시 통화 SKU 집계(카드 가격 · 상태)는 은퇴 옵션 SKU 를 거르지 않고 "은퇴 SKU 는 판매 중지"에 기댄다
  (`OptionRetirementProcessor` 가 판매 중지로 바꾸고 `SkuBulkUpdateProcessor` 가 다시 판매중으로 돌리는 것을 막는다). 직접 고친 데이터가 있으면 카드가 상세에 없는 SKU 를 센다.
  읽기 전용 질의(운영자용, 결과가 0 이어야 한다):
  `select count(*) from product.sku s where s.sale_status = 'ON_SALE' and exists (select 1 from product.product_option_value v left join product.product_option_group g`
  `on g.id = v.option_group_id and g.product_id = v.product_id where v.product_id = s.product_id and (v.retired_at is not null or g.retired_at is not null)`
  `and ',' || s.option_value_key || ',' like '%,' || v.id || ',%');` — 0 이 아니면 그 SKU 를 어드민에서 판매 중지로 바꾼 뒤 켠다.
- **상품 · SKU 규모와 `jit`** — 명시 통화 목록의 상품 행 질의는 그 통화 SKU 가격행 전체를 한 번 해시해 판정하므로 비용이 페이지 크기가 아니라 그 통화 SKU 수에 비례한다.
  로컬 실측(`usd-pricing-guide.md` §7 "C2 구현 범위")은 상품 2,000 · SKU 2만에서 약 30 ms 였지만, 그보다 커져 계획 비용이 `jit_above_cost`(기본 100,000)를 넘으면
  PostgreSQL JIT 컴파일이 요청마다 수백 ms 를 더했다. 켜기 전에 운영 상품 · SKU 수와 `show jit;` 를 확인하고, 상품이 2,000 을 넘으면 운영 DB 에서 같은 질의를 `EXPLAIN (ANALYZE, BUFFERS)` 로 잰다.

compose 가 env 파일과 무관하게 고정하는 값:

| 키 | 값 | 이유 |
|----|----|------|
| `SPRING_PROFILES_ACTIVE` | 서비스마다 `dev` / `prod` | §2 |
| `SNOWFLAKE_WORKER_ID` | auth 1 · product 2 · order 3 · payment 4 · delivery 5 · operations 6 · support 7 | (datacenter, worker) 쌍이 인스턴스마다 달라야 한다. env 하나로 넣으면 서비스 전부가 같은 값을 받는다. local 배정표(`bootstrap-conventions.md`)와 같은 번호이고, 서비스당 컨테이너가 하나(`container_name` 고정)라 겹치지 않는다. 인스턴스를 늘리면 다시 정한다 |

- Eureka 에 IP 로 등록하는 설정(`eureka.instance.prefer-ip-address: true`)은 env 가 아니라 **각 모듈 `application.yml`** 에 있다 (#249).
  기본은 컨테이너 호스트 이름(컨테이너 ID)으로 등록돼 게이트웨이 `lb://` · Feign 이 이름을 풀지 못할 수 있어서, dev · prod 모두 docker 네트워크 IP 로 등록한다.
  compose 밖에서 띄워도 같다. local 만 `application-local.yml` 이 `false` 로 끈다(호스트 이름 등록).

### 4-2. 보간 규칙

| 형태 | 언제 | 이유 |
|------|------|------|
| `${KEY:?deploy-guide.md 4절}` | yml 에 기본값이 없는 키(필수), 포트 · 네트워크 | 빠지면 컨테이너가 재시작 루프에 빠지기 전에 `docker compose config` 단계에서 키 이름과 함께 멈춘다 |
| `${KEY:-}` | yml 기본값이 빈 값인 키 | yml 의 `${KEY:}` 와 같은 결과다. 시크릿이어도 "비면 그 기능을 끈다" 가 yml 의 계약이라(`ADMIN_SEED_*` · `*_HASH_KEY` · `*_PREVIOUS`) 빈 값만 허용한다 |
| `${KEY:-false}` 등 | yml 기본값이 있는 키 | **yml 기본값과 같은 값**만 쓴다. 다르게 두면 정본이 둘이 된다 |
| 시크릿 | - | **빈 값이 아닌 기본값을 두지 않는다.** |

- `EUREKA_HOST` 는 yml 기본값(`localhost`)이 있지만 compose 에서는 필수로 바꿨다. 컨테이너 안의 localhost 는 자기 자신이라
  기본값으로 뜨면 등록이 실패한다. 같은 네트워크면 Eureka 컨테이너 이름을 쓴다 — `commerce-service-discovery-<env>`.
  `defaultZone` URL(`http://eureka:${EUREKA_PASSWORD}@${EUREKA_HOST}:8761/eureka/`)은 yml 이 조립한다(#248 전의 `EUREKA_DEFAULT_ZONE` 은 없어졌다).
- `EUREKA_PASSWORD` 는 service-discovery · 게이트웨이 · 서비스 전부 **같은 값**이고 환경마다 다르다. `openssl rand -hex 32` 로 만든다 —
  영문 · 숫자 · `. _ ~ -` 밖의 문자가 있거나 32자 미만이면 Eureka 가 뜨지 않는다(`security-guide.md` §12).
- `GATEWAY_CORS_ALLOWED_ORIGINS` 는 비어도 뜨지만 어떤 origin 도 허용하지 않는다(닫힌 기본값). 배포 환경은 프론트 origin 을 채운다.
- `STORE_FEATURES_*` 는 dev 프로파일 yml 이 `true` 로 덮어 dev 에서는 env 를 읽지 않는다.
- 기본 Compose는 `TOSS_SECRET_KEY` 외의 `TOSS_*` 및 `STORE_BUSINESS_*`를 전달하지 않는다. 기본 product-service Compose에서 읽는 스토리지 키는 `STORAGE_PUBLIC_BASE_URL`이다(#63, `:-` 빈 값이면 전시 미디어 쓰기만 503). 전체 스토리지 설정 주입은 위의 개발 전용 Compose 규칙을 따른다.
  §4-4의 Kafka 접속·인증 설정은 product-service · order-service · payment-service · support-service · auth-service · operations-service Compose가 넘긴다(#1160).
  order-service · payment-service 는 꺼져 있어도 `orders.outbox` · `payment.outbox` 에 쌓기만 하고 릴레이가 멈춘다 — 켜면 쌓인 것부터 나간다.
  꺼진 동안 미결제 만료 · 결제 승인마다 행이 계속 쌓여 `commerce.messaging.outbox.unpublished.count` · `…unpublished.oldest.age` 가 오른다 —
  메시징을 끈 환경은 이 두 지표를 알림에서 뺀다(켠 환경에서만 릴레이 정지 신호다).
  켜기 전에 미발행 건수(`select count(*) from orders.outbox where published_at is null`, payment 는 `payment.outbox`)를 확인하고 — 켜는 순간 그만큼이 한꺼번에 나간다 —
  토픽을 먼저 만든다(`docker/kafka/topics.txt` · `create-topics.sh`, 앱 · 브로커는 토픽을 만들지 않는다). order 는 `<ns>.order.order-expired` · `.dlt`,
  payment 는 `<ns>.payment.payment-approved` · `.dlt` 다 — `required-topics` 에 적혀 있어 없으면 켠 서비스가 뜨지 않는다.
  payment 의 운영 DDL(`payment.outbox` · `payment.shedlock`)은 메시징을 켜기 전이 아니라 **이 버전 배포 전**에 적용한다 — 꺼져 있어도 결제 승인이 outbox 에 쓴다(없으면 승인 기록이 500 `PAYMENT_013`).
  결제 게이트(`payment.enabled`)를 켠 인스턴스는 두 테이블이 없으면 기동하지 않는다(`PaymentOutboxSchemaGuard`, `payment-guide.md` §6). 게이트가 닫혀 있으면 WARN 만 남긴다.
  support 는 `<ns>.support.conversation-handoff-requested` · `.dlt` 다(#471-B). support 의 운영 DDL(`support.outbox` · `support.shedlock`)도 **이 버전 배포 전**에 적용한다 —
  꺼져 있어도 고객 상담원 연결 요청이 outbox 에 쓴다(없으면 연결 요청이 500). support 컨테이너에는 `KAFKA_BOOTSTRAP_SERVERS`(Vault) · `KAFKA_NAMESPACE` · `MESSAGING_ENABLED` 를 넘긴다.
  auth 는 `<ns>.auth.marketing-consent-changed` · `.dlt` 다(#230 C3a). auth 의 운영 DDL(`auth.outbox` · `auth.shedlock`, PR 본문)도 **이 버전 배포 전**에 적용한다 —
  꺼져 있어도 회원가입 · 소셜 가입 · 수신 동의 저장 · 내 정보의 마케팅 변경이 같은 트랜잭션에서 outbox 에 쓴다(**없으면 회원가입이 500**).
  auth 컨테이너에도 같은 네 키를 넘긴다(기본 꺼짐). 받는 쪽(operations 처리 결과 통지)은 #230 C3b 이고, 그 전까지는 켜지 않아도 된다 — 쌓인 행은 켜는 순간 한꺼번에 나간다.
  auth 의 `<ns>.auth.member-withdrawn` · `.dlt`(#884)는 `required-topics` 에 **넣지 않는다**. `core/messaging-core/README.md` 는 쓰는 토픽을 거기에 적으라고 하지만, 그러면 탈퇴를 끈 채 메시징만 쓰는 환경도 토픽이 없어 뜨지 않는다.
  그래서 메시징과 탈퇴 스위치가 둘 다 켜졌을 때만 확인하는 빈(`MemberWithdrawalTopicsConfig`)을 둔다. 꺼져 있으면 빈은 있고 아무것도 확인하지 않는다.
  **상담원 이관 알림 켜는 순서 (#471-B)** — ① support 운영 DDL(`support-messaging.sql`) · support 배포 ② 토픽 `support.conversation-handoff-requested`(+ `.dlt`)를 Infra 에 반영 —
  operations 의 `DLT_ALERT_ENABLED=true` 환경은 이 DLT 가 없으면 이 operations 버전이 뜨지 않으므로 operations 배포보다 먼저다 ③ operations 운영 DDL(`operations-cs-handoff-alert.sql`,
  dev 는 `ddl-auto=update` 가 만든다) · operations 배포 ④ support `MESSAGING_ENABLED=true`(쌓인 outbox 부터 나간다) ⑤ operations `MESSAGING_ENABLED=true` 와
  `OPERATIONS_CS_HANDOFF_ALERT_ENABLED=true` — 켜면 기동 때 토픽 · DLT 를 확인하고, 새 그룹(`<ns>.operations.conversation-handoff`)은 `latest` 라 켜기 전 이관은 알리지 않는다.
  끌 때는 ⑤ 의 operations 게이트만 끄면 된다(support outbox 는 계속 발행되고 토픽 보존 7일 동안 남는다 — 다시 켜도 latest 가 아니라 마지막 커밋 오프셋부터 읽는다).
  payment 의 `MESSAGING_ENABLED` 는 order 컨슈머(#308 PR-B2) 배포와 함께 켠다 — 그 전에는 outbox 에 쌓아 둔다(켜면 쌓인 것부터 나가고, 토픽 보존은 7일이다).
  **릴레이 운영 안전성(#476)**: `JdbcLockProvider`(`shedlock-provider-jdbc`)는 DB 시각이 아니라 앱 시각으로 `lock_until` 을 비교한다.
  모든 인스턴스를 NTP 동기화하고 시계 차 < `commerce.messaging.outbox.relay.lock-at-most-for / 2`(기본 15초 미만)를 유지한다.
  최소 락 유지 `outbox.relay.lock-at-least-for` 는 기본 500ms(양수 · 최대 락 이하)이며 시계 보정 기능은 아니다. 시계 차 · 긴 일시정지로 락이 겹칠 수 있고,
  이때 중복 발행은 조건부 표시 · 컨슈머 inbox 가 흡수한다. 다중 인스턴스 운영 시 jdbc-template provider 의 `usingDbTime()` 전환을 재검토한다(현재 JDBC provider 에는 없음).
  실패 행은 시도 수를 계속 올리고 다음 주기에 재시도한다. `available_at` 을 늦추지 않으며 ERROR 는 행당 10 · 100 · 1000회와 1분 간격이다.
  로그 억제는 인스턴스 메모리 기준이므로 재시작 · 락 소유자 변경 시 첫 경고가 다시 나올 수 있다. `publish.failed.total` 은 로그 억제와 무관하게 모든 전송 실패를 센다.
  Kafka 성공 뒤 DB 표시 실패는 WARN + `commerce.messaging.outbox.publish.mark.failed.total` 이고 다음 주기에 같은 eventId 를 다시 보낸다.
  `outbox.relay.oldest-age-warn` · `oldest-age-error` 는 기본 60s · 300s(양수 · WARN < ERROR). 릴레이 주기 시작에 기존
  `commerce.messaging.outbox.unpublished.oldest.age` 초 단위 게이지를 읽어 DB 조회 1회를 더하며 심각도별로 1분에 1회 경고한다.
  게이지/레지스트리 부재 · 조회 실패 · 메시징 꺼짐 · 락 미획득이면 임계 로그가 없으므로 별도 지표 스크랩/알림도 유지한다.
  operations/order/payment 의 oldest-age 공급자는 공통 `OutboxAgeMetrics` 로 DB RuntimeException 을 처리해 Micrometer 의 원문 throwable 로깅을 막는다.
  이때 `commerce.messaging.outbox.unpublished.oldest.age.observation.failed.total` 이 증가하고 나이는 NaN(관측 불가)이다.
  NaN 을 정상 0(적체 없음/미래 예약)으로 처리하지 말고 관측 실패 카운터도 감시한다. 카운터 기록 자체가 실패해도 공급자는 NaN 을 유지한다.
  operations-service 의 `commerce.messaging.outbox.unpublished.count` 는 미발행 행이 없으면 0, DB 조회가 실패하면 NaN(관측 불가)을 반환한다.
  실패한 읽기마다 `commerce.messaging.outbox.unpublished.count.observation.failed.total` 을 1씩 늘린다. 게이지 공급자는 잡은 예외를 Micrometer 에 넘기지 않는다.
  카운터 기록이 실패해도 게이지는 NaN 을 반환한다. 조회가 복구되면 게이지는 실제 행 수를 반환하며 실패 누계는 유지된다.
  인덱스는 PostgreSQL 17 0/1k/100k 미발행 실측 전에는 변경하지 않는다. #476의 현재 환경은 Docker 부재로 미측정이며
  `core/messaging-core/README.md`의 후속 계획대로 릴레이 · 정리 · 지표 쿼리 모두 측정한 뒤 운영 DDL 을 결정한다.
  operations-service 는 `STORAGE_*` 전부를 `:-` 빈 기본값(`STORAGE_ENABLED` 는 false)으로 넘긴다(#1160).
  해당 기능이 yml(또는 `storage.*` 같은 relaxed binding)로 키를 읽기 시작하는 PR 에서 그 모듈 compose 의 `environment` 에 같이 더한다(§8).
  `KAFKA_PORT` 는 로컬 compose(`docker-compose-local.yml`) 전용이라 배포 compose 에 넘기지 않는다.

#### 주문 서비스 필수 입력 합성 검증 (#32)

저장소 루트에서 Docker Compose v2 이상 CLI로 실행한다.

```bash
python3 -B -X utf8 scripts/test_order_deploy_compose_inputs.py -v
```

임시 디렉터리에 주문 서비스 배포 Compose를 복사하고 합성 env 파일로 `config --no-env-resolution --format json`을 실행한다. dev와 prod에서 각각 선택한 서비스에 `JWT_PUBLIC_KEY`와 `INTERNAL_JWT_SECRET`, Eureka·DB·Snowflake 입력이 전달되는지 확인한다. 이전 키는 합성 값의 전달과 누락·빈 값이 허용되는 경우를 검사한다.

각 필수 입력의 누락과 빈 값을 넣어 설정 단계의 실패와 오류에 표시된 키 이름을 확인한다. Compose는 서비스 하나를 선택해도 파일 전체를 보간하므로 dev에서 반대 환경 포트와 prod의 공용 DB 입력도 필요하다. 외부 네트워크 이름의 필수 여부는 [Compose 이름 합성 검증](#6-1-compose-이름의-합성-검증-197)에서 다룬다.

격리된 환경에서 Compose v2 이상 CLI를 찾지 못하면 시험을 건너뛴다. 배포 Compose 파일만 바뀌면 기존 Python 시험 워크플로가 실행되지 않는다. 검증 범위는 Compose 입력과 렌더링 결과다. 실제 Vault 주입, 토큰 검증, DB 연결과 애플리케이션 기동은 별도 검증 대상이다.

### 4-3. 배포 전 반드시 채울 것

| 키 | 없으면 |
|----|--------|
| `COMMERCE_DOCKER_NETWORK` · 자기 환경의 `<MODULE>_PORT_{DEV|PROD}` | compose 해석 실패로 배포 중단. 반대 환경 포트는 파이프라인이 `'0'` 자리값으로 채운다(§3) |
| `EUREKA_HOST` | compose 해석 실패 |
| `EUREKA_PASSWORD` | compose 해석 실패. 9개 모듈 같은 값, 형식이 틀리면 Eureka 가 기동하지 않는다: `security-guide.md` §12 |
| `DB_URL` · `DB_USERNAME` · `DB_PASSWORD` | compose 해석 실패. dev 와 prod 는 다른 DB 서버라 값은 환경별 secret 에서 갈라 넣는다(키 이름은 같다). 서비스 전부은 한 DB 의 서비스별 스키마(`auth` · `product` · `orders` · `payment` · `delivery` · `support`, yml `hibernate.default_schema`)를 쓰므로 URL 은 환경당 하나다. 스키마는 미리 만들어 둔다 — JPA 는 스키마를 만들지 않는다. 정본은 [`docker/postgres/init/01-create-schemas.sql`](../docker/postgres/init/01-create-schemas.sql) 이다. 환경 분리 · 계정 원칙은 [`service-inventory.md`](service-inventory.md) §4-2 |
| `REDIS_PORT` · `REDIS_PASSWORD` | compose 해석 실패. auth 와 gateway 는 같은 Redis 여야 한다. support 도 같은 Redis 를 쓰고 키 접두어(`support:`)로 가른다 |
| `REDIS_HOST` 또는 Sentinel 마스터 그룹 · 노드 | 선택한 모드의 필수 값이 없으면 앱의 기동 가드가 연결을 막는다. 전환 설정은 [bootstrap-conventions.md](bootstrap-conventions.md#redis-쓰는-서비스만) 를 따른다 |
| `SNOWFLAKE_DATACENTER_ID` | compose 해석 실패. 0~31 |
| `JWT_PUBLIC_KEY` · `JWT_PRIVATE_KEY` | compose 해석 실패. 만들기 · 교체: `security-guide.md` §6 |
| `INTERNAL_JWT_SECRET` | compose 해석 실패. 서비스 전부 같은 값: `security-guide.md` §9-6 |
| `AUTH_OTP_SECRET_KEY` | compose 해석 실패 (#238). 값이 base64 로 정확히 32바이트가 아니거나 저장소의 테스트 키면 auth 가 기동하지 않는다. auth 인스턴스 전부 같은 값이고, 잃으면 등록된 관리자 OTP 를 모두 읽지 못한다(`AUTH_039`). 만들기 · 회전: `secret-management.md` (관리자 OTP 키). 기동 실패 메시지별 조치는 `local-run-guide.md` §6 |
| `TOSS_SECRET_KEY` | compose 해석 실패 (#432). dev 는 `test_gsk_` · `test_sk_`, prod 는 `live_` 키만 기동한다 — 클라이언트 키(ck · gck)를 넣으면 기동하지 않는다: `payment-guide.md` §2 |
| `GATEWAY_CORS_ALLOWED_ORIGINS` | 뜨지만 브라우저 요청이 전부 CORS 로 막힌다 |

- **`ADMIN_SEED_*` 는 최초 시드 뒤 secret 에서 비우고 다시 배포한다**(`security-guide.md` §11-3). 관리자가 이미 있으면 시드는 아무것도 하지 않으므로,
  남겨 둘 이유 없이 비밀번호만 컨테이너 env 에 계속 노출된다.

### 4-4. Kafka (공유 클러스터, #310 · #979)

Infra 의 Kafka 는 3노드 KRaft 클러스터(apache/kafka 4.3 · RF 3 · min ISR 2)를 여러 프로젝트가 공유한다.
Jenkins 배포는 `kv/commerce-foundry/backend/<env>/env`에서 아래 접속 자료와 배포 설정을 읽어 Compose로 전달한다.
부트스트랩 주소 · 계정 · CA 값은 저장소에 기록하지 않으며 배포 설정 원문은 출력하지 않는다.

| 키 | 비밀 · 위치 | 비고 |
|----|-------------|------|
| `MESSAGING_ENABLED` | 아니오 · 배포 설정 | 기본 꺼짐. 켜면 부트스트랩 주소와 환경에 맞는 namespace가 필요하다. prod에서는 인증 설정도 필수다 |
| `KAFKA_BOOTSTRAP_SERVERS` | Vault (dev/prod) | 공유 클러스터 주소(쉼표로 브로커 여럿) — `DB_URL` 과 같이 취급한다 |
| `KAFKA_NAMESPACE` | 아니오 · 배포 설정 | `commerce-foundry.<env>`. 마지막 토막이 실행 프로파일과 다르면 뜨지 않는다(프로파일 없음 = prod) |
| `KAFKA_SECURITY_PROTOCOL` · `KAFKA_SASL_MECHANISM` | 아니오 · 배포 설정 | 인증 접속은 `SASL_SSL` · `SCRAM-SHA-512`. 로컬과 전환 전 dev는 `PLAINTEXT` · 빈 값 |
| `KAFKA_SASL_USERNAME` · `KAFKA_SASL_PASSWORD` | Vault (dev/prod) | 인증 접속 시 둘 다 필수. dev와 prod는 별도 계정을 쓴다 |
| `KAFKA_SSL_CA_BASE64` | Vault (dev/prod) | 인증 접속 시 필수. 서버 CA 인증서 PEM 묶음 전체를 표준 Base64 한 줄로 저장한다 |

**전환 순서**

1. [Infra #75](https://github.com/8llow8llowMe/infra/issues/75)에서 인증 리스너, 환경별 SCRAM 계정, 토픽·그룹 ACL과 토픽(원본·DLT)을 준비한다.
   부트스트랩 및 advertised 주소의 호스트 이름은 각 브로커 인증서 SAN과 일치해야 한다. 서버 CA 파일은 `base64 -w0 kafka-ca.pem`으로 한 줄로 인코딩한다.
   Commerce Foundry `backend/`에서 `sh docker/kafka/create-topics.sh dev`(prod는 `prod`)로 정본의 목록을 출력하고 대상 환경을 확인한다.
   Infra Kafka 호스트에서는 그 목록을 `sh apply-commerce-foundry-topics.sh kafka-1 dev /secure/dev-topics.txt`로 적용한다.
   이 명령은 브로커 컨테이너 내부에서 관리 리스너를 사용한다. prod는 환경 인자와 목록 파일을 모두 prod로 바꾼다.
2. dev에서 인증 지원 앱을 먼저 배포할 경우 기존 브로커의 PLAINTEXT 설정으로 기동한다. 실제 전환 때는 Infra의 외부 리스너 변경과
   클라이언트 설정 배포를 같은 창에 진행한다. `KAFKA_SECURITY_PROTOCOL=SASL_SSL` · `KAFKA_SASL_MECHANISM=SCRAM-SHA-512`와
   주소·계정·CA를 dev Vault 및 배포 설정에 함께 반영한다.
3. dev에서 Admin 토픽 조회와 허용 범위의 발행·소비를 확인한다. 환경 접두사가 다른 토픽·그룹 접근, 틀린 계정·CA·호스트명은 실패해야 한다.
   발행 대기(outbox)와 컨슈머 지연이 회복되는지 확인한 뒤 prod의 별도 자격 증명과 ACL로 같은 절차를 수행한다. prod는 인증 리스너가 준비된 뒤 메시징을 켠다.
4. dev에서 이전 리스너로 롤백할 경우 브로커와 앱을 함께 되돌린다. 기존 주소와 `PLAINTEXT`를 사용하고 SASL·CA 키를 비운다.
   prod에서 인증 연결을 복구하는 동안에는 해당 흐름의 업무 게이트를 닫고 메시징을 끈다. 릴레이·소비가 멈추고 신규 outbox 이벤트는 저장된다.

Admin · Producer · Consumer는 제공된 CA 묶음으로 브로커를 신뢰하고 HTTPS 호스트명 검증을 수행한다.
메시징을 켠 상태에서 인증 설정이 비거나 일부만 주입되면 기동 가드가 입력값을 숨긴 채 잘못된 키 이름을 알린다.

| 항목 | 정한 것 | 결정 대기 |
|------|---------|-----------|
| 이름 | **namespace `commerce-foundry.<env>`**(local · dev · prod). 토픽 `<ns>.<생산 서비스>.<aggregate>-<event>`(예: `commerce-foundry.dev.order.order-expired`), DLT `<토픽>.dlt`, 컨슈머 그룹 `<ns>.<소비 서비스>.<목적>`(예: `commerce-foundry.dev.product.order-stock-release`). 다른 고객사가 같은 클러스터를 쓰면 namespace 만 바꾼다 — 코드에 스토어 이름을 넣지 않는다 | prefix 를 `commerce-foundry` 로 둘지 `cf` 로 줄일지(#304 Q7 — 권장 `commerce-foundry`) |
| 토픽 생성 | **앱은 만들지 않는다**(브로커 자동 생성 끔 · `spring.kafka.admin.auto-create=false` · `NewTopic` 빈 금지 — #306). 목록의 정본은 `backend/docker/kafka/topics.txt`(`<생산 서비스>.<aggregate>-<event> <보존 ms>`). 생산 서비스는 `create-topics.sh` 가 허용 목록(auth · product · order · payment · delivery · operations · support)으로 검사한다 — 새 서비스가 이벤트를 내면 그 PR 이 목록을 넓힌다(support 는 #471-B). 로컬은 `create-topics.sh` 가 만들고, dev · prod 는 `create-topics.sh dev` · `prod` 가 출력한 목록을 Infra 레포의 선언 스크립트가 `--if-not-exists` 로 만든다. 파티션 local 3 · dev 3 · prod 6, 복제 local 1 · dev · prod 3, DLT 는 같이 만든다 | prod 파티션 6 · 보존 168h 확정, dev · prod 가 한 클러스터를 namespace 로만 나눠 써도 되는지(#304 Q6) |
| 토픽 추가 절차 | **이벤트를 정의하는 PR(#307 · #308 · #309 …)이 `topics.txt` 에 그 토픽을 더하고**, PR 본문에 `create-topics.sh dev` · `prod` 출력을 붙여 Infra 반영을 요청한다. 앱은 기동 때 토픽이 있는지 보고 없으면 뜨지 않는다(#306) — Infra 반영이 배포보다 먼저다 | — |
| 결제 → 주문 반영 켜는 순서 (#308) | 거꾸로 켜면 기동이 실패하거나(토픽 · 테이블 부재) 이벤트가 쌓인다. ① 운영 DDL — 각 PR 본문의 테이블(order 의 `order_payment` · `processed_event` · 확정 증거 테이블, payment 의 `outbox` · `processed_event`) ② 토픽 — `payment.payment-approved` · `order.order-paid` · `order.order-payment-rejected`(+ `.dlt`)를 Infra 에 반영 ③ `MESSAGING_ENABLED=true`(order · payment) — **④ · ⑤ 소비 게이트를 켜기 전에 #582(결제 반영 재고 복원 · 거절 회신 스윕)를 배포하고 스윕 `ORDER_PAYMENT_RESTORATION_SWEEP_ENABLED=true` 를 켠다 — 순서는 아래 "결제 반영 복원 작업원장 배포 (#582 A)" 의 켜는 순서 체크리스트.** **회신 재대조 `PAYMENT_ORDER_RESULT_RECONCILIATION_ENABLED`(#591)와 거절된 결제의 자동 전액 취소 `PAYMENT_AUTO_CANCEL_ENABLED`(#579)도 아래 각 절의 DDL · 확인을 끝내고 ⑥ 전에 켠다** — 자동 취소가 꺼져 있으면 order 가 거절한 결제에 환불이 만들어지지 않고, 재대조가 꺼져 있으면 유실된 회신을 되찾지 못한다. 스윕 없이 켜면 DLT · 복원 대기 행이 사람 손으로만 풀리고, 결제 전 취소 거절이 product 장애에 묶인다(`order-flow-guide.md` §3-6) ④ order 컨슈머 `ORDER_PAYMENT_APPROVAL_CONSUMER_ENABLED=true` — 기동 때 위 토픽을 확인한다 ⑤ payment 회신 컨슈머 `PAYMENT_ORDER_RESULT_CONSUMER_ENABLED=true`(#308 PR-C3c 구현 · 기본 OFF — 메시징과 이 게이트가 모두 켜져야 리스너와 두 회신 토픽 · DLT 확인이 등록된다) ⑤-1 payment 주문 만료 컨슈머 `PAYMENT_ORDER_EXPIRY_CONSUMER_ENABLED=true`(#892, 기본 OFF · 새 DDL 없음 — 토픽 `order.order-expired` · `.dlt` 가 있어야 기동한다. 꺼져 있으면 결제 기한으로 만료된 주문의 결제가 `READY`(결제 대기)로 남는다, `payment-guide.md` §5-1) ⑥ 운영 결제 게이트 `payment.enabled`(#15 복구 경로까지 갖춘 뒤, `payment-guide.md` §3-4) ⑦ 결제 후 취소 재시도 `order.cancellation.retry.enabled=true`(환경 변수 `ORDER_CANCELLATION_RETRY_ENABLED`, #16 PR-2 — ⑥ 과 같은 배포 또는 그 전에 켠다. 꺼져 있으면 결제 후 고객 취소가 503 `ORDER_035` 로 닫힌다, `order-flow-guide.md` §1-1 · §5) ⑧ **결제 후 취소 종결 실패 수습 경로 확인 — #17 어드민 처리 또는 #477 알림 연결 전에는 운영 결제를 열지 않는다.** 그 전까지 운영자는 어드민 클레임 목록(`GET /api/v1/admin/claims?type=CANCELLATION&status=`)에서 `REFUND_FAILED` · `RESTORATION_FAILED` 를 매일 확인하고, 실패 코드(`failure_code` — 지금 어드민 응답에는 없어 error 로그 `cancellation claim failed` 또는 DB 로 본다)가 `*_UNCONFIRMED` 면 PG 거래 · 재고의 실제 상태를 먼저 확인한다. **#17 A3 의 수동 환불 확정(`POST /api/v1/admin/claims/{claimId}/refund-confirmation`)은 #693 배포로 이 조건이 풀린다** — 확정 전에 payment 에 외부 확인 환불을 먼저 기록하고 기록됐을 때만 order 를 커밋한다(`payment-guide.md` §8). 배포 순서는 **payment 먼저**(#719 외부 확인 환불 상태 DDL → #721 기록 명령, 모든 인스턴스 새 버전 — 아래 "외부 확인 환불 상태 배포 (#693)"), 그 뒤 order(#693 PR-2)다. order 가 먼저 올라가도 확정이 503 `ORDER_063` 로 막힐 뿐(확정하지 않는 닫힌 쪽) 장부가 갈라지지는 않는다. **대조할 수 없는 결제(가상계좌 · USD · 결제키 없음)의 출구는 대표의 수동 확정뿐이다** — payment 가 PG 잔액으로 확인하지 못해(`PG_CHECK_UNSUPPORTED`) 수동 환불 확정은 409 `ORDER_062`, 일반 취소 거절은 409 `ORDER_078`(수동 확정 플래그 켜짐) · `ORDER_053`(꺼짐)이다. 환불이 없었으면 대표가 '환불 없음' 수동 확정(#795, 아래 "'환불 없음' 수동 확정 켜기 (#795 PR-B)")으로 거절해 닫고, 결제사 밖(계좌 송금 등)에서 환불했으면 환불일 · 이체 확인번호로 확정한다(#879, 아래 "대조 불가 결제의 환불 확정 켜기 (#879)"). **결제사 화면에서 환불한 대조 불가 결제는 여전히 출구가 없다** — 두 확정을 켜고 이 한계를 받아들이기 전에는 그 결제수단 · 통화를 운영에서 열지 않는다. 끌 때는 거꾸로 — 결제 게이트부터 닫는다 | — |
| 회원 탈퇴 → 장바구니 정리 켜는 순서 (#1926) | ① 토픽 `auth.member-withdrawn` 과 `.dlt` 를 Infra 에 반영하고 order 의 읽기 · 그룹(`<ns>.order.member-withdrawn`) · DLT 쓰기 권한을 준다 ② auth · order 의 `MESSAGING_ENABLED=true`(auth 가 꺼져 있으면 이벤트가 `auth.outbox` 에만 쌓인다) ③ `ORDER_MEMBER_WITHDRAWAL_CONSUMER_ENABLED=true` ④ 그 뒤에 auth 의 탈퇴 기능(#884)을 연다. 토픽이 없으면 ③ 에서 order 가 뜨지 않는다. ④ 를 먼저 해도 토픽 보존 기간(7일) 안에 ③ 을 하면 처음부터 읽어 지우지만, 넘긴 이벤트의 장바구니는 남는다. 새 운영 DDL 은 없고 `orders.processed_event`(#308 DDL)를 함께 쓴다 — 없으면 ③ 전에 적용한다. 재시도를 다 쓴 이벤트는 `.dlt` 로 가고 그 회원의 장바구니가 남는다. 운영자 알림은 operations 의 `DLT_ALERT_MEMBER_WITHDRAWN_ENABLED` 를 켜야 온다(#1931, [anomaly-notifications.md](anomaly-notifications.md) "배포·ACL·활성화" 5, ④ 전에 켠다). 처리는 같은 문서 "운영자 대응 절차" 4 를 따른다 | — |
| 접속 주소 | `KAFKA_BOOTSTRAP_SERVERS`에 Infra 외부 리스너 주소를 Vault로 주입한다 | — |
| 보안 | 로컬·전환 중 dev는 `PLAINTEXT`를 지원한다. 공유 클러스터 인증은 `SASL_SSL` · `SCRAM-SHA-512` · 서버 CA와 환경별 ACL을 사용한다 | — |

### 중앙 Grafana 메트릭

실행 모듈 9개는 기존 헬스 엔드포인트와 네트워크 구성을 유지합니다. 중앙 Grafana용 메트릭은 Micrometer가 30초마다 사설 HTTPS OTLP 수집기로 보냅니다. 수집기에서 HTTP 요청·5xx·지연과 JVM 메트릭을 저장할 때 애플리케이션 이름과 배포 프로파일을 구분해 기록합니다. HTTP 지연 버킷은 100ms, 250ms, 500ms, 1s, 2s, 5s입니다.

| 환경변수 | 사용 방법 |
| --- | --- |
| `COMMERCE_METRICS_ENABLED` | 기본 `false`. 수집기 TLS와 토큰을 확인한 환경에서만 `true` |
| `COMMERCE_METRICS_URL` | 신뢰 가능한 사설 HTTPS 주소와 `/v1/metrics` 경로 |
| `COMMERCE_METRICS_TOKEN` | 해당 환경의 수집기 전용 Bearer 토큰 |

값은 기존 백엔드 환경별 Vault KV에서 주입합니다. 메트릭 토큰을 앱 API나 다른 환경에 재사용하지 않습니다. TLS 인증서는 실행 이미지의 신뢰 저장소에서 검증되어야 합니다. 먼저 Gateway 한 개에서 수신과 헬스를 확인하고 다른 백엔드 서비스를 배포합니다. 중단 시 `COMMERCE_METRICS_ENABLED=false`로 되돌리고 해당 앱을 다시 배포합니다. 초기 적용 대상은 dev입니다. 중앙 설정은 [Infra #88](https://github.com/8llow8llowMe/infra/issues/88)에서 관리합니다.

## 5. 헬스 체크 · 기동 순서

개발 배포에서는 컨테이너가 안정화된 뒤 Eureka의 등록 상태를 확인합니다. 개별 서비스 배포는 Eureka 컨테이너에서 조회해
새 컨테이너의 배포 네트워크 IP가 해당 서비스명으로 UP 등록됐는지 확인합니다. Gateway 배포는 Gateway 컨테이너에서
조회해 auth·product·order·payment·delivery·operations·support 각각에 UP 인스턴스가 있는지 확인합니다.
등록 전파를 기다리는 재시도에는 상한이 있고, 인증 오류는 즉시 실패합니다. 배포 로그에는 대상 서비스와 실패 상태만 기록합니다.

**헬스 체크** — compose `healthcheck` 가 컨테이너 안에서 `curl -fsS http://localhost:<컨테이너 포트>/actuator/health` 를 부른다.

- 9개 모듈 모두 actuator 가 있고(`backend/build.gradle` 이 실행 모듈마다 넣는다) `management.endpoints.web.exposure.include: health` 다.
- 익명으로 열려 있다 — 서비스 전부은 security-core(`ResourceServerSecurityConfigurer`)가 `health` 만 `permitAll`, 게이트웨이는 `/api/v1/admin/**` 밖을 `permitAll`,
  Eureka 는 `health` 만 익명이고 나머지는 HTTP Basic 이다(#248). 응답은 상태만 낸다(`{"status":"UP"}`), DOWN 이면 503 이라 `curl -f` 가 실패한다.
- 서비스 헬스에는 DB 가 들어 있다(DB 가 내려가면 unhealthy). Redis 는 auth · 게이트웨이 · support 모두 헬스에서 뺐다(`management.health.redis.enabled: false`) — Redis 장애로 컨테이너를 빼지 않는다.
- `curl` 은 베이스 이미지(§7)에 들어 있다. 간격 15초 · 제한 5초 · 4회, 기동 유예 120초.

**기동 순서** — dev는 Eureka → 하류 서비스 7개 → Gateway 순서로 배포한다.
아래는 prod 기동 순서다. dev에서 하류 서비스를 처음 올릴 때도 아래의 하류 서비스 순서를 따르고 operations-service를 Gateway 전에 올린다.

```text
1. service-discovery    등록 대상
2. api-gateway          라우팅 (lb://<service-id>)
3. auth-service         토큰 발급
4. product-service · delivery-service   order 가 부르는 대상(Feign)
5. order-service · payment-service
6. support-service      다른 서비스가 부르지 않는다 — 게이트웨이 뒤면 순서는 자유다(#470)
```

- compose 파일이 모듈마다 따로라 `depends_on` 으로 묶을 수 없다. **배포마다 `up -d --wait` 로 그 컨테이너가 healthy 가 될 때까지 기다리고 다음 모듈로 간다.**
  `--wait` 는 healthcheck 가 healthy 가 아니면 0 이 아닌 값으로 끝나므로 파이프라인이 거기서 멈춘다. 제한 시간은 `--wait-timeout 300` 처럼 준다.
- **Eureka 가 떠 있지 않으면 게이트웨이 · 서비스가 뜨지 않는다** — 기동 때 등록이 실패하면 멈춘다(`should-enforce-registration-at-init`, #248).
  비밀번호가 틀려도 같다. `restart: unless-stopped` 가 다시 띄우므로 Eureka 가 올라오면 이어서 뜨지만, 그 사이 `--wait` 는 실패할 수 있다.
  등록 전 게이트웨이는 그 서비스로 가는 요청에 503(`GATEWAY_002`)을 낸다. Eureka 등록 · 게이트웨이 레지스트리 갱신에 30초쯤 걸린다.
- 이미 떠 있는 게이트웨이 · 서비스는 Eureka 를 다시 띄워도 멈추지 않는다 — 등록 강제는 기동 때만이고, 이후에는 다시 시도해 재등록한다.
- 처음 띄울 때와 Eureka 를 다시 띄운 뒤에만 순서가 의미 있다. 서비스 하나만 다시 배포할 때는 그 모듈만 올린다.
- 다시 배포한 직후 게이트웨이가 Eureka 의 옛 인스턴스(옛 IP)를 잠시 볼 수 있다(lease 만료 기본 90초). 그동안 그 서비스로 가는 요청 일부가 실패할 수 있다.

### 개발 Gateway 배포 확인 기록 (#1243)

Jenkins는 위 Eureka 등록을 자동으로 확인합니다. 개발 배포 준비 판정에는 같은 배포의 등록 결과와 `operations-service` 대표 조회 결과가 모두 필요합니다.

1. 개발 `commerce-foundry-api-gateway` 실행에서 `dev 환경 배포` 단계가 수행됐는지 확인하고 환경, UTC 시각, 실행 링크, 배포 SHA를 기록합니다.
   `auth-service`, `product-service`, `order-service`, `payment-service`, `delivery-service`, `operations-service`, `support-service`가 각각 `UP`인지 확인합니다.
2. 같은 개발 환경의 Gateway에 승인된 개발 어드민 인증으로 `GET /api/v1/admin/notifications/unread-count`를 실행합니다.
   HTTP 200이며 유효한 성공 봉투의 `dataBody.count`가 0 이상의 64비트 부호 있는 정수일 때 통과입니다.
   인증 실패 401, 권한 실패 403, HTTP 503, 잘못된 200 봉투는 실패로 기록합니다. `GATEWAY_002`이면 Eureka 결과와 함께 원인을 판단합니다.
   `GET /api/v1/admin/store/profile`에서 쇼핑몰 설정이 없어 `STORE_PROFILE_001`(404)이 돌아오면 해당 경로의 라우팅 근거로만 기록합니다.
3. 결과를 통과·실패·차단으로 남깁니다. 실패 시 서비스명, HTTP 상태, 확인된 고정 오류 코드 또는 원인을 기록합니다.
   개발 Gateway 접근 또는 승인된 인증이 없으면 차단으로 남깁니다. 인증 헤더, 토큰, 응답 본문, 고객 데이터는 기록에서 제외합니다.
   개발 환경 검증은 [#1564](https://github.com/8llow8llowMe/commerce-foundry/issues/1564), Jenkins 성공 조건과 대표 조회의 연동은 [#1243](https://github.com/8llow8llowMe/commerce-foundry/issues/1243)에서 추적합니다.

`DEV_GATEWAY_URL`에 승인된 개발 Gateway의 HTTPS 주소를 설정합니다.
`DEV_ADMIN_HEADER_FILE`은 개발 어드민의 `Authorization` 헤더 한 줄을 담은 접근 제한 파일(권한 `0600`)입니다.
다음 Bash 예시는 `curl`과 Python 3으로 조회하고 고정 판정과 HTTP 상태만 출력합니다.

```bash
(
  set +x
  python3 - "${DEV_GATEWAY_URL}" "${DEV_ADMIN_HEADER_FILE}" <<'PYTHON'
import json
import subprocess
import sys

endpoint = sys.argv[1].rstrip("/") + "/api/v1/admin/notifications/unread-count"
try:
    with open(sys.argv[2], "rb") as header_file:
        response = subprocess.run(
            ["curl", "-q", "--silent", "--proto", "=https", "--max-time", "10", "--max-filesize", "65536",
             "--header", "@-", "--write-out", r"\n%{http_code}", endpoint],
            stdin=header_file, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, check=True,
        )
except (OSError, subprocess.CalledProcessError):
    print("operations-service TRANSPORT_FAILED")
    sys.exit(1)


def unique_fields(pairs):
    fields = dict(pairs)
    if len(fields) != len(pairs):
        raise ValueError("Duplicate JSON key")
    return fields

def reject_constant(_):
    raise ValueError("Nonstandard JSON constant")

body, _, status = response.stdout.rpartition(b"\n")
status = status.decode("ascii")
diagnostic = {"401": "AUTHENTICATION_FAILED", "403": "AUTHORIZATION_FAILED"}.get(status, "UNEXPECTED_RESPONSE")
if status in ("200", "503"):
    try:
        envelope = json.loads(body.decode("utf-8"), object_pairs_hook=unique_fields, parse_constant=reject_constant)
    except (ValueError, RecursionError):
        envelope = {}
    header = envelope.get("dataHeader") if isinstance(envelope, dict) else None
    if status == "200":
        data = envelope.get("dataBody") if isinstance(envelope, dict) else None
        count = data.get("count") if isinstance(data, dict) else None
        diagnostic = "INVALID_SUCCESS_ENVELOPE"
        if (isinstance(header, dict) and header.get("success") is True
            and all(key in header and header[key] is None for key in ("resultCode", "resultMessage", "fieldErrors"))
            and type(count) is int and 0 <= count <= 2**63 - 1):
            diagnostic = "ROUTE_REACHED"
    elif isinstance(header, dict) and header.get("success") is False and header.get("resultCode") == "GATEWAY_002":
        print("operations-service ROUTING_FAILED HTTP_503 GATEWAY_002")
        sys.exit(1)
print(f"operations-service {diagnostic} HTTP_{status}")
sys.exit(0 if diagnostic == "ROUTE_REACHED" else 1)
PYTHON
)
```

## 6. 네트워크 · 외부 노출

**네트워크 (필수)**

- 백엔드 docker 네트워크는 **환경마다 따로 둔다** — dev · prod 가 한 네트워크를 공유하지 않는다.
- 그 네트워크는 같은 환경의 이 프로젝트 컨테이너로 제한한다. 백엔드 외에 같은 환경의 storefront·admin BFF가 게이트웨이에 접근하기 위해 연결된다. [프론트 네트워크 계약](../../frontend/docs/deploy.md#3-포트--네트워크--메모리)
- 이유: 가짜 인스턴스가 Eureka 에 등록되면 게이트웨이가 요청(토큰 포함)을 그쪽으로 보낸다. 레지스트리는 HTTP Basic 으로 닫혀 있지만(#248, `security-guide.md` §12)
  평문 HTTP · 공유 비밀번호라, 같은 네트워크에 낯선 컨테이너를 두지 않는 것이 1차 방어다.
- 백엔드 컨테이너는 외부 docker 네트워크 하나(`COMMERCE_DOCKER_NETWORK`, `external: true`)에 붙는다. 이름은 Infra 에서 정한다(#197).
  compose 는 네트워크를 만들지 않는다 — 배포 agent 가 없으면 만든다: `docker network inspect "$NET" >/dev/null 2>&1 || docker network create "$NET"`.
- 같은 네트워크 안에서는 컨테이너 이름으로 닿는다(Eureka 주소 · DB · Redis 가 같은 네트워크의 컨테이너면 그 이름).
  다른 호스트의 DB · Redis 는 Vault 에 넣은 주소로 닿는다 — 그 값을 저장소에 쓰지 않는다.

**외부 노출**

- **호스트 방화벽(ufw · firewalld)으로는 Docker 가 게시한 포트를 막을 수 없다.** 게시 포트는 iptables `DOCKER` 체인으로 들어와 호스트 방화벽 규칙을 거치지 않는다.
  다음 중 하나로 막는다 — 클라우드 보안그룹 · 네트워크 ACL, iptables `DOCKER-USER` 체인, 바인드 주소 env(`API_GATEWAY_BIND_*`, Eureka · 서비스는 루프백 고정).
- **dev 게이트웨이는 IP 제한 뒤에 둔다.** dev 프로파일은 dev 라우트(`/health/**` · `/docs/**`)와 Swagger UI 가 인증 없이 열려 있다.
  dev 게이트웨이 앞단의 IP 제한은 #197 의 완료 기준이다.
- **CDN · 리버스 프록시 캐시 키 (#20 C1 · C2a)** — 지금은 서버 캐시도 CDN 도 없다. 상세 · 목록 컨트롤러는 `Cache-Control` 을 싣지 않는다(Security 기본 헤더는 별개 —
  서비스 응답에는 `Cache-Control: no-cache, no-store, max-age=0, must-revalidate` · `Pragma: no-cache` 가 붙는다, `ProductWebControllerTest` 고정).
  고객 상품 API 앞에 캐시를 붙이면(그 헤더를 무시하거나 덮는 설정 포함) **쿼리 문자열 전체를 캐시 키에 넣고** `Vary: Accept-Language` 를 따른다.
  상품 상세 · 목록은 `?currency=` 로 가격 통화가 갈리고(전시 · 룩은 C2b 에서 같은 쿼리를 받는다) 응답에 통화 쿼리용 `Vary` 는 없다 — 쿼리를 키에서 빼면 USD 가격이 통화 미지정 요청에 섞인다.
  `currency` 생략과 `currency=KRW` 는 다른 키로 둔다(상세는 값이 같아도 `soldInCurrency` 유무가 다르고, 목록은 담는 상품과 금액 통화도 다르다 —
  명시 통화 목록은 그 통화로 파는 상품만 그 통화 금액으로 담고, 생략한 목록은 모든 보이는 상품을 각 상품의 기준통화 금액으로 담는다).

### 6-1. Compose 이름의 합성 검증 (#197)

`python -B -X utf8 -m unittest discover -s scripts -p 'test_deploy_compose_scope.py'`를 저장소 루트에서 실행한다. Docker Compose v2 이상 CLI로 백엔드 9개와 프론트 2개의 기본 배포 파일을 임시 디렉터리에 복사해 `config --no-env-resolution --format json`으로 렌더링한다. 각 환경에는 합성 env 파일을 주고 그 환경의 서비스 하나를 선택한다. 격리된 Docker 설정에서 v2 CLI를 찾지 못하면 시험을 건너뛴다. 로컬 인프라 Compose와 상품 개발 스토리지 오버레이는 검증 범위에서 제외한다.

- 프로젝트 이름은 배포 호출의 `-p commerce-<모듈 또는 앱>-<환경>`에서 주어진다. 별도 프로젝트 이름 설정 없이 `-p`를 생략하면 동일 파일의 dev/prod가 디렉터리 이름을 공유한다.
- `COMMERCE_DOCKER_NETWORK`는 기본값이 없는 필수 외부 네트워크 이름이다. 미설정과 빈 값은 렌더링 오류다. 두 환경에 같은 값을 주면 프로젝트를 구분해도 같은 외부 네트워크가 렌더링되므로 환경별 최종 이름을 대조한다. 같은 환경의 백엔드와 BFF에는 공통 값을 사용한다.
- 렌더링은 Compose의 프로젝트·네트워크 선언을 확인한다. 실제 환경별 값, 외부 네트워크 존재와 연결 컨테이너, 배포 호스트의 충돌 검사 및 앞단 접근 제어는 미검증이다. 운영 설정은 Infra에서 대조한다.

## 7. 베이스 이미지

`eclipse-temurin:21.0.12.1_1-jre-noble` (Eclipse Temurin 21 JRE, Ubuntu 24.04).

- **멀티 아키텍처** — dev · prod 호스트 아키텍처가 다를 수 있다(arm64 · amd64 모두 지원). 같은 태그가 arm64 · amd64(+ ppc64le · s390x · riscv64)를 내므로
  Dockerfile 하나로 두 환경을 덮고, 이미지는 배포 호스트에서 빌드하므로 docker 가 그 호스트 아키텍처의 베이스를 받는다. jar 는 아키텍처와 무관하다.
  베이스를 바꿀 때는 arm64 · amd64 둘 다 있는 태그인지 먼저 확인한다.
- **CI 와 같은 JVM** — GitHub Actions 가 `setup-java` temurin 21 로 테스트한다. 테스트한 HotSpot 과 같은 배포판으로 운영한다.
- **curl 포함** — compose healthcheck 가 쓴다. 다른 베이스(distroless · alpine 계열)로 바꾸면 healthcheck 수단부터 다시 정한다.
- **정확한 태그로 고정한다** — `latest` · `21-jre` 를 쓰지 않는다. 같은 태그도 OS 패치로 다시 빌드될 수 있다(재현성보다 보안 패치를 택했다).
  올릴 때는 9개 Dockerfile 을 같이 올린다.
- 컨테이너는 root 가 아닌 `app` 사용자로 돈다. `exec java` 로 java 가 PID 1 이 돼 `docker stop` 의 SIGTERM 으로 graceful shutdown 하고,
  compose `stop_grace_period: 40s` 가 그동안 SIGKILL 을 미룬다.
- JVM 시간대는 `TIME_ZONE`(기본 UTC)이다. 업무 시각은 `Clock.systemUTC()` · `Instant` 라 로그 시각만 바뀐다.

## 8. 키를 추가 · 변경할 때

`secret-management.md` §4 의 순서에 **compose 를 더한다.**

1. `backend/.env.example` 에 이름 추가
2. 쓰는 모듈의 `application*.yml` 에 플레이스홀더
3. **그 모듈의 `docker-compose-<module>.yml` anchor(`x-<module>-environment`)에 키 추가** — §4-2 보간 규칙으로
4. 이 문서 §4-1 표 갱신
5. PR 본문에 `Vault 등록 필요: KEY (dev/prod)`

compose 에 빠뜨리면 컨테이너에는 그 키가 없다 — 필수 키면 기동 실패, 기본값이 있는 키면 **조용히 기본값으로 뜬다.**

## 9. 로컬에서 확인

Docker Compose v2 가 있어야 한다. 미들웨어는 `docker-compose-local.yml`(§`local-run-guide.md` 3)로 띄우고, 그 기본 네트워크에 백엔드 컨테이너를 붙인다.

```bash
cd backend
docker compose -f docker-compose-local.yml up -d --wait          # 네트워크 commerce-foundry-local_default 가 생긴다
./gradlew :cloud:service-discovery:bootJar                        # 모듈마다
cp cloud/service-discovery/build/libs/service-discovery-*.jar cloud/service-discovery/app.jar
```

배포용 env 파일을 **저장소 밖에 빈 파일로 새로 만들고** 필요한 키만 쓴다. `.env.example` · `backend/.env` 를 복사하지 않는다 —
거기 든 `localhost` 값(`EUREKA_HOST` · `DB_URL` · `REDIS_HOST`)은 컨테이너 안에서 자기 자신을 가리켜, Eureka 등록이 실패하고
게이트웨이가 503 을 낸다. 복사해서 쓰겠다면 이 세 키는 반드시 아래 값으로 덮는다. 값은 §1 의 `.env.runtime` 규칙대로 작은따옴표로 감싼다.

```text
COMMERCE_DOCKER_NETWORK='commerce-foundry-local_default'
EUREKA_HOST='commerce-service-discovery-dev'
EUREKA_PASSWORD — backend/.env 의 로컬 값(openssl rand -hex 32)
DB_URL='jdbc:postgresql://postgres:5432/commerce_foundry'
DB_USERNAME · DB_PASSWORD · REDIS_PASSWORD — backend/.env 의 로컬 테스트 값
REDIS_HOST='redis'
REDIS_PORT='6379'
SNOWFLAKE_DATACENTER_ID='1'
JWT_PUBLIC_KEY · JWT_PRIVATE_KEY · INTERNAL_JWT_SECRET — 로컬에서 만든 테스트 값(local-run-guide.md §2)
<MODULE>_PORT_DEV / _PROD 9쌍 — 로컬에서 비어 있는 아무 포트
```

```bash
docker compose -p commerce-service-discovery-dev --env-file <env 파일> \
  -f cloud/service-discovery/docker-compose-service-discovery.yml up -d --build --wait service-discovery-dev
# api-gateway → auth → product · delivery → order · payment → support 순서로 같은 명령
docker ps --format '{{.Names}} {{.Status}}'                       # (healthy) 확인
```

- `app.jar` 는 `.gitignore` 대상이다(`backend/**/app.jar`). 확인이 끝나면 지운다.
- 정리: `docker compose -p commerce-<module>-dev -f <compose> down` (모듈마다).

### payment inbox 기반 배포 (#308 C3a-1)

이 단계는 회신 도메인과 inbox 저장소만 추가한다. 생산 리스너·소비/결제 게이트·환경변수는 추가하거나 활성화하지 않는다.
**messaging/relay/cleanup OFF 여부와 무관하게 앱 배포 전** `service/payment-service/src/test/resources/ddl/payment-processed-event.sql`을 적용한다.
구 DB 기준은 동결된 `payment-schema-pre-c3a-66b5af4f.sql`이며, 운영 스크립트는 신규 inbox와 PK/unique/정리 인덱스 및 기존 payment 두 컬럼 comment만 변경한다.

1. 대상 DB·`payment` 스키마와 `payment.processed_event`·`payment.idx_processed_event_processed_at`의 존재 여부를 카탈로그에서 확인한다.
   예상치 못한 선행 객체가 있으면 적용 상태를 점검한다. `IF NOT EXISTS`로 덮거나 이미 커밋한 스크립트를 무조건 재실행하지 않는다.
2. UTF-8 스크립트를 `psql -v ON_ERROR_STOP=1 -f <파일>`로 실행한다. 단일 BEGIN/COMMIT이며 중간 실패는 rollback 후 기존 행·제약·인덱스·신규 객체 유무를 확인하고 재시도한다.
3. 새 매핑으로 validate하고 기존 payment 값·version·원승인 금액/통화/시각·실패/중단 사유 보존과 inbox 컬럼/unique/인덱스/comment를 확인한다.
   `ddl-auto=validate`는 inbox 누락 시 기동 실패한다. 운영 `none`은 누락 상태에서 기동할 수 있어도 DDL 선행의 예외가 아니다.

모두 ON이면 기존 core가 outbox 후 inbox를 정리한다. listener OFF와 cleanup OFF를 혼동하지 않는다. 앱 rollback 시 추가 inbox 테이블/행을 자동 DROP하지 않는다.
이전 앱은 추가 테이블을 무시할 수 있다. 후속 소비 단계의 rollback은 별도 OFF/drain 계획으로 정한다.

### payment 주문 회신 재대조 배포 (#591)

`payment.order-result.reconciliation.enabled`는 기본 OFF다. 운영 결제·회신 소비 게이트도 닫은 상태에서 `service/payment-service/src/test/resources/ddl/payment-order-reconciliation.sql`을 적용한다. 먼저 `payment.order_reconciliation_cursor`와 `idx_payment_status_order_synced_order_sync_failure_code_id`의 기존 존재 여부를 카탈로그로 확인한다. 스크립트는 UTF-8, 단일 BEGIN/COMMIT이며 기존 `payment.payment` 행·컬럼·제약을 보존하고 후보 인덱스·cursor 테이블·두 lane seed를 추가한다. 기존 payment 테이블의 인덱스 생성은 쓰기를 막을 수 있어 진행 중인 승인·취소·복구·웹훅 쓰기를 drain한 작업 창을 잡는다.

중간 실패는 전체 rollback 후 새 객체·기존 행·인덱스를 확인하고 재적용한다. 성공 스크립트를 무조건 다시 실행하거나 진행 cursor를 초기화하지 않는다. 새 매핑을 validate하고 `payment.processed_event`·`payment.shedlock` 및 두 cursor seed를 확인한 다음 별도 배포에서 재대조를 활성화한다. #591을 닫고 #579의 실제 취소 멱등 경로와 #582의 주문 복원 경로를 확인하기 전에는 `ORDER_PAYMENT_APPROVAL_CONSUMER_ENABLED`·운영 `payment.enabled`를 켜지 않는다. 재대조 OFF로 rollback할 때 새 테이블·인덱스·cursor 진행값은 보존한다(`payment-guide.md` §6-3).

### 주문 결제 복원 의도 fence 배포 (#14 C2a)

소비 게이트 OFF → 기존 consumer의 진행 중 처리 drain → 모든 order 인스턴스에 C2a 적용 순서다. 구 consumer와 혼합 소비하지 않는다.
기존 만료 outbox 릴레이는 유지한다. C2a는 엔티티/DDL/새 환경변수 변경이 없으며 소비/운영 결제 게이트를 여는 승인이 아니다.
기존 C1 복원은 product 호출 전에 order 의도를 남기는 경로만 보호한다. order 기록 없는 외부 수동 복원은 기존 confirm 200으로 구별할 수 없다.
배포 전 복원 대기/DLT와 같은 선점의 PAID·복원 의도 상충을 확인하고 상충 행은 자동 보정하지 않는다(`order-flow-guide.md` §3-6).
028은 미종결 · 운영 확인이다. 소비 OFF/영향 주문 차단 후 claim/SKU별 원장과 잔량을 대조하고 승인된 보정 절차를 협의한다.
실제 복원 증거 없이 restored_at을 채우거나 028을 무한 재생하지 않는다. C2b · C3 · #582 등 전체 선행과 운영 검증 후 별도로 활성화한다.

### 결제 반영 복원 작업원장 배포 (#582 A)

A는 저장 기반이며 자동 복원 실행·새 설정이 없다. 운영 결제·소비 게이트는 계속 OFF로 유지한다.
`service/order-service/src/test/resources/ddl/order-stock-restoration.sql`을 UTF-8로 `psql -v ON_ERROR_STOP=1 -f` 실행한 뒤 앱을 배포한다.
DDL은 작업 테이블·인덱스·CHECK를 추가하고 기존 미복원 기록을 backfill한다. 작업 시각은 등록 시각이고 과거 대기 나이는 결제 기록 시각으로 본다.
중복 claim·reservation 또는 동일 claim 소유 불일치는 자동 보정 없이 전체 롤백한다. 두 테이블 쓰기 잠금 시간을 확보하고 원인을 점검한다.
잠금 대기는 5초, 문장 실행은 30초로 제한한다. 제한 초과도 전체 롤백하며 OFF·drain을 유지한 채 실행 시점·데이터 규모를 점검한다.
후속 B에서 producer를 모든 인스턴스에 배포 → 구버전 트랜잭션 drain → 같은 DDL/backfill 재실행 → 스윕 활성화 순서를 지킨다.
A 배포만으로 #582 자동 복원·소비 게이트 선행 완료를 표시하지 않는다. 실제 PG 호출이나 운영 데이터 변경은 시험에 포함하지 않는다.

**B1 생산·인라인 완료 배포:** A 작업원장 DDL이 먼저 있어야 한다. B1은 기존 소비 경로에 작업 INSERT와 원자 완료를 연결하며 새 DDL은 없다.
`order.payment-restoration.min-age`는 기본 5분(0~1일)으로 최초 작업 next_attempt_at에만 적용한다. 재전달로 기존 시도·다음 시각을 초기화하지 않는다.
운영 결제·소비 게이트 OFF와 기존 consumer/원격 호출 drain을 유지하고 모든 order 인스턴스를 producer 버전으로 교체한다.
구버전 트랜잭션이 모두 끝난 뒤 A DDL/backfill을 재실행하여 혼합 배포 중 누락을 채운다. 기존 원장의 출처 불일치는 자동 보정하지 않는다.
스윕·락·스윕 gate는 B2 후속이므로 B1만 배포해 장기 장애/DLT가 자동 복구된다고 판단하거나 결제·소비 게이트를 열지 않는다.
PostgreSQL 시험은 시험 결제 행에만 지연 제약 트리거를 달아 실제 commit 실패를 주입한다. 운영 DB·실제 PG에 이 장치를 적용하지 않는다.

**B2-L 스윕 락과 스키마 검사:** 기본 OFF다. 테스트에서 명시적으로 ON 하면 `ddl-auto=none`에서도
`orders.order_stock_restoration`, `orders.order_payment`, `orders.outbox`, `orders.shedlock`의 필수 컬럼을 확인한다.
스윕은 `orders.shedlock`의 `order-payment-restoration` 이름을 사용하며 메시징 릴레이의 락 공급자 선택과 독립이다.
컬럼 조회 검사는 제약·쓰기 권한을 확인하지 않는다. JDBC 락은 만료 뒤 이전 실행의 늦은 반납이 새 lease를 앞당길 수 있어
B2-E는 행 CAS와 동일 claim으로 중복 업무를 제어하고, 늦은 반납이 겹치는 경우도 검증한다.
**B2-E2 스윕 배포:** `ORDER_PAYMENT_RESTORATION_SWEEP_ENABLED`는 기본 false다. 모든 order 인스턴스가 B1 producer를 포함하는 버전으로 교체된 뒤,
구버전 소비·트랜잭션·진행 중 원격 호출을 drain하고 위 A DDL/backfill을 재실행한다. 주문 승인 소비·운영 결제 gate를 닫은 상태에서 스윕을 별도로 검증한다.
기동 검사가 확인하는 네 테이블 외에도 기존 orders·order_shipping_address·order_item·order_item_custom_option 스냅숏 조회 및 기존 쓰기 권한을 점검한다.
완료 후 같은 claim의 양 원장 시각과 거절 outbox를 확인한다. 중지할 때는 스윕 게이트를 끈 뒤 진행 중 틱을 drain하고 작업행·락 기록을 보존한다.
#582 C는 B2 DDL 적용 후 `service/order-service/src/test/resources/ddl/order-abandoned-confirmation.sql`을 UTF-8로
`psql -v ON_ERROR_STOP=1 -f` 실행해 작업 원장의 출처 제약을 확장한다. 결제 소비와 스윕을 끄고 기존 호출을 drain한 뒤 모든 order 인스턴스를 교체한다.
구버전 소비자는 신규 복원 fence를 알지 못하므로 섞어 실행하지 않는다. 기존 결제 소비·운영 결제 활성화 선행 조건을 지킨다.

**#582 프로브 장애 분리 · 적체 경고 배포:** 새 DDL · Vault 비밀 · 환경변수는 없다. 새 설정 `order.payment-restoration.backlog-warn-age`(기본 30m) ·
`backlog-error-age`(기본 2h, 1m ≤ warn < error ≤ 7d)는 yml 기본값을 쓴다. 스윕을 켠 인스턴스만 결제 전 취소 거절의 프로브 장애를 스윕으로 넘기고
(`order-flow-guide.md` §3-6), 꺼진 인스턴스는 기존처럼 재시도 · DLT 다 — 스윕 설정을 인스턴스마다 다르게 두지 않는다.

**#582 켜는 순서 체크리스트** — 결제 승인 소비 게이트(§4-4 ④)와 운영 결제 게이트(⑥)를 열기 전에 위에서부터 끝낸다.

1. 운영 DDL: `ddl/order-stock-restoration.sql`(A) → `ddl/order-abandoned-confirmation.sql`(C). 둘 다 UTF-8 · `psql -v ON_ERROR_STOP=1 -f`.
2. 결제 승인 소비 · 스윕을 끈 채 모든 order 인스턴스를 이 버전으로 교체하고 구버전 소비 · 트랜잭션 · 원격 호출을 drain 한다. 섞어 실행하지 않는다.
3. A DDL/backfill 을 다시 실행해 혼합 배포 중 누락을 채운다.
4. **#582 C 이전 버전이 남긴 결제 승인 DLT 는 product 가 정상일 때 재처리한다.** 그 시기 확정은 확정 시도 행이 없어 해제 프로브만 찾을 수 있다 —
   product 장애 중에 재처리하면 거절 회신은 나가도 확정 선점이 복원되지 않는다(돈이 아닌 재고 누수).
5. 모든 order 인스턴스에 `ORDER_PAYMENT_RESTORATION_SWEEP_ENABLED=true` 를 주입하고 기동 검사(스키마 · Feign 예산) 통과를 확인한다.
6. 게이지 `commerce.order.payment-restoration.pending.count` · `held.count` · `pending.oldest.age` 를 확인한다. HELD 가 있으면 원인을 고친 뒤 넘어간다.
7. 운영 알림 규칙을 건다 — ERROR `payment restoration backlog too old`, WARN `payment restoration held for manual review` · `payment restoration backlog aging`,
   그리고 결제 반영 DLT(`commerce.messaging.consumer.dlt.total` · #477 A2 어드민 CRITICAL 알림, "DLT 알림 활성화 (#477 A2)").
8. 그 뒤에 §4-4 ④ 결제 승인 소비 게이트, ⑤ 이후를 순서대로 연다. 끌 때는 거꾸로 — 소비 게이트를 먼저 닫고 스윕은 마지막에 끈다(작업 행 · 락 기록 보존).

### 취소 원천 재고 복원 배포 (#14 C2b)

1. 운영 결제·소비 게이트를 OFF로 유지한다. 기존 order consumer와 진행 중인 원격 확정/복원 호출을 모두 drain한 뒤 중단한다.
2. `service/order-service/src/test/resources/ddl/order-payment-c2b-preflight.sql`로 기존 C1 nullable 형태·pending 승인시각 누락·소유/금액 불일치·중복 책임·기결제 legacy를 진단한다.
   원인 불명 행을 자동 backfill하거나 restored_at으로 덮지 않는다. CANCELED만으로 결제 전 취소라고 추정하지 않는다. 진단 결과와 운영 처리 결정을 기록한다.
3. 실제 운영 ALTER `service/order-service/src/test/resources/ddl/order-payment-c2b-restoration.sql`을 UTF-8로 실행한다. 두 CHECK 교체와 두 컬럼 comment만 변경한다.
   기준은 `OrderPaymentEntity`와 PostgreSQL 스냅숏 `ddl/order-schema.sql`이다. 기존 C1 유효 형태는 유지하고 NOT_DONE+선점만 claim/승인시각을 필수로 한다.
4. 모든 order 인스턴스를 새 코드로 교체하고 새 매핑 검증·진단 결과·pending 재개를 확인한다. 혼합 버전 consumer로 소비하지 않는다. 게이트 OFF는 계속 유지한다.

새 NOT_DONE 내부 복원 형태가 생성된 뒤 구 코드는 도메인 매핑에서 해당 행을 읽지 못한다. CHECK만 되돌리는 롤백이나 구 consumer 재기동은 안전하지 않다.
롤백이 필요하면 소비 OFF·drain을 유지하고 새 형태와 원격 복원 적용 여부를 운영 확인한 뒤 별도 복구 계획을 정한다. 본 DDL은 다운 마이그레이션·자동 보정 SQL을 제공하지 않는다.

`OrderPaymentSchemaUpgradePostgresTest`는 동결한 구 C2a 스냅숏(7c5c0a6f)으로 DB를 만든 뒤 실제 ALTER→새 매핑 validate→허용/거절 SQL을 검증한다.
`OrderPaymentCrashRecoveryPostgresTest`의 두 대표 시험은 실제 child JVM을 강제 종료하고 새 JVM으로 같은 이벤트/claim을 재개한다.
테스트 클래스패스 원본은 UTF-8 파일로 전달하고 Java launcher 임시 argfile은 native 인코딩으로 엄격 변환한다. 지원하지 않는 문자는 치환하지 않고 경로·환경값을 노출하지 않는 인코딩 실패로 분류한다.
실제 order PostgreSQL과 부모 생존 HTTP fake의 원격 상태가 근거이며 실제 product DB 수량·PG 취소 완료·운영 환경에서의 실행을 검증한 것은 아니다.

### 운영자 수습 저장 기반 (#17 A1)

`service/order-service/src/test/resources/ddl/claim-admin-decision.sql`은 기존 #16 취소 DDL 적용 뒤 운영자가
`psql -v ON_ERROR_STOP=1 -f`로 UTF-8 실행한다. Hibernate PostgreSQL 17 생성 스냅숏의 신규 nullable 네 열·묶음 check·코멘트를 기존 테이블에 더하며
기존 행은 모두 결정 없음으로 남긴다. 기존 상태 enum·`failure_code` check는 교체하지 않는다. 트랜잭션 전체가 실패하면 롤백하고 원인을 확인하며 성공 뒤 재실행하지 않는다.
새 열·check가 이미 있는지 사전 확인하고 잠금 영향을 고려한 작업 창에서 적용한다. 운영 적용은 자동화하지 않는다.

순서는 추가 DDL → 모든 order-service 쓰기 인스턴스 배포 → 생성 스냅숏/매핑 validate 확인이다. A1은 결정 생성 호출부가 없어 기존 앱과 롤링할 수 있다.
구 앱은 `Decision`을 읽고 검증하지 못하므로, 후속 결정 쓰기 기능을 연결하기 전에 모든 writer의 새 매핑 배포를 확인한다.
결정 행을 활용하기 시작한 뒤 구 앱으로 롤백하는 것은 안전하다고 보장하지 않는다. 기존 취소 스케줄러·운영 결제 게이트 설정은 그대로다.
이 기반만으로는 배포 조건 ⑧의 실제 수습 경로가 아니다. 다시 시도는 A2b, 수동 확정 · 종결은 A3(아래)에서 연결했고, 거절(A4) · 실환불 연결 · 운영 개방은 후속 검증 및 별도 활성화 대상이다.

**A3(수동 환불 확정 · 복원 생략 종결 API)** 는 위 결정 열에 처음 쓰는 호출부다. 새 DDL 은 없다. A1 DDL 적용과 모든 order-service 쓰기 인스턴스가
A1 이후 매핑으로 올라간 것을 확인한 뒤 배포한다. 결정이 한 건이라도 저장된 뒤에는 A1 이전 앱으로 롤백하지 않는다(구 앱은 결정 행을 읽지 못한다).
A3 → A2(A1 이후 · A3 이전) 롤백은 안전하다 — A3 는 새 열이 없고 A2 앱도 A1 매핑으로 결정 칸을 읽고 다른 전이에서 보존한다.
**#693 PR-2 부터** 수동 확정은 payment 에 외부 확인 환불을 먼저 기록하고 기록됐을 때만 order 를 커밋한다 — 요청 본문에 `channel`(필수)이 더해지고 응답에
`refundConfirmation` 이 실린다(FE 동시 변경 필요, 아래 "FE 계약"). order DDL · 새 Vault 키는 없다. payment(#719 DDL · #721 기록 명령)를 모든 인스턴스에 먼저 배포한 뒤
order 를 올린다 — 순서가 바뀌면 확정이 503 `ORDER_063` 로 닫힌다. #693 PR-2 → 이전 order 롤백은 DB 로는 안전하지만(새 열 없음) 수동 확정이 다시 payment 를 거치지 않으므로
롤백 중에는 확정을 쓰지 않는다. 대사 규칙은 `payment-guide.md` §8 "order 의 수동 환불 확정과 결제 장부", 남은 운영 개방 조건(대조 불가 결제의 출구 — '환불 없음' #795, 결제사 밖 환불 #879)은 게이트 ⑧ 이다.
- **FE 계약 (#693)** — `refund-confirmation` 본문 `{expectedVersion, reason, channel}`(channel `PG` · `OFF_PG` 필수, 없거나 다르면 400 `ORDER_175`), 새 오류 409 `ORDER_062`(메시지를 그대로
  보인다) · 503 `ORDER_063`(같은 동작 다시), 응답 `refundConfirmation{outcome, channel|null}`(이 응답에만). 다른 결정(종결 · 반품 거절 · 취소 거절) 본문은 그대로다.
- **운영 알림 (#693)** — payment 기록 뒤 order 확정(tx2)이 지면 클레임을 다시 읽어 세 문장으로 가른다(결제 · 클레임 아이디만).
  - INFO `refund confirmation recorded in payment, order already confirmed by another request` — 동시 요청의 진 쪽이다. 할 일 없음(갈라짐 아님).
  - WARN `refund confirmation recorded in payment but order not confirmed, retry the same action to converge` — 클레임이 아직 환불 실패다. 상세를 다시 읽어 같은 동작을 하면 수렴한다.
  - **ERROR `refund confirmation recorded in payment but order closed otherwise, records diverged permanently`** — 그 사이 다른 결론(취소 거절 등)이 커밋돼 payment 에는 외부 환불이
    있는데 주문은 맞춰지지 않는 영구 상태다. 결제 관리 화면 · PG 거래 내역과 대조해 운영자가 처리한다(`payment-guide.md` §8 대사). 알림을 건다면 이 문장이다.
  - WARN `... claim state unknown` — 다시 읽기마저 실패해 셋 중 어느 것인지 모른다. 상세를 열어 위 기준으로 판단한다.
  - WARN `refund confirmation possible double refund` — 결제사 환불이 이미 있었거나(`PG cancel already succeeded`, 신고 경로 무관) 원장 경로가 신고와 다르다(`ledger channel wins`). 이미 기록된 근거와 환불일 · 이체 확인번호가 다르면(`payment already recorded different evidence`, #879) 409 로 거절한다 — 두 번 송금했는지 확인한다.
    같은 환불이 두 번 나갔는지 결제사 관리자 화면 · 송금 내역으로 확인한다.

### 반품 기반 (#17 B1)

`service/order-service/src/test/resources/ddl/claim-return-approval.sql` 을 `psql -v ON_ERROR_STOP=1 -f` 로 UTF-8 실행한다. 직전 운영 형태는
#16 PR-2a 1 · 2단계와 A1(`claim-admin-decision.sql`)까지 적용된 상태다. 정본은 `ClaimEntity` 와 스냅숏 `ddl/order-schema.sql` 이다.

1. **preflight (읽기 전용)** — 첫 SELECT 는 바꿀 기존 제약 이름이 정확히 3행(`ck_claim_admin_decision`, `ck_claim_payment_cancellation_only`, `claim_status_check`)인지 본다.
   두 번째 SELECT 는 새 반품 check 에 걸릴 기존 반품 행(REQUESTED 가 아니거나 결제 · 재시도 · 결정 칸이 있는 반품)이 **0행**인지 본다.
   세 번째 SELECT 는 새 열 4개 · 새 제약 4개가 아직 없는지(**0행**) 본다 — dev 에서 `ddl-auto=update` 인 새 앱이 먼저 기동해 열만 생겼으면 열 행이 나온다.
   그 열이 모두 비어 있으면(스크립트 주석의 count 가 0) `DROP COLUMN` 으로 지운 뒤 적용한다. 하나라도 어긋나면 멈추고
   실제 이름(`\d orders.claim`) · 데이터를 확인해 스크립트를 고친다(`IF EXISTS` 로 건너뛰지 않는다).
2. **ALTER (배포 전, 1회)** — `lock_timeout = 5s` 의 한 트랜잭션이다. 열 4개(`approved_at`, `approved_by_member_id`, `deduction_amount`, `restock`, 모두 nullable),
   `claim_status_check` 교체(`APPROVED` · `REJECTED` 추가), `ck_claim_payment_cancellation_only` 를 `ck_claim_return_approval` 로 대체,
   `ck_claim_cancellation_not_approved` · `ck_claim_return_next_attempt` · `ck_claim_return_failure_code` 추가, `ck_claim_admin_decision` 교체, comment.
   실패하면 아무것도 바뀌지 않는다. 성공 뒤 재실행하지 않는다.
3. **앱 배포** — 모든 order-service 인스턴스를 교체한다. **dev 포함 모든 환경에서 새 앱 기동 전에 2를 적용한다** — dev 의 `ddl-auto=update` 는 새 열만 만들고
   enum check · ck 제약은 바꾸지 않는다.

- **롤링 · 롤백** — 이전 앱은 반품을 `REQUESTED`(새 칸 null)로만 쓰므로 새 제약을 만족한다(`ClaimCancellationSchemaUpgradePostgresTest` 가 이전 앱 모양 INSERT · UPDATE 로 확인).
  B1 앱은 새 상태 행(`APPROVED` · `REJECTED`)을 쓰지 않으므로 B1 → 이전 앱 롤백은 안전하다. **B2 가 승인 · 거절 행을 쓴 뒤로는 B1 이전 앱으로 롤백하지 않는다** —
  이전 앱은 새 상태 값을 읽지 못하고, **반품 수량 합산이 `status = 'REQUESTED'` 만 세서 `APPROVED` · `REFUNDED` · `COMPLETED` · `REFUND_FAILED` ·
  `RESTORATION_FAILED` 수량을 빼고 센다 — 반품 수량 상한이 풀려 이미 환불한 수량을 다시 접수할 수 있다(이중 환불)**. DDL 자체를 되돌리는 스크립트는 두지 않는다.
- **B2 → B1 롤백** — B1 도메인은 B2 가 쓸 반품 결정(승인 뒤 반품의 수습 결정, 직전 실패 코드 없는 거절 결정)을 **읽을 수 있다**(`Claim` 불변식이
  `ck_claim_admin_decision` 과 같다). 만드는 전이는 B2 에만 있다. B2 가 새 상태 · 칸을 더 넓히면 이 롤백 안전성을 B2 에서 다시 본다.
- 이 기반만으로 반품 환불이 열리지 않는다 — 승인 · 거절 API(권한 `ORDER_MANAGE`), 반품 환불 파이프라인 · 재시도 스케줄러 분기, 재고 복원 연결은 B2 다.

### 반품 환불 · 복원 엔진 (#17 B2a)

- **DDL 없음** — B1 의 check(`ck_claim_return_approval` · `ck_claim_return_next_attempt` · `ck_claim_return_failure_code`)가 B2 의 상태 조합을 이미 받는다.
  B1 DDL 이 적용된 환경에만 배포한다.
- **배포 순서 B2a → B2b → B2c** — B2a 는 엔진(파이프라인 · 스케줄러의 반품 분기, 반품 재고 복원 호출)뿐이고 반품 `APPROVED` 행을 만드는 호출부가 없다. 승인 API(B2c)가
  먼저 나가면 엔진 없는 앱이 승인 행을 받게 되므로 순서를 바꾸지 않는다. **B2c 배포 전에 B2b 배포를 확인한다** — B2a 만으로는 반품의 종결 실패
  (`REFUND_FAILED` · `RESTORATION_FAILED`)를 다시 시도 · 수동 확정 · 종결할 경로가 없다.
- **게이트는 취소와 같다** — 반품 환불의 미확정 · 복원 재시도도 `order.cancellation.retry.enabled`(이름 그대로) 스케줄러가 맡는다. 꺼져 있으면 승인 뒤 미확정이
  따라오지 않으므로 B2c 승인 API 는 이 설정이 꺼져 있으면 받지 않는다(B2c). batch · 시간 예산은 두 유형이 나눠 쓴다.
- **product-service 계약** — 반품 복원은 기존 `POST /internal/v1/stock-restorations` 에 사유 `RETURN` 을 싣는다. product 의 `StockRestorationReason` 은 이미
  `RETURN` 을 받으므로 product 배포는 필요 없다.
- **롤백** — 반품 `APPROVED` 행이 생긴 뒤(B2c 배포 뒤)로는 B2a 이전 앱으로 롤백하지 않는다 — 이전 앱의 스케줄러는 취소만 집고 도메인 전이가 반품을 거절해,
  승인된 반품의 환불 · 복원이 멈춘다(데이터는 깨지지 않지만 고객 환불이 지연된다). B2a 만 배포된 동안(승인 행 없음)은 B1 로 롤백해도 안전하다.
- **운영 알림** — 반품 클레임의 환불 · 복원 실패도 취소와 같은 ERROR 로그 문구 `cancellation claim failed, operator action required`(클레임 아이디 · 상태 ·
  실패 코드 포함)로 남는다. 이 문구로 건 알림 규칙은 반품 실패도 함께 잡으므로 따로 규칙을 더하지 않는다. 취소인지 반품인지는 어드민 클레임 상세에서 확인한다.
  반품 환불 기록 중 주문 정리가 불가능한 경우는 `return refunded but …` ERROR 로그가 하나 더 남는다. 그 반품의 수습은 어드민 주문 정리다
  (#695 PR-4, 아래 "결제 후 취소 정리 불가 수습 (#695)" 의 "반품").

### 반품 수습 (#17 B2b)

- **DDL 없음** — 반품의 다시 시도 · 수동 확정 · 종결이 만드는 상태 조합(`APPROVED` + 다음 시각, 결정 칸이 있는 `REFUNDED` · `COMPLETED`)은 B1 check
  (`ck_claim_return_*` · `ck_claim_admin_decision`)가 이미 받는다.
- **FE 계약** — 처리 상황(`recovery.situation`)에 `REFUND_WAITING`(반품 — 다른 환불 처리 대기)이 더해진다. 화면은 name · description 을 그대로 보이므로
  FE 는 새 값을 따로 다루지 않아도 되지만, 확정 · 다시 시도 버튼은 `retryable` · `refundConfirmable` 플래그를 그대로 따른다.
- **배포 순서** — B2a 뒤, B2c(승인 API) 전. B2b 만 배포된 동안은 반품 `APPROVED` 행이 없어 실제로 쓰이지 않는다. B2b → B2a 롤백은 승인 행이 생기기 전까지 안전하다.
- **운영 알림** — 반품 수동 확정은 `return refund confirmed by admin without PG call` WARN 을 남긴다(취소는 `cancellation refund confirmed …`).

### 반품 결정 준비 (#17 B2c-1)

`service/order-service/src/test/resources/ddl/claim-return-fault.sql` 을 `psql -v ON_ERROR_STOP=1 -f` 로 UTF-8 실행한다. 직전 운영 형태는
B1(`claim-return-approval.sql`)까지 적용된 상태다(B2a · B2b 는 DDL 없음). 정본은 `ClaimEntity` 와 스냅숏 `ddl/order-schema.sql` 이다.

1. **preflight (읽기 전용)** — 첫 SELECT 는 승인 칸이 있는 클레임(`approved_at IS NOT NULL`)이 **0행**인지 본다. 승인 API(B2c-2) 전이라 승인 행을 만드는 호출부가 없으므로
   0행이 정상이다. 한 행이라도 나오면 그 행의 귀책은 복원할 수 없으므로 멈추고 원인을 확인한다. 두 번째 SELECT 는 새 열 `return_fault` · 제약
   (`ck_claim_return_fault`, `claim_return_fault_check`)이 아직 없는지(**0행**) 본다 — dev 에서 `ddl-auto=update` 인 새 앱이 먼저 기동해 열만 생겼고 값이 모두 비어 있으면
   `DROP COLUMN return_fault` 뒤 적용한다(스크립트 주석). 하나라도 어긋나면 멈춘다(`IF EXISTS` 로 건너뛰지 않는다).
2. **ALTER (배포 전, 1회)** — `lock_timeout = 5s` 의 한 트랜잭션이다. 열 1개(`return_fault varchar(16)`, nullable, 값 check `CUSTOMER` · `SELLER` — 이름은 PostgreSQL 기본
   `claim_return_fault_check`), `ck_claim_return_fault`(`(approved_at is null) = (return_fault is null)` — 승인된 반품 ⇔ 귀책 있음), comment. 실패하면 아무것도 바뀌지 않는다.
3. **앱 배포** — 모든 order-service 인스턴스를 교체한다. **dev 포함 모든 환경에서 새 앱 기동 전에 2를 적용한다** — dev 의 `ddl-auto=update` 는 새 열만 만들고 ck 제약은 만들지 않는다.

- **롤링 · 롤백** — 이전 앱(B2b)은 귀책 칸을 모르지만 반품을 `REQUESTED`(승인 칸 null)로만 쓰므로 새 check 를 통과한다(`ClaimCancellationSchemaUpgradePostgresTest` 가
  B2b 앱 모양 INSERT · UPDATE 로 확인). B2c-1 → B2b 앱 롤백은 DDL 을 그대로 두고 해도 안전하다 — B2c-1 도 승인 행을 쓰지 않는다. **B2c-2 가 승인 행을 쓴 뒤로는**
  B2b 앱이 승인 행을 UPDATE 해도 매핑하지 않은 `return_fault` 는 그대로 남지만(Hibernate 는 매핑한 열만 갱신한다), 새 승인은 막힌다(B2b 에 승인 API 가 없다).
- **DDL 되돌리기 (승인 행이 생기기 전에만)** — 승인 행이 있으면 귀책을 잃으므로 되돌리지 않는다. 앱을 B2b 로 먼저 내린 뒤 실행한다.

  ```sql
  SET lock_timeout = '5s';
  BEGIN;
  ALTER TABLE orders.claim DROP CONSTRAINT ck_claim_return_fault;
  ALTER TABLE orders.claim DROP COLUMN return_fault; -- 값 check(claim_return_fault_check)도 함께 지워진다
  COMMIT;
  ```

- **FE 계약** — 어드민 클레임 상세에 `returnDecision`(접수 반품의 결정 미리보기) · `returnApproval`(승인된 반품의 귀책 · 재고 되돌림 · 차감액 · 승인 시각)이 더해진다.
  둘 다 해당하지 않으면 null 이다(`api-design-guide.md` 클레임 어드민 절). 엔드포인트 · 권한은 그대로다.
- **조회 비용** — 접수 반품 상세만 주문(주문이 반품 요청이면 클레임 목록 · 결제 기록까지)을 더 읽는다. 항목 수와 무관한 고정 횟수다.

### 반품 승인 · 거절 API (#17 B2c-2)

- **DDL 없음** — 승인(`APPROVED` + 승인 칸 · 귀책 · 다음 시각)과 거절(`REJECTED` + 직전 실패 코드 없는 결정 칸)은 B1 check(`ck_claim_return_approval` ·
  `ck_claim_return_next_attempt` · `ck_claim_admin_decision`)와 B2c-1 의 `ck_claim_return_fault` 가 이미 받는다. **B2c-1 DDL(`claim-return-fault.sql`)이 적용된 환경에만
  배포한다** — 귀책 칸이 없으면 승인 저장이 실패한다.
- **배포 순서** — B2a · B2b · B2c-1 뒤. 이 배포부터 반품 `APPROVED` · `REJECTED` 행이 생긴다 — 위 B2a · B1 · B2c-1 절의 롤백 제한(승인 행이 생긴 뒤 B2a 이전 ·
  B1 이전 앱으로 내리지 않는다, `return_fault` DDL 을 되돌리지 않는다)이 이때부터 실제로 걸린다. B2c-2 → B2c-1 앱 롤백은 안전하다(승인 · 거절 행을 읽고 엔진 · 수습이 그대로
  돈다, 새 승인 · 거절만 막힌다).
- **게이트** — 승인은 `order.cancellation.retry.enabled`(`ORDER_CANCELLATION_RETRY_ENABLED`)가 꺼져 있으면 503 `ORDER_040` 이다 — 승인 뒤 미확정 환불을 스케줄러가
  따라와야 하기 때문이다. 거절은 원격 단계가 없어 게이트를 보지 않는다. 운영 결제 개방 순서(위 결제 → 주문 반영 표의 ⑥ · ⑦ · ⑧)는 그대로다.
- **권한 · 감사** — 둘 다 `ORDER_MANAGE`(MANAGER 포함), 감사 `CLAIM_RETURN_APPROVE` · `CLAIM_RETURN_REJECT`(`security-guide.md` §3-1 · §11-4).
- **운영 로그** — 승인은 `return approved by admin`, 거절은 `return rejected by admin` WARN(아이디 · 귀책 · 재고 되돌림만, 금액 · 사유 없음). 주문 없음 · 주문 상태 이상 ·
  결제 기록 이상 · 산식 거부는 ERROR(`return claim has no order` · `return claim awaiting decision but order is not return requested` ·
  `return order has no payment record` · `return order total differs from approved payment amount` · `return refund calculation failed`) — 상세 조회에서도 같은 판정이라
  같은 ERROR 가 남는다(단, 주문 상태 이상은 잠그지 않는 상세 조회에서 경쟁으로도 날 수 있어 WARN). 데이터 이상이라 주문 · 결제 기록을 확인한다.
- **FE 계약** — 새 경로 2개(`api-design-guide.md` 클레임 어드민 표). 상세의 미리보기 `reason` 은 주문이 없을 때 `NOT_CALCULABLE` 대신 `NOT_DECIDABLE`(거절도 막힘)이다.
  새 오류 코드 `ORDER_042` ~ `046`(409) · 검증 `ORDER_171` ~ `173`(400). 새 미리보기 `reason` `REFUND_NOT_OPEN` — 재시도 스케줄러가 꺼진 환경(운영 기본값)에서는
  데이터가 승인 가능해도 이 값이라 승인 버튼이 꺼지고(금액은 보인다) 거절만 된다.

### 결제 후 취소 거절 API (#17 A4 PR-2)

- **DDL 없음** — 취소 + `REJECTED` + 결정의 직전 실패 코드는 기존 check(`ck_claim_admin_decision` · `ck_claim_cancellation_next_attempt` ·
  `ck_claim_cancellation_failure_code` · `ck_claim_cancellation_payment`)가 이미 받는다(`ClaimCancellationRejectionPostgresTest`).
- **배포 순서** — payment 무환불 봉인(#691, 아래 "결제 후 취소 무환불 봉인 배포")이 **먼저**다: `VOIDED` DDL 을 모든 환경에 적용하고 payment-service 모든 인스턴스가 새 버전이
  된 뒤에 이 order 를 배포한다. 이 API 를 누르는 순간 void 를 부르므로 따로 켜는 플래그가 없다 — #691 전에 배포하면 void 가 404 · 계약 위반으로 늘 503 `ORDER_054` 이고
  (거절이 막힐 뿐 안전 쪽), 롤링 중 옛 payment 인스턴스는 `VOIDED` 행을 읽지 못한다. order 의 전용 서킷 `payment-cancellation-void` · Feign 클라이언트는 PR-1(#801)에
  이미 있다.
- **게이트** — 재시도 스케줄러(`ORDER_CANCELLATION_RETRY_ENABLED`) 게이트를 보지 않는다(이어지는 자동 단계가 없다). 결제 개방 순서(위 결제 → 주문 반영 표)는 그대로다.
- **권한 · 감사** — `SETTLEMENT_MANAGE`(대표만), 감사 `CLAIM_CANCELLATION_REJECT`(`security-guide.md` §3-1 · §11-4).
- **롤백** — 이 배포부터 결제 후 취소 `REJECTED` 행과 `ADMIN` 복귀 이력(취소 요청 → 직전 상태)이 생긴다. 앱 롤백은 데이터상 안전하다 — 클레임 생성자는 PR-1 전후로
  같고 거절 행을 그대로 읽는다. 다만 새 거절이 막히고, 거절된 주문의 고객 재취소가 다시 결정적 키 충돌 409 `ORDER_025` 로 돌아간다(055 가 사라진다).
- **운영 로그** — 성공 WARN `cancellation rejected by admin after no-refund confirmation`(아이디 · 직전 실패 코드 · 주문 상태, 금액 · 사유 없음). 거부 WARN
  `cancellation rejection refused …`, payment 가 환불을 확정한 갈라진 상태 WARN `payment reports refund for a refund-failed claim. records diverged`(→ 결제 관리 화면 확인 뒤
  환불 완료로 확정), 봉인 뒤 기록 실패 WARN `cancellation no refund sealed in payment but rejection not recorded`(→ 상세를 다시 읽어 다시 거절, 환불 완료로 바뀌었으면 결제 관리 화면과 대조 #693), 거절된 취소에 환불 성공이 오면
  ERROR `CANCELLATION_REFUND_AFTER_REJECTION`(오면 안 되는 결과 — 결제 관리 화면과 대조).
- **FE 계약** — 새 경로 1개(`api-design-guide.md` 클레임 어드민 표), 상세 `recovery.cancellationRejectable`, 새 오류 코드 `ORDER_052` · `053`(409) · `054`(503),
  고객 취소 409 `ORDER_055`(§2-17). 거절된 주문의 고객 상세 · 내역 `cancelable` 은 false 다(PR-3, FE #817).

### '환불 없음' 수동 확정 켜기 (#795 PR-B)

대조 불가 결제(가상계좌 · USD · 결제키 없음)의 `REFUND_FAILED` 취소를 대표가 결제사 관리자 화면 확인으로 거절해 닫는 어드민 동작
(`POST /api/v1/admin/claims/{claimId}/no-refund-confirmation`, `order-flow-guide.md` "'환불 없음' 수동 확정 (#795)")이다.

- **DDL 없음(order)** — 결정 이력 종류는 일반 취소 거절과 같은 `CANCELLATION_REJECTION` 이라 기존 check 를 그대로 통과한다. 새 Vault 키도 없다.
  payment 의 근거 테이블 DDL(`service/payment-service/src/test/resources/ddl/payment-manual-no-refund-evidence.sql`, #1071)은 payment 배포 몫이다.
- **켜는 순서** — 플래그 `order.claim.manual-no-refund.enabled`(기본 `false`, `ClaimManualNoRefundProperties`)로 연다. 순서가 바뀌면 아래 실패가 난다.
  1. 모든 환경에 payment 근거 DDL 이 적용됐고 payment-service 모든 인스턴스가 #1071 이상인지 확인한다. 근거 테이블이 없으면 payment 가 500 이고 order 는 503
     `ORDER_080`(쓰기 없음)이며, 수동 봉인은 일반 거절과 서킷 `payment-cancellation-void` 를 같이 쓰므로 연속 3회 실패하면 일반 취소 거절도 60초 막힌다.
  2. order-service 를 배포한다(꺼짐) — 새 엔드포인트는 503 `ORDER_081` 이고 payment 를 부르지 않는다. 일반 거절의 대조 불가는 지금과 같은 409 `ORDER_053` 이다.
  3. FE(어드민 '환불 없음' 수동 확정 폼)를 배포한다.
  4. 플래그를 켠다. 이때부터 일반 거절의 대조 불가가 409 `ORDER_078`(수동 확정 안내)로 바뀐다 — FE 가 먼저 078 을 알아야 하는 이유다.
- **끄기 · 롤백** — **먼저 봉인 뒤 거절을 기록하지 못한 클레임을 다 닫는다.** 같은 `claim:{id}` 에 SUCCESS 없이 남은 `CLAIM_NO_REFUND_CONFIRM` FAILURE 와
  WARN `cancellation no refund sealed in payment but rejection not recorded` 를 찾아, 상세가 아직 `REFUND_FAILED` 면 처음 확정한 대표가 같은 메모로 다시 요청해
  수렴시킨다(`manual-no-refund-seal.md` 런북). 플래그가 꺼지면 같은 메모 재요청은 payment 를 부르기 전에 503 `ORDER_081` 이고, 일반 거절은 payment 가 대조 불가로
  답해 409 `ORDER_053` 이다 — 결제는 봉인됐는데 주문은 거절이 기록되지 않은 채 제품 안 출구 없이 남는다(이전 앱으로 롤백해도 같다). 남은 클레임이 없을 때만 플래그를
  끄거나 롤백한다(그 뒤 수동 확정 081, 일반 거절 053). 이미 만든 거절은 `REJECTED` + `CANCELLATION_REJECTION` 행이라 이전 앱도 그대로 읽고, payment 근거 행은
  보존된다. 봉인은 되돌릴 수 없으므로 끈 뒤에도 봉인된 결제를 결제사 화면에서 환불하지 않는다. 급히 꺼야 해서 남은 클레임이 생기면 다시 켜고 같은 메모로 닫는다.
- **권한 · 감사** — `SETTLEMENT_MANAGE`(대표만), 감사 `CLAIM_NO_REFUND_CONFIRM`(`security-guide.md` §3-1 · §11-4). 메모 원문은 감사 · 로그에 남지 않는다.
- **운영 신호** — 응답 503 `ORDER_080`, 봉인 뒤 기록 실패 WARN `cancellation no refund sealed in payment but rejection not recorded`(일반 거절과 같은 문장),
  같은 `claim:{id}` 에 SUCCESS 없이 남은 `CLAIM_NO_REFUND_CONFIRM` FAILURE. 수습은 처음 확정한 대표가 **같은 메모**로 다시 요청하는 것이다
  (`manual-no-refund-seal.md` 런북).
- **FE 계약** — 새 경로 1개, 본문 `{expectedVersion, reason, evidenceSource: "PG_CONSOLE", irreversibleAcknowledged: true}`, 새 오류 409 `ORDER_078` · `079`,
  503 `ORDER_080` · `081`, 검증 400 `ORDER_178` · `179`(`api-design-guide.md` 클레임 어드민 표). 보낸 메모는 클레임별로 보관해 503 `ORDER_080` 뿐 아니라
  409 `ORDER_037` · 500 뒤 재시도에도 그대로 다시 채운다(봉인 뒤 업무 밖 tx2 실패는 일반 500 이다).

### 대조 불가 결제의 환불 확정 켜기 (#879)

대조 불가 결제(가상계좌 · USD · 결제키 없음)를 결제사 밖에서 환불한 대표가 환불일 · 이체 확인번호로 수동 환불 확정을 끝내는 동작이다(`order-flow-guide.md` "수동 환불 확정").

- order DDL · 새 Vault 키는 없다. 플래그 `order.claim.unreconciled-refund.enabled`(`ORDER_CLAIM_UNRECONCILED_REFUND_ENABLED`, 기본 `false`)가 꺼져 있으면 근거를 payment 로 싣지 않아 지금처럼 409 `ORDER_062` 다.
- **켜는 순서** — ① payment 근거 테이블 DDL(`service/payment-service/src/test/resources/ddl/payment-unreconciled-refund-evidence.sql`)을 새 payment **기동 전에** 적용하고
  `select to_regclass('payment.payment_unreconciled_refund_evidence')` 가 null 이 아님을 확인한다(prod 는 `ddl-auto: none` 이라 기동 때 드러나지 않는다) → ② payment 모든 인스턴스 →
  ③ order(꺼짐, 동작 변화 없음) → ④ 어드민 화면 → ⑤ 플래그. 테이블이 없으면 payment 500 → 503 `ORDER_063` 이고, 연속 3회면 `payment-cancellation-external-refund` 서킷이 60초 열려
  대조할 수 있는 결제의 확정도 막힌다.
- **확정 전 확인** — 대표는 결제사 화면에서 그 취소가 처리되지 않았음을 먼저 본다. 결과를 끝내 확인하지 못한 오래된 취소도 결제사 밖 환불로 기록하기 때문이다.
- 확인번호 · 사유에는 계좌번호 · 고객 정보를 넣지 않는다. 저장한 근거는 고칠 수 없다.
- **끄기 · 롤백** — 이미 기록된 건은 두 칸을 비운 재요청으로 확정이 끝나므로 따로 할 일이 없다. 063 · 037 뒤에도 같은 근거로, 또는 비우고 다시 확정한다.

### 상담원 답장 (#471 A3)

- **DDL 필요 (앱 배포 전, dev 도 수동)** — `service/support-service/src/test/resources/ddl/support-agent-message.sql`을 UTF-8 · `psql -v ON_ERROR_STOP=1 -f`로 실행한다.
  preflight 로 enum check 기본 이름(`support_message_author_type_check`)을 확인한 뒤, 한 트랜잭션에서 그 check 를 `('CUSTOMER','AGENT')` 로 바꾸고
  `ck_support_message_agent_author` 를 더한다. dev 의 `ddl-auto=update` 는 enum check 를 바꾸지 않으므로 dev 도 스크립트로 맞춘다 — 안 하면 상담원 답장 INSERT 가 check 에 걸린다.
- **FE 계약** — 어드민 경로 2개(`GET` · `POST /api/v1/admin/support/conversations/{id}/messages`), 새 오류 `SUPPORT_023`(409), 고객 메시지 조회의 authorType 에 `AGENT` 가 더해진다.
- **롤백** — 앱만 되돌리면 이미 쓴 AGENT 메시지를 옛 앱이 enum 으로 읽지 못해 그 대화의 메시지 조회가 실패한다. AGENT 메시지가 생긴 뒤에는 앱을 되돌리지 않는다. DDL 은 되돌리지 않는다.

### 상담원 이관 상태 머신 (#471 A1)

- **DDL 필요 (앱 배포 전, dev 도 수동)** — `service/support-service/src/test/resources/ddl/support-conversation-handoff.sql`을 UTF-8 · `psql -v ON_ERROR_STOP=1 -f`로 실행한다.
  `support_conversation` 에 `assignee_member_id` · `handoff_reason` · `handoff_requested_at` 칸 · `ck_support_conversation_handoff` · 인덱스
  `idx_support_conversation_status_handoff_requested_at_id`, 새 테이블 `support_conversation_event`(+ `idx_support_conversation_event_conversation_id_id`)를 만든다.
  기존 대화 행은 새 칸이 모두 null 이라 그대로 통과한다. dev 의 `ddl-auto=update` 는 check 이름 · 인덱스를 스냅숏과 같게 만들지 않으므로 dev 도 스크립트로 맞춘다.
- **설정** — `store.support.guest-handoff`(환경 변수 `STORE_SUPPORT_GUEST_HANDOFF`, 기본 `false`). 켜면 비회원도 상담원 연결을 요청한다. 끄면 새 요청만 막히고
  이미 이관된 비회원 대화는 그대로 이어진다. Vault 비밀은 없다.
- **FE 계약** — 고객 경로 2개 `POST /api/v1/support/conversations/{id}/handoff` · `.../handoff/cancel`(본문 없음, 200 Detail), 새 오류 `SUPPORT_020` · `022`(409).
  비회원 메시지 쓰기가 WAITING_AGENT · HUMAN_ACTIVE 에서도 열린다(`support-conversation-guide.md` "상담원 이관 상태 머신").
- **롤백** — 앱만 되돌리면 새 칸 · 테이블은 남아도 옛 앱이 읽지 않는다(옛 매퍼는 새 칸을 모른다). 다만 그사이 WAITING_AGENT 가 된 대화는 옛 앱에서 비회원 쓰기가 다시 막힌다.
  DDL 은 되돌리지 않는다.

### AI 판단 이관 세부 사유 (#1783)

- **DDL 필요 (앱 배포 전, dev 도 수동)** — `support.support_conversation_event` 에 `reason_detail varchar(30)`(nullable, enum check) · `ck_support_conversation_event_reason_detail` ·
  컬럼 코멘트를 더한다. SQL 은 PR 본문 "운영 DDL" 이다. **컬럼을 먼저 추가하고 배포한다** — 운영은 `ddl-auto=none` 이라 컬럼 없이 배포하면 전이 기록의 저장과 조회가 모두 실패한다 —
  이관되는 고객 메시지 저장, 상담원 수락 · 재배정 · 종료, 이관 취소, 고객 해결 확인, 어드민 상세 조회가 멈춘다. 기존 행은 null 로 두고 소급하지 않는다.
- **설정 · Vault 비밀 없음.** 어드민 상세의 처리 이력에 `reasonDetail` 이 더해진다(`support-conversation-guide.md` "AI_DECISION 이관 진입").
- **롤백** — 앱만 되돌린다. 칸이 nullable 이라 이전 버전도 그대로 동작하고, 그사이 이관 기록은 세부 사유가 null 로 남는다. DDL 은 되돌리지 않는다.

### 어드민 상담 상세의 직전 대화 (#1783)

- **DDL 필요 (앱 배포 전 권장)** — `support.support_conversation` 에 인덱스 `idx_support_conversation_member_id_id (member_id, id)` ·
  `idx_support_conversation_guest_session_id_id (guest_session_id, id)` 를 더한다. SQL 은 PR 본문 "운영 DDL" 이다. 고객 쓰기를 막지 않게 `create index concurrently` 로
  **트랜잭션 밖에서** 한 문장씩 실행한다(`psql -1` · `begin` 으로 묶으면 실패한다).
- **순서** — 인덱스를 먼저 만들고 배포한다. 인덱스가 없어도 앱은 뜨고 응답도 같지만, 상담 상세를 열 때마다 대화 테이블을 넓게 훑어 느릴 수 있다.
- **확인** — 실행 뒤 `pg_index.indisvalid` 가 두 인덱스 모두 `true` 인지 본다. 실패가 남긴 INVALID 인덱스는 `if not exists` 가 건너뛰므로
  `drop index concurrently support.<인덱스 이름>` 을 트랜잭션 밖에서 실행한 뒤 다시 만든다.
- **설정 · Vault 비밀 없음.** 어드민 상세에 `previousConversation` 이 더해진다(`support-conversation-guide.md` "어드민 상담 큐 · 배정 · 상태 변경 API").
- **롤백** — 앱만 되돌린다. 인덱스는 남겨도 이전 버전 동작에 영향이 없다.

### 상담 영업시간 (#471)

- **DDL 없음 · Vault 비밀 없음** — 설정값만 더한다. 환경 변수는 `STORE_SUPPORT_BUSINESS_HOURS_ENABLED`(기본 `false`) · `_ZONE`(IANA, 예: `Asia/Seoul`) ·
  `_MONDAY` ~ `_SUNDAY`(`HH:mm-HH:mm` 콤마, 비면 휴무, 끝 ≤ 시작이면 자정 넘김) · `_CLOSED_DATES`(`yyyy-MM-dd` 콤마) · `STORE_SUPPORT_EXPECTED_RESPONSE_MINUTES`(1~1440, 비면 생략).
  키 목록은 `.env.example`, compose 는 `docker-compose-support-service.yml` 이 넘긴다. 쇼핑몰 실제 영업시간은 배포 설정에만 넣고 저장소에 쓰지 않는다.
- **켜는 순서** — ① 고객 위젯 FE(#223)가 대화 상세의 `handoffNotice` 를 읽고 문구를 보이도록 배포한다(모르는 키는 무시하므로 FE 를 먼저 내도 된다).
  ② 시간대 · 요일 구간 · 휴무일을 넣고 `STORE_SUPPORT_BUSINESS_HOURS_ENABLED=true` 로 support-service 를 다시 띄운다.
  켰는데 시간대 · 구간이 없거나 형식이 틀리거나 같은 날 구간이 겹치면 **기동하지 않는다** — 기동 로그의 `store.support.business-hours.*` 문구로 고친다.
- **동작** — 판정은 응답 안내에만 쓴다. 영업시간 밖 이관도 상담원 대기로 가고 운영자 알림(#471-B · B2)도 바로 나간다. 휴무일 추가 · 일정 변경은 값 수정 후 재기동이다.
- **롤백** — `STORE_SUPPORT_BUSINESS_HOURS_ENABLED=false` 로 재기동하면 안내 키가 사라지고 기존 응답 모양으로 돌아간다. 저장 데이터가 없어 정리할 것이 없다.

### 게시 FAQ 응답 배포 (#222)

- 기존 `support.support_message`가 있는 환경은 support-service 기동 전에
  `service/support-service/src/test/resources/ddl/support-message-faq-evidence.sql`을 UTF-8로 적용한다.
  이 증분의 선행 조건은 #999의 AI 원본 DDL 적용이다. 신규 환경은 `ddl/support-schema.sql`을 사용한다.
  기능이 꺼져 있어도 기존 메시지 ORM 조회가 새 근거 칸을 읽으므로 앱을 먼저 기동하면 기존 상담이 실패한다.
- 기존 사람 행과 저장 전용 AI 행의 근거 두 칸은 NULL을 유지한다. 새 FAQ 답변은 같은 AI 행에 양수 문서 아이디와 리비전 번호를 함께 기록한다.
  앱을 되돌릴 때에는 기존 행·감사 이력과 호환되는 추가 칸을 유지할 수 있다.
- 상담 AI는 배포 값 `SUPPORT_AI_ENABLED` 하나로 켠다(기본 false, #1881). Compose가 support-service 컨테이너의 `AI_ENABLED`에도 이 값을 넣는다.
  배포 값 `AI_ENABLED`는 operations-service용이라 support-service에 영향을 주지 않는다. `ai.enabled`만 켜진 support-service는 계량 인터셉터가 없어 기동하지 않기 때문이다.
- 켜기 전에 배포 값 `SUPPORT_AI_PROVIDER=openai`(단일 전송 경로), `AI_OPENAI_API_KEY`(Vault), `AI_OPENAI_MODEL`을 넣고,
  operations-service에 `OPERATIONS_AI_SUPPORT_ALLOWED_FEATURES=support-faq`(비면 모든 예약 거절), 월 한도·모델 단가·서비스 간 인증을 확인한다. 순서는 operations-service → support-service다.
  모델 설정이 꺼져 있거나 선택한 공급자가 단일 전송을 지원하지 않으면 안전 안내로 끝난다.
- `SUPPORT_AI_ENABLED=true`일 때만 등록하는 operations 원장 Feign 클라이언트는 별도 최상위 설정(`SupportAiUsageFeignConfig`)에 둔다.
  `SupportServiceFeignConfig`의 중첩 클래스에 두면 두 `@EnableFeignClients`의 기본 설정 빈 이름이 겹쳐 기동이 `BeanDefinitionOverrideException`으로 실패했다(#222).
  등록 경계는 `SupportFeignConfigRegistrationTest`가 빈 정의 덮어쓰기 금지 조건에서 확인한다. 활성화 배포 전에는 실제 기동도 한 번 확인한다.

### 회원 주문 배송 상태 자동 답변 (#222)

- 기존 환경은 `service/support-service/src/test/resources/ddl/support-message-shipment-answer.sql`을 UTF-8로 적용한 뒤 support-service를 배포한다. 선행은 #999의 AI 원본 DDL과 게시 FAQ 근거 DDL이다. 신규 환경은 `ddl/support-schema.sql`을 사용한다. 기존 메시지는 `shipment_answer=false`를 유지한다.
- order-service와 delivery-service의 상담 전용 읽기 경로 및 모든 support-service 인스턴스를 배포한 뒤 `SUPPORT_SHIPMENT_ANSWER_ENABLED`를 승인된 환경에서 적용한다. 기본값은 `false`이며 운영 AI 설정은 사용하지 않는다. 설정을 끄면 새 조회는 정지하고 저장된 배송 답변은 회원 이력에 남는다.
- 이전 support-service로 되돌릴 때는 배송 설정을 끄고 추가 DDL은 유지한다. 이전 버전에서는 배송 답변이 회원 이력에 표시되지 않는다.

### 공개 상품 답변 배포 (#222)

- **설정** — `SUPPORT_CATALOG_ANSWER_ENABLED`(비밀 아님, 기본·빈 값 `false`). `SUPPORT_AI_ENABLED=true`일 때만 뜻이 있다. 새 Vault 비밀은 없다. 동작 정본은 `support-conversation-guide.md` "공개 상품 답변"이다.
- **켜는 순서**
  1. **DDL (support-service 배포 전 필수)** — `service/support-service/src/test/resources/ddl/support-message-catalog-evidence.sql`을 UTF-8 · `psql -v ON_ERROR_STOP=1 -f`로 적용한다. 선행은 배송 답변 DDL이다. 신규 환경은 `ddl/support-schema.sql`을 쓴다.
     기존 행은 두 칸이 NULL이다. 기능이 꺼져 있어도 메시지 조회가 새 칸을 읽으므로 앱을 먼저 올리면 기존 상담이 실패한다. 제약을 더할 때 `support_message` 전체를 검사하는 동안 이 테이블의 읽기와 쓰기가 멈추므로 상담이 적은 시간에 적용한다.
     잠금을 5초(`lock_timeout`) 안에 얻지 못하면 전체가 롤백되고 끝난다. 아무것도 바뀌지 않았으므로 같은 스크립트를 다시 실행한다.
     **dev도 새 앱을 띄우기 전에 적용한다.** dev는 `ddl-auto=update`라 앱이 먼저 뜨면 칸만 만들고, 그 뒤에는 이 스크립트가 이미 있는 칸 때문에 실패한다.
  2. **support-service 전 인스턴스 배포** (스위치는 끈 채로). 이전 버전이 남아 있으면 그 인스턴스는 새 답변을 이력에서 숨기고 실시간 이벤트를 버린다.
  3. **operations-service** — `OPERATIONS_AI_SUPPORT_ALLOWED_FEATURES=support-faq,support-catalog`로 재기동한다. 빠뜨리고 켜면 예약이 거절되어 상품 질문이 모두 상담원 큐로 간다.
  4. **고객 글 전송 확인 (사람이 확인)** — 켜면 상품을 명시한 고객 글이 마스킹된 본문으로 외부 AI 공급자에게 나간다. 지금까지는 FAQ 제목만 나갔다. 자유 글 속 이름·주소는 마스킹이 다 잡지 못한다. 고객 고지와 처리 위탁이 이 전송을 포함하는지 담당자가 확인한 뒤 켠다.
  5. **스위치** — 게시 FAQ 응답과 같은 공급자 설정(`SUPPORT_AI_PROVIDER=openai`, `AI_OPENAI_API_KEY`, `AI_OPENAI_MODEL`)을 확인하고 `SUPPORT_CATALOG_ANSWER_ENABLED=true`로 재기동한다. 단일 전송은 OpenAI만 지원하므로 다른 공급자면 모든 상품 질문이 모델 실패로 이관된다.
     `ai.features.support-catalog`의 `max-tokens`가 64를 넘거나 `prompt-version`이 없으면 기동하지 않는다.
- **켠 뒤 확인** — 상담원 큐(`AI_FAILURE`)와 `Support catalog` 경고 로그(예외 종류만 남는다). 답할 수 없는 상품 질문도 이관되므로 상담원이 없는 환경에서는 켜지 않는다.
  상품명이나 옵션에 배송·할인·무료 같은 말이 있으면 그 상품 질문은 늘 이관된다. ID가 17자리보다 짧은 상품(2026-01-28 무렵 이전 등록)은 이 답변 대상이 아니다.
- **한계** — 어드민의 AI 비용·AI 응답 실패 지표는 `support-faq`만 센다. `support-catalog` 호출은 월 한도와 원장(`operations.ai_usage_call.feature`)에는 잡히므로 비용은 원장에서 본다.
  한 턴은 모델 최대 5.5초와 공개 조회 3회(각 최대 약 2초)가 이어진다. 둘 다 느리면 고객 POST가 게이트웨이 시간 제한을 넘길 수 있다. 그래도 턴은 끝까지 진행되어 답변이나 이관이 이력에 남는다.
- **롤백** — 스위치만 끄면 새 답변이 멈추고 상품 질문은 기존 FAQ 경로로 돌아간다. 저장된 답변은 이력에 남는다. 이전 버전으로 되돌릴 때는 스위치를 먼저 끄고 추가한 칸은 유지한다. 이전 버전에서는 저장된 상품 답변이 고객 이력에 보이지 않는다.

### FAQ 판정 AI 장애 시 안전 이관 (#471)

- 운영 DDL 은 없다. `SUPPORT_FAQ_DECISION_FAILURE_HANDOFF_ENABLED`(비밀 아님)는 기본 `true`(빈 값도 `true`)다. FAQ 판정 AI 가 실패하면 상담원 대기(AI_FAILURE)로 넘긴다.
  사용 한도 초과(`BUDGET_EXCEEDED`)는 제외하고 고정 안내를 준다. `false` 면 모든 실패에 고정 안내만 준다.
- 공급자 장애가 길거나 API 키 · 모델 설정이 틀려(`UNAUTHORIZED` · `REJECTED`) 모든 호출이 실패하면, 그동안의 FAQ 턴(정확한 FAQ 후보가 있는 질문)이 상담원 큐로 들어간다.
  상담원이 없는 환경이면 배포 전에 `false` 로 두고, AI 설정을 바꾼 뒤에는 상담원 큐와 AI 실패율 지표를 확인한다.
- 이전 support-service 로 되돌리면 판정 실패는 다시 고정 안내만 준다. 이미 이관된 대화는 그대로 대기열에 남는다.

### 운영자 AI 답변 피드백 어드민 API (#472)

- **DDL 필요 (플래그를 켜기 전, 운영)** — `service/support-service/src/test/resources/ddl/support-cs-message-feedback.sql`을 UTF-8 · `psql -v ON_ERROR_STOP=1 -f`로 실행한다(preflight `to_regclass` 가 null 이어야 한다). 새 테이블 하나만 만들고 기존 행 · 제약은 바꾸지 않는다. dev 는 `ddl-auto=update` 가 만든다.
- **설정** — `SUPPORT_AI_FEEDBACK_ENABLED`(비밀 아님, 기본 `false`). 꺼져 있으면 네 어드민 경로가 등록되지 않아 404 다. 위 DDL 적용을 확인한 뒤 `true` 로 둔다 — 테이블 없이 켜면 등록 · 목록 · 집계와 답변이 있는 AI 답변 목록이 모두 저장소 오류(읽기는 503 `SUPPORT_504`)다. Vault 비밀은 없다.
- **FE 계약** — 어드민 경로 4개와 오류 `SUPPORT_030`(404) · `SUPPORT_031`(409) · `SUPPORT_125`~`129`(400) · `SUPPORT_504`(503). 등록 대상 AI 메시지 아이디는 `GET /api/v1/admin/support/conversations/{conversationId}/ai-answers?cursor=0&size=20`(CS_READ)의 `answers[].messageId` 로 얻고, 같은 응답의 `sourceCustomerMessageId` 로 고객 메시지 옆에 놓으며 `myFeedback` 으로 본인 피드백을 표시한다. 이 경로의 커서 · 크기 · 대화 없음 오류는 어드민 메시지 목록과 같은 `SUPPORT_114` · `SUPPORT_115`(400) · `SUPPORT_010`(404)이다. 정본은 `support-conversation-guide.md` "운영자 피드백 어드민 API". 메모 입력 상한은 500자다.
- **롤백** — 플래그를 끄면 경로만 사라지고 저장된 피드백은 남는다. 테이블은 되돌리지 않는다.

### 상담 재문의율 관측 (#472)

- **DDL 없음 · Vault 비밀 없음.** 기존 상담 · 비회원 세션 테이블을 조회 시점에 읽는다.
- **설정** — `SUPPORT_METRICS_RECONTACT_ENABLED`(기본 `false`) · `SUPPORT_METRICS_RECONTACT_OBSERVATION_DAYS`(기본 `7`, 1~30 — 벗어나면 기동하지 않는다). 둘 다 compose 가 넘긴다.
- **켜는 순서** — 꺼져 있으면 `recontact.status=DISABLED` 이고 저장소를 읽지 않는다. 켜기 전 아래를 순서대로 확인한다.
  1. **FE 파서가 `recontact` · `recontactRate` 를 받도록 바뀌어 배포된 뒤에 켠다.** 먼저 켜면 지금 FE 파서는 `recontactRate` 가 `null` 이 아닌 날이 하나라도 있으면
     **일별 지표 응답 전체를 거절**한다(비용 · AI 응답 실패 칸까지 안 보인다).
  2. **운영 규모 데이터로 31일 조회의 `EXPLAIN ANALYZE` 또는 응답 시간을 확인한다** — 운영 복제본(또는 같은 규모 스테이징)에서 `from`~`to` 31일 · 관측이 끝난 날 최대 31개로
     `GET /api/v1/admin/support/metrics` 를 불러 응답 시간을 재고, 느리면 재문의 후보 조회(`ConversationMetricsReadAdapter.findRecontactCandidates`)의 `EXPLAIN ANALYZE` 로 인덱스 사용을 본다.
  3. `SUPPORT_METRICS_RECONTACT_ENABLED=true` 로 두고 재기동한다. 기본 N = 7 에서는 비회원 종료가 모두 `excludedGuestTerminalCount` 로 빠진다(회원 기준 재문의율).
- **비용** — 켜면 지표 조회 한 번에 관측이 끝난 날마다 짧은 읽기 트랜잭션이 하나씩(최대 31개, 순차) 열린다(`support-conversation-guide.md` "어드민 일별 지표 조회").
- **롤백** — 설정만 끄면 된다. 저장하는 값이 없다.

### AI 자동 해결률 (#1783)

- **DDL 없음 · Vault 비밀 없음.** 고객 해결 확인은 기존 전이 기록에 남고, 비율은 조회 시점에 계산한다.
- **설정** — `SUPPORT_METRICS_AUTOMATIC_RESOLUTION_EVIDENCE_FROM`(서울 날짜 `yyyy-MM-dd`, 기본 빈 값 = 꺼짐). 관측 창은 `SUPPORT_METRICS_RECONTACT_OBSERVATION_DAYS` 를 같이 쓴다.
- **켜는 순서** — 비어 있으면 `automaticResolution.status=DISABLED` · `automaticResolutionRate=null` 이고 저장소를 읽지 않는다.
  1. 스토어프론트에 해결 확인 버튼(`POST /api/v1/support/conversations/{id}/resolve`)을 배포한다.
  2. 어드민 FE 파서가 `null` 이 아닌 `automaticResolutionRate` 를 받도록 배포한다. 먼저 켜면 지금 파서는 **일별 지표 응답 전체를 거절**한다.
  3. 버튼 배포 뒤 첫 온전한 서울 날짜로 설정하고 재기동한다. 더 이른 날짜를 넣으면 확인할 방법이 없던 날이 0% 로 보인다.
- **비용** — 관측이 끝난 날마다 짧은 읽기 트랜잭션이 하나씩 더 열린다. 재문의 관측과 함께 켜면 31일 조회에 최대 62개다. 켜기 전 운영 규모에서 응답 시간을 잰다.
- **롤백** — 설정만 비우면 된다.

### 고객 상담 실시간 연결 (#470 PR-1a · PR-1b)

- **DDL 없음.** Redis 키 `support:ws-ticket:*`(60초) · 채널 `support:events:conversation` 만 쓴다.
- **설정** — `SUPPORT_STREAM_ALLOWED_ORIGINS`(비밀 아님, 게이트웨이 `GATEWAY_CORS_ALLOWED_ORIGINS` 와 같은 스토어프론트 Origin 을 콤마로). 비면 브라우저 연결을 모두 거절한다.
  `SUPPORT_STREAM_RELAY_ENABLED`(기본 `false`) — **support 를 두 대 이상 띄우기 전에 `true`** 로 둔다. 한 대일 때는 꺼도 된다.
- **확인** — 게이트웨이 `/ws/v1/support/**` 가 support 로 가는지(WebSocket Upgrade 를 앞단 프록시가 넘기는지), 연결 뒤 `subscribe` 에 `snapshot` 이 오는지.
- **롤백** — 앱만 되돌린다. 남는 티켓은 60초 뒤 사라진다. 상세 계약은 `support-conversation-guide.md` "실시간 연결".

### 결제 후 취소 클레임 배포 (#16 PR-2a)

`claim`에 결제 후 취소(CANCELLATION) 유형 · 환불/복원 상태 · 재시도 칸(`payment_id`, `attempt_count`, `next_attempt_at`, `failure_code`)을 더한다.
ALTER 는 두 단계다. 정본은 `ClaimEntity` · `ClaimItemEntity`와 PostgreSQL 스냅숏 `ddl/order-schema.sql`이다.

1. **preflight · 1단계 (배포 전)** — `service/order-service/src/test/resources/ddl/claim-cancellation.sql`을 `psql -v ON_ERROR_STOP=1 -f`로 UTF-8 실행한다.
   - 첫 SELECT 는 읽기 전용 preflight 다. enum check 의 기본 이름 3개(`claim | claim_status_check`, `claim | claim_type_check`, `claim_item | claim_item_reason_check`)가
     정확히 나와야 한다. 하나라도 빠지거나 다르면 멈추고 실제 이름(`\d orders.claim`)으로 스크립트를 고친다. `IF EXISTS` 로 건너뛰지 않는다.
   - 이어지는 ALTER 는 `lock_timeout = 5s`의 한 트랜잭션이다 — 열 4개(`attempt_count`는 `NOT NULL DEFAULT 0`), enum check 3개 교체,
     `ck_claim_attempt_count_non_negative` · `ck_claim_cancellation_payment` · `ck_claim_payment_cancellation_only` · `ck_claim_cancellation_next_attempt` ·
     `ck_claim_cancellation_failure_code`, 인덱스 `idx_claim_type_next_attempt_at_id`, comment.
   - 기존 반품 행은 그대로이고(`attempt_count = 0`, 나머지 null) 새 check 를 모두 통과한다.
2. **앱 배포** — 모든 order 인스턴스를 새 코드로 교체한다. 롤링 중 이전 앱의 반품 INSERT 는 `attempt_count` DEFAULT 0 으로 받는다.
3. **2단계 (배포 후 정리)** — 이전 앱이 하나도 남지 않은 뒤 `ddl/claim-cancellation-cleanup.sql`로 `attempt_count`의 DEFAULT 를 지운다. 이 뒤로 스냅숏과 같다.

**dev 포함 모든 환경에서 새 앱 기동 전에 1단계를 적용한다.** dev 의 `ddl-auto=update`는 새 열만 만들고 enum check · ck 제약은 바꾸지 않는다 —
먼저 기동하면 새 상태 · 유형 행이 옛 check 에 막히거나 제약이 빠진 채 남는다.
PR-2a-1 배포만으로는 고객 결제 후 취소가 열리지 않는다. PR-2a-2(스키마 변경 없음 — 위 1단계가 먼저 적용돼 있어야 한다)도 **결제 후 취소를 재시도 스케줄러에 묶는다** —
`order.cancellation.retry.enabled`(기본 false)가 꺼진 동안 결제 완료 · 상품 준비중 주문의 고객 취소는 503 `ORDER_035` 이고 `cancelable` 도 false 다(결제 전 취소는 그대로).
dev 는 `application-dev.yml` 에서 켠다. 운영은 결제 게이트(`payment.enabled`)를 열 때 함께 켠다(§ 결제 → 주문 반영 켜는 순서 ⑦ · ⑧).
스케줄링 스레드는 3개(`spring.task.scheduling.pool.size`)다 — 재시도 배치(원격 호출)가 미결제 만료 · 자동 구매 확정을 막지 않게.

`ClaimCancellationSchemaUpgradePostgresTest`는 동결 7c5c0a6f 스냅숏 + C2b ALTER 에 반품 행을 넣고 1단계 → 이전 앱 모양 INSERT → 2단계를 적용한 뒤,
새 매핑 validate 와 claim · claim_item 의 열 · 제약 · 인덱스 · comment 가 새 스냅숏으로 만든 DB 와 같은지 본다.

### 시스템 알림 수신자 조회 배포 (#477 A1)

auth 배포 전에 `idx_member_role_deactivated_at_id`(`auth.member(role, deactivated_at, id)`)를 적용한다.
정본은 엔티티와 Hibernate PostgreSQL17 생성 스냅숏(`service/auth-service/src/test/resources/ddl/auth-schema.sql`)이며,
테스트 스냅숏의 일반 `CREATE INDEX`는 작은 테스트 DB용이다. 운영의 큰 회원 테이블에서는 DDL 담당자가 쓰기 차단 시간을 고려해
`CREATE INDEX CONCURRENTLY idx_member_role_deactivated_at_id ON auth.member (role, deactivated_at, id)`를 **트랜잭션 밖에서** 실행한다.
실행 전 같은 이름의 인덱스 정의와 `pg_index.indisvalid`를 확인한다. 실패가 남긴 INVALID 인덱스는 쓰지 못하므로,
정확한 schema/name을 확인해 `DROP INDEX CONCURRENTLY auth.idx_member_role_deactivated_at_id`를 트랜잭션 밖에서 실행한 뒤 다시 생성한다.
`IF NOT EXISTS`만으로 잘못된 정의/INVALID를 성공으로 간주하지 않는다. 생성 후 정의·valid 여부를 다시 확인한다.
기존 PK/이메일 UNIQUE는 제거하지 않으며, 데이터 이관 · 새 Vault 키 · Gateway 라우트 변경은 없다.
auth를 먼저 배포하고 서비스 토큰의 audience=auth-service / 호출자 operations-service로 내부 조회를 점검한다.
A1에는 operations 호출 어댑터 · DLT consumer가 없으므로 기존 작업/알림 동작은 그대로이며, 이상 알림 활성화는 후속 배포에서 다룬다.

### 소셜 로그인 활성화 (#5)

auth 배포 compose만 소셜 키를 전달한다. 기본은 전체/제공자 플래그 모두 false다.
Vault에 활성 제공자의 CLIENT_ID · CLIENT_SECRET과 고정 REDIRECT_URI를 준비한 뒤 AUTH_SOCIAL_ENABLED와 해당 LOGIN_ENABLED를 함께 켠다.
활성 제공자의 값이 비었거나 미해결 플레이스홀더, 허용하지 않는 redirect URI이면 auth가 기동하지 않는다.
redirect URI는 제공자 콘솔과 정확히 일치해야 한다. HTTPS가 기본이며 로컬 개발만 loopback HTTP를 허용한다.
Kakao는 콘솔에서 Client Secret 사용을 활성화해야 한다. 클라이언트 비밀은 auth에만 전달하며 FE에는 전달하지 않는다.
운영 적용 전에 PR의 Hibernate 생성 DDL 중 auth.social_identity 테이블·제약·인덱스를 적용한다. 기본 ddl-auto=none이므로 자동 생성되지 않는다.

**켜기 전 선행 조건 (#1894)** — `auth.member.password_enabled` 를 아래 순서로 준비한다. SQL · 점검 · 되돌리기는 `api-design-guide.md` "#1894 운영 DDL" 이 정본이다.
1. 운영 DDL 적용. **새 버전보다 반드시 먼저다** — 칸이 없으면 회원 조회가 모두 실패해 로그인 전체가 멈춘다.
2. 사전 점검 → 백필. 두 기준이 어긋나는 회원은 사람이 판정한다.
3. auth **모든 인스턴스**를 새 버전으로 교체.
4. 사전 점검을 다시 돌리고, 섞여 있던 동안 옛 버전으로 소셜 가입한 회원이 있으면 백필을 한 번 더 실행.
5. 1~4가 끝난 뒤에만 `AUTH_SOCIAL_ENABLED` 와 `AUTH_CUSTOMER_PASSWORD_RESET_ENABLED` 를 함께 켤 수 있다. 먼저 하나만 켤 때도 조건은 같다.

기존 일반 계정의 연결(#355)과 해제(#1895)는 추가로 `AUTH_LOGIN_GUARD_ENABLED=true`와 Vault의 `AUTH_LOGIN_GUARD_HASH_KEY`(base64 32바이트 이상)가 필요하다.
compose는 기본 false를 유지한다. 끄면 기존 로그인은 유지되지만 연결 시작과 해제는 503 `AUTH_060`으로 차단한다.
켜면 동일 이메일의 LOGIN 카운터를 비밀번호 재인증 전 기록하며 저장소 장애 시 연결과 해제를 차단한다. 기존 일반 로그인·가입 제한 흐름 연결은 #66 범위다.
기존 데이터의 회원·제공자 중복 사전 점검 후 `uk_social_identity_member_id_provider`도 추가한다 (`api-design-guide.md` #355 운영 DDL).
연결 해제는 `AUTH_SOCIAL_ENABLED` 와 무관하게 동작한다. 해제만을 위한 새 플래그 · Vault 비밀 · DDL 은 없다. 다만 이 버전도 #1894 DDL(`api-design-guide.md`)이 먼저 적용돼 있어야 한다.
**auth 인스턴스를 모두 교체한 뒤** 화면(#1896)을 배포한다. 회원 폐기 시각을 모르는 옛 인스턴스가 남아 있으면 해제한 뒤에도 그 인스턴스에서 기존 refresh 가 계속 갱신된다.

### 고객 비밀번호 재설정 활성화 (#1879)

기본은 꺼짐이고 새 Vault 비밀은 없다. **운영 DDL 과 백필이 있다(#1894)** — 위 소셜 로그인 활성화의 선행 조건 1~4를 마친 뒤에 켠다.
옛 인스턴스는 회원 전체 refresh 폐기를 확인하지 않고, 소셜 전용 계정도 재설정하며 소셜 연결을 남긴다. 한 대라도 남아 있으면 켜지 않는다.
필요한 값과 켜는 순서 · 확인 항목은 [고객 재설정 문서](../service/auth-service/docs/customer-password-reset.md)의 `켜는 순서`를 따른다. 끄면 두 API 가 503 `AUTH_068` 이다.

### 결제 outbox 관측 알림 활성화 (#477 A3b)

auth A1 활성 관리자 API와 payment A3a 관측 API(PR #548)를 먼저 배포하고 기존 internal 서비스 토큰으로 operations의 호출 권한을 확인한다. Hibernate 생성 operations DDL 스냅숏의 `operations.outbox_alert_state` 신규 테이블과 제약을 사람이 먼저 적용한다(`ddl-auto=none`). 실제 operations 배포 프로세스에 `PAYMENT_OUTBOX_ALERT_ENABLED=true`를 주입한다. 저장소에 operations compose 서비스 정의는 없으며 새 Vault 비밀도 없다. messaging 플래그와 독립적으로 켤 수 있다. 초기 1분/간격 1분·임계 5분·반복 억제 1시간·신선도 30초·락 2분과 실패/해소 의미는 [anomaly-notifications.md](anomaly-notifications.md)를 따른다.

### 주문 outbox 상태 스키마 호환 (#477)

1. `ORDER_OUTBOX_ALERT_ENABLED=false`를 유지한다. 새 operations 배포 전에 기존 PostgreSQL 17의
   `operations.outbox_alert_state`에 [ORDER 허용 DDL](../service/operations-service/src/test/resources/ddl/operations-order-outbox-alert-source.sql)을
   권한 있는 운영자가 `psql -v ON_ERROR_STOP=1 -f`로 적용한다. 운영 `ddl-auto=none`을 유지한다. dev/local의 기존 테이블도 같은 문안으로 바꾼다.
2. DDL은 이름 있는 CHECK를 기존 네 키와 `ORDER` 허용으로 원자적으로 교체한다. 테이블에는 행을 추가하거나 갱신하지 않는다.
   `ACCESS EXCLUSIVE` 잠금 대기 한도는 2초, 문장 한도는 30초다. 실패하면 트랜잭션을 롤백하고 원인을 확인한 뒤 같은 파일로 다시 시도할 수 있다.
3. 기존 operations는 저장 키를 문자열로 매핑하고 기존 키만 조회한다. 확장한 CHECK에서 구버전 PAYMENT 처리와 새 앱이 공존할 수 있다.
   앱을 롤백할 때는 확장 CHECK와 상태 행을 유지한다. `ORDER` 행이 있으면 이전 CHECK로 좁히는 작업은 검증에 실패하므로 자동 역이관이나 행 삭제를 하지 않는다.
4. 현재 운영의 읽기·수집 게이트는 모두 OFF로 유지한다. 새 loop를 별도 승인해 사용할 때는 #1344 order 원천과 auth 수신자 조회, #1362 ORDER CHECK가 선행된다.
   `ORDER_OUTBOX_ALERT_ENABLED`와 `ORDER_OUTBOX_ALERT_COLLECTION_ENABLED`는 각각 원천 읽기와 주기 수집을 제어한다. 읽기만 켜면 주기 수집과 SSE 실행기는 등록되지 않는다.
5. 두 게이트를 켤 환경은 아래 값을 명시해야 한다. 범위는 기존 결제 outbox 수집에서 사용하던 입력 제한이다. 결제 운영값을 주문에 상속하지 않는다.

   | 환경 변수 | 입력 |
   | --- | --- |
   | `ORDER_OUTBOX_ALERT_THRESHOLD` | 정체 기준, 1s~1d |
   | `ORDER_OUTBOX_ALERT_SUPPRESSION` | 재알림 억제, 1s~7d |
   | `ORDER_OUTBOX_ALERT_MAX_OBSERVATION_AGE` | 최대 표본 나이, 1s~5m |
   | `ORDER_OUTBOX_ALERT_INITIAL_DELAY` | 최초 실행 지연, 1s~1d |
   | `ORDER_OUTBOX_ALERT_FIXED_DELAY` | 실행 종료 뒤 간격, 1s~1h |
   | `ORDER_OUTBOX_ALERT_LOCK_AT_MOST` | 수집 락 리스, 1s~10m |
   | `ORDER_OUTBOX_ALERT_STALLED_SEVERITY` | 정체 심각도, `WARNING` 또는 `CRITICAL` |

   락 리스는 최대 11페이지 수신자 조회, 원천 HTTP, DB 트랜잭션을 포함한 전체 수집 시간을 고려해 정한다. 리스 만료 뒤에는 수집이 겹칠 수 있다.
   누락·잘못된 값이 있으면 두 게이트가 켜진 애플리케이션의 설정 바인딩이 실패한다. 주기 수집만 끄거나 앱을 롤백할 때 기존 `ORDER` 행과 CHECK는 유지한다.

### 결제 반영 재고 복원 이상 알림 활성화 (#808)

1. order 관측 API(`GET /internal/v1/payment-restorations/observation`, PR #814)가 배포돼 있고 operations 서비스 토큰으로 200 인지 확인한다.
2. operations 운영 DDL — `operations.outbox_alert_state` 의 원천 CHECK `ck_outbox_alert_state_source` 를 `PAYMENT` · `RESTORE_AGING` · `RESTORE_HELD`
   허용으로 교체한다(문장은 #808 ② PR 본문 "운영 DDL", `ddl-auto=none` 은 바꾸지 않는다). 기존 PAYMENT 행은 그대로 통과한다. DDL 을 먼저 적용한 뒤 새 operations 를 배포한다. 거꾸로 하면 첫 관측의 INSERT 가 CHECK 위반으로 실패하고(상태 보존 · WARN) 알림이 나가지 않는다.
3. 실제 operations 배포 프로세스에 `ORDER_RESTORATION_ALERT_ENABLED=true` 를 주입한다. 새 Vault 비밀 · compose 변경은 없다. messaging · 결제 outbox 알림과 독립이다.
4. 저장된 알림 목록과 WARN(`Payment restoration observation ...`)을 확인한다. 끌 때는 플래그만 끈다 — 상태 행은 남겨 둔다(다시 켜면 첫 관측부터 워터마크를 이어 간다).
   기본값(임계 30분 · 억제 1시간 · 신선도 30초 · 락 2분)과 판정 의미는 [anomaly-notifications.md](anomaly-notifications.md) "결제 반영 재고 복원 이상 알림".

### 환불 기록 연속 실패 관측 배포 (#727 PR-A)

1. order 운영 DDL — 새 테이블 `orders.claim_refund_recording_failure`(클레임당 1행, CHECK `ck_claim_refund_recording_failure_count_positive`)를 **새 order 배포 전에**
   만든다(`service/order-service/src/test/resources/ddl/claim-refund-recording-failure.sql` 을 `psql -v ON_ERROR_STOP=1 -f` 로 1회, #727 PR-A 본문 "운영 DDL" 과 같다.
   업그레이드 시험이 #17 B2c 뒤에 이 파일을 적용해 엔티티 검증을 통과하는지 본다. `ddl-auto=validate` 라 테이블이 없으면 기동하지 않는다).
2. 설정은 `order.claim-refund-recording-alert.threshold`(기본 3, 2~100) 하나다. 새 Vault 비밀 · 환경 변수 · compose 변경은 없고 기능 플래그도 없다 — 재시도 스케줄러
   (`order.cancellation.retry.enabled`)가 켜진 환경에서만 기록이 쌓인다.
3. 확인: 연속 실패가 기준에 닿으면 order ERROR `claim refund recording keeps failing, operator check needed` 가 한 번 남는다. 대응은 `order-flow-guide.md` §5
   "환불 기록 연속 실패 경보" — payment 성공 원장과 주문 상태를 대조한다. operations 관측 API(`api-design-guide.md` §1-5b)를 읽는 알림은 아래 "환불 기록 연속 실패 이상 알림 활성화"로 켠다.
4. 롤백: 이전 order 로 되돌려도 테이블은 남겨 둔다(읽지 않을 뿐이다).

### 환불 기록 연속 실패 이상 알림 활성화 (#727 PR-B)

1. 위 PR-A 의 order 관측 API(`GET /internal/v1/claim-refund-recordings/observation`)가 배포돼 있고 operations 서비스 토큰으로 200 인지 확인한다.
2. operations 운영 DDL — `operations.outbox_alert_state` 의 원천 CHECK `ck_outbox_alert_state_source` 를 `PAYMENT` · `RESTORE_AGING` · `RESTORE_HELD` ·
   `REFUND_RECORDING` 허용으로 교체한다(문장은 #727 PR-B 본문 "운영 DDL", `ddl-auto=none` 은 바꾸지 않는다). 기존 행은 그대로 통과한다. DDL 을 먼저 적용한 뒤
   새 operations 를 배포한다. 거꾸로 하면 첫 관측의 INSERT 가 CHECK 위반으로 실패하고(상태 보존 · WARN) 알림이 나가지 않는다.
3. 실제 operations 배포 프로세스에 `REFUND_RECORDING_ALERT_ENABLED=true` 를 주입한다. 새 Vault 비밀 · compose 변경은 없다. messaging · 다른 이상 알림과 독립이다.
4. 저장된 알림 목록과 WARN(`Refund recording observation ...`)을 확인한다. 끌 때는 플래그만 끈다 — 상태 행은 남겨 둔다.
   기본값(억제 1시간 · 신선도 30초 · 락 2분)과 판정 의미는 [anomaly-notifications.md](anomaly-notifications.md) "환불 기록 연속 실패 이상 알림".

### 마케팅 발송 예약 활성화 (#230 PR-C1)

기본 OFF(`MARKETING_DELIVERY_ENABLED=false`) — 트리거 컨슈머를 만들지 않고, 예약된 실행 작업도 보내지 않고 실패로 끝낸다. **발송 채널 연동(C3) 전에는 켜지 않는다** —
켜도 스텁 채널이 받기만 하고(`STUB_ACCEPTED`, 지표 `marketing.delivery.stub.accepted`) 고객에게 나가는 것은 없다.
순서: ① 운영 DDL(`operations.marketing_delivery`, PR 본문) 적용 → ② 토픽 `order.marketing-trigger` · `product.marketing-trigger` 생성(topics.txt) →
③ operations 배포(게이트 OFF) → ④ C3 채널 연동 뒤 `MARKETING_DELIVERY_ZONE`(매장 시간대) · 야간 창(`MARKETING_DELIVERY_QUIET_START/END`, 기본 21:00~08:00) 확인 →
⑤ `MARKETING_DELIVERY_ENABLED=true`. 끄면 컨슈머가 멈추고 남은 예약은 보내지 않는다.
회원별 발송 빈도 제한(#230, 기본 OFF)은 운영 인덱스 `idx_marketing_delivery_member_id_finished_at` 를 `CREATE INDEX CONCURRENTLY` 로 먼저 적용한 뒤
`MARKETING_FREQUENCY_CAP_MAX_COUNT` · `MARKETING_FREQUENCY_CAP_WINDOW` 를 **함께** 넣는다(하나만 넣으면 기동 실패, [marketing-consent-guide.md](marketing-consent-guide.md) "회원별 발송 빈도 제한").

어드민 캠페인 관리(#230)는 위 게이트와 별개다. 운영 DDL(`operations.marketing_campaign` — 스냅숏 `ddl/operations-schema.sql` 의 `create table` · 제약 · 주석, PR 본문)을 먼저 적용하고 operations 를 배포한다.
신규 테이블 하나라 기존 테이블을 바꾸지 않는다. DDL 전에 배포하면 `/api/v1/admin/campaigns` 의 목록 · 상세 · 발송 이력 · 쓰기가 500 이고, 게이트가 켜져 있으면 새 예약도 진행 중 캠페인을 읽지 못해 실패한다(아래 귀속).
수신자 미리보기와 예약된 작업의 실행은 이 테이블을 읽지 않는다. DDL 을 적용하면 재기동 없이 회복된다. 롤백은 이전 버전 배포로 충분하며 테이블은 남겨도 무해하다. 새 비밀 · 환경 변수는 없다.

**예약의 캠페인 귀속(#230) DDL 은 새 operations 배포 전에 반드시 적용한다.** 순서: ① 위 `operations.marketing_campaign` 적용 확인 → ② `ddl/marketing-delivery-campaign.sql` 적용 → ③ operations 배포.
②는 `operations.marketing_delivery` 에 nullable `campaign_id` 와 코멘트를 트랜잭션으로 더하고, 인덱스는 그 뒤 트랜잭션 밖에서 `CREATE INDEX CONCURRENTLY` 로 만든다(실패해 INVALID 로 남으면 `DROP INDEX CONCURRENTLY` 뒤 다시 만든다).
`psql -v ON_ERROR_STOP=1 -f` 로 적용한다. 칸 추가는 락을 5초까지만 기다리고, 넘으면 실패하므로 다시 실행한다. 배포 전에 `campaign_id` 칸이 있고
새 인덱스의 `pg_index.indisvalid` 가 true 인지 확인한다 — `if not exists` 는 INVALID 인덱스가 남아 있어도 성공으로 끝난다.
구버전은 이 칸을 모르고 null 로 저장하므로 먼저 적용해도 동작이 같다. 기존 예약은 null 로 두고 보정하지 않는다. `marketing_delivery` 를 이 버전의 스냅숏으로 처음 만드는 환경은 칸과 인덱스가 이미 들어 있어 ②가 필요 없다.

- **거꾸로 하면 예약을 읽고 저장하는 SQL 이 모두 실패한다.** 운영은 `ddl-auto: none` 이라 기동은 성공한다 — 기동과 헬스 체크로 확인되지 않으니 배포 전에 칸이 있는지 직접 본다.
- 트리거는 재시도 뒤 DLT 로 간다. 이미 예약된 발송 작업은 예약을 읽지 못해 시도(3회)가 다하면 작업은 `FAILED`, 예약은 `SCHEDULED` 로 남는다.
  DDL 을 적용하면 DLT 는 보존 기간(7일) 안에 재전송하면 회복되지만 `FAILED` 작업을 다시 실행하는 경로는 없다.
- 게이트가 꺼져 있고 예약이 한 건도 없으면 캠페인별 발송 이력(`GET /api/v1/admin/campaigns/{campaignId}/deliveries`)로 등록된 캠페인을 올바른 기간으로 조회할 때의 500 으로만 드러난다.
  캠페인이 없으면 404 라 드러나지 않으므로 응답으로 판단하지 말고, 게이트를 켜기 전에 ②를 직접 확인한다.
- 롤백은 앱만 이전 버전으로 되돌린다. 칸과 인덱스는 남겨 둔다 — 지우면 이미 기록한 귀속을 잃는다.

### 품절 임박 정기 점검 활성화 (#229 PR-3a · PR-3b)

operations 스키마 스냅숏(`ddl/operations-schema.sql`)에서 신규 `operations.low_stock_alert_state`(점검 워터마크 단일 행, `source='PRODUCT'`)와
`operations.low_stock_alert_sku`(알린 SKU 추적, 보조 인덱스 없음)의 `create table` · 제약 · 주석만 사람이 먼저 적용한다(`ddl-auto=none`). dev 는 `update` 가 만든다.

순서: ① 운영 DDL 적용 → ② 새 operations 를 모든 인스턴스에 배포(게이트 OFF 그대로) → ③ operations 프로세스에 `LOW_STOCK_ALERT_ENABLED=true` 주입 후 재기동.
게이트가 꺼져 있으면 스케줄러 · 전용 스레드가 생기지 않아 테이블을 쓰는 코드가 실행되지 않는다. 롤백은 게이트 OFF 이며 테이블 · 추적 행은 남겨도 무해하다.
선행 조건은 product PR-2 internal API(`GET /internal/v1/stocks/low`, operations 서비스 토큰 허용)와 auth 수신자 API 배포다. 락은 기존 `operations.shedlock` 테이블을
이름 `operations-low-stock-alert` 로 같이 쓴다. 나머지 설정 키(`operations.notifications.low-stock-alert.*` — 2m · 10m · 20페이지 · 6h · 7d · 5m)는
application.yml 기본값을 쓰고 범위는 [stock-alert-guide.md](stock-alert-guide.md) 표를 따른다. 새 Vault 비밀 · FE 계약 변경은 없다.

### 상담 장기 미수락 재알림 활성화 (#471 PR-2b)

**새 DDL · Vault 비밀 · 토픽 없음** — 이관 알림(#471-B2)의 `operations.cs_handoff_alert_window` 와 기존 `operations.shedlock`(락 이름 `operations-cs-handoff-reminder`)을 쓴다.
환경 변수는 `OPERATIONS_CS_HANDOFF_REMINDER_ENABLED`(기본 `false`, 비밀 아님) 하나다. 나머지 키(`operations.notifications.cs-handoff-alert.reminder.*` — 30m · 3회 · 3d · 2m · 5m ·
100 · 10페이지 · 5m)는 application.yml 기본값을 쓰고 범위는 [상담 가이드](support-conversation-guide.md) "장기 미수락 재알림 — operations" 표를 따른다.

순서: ① operations 운영 DDL(`operations-cs-handoff-alert.sql`) 적용 — 이관 알림을 이미 켠 환경은 끝나 있다 ② support 장기 미수락 관측 API(`GET /internal/v1/support/handoff-observations`,
operations 서비스 토큰 허용)를 배포한다 — 없으면 주기마다 404 로 관측 실패(`reason=observation`) WARN 만 남는다 ③ 새 operations 를 모든 인스턴스에 배포(게이트 OFF 그대로)
④ `OPERATIONS_CS_HANDOFF_ALERT_ENABLED=true` 인 환경에서 `OPERATIONS_CS_HANDOFF_REMINDER_ENABLED=true` 를 넣고 재기동한다. 이관 알림 게이트가 꺼져 있으면 재알림도 돌지 않는다.
상담 영업시간(support `STORE_SUPPORT_BUSINESS_HOURS_*`)을 켜 두면 영업시간 밖에는 관측이 빈 목록이라 밤사이 재알림이 없다 — 꺼져 있으면 시각과 무관하게 알린다.
`suppression-window` 를 `interval`(기본 30분)보다 길게 둔 환경은 재알림을 켜면 기동하지 않는다 — 둘을 같이 맞춘다.
`give-up-after`(기본 3일)는 `interval × (max-count + 1)` 이상이어야 기동한다(꺼져 있어도 본다). 이관 요청 뒤 이 시간이 지난 대기 대화는 더 알리지 않으므로 방치 대화는 어드민이 종료한다.
롤백은 `OPERATIONS_CS_HANDOFF_REMINDER_ENABLED=false` 재기동이다. 스케줄러 · 전용 스레드가 사라지고 이미 남긴 알림 · 억제 행은 그대로 두어도 무해하다.

### 운영 비서 탐지 결과 테이블 (#224 P1-2)

새 operations 배포 **전에** `service/operations-service/src/test/resources/ddl/operations-assistant-finding.sql` 을 UTF-8로 `psql -v ON_ERROR_STOP=1 -f` 실행한다
(`ddl-auto=none`, dev 는 `update` 가 만든다). 먼저 스크립트의 preflight 조회가 0행인지 본다. 스크립트는 단일 `begin` / `commit` · `lock_timeout 5s` 이며
신규 `operations.assistant_finding`(PK `id`, 유니크 `uk_assistant_finding_type_source_id`, 인덱스 `idx_assistant_finding_status_type_id (status, type, id)`, CHECK 4개 + enum CHECK 2개)과
`operations.assistant_finding_scan`(PK `type`, CHECK `ck_assistant_finding_scan_state` 1개 — 완전 스캔이면 `last_complete_scan_at is not null` 까지 본다)의
`create table` · 인덱스 · 주석만 만든다 — 기존 테이블 · 행은 건드리지 않는다. 정본은
`AssistantFindingEntity` · `AssistantFindingScanEntity` 와 스냅숏 `ddl/operations-schema.sql` 이다. `type` 열에는 CHECK 가 없어 탐지 종류를 더해도 DDL 이 필요 없다.
P1-2 에는 두 테이블을 쓰는 실행 경로가 없다(탐지 스캔 연결은 P1-3, 아래 절 — 플래그 기본 OFF) — 새 Vault 비밀 · FE 계약 변경은 없다. 롤백은 이전 이미지이며 테이블은 남겨도 무해하다.
P1-3 이 쓰는 auth `GET /internal/v1/operator-notification-recipients` 는 auth 배포가 먼저다. 규칙은 [operations-assistant.md](operations-assistant.md) "탐지 결과 저장".

### 운영 비서 미출고 탐지 활성화 (#224 P1-3)

새 DDL 은 없다(P1-2 두 테이블과 기존 `operations.notification` · `operations.shedlock` 을 쓴다). 게이트 두 개가 모두 기본 OFF 라 배포만으로는 아무것도 돌지 않는다 —
`OPERATIONS_ASSISTANT_FINDING_SCAN_ENABLED`(스케줄러 · 전용 스레드 등록)와 `OPERATIONS_ASSISTANT_OVERDUE_FULFILLMENT_ENABLED`(미출고 탐지). 비밀이 아니다.

순서: ① auth 운영자 권한별 수신자 API(`GET /internal/v1/operator-notification-recipients`, #1762)를 모든 auth 인스턴스에 배포 →
② 위 절의 P1-2 운영 DDL(`assistant_finding` · `assistant_finding_scan`) 적용 → ③ 새 operations 를 모든 인스턴스에 배포(게이트 OFF 그대로) →
④ **운영자가** operations 프로세스에 두 값을 `true` 로 주입하고 재기동 → ⑤ 첫 주기(기동 2분 뒤) 로그 `assistant_finding_scan_recorded type=OVERDUE_FULFILLMENT` 와
스캔 행(`operations.assistant_finding_scan`)의 `last_scan_at` · `incomplete_reason` 을 확인한다. 인스턴스가 여럿이면 주기는 인스턴스마다 돌아 같은 10분에
다른 인스턴스의 로그가 `assistant_finding_scan_skipped reason=lock_busy` · `reason=scan_busy` · `reason=stale`(먼저 반영한 스캔보다 늦은 관측 — 아무것도 쓰지 않음)로
남을 수 있다 — 한 인스턴스라도 `recorded` 가 찍히면 정상이다. `assistant_finding_scan_failed reason=unexpected` · `reason=lock` 은 원인 확인이 필요하다.
켜는 것은 운영자가 한다 — 이 PR 은 값을 바꾸지 않는다.
order 원천(`GET /internal/v1/orders/overdue-fulfillment-candidates`)은 이미 배포돼 있어야 한다(operations 서비스 토큰 허용).

①이 빠지면 수신자 조회가 실패해 탐지 결과만 쌓이고 알림은 미뤄진다(`assistant_finding_recipient_failed`) — auth 배포 뒤 다음 주기에 한 번에 알린다.
②가 빠지면 저장 트랜잭션이 실패해(`assistant_finding_scan_failed reason=storage`) 아무것도 남지 않는다. 락은 기존 `operations.shedlock` 의 이름 `operations-assistant-finding-scan` 이다.
나머지 키(`operations.assistant.findings.*` — 2m · 10m · 5m · 48h · 31d · 50 × 10 · 재알림 0s)는 application.yml 기본값을 쓰고 범위는
[operations-assistant.md](operations-assistant.md) "업무 할 일 탐지 실행" 표를 따른다. 롤백은 게이트 OFF(스케줄러 빈이 사라진다)이며 탐지 결과 · 알림 행은 남겨도 무해하다.
게이트를 끄면 어드민 탐지 결과 목록(#224 P3-1)에서 그 종류의 OPEN 목록이 비어 보인다(닫히지 않고 남은 OPEN 을 숨긴다 — 해소 · 만료 이력은 그대로 보인다).
**용량 한계** — 창 안 미출고가 한 스캔 용량(쪽 크기 × 쪽 수에서 쪽 경계 겹침을 뺀 수, 기본 약 491건)을 넘으면 그보다 최근 주문은 오래된 주문이 출고 · 만료될 때까지
탐지되지 않는다. 신호는 매 스캔 경고 로그 `assistant_finding_scan_incomplete type=OVERDUE_FULFILLMENT reason=MAX_PAGES` 와 스캔 행 `incomplete_reason=MAX_PAGES` 다.
완화는 `operations.assistant.findings.overdue-fulfillment.page-size` · `max-pages` 상향이다(전용 환경변수는 없다 — 다른 Spring 설정처럼 주입한다. 곱 ≤ 1,000,
넘으면 기동하지 않는다).
스캔 간 커서 이어 읽기는 후속 과제다(스캔 행 DDL 변경 필요).
새 Vault 비밀 · FE 계약 변경은 없다(알림은 기존 `ANOMALY` 종류 · 기존 알림 API 로 보인다).

### 운영 비서 미처리 반품 탐지 활성화 (#224 P2)

새 DDL 은 없다 — 위 P1-2 두 테이블(`type` 열에 CHECK 없음)과 기존 `operations.notification` · `operations.shedlock` 을 쓴다. 게이트는 공통
`OPERATIONS_ASSISTANT_FINDING_SCAN_ENABLED`(스케줄러) 와 종류 게이트 `OPERATIONS_ASSISTANT_UNRESOLVED_RETURN_ENABLED`(기본 `false`, 비밀 아님) 둘 다 켜야 돈다.
미출고 게이트와 독립이라 반품만 켜도 되고, 한 종류의 원천 장애는 다른 종류를 막지 않는다.

순서: ① order 미처리 반품 검토 후보 API(`GET /internal/v1/claims/unresolved-return-review-candidates`, #1681, operations 서비스 토큰 허용)를 모든 order 인스턴스에 배포 →
② auth 운영자 권한별 수신자 API · P1-2 운영 DDL 이 끝나 있는지 확인(위 두 절) → ③ 새 operations 를 모든 인스턴스에 배포(게이트 OFF 그대로) →
④ **운영자가** operations 프로세스에 `OPERATIONS_ASSISTANT_UNRESOLVED_RETURN_ENABLED=true`(스캔 게이트가 꺼져 있으면 그것도)를 주입하고 재기동 →
⑤ 첫 주기 로그 `assistant_finding_scan_recorded type=UNRESOLVED_RETURN` 과 스캔 행(`type = 'UNRESOLVED_RETURN'`)의 `last_scan_at` · `incomplete_reason` 을 확인한다.
켜는 것은 운영자가 한다 — 이 PR 은 값을 바꾸지 않는다.

①이 빠지면 주기마다 404 로 `assistant_finding_scan_failed type=UNRESOLVED_RETURN reason=source` 와 스캔 행 `SOURCE_UNAVAILABLE` 만 남고 반품 탐지 결과는 바뀌지 않는다.
락은 기존 `operations.shedlock` 의 이름 `operations-assistant-finding-scan-unresolved-return` 이다(미출고는 `operations-assistant-finding-scan` 그대로). 서킷은 `order-unresolved-returns`,
타임아웃은 Feign default(연결 2초 · 읽기 3초)다. 나머지 키(`operations.assistant.findings.unresolved-return.*` — 48h · 24h · 31d · 50 × 10 · 재알림 0s)는 application.yml 기본값을 쓰고
범위는 [operations-assistant.md](operations-assistant.md) "미처리 반품 탐지" 표를 따른다. 롤백은 `OPERATIONS_ASSISTANT_UNRESOLVED_RETURN_ENABLED=false` 재기동(어드민 탐지 결과 목록에서 반품의 OPEN 목록이 비어 보인다)이며 탐지 결과 · 알림 행은 남겨도 무해하다.
새 Vault 비밀 · FE 계약 변경은 없다(알림은 기존 `ANOMALY` 종류 · 기존 알림 API, 링크는 기존 콘솔 경로 `/claims?type=RETURN`).

### 운영 비서 결제 결과 미확정 탐지 활성화 (#224 P3-1 PR-C)

새 DDL 은 없다 — 위 P1-2 두 테이블(`type` 열에 CHECK 없음)과 기존 `operations.shedlock` 을 쓴다. 알림이 없는 목록 전용 종류라 `operations.notification` 에 쓰지 않고
auth 수신자 API 도 부르지 않는다. 게이트는 공통 `OPERATIONS_ASSISTANT_FINDING_SCAN_ENABLED`(스케줄러) 와 종류 게이트 `OPERATIONS_ASSISTANT_PAYMENT_UNKNOWN_STUCK_ENABLED`
(기본 `false`, 비밀 아님) 둘 다 켜야 돈다. 다른 종류 게이트와 독립이고, 한 종류의 원천 장애는 다른 종류를 막지 않는다.

순서: ① `afterApprovalStartedAt` · `afterPaymentId`를 지원하는 payment 결과 미확정 후보 API(`GET /internal/v1/payment-observations/unknown-candidates`, operations 서비스 토큰만 허용)를 모든 payment 인스턴스에 배포 →
② P1-2 운영 DDL 이 끝나 있는지 확인(위 절) → ③ 새 operations 를 모든 인스턴스에 배포(게이트 OFF 그대로) →
④ **운영자가** operations 프로세스에 `OPERATIONS_ASSISTANT_PAYMENT_UNKNOWN_STUCK_ENABLED=true`(스캔 게이트가 꺼져 있으면 그것도)를 주입하고 재기동 →
⑤ 첫 주기 로그 `assistant_finding_scan_recorded type=PAYMENT_UNKNOWN_STUCK ... alerts=0` 과 스캔 행(`type = 'PAYMENT_UNKNOWN_STUCK'`)의 `last_scan_at` · `incomplete_reason` 을 확인한다.
켜는 것은 운영자가 한다 — 이 PR 은 값을 바꾸지 않는다.

API 가 없으면 404 `REQUEST_REJECTED`, 이전 payment 가 순회 위치를 무시하고 이미 지난 후보를 반환하면 `INVALID_RESPONSE` 로 기록한다.
두 경우 모두 스캔 행 `SOURCE_UNAVAILABLE` 을 남기고 탐지 결과를 보존한다. 버전 롤백은 operations 를 먼저 되돌린 뒤 payment 를 되돌린다. 이전 operations 는 새 payment 에 기존 인자로 계속 조회할 수 있다.
락은 `operations-assistant-finding-scan-payment-unknown-stuck`, 서킷은 `payment-unknown-candidates`(결제 이상 알림의 `payment-service` 와 분리),
타임아웃은 Feign default(연결 2초 · 읽기 3초)다. 나머지 키(`operations.assistant.findings.payment-unknown-stuck.*` — 1h · 90d)는 application.yml 기본값을 쓰고 범위는
[operations-assistant.md](operations-assistant.md) "결제 UNKNOWN 장기 체류" 표를 따른다. 기능을 끄려면 `OPERATIONS_ASSISTANT_PAYMENT_UNKNOWN_STUCK_ENABLED=false` 로 재기동한다(어드민 탐지 결과 목록에서
결제 결과 미확정의 OPEN 목록이 비어 보인다)이며 탐지 결과 행은 남겨도 무해하다. 이 종류의 결과 행 `source_id` 는 결제 아이디(PG 주문번호와 같은 값)라 운영 DB 조회 결과를
이슈 · 공개 채널에 붙이지 않는다. 연속 조회의 `afterPaymentId` 도 같은 값이므로 이 경로의 요청 쿼리 문자열 · Feign 요청 원문 · SQL 바인딩 값 로깅은 끈 상태로 둔다.
어드민 탐지 결과 목록의 종류는 `PAYMENT_UNKNOWN_STUCK` 이고, ADMIN · OWNER 에게 기존 `/admin/payments?status=UNKNOWN` 링크가 표시된다.

### 운영 비서 반복 취소 회원 탐지 활성화 (#224 P3-2)

새 DDL 은 없다 — 위 P1-2 두 테이블(`type` 열에 CHECK 없음)과 기존 `operations.notification` · `operations.shedlock` 을 쓴다. 게이트는 공통
`OPERATIONS_ASSISTANT_FINDING_SCAN_ENABLED`(스케줄러) 와 종류 게이트 `OPERATIONS_ASSISTANT_REPEATED_CANCELLATION_ENABLED`(기본 `false`, 비밀 아님) 둘 다 켜야 돈다.
다른 종류 게이트와 독립이고, 한 종류의 원천 장애는 다른 종류를 막지 않는다.

순서: ① order 반복 취소 회원 API(`GET /internal/v1/claims/repeated-cancellation-members`, #224 P3-2a, operations 서비스 토큰만 허용)를 모든 order 인스턴스에 배포 →
② auth 운영자 권한별 수신자 API · P1-2 운영 DDL 이 끝나 있는지 확인(위 절) → ③ 새 operations 를 모든 인스턴스에 배포(게이트 OFF 그대로) →
④ 켜기 전에 운영 DB 규모에서 order 원천 한 쪽의 질의 시간을 확인한다 — `claim.created_at` 인덱스가 없어 쪽마다 취소 클레임 전체를 집계한다(api-design-guide.md §1-5g 한계).
5초 읽기 제한에 가까우면 order 의 `idx_claim_type_created_at_order_id` 운영 DDL 을 먼저 적용한다 →
⑤ **운영자가** operations 프로세스에 `OPERATIONS_ASSISTANT_REPEATED_CANCELLATION_ENABLED=true`(스캔 게이트가 꺼져 있으면 그것도)를 주입하고 재기동 →
⑥ 첫 주기 로그 `assistant_finding_scan_recorded type=REPEATED_CANCELLATION` 과 스캔 행(`type = 'REPEATED_CANCELLATION'`)의 `last_scan_at` · `incomplete_reason` 을 확인한다.
켜는 것은 운영자가 한다 — 이 PR 은 값을 바꾸지 않는다.

①이 빠지면 주기마다 404 로 `assistant_finding_scan_failed type=REPEATED_CANCELLATION reason=source source_reason=REQUEST_REJECTED` 와 스캔 행 `SOURCE_UNAVAILABLE` 만 남고
결과는 바뀌지 않는다. order 집계가 5초를 넘으면 같은 로그의 `source_reason=UNAVAILABLE` 이 이어지고 서킷 `order-repeated-cancellations` 가 열린다.
락은 `operations-assistant-finding-scan-repeated-cancellation`, Feign `repeatedCancellationSourceClient` 타임아웃은 연결 2초 · 읽기 7초(서버 5초 상한이 먼저 걸리게)다.
나머지 키(`operations.assistant.findings.repeated-cancellation.*` — 30d · 3 · 재알림 0s)는 application.yml 기본값을 쓰고 범위는
[operations-assistant.md](operations-assistant.md) "반복 취소 회원" 표를 따른다. 롤백은 `OPERATIONS_ASSISTANT_REPEATED_CANCELLATION_ENABLED=false` 재기동(어드민 탐지 결과 목록에서
반복 취소 회원의 OPEN 목록이 비어 보인다)이며 탐지 결과 · 알림 행은 남겨도 무해하다. 이 종류의 결과 행 `source_id` 는 회원 아이디라 운영 DB 조회 결과를 이슈 · 공개 채널에 붙이지 않는다.
새 Vault 비밀은 없다. FE 는 기존 탐지 결과 목록 API 에 새 `type` 코드가 보이고(`ORDER_READ`), 알림은 기존 `ANOMALY` 종류 · 기존 알림 API, 링크는 기존 콘솔 경로 `/claims?type=CANCELLATION` 이다.

### 운영 비서 고액 주문 탐지 활성화 (#224)

새 DDL · 새 Vault 비밀은 없다. 게이트는 공통 `OPERATIONS_ASSISTANT_FINDING_SCAN_ENABLED` 와 종류 게이트 `OPERATIONS_ASSISTANT_HIGH_VALUE_ORDER_ENABLED`(기본 `false`, 비밀 아님) 둘 다 켜야 돈다.

순서:

1. order 고액 주문 검토 후보 API(`GET /internal/v1/orders/high-value-review-candidates`, operations 서비스 토큰만 허용)를 모든 order 인스턴스에 배포한다.
2. auth 운영자 권한별 수신자 API 와 P1-2 운영 DDL 이 끝나 있는지 확인한다(위 절).
3. operations 를 모든 인스턴스에 배포한다(게이트 OFF 그대로).
4. 기준 금액을 정한다 — 기본 KRW 1,000,000원 · USD 100,000**센트**(1,000달러). 바꾸려면 `operations.assistant.findings.high-value-order.min-krw-amount` · `min-usd-amount` 를 준다.
5. **운영자가** `OPERATIONS_ASSISTANT_HIGH_VALUE_ORDER_ENABLED=true`(스캔 게이트가 꺼져 있으면 그것도)를 주입하고 재기동한다.
   배포 compose 가 이 변수를 operations 컨테이너로 넘긴다(기본 `false`) — 환경별 배포 값에 넣고 operations 를 다시 배포하면 켜진다.
6. 첫 주기 로그 `assistant_finding_scan_recorded type=HIGH_VALUE_ORDER` 와 스캔 행의 `last_scan_at` · `incomplete_reason` 을 확인한다.

1이 빠지면 주기마다 `assistant_finding_scan_failed type=HIGH_VALUE_ORDER reason=source source_reason=REQUEST_REJECTED` 와 스캔 행 `SOURCE_UNAVAILABLE` 만 남고 결과는 바뀌지 않는다.
락은 `operations-assistant-finding-scan-high-value-order`, 서킷은 `order-high-value-orders`, Feign `highValueOrderSourceClient` 타임아웃은 연결 2초 · 읽기 7초다.
설정 범위는 [operations-assistant.md](operations-assistant.md) "고액 주문" 표를 따른다. 롤백은 종류 게이트를 `false` 로 재기동하는 것이고(OPEN 목록에서 이 종류가 숨는다) 탐지 결과 · 알림 행은 남겨도 무해하다.
알림 링크는 `/admin/assistant/findings?type=HIGH_VALUE_ORDER` 다 — 콘솔 탐지 결과 화면이 이 종류 코드를 알기 전에는 종류 필터 없이 전체 목록이 열린다.

### 운영 비서 같은 배송지 여러 계정 탐지 활성화 (#224)

새 DDL · 새 Vault 비밀은 없다. 게이트는 공통 `OPERATIONS_ASSISTANT_FINDING_SCAN_ENABLED` 와 종류 게이트 `OPERATIONS_ASSISTANT_SHARED_SHIPPING_ADDRESS_ENABLED`(기본 `false`, 비밀 아님) 둘 다 켜야 돈다.

순서:

1. order 같은 배송지 묶음 API(`GET /internal/v1/orders/shared-shipping-address-groups`, operations 서비스 토큰만 허용)를 모든 order 인스턴스에 배포한다.
2. auth 운영자 권한별 수신자 API 와 P1-2 운영 DDL 이 끝나 있는지 확인한다(위 절).
3. operations 를 모든 인스턴스에 배포한다(게이트 OFF 그대로).
4. **최근 30일(창 안) 주문 수를 확인한다** — 원천은 부를 때마다 창 안 주문 전체를 묶고 읽기 제한은 5초다. PostgreSQL 17 · 합성 주문 100만 건 실측으로
   창 안 약 8.5만 건이면 약 0.25초, 창 안이 100만 건이면 2.1~2.9초(병렬 워커가 없으면 4.2~4.9초)다. 수십만 건이면 5번에서 `window` 를 줄인다. `work_mem` 을 올려도 빨라지지 않았다.
   건수와 실행 계획만 보고, **배송지 · 회원 아이디가 든 조회 결과를 이슈 · 공개 채널에 붙이지 않는다.**
5. 기준을 정한다 — 기본 30일 · 계정 3개(3 미만은 기동이 실패한다). 바꾸려면 `operations.assistant.findings.shared-shipping-address.window` · `min-members` 를 준다.
6. **운영자가** `OPERATIONS_ASSISTANT_SHARED_SHIPPING_ADDRESS_ENABLED=true`(스캔 게이트가 꺼져 있으면 그것도)를 주입하고 재기동한다.
7. 첫 주기 로그 `assistant_finding_scan_recorded type=SHARED_SHIPPING_ADDRESS` 와 스캔 행의 `last_scan_at` · `incomplete_reason` 을 확인한다.

1이 빠지면 주기마다 `assistant_finding_scan_failed type=SHARED_SHIPPING_ADDRESS reason=source source_reason=REQUEST_REJECTED` 와 스캔 행 `SOURCE_UNAVAILABLE` 만 남고 결과는 바뀌지 않는다.
락은 `operations-assistant-finding-scan-shared-shipping-address`, 서킷은 `order-shared-shipping-addresses`, Feign `sharedShippingAddressSourceClient` 타임아웃은 연결 2초 · 읽기 7초다.
설정 범위는 [operations-assistant.md](operations-assistant.md) "같은 배송지 여러 계정" 표를 따른다. 롤백은 종류 게이트를 `false` 로 재기동하는 것이고(OPEN 목록에서 이 종류가 숨는다) 탐지 결과 · 알림 행은 남겨도 무해하다.
알림 링크는 `/admin/assistant/findings?type=SHARED_SHIPPING_ADDRESS` 다 — 콘솔 탐지 결과 화면이 이 종류 코드를 알기 전에는 종류 필터 없이 전체 목록이 열린다.

### 운영 비서 결제 실패 급증 탐지 활성화 (#224)

새 DDL · 새 Vault 비밀은 없다. 게이트는 공통 `OPERATIONS_ASSISTANT_FINDING_SCAN_ENABLED` 와 종류 게이트 `OPERATIONS_ASSISTANT_PAYMENT_FAILURE_SPIKE_ENABLED`(기본 `false`, 비밀 아님) 둘 다 켜야 돈다.

순서:

1. payment 결제 승인 결과 집계 API(`GET /internal/v1/payment-observations/approval-outcomes`, operations 서비스 토큰만 허용)를 모든 payment 인스턴스에 배포한다.
2. P1-2 운영 DDL 이 끝나 있는지 확인한다(위 절). 수신자는 시스템 경보와 같은 auth 대표 관리자 조회(`admin-notification-recipients`)라 auth 를 새로 배포하지 않는다.
3. operations 를 모든 인스턴스에 배포한다(게이트 OFF 그대로).
4. 기준을 정한다 — 기본 최근 1시간 · 통화별 실패 주문 10건 · 실패율 50%. 거래가 적으면 10건에 못 미쳐 탐지되지 않는다. 바꾸려면
   `operations.assistant.findings.payment-failure-spike.window` · `min-failed-orders` · `min-failure-rate-percent` 를 준다.
5. **운영자가** `OPERATIONS_ASSISTANT_PAYMENT_FAILURE_SPIKE_ENABLED=true`(스캔 게이트가 꺼져 있으면 그것도)를 주입하고 재기동한다.
6. 첫 주기 로그 `assistant_finding_scan_recorded type=PAYMENT_FAILURE_SPIKE` 와 스캔 행의 `last_scan_at` · `incomplete_reason` 을 확인한다.

1이 빠지면 주기마다 `assistant_finding_scan_failed type=PAYMENT_FAILURE_SPIKE reason=source source_reason=REQUEST_REJECTED` 와 스캔 행 `SOURCE_UNAVAILABLE` 만 남고 결과는 바뀌지 않는다.
락은 `operations-assistant-finding-scan-payment-failure-spike`, 서킷은 `payment-approval-outcomes`, Feign `paymentApprovalOutcomeSourceClient` 타임아웃은 연결 2초 · 읽기 3초(원천 상한 2초보다 길다)다.
설정 범위는 [operations-assistant.md](operations-assistant.md) "결제 실패 급증" 표를 따른다. 롤백은 종류 게이트를 `false` 로 재기동하는 것이고(OPEN 목록에서 이 종류가 숨는다) 탐지 결과 · 알림 행은 남겨도 무해하다.
알림과 목록 행의 링크는 기존 결제 목록 `/admin/payments?status=FAILED` 이고 ADMIN · OWNER 만 받는다.

### 운영 비서 매출 문장 문의 활성화 (#224)

새 DDL · 새 Vault 비밀은 없다. 게이트는 `OPERATIONS_ASSISTANT_SALES_INQUIRY_ENABLED`(기본 `false`, 비밀 아님)이고, 꺼져 있으면 접수가 503(`OPERATIONS_ASSISTANT_502`)이라 작업과 모델 호출이 생기지 않는다.

순서:

1. operations 와 게이트웨이를 모든 인스턴스에 배포한다(게이트 OFF 그대로). 이 종류를 모르는 이전 버전 작업자가 받으면 `UNKNOWN_JOB_TYPE` 이다.
2. 일별 매출 집계가 돌고 있는지 확인한다([sales-report.md](sales-report.md) §6). 집계가 없으면 답이 모두 "기록 없음"이다.
3. 질문 쿼터, 질문 문장과 답의 보관 기한, 해석 정확도 기준을 정하고 기한이 지난 작업을 지우는 정리 작업을 배포한다. 지금은 지우는 작업이 없고, 쿼터가 없으면 문의가 다른 AI 기능과 함께 쓰는 월 한도를 다 쓸 수 있다. 접수가 몰리면 기다리는 작업마다 2초 간격으로 실행 신호가 operations DB(outbox)에 다시 쓰이고, 문의와 탐지 결과 설명이 하나씩 돌면 인스턴스의 실행 칸 2개가 모두 차 매출 리포트 · 정산 대조가 밀린다([operations-assistant.md](operations-assistant.md) "매출 문장 문의" 의 켜기 전).
4. 같은 Kafka 그룹의 모든 작업자에 `assistant-openai` 프로필과 AI 월 한도를 똑같이 적용한다([operations-assistant.md](operations-assistant.md) "활성화와 비활성화"). 비용이 들어 사용자가 결정한다.
5. **운영자가** `OPERATIONS_ASSISTANT_SALES_INQUIRY_ENABLED=true` 를 모든 인스턴스에 주입하고 재기동한다.
6. 합성 데이터로 "지난주 순매출"을 접수해 완료되는지, 원장(`operations.ai_usage_call`)에 `assistant-sales-interpretation` 한 건이 남는지 확인한다.

프로필이 섞여 모델이 없는 작업자가 받으면 `ASSISTANT_INQUIRY_MODEL_ABSENT` 로 한 번 더 시도한 뒤 실패한다.
롤백은 `OPERATIONS_ASSISTANT_SALES_INQUIRY_ENABLED=false` 재기동이다. 접수는 503이 되고, 대기 중이던 문의는 모델을 부르지 않고 실패로 끝나며, 저장된 답은 계속 조회된다.
이전 이미지로 되돌리려면 먼저 게이트를 끄고 진행 중인 `ASSISTANT_SALES_INQUIRY` 작업이 0건인지 확인한다.

### 운영 비서 탐지 결과 설명 활성화 (#224)

새 DDL · 새 Vault 비밀은 없다. 게이트는 `OPERATIONS_ASSISTANT_FINDING_EXPLANATION_ENABLED`(기본 `false`, 비밀 아님)이고, 꺼져 있으면 접수가 503(`ASSISTANT_FINDING_502`)이라 작업과 모델 호출이 생기지 않는다.
정기 스캔 · 알림 · 탐지 결과 목록은 이 게이트와 무관하다.

순서:

1. 공통 스캔 게이트와 설명할 종류의 게이트가 켜져 결과가 쌓이고, 그 종류의 스캔이 한 번은 끝까지 갔는지(`operations.assistant_finding_scan.last_complete_scan_at`) 확인한다(위 탐지 활성화 절). 꺼진 종류의 접수는 404다.
2. operations 와 게이트웨이를 모든 인스턴스에 배포한다(게이트 OFF 그대로). 이 종류를 모르는 이전 버전 작업자가 받으면 `UNKNOWN_JOB_TYPE` 이다.
3. 요청 쿼터, 끝난 작업의 보관 기한, 모델이 고른 문장의 평가 기준을 정한다. 쿼터가 없으면 설명이 다른 AI 기능과 함께 쓰는 월 한도를 다 쓸 수 있다. 접수가 몰리면 기다리는 작업마다 2초 간격으로 실행 신호가 operations DB(outbox)에 다시 쓰이고, 설명과 매출 문장 문의가 하나씩 돌면 인스턴스의 실행 칸 2개가 모두 차 매출 리포트 · 정산 대조가 밀린다([operations-assistant.md](operations-assistant.md) "탐지 결과 설명" 의 켜기 전).
4. 같은 Kafka 그룹의 모든 작업자에 `assistant-openai` 프로필과 AI 월 한도를 똑같이 적용한다([operations-assistant.md](operations-assistant.md) "활성화와 비활성화"). 비용이 들어 사용자가 결정한다.
5. **운영자가** `OPERATIONS_ASSISTANT_FINDING_EXPLANATION_ENABLED=true` 를 모든 인스턴스에 주입하고 재기동한다.
6. 결과가 있는 종류 하나로 접수해 완료되는지, `explanation.scanState` 가 `COMPLETED` 인지, 원장(`operations.ai_usage_call`)에 `assistant-classification` · `assistant-routine` 이 한 건씩 남는지 확인한다. 결과가 0건이면 모델을 부르지 않아 원장 행이 없다.

프로필이 섞여 모델이 없는 작업자가 받으면 `ASSISTANT_EXPLAIN_MODEL_ABSENT` 로 한 번 더 시도한 뒤 실패한다.
롤백은 `OPERATIONS_ASSISTANT_FINDING_EXPLANATION_ENABLED=false` 재기동이다. 접수는 503이 되고, 대기 중이던 설명은 모델을 부르지 않고 실패로 끝나며, 저장된 설명은 계속 조회된다.
이전 이미지로 되돌리려면 먼저 게이트를 끄고 진행 중인 `ASSISTANT_FINDING_EXPLANATION` 작업이 0건인지 확인한다.

### SKU 재주문 설정 테이블 (#229 ② R1)

product 스키마 스냅숏(`ddl/product-schema.sql`)에서 신규 `product.sku_reorder_setting`(PK `sku_id`, CHECK 4개, 보조 인덱스 없음)의 `create table` · 제약 · 주석만
사람이 먼저 적용한 뒤 product 를 배포한다(`ddl-auto=none`, dev 는 `update` 가 만든다). 기능 플래그 · 새 Vault 비밀 · 기존 데이터 변환은 없다.
테이블이 없으면 재주문 설정 API 만 실패하고 다른 재고 경로는 영향이 없다. 롤백은 이전 이미지 재배포이며 테이블은 남겨도 무해하다.

### 재주문 추천 스냅숏 테이블 (#229 ② R2)

product 스키마 스냅숏에서 신규 `product.reorder_suggestion`(PK `sku_id`, CHECK 3개 + enum CHECK 2개)과 `product.reorder_snapshot_state`
(PK `name`, 단일 행 `DEFAULT`, CHECK 2개)의 `create table` · 제약 · 주석만 사람이 먼저 적용한 뒤 product 를 배포한다(`ddl-auto=none`).
R2 에는 재계산을 부르는 실행 경로가 없어 배포만으로 테이블을 쓰지 않는다. 주기 실행 · 기능 플래그는 R3 에서 켠다. 롤백은 이전 이미지이며 테이블은 남겨도 무해하다.

### 재주문 추천 정기 재계산 활성화 (#229 ② R3)

새 DDL 은 없다(R1 · R2 테이블을 쓴다). 순서: ① R1 `sku_reorder_setting` · R2 `reorder_suggestion` · `reorder_snapshot_state` 운영 DDL 적용 →
② product 를 모든 인스턴스에 배포(게이트 OFF — 스케줄러 · 전용 스레드 없음, 목록 API 는 계산 전 빈 목록) → ③ 판매 기간 · 안전 일수 · 보충 주기 · 기본 납기 업무 값을 확인해
`stock.reorder.*` 를 맞추고 product 프로세스에 `REORDER_SUGGESTION_ENABLED=true` 를 주입해 재기동 → ④ 5분 뒤 목록 `calculatedAt` 확인.
롤백은 게이트 OFF 이며 마지막 스냅숏은 남아 `stale=true` 로 보인다. 분산 락 테이블 · 새 Vault 비밀은 없다. 설정 키 표는 [stock-alert-guide.md](stock-alert-guide.md) 재주문 추천 절.

### 판매 속도 기반 품절 임박 기준 (#229 B안)

product 배포 전에 `alter table if exists product.stock_alert_policy add column if not exists velocity_threshold_enabled boolean default false not null;`(컬럼 주석 포함 전문은
[stock-alert-guide.md](stock-alert-guide.md) 판매 속도 기반 기준 절)을 적용한다(`ddl-auto=none`, dev 는 `update` 가 만든다). 기존 정책은 false 로 채워져 동작이 바뀌지 않는다.
판매 속도 기준은 재주문 추천 재계산(`REORDER_SUGGESTION_ENABLED=true`)이 스냅숏을 `stock.alert.velocity-threshold.max-snapshot-age`(기본 6h) 안으로 유지할 때만 동작한다.
새 Vault 비밀 · 환경변수는 없다. 롤백은 이전 이미지이며 컬럼은 남겨도 무해하다.

### 고객 재입고 알림 신청 테이블 (#229 ③-1)

product 스키마 스냅숏에서 신규 `product.restock_alert_subscription`(PK `id`, 유니크 `uk_restock_alert_subscription_member_id_sku_id`, 인덱스
`idx_restock_alert_subscription_sku_id`)의 `create table` · 제약 · 인덱스 · 주석만 사람이 먼저 적용한 뒤 product 를 배포한다(`ddl-auto=none`).
기능 플래그는 없다 — 배포하면 고객 신청 API 가 열린다(발송은 ③-2 · #230 이 붙을 때까지 없다). 롤백은 이전 이미지이며 테이블은 남겨도 무해하다.

### product outbox 테이블 (#229 ③-2a)

product 스키마 스냅숏에서 신규 `product.outbox`(PK `id`, 인덱스 `idx_outbox_published_at_available_at`)의 `create table` · 인덱스 · 주석만 사람이 먼저 적용한 뒤
product 를 배포한다(`ddl-auto=none`). order · operations · payment 의 outbox 와 같은 모양이며 릴레이 · 정리 락은 기존 `product.shedlock` 을 쓴다.
이 PR 에는 발행하는 업무 이벤트가 없어 행이 생기지 않는다 — 첫 발행(재입고 트리거)은 ③-2b 다. `MESSAGING_ENABLED=false` 면 릴레이가 돌지 않고 행은 쌓였다가 켜면 나간다.
**테이블 없이 이 PR 을 배포하면 메시징이 켜진 환경에서 릴레이 조회가 실패한다** — DDL 을 먼저 적용한다. 롤백은 이전 이미지이며 테이블은 남겨도 무해하다.

### 재입고 알림 트리거 (#229 ③-2b)

새 DDL 은 없다(③-1 `restock_alert_subscription` · ③-2a `outbox` 를 쓴다). product `commerce.messaging.required-topics` 에 `product.marketing-trigger` · `.dlt` 를 더했다 —
**`MESSAGING_ENABLED=true` 인 환경은 배포 전에 Infra 가 두 토픽을 만들어 두어야 한다**(없으면 product 가 뜨지 않는다, `docker/kafka/topics.txt` 에 이미 있음 — #846).
메시징이 꺼진 환경은 토픽 없이도 뜨고, 재입고 트리거는 outbox 에 쌓였다가 켜면 나간다. 소비 쪽(operations 마케팅 발송, `MARKETING_DELIVERY_ENABLED`)이 꺼져 있으면
토픽에 쌓이기만 하고 고객에게 나가는 것은 없다. 롤백은 이전 이미지이며 남은 outbox 행 · 토픽은 무해하다.

### 탈퇴 회원 신청 정리 켜기 (#1927)

새 DDL · 새 Vault 비밀은 없다(`restock_alert_subscription` 의 유니크 `(member_id, sku_id)` 와 기존 `processed_event` 를 쓴다). 순서:

1. Infra 가 `auth.member-withdrawn` · `.dlt` 토픽을 만들고, product 계정에 그 토픽 읽기 · DLT 쓰기 · 그룹 `<ns>.product.member-withdrawn` 권한을 준다.
2. auth-service 의 메시징을 켠다. 탈퇴 실행 기능이 열리기 전에는 이벤트가 없다.
3. product-service 에 `MESSAGING_ENABLED=true` 와 `PRODUCT_MEMBER_WITHDRAWN_CONSUMER_ENABLED=true` 를 넣고 다시 배포한다. 토픽 · DLT 가 없으면 product 가 뜨지 않는다.

첫 구독은 토픽에 남은 처음부터 읽으므로 2와 3 사이의 탈퇴도 정리된다. 다만 토픽 보존이 7일이라 **첫 탈퇴 이벤트가 나간 뒤 7일 안에 3을 끝낸다**.
롤백은 스위치를 끄는 것이다. 다시 켜면 멈춘 곳부터 읽는다(같은 7일 제한).

### 탈퇴 회원 상담 종료 켜기 (#1932)

새 DDL · 새 Vault 비밀은 없다. 처리 기록(`processed_event`)도 쓰지 않는다. 순서:

1. Infra 가 `auth.member-withdrawn` · `.dlt` 토픽을 만들고, support 계정에 그 토픽 읽기 · DLT 쓰기 · 그룹 `<ns>.support.member-withdrawn` 권한을 준다.
2. 새 support 이미지를 스위치를 끈 채 **모든 인스턴스**에 배포한다. 연결 끊기 신호는 스위치와 무관하게 받는다. 구버전이 남아 있으면 그 인스턴스의 연결은 끊기지 않는다.
   두 대 이상이면 `SUPPORT_STREAM_RELAY_ENABLED=true` 여야 다른 인스턴스의 연결까지 끊는다.
3. support-service 에 `MESSAGING_ENABLED=true` 를 넣는다. 쌓여 있던 상담원 이관 알림 outbox 도 한꺼번에 나가므로, 아직 꺼진 환경이면 상담원 이관 알림(#471-B)의 켜는 순서를 먼저 따른다.
4. `SUPPORT_MEMBER_WITHDRAWN_CONSUMER_ENABLED=true` 를 넣고 다시 배포한다. 토픽 · DLT 가 없으면 support 가 뜨지 않는다.
5. auth 의 `AUTH_WITHDRAWAL_ENABLED`(#884)를 켠다. 나머지 조건은 위 "회원 탈퇴 스위치 (#884)" 목록을 따른다.

5를 먼저 했으면 토픽 보존 기간인 7일 안에 4를 끝낸다. 첫 구독은 남은 이벤트를 처음부터 읽지만, 지워진 이벤트의 상담은 열린 채 남는다.
`auth.member-withdrawn.dlt` 는 order · product · support 가 함께 쓴다. 실패한 이벤트를 원 토픽으로 다시 보내면 세 서비스가 모두 다시 받으며, 모두 멱등이라 문제가 없다.
롤백은 스위치를 끄는 것이다. 다시 켜면 멈춘 곳부터 읽는다(같은 7일 제한).

### 상담 메시지 본문 보존 정리 켜기 (#470)

새 Vault 비밀은 없다. 기존 `support.shedlock` 을 쓴다. 규칙은 `support-conversation-guide.md` "메시지 본문 보존 정리 (#470)" · "대화별 보존 보류 (#470)" 절이다. **지운 본문은 되돌릴 수 없다.** 순서:

1. **DDL (앱 배포 전, 운영)** — `service/support-service/src/test/resources/ddl/support-conversation-retention-hold.sql` 을 UTF-8 · `psql -v ON_ERROR_STOP=1 -f` 로 실행한다(preflight `to_regclass` 가 null 이어야 한다).
   보류 테이블 하나만 만들고 기존 행 · 제약은 바꾸지 않는다. dev 는 `ddl-auto=update` 가 만든다. 테이블 없이 배포하면 보류 API 와 정리만 실패하고(정리는 아무것도 지우지 않는다) 다른 상담 기능은 그대로다.
2. 새 support 이미지를 스위치를 끈 채 **모든 인스턴스**에 배포한다. 보류 API 는 스위치와 무관하게 열린다. 구버전은 보류를 모르므로 한 대라도 남아 있으면 `ERASE` 를 켜지 않는다.
3. `SUPPORT_RETENTION_ENABLED=true` 만 넣고 다시 배포한다. `SUPPORT_RETENTION_MODE` 의 기본값이 `PREVIEW` 라 매일 건수만 로그에 남고 아무것도 바뀌지 않는다.
4. `support retention finished` 로그의 구분별 건수와 `undated` 를 확인한다. `complete=false` 면 일부만 센 것이다. 건수로는 판정이 맞는지까지 알 수 없다. 3년이 되기 전에 지우는 대화는 고객 메시지가 모두 `RetentionInquiry` 의 허용 낱말로 된 질문이거나 인사말인 대화뿐이므로 그 목록을 검토한다.
5. 지금 분쟁 · 조사 중인 대화를 먼저 보류한다. `support-retention-review-boundary.md` 의 남은 항목(완료 증거 · 메모 · 백업)을 확인하고, 운영 책임자가 승인한 뒤 `SUPPORT_RETENTION_MODE=ERASE` 를 넣고 다시 배포한다.

멈추려면 `SUPPORT_RETENTION_ENABLED=false` 와 `SUPPORT_RETENTION_MODE=PREVIEW` 를 **함께** 넣고 다시 배포한다. `ERASE` 를 남겨 두면 다시 켤 때 미리보기 없이 첫 실행부터 지운다. 이미 지운 본문은 돌아오지 않는다.

- **이미지 롤백** — 보류를 모르는 이미지로 되돌리기 **전에** 위 두 값을 먼저 넣는다. `ERASE` 인 채 되돌리면 보류한 대화도 지워진다. 보류 테이블은 지우지 않는다. 다시 올리면 남은 보류가 그대로 적용된다.
- **DB 복원** — 지운 본문이 다시 나타나고, 백업 뒤에 건 보류는 사라진다. 정리를 끈 채로 복원하고, 보류를 다시 확인해 건 다음 `ERASE` 를 켠다.
- **FE 계약** — 어드민 경로 3개(`.../conversations/{conversationId}/retention-holds` 조회 · 걸기, `.../{holdId}/release`)와 오류 `SUPPORT_032`(409) · `SUPPORT_033`(404) · `SUPPORT_135`~`137`(400). 어드민 화면은 후속이다.

### DLT 알림 활성화 (#477 A2)

operations 스키마 스냅숏에서 신규 `operations.dlt_alert_state`·`operations.dlt_partition_checkpoint` DDL만 추출해 `DLT_ALERT_ENABLED=true` 활성화 전에 적용한다. `ddl-auto=none`은 테이블을 만들지 않는다. 실제 프로세스에 `MESSAGING_ENABLED=true`·올바른 `KAFKA_NAMESPACE`도 주입한다. 기존 네 DLT와 주문 결제 회신 DLT 두 토픽의 READ/DESCRIBE, namespace가 붙은 `operations.dlt-alerts` 그룹 READ ACL, auth A1 활성 관리자 API·operations internal 서비스 토큰 허용을 확인한다. 두 회신 DLT 토픽은 #308 C3c 배포 시 생성돼야 하며, 없으면 DLT 알림 활성 상태의 operations 기동이 실패한다. 회원 탈퇴 정리 실패(`auth.member-withdrawn.dlt`, #1931)는 별도 스위치 `DLT_ALERT_MEMBER_WITHDRAWN_ENABLED`(기본 꺼짐)를 켠 환경만 구독하고 확인한다. 새 비밀 키는 없다. 허용 목록·재시도·롤백·상한·토픽 재생성 대응은 [anomaly-notifications.md](anomaly-notifications.md)를 따른다.

### 결제 이상 알림 여섯 사건 DDL (#477 PR 2)

operations 의 결제 이상 알림이 payment 관측의 7번째 버킷 `autoCancelManualReview` 를 `AUTO_CANCEL_MANUAL_REVIEW` 사건으로 읽으면서
`operations.payment_anomaly_alert_state` 가 다섯 행에서 여섯 행이 된다. 이미 이 테이블이 있는 모든 환경(**dev 포함** — `ddl-auto=update` 는
기존 CHECK 를 바꾸지 않는다)에 `service/operations-service/src/test/resources/ddl/payment-anomaly-alert-state-auto-cancel.sql` 을
`psql -v ON_ERROR_STOP=1 -f` 로 UTF-8 한 번 실행한다. 테이블이 아직 없는 환경은 생성 스냅숏(`ddl/operations-schema.sql`)의 테이블을 처음 적용하면 되고 이 스크립트는 필요 없다.

순서: ① 수집 게이트 `PAYMENT_ANOMALY_ALERT_ENABLED=false` 확인 → ② 위 스크립트 → ③ 새 operations 를 모든 인스턴스에 배포 → ④ 게이트 ON.

- 스크립트는 한 트랜잭션(`lock_timeout` 2초 · `statement_timeout` 30초)에서 테이블 잠금 → 자기 점검 → family · severity CHECK 교체 → 테이블 주석 갱신 →
  `UNKNOWN` 행이 있을 때만 그 공통 워터마크(`last_observed_at` · `last_accepted_local_at`)를 복사한 `AUTO_CANCEL_MANUAL_REVIEW` NORMAL 행을 넣는다.
  0행이면 행을 넣지 않고(첫 수집이 여섯 행을 INSERT), 여섯 행이면 넣지 않아 다시 실행할 수 있다.
- 자기 점검: 이름 있는 두 CHECK(`ck_payment_anomaly_alert_state_family` · `ck_payment_anomaly_alert_state_severity`)가 없거나, 행이 0 · 다섯(새 키 없음) · 여섯 중
  어느 것도 아니면(부분 행) `P0001` 로 아무것도 바꾸지 않고 실패한다. 부분 행은 애플리케이션처럼 스크립트도 보충하지 않는다 — 원인을 확인한 뒤
  행을 모두 지우면(다음 수집이 0행부터 다시 만들고, 남아 있는 후보는 새 사건으로 다시 알린다) 스크립트를 다시 돌릴 수 있다.
- **순서가 어긋나면 모든 사건의 알림이 멈춘다.** 새 operations 가 다섯 행을 읽거나 구 operations 가 여섯 행을 읽으면 손상으로 보고
  `payment_anomaly_collection_failed reason=storage` 로 멈춘다(그 수집은 상태 · 알림 무쓰기, 자동 보충 없음). 그래서 게이트를 끈 채로 DDL → 전체 배포를 끝낸 뒤 켠다.
  예외: 0행 DB 에 스크립트를 먼저 적용한 뒤 구 operations 가 게이트 ON 으로 돌면 구버전이 다섯 행을 INSERT 한다. 이때는 새 operations 가 다섯 행을 손상으로 보므로
  게이트를 끄고 스크립트를 한 번 더 돌린다(다섯 행 → 여섯 행).
- payment 쪽 7번째 버킷(PR 1b)과 배포 순서는 무관하다 — 구버전 payment 의 필드 누락과 자동 취소 게이트 OFF 의 `null` 은 미관측이라 이 사건 상태만 유지한다.
- 롤백(구 operations): 게이트를 끄고 `DELETE FROM operations.payment_anomaly_alert_state WHERE family = 'AUTO_CANCEL_MANUAL_REVIEW';` 한 문장으로
  여섯 행을 다섯 행으로 되돌린 뒤 구버전을 배포한다. 넓어진 CHECK 는 구버전에 무해하므로 그대로 둔다. 별도 다운 스크립트 파일은 두지 않는다. 새 Vault 키 · FE 계약 변경은 없다. 정책은 [anomaly-notifications.md](anomaly-notifications.md) A4b-1 · A4b-2.

### 정산 대사 정기 작업 활성화 (#219 PR2)

operations 의 `SETTLEMENT_RECONCILE` 작업(어제부터 7일 전까지 PG 매출일을 payment 에 하나씩 요청)은 **세 곳이 모두 켜져야** 돈다. 기본은 전부 꺼짐이다.

| 설정 | 위치 | 기본 | 비고 |
|------|------|------|------|
| `PAYMENT_SETTLEMENT_ENABLED` | payment-service (`docker-compose-payment-service.yml`) | `false` | 운영 DDL(새 표 셋 + PR3b 직접 해소 칼럼 · 이력 표) 적용 · 토스 정산 응답 계약 확인 뒤 — 이미 켠 환경은 PR3b DDL 을 앱 배포보다 먼저 적용한다(없으면 기동 중단) |
| `SETTLEMENT_RECONCILE_ENABLED` | operations-service (`operations.settlement-reconcile.enabled`) | `false` | **새 env** — 비밀 아님, Vault 등록 불필요. 저장소에 operations compose 가 없어 실제 배포 프로세스에 주입한다 |
| `operations.jobs.planner.schedules` 항목 | operations-service `application.yml` | 없음(주석 예시만) | `SETTLEMENT_RECONCILE` · `DAILY` · `"07:00"` · `Asia/Seoul` · `payload-json: "{}"` — 플래너가 매일 한 번 작업을 등록한다 |

- **순서** ① payment 운영 DDL → ② payment 플래그 ON → ③ operations 플래그 ON → ④ 플래너 항목 추가 후 재배포 → ⑤ 90일 백필(어드민에서 기간 등록 — 시작일 오늘 − 90일 · 종료일 어제 → 7일 묶음 작업 13개, #219 PR3c, `payment-guide.md` §10). 어드민 등록 API 도 operations 플래그가 꺼져 있으면 409 로 등록하지 않는다. 거꾸로 켜면 첫 호출이 409 `SETTLEMENT_001` 로 즉시 실패한다(재시도 없음 · 어드민 작업 목록에 "정산 대사가 꺼져 있습니다").
- **Feign 타임아웃** — `spring.cloud.openfeign.client.config.settlementReconcileClient`: connect 2000 · read **900000**(15분). payment 서버 최악 처리 시간이 약 13분이고 매출일 리스가 15분이라 13분 이상 · 15분 이하여야 한다. 기본 3초로 두면 첫 호출부터 읽기 타임아웃이다.
- **서킷** — `resilience4j.circuitbreaker.instances.payment-settlement`(`base-config: default` — 20회 창 · 최소 10회 · 실패율 50% · 열림 10초, 4xx 는 `ignore-exceptions`). 결제 관측 조회의 `payment-service` 인스턴스와 분리했다.
- **작업 엔진 한도** — 핸들러 옵션: 리스는 엔진 기본(`default-lease` 5m, heartbeat 1m 이 연장), `maxRunDuration` 2시간, 시도 3회, 인스턴스당 동시 1건. `operations.jobs.worker.*` 를 바꾸면 이 옵션이 기동 검증(리스 ≥ heartbeat × 3 · 동시 상한 ≤ `worker.concurrency`)을 여전히 통과하는지 본다.
- **알림** — 새 불일치가 있으면 활성 대표 관리자(ADMIN · OWNER)마다 어드민 알림 1건(`SETTLEMENT_MISMATCH`)을 남긴다. auth 활성 관리자 목록 API 와 operations internal 서비스 토큰 허용이 이미 켜져 있어야 한다(결제 이상 알림과 같다). 새 Vault 키 · DDL · FE 계약 변경은 없다.
- **롤백** — operations 플래그를 끄거나 플래너 항목을 지운다(진행 중 시도는 끝까지 간다). 이미 payment 에 기록된 불일치 · 거래는 그대로 둔다.

### #579 자동 취소 배포·롤백

자동 취소는 `payment.auto-cancel.enabled` 단일 게이트이며 기본 OFF다. 별도 scheduler.enabled는 사용하지 않는다.
게이트 OFF·승인/취소/웹훅/복구 실행자 drain·백업을 확인한 작업 창에서 `payment-auto-cancel.sql` → `payment-auto-cancel-scheduler.sql` 순서로 적용한다.
스케줄러 DDL은 새 auto_cancel_cursor·세 seed와 payment(status,id) 인덱스만 추가한다. #591 order_reconciliation_cursor·두 seed·가드는 유지한다.
Hibernate validate·생성 DDL/스냅숏 일치·PG 계약/복구/락 시험을 확인한 뒤 전체 실행자를 배포하고 별도 승인으로 게이트를 연다.
새 DB 전체 스냅숏 사용 시 CREATE를 반복하지 말고 새 커서의 세 seed INSERT만 적용한다.

양수 자동 claimId는 최초 acquire에서 새 원장 INSERT와 메타데이터에 원자적으로 저장한다. 충돌은 PG 호출 전 롤백하며 커밋 뒤에는 재발급하지 않는다.
기본 주기 1분·lane당 5건·ShedLock 15분은 명목 예산이다. JVM 정지 등으로 락이 만료돼도 고정 PG 키·lease/token fencing으로 중복을 막는다.
롤백은 단일 게이트 OFF → 실행자 drain → 구버전 배포 순서이며 원장·의도·커서 진행값·키를 보존한다.
구버전 양수 원장 독자와 #591 exact-two-seed 가드는 호환된다. 보정 전 음수 설계의 실제 운영 행이 있으면 별도 승인된 이행이 필요하다.
고정 수동 사유와 원문 없는 실패 로그를 점검하되 #213 어드민 알림·operations-service 연동이 구현됐다고 간주하지 않는다.

### 결제 후 취소 무환불 봉인 배포 (#691)

새 payment-service 기동 **전**(dev 포함)에 `service/payment-service/src/test/resources/ddl/payment-cancel-voided-status.sql`로 `payment_cancel.status` check 에 `VOIDED` 를 더한다 — 제약 이름 확인 조회 · 잠금 · 롤백 불가 이유는 [취소 DDL 문서](payment-cancellation-ddl.md) "#691 VOIDED 상태", 미적용 상태의 봉인은 500 이고 order 는 거절을 막는다(안전 쪽 실패).

- dev 를 포함해 모든 환경에 DDL 을 먼저 적용한다(`ddl-auto=update` 는 기존 check 제약을 고치지 않는다).
- order-service 의 void 호출(#17 A4 PR-2 — 대표의 취소 거절 API)은 payment-service 모든 인스턴스가 새 버전이 된 뒤에 배포한다(따로 켜는 플래그가 없다, 위 "결제 후 취소 거절 API") —
  롤링 중 옛 인스턴스는 `VOIDED` 행을 읽으면 enum 변환에 실패한다.

### 수동 환불 대사 배포 (#910 B)

1. payment의 #910 후보 원장 API를 배포한다. `OrderSchemaSnapshotTest`가 생성한 `ddl/order-schema.sql`의 새 `orders.manual_refund_scan_cursor`와
   `orders.manual_refund_observation`, 목록 인덱스를 PR 운영 DDL로 적용한다. 커서 행은 성공한 첫 페이지의 트랜잭션에서 초기화한다.
2. order를 먼저 기본 OFF로 배포한다. 환경 변수는 `ORDER_MANUAL_REFUND_RECONCILIATION_ENABLED=false`,
   `ORDER_MANUAL_REFUND_RECONCILIATION_INTERVAL=1m`, `ORDER_MANUAL_REFUND_RECONCILIATION_GRACE=1m`다.
   비활성화하거나 다시 시작해도 관측·커서는 DB에서 유지된다.
3. PostgreSQL 17의 운영 규모와 유사한 시험 환경에서 `EXPLAIN (ANALYZE, BUFFERS)`로 payment의 최초 최대 ID와 후속 100건 조회를 확인한다.
   외부 확인 환불이 없는 원장, 희소한 원장, 많은 원장, 커서가 깊어진 페이지를 포함한다. 검사 행 수, 실행 시간, 읽은 버퍼와 payment 2초 조회 제한을 비교한다.
   order에서는 100건 PK 일괄 조회, 관측 페이지·count, 커서 잠금과 페이지 트랜잭션 시간을 측정한다.
4. 복제본 중첩까지 포함해 전체 순회시간의 최댓값과 원천 실패 뒤 재시도 시간을 기록한다. 한 번에 최대 100건이라 검출 시간에는 한 순회의 처리 시간과 실행 간격이 모두 들어가고,
   보류 중인 건의 노출은 유예 이후의 성공한 재관측까지 걸린다. 관측 주기와 비용을 확인한 뒤 환경에서 스캔 활성화 여부를 결정한다.

### 외부 확인 환불 상태 배포 (#693)

새 payment-service 기동 **전**(dev 포함)에 `service/payment-service/src/test/resources/ddl/payment-cancel-external-refund-status.sql`로 `payment_cancel.status` check 를 6값(`EXTERNAL_PG_REFUNDED` · `OFF_PG_REFUNDED` 추가)으로 바꾼다 — #691 적용 여부와 무관하게 이 스크립트 하나면 된다. 이름 확인 · 롤백 불가 조건은 [취소 DDL 문서](payment-cancellation-ddl.md) "#693 외부 확인 환불 상태".

- 적용 뒤 #691 스크립트를 다시 돌리지 않는다. 돌려도 자기 점검이 `P0001` 로 막아 6값이 남는다.
- 외부 확인 환불 행이 한 건이라도 생기면 이전 payment-service 로 롤백하지 않는다. 기록 명령(internal `.../external-refund`)과 order 의 호출은 payment-service 모든 인스턴스가 새 버전이 된 뒤에 켠다.
- order 의 호출은 따로 켜는 플래그가 없다 — #693 PR-2 order 배포가 곧 켜기다(어드민 수동 환불 확정 한 번에 한 번). 그래서 위 payment 배포가 끝난 뒤에 order 를 올린다.
  거꾸로 올라가면 확정이 404 · 계약 위반으로 늘 503 `ORDER_063` 라 확정되지 않는다(장부는 갈라지지 않는다). 운영 개방의 남은 조건은 게이트 ⑧이다.

### 대조 없는 환불 근거 배포 (#879)

순서는 payment DDL → payment-service → order-service(플래그 꺼짐) → 어드민 화면 → 플래그 켜기다.

1. 새 payment-service 기동 **전**에 `service/payment-service/src/test/resources/ddl/payment-unreconciled-refund-evidence.sql`을
   **DDL 적용 계정(`commerce_ddl`)으로** 적용하고 `select to_regclass('payment.payment_unreconciled_refund_evidence')` 가 null 이 아닌지 본다. 이어서 payment-service 의 **앱 계정으로 접속해**
   아래가 `t`, `t` 인지 본다. 하나라도 아니면 배포를 중단한다.

   ```sql
   select has_table_privilege('payment.payment_unreconciled_refund_evidence','select'), has_table_privilege('payment.payment_unreconciled_refund_evidence','insert');
   ```

   운영은 `ddl-auto: none` 이라 테이블이나 권한이 없어도 기동에서 걸리지 않고, 어드민 결제 목록과 `OFF_PG` 재요청까지 5xx 가 된다. 내용은 [취소 DDL 문서](payment-cancellation-ddl.md) "#879 대조 없는 환불 근거".
2. payment-service **모든 인스턴스**를 올린다. 요청 칸은 선택이고 응답 칸(`pgReconciled`)은 늘기만 해서, 이전 order-service 의 확정은 그대로 동작한다.
3. order-service(플래그 꺼짐) → 어드민 화면 → 플래그 켜기 순서로 연다. order 는 플래그가 꺼져 있으면 근거를 보내지 않는다.
   order 플래그를 꺼도 payment 는 근거가 있는 요청을 받는다. payment 쪽 문은 내부 서비스 토큰과 호출자 제한(order-service 만)이다.

롤백할 때도 테이블과 근거는 지우지 않는다.

### 결제수단 부분 취소 가능 여부 배포 (#684 PR-3b)

새 payment-service 기동 **전**(dev 포함)에 `service/payment-service/src/test/resources/ddl/payment-partial-cancelable.sql`로 `payment.payment.partial_cancelable`
(boolean, null 허용)을 더한다 — 근거 · 값 규칙은 [`payment-guide.md`](payment-guide.md) "부분 취소 가능 여부".

- **반드시 앱보다 먼저 적용한다.** prod 는 `ddl-auto=none` 이라 칸이 없어도 기동은 되지만, 엔티티가 이 칸을 읽고 써서 결제 행 조회 · 저장이 전부 실패한다 — 배포 순간 진행 중이던 승인은 PG 가 승인해도
  `DONE` 을 저장하지 못해 복구 스케줄러가 정리할 때까지 미결로 남는다.
- `add column ... boolean`(기본값 없음)은 메타데이터만 바꾸고 `lock_timeout` 이 걸려 있어 쓰기를 오래 막지 않는다. 기존 행은 백필하지 않는다(null = 부분 취소 불가).
- payment · order 배포 순서는 무관하다 — 옛 order 는 internal 응답의 새 칸을 무시하고, 새 order 는 칸이 없으면 null(불가)로 본다.
- 이전 payment-service 로 롤백해도 칸은 남겨 둔다(옛 버전은 이 칸을 읽지 않는다).

### 결제 후 부분 취소 켜기 (#684 PR-4)

고객 부분 취소는 `order.cancellation.partial-enabled`(기본 false)로 연다. 코드 배포만으로는 열리지 않고 order DDL · 새 Vault 키는 없다. 규칙 · 오류 코드는
[`order-flow-guide.md`](order-flow-guide.md) §1-4 "접수" · "미리보기" · "고객 API", 고객 계약은 [`api-design-guide.md`](api-design-guide.md) §2-17 "고객 일부 취소".
**아래 순서를 거꾸로 하지 않는다** — 앞 단계 없이 열면 부분 취소 가능 여부를 모르는 결제(null = 불가)만 남아 모든
부분 취소가 409 `ORDER_056` 이거나, 미확정 환불을 따라갈 스케줄러 없이 주문이 취소 요청에 멈춘다.

플래그가 꺼져 있는 동안(PR-4b 배포 뒤 기본 상태) 고객 API 는 열려 있지만 닫힌 것처럼 동작한다 — 미리보기 · 접수 503 `ORDER_035`, 주문 상세 `partialCancelable=false`
(화면에 일부 취소 버튼이 없다). 주문 상세의 `items[].canceledQuantity` 는 플래그와 무관하게 채워진다(결제 후 전체 취소 주문은 전 수량, 결제 전 취소는 0).

1. **payment DDL** — 위 "결제수단 부분 취소 가능 여부 배포"의 `payment.payment.partial_cancelable` 칸을 앱보다 먼저 적용한다.
2. **payment 배포** — 승인 · 조회 응답의 `isPartialCancelable` 을 저장하고 internal 결제 조회로 내는 버전(PR-3b)으로 모든 인스턴스를 바꾼다. 그 전 승인 건은 null 이라 부분 취소를
   받지 않는다(전체 취소는 된다) — 백필하지 않는다.
3. **order 배포** — PR-2(취소 엔진 일반화) · PR-3(하류 수량) · PR-4a(접수 엔진) · PR-4b(고객 API)가 모두 들어간 버전으로 모든 인스턴스를 바꾼다. 롤링 중 옛 인스턴스는 부분 취소를
   모르지만 플래그가 꺼져 있어 접수가 없다. 피킹 잔여 수량(PR-3)이 먼저 깔려야 부분 취소된 수량이 출고되지 않는다.
4. **재시도 스케줄러** — `order.cancellation.retry.enabled=true`(결제 후 취소 게이트, 위 "결제 후 취소 클레임 배포")가 켜져 있어야 한다. 꺼져 있으면 플래그를 켜도 503 `ORDER_035` 다.
5. **스토어프론트** — 일부 취소 화면(상세 `partialCancelable` 버튼 · 미리보기 · 접수, FE 후속 이슈)이 들어간 버전을 먼저 배포해도 된다 — 플래그가 꺼져 있으면 버튼이 보이지 않는다.
   거꾸로 플래그를 먼저 켜도 옛 화면은 이 칸을 모르니 접수가 없다. 화면이 미리보기 · 접수의 409 `ORDER_056` · `ORDER_050` · `ORDER_051` 안내를 갖췄는지만 확인한다.
6. **플래그** — 그 환경의 배포 값에 `ORDER_CANCELLATION_PARTIAL_ENABLED=true` 를 넣고 order-service 를 다시 배포한다(§4-1 "결제 · 주문 기능 스위치"). dev 에서 먼저 켠다.
7. **켠 직후 점검(dev)** — 시험 주문(카드 결제, 두 상품 이상) 하나로 상세 `partialCancelable=true` → 미리보기 200 → 미리보기 `refund.refundAmount` 를 실어 접수 201 → 같은 키
   재요청 200(같은 `claimId`) → 상세 `canceledQuantity` · 클레임 목록 `expectedRefund` · 결제 관리의 부분 취소 금액이 서로 같은지 본다. 부분 취소가 안 되는 결제수단 주문은
   미리보기가 409 `ORDER_056` 이어야 한다. 실제 주문 · 결제 정보는 이슈 · PR 에 적지 않는다.
8. **켠 뒤 확인** — 지표 `commerce.order.cancellation.unsettled.total`(scope `partial` · `full`)이 0 이 아니거나 ERROR 로그 `CANCELLATION_UNSETTLED` 가 나오면 환불은
   나갔는데 주문이 취소 요청에 갇힌 것이다 — 출고가 보류되니 [#695](https://github.com/8llow8llowMe/commerce-foundry/issues/695) 수습 절차로 넘긴다. 어드민 클레임의
   `REFUND_WAITING`(실패 코드 `PAYMENT_016`)은 다른 환불이 끝난 뒤 다시 시도한다. 다시 시도해도 같으면 결제 관리 화면을 확인한 뒤 대표가 취소 거절(무환불 판정)하거나 기한 뒤
   수동 확정한다. 게이트웨이 429 가 잦으면 환불 미리보기가 `ORDER_WRITE` 버킷(분당 12)을 쓰는 탓이다 — 화면이 확인 단계에서만 부르는지 본다.

끄기는 플래그만 false 로 돌린다 — 이미 접수된 부분 취소는 재시도 스케줄러가 끝까지 처리하고 같은 키의 재요청(재생)은 그대로 된다. 재시도 스케줄러는 끄지 않는다.
끈 뒤 새 미리보기 · 접수는 503 `ORDER_035`, 상세 `partialCancelable=false` 다. 코드 롤백(PR-4b 이전 order)은 필요 없다 — 플래그만으로 닫힌다.

### 결제 후 취소 정리 불가 수습 (#695)

환불은 나갔는데 주문을 정리하지 못한 결제 후 취소(클레임 `RESTORATION_FAILED` + 실패 코드 `ORDER_STATUS_UNEXPECTED`)의 **개발자 런북**이다. 승인된 반품의 같은 실패도
PR-4 부터 같은 주문 정리로 수습한다(아래 "반품 (#695 PR-4)"). 어드민 수습 API(주문 정리,
#695 PR-3)가 켜지기 전까지의 임시 절차이고, 켠 뒤에도 API 가 막는 건(판정 불가 · 환불 합계 불일치)의 절차다. 규칙 정본은 [`order-flow-guide.md`](order-flow-guide.md) §1-1 "출고 보류 취소" · §5 "결제 후 취소 정리 불가".

- **배포** — PR-1(출고 · 진행 차단)은 order-service 만 바뀌고 DDL · 새 Vault 키 · 플래그 · delivery 배포 순서 조건이 없다(delivery 는 기존 409 `ORDER_020` 번역으로 대기 송장을 지운다).
  PR-2 이후의 주문 정리는 운영 DDL 과 플래그가 필요하다 — 아래 "주문 정리 켜기" 순서를 따른다.
- **경보** — 지표 `commerce.order.cancellation.unsettled.total`(scope `partial` · `full`)이 0 이 아니거나 ERROR 로그 `CANCELLATION_UNSETTLED … claimId=…, orderId=…`
  가 나오면 이 절차를 시작한다. 로그에는 아이디만 있다 — 주문번호 · 고객 정보 원문을 이슈 · PR · 채팅에 옮기지 않는다(마스킹).
- **건수 확인 (읽기 전용)** — 운영 DB 에서 조회만 한다.

  ```sql
  -- 정리 불가 취소 클레임 건수와 그 주문의 지금 상태
  select o.status as order_status, count(*)
    from orders.claim c join orders.orders o on o.id = c.order_id
   where c.type = 'CANCELLATION' and c.status = 'RESTORATION_FAILED' and c.failure_code = 'ORDER_STATUS_UNEXPECTED'
   group by o.status;

  -- 출고 보류 판정(Claim#holdsFulfillment)에 걸린 주문 가운데 주문이 취소 요청이 아닌 것 — 엔진 밖 변경 · 회귀 신호라 가장 먼저 본다
  select c.order_id, o.status as order_status, c.status as claim_status, c.failure_code
    from orders.claim c join orders.orders o on o.id = c.order_id
   where c.type = 'CANCELLATION'
     and (c.status in ('REQUESTED', 'REFUND_FAILED') or (c.status = 'RESTORATION_FAILED' and c.failure_code = 'ORDER_STATUS_UNEXPECTED'))
     and o.status <> 'CANCEL_REQUESTED';

  -- 정리 불가 반품 클레임(#695 PR-4) — 주문 상태 · 승인 기록의 재고 복원 여부별 건수. 반품은 출고 보류에 넣지 않는다
  select o.status as order_status, c.restock, count(*)
    from orders.claim c join orders.orders o on o.id = c.order_id
   where c.type = 'RETURN' and c.status = 'RESTORATION_FAILED' and c.failure_code = 'ORDER_STATUS_UNEXPECTED'
   group by o.status, c.restock;
  ```

- **그동안의 동작** — 이 클레임이 있는 주문은 주문 상태와 무관하게 출고 반영 · 어드민의 제작 중 · 상품 준비중 전환이 409 `ORDER_020`("환불 확인 필요")이다. 부분 취소 주문이면
  남은 수량도 수습 전까지 출고되지 않는다. 고객 화면은 "취소 처리 중"이다. 어드민 클레임의 다시 시도 · 복원 생략 종결은 이 건의 후보가 아니다(버튼이 없다).
- **하지 않는 것** — `orders.orders.status` 를 SQL 로 고치지 않는다. 출고 보류는 주문 상태를 보지 않으므로 고쳐도 풀리지 않고, 결제 완료 · 상품 준비중으로 바꾸면 환불된 수량의
  재고 · 매출 집계만 더 갈라진다(#695 의 원인 자체가 이런 엔진 밖 변경이다). 클레임 행(`orders.claim`)도 손으로 바꾸지 않는다 — 재시도 스케줄러 · 정리 판정이 그 값을 믿는다.
- **수습** — 결제 관리 화면에서 그 결제의 환불이 실제로 나갔는지 먼저 확인하고(클레임은 환불 기록 상태다), PR-3 의 주문 정리 API 로 정리한다. PR-3 배포 전에 출고가 급하면
  개발자가 이슈(#695)에 아이디만 적고 대표 결정을 받는다 — 데이터 보정 SQL 은 그 결정과 함께 PR 본문 · 리뷰를 거친 것만 쓴다.
  **재고를 손으로 조정했거나 SQL 로 보정한 건은 주문 정리 API 를 쓰지 않는다** — 정리는 클레임 기준으로 재고를 한 번 더 복원한다(product 의 클레임 멱등은 수동 조정을 모른다).
- **주문 정리 켜기 (#695 PR-2 · PR-3)** — 순서는 **운영 DDL → 새 order-service 전 인스턴스 배포 → 플래그 `order.claim.order-settlement.enabled=true`** 다(기본 `false`).
  1. 새 order-service 기동 전에(dev · local 포함 — `ddl-auto=update` 는 enum check 를 바꾸지 않는다)
     [claim-decision-order-settlement.sql](../service/order-service/src/test/resources/ddl/claim-decision-order-settlement.sql)을
     `psql -v ON_ERROR_STOP=1 -f claim-decision-order-settlement.sql` 로 UTF-8 한 번 실행한다. `orders.claim_decision` 의 결정 종류 check 에 `ORDER_SETTLEMENT` 를 더한다.
     첫 SELECT(preflight)는 `claim_decision` 의 check 전부를 보인다 — 기대는 정확히 2행(`ck_claim_decision_fields` · `claim_decision_kind_check`)이다.
     종류 check 의 이름이 다르거나 둘 이상이면 멈추고 실제 이름으로 스크립트를 고친다. 한 트랜잭션 · `lock_timeout 5s` 라 실패하면
     아무것도 바뀌지 않고, 다시 적용해도 같은 check 다. `claim_decision` 을 짧게 잠그므로 한가한 시간에 적용한다.
  2. 켜기 전 확인: `select pg_get_constraintdef(oid) from pg_constraint where conname = 'claim_decision_kind_check';` 결과에 `ORDER_SETTLEMENT` 가 있어야 한다.
     DDL 없이 켜면 정리 실행이 저장 없이 503 `ORDER_077` 로 끝난다.
  3. 모든 인스턴스가 새 버전이 된 뒤 플래그를 켠다. **켜서 정리 이력(`ORDER_SETTLEMENT`)이 한 줄이라도 생긴 뒤에는 PR-2 이전 order-service 로 되돌리지 않는다** —
     옛 버전은 그 값을 읽지 못해 그 클레임의 어드민 상세가 500 이 되고, 플래그를 꺼도 풀리지 않는다. 롤링 배포 중에 켜도 남은 옛 인스턴스에서 같다.
     롤백할 때도 check 는 되돌리지 않는다. 결정 이력 종류에 값을 더할 때마다 같은 규칙이다.
  4. 정리한 뒤의 관측: #910 대사의 `ORDER_CLEANUP_FAILED` 관측은 다음 대사 순회에서 해소된다. 지표 `commerce.order.cancellation.unsettled.total` 은 누적 카운터라 정리해도
     0 으로 돌아가지 않는다 — 경보는 증가량으로 본다.
- **반품 (#695 PR-4)** — 승인된 반품의 `RESTORATION_FAILED(ORDER_STATUS_UNEXPECTED)`(위 반품 건수 SQL)도 같은 API · 같은 플래그 · 같은 결정 이력 종류(`ORDER_SETTLEMENT`)로 정리한다.
  - **추가 DDL 없음** — PR-2 의 `claim-decision-order-settlement.sql` 이 이미 적용돼 있으면 된다. 반품 정리가 만드는 행(`REFUNDED` + 다음 시각 · 결정 칸, `COMPLETED` + 결정 칸,
    승인 기록 그대로)은 B1 check(`ck_claim_return_next_attempt` · `ck_claim_return_approval` · `ck_claim_admin_decision`)가 이미 받는다. product · delivery · payment 배포도 필요 없다.
  - **주의 — 플래그가 이미 켜진 환경은 이 배포로 반품 정리가 열린다.** 따로 켜는 스위치가 없다. 배포 전에 위 반품 건수 SQL 로 대상을 보고, 반품 정리를 아직 열지 않으려면
    배포 전에 플래그를 끈다(끄면 취소 정리도 함께 닫힌다).
  - 재고는 승인 기록 `restock` 을 따른다 — `true` 면 정리 뒤 재고를 되돌리고(재시도 스케줄러가 꺼져 있으면 503 `ORDER_040`), `false` 면 같은 커밋에서 완료로 닫는다.
    반품 물건을 손으로 재고에 넣었거나 SQL 로 보정한 건은 `restock=true` 여도 정리 API 를 쓰지 않는다(재고를 한 번 더 되돌린다) — 이슈에 아이디만 적고 대표 결정을 받는다.
    미리보기는 `restock=true` 반품에 표시 전용 안내 `MANUAL_RESTOCK_CHECK`(수동 재고 조정 확인)를 붙인다 — 정리 전에 어드민 재고 조정 이력에서 이 클레임 수량이 이미
    들어갔는지 확인한다. 들어갔으면 정리하지 않고 위 런북으로 넘긴다.
  - 배송 완료 주문에 다른 반품이 진행 중이면 정리할 수 없다(409 `ORDER_074`). 그 반품의 상태로 나눈다.
    - **승인 전(`REQUESTED`)** — 승인 · 거절도 주문이 반품 요청이어야 해 409 `ORDER_042` 로 막힌다. 어드민으로 풀 길이 없으니 개발자 런북 대상이다(이슈에 아이디만 적고
      대표 결정을 받는다).
    - **승인됨(`APPROVED`) · 환불 실패(`REFUND_FAILED`)** — 재시도(스케줄러 · 어드민 다시 시도)가 환불을 기록하면 주문이 반품 요청이 아니라 같은 fail-closed
      (`RESTORATION_FAILED(ORDER_STATUS_UNEXPECTED)`)로 닫힌다. 그 뒤에는 열린 반품이 없어 두 반품을 하나씩 정리할 수 있다(안내 `OTHER_UNSETTLED_RETURN`).
  - 구매 확정 주문은 전 수량이 환불돼도 상태를 되돌리지 않는다.
  - 관측: 지표 `unsettled.total` 과 #910 대사 분류는 취소만 센다 — 반품 건은 위 SQL 과 ERROR 로그 `return refunded but …` 로 본다.
  - 롤백: 반품 정리 이력이 생긴 뒤 PR-4 이전 버전으로 돌려도 이력 종류는 같아 상세는 읽힌다(그 버전의 미리보기는 반품을 "정리 대상 아님"으로 본다).

### 어드민 클레임 결정 이력 (#694)

- 새 order-service 기동 전에 [claim-decision.sql](../service/order-service/src/test/resources/ddl/claim-decision.sql)을
  `psql -v ON_ERROR_STOP=1 -f claim-decision.sql`로 1회 적용한다. 기존 클레임 행과 결정 칸을 보존하고, 새 테이블에서 배포 뒤 결정을 기록한다.
- 앱을 이전 버전으로 롤백할 때는 테이블과 이미 기록된 이력을 유지한다. 이전 버전 인스턴스가 처리한 결정은 기존 마지막 결정 칸에만 남으므로
  운영에서 이력 기록 시작 시점은 새 버전으로 전환이 끝난 시점으로 본다.

### 출고 묶음 주문 점유 배포 (#742 PR-A · PR-B)

새 delivery-service 는 출고 묶음이 주문을 점유하는 칼럼 `delivery.picking_order.open_order_id` 와 유일 키, 묶음을 닫은 시각 `delivery.picking_batch.closed_at` 을 쓴다
(규칙은 `api-design-guide.md` §2-20, 결정은 [출고 묶음 재편입 결정](picking-batch-reentry-decision.md)). 새 delivery-service 기동 **전**(dev · local 포함 —
`ddl-auto=update` 는 칼럼 · 유일 키를 먼저 만들 수 있으나 `exclusion_reason` check 교체 · backfill · `ck_picking_order_open_order_id` 는 하지 않는다)에
[picking-order-open-order-id.sql](../service/delivery-service/src/test/resources/ddl/picking-order-open-order-id.sql)을 `psql -v ON_ERROR_STOP=1 -f` 로 UTF-8 한 번 실행한다.
PR-A · PR-B 의 DDL 을 이 한 파일에 합쳤다 — PR-A 판을 이미 돌린 dev · local 도 한 번 더 돌린다(점유는 그대로이고 `closed_at` 만 더해진다).
테이블이 아직 없는 환경은 생성 스냅숏(`ddl/delivery-schema.sql`)을 처음 적용하면 되고 이 스크립트는 필요 없다.

순서: ① 출고 묶음 생성 중지 공지(검수 · 송장은 계속해도 된다) → ② 위 스크립트 → ③ 사후 점검 · 밀린 행 현장 공지 → ④ 새 delivery-service 를 모든 인스턴스에 배포 →
사후 점검 한 번 더 → ⑤ 생성 재개. **묶음 닫기도 ⑤ 뒤부터 쓴다** — 혼합 배포 중 이전 버전 인스턴스는 `closed_at` 을 모르고 닫힌 묶음에도 검수를 기록한다.
④ 동안 이전 버전 인스턴스는 밀린 행의 검수도 받는다(`DELIVERY_044` 를 모른다) — ⑤까지는 ③의 현장 공지가 유일한 방어다.

- **릴리스 게이트** — 운영 배포는 PR-A · PR-B1 · PR-B2(담긴 묶음 조회 holdings) · PR-C(FE 작업대: `041`~`044` 안내 · 담긴 묶음 링크 · 닫기 버튼)가 모두
  develop 에 들어간 뒤 함께 한다. 닫기 버튼과 담긴 묶음 찾기 없이 운영하면 생성 응답을 잃었거나 `041` 을 받은 주문이 어느 묶음에 있는지 찾지 못해 작업에서 빠진다.
  **릴리스 점검**: develop → main 릴리스에 넷 중 일부만 들어가지 않게 한다 — 모자라면 릴리스에서 #742 PR 을 모두 빼거나 릴리스를 미룬다.
- 스크립트는 한 트랜잭션(`lock_timeout` 2초 · `statement_timeout` 30초)에서 `picking_batch` · `picking_order` 를 함께 잠그고 → 자기 점검 → `closed_at` 칼럼 ·
  주석 → `open_order_id` 칼럼 · 주석 → 사유 check 에 `IN_ANOTHER_BATCH` 추가 → backfill → `uk_picking_order_open_order_id` · `ck_picking_order_open_order_id` 순서로 적용한다.
  잠금 순서가 앱과 같지 않을 수 있다(생성은 `picking_order` 를 먼저 읽는다). 그래서 운영 중 재실행도 생성 · 닫기 중지 공지 뒤에 돌리고, 잠금 대기 초과(`55P03`) ·
  교착(`40P01`)이면 아무것도 바뀌지 않았으니 다시 돌린다. 자기 점검은 `exclusion_reason` 을 보는 check 가(두 이름 있는 check 를 빼고) 열 check
  `picking_order_exclusion_reason_check` 하나뿐인지, `open_order_id` 가 이미 있으면 `bigint` 인지, `closed_at` 이 이미 있으면 `timestamp(6) with time zone` 인지 보고,
  아니면 `P0001` 로 아무것도 바꾸지 않는다.
- **backfill** — 닫힌 묶음과 제외 행을 뺀 대상 행 가운데 주문별 최신 묶음(`picking_batch.created_at` 내림차순, 같으면 묶음 아이디가 큰 쪽)의 행만 점유한다. 이미 점유된
  주문과 대상 행이 닫힌 묶음에 하나라도 있는 주문은 건너뛴다(첫 배포에는 닫힌 묶음이 없어 결과가 같다). 기존 중복 묶음의 행 · 품목 · 검수 이력은 지우지 않는다.
  최신이 아닌 묶음의 대상 행은 **밀린 행**이다 — 그 묶음은 열린 묶음이고 행은 대상이지만 주문을 점유하지 않는다(`open_order_id` null).
  밀린 행의 검수는 409 `DELIVERY_044` 로 막히지만 그 주문의 수량은 밀린 묶음의 합계 · 피킹 리스트에 남는다 — 현장 공지가 1차 방어다.
- **밀린 행 목록 · 현장 공지** — ③에서 아래 질의로 뽑아 "이 주문은 `holding_batch_id` 묶음에서만 작업한다"고 현장에 공지한다. 밀린 묶음은 공지 뒤 닫아도 된다.
  FE 작업대(#742 PR-C)는 밀린 주문의 검수를 막고 담긴 묶음 링크를 보이지만, 배포 창에 이전 FE 가 남아 있으면 `043` · `044` 가 "결과를 확인하지 못했다 — 같은
  수량으로 다시 보내도 된다" 안내로 보일 수 있으므로, 공지에 "`043` · `044` 는 다시 보내도 같다"를 넣는다.

  ```sql
  select po.batch_id, po.order_id, held.batch_id as holding_batch_id from delivery.picking_order po
    join delivery.picking_batch b on b.id = po.batch_id
    join delivery.picking_order held on held.open_order_id = po.order_id
   where po.exclusion_reason is null and po.open_order_id is null and b.closed_at is null
   order by po.order_id, po.batch_id;
  ```

- **사후 점검**은 ③(스크립트 직후)과 ④ 뒤 · ⑤ 직전에 두 번 돌린다. 세 질의 모두 0행이어야 한다. 0행은 점검 시점까지 남은 행만 말한다 — 생성 중지가 지켜졌다는
  증거가 아니라서 재개 직전에 다시 본다.
  - ① 점유 행이 없는 열린 묶음 대상 주문 — 배포 창에서 나오면 이전 버전이 점유 없이 만든 묶음의 주문이다. 생성을 멈춘 채 스크립트를 다시 돌린다(그 주문의 최신 열린 묶음이
    점유한다). 0행 기대는 배포 창에서만이다 — 닫기를 쓰기 시작한 뒤 나오는 밀린 행은 정상이다(점유 묶음을 닫아 풀린 주문). 스크립트는 그 행을 올리지 않는다 —
    밀린 묶음은 생성 때의 옛 스냅숏이다. 그 밀린 묶음을 닫고 새 묶음(새 스냅숏)으로 다시 담는다.

    ```sql
    select po.order_id, po.batch_id from delivery.picking_order po
      join delivery.picking_batch b on b.id = po.batch_id
     where po.exclusion_reason is null and po.open_order_id is null and b.closed_at is null
       and not exists (select 1 from delivery.picking_order held where held.open_order_id = po.order_id);
    ```

  - ② 점유 묶음보다 늦게 만든 열린 묶음의 비점유 대상 행 — 나오면 점유가 정해진 뒤 이전 버전 인스턴스가 같은 주문으로 묶음을 더 만든 것이다. **스크립트 재실행으로 고쳐지지
    않는다**(backfill 은 이미 점유된 주문을 건너뛴다). 그 묶음 · 주문을 현장에 공지하고 어느 묶음에서 작업할지 수동으로 판정한다 — 쓰지 않을 묶음은 닫는다.

    ```sql
    select po.batch_id, po.order_id, held.batch_id as holding_batch_id from delivery.picking_order po
      join delivery.picking_batch b on b.id = po.batch_id
      join delivery.picking_order held on held.open_order_id = po.order_id
      join delivery.picking_batch hb on hb.id = held.batch_id
     where po.exclusion_reason is null and po.open_order_id is null and b.closed_at is null and (b.created_at, b.id) > (hb.created_at, hb.id);
    ```

  - ③ 닫힌 묶음인데 점유가 남은 행 — 불변식 위반이라 그 묶음 상세 · 검수 · 닫기가 500 이다. `closed_at` 만 SQL 로 채우면 생긴다 — 닫기는 API 로만 한다.
    나오면 그 묶음의 `closed_at` 을 null 로 되돌리고 닫기 API 로 다시 닫는다(스크립트 재실행은 고치지 않는다).

    ```sql
    select po.batch_id, po.order_id from delivery.picking_order po
      join delivery.picking_batch b on b.id = po.batch_id
     where b.closed_at is not null and po.open_order_id is not null;
    ```

- **재실행** — 닫기를 쓰기 시작한 뒤에도 다시 돌려도 된다(위 잠금 조건대로). 닫힌 묶음의 행도, 닫힌 묶음에 담겼던 주문의 밀린 행도 점유로 올리지 않는다 —
  옛 스냅숏의 밀린 묶음을 올리면 같은 주문을 두 번 포장하거나 취소된 수량을 꺼내게 된다. 닫힌 묶음과 무관한 주문만 위 backfill 규칙대로 점유한다.
- **dev · local** — dev(`application-dev.yml`)와 기존 데이터가 있는 로컬 PostgreSQL(`application-local.yml`)도 `ddl-auto=update` 라 스크립트를 적용한다. 새 앱이 먼저 떠
  칼럼 · 유일 키를 만들었어도 그대로 돌리면 된다. 그 전까지 묶음 생성은 새 사유를 저장하지 못해 실패할 수 있다. 점유는 SQL 이 아니라 닫기 API 로 푼다.
  PR-A 시절 SQL 로 점유를 푼 dev 묶음(`closed_at` 없이 `open_order_id` 만 null)은 합본 스크립트를 다시 돌린 뒤 닫기 API 로 닫는다.
- **스크립트 없이 배포했을 때** — 운영(`ddl-auto=none`)에 스크립트 없이 새 버전이 나가면 `open_order_id` · `closed_at` 칼럼이 없어 출고 묶음 API(생성 · 상세 · CSV ·
  검수 · 닫기)가 전부 500 이다. 생성을 멈춘 채 스크립트를 적용하거나 아래 판단으로 이전 버전으로 되돌린다.
- **롤백 판단** — 아래 두 수가 모두 0 일 때만 이전 delivery-service 로 되돌린다(넓어진 check · 새 칼럼은 이전 버전에 무해하므로 그대로 둔다).
  하나라도 1 이상이면 되돌리지 않고 전진 수정한다 — 이전 버전은 그 사유를 읽지 못해 그 묶음 상세가 실패하고, 닫힌 묶음을 모른 채 검수를 기록한다.

  ```sql
  select count(*) from delivery.picking_order where exclusion_reason = 'IN_ANOTHER_BATCH';
  select count(*) from delivery.picking_batch where closed_at is not null;
  ```

  순서: 출고 묶음 생성 · 닫기 중지 공지 → 두 수 확인(모두 0) → 롤백 → 모든 인스턴스가 이전 버전인지 확인한 뒤 두 수 재확인(롤백 중에 새 버전이 쓴 것이 있어
  1 이상이면 새 버전으로 되돌려 전진 수정) → 밀린 행 현장 공지가 그대로인지 재확인. 되돌린 동안 이전 버전은 `open_order_id` 를 null 로 넣어 점유 없이 묶음을 만든다 —
  다시 배포할 때 생성을 멈추고 사후 점검 ① · ②를 돌려 ①은 스크립트 재실행, ②는 현장 공지 · 수동 판정으로 맞춘다. 별도 다운 스크립트는 두지 않는다. 새 Vault 키는 없다.
- FE 계약: 제외 사유 `IN_ANOTHER_BATCH`, 생성 409 `DELIVERY_041` · `DELIVERY_042`, 닫기 API, 상세 `closedAt` · `orders[].holding`, 검수 409 `DELIVERY_043` · `DELIVERY_044`
  가 늘었다(리뷰어 `seonghoho`). FE 작업대는 #742 PR-C 에서 이를 확정 안내 · 담긴 묶음 링크 · 닫기 버튼으로 반영했다. PR-C 가 없는 FE 에서는 단건 `043` · `044` 와
  일괄의 `043` 이 "결과를 확인하지 못했다 — 같은 수량으로 다시 보내도 된다" 안내로 떨어진다(다시 보내도 같은 `043` · `044` 다). 그래서 운영 배포는 위 릴리스 게이트대로
  PR-C 와 함께 한다.
