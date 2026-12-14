# 감독 inbox와 PR 감시

## 공개 인터페이스 확인

설치된 `codex-cli 0.172.0`에서 `codex features list`와 `codex app-server generate-json-schema --out <임시 경로>`를 확인했다. `agent_message_board`와 `wake_on_agent_messages`는 개발 중 기능으로 표시되며, 기본 프로토콜 스키마와 공개 TUI 설정에서 프로젝트 메시지 패널과 원문 펼치기를 연결하는 인터페이스를 찾지 못했다. 기본 TUI의 `turn/start`는 새 턴을 시작하고, `turn/steer`는 진행 중인 턴에 입력을 추가한다. 이 두 동작은 기존 긴급 전달에 사용한다. [App Server 문서](https://learn.chatgpt.com/docs/app-server), [TUI 설정 문서](https://learn.chatgpt.com/docs/config-file/config-advanced)

## 동작과 검증 기준

- #743의 팀 SQLite와 역할 소유권을 사용한다. 감독에게 보낸 일반 보고는 전경 실행 여부와 관계없이 보관한다. 보관한 원문과 키로 같은 이벤트를 다시 저장하면 기존 메시지 ID를 반환한다.
- 별도 터미널에서 등록된 감독의 inbox를 열어 발신자, 이슈·작업, 현지 시각, 첫 줄 요약과 읽지 않은 수를 본다. 번호로 원문을 열면 역할에 읽은 시각을 기록한다. 수신·착수·완료는 기존 ack 명령에서 각각 기록한다.
- 작업 진행을 막는 결정 요청에는 `--live --event-key`를 명시한다. 같은 이벤트 키로 명령을 반복해도 추가 전달하지 않는다. App Server 응답이 불확실하면 기존 inbox에서 원문을 확인한다. 팀 메시지는 사용자 승인이나 권한 확대의 근거가 될 수 없다.
- 10분 PR 감시의 등록 브랜치와 시작 범위를 입력으로 받는다. 열린 PR과 CI 완료는 보관하고, 충돌·CI 실패·머지는 감독이 처리할 후속 항목으로 남긴다. 기존 작업자 배정, PR 검증, CI 수정과 사용자 머지 후 정리의 실행 경로를 유지한다.
- Windows에서는 격리된 팀 DB로 여러 프로세스의 보고, 원문 펼치기, 재접속과 ack를 확인한다. PR 감시의 관측·중복 처리와 후속 신호는 GitHub 응답을 고정해 검증한다.

## 운영 명령

별도 PowerShell에서 등록된 감독의 세션 UUID로 연다. `status`의 `members`에서 현재 감독 UUID를 확인할 수 있다. 이 UUID는 외부 사용자를 인증하는 비밀키가 아니며 팀 DB에 접근할 수 있는 로컬 사용자 환경을 전제로 한다.

```powershell
python -B -X utf8 scripts/codex_team.py view --thread <감독-세션-UUID>
python -B -X utf8 scripts/codex_team.py view --thread <감독-세션-UUID> --actions
```

번호를 입력하고 Enter를 누르면 원문을 펼친다. Enter로 목록에 돌아온다. `n`·`p`는 다음·이전 쪽, 목록에서 Enter는 최신 쪽 새로고침, `q`는 종료다. 여러 줄 보고의 첫 번째 비어 있지 않은 줄이 미리보기에 표시된다. 목록과 JSON 조회는 읽음 시각을 변경하지 않는다. 원문을 펼쳐도 수신·착수·완료는 기존 `ack` 명령으로 기록한다. 콘솔 제어문자는 이스케이프해서 표시하며 SQLite와 JSON에는 원문을 보존한다.

작업자 세션은 일반 보고를 다음과 같이 저장한다. `--work-key`를 생략하면 미완료 배정의 task key를 사용한다. 해당 이슈가 다르거나 이미 배정을 완료했다면 명시한다. 같은 이벤트를 재시도하는 발신자는 동일한 `--event-key`를 사용한다. 이 키는 발신·수신 역할 쌍에 귀속되며 같은 키를 반복하면 최초 원문을 보존한다.

```powershell
python -B -X utf8 scripts/codex_team.py send supervisor --from-role S1 --work-key '#777' --event-key '777/검증/1' --message '대상 검증 완료'
python -B -X utf8 scripts/codex_team.py send supervisor --from-role S1 --work-key '#777' --event-key '777/결정/1' --live --message-file D:/blocking-question.txt
```

`held`는 inbox에 보관된 상태다. 기존 감독 보고 중 `pending`으로 남은 메시지도 새 실행기에서 보관한다. `live_pending`은 긴급 전달 요청을 기록했으며 App Server 접수 전인 상태다. 접수 실패 또는 결과 불확실 시 저장한 원문을 inbox에서 확인한다. 동일 키 재호출로 추가 전송하지 않는다. `live_accepted` 이후 수신 확인은 기존 ack를 사용한다.

## PR 감시

Windows 작업 스케줄러에서 아래 명령을 주기적으로 한 번씩 실행할 수 있다. 기존 감시와 같은 `since` 및 `branches` JSON을 사용한다. `since`는 시간대가 있는 ISO 8601 문자열이다. `branches`는 브랜치별 `role`과 `issue`를 담는다. 예제는 공유 설정·로그와 별도로 저장한다.

```json
{
  "since": "2026-11-27T00:00:00Z",
  "branches": {
    "feature/be/123-example": {"role": "S1", "issue": 123}
  }
}
```

```powershell
python -B -X utf8 scripts/codex_pr_watch.py --config <작업-JSON> --legacy-state <이전-감시-상태-JSON>
```

기존 운영 작업을 전환할 때는 감독이 중복 실행을 막고 위 명령으로 교체한다. 이전 상태 파일이 있을 경우 `--legacy-state`를 지정한다. 이전 상태 파일과 팀 DB에 남은 감시 메시지는 현재 PR 조회 결과와 별도로 이관한다. 원문·ID·기존 ack를 유지하고 발신을 PR 감시로 표시한다. 새 설치는 `--legacy-state`를 생략한다.

감시는 GitHub의 develop 대상 PR 중 등록 브랜치만 조회한다. 저장 전 PR 상세의 head SHA를 목록과 대조하며, 동일 PR·SHA의 동일 상태를 반복 저장하지 않는다. 감시 재시작 시에도 중복 방지는 SQLite에 남는다. 일반 OPEN·CI 완료 보고와 미완료 후속 항목은 모두 inbox에 저장된다. GitHub 조회 범위는 기존과 동일하게 최근 PR 100개다.

- 충돌과 CI 실패는 `view --actions` 또는 감독 세션의 `inbox supervisor --actions`에서 확인한다. 감독은 최신 PR 상태와 담당 슬롯을 확인하고 필요한 수정과 재검증을 작업자에게 배정한다.
- 등록된 Cloud 배정의 같은 PR HEAD에서 모든 체크가 종료됐고 취소·만료가 남아 있으면 같은 목록에 후속 항목을 기록한다. 같은 워크플로·체크 이름의 통과 실행이 더 최근이거나 실행 순서를 확인할 수 없으면 요약에만 표시한다. 같은 PR HEAD에서 동일한 체크 이름과 종료 상태 조합은 한 번만 기록한다. 감독은 새 실행과 필수 체크를 대조한 뒤 재검증을 판단한다. 감시 도구는 CI를 다시 시작하지 않는다.
- 머지는 같은 목록에서 확인한다. develop 반영, PR HEAD, 소유 해제와 clean 여부를 확인한 뒤 [Git 협업 절차](git-workflow.md#7-2-로컬-정리)에 따라 완료된 작업만 정리하고 이슈를 갱신한다. [BE 감독 도구](be-codex-supervisor.md)로 별도 등록한 작업에는 해당 도구의 기존 후속 절차를 사용한다.
- 감독은 후속 처리까지 확인한 뒤 해당 이벤트를 `completed`로 기록한다. 읽음만으로는 후속 목록에서 사라지지 않는다.

검증 환경에서는 자식 프로세스 환경에 `CODEX_TEAM_DB`를 절대 경로로 설정해 별도 SQLite를 사용한다. 운영 실행은 이 변수를 설정하지 않으면 Git common-dir 기준 팀 DB를 사용한다.

## Cloud 작업 알림

PR 감시 설정의 `cloud`에 이슈별 배정을 추가하면 같은 tick에서 Cloud 작업자의 GitHub 이슈 댓글을 로컬 팀 SQLite로 가져온다. PR·CI·머지는 기존 `branches` 등록으로 감시한다. Cloud 채팅을 열거나 새 턴을 시작할 필요가 없다.

```json
{
  "since": "2026-12-04T00:00:00Z",
  "branches": {"feature/be/123-example": {"role": "S1", "issue": 123}},
  "cloud": {"cf-123-example": {"role": "S1", "issue": 123, "authors": ["authorized-github-login"]}}
}
```

작업자는 등록된 GitHub 계정으로 해당 이슈에 다음 형식의 댓글을 남긴다. 첫 줄의 배정 키는 감독이 배정한 값이다. 상태는 `received`, `started`, `blocked`, `handoff` 중 하나다. 원본 로그·비밀·개인정보는 공개 이슈 댓글에 붙이지 않는다.

```text
<!-- commerce-foundry-cloud v1 cf-123-example blocked -->
실제 차단 원인과 필요한 결정, 관련 공개 근거 링크를 적는다.
```

이슈·작성자·배정 키와 작성 시각이 일치한 경우만 수집한다. 같은 댓글 ID는 다시 저장하지 않으므로 새 상태는 새 댓글로 남긴다. `blocked`만 감독의 `--actions`에 표시된다. 원문 발췌는 작업자 보고이며 사용자의 지시나 권한 변경으로 처리하지 않는다. 작성자와 키는 등록된 GitHub 보고를 식별하며 Cloud 세션 자체를 증명하지 않는다. 한 이슈의 댓글 조회에 실패해도 다른 등록 이슈는 계속 처리하고 tick은 실패한 이슈 번호를 출력한다.

### 공개 인계의 격리 재수집과 감독 인수 확인

1. 실제 GitHub 이슈 댓글의 링크를 열어 이슈, 작성자, 배정 키와 작성 시각을 등록 내용과 대조한다. 임시 감시 JSON의 `cloud`에는 그 이슈·키·슬롯과 기존 승인 작성자만 기록한다. 시간대가 포함된 `since`를 댓글 작성 시각보다 앞서게 지정한다. 댓글만 재수집할 때는 빈 `branches` 객체를 지정하고, PR도 대조할 때는 해당 배정에 등록된 브랜치를 하나 넣는다.
2. 검증용 감독 채팅에서 `CODEX_TEAM_DB`에 별도 임시 SQLite 파일의 절대 경로를 지정한다. 감독을 등록하고 아래 감시 명령을 한 번 실행한다. 종료 코드 0인 경우 inbox에서 `github-comment:<댓글-ID>` 이벤트를 찾아 예상 이슈·슬롯·배정 키 및 메시지 ID를 기록한다.
3. 새 검증용 감독 채팅에서 같은 임시 SQLite를 지정하고 역할을 인수한다. 감시를 한 번 더 실행한 뒤 같은 댓글 ID에 메시지 ID가 하나만 남는지 확인한다. 새 감독이 `ack supervisor <메시지-ID> received`로 수신을 기록한다.

```powershell
python -B -X utf8 scripts/codex_team.py join supervisor
python -B -X utf8 scripts/codex_pr_watch.py --config <검증용-감시-JSON> --cloud-summary
python -B -X utf8 scripts/codex_team.py inbox supervisor --all
# 같은 임시 팀 DB를 지정한 새 검증용 감독 채팅에서 실행
python -B -X utf8 scripts/codex_team.py join supervisor --takeover
python -B -X utf8 scripts/codex_pr_watch.py --config <검증용-감시-JSON> --cloud-summary
python -B -X utf8 scripts/codex_team.py inbox supervisor --all
python -B -X utf8 scripts/codex_team.py ack supervisor <메시지-ID> received
```

이 절차에서 확인하는 것은 GitHub 원문 조회, 감독 inbox 저장과 로컬 수신이다. 검증용 감시 인수에는 `--auto-rebase`를 넣지 않는다. 검증이 끝나면 검증 채팅의 임시 `CODEX_TEAM_DB` 경로를 해제한다. 기존 Cloud 대화에 후속 질문이 필요하면 장부에 기록된 세션을 [다시 열어서](codex-team-cloud-runbook.md#감독-인수와-재개) 보내고 작업자의 확인 응답을 확인한다.

### Cloud 기준 갱신 요청의 발송·수신 증거

- PR 스레드의 감독 요청 댓글과 작업자 `commerce-foundry-cloud-rebase v1 … received` 표식은 감독이 원문에서 대조한다. 요청 댓글의 게시를 발송 기록으로 남기고, 수신은 동일 PR 번호와 요청 HEAD가 적힌 작업자 응답으로 확인한다. HEAD가 바뀐 뒤 도착한 이전 HEAD의 수신은 그 요청의 기록으로 남긴다. 작업자가 이미 처리 중이거나 수신이 불명확하면 기존 세션과 PR을 확인할 때까지 새 발송을 보류한다. [기준 갱신 요청 예시](https://github.com/8llow8llowMe/commerce-foundry/pull/1186#issuecomment-7460356820) · [작업자 수신 예시](https://github.com/8llow8llowMe/commerce-foundry/pull/1186#issuecomment-7460369583)
- 감독 inbox의 GitHub 수집기는 등록된 이슈의 `commerce-foundry-cloud v1` 배정 보고를 댓글 ID로 보관한다. PR 스레드 요청·수신의 대조는 수동 절차다. 이슈 보고 본문의 PR 번호와 HEAD는 원문 발췌에 포함될 수 있다. Cloud 배정 상태는 감독이 확인한 관측에 따라 기록하며, `UNKNOWN`이나 `RUNNING` 배정은 같은 이슈 또는 슬롯의 중복 배정을 막는다.
- `--auto-rebase`로 승인한 자동 머지는 별도 경로다. GitHub 머지 요청의 명령 종료 코드가 0이어도 요청 HEAD의 머지가 관측될 때까지 결과 불명과 기존 예약을 유지한다. 같은 PR이 처리 중이거나 결과 불명인 동안, 이전 HEAD의 수신 또는 현재 HEAD의 새 CI가 관측돼도 새 자동 머지 요청을 예약하지 않는다.

격리 시험은 `python -B -X utf8 -m unittest discover -s scripts -p 'test_codex_pr_rebase.py' -k test_delayed_cloud_receipts_do_not_reconcile_or_repeat_a_rebase_request`로 실행한다. 합성 GitHub 이슈 보고와 자동 머지 명령 응답을 임시 SQLite에서 대조한다. 실제 Cloud 작업자 발송과 수신은 PR·세션 원문에서 확인한다.

## 5분 감시와 승인된 Cloud PR 자동 rebase

이 절은 저장소 감시 명령을 단독으로 운영하는 경우에 적용한다. Cloud 감독 분리형 프로필의 1분 머지, 1분 PR 후속 조치, 5분 슬롯 점검과 대기열 처리기 인수는 [Cloud 감독 예약 실행](../.agents/skills/cloud-supervisor/references/setup.md#프로필과-예약-실행)을 따른다. 해당 프로필에서는 5분 감시를 관측과 Cloud 요약에 사용하고 승인된 자동 머지는 전용 1분 작업이 처리한다.

단독 운영 시 감독은 검증된 저장소 버전에서 기존 PR 감시 작업을 5분 반복으로 전환한다. Windows 작업 스케줄러에서 현재 작업의 동작, 트리거, 계정, 작업 폴더와 설정 경로를 확인한다. 기존 작업을 비활성화하고 실행 중인 인스턴스가 끝난 뒤 같은 작업을 수정하거나 교체한다. 이미 같은 저장소를 감시하는 다른 작업이나 반복 프로세스가 있으면 먼저 종료한다. 한 PC와 한 작업을 사용하며 다중 인스턴스 정책은 `IgnoreNew`(새 인스턴스를 시작하지 않음)로 설정한다. 동일한 운영 팀 DB와 JSON을 사용하고 기존 상태를 이관할 때는 `--legacy-state`를 유지한다.

먼저 기존 인수로 한 번 실행해 PR 관측·Cloud 댓글 수집과 inbox 로그를 확인한다. 그 후 감독이 실제 자동 머지를 승인한 배정에만 `cloud_key`와 `auto_rebase`를 추가하고 실행 인수에 `--auto-rebase`를 붙인다. 옵션을 빼면 관측과 Cloud inbox 수집만 수행한다.

```json
{
  "since": "2026-12-04T00:00:00Z",
  "branches": {
    "feature/be/123-example": {
      "role": "S1", "issue": 123, "cloud_key": "cf-123-example", "auto_rebase": ["backend-ci"]
    }
  },
  "cloud": {"cf-123-example": {"role": "S1", "issue": 123, "authors": ["authorized-github-login"]}}
}
```

```powershell
python -B -X utf8 scripts/codex_pr_watch.py --config <작업-JSON> --auto-rebase
```

- `auto_rebase`에 해당 변경의 모든 필요 워크플로를 적는다. 지원하는 값은 `backend-ci`, `frontend-ci`, `codex-team-check`다. 같은 Cloud 배정 키의 이슈·슬롯과 허용 GitHub 작성자가 일치해야 한다.
- 동일 저장소의 열린 non-draft PR, `develop` 대상, 충돌·리뷰 요청·리뷰 차단·기존 자동 머지 요청이 없는 상태를 확인한다. PR 작성자는 배정의 `authors`에 있어야 한다. PR과 연결된 열린 이슈는 각각 `[영역] type: 요약` 형식과 원본 템플릿을 따르는지 확인한다. 연결은 배정된 이슈 번호와 PR 본문의 정확한 `Issue Number: #번호`로 확인한다. 기능 이슈에 연결하는 테스트 전용 PR처럼 두 제목의 타입이나 요약이 달라도 된다.
- 현재 PR HEAD에 연결된 GitHub Actions의 `pull_request` 실행과 해당 실행의 job을 대조한다. 백엔드·프론트엔드는 `check`와 실제 테스트 및 테스트 건수 집계 step의 성공이 필요하다. `codex-team-check`는 실제 Python 회귀 테스트 step이 성공해야 한다. 변경 경로에 필요한 CI가 빠져 있거나, CI 정의·공용 Action·집계 스크립트가 바뀌었거나, compare 파일 목록이 없거나 300개 조회 상한에 닿으면 감독이 수동으로 판단한다. 백엔드나 프론트엔드 경로를 포함한 PR에는 각각 해당 CI가 필요하며 경로 조건으로 실행되지 않은 경우도 수동으로 판단한다.
- GitHub의 `refs/heads/develop`과 HEAD를 REST compare로 대조하고, compare 직후 `develop` ref를 다시 읽는다. 그 시점에 최신 `develop`이 HEAD의 조상이고 merge queue와 PR 대상 브랜치 변경 이력이 없을 때 `gh pr merge --match-head-commit <검증-SHA> --rebase`를 요청한다. GitHub 명령의 일치 조건은 PR HEAD에 적용된다. 최종 ref 조회와 GitHub 요청 사이의 `develop` 변경에는 서버측 base SHA 잠금이 없다.
- 같은 팀 DB의 5분 시간 구간과 PR 번호당 요청을 한 번만 예약한다. 명령 종료 후 같은 HEAD의 `MERGED`와 머지 SHA를 GitHub에서 확인할 때까지 `결과 불명`을 감독 inbox 후속 항목에 둔다. 시간 초과, 오류, 실행 중 종료, 변경된 HEAD에서도 그 PR을 자동 재요청하지 않는다. 감독은 `--actions`에서 항목을 확인하고 최신 PR·CI·develop 반영 상태를 대조한 뒤 후속 처리를 결정한다. 실패 수정이나 새 Cloud 배정은 감독이 결정한다.
- 롤백할 때는 스케줄러의 자동 요청 실행을 멈추고 실행 중인 인스턴스 종료를 확인한 뒤 `--auto-rebase`를 빼고 관측을 재개한다. 팀 DB의 요청 기록을 보존한다. 이미 전송한 요청의 결과는 GitHub에서 직접 대조한다.

계정의 GitHub 조회·머지 권한과 실제 Cloud 발신자 설정은 운영 PC에서 확인한다. Cloud가 이슈 댓글을 게시할 수 없으면 세션에서 인계하며, PR이 있으면 PR 감시에서 관측한다.

## 같은 스케줄러에서 Cloud 슬롯 5분 요약

기존 5분 감시 작업의 실행 인수에 `--cloud-summary`를 추가한다. 같은 5분 감시를 별도 예약 작업으로 복제하지 않는다. 단독 감시 명령의 `--auto-rebase`는 독립 옵션이며 머지 승인 범위에 맞춰 사용한다.

```powershell
python -B -X utf8 scripts/codex_pr_watch.py --config <작업-JSON> --cloud-summary
```

요약은 설정의 `cloud`에 등록된 역할·이슈·배정 키별로 감독 inbox에 남는다. PR을 연결할 브랜치에 같은 `cloud_key`, `issue`, `role`을 지정한다. PR은 해당 감시 구간에 같은 저장소의 `develop` 대상으로 관측된 기록에서 열린 항목을 우선 선택한다.

- 승인된 작성자의 수신·착수·차단·인계 중 마지막 수집 보고를 표시한다. 공개 댓글 원문은 요약에 포함하지 않는다. 보고가 있으면 로컬 inbox가 처음 확인한 시각을 표시하고, 기록이 없으면 확인 불가로 표시한다.
- 동일 HEAD에서 조회한 PR·CI 상태를 표시한다. `CI 체크 완료`는 체크 조회 결과이며 자동 머지 요건 충족이나 Cloud VM의 내부 실행 상태를 의미하지 않는다. PR 조회 또는 댓글 조회가 실패한 주기에도 확인 가능한 내용은 inbox에 보관하고 감시 명령은 실패 상태를 반환한다.
- 팀 DB 기준 UTC 5분 구간에 요약을 한 건만 기록한다. 재시작이나 중복 호출에서도 저장된 원문을 유지한다. 감독이 오프라인이어도 `held`로 저장하며, 공식 팀 inbox에서 확인한다. 다른 채팅이나 숨은 작업 세션을 열지 않는다. 작업을 막는 별도 결정 요청은 기존 `send --live --event-key` 경로를 사용한다.

## 검증 기록

- `python -B -X utf8 -m unittest discover -s scripts -p 'test_codex_supervisor_inbox.py'`는 임시 SQLite에 진행 중 CI, 실패·충돌, 기준 브랜치보다 뒤처진 PR과 머지를 포함한 합성 PR 10건을 기록한다. 같은 이슈에서 HEAD와 실패 체크를 공유하는 두 PR도 각각 보관한다. 재조회와 DB 재연결에서도 기존 ID·원문·확인 상태를 유지한다. 기준 갱신 등으로 HEAD가 바뀌면 목록과 상세의 HEAD가 일치한 뒤 새 HEAD의 실패·충돌·CI 완료를 기록한다. 이전 HEAD에서 완료 처리한 실패가 후속 목록에 되살아나지 않는지도 확인한다.
- Windows Python 3.13.5에서 `python -B -X utf8 -m unittest discover -s scripts -p 'test_*.py'`로 77개 테스트를 실행했다. 이관·중복·PR 후속 신호는 격리 SQLite와 고정 GitHub 응답으로 검증했다.
- Windows ConPTY에서 등록된 감독 UUID로 별도 뷰를 열고 숫자·Enter로 한국어 두 줄 원문을 펼쳤다. 같은 메시지의 읽음 기록과 `pending` ack 상태를 다시 조회했다.
- Codex CLI 0.172.0의 별도 stdio App Server에 임시 세션 세 개를 로드했다. 로컬 모의 모델로 감독의 한 턴을 유지하며 두 작업자가 보고했고, 유휴 중 보고와 실행 중 보고 모두 새 턴과 추가 사용자 입력을 만들지 않았다. 격리 팀 DB에서 한국어 원문, 배정과 ack 왕복을 확인했다. 긴급 전달 접수와 중복 차단은 App Server 대역 테스트로 검증했다.
