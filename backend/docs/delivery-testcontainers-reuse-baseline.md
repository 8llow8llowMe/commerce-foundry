# 배송 서비스 PostgreSQL 테스트 컨테이너 기준선

배송 서비스의 두 저장소 테스트를 develop `a9a640ddbf1787d5e3178109f15ea369017a3eaf`에서 한 번 실행했다. #151의 주문·상품 측정과는 별도의 배송 서비스 표본이다. [#151](https://github.com/8llow8llowMe/commerce-foundry/issues/151) · [주문 기준선](order-testcontainers-reuse-baseline.md) · [상품 기준선](product-testcontainers-baseline.md)

## 실행 조건과 관측 방법

Gradle 9.7.1, Java 21, Cloud Docker 29.9.2에서 `CI=true`로 배송 서비스의 기존 설정을 사용했다. 실제 테스트 JVM은 한 개였고 워커 힙은 `-Xmx512m`였다. 실행이 120초를 넘으면 중단을 요청하고 15초 내에 종료되지 않을 때 강제 종료하도록 했다.

두 클래스의 정적 `@Container`는 각각 자체 PostgreSQL 17과 `ddl/delivery-schema.sql`을 사용한다. Spring TestContext 캐시 로그의 컨텍스트 객체 식별자로 클래스별 저장과 조회를 확인했다. Gradle·Docker의 컨테이너 ID는 `create`, `start`, `die`, `destroy` 이벤트와 대조했다. [피킹 테스트](../service/delivery-service/src/test/java/com/commercefoundry/domainlayer/picking/adapter/out/persistence/PickingBatchRepositoryAdapterTest.java) · [송장 테스트](../service/delivery-service/src/test/java/com/commercefoundry/domainlayer/shipment/adapter/out/persistence/ShipmentRepositoryAdapterTest.java)

워크트리 밖 임시 Gradle init 스크립트로 JUnit 관찰자를 연결했다. 관찰자는 각 클래스가 소유한 임시 PostgreSQL의 별도 합성 스키마에서 처음에 표식 테이블이 없는지 확인한 뒤 한 행을 커밋했다. 별도 JDBC 연결에서 행을 읽고 같은 클래스의 후속 메서드에서 유지되는지 대조했다. 표식을 삭제하지 않고 컨테이너를 종료했다.

`backend/`에서 실행했다. 아래의 `probe_dir`에는 임시 `observe.init.gradle` 및 관찰자 소스와 리소스가 들어 있다.

```bash
set -e
export CI=true
unset TESTCONTAINERS_REUSE_ENABLE
probe_dir=/path/to/temporary/delivery-probe

./gradlew --max-workers=2 :service:delivery-service:testClasses \
  -I "$probe_dir/observe.init.gradle" "-Ds5.deliveryProbeDir=$probe_dir" \
  --no-build-cache --console=plain

timeout --signal=INT --kill-after=15s 120s ./gradlew --max-workers=2 \
  :service:delivery-service:cleanTest :service:delivery-service:test \
  -I "$probe_dir/observe.init.gradle" "-Ds5.deliveryProbeDir=$probe_dir" \
  --tests '*PickingBatchRepositoryAdapterTest' --tests '*ShipmentRepositoryAdapterTest' \
  --no-build-cache --console=plain --info
```

## 결과

| 클래스 | JUnit 통과 | Spring 컨텍스트 | PostgreSQL ID 수 | 첫 커밋 뒤 같은 표식을 확인한 후속 테스트 |
| --- | ---: | ---: | ---: | ---: |
| `PickingBatchRepositoryAdapterTest` | 4 | 1 | 1 | 3 |
| `ShipmentRepositoryAdapterTest` | 14 | 1 | 1 | 13 |

