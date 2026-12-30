# Codex Cloud 감독 환경 운영

백그라운드 실행, Cloud 세션 생성, 운영 프로필 변경은 해당 작업이 명시적으로 승인됐을 때 실행한다. 기본 `$cloud-supervisor` 호출은 기존 상태를 읽고 선택을 기다린다.

## 감독 권한과 상태 복원

`$cloud-supervisor` 단독 호출은 현재 로컬 채팅의 실행 도구에서 `python -B -X utf8 scripts/codex_cloud_supervisor.py enter`를 실행한다. 레거시 CLI의 인자 없는 호출과 `status`는 계속 조회 전용이다. `whoami`는 권한과 세대를 표시하고 `history`는 최근 인수 이력을 보여 준다.

Codex 런타임이 제공하는 `CODEX_THREAD_ID`로 호출자를 확인한다. 값이 없거나 UUID가 유효하지 않으면 상태만 읽으며 원래 로컬 Codex 채팅에서 다시 호출할 수 있다. 최근 세션과 `CODEX_SESSION_ID`를 호출자 근거로 쓰지 않는다. [Codex 명령 실행 메타데이터](https://github.com/openai/codex/blob/rust-v0.179.0/codex-rs/exec-server/README.md#command-metadata)

권한은 기존 팀 DB의 단일 감독 역할과 SQLite 쓰기 잠금으로 전환한다. 같은 채팅은 세대를 유지하고, 두 채팅이 같은 기존 세대를 읽은 뒤 인수를 시도하면 하나만 적용한다. `handoff`는 현재 세대의 새 요청을 보류한다. 전경 실행 lease나 외부 전달이 진행 중이면 종료 후 재시도한다. 전달 프로세스 종료가 확인된 메시지는 `unknown`으로 보존한다. PID가 기록되지 않은 이전 메시지는 원격 수신 근거를 확인한 뒤 `enter --reconcile-delivery <메시지-번호> --evidence '<확인-근거>'`로 처리한다.

감독 인수는 기존 Inbox, 슬롯, 환경 및 GitHub 작업 기록을 같은 DB에서 복원한다. 사용자 선택 전 새 작업을 분배하거나 예약 실행을 시작하지 않는다. 보장 범위는 같은 호스트·팀 DB를 공유하는 호환 실행기다. 연결 워크트리는 Git 공통 디렉터리의 장부를 공유한다. 다른 PC나 별도 클론 간 인계는 운영자가 장부와 승인 범위를 확인한다.

저장소 5분 배정기는 권한 세대와 완전한 UTF-8 입력을 대조한 뒤 프로세스를 실행한다. 저장소 PR 감시는 기존 PR·HEAD 예약에 권한 검사를 적용한다. 실제 Windows 호스트의 1분 외부 래퍼와 5분 배정기는 등록된 경로를 계속 사용한다. 새 권한 검사 적용 여부는 기존 주기·머지 gate 보존을 확인한 뒤 개별 예약을 전환하여 검증한다.

## 첫 조회와 환경 후보

```powershell
python -B -X utf8 scripts/codex_cloud_supervisor.py status
python -B -X utf8 scripts/codex_cloud_supervisor.py environments
```

조회 결과에는 저장소·브랜치, 실제 실행 파일과 CODEX_HOME, Native CLI 도움말과 로그인 판정, 감독 등록·inbox·활성 배정, 마스킹된 슬롯, 열린 PR, 예약 작업 주기, 저장된 운영 설정과 추천 선택지가 있다. 등록된 Windows 5분 실행기에서 대기열 경로를 확인한다. 경로가 한 곳으로 확정되지 않으면 `--runtime-dir <기존-경로>`를 서브커맨드 앞에 지정한다. 계정 인증, 환경 접근, VM의 Published 구성은 각각 별도 상태다.

후보는 명시한 환경, 승인 프로필, 사용자 정의 `CODEX_CLOUD_ENV_ID`, Codex 저장 선호, 과거 장부 순으로 표시한다. 후자의 값은 새 환경 승인 없이 자동 적용하지 않는다. 승인된 환경과 새 제안이 다르면 기존 슬롯과 진행 이슈를 확인하고 변경 여부를 선택받는다.

Codex 0.179.0은 사용자 설정의 `[tui.default_cloud_environments.<절대 프로젝트 경로>]`에서 현재 로컬 계정 키 아래에 저장한 환경 하나를 찾는다. 감독은 실제 Git 공통 디렉터리로 확인한 본 작업 트리와 현재 작업 트리의 정확한 경로만 사용한다. 운영자가 확인한 계정 범위가 있으면 `--user-scope`로 지정할 수 있다. 형식은 `chatgpt:<사용자 식별자>` 또는 공식 구현에서 비계정 프로필에 쓰는 `local`이다. 인증 파일을 읽거나 저장된 다른 계정의 값을 순회하지 않는다. [공식 설정 스키마](https://github.com/openai/codex/blob/rust-v0.179.0/codex-rs/core/config.schema.json) · [프로젝트·계정 범위 구현](https://github.com/openai/codex/blob/rust-v0.179.0/codex-rs/tui/src/app/backend_preferences.rs)

비대화형 환경 전체 목록 명령은 0.179.0의 공개 CLI에서 확인되지 않았다. 로컬 Codex에서 프로젝트 디렉터리로 Cloud 입력 화면을 열고 화면에 표시된 환경 변경 단축키를 사용한다. 작업 메시지는 보내기 전에 환경 이름과 연결된 저장소를 대조한다. 공식 Cloud UI 또는 지원되는 대화형 Environment 선택 화면에서 실제 목록, 이름, 저장소, 접근을 확인한다. UI에서 선호 환경을 저장한 뒤 다시 조회한다. 이름이나 캡처로 하나를 식별했어도 설정에서 해당 계정 ID를 확인할 방법이 없으면 공식 화면의 전체 Environment ID 또는 링크를 마지막 수단으로 받는다. Environment를 선택하기 위해 Cloud에 새 작업 지시를 보내지 않는다. [Codex Cloud 환경 선택기](https://github.com/openai/codex/blob/rust-v0.179.0/codex-rs/tui/src/app/cloud_environments.rs)

계정 식별자를 모르는 경우 공식 화면에서 선택하기 직전에 기준 스냅샷을 Git 저장소 밖에 저장할 수 있다. 스냅샷에는 로컬 프로젝트와 계정·환경의 비교용 요약값만 들어간다. 같은 프로젝트에서 30분 안에 정확히 한 선호 항목이 달라졌고 사용자가 해당 선택을 승인한 경우에만 반영한다.

```powershell
python -B -X utf8 scripts/codex_cloud_supervisor.py preference-snapshot | Set-Content -Encoding UTF8 '<로컬-기준-파일>'
# 이 사이에 공식 Cloud Environment 선택 화면에서 대상 환경을 선택하고 선호를 저장한다.
python -B -X utf8 scripts/codex_cloud_supervisor.py approve --preference-baseline '<로컬-기준-파일>'
```

## 승인과 운영 설정 복원

이미 공식 선택기에 저장한 환경에는 새 변경분이 없을 수 있다. 프로젝트의 단일 계정 미확인 선호가 조회되면 현재 계정의 공식 화면에서 환경 이름과 저장소를 확인한 뒤 후보 키로 승인한다.

```powershell
python -B -X utf8 scripts/codex_cloud_supervisor.py environments
python -B -X utf8 scripts/codex_cloud_supervisor.py approve --candidate <후보-키> --name commerce-foundry --confirm-picker
```

공식 0.179.0의 저장 환경 ID에는 `workspace~config` 형식이 포함된다. 이 값은 마스킹해 보고한다. 공식 화면에서 직접 관측한 환경을 비교하려면 Git 밖 UTF-8 JSON 배열을 `--catalog-file`로 전달한다. 관측 항목은 `id`, `name`과 선택적 `workspace`, `repo`, `status`, `revision`, 시간대가 있는 `checked_at`을 사용한다. 동일 이름의 후보를 Workspace별로 구분하며, 관측만으로 현재 접근 성공을 표시하지 않는다. [공식 환경 선택 구현](https://github.com/openai/codex/blob/rust-v0.179.0/codex-rs/tui/src/app_server_session.rs)

기존 감독을 인수할 때 `docs/codex-team.md`의 등록과 inbox 확인 절차를 따른다. 승인 명령은 기존 감독 세션의 `CODEX_THREAD_ID`를 검사한다. 선택한 후보 식별자는 `environments` 출력의 `candidate` 값이다.

```powershell
python -B -X utf8 scripts/codex_cloud_supervisor.py approve --candidate <후보-키> --name '<이름>' --slots 6 --marker commerce-foundry --revision '<리비전>' --policy hold
```

직접 승인한 경우에만 `--env <전체-ID>`를 사용할 수 있다. 옵션을 생략하면 기존 설정을 보존한다. 지원 범위를 공식 Cloud `/model`과 `/status`에서 확인한 뒤 `--model`, `--effort`로 저장한다. 기본 요청값은 GPT-6.2 Sol과 `high`다. 현재 계정의 전체 모델 목록과 추론 단계를 공개 CLI에서 확인할 수 없으면 목록을 임의로 제시하지 않는다.

선택된 Cloud 모델과 추론 수준, 작업자 수, 슬롯 제목, 우선 이슈, 소유 경로, 플러그인 검증 정책, PR 자동 처리 범위를 표시한다. `approve --priority <이슈...>`는 대기열에서 우선순위를 반영한다. `--allow-path <경로...>`를 설정하면 대기열에서 해당 경로에 포함되는 `owned_paths`를 명시해야 한다. 새 대기열 항목의 `depends_on`은 열린 선행 이슈를 확인한다. `--auto-rebase hold`는 새 자동 머지 옵트인을 보류하고 기존 PR 감시 정책은 기존 설정에서 관리한다.

## 환경 전체 검증과 슬롯 등록

먼저 승인 환경에 검증용 세션 하나를 생성한다. 기존 작업자에게 보낼 이슈는 이 단계에서 사용하지 않는다.
전체 검증은 최초 등록과 승인 구성 변경 시 수행한다. 같은 구성의 추가 슬롯도 신규 세션의 첫 입력에서 저장소 작업 경로의 읽기·쓰기(생성)·수정·삭제와 `git fetch origin`을 허용하고 실제 동작을 짧게 확인한다. 기본 셸이 읽기 전용이면 Cloud의 공식 승인·자동 심사 경로에서 같은 명령을 요청한다. 플러그인의 전체 실측은 신규 환경이나 구성 변경 시 수행한다. 첫 배정에는 권한·사전 확인·이슈를 함께 담고, 작업자는 같은 세션에서 성공한 결과를 재사용해 곧바로 착수한다. 승인된 실행에서도 실패하면 배정 키와 오류를 보고하고 해당 슬롯과 이슈의 점유를 유지한다. [첫 메시지와 파일 권한 확인](../.agents/skills/cloud-supervisor/references/operations.md#첫-메시지와-파일-권한-확인)

```powershell
python -B -X utf8 scripts/codex_cloud_supervisor.py provision probe-first --slot S1
```

스크립트는 실제 CLI를 사용해 아래 형태로 실행한다. PowerShell의 텍스트 파이프 대신 Python이 UTF-8 원본을 바이너리 표준입력으로 보낸다. 프롬프트, stdout JSONL, stderr, 최종 응답을 기존 DB 옆 `cloud-environment-runs/<검증-키>/`에 저장한다.

```text
codex exec --cloud --env ENV_ID --model MODEL --json -o response.txt -
codex exec resume --cloud --json -o response.txt SESSION_UUID -
```

대화형 신규 세션은 `codex --cloud --env ENV_ID`, 기존 세션 화면은 `codex resume --cloud SESSION_UUID`다. 관리 환경에서 실제 업무는 검증을 마친 슬롯에 전달한다. 기존 도구의 명시적 `--project-default`는 승인 환경 프로필이 없는 레거시 세션에 한해 남겨 둔다.

CLI 0.179.0의 Native Cloud는 신규 모델 지정에는 `--model`을 사용하고 `-c model_reasoning_effort=...`는 거부한다. 세션에서 지원되는 `/model` 설정과 `/status`를 사용해 실제 모델과 추론 수준을 확인한다. 관측값이 정책과 다르면 신규 업무를 배정하지 않는다. [Native Cloud 옵션 검증](https://github.com/openai/codex/blob/rust-v0.179.0/codex-rs/utils/cli/src/cloud_options.rs) · [Native Cloud 실행 구현](https://github.com/openai/codex/blob/rust-v0.179.0/codex-rs/exec/src/remote.rs)

신규 생성이나 유휴 교체의 `expected_title`은 생성 요청 시점의 한국 표준시로 고정한다. `status`의 `pending_titles`로 미확정 시도를 다시 찾을 수 있다. `codex exec --cloud`의 JSONL에는 실제 제목 확인 결과가 없으므로, 원본 UUID로 [Cloud 제목 변경 절차](../.agents/skills/cloud-supervisor/references/setup.md#세션-생성과-연결)를 따라 공식 제목을 조회한다. Windows에서는 `codex_cloud_console.py inspect`·`rename`이 가상 콘솔로 실제 제목과 `/status`를 확인한다. 실제 제목이 `expected_title`과 일치하고 `title_evidence`가 있을 때 그 신규 검증 시도를 등록한다. 기존 슬롯과 전환 전 생성된 검증 시도는 기존의 제목 증거 정책을 유지한다.

전체 검증과 경량 검증의 세부 항목은 [플러그인 온보딩과 실측](codex-cloud-environment-onboarding.md)을 따른다. 현재 Hosted 세션에서 실제 관측한 값을 아래 구조의 로컬 UTF-8 JSON으로 기록한다. 다음 값은 합성 예시다.

```json
{
  "thread": "01900000-0000-8000-8000-000000000001",
  "origin": "https://github.com/8llow8llowMe/commerce-foundry.git",
  "title": "Commerce Foundry S1 - 20261229",
  "title_evidence": "같은 UUID의 Cloud 세션을 다시 열어 확인한 실제 제목의 로컬 참조",
  "marker": "commerce-foundry",
  "revision": "2026-12-22-v1",
  "model": "gpt-6.2-sol",
  "effort": "high",
  "status_evidence": "실제 세션의 모델과 추론 수준을 확인한 로컬 참조",
  "plugins": {
    "context7": {"installed": "NOT VERIFIED", "hosted": "PASS", "hook": "N/A", "evidence": "Hosted 문서 호출 기록"},
    "context-mode": {"installed": "PASS", "hosted": "NOT VERIFIED", "hook": "UNSUPPORTED", "evidence": "VM doctor 및 Hosted Hook 제약"},
    "tokeneconomizer": {"installed": "PASS", "hosted": "NOT VERIFIED", "hook": "NOT VERIFIED", "evidence": "VM 설치 확인"}
  }
}
```

```powershell
python -B -X utf8 scripts/codex_cloud_supervisor.py attest '<로컬-근거-파일>' --key probe-first
```

신규 검증용 세션에서는 명시적 `--env`와 원본 완료 이벤트·응답 키·UUID, 공식 제목을 대조한다. 기존 작업자 직접 지정이나 실행 원본을 잃어버린 시도의 복구(`--recovered`)에는 공식 원격 메타데이터에서 확인한 `environment`와 `environment_evidence`를 추가한다. 이름과 같은 origin만 확인한 세션은 유휴 후보 표시까지 가능하며 신규 배정은 보류한다. 확인된 기존 작업자는 `attest --slot S<N>`으로 등록한다.

원격 생성이 확인됐지만 검증에 실패하면 `reject-probe <키> --evidence '<근거>'`로 UUID와 실패를 보존한다. JSONL이 불완전하면 공식 화면에서 확인한 UUID를 `--thread`로 지정한다. 원격 미생성이 확인됐을 때만 `release-unsubmitted <키> --evidence '<근거>'`를 사용한다. 시간 초과·접근 오류만으로 미생성을 판정하지 않는다.

`warn`은 플러그인에 경고를 남기고 검증 가능한 범위에서 계속한다. `hold`는 지정한 필수 플러그인, `review`는 세 플러그인 모두의 Hosted 실행과 해당 Hook 사용자 결정을 적용한다. 설치 전용 증거는 Hosted PASS로 취급하지 않는다. 최초 등록·변경·Republish는 전체 검증, 같은 세대의 추가 슬롯은 경량 검증이며 5분 배정은 최근 기록을 재사용한다.

## 머지된 레거시 배정 정리

예전 팀 inbox 배정의 작업 PR이 머지됐지만 메시지가 `started`로 남아 Cloud 슬롯 교체가 막힐 때 사용한다. 감독이 원래 전용 PR 번호와 배정 키를 대조하고 최신 `origin/develop`에 통합 근거를 확인한다.

```powershell
git fetch origin develop
python -B -X utf8 scripts/codex_cloud_supervisor.py reconcile-merged-assignment --slot S<N> --task-key <키> --pr <번호>
```

명령은 같은 저장소의 `develop` 대상 PR 상태, 원래 배정 메시지에 명시된 브랜치, 머지 SHA의 조상 관계, 원격 브랜치의 후속 변경 여부를 검증한다. 성공 근거는 Cloud 장부에 별도로 남고, 팀 inbox에는 기존 작업자의 원래 응답 상태가 보존된다. 슬롯에 활성·보류 Cloud 배정이 있으면 기존 점유 게이트가 계속 적용된다.

## 유휴 슬롯 순차 교체

같은 환경을 다시 진단할 때는 `provision <검증-키> --slot S<N> --full`을 사용한다. 슬롯 연결 없이 전체 검증을 기록하려면 후속 `attest`에 `--verification-only`를 전달한다. 새 세션의 실제 환경 근거에는 공식 원격 메타데이터 또는 Cloud VM에서 확인한 `CF_CLOUD_PROFILE`과 `CF_CLOUD_REVISION` 두 표식이 필요하다. 상태의 `environment_match`는 `MATCH`, `MISMATCH`, `UNKNOWN`, `REVISION_MISMATCH`를 구분한다.

1. 동일 Environment의 Republish는 새 `CF_CLOUD_REVISION`과 함께 `approve --republish --revision <새값>`을 적용한다. 플러그인 버전 조합은 `--plugin-set`으로 변경을 기록할 수 있다. 이전 세대의 확인 결과와 작업자는 이력에 남는다.
2. 전체 검증용 작업자를 먼저 attest한다. 슬롯에 진행 중인 작업이나 다른 확인되지 않은 점유가 있으면 환경 검증 결과만 저장한다.
3. 실제 Cloud 유휴 상태, 활성 배정, 열린 PR·브랜치와 대기 결과를 확인한다. 해당 슬롯이 유휴로 확인되면 검증용 세션을 이전과 같은 키로 다시 attest하여 첫 슬롯에 연결하거나 한 슬롯씩 새로 만든다.

   ```powershell
   python -B -X utf8 scripts/codex_cloud_supervisor.py replace-idle probe-s2 --slot S2 --idle-confirmed
   python -B -X utf8 scripts/codex_cloud_supervisor.py attest '<로컬-근거-파일>' --key probe-s2 --idle-confirmed
   ```

4. 진행 중인 세션의 기존 배정은 작업 완료 또는 소유자 인계까지 보존한다. UNKNOWN·WAITING·활성 슬롯은 교체와 새 배정을 보류한다. 이미 접수한 기존 배정의 수신 확인과 PR 감시는 계속한다.

## 기존 5분 작업 안전 전환과 롤백

운영 적용이 승인되면 현황의 1분 PR 감시, 5분 배정, Claude 감독 소유권, 예약 `IgnoreNew`와 현재 실행을 확인한다. 기존 대기열, active·held·sent 장부, PR 감시 설정과 결과 디렉터리를 같은 경로에서 사용한다. 후속 예약을 전환하기 전에 읽기 전용 실행으로 계획을 대조한다.

```powershell
python -B -X utf8 scripts/codex_cloud_dispatch.py --repo-root '<운영-저장소>' --runtime-dir '<기존-운영-경로>' --dry-run
```

기존 5분 실행을 중지한 뒤 진행 중인 **로컬 배정기**가 발송을 마쳤는지 확인한다. 기존 5분 작업의 실행 동작만 `--scheduled`를 포함한 저장소 실행으로 전환한다. 저장소 PR 감시 도구를 기존 예약에서 호출할 경우 `--auto-rebase --scheduled`를 사용하고 현재 작업 주기와 기존 gate를 먼저 대조한다. 같은 목적의 트리거를 추가하지 않는다. 승인된 1분 PR 감시와 이슈 정리의 기존 등록을 유지한다. `stop`과 `resume`은 DB의 신규 배정 게이트를 변경한다. 예약 작업 자체를 비활성화하거나 다시 활성화하려면 기존 등록을 확인하고 운영자가 승인한 모드에 따라 동일 작업을 전환한다.

SQLite는 기존 감독 등록·메시지·배정 테이블을 유지하면서 환경 프로필, 작업자, 검증 시도 테이블을 추가한다. 상태·조회는 SQLite 읽기 전용 모드를 사용한다. 슬롯 등록을 되돌릴 때 장부나 세션을 지우지 말고 승인된 이전 구성을 다시 선택하고 Environment 접근 및 증거를 재확인한다. 실행기 롤백이 필요하면 신규 배정을 보류하고 로컬 실행 종료 및 미확정 결과를 대조한 뒤 기존 5분 작업의 동작만 복원한다. 이전 실행기는 새 환경 게이트를 읽지 않으므로 승인된 환경과 호환되는 작업자만 기존 대기열에서 활성화한 뒤 재개한다.
