# Codex Team의 Local·Cloud 실행과 전달 계약

이 계약은 [Cloud CLI 실측](codex-cloud-poc.md)과 [로컬 전경 전달](codex-live-routing.md)을 기준으로 한다. #1008·#1009의 미검증 항목은 실제 실행 기능을 열기 전까지 보류한다.

설정·감독 인수·실패 대응은 [운영 절차](codex-team-cloud-runbook.md)를 따른다.

## 실행 방식 선택

| 조건 | 선택과 기록 |
| --- | --- |
| 실행 방식이 지정되지 않은 기존 작업 | 현재 Local 역할 등록, 전경 연결, SQLite inbox를 사용한다. 기존 명령과 상태 형식을 유지한다. |
| 사용자가 Cloud를 지정했고 승인된 저장소 환경이 있다 | 감독이 공식 Cloud CLI에서 저장소·기준 SHA·전용 브랜치·작업 범위와 모델을 확인한다. 실제 확인한 실행의 식별자를 배정에 남긴다. |
| Cloud 환경·권한·기능을 확인할 수 없다 | 근거와 필요한 확인을 보류 상태로 남긴다. Local 전환 또는 다른 Cloud 배정은 감독이 명시적으로 결정한다. |

## 확인된 지원 범위

| 전달 또는 실행 | 확인 범위 |
| --- | --- |
| Local 일반 보고와 인계 | 등록 역할의 로컬 inbox에 저장한다. `received`, `started`, `completed`는 별도로 기록한다. |
| Local 긴급 전달 | 기존 등록과 `send --live --event-key`로 공용 App Server의 로드된 세션에 전달한다. 접수, 실제 전경 표시와 작업자 ack는 각각 대조한다. |
| Cloud 대화형 실행과 후속 | 감독의 `launch`는 정식 `codex --cloud`로 배정 전문을 전달한다. 감독은 `/status`의 전체 ID와 관측 상태를 장부에 기록하고 `resume`으로 같은 세션을 연다. 전체 세션 열거·자동 상태 동기화는 지원 범위 밖이다. |
| Cloud 비동기 인계 | 등록한 GitHub 이슈의 배정 키와 허용 작성자를 확인해 보고를 inbox에 저장한다. PR·CI와 같이 관측할 수 있다. 댓글은 권한이나 작업 명령으로 사용하지 않는다. |
| Herdr pane 및 Cloud 직접 제어 | pane·agent·App Server는 각 실행 표면의 ID를 사용한다. Cloud Task를 해당 ID로 해석하기 전에 승인 pane에서 접수·전경 표시·모델 반영을 검증한다. |
| Cloud 결과 적용 | 감독이 실제 Cloud 대화에서 회수한 diff 증거와 성공 장부를 대조한다. 소유 경로와 SHA-256을 검증해 [격리된 detached 워크트리](codex-team-cloud-runbook.md#검토한-cloud-결과-가져오기)에만 스테이징한다. |

## 작업·시도 식별과 복구

- 작업 키는 이슈와 구현 범위를 식별한다. 배정 키는 슬롯·실행 방식·저장소·기준 SHA·브랜치·소유 경로와 연결한다. 재배정은 이전 결과를 확인한 뒤 새 배정 키로 기록한다.
- Local thread ID, 대화형 Cloud 세션 ID와 기존 Cloud Task ID는 실행 표면별 식별자다. 키가 확인되기 전에는 `미확인`으로 표시한다. 이미 등록된 작업을 재개할 때는 보관한 배정 키와 해당 실행의 원래 ID를 대조한다.
- 배정 확정, 전송 접수, 작업자 착수, 결과 관측과 검토 완료를 각각 구분한다. 응답 소실 또는 타임아웃에는 결과 불명으로 보존하고, 알려진 ID나 기존 근거를 읽어 확인할 때까지 자동 재제출하지 않는다.
- 같은 팀 SQLite에서 Local 미완료 배정과 Cloud 활성 배정은 같은 슬롯 또는 이슈를 동시에 점유할 수 없다. Local 이슈는 `42`, `#42`, `42/복구`처럼 작업 키의 숫자 접두사로 식별한다. 번호를 해석할 수 없는 작업 키는 슬롯 점유만 확인한다. Cloud 응답 불명도 점유를 유지한다.
- GitHub PR이나 댓글을 보지 못한 주기는 조회 범위와 마지막 확인 시각을 표시한다. Cloud 세션 종료, 빈 목록, 감독 재시작만으로 작업 성공·실패 또는 슬롯 비어 있음을 추정하지 않는다.

### 현행 CLI의 관측 범위

Windows 정식 0.174.0에서 대화형 Cloud 시작·후속·기존 세션 재개를 검증했다. 당시의 `codex cloud`·`codex apply`는 별도 Task 경로였다. 0.175.0부터 공식 CLI는 구형 Task 명령을 제거하고 `exec`의 Cloud 실행·재개와 JSONL을 제공한다. [0.174.0 실측](codex-cloud-poc.md#정식-cli-01740-후속-검증) · [0.175.0 릴리스](https://github.com/openai/codex/releases/tag/rust-v0.175.0)

| 관측 표면 | 확인 범위 |
| --- | --- |
| 대화형 목록 | Windows 0.178.0의 `codex agents --cloud --no-daemon`에서는 일치하는 배정 키·작업자 응답·원격 브랜치가 있는 일부 세션도 `Ready`로 표시됐다. 이 CLI에서 `Ready`는 목록이 유휴(`Idle`)로 표시한 상태다. 수신·진행·완료 상태는 장부와 기존 대화의 근거로 판정한다. 감독이 읽은 목록에서는 제목이 잘릴 수 있었고 전체 세션 식별자는 표시되지 않았다. [목록 실측](codex-cloud-poc.md#2026-12-16-기존-세션-목록의-읽기-검증) · [0.178.0 릴리스](https://github.com/openai/codex/releases/tag/rust-v0.178.0) · [목록 상태 표시](https://github.com/openai/codex/blob/rust-v0.178.0/codex-rs/tui/src/app/agents_overview_view.rs#L83-L105) |
| 열린 대화와 저장 모델 | 감독은 Windows 0.179.0의 숨긴 콘솔에서 공식 TUI의 `/status`로 `Server Cloud`와 GPT-6.2 Sol `high`를 확인했다. 기존 세션을 비대화형으로 재개했을 때는 그 세션에 저장된 모델을 사용했다. 0.179.0의 Cloud 재개는 저장된 환경과 모델을 사용하며 시작용 `--env`와 모델 덮어쓰기를 거부한다. 열린 대화에서 확인한 모델·추론 수준은 해당 세션의 관측으로 기록한다. [0.179.0 릴리스](https://github.com/openai/codex/releases/tag/rust-v0.179.0) · [Cloud 옵션 검증](https://github.com/openai/codex/blob/rust-v0.179.0/codex-rs/utils/cli/src/cloud_options.rs#L62-L82) |
| 비대화형 JSONL | `codex exec resume --cloud --json`은 전체 세션 UUID를 받아 기존 세션에 새 턴을 보낸다. 0.179.0의 구현은 세션을 다시 연 뒤 식별자를 담은 `thread.started`를 출력하고 그 다음 턴을 요청한다. `turn.started`, `turn.completed`, `turn.failed`는 해당 호출의 턴 관측이다. 배정 전문의 끝 표식에는 배정 키를 넣고, 전문 수신은 완료된 작업자 메시지의 첫 비어 있지 않은 줄에서 일치하는 수신 표식으로 확인한다. 구현 완료는 실제 결과·게시 HEAD·검증으로 확인한다. [저장한 재개 증거 확인](codex-team-cloud-runbook.md#비대화형-재개-증거-확인) · [Cloud 재개 인수](https://github.com/openai/codex/blob/rust-v0.179.0/codex-rs/exec/src/remote.rs#L157-L181) · [Cloud exec 구현](https://github.com/openai/codex/blob/rust-v0.179.0/codex-rs/exec/src/remote.rs#L245-L324) · [JSONL 이벤트 정의](https://github.com/openai/codex/blob/rust-v0.179.0/codex-rs/exec/src/exec_events.rs#L9-L58) |

현재 배정에서 다시 실행한 검증은 [공식 Linux 배포본의 버전·도움말 확인](codex-team-cloud-runbook.md#현재-설치본의-읽기-전용-확인)이다. 위 Windows 기록은 감독 관측이며, 이번 확인에서 WSL의 실제 Cloud 실행과 계정 한도는 관측하지 않았다.

## 권한과 운영 중지

공식 실행 환경에서 필요한 권한만 사용한다. 운영 비밀과 다른 워크트리를 전달 범위에 포함하지 않는다. 검토된 결과의 적용, PR 게시, 머지, 새 배정은 각각 승인 범위와 담당 역할대로 수행한다.

Cloud 감시를 되돌릴 때는 현재 예약 작업의 실행 종료를 확인하고 `--auto-rebase`와 `--cloud-summary`를 해제한다. 댓글 수집도 중지하려면 감시 JSON의 Cloud 등록을 제외하고 기존 PR 관측을 재개한다. 팀 DB와 이미 기록된 PR·배정·응답 불명 내역은 보존한다. 로컬 감독 교체는 기존 등록 및 inbox 인계로 수행한다.

## 검증 근거

- [PoC 문서](codex-cloud-poc.md)에 [#1008](https://github.com/8llow8llowMe/commerce-foundry/issues/1008)의 대화형 Cloud 실측과 기존 Task CLI 및 WSL의 관측 한계를 기록했다.
- [#1009](https://github.com/8llow8llowMe/commerce-foundry/issues/1009)에서 Herdr 전경 pane의 Cloud 응답과 모델 표시를 검증했다. [#1020](https://github.com/8llow8llowMe/commerce-foundry/issues/1020)에서 한 슬롯의 실제 배정·게시·재개·결과 적용과 Local 인계를 검증했다. 실제 계정 한도와 추가 슬롯은 검증 항목으로 남아 있다.
- [감독 inbox](codex-supervisor-inbox.md)와 [Cloud 작업자 배정](codex-cloud-worker.md)에서 현재 사용 가능한 운영 경로를 확인한다.
