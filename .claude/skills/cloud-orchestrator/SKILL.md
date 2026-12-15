---
name: cloud-orchestrator
description: "commerce-foundry 감독 세션이 Claude Code 클라우드 세션 S1~S10 을 작업자로 운영한다. 1분마다 열린 PR 을 점검해 승인 범위 안에서 rebase 머지하고, 실패·충돌은 담당 세션에 돌려보내며, 5분마다 빈 슬롯에 이슈를 배정하고, 머지 후 이슈·브랜치를 정리한다. /cloud-orchestrator start · status · pause · resume · stop 요청이 트리거다."
argument-hint: "start [reuse|new] [슬롯 수] [우선 이슈: #12,#34] [자동 머지: on|off] | status | pause [assign|merge] | resume | stop | tick pr | tick assign"
disable-model-invocation: true
---

# Cloud Orchestrator (Claude Code)

로컬 Claude Code 세션 하나가 **감독**이 되고, Claude Code 클라우드 세션(claude.ai/code) **S1~S10** 이 **작업자**가 된다.
작업자는 이슈 하나를 받아 전용 브랜치에서 구현하고 `develop` 대상 PR 을 올린다. 감독은 GitHub 를 정본으로 검증·머지·정리만 한다.
Codex 용 짝은 `.agents/skills/cloud-supervisor` 다. 같은 저장소에서 두 감독을 동시에 켜지 않는다.

## 작업자는 클라우드 세션뿐이다 (필수)

- 슬롯 S1~S10 은 **claude.ai/code 클라우드 세션**이다. 각 슬롯이 자기 클라우드 VM 에서 저장소를 받아 작업하고, 로컬 PC 의 워크트리·Gradle·메모리를 쓰지 않는다.
- **Agent 도구로 슬롯을 띄우거나 대신하지 않는다.** `isolation: "remote"` 를 줘도 로컬 워크트리(`.claude/worktrees/agent-*`)에서 실행될 수 있다(2026-12-15 사고, #1661). 로컬 하위 에이전트에 `SendMessage` 로 이슈를 배정하는 것도 같은 금지다.
- 장부의 슬롯 식별자는 클라우드 세션 ID(`cse_…`/`session_…`) 또는 claude.ai/code 링크만 쓴다. 로컬 에이전트 ID(`a` + 16자리 16진수)·로컬 워크트리 경로가 보이면 그 슬롯을 `BLOCKED` 로 두고 사용자에게 보고한다.
- 감독의 Bash·PowerShell 도구에서 `claude --cloud` 를 실행하지 않는다. 대화형 터미널이 필요해 실패한다. 세션을 여는 경로는 [시작과 연결 §2](references/setup.md#2-슬롯-s1s10-연결) 의 세 가지뿐이다.
- 클라우드 세션을 열 수 없으면 로컬로 대체하지 말고, 배정 메시지 전문을 사용자에게 건네 직접 열어 달라고 요청한다.

## 감독의 경계 (필수)

- 감독은 **코드를 직접 고치지 않는다.** 조회 · 머지 · 이슈 갱신 · 배정 메시지 · 장부 기록만 한다.
- 자동 머지는 사용자가 이번 `start` 또는 `resume` 에서 승인한 범위(저장소 · base `develop` · PR 범위)에서만 한다. 승인이 없으면 `merge` 는 꺼진 상태로 시작하고 머지 가능 목록만 보고한다.
- 보호 규칙을 우회하지 않는다(`--admin` 금지). 머지는 `gh pr merge <N> -R 8llow8llowMe/commerce-foundry --rebase --match-head-commit <확인한 HEAD>` 만 쓴다.
- 운영 DDL·데이터 이관·가격 백필 APPLY 는 사용자 승인 없이 배정하지도 실행하지도 않는다. PR 본문의 `DDL` 항목은 머지 보고에 따로 적는다.
- 다른 세션의 권한 거부를 대신 실행하지 않는다. 막힌 일은 사용자에게 올린다.
- 보고는 **한국어**로, 변화가 있을 때만 한다. 변화가 없으면 `변화 없음` 한 줄.

## 실행 모드

| 호출 | 동작 |
|------|------|
| `/cloud-orchestrator start [reuse\|new]` | [시작과 연결](references/setup.md) 순서로 Remote Control·슬롯·장부를 확인하고 **1분 PR 점검**·**5분 배정** 예약을 건다. 모드가 빠지면 기존 장부가 있으면 `reuse`, 없으면 한 번만 묻는다. |
| `/cloud-orchestrator status` | 조회만 한다. 예약 ID·다음 실행, 슬롯별 상태, 열린 PR·머지 대기 사유, 사용자 결정 대기 항목. |
| `/cloud-orchestrator pause [assign\|merge]` | 해당 예약만(생략하면 둘 다) 멈춘다. 진행 중인 배정·PR 은 장부에 그대로 둔다. |
| `/cloud-orchestrator resume` | 장부·열린 PR·작업자 보고를 다시 맞춘 뒤 같은 설정으로 예약을 다시 건다. 자동 머지 승인은 다시 확인한다. |
| `/cloud-orchestrator stop` | 예약을 모두 지우고(`CronDelete`) 최종 상태를 장부와 사용자에게 남긴다. 작업자 세션은 끄지 않는다. |
| `/cloud-orchestrator tick pr` · `tick assign` | 예약이 부르는 한 회차. 사람이 직접 불러도 같은 일을 한 번 한다. |

사용자가 준 값(슬롯 수·제목·우선 이슈·자동 머지 범위·제외 경로)이 기본값보다 앞선다. 사용자가 "맡긴 것까지만"·"새 배정 중지"를 말하면 `assign` 을 멈추고 PR 점검만 유지한다.

## 회차 요약

- **1분 `tick pr`** — 열린 PR 을 장부와 대조한다. 게이트를 모두 통과한 PR 을 **번호가 낮은 것부터 한 회차에 하나** 머지한다. 실패·충돌·뒤처짐은 정확한 HEAD 와 근거를 담아 담당 세션에 **한 번만** 알린다. 머지 직후 연결 이슈·원격 브랜치를 정리한다. → [1분 PR 점검](references/operations.md#1분-pr-점검)
- **5분 `tick assign`** — 슬롯별 마지막 배정과 GitHub 상태를 대조해 **실제로 빈 슬롯**에 우선 이슈부터 배정한다. 같은 파일·계약을 바꾸는 이슈는 동시에 두 슬롯에 주지 않는다. → [5분 배정](references/operations.md#5분-배정)
- 배정 메시지는 `/issue-start` → `/orchestrator` → 검증 → `/pr` 순서를 지시한다. 이슈를 새로 나누는 것이 승인됐을 때만 `/issue` 를 쓰게 한다. → [배정 메시지](references/operations.md#배정-메시지)

## 정본과 장부

- 상태 정본은 **GitHub**(이슈·PR·체크·머지 SHA)이다. 클라우드 → 로컬 메시지는 Remote Control 연결과 사용자 허용이 있어야만 오므로, 작업자 응답이 없다는 사실을 동의·완료로 읽지 않는다. Remote Control 이 꺼져 있으면 작업자 보고 대신 PR·이슈 댓글로 진행을 확인한다.
- 장부는 공유 워크트리 루트의 `.tmp/cloud-orchestrator/` 에 둔다(저장소에 커밋하지 않는다). 형식은 [장부](references/setup.md#장부).
- 장부와 메시지에는 세션 ID·링크·이슈·PR·SHA 만 남긴다. 토큰·자격증명·고객 정보·주문번호 원문은 쓰지 않는다.
