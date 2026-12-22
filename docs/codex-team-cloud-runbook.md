# 하이브리드 개발 운영 절차

Cloud 감독의 환경 승인, Native CLI 호환성, 단계별 작업자 검증 및 예약 배정 전환은 [Cloud 환경 운영](codex-cloud-supervisor-environment.md)을 따른다. 기존 수신 증거와 인수 절차는 아래에 있다.


Windows·WSL·Herdr를 사용하는 운영자는 [실행 계약](codex-team-cloud.md)의 지원 범위와 [Cloud 검증 기록](codex-cloud-poc.md)의 실제 관측 결과를 먼저 확인한다. 아래 절차는 기존 Local 운용과 확인된 Cloud 대화형·GitHub 보고를 다룬다.

## 환경 확인과 배정

1. 실행 PC와 터미널 호스트, `codex --version`, `gh auth status`에서 확인한 인증 상태를 기록한다. Windows와 WSL의 `Get-Command` 또는 `command -v` 결과를 구분한다. WSL2 네이티브 실행을 검증할 때는 [공식 WSL 안내](https://learn.chatgpt.com/docs/windows/wsl)를 따라 Linux 실행 파일과 해당 환경의 `codex login status`를 확인한다. 상태 조회가 성공해도 실제 `codex --cloud` 연결에서 자격 증명 만료가 보고될 수 있다. 이 경우 WSL에서 다시 인증하고 실제 연결 결과를 확인한 뒤 배정한다.
2. Herdr App/Core·`hc`와 별도 TUI의 설치 여부, 검증에 쓸 pane을 각각 확인한다. [전경 전달과 Herdr 범위](codex-live-routing.md)에서 해당 인터페이스의 명령과 권한을 확인한다.
3. Local 작업은 [팀 등록·인계](codex-team.md) 절차를 쓴다. Cloud 작업은 승인된 환경과 GitHub 작성 권한을 확인하고 [작업자 배정 규칙](codex-cloud-worker.md)에 따라 저장소, 이슈, 기준 SHA, 전용 브랜치, 배정 키, 모델·추론 수준을 기록한다.
4. 공개 로그에는 합성 데이터와 필요한 SHA·검증 결과만 남긴다. 토큰·PG 정보·고객정보·원본 세션 환경은 CLI 출력이나 GitHub 보고에 포함하지 않는다.

## 대화형 Cloud 배정과 추적

1. 등록된 감독 세션의 대화형 터미널에서 전용 브랜치 워크트리를 연다. 그 브랜치와 배정 SHA를 원격에 게시한다. 배정 전문에는 소유 경로·작업 상세·완료 기준을 적는다.
2. 승인된 저장 Cloud 환경 ID로 `launch`를 실행한다. 승인 환경이 현재 프로젝트 기본값이면 `--env` 대신 `--project-default`를 명시한다. CLI는 로컬 브랜치·HEAD·원격 ref를 확인하고 배정 전문을 `codex --cloud` 초기 프롬프트로 전달한다. Cloud checkout의 실제 브랜치·SHA는 작업자가 구현 전에 확인한다.
3. 전문을 확인했다는 응답의 첫 비어 있지 않은 줄 `배정 전문 수신 확인: <배정키>`를 전문 끝 표식과 대조하고 실제 checkout을 확인한다. Cloud TUI의 `/status`에서 서버·모델·추론 수준 및 Session 탭의 전체 ID를 확인한다. 창을 닫은 뒤에도 감독은 같은 팀 DB의 배정 키에 확인한 세션 ID를 연결할 수 있다.

`launch`는 작업 전문을 첫 입력으로 바로 제출한다. 승인 환경의 기본 설정을 사용할 신규 작업에 적용한다. 복잡한 작업과 재배정은 [모델 확인 절차](codex-cloud-worker.md#감독이-배정할-때)에 따라 별도로 Cloud를 열고 `/model`과 `/status`에서 GPT-6.2 Sol high 적용을 확인한 뒤 배정 전문을 보낸다.

```powershell
python -B -X utf8 scripts/codex_cloud_task_state.py launch cf-123-a --issue 123 --slot S1 --base <SHA> --branch feature/infra/123-example --env <ENV_ID> --message-file <배정전문>
python -B -X utf8 scripts/codex_cloud_task_state.py observe cf-123-a ACCEPTED --thread-id <SESSION_UUID>
python -B -X utf8 scripts/codex_cloud_task_state.py list --attempt cf-123-a
python -B -X utf8 scripts/codex_cloud_task_state.py resume cf-123-a
```

`launch` 직전 배정을 `UNKNOWN`으로 기록한다. CLI 종료와 타임아웃은 작업 상태의 근거로 사용하지 않는다. 같은 키는 재실행할 수 없고 같은 이슈나 슬롯은 활성 기록이 있는 동안 점유된다. 확인된 작업 상태만 `observe`에 기록한다. `resume`은 저장한 전체 ID로 대화를 다시 연다. 세션 미생성을 확인할 수 있을 때만 `release-unsubmitted`로 슬롯을 해제한다.

### 비대화형 재개 증거 확인

등록된 감독은 승인된 `codex exec resume --cloud --json` 호출 한 건에서 이미 저장한 UTF-8 stdout JSONL의 원본을 활성 Cloud 배정과 대조한다. 장부에 먼저 확인된 전체 세션 UUID가 있어야 한다. 파일은 마지막 줄의 개행까지 보존하고 stderr나 여러 호출의 출력을 섞지 않는다. 응답 본문을 별도로 저장한 `-o` 파일은 이 입력에 사용할 수 없다. [JSONL 이벤트의 관측 범위](codex-team-cloud.md#현행-cli의-관측-범위)

```powershell
python -B -X utf8 scripts/codex_cloud_task_state.py inspect-resume cf-123-a --events-file <저장한-stdout.jsonl>
```

| 출력 | 관측 |
| --- | --- |
| `session_reopened` | `thread.started`의 전체 UUID가 활성 배정의 기록과 일치했다. 이 이벤트는 턴 요청 전에 나온다. |
| `turn_accepted` | 같은 호출에서 그 뒤의 `turn.started`를 확인했다. |
| `turn_outcome` | `completed` 또는 `failed`는 해당 턴의 종료 이벤트를 나타낸다. |
| `worker_receipt` | 성공적으로 끝난 턴의 `item.completed`에서 `agent_message`의 phase가 미표시이거나 `commentary` 또는 `final_answer`이고, 첫 비어 있지 않은 줄이 정확히 `배정 전문 수신 확인: <배정키>`일 때 `true`다. `partial_answer`, 도구 출력, 명령 출력과 추론은 수신 근거에서 제외한다. |

종료 코드 0은 파일의 이벤트 순서와 배정이 일치함을 뜻한다. `worker_receipt`가 `false`이거나 `turn_outcome`이 `failed`인 경우에도 0을 반환할 수 있다. 잘렸거나 구조가 충돌한 스트림, 다른 UUID, 다른 배정 키의 수신 표식은 오류로 반환한다. 결과는 고정 필드만 출력하며 원본 메시지·UUID·사용량은 출력하지 않는다.

검사는 0.175.0~0.179.0의 이벤트 구조를 기준으로 한다. 0.175.0처럼 phase 없이 텍스트만 있는 완료 메시지도 정확한 수신 표식 문구가 있으면 인정한다. phase가 `partial_answer`로 명시된 메시지는 제외한다. 작업자 메시지 외 항목은 종류와 ID를 확인하며 세부 내용은 수신 근거로 사용하지 않는다. 최상위 `error` 이벤트에는 재시도 여부가 보존되지 않는다. `error` 뒤에 `turn.completed`가 함께 나온 경우 감독이 기존 세션의 근거를 직접 확인한다. [0.175.0 이벤트 정의](https://github.com/openai/codex/blob/rust-v0.175.0/codex-rs/exec/src/exec_events.rs) · [0.179.0 이벤트 정의](https://github.com/openai/codex/blob/rust-v0.179.0/codex-rs/exec/src/exec_events.rs#L9-L139)

`inspect-resume`은 저장된 파일과 장부를 읽는다. 활성 이슈·슬롯은 점유를 유지한다.

### 확인한 작업자 수신을 장부에 기록

1. 등록된 감독이 활성 대화형 배정의 전체 세션 UUID를 확인한다. 아직 수신을 확인하기 전에는 기존 `observe … UNKNOWN --thread-id`로 UUID를 연결한다.
2. 감독이 승인된 재개 호출 한 건에서 직접 저장한 stdout JSONL을 사용한다. 다음 명령은 현재 배정과 성공한 턴의 정확한 수신 표식 `worker_receipt: true`를 대조한 뒤 `ACCEPTED`를 기록한다.

```powershell
python -B -X utf8 scripts/codex_cloud_task_state.py observe cf-123-a UNKNOWN --thread-id <SESSION_UUID>
python -B -X utf8 scripts/codex_cloud_task_state.py inspect-resume cf-123-a --events-file <저장한-stdout.jsonl>
python -B -X utf8 scripts/codex_cloud_task_state.py observe cf-123-a ACCEPTED --events-file <저장한-stdout.jsonl>
```

`recorded`가 `true`이면 처음으로 수신을 확인해 장부의 `UNKNOWN`을 `ACCEPTED`로 기록했다. `observed_at`은 감독이 로컬 장부에 기록한 시각이다. 같은 배정이 이미 `ACCEPTED`이면 `recorded`가 `false`이고 기존 상태와 시각을 유지한다. 이전에 `ACCEPTED`를 확인한 뒤 현재 상태가 `UNKNOWN`이면 저장한 증거를 다시 읽어도 `state`가 `UNKNOWN`, `recorded`가 `false`로 유지된다. 감독이 현재 상태를 다시 확인한 경우 기존 수동 `observe`를 사용한다.

현재 기록이 `RUNNING`이거나 이전에 `RUNNING`을 확인한 배정과 종료된 배정은 거절한다. 파일을 검증하는 동안 감독 등록 또는 같은 배정의 장부 기록이 바뀌면 다시 확인한다. 수신 표식이 없거나 증거가 일치하지 않아도 장부와 이슈·슬롯 점유를 유지한다.

`ACCEPTED`에는 기존 수동 관측과 파일로 확인한 수신이 함께 집계된다. 수신은 해당 턴의 과거 사실이다. 현재의 작업 진행 상황과 세션 상태는 별도로 확인한다. 감독은 등록된 작업자의 해당 배정 키 `started` 보고를 대조한 뒤에만 운영상의 `WAITING`에서 `RUNNING`을 기록한다. 구현 결과는 실제 결과와 검증 근거로 확인한다. 슬롯을 해제하려면 기존 실행의 종료 또는 미생성을 별도로 확인하고 장부에 기록한다. [보고 표식](codex-supervisor-inbox.md#cloud-작업-알림)

## 감독 인수와 재개

1. 사용자가 지정한 채팅에서 기존 팀 DB를 사용해 감독 역할을 인수한다. 등록과 미완료 배정, 마지막 접수와 후속 항목을 확인한다.
2. 배정 키를 슬롯 상태와 대조한다. 대화형 Cloud 배정에는 장부에 기록한 전체 세션 UUID로 같은 대화를 연다. 열린 PR의 전용 브랜치 및 HEAD를 대조한다.
3. 세션 ID를 확인하지 못했거나 응답이 불명확하면 같은 배정의 추가 실행을 보류한다. GitHub에 열린 PR이 있으면 해당 작업의 소유와 결과부터 확인한다.

재개에 사용하는 터미널의 `codex --version`과 `codex resume --help`를 먼저 대조한다. `--cloud`가 인식되지 않으면 설치 버전과 오류를 기록하고, 대화형 Cloud를 지원하는 설치본과 기록된 세션에 대한 읽기 권한을 확인한다. 로그인 상태 조회의 성공과 기존 Cloud 대화의 열람 성공을 각각 기록한다. [설치본에서 관측한 오류](codex-cloud-poc.md#cloud-작업자에-설치된-cli의-읽기-경계)

```powershell
python -B -X utf8 scripts/codex_team.py join supervisor --takeover
python -B -X utf8 scripts/codex_team.py status
python -B -X utf8 scripts/codex_team.py inbox supervisor --all
python -B -X utf8 scripts/codex_team.py view --slot-status
python -B -X utf8 scripts/codex_cloud_task_state.py list --attempt cf-123-a
python -B -X utf8 scripts/codex_cloud_task_state.py resume cf-123-a
```

### 현재 설치본의 읽기 전용 확인

공식 0.175.0·0.178.0·0.179.0의 `codex-x86_64-unknown-linux-musl.tar.gz`를 내려받아 게시된 SHA-256과 일치하는지 확인했다. 세 실행 파일을 각각 지정해 아래 도움말을 실행했다. `--cloud`는 시작·재개·`agents`·`exec`·`exec resume`에, `--json`은 `exec`·`exec resume`에 표시됐다. 시작용 `--env`도 도움말에서 확인했다. 각 버전에서 `codex help cloud`와 `codex help apply`는 `unrecognized subcommand`와 종료 코드 2를 반환했다. [공식 배포본과 버전별 근거](codex-team-cloud.md#현행-cli의-관측-범위)

```text
codex --version
codex --help
codex resume --help
codex agents --help
codex exec --help
codex exec resume --help
codex help cloud
codex help apply
```

도움말은 설치본의 옵션 확인에 사용한다. 일반 `exec resume --help`의 대상 이름 안내와 별도로, 이 세 버전의 Cloud `exec resume` 구현은 전체 UUID를 요구한다. 기존 대화의 모델은 기록된 세션을 프롬프트 없이 대화형으로 열고 `/status`에서 확인한다. `exec resume --cloud --json`은 후속 입력을 제출하므로 열람 점검에서 실행하지 않는다. 승인된 실행에서 이미 얻은 JSONL을 검토할 때는 이벤트 종류와 관측 시각만 공개한다. 0.179.0 Cloud의 완료 이벤트에 `usage` 기본값이 남을 수 있으므로 `0`은 미확인으로 기록한다. Cloud 계정 한도는 계정 화면의 명시적 관측이 필요하다. [0.178.0 Cloud 재개 인수](https://github.com/openai/codex/blob/rust-v0.178.0/codex-rs/exec/src/remote.rs#L165-L177) · [JSONL 사용량 집계](https://github.com/openai/codex/blob/rust-v0.179.0/codex-rs/exec/src/event_processor_with_jsonl_output.rs#L691-L709) · [Cloud 이벤트 매핑](https://github.com/openai/codex/blob/rust-v0.179.0/codex-rs/app-server-client/src/cloud_backend/events.rs#L38-L99)

## Local 작업자 한 명에게 전환

감독은 Cloud 실행의 종료 또는 미생성을 확인하고, 배정 이슈·슬롯과 결과/PR의 소유권을 대조한다. `UNKNOWN`이나 실행 중인 배정은 점유를 유지한다. 미생성이 확인되면 근거를 장부에 기록해 예약을 해제하고, 종료를 확인한 경우 관측 상태를 기록한다. 감독이 명시적으로 승인한 뒤 등록된 Local 역할 하나에 이슈 번호가 들어간 작업 키로 인계한다.

```powershell
python -B -X utf8 scripts/codex_team.py send S1 --from-role supervisor --backend cloud --fallback-local --task-key '123/review' --message-file <배정전문>
python -B -X utf8 scripts/codex_team.py inbox S1
python -B -X utf8 scripts/codex_team.py ack S1 <메시지-ID> received
```

`send`는 감독 채팅에서 실행한다. 마지막 두 명령은 해당 Local 작업자의 등록 채팅에서 실행한다. 같은 이슈나 슬롯에 활성 Cloud 점유가 있으면 새 배정 메시지의 저장을 거부한다.

## 검토한 Cloud 결과 가져오기

1. 장부에 저장한 전체 UUID를 대조해 `resume <배정키>`로 완료 응답을 확인한다. 같은 Cloud 대화에서 실제 Git origin·전용 브랜치·HEAD를 확인하고 diff와 SHA-256을 회수한다. 이미 게시한 결과는 배정 SHA부터 PR과 대조한 게시 HEAD까지 `git diff --no-ext-diff --no-textconv --no-color --binary --full-index <배정-SHA> <게시-HEAD> -- <소유-파일>`로 회수한다. 게시 전 결과는 새 파일을 포함해 인계할 파일을 모두 검토·스테이징하고 `git diff --cached --binary --full-index HEAD`로 회수한다.
2. 결과를 검토한 감독이 그 대화에서 확인한 값을 UTF-8 JSON 파일에 적는다. 필드는 `repo`(GitHub owner/repo), `branch`, `base_sha`, `session_id`, `patch_sha256`이다. diff는 바이트 그대로 저장한다. 장부에 해당 세션의 성공을 기록한다.
3. 배정 SHA에 연결된 깨끗한 detached 워크트리를 만들고, 검토한 소유 파일을 하나씩 지정한다.

```powershell
git worktree add --detach <결과-워크트리> <배정-SHA>
python -B -X utf8 scripts/codex_cloud_result_import.py --attempt <배정키> --worktree <결과-워크트리> --evidence <증거-JSON> --patch <검토한-diff> --owned-path <소유-파일>
git -C <결과-워크트리> diff --cached
```

가져오기 도구는 팀 장부를 읽기 전용으로 연다. 장부와 증거 파일의 세션·브랜치·기준 SHA, 고정된 origin과 patch 해시를 대조한다. 허용 경로만 바뀌는지 임시 인덱스에서 검사하고 결과 워크트리에 스테이징한다. `APPLIED`는 적용 성공, `ALREADY_PRESENT`는 같은 변경이 이미 있음을 뜻한다. `CONFLICT`는 충돌 결과로 검토에 남긴다.

같은 결과 워크트리에서 두 가져오기를 동시에 실행하면 한 실행만 잠금을 얻는다. 도구 실행이 끝난 뒤 결과 워크트리에서 수동 Git 작업을 시작한다. 실행이 끊긴 경우 같은 인자로 다시 실행해 대상의 정확히 일치하는 스테이징을 확인할 수 있다. 대상에 다른 변경이 있으면 별도 워크트리에서 검토한다. 결과의 출처는 감독이 실제 Cloud 대화에서 확인하며 도구는 그 증거와 장부·파일의 일치를 검사한다.

## 결과와 장애 복구

| 상황 | 처리 |
| --- | --- |
| 5분 보고 또는 PR 감시 복구 | 같은 팀 DB를 유지하고 하나의 예약 작업만 사용한다. `--cloud-summary`와 `--auto-rebase`는 [감독 inbox 운용 절차](codex-supervisor-inbox.md)에 따라 각각 적용한다. |
| CLI 시간 초과 또는 Task ID 미확인 | 결과 불명을 기록하고 조회 근거를 먼저 찾는다. 빈 Cloud 목록만으로 다시 제출하지 않는다. |
| 권한 또는 사용량 차단 | 실행 위치와 확인한 차단 사유를 감독 inbox에 남기고 [사용량 차단 관측과 재개](#사용량-차단-관측과-재개)를 따른다. |
| Cloud 결과가 오래됐거나 충돌 | 확인한 세션·배정 SHA·소유 경로를 대조한다. 결과는 해당 배정 기준에만 적용하며 충돌은 감독 검토에 남긴다. |
| 자동화 비활성화 | 새 배정을 멈추고 예약 작업의 현재 실행을 확인한다. 기존 팀 DB와 요청·응답 불명 기록을 보존하면서 [롤백 절차](codex-team-cloud.md#권한과-운영-중지)를 따른다. |

### 인계·차단·무응답 상태 대조

`view --slot-status`에서 감독 장부와 GitHub 보고를 함께 읽는다. GitHub 댓글의 배정 키와 PR의 등록 브랜치·이슈·슬롯·배정 키를 각각 대조한다. 같은 이슈의 이전 배정에 CI 완료 PR이 있어도 새 배정의 검증 근거로 사용하지 않는다.

| 관측 | 후속 확인 |
| --- | --- |
| Cloud 목록에 `Ready` 또는 제목만 표시 | 장부 상태와 점유를 유지한다. 기록된 세션을 열어 `/status`를 확인하고, 작업자 응답의 배정 키·전문 끝 표식과 실제 저장소·전용 브랜치·기준 SHA를 대조한다. 등록된 작성자의 수신 댓글과 원격 브랜치 HEAD는 별도 근거로 확인한다. |
| `handoff` 보고, 일치하는 CI 완료 PR 없음 | 전체 inbox와 요약에서 인계를 확인한다. 열린 PR이 있으면 전용 브랜치·HEAD와 CI를 확인하고, PR이 없으면 확인 가능한 결과를 같은 Cloud 세션에서 대조한다. |
| 외부 접근·권한 `blocked` 보고 | 감독 `--actions`에서 차단 근거를 확인한다. 기존 세션의 차단을 해소하거나, 종료가 확인된 뒤 승인된 새 Cloud 배정 또는 Local 전환을 기록한다. |
| 발송 후 수신 확인 없음 | GitHub 보고가 없어도 장부의 `UNKNOWN`과 이슈·슬롯 점유를 유지한다. 기존 키의 세션 또는 제출 근거를 찾고, 실행 미생성이 확인된 예약에만 `release-unsubmitted`를 사용한다. |

댓글 수집과 PR 관측은 장부 상태를 바꾸지 않는다. 감독이 확인한 종료를 기록하고 열린 PR과 다른 작업자의 브랜치 소유를 대조한다. Cloud 후속에는 새 배정 키와 전용 브랜치를 사용하고, 같은 Local 후속을 재처리할 때는 동일한 이벤트 키를 사용한다. 격리 회귀는 `python -B -X utf8 -m unittest discover -s scripts -p 'test_codex_cloud_slot_recovery.py'`로 실행한다. 임시 SQLite와 고정 GitHub 응답으로 감독 인수, 같은 5분 구간의 중복 방지, 새 배정의 PR 후속을 확인한다.

### 사용량 차단 관측과 재개

- 기존 CLI 또는 Cloud 화면에 사용량 한도 도달이 명시되면 배정 키, 관측 시각, 화면에 표시된 재설정 시각과 차단 단계를 보고한다. 상세 사유가 없는 HTTP 429, 연결 실패, 인증 만료, 환경 접근 거부는 관측된 증상으로 남긴다. 종료 코드와 `/status`의 `Limits: data not available yet`만으로는 계정 사용량 한도를 확인할 수 없다. [OpenAI 사용량 한도 안내](https://help.openai.com/en/articles/20001625-understanding-chatgpt-and-codex-usage-limits) · [저장소 CLI 실측](codex-cloud-poc.md)
- 감독이 CLI에서 직접 본 차단은 감독 기록에 남긴다. 등록된 작업자가 GitHub에 보고할 수 있으면 기존 `blocked` 표식과 본문으로 사유를 전달한다. 차단 해소 뒤 기존 배정 키와 장부에 확인한 전체 Cloud 세션 UUID로 감독이 `python -B -X utf8 scripts/codex_cloud_task_state.py resume <배정키>`를 실행한다. 재개 호출이나 `handoff` 보고의 수집과 원격 상태 관측을 구분한다. 같은 세션에서 확인한 상태만 `observe`에 기록한다.
- 제출 결과가 불명이고 UUID가 없으면 기존 배정 키와 해당 이슈·슬롯의 점유를 유지한다. 한도 표시, 응답 없음, 기존 Task 목록의 빈 결과로는 미생성을 확인할 수 없다. 공식 기록에서 미생성이 확인됐을 때만 `release-unsubmitted`를 사용한다.

`python -B -X utf8 -m unittest discover -s scripts -p 'test_codex_cloud_capacity_resume.py'`는 임시 장부에서 사용량·연결·권한 차단 보고와 기존 UUID 재개를 합성 검증한다. 실제 사용량, 재설정 시점, 계정 한도와 동시 슬롯 수는 별도 관측 항목으로 남는다.

## 단일 슬롯 로컬 리허설

`python -B -X utf8 -m unittest discover -s scripts -p 'test_codex_hybrid_rehearsal.py'`로 격리 Git·SQLite에서 한 슬롯의 종단 흐름을 실행한다. 고정 GitHub 응답으로 같은 PR HEAD의 CI 실패 후 성공을 관측한다. 새 감독이 Cloud 세션 ID와 응답 불명 상태를 인수한 뒤 완료 기록을 확인하면, 검토한 diff를 별도 detached 워크트리에 스테이징하고 재실행을 확인한다. 소스 HEAD, 기존 Local 수신 기록, 중복 인계 차단 및 결과 검토를 위한 명시적 Local 배정을 함께 검증한다. 테스트에서 쓰는 저장소·장부·GitHub 응답은 fixture다.

리허설은 `git diff --check`를 실제로 실행해 명령과 종료 코드를 얻는다. 같은 배정 키·기준 SHA·게시 HEAD·diff SHA-256을 담은 합성 Cloud 인계 보고를 감독 inbox에서 확인하고, Local 검토 배정에 원문과 Cloud 작업 식별자가 보존되는지 대조한다. 파일에서 증거 JSON과 diff를 읽는 가져오기 진입점은 다른 성공 배정 키, 다른 기준 SHA, 검토한 JSON의 해시와 다른 diff 바이트를 각각 거절하며 결과 워크트리와 장부를 보존한다. 일치하는 입력의 스테이징 트리는 합성 게시 HEAD의 트리와 같다. 실제 Cloud 검증 명령과 실행 결과의 근거는 감독이 같은 세션과 PR에서 확인하고 Local 검토에 전달한다.

`python -B -X utf8 -m unittest discover -s scripts -p 'test_codex_cloud_receipt_takeover_roundtrip.py'`는 두 임시 SQLite 장부와 합성 Cloud 재개 stdout JSONL을 사용한다. 기존 감독이 확인한 UUID로 `UNKNOWN`을 기록하고, 읽기 전용 수신 확인 뒤 `ACCEPTED`를 기록한다. 새 감독은 `join supervisor --takeover`로 인수해 같은 배정 행과 수신 근거를 다시 조회하고, 재처리에서 관측 시각이 보존되는지 확인한다. 이전 감독의 수신 조회·기록과 다른 수신 표식 키의 기록은 거절된다. JSONL에는 세션 UUID와 배정 키가 담긴다. 같은 배정 키와 서로 다른 승인 UUID를 가진 두 팀 장부를 명시적으로 선택해 상대 팀의 JSONL을 조회하거나 기록할 때 UUID 불일치로 거절되는지 확인한다. 이슈 또는 슬롯이 겹치는 Cloud 예약과 Local 큐 배정도 거절하고 두 장부가 보존되는지 확인한다.

## 운영 슬롯 확장 기준

`python -B -X utf8 -m unittest discover -s scripts -p 'test_codex_hybrid_scale.py'`로 Cloud 슬롯 2·4·6개와 별도 Local 배정을 격리 장부에서 검증한다. 한 슬롯의 PR 상세·댓글 조회가 실패해도 나머지 슬롯의 CI와 인계가 남고, 감독 인수 후 누락한 관측만 수집하며 완료된 슬롯만 Local 검토로 전환하는지 확인한다. 이 리허설은 GitHub 응답을 고정한다.

한 슬롯에서 실제 세션 ID·저장소·기준 SHA, Cloud에서 실행한 검증, 게시 PR의 HEAD와 해당 커밋의 CI, 감독 인수 뒤의 결과 회수·적용, 충돌이 없는 명시적 Local 전환을 기록한다. 계정의 실제 한도나 정책을 확인할 수 없으면 검증된 한 슬롯 범위로 운영한다. 확인한 가용 범위에서 2·4·6 슬롯을 순서대로 검증하고, 각 단계에서 중복 배정·재개·실패 후속·사용량을 대조한다.

2026-12-06 단일 슬롯 실측에서 Cloud 작업자가 [PR #1115](https://github.com/8llow8llowMe/commerce-foundry/pull/1115)를 게시했고 문서 검증과 GitHub label 체크가 통과했다. 새 감독이 같은 세션을 재개해 게시한 커밋 `bbbce5b786132d5e00e12750a4c513726b4e1070`의 diff를 회수했다. 기준 SHA `322a6b958f30e771de6934d8908df327b53c06d2`의 격리 워크트리에 적용해 Git 트리가 게시 커밋과 같고 재실행이 `ALREADY_PRESENT`를 반환함을 확인했다. 감독 inbox에서 사용자 머지를 관측하고, 같은 시험 장부에서 명시적 Local 전환과 수신을 확인했다. 실제 계정 한도는 확인되지 않았다.

새 감독의 재개, 게시된 결과 회수·적용, 명시적 Local 전환은 [#1020의 단일 슬롯 검증](https://github.com/8llow8llowMe/commerce-foundry/issues/1020) 및 [CI 리허설](https://github.com/8llow8llowMe/commerce-foundry/pull/1123)과 대조했다. 계정 한도와 추가 슬롯 검증은 같은 이슈에서 추적한다.
