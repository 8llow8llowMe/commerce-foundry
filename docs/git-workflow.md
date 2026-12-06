# Git 협업 워크플로

> 저장소 전체(BE/FE 공통) 기준이다. 엔트리는 루트 `CLAUDE.md`.
> 이 문서가 이슈·브랜치·커밋·PR·머지 규칙의 정본이다.

## 1. 전체 흐름

```text
이슈 생성 → 브랜치 생성 → 작업·커밋 → PR 생성 → CI 통과 → Rebase and merge → 브랜치 삭제 → 이슈 갱신
                                                          └→ (백엔드) Jenkins 가 배포 라벨이 붙은 모듈만 dev 에 배포 (§8)
```

| 단계 | 지킬 것 | 스킬 |
|------|---------|------|
| 이슈 생성 | 화면 / 기능 단위, 담당자·라벨 지정 | `/issue` |
| 브랜치 생성 | 이름에 이슈 번호 포함, `develop` 에서 분기 | `/issue-start` |
| PR 생성 | `Issue Number` · assignee · 라벨 | `/pr` |
| Rebase and merge | `develop` 선형 유지 (ruleset 이 강제), 원격 브랜치 자동 삭제 | |
| **이슈 갱신** | **체크박스 갱신 → 전부 끝났으면 닫기** | |

**이슈 없이 브랜치를 만들지 않는다.** 이슈가 작업 단위이자 추적 지점이다.

### 브랜치 구조

| 브랜치 | 용도 |
|--------|------|
| `main` | 운영 배포본. 릴리스 PR(develop → main)로만 바뀐다 |
| `develop` | 통합 브랜치. 모든 작업 PR 의 base |
| `<type>/<영역>/<번호>-<요약>` | 이슈 하나의 작업 브랜치 |

## 2. 이슈

### 단위

> **화면 / 기능 단위로 쪼갠다.**

| 좋음 | 나쁨 |
|------|------|
| `상품 상세 조회 API 구현` | `상품 DTO 작성` (너무 잘음 — 중간 상태가 develop 에 쌓인다) |
| `어드민 상품 등록·수정 화면` | `어드민 전체 구현` (너무 큼 — PR 이 100파일을 넘는다) |

명세·구현·테스트는 **한 이슈에 묶는다.** 보통 하나의 이슈를 하나의 PR에서 처리하고, PR은 **30파일 이내**를 목표로 한다. 같은 이슈의 작업을 여러 PR로 나누면 모든 PR에서 해당 이슈 번호를 연결한다.

### 제목 · 담당자 · 라벨

- 제목은 커밋과 같은 `[영역] type: 요약` 형식이다. 영역은 `BE`, `FE`, `DOCS`, `INFRA` 중 하나다.
- 이슈 제목은 예정된 작업을 기준으로 분류한다. PR 제목과 타입 체크박스·타입 라벨은 PR에 포함된 실제 변경의 주된 목적을 기준으로 고른다.
- 템플릿은 `.github/ISSUE_TEMPLATE/`의 기능·버그 양식을 사용한다.

| 타입 | 고르는 기준 | 제목 예시 |
|---|---|---|
| `feat` | 새 기능을 추가한다. 기능과 그 검증 테스트를 함께 추가하는 변경도 포함한다. | `[BE] feat: 상담 내역 조회를 추가하고 동작을 검증한다` |
| `test` | 서비스 동작을 유지하면서 테스트를 추가하거나 보강한다. | `[BE] test: 상담 내역 조회의 경계값을 검증한다` |
| `fix` | 기존 버그를 고친다. 수정과 회귀 테스트를 함께 포함할 수 있다. | `[BE] fix: 상담 내역의 누락을 수정한다` |
| `refactor` | 외부 동작을 유지하면서 코드 구조를 개선한다. | `[BE] refactor: 상담 상태 변환을 한곳으로 모은다` |
| `chore` | 단순 유지보수, 빌드·도구·저장소 설정을 변경한다. | `[INFRA] chore: CI 작업 이름을 정리한다` |
| `docs` | 문서만 수정한다. | `[DOCS] docs: 개발 환경 실행 절차를 갱신한다` |
| `style` | 동작을 유지하면서 공백·들여쓰기 등 코드 형식만 정리한다. | `[BE] style: 상담 테스트의 들여쓰기를 정리한다` |

