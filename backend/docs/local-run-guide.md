# Local Run Guide

> 백엔드를 로컬에서 빌드·테스트하고 미들웨어를 띄우는 절차다. 명령은 모두 `backend/` 에서 실행한다.

## 1. 준비물

| 도구 | 버전 | 비고 |
|------|------|------|
| JDK | 21 | Gradle toolchain 이 21 을 요구한다. 자동 내려받기는 켜 두지 않았다 |
| Docker | Compose v2 | PostgreSQL · Redis 용. 빌드·단위 테스트만 할 때는 없어도 된다 |

Gradle 은 따로 설치하지 않는다. Wrapper(`./gradlew`, Windows 는 `gradlew.bat`)가 정해진 버전(9.7.1)을 받는다.

## 2. 환경변수

```bash
cp .env.example .env
```

- `.env` 는 커밋되지 않는다 (`.gitignore`). 값의 정본은 Vault 이고, 로컬에는 **테스트 값만** 넣는다 (`secret-management.md`).
- 미들웨어만 띄울 때 필요한 칸은 `DB_USERNAME` · `DB_PASSWORD` · `REDIS_PASSWORD` 셋이다. 로컬 전용이니 아무 값이나 정해 넣는다.
- 토스 키는 `test_sk_`(또는 결제위젯 `test_gsk_`)로 시작하는 테스트 키만 쓴다. 라이브 키는 로컬에 두지 않는다.
  **#14 부터 payment-service 는 `TOSS_SECRET_KEY` 가 비었거나 형식이 틀리면 뜨지 않는다**(`payment-guide.md` §2) — 실제 결제를 하지 않을 때도 토스 상점관리자의 테스트 시크릿 키를 넣는다.
- **#41 부터 서비스 전부는, #4 부터 게이트웨이도 `JWT_PUBLIC_KEY` 가 비면 뜨지 않는다**(§6). `JWT_PUBLIC_KEY_PREVIOUS` 는 비워 둔다.
- JWT 키는 로컬에서 openssl 로 직접 만든 RSA 2048 쌍을 넣는다. dev · prod 키를 가져오지 않는다. **로컬은 쌍을 만들 때 `JWT_PRIVATE_KEY` 와
  `JWT_PUBLIC_KEY` 를 둘 다 `.env` 에 채워 둔다** — 개인키는 auth 가 토큰을 발급하는 #4 부터 읽지만, 그때 쌍을 다시 만들 필요가 없게 한다
  (쌍이 다르면 auth 가 `JWT_PRIVATE_KEY 와 JWT_PUBLIC_KEY 가 한 쌍이 아닙니다` 로 뜨지 않는다).
- 키는 **저장소 밖 디렉터리**에서 만들고, 본문을 터미널에 찍지 않고 `.env` 로 바로 보낸다(만들기 · 변환은 `security-guide.md` §6-1 · §6-2 와 같다).
  `.env` 에 남아 있는 빈 `JWT_PRIVATE_KEY=` · `JWT_PUBLIC_KEY=` 두 줄은 먼저 지운다 — 같은 키가 두 번 있으면 어느 값이 쓰이는지 헷갈린다.

  ```bash
  ENV_FILE=<저장소>/backend/.env
  openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out jwt-private.pem   # PKCS#8 (BEGIN PRIVATE KEY)
  openssl pkey -in jwt-private.pem -pubout -out jwt-public.pem                         # X.509 (BEGIN PUBLIC KEY)
  printf 'JWT_PRIVATE_KEY=%s\n' "$(grep -v '^-----' jwt-private.pem | tr -d '\r\n')" >> "$ENV_FILE"
  printf 'JWT_PUBLIC_KEY=%s\n' "$(grep -v '^-----' jwt-public.pem | tr -d '\r\n')" >> "$ENV_FILE"
  rm jwt-private.pem jwt-public.pem
  ```

  `.env` 에는 이렇게 **아머 없는 본문 한 줄이 따옴표 없이** 들어간다. 서비스는 `.env` 를 properties 로 읽어 따옴표도 값이 된다.
  값 뒤에 주석을 붙이지 않는다.
- **#51 부터 서비스 전부는 `INTERNAL_JWT_SECRET`(서비스 토큰 비밀)이 비면 뜨지 않는다.** 빈 `INTERNAL_JWT_SECRET=` 줄을 지우고
  `printf 'INTERNAL_JWT_SECRET=%s\n' "$(openssl rand -base64 32)" >> "$ENV_FILE"` 로 로컬 값을 만든다(서비스 전부가 같은 `.env` 를 읽는다).
  `INTERNAL_JWT_SECRET_PREVIOUS` 는 비워 둔다 (`security-guide.md` §9-6).
- **#66 부터 auth 는 `AUTH_LOGIN_GUARD_HASH_KEY`(로그인 · 가입 시도 이메일 HMAC 키)가 비면 뜨지 않는다** — 시도 제한(`auth.login-guard.enabled`)이 기본 켬이다.
  빈 `AUTH_LOGIN_GUARD_HASH_KEY=` 줄을 지우고 `printf 'AUTH_LOGIN_GUARD_HASH_KEY=%s\n' "$(openssl rand -base64 32)" >> "$ENV_FILE"` 로 로컬 값을 만든다.
  로컬에서 같은 이메일로 틀린 비밀번호 5번 뒤 429 `AUTH_040` 이 나오면 맞는 비밀번호도 거절된다 — 15분을 기다리거나 로컬 Redis 를 비운다(`FLUSHDB`, 로컬 전용)
  (`security-guide.md` §14). 관리자 로그인은 성공도 세고 지우지 않으므로 15분 창 안의 6번째 시도(성공 포함)부터 같은 429 다.
  잠깐 끄려면 `.env` 에 `AUTH_LOGIN_GUARD_ENABLED=false` 를 넣고(`.env.example` 의 주석 줄을 푼다 — 빈 값 줄은 두지 않는다) 다시 띄운다.
  OS 환경변수로 줘도 같다. 기동 때 `login guard disabled` warn 이 남는다.
