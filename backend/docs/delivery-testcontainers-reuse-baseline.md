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