| 영역 | 기본 담당자 (assignee) |
|------|------------------------|
| `[BE]` | `shindonggeun` |
| `[FE]` | `seonghoho` |
| `[INFRA]` / `[DOCS]` | `shindonggeun` (프론트 전용 설정·문서면 `seonghoho`) |

라벨은 **서비스 라벨 + 타입 라벨**을 함께 붙인다.

| 범위 | 서비스 라벨 |
|------|-------------|
| `frontend/` | `frontend-web` (영역 라벨) |
| `frontend/apps/<app>` · 공용 `packages/**` · 빌드 설정 | `frontend-storefront` / `frontend-admin` (배포 라벨, `frontend/docs/deploy.md` §4 — labeler 가 붙인다) |
| `backend/service/<name>-service` | `backend-<name>-service` (`auth` / `product` / `order` / `payment` / `delivery`) |
| `backend/core/**` | `backend-core` |
| 게이트웨이 / 유레카 | `backend-api-gateway` / `backend-service-discovery` |
| 백엔드 문서 | `backend-docs` |

| 타입 | 타입 라벨 |
|------|-----------|
| `feat` | `enhancement` |
| `fix` | `bug` |
| `docs` | `documentation` |

`[INFRA]` / `[DOCS]` 처럼 어느 워크스페이스도 가리키지 않는 변경은 서비스 라벨을 **새로 만들지 않고 생략**한다.

### 마일스톤

| 마일스톤 | 범위 |
|----------|------|
| `v1.0 국내 오픈` | 카페24 대체에 필요한 최소 기능 — 상품·회원·장바구니·주문·국내 결제·배송·어드민 |
| `v1.1 해외 판매` | 영문 스토어·USD·PayPal·해외 배송비 |

## 3. 브랜치

### 네이밍 (필수)

```text
<type>/<영역>/<이슈번호>-<요약>
```

| 자리 | 값 |
|------|-----|
| `type` | `feature` \| `fix` \| `chore` \| `refactor` \| `docs` \| `test` \| `style` |
| `영역` | `be` \| `fe` \| `infra` \| `common` (`[DOCS]` 나 양쪽에 걸치면 `common`) |
| `이슈번호` | GitHub 이슈 번호 |
| `요약` | 영문 kebab-case, 2~4단어 |

```bash
feature/be/12-product-detail-api
feature/fe/20-cart-page
fix/be/31-stock-release
chore/infra/1-repo-bootstrap
```

### 시작

```bash
git fetch origin
git switch --no-track -c feature/be/12-product-detail-api origin/develop
# 워크트리로 시작할 때
git worktree add --no-track -b feature/be/12-product-detail-api ../commerce-foundry-wt/12-product-detail-api origin/develop
# 첫 푸시 — 같은 이름의 원격 브랜치를 upstream 으로 잡는다
git push -u origin HEAD
```

- **`--no-track` 을 붙인다.** 원격 브랜치에서 분기하면 git 이 upstream 을 `origin/develop` 으로 잡아, 맨 `git push` 가 develop 쪽을 향할 수 있다.
  분기 직후 `git rev-parse --abbrev-ref @{u}` 가 비어 있어야 한다.

`/issue-start 12` 가 이 과정을 대신한다.

## 4. 커밋

- 형식: `[영역] type: 요약` — 예: `[BE] feat: 상품 상세 조회 API 구현 (#12)`
- 타입은 `feat` / `fix` / `chore` / `refactor` / `style` / `docs` / `test`
- **의미 단위로 나눈다.** `Rebase and merge` 라서 **커밋이 그대로 develop 에 남는다.**
  "wip", "fix typo" 같은 커밋을 남기지 않는다.
- 커밋 제목 끝에 `(#이슈번호)` 를 붙인다 — `git log` 만으로 이슈가 추적된다.

### 4-1. 작업 트리를 혼자 쓰지 않는다

같은 작업 트리에서 다른 Claude 세션이나 사람이 동시에 파일을 고치고 있을 수 있다.

