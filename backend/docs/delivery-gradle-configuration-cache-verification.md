# 배송 서비스 Gradle 설정 캐시 검증

develop `fc964bf2a95472cb7c529d873f4cb66583da8cd5`의 분리된 Cloud 워크트리에서 #152를 검증했다. #1197의 배송 PostgreSQL 후보 중 `PickingBatchRepositoryAdapterTest`의 네 테스트를 선택했다. #1193은 상품 서비스 단위 테스트의 별도 측정이다. [배송 기준선](delivery-testcontainers-reuse-baseline.md) · [상품 설정 캐시 검증](product-gradle-configuration-cache-verification.md)

## 실행 조건

Gradle Wrapper 9.7.1과 Java 21을 사용했다. 첫 실행 직전에 워크트리 밖 임시 `GRADLE_USER_HOME`과 `--project-cache-dir`이 모두 비어 있음을 확인했다. 같은 워크트리, 환경, 캐시 경로, 인자로 두 번 실행했다. 실행 사이에 캐시를 보존하고 두 명령 모두 `cleanTest`를 사용해 배송 테스트 산출물만 정리했다. 기존 Docker 시험 조건을 유지하기 위해 Cloud에서 `CI=true`를 지정했고 `GRADLE_ENCRYPTION_KEY`는 환경에서 제거했다.

`backend/`에서 다음과 같이 재현한다. Cloud에서는 Java 프록시와 신뢰 저장소 설정을 먼저 적용했다. 빈 Gradle 홈의 첫 실행은 Gradle 배포판과 의존성을 내려받는다. 테스트 XML 복사본은 `cleanTest`의 대상 밖에 저장한다.

```bash
set -e
run_dir=$(mktemp -d)
mkdir "$run_dir/gradle-user-home" "$run_dir/project-cache"
export GRADLE_USER_HOME="$run_dir/gradle-user-home"
export CI=true
unset GRADLE_ENCRYPTION_KEY GRADLE_RO_DEP_CACHE TESTCONTAINERS_REUSE_ENABLE
selection=com.commercefoundry.domainlayer.picking.adapter.out.persistence.PickingBatchRepositoryAdapterTest

for attempt in 1 2; do
  ./gradlew --max-workers=2 :service:delivery-service:cleanTest :service:delivery-service:test \
    --tests "$selection" --configuration-cache --configuration-cache-problems=fail \
    --project-cache-dir "$run_dir/project-cache" --no-build-cache --console=plain --info
  cp "service/delivery-service/build/test-results/test/TEST-$selection.xml" \
    "$run_dir/run-$attempt.xml"
done

python3 ../.github/scripts/backend-test-count.py . \
  --modules service/delivery-service --group delivery-local-cache
```

## 관측 결과

| 실행 | 설정 캐시 로그 | JUnit 통과 | 테스트 워커 | 전체 태스크 `FROM-CACHE` | 새 PostgreSQL |
| --- | --- | ---: | ---: | ---: | ---: |
| 1회차 | `Configuration cache entry stored.` | 4 | 1 | 0 | 1 |
| 2회차 | `Reusing configuration cache.` 및 `Configuration cache entry reused.` | 4 | 1 | 0 | 1 |

두 로그의 `Tasks to be executed`에 나온 37개 태스크가 같은 순서로 일치했다. 첫 `cleanTest`에는 지울 결과가 없어 `UP-TO-DATE`였고, 두 번째 `cleanTest`는 실행됐다. `:service:delivery-service:test`는 두 번 모두 실행됐으며 동일 사례 네 건의 새 JUnit XML을 남겼다. 실패·오류·건너뜀은 각 0건이었고, 저장소 집계 스크립트도 두 번째 결과에서 4건을 보고했다. PostgreSQL ID는 두 실행에서 달랐고 각 컨테이너의 생성·기동·종료·삭제를 확인했다.

## 검증 범위

이 결과는 배송 서비스의 대표 클래스 하나에서 같은 로컬 설정을 재사용해도 실제 테스트가 다시 실행됨을 확인한 자료다. Actions 작업 간 암호화 캐시 복원, 전체 배송 그룹의 호환성과 소요 시간은 별도 확인 범위다. 이 문서만 바꾼 PR은 현재 `backend-ci`의 경로 조건에서 제외된다. [CI 조건](../../.github/workflows/backend-ci.yml) · [로컬·CI 실행 가이드](local-run-guide.md)
