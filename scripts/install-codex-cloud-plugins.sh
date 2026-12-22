#!/usr/bin/env bash
set -Eeuo pipefail

context7_sha="${CONTEXT7_SHA:-40454194c400cbd1b67711362ba0e756ce74aae4}"
context_mode_sha="${CONTEXT_MODE_SHA:-c070e9f70d55a451e1e5d8b6704b9ffd21dfd926}"
token_economizer_sha="${TOKENECONOMIZER_SHA:-7cdeb264383e9600445b1d86a6d5a4304a540ead}"
context_mode_version="${CONTEXT_MODE_VERSION:-2.2.23}"
tools_dir="${XDG_DATA_HOME:-$HOME/.local/share}/ai-agent-tools"
npm_prefix="$tools_dir/npm"

die() { printf '오류 %s\n' "$*" >&2; exit 1; }
for command in codex git npm node python3; do
  command -v "$command" >/dev/null || die "'$command'가 PATH에 필요합니다."
done
python3 -c 'import sys; sys.exit(0 if sys.version_info >= (3, 11) else 1)' ||
  die 'Python 3.11 이상이 필요합니다.'
for revision in "$context7_sha" "$context_mode_sha" "$token_economizer_sha"; do
  [[ "$revision" =~ ^[0-9a-f]{40}$ ]] || die '검토한 40자리 Git commit SHA가 필요합니다.'
done
[[ "$context_mode_version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] ||
  die 'Context Mode의 정확한 npm 버전을 지정하세요.'
codex plugin marketplace list --help >/dev/null
codex plugin marketplace add --help >/dev/null
codex plugin add --help >/dev/null
codex --version
mkdir -p "$tools_dir"

prepare_source() {
  local origin="$1" directory="$2" sha="$3"
  if [[ -e "$directory/.git" ]]; then
    [[ "$(git -C "$directory" remote get-url origin)" == "$origin" ]] ||
      die "기존 체크아웃의 origin을 확인하세요. $directory"
    [[ -z "$(git -C "$directory" status --porcelain)" ]] ||
      die "작업 중인 변경이 있습니다. $directory"
    if [[ "$(git -C "$directory" rev-parse HEAD)" == "$sha" ]]; then
      return
    fi
    die "기존 체크아웃과 핀이 다릅니다. 새 사용자 데이터 디렉터리에서 검토하세요. $directory"
  fi
  [[ ! -e "$directory" ]] || die "기존 경로가 있습니다. $directory"
  local staging
  staging="$(mktemp -d "$tools_dir/.plugin.XXXXXX")"
  git -C "$staging" init --quiet
  git -C "$staging" remote add origin "$origin"
  git -C "$staging" fetch --quiet --depth=1 origin "$sha"
  git -C "$staging" checkout --quiet --detach FETCH_HEAD
  [[ "$(git -C "$staging" rev-parse HEAD)" == "$sha" ]] ||
    die "고정한 SHA를 확인하지 못했습니다. $staging"
  mv -T -- "$staging" "$directory"
}

prepare_source https://github.com/upstash/context7.git "$tools_dir/context7" "$context7_sha"
prepare_source https://github.com/mksglu/context-mode.git "$tools_dir/context-mode" "$context_mode_sha"
prepare_source https://github.com/microsoft/TokenEconomizer.git "$tools_dir/TokenEconomizer" "$token_economizer_sha"

installed_version="$(node -e 'try { console.log(require(process.argv[1]).version) } catch {}' \
  "$npm_prefix/lib/node_modules/context-mode/package.json")"
if [[ "$installed_version" != "$context_mode_version" ]]; then
  npm install --global --engine-strict --prefix "$npm_prefix" "context-mode@$context_mode_version"
fi
export PATH="$npm_prefix/bin:$PATH"
npm ls --global --prefix "$npm_prefix" --depth=0 context-mode
printf '후속 셸에 추가할 경로 %q\n' "$npm_prefix/bin"
printf '고정 소스와 Hook을 검토한 뒤 온보딩 문서의 CLI 명령으로 필요한 항목만 등록하세요.\n'