| 하지 않는다 | 대신 |
|-------------|------|
| `git add -A` · `git add .` | **경로를 하나씩 적는다.** 커밋 전에 `git diff --cached --name-only` 로 확인한다 |
| `git stash` | 남의 진행 중 작업을 통째로 치운다. 중간 상태 검증은 **워크트리**로 한다 |
| 남의 파일에 포매터 실행 | 내 변경이 아닌 파일을 고치지 않는다 |

**커밋 전에 항상 `git status --short` 로 내 것이 아닌 변경이 있는지 먼저 본다.**

### 4-2. 공개 저장소다

`8llow8llowMe/commerce-foundry` 는 public 이다. 아래는 **커밋·이슈·PR 어디에도** 쓰지 않는다.

- PG 시크릿 키, 클라이언트 키(라이브), JWT 서명 키, DB 비밀번호
- 사업자등록번호·정산 계좌 같은 사업자 실정보 (값은 Vault 에 등록 — `backend/docs/secret-management.md`)
- 고객 이름·전화번호·주소·주문번호 원문 (이슈에 적어야 하면 마스킹)
- 카페24 이관 원본 엑셀 (`.gitignore` 로 막혀 있다)

## 5. develop 동기화는 rebase 로 한다

```bash
git fetch origin
git rebase origin/develop
```

`git merge origin/develop` 은 쓰지 않는다. 브랜치에 머지 커밋이 섞이면 `Rebase and merge` 가
히스토리를 예상과 다르게 평탄화한다.

## 6. PR

### 생성

```bash
git push -u origin feature/be/12-product-detail-api
gh pr create --base develop \
  --title "[BE] feat: 상품 상세 조회 API 구현" \
  --body-file <본문> \
  --assignee @me \
  --label backend-product-service --label enhancement
```

- 본문은 `.github/PULL_REQUEST_TEMPLATE.md` 를 채운다. `/pr` 스킬을 쓰면 된다.
- **`Issue Number: #12` 를 반드시 채운다.**
- PR 제목은 실제 변경의 영역과 목적을 사용한다. 기능 이슈의 테스트 전용 PR은 `test`를 쓰고 `Issue Number: #번호`에 원래 이슈를 연결한다. 이슈 제목과 PR 제목은 각각 올바른 제목 형식을 따른다.
- 타입 체크박스는 PR 제목의 타입 하나만 선택하고, 타입 라벨도 그 타입에 맞춘다.
- **assignee 와 라벨을 생성 시점에 함께 지정한다.** 나중에 붙이려고 미루지 않는다.
- 여러 영역에 걸치면 라벨을 **모두** 붙인다. `.github/workflows/label.yml` 이 경로로 서비스 라벨을
  자동으로 더하지만, 그래도 생성 시점에 확인한다.
- **30파일 / 1,000줄을 넘으면** 쪼갤 수 있는지 먼저 보고, 넘겨야 하면 이유를 본문에 적는다.

### 리뷰

- 2인 팀이라 셀프 머지를 허용한다. 단 **PR 은 생략하지 않는다.**
- **API 계약이 바뀌는 [BE] PR 은 `seonghoho` 를 리뷰어로 지정한다** — 프론트가 깨지는 변경을 머지 전에 알린다.
- 결제·주문·재고를 건드린 PR 은 `/payment-guard` · `/order-flow-guard` 결과를 본문 `참고 사항` 에 남긴다.

## 7. 머지 · 이슈 갱신 · 릴리스

- 작업 PR 의 머지는 **`Rebase and merge`** 만 쓴다: `gh pr merge <번호> --rebase`
- **CI 통과가 머지 조건이다.**
- 머지되면 **원격 브랜치는 GitHub 가 자동으로 지운다** (아래 저장소 설정). 남는 일은 로컬 정리다 — 아래 §7-2.
- 머지 뒤 이슈 체크박스를 갱신하고, 전부 끝났으면 이슈를 닫는다. `develop` 머지는 `Closes #N` 으로
  자동으로 닫히지 않는다 (기본 브랜치가 `main` 이라서) — `gh issue close <번호>` 로 직접 닫는다.
- **릴리스(develop → main)는 `Create a merge commit`** 을 쓴다: `gh pr merge <번호> --merge`.
  `develop` 은 ruleset 으로 삭제가 막혀 있어 자동 삭제 대상이 아니다.