두 클래스는 같은 JVM에서 실행됐다. 각 클래스의 캐시 조회는 그 클래스에서 최초로 저장한 컨텍스트를 가리켰으며, 클래스 사이의 컨텍스트와 컨테이너 ID는 서로 달랐다. 피킹 컨테이너의 삭제를 관측한 뒤 송장 컨테이너가 생성됐고, 송장 테스트의 첫 검사에서는 이전 표식 테이블이 없었다.

실제 18건을 실행했고 실패·오류·건너뜀 및 `FROM-CACHE`는 0건이었다. 관측한 PostgreSQL 컨테이너 두 개는 각각 생성·기동·종료·삭제됐고 최종 Docker 조회에서 잔류는 0개였다.

검증 범위는 선택한 두 클래스의 수명과 합성 표식 격리다. 공유 싱글턴, 새 JVM에서의 재실행, Spring 연결 풀의 종료 순서, 배송 서비스 전체와 CI 그룹 성능은 측정 범위 밖이다.

## 배송 저장소의 JVM 단위 PostgreSQL 공유

#1201은 주문 후보 35건에서 fork 한 개와 두 개를 비교했다. 두 조건 모두 `FROM-CACHE` 0건이었고, 두 명령의 합산 벽시간은 40.44초와 38.07초, 테스트 태스크 합산 벽시간은 35.03초와 32.99초였다. 이번 비교는 배송 픽스처의 효과를 확인하기 위해 상품과 배송의 fork를 각각 두 개와 한 개로 고정했다. [#1201](https://github.com/8llow8llowMe/commerce-foundry/pull/1201)

`@DataJpaTest` 저장소 클래스 다섯 개는 같은 JVM에서 수동으로 한 번 시작한 PostgreSQL을 `@ServiceConnection`으로 연결한다. 각 클래스는 기존 DDL 스냅숏 검증과 테스트별 트랜잭션 롤백을 사용한다. 피킹 동시성 및 배송 정책 이력의 커밋 테스트 두 클래스는 각각 독립 컨테이너를 사용한다. 공유 컨테이너는 같은 JVM이 종료될 때 Testcontainers가 정리한다.

### 비교 조건

Cloud 워크트리에서 기준 `52ab8b7a1229ea29622b1635dc8480a6572593d5`와 배송 픽스처 변경을 차례로 측정했다. Gradle 9.7.1, Java 21.0.13.1, Docker 29.9.2, CPU 할당 4개와 메모리 16 GiB를 사용했다. `CI=true`로 상품 JVM 두 개와 배송 JVM 한 개를 실행했다. 양쪽의 테스트 클래스를 미리 컴파일하고, Docker 이미지와 런타임 의존성을 준비했다. `TESTCONTAINERS_REUSE_ENABLE`은 설정 해제했다.

`backend/`에서 양쪽에 아래 명령을 적용했다. `--rerun`은 두 `test` 태스크를 각각 재실행한다.

```bash
CI=true ./gradlew :service:product-service:test --rerun :service:delivery-service:test --rerun \
  --parallel --max-workers=4 --offline --no-build-cache --no-configuration-cache \
  --console=plain --continue --info --profile
```

JUnit XML의 테스트 사례와 실행 건수를 대조했다. 피킹 도메인 파라미터 테스트의 `Map.of` 표시 순서와 상품 `Mp4SignatureTest`의 호출 순번을 정규화한 뒤 두 모듈의 테스트 사례가 일치했다. `build/reports/profile/`의 태스크 벽시간과 Gradle 명령 전체 벽시간을 기록했다. `docker events --filter type=container --filter label=org.testcontainers=true`의 `create`, `start`, `die`, `destroy`를 테스트 로그의 컨테이너 ID로 대조한 뒤 `docker ps -a`로 잔류를 확인했다.

### 비교 결과

