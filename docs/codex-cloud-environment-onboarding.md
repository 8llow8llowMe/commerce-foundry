# Cloud Environment 온보딩과 실측

Cloud Environment 온보딩에서만 [Install Script](../scripts/install-codex-cloud-plugins.sh)를 실행한다. 배포할 세션을 만드는 작업은 운영자가 공식 화면에서 Publish한 뒤 한 건씩 진행한다.

## 설치 준비

| 구성 | 고정값 |
|---|---|
| Context7 | `40454194c400cbd1b67711362ba0e756ce74aae4` |
| Context Mode | `c070e9f70d55a451e1e5d8b6704b9ffd21dfd926` |
| Context Mode npm | `2.2.23` |
| Microsoft TokenEconomizer | `7cdeb264383e9600445b1d86a6d5a4304a540ead` |

Git, npm, Python 3.11+, Node.js 24.15.0+, 환경에서 제공하는 Codex CLI가 필요하다. Python 3.11은 감독 스크립트의 TOML 파서 기준이고 TokenEconomizer 자체는 Python 3.10 이상을 지원한다. npm 버전이 요구하는 Node 범위는 `npm view context-mode@2.2.23 engines --json`으로 재확인한다. 프로젝트 Node 버전이 다르면 온보딩 도구 전용 런타임을 선택하고 프로젝트의 빌드 런타임 설정을 유지한다.

온보딩에서 선택한 패키지와 프로젝트 의존성에 필요한 도메인만 허용한다. Git 체크아웃은 `github.com`, npm 패키지는 `registry.npmjs.org`, Context7 원격 MCP는 `mcp.context7.com` 및 OAuth에 필요한 공식 서비스 도메인을 사용한다. 원격 MCP는 해당 Hosted 표면의 계정·워크스페이스 정책에 따라 활성화한다. 필요한 OAuth 또는 API Key는 공식 연결 또는 환경의 비밀 설정에서 관리한다.

```bash
bash scripts/install-codex-cloud-plugins.sh
```

스크립트는 사용자 데이터 경로에 검토할 세 소스를 고정하고 Context Mode CLI를 별도 npm prefix에 설치한다. 같은 버전은 재설치하지 않는다. 스크립트가 출력하는 PATH 값을 Cloud의 셸 시작 또는 지속 환경 설정에 추가한다. Setup 스크립트에서 한 번 한 `export`는 다음 Hosted 턴까지 전달된다고 가정하지 않는다.

`codex plugin marketplace list`와 `codex plugin list`에서 기존 등록과 활성화 상태를 확인한다. 처음 등록할 때만 아래 명령을 각 사용자 데이터 경로에 맞춰 실행한다. 이미 다른 위치가 등록되었다면 해당 소스와 변경 영향을 확인하고 별도로 전환한다.

```bash
tool_dir="${XDG_DATA_HOME:-$HOME/.local/share}/ai-agent-tools"
codex plugin marketplace add "$tool_dir/context7"
codex plugin add context7@context7-marketplace
codex plugin marketplace add "$tool_dir/context-mode"
codex plugin add context-mode@context-mode
codex plugin marketplace add "$tool_dir/TokenEconomizer"
codex plugin add tokeneconomizer@tokeneconomizer
```

Context7은 활성 표면에서 OAuth를 완료하거나 공식 원격 MCP 연결을 설정한다. Context Mode와 TokenEconomizer의 Hook 정의 및 스크립트를 먼저 검토한다. 이 검토 후 해당 CLI에서 신뢰 정책에 따라 설정한다. Context Mode의 공식 `setup`은 신뢰 설정을 함께 변경할 수 있으므로 검토 승인 이후에만 실행한다.

```bash
context-mode setup --agents codex
context-mode doctor --agents codex
```

