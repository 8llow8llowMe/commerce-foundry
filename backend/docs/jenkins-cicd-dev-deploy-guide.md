# 개발 배포 검증

배포와 라벨 정책은 [Jenkins CI/CD 가이드](jenkins-cicd-guide.md#5-배포-라벨-게이트-fail-closed)를 따른다.

## 모듈 배포 라벨 합성 검증 (#198)

Groovy CLI와 `groovy-json`이 있는 환경에서 저장소 루트의 아래 명령을 실행한다.

```bash
groovy scripts/test_jenkins_backend_cd_label_gate.groovy
```

CLI 대신 Groovy 라이브러리 디렉터리를 사용할 때는 `GROOVY_LIB_DIR`에 core·JSON JAR가 있는 경로를 지정한다.

```bash
java -cp "$GROOVY_LIB_DIR/*" groovy.ui.GroovyMain scripts/test_jenkins_backend_cd_label_gate.groovy
```

공용 Jenkinsfile의 경로 판정·PR 라벨 조회·배포 허용 함수만 가져와 합성 Git 및 GitHub 응답으로 검증한다. `.github/labeler.yml`의 대상·다른 모듈·core·문서 경로 매핑도 함께 대조한다.

- 모듈 내 Markdown과 의존하지 않는 다른 모듈 경로는 변경 영향과 PR 라벨 수집 범위에서 제외된다. 자기 모듈과 의존 core 경로는 변경 범위에 들어간다.
- 라벨 없음, `backend-core`·`backend-docs` 또는 다른 모듈 라벨만 있으면 대상 모듈의 배포를 건너뛴다. 현재 브랜치에 머지된 PR의 정확한 대상 모듈 라벨로 배포 허용을 확인한다.
- 연속 머지의 범위 내 PR 라벨 합집합과 캐시된 닫힌 PR 조회를 대조한다. 직접 push는 라벨이 없고, GitHub 조회 오류는 배포를 차단해 `UNSTABLE`을 남긴다.

검증 범위는 발췌한 함수와 합성 응답이다. Jenkins CPS, 실제 GitHub App 권한, 파이프라인 단계 실행, Vault·컨테이너·배포 호스트는 미검증이다. 기존 CI에서 이 독립 Groovy 시험은 수동 실행 대상이다.

## 개발 Gateway 대표 GET 배포 게이트 (#1243)

개발 배포에서 Compose 기동 안정성과 Eureka의 `UP` 등록을 확인한 뒤, 같은 단계에서 개발 Gateway 컨테이너의 루프백 포트 `8000`을 통해 대표 GET을 실행한다. Gateway 배포는 일곱 서비스를, 각 하류 서비스 배포는 자기 서비스를 확인한다. 하류 배포에서는 현 컨테이너 IP가 Eureka에 등록됐는지도 확인한다. 운영 배포와 다른 모듈 배포에는 이 게이트를 적용하지 않는다.

| Eureka 서비스 | Gateway GET | 인증 |
| --- | --- | --- |
| `AUTH-SERVICE` | `/api/v1/admin/me/otp` | 운영자 본인 OTP 등록 상태 조회 |
| `PRODUCT-SERVICE` | `/api/v1/categories` | 익명 |
| `ORDER-SERVICE` | `/api/v1/admin/orders?size=1` | `ORDER_READ` |
| `PAYMENT-SERVICE` | `/api/v1/admin/payments?size=1` | `SETTLEMENT_READ` |
| `DELIVERY-SERVICE` | `/api/v1/shipping-fees/policy` | 익명 |
| `OPERATIONS-SERVICE` | `/api/v1/admin/notifications/unread-count` | 운영자 본인 미읽음 수 조회 |
| `SUPPORT-SERVICE` | `/api/v1/support/faqs?locale=KO&size=1` | 익명 |

성공 기준은 HTTP 200과 응답 봉투의 `dataHeader.success=true` 및 경로별 본문 형식이다. 빈 배열과 빈 페이지, 미설정 배송비 정책의 `null`, 미읽음 수 `0`도 성공이다. 실패가 하나라도 있으면 다른 대표 경로의 결과까지 기록한 뒤 배포 단계를 실패시킨다.

- `AUTHENTICATION_FAILED HTTP_401`은 자격 만료·폐기 여부를, `AUTHORIZATION_FAILED HTTP_403`은 조회 권한을 점검한다.
- `ROUTE_UNAVAILABLE HTTP_503 GATEWAY_002`는 Gateway의 가용성 오류다. Eureka가 모두 `UP`이었다면 Gateway의 인스턴스 발견·라우팅과 의존성 상태를 함께 점검한다. `HTTP_ERROR`는 고정 HTTP 상태를 남기고, `TRANSPORT_FAILED`는 Gateway 컨테이너·루프백·전송 한도를 점검할 신호다. `INVALID_RESPONSE HTTP_200`은 실제 경로의 응답 계약을 확인할 신호다.
- 전송 오류와 5xx는 최대 3회 시도한다. 각 요청은 5초, 재시도 간격은 5초이며 실패 진단에 응답 본문이나 임의 오류 메시지를 남기지 않는다.

### Jenkins 자격과 개발 배포 확인

승인된 운영자가 첫 실행 전에 대상 개발 작업에서만 사용할 Jenkins **Secret file** `commerce-dev-gateway-probe-header`를 준비한다. 파일은 개발 전용 점검 계정의 유효한 `Authorization: Bearer <access-token>` 한 줄이어야 한다. 현행 내장 역할에서 `SETTLEMENT_READ`는 다른 권한도 있는 `ADMIN`과 `OWNER`에 부여되므로, 계정은 승인된 개발 전용 합성 `ADMIN`으로 분리한다. 짧은 수명의 토큰을 사용하고 갱신을 관리한다. 기존 멀티브랜치는 PR 브랜치의 Jenkinsfile을 실행한다. 이 자격은 전역 저장소나 PR 빌드가 접근하는 공용 폴더에 등록하지 않는다. PR 발견이 꺼진 신뢰된 개발 배포 작업의 전용 폴더 또는 동등한 Jenkins 자격 격리를 사용하고, 전용 배포 에이전트도 그 작업에서만 사용하도록 제한한다. 운영자는 PR 빌드에서 자격과 에이전트에 접근할 수 없는지, 개발 JWT가 운영에서 검증되지 않도록 환경별 검증 키가 분리되어 있는지 확인한 뒤 등록한다. 자격이 구성되지 않거나 파일 형식이 맞지 않으면 대상 개발 작업은 Compose 교체 전에 실패한다.

개발 Gateway와 인증이 필요한 하류 서비스에만 자격 파일을 바인딩한다. 값은 표준 입력으로 개발 Gateway의 고정 루프백 GET에만 전달한다. 익명 경로에는 인증을 보내지 않는다. 인증 조회 단계 이후에는 실패 시 컨테이너 로그를 Jenkins 출력에 덧붙이지 않는다.

실제 개발 배포를 승인받아 실행한 경우 Jenkins 실행 링크·배포 SHA와 같은 배포 단계의 Eureka `UP` 및 Gateway `HTTP_200` 로그를 함께 남긴다. 아래 합성 시험은 같은 실행에서 Eureka가 모두 `UP`이어도 대표 GET이 HTTP 503 `GATEWAY_002`를 반환하면 배포 셸이 종료 코드 1을 반환하는지 확인한다. 실제 개발 자격과 배포는 별도 확인 대상이다.

## Vault 로그 마스킹과 임시 파일 합성 검증 (#198)

Linux에서 Bash, jq 1.6 이상, Python 3.9 이상, Groovy CLI와 기본 파일 유틸리티를 준비한다. 쓰기 가능한 임시 디렉터리가 있는 환경에서 저장소 루트의 아래 명령을 실행한다. Groovy CLI 대신 JAR를 쓸 때는 먼저 `GROOVY_LIB_DIR`을 환경 변수로 내보낸다.

```bash
python3 -B scripts/test_jenkins_backend_cd_vault_log_contract.py -v
```

공용 Jenkinsfile의 `deployShellScript()` 반환 문자열을 Groovy로 해석하고 Bash와 jq로 실행한다. 임시 홈과 작업 디렉터리를 쓰고 `curl`, `rsync`, `docker`는 로컬 스텁으로 대체한다.

- 성공 실행에서 Vault 로그인·읽기·토큰 폐기 순서와 `.env.runtime`의 허용 키, 반대 환경 포트 자리값을 확인한다. Compose 설정 호출 시점에 `.env.runtime`과 Vault JSON 두 파일은 권한 600, JSON 디렉터리는 권한 700인지 검사한다.
- 기동 점검 실패의 컨테이너 표준 출력·표준 오류에서 짧은 토큰, 서로 겹치는 값, Compose에 전달하지 않은 여러 줄 키를 `****`로 가리는지 확인한다. 마스킹 필터가 출력 전에 실패하도록 주입해 원문 로그 대신 안내가 나오는지 확인한다.
- Vault 읽기 실패와 필수 키 공백에서 Compose 호출 전에 종료하는지 확인한다. Compose 설정 실패 시 이미 만든 파일을 정리하며 컨테이너 로그를 수집하지 않는지도 확인한다. 읽기 실패 시 종료 처리에서 토큰 폐기를 요청한다. 초기 잔재는 로그인 전에, 이번 실행의 `.env.runtime`과 Vault 작업 디렉터리는 성공·실패·조기 종료 뒤에 제거되는지 검사한다.

검증 범위는 Bash 출력과 로컬 임시 파일이다. 실제 Jenkins의 자격 증명 마스킹과 저장 기록, Vault 폐기 성공, Compose 자체 출력, SIGKILL 직후 Jenkins `finally` 동작은 별도 확인이 필요하다. 이 시험은 `codex-team-check`의 Windows 실행에서 건너뛰므로 Linux에서 수동으로 실행한다.
