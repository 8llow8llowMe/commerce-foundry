# Codex · Cursor · Antigravity 프로젝트 설정

기존 Claude Code의 스킬 10개와 역할 11개를 Codex·Cursor·Antigravity에서도 사용한다.
도메인·개발 규칙의 정본은 `backend/docs/`, `frontend/docs/`, Git 규칙은 [git-workflow.md](git-workflow.md)다.
Claude의 모델명과 `tools` 메타데이터는 그대로 복사하지 않고, 동기화 스크립트가 도구별 하위 에이전트 정의로 변환한다.

## 초기화된 구성

```text
AGENTS.md                                  저장소 공통 초기 지침 (Codex·Cursor·Antigravity 공통 자동 로드)
backend/AGENTS.md                          백엔드 초기 지침
frontend/AGENTS.md                         프론트엔드 초기 지침
.agents/skills/<name>/SKILL.md             Codex·Cursor·Antigravity 공통 스킬 10개 + 도구별 감독 스킬
.agents/skills/agy-cloud-supervisor/       Antigravity 전용 Cloud·원격 감독 스킬
.agents/roles/<name>.md                    도구 중립 역할 지침 11개
.agents/agents/<name>.md                   Antigravity 네이티브 커스텀 에이전트 11개 (생성본)
.agents/antigravity-models.json            Antigravity 등급별 Gemini 4 모델·추론 및 subagent 티어 설정 원본
.cursor/agents/<name>.md                   Cursor 하위 에이전트 11개 (생성본)
.codex/agents/<name>.toml                  Codex 하위 에이전트 11개 (생성본, 이름은 snake_case)
.codex/agent-models.json                   Codex 등급별 모델 ID와 기본·최대 추론 수준의 설정 원본
.cursor/rules/commerce-foundry.mdc         Cursor의 항상 적용되는 프로젝트 진입 규칙
scripts/sync-agent-skills.py               Claude 원본 → 공통 스킬·역할·하위 에이전트 동기화 및 검사
```

Codex, Cursor, Antigravity가 모두 `AGENTS.md`와 `.agents/skills/`를 탐색하므로 세 도구가 같은 파일을 사용한다.
`.codex/skills/`와 `.cursor/skills/`에 사본을 추가할 필요는 없다. 심볼릭 링크나 전역 설치도 필요하지 않다.
Cursor는 Claude 호환 경로도 탐색하므로 같은 이름의 항목이 함께 보이면 `.agents/skills/` 경로의 정의를 선택한다.
프로젝트 진입 규칙에도 이 경로를 명시했다.

이 저장소의 init은 위 초기 지침과 프로젝트 규칙을 만드는 작업이다. Git 저장소를 다시 만들거나 앱 의존성·DB를 설치하는 작업은 포함하지 않는다.
새 Codex 세션 또는 새 Cursor Agent 대화에서 저장소를 열어 사용한다. 이미 열린 세션에서 목록이 갱신되지 않으면 세션을 다시 연다.

## 스킬 호출

| 용도 | Codex | Cursor | Antigravity |
|------|-------|--------|-------------|
| 이슈 작성·등록 | `$issue` | `/issue` | `issue` 스킬 |
| 이슈 번호로 브랜치·계획 시작 | `$issue-start` | `/issue-start` | `issue-start` 스킬 |
| develop 대상 PR 생성 | `$pr` | `/pr` | `pr` 스킬 |
| 개발 착수·역할·소유 경로·의존성 조율 | `$orchestrator` | `/orchestrator` | `orchestrator` 스킬 |
| 백엔드 새 서비스·컨텍스트 착수 | `$backend-feature-bootstrap` | `/backend-feature-bootstrap` | `backend-feature-bootstrap` 스킬 |
| API 계약 점검 | `$backend-api-check` | `/backend-api-check` | `backend-api-check` 스킬 |
| Hexagonal 계층 점검 | `$hexagonal-guard` | `/hexagonal-guard` | `hexagonal-guard` 스킬 |
| 결제 정합성 점검 | `$payment-guard` | `/payment-guard` | `payment-guard` 스킬 |
| 주문·재고·배송·클레임 점검 | `$order-flow-guard` | `/order-flow-guard` | `order-flow-guard` 스킬 |
| 큰 백엔드 작업의 역할 분담 | `$backend-multi-agent` | `/backend-multi-agent` | `backend-multi-agent` 스킬 |
| Cloud·원격 감독 운영 | `$cloud-supervisor` | — | `agy-cloud-supervisor` 스킬 |

