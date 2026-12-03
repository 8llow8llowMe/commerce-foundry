# #472 운영자 메시지 피드백 인계

## 범위와 현재 상태

- 대상은 운영자의 AI 답변 분류·메모 등록과 개선 목록이다. 측정·일별 집계·기능별 예산·자동 개선 실행은 #472의 후속 범위다.
- 이 인계는 기존 `feature/be/472-cs-message-feedback`에 남긴 초안이다. `develop` `2734de30`의 #999와 #1005를 기준으로 확인했다. 고객과 운영자에게 새 기능이 등록되는 단계는 아니다.

## 권한과 대상

- 등록과 메모가 포함된 개선 목록에는 기존 `AdminAuthority.CS_MANAGE`(`ADMIN_CS_MANAGE`)를 사용한다. 작성자는 검증된 `MemberPrincipal`의 양수 회원 ID에서만 얻는다. 기존 운영자 대화 접근 범위를 따른다. 요청 본문의 작성자·작성자 유형·대화 소유자·근거는 신뢰하지 않는다.
- 등록 초안은 `POST /api/v1/admin/support/conversations/{conversationId}/messages/{messageId}/feedback`이다. 대화와 메시지의 쌍을 `ConversationAiMessageInternalUseCase.isAiMessageInConversation`에 넘겨 실제 저장 `AI` 행만 받는다. 대화 불일치, 누락, 고객·상담원 행은 같은 404로 처리한다.
- #999의 저장 전용 AI 행은 신뢰 출처와 원본 고객 메시지 귀속이 있다. #1005가 더한 문서 ID·리비전은 nullable이다. 근거 없는 답변도 평가할 수 있으므로 저장 근거의 유무를 등록 필수 조건으로 삼지 않는다. 공개 시점이나 고객이 답을 봤는지는 이 판정으로 추론하지 않는다.

## 저장·중복·감사

- 사유는 `WRONG_ANSWER`, `NO_EVIDENCE`, `POLICY_VIOLATION`이다. 메모는 선택이며 길이 상한은 500자다. 서버 경계에서 입력을 정규화하고 기존 `PiiMasker`를 적용한 결과만 저장한다. 비어 있으면 NULL로 통일하고 원문·고객 메시지·근거 본문을 피드백이나 감사 로그에 복사하지 않는다.
- 메시지와 작성자 조합에 유일 제약을 둔다. 같은 정규화 사유·메모의 재전송은 기존 영수증을 반환한다. 다른 값은 409이며 기존 행을 덮어쓰지 않는다. 동시 삽입 유일 위반은 실패한 트랜잭션 밖에서 읽어 같은 비교를 한다.
- 저장 행 자체에 작성자와 작성 시각을 남긴다. 추가 감사 이벤트에는 처리 결과, 운영자 ID, 대화·메시지·피드백 ID, 사유만 허용한다. 재생과 성공 원본을 구분하며 새 성공 감사는 저장이 커밋된 한 건에만 붙인다.
- 개선 목록의 구체 경로와 FE의 피드백 대상 발견 방식은 승인 대상이다. 권한이 있는 운영자에게만 피드백 ID, 대화·메시지 ID, 사유, 마스킹 메모, 시각을 제한적으로 제공한다. 고객 GET·WS, 기존 운영자 메시지 목록, 기존 작성자 OpenAPI는 확대하지 않는다.

## 구현 및 검증 상태

- `CsMessageFeedback`, 영속 엔티티와 저장 포트·어댑터를 추가했다. 운영자 ID와 DB 작성 시각을 복원하며, 중복 행을 덮어쓰는 경로를 두지 않았다. 저장 포트의 참조값은 AI 타입이나 FK를 DB에서 확인하지 않으므로 등록 유스케이스의 귀속 확인이 필수다.
- `backend/service/support-service/src/test/resources/ddl/support-cs-message-feedback.sql`과 같은 디렉터리의 `support-schema.sql`을 추가·갱신했다. 스냅숏에는 새 테이블 단락만 추가했다. 새 테이블의 운영 배포는 등록·조회와 검증이 끝난 뒤 결정한다.
- 통과한 직접 검증은 `javac -encoding UTF-8`, 합성 도메인 입력, H2 인메모리 증분 검증, `git diff --check`다. 합성 H2에서 새 행 삽입과 재조회, 다른 운영자 허용, 같은 메시지·운영자 중복 SQLSTATE 23505, 허용하지 않은 사유 23513을 확인했다. H2에서는 PostgreSQL 전용 클라이언트 인코딩 구문과 트랜잭션 구분을 제외하고 DDL을 적용했다.
- Gradle 대상 실행은 모듈 구성 중 `backend/cloud`가 없는 sparse checkout 조건 때문에 중단됐다. 새 JUnit, H2 저장소, 스냅숏, ArchUnit 테스트의 실행 결과는 확보하지 못했다. 실제 PostgreSQL과 전체 CI도 미실행이다.

## 활성화와 남은 검증

- 독립 `support.ai-feedback.enabled`를 기본 OFF로 두고, 꺼진 경우 등록·목록 Controller를 등록하지 않는다. 모델 플래그와 별개로 검토 권한을 관리한다. 운영값 설정, 모델 호출, 실데이터, 운영 DDL 적용은 이번 작업에 포함하지 않았다.
- 남은 작업은 운영자 진입과 개선 목록, 마스킹·멱등 서비스, 감사 경계, 권한·가짜/다른 대화 AI 검증, 기존 GET/WS 계약 테스트다. PostgreSQL에서 기존 행을 유지하는 증분 적용, 두 쓰기 경합 시 유일 제약, 성공 감사 한 건을 검증한다.
- 운영자 후보 조회를 열 때 고객에게 공개된 #1005 근거 답변과 #999 저장 전용 행의 검토 정책을 확정한다. 저장 출처 신뢰와 고객 공개 여부는 서로 다른 조건이다.

## 재개 명령

```powershell
git -c core.longpaths=true status --short --branch
git rev-parse HEAD origin/develop
# 지정 워크트리에서만 누락된 Gradle 모듈을 체크아웃한다.
git sparse-checkout add backend/cloud backend/service
cd backend
.\gradlew.bat :service:support-service:test --tests '*CsMessageFeedback*' --tests '*SupportSchemaSnapshotTest' --tests '*SupportServiceArchitectureTest' --no-build-cache --console=plain --max-workers=1
```
