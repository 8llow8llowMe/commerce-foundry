# #19 상품 생성 파이프라인 인계

기준: origin/develop 4d9da28a. 네 파일은 067c9fce에 포함했다. PR 게시 전 아래 검증이 필요하다.

- 어드민 신규 상품 등록과 AI 초안 적용이 상품 검증, 이미지 복사와 좁은 등록 트랜잭션을 공유한다. 초안 전이와 카테고리 잠금, 상품 및 초기 재고를 함께 커밋한다.
- 잠금 실패의 409 PRODUCT_045 응답과 확정 롤백에만 복사 이미지를 제거하는 동작을 유지한다. 커밋 뒤 응답 조립이 실패해도 직접 등록 감사에는 성공을 기록한다.
- 기존 Facade와 이미지 트랜잭션 테스트를 새 생성 파이프라인 의존성에 연결한다. 공개 API, 권한, 운영 DDL 변경은 없다.
- 변경 네 파일의 원본 바이트 대조와 git diff --cached --check 및 계층·회귀 검토를 마쳤다. 긴 경로로 전체 체크아웃이 실패해 Gradle과 CI 검증은 미실행 상태다.
- 다음 검증은 전체 체크아웃이 가능한 격리 워크트리의 backend에서 gradlew.bat :service:product-service:test --tests '*ProductAdminFacadeTest' --tests '*ProductImagesTransactionTest' --tests '*ProductImageRegistrationIntegrationTest' --tests '*ProductServiceArchitectureTest' 실행 후 gradlew.bat :service:product-service:cleanTest :service:product-service:check --no-build-cache를 실행한다.
