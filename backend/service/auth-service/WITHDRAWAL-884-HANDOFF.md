# 회원 탈퇴 상태 기반 #884 작업 인계

기준은 `origin/develop@4d9da28a`다. 원본 워크트리의 auth-service 수정 12개를 대조해 옮겼다. `git show --name-status HEAD`로 이번 인계의 정확한 변경 경로를 확인할 수 있다.

- 회원의 `withdrawnAt`을 엔티티에 매핑하고 고객 행만 탈퇴 시각을 저장하도록 제약을 선언했다.
- 탈퇴 상태가 설정된 고객을 비밀번호·소셜 로그인, 프로필·배송지 및 동의 처리에서 거절하는 초안을 옮겼다. 고객 토큰 최초 발급도 활성 고객으로 제한한다. 재발급은 활성 고객과 세션 소유자 일치를 확인하고 실패하면 가족을 폐기해 `AUTH_011`로 응답한다.
- 더미 해시 비교를 유지하면서 탈퇴 고객 로그인과 재발급 회원 조회가 거절되는 단위 테스트를 추가했다. 실제 회원 데이터는 사용하지 않았다.

## 검증과 게시 전 남은 작업

- `git diff --check`를 실행했다. `.\gradlew.bat :service:auth-service:test --tests '*AuthSchemaSnapshotTest' --console=plain --max-workers=2`는 기동을 확인했으며 인계 시점에 성공 결과와 생성 SQL을 확보하지 못했다. auth-service 전체 check와 신규 회귀 테스트 결과 확인은 미완료다.
- 고객 이메일 가입에서 예약 도메인 `withdrawn.invalid` 입력이 기존 DTO 검증을 지나 `Member.signUp`의 예외로 500이 되는 경로를 찾았다. 가입 요청 경계에서 기존 이메일 검증 오류 `AUTH_103`으로 처리하고 회귀를 확인한다. 실제 익명화를 붙이기 전 운영자 생성·시드의 예약 도메인과 기존 행 충돌도 검토한다.
- 배송지의 비잠금 쓰기와 토큰 발급이 미래 탈퇴 트랜잭션과 교차할 때의 경계를 실행 API 설계에서 검증한다. 전체 access 컷오프와 정책별 탈퇴 멱등성은 후속 단계다.
- 어드민 목록 `withdrawnAt` 연결은 미완료다. 어드민 FE에는 상태 표시가 필요하다. 스토어프론트 탈퇴 안내·재확인·완료와 BFF 연동은 고객 API 계약 확정 이후의 별도 작업이다. 탈퇴 실행·개인정보 처리·서비스 간 정리도 후속 범위다.
- 생성 SQL을 바탕으로 auth-service 스냅숏과 PR 본문의 운영 DDL을 채우고 보안·DB·계층 검토 및 검증을 다시 완료한다. PR 요건을 충족한 뒤 감독에게 게시를 인계한다.

## 재개 명령

```powershell
cd backend
.\gradlew.bat :service:auth-service:test --tests '*AuthSchemaSnapshotTest' --console=plain
# 생성된 service/auth-service/build/ddl/auth-schema.sql을 검토하고 test/resources/ddl/auth-schema.sql 갱신
.\gradlew.bat :service:auth-service:cleanTest :service:auth-service:check --no-build-cache
```

## 리뷰 결과

- 최종 diff 검토에서 가입 예약 도메인 예외, DDL 스냅숏 누락, 배송지 기존 테스트와 충돌하는 지점을 확인했다. `ShippingAddressWebFacadeTest.readAndUpdateDoNotLock`은 잠금 처리기 호출이 없다고 검증하지만, 세 호출이 모두 `rejectWithdrawn`을 거친다. 상태 확인과 행 잠금 미호출을 따로 검증한다.
- 보안 검토에서 토큰 소유자 확인과 폐기, 소셜 로그인·연결의 활성 고객 판정을 확인했다. 운영자 이메일 충돌과 실제 탈퇴 시 토큰·배송지·마케팅 동의 처리의 경합 검증이 남아 있다.
