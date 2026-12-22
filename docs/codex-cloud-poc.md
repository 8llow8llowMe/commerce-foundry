# Codex Cloud 실행 PoC

Epic [#1007](https://github.com/8llow8llowMe/commerce-foundry/issues/1007) / 검증 [#1008](https://github.com/8llow8llowMe/commerce-foundry/issues/1008). 최초 실측일은 2026-12-03~04 KST이며 아래에 후속 실측을 함께 기록한다.

## 설치 버전별 확인 방법

설치한 실행 파일에서 `codex --version`, `codex --help`, `codex resume --help`를 확인한다. 기본 도움말의 `--cloud`·`--env`와 재개 도움말의 `--cloud`는 대화형 Cloud 실행 표면을 확인하는 근거다. 도움말과 로그인 상태 조회는 실제 환경 선택이나 인증된 Cloud 실행 성공의 근거로 사용하지 않는다. [대화형 Cloud 지원 변경](https://github.com/openai/codex/pull/65063)

대화형 배정은 [운영 절차](codex-team-cloud-runbook.md#대화형-cloud-배정과-추적)를 따른다. `/status`의 세션 UUID는 `resume --cloud`에 사용한다. 검토할 결과 diff는 해당 대화에서 회수해 배정 기준 SHA와 대조한다. [검토한 Cloud 결과 가져오기](codex-team-cloud-runbook.md#검토한-cloud-결과-가져오기)

`codex cloud` 하위 명령과 `codex apply`는 구형 Task 표면이다. 구형 CLI 기록은 `scripts/codex_cloud_cli.py --legacy`로 확인한다. 기본 진단은 현재 Native Cloud 명령의 도움말을 읽는다. 현재 대화형 CLI에서 이 명령을 지원하는지는 설치 버전에 따라 다르다. [구형 Cloud 명령 제거 변경](https://github.com/openai/codex/pull/65173)

| 검증한 실행 파일 | 대화형 도움말 | 구형 명령 도움말 |
| --- | --- | --- |
| Windows [정식 0.174.0](https://github.com/openai/codex/releases/tag/rust-v0.174.0) | 시작의 `--cloud`·`--env`, 재개의 `--cloud`를 확인했다. | `codex cloud --help`의 `exec`, `list`, `status`, `diff`, `apply`와 `codex apply --help`의 `TASK_ID`를 확인했다. |
| WSL2 Linux [0.175.0-alpha.28](https://github.com/openai/codex/releases/tag/rust-v0.175.0-alpha.28) | 임시 실행 파일에서 공식 배포본 SHA-256을 대조했다. 시작의 `--cloud`·`--env`와 재개의 `--cloud`를 확인했다. | `codex cloud --help`와 `codex apply --help`가 각각 알 수 없는 하위 명령으로 종료됐다. 두 종료 코드는 2였다. |

알파 실행 파일은 버전과 도움말만 검증했다. WSL2 정식 0.174.0의 실제 Cloud 시작에서는 자격 증명 만료를 관측했다. Windows 대화형 실행에서는 원격 작업 도중 로컬 CLI를 종료한 뒤 같은 세션에서 작업 완료를 확인했고, 회수한 결과를 격리 워크트리에 적용했다. 계정의 수치 한도는 확인되지 않았다. [원격 작업 지속 검증](https://github.com/8llow8llowMe/commerce-foundry/issues/1014) · [결과 회수·적용 검증](https://github.com/8llow8llowMe/commerce-foundry/pull/1123)

## 초기 실측 결과

| 표면 | 상태 | 확인 내용 |
| --- | --- | --- |
| Windows CLI 및 인증 | VERIFIED | Windows 11 Pro의 Codex CLI 0.173.0에서 `codex login status`가 ChatGPT 로그인을 반환했다. |
| Cloud 작업 조회 | VERIFIED | `codex cloud list --limit 5 --json`은 12월 3일과 4일 모두 정상 종료했다. `tasks`와 `cursor`가 반환됐고 조회 결과는 0건이었다. 작업별 상태 필드와 페이지 이동은 미검증이다. |
| 실행 환경 선택 | BLOCKED | 12월 3일 공식 `codex cloud`의 새 작업 화면에 `Env: none`이 표시됐고 이 저장소에서 사용할 환경을 확인하지 못했다. 12월 4일 공식 웹 화면도 브라우저 연결 제한으로 확인할 수 없었다. 작업 목록 0건만으로 승인 환경의 부재를 판단하지 않는다. |
| Multi Backend | EXPERIMENTAL | `features.tui_multi_backend`는 설치본에서 `under development`다. 12월 3일 플래그를 켜면 기존 공용 서버가 설정 불일치를 알렸다. 12월 4일 설정 목록은 이미 활성 상태를 표시했다. 별도 `--no-daemon` TUI를 실행했으나 Windows에서 Cloud 전환은 확인하지 못했다. 공식 안내는 적격 macOS·Linux 세션을 대상으로 한다. WSL2에서 Linux 실행을 확인했다. 확인한 Ubuntu의 PATH는 Windows npm의 Codex 실행 경로를 반환했고 Herdr는 찾지 못했다. 네이티브 Linux Codex·Herdr 조합의 Cloud 전환은 미검증이다. |
| 제출과 결과 CLI | DOCUMENTED | 설치본 도움말에 `cloud exec --env`, `--branch`, `--attempts`와 `cloud status`, `cloud diff`, `cloud apply`가 있다. 실행 환경 선택 차단으로 Task ID, 실제 checkout, Cloud 빌드·테스트, diff 및 적용은 미검증이다. |
| Local App Server | VERIFIED | 임시 stdio 프로세스의 `initialize`와 `thread/list`가 응답했다. 설치본 스키마의 `ThreadResume`, `TurnSteer`, `TurnInterrupt`를 확인했다. |
| 기존 Cloud Task 직접 제어 | 미검증 | 설치본의 공식 `codex cloud` 하위 명령에서 기존 Task의 직접 메시징·중단·재개 명령을 확인하지 못했다. `queue`와 App Server의 로컬 thread 실측을 Cloud Task에 일반화할 수 없다. Cloud UI 후속 작업은 공식 문서에 있다. |
| Cloud 지속·동시성·사용량 | BLOCKED | 이 계정에서 CLI 종료 후 작업 지속, 감독 재시작 후 추적, 동시에 허용되는 작업 수, 구독 사용량 차감을 확인하려면 실제 Task가 필요하다. |

## 정식 CLI 0.174.0 후속 검증

2026-12-04 감독은 Windows PowerShell에서 정식 Codex CLI의 대화형 Cloud 경로로 이 저장소를 열었다. Cloud 작업 공간에서 `origin`과 시작 커밋 `2ec23c4f`를 확인했다. 독립 CLI Cloud 세션 두 개는 병렬로 같은 저장소를 확인하고 완료했다. 앱에 표시된 시험 채팅 한 건에는 별도로 후속 요청을 전달했다. [감독의 #1008 시험 기록](https://github.com/8llow8llowMe/commerce-foundry/issues/1008#issuecomment-7403586102)

정식 CLI로 기존 알파 작업을 전체 ID로 열었다. 당시 정식 CLI 기본 목록에서 그 작업을 찾지 못했으므로 배정 기록에는 확인한 ID와 확인한 결과를 남긴다. 기본 목록에 보이지 않는 작업은 보존한 ID로 확인하며, 조회 실패만 근거로 재배정하지 않는다.

이 결과는 대화형 배정, Cloud checkout, 후속 요청과 결과 수신의 근거다. 매개변수로 지정한 브랜치의 checkout, 비대화형 `cloud exec` 응답 형식과 `status`·`diff`·`apply`, 합성 변경의 Cloud 빌드·테스트와 격리 적용, 계정 사용량·한도는 추가 시험이 필요하다. Cloud에서 로컬 감독으로 직접 메시지를 보낼 수 있는지는 확인되지 않았다. 로컬 감독의 보고 수집은 등록된 GitHub 보고와 PR 관측 경로를 사용한다.

## 읽기 전용 재현

아래 목록은 구형 Task 명령이 제공된 0.173.0·0.174.0의 실측 재현용이다. 현재 배정 전 점검에는 [설치 버전별 확인 방법](#설치-버전별-확인-방법)을 사용한다. 로그에 작업 제목·프롬프트·계정 정보가 포함될 수 있으므로 공개 이슈에는 버전·종료 상태·스키마 키 등 필요한 결과만 기록한다.

```powershell
codex --version
codex login status
codex features list | Select-String '^tui_multi_backend'
codex -c features.tui_multi_backend=true features list | Select-String '^tui_multi_backend'
codex cloud --help
codex cloud exec --help
codex cloud list --help
codex cloud status --help
codex cloud diff --help
codex cloud apply --help
codex cloud list --limit 5 --json
codex queue --help
codex resume --help
codex app-server --help
```

기존 공용 서버가 설정 불일치를 보고하면 그 세션에서 재시작을 취소한다. 독립 TUI 확인이 필요할 때 `codex --no-daemon -c features.tui_multi_backend=true`를 사용한다. 설치 확인과 사용자 세션의 실제 Cloud 전환을 각각 기록한다.

## 2026-12-06 대화형 Cloud 한 슬롯 검증

| 항목 | 관측 결과 |
| --- | --- |
| 시작과 브랜치 | Windows Herdr Core의 독립 시험 터미널에서 Codex 0.174.0 `--cloud`로 시작했다. Cloud Git은 올바른 origin과 SHA `73a730d00e2ec257686daa1489127a3523d6b681`를 반환했다. 초기 로컬 브랜치는 `work`였다. 두 번째 배정에서 원격의 이슈 전용 ref가 같은 SHA이고 Cloud checkout에는 그 로컬 ref가 없음을 확인했다. |
| 접수와 전경 표시 | 한 시험에서 `hc send` 뒤 입력이 편집기에 남아 `hc keys … enter`로 제출했다. 같은 터미널을 Windows Herdr App 0.1.20의 독립 탭에 연결하고 앱이 표시한 전경 pane에서 응답과 `/status`의 Cloud 서버 및 GPT-6.2 Sol high 표시를 대조했다. 별도 `launch` 시험은 초기 프롬프트 전체와 끝 표식을 자동 전달했다. |
| 추적과 재개 | 별도 시험 배정을 임시 팀 DB에 저장했다. `/status`의 Session 탭에서 확인한 전체 UUID를 배정에 연결하고 최초 CLI 종료 코드 0을 확인한 뒤 `resume`으로 같은 대화 및 완료 응답을 다시 열었다. |
| Cloud 검증 | 최초 세션에 합성 문서 한 줄을 추가했다. `sync-agent-skills.py`의 스킬 10개·역할 11개·각 런타임 에이전트 11개 검사가 통과했다. 단위 테스트는 임시 디렉터리 쓰기 제약으로 첫 실행이 실패했다. `/tmp` 쓰기 범위에서 다시 실행해 101개 중 100개 통과, Windows 전용 1개 건너뜀을 확인했다. |
| 격리 적용 | 같은 Cloud 대화에서 `git diff` 바이트와 SHA-256을 회수했다. SHA-256 `74f9a7acf5dbf170aa532a24765537b2e2ccd960385810ccea9154abaf82af33` 일치를 확인했다. 지정 파일과 기준 SHA로 사전검증한 뒤 별도 로컬 워크트리에 적용했다. 재적용이 거부되고 역적용 후 작업 트리가 clean임을 확인했다. |
| 한계 | 기존 `cloud list --json`은 빈 목록을 반환했고 새 세션 UUID에 대한 `cloud status`와 `cloud diff`는 404를 반환했다. WSL Ubuntu PATH의 Windows npm 래퍼는 Node가 없어 시작하지 못했다. 계정 사용량, 동시 슬롯 한도와 원격 GitHub 쓰기는 미측정이다. |

현재 운영은 [대화형 Cloud 배정 절차](codex-team-cloud-runbook.md#대화형-cloud-배정과-추적)를 따른다. [정식 CLI의 Cloud 세션](https://github.com/openai/codex/pull/65063)은 기존 Cloud Task와 다른 식별자를 사용한다. [기존 명령 제거 변경](https://github.com/openai/codex/pull/65173)은 `codex cloud`와 `codex apply`를 제거한다.

## 2026-12-06 결과 가져오기 검증

Codex CLI 0.174.0의 대화형 Cloud 세션 한 개에서 `feature/infra/1016-cloud-result-import`와 기준 SHA `1d6237f90eaf9a0a3eb40e941e315856f0cb1038`를 대조했다. Cloud의 `git diff --check`가 통과했고, `docs/codex-cloud-poc.md` 한 줄 변경의 diff는 SHA-256 `e0be2986e36e9826f38c8bc3fb459b38868b2f44c83332f358e3002073f6f465`와 일치했다. 세션의 관측 UUID를 성공 기록에 연결하고, 깨끗한 detached 워크트리에서 가져오기 명령이 `APPLIED`와 재실행 시 `ALREADY_PRESENT`를 반환함을 확인했다. 실제 대상의 HEAD, 소유 경로, 장부 해시를 대조했다. 시험 종료 후 합성 결과를 역적용해 해당 워크트리를 clean 상태로 돌렸다.

## 2026-12-07 대화형 Cloud 쓰기와 후속 검증

Windows Herdr에서 Codex 0.174.0의 `codex --cloud`로 프로젝트 기본 환경의 한 슬롯을 열었다. Cloud Linux에서 저장소 origin, 작업 브랜치 `work`, 시작 SHA `4019edea7f18c8c0c39b00f2fe78300458d09351`를 확인했다.

| 확인 항목 | 관측 결과 |
| --- | --- |
| 합성 변경과 Cloud 테스트 | 이 문서에 표식 한 줄을 추가했다. `git diff --check`와 `python3 -B -X utf8 scripts/sync-agent-skills.py`가 통과했다. `TMPDIR=/tmp python3 -B -X utf8 -m unittest discover -s scripts -p 'test_codex*.py'`는 122건 중 121건 통과, Windows 전용 1건 건너뜀을 기록했다. |
| 결과 회수와 격리 적용 | 같은 Cloud 세션에서 diff를 회수했다. SHA-256 `4e26f19c5c59b063985c76b8b2b5a2482da3961263f50557ec0f77f74e1e2f4d`와 대상 한 파일을 확인하고 같은 SHA의 별도 로컬 워크트리에 `git apply`로 적용했다. 같은 패치의 두 번째 `git apply --check`는 실패했고 `git apply -R` 뒤 HEAD와 작업 트리는 초기 상태로 돌아왔다. |
| 직접 후속과 GitHub 권한 | 기존 세션에 고유 표식을 담은 후속을 보냈다. Cloud 작업자가 같은 세션에서 응답하고 저장소 이슈에 댓글을 작성했다. 최초 CLI를 종료한 뒤 `codex resume --cloud`에서 같은 후속과 응답을 열었다. [Cloud가 작성한 댓글](https://github.com/8llow8llowMe/commerce-foundry/issues/1015#issuecomment-7459778909) |
| 기존 Task CLI와 사용량 | `codex cloud list --limit 10 --json`은 0건을 반환했다. `codex cloud`의 환경 선택기에는 전역 항목만 표시됐다. 대화형 세션의 `/status`는 `Server: Cloud`와 `Limits: data not available yet`를 표시했다. 기존 Task 제출·상태·diff·적용과 계정 한도는 승인 환경 및 한도 확인 뒤 검증한다. |

## Cloud 작업자에 설치된 CLI의 읽기 경계

#1008 작업자의 Linux 셸에서 PATH는 `/opt/codex/bin/codex`의 `0.172.0-alpha.2`를 선택했다. [#1177 실측](https://github.com/8llow8llowMe/commerce-foundry/pull/1177)의 Windows 정식 `0.174.0` 결과는 같은 비교표에 별도로 남긴다.

| 확인 항목 | #1008 Linux에서 확인한 범위 | 기존 대화형 Cloud 근거 |
| --- | --- | --- |
| 버전·도움말 | `command -v codex`, `codex --version`, `codex --help`, `codex resume --help`가 정상 종료했다. 기본 도움말에 `--cloud`·`--env`, 재개 도움말에 `--cloud`가 없었다. | Windows `0.174.0`에서 해당 옵션을 확인했다. |
| 로그인 상태 | `codex login status`가 `Logged in using ChatGPT`와 종료 코드 `0`을 반환했다. 대상 세션의 권한은 미확인이다. | 세션 열람은 대상 대화가 열린 결과로 확인한다. |
| 세션 조회 | `codex agents --help`에서 세션 탐색 안내를 확인했다. `codex agents --cloud`는 `unexpected argument '--cloud' found`와 종료 코드 `2`를 반환했다. 원격 목록 조회에는 도달하지 않았다. | `codex agents --cloud`는 대화형 Cloud 백엔드를 선택하는 공식 구문이다. 이번 작업에서 목록의 내용과 범위는 미확인이다. [공식 CLI 변경](https://github.com/openai/codex/pull/65063) |
| 기존 세션 재접속 | 프롬프트 없이 호출한 `codex resume --cloud`도 같은 오류와 종료 코드 `2`를 반환했다. 원격 연결에는 도달하지 않았다. | `codex resume --cloud`에서 같은 Cloud 대화의 후속과 응답을 확인했다. 이미 장부에 기록한 전체 UUID가 있으면 `codex resume --cloud <SESSION_UUID>`로 대상을 지정할 수 있다. 기본 선택기에 일부 작업이 보이지 않았던 기록은 위 정식 CLI 후속 검증에 남겼다. |
| 현재 배정 | #1008 전용 워크트리에서 `git remote get-url origin`, `git branch --show-current`, `git rev-parse HEAD`로 checkout을 확인했다. 이전 Cloud 대화의 `/status`와 배정 전문은 열지 못했다. | 열린 대화의 `/status`에서 Cloud 서버 및 세션 UUID를 확인하고, 감독 장부의 배정 키·전용 브랜치·기준 SHA와 대조한다. |
| diff | #1008 워크트리에서 `git diff --stat`와 `git diff --check`를 실행했다. 이전 Cloud 세션의 diff는 다시 회수하지 못했다. | #1177은 같은 대화에서 확인한 Git diff를 회수하고 해시를 대조했다. [결과 가져오기 절차](codex-team-cloud-runbook.md#검토한-cloud-결과-가져오기) |

재검증에는 `codex --version`, `codex --help`, `codex resume --help`에서 대화형 Cloud 옵션을 확인한 설치본과 기존 세션 읽기 권한이 필요하다. 확인된 대화에서 새 프롬프트 없이 `/status`와 기존 배정 전문을 읽고, 남아 있는 Git 결과를 배정 기준 SHA와 대조한다. 이번 점검에서 신규 작업 제출·사용량 측정은 수행하지 않았다.

## 2026-12-16 기존 세션 목록의 읽기 검증

Windows 정식 Codex CLI 0.178.0에서 확인했다.

| 확인 항목 | 관측 결과 |
| --- | --- |
| 세션 목록 | `codex agents --cloud --no-daemon`이 현재 프로젝트의 Cloud 세션 제목과 상태를 표시했다. 처음에는 10개까지 보이고 나머지는 `Show more` 아래에 있었다. 목록 폭이 고정돼 긴 제목은 잘렸고 세션 ID는 표시되지 않았다. |
| 창 없는 조회 | 숨긴 콘솔에서 실행하고 화면 버퍼를 읽어 같은 목록을 얻었다. 세션에 키나 메시지를 보내지 않았다. [스크립트](../.agents/skills/cloud-supervisor/scripts/list-sessions.ps1) |
| 비대화형 후속 | `codex exec resume --help`에 `--cloud`가 있고 대상은 세션 UUID 또는 이름이다. 실제 전송은 실행하지 않아 미확인이다. |
| 구형 Task CLI | `codex cloud`는 `unrecognized subcommand`를 반환했다. |

## 2026-12-08 계정 사용량의 읽기 검증

Windows 정식 Codex CLI 0.174.0에서 별도 `codex app-server --listen stdio://` 프로세스를 시작했다. `initialize` 응답을 받은 뒤 `initialized` 알림과 `account/rateLimits/read` 요청을 보냈다. 이 조회는 새 Cloud 작업을 제출하지 않고, 현재 인증된 계정의 사용량을 조회했다. [공식 App Server 계정 사용량 문서](https://github.com/openai/codex/blob/main/codex-rs/app-server/README.md#provider-spend-in-account-usage-reads)

| 확인 항목 | 관측 결과 |
| --- | --- |
| 계정 사용량 | `rateLimitsByLimitId`의 `codex` 버킷에서 10,080분 창과 `usedPercent`를 받았다. `ordinaryUsageAllowed`는 조회 시점에 `true`였다. 계정 ID와 사용 비율 원문은 공개 저장소에 기록하지 않는다. |
| Cloud 동시 실행 한도 | 응답에는 Cloud 전용 버킷이나 동시 슬롯 상한이 표시되지 않았다. 계정 사용률은 명시된 창의 사용량으로만 해석한다. #1020의 2·4·6 슬롯 확장 기준은 미확인 상태다. |
| 기존 Task CLI | `codex cloud list --limit 10 --json`은 `tasks` 0건을 반환했다. `codex cloud`의 `o` 환경 선택에는 `All Environments (Global)`만 표시됐다. `cloud exec`가 요구하는 저장소 연결 환경 ID는 확인되지 않아 제출과 해당 Task의 상태·diff·적용은 보류한다. |
| WSL 정식 CLI | Linux용 0.174.0 공식 릴리스 아카이브의 SHA-256을 확인하고 WSL2에서 실행했다. `login status`는 로그인됨으로 표시했지만, `cloud list --limit 1 --json`의 서버 요청은 인증 토큰 파싱 오류로 HTTP 401을 반환했다. |

Cloud에 실제로 남는 작업 수와 동시 실행 상한을 확인하려면 저장소에 연결된 승인 Cloud 환경과 그 작업공간에 적용되는 한도 근거가 필요하다. 조회한 계정 사용률과 기존 단일 슬롯 검증 증거를 별도로 기록한다.

## 기존 Cloud Task CLI의 합성 변경 검증 절차

아래는 구형 Task 표면을 확인하기 위한 PoC 계획 기록이다. 승인된 대화형 Cloud 작업의 운영에는 [Cloud 배정 절차](codex-team-cloud-runbook.md#대화형-cloud-배정과-추적)와 [결과 가져오기](codex-team-cloud-runbook.md#검토한-cloud-결과-가져오기)를 사용한다.

1. 공식 Cloud UI에서 `8llow8llowMe/commerce-foundry`를 연결한 환경을 확인한다. 환경이 없으면 해당 작업공간에서 환경 생성·게시 또는 GitHub 연결 권한을 가진 사람이 승인한다. PoC에는 저장소의 공개 소스와 합성 파일만 사용하며 운영 VAULT, 실계정 자격증명, 사내 네트워크는 사용하지 않는다.
2. 원격에 있는 PoC 기준 브랜치와 기대 시작 SHA를 기록한다. CLI 도움말에서 `--branch`를 확인한 버전에서 `codex cloud exec --env $environmentId --branch $branch $prompt`를 1회 실행한다. 프롬프트에는 아래 시험을 지정하고 PR·push는 감독에게 남긴다.
3. Task에 실제 Git 시작 SHA, 실행 OS, 파일 변경 및 테스트 종료 코드를 보고하도록 요청한다. 합성 문서 또는 테스트 한 파일을 변경한 뒤 `python -B -X utf8 -m unittest discover -s scripts -p 'test_codex*.py'`를 VM에서 실행한다. 목록에 나타난 ID와 CLI 출력 ID를 검증한다. 출력이 불명확하면 해당 환경의 목록에서 먼저 일치하는 작업을 찾고 자동 재제출을 보류한다.
4. 제출 명령 종료 뒤 같은 Task를 `codex cloud list --env $environmentId --limit 5 --json`과 `codex cloud status $taskId`로 조회한다. 상태·작업 ID·완료 상태 및 관측한 사용량을 기록한다. 실제 진행을 확인할 수 없으면 UNKNOWN으로 남긴다.
5. `codex cloud diff $taskId`로 경로와 내용을 검토한다. 로컬에서는 동일 기준 SHA를 가리키는 깨끗한 별도 worktree에만 적용한다. diff가 예상 범위를 충족하는지, 적용 후 변경 경로·검증·해시가 기대 결과와 맞는지 감독이 확인한다. 같은 결과의 재적용, dirty 경로, 다른 작업 트리 적용은 건너뛴다.
6. 실제 Cloud 편집·테스트·상태 재조회·결과 수집을 모두 확인한 뒤 #1008의 완료 기준을 갱신한다. Herdr pane 메시징은 [#1009](https://github.com/8llow8llowMe/commerce-foundry/issues/1009)에서 별도로 실측하고, 실행 계약은 [#1010](https://github.com/8llow8llowMe/commerce-foundry/issues/1010)에서 확정한다.

## 결과 patch의 오프라인 사전 검증

공식 경로로 확인한 Task ID와 검토할 unified diff를 확보한 뒤, 해당 작업 브랜치와 정확한 배정 SHA의 연결 워크트리에서 사전 검증할 수 있다.

```powershell
python -B -X utf8 scripts/codex_cloud_result.py --worktree <검증-워크트리> --base <배정-기준-SHA> --task <확인한-Task-ID> --patch <검토한-로컬-diff> --owned-path <정확한-소유-경로>
```

소유 파일이 여러 개면 `--owned-path`를 반복한다. 사전 검증은 동일 Git 공용 디렉터리와 배정 저장소, 비교 기준 SHA, clean 상태를 확인한 뒤 임시 인덱스와 객체 디렉터리를 사용한다. 원본 워크트리, 실제 인덱스, 브랜치, 팀 상태는 읽기만 한다. 결과에는 patch SHA-256, 기준 SHA, Task ID와 확인한 변경 경로를 남긴다.

`READY`는 임시 인덱스에서 해당 patch의 적용이 가능했다는 의미다. `ALREADY_PRESENT`는 기준 SHA에 변경이 이미 있어 같은 patch의 역방향만 적용할 수 있었다는 뜻이다. `CONFLICT`는 검토 대기이며, 입력 경로·저장소·기준이 다르거나 소유 경계를 벗어나도 명령은 실패한다. 이 단계에서는 Cloud 응답의 출처 확인과 실제 파일 적용을 수행하지 않는다.

## Cloud Task 장부의 오프라인 기록

등록된 감독은 기존 팀 SQLite에 배정 키·이슈·슬롯·기준 SHA를 기록하고, 확인한 Task ID와 마지막 관측을 이어 저장한다. 명령은 등록된 감독의 `CODEX_THREAD_ID`가 있는 세션에서 실행한다.

```powershell
python -B -X utf8 scripts/codex_cloud_task_state.py reserve cf-1014-a --issue 1014 --slot S1 --base <배정-기준-SHA>
python -B -X utf8 scripts/codex_cloud_task_state.py observe cf-1014-a UNKNOWN
python -B -X utf8 scripts/codex_cloud_task_state.py observe cf-1014-a RUNNING --task-id <확인한-Task-ID>
python -B -X utf8 scripts/codex_cloud_task_state.py list --attempt cf-1014-a
```

`RESERVED`, `UNKNOWN`, `ACCEPTED`, `RUNNING`은 Cloud 장부에서 이슈와 슬롯을 점유한다. 응답을 잃으면 `UNKNOWN`을 기록하고, 확인한 Task ID로 상태를 대조한다. 재시작 뒤에도 조회 결과와 중복 제한이 유지된다. `UNKNOWN`에서도 마지막 확인 상태를 보존한다. 같은 시도 키를 다시 예약하면 저장된 행을 반환하므로 제출 여부는 공식 기록에서 별도로 대조한다. 공식 제출 기록에서 Task가 생성되지 않았음을 명시적으로 확인한 감독은 `release-unsubmitted <시도-키> --evidence <확인-근거>`로 예약을 해제한다. 빈 기본 목록이나 단순한 시간 초과를 미생성 근거로 사용하지 않는다. Task ID 또는 확인 상태가 있는 예약은 이 경로에서 해제할 수 없다. Task ID를 바꾸거나 확인한 종료 상태를 다시 열 수 없다. 확인된 Task에 대해 `SUCCEEDED`, `FAILED`, `CANCELLED`, `EXPIRED`를 기록하면 장부의 이슈와 슬롯이 해제된다. 종료 뒤 새 배정은 새 시도 키로 기록한다.

기존 `reserve`와 `observe --task-id`는 이전 Cloud Task 관측을 저장한다. 대화형 Cloud에서는 `launch`, `observe --thread-id`, `list`, `resume`을 사용한다.

## 출처

- [Codex 개발자 명령과 TUI 전환](https://learn.chatgpt.com/docs/developer-commands)
- [Codex Cloud 환경](https://learn.chatgpt.com/docs/environments/cloud-environments)
- [Codex Cloud 후속 작업](https://learn.chatgpt.com/docs/cloud)
- [Codex App Server](https://learn.chatgpt.com/docs/app-server)