### 7-1. 저장소 설정

GitHub 에 적용돼 있는 값이다. 바꾸면 이 표도 같이 고친다 (`gh api repos/8llow8llowMe/commerce-foundry`, `.../rulesets`).

| 설정 | 값 | 이유 |
|------|-----|------|
| Allow rebase merging | 켬 | 작업 PR 의 유일한 머지 방식. 커밋이 그대로 develop 에 남는다 |
| Allow merge commits | 켬 | **릴리스(develop → main) 전용.** 작업 PR 에는 아래 ruleset 이 막는다 |
| Allow squash merging | 끔 | 의미 단위로 나눈 커밋을 하나로 뭉갠다 |
| Automatically delete head branches | 켬 | 머지된 원격 작업 브랜치를 남기지 않는다 |
| Ruleset `develop-linear-history` | `develop` 에 선형 이력 강제 · 삭제 금지 | 작업 PR 이 merge commit 으로 들어오는 것을 막는다 |

### 7-2. 로컬 정리

```bash
git fetch --prune origin
git switch develop && git merge --ff-only origin/develop
git worktree remove <워크트리 경로>    # 워크트리에서 작업했다면 — 브랜치를 쥐고 있어 먼저 지운다
git branch -D <머지된 브랜치>          # 리베이스 머지라 SHA 가 달라 -d 는 거부된다
```

- `-D` 전에 `git diff <브랜치> origin/develop` 이 비었거나 `git cherry -v origin/develop <브랜치>` 가 전부 `-` 인지
  (= 이미 develop 에 있음) 확인한다.
- 워크트리는 저장소 밖 `../commerce-foundry-wt/<번호>-<요약>` 에 만든다. 저장소 안에 두면 빌드 산출물·`.gitignore` 와 섞인다.
- Windows 에서 `git worktree remove` 가 `Filename too long` 으로 실패하면 **등록은 풀리고 폴더만 남는다** (Gradle 빌드 산출물의 긴 경로).
  위 diff 확인을 마친 뒤 PowerShell `Remove-Item -LiteralPath '\\?\<절대 경로>' -Recurse -Force` 로 남은 폴더를 지우고
  `git worktree prune` 한다. 다시 겪지 않으려면 `git config --global core.longpaths true` 를 켠다.

## 8. 머지 → 배포

배포는 GitHub Actions 가 아니라 Jenkins 멀티브랜치 파이프라인이 한다. 백엔드 정본은 [`backend/docs/jenkins-cicd-guide.md`](../backend/docs/jenkins-cicd-guide.md) 다.

| 브랜치에 들어오면 | 배포 환경 | 무엇이 나가는가 |
|-------------------|-----------|-----------------|
| `develop` (작업 PR 의 Rebase and merge) | dev | 머지된 PR 에 **배포 라벨**(`backend-<module>`)이 있고 그 모듈에 영향이 있는 변경 |
| `main` (릴리스 PR 의 merge commit) | prod | 릴리스 PR 에 배포 라벨이 있는 모듈 |
| 그 밖의 브랜치 · PR | 없음 | PR 은 빌드 · 테스트만 한다 |

- **라벨이 곧 배포 대상이다.** 라벨이 없으면 아무것도 배포하지 않는다(fail-closed). `label.yml` 이 PR 을 열 때 경로로 붙이지만, 머지 전에 확인한다.
- `backend-core` · `backend-docs` 는 배포 라벨이 아니다. core 만 바꾼 PR 은 다시 올릴 모듈의 `backend-<module>` 라벨을 작성자가 더한다.
- 릴리스 PR 은 열린 뒤 develop 에 들어온 변경의 라벨이 자동으로 붙지 않는다. 머지 전에 이번 릴리스의 배포 모듈과 라벨을 맞춘다.
- 라벨을 빠뜨리고 머지했거나 이전 커밋으로 되돌릴 때는 Jenkins 잡을 `FORCE_DEPLOY` 로 실행한다. main(prod) 은 입력 승인을 한 번 더 받는다.
- 백엔드 배포는 lock `commerce-foundry-backend-deploy` 로 한 번에 하나씩 나간다.