| 지표 | 기준 | 공유 적용 후 |
| --- | ---: | ---: |
| 상품 테스트 실행 | 3,422 | 3,422 |
| 배송 테스트 실행 | 897 | 897 |
| 실패 · 오류 · 건너뜀 | 0 · 0 · 0 | 0 · 0 · 0 |
| `FROM-CACHE` 태스크 | 0 | 0 |
| 상품 PostgreSQL 기동 | 44 | 44 |
| 배송 PostgreSQL 기동 | 7 | 3 |
| 배송 저장소 클래스의 PostgreSQL JDBC 주소 | 5 | 1 |
| 종료 후 Testcontainers 잔류 | 0 | 0 |
| 상품 `test` 태스크 벽시간 | 435.23초 | 451.46초 |
| 배송 `test` 태스크 벽시간 | 198.68초 | 185.02초 |
| 그룹 Gradle 명령 벽시간 | 440.85초 | 457.69초 |

첫 후보 실행에서도 배송 897건과 PostgreSQL 3개의 기동·정리를 확인했다. 같은 실행의 상품 `PriceBookStoragePostgresIntegrationTest`는 RootlessKit 포트 충돌로 초기화에 실패했다. 표에는 같은 명령을 다시 실행해 두 모듈이 모두 통과한 결과를 사용했다. 런타임 의존성을 최초로 내려받은 준비 실행의 시간도 비교에서 제외했다.

두 모듈의 Cloud 표본은 각 조건에서 성공한 한 회차씩이다. 배송 태스크는 13.66초 짧았고 상품 태스크는 16.23초, 그룹 명령은 16.84초 길었다. GitHub Actions의 전체 그룹 `check` 시간과 런 간 변동을 판단하려면 동일 조건의 추가 비교가 필요하다.

## #1735의 전체 product-delivery 그룹 비교

