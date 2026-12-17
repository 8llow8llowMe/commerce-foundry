# 점검과 배정

모든 회차는 `ledger.json` 을 먼저 읽고, 바꾼 내용이 있을 때만 다시 쓰고 `log.md` 에 한 줄 남긴다.

## 1분 PR 점검

### 1. 조회

```bash
gh pr list -R 8llow8llowMe/commerce-foundry --state open \
  --json number,title,headRefName,headRefOid,baseRefName,isDraft,mergeable,mergeStateStatus,body,author
```

열린 PR 이 없고 장부에도 바뀐 것이 없으면 `변화 없음` 으로 끝낸다. PR 을 슬롯과 이어 줄 때는 브랜치명의 이슈 번호와 장부의 `branch` 를 맞춘다. 장부에 없는 PR(사람이나 다른 세션이 올린 것)은 **게이트만 보고하고 자동 머지하지 않는다**. 사용자가 범위를 넓혔으면 예외.

### 2. 머지 게이트 — 모두 만족해야 한다

| 항목 | 확인 |
|------|------|
| 대상 | `baseRefName == develop`, draft 아님 |
| 충돌 | `mergeable == MERGEABLE`. `UNKNOWN` 은 머지 직후 흔하니 다음 회차에 다시 본다 |
| CI | `gh pr checks <N> -R …` 의 모든 체크가 `pass`(또는 `skipping`). `pending` 은 대기, `fail`·`cancel` 은 실패. 체크가 하나도 없으면 대기 |
| HEAD | 확인한 `headRefOid` 와 체크가 돈 커밋이 같다 |
| 금지 파일 | `gh pr diff <N> --name-only` 에 `HANDOFF*`, `.env`, 키·인증서 파일, `tmp/`·`.tmp/`·패치 파일이 없다 |
| 커밋 | `gh pr view <N> --json commits` 에 `작업 중 저장`·`WIP` 커밋이 없다 |
| 본문 | 시크릿·사업자 실정보·고객 개인정보·주문번호 원문이 없다 |
| 종료 키워드 | `Closes #N` 은 그 이슈 완료 기준을 다 채운 PR 에만. 부분 완료면 `Refs`/`Issue Number:` 로 고치게 한다 |
| 특수 경로 | `.github/workflows/**`, 공용 빌드 설정, 운영 DDL 을 **적용**하는 스크립트가 바뀌면 자동 머지하지 않고 사용자에게 올린다 |

### 3. 머지

- 게이트를 통과한 PR 중 **번호가 가장 낮은 하나**만 이번 회차에 머지한다.
- 직전에 HEAD 를 다시 읽고: `gh pr merge <N> -R 8llow8llowMe/commerce-foundry --rebase --match-head-commit <HEAD>`
- 실패하면 메시지를 그대로 장부에 적고 다음 회차에 상태를 다시 조회한다. 같은 명령을 바로 반복하지 않는다.
- PR 본문에 `DDL` 항목이 있으면 보고에 "배포 전 운영 DDL 필요"를 따로 적는다. 감독이 DDL 을 적용하지 않는다.

### 4. 실패·충돌 알림 (PR·HEAD·사유당 한 번)

