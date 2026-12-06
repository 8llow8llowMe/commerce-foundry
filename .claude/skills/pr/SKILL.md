---
name: pr
description: "commerce-foundry Pull Request 를 한국어 템플릿으로 작성하고 gh 로 develop 대상 PR 을 만든다. 브랜치명에서 이슈 번호를 읽어 Issue Number 를 채우고, 변경 경로로 서비스 라벨을, assignee 는 @me 로 지정한다. /pr 요청, PR body, pull request 생성, '[BE] feat: ... PR 올려줘' 가 트리거다."
argument-hint: "검증: <실행한 명령과 결과> [참고: ...] [DDL: ...] [리뷰어: seonghoho] [--draft]"
context: fork
agent: git-ops
model: haiku
effort: low
background: false
---

# PR

commerce-foundry PR 본문을 작성하고 **gh 로 생성**한다. 대화 기록 없이 실행될 수 있으므로 필요한 정보는 인자와 저장소에서만 얻는다.

## Read First

- [docs/git-workflow.md](../../../docs/git-workflow.md) §6~7 — PR 규칙, 리뷰, 머지 방식
- [.github/PULL_REQUEST_TEMPLATE.md](../../../.github/PULL_REQUEST_TEMPLATE.md)

## 모드

| 요청 | 동작 |
|------|------|
| 기본 (`/pr`) | 본문 작성 → 푸시 → **PR 생성** → URL 출력 |
| "초안만", `--draft-body` | 제목·본문만 출력 |
| "드래프트 PR", `--draft` | `gh pr create --draft` |

## 입력 (인자)

호출자(메인 세션)는 저장소에서 알 수 없는 사실을 인자로 넘긴다.

| 인자 | 쓰는 곳 | 없을 때 |
|------|---------|---------|
| `검증:` 실제로 돌린 명령과 결과 | `검증 내역` | 본문 파일까지만 만들고 **푸시·생성하지 않는다** — "검증 내역 필요" 로 보고 |
| `참고:` 리뷰어가 알 점, guard 결과 요약, 30파일 초과 이유 | `참고 사항` | 저장소에서 확인한 사실만 적는다 |
| `DDL:` 운영 DDL | `운영 DDL` | 엔티티(`@Entity`)가 바뀌었으면 PR 을 만들지 않는다 |
| `리뷰어:` | `--reviewer` | 아래 4번 규칙으로 판단한다 |

## 절차

1. **변경 범위 확인**

   ```bash
   git status --short
   git fetch origin
   git log --oneline origin/develop..HEAD
   git diff --stat origin/develop...HEAD
   git diff --name-only origin/develop...HEAD
   ```

   - 커밋되지 않은 변경이 있으면 PR 에 포함되지 않는다고 알린다. 남의 변경일 수 있으니 대신 커밋하지 않는다.
   - **30파일 / 1,000줄을 넘으면** 인자 `참고:` 의 이유를 `참고 사항` 에 적는다. 이유가 없으면 PR 을 만들지 않고
     파일 수·줄 수를 보고한다 — 쪼갤지는 호출자가 정한다.

