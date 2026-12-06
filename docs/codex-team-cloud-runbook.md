# 하이브리드 개발 운영 절차

Windows·WSL·Herdr를 사용하는 운영자는 [실행 계약](codex-team-cloud.md)의 지원 범위와 [Cloud 검증 기록](codex-cloud-poc.md)의 실제 관측 결과를 먼저 확인한다. 아래 절차는 기존 Local 운용과 확인된 Cloud 대화형·GitHub 보고를 다룬다.

## 환경 확인과 배정

1. 실행 PC와 터미널 호스트, `codex --version`, `gh auth status`에서 확인한 인증 상태를 기록한다. Windows와 WSL의 `Get-Command` 또는 `command -v` 결과를 구분하고, WSL이 Windows 실행 파일을 가리키면 Linux 네이티브 실행으로 기록하지 않는다.
2. Herdr App/Core·`hc`와 별도 TUI의 설치 여부, 검증에 쓸 pane을 각각 확인한다. [전경 전달과 Herdr 범위](codex-live-routing.md)에서 해당 인터페이스의 명령과 권한을 확인한다.
3. Local 작업은 [팀 등록·인계](codex-team.md) 절차를 쓴다. Cloud 작업은 승인된 환경과 GitHub 작성 권한을 확인하고 [작업자 배정 규칙](codex-cloud-worker.md)에 따라 저장소, 이슈, 기준 SHA, 전용 브랜치, 배정 키, 모델·추론 수준을 기록한다.
4. 공개 로그에는 합성 데이터와 필요한 SHA·검증 결과만 남긴다. 토큰·PG 정보·고객정보·원본 세션 환경은 CLI 출력이나 GitHub 보고에 포함하지 않는다.

## 대화형 Cloud 배정과 추적

1. 등록된 감독 세션의 대화형 터미널에서 전용 브랜치 워크트리를 연다. 그 브랜치와 배정 SHA를 원격에 게시한다. 배정 전문에는 소유 경로·작업 상세·완료 기준을 적는다.
2. 승인된 저장 Cloud 환경 ID로 `launch`를 실행한다. 승인 환경이 현재 프로젝트 기본값이면 `--env` 대신 `--project-default`를 명시한다. CLI는 로컬 브랜치·HEAD·원격 ref를 확인하고 배정 전문을 `codex --cloud` 초기 프롬프트로 전달한다. Cloud checkout의 실제 브랜치·SHA는 작업자가 구현 전에 확인한다.
3. 첫 응답에서 배정 전문 끝 표식과 실제 checkout을 대조한다. Cloud TUI의 `/status`에서 서버·모델·추론 수준 및 Session 탭의 전체 ID를 확인한다. 창을 닫은 뒤에도 감독은 같은 팀 DB의 배정 키에 확인한 세션 ID를 연결할 수 있다.