오케스트레이션이 Cloud에 있는 표면에는 일반 로컬·플러그인 Hook 제한이 있다. 공식 문서의 관리형 원격 MCP Hook 제한도 이 세 플러그인의 로컬 Hook 지원 근거로 사용하지 않는다. [OpenAI Hook 문서](https://learn.chatgpt.com/docs/hooks) · [플러그인 패키징](https://developers.openai.com/plugins/build/plugins)

## 설정과 Publish

1. 공식 Cloud 환경 화면에서 실제 GitHub 저장소 및 계정 범위를 확인한다.
2. 온보딩 스크립트와 설정을 적용한다. 무해한 구성을 식별하기 위해 `CF_CLOUD_PROFILE=commerce-foundry`, `CF_CLOUD_REVISION=2026-12-22-v1` 같은 값을 설정한다.
3. 검토 후 Publish하고 로컬 감독 프로필에 Environment 및 두 표식을 승인한다. 표식은 실제 Environment ID의 보조 근거다.
4. [전체 검증용 작업자](codex-cloud-supervisor-environment.md#환경-전체-검증과-슬롯-등록) 한 개를 연다.
5. 같은 Environment를 Republish하거나 플러그인 고정값을 바꾸면 revision 및 버전 조합을 갱신하고 전체 검증을 반복한다. 이미 열린 작업자는 이전 실행 환경으로 취급한다.

## Start Skill 적용

환경의 Start Skill에 Git 루트, Node.js·Python 버전, `CF_CLOUD_PROFILE`과 `CF_CLOUD_REVISION`을 확인하는 짧은 절차를 넣는다. 설치는 Install Script에서 수행한다. 서비스 실행이 필요하면 이슈에서 승인한 범위의 시작 명령을 사용한다. 검증 기록에는 토큰과 전체 환경변수를 포함하지 않는다.

Hosted 검증 근거의 플러그인별 `checks`에는 `install`, `runtime`, `plugin_registration`, `mcp_registration`, `tool_access`, `tool_call`, `hook`, `function`을 기록한다. 제공하지 않은 상세 결과는 `NOT VERIFIED`다. 상세 기록의 Hosted PASS에는 실제 호출과 기능 동작 성공 근거가 필요하다.

## Hosted Agent 검증

각 플러그인의 `installed`, `hosted`, `hook`에 상태와 실제 결과 근거를 남긴다. 상태는 `PASS`, `FAIL`, `UNSUPPORTED`, `NOT VERIFIED`, `N/A` 중 하나다. VM 로컬에서 별도로 실행한 CLI에서 성공했다면 설치 상태에만 기록한다.

| 플러그인 | 실제 Hosted 실행 증거 |
|---|---|
| Context7 | 현재 에이전트의 MCP 도구 스키마를 확인한다. `resolve-library-id`로 Spring Boot 또는 Spring Security를 확인하고 `query-docs`로 문서를 읽는다. 인증·네트워크 실패 유형을 기록한다. 일반 Hook 검증은 `N/A`다. |
| Context Mode | VM CLI의 `doctor`와 Hosted `ctx_doctor`, `ctx_stats` 호출을 각각 기록한다. `ctx_stats` 전후에 민감정보 없는 합성 로그를 생성해 `ctx_execute`의 요약과 인덱싱 근거를 확인한다. 일반 도구 호출에서 실제 Hook 이벤트를 따로 찾는다. Codex의 기본 출력 길이 제한만 관측되면 최적화 Hook 결과는 `NOT VERIFIED` 또는 근거가 있는 `UNSUPPORTED`다. |
| TokenEconomizer | 현재 에이전트에서 `$tokeneconomizer:status`를 호출한다. 설치 등록, 스킬 로드, SessionStart 이벤트가 각각 있었는지 기록한다. 학습 경로와 다음 세션에서의 지속성을 확인한다. 검증 근거 없이 도구 제한이나 반복 최적화 성공을 기록하지 않는다. |

VM, Hosted Agent, 작업자의 `/status` 또는 그에 준하는 공식 확인 화면을 근거에 명시한다. 부트스트랩에서 확인할 수 없는 계정 모델, 문서 호출, Hook 이벤트는 해당 상태로 남긴다. 합성 검증 이외에 실데이터나 비밀값을 근거 파일에 복사하지 않는다.

## 운영 롤백

실패한 구성을 자동 배정에서 보류하고 진행 중 슬롯을 유지한다. 온보딩에서 이전 검토 핀과 구성을 복원해 운영자가 Publish한 뒤 해당 구성도 새 검증용 세션으로 확인한다. 기존 세션이나 이력은 보존한다.

- [Context7 Codex 연결](https://context7.com/docs/clients/codex)
- [Context Mode 설치](https://contextmode.ai/docs/engine/install)
- [Microsoft TokenEconomizer Codex 설치](https://github.com/microsoft/TokenEconomizer#quick-start)