2. **이슈 번호** — 브랜치명 `<type>/<영역>/<번호>-<요약>` 의 번호를 쓴다. `gh issue view <번호> --json title` 로
   제목과 작업 범위를 확인한다. **PR 제목은 커밋된 diff의 영역과 주된 변경 목적**에 따라 [Git 협업 워크플로 §2](../../../docs/git-workflow.md#2-이슈) 기준으로 쓴다.
   기능 이슈에 연결하는 테스트 전용 PR은 `test`로 제목을 짓고 본문에 원래 `Issue Number: #번호`를 넣는다. 이슈 번호를 찾지 못하면 멈추고 보고한다.

3. **라벨** — 변경 경로로 정한다 (`.github/labeler.yml` 과 같은 표).

   | 경로 | 라벨 |
   |------|------|
   | `frontend/**` | `frontend-web` |
   | `backend/service/<name>-service/**` | `backend-<name>-service` |
   | `backend/core/**` | `backend-core` (+ 영향받는 서비스 라벨을 직접 더한다) |
   | `backend/cloud/api-gateway/**` / `service-discovery/**` | `backend-api-gateway` / `backend-service-discovery` |
   | `backend/docs/**` | `backend-docs` |

   실제 PR 제목의 타입으로 라벨을 고른다. `feat`는 `enhancement`, `fix`는 `bug`, `docs`는 `documentation`을 붙인다. 다른 타입에는 타입 라벨을 붙이지 않는다.
   `[INFRA]` · 루트 `[DOCS]` 는 서비스 라벨을 생략한다.

4. **리뷰어** — `[BE]` PR 이 API 계약(경로·요청/응답 필드·오류 코드)을 바꾸면 `--reviewer seonghoho` 를 붙인다.
   인자 `리뷰어:` 가 우선이다. 없으면 `*Controller.java`·`*Request.java`·`*Response.java` 변경 여부로 판단한다.

5. **본문 작성** — 템플릿을 채워 Write 도구로 임시 파일에 저장한다.
   - `## 타입`에서는 실제 PR 제목과 같은 타입 하나만 체크한다. 검증 체크박스는 확인한 항목만 체크한다.
   - `검증 내역` 에는 인자 `검증:` 으로 받은 **실제로 돌린 명령과 결과**만 적는다. 미실행·실패를 숨기지 않는다.
   - 결제·주문·재고를 건드렸으면 인자로 받은 `/payment-guard` · `/order-flow-guard` 결과 요약을 `참고 사항` 에 적는다.
   - 엔티티를 추가·변경했으면 `운영 DDL` 절에 인자 `DDL:` 로 받은 PostgreSQL DDL 을 적는다 (`coding-conventions.md` §9-8).
     운영에는 사용자가 직접 적용하므로 이 절이 유일한 근거다. 비어 있으면 PR 을 만들지 않는다.

6. **PR 상태 확인 · 푸시 · 생성**

   ```bash
   gh pr view --json number,state,url   # 현재 브랜치의 PR
   ```

   - `MERGED`·`CLOSED` 면 **푸시하지 않고** 보고한다. 머지된 PR 의 브랜치에 푸시한 커밋은 develop 에 들어가지 않는다.
   - `OPEN` 이면 푸시한 뒤 `gh pr edit <번호> --title <PR 제목> --body-file <본문 파일>` 로 제목·본문을 갱신한다. 타입이 바뀌면 이전 타입 라벨을 제거하고 새 타입 라벨을 적용한다.
   - PR 이 없으면 푸시 · 생성한다.

   ```bash
   git push -u origin HEAD
   gh pr create --base develop \
     --title "[BE] feat: 상품 목록·상세 조회 API 구현" \
     --body-file <본문 파일> \
     --assignee @me \
     --label backend-product-service --label enhancement
   ```

   이미 만든 PR 은 `gh pr edit <번호> --add-assignee @me --add-label <라벨>` 로 보정한다.

7. **출력** — PR URL, 붙인 라벨, 리뷰어, 그리고 머지 방법을 안내한다:
   `gh pr merge <번호> --rebase` (CI 통과 후). 원격 브랜치는 GitHub 가 자동 삭제한다 — 로컬 브랜치·워크트리 정리는
   `docs/git-workflow.md` §7-2. 머지 뒤 이슈 체크박스 갱신 · `gh issue close <번호>`.

## 본문 템플릿

```markdown
## 📝 작업 내용

[작업 내용을 2~4문장으로 요약]

### 주요 변경 사항

1. [주요 변경 1]
2. [주요 변경 2]
3. [주요 변경 3]

## 제목 규칙

`[영역] type: 요약` 형식으로 실제 변경의 영역과 목적을 적습니다. 기능 이슈의 테스트 전용 PR도 `[BE] test: 상품 목록 조회 경계값 검증`처럼 작성하고 아래에 원래 이슈 번호를 연결합니다.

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

- [ ] 코딩 컨벤션을 지켰나요?
- [ ] local ci test를 진행하셨나요?
- [ ] 완료 체크리스트를 확인하셨나요?
- [ ] 결제·주문·재고 로직을 건드렸다면 `/payment-guard` · `/order-flow-guard` 를 돌렸나요?
- [ ] 엔티티를 추가·변경했다면 아래 `운영 DDL` 절을 채웠나요?
- [ ] 비밀키·사업자 정보·고객 개인정보가 커밋에 섞이지 않았나요?

## 검증 내역

- [실제로 돌린 명령과 결과]

## 운영 DDL (엔티티를 바꾼 경우만)

```sql
-- local·dev 에서 ddl-auto: update 가 만든 결과 (pg_dump --schema-only -t <schema>.<table>)
```

## 참고 사항

- [리뷰어가 알아야 할 점 — API 계약 변경, FE 영향, 마이그레이션]

## 연관된 이슈

Issue Number: #
```

## Rules

- 한국어로 쓴다. 기능 단위로 묶고 파일 나열식 changelog 를 피한다.
- 제목 prefix 는 변경 범위에 맞춘다: `backend/` → `[BE]`, `frontend/` → `[FE]`, 문서만 → `[DOCS]`, 빌드·CI·Claude 설정 → `[INFRA]`.
- 백엔드 검증 명령: `./gradlew :service:<svc>:cleanTest :service:<svc>:check --no-build-cache`(바꾼 모듈만), 공용 모듈을 바꿨으면 `./gradlew compileTestJava`.
  루트 `./gradlew check` 는 로컬에서 돌리지 않는다 — 전 모듈은 CI 다. `검증 내역` 에는 로컬 모듈 결과와 CI run 의 그룹별 건수 표를 근거로 적는다.
- secret, token, private key, password, 사업자 실정보는 포함하지 않는다.