`launch`는 작업 전문을 첫 입력으로 바로 제출한다. 승인 환경의 기본 설정을 사용할 신규 작업에 적용한다. 복잡한 작업과 재배정은 [모델 확인 절차](codex-cloud-worker.md#감독이-배정할-때)에 따라 별도로 Cloud를 열고 `/model`과 `/status`에서 GPT-6.2 Sol high 적용을 확인한 뒤 배정 전문을 보낸다.

```powershell
python -B -X utf8 scripts/codex_cloud_task_state.py launch cf-123-a --issue 123 --slot S1 --base <SHA> --branch feature/infra/123-example --env <ENV_ID> --message-file <배정전문>
python -B -X utf8 scripts/codex_cloud_task_state.py observe cf-123-a ACCEPTED --thread-id <SESSION_UUID>
python -B -X utf8 scripts/codex_cloud_task_state.py list --attempt cf-123-a
python -B -X utf8 scripts/codex_cloud_task_state.py resume cf-123-a
```

`launch` 직전 배정을 `UNKNOWN`으로 기록한다. CLI 종료와 타임아웃은 작업 상태의 근거로 사용하지 않는다. 같은 키는 재실행할 수 없고 같은 이슈나 슬롯은 활성 기록이 있는 동안 점유된다. 확인된 작업 상태만 `observe`에 기록한다. `resume`은 저장한 전체 ID로 대화를 다시 연다. 세션 미생성을 확인할 수 있을 때만 `release-unsubmitted`로 슬롯을 해제한다.

## 감독 인수와 재개

1. 새 감독은 기존 팀 DB, `status`, `inbox supervisor --all`에서 등록과 미완료 배정, 마지막 접수 및 후속 항목을 확인한다.
2. 사용자가 지정한 채팅에서만 감독 역할을 인수한다. 명시적 인수 이후 보존된 배정 키와 기존 Local thread, 대화형 Cloud 세션 ID 또는 기존 Cloud Task ID를 대조한다.
3. 열린 PR과 작업 소유권을 확인한다. 이전 실행의 응답이 불명확하면 현재 저장소를 먼저 조회하고 동일 배정의 추가 실행을 보류한다. Local 전환은 기존 Cloud 작업의 유효 상태와 범위를 확인한 뒤 명시적으로 선택한다.

## 검토한 Cloud 결과 가져오기

1. 장부에 저장한 전체 UUID를 대조해 `resume <배정키>`로 완료 응답을 확인한다. 같은 Cloud 대화에서 실제 Git origin·전용 브랜치·HEAD를 확인하고 diff와 SHA-256을 회수한다. 새 파일이 있다면 Cloud에서 결과로 인계할 파일을 모두 검토·스테이징하고 `git diff --cached --binary --full-index HEAD`로 한 번에 회수한다.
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
| 권한 또는 사용량 차단 | 실행 위치와 오류를 요약해 감독 inbox에 남긴다. 환경·권한이 확인되거나 승인된 Local 전환을 선택할 때까지 배정을 보류한다. |
| Cloud 결과가 오래됐거나 충돌 | 확인한 세션·배정 SHA·소유 경로를 대조한다. 결과는 해당 배정 기준에만 적용하며 충돌은 감독 검토에 남긴다. |
| 자동화 비활성화 | 새 배정을 멈추고 예약 작업의 현재 실행을 확인한다. 기존 팀 DB와 요청·응답 불명 기록을 보존하면서 [롤백 절차](codex-team-cloud.md#권한과-운영-중지)를 따른다. |

## 단일 슬롯 로컬 리허설

`python -B -X utf8 -m unittest discover -s scripts -p 'test_codex_hybrid_rehearsal.py'`로 격리 Git·SQLite에서 한 슬롯의 종단 흐름을 실행한다. 고정 GitHub 응답으로 같은 PR HEAD의 CI 실패 후 성공을 관측한다. 새 감독이 Cloud 세션 ID와 응답 불명 상태를 인수한 뒤 완료 기록을 확인하면, 검토한 diff를 별도 detached 워크트리에 스테이징하고 재실행을 확인한다. 소스 HEAD, 기존 Local 수신 기록, 중복 인계 차단 및 결과 검토를 위한 명시적 Local 배정을 함께 검증한다. 테스트에서 쓰는 저장소·장부·GitHub 응답은 fixture다.

## 운영 슬롯 확장 기준

한 슬롯에서 실제 세션 ID·저장소·기준 SHA, Cloud에서 실행한 검증, 게시 PR의 HEAD와 해당 커밋의 CI, 감독 인수 뒤의 결과 회수·적용, 충돌이 없는 명시적 Local 전환을 기록한다. 계정의 실제 한도나 정책을 확인할 수 없으면 검증된 한 슬롯 범위로 운영한다. 확인한 가용 범위에서 2·4·6 슬롯을 순서대로 검증하고, 각 단계에서 중복 배정·재개·실패 후속·사용량을 대조한다.

2026-12-06 단일 슬롯 실측에서 Cloud 작업자가 [PR #1115](https://github.com/8llow8llowMe/commerce-foundry/pull/1115)를 게시했고 문서 검증과 GitHub label 체크가 통과했다. 새 감독이 같은 세션을 재개해 게시한 커밋 `bbbce5b786132d5e00e12750a4c513726b4e1070`의 diff를 회수했다. 기준 SHA `322a6b958f30e771de6934d8908df327b53c06d2`의 격리 워크트리에 적용해 Git 트리가 게시 커밋과 같고 재실행이 `ALREADY_PRESENT`를 반환함을 확인했다. 감독 inbox에서 사용자 머지를 관측하고, 같은 시험 장부에서 명시적 Local 전환과 수신을 확인했다. 실제 계정 한도는 확인되지 않았다.

Cloud 실측과 계정·확장 판단은 [#1020](https://github.com/8llow8llowMe/commerce-foundry/issues/1020)에 기록한다. 이 결과를 운영 절차와 대조하는 작업은 [#1021](https://github.com/8llow8llowMe/commerce-foundry/issues/1021)에서 추적한다.
