# #222 AI 사용량 원장 internal API 인계

기준은 `origin/develop`의 `4d9da28acb6249c18f24cd9ff16f778e17fa967e`다. 원본 워크트리의 operations-service 변경 18개를 가져왔다. 기존 로컬 계량과 같은 트랜잭션 처리기를 예약·정산 초안이 사용한다. WIP에서는 컨트롤러를 Spring MVC에 등록하지 않아 예약과 정산 모두 서비스 토큰으로 호출할 수 없다. 원본과 어드민·게이트웨이·지원 서비스, 공용 문서와 스키마는 그대로 보존했다.

## 게시 전 차단 사항

- 역할 검토에서는 검증된 `support-service` 토큰과 예약 기능 허용 목록을 확인했다. 초안의 정산은 호출 ID와 `PENDING`만 비교해 로컬 예약도 닫을 수 있다. 소유권 검증과 회귀 검증을 완료하기 전에는 두 경로를 등록하지 않는다.
- 예약 시 검증된 서비스 주체를 서버에서 정해 불변 소유 표식으로 저장한다. 정산 시 같은 트랜잭션에서 소유자와 `PENDING`을 모두 검사하고 해당 조건으로 호출을 닫은 다음 월 카운터를 갱신한다. 예약 없음·정산 완료·타 소유자를 동일한 무효 처리로 응답할지 공유 계약 검토에서 정한다. 기존 로컬 계량과 만료 회수의 동작은 유지한다.
- DDL 설계는 `operations.ai_usage_call`에 소유 서비스 컬럼 추가부터 검토한다. 과거 행은 로컬/미확인으로 유지하고 원격 정산 대상에서 제외한다. 과거 원격 예약으로 소유자를 추측하지 않는다. 스키마 승인 후 로컬 PostgreSQL에서 Hibernate 스냅숏 또는 `pg_dump --schema-only`로 실제 SQL을 얻어 PR 본문에 첨부한다. 이번 WIP에는 엔티티 및 DDL 변경이 없다.
- 원격 DTO에 프롬프트·응답 원문·서비스 토큰 필드는 없다. `callerRef`와 공급자 메시지 ID는 형식 검증만으로 민감정보를 구분할 수 없으므로 실제 호출 쪽에서 검증된 업무 내부 ID와 공급자 ID만 입력하는지 확인한다.

## 이어서 검증

- `backend/`에서 `.\gradlew.bat :service:operations-service:test --tests '*AiUsageMeterFacadeTest' --tests '*OperationsServiceSecuritySmokeTest'`로 기존 로컬 계량과 유효한 서비스 토큰에 대한 두 HTTP 경로 미등록을 확인한다.
- 소유권 반영 후 PostgreSQL 통합 테스트로 같은 서비스의 정산 성공, 다른 서비스·기존 로컬 예약 거부, 중복·동시 정산 시 월 카운터 한 번만 이동, 만료 회수 보존을 확인한다. HTTP 계층에서는 토큰 없음·사용자 토큰·다른 audience 401, 허용되지 않은 서비스 403, 유효한 서비스와 설정된 기능만 예약 가능, 요청 원문 미노출을 확인한다.
- 인프라가 있는 환경에서 `.\gradlew.bat :service:operations-service:cleanTest :service:operations-service:check --no-build-cache`를 실행한다. PR 대상은 `develop`이고 `backend-operations-service`·`enhancement` 라벨과 API 리뷰어 `seonghoho`를 요청한다.

## 이번 검증

- 원본/복사 대상 경로와 기준 커밋을 대조하고 UTF-8/LF와 원본 파일 바이트 보존을 확인했다.
- 대상 테스트 명령을 17:37 KST에 시작했으나 Gradle 데몬 초기화 이후 테스트 결과가 나오기 전에 17:40 마감 전환으로 실행 명령을 중단했다. 테스트 실행 결과는 미확인이다. 모듈 전체 check와 PostgreSQL 통합 검증은 실행하지 않았다.
- 보안 및 최종 리뷰를 병렬 수행했다. 예약 소유권 누락은 HTTP 미등록으로 차단했고, 로컬 계량 트랜잭션에서 정적으로 확인된 회귀는 없었다.
