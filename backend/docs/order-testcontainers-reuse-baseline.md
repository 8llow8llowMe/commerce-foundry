# 주문 서비스 PostgreSQL 테스트 컨테이너 기준선

[#151](https://github.com/8llow8llowMe/commerce-foundry/issues/151)의 주문 서비스 측정은 develop `2579887f5cb20990d8d0103a4ac4ed6fcbd5e89f`에서 진행했다. 상품 서비스의 기동 기준선과 Gradle 설정 캐시 실험은 각각 #1185와 #1193에 있다. 이번 주문 서비스 실험에는 서로 다른 기존 테스트 클래스 세 개를 한 번씩 사용했다. [상품 기준선](product-testcontainers-baseline.md) · [상품 설정 캐시 검증](product-gradle-configuration-cache-verification.md)

## 측정 방법

Gradle 9.7.1, Java 21, Cloud Docker 29.9.2에서 `CI=true`로 주문 서비스의 기존 1 fork와 `-Xmx1536m`를 사용했다. 실행이 120초를 넘으면 중단을 요청하고, 15초 내에 종료되지 않으면 강제 종료하도록 했다. 실제 워커는 Gradle 로그에서 세었고, Docker의 `create`, `start`, `die`, `destroy`를 같은 컨테이너 ID로 대조했다. 실행 건수는 JUnit XML에서 확인했다.

주문 서비스에는 클래스별 정적 `@Container` 픽스처가 있다. 시험용 관찰자는 해당 클래스의 임시 PostgreSQL만 사용했다. 클래스의 첫 테스트에서 별도 합성 스키마의 표식 테이블이 없는 것을 확인하고 한 행을 커밋했다. 별도 JDBC 연결에서 그 행을 읽었고 같은 클래스의 나머지 테스트에서도 같은 컨테이너 ID와 표식을 확인했다. 표식은 컨테이너 종료까지 남겨 후속 컨테이너의 첫 검사에서 부재를 확인했다. [저장소 컨테이너 수명 규칙](bootstrap-conventions.md#리포지토리-테스트-testcontainers-엔티티를-가진-서비스)

`backend/`에서 실행했다. `probe_dir`는 임시 Gradle init 스크립트와 JUnit 관찰자 소스가 있는 저장소 밖 경로다. 관찰자 없이 실행할 때는 XML과 컨테이너 이벤트로 테스트 건수와 수명을 확인할 수 있다.

```bash
set -e
export CI=true
unset TESTCONTAINERS_REUSE_ENABLE
probe_dir=/path/to/temporary/order-probe
probe_args=(-I "$probe_dir/observe.init.gradle" "-Ds5.orderProbeDir=$probe_dir")
test_tasks=(:service:order-service:cleanTest :service:order-service:test)

./gradlew --max-workers=2 :service:order-service:testClasses \
  "${probe_args[@]}" --no-build-cache --console=plain

timeout --signal=INT --kill-after=15s 120s ./gradlew --max-workers=2 \
  "${test_tasks[@]}" "${probe_args[@]}" --no-build-cache --console=plain --info \
  --tests '*CartItemPersistenceAdapterTest' --tests '*OrderPersistenceAdapterTest'

timeout --signal=INT --kill-after=15s 120s ./gradlew --max-workers=2 \
  "${test_tasks[@]}" "${probe_args[@]}" --no-build-cache --console=plain --info \
  --tests '*OrderStockRestorationRepositoryPostgresTest'
```

## 관측 결과

| 테스트 JVM | 클래스 | 통과 | 클래스 내 PostgreSQL ID 수 | 최초 커밋 뒤 같은 표식 관측 |
| --- | --- | ---: | ---: | ---: |
| 첫 실행 | `CartItemPersistenceAdapterTest` | 11 | 1 | 10 |
| 첫 실행 | `OrderPersistenceAdapterTest` | 16 | 1 | 15 |
| 다음 실행 | `OrderStockRestorationRepositoryPostgresTest` | 8 | 1 | 7 |

첫 JVM에서 장바구니 테스트 컨테이너가 삭제된 뒤 주문 저장 테스트의 새 컨테이너가 생성됐다. 첫 JVM이 종료된 뒤 두 컨테이너가 Docker에서 사라졌음을 확인한 다음 별도 JVM을 시작했다. 새 JVM의 컨테이너에서도 첫 검사 때 이전 표식 테이블은 없었다.

선택 테스트 35건이 모두 실행됐다. 실패·오류·건너뜀과 `FROM-CACHE` 태스크는 양쪽 실행 모두 0건이었다. PostgreSQL ID는 세 개였고, 각 ID의 생성·기동·종료·삭제를 관측했다. 검증이 끝난 뒤 Docker에 해당 컨테이너가 남아 있지 않았다.

현재 관측에서 재사용 단위는 클래스 내 테스트 메서드였다. 같은 JVM의 두 클래스가 독립 DB를 사용했고, 다음 실행은 새 JVM과 새 DB에서 시작했다. 같은 DB를 여러 클래스가 공유하는 싱글턴이나 실행 간 컨테이너 재사용의 안전성은 별도 검증이 필요하다. 주문 서비스 전체와 CI 그룹 시간은 이번 측정 범위 밖이다.

## 1·2 fork 비교

develop `805612c3cfe19afd60fdbaaaa51bea4c20264079`의 같은 Cloud 워크트리에서 위 35건을 두 조건으로 비교했다. #1195의 27건·8건 명령 경계를 유지했고, JUnit XML의 클래스·테스트 이름이 #1195의 원본 및 두 조건에서 모두 일치했다. [PR #1195](https://github.com/8llow8llowMe/commerce-foundry/pull/1195)

Gradle 9.7.1, Java 21.0.12, Docker 29.9.2, 4 vCPU·16 GiB Cloud 환경에서 테스트 클래스를 미리 컴파일했다. `CI=true`와 워커당 `-Xmx1536m`, `--max-workers=2`를 유지했다. 같은 합성 관찰자와 선택 조건으로 1 fork부터 순차 실행했다. 각 명령은 120초 또는 Cloud cgroup 메모리 14 GiB에서 중단을 요청하도록 했다.

첫 2-fork 시도에서는 워커 두 개가 시작했지만 선택 테스트 27건을 한 워커가 모두 실행했다. 이 시도는 비교에서 제외했다. 두 조건 모두 임시 init 스크립트에서 Gradle 검색 후보 파일을 같은 클래스 목록으로 제한했다. 설정한 fork 상한과 실제 테스트를 실행한 JVM 수는 따로 기록했다.

재현 시 기존 명령의 `probe_dir`를 비교용 관찰자 묶음의 경로로 지정한다. 비교용 `observe.init.gradle`로 다음 인자를 처리했고, 메모리와 시간 중단 조건은 같은 묶음의 `measure.py`가 적용했다. 클래스 검색 목록과 `--tests`는 해당 묶음에 맞춰 같은 값으로 유지했다.

```text
-Ds5.orderForks="$forks" -Ds5.orderCandidateFiles="$classes" --profile
```

`forks`는 `1` 또는 `2`다. `classes`는 첫 묶음에 `CartItemPersistenceAdapterTest,OrderPersistenceAdapterTest`, 다음 묶음에 `OrderStockRestorationRepositoryPostgresTest`를 사용했다. 측정 스크립트의 단조 시계로 명령 벽시간을, Gradle 프로파일로 `:service:order-service:test` 태스크 벽시간을 기록했다.

| fork 상한 | 묶음 | 테스트를 실행한 JVM | JUnit 통과 | Gradle 명령 벽시간 | 테스트 태스크 벽시간 |
| --- | --- | ---: | ---: | ---: | ---: |
| 1 | 장바구니·주문 저장 | 1 | 27 | 22.83초 | 20.30초 |
| 1 | 재고 복원 | 1 | 8 | 17.61초 | 14.73초 |
| 2 | 장바구니·주문 저장 | 2 | 27 | 21.14초 | 18.98초 |
| 2 | 재고 복원 | 1 | 8 | 16.93초 | 14.01초 |

각 조건은 총 35건을 실행했다. 두 명령의 합계는 1-fork에서 Gradle 40.44초·테스트 35.03초, 2-fork에서 Gradle 38.07초·테스트 32.99초였다.

각 조건에서 실패·오류·건너뜀과 `FROM-CACHE`는 0건이었다. 1-fork의 첫 묶음은 한 JVM 안에서 서로 다른 Spring 컨텍스트와 컨테이너를 사용했다. 2-fork의 첫 묶음은 서로 다른 JVM에서 각 클래스의 컨텍스트와 컨테이너를 사용했고, 두 PostgreSQL의 기동부터 종료까지의 구간이 13.08초 겹쳤다. 재고 복원 묶음은 클래스 하나라 fork 상한과 관계없이 JVM 하나에서 실행됐다.

각 클래스는 자기 컨테이너에서 커밋한 표식을 후속 메서드에서도 읽었다. 컨테이너가 바뀐 첫 검사에는 기존 표식이 없었다. 각 조건에서 생성한 PostgreSQL 세 개의 기동·종료·삭제를 확인했고, 종료 후 잔류는 0개였다. Cloud cgroup 메모리의 샘플 최대치는 1-fork 6.46 GiB, 2-fork 7.55 GiB였고 두 조건 모두 OOM 카운터에 변화가 없었다. 이 메모리 값은 테스트 JVM만의 사용량이 아니라 Cloud cgroup 전체의 값이다.

시간은 같은 환경에서 순서대로 한 번씩 실행한 이 후보군의 관측값이다. 실행 순서와 스케줄링 영향을 분리하는 반복 측정, 전체 주문 서비스와 CI 그룹, 공유 싱글턴은 이번 비교에 포함하지 않았다.
