# 시작과 연결

## 1. 감독 세션 전제

1. 감독은 **로컬** Claude Code 세션이다. 1분·5분 예약(`CronCreate`)은 그 세션 안에서만 살아 있고, 세션이 끝나면 사라진다. 반복 예약은 30일 뒤 자동 만료된다.
2. 클라우드 세션과 주고받으려면 감독 세션에서 **Remote Control** 이 켜져 있어야 한다(`claude --remote-control <이름>` 으로 시작하거나 세션 안에서 `/remote-control`). 꺼져 있으면 `ListAgents` 에 클라우드 세션이 보이지 않는다. 사용자에게 켜 달라고 요청하고, 켜지기 전까지는 GitHub 조회·머지만 한다. 이때 기존 슬롯에 보낼 배정·실패 알림은 메시지 전문을 사용자에게 건네 해당 claude.ai/code 세션에 붙여 달라고 요청한다.
3. `gh auth status` 로 `8llow8llowMe/commerce-foundry` 쓰기 권한을 확인한다. 머지 권한이 없으면 자동 머지는 끈다.
4. 같은 저장소에 Codex `cloud-supervisor` 예약(Windows 작업 `CommerceFoundryCloudPrMergeFast` · `CommerceFoundryCloudPrWatch`)이나 다른 감독 세션의 머지 루프가 돌고 있는지 확인한다. 돌고 있으면 사용자에게 어느 쪽을 쓸지 묻고, 두 감독이 같은 PR 을 동시에 머지하지 않게 한다.

## 2. 슬롯 S1~S10 연결

| 모드 | 동작 |
|------|------|
| `reuse` | `ListAgents` 의 클라우드 세션 중 제목이 슬롯 패턴(기본 `CF S{n}`)인 것을 찾아 장부의 슬롯과 연결한다. 이미 배정이 있는 슬롯은 그 상태를 보존한다. 부족한 슬롯은 비워 두고 새로 만들지 물어본다. |
| `new` | 슬롯마다 새 클라우드 세션을 만든다. 먼저 **S1 하나**만 만들어 저장소·`origin/develop` SHA·`.claude/skills` 로드를 확인한 뒤 나머지를 만든다. |

새 세션은 첫 배정 메시지와 함께 연다. 경로는 아래 세 가지뿐이다.

| 경로 | 누가 | 비고 |
|------|------|------|
| ① 대화형 터미널에서 `claude --cloud "<배정 메시지>"` | 사용자 | 감독은 배정 메시지 전문을 만들어 건넨다. 감독의 Bash·PowerShell 도구(비대화형)에서 실행하면 실패한다 |
| ② claude.ai/code 에서 새 세션 → 이 저장소 선택 → 배정 메시지 붙여넣기 | 사용자 | 세션 제목을 슬롯 패턴(`CF S{n}`)으로 맞추게 안내한다 |
| ③ `/schedule` 의 **한 번 실행** 클라우드 작업(RemoteTrigger) | 감독 | 처음 한 번은 사용자 승인을 받는다. 결과 세션은 `RemoteTrigger list_runs` 의 claude.ai 링크로 장부에 적는다 |

- **Agent 도구는 경로가 아니다.** `isolation: "remote"` 를 줘도 로컬 워크트리에서 돌 수 있으므로 슬롯 생성·재개에 쓰지 않는다. 기존 로컬 하위 에이전트에 `SendMessage` 로 이슈를 주는 것도 하지 않는다(#1661).
- 연 세션의 세션 ID(`cse_…`/`session_…`)·claude.ai/code 링크를 장부에 적는다. 로컬 에이전트 ID 는 슬롯 식별자가 될 수 없다.
- 클라우드 환경에는 이 저장소가 연결돼 있어야 한다. 비밀값은 클라우드 환경 설정에 사용자가 직접 넣고, 감독은 키 **이름**만 다룬다.
- 슬롯은 한 번에 이슈 하나만 소유한다.
- 세션 수·동시 실행 한도는 계정 요금제에 따른다. 생성이 실패하면 실제 오류를 장부에 적고 그 슬롯은 `BLOCKED` 로 둔다.

## 3. 예약 걸기

`CronCreate` 로 두 개를 건다. 같은 주기의 예약이 이미 있으면(`CronList`) 새로 만들지 않고 재사용한다.

| 예약 | cron | prompt |
|------|------|--------|
| PR 점검 | `* * * * *` | `/cloud-orchestrator tick pr` |
| 배정 | `*/5 * * * *` | `/cloud-orchestrator tick assign` |

- 예약은 감독 세션이 **유휴일 때만** 실행된다. 한 회차가 길어지면 다음 회차는 밀린다. 회차 안에서 오래 기다리지 않는다(빌드·테스트는 감독이 돌리지 않는다).
- 실제 다음 실행 시각은 `CronCreate`·`CronList` 결과를 그대로 보고한다.
- 클라우드 예약 작업(`/schedule`, RemoteTrigger)은 1분 주기를 대신하지 못한다. 감독 세션을 오래 비울 때의 보조 점검으로만 제안하고, 만들기 전에 사용자 승인을 받는다.
- `pause`/`stop` 은 `CronDelete` 로 지운다. 지운 ID 를 장부에 적는다.

## 장부

경로: 공유 워크트리 루트(`../commerce-foundry-wt` 처럼 저장소 밖) 의 `.tmp/cloud-orchestrator/`. 저장소 안이면 커밋되지 않게 `.tmp/` 아래에만 둔다.

`ledger.json` — 감독이 읽고 쓰는 현재 상태. 쓰기 전에 다시 읽고, 전체를 새로 써서 덮는다.

```json
{
  "repo": "8llow8llowMe/commerce-foundry",
  "base": "develop",
  "autoMerge": { "enabled": false, "approvedAt": "2026-12-15", "scope": "develop 대상 · CI 통과 · 장부에 등록된 PR" },
  "assign": { "enabled": true, "priority": ["#12", "#34"], "labels": ["bug"] },
  "crons": { "pr": "<job id>", "assign": "<job id>" },
  "slots": {
    "S1": {
      "session": "<클라우드 세션 ID>", "title": "CF S1", "status": "RUNNING",
      "issue": 12, "key": "S1-12-1", "branch": "fix/be/12-...", "baseSha": "<develop SHA>",
      "pr": 345, "head": "<SHA>", "notified": ["345:<SHA>:CI_FAILED"], "updatedAt": "2026-12-15T10:05"
    }
  },
  "waitingUser": ["#695 D1~D10 결정"]
}
```

슬롯 상태: `IDLE` · `WAITING`(메시지 보냄, 착수 미확인) · `RUNNING` · `PR_OPEN` · `BLOCKED`(사유 필수) · `DONE`(머지 확인 후 다음 배정 전).

`log.md` — 변화가 있었던 회차만 한 줄씩 덧붙인다: `2026-12-15 10:05 · S1 · #345 머지 a1b2c3d · #12 닫음`.
