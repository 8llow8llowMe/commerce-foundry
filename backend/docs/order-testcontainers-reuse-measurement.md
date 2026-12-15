# 주문 서비스 전체 Testcontainers 재사용 측정 (#151)

PR #1628 머지 직전과 직후의 주문 서비스 전체 테스트를 같은 Cloud 환경에서 비교하는 작업은 실행기 연결 실패로 중단됐다. GitHub에서 두 커밋과 변경 범위를 검증했다. [#151](https://github.com/8llow8llowMe/commerce-foundry/issues/151) · [PR #1628](https://github.com/8llow8llowMe/commerce-foundry/pull/1628)

## 비교 대상

| 구분 | 커밋 |
| --- | --- |
| A · 머지 직전 develop | [`7f31184eee1cc0ed0f58f86187282d2b071e4480`](https://github.com/8llow8llowMe/commerce-foundry/commit/7f31184eee1cc0ed0f58f86187282d2b071e4480) |
| B · #1628 머지 직후 | [`e2146cd794ee4b25a318417c2ada72625d61ac50`](https://github.com/8llow8llowMe/commerce-foundry/commit/e2146cd794ee4b25a318417c2ada72625d61ac50) |

A와 B 사이에는 한 커밋이 있다. 차이는 주문 관리자 조회와 주문 매출 요약의 PostgreSQL 저장소 시험 두 클래스 및 공유 컨테이너 보조 파일에 한정된다. [커밋 비교](https://github.com/8llow8llowMe/commerce-foundry/compare/7f31184eee1cc0ed0f58f86187282d2b071e4480...e2146cd794ee4b25a318417c2ada72625d61ac50)

#1195는 선택한 주문 저장소 시험의 컨테이너 수명과 합성 데이터 격리를 확인했다. #1628은 변경한 두 클래스의 기동 수를 확인했다. 전체 주문 모듈 전후 비교는 별도 실행이 필요하다. 실행별 결과와 중앙값을 기록할 때는 #1606의 인증 모듈 형식을 사용한다. [주문 후보 기준선](order-testcontainers-reuse-baseline.md) · [인증 모듈 측정](auth-testcontainers-reuse-measurement.md)

## 실행 차단과 결과

선택한 Cloud 실행기는 구성 기능 조회 단계에서 실패했다. 관리 상태는 `stopped` 및 `offline`이었고, 두 차례 셸 확인 모두 `Selected environment … is unavailable`을 반환했다. Gradle 명령 실행 전에 차단되어 JDK·Docker·Gradle의 실제 버전, fork 수와 캐시 상태를 확인할 수 없었다.

| 커밋 | 전체 테스트 실행 | 시험·실패·스킵 | `FROM-CACHE` | PostgreSQL 기동 | 소요 시간 |
| --- | ---: | --- | --- | --- | --- |
| A | 0회 | 미수집 | 미수집 | 미수집 | 미수집 |
| B | 0회 | 미수집 | 미수집 | 미수집 | 미수집 |

비교할 실행 쌍이 없어 중앙값과 변동 폭을 산출할 수 없다. 적용 범위는 같은 Cloud 호스트에서 실행한 주문 서비스 전체 테스트로 한정한다. CI 그룹 전체의 시간은 별도 지표다.

## 환경 복구 후 측정 절차

한 Cloud 호스트에서 A와 B를 별도 격리 체크아웃으로 열고 각 `backend/`에서 다음 명령을 사용한다. Java 21과 저장소 Gradle Wrapper를 사용하고 실제 버전, Docker 데몬, 테스트 JVM 수와 호스트 자원을 기록한다. 두 체크아웃의 준비 단계를 같게 맞춘 뒤 의존성 캐시 사용 여부와 준비 컴파일 산출물의 상태를 기록한다. 빌드·구성 캐시는 끄고 `cleanTest`로 각 실행의 이전 시험 결과를 정리한다.

```bash
CI=true ./gradlew :service:order-service:cleanTest :service:order-service:test \
  --no-build-cache --no-configuration-cache --max-workers=2 --console=plain --info
```

다른 모듈 시험과 겹치지 않게 `A → B`, `B → A`, `A → B` 순으로 실행한다. JUnit XML에서 테스트 사례 목록과 건수, 실패·오류·스킵을 집계한다. Gradle 로그에서 실제 fork와 `FROM-CACHE`를 확인한다. Testcontainers 로그의 PostgreSQL 컨테이너 ID와 Docker `start`·`destroy` 이벤트를 대조해 실기동과 정리를 확인한다. Gradle 호출부터 반환까지의 벽시간과 대상 컨테이너의 마지막 정리까지 걸린 시간을 각각 기록한다.

같은 환경에서 테스트 사례 목록과 캐시 조건이 일치하고 정리가 확인된 성공 실행을 비교한다. 실패한 실행은 원인과 함께 따로 기록한다. 반복 비교가 성립하면 커밋별 중앙값과 최솟값·최댓값을 기록한다. [로컬 실행 규칙](local-run-guide.md) · [Testcontainers 규칙](bootstrap-conventions.md)
