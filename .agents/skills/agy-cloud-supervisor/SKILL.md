---
name: agy-cloud-supervisor
description: "Antigravity 전용 Cloud·원격 감독 스킬이다. 현재 Antigravity 세션이 감독이 되어 원격 에이전트(`agy --remote-agent`) 또는 사용자가 선택한 격리 `/swarm` 워커 슬롯(S1~S10)에 큰 이슈를 배정하고, `schedule` 예약으로 1분 PR 점검·리베이스 머지와 5분 배정을 운영한다. Antigravity에서 cloud-supervisor, 원격 감독 시작·인수·상태 확인·일시정지·중지를 요청할 때 사용한다. (Codex의 `$cloud-supervisor`·Claude의 `/cloud-supervisor`와 구분한다.)"
---

# Cloud Supervisor (Antigravity)

> Antigravity 전용 감독 스킬이다. 같은 `.agents/skills/`의 `cloud-supervisor`는 Codex(`codex --cloud`) 전용, `.claude/skills/cloud-supervisor`는 Claude Code(`claude --cloud`) 전용이다. Antigravity 세션에서는 이 스킬(`agy-cloud-supervisor`)을 사용한다.

## 한눈에 보기

| 항목 | 내용 |
|------|------|
| **작업자** | **Antigravity 원격 에이전트(`agy --remote-agent`)** 세션 `AGY S1`~`AGY S10` (원격 프로젝트 미설정 시 사용자 선택에 따라 격리 `/swarm` 워커 `workspace: "branch"`/`"share"`로 대체 가능). 슬롯 하나가 이슈 하나를 맡는다. |
| **감독** | 시작이나 인수를 요청받은 현재 Antigravity 세션. |
| **작업자 모델** | 기본 `gemini-4-neon-high` (T3·복잡한 리팩토링·결제/주문/재고 `gemini-4-neon-xhigh`, 아키텍처 설계 `gemini-4-carbon-high`, 일반 DTO·CRUD `gemini-4-hydrogen-medium`~`high`, 단순 문서·git `gemini-4-hydrogen-low`~`medium`). 사용자가 다른 값을 지정하면 그 값을 쓴다. |
| **작업자 권한** | 읽기·쓰기·수정·삭제·명령 실행·브랜치 push·PR 생성을 모두 허용한다. 사용자에게 묻지 않고 진행한다([권한 절](references/operations.md#배정-메시지)). 배정 스크립트가 `--dangerously-skip-permissions`를 함께 준다. |
| **작업자 순서** | `issue-start` → `orchestrator`(`.agents/agents/` 하위 에이전트 사용) → 검증 → `pr`로 `develop` PR 생성 |
| **감독이 하는 일** | 묻기(`ask_question`) → 슬롯 준비·배정 → 1분 PR 점검·머지 → 5분 배정 → 이슈·브랜치 정리 |
| **예약 도구** | Antigravity 내장 `schedule` (`* * * * *` PR 점검, `*/5 * * * *` 배정) · 중지는 `manage_task` |
| **진행 확인** | GitHub의 브랜치·PR·체크·이슈 댓글과 `agy conversations list` / 장부 |

| 하려는 일 | 명령 / 도구 |
|-----------|-------------|
| 사용 가능 모델 확인 | `agy models` |
| 원격 에이전트 새 슬롯 자동 배정 (창 없음) | `python -X utf8 .agents/skills/agy-cloud-supervisor/scripts/dispatch-remote-slot.py --project "<원격 프로젝트>" --model gemini-4-neon-high --message-file <메시지 파일>` |
| 사용자가 원격 세션 직접 열어 확인 | Antigravity App/Web Remote 목록 또는 `agy --remote-agent --project <projectId> -r <conversationId>` |
| 예약 등록 / 확인·중지 | `schedule(CronExpression=..., Prompt=...)` / `manage_task(Action="list"\|"kill", ...)` |

모두 백그라운드(`CREATE_NO_WINDOW`)에서 실행하고 **사용자 화면에 터미널 창을 띄우지 않는다.**
(`agy --remote-agent`는 `--print`(`-p`)를 지원하지 않으므로, [dispatch-remote-slot.py](scripts/dispatch-remote-slot.py)가 `-i` + `--log-file`로 구글 클라우드 `ACE uVM` 기동과 `conversationId` 발급을 확인한 뒤 로컬 CLI를 정리한다.)
자세한 절차는 [시작 순서](references/setup.md)에 있다.

## 호출하면 먼저 묻는다 (필수)

인자가 없거나 `start`에 빠진 값이 있으면, 상태만 보고하고 끝내지 말고 **`ask_question` 한 번으로 빠진 항목만** 묶어 묻는다.
묻기 전에 열린 PR·열린 이슈·기존 장부를 조회해 선택지에 실제 값을 넣는다.

| 질문 | 선택지 예시 |
|------|-------------|
| 작업 슬롯을 몇 개 쓸까요? | 1개(처음이면 추천) · 3개 · 5개 · 10개 |
| 어떤 방식으로 작업자를 열까요? | 원격 에이전트 새로 열기(`agy --remote-agent`) · 기존 대화 이어쓰기(대화 ID 입력) · 로컬 격리 `/swarm` 병렬 |
| 어떤 이슈를 맡길까요? | [이슈 고르기](references/operations.md#이슈-고르기)로 추린 후보 묶음 2~3개 (번호 직접 지정 가능) |
| CI를 통과한 PR을 자동으로 머지할까요? | 자동 머지 · 보고만 |

- 장부가 이미 있으면 먼저 "이어서 할까요, 새로 시작할까요?"를 함께 묻는다.
- 답을 받으면 슬롯별 배정표(슬롯 · 이슈 · 모델 · 소유 경로)를 짧게 보여 주고 [시작 순서](references/setup.md)로 들어간다. 이미 답한 항목은 다시 묻지 않는다.
- 관측·상태 확인만 요청하면 조회로 제한하고 세션 생성·배정·머지를 실행하지 않는다.

## 실행 모드

| 호출 | 동작 |
|------|------|
| `agy-cloud-supervisor` · `start ...` | 위 질문 → [시작 순서](references/setup.md) → `schedule` 예약 두 개 등록 |
| `status` | 조회만 한다. 슬롯별 상태, 열린 PR과 머지 대기 사유, 활성 `schedule` 작업, 사용자 결정 대기 |
| `pause [assign\|merge]` | 해당 예약만(생략하면 둘 다) `manage_task(Action="kill")`로 멈춘다. 배정과 PR은 유지한다 |
| `resume` | 장부와 GitHub를 다시 맞추고 예약을 다시 건다. 자동 머지 승인 범위를 재확인한다 |
| `stop` | 예약을 지우고 최종 상태를 보고한다. 원격 세션은 끄지 않는다 |
| `tick pr` · `tick assign` | 예약이 부르는 한 회차: [1분 PR 점검](references/operations.md#1분-pr-점검) · [5분 배정](references/operations.md#5분-배정) |

"맡긴 것까지만"·"새 배정 중지"는 `pause assign`과 같다.

## 지킬 것 (필수)

**작업자**
- 원격 에이전트 모드에서는 로컬 `invoke_subagent`나 로컬 `/swarm`으로 원격 슬롯을 몰래 대체하지 않는다. 원격 프로젝트 미연결·GitHub OAuth 미연동·인증 실패가 발생하면 실제 오류와 조치 방법을 사용자에게 보고하고 선택을 받는다.
- 대상 원격 프로젝트(`--project`)에 `8llow8llowMe/commerce-foundry` 저장소가 연결되어 있어야 한다.
- **작업자가 허용 여부를 묻지 않게 한다.** 배정 메시지의 `권한` 절을 빼거나 줄이지 않고 그대로 보낸다. 사용자에게 올리는 것은 그 절의 예외(DB SQL 적용 · 배포 · 실제 결제와 환불 · 비밀값 등)뿐이다.
- 배정받은 일은 항상 `orchestrator` 스킬로 진행하고 `pr` 스킬로 `develop` PR까지 올린다.
- 작업자 세션 안에서는 `orchestrator`의 작업 등급 표(`.agents/antigravity-models.json`)대로 `.agents/agents/` 하위 에이전트를 쓴다.
- `/swarm` 모드는 사용자가 명시적으로 선택한 경우에만 사용한다.

**감독**
- **사용자 화면에 터미널 창을 띄우지 않는다.**
- 코드를 직접 고치지 않는다. 조회·배정·머지·이슈 정리·장부 기록만 한다.
- 자동 머지는 사용자가 이번 시작에서 승인한 범위에서만 한다. 명령은 `gh pr merge <N> -R 8llow8llowMe/commerce-foundry --rebase --match-head-commit <확인한 HEAD>`만 쓰고 `--admin`은 쓰지 않는다.
- 운영 DDL·데이터 이관·가격 백필은 사용자 승인 없이 배정하거나 실행하지 않는다. PR의 `DDL` 항목은 머지 보고에 따로 적는다.
- 같은 저장소에서 Claude 감독(`/cloud-supervisor`)이나 Codex 감독(`$cloud-supervisor`, Windows 예약 작업 `CommerceFoundryCloudPrMergeFast`·`CommerceFoundryCloudPrWatch`)과 동시에 켜지 않는다. 중복 실행이 확인되면 소유권부터 정리한다.
- 보고는 한국어로, 변화가 있을 때만 한다. 없으면 `변화 없음` 한 줄.

**장부** — 저장소 밖 공유 워크트리 루트의 `../commerce-foundry-wt/.tmp/agy-cloud-supervisor/`에 둔다([형식](references/setup.md#장부)). 대화 ID·이슈·PR·SHA만 적고, 대화 ID·링크·토큰·고객 정보·주문번호 원문은 공개 이슈·PR에 옮기지 않는다.
