#!/usr/bin/env bash
set -euo pipefail

chmod +x gradlew

memory_events() {
  local events=/sys/fs/cgroup/memory.events
  if [[ -r "$events" ]]; then
    awk '$1 ~ /^(oom|oom_kill)$/ && $2 ~ /^[0-9]+$/ { printf "%s=%s ", $1, $2 }' "$events" 2>/dev/null || true
  fi
}

memory_before="$(memory_events)"
status=0
./gradlew :service:product-service:test :service:product-service:bootJar --no-daemon --no-build-cache --stacktrace || status=$?

if (( status != 0 )); then
  memory_after="$(memory_events)"
  printf 'Builder cgroup memory.events before: %s\n' "${memory_before:-unavailable}"
  printf 'Builder cgroup memory.events after: %s\n' "${memory_after:-unavailable}"
fi

exit "$status"
