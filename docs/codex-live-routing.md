# 열린 독립 세션으로 전달하기

## 조사 근거와 선택

Claude Code 공식 [Agent teams](https://code.claude.com/docs/en/agent-teams)는 팀 리더·별도 teammate·공유 task list·mailbox를 설명한다. 팀/에이전트 이름으로 mailbox를 찾으며, 문서에 제시된 경로는 `~/.claude/teams/{team-name}/inboxes/{agent-name}.json`이다. 이 팀 구조를 임의의 과거 터미널에 자동 부착하는 기능과 동일하게 보지 않는다. 핵심은 MCP 유무보다 등록된 신원·영속 메시지·실행기에 연결된 수신 경로다.

검토한 공개 구현:

| 자료 | 확인한 구조 | 이번 선택 |
|---|---|---|
| [agent-intercom](https://github.com/iambashar/agent-intercom), [live-push](https://github.com/iambashar/agent-intercom/blob/main/docs/live-push.md) | MCP mailbox와 열린 Codex 공용 App Server의 loaded thread 조회, idle start/active steer | 가장 가까운 전달 구조. 공개 구현의 Unix 소켓 경로를 그대로 쓰지 않고 설치된 CLI proxy로 Windows에 연결 |
| [oh-my-codex](https://github.com/Yeachan-Heo/oh-my-codex) | 작업자 신원·mailbox·task lifecycle과 tmux 기반 팀 실행 | 팀 런타임을 새로 운영할 때 후보. README는 native Windows를 보조 경로로, WSL2를 더 적합한 경로로 설명 |
| [MCP Agent Mail Rust](https://github.com/Dicklesworthstone/mcp_agent_mail_rust) | 에이전트 등록·메시지·파일 예약을 제공하는 MCP 서버 | 통신 저장소 후보. mailbox 도입만으로 현재 TUI의 수신 실행이 보장되지는 않음. 기존 Python판은 유지보수 대상 Rust판으로 대체됐다고 명시 |
| [tap 논문](https://arxiv.org/abs/2606.14445) | 파일 원문 보존 + 별도 실시간 알림, 워크트리 격리 | 영속 원문과 실시간 전달을 분리하는 설계 근거. 이 환경의 동작 증명이나 Claude 내부 구현 명세는 아님 |

OpenAI [App Server 문서](https://learn.chatgpt.com/docs/app-server)는 `thread/loaded/list`, `thread/read`, `turn/start`, `turn/steer`와 상태·이벤트를 정의한다. 프로젝트는 이를 사용하되, **로컬 control socket에 붙는 proxy/WebSocket 연결 방식은 버전 호환을 별도 검증**한다. 외부 패키지 설치·자동 MCP 권한 확대·공용 데몬 재시작은 하지 않는다. 코드 복제가 아니라 공개 동작과 프로토콜을 대조하여 구현한다.

## 사용법

감독 세션이 등록된 뒤 실행한다. `peers`는 현재 공용 서버에서 로드된 사용자 thread만 보여준다. 저장된 전체 대화 목록이나 최근 사용 시각으로 작업자를 추정하지 않는다. loaded 상태는 사용자 화면 픽셀을 관찰한 증거가 아니므로 첫 회신과 실제 창 표시를 별도로 확인한다.

```powershell
python -B -X utf8 scripts/codex_team.py peers
python -B -X utf8 scripts/codex_team.py bind S1 --thread <정확한-UUID>
python -B -X utf8 scripts/codex_team.py bind S2 --thread <정확한-UUID>
python -B -X utf8 scripts/codex_team.py send S1 --from-role supervisor --live --message-file D:/handoff.txt
```

`bind`는 감독만 실행하며, 같은 Git 저장소의 로드된 thread를 명시적으로 연결한다. 이미 다른 역할에 등록됐거나 다른 작업자가 소유한 역할이면 오류를 낸다. 역할 소유자가 달라지는 인수에는 `--takeover`가 필요하다. 현재 역할과 inbox를 보존하므로 기존 작업을 새로 배정하지 않는다. 새 작업자 창에서 수동 등록하거나 전경 launcher로 재시작하는 대신 이 경로를 사용할 수 있다.

같은 표시 이름이 여러 번 보이거나 이름이 바뀌면 현재 창의 작업 경로와 전체 UUID를 확인해 `bind --thread`에 입력한다. 저장소 일치는 Git common-dir 기준이라 같은 저장소의 하위 경로와 연결된 워크트리를 포함한다. 배정별로 특정 워크트리가 요구되면 `peers`의 `cwd`를 배정 기록과 함께 대조한다.

`--live`는 선택한 역할에 저장한 메시지를 공용 서버에 직접 전달한다. 미로드 대상은 자동 resume하지 않는다. idle은 `turn/start`, 실행 중인 대상은 현재 turn ID를 확인한 `turn/steer`를 사용한다. turn 시작 시 model/cwd/sandbox/approval 설정을 덮어쓰지 않는다. 응답을 잃거나 상태가 경합하면 메시지를 자동 재전송하지 않고 inbox에 남긴다. `live_accepted`도 수신 확인이 아니며 수신자가 기존 `ack received → started → completed`를 남겨야 한다.

작업자의 일반 보고는 `send supervisor --from-role S1`으로 [별도 감독 inbox](codex-supervisor-inbox.md)에 보관한다. 작업을 막는 결정 요청만 `--live --event-key <안정된-이벤트-키>`를 명시한다. 감독 세션이 이미 일하고 있다면 긴급 입력은 현재 turn에 추가된다. 필요한 회신만 보내며 모든 메시지는 에이전트 입력으로 취급한다. 사용자 승인과 운영 권한은 별도로 확인한다.

## 연결 모드와 실패 경계

- `launch --no-daemon`은 단독 터미널 실행 모드다. 이 세션은 공용 서버 경로의 대상이 아닐 수 있다. 현재 열린 창 통신에는 공용 서버 모드를 우선한다.
- `peers`가 0개거나 proxy 연결/프로토콜이 실패하면 새 서버를 띄우지 않는다. 설치된 CLI·공용 서버 버전과 연결 상태를 확인한다.
- 로컬 Python의 AF_UNIX 지원에 의존하지 않고 설치된 Codex exe의 `app-server proxy`를 사용한다. proxy만 종료하며 공용 서버와 작업자 프로세스를 종료하지 않는다.
- SQLite 메시지 원문과 ack는 기존 팀 도구가 관리한다. MCP 서버·자동 시작 hook·다른 프로그램 설치는 이 변경 범위가 아니다.
- 전송 중 proxy 호출자가 강제 종료되어 `dispatching`이 남으면 해당 역할 인수·재실행은 보류된다. 복구는 관리자가 (1) 원 호출자/proxy 종료 확인, (2) 외부 팀 SQLite 백업, (3) 수신 inbox·ack·서버 turn 접수 결과 대조, (4) 해당 메시지의 transport만 `dispatching`에서 `unknown`으로 변경, (5) 기존 메시지를 inbox로 처리하는 순서로 한다. 원문·소유자·ack를 지우거나 메시지를 자동 재전송하지 않는다. 이는 프로젝트 소유 팀 DB의 수동 복구이며 Codex 내부 DB를 수정하지 않는다. 현재 전용 복구 CLI는 제공하지 않는다.
- 현재 창이 정확히 어느 thread인지 모호하면 자동 선택하지 않는다. 표시 이름·프로젝트·사용자의 명시적 선택을 대조한다.
- 바인딩·idle 전달은 메타데이터만 읽는다. 실행 중 turn은 `thread/turns/list`에서 최신 1개를 `itemsView: notLoaded`로 조회하여 전체 대화를 읽지 않는다. 이 API를 지원하지 않는 구버전 서버에서는 실패 처리하고 inbox로 확인한다. 응답 전체는 4MiB 제한이며 제한 없는 대화 조회나 재시작으로 우회하지 않는다.

`python -B -X utf8 -m unittest discover -s scripts -p 'test_codex_live.py'`는 임시 Git 저장소·팀 DB와 합성 App Server 응답으로 같은 이름의 두 UUID, 이름 변경, 다른 저장소와 최근 활성 후보를 검증한다. 선택한 UUID가 미로드 상태이거나 다른 저장소로 바뀌었을 때 요청은 inbox에 남는다. 같은 발신 역할·수신 슬롯·이벤트 키로 CLI를 재호출해도 새 메시지나 턴은 생기지 않는다. 이 회귀는 App Server가 요청 UUID에 대응하는 메타데이터를 반환하는 경우를 재현한다. `thread/read` 응답의 `id`가 요청 UUID와 일치한다는 보장은 App Server에 의존한다.

## Herdr와 Codex Cloud 호환성

### 명령과 식별자 범위

| 경로 | 입력과 관측 범위 | 확인한 근거 |
|---|---|---|
| Herdr App과 Core | App은 창·탭·pane을 표시한다. Core의 `hc ls`, `hc get`, `hc read`는 Core가 관리하는 터미널을 관측하고, `hc send`는 해당 터미널에 입력을 전달한다. | [Herdr App](https://github.com/herdrdev/herdr-app/), [Herdr Core](https://github.com/herdrdev/herdr-core) |
| Herdr TUI | `herdr pane list`, `pane get`, `pane read`는 해당 서버의 pane을 지정한다. `pane send-text`·`pane send-keys`는 저수준 터미널 입력이다. `herdr agent list`, `agent get`, `agent read`, `agent prompt`는 동일 서버의 live agent 이름 또는 해당 agent를 실행하는 pane ID를 사용한다. | [Herdr TUI CLI](https://herdr.dev/tui/docs/cli-reference/), [Codex 통합과 상태 감지](https://herdr.dev/tui/docs/agents/) |
| Codex 로컬 App Server | 프로젝트 `peers`와 `bind`는 같은 저장소의 로드된 thread UUID를 고정한다. 해당 thread가 idle이면 `turn/start`, 실행 중이면 현재 turn ID로 `turn/steer`를 요청한다. | [이 문서의 전달 절차](#사용법), [App Server](https://learn.chatgpt.com/docs/app-server) |
| Codex `queue`와 SDK | 설치본 `queue --help`는 세션 UUID 또는 정확한 이름을 받으며 `--resume`은 로컬 데몬 또는 선택한 서버에서 재개를 시도한다고 설명한다. SDK는 thread ID로 thread를 이어 실행하는 예를 제공한다. 큐 등록 뒤 재개가 실패해도 CLI가 성공을 반환할 수 있어, 도착 여부는 대상의 회신과 `ack`로 대조한다. | `codex queue --help`, [Codex SDK](https://learn.chatgpt.com/docs/codex-sdk) |
| Codex Cloud Task | `codex cloud` 설치본 도움말에는 Task 제출·목록·상태·diff·로컬 적용이 있다. 정식 CLI 대화형 Cloud 경로의 작업과 후속 지시는 별도로 확인했다. Cloud Task ID를 Core 터미널 ID, Herdr pane ID, 로컬 thread UUID로 바꿔 직접 전달한 사례는 확인되지 않았다. | [Cloud PoC 후속 검증](codex-cloud-poc.md#정식-cli-01740-후속-검증), `codex cloud --help` |

Herdr TUI의 `agent prompt`는 대상 터미널에 입력한다. `--wait`는 관측된 agent 상태를 대기하며, 이미 실행 중이면 그 작업의 상태 변화로도 반환될 수 있다. 시간 초과 또는 `agent_prompt_stalled`가 발생하면 pane 출력과 대상 회신을 확인한 뒤 재시도를 판단한다. 고유 요청 표식이 대상의 회신에 나타났을 때 해당 입력의 수신을 기록한다.

### 설치 확인과 승인 pane 시험

2026-12-04 Windows PATH에서 `herdr-app`, `herdr-core`, `hc`를 찾았다. App 파일의 제품 버전 표기는 `0.1.18`이고 `hc --help`가 응답했다. 같은 Windows PATH에서 TUI 명령 `herdr`를 찾지 못했다. WSL 기본 Ubuntu에서는 Herdr TUI 명령을 찾지 못했으며, 확인된 Codex 경로는 Windows npm 설치 경로였다. 설치 파일·CLI 도움말 확인 범위에서 승인 pane 접수, 전경 표시, 모델 설정 적용은 미검증이다.

1. 승인된 시험 pane에서 Windows 또는 WSL과 실행 바이너리, App/Core 또는 TUI 경로, 대상 식별자를 기록한다. 실제 Cloud 전환은 [Cloud PoC](codex-cloud-poc.md)의 승인 환경에서 따로 확인한다.
2. TUI에서 고유 표식의 합성 요청 한 건을 보내고 `agent read` 또는 `pane read`에서 같은 표식의 답변을 확인한다. 화면 표시와 사용자가 선택한 실제 모델 값은 같은 pane의 표시 또는 Codex 상태에서 별도로 대조한다.
3. App/Core 시험은 `hc`에 표시된 정확한 터미널을 사용해 입력·회신을 대조한다. 해당 터미널의 화면과 모델 표시 및 Cloud 실행 표면을 각각 기록한다. 대상이나 모델을 확인할 수 없으면 보류 상태와 남은 증거를 이슈에 기록한다.

현재 운영은 [프로젝트 팀 inbox](codex-supervisor-inbox.md)에 등록된 GitHub 보고와 PR·CI 관측을 사용한다. 승인 pane 시험을 완료할 때까지 Herdr 경로를 기존 Cloud 전달이나 팀 `ack`의 대체로 연결하지 않는다.


### 기존 pane에서 슬롯 상태 읽기

등록된 감독은 기존 pane에서 다음 명령을 한 번 실행해 로컬 팀 DB의 슬롯 상태를 확인할 수 있다.

```powershell
python -B -X utf8 scripts/codex_team.py view --slot-status --thread <등록된-감독-세션-UUID>
```

Local 행은 등록 역할, 전경 heartbeat 상태와 시각, 미완료 배정의 키와 진행 상태를 표시한다. heartbeat가 없으면 전경 표시는 확인 불가다. Cloud 행은 마지막 보관 요약의 GitHub 관측 시각, 역할·이슈, 배정 키, 링크된 PR 번호와 상태, 허용한 GitHub 보고 단계와 최초 확인 시각을 표시한다. 소스 조회에 실패한 요약은 조회 실패 상태를 함께 표시한다. 요약 관측 시각이 5분 이상 지났으면 오래된 보고로 표시하며, 요약이나 연결 PR을 찾을 수 없으면 확인 불가로 표시한다.

감독 장부에 기록이 있으면 슬롯별 최신 시도의 배정·이슈·Cloud Task ID 또는 Cloud 세션 UUID·마지막 관측 상태와 시각도 표시한다. 활성 시도의 관측이 5분 이상 지났으면 오래된 관측으로 표시한다. 장부 상태는 감독이 마지막으로 기록한 사실이다. Cloud 내부 진행 상태는 해당 세션에서 확인한다.

이 출력은 Local thread UUID와 토큰을 노출하지 않는다. DB는 읽기 전용으로 열며 메시지의 읽음·ack 상태를 유지한다. 관측 시각은 UTC로 표시한다. 화면을 갱신하려면 명령을 다시 실행한다. Herdr pane에서는 이 명령으로 관측할 수 있다.
