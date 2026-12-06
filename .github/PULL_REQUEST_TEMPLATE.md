## 📝 작업 내용

[작업 내용을 2~4문장으로 요약]

### 주요 변경 사항

1. [주요 변경 1]
2. [주요 변경 2]
3. [주요 변경 3]

## 제목 규칙

`[영역] type: 요약` 형식으로 실제 변경의 영역과 목적을 적습니다. 기능 이슈의 테스트 전용 PR도 `[BE] test: 상품 목록 조회 경계값 검증`처럼 작성하고 아래에 원래 이슈 번호를 연결합니다. [타입 기준](../docs/git-workflow.md#2-이슈)

## 타입

PR 제목과 같은 타입 하나를 선택합니다.

- [ ] feat: 새 기능 추가 또는 새 기능과 검증 테스트 추가
- [ ] fix: 기존 버그 수정 또는 버그 수정과 회귀 테스트 추가
- [ ] chore: 단순 유지보수·빌드·도구·설정 변경
- [ ] refactor: 외부 동작을 유지하는 코드 구조 개선
- [ ] style: 동작을 유지하는 공백·들여쓰기 등 형식 정리
- [ ] docs: 문서 전용 변경
- [ ] test: 서비스 동작을 유지하는 테스트 추가·보강

## PR 하기 전에 확인해주세요

- [ ] 코딩 컨벤션을 지켰나요? (BE: `backend/docs/coding-conventions.md`)
- [ ] local ci test를 진행하셨나요?
  - BE: `./gradlew compileJava` / `test` / `check`
  - FE: 프론트엔드 `CLAUDE.md` 의 검증 명령
- [ ] 완료 체크리스트를 확인하셨나요? (BE: `backend/docs/done-checklist.md`)
- [ ] 결제·주문·재고 로직을 건드렸다면 `/payment-guard` · `/order-flow-guard` 를 돌렸나요?
- [ ] 엔티티를 추가·변경했다면 아래 `운영 DDL` 절을 채웠나요? (BE: `backend/docs/coding-conventions.md` §9-8)
- [ ] 비밀키·사업자 정보·고객 개인정보가 커밋에 섞이지 않았나요? (공개 저장소)
- [ ] 새 키가 생겼다면 `backend/.env.example` 에 이름만 추가하고, 참고 사항에 `Vault 등록 필요: KEY_NAME` 을 적었나요?

## 검증 내역

- [실제로 실행한 명령과 결과. 미실행·실패는 숨기지 않고 적습니다]

## 운영 DDL (엔티티를 바꾼 경우만)

```sql
-- Hibernate 가 만든 DDL — local·dev update 결과(pg_dump --schema-only -t <schema>.<table>) 또는 *SchemaSnapshotTest 스냅숏, create schema 줄 제외
-- backend/docs/coding-conventions.md §9-8
set client_encoding = 'UTF8';
begin;

commit;
```

## 참고 사항

- [리뷰어가 알아야 할 점 — API 계약 변경, FE 영향, 마이그레이션 등]

## 연관된 이슈

Issue Number: #