- **#238 부터 auth 는 `AUTH_OTP_SECRET_KEY`(관리자 OTP 비밀 암호화 키)가 비면 뜨지 않는다** — OTP 를 등록한 관리자가 없어도 필수다.
  빈 `AUTH_OTP_SECRET_KEY=` 줄을 지우고 `printf 'AUTH_OTP_SECRET_KEY=%s\n' "$(openssl rand -base64 32)" >> "$ENV_FILE"` 로 로컬 값을 만든다.
  `AUTH_OTP_SECRET_KEY_PREVIOUS` 는 비워 둔다(키 회전 중에만 채운다). 테스트 설정(`application-test.yml`)의 키는 공개된 값이라 넣으면 auth 가 뜨지 않는다 —
  반드시 새로 만든다. 로컬 키를 바꾸면 그 전에 등록한 로컬 OTP 는 읽지 못하므로(`AUTH_039`) 해당 행을 지우고 다시 등록한다 (`secret-management.md`).
- **#248 부터 Eureka · 게이트웨이 · 서비스 전부는 `EUREKA_PASSWORD`(레지스트리 HTTP Basic 비밀번호)가 비면 뜨지 않는다.** 빈 `EUREKA_PASSWORD=` 줄을 지우고
  `printf 'EUREKA_PASSWORD=%s\n' "$(openssl rand -hex 32)" >> "$ENV_FILE"` 로 로컬 값을 만든다(모든 모듈이 같은 `.env` 를 읽는다).
  hex 로 만든다 — 영문 · 숫자 · `. _ ~ -` 밖의 문자가 있으면 Eureka 가 뜨지 않는다 (`security-guide.md` §12).