예: Codex에서는 `$issue-start 12`, Cursor에서는 `/issue-start 12`.
스킬 본문의 `/스킬명` 표기는 동일한 워크플로를 뜻하며 Codex에서는 `$스킬명`으로 호출한다.
두 도구 모두 작업 설명에 맞는 스킬을 자동 선택할 수 있다. 스킬 적용이 요청 범위 밖 외부 작업을 승인하지는 않는다.

`issue`·`issue-start`·`pr`의 원격 조회·등록에는 GitHub CLI 설치와 해당 저장소에 접근할 수 있는 `gh` 인증이 필요하다.
기존처럼 담당자·라벨·이슈 번호·develop base 규칙을 유지한다. 초안만 요청하면 등록·푸시하지 않는다.
멀티라인 본문은 UTF-8 임시 파일에 저장해 `--body-file`로 전달한다. PowerShell에서는 Bash의 줄 연결 `\` 대신 명령을 한 줄로 작성한다.

## 역할과 실행 권한

| 구분 | 역할 | 작업 범위 |
|------|------|-----------|
| 공용 | `explorer`, `architect`, `reviewer` | 탐색·설계·최종 검토, 읽기 전용 |
| 공용 | `git-ops` (Codex `git_ops`) | 브랜치·워크트리, 지정 경로 커밋·푸시, 이슈·PR, 머지 후 정리. 소스 수정 금지 |
| BE 구현 | `be-executor` | 명세·계획에 따른 백엔드 구현과 검증 |
| BE 검토 | `be-hexagonal-reviewer`, `be-db-reviewer`, `be-security-reviewer`, `be-payment-reviewer` | 계층·영속성·보안·결제 검토, 읽기 전용 |
| FE 구현 | `fe-implementer` | 프론트엔드 구현과 검증 |
| FE 검토 | `fe-reviewer` | BFF·쿠키·금액·멱등·테마 검토, 읽기 전용 |

`.agents/roles/`는 **역할 지침 파일**이고, 네이티브 하위 에이전트는 동기화 스크립트가 아래처럼 생성한다.

| 도구 | 위치 | 역할 | 모델 | 읽기 전용 |
|------|------|------|------|-----------|
| Cursor | `.cursor/agents/*.md` | 11개 전부 | `explorer`·`git-ops` 는 `claude-haiku-5-5`, 나머지 `inherit` | Claude 원본에 `Write`·`Edit` 없는 `tools` 가 있으면 `readonly: true` |
| Codex | `.codex/agents/*.toml` | 11개 전부 (`-` → `_`) | `.codex/agent-models.json`의 등급별 모델과 기본 추론 수준 (역할 → 등급은 `ROLE_TIERS`) | 부모 세션 sandbox 를 상속 — 읽기 전용은 역할 본문으로 제한한다 |
| Antigravity | `.agents/agents/*.md` | 11개 전부 (kebab-case) | `.agents/antigravity-models.json`의 `subagent_models`(`pro`·`flash`)을 frontmatter에 기록, 정확한 Gemini 4 모델·추론은 CLI(`agy --agent --model`)·`/swarm`에서 지정 | frontmatter `tools` 허용 목록으로 강제 (`write_file`·`edit_file`·`invoke_subagent` 제외) + `commandExecutionPolicy: sandbox` |

- Cursor 는 `.claude/agents/` 도 하위 에이전트로 읽는다. 같은 이름이면 `.cursor/agents/` 가 이기므로, 생성본이 Claude 모델명·`tools` 가
  섞인 정의를 덮어쓴다. 역할을 추가하면 `--write` 로 Cursor 정의도 같이 만든다.
- Codex 는 프로젝트를 신뢰(trusted)한 경우에만 `.codex/` 를 읽는다. 에이전트 파일은 `sandbox_mode`·승인 정책을 바꿀 수 없다.
- 현재 CLI의 `codex agents`는 공유 데몬의 세션 탐색 명령이며 역할 정의 목록 명령은 아니다. 대화 중 `/subagents`는 실행 중·완료된 하위 스레드를 보여준다. 역할 인식은 새 세션에서 확인한다.
- Cursor 모델은 동기화 스크립트의 `CURSOR_FAST_MODEL`에서 관리한다. ID는 모델 피커·`~/.cursor/cli-config.json`의 형식과 맞춘다.
- Cursor 내장 Explore 하위 에이전트의 모델은 사용자 설정(`exploreSubagentModel`)이다. 저장소로는 바꿀 수 없다.

하위 에이전트를 쓸 수 없는 환경에서는 메인 세션이 필요한 역할 파일을 읽어 수행하고, 위임이 허용된 경우 그 지침을 전달한다.
지원되지 않거나 위임이 허용되지 않으면 동일한 탐색 → 설계 → 구현 → 검증 → 검토를 메인 세션에서 순차 수행한다.
실제 실행한 역할과 수행 방식을 결과에 기록한다.

- 모델·추론은 작업 등급(설계 · 핵심 · 일반 · 빠름)을 따른다. 등급 표의 정본은 [claude-agents.md](claude-agents.md) "작업 등급과 모델 · 추론"이고 Claude · Codex 가 같은 등급을 쓴다.
  프로젝트의 명명 역할은 실행기가 로드한 역할 정의를 따른다. `architect`는 설계, 구현·검토 역할은 핵심, `explorer`·`git_ops`는 빠름 등급이다.
  Cursor 설계·구현·검토는 현재 세션 모델(`inherit`)을 따른다.
  단일 명령은 위임하지 않는다 — 하위 에이전트는 새 컨텍스트로 시작하므로 짧은 일에는 띄우는 비용이 더 크다.
- 검토·탐색·설계 역할은 소스·설정·문서를 편집하지 않는다. 실행 환경이 읽기 전용 도구 제한을 지원하면 함께 적용한다.
  역할 파일 자체가 도구 권한을 강제하는 것은 아니다. 검사 실행은 빌드 산출물을 만들 수 있다.
- 병렬은 `$orchestrator`의 `병렬 실행` 절(탐색 fan-out · 검토 fan-out · 쓰기 병렬 · 파이프라인, 금지 조건, 합치기)을 따른다.
  쓰기 병렬은 소유권이 겹치지 않고 작업자마다 별도 worktree 를 쓸 때만이고, 그 외 쓰기 역할은 한 번에 하나만 수행한다.
  Codex 하위 역할은 부모 sandbox 를 상속하므로, 작업자 worktree 가 쓰기 허용 범위 밖이면 sandbox 를 넓히지 말고 순차로 진행한다.
- Codex에서 `spawn_agent(agent_type="be_db_reviewer", ...)`처럼 생성본의 `name`을 지정한다. 병렬은 한 턴에서 `spawn_agent`를 연달아 호출한 뒤 결과를 모은다.
  현재 실행기가 명명 역할의 모델·추론을 고정으로 표시하면 `model`·`reasoning_effort`를 생략한다. 도구 목록에 역할이 없으면 새 세션에서 재확인한다.
- 호출별 지정이 필요하고 위임 범위가 허용하면 기본 에이전트에 모델과 추론 수준을 지정한다. 지원 필드는 현재 도구 정의를 따른다.
  설계 기본은 `architect`의 GPT-6.3 Astra `xhigh`다. `max` 설계에서는 같은 모델과 `max`를 지원하는 기본 에이전트에 읽기 전용 설계 지침과 작업 범위를 전달한다.
- 하위 역할은 재위임·커밋·푸시·이슈·PR을 수행하지 않는다. 메인 세션이 요청 범위 안에서 처리한다.
- 메인 세션이 범위·계획·최종 결과를 판단하고 실제 검증 결과를 확인한다. 하위 역할의 통과 보고만으로 완료 처리하지 않는다.

## Claude 리뷰어 병렬 호출 실측

2026-12-04 Windows의 Claude Code `2.1.336`에서 격리 작업 폴더를 사용했다. `--agents`로 `be-security-reviewer`, `be-hexagonal-reviewer`, `reviewer` 세 역할에 `sonnet`을 지정했다. 각 역할에 파일이나 서비스에 접근하지 않는 합성 검토 과제를 전달했다.

`--print --output-format stream-json --verbose --include-partial-messages --no-session-persistence --strict-mcp-config --tools Agent`로 실행했다. 스트림에서 한 assistant 메시지에 속하는 세 `Agent` 호출 모두 `run_in_background=true`였고, 호출별로 첫 완료 알림 전에 `task_started`가 세 번 기록됐다. 세 작업 모두 `task_notification`의 상태 `completed`로 끝났으며 CLI는 종료 코드 0을 반환했다.

이 기록은 현재 CLI에서 동일 메시지의 세 리뷰 호출이 동시에 진행된 것을 검증한다. 원격 코드 리뷰와 정확한 실행 구간 측정은 별도 검증 대상이다.

## Codex 병렬 호출 실측

2026-11-27 Windows의 Codex CLI `0.172.0`에서 읽기 전용 보안·계층 리뷰어를 같은 턴에 연달아 호출했다. 결과를 기다리기 전 두 역할이 동시에 `running`으로 표시됐다. 각 리뷰어가 공통 UTC 시계로 기록한 구간은 다음과 같다.

| 역할 | 첫 시각 | 종료 직전 |
|------|---------|-----------|
| `be_security_reviewer` | 06:02:58 | 06:03:50 |
| `be_hexagonal_reviewer` | 06:03:10 | 06:04:11 |

구간은 06:03:10~06:03:50에 40초 겹쳤다. 두 구간에는 각각 약 15초의 관측용 대기와 문서 확인이 포함됐다. 기록은 두 작업의 실행 상태가 겹친 시간을 보여준다.

두 역할은 세션 기록의 해당 턴에서 `gpt-6.2-sol/medium`을 사용했다. 실행기가 역할 정의를 갱신한 뒤 같은 보안 역할을 한 번 더 호출했을 때는 `gpt-6.2-sol/high`였다. 별도 호출에서 `agent_type="default"`와 `fork_turns="none"`으로 `gpt-6.1-terra/medium`을 지정했고, 실제 턴 기록에서 적용을 확인했다. 명명 역할을 호출할 때는 현재 세션에 로드된 프로필을 확인한다. [#768 완료 기준](https://github.com/8llow8llowMe/commerce-foundry/issues/768)

## Codex 모델 갱신

Codex를 업데이트한 뒤 모델 선택 목록에서 새 모델의 ID와 지원 추론 수준을 확인한다. `.codex/agent-models.json`은 등급 키 4개(`design` 설계 · `core` 핵심 · `general` 일반 · `fast` 빠름)로 쓴다.

| 키 | 뜻 |
|----|----|
| `models` | 등급별 모델 ID |
| `reasoning_effort` | 등급별 기본 추론 수준 — 역할 정의(`.codex/agents/*.toml`)에 들어간다 |
| `max_reasoning_effort` | 등급별 최대 추론 수준 — 라우팅 표에 표시하는 상한. 호출에서 올리려면 실행기가 모델·추론 지정을 지원해야 한다 |
| `role_reasoning_effort` | 역할별 예외 (예: `git-ops` 는 `low`). Claude frontmatter `effort` 에도 같은 값을 둔다 |

역할 → 등급 매핑은 `scripts/sync-agent-skills.py`의 `ROLE_TIERS`, Claude 등급 모델은 `CLAUDE_TIERS`다. 검사 모드는 `.claude/agents` frontmatter 의 `model`·`effort`가 이 값과 다르면 실패한다.
각 버전은 이 설정에서 명시적으로 선택하며, 파일과 생성 결과를 함께 검토하고 커밋한다.

Windows PowerShell에서 Codex 사용자 홈의 `models_cache.json`이 있으면 아래 명령으로 선택 가능한 모델과 추론 수준을 대조한 뒤 생성한다. 사용자 지정 Codex 홈을 쓰면 해당 경로를 전달한다.

```powershell
python -X utf8 scripts/sync-agent-skills.py --model-catalog "$env:USERPROFILE/.codex/models_cache.json" --write
```

캐시는 로컬에 기록된 목록이므로 새 모델이 빠져 있으면 Codex의 모델 목록과 캐시 갱신 여부를 확인한다. CI의 동기화 검사는 캐시 없이 실행한다. 적용할 워크트리에서 생성된 역할 파일을 받은 뒤 새 Codex 세션에서 역할을 확인한다.

## Antigravity 설정 · 실측 (2026-12-16)

Windows의 `agy` CLI에서 `agy models`와 `agy agents`로 실제 선택 가능한 모델 ID와 커스텀 에이전트 파싱 규칙을 확인했다.

- **커스텀 에이전트 위치**: `.agents/agents/<역할>.md` (11개 전부, `subagent: true`, `mainAgent: true`). `agy agents` 실행 시 11개 역할이 모두 인식된다.
- **frontmatter `model:` 제약**: `.agents/agents/*.md`의 `model`과 `invoke_subagent`의 `Model` 인자는 티어 별칭(`inherit` · `pro` · `flash` · `flash_lite`)만 허용한다. 원시 모델 ID(`gemini-4-carbon-high` 등)를 frontmatter에 넣으면 파서가 해당 에이전트를 목록에서 제외한다.
- **정확한 Gemini 4 모델·추론 지정**: `agy models` 실측 기준 선택 가능한 모델 ID는 `gemini-4-carbon-{low,medium,high}`, `gemini-4-neon-{low,medium,high,xhigh}`, `gemini-4-hydrogen-{low,medium,high,xhigh}`다.
  - **설계 (`design`)**: `gemini-4-carbon-high` (`gemini-4-carbon`은 현재 카탈로그 기준 `high`가 최대치이며 `xhigh`/`max` 변형은 미제공). `invoke_subagent` 티어 `pro`.
  - **핵심 (`core`)**: `gemini-4-neon-high` → `gemini-4-neon-xhigh` (Extra/max급). `invoke_subagent` 티어 `pro`.
  - **일반 (`general`)**: `gemini-4-hydrogen-medium` → `gemini-4-hydrogen-high`. `invoke_subagent` 티어 `flash`.
  - **빠름 (`fast`)**: `gemini-4-hydrogen-medium` → `gemini-4-hydrogen-high` (`git-ops`는 `gemini-4-hydrogen-low`). `invoke_subagent` 티어 `flash`.
- 정확한 모델·추론 고정이 필요할 때는 `/swarm`의 `model` 인자 또는 `agy --agent <역할> --model <모델ID>`를 사용한다.
- `agy-cloud-supervisor` 스킬은 Antigravity의 `agy --remote-agent`, `schedule`, `ask_question`, `/swarm`에 맞춰 별도 구성했다. Codex의 `$cloud-supervisor`와 동시에 자동 머지·배정을 켜지 않는다.

## 동기화와 검증

Claude 원본은 `.claude/skills/`, `.claude/agents/`이며 기존 파일은 그대로 유지한다.
변경 후 루트에서 아래 명령을 실행한다. Python 3의 표준 라이브러리만 사용한다.

```bash
python -X utf8 scripts/sync-agent-skills.py --write
python -X utf8 scripts/sync-agent-skills.py
git diff --check
```

첫 명령은 `.agents/skills/`, `.agents/roles/`, `.agents/agents/`, `.cursor/agents/`, `.codex/agents/`를 재생성한다. 공통 스킬·역할을 바꾸려면 원본 또는 변환 스크립트를 수정한다.
두 번째 명령은 파일을 쓰지 않고 동기화 여부를 검사한다. 새 스킬을 추가하면 스크립트의 `DESCRIPTIONS`에 탐색용 설명도 추가한다.
삭제된 원본의 결과 파일이 남아 있으면 자동 삭제하지 않고 `stale`로 보고한다.
`AGENTS.md` 3개와 Cursor 규칙은 직접 관리한다. 공통·워크스페이스 규칙을 바꾸면 대응 `CLAUDE.md`도 함께 확인한다.

설정 확인 시 에이전트에게 읽은 초기 지침 경로와 사용 가능한 프로젝트 스킬 이름을 요청한다.
형식·경로 검사와 각 앱의 실제 빌드·테스트는 별개다. 런타임을 바꾸면 각 워크스페이스의 검증 명령을 실행한다.

공식 문서: [Codex 스킬](https://developers.openai.com/codex/skills/), [Codex AGENTS.md](https://developers.openai.com/codex/guides/agents-md/),
[Cursor 스킬](https://cursor.com/docs/skills), [Cursor 규칙](https://cursor.com/docs/rules).
