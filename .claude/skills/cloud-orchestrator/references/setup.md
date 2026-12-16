# 시작 순서

## 1. 묻기

[SKILL.md](../SKILL.md#호출하면-먼저-묻는다-필수) 의 질문으로 세션 수·새로/기존·이슈·자동 머지를 정한다.

## 2. 점검

1. `claude --version` · `gh auth status` · `git rev-parse origin/develop`(먼저 `git fetch origin develop`)을 확인한다. GitHub 쓰기 권한이 없으면 자동 머지를 끈다.
2. Codex 감독 예약(Windows 작업 `CommerceFoundryCloudPrMergeFast` · `CommerceFoundryCloudPrWatch`)이 켜져 있으면 어느 쪽을 쓸지 묻는다. 다른 PC 의 감독은 여기서 보이지 않으므로, 장부에 없는 머지가 최근에 있으면 함께 묻는다.
3. 클라우드 환경은 사용자가 설정해 둔 기본 환경을 그대로 쓴다. 환경이 없다는 오류가 날 때만 `/remote-env` 로 고르도록 안내한다. 비밀값은 사용자가 환경에 직접 넣고 감독은 키 **이름**만 다룬다.

## 3. 세션 열기

`claude --cloud "<설명>"` 은 대화형 터미널이 있어야 새 세션을 만든다. 감독의 Bash·PowerShell 도구에서 직접 실행하면 실패하므로 **새 터미널 창**을 띄운다(PowerShell 도구, 저장소 루트):

```powershell
Start-Process powershell -WorkingDirectory (Get-Location) -ArgumentList '-NoExit', '-Command', "claude --cloud '<첫 메시지>' -n 'CF S1' --ref develop --model claude-opus-5-5 --effort high"
```

- 첫 메시지는 아래 한 줄만 쓴다. 작은따옴표와 줄바꿈을 넣지 않는다. 배정 전문은 세션이 열린 뒤 §4 로 보낸다.

  ```text
  너는 commerce-foundry 작업자 CF S1 이다. 아직 작업하지 말고 세션 링크, 모델 이름, git rev-parse HEAD, /issue-start · /orchestrator · /pr 스킬이 보이는지, gh auth status 결과를 한 줄씩 답하고 배정을 기다려라.
  ```

- **S1 하나를 먼저** 연다. 사용자에게 창에 나온 답과 세션 링크를 붙여 달라고 하고 아래를 확인한 뒤 나머지를 연다.

  | 확인 | 맞지 않으면 |
  |------|-------------|
  | 모델 Opus 5.5 · effort high (창의 `/model` · `/effort` 로도 확인) | 창에서 직접 맞추게 안내하고 나머지 세션도 같은 방법으로 맞춘다 |
  | HEAD 가 `origin/develop` 과 같다 | 배정 1단계에서 `git fetch` 후 다시 분기하게 한다 |
  | 세 스킬이 보인다 | 배정을 멈추고 사용자에게 보고한다 |
  | `gh` 로 이슈 조회·PR 생성이 된다 | 배정을 멈추고 클라우드 환경의 GitHub 연결을 확인하게 한다 |

- 나머지는 이름만 바꿔 하나씩 연다. 세션 ID 는 창이나 claude.ai/code 목록의 링크를 사용자에게서 한 번에 받아 장부에 적는다.
- 창이 열리지 않거나 오류가 나면 위 명령 전문을 사용자에게 건넨다. 실패한 슬롯은 실제 오류와 함께 `BLOCKED` 로 둔다.
- **기존 세션 쓰기**: 받은 ID·링크를 장부에 적고 §4 로 바로 배정한다. 기존 세션은 만들 때의 모델을 유지할 수 있으니 창에서 모델을 확인하게 한다.

## 4. 지시 보내기

[배정 메시지](operations.md#배정-메시지)를 장부 폴더의 파일(`messages/<배정 키>.txt`, UTF-8)로 쓰고 감독의 Bash 도구에서 보낸다.

```bash
claude -p --cloud <세션 ID> < <메시지 파일>
```

- 종료 코드와 출력을 확인한다. 성공은 **전달**을 뜻할 뿐 착수·완료가 아니다. 착수는 원격 브랜치나 PR 로 확인한다.
- 실패하면 같은 메시지를 바로 다시 보내지 않는다. 이미 전달됐을 수 있으니 사용자에게 세션 화면 확인을 요청한다.

## 5. 예약 걸기

`CronList` 로 같은 예약이 없는지 보고 `CronCreate` 로 건다.

| 예약 | cron | prompt |
|------|------|--------|
| PR 점검 | `* * * * *` | `/cloud-orchestrator tick pr` |
| 배정 | `*/5 * * * *` | `/cloud-orchestrator tick assign` |

- 예약은 감독 세션이 켜져 있고 **유휴일 때만** 돈다. 세션이 끝나면 사라지고 30일 뒤 만료된다. 감독은 회차 안에서 빌드·테스트를 돌리거나 오래 기다리지 않는다.
- 실제 다음 실행 시각은 도구 결과를 그대로 보고한다. `pause`·`stop` 은 `CronDelete` 로 지운다.

## 장부

경로: `../commerce-foundry-wt/.tmp/cloud-orchestrator/`. `ledger.json` 은 현재 상태이며 쓰기 전에 다시 읽는다.

```json
{
  "repo": "8llow8llowMe/commerce-foundry",
  "base": "develop",
  "autoMerge": { "enabled": false, "approvedAt": null, "scope": "develop 대상 · CI 통과 · 장부에 등록된 PR" },
  "assign": { "enabled": true, "priority": ["#12", "#34"] },
  "crons": { "pr": "<job id>", "assign": "<job id>" },
  "slots": {
    "S1": {
      "session": "<session_… 또는 링크>", "name": "CF S1", "status": "RUNNING",
      "issue": 12, "key": "S1-12-1", "branch": "fix/be/12-...", "baseSha": "<develop SHA>",
      "pr": 345, "head": "<SHA>", "notified": ["345:<SHA>:CI_FAILED"], "updatedAt": "2026-12-15T10:05"
    }
  },
  "waitingUser": ["#695 결정"]
}
```

슬롯 상태: `IDLE` · `WAITING`(보냄, 착수 미확인) · `RUNNING`(브랜치 확인) · `PR_OPEN` · `BLOCKED`(사유 필수) · `DONE`(머지 확인).

`log.md` 에는 변화가 있던 회차만 한 줄씩 적는다: `2026-12-15 10:05 · S1 · #345 머지 a1b2c3d · #12 닫음`.
