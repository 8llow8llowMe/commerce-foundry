# 시작 순서 (Antigravity)

## 1. 묻기

[SKILL.md](../SKILL.md#호출하면-먼저-묻는다-필수)의 질문으로 슬롯 수·실행 방식·이슈·자동 머지 여부를 `ask_question` 한 번으로 정한다.

## 2. 점검

1. `agy --help`, `agy models`, `gh auth status`, `git fetch origin develop`, `git rev-parse origin/develop`을 확인한다.
   - `agy models`에서 요청한 모델 ID(`gemini-4-carbon-high`, `gemini-4-neon-high`, `gemini-4-neon-xhigh`, `gemini-4-hydrogen-medium`, `gemini-4-hydrogen-high`, `gemini-4-hydrogen-low`)가 실제로 선택 가능한지 확인한다.
   - GitHub 쓰기 권한이 없으면 자동 머지를 끈다.
2. 다른 도구의 감독과 충돌하지 않는지 확인한다.
   - Windows 예약 작업 `CommerceFoundryCloudPrMergeFast` · `CommerceFoundryCloudPrWatch`(Codex 감독)가 켜져 있으면 어느 쪽을 쓸지 묻는다.
   - `../commerce-foundry-wt/.tmp/cloud-supervisor/ledger.json`(Claude 감독)에 활성 배정이 있으면 중복 슬롯/PR 머지가 일어나지 않도록 소유권을 확인한다.
3. 비밀값은 사용자가 원격 프로젝트 환경 또는 로컬 Vault/env에 직접 두고, 감독은 키 **이름**만 다룬다.

## 3. 슬롯 실행 · 지시 보내기

[배정 메시지](operations.md#배정-메시지)를 장부 폴더의 파일(`messages/<배정 키>.txt`, UTF-8 no BOM)로 저장한다.

### 방식 A: Antigravity 원격 에이전트 (`agy --remote-agent`, Google Cloud ACE uVM)

`agy --remote-agent`는 현재 `--print`(`-p`)를 지원하지 않는다(2026-12-16 실측: `error: --remote-agent does not support --print yet`).
대신 [dispatch-remote-slot.py](../scripts/dispatch-remote-slot.py)가 창 없이(`CREATE_NO_WINDOW`) `agy --remote-agent --dangerously-skip-permissions --model <모델ID> --log-file <로그> -i <프롬프트>`를 실행해 Google 클라우드 `ACE uVM` 기동과 대화 ID 발급을 확인한 뒤 로컬 CLI 프로세스를 정리한다.

```powershell
# 새 원격 세션으로 배정 (창 없음, JSON으로 projectId · conversationId · vmId · resumeCommand 반환)
python -X utf8 .agents/skills/agy-cloud-supervisor/scripts/dispatch-remote-slot.py `
  --project "<원격 프로젝트 이름 또는 ID>" `
  --model gemini-4-neon-high `
  --message-file "<메시지 파일>" `
  --log-file "..\commerce-foundry-wt\.tmp\agy-cloud-supervisor\logs\<배정 키>.log"
```

- **권한**: `--dangerously-skip-permissions`는 도구 허용을 묻지 않게 한다(1.5.32 도움말). 원격 VM에도 그대로 적용되는지는 아직 실측하지 않았다. 원격 프로젝트의 권한 설정이 더 좁으면 그 설정이 우선할 수 있으니, 첫 슬롯이 허용을 기다리면 사용자에게 원격 프로젝트의 권한 설정 확인을 요청한다.
- **1회 사전 준비 (필수)**: 지정할 원격 프로젝트(`--project`)에 Antigravity App/Web의 **Remote > GitHub Repositories** (또는 대화형 `/projects`)로 `8llow8llowMe/commerce-foundry` 저장소가 연결되어 있어야 한다.
- `--project`를 생략하면 이 머신의 기본 원격 프로젝트가 사용된다. 단, 처음 자동 생성된 빈 `CLI Project`에는 저장소가 연결되어 있지 않으므로 반드시 저장소가 연결된 원격 프로젝트 이름 또는 ID를 지정한다.
- 반환 JSON의 `projectId` · `conversationId` · `vmId`를 장부의 `slots.S<n>`에 기록한다.
- 사용자가 나중에 직접 열어 확인하려면 Antigravity App/Web의 Remote 대화 목록 또는 반환된 `resumeCommand`(`agy --remote-agent --project <projectId> -r <conversationId>`)를 실행한다.
- **후속 지시 (CI 실패 · 충돌 · rebase)**: `agy --remote-agent -r <id> -i`는 실측상 기존 대화에 이어 붙이지 않고 새 원격 대화를 생성하므로(2026-12-16 확인), 후속 지시도 동일한 `--project`에 `dispatch-remote-slot.py`로 PR 번호·기존 브랜치명·HEAD SHA·실패 로그 요약을 담아 새 원격 VM 세션으로 전달한다.
- **S1을 먼저 열어 배정한 뒤, 이슈 번호가 든 원격 브랜치가 올라오는지 본다**(`git ls-remote --heads origin`, 최대 15분). 브랜치가 올라오면 원격 환경·GitHub 권한이 정상이므로 나머지 슬롯을 열어 배정한다.
- 15분 안에 브랜치도 이슈 댓글도 없으면 나머지를 열지 말고, 원격 프로젝트의 저장소 연결·GitHub 권한·환경 설정(`/env-setup`)을 확인하도록 사용자에게 보고한다.
- 스크립트가 실패(`ok: false`)하면 같은 메시지를 즉시 재전송하지 않는다. `logFile`에서 실제 원인을 확인해 보고한다.

### 방식 B: 로컬 격리 `/swarm` 병렬 (사용자가 명시적으로 선택한 경우만)

- 원격 프로젝트가 설정되지 않았거나 사용자가 로컬 `/swarm` 병렬을 선택한 경우에만 사용한다.
- 각 슬롯 워커는 반드시 `workspace: "branch"` 또는 `"share"`로 격리하고, 이슈 난이도에 맞는 모델을 고정한다:
  - 아키텍처 설계: `gemini-4-carbon-high`
  - 복잡한 리팩토링·핵심 비즈니스 로직: `gemini-4-neon-high` (T3·고난도 `gemini-4-neon-xhigh`)
  - 일반 기능 개발(DTO·CRUD): `gemini-4-hydrogen-medium` ~ `gemini-4-hydrogen-high`
  - 단순 문서·git 작업: `gemini-4-hydrogen-low` ~ `gemini-4-hydrogen-medium`
- 로컬 빌드 자원 경합을 막기 위해 워커는 변경 클래스 단위 테스트만 돌리고, 전체 모듈 check는 PR CI 또는 메인 세션 통합 시 확인한다(`backend/docs/local-run-guide.md` §4-1).

## 4. 예약 걸기 (`schedule` 도구)

`manage_task(Action="list")`로 같은 예약이 이미 없는지 확인한 뒤 `schedule` 도구로 두 크론을 등록한다.

| 예약 | `CronExpression` | `Prompt` |
|------|------------------|----------|
| PR 점검 | `* * * * *` | `agy-cloud-supervisor tick pr` |
| 배정 | `*/5 * * * *` | `agy-cloud-supervisor tick assign` |

- 등록된 TaskId를 장부의 `crons.pr`, `crons.assign`에 저장한다.
- `pause` · `stop`은 `manage_task(Action="kill", TaskId="<id>")`로 중지한다.
- 감독은 회차 안에서 빌드·테스트를 돌리거나 오래 대기하지 않는다.

## 장부

경로: `../commerce-foundry-wt/.tmp/agy-cloud-supervisor/`. `ledger.json`은 현재 상태이며 쓰기 전에 항상 다시 읽는다.

```json
{
  "repo": "8llow8llowMe/commerce-foundry",
  "base": "develop",
  "mode": "remote-agent",
  "project": null,
  "autoMerge": { "enabled": false, "approvedAt": null, "scope": "develop 대상 · CI 통과 · 장부에 등록된 PR" },
  "assign": { "enabled": true, "priority": ["#12", "#34"] },
  "crons": { "pr": "<task id>", "assign": "<task id>" },
  "slots": {
    "S1": {
      "session": "<conversation id>",
      "vmId": "<ACE uVM id>",
      "name": "AGY S1",
      "model": "gemini-4-neon-high",
      "status": "RUNNING",
      "issue": 12,
      "key": "S1-12-1",
      "branch": "fix/be/12-...",
      "baseSha": "<develop SHA>",
      "pr": 345,
      "head": "<SHA>",
      "notified": ["345:<SHA>:CI_FAILED"],
      "updatedAt": "2026-12-16T10:05"
    }
  },
  "waitingUser": []
}
```

슬롯 상태: `IDLE` · `WAITING`(보냄, 착수 미확인) · `RUNNING`(브랜치 확인) · `PR_OPEN` · `BLOCKED`(사유 필수) · `DONE`(머지 확인).

`log.md`에는 변화가 있던 회차만 한 줄씩 적는다: `2026-12-16 10:05 · S1 · #345 머지 a1b2c3d · #12 닫음`.