배송 정책 트랜잭션 시험의 공유 전후는 부모 `6f6401bb195687c3c473029dc82e49e6f3fedd6c`와 리베이스 머지 `ce2a05e933fbd5edf7295d5a39049145afa373a5`다. 전체 diff는 `ShippingPolicyAdminFacadeTransactionTest.java` 한 파일이다. 클래스의 전용 PostgreSQL 기동을 `DeliveryRepositoryPostgres`로 바꾸고 클래스 격리, 순차 실행, 커밋한 합성 정책과 이력의 정리를 추가했다. 기존 배송 표적 실행과 상품·배송 두 모듈의 `test` 측정에 이어 전체 그룹 `check`를 비교했다. [#1735](https://github.com/8llow8llowMe/commerce-foundry/pull/1735) · [부모와 머지 비교](https://github.com/8llow8llowMe/commerce-foundry/compare/6f6401bb195687c3c473029dc82e49e6f3fedd6c...ce2a05e933fbd5edf7295d5a39049145afa373a5) · [기존 배송 측정](https://github.com/8llow8llowMe/commerce-foundry/issues/151#issuecomment-7798181700)

### GitHub Actions 기록

부모 커밋에서 실행된 워크플로는 `codex-team-check`와 `frontend-ci` 두 개다. 머지 커밋의 `product-delivery`는 상품 `check` 3,546건과 배송 `check` 978건을 실행했고 Gradle 6분 12초, `FROM-CACHE` 0건이었다. 해당 그룹은 성공했고 같은 실행의 별도 `rest` 그룹은 실패했다. [부모의 검사 목록](https://github.com/8llow8llowMe/commerce-foundry/commit/6f6401bb195687c3c473029dc82e49e6f3fedd6c/checks) · [머지 후 그룹 로그](https://github.com/8llow8llowMe/commerce-foundry/actions/runs/49750748022/job/153261364331)

PR의 같은 이름 작업은 변경이 포함된 합성 머지에서 배송만 978건 실행했다. Gradle은 1분 24초였고 `FROM-CACHE`는 0건이었다. 두 작업의 Ubuntu 26.04 이미지 `20261129.15.1`, Temurin `21.0.13+2`, Gradle 9.7.1 및 `--continue --no-build-cache --stacktrace`는 일치했다. 모듈 구성과 Gradle 홈 캐시 키·읽기 전용 조건은 달랐다. 부모의 전체 그룹 실행과 PostgreSQL 기동 기록이 없어 실제 Actions 전후 시간 차이는 산출할 수 없다. [PR의 배송 작업](https://github.com/8llow8llowMe/commerce-foundry/actions/runs/49750232617/job/153259668335) · [그룹 구성](https://github.com/8llow8llowMe/commerce-foundry/blob/ce2a05e933fbd5edf7295d5a39049145afa373a5/.github/scripts/backend-ci-matrix.py#L49-L55) · [Gradle 워크플로](https://github.com/8llow8llowMe/commerce-foundry/blob/ce2a05e933fbd5edf7295d5a39049145afa373a5/.github/workflows/backend-ci.yml#L96-L162)

### 동일 Cloud 러너 재현

Debian 13 x86_64 Cloud 러너 한 대에서 CPU 제한 4개, 메모리 제한 16 GiB, Temurin `21.0.13.1+2`, Gradle 9.7.1, Docker 29.9.2를 사용했다. 상품 최대 두 fork, 배송 한 fork와 프로젝트의 Gradle 모듈 병렬 실행을 유지했다. 같은 Gradle User Home `/home/agent/.gradle`의 의존성과 wrapper를 사용하고 매번 빌드 산출물이 없는 별도 detached 체크아웃에서 시작했다. 빌드 결과 캐시와 설정 캐시는 끄고 Maven 오프라인으로 실행했다. `TESTCONTAINERS_REUSE_ENABLE`은 설정 해제했고 서로 다른 전체 그룹 회차는 겹치지 않게 실행했다.

각 체크아웃의 `backend/`에서 다음 명령을 동일하게 실행했다. Gradle 프로세스 벽시간은 Python `time.monotonic()`으로 측정했다. 명령 전에 Docker 이벤트 수집기를 시작하고 종료 뒤까지 기록했다.

```bash
export CI=true
unset TESTCONTAINERS_REUSE_ENABLE
python3 - ./gradlew :service:product-service:check :service:delivery-service:check \
  --continue --no-build-cache --stacktrace --no-configuration-cache --offline \
  --max-workers=4 --console=plain --info --profile <<'PY'
from time import monotonic
import subprocess
import sys

started = monotonic()
result = subprocess.run(sys.argv[1:])
print(f"Gradle seconds: {monotonic() - started:.3f}")
raise SystemExit(result.returncode)
PY
```

`docker events --filter type=container --filter label=org.testcontainers=true --format '{{json .}}'`로 PostgreSQL 컨테이너의 `start` 이벤트를 기록했다. 각 모듈 JUnit XML의 컨테이너 ID와 실제 Docker ID를 맞춰 모듈별 기동을 셌다. 동일 ID의 로그 반복과 PostgreSQL 이외 컨테이너는 집계에서 제외했다. 테스트 수·실패·오류·건너뜀은 JUnit XML, `FROM-CACHE`는 Gradle 태스크 출력에서 집계했다.

### Cloud 결과

회차는 실제 실행 순서다. JUnit의 괄호는 실패/오류/건너뜀 순서다. 벽시간에는 Gradle 종료 뒤 Docker 정리가 끝날 때까지 기다린 시간이 포함되지 않는다.

| 회차 | 상품 JUnit | 배송 JUnit | PostgreSQL 기동 (상품/배송) | `FROM-CACHE` 태스크 | Gradle 벽시간 (초) | 시간 비교 |
| --- | ---: | ---: | ---: | ---: | ---: | --- |
| 전 · 준비 | 3,546 (0/0/0) | 978 (0/0/0) | 41/2 | 0 | 1243.138 | MinIO 이미지 준비 |
| 전 1 | 3,546 (0/0/0) | 978 (0/0/0) | 41/2 | 0 | 1151.935 | 채택 |
| 후 · 실패 1 | 3,546 (1/0/0) | 978 (0/0/0) | 41/1 | 0 | 1183.544 | 상품 이미지 동시 수정 실패 |
| 후 1 | 3,546 (0/0/0) | 978 (0/0/0) | 41/1 | 0 | 1182.083 | 채택 |
| 후 · 실패 2 | 3,542 (2/0/0) | 978 (0/0/0) | 40/1 | 0 | 1225.069 | 상품 동시 수정·Docker 포트 실패 |
| 후 2 | 3,546 (0/0/0) | 978 (0/0/0) | 41/1 | 0 | 1229.039 | 채택 |
| 전 · 실패 1 | 3,546 (2/0/0) | 978 (0/0/0) | 41/2 | 0 | 1103.349 | 상품 동시 수정·가격 백필 실패 |
| 전 2 | 3,546 (0/0/0) | 978 (0/0/0) | 41/2 | 0 | 1188.707 | 채택 |

채택한 회차는 전 → 후 → 후 → 전이다. 모두 상품 3,546건과 배송 978건이 통과했다. 상품 `Mp4SignatureTest`의 파라미터 표시 순번과 배송 `PickingBatchTest`의 Map 출력 순서만 정규화하니 JUnit 사례 집합이 일치했다. 같은 Gradle 데몬을 사용했고 이미지 다운로드는 0건이었다. PostgreSQL 시작 ID는 모두 모듈에 귀속됐고 중복 시작은 없었다. Gradle 종료 뒤 2초 간격으로 정리를 기다렸고, 8~10초 뒤 재조회에서 잔류는 0개였다. PostgreSQL 이미지는 두 끝점에서 동일한 `postgres:17-alpine` 이미지 ID였음을 확인했다.

- 배송 PostgreSQL 기동은 회차당 2회에서 1회로 줄었고 상품은 41회였다. 그룹 합계는 43회에서 42회로 줄었다.
- 그룹 벽시간 중앙값은 1170.321초에서 1205.561초로 35.240초 길어졌다. 관측 범위는 1151.935~1188.707초와 1182.083~1229.039초였다. 두 범위가 겹쳤다. 전→후 쌍과 후→전 쌍에서 변경 후 명령이 각각 30.148초, 40.332초 길었다.
- Gradle 프로파일의 배송 `test` 태스크는 전 365.17~443.72초, 후 357.36~425.38초였다. 전체 그룹 시간은 병렬 상품 태스크와 빌드의 다른 구간도 포함한다. 성공 표본은 조건당 두 개이며, 그룹 시간 단축이나 GitHub Actions에서의 시간 효과는 확인되지 않았다.

### 제외 회차

- 준비 회차는 상품 시험에서 MinIO 이미지를 내려받았다. 이후 Gradle 종료 직후 남아 있던 테스트 컨테이너 두 개가 자체 정리될 때까지 기다렸으며, 정리 전 시작을 막은 다음 시도는 Gradle에 진입하지 않았다.
- 변경 후 실패 두 회차와 변경 전 실패 한 회차에서 `ProductImagesUpdateIntegrationTest.simultaneousSameVersionHasExactlyOneWinner`가 예상 `PRODUCT_010` 대신 `PRODUCT_018`을 반환했다. 실패가 관측된 상품 코드는 두 스냅샷에서 동일하다.
- 변경 후 두 번째 실패에서는 `ProductDeletePostgresIntegrationTest`의 PostgreSQL 초기화가 RootlessKit 포트 바인딩 충돌로 실패했다. XML에 남은 시작 요청 하나에는 실제 Docker `start`가 없어 기동 횟수에 포함하지 않았다. 변경 전 실패에서는 `PriceBackfillPostgresIntegrationTest.backfillWaitsForWriterLockAndSkipsAsConflictWithoutOverwriting`도 기대 집계 1과 실제 0이 달라 실패했다.

## #151 상품 재고 저장소 표적 비교

기준은 develop `71eee1f16693d1f3d3d4b4a031fc7b7aa44dc38c`다. 배송 저장소 공유 [#1596](https://github.com/8llow8llowMe/commerce-foundry/pull/1596)와 배송 실측 [#1810](https://github.com/8llow8llowMe/commerce-foundry/pull/1810)에 이어 상품 재고의 독립 컨테이너 두 개를 대상으로 삼았다. [#1833](https://github.com/8llow8llowMe/commerce-foundry/pull/1833)의 JVM 단위 수동 시작과 JUnit 잠금 방식을 참고했다. [#1860](https://github.com/8llow8llowMe/commerce-foundry/pull/1860)의 변경 범위는 페이지 빌더 문서다.

`SkuReorderSettingRepositoryAdapterTest` 5건과 `StockAlertPolicyRepositoryAdapterTest` 8건은 같은 `postgres:17-alpine`과 `ddl/product-schema.sql`을 사용한다. JVM마다 재고 전용 컨테이너를 한 번 시작한다. 두 Spring 슬라이스는 각자 연결을 구성하고 닫는다. 테스트 트랜잭션을 끈 기존 설정과 커밋·잠금 검증을 유지한다. 두 클래스에 같은 JUnit 자원 잠금을 적용하고 기존 자식 우선 정리 전후의 격리를 확인한다. 각 테스트의 픽스처 준비 전과 정리 후에 상품·SKU·재고·재발주 설정·경보 정책·추천·스냅숏 상태 테이블이 비어 있는지 조회한다.

Cloud 러너 한 대(4 CPU, 16 GiB)에서 Temurin 21.0.13.1, Gradle 9.7.1, Docker 29.9.2를 사용했다. 두 버전에서 각각 예열을 마친 뒤 같은 워크트리와 Gradle 홈을 사용했다. `CI=true`, Gradle 워커 최대 4개와 테스트 최대 1 fork를 적용했다. 임시 init 스크립트에서 두 클래스의 이름 순서와 `forkEvery=0`을 지정했다. 별도 JVM 확인 회차는 대상 클래스 파일 두 개만 포함하고 `forkEvery=1`로 실행했다. 클래스 파일 제한 없이 `forkEvery=1`을 적용한 시도에서는 빈 Gradle 워커가 반복되어 중단했다.

```sh
gradle :service:product-service:cleanTest :service:product-service:test \
  --tests '*SkuReorderSettingRepositoryAdapterTest' \
  --tests '*StockAlertPolicyRepositoryAdapterTest' \
  --no-build-cache --no-configuration-cache --max-workers=4 --console=plain --info \
  -I /path/to/temporary-fork-settings.gradle
```

| 회차 | 실제 JVM | 실행 | 실패 / 오류 / 건너뜀 / FROM-CACHE | PostgreSQL 기동 / 삭제 | 명령 벽시간(초) |
| --- | ---: | ---: | --- | --- | ---: |
| 변경 전 | 1 | 13 | 0 / 0 / 0 / 0 | 2 / 2 | 33.579 |
| 변경 후 | 1 | 13 | 0 / 0 / 0 / 0 | 1 / 1 | 35.863 |
| 변경 후 재실행 | 1 | 13 | 0 / 0 / 0 / 0 | 1 / 1 | 33.606 |
| 변경 후 클래스별 별도 JVM | 2 | 13 | 0 / 0 / 0 / 0 | 2 / 2 | 63.869 |

JUnit XML의 클래스·메서드 목록은 모든 회차에서 같았다. Gradle 테스트 워커와 Testcontainers 로그의 PostgreSQL ID를 Docker `start`·`destroy` 이벤트에 대조했다. 별도 JVM 회차의 두 PostgreSQL ID는 서로 달랐고, 재실행을 포함해 회차 사이에도 ID가 겹치지 않았다.

이 표본에서 같은 JVM의 PostgreSQL 기동은 2회에서 1회로 줄었다. 표적 벽시간과 전체 CI 그룹 성능은 각각 별도 비교가 필요하다. #151은 계속 열린 상태다.