- `GATEWAY_CLIENT_IP_HASH_KEY`(클라이언트 IP 의 HMAC 키, #89)는 **게이트웨이의 `GATEWAY_CLIENT_IP_ENABLED`(`gateway.client-ip.enabled`)를 켤 때만 필요하다** —
  기본은 꺼짐이라 비워도 뜬다. 켜서 확인하려면 빈 줄을 지우고 `printf 'GATEWAY_CLIENT_IP_HASH_KEY=%s\n' "$(openssl rand -base64 32)" >> "$ENV_FILE"` 로
  로컬 값을 만든 뒤 `GATEWAY_CLIENT_IP_ENABLED=true ./gradlew :cloud:api-gateway:bootRun` 으로 띄운다(`.env` 의 `GATEWAY_CLIENT_IP_ENABLED=false` 를 `=true` 로 바꿔도 된다 —
  OS 환경변수가 `.env` 보다 우선한다). 켜면 비로그인 쓰기 요청을 IP 로 세고, 하류 서비스에 `X-Client-Subject`(IP 의 HMAC)가 실린다 (`security-guide.md` §7-3).
  `GATEWAY_TRUSTED_PROXIES` 는 비워 둔다 — 로컬은 프록시 없이 붙는다(켰는데 비어 있다는 WARN 한 줄이 기동 로그에 남는 것은 정상이다).
  프론트 BFF 를 거치면 비로그인 요청이 모두 BFF 주소 한 버킷 · 같은 `X-Client-Subject` 가 된다.

## 3. 미들웨어 (PostgreSQL · Redis · Kafka)

```bash
docker compose -f docker-compose-local.yml up -d --wait   # healthcheck 통과까지 기다린다
docker compose -f docker-compose-local.yml down           # 종료 (데이터 유지)
docker compose -f docker-compose-local.yml down -v        # 데이터까지 삭제
```

| 서비스 | 주소 | 비고 |
|--------|------|------|
| PostgreSQL 17 | `localhost:5432/commerce_foundry` | 스키마 `auth` · `product` · `orders` · `payment` · `delivery` · `operations` · `support` |
| Redis 7.4 | `localhost:${REDIS_PORT}` (기본 6379) | 비밀번호 필수 |
| Kafka 4.3 (KRaft 단일 노드) | `localhost:${KAFKA_PORT}` (기본 9092) — 서비스는 `KAFKA_BOOTSTRAP_SERVERS` | 인증 없음(로컬 전용). 토픽 자동 생성 꺼짐 |

- 스키마는 `docker/postgres/init/01-create-schemas.sql` 이 **빈 볼륨으로 처음 뜰 때만** 만든다.
  스키마를 추가했다면 `down -v` 후 다시 올린다.
  데이터를 지우지 않으려면 떠 있는 컨테이너에서 그 스키마만 만든다 (`backend/` 에서, 예: operations):
  `docker compose -f docker-compose-local.yml exec postgres sh -c 'psql -U "$POSTGRES_USER" -d commerce_foundry -c "CREATE SCHEMA IF NOT EXISTS operations"'`
- **Kafka 토픽은 앱이 만들지 않는다**(#310) — 브로커 자동 생성을 꺼 두었다. `docker/kafka/topics.txt` 에 적은 토픽을 스크립트로 만든다(`backend/` 에서):
  `sh docker/kafka/create-topics.sh` — 목록 이름 앞에 namespace `commerce-foundry.local` 을 붙이고 DLT(`.dlt`)도 같이 만든다
  (예: `order.order-expired` → `commerce-foundry.local.order.order-expired`). 이미 있는 토픽은 건너뛰므로 여러 번 돌려도 된다.
  `.env` 의 `KAFKA_NAMESPACE` 는 `commerce-foundry.local` 그대로 둔다 — 서비스가 그 namespace 의 토픽을 찾는다. 이름 규칙 · 토픽 추가 절차는 `deploy-guide.md` §4-4.
  Kafka 는 볼륨이 없다 — 컨테이너를 다시 시작해도 남지만 `down` 하면 토픽 · 메시지가 사라지니 다시 올린 뒤 스크립트를 돌린다.
  토픽 · 메시지 확인: `docker compose -f docker-compose-local.yml exec kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:19092 --list`
  (컨테이너 안 도구는 내부 리스너 `localhost:19092` 를 쓴다 — `KAFKA_PORT` 를 바꿔도 같다).
- **operations-service 의 백그라운드 작업은 Kafka 실행 신호로 돈다**(#307). `.env` 의 `MESSAGING_ENABLED=false`(기본)면 작업이 등록만 되고 QUEUED 로 남는다 —
  작업을 실행해 보려면 Kafka 를 띄우고 토픽 스크립트를 돌린 뒤 `MESSAGING_ENABLED=true` 로 띄운다. 켜면 그동안 outbox 에 쌓인 신호부터 나간다.
- `MESSAGING_ENABLED=true` 면 product-service 의 주문 만료 · 취소 이벤트 컨슈머도 뜬다(#309) — `topics.txt` 가 바뀌었으면 `create-topics.sh` 를 다시 돌린다(없는 토픽이면 기동 실패).
- order-service 의 미결제 만료 스윕(#96)은 메시징과 무관하게 30초마다 돈다 — 꺼져 있으면 `order-expired` 가 `orders.outbox` 에 쌓이기만 하고(선점은 product 만료 스윕이 푼다),
  켜면 쌓인 것부터 나간다. 만료 → 선점 해제를 이벤트로 보려면 order-service · product-service 를 모두 `MESSAGING_ENABLED=true` 로 띄운다.
- compose 파일이 바뀐 PR 은 `backend-local-infra` 워크플로가 실제로 띄워 스키마 · Redis 인증 · Kafka(토픽 스크립트 · 자동 생성 꺼짐 · HOST 리스너 왕복)를 확인한다.
- database · 스키마 이름은 dev · prod 와 같다 — 환경 차이는 접속 정보뿐이다(`service-inventory.md` §4-2). 로컬 스키마에 `_local` 같은 접미사를 붙이지 않는다.
  로컬은 예외로 `DB_USERNAME` 하나(컨테이너 소유자 계정)가 스키마 전부를 쓴다 — 서비스별 앱 계정 · DDL 적용 계정 분리는 dev · prod 에만 적용한다.

## 4. 빌드 · 테스트

```bash
./gradlew :service:order-service:test --tests '*CartProcessorTest'                          # 반복 중 — 바꾼 클래스만
./gradlew :service:order-service:cleanTest :service:order-service:check --no-build-cache    # PR 직전 — 바꾼 모듈만, 테스트가 실제로 돈 결과
./gradlew compileTestJava                                                                   # 공용 모듈(core 등)을 바꿨을 때 — 전 모듈 컴파일만
```

- 로컬 검증은 **바꾼 모듈까지**다(`done-checklist.md` §1). 루트 `./gradlew check` 는 전 모듈(12개) 테스트라 로컬 기본 검증으로 쓰지 않는다 —
  PR 의 CI 가 바꾼 모듈과 그 모듈에 의존하는 모듈을, develop 의 CI 가 전 모듈을 그룹 병렬로 돌린다(아래). 여러 세션이 같은 PC 를 쓸 때의 규칙은 §4-1.
- `gradle.properties` 가 빌드 캐시를 켜 둔다. 테스트가 **실제로 돌았는지** 확인할 때는 `cleanTest` + `--no-build-cache` 를 붙인다.
  그냥 `test` 는 `UP-TO-DATE` · `FROM-CACHE` 로 건너뛰고도 성공으로 끝난다.
- CI(`backend-ci`)는 **테스트가 있어야 하는 모듈마다**(core 가 아닌 실행 모듈 전부 + `src/test/java` 가 있는 모듈) 실제 실행 건수(건너뜀 제외)를 세고,
  0건인 모듈이 있으면 실패시킨다. CI 는 이 검사를 두 단계로 나눠 한다. 로컬에서 같은 검사를 하려면 `backend` 에서 둘 다 돌린다.
  - `python ../.github/scripts/backend-ci-matrix.py .` — plan 단계. settings.gradle 의 include 가 `*/*/build.gradle` 디렉터리와 같은지 본다.
    include 를 잊은 모듈은 어느 그룹 job 에도 들어가지 않으므로 여기서만 잡힌다.
    PR 이 고를 모듈을 미리 보려면 바뀐 파일 목록을 넘긴다(CI 와 같은 git 옵션):
    `git -c core.quotePath=false diff --name-only --no-renames origin/develop...HEAD | python ../.github/scripts/backend-ci-matrix.py . --changed-files - --split-operations`
    — `-c core.quotePath=false` 를 빼면 git 이 한글 경로를 `"..."` 로 감싸 내보내고, 스크립트는 그 경로를 판단하지 못해 전 모듈로 판정한다.
  - `python ../.github/scripts/backend-test-count.py .` — 모듈별 실행 건수. CI 의 그룹 job 은 `--modules "<그룹 모듈>"` 로 자기 그룹만 센다.
- CI 는 모듈을 **그룹별 병렬 job** 으로 돌린다(`.github/scripts/backend-ci-matrix.py`).
  - 서비스를 묶어 그룹을 만들고(`product-delivery` · `auth-order`), 나머지 모듈은 기본적으로 `rest` 그룹이다.
    그룹 = job 하나다. 무료 Organization 의 동시 실행 job 한도(20) 때문에 그룹을 늘리면 PR 이 몰릴 때 Queued 대기가 길어진다(#194) —
    그룹을 쪼개기보다 job 안 병렬(`org.gradle.parallel`)에 맡긴다.
  - 일반 그룹은 `./gradlew <그룹 모듈>:check --continue --no-build-cache` 로 돌아 한 모듈의 실패가 같은 그룹의 다른 모듈 결과를 가리지 않는다.
  - PR 에서 operations-service 가 선택되면 이 모듈만 `rest` 에서 빼고 두 `ubuntu-latest` job 으로 나눈다(#1371).
    `operations-notification-aiusage` 는 `:service:operations-service:test` 로 `notification` · `aiusage` 를 실행한다.
    `operations-remaining` 은 두 패키지를 일반 `test` 에서 제외한 `:service:operations-service:check` 를 실행하고,
    이 job 에서 768m 전용 `anomalySaturationTest` 도 실행한다. 일반 `test` 와 전용 태스크가 각각 0건인지 확인한다.
    develop push 의 `rest` 와 로컬 `check` 는 전체 operations-service 테스트를 실행한다.
  - job 요약에 Gradle 실행 시간과 실제 실행 건수가 나온다. Operations 의 PR 전체 건수는 두 job 합계를 더한다.
    분할 전 `rest` 의 일반 `test` 건수와 비교할 때는 별도 행으로 집계한 `anomalySaturationTest` 를 제외한다.
  - CI 의 `product-service` 테스트만 JVM fork 2개로 실행한다. 그 외 모듈과 로컬은 기본값인 fork 1개를 쓴다. 테스트 결과는 기존처럼 모듈별 실행 건수로 확인한다.
  - 그룹 결과는 `check` job 이 모은다.
  - Gradle 홈(의존성 · wrapper)은 캐시하지만 빌드 캐시(`caches/build-cache-1`)는 담지 않는다. 캐시는 develop push 실행만 쓰고 PR은 읽기만 한다.
    캐시는 matrix 의 `cache_group`(그룹 이름, `operations-*` 두 job 은 `rest`)으로 찾는다(#1758). setup-gradle 의 기본 키는 matrix 값 전체의
    해시라 PR 이 모듈 일부만 고르면 develop 캐시와 해시가 달라 다른 그룹의 캐시를 복원했고, 없는 라이브러리를 Maven Central 에서 받다 429 로 실패했다.
    PR 로그의 `Restore Gradle state from cache` 에서 요청 키와 적중 키의 `[...]` 가 같은 그룹 이름인지 본다.
  - 설정 캐시는 GitHub Actions secret `GRADLE_ENCRYPTION_KEY`가 있는 실행에서 켠다. 저장소 관리자가 base64 AES 키를 등록하면
    [setup-gradle v4](https://github.com/gradle/actions/blob/v4/docs/setup-gradle.md#saving-configuration-cache-data)가 설정 캐시를 암호화해 저장·복원한다.
    키가 없는 실행과 외부 포크 PR은 기본 빌드 경로를 사용한다.
  - 첫 develop 실행은 설정 캐시를 저장한다. 이후 같은 입력의 PR 그룹에서 `Reusing configuration cache`와 테스트 실행 건수 표를 확인한다.
    전후 비교에는 같은 그룹과 비슷한 변경 범위를 사용한다. `--no-build-cache`와 테스트 집계·건너뜀 검증은 설정 캐시 사용 여부와 관계없이 적용한다.
- **PR 은 바꾼 모듈과 그 모듈에 의존하는 모듈만 돌린다**(#179). develop push 는 전 모듈이다. plan job 요약에 고른 모듈과 이유가 남는다.
  - 문서(`backend/docs/**` · `backend/*.md`) · 로컬 인프라(`.env.example` · `docker-compose-local.yml` · `docker/**`)만 바꾼 PR 은 backend-ci 가 아예 뜨지 않는다(#194).
    예외로 `docs/api-design-guide.md` 는 api-gateway 테스트가 오류 코드 표를 대조하므로 바꾸면 rest 그룹(api-gateway)이 돈다.
  - frontend 만 바꾼 PR 은 frontend-ci 만, backend 만 바꾼 PR 은 backend-ci 만 돈다(각 workflow 의 `paths`).
  - 모듈 안 파일 → 그 모듈. 모듈 의존은 각 `build.gradle` 의 `project(':...')` 로 읽어, 바꾼 모듈에 직 · 간접으로 의존하는 모듈을 더한다
    (예: `core/shared-commerce` 를 바꾸면 product · order · payment · delivery 도 돈다).
  - 빌드 설정(`build.gradle` · `settings.gradle` · `gradle.properties` · `gradle/**` · `gradlew*`)이나 `backend-ci.yml` · `.github/scripts/backend-*` ·
    `.github/actions/**` 를 바꾸면 전 모듈이다. 판단하지 못한 backend 파일도 전 모듈로 둔다.
  - **판단이 애매하면 덜 돌지 않고 전 모듈이다**(#211). git 이 따옴표로 감싼 경로(`"` · `\` · 제어문자가 든 경로)나 UTF-8 로 읽지 못한 경로가 있을 때,
    build.gradle 의 의존을 다 읽지 못했을 때(`project(':x')` · `project(path: ':x')` 가 아닌 형식 — `projects.x` 타입 세이프 접근 · 괄호 없는
    `project ':x'` 등, 루트 · 그룹 `build.gradle` 의 project 참조, `apply from`)가 그렇다. plan job 요약에 그 이유가 남는다.
  - 문서 제외(`backend/docs/**` · `*.md`)는 모듈 밖 문서에만 해당한다. 모듈 안 `*.md`(예: `service/auth-service/README.md`)는 모듈 안 파일이라 그 모듈이 돈다.
  - **모듈 밖 파일을 읽는 테스트는 그 모듈 `build.gradle` 에 `inputs.file(rootProject.file('...'))`(디렉터리면 `inputs.dir(...)`)로 선언한다**
    (예: api-gateway 의 `docs/api-design-guide.md` 경로 소유 표 대조). CI 는 이 선언으로 그 파일(디렉터리면 그 아래 파일)만 바뀐 PR 에서도
    그 모듈을 돌리고(그 파일이 다른 모듈 안에 있으면 두 모듈 다), Gradle 도 이 선언으로 테스트를 다시 돌릴지 판단한다.
    선언이 없으면 문서만 바뀐 PR 에서 그 테스트가 돌지 않는다. CI 는 `rootProject.file('<backend 기준 경로>')` 의 문자열 인자만 읽는다 —
    `rootDir` · `layout.projectDirectory` · `getRootProject()` · `isolated.rootProject` · `parentFile` · `new File(...)` · `Path.of(...)` ·
    `file('../...')` · 변수 인자처럼 경로를 풀 수 없게 쓰면 PR 마다 전 모듈이 돈다(CI 는 형식을 나열해 잡으므로 이 밖의 형식도 쓰지 않는다).
    **선언한 파일이 `backend/docs/**` · `backend/*.md` · `.env.example` · `docker-compose-local.yml` · `backend/docker/**` 아래면**
    `backend-ci.yml` 의 `paths`(pull_request · push 두 곳)에 그 파일 재포함 패턴도 더한다(제외 패턴 뒤에) — 그러지 않으면 그 파일만 바뀐 PR 에서
    workflow 자체가 뜨지 않는다(`api-design-guide.md` 가 그 예다).
- 서비스(`service/*`)의 컨텍스트 로딩 테스트(`*ApplicationTests`)는 H2(PostgreSQL 모드) test 프로파일로 돈다. Docker 없이 로컬에서도 실행된다.
  락 · `timestamptz` · 인덱스처럼 엔진에 기대는 동작은 여기서 검증하지 않는다. 리포지토리 테스트는 Testcontainers(PostgreSQL)로 따로 두고
  CI 에서 돌린다 (`bootstrap-conventions.md` "컨텍스트 로딩 테스트").

### 4-1. 같은 PC 에서 여러 세션 · 에이전트가 돌 때

Claude 세션이나 하위 에이전트 여러 개가 worktree 를 나눠 같은 PC 에서 빌드하면, 세션마다 Gradle 데몬과
모듈별 테스트 JVM(각자 Spring 컨텍스트)이 동시에 떠 PC 가 느려진다.

- 검증 범위를 §4 대로 좁힌다 — 반복 중에는 `--tests`, PR 직전에는 바꾼 모듈만, 전 모듈은 CI.
- 여러 모듈 check 같은 무거운 빌드는 한 번에 한 세션만 돌린다.
- product-service의 테스트 JVM은 최대 힙 1GB다. Gradle 데몬의 `org.gradle.jvmargs`와
  테스트 worker 힙은 별개다([Gradle 메모리 설정](https://docs.gradle.org/current/userguide/config_gradle.html)).
  클래스 전용 PostgreSQL·내장 Kafka 테스트는 `@DirtiesContext(AFTER_CLASS)`로 캐시에서 컨텍스트를 제거하고 풀·브로커를 해제한다.
  이때 create-drop H2 스키마가 다른 캐시된 컨텍스트에 영향을 주지 않도록 카테고리 교체 테스트는 전용 H2 DB를 사용한다.
  product 테스트의 OOM은 `ExitOnOutOfMemoryError`로 즉시 실패시키며, 테스트 제외나 대기 시간 상향으로 감추지 않는다.
- order-service의 테스트 JVM은 **CI 에서만** 최대 힙 1.5GB다(#731). Testcontainers 통합 시험까지 돌아 캐시되는 컨텍스트가 많기 때문이다.
  로컬은 Gradle 기본 512MB 그대로다(Docker 통합 시험이 건너뛰어지고, 같은 PC 를 여러 세션이 쓴다). OOM 은 `ExitOnOutOfMemoryError` 로 즉시 실패한다.
  새 `@SpringBootTest` 는 가장 가까운 기존 시험과 오버라이드 빈 · 속성을 맞춰 컨텍스트 수를 늘리지 않는다.
- 데몬은 켠 채로 쓴다(저장소 기본값). `--no-daemon` 은 매번 JVM 을 새로 띄워 느리다 — JVM 크래시 직후 한 번 다시 돌릴 때만 쓴다(§6).
  **`./gradlew --stop` 은 쓰지 않는다** — 같은 Gradle 버전의 데몬을 모두 내려 같은 PC 의 다른 세션 빌드까지 끊긴다.
- 개인 설정 `~/.gradle/gradle.properties`(Windows 는 `%USERPROFILE%\.gradle\gradle.properties`)는 저장소 설정보다 우선하고,
  팀원 · CI 에는 영향이 없다. 여러 세션을 돌리는 PC 에 권한다.

  ```properties
  # 빌드 하나가 동시에 쓰는 워커 수 — 코어 수의 절반 이하(예: 8코어면 4)
  org.gradle.workers.max=4
  # 쉬는 데몬을 10분 뒤 내린다(기본 3시간) — 세션마다 남는 데몬 메모리를 돌려받는다
  org.gradle.daemon.idletimeout=600000
  ```

  - 개인 파일에 `org.gradle.jvmargs` 를 두면 저장소의 `-Xmx2g` 를 통째로 덮는다. 다른 프로젝트 때문에 둬야 하면 데몬 힙이 그 값으로 줄어든다는 점을 알고 쓴다.
  - 데몬을 끄는 `org.gradle.daemon=false` 는 두지 않는다.
- JDK 21.0.4(Windows)에서 데몬 · 테스트 JVM 이 `EXCEPTION_ACCESS_VIOLATION` 으로 죽는 일이 반복됐다. 최신 21.0.x 패치로 올린다(§6).

## 5. 서비스 실행

Eureka → 게이트웨이 → 서비스 순서로 터미널을 하나씩 열어 띄운다. **Eureka 가 먼저 떠 있어야 한다** — 게이트웨이 · 서비스는 기동 때 Eureka 에 등록하지 못하면 멈춘다(#248).
Eureka 는 DB · Redis 가 필요 없고 `backend/.env` 의 `EUREKA_PASSWORD`(§2)만 필요하다. 게이트웨이 · 서비스도 같은 값을 읽는다.
**게이트웨이는 #4 부터 `backend/.env` 의 `JWT_PUBLIC_KEY` 와 `REDIS_HOST` · `REDIS_PORT` · `REDIS_PASSWORD`(§2)가 필요하다** — 토큰을 검증하고
로그아웃 차단 목록(Redis)을 읽는다(`security-guide.md` §7). Redis 가 꺼져 있어도 뜨고 공개 경로는 통과하지만(fail-open), 토큰을 붙인 어드민 요청은 503 이다.
도메인 서비스는 PostgreSQL(§3)과 `backend/.env` 의 `DB_URL` · `DB_USERNAME` · `DB_PASSWORD` · `JWT_PUBLIC_KEY` · `INTERNAL_JWT_SECRET`(§2)가 필요하다.
**auth-service 는 #4 부터 `JWT_PRIVATE_KEY`(발급 개인키 — `JWT_PUBLIC_KEY` 와 한 쌍이어야 뜬다, `security-guide.md` §6)와 `REDIS_HOST` · `REDIS_PORT` · `REDIS_PASSWORD` 도 필요하다** —
refresh 토큰을 저장하고 로그아웃 차단 목록을 쓴다(게이트웨이와 같은 Redis). Redis 가 꺼져 있어도 뜨지만 로그인 · 재발급 · 로그아웃은 503(`AUTH_013`)이다.
support-service(#470)도 `REDIS_HOST` · `REDIS_PORT` · `REDIS_PASSWORD` 가 있어야 뜬다(기동 가드). 연결은 처음 쓸 때 맺으므로 Redis 가 꺼져 있어도 뜬다.

```bash
./gradlew :cloud:service-discovery:bootRun    # Eureka 서버 — 8761 (local 은 127.0.0.1 에만 묶인다)
./gradlew :cloud:api-gateway:bootRun          # API 게이트웨이 — 8000
./gradlew :service:auth-service:bootRun       # 8081
./gradlew :service:product-service:bootRun    # 8082
./gradlew :service:order-service:bootRun      # 8083
./gradlew :service:payment-service:bootRun    # 8084
./gradlew :service:delivery-service:bootRun   # 8085
./gradlew :service:operations-service:bootRun # 8086
./gradlew :service:support-service:bootRun    # 8087
```

- **`bootRun` 은 `SPRING_PROFILES_ACTIVE` 가 없거나 비어 있으면 `local` 프로파일로 뜬다** (`backend/build.gradle`). 빌드한 jar 를 `java -jar` 로
  띄울 때는 적용되지 않는다 — 배포 환경이 프로파일을 빠뜨려도 로컬 설정으로 뜨지 않게 하려는 것이다.
- 로컬 전용 설정은 모듈의 `application-local.yml` 에 있다.

| 모듈 | `application-local.yml` 이 하는 일 |
|------|-------------------------------------|
| service-discovery | `server.address: 127.0.0.1` (같은 LAN 에서 레지스트리를 조작하지 못하게), self-preservation 끔 |
| api-gateway | `backend/.env` 읽기(#4), CORS 허용 origin 기본값 `http://localhost:3000`. 공통 `application.yml` 의 기본값은 비어 있다(닫힘). dev 라우트(헬스 · Swagger UI) 켬 |
| 서비스 전부 | `backend/.env` 읽기, `ddl-auto: update`, Snowflake 고정값(`bootstrap-conventions.md` 배정표), Swagger 열기 |

| 확인 URL | 기대 |
|----------|------|
| `http://localhost:8761` | Eureka 대시보드(local 만). 브라우저가 묻는 사용자는 `eureka`, 비밀번호는 `.env` 의 `EUREKA_PASSWORD`. 띄우고 30초쯤 지나면 `API-GATEWAY` 와 서비스 전부가 등록된다 |
| `http://localhost:8761/actuator/health` | `"status":"UP"` |
| `http://localhost:8000/actuator/health` | `"status":"UP"` (actuator 는 `health` 만 노출한다) |
| `http://localhost:8000/health/{service-id}` (예: `/health/product-service`) | `"status":"UP"` — 게이트웨이 경유 서비스 헬스 체크. local · dev 만 |
| `http://localhost:8000/swagger-ui.html` | Swagger UI. 상단 목록에서 서비스 · 고객 / 어드민 문서를 고른다. local · dev 만 |
| `http://localhost:8000/api/v1/products` | 서비스가 떠 있지 않으면 `503` + `GATEWAY_002` 봉투 (`api-design-guide.md` §2-1). 떠 있으면 아직 API 가 없어 서비스가 낸 `404` 를 그대로 중계한다 |
| `http://localhost:<서비스 포트>/api/v1/admin/x` (예: `8082`) | 토큰 없이 부르면 `401` + `SECURITY_001` 봉투 — 서비스에 Resource Server 가 걸려 있다 (`security-guide.md` §5) |

- 게이트웨이가 읽는 `EUREKA_HOST` · `GATEWAY_CORS_ALLOWED_ORIGINS` 는 기본값(yml · `application-local.yml`)이 로컬 값과 같다. 바꿀 때는 환경변수로 넘긴다: `GATEWAY_CORS_ALLOWED_ORIGINS=http://localhost:3000,http://localhost:3001 ./gradlew :cloud:api-gateway:bootRun`
- 서비스는 `application-local.yml` 의 `spring.config.import: optional:file:../../.env[.properties]` 로 `backend/.env` 를 읽는다.
  OS 환경변수가 `.env` 값보다 우선한다.
  - 경로는 **작업 디렉터리 기준**이다. `bootRun` 은 작업 디렉터리가 모듈 디렉터리라 맞는다.
  - IDE 로 띄울 때는 실행 구성의 작업 디렉터리를 모듈 디렉터리(`backend/service/<서비스>`)로 둔다.
  - 작업 디렉터리가 다르면 `optional` 이라 조용히 건너뛰고 §6 의 `'url' must start with "jdbc"` 로 실패한다.
- 헬스 체크 · Swagger 통합은 게이트웨이의 `gateway.dev-routes.enabled` 로 열고 닫는다(local · dev 만 `true`).
  운영의 헬스 체크는 게이트웨이를 거치지 않고 내부망에서 서비스에 직접 붙는다.
- Vault 주입 방식은 #32 에서 정한다.

### 5-1. Gateway 라우트와 Eureka 등록 점검 (#1243)

```bash
./gradlew :cloud:api-gateway:cleanTest :cloud:api-gateway:test --tests '*RegistrationSmokeTest' --no-build-cache
```

합성 테스트에서 Gateway 라우트의 `lb://` 대상과 auth · product · order · payment · delivery · operations · support 서비스의
`spring.application.name`을 대조한다. 대표 GET은 루프백 하류로 전달하고, 서비스별 응답 표식으로 실제로 선택된 대상을 확인한다.
Eureka 등록 판정에는 UP만 남기기 전의 합성 인스턴스 목록을 사용해 등록 누락, UP 인스턴스 없음, 이름 불일치를 구분한다.
실패 진단에는 코드에서 확정한 서비스 이름과 고정 사유만 남긴다.
기대 그룹이 없고 다른 그룹에 기대 이름의 인스턴스가 있으면 이름 불일치로 판정한다.
그룹과 인스턴스 이름이 모두 기대와 달라 어느 서비스인지 확인할 근거가 없으면 등록 누락으로 판정한다.

배포 준비 회귀는 같은 `GET /api/v1/admin/notifications/unread-count`에 합성 어드민 JWT를 사용한다.
실제 Eureka 클라이언트 접속을 끄고 합성 스냅샷을 Spring Cloud Eureka 어댑터에 공급한다. Gateway와 하류는 루프백에서 뜬다.
각 사례는 Eureka 등록을 먼저 판정하고, 등록 실패 시 준비 점검을 중단한다. 테스트는 비교 증거로 같은 GET의 HTTP 결과를 별도로 확인한다.
위 명령을 실행한 뒤 JUnit XML에서 네 사례의 결과를 확인할 수 있다.

```bash
python3 - <<'PYTHON'
from xml.etree import ElementTree

suite = ElementTree.parse(
    "cloud/api-gateway/build/test-results/test/"
    "TEST-com.commercefoundry.apigateway.route.GatewayRouteRegistrationSmokeTest.xml"
).getroot()
cases = [case.attrib["name"] for case in suite.findall("testcase")
         if case.attrib["name"].startswith("operations-service ")]
if len(cases) != 4 or any(suite.attrib[key] != "0" for key in ("failures", "errors", "skipped")):
    raise SystemExit("Gateway 배포 준비 회귀 4건의 통과를 확인하지 못했습니다.")
print("\n".join(cases))
PYTHON
```

```text
operations-service "REGISTRATION_MISSING" ["MISSING"] -> HTTP 503 GATEWAY_002
operations-service "REGISTRATION_NOT_UP" ["DOWN"] -> HTTP 503 GATEWAY_002
operations-service "REGISTRATION_NAME_MISMATCH" ["WRONG_GROUP"] -> HTTP 503 GATEWAY_002
operations-service "ROUTING_FAILED" ["WRONG_VIP"] -> HTTP 503 GATEWAY_002
```

`WRONG_GROUP`은 인스턴스 이름은 맞지만 Eureka 그룹과 VIP가 다른 이름인 경우다.
`WRONG_VIP`는 그룹과 인스턴스 이름이 일치하고 상태가 UP이다. VIP만 달라 Gateway의 `lb://operations-service`가
하류 인스턴스를 선택하지 못한다. 네 사례 모두 HTTP 503 `GATEWAY_002`이므로, 배포 실패 원인은 Eureka 판정과 HTTP 결과를 함께 보고 결정한다.

[Gateway Jenkins 진입점](../../Jenkinsfile-api-gateway)이 공용 배포 스크립트의
[`verifyDevRegistry`](../../Jenkinsfile.backend-common.groovy)를 호출한다. 이 개발 배포 단계는 컨테이너 안정화 뒤 등록을 확인한다.
등록 확인 뒤의 대표 GET 확인 절차는 [배포 가이드 §5](deploy-guide.md#5-헬스-체크--기동-순서)를 따른다.
합성 계약의 CI 진입점은 [backend-ci](../../.github/workflows/backend-ci.yml)의 Gateway 모듈 테스트다.

등록 성공 후의 명령 종료 코드는 위 합성 테스트가 Java 자식 프로세스를 띄워 확인한다. 별도로 띄운 합성 Gateway의
루프백 리스너에만 재실행하려면 `backend/`에서 아래 명령에 그 리스너의 포트를 전달한다.

```bash
./gradlew :cloud:api-gateway:gatewayDeployRouteProbe --args="<합성_Gateway_포트>"
```

이 명령은 기존 등록 확인 뒤 실행하는 경로 점검이다. `127.0.0.1`에 익명 `GET /api/v1/store/profile`만 보내며,
프록시와 리다이렉션을 사용하지 않는다. JDK는 응답 헤더 전 연결이 끊기면 같은 GET을 재전송할 수 있다.
연결과 소켓 읽기는 각각 5초, 요청 전체는 10초로 제한한다. 합성 테스트의 자식 프로세스 대기 상한은 20초다. 성공 봉투의 HTTP 200과
HTTP 404 `STORE_PROFILE_001`은 하류 도달로 기록하고 코드 `0`을 반환한다. HTTP 503 `GATEWAY_002`는
`operations-service ROUTING_FAILED HTTP_503 GATEWAY_002`와 종료 코드 `1`을 반환한다. 그 밖의 예상하지 않은 응답과
전송 실패도 코드 `1`이고, 포트 인자 오류의 자식 프로세스 코드는 `2`다. Gradle은 비정상 종료를 태스크 실패로 처리한다.
프로브 진단에는 서비스 이름과 고정 사유, 판정에 사용한 HTTP 상태와 고정 오류 코드만 담긴다.
기존 Jenkins 등록 확인과 개발 자동 배포 게이트는 위 문서의 별도 절차를 따른다.

개발 배포 후에는 승인된 환경에서 일곱 서비스의 실제 등록 이름과 UP 인스턴스를 확인하고 Gateway를 경유한 대표 GET 결과를 기록한다.
`operations-service`가 UP일 때 `ADMIN_SETTINGS_READ`가 있는 개발 어드민(ADMIN 또는 OWNER)으로
`GET /api/v1/admin/store/profile`과 `GET /api/v1/admin/notifications/unread-count`의 HTTP 200을 확인하고,
상품·주문 대표 조회와 비교한다. 쇼핑몰 정보가 미등록이면 프로필의 404 `STORE_PROFILE_001`은 하류까지 전달된 증거로 기록한다.
HTTP 401·403이면 인증·인가를 확인한 뒤 다시 조회해야 라우팅을 판정할 수 있다.
대표 조회의 자동 배포 게이트와 실제 개발 환경 확인은 별도 작업이다. 기록에는 기대 서비스 이름, 고정 판정 사유, HTTP 상태와 오류 코드만 사용한다.

## 6. 문제 해결

| 증상 | 원인 · 조치 |
|------|-------------|
| 한글이 깨진 파일이 diff 에 잡힌다 | CP949 로 저장됐다. UTF-8(no BOM)로 다시 저장한다 (`.editorconfig`) |
| `docker compose up` 이 `DB_USERNAME 을 채우세요` 로 멈춘다 | `.env` 가 없거나 칸이 비었다. §2 |
| 6379 포트가 이미 쓰이고 있다 | 다른 프로젝트의 Redis 다. `.env` 의 `REDIS_PORT` 를 바꾼다 |
| 서비스가 `Redis 설정이 기동 조건에 맞지 않습니다` 로 뜨지 않는다 | `REDIS_PASSWORD` · `REDIS_HOST` 가 비었거나 yml 에 `timeout` · `connect-timeout` 이 없다. 메시지가 가리키는 항목을 채운다 (`coding-conventions.md` §9-7) |
| 서비스가 `security.jwt.public-key(환경변수 JWT_PUBLIC_KEY)` 로 시작하는 메시지로 뜨지 않는다 | 공개키가 비었거나 형식이 틀렸다. `BEGIN PUBLIC KEY` 공개키의 본문 한 줄을 넣는다 — 개인키 · PKCS#1 · 2048비트 미만은 받지 않는다 (`security-guide.md` §6) |
| auth 가 `JWT_PRIVATE_KEY 와 JWT_PUBLIC_KEY 가 한 쌍이 아닙니다` 로 뜨지 않는다 | 두 값이 다른 키 쌍에서 왔다. 같은 `jwt-private.pem` 에서 만든 공개키를 넣는다 (`security-guide.md` §6-3) |
| 서비스가 `security.internal.secret(환경변수 INTERNAL_JWT_SECRET)` 로 시작하는 메시지로 뜨지 않는다 | 서비스 토큰 비밀이 비었거나 base64 32바이트가 아니다. `openssl rand -base64 32` 결과를 넣는다 (§2, `security-guide.md` §9-6) |
| auth 가 `Failed to bind properties under 'auth.login-guard'` · `auth.login-guard.hash-key(AUTH_LOGIN_GUARD_HASH_KEY)` 로 시작하는 메시지로 뜨지 않는다 | 시도 제한 HMAC 키가 비었거나 base64 32바이트가 아니다. `openssl rand -base64 32` 결과를 넣는다 (§2, `security-guide.md` §12-4) |
| auth 가 `Failed to bind properties under 'auth.admin-otp'` · `auth.admin-otp.secret-key(AUTH_OTP_SECRET_KEY)` 로 시작하는 메시지로 뜨지 않는다 | 관리자 OTP 암호화 키가 비었거나 base64 32바이트가 아니거나 저장소의 테스트 키다. `openssl rand -base64 32` 결과를 넣는다. `previous-secret-key` 로 시작하는 메시지면 이전 키를 비우거나(회전 중이 아니면) 현재 키와 다른 값을 넣는다 (§2, `secret-management.md`) |
| 게이트웨이가 `Failed to bind properties under 'gateway.client-ip'` · `gateway.client-ip.hash-key(GATEWAY_CLIENT_IP_HASH_KEY)` 로 시작하는 메시지로 뜨지 않는다 | `gateway.client-ip.enabled` 를 켰는데 HMAC 키가 비었거나 base64 32바이트가 아니다. `openssl rand -base64 32` 결과를 넣거나 다시 끈다 (§2, `security-guide.md` §7-3) |
| 서비스 간 호출이 가끔 401(`SECURITY_007`)로 거부된다 | 서버 시계가 어긋났다. 받는 쪽은 `iat` 가 30초 넘게 미래거나 만료가 30초 넘게 지난 토큰을 거부한다 — 서버 시계(NTP) 동기화를 확인한다 (`security-guide.md` §9-2) |
| `bootTestRun` 으로 띄운 서비스가 `.env` 키로 만든 토큰을 401(`SECURITY_003`)로 거부한다 | `bootTestRun` 은 테스트 클래스패스로 뜬다. security-core 테스트 픽스처의 초기화기가 `.env` 의 공개키를 실행 중 만든 테스트 키로 덮는다. 서비스끼리 internal 호출도 JVM 마다 다른 난수 비밀(`INTERNAL_JWT_SECRET`)로 덮여 401(`SECURITY_007`)로 거부된다. `bootTestRun` 을 쓰지 않고 `bootRun` 으로 띄운다 (`security-guide.md` §5-3 테스트 키) |
| 새 스키마가 안 보인다 | init 스크립트는 첫 기동에만 돈다. `down -v` 후 다시 올린다 |
| 서비스가 `'url' must start with "jdbc"` 로 안 뜬다 | `DB_URL` 을 받지 못했다. `.env` 는 local 프로파일에서만 읽는다 — `backend/.env` 가 있는지, 작업 디렉터리가 모듈 디렉터리인지(§5), `SPRING_PROFILES_ACTIVE` 가 local 인지 본다 |
| 서비스가 `Failed to bind properties under 'snowflake.datacenter-id'` 로 안 뜬다 | local 이 아닌 프로파일로 떴고 `SNOWFLAKE_DATACENTER_ID` · `SNOWFLAKE_WORKER_ID` 가 없다. dev · prod 는 인스턴스마다 환경변수로 넣는다 (local 은 yml 고정값) |
| Eureka 가 `Eureka 레지스트리 비밀번호가 기동 조건에 맞지 않습니다` 로 뜨지 않는다 | `.env` 의 `EUREKA_PASSWORD` 가 비었거나 32자 미만이거나 영문 · 숫자 · `. _ ~ -` 밖의 문자가 있다. `openssl rand -hex 32` 결과를 넣는다 (§2, `security-guide.md` §12) |
| 게이트웨이 · 서비스가 `Registration error at startup` 으로 뜨지 않는다 | Eureka 가 꺼져 있거나 `EUREKA_PASSWORD` 가 Eureka 와 다르다(401). Eureka 를 먼저 띄우고, 모든 모듈이 같은 `backend/.env` 를 읽는지 본다 (`security-guide.md` §12-3) |
| 게이트웨이 경유 `/health/{service-id}` 가 `503` + `GATEWAY_002` | Eureka 의 이름과 UP 등록을 먼저 확인한다. UP 이면 Gateway 가 VIP로 인스턴스를 조회하고 연결할 수 있는지 확인한다 (§5-1) |
| 게이트웨이 경유 `/health/{service-id}` 가 `503` + `{"status":"DOWN"}` | 서비스는 떠 있지만 DB 같은 구성 요소가 내려갔다. 헬스는 상세를 숨기므로 서비스 로그를 본다 |
| 게이트웨이 경유 `/health/{service-id}` · `/swagger-ui.html` 이 `404` | local · dev 프로파일이 아니라 dev 라우트가 꺼져 있다 (`gateway.dev-routes.enabled`) |
| Gradle 데몬·테스트 JVM 이 `EXCEPTION_ACCESS_VIOLATION`(jvm.dll)으로 죽는다 | JDK 21.0.4(Windows)에서 여러 번 관찰됐다(C1 · C2 컴파일러 스레드). 같은 명령을 `--no-daemon` 으로 한 번 다시 돌리고, 재발하면 JDK 21 최신 패치로 올린다. `./gradlew --stop` 은 같은 PC 의 다른 세션 빌드까지 끊으므로 쓰지 않는다(§4-1). 같은 코드가 재실행에서 통과해 코드 원인으로 보지 않는다 |
| JVM 크래시 뒤 모든 빌드가 설정 단계에서 `Unexpected lock protocol found in lock file. Expected 3, found 0.` 으로 실패한다 | 크래시 순간 공용 캐시 `~/.gradle/caches/<Gradle 버전>/groovy-dsl/.internal/locks/<해시>.lock` 이 0 으로 채워졌다. `--debug` 로그의 `Waiting to acquire exclusive lock on groovy-dsl` 로 확인하고, 첫 바이트가 `03` 이 아니고 수정 시각이 크래시 시각인 lock 파일과 같은 이름의 `groovy-dsl/<해시>/` 디렉터리를 함께 다른 곳으로 옮긴다(다음 빌드가 다시 만든다). 캐시 전체를 지우지 않는다 — 다른 세션 · 프로젝트도 쓴다 |
| `./gradlew: Permission denied` | 실행 비트가 빠졌다. `git update-index --chmod=+x backend/gradlew` 로 고쳐 커밋한다 (`chmod` 로 덮지 않는다) |
