# 상품 서비스 Gradle 설정 캐시 검증

develop `03a3bb05e6032d8c8b6b23e7b1a63fb261df1d94`에서 분리한 Cloud 워크트리로 #152의 상품 서비스 선택 테스트를 검증했다. #1139는 주문 서비스 `ShippingFeeQuoteQueryTest` 14건에서 로컬 설정 캐시 재사용을 확인했다. 이 검증은 상품 서비스의 합성 미디어 키 단위 테스트 `MediaUploadKeyTest`를 사용했다. [PR #1139](https://github.com/8llow8llowMe/commerce-foundry/pull/1139) · [선택 테스트](../service/product-service/src/test/java/com/commercefoundry/domainlayer/mediaupload/domain/model/MediaUploadKeyTest.java)

## 같은 입력을 두 번 실행

Gradle 9.7.1과 Java 21로 `backend/`에서 실행했다. 프로젝트 캐시 디렉터리는 워크트리 밖의 빈 임시 디렉터리로 지정했다. 먼저 테스트 클래스를 컴파일하고, 같은 경로와 같은 환경에서 선택 테스트 명령을 두 번 실행했다.

```bash
set -e
product_cache_dir=$(mktemp -d)
product_test=com.commercefoundry.domainlayer.mediaupload.domain.model.MediaUploadKeyTest

env -u CI -u GRADLE_ENCRYPTION_KEY ./gradlew --max-workers=2 \
  :service:product-service:testClasses --no-configuration-cache \
  --project-cache-dir "$product_cache_dir" --no-build-cache --console=plain

for attempt in 1 2; do
  env -u CI -u GRADLE_ENCRYPTION_KEY ./gradlew --max-workers=2 \
    :service:product-service:cleanTest :service:product-service:test \
    --tests "$product_test" --configuration-cache --configuration-cache-problems=fail \
    --info --project-cache-dir "$product_cache_dir" --no-build-cache --console=plain
  cp "service/product-service/build/test-results/test/TEST-$product_test.xml" \
    "$product_cache_dir/run-$attempt.xml"
done

python3 ../.github/scripts/backend-test-count.py . \
  --modules service/product-service --group product-local-cache
```

| 실행 | 설정 캐시 로그 | 실제 테스트 통과 | 테스트 워커 시작 | 전체 태스크 `FROM-CACHE` |
| --- | --- | ---: | ---: | ---: |
| 1회차 | `Configuration cache entry stored.` | 20 | 1 | 0 |
| 2회차 | `Reusing configuration cache.` 및 `Configuration cache entry reused.` | 20 | 1 | 0 |

첫 실행의 `cleanTest`는 지울 결과가 없어 `UP-TO-DATE`였고 두 번째에는 실행됐다. 두 실행 모두 `:service:product-service:test` 태스크가 실행돼 동일한 테스트 사례 20건의 JUnit XML을 새로 썼다. 실패·오류·건너뜀은 각 0건이었고, 두 번째 실행의 저장소 집계 스크립트도 20건을 보고했다.

## GitHub Actions에서 남은 확인

현재 backend-ci는 `setup-gradle@v4`에 `GRADLE_ENCRYPTION_KEY`를 연결하고 키가 제공될 때 `--configuration-cache`를 붙인다. 캐시 저장은 develop 실행에서만 하며 PR 실행은 읽기 전용이다. `--no-build-cache`와 실행 건수 집계는 두 경로에 공통이다. 이번 실행은 같은 Cloud 워크트리에서 설정 캐시 재사용과 선택 테스트 실행을 확인했다. Actions 작업 간 암호화 캐시 복원과 그룹별 전후 시간은 키가 제공되는 실제 CI에서 별도로 확인해야 한다. [backend-ci 설정](../../.github/workflows/backend-ci.yml#L120-L150) · [로컬·CI 실행 가이드](local-run-guide.md)

현재 CI 경로 규칙에서 이 문서만 바꾸는 PR은 `backend-ci` 실행 대상에 들어가지 않는다. [경로 조건](../../.github/workflows/backend-ci.yml#L13-L32)
