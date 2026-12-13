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