키 `<PR>:<HEAD>:<사유>` 가 슬롯의 `notified` 에 있으면 다시 보내지 않는다. 없으면 담당 슬롯 세션에 [지시 보내기](setup.md#4-지시-보내기)로 보낸다.

```text
[감독] PR #<N> (<HEAD 7자리>) <CI 실패|충돌|develop 뒤처짐> — 같은 PR 에서 고쳐 주세요.
- 실패 체크: <이름> · 로그: <gh run 링크>
- 원인 요약: <로그에서 확인한 첫 실패 1~3줄>
- 기준: origin/develop <SHA>. 충돌이면 develop 으로 rebase 후 force-with-lease push.
- 권한은 첫 배정과 같다. 확인을 기다리지 말고 고쳐서 push 까지 한다.
- 새 PR 을 만들지 말고, 고친 뒤 새 HEAD·실행한 검증 명령과 결과를 PR 댓글로 남겨 주세요.
```

- 실패 원인은 `gh run view <run-id> --log-failed` 에서 직접 확인한 줄만 쓴다. 추측하지 않는다.
- 전송이 실패하면 슬롯을 `BLOCKED` 로 두고, 위 알림 전문을 사용자에게 건네 그 claude.ai/code 세션에 붙여 달라고 요청한다. PR 댓글로 대신 지시하지 않는다(클라우드 세션은 GitHub 를 지켜보지 않는다). 로컬 하위 에이전트로 대신 고치게 하지 않는다.

### 5. 머지 후 정리

1. `git fetch origin develop` 후 머지 SHA 가 `origin/develop` 에 들어갔는지 확인한다.
2. **Closes 이슈**: 본문의 체크박스를 PR 변경·CI 로 증명되는 것만 `[x]` 로 바꾸고(`gh issue edit --body-file`), 남은 조건이 없으면 닫는다. GitHub 가 이미 닫았으면 체크박스만 맞춘다.
3. **Refs 이슈**: 끝난 항목만 체크하고, 남은 항목을 한국어 댓글로 남긴다(`PR #N 머지 <SHA> — 남은 일: …`).
4. 원격 브랜치가 자동 삭제되지 않았으면 `gh api -X DELETE repos/8llow8llowMe/commerce-foundry/git/refs/heads/<branch>`. 감독이 만든 로컬 워크트리는 없으니 로컬 정리는 하지 않는다. 사용자의 로컬 워크트리는 건드리지 않는다.
5. 슬롯을 `DONE` → `IDLE` 로 바꾸고 `log.md` 에 PR·SHA·이슈 처리 결과를 적는다.

## 5분 배정

`assign.enabled` 가 `false` 면 아무것도 보내지 않고 끝낸다.

### 빈 슬롯 판정

`IDLE` 이고, 그 슬롯의 마지막 배정 PR 이 머지·종료됐거나 사용자가 그 배정을 거둔 경우만 빈 슬롯이다.
`WAITING`·`RUNNING`·`PR_OPEN` 은 빈 슬롯이 아니다. `WAITING` 이 15분 넘도록 이슈 번호가 든 원격 브랜치(`git ls-remote --heads origin`)·PR·이슈 댓글이 없으면 재발송하지 말고, 세션 화면을 확인해 달라고 사용자에게 요청한다.
`WAITING`·`RUNNING` 슬롯의 이슈에 배정 뒤 새로 달린 차단 댓글이 있으면 확인한다. 배정 메시지 `권한` 절의 예외면 `BLOCKED` 로 바꾸고 사용자에게 물어 답을 그 세션에 보낸다. 예외가 아니면 사용자에게 묻지 않고 "권장안대로 진행" 을 보낸다.

### 이슈 고르기

```bash
gh issue list -R 8llow8llowMe/commerce-foundry --state open --limit 100 \
  --json number,title,labels,assignees,milestone,body
```

1. 순서: 사용자 지정 우선 이슈 → `bug` 라벨 → 마일스톤 → 오래된 순.
2. 제외: 다른 슬롯·사람의 열린 PR 이 있는 이슈, `blocked`·결정 대기 이슈, 사용자 결정이 본문에 미정으로 남은 이슈, 운영 DDL 적용·데이터 이관·배포가 주 작업인 이슈.
3. 소유 경로가 겹치지 않게 한다. 같은 서비스의 같은 컨텍스트(예: `order-service` 클레임 환불)나 같은 공용 파일(빌드 설정·공용 문서·오류 코드 대역)을 바꿀 이슈는 한 번에 한 슬롯만.
4. 큰 이슈는 나누지 않고 한 슬롯에 맡긴다. 같은 이슈 안에서 PR 을 여러 개로 나눠 이어서 올리게 한다. 별도 이슈로 나누는 것은 사용자가 승인했을 때만 한다.
5. 한 회차에 빈 슬롯마다 하나씩, 겹침이 없는 범위에서만 보낸다.

### 배정 기록

보내기 **전에** 장부에 `key`(`S<n>-<이슈>-<회차>`)·슬롯·이슈·`baseSha`(`git rev-parse origin/develop`)·`status: WAITING` 을 적는다. 그다음 메시지를 보낸다.

보내는 방법은 [지시 보내기](setup.md#4-지시-보내기) 하나다. 세션이 더 필요하면 먼저 사용자에게 묻고 [세션 열기](setup.md#3-세션-열기)로 연다.
원격 브랜치가 보이면 `RUNNING`, PR 이 보이면 `PR_OPEN` 으로 바꾼다.

## 배정 메시지

변수만 채워 전문을 보낸다. 자격증명·고객 정보는 넣지 않는다.
작업자는 클라우드 VM 에 있어 감독 PC 의 파일을 읽지 못한다. **로컬 경로(`D:/…`, `../commerce-foundry-wt/.tmp/…`, 공통 규칙 파일, Gradle 순번표·잠금)를 메시지에 넣지 않고**, 지킬 규칙은 아래처럼 본문에 직접 싣는다. 클라우드 세션은 각자 빌드하므로 로컬 Gradle 순번표 규칙은 해당 없다.

```text
[감독 배정] S<n> · 이슈 #<번호> · 배정 키 <키>
저장소 8llow8llowMe/commerce-foundry · 기준 origin/develop <SHA>

목표: <이슈 제목 한 줄>
범위·완료 기준: 이슈 본문의 작업 상세·완료 기준을 따른다. <추가 범위가 있으면>
소유 경로: <예: backend/order-service/**/claim/**> · 건드리지 말 것: <겹치는 다른 슬롯의 경로>
선행: <선행 이슈·PR 또는 없음>

권한 — 이 배정에서 아래를 모두 허용한다. 해도 되는지 묻거나 확인을 기다리지 말고 진행한다.
- 저장소 파일 읽기 · 생성 · 수정 · 삭제. 소유 경로 밖은 이 작업에 꼭 필요한 파일만 바꾸고 PR 본문에 적는다.
- 셸 명령, 빌드 · 시험, 의존성 설치, 하위 에이전트와 스킬 사용.
- 자기 작업 브랜치의 커밋 · push · rebase · force-with-lease push, develop PR 생성 · 수정, 담당 이슈 댓글.
- 설계나 구현에서 선택이 필요하면 권장안을 골라 진행하고 PR 본문 "자체 결정" 절에 고른 안 · 이유 · 바꾸는 방법을 적는다.
아래만 하지 않고 이슈 댓글에 이유와 선택지를 남긴다. 답을 기다리는 동안 나머지 작업은 계속한다.
- DB 에 SQL 적용, 데이터 이관 · 삭제, 배포, 운영 기능 플래그 켜기
- 실제 결제 · 환불 · 고객 발송, 비밀값 · 외부 계약, 법률 판단
- .github/workflows 변경, 이슈를 새로 나누기, 다른 사람이나 다른 슬롯의 브랜치 · PR 변경

순서 (스킬을 건너뛰지 않는다)
1. /issue-start <번호> 로 브랜치를 만들고 바로 push 해 착수를 알린다(git push -u origin HEAD).
2. 반드시 /orchestrator 로 작업을 분류하고, 그 안내대로 하위 에이전트를 써서 탐색 → 구현 → 검증 → 검토한다. 결제·주문·재고를 건드리면 /payment-guard · /order-flow-guard 를 돌린다.
3. 검증 명령을 실제로 돌리고, 커밋한 뒤 반드시 /pr "검증: <명령과 결과>" 로 develop PR 을 만든다. PR 이 만들어져야 배정이 끝난다.
   이슈를 다 끝내지 못하면 Closes 대신 Issue Number: #<번호> 로 연결한다.
   Docker 가 없어 Testcontainers 시험이 건너뛰어지면 그렇게 적고, PR CI 결과를 확인해 PR 댓글로 남긴다.
   이슈에 남은 조각이 있으면 CI 를 기다리지 말고 새 브랜치에서 이어서 진행한다.

지킬 것
- 공개 저장소: 시크릿·사업자 실정보·고객 개인정보·주문번호 원문을 코드·커밋·PR 에 쓰지 않는다.
- git add -A / git add . / git stash 금지. 경로를 하나씩 스테이징한다.
- 머지하지 않는다(감독이 한다). 운영 DDL·데이터 이관은 적용하지 않고 PR 본문 DDL 항목에 적는다.
- HANDOFF 파일·임시 패치·IP 는 커밋하지 않는다.
- 새 오류 코드는 develop 과 열린 PR 에서 같은 번호가 없는지 확인한다. rebase 할 때마다 다시 확인한다.
- 내 PR 이 CONFLICTING 이 되면 develop 으로 rebase 하고 다시 검증한 뒤 force-with-lease 로 push 한다.
- 이 메시지에 없는 로컬 파일·경로를 찾지 않는다. 필요한 규칙은 저장소의 CLAUDE.md 와 각 워크스페이스 docs/ 가 정본이다.

보고 (한국어) — 감독은 이 대화를 읽지 못하고 GitHub 만 본다.
- 막혔을 때: 이슈 댓글로 차단 사유와 필요한 결정을 남긴다. 세션 링크는 적지 않는다.
- 완료 시: 실행한 검증 명령과 결과, 남은 조건을 PR 본문에 남긴다.
```
