# 상품 서비스 Testcontainers 기동 기준선

[#151](https://github.com/8llow8llowMe/commerce-foundry/issues/151)의 Cloud 측정 기준은 2026-12-06의 develop `19d7ad351e3a6840daa7b5e997c0d50606ec54d6`다. 상품 서비스만 Gradle 9.7.1, JDK 21.0.12, Docker 29.9.2, 4 vCPU·16 GiB cgroup의 같은 Cloud 환경에서 실행했다.

## 측정 방법

`backend/`에서 테스트 클래스를 먼저 컴파일했다. 동일한 테스트 이미지가 로컬 Docker에 있는 상태로 두 모드를 한 번씩 순차 실행했다. Gradle 프로파일의 `:service:product-service:test` 항목과 명령 시작부터 종료까지의 벽시계 시간을 분리했다.

```bash
./gradlew :service:product-service:testClasses --no-build-cache --console=plain
CI=true ./gradlew :service:product-service:cleanTest :service:product-service:test --no-build-cache --console=plain --info --profile
env -u CI ./gradlew :service:product-service:cleanTest :service:product-service:test --no-build-cache --console=plain --info --profile
```

각 실행 중 `docker events`에서 `type=container`, `label=org.testcontainers=true`, `event=create`, `event=start`로 수집한 컨테이너 ID를 Gradle 로그의 시작 ID와 대조했다. 그 ID를 이미지별로 세고 실제 워커 수는 Gradle 실행 로그에서, 테스트 건수는 JUnit XML에서 확인했다.

## 상품 서비스 결과

| 실행 | 실제 fork | 성공 / 실패 / 건너뜀 | `test` 작업 | 전체 명령 | PostgreSQL | MinIO | Ryuk |
| --- | ---: | --- | ---: | ---: | ---: | ---: | ---: |
| `CI=true` · 성공 | 2 | 3,346 / 0 / 0 | 5m1.17s | 305.34초 | 42 | 1 | 2 |
| `CI` 미설정 · 워커 중단 · 부분 XML | 1 | 3,189 / 0 / 1 | 9m11.26s | 554.80초 | 40 | 1 | 1 |

두 실행 모두 `FROM-CACHE`는 0이었다. 2 fork 실행에서 PostgreSQL 42개는 Testcontainers 세션 두 개에 20개와 22개로 나뉘었다. 1 fork 실행의 워커는 `OutOfMemoryError: Java heap space`를 기록하고 종료 값 3으로 중단됐다. 해당 시간은 중단까지 걸린 시간이며, XML과 컨테이너 수 역시 중단 전까지 수집된 값이다. 관측한 컨테이너 ID는 두 실행 사이에 겹치지 않았다. 검증이 끝난 뒤 Docker를 조회했을 때 이 ID의 컨테이너는 남아 있지 않았다.

중단된 실행에서 XML이 없던 `SkuCostAdminConcurrencyTest`, `JpaOutboxStoreTest`, `JpaProcessedEventStoreTest`만 새 1 fork에서 재실행했다. 37초에 14건 모두 통과했고 PostgreSQL 3개가 시작됐다. 이 재실행은 전체 1 fork 실행의 검증을 대체하지 않는다.

```bash
env -u CI ./gradlew --max-workers=2 :service:product-service:cleanTest :service:product-service:test \
  --tests '*SkuCostAdminConcurrencyTest' --tests '*JpaOutboxStoreTest' --tests '*JpaProcessedEventStoreTest' \
  --no-build-cache --console=plain --info
```

## 재사용과 실패 후 재실행

상품 서비스 PostgreSQL 테스트 42개는 클래스별 정적 `@Container`를 사용한다. 같은 클래스의 테스트 메서드는 해당 컨테이너를 사용하고, 정상적인 클래스 종료는 Jupiter 확장이 처리한다. 같은 이미지로 시작해도 스키마 업그레이드 검증은 초기 스냅숏이 없는 DB를 요구하며, 동시성 테스트는 별도 트랜잭션에서 생성한 데이터를 직접 정리한다. [컨테이너 생명주기 규칙](bootstrap-conventions.md#리포지토리-테스트-testcontainers-엔티티를-가진-서비스) · [스키마 업그레이드 예](../service/product-service/src/test/java/com/commercefoundry/PriceBookSchemaUpgradePostgresTest.java) · [데이터 정리 예](../service/product-service/src/test/java/com/commercefoundry/domainlayer/product/application/service/StockReservationConcurrencyTest.java)

상품 소스와 분리한 합성 시험에서 두 JUnit 클래스가 한 테이블을 대상으로 JVM별 수동 시작 PostgreSQL을 사용했다. 매 테스트에서 레코드 삽입 후 `finally`로 롤백하고 행 수가 다시 0인지 검증했다.

| 합성 실행 | fork | PostgreSQL ID 수 | 결과 |
| --- | ---: | ---: | --- |
| 의도적 실패 | 1 | 1 | 통과 1건, 예상한 실패 1건 |
| 실패 뒤 재실행 | 1 | 1 | 새 컨테이너에서 2건 통과 |
| 서로 다른 fork | 2 | 2 | 2건 통과 |

Testcontainers 2.0.5의 정적 초기화에서 `start()`를 한 번 호출했고 사용자 측 공유 컨테이너 옵션은 설정하지 않았다. 같은 JVM의 두 클래스는 같은 ID를 관측했고, 서로 다른 JVM이나 실행은 서로 다른 ID를 관측했다.

JVM별 수동 시작과 실행 간 Testcontainers 재사용은 별개다. 실행 간 재사용에는 컨테이너의 명시적 요청과 실행 환경의 opt-in이 필요하다. 상품 픽스처와 이번 Cloud 실행에서 실행 간 재사용은 활성화하지 않았다. 합성 시험은 상품 테스트 전체의 Spring 컨텍스트 공유를 검증하는 범위까지는 포함하지 않는다. [Testcontainers 2.0.5 수동 생명주기](https://github.com/testcontainers/testcontainers-java/blob/2.0.5/docs/test_framework_integration/manual_lifecycle_control.md) · [실행 간 재사용](https://github.com/testcontainers/testcontainers-java/blob/2.0.5/docs/features/reuse.md)

현재 2 fork에서 관측한 42회 PostgreSQL 기동은 클래스별 픽스처 수와 일치한다. 공유 전환 후보는 실제 상품 테스트의 초기 스키마, 커밋 이후의 데이터 격리, 실패 후 초기화, Spring 연결의 유효 기간을 보존한다는 근거가 필요하다. 이 측정은 각 fork 설정의 Cloud 표본 한 건씩이며 1 fork는 중단됐으므로 완료 시간의 전후 비교에는 사용할 수 없다. GitHub Actions 그룹 시간과 Jenkins 환경은 이 측정의 범위 밖이다.
