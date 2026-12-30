---
name: cloud-supervisor
description: Commerce Foundry Cloud 감독의 현황 조회, 환경 선택 및 검증, 시작·인수·재개·중지에 사용한다. 자연어 또는 start reuse/start new로 운영 방식을 지정하며, 신규 세션에는 슬롯과 생성일을 붙인다.
---

# Commerce Foundry Cloud 감독

## 한눈에 보기

| 항목 | 내용 |
|---|---|
| **작업자** | OpenAI 데이터센터의 관리 VM에서 실행하는 **Codex Cloud 세션**(`codex --cloud`). 슬롯 S1~S10에 실제 Cloud 세션을 연결하고 세션 하나가 큰 이슈 하나를 맡는다. |
| **감독** | 시작이나 인수를 요청받은 현재 Codex 채팅. 새 채팅도 기존 감독 상태와 inbox를 확인하고 역할을 인수할 수 있다. |
| **작업자 모델** | GPT-6.2 Sol · 추론 `high`가 기본 요청값이다. 사용자가 다른 값을 지정하면 현재 계정에서 지원되는 값과 실제 적용값을 확인한다. |
| **작업자 권한** | 신규 세션의 첫 입력에서 읽기·쓰기·수정·삭제와 fetch를 허용하고 확인한다. 기본 셸이 읽기 전용이면 Cloud의 공식 승인·자동 심사 실행을 시도한다. 배정에서는 같은 세션의 성공 기록을 재사용하고 바로 착수한다. [권한 확인과 배정 메시지](references/operations.md#첫-메시지와-파일-권한-확인) |
| **작업자 순서** | `$orchestrator`(하위 에이전트 사용) → 검증 → `$pr`로 `develop` PR 생성 |
| **감독이 하는 일** | 묻기 → 세션 고르기·열기 → 배정 → PR 점검·머지 → 이슈·브랜치 정리 |
| **진행 확인** | GitHub의 브랜치·PR·체크·이슈 댓글과 세션의 마지막 응답 |

| 하려는 일 | 명령 |
|---|---|
| 열려 있는 세션 찾기 (Windows) | `python -B -X utf8 scripts/codex_cloud_console.py list` |
| 기존 세션에 지시 보내기 (Bash/CMD 리디렉션) | `codex exec resume --cloud --json SESSION_UUID - < message.txt > stdout.jsonl` |
| 검증용 신규 세션 | `python -B -X utf8 scripts/codex_cloud_supervisor.py provision <검증-키> --slot S<N>` |
| 공식 Cloud 제목·모델·추론 조회 (Windows) | `python -B -X utf8 scripts/codex_cloud_console.py inspect SESSION_UUID` |
| 신규 Cloud 제목 적용 (Windows) | `python -B -X utf8 scripts/codex_cloud_console.py rename SESSION_UUID "<expected_title>"` |
| 세션 화면 보기 | `codex resume --cloud <세션 ID>` (사용자가 자기 터미널에서) |

감독의 관리·조회 명령은 백그라운드에서 실행하고 **사용자 화면에 터미널 창을 띄우지 않는다.** 세션 화면을 직접 볼 때는 사용자가 자기 터미널에서 연다. 실행 전에 설치된 CLI의 `--help`에서 옵션을 확인한다. 자세한 사용법과 확인 범위는 [시작과 인수](references/setup.md#세션-고르기)에 있다.

기존 Cloud 세션에 지시를 보낼 때는 `SESSION_UUID`에 장부에서 확인한 전체 UUID를 넣는다. 재개는 저장된 모델을 사용한다. Windows 감독은 실제 제목과 `/status`에 표시되는 모델·추론을 가상 콘솔 명령으로 확인한다. 저장한 stdout의 확인 절차는 [비대화형 재개 증거 확인](../../../docs/codex-team-cloud-runbook.md#비대화형-재개-증거-확인)을 따른다.

## 기본 호출과 선택

`$cloud-supervisor` 단독 호출이면 현재 로컬 Codex 채팅의 명령 실행 도구에서 `python -B -X utf8 scripts/codex_cloud_supervisor.py enter`를 한 번 실행한다. 호출의 `CODEX_THREAD_ID`로 감독 권한을 등록하거나 인수한다. 같은 세션이면 세대를 유지한다. 식별자가 없거나 진행 중인 외부 요청 때문에 인수가 보류되면 상태와 차단 사유를 알린다. 다른 열린 채팅을 추측해 등록하지 않는다.

감독 등록·인수와 신규 운영 시작은 분리한다. 호출 뒤에 붙인 자연어와 명령형 인자, 호출에 이어서 사용자가 준 답변을 동일하게 적용한다. `$cloud-supervisor start reuse 6`과 `$cloud-supervisor 기존 세션으로 6개 이어서 운영해`는 재사용으로 처리한다. `$cloud-supervisor start new 6`과 `$cloud-supervisor 승인 환경에서 새 세션 6개 만들어`는 신규 생성으로 처리한다. 선택과 세션 수가 명시되면 다시 묻지 말고 해당 절차를 진행한다. 두 방식이 함께 나오면 슬롯별 지시를 적용하고, 모순되거나 빠진 필수 설정만 확인한다. 단독 호출에선 상태를 요약한 뒤 정해지지 않은 운영 선택을 한국어로 묻는다. 실제 Cloud 작업·스케줄·PR 변경은 사용자 요청 범위에서 진행한다. `status`, `environments`, `whoami`, `history`, `environment inspect`, `plugins status`, `help`는 조회 전용이다.

진행 중인 작업과 일치하는 검증 슬롯이 있으면 기존 운영 재사용을 추천한다. 새로 확인한 환경이 승인 프로필과 다르면 현재 슬롯과 진행 중 작업을 명시하고 변경 의도를 확인한다. 사용자에게 이미 받은 설정은 다시 묻지 않는다. 작업자 수(1~10), 기존/신규 구성, 환경, 모델·추론, 우선 이슈와 소유 경로, 플러그인·자동 머지 정책, 유휴 작업자 교체 범위 중 이번 선택에 필요한 항목만 묻는다.

| 호출 | 동작 |
|---|---|
| `$cloud-supervisor` / `takeover` | 현재 세션의 감독 등록·인수와 운영 선택 안내. |
| `status` / `whoami` / `history` / `help` | 상태, 현재 권한·세대, 최근 인수 이력과 사용법을 조회한다. |
| `handoff` | 현재 세대의 새 배정·머지 요청을 보류한다. 기존 작업 관측은 이어간다. |
| `environments` / `environment select` | 실제 후보 조회. 선택과 승인을 받은 뒤 저장한다. 계정별 전체 후보는 필요하면 공식 UI를 사용한다. |
| `start reuse [개수]` | 기존 감독 상태와 inbox를 인수하고 같은 환경의 검증 슬롯 및 기존 배정을 복원한다. |
| `start new [개수]` | 승인 환경의 전체 검증 세션부터 한 개 생성한다. 검증과 실제 제목 확인 후 원하는 수만큼 유휴 슬롯을 순차 생성한다. |
| `start`와 세션명·이미지 | 실제 목록과 대조해 전체 UUID, origin, 기존 업무와 환경의 공식 확인 근거를 확보한다. |
| `replace-idle` | 현재 환경 또는 Republish한 구성의 검증 세대에 맞춰 확인된 유휴 슬롯을 한 개씩 전환한다. |
| `environment inspect` / `plugins status` | 승인된 환경과 저장된 검증 근거를 읽는다. |
| `environment verify` / `plugins verify` | 사용자 선택 후 `provision --full`로 전체 검증을 다시 실행한다. |
| `config` | 기존 운영 설정과 현재 지원이 확인된 선택지만 보여 주고 승인한 값만 수정한다. |
| `resume` / `stop` | 기존 프로필의 배정 게이트 및 실제 예약 작업을 확인하고 요청 범위에서 동일 운영을 재개하거나 중지한다. |

환경을 선택·설정할 때는 [환경 운영 절차](../../../docs/codex-cloud-supervisor-environment.md)를 따르고, Cloud 환경을 설정할 때는 [플러그인 온보딩](../../../docs/codex-cloud-environment-onboarding.md)을 사용한다. 시작·인수·재개의 자동 머지는 기존에 승인된 PR 범위와 CI 게이트를 적용한다. 필요하면 기존 [시작과 인수](references/setup.md)의 스케줄 및 소유권 확인을 수행한다.

## 백그라운드 운영

- **1분 GitHub PR 감시.** 새 PR 및 CI·머지 상태 변경을 확인한다. 담당 PR의 최신 HEAD에서 필요한 CI가 모두 통과하고 리뷰·브랜치 보호·최신 `develop` 조건이 충족되면 감독이 HEAD를 고정해 리베이스 머지한다. 머지 SHA가 `develop`에 반영되면 관련 이슈에서 확인된 항목을 체크하고 완료 기준을 모두 충족한 이슈만 닫는다.
- **5분 Cloud 작업 배정.** 장부, 감독 inbox, GitHub 보고를 대조해 확정된 유휴 Cloud 세션에 다음 큰 이슈를 한 건씩 배정한다. 같은 파일이나 계약을 바꾸는 작업은 소유자를 한 명으로 정한다.
- CI 실패·충돌·기준 브랜치 변경은 담당 슬롯에 후속 조치로 전달한다. Cloud 응답 대기와 새 이슈 배정은 GitHub 감시 주기에서 분리한다.

인수할 때는 [예약 작업과 로그 대조](references/setup.md#프로필과-예약-실행)에 따라 실제 등록된 1분·5분 경로, 선택적 후속 처리기, 최근 실행 근거를 확인한다.

## 지킬 것 (필수)

- 로컬 하위 에이전트나 로컬 `codex-team` 역할로 Cloud 슬롯을 대신하지 않는다. 하위 에이전트는 작업자 세션 **안에서** `$orchestrator`가 부른다.
- 같은 저장소의 Claude 감독(`/cloud-supervisor`, `.claude/skills/cloud-supervisor`) 및 다른 예약 실행을 조회해 PR 머지나 슬롯 소유가 겹치는지 확인한다. 역할 충돌이 확인된 경우 기존 실행의 소유권부터 정리한다.
- **작업자가 허용 여부를 묻지 않게 한다.** 배정 메시지의 `권한` 절을 빼거나 줄이지 않고 그대로 보낸다. 사용자에게 올리는 것은 그 절의 예외(DB SQL 적용 · 배포 · 실제 결제와 환불 · 비밀값 등)뿐이다.
- 배정받은 일은 항상 `$orchestrator`로 진행하고 `$pr`로 `develop` PR까지 올린다.
- 진행 중인 기존 세션에 새 이슈를 덮어 배정하지 않는다. 유휴가 확인된 세션만 쓴다.
- 신규 생성·유휴 교체의 제목은 `Commerce Foundry S<번호> - YYYYMMDD`로 고정한다. 날짜는 생성 요청 시점의 한국 표준시로 계산한다. 같은 UUID에 제목이 실제 저장됐는지 확인한 뒤 슬롯에 등록한다. 기존 세션 재사용 시에는 현재 제목을 유지한다. [신규 세션 제목 확인](references/setup.md#세션-생성과-연결)
- 환경 전체 검증은 최초 등록과 구성 변경 시 수행한다. 같은 구성의 신규 슬롯에서는 첫 입력에 파일 조작과 `git fetch origin`만 짧게 확인하고, 같은 작업 공간의 성공 결과를 첫 이슈 배정에서 재사용한다. 승인된 실행에서도 실패하면 구현과 push를 보류하고 배정 키와 오류를 보고한다.
- 이미 머지된 레거시 배정 때문에 슬롯이 남아 있으면 전용 PR과 브랜치의 증거를 대조해 `reconcile-merged-assignment`를 사용한다. [배정 정리 절차](../../../docs/codex-cloud-supervisor-environment.md#머지된-레거시-배정-정리)
- 운영 DDL·데이터 이관은 사용자 승인 없이 배정하거나 실행하지 않는다. PR의 DDL 항목은 머지 보고에 따로 적는다.
- 세션 ID·링크와 토큰은 공개 이슈·PR에 적지 않는다.
- 이슈 등록·분할이 승인된 경우에만 `$issue`를 쓴다. 독립 팀 등록·인수와 inbox는 [$codex-team](../codex-team/SKILL.md)을 따른다.
- 보고는 한국어로 하고, 설정한 동작과 실제 확인한 결과를 구분한다.

배정 메시지, PR 게이트와 이슈 정리는 [점검과 배정](references/operations.md)을 사용한다.
