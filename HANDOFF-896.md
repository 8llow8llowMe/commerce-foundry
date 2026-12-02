# 상품 목록 검색어 API 작업 인계

## 작업 내용

- 공개 `GET /api/v1/products`에 선택적 `keyword`를 연결했다. 앞뒤 공백을 제거한 뒤 빈 값은 검색 조건에서 뺀다. 요청 원문이 100자를 넘으면 기존 오류 봉투로 HTTP 400 `PRODUCT_139`를 반환한다.
- 요청 표시 언어와 무관하게 국문명과 영문명에 대소문자 무시 부분 일치를 적용한다. `%`와 `_`는 문자 그대로 검색한다. 기존 숨김·삭제 필터, 카테고리 및 하위 카테고리, 정렬, Slice 응답을 유지한다.

## 검증

- 원본과 새 작업 트리의 검색 변경 15개 경로 및 Git patch SHA-256이 일치했다. 원본 변경은 보존했다.
- `git diff --check`를 통과했다. DB·계층·최종 정적 검토에서 차단 사항은 없었다. 로컬 QueryDSL 7.7 직렬화로 국문명과 영문명 조건 그룹 및 문자 이스케이프를 확인했다.
- Windows 전체 체크아웃이 경로 길이 제한으로 실패해 변경 경로만 sparse checkout했다. Gradle 컴파일, 로컬 테스트, product-service check는 실행하지 못했다. Docker 실행 환경도 확인되지 않았다.

## 후속 작업과 PR 초안

1. 준비된 Windows 작업 트리의 backend에서 `.\gradlew.bat :service:product-service:test --tests '*ProductWebControllerTest' --tests '*ProductSearchCriteriaTest' --tests '*ProductWebFacadeTest' --tests '*ProductPersistenceAdapterTest.searchByKeyword'`를 실행한다.
2. Docker 또는 CI에서 PostgreSQL 테스트의 실실행을 확인한다. 이 테스트는 Docker 없는 로컬에서 건너뛴다. 모듈 검증은 `.\gradlew.bat :service:product-service:cleanTest :service:product-service:check --no-build-cache`로 실행한다.
3. #896은 검색 화면 FE 이슈다. 별도 BE 이슈 번호와 제목을 확정하고, 공용 `backend/docs/api-design-guide.md` 상품 목록 절에 위 계약을 기록한다. FE는 검색 화면의 목록 요청 URL에 `keyword`를 추가한다.
4. develop 대상 PR의 변경 요약은 위 작업 내용을 사용하고 실제 테스트 결과를 덧붙인다. 라벨은 `backend-product-service`, `enhancement`이며 리뷰어는 `seonghoho`다. 스키마 변경이 없어 운영 DDL은 필요 없다.
