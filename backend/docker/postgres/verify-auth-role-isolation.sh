#!/usr/bin/env bash
set -euo pipefail

script_dir="$(cd -- "$(dirname -- "$0")" && pwd)"
scratch_dir="$(mktemp -d)"
cid_file="$scratch_dir/container-id"

cleanup() {
  local status=$?
  if [[ -s "$cid_file" ]]; then
    docker rm --force --volumes "$(cat "$cid_file")" >/dev/null || status=1
  fi
  rm -f -- "$cid_file"
  rmdir -- "$scratch_dir"
  exit "$status"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

docker run --detach --cidfile "$cid_file" \
  --network none --label com.commercefoundry.test=auth-role-isolation \
  --tmpfs /var/lib/postgresql/data \
  --env POSTGRES_DB=commerce_foundry \
  --env POSTGRES_HOST_AUTH_METHOD=trust \
  postgres:17-alpine postgres -c listen_addresses='' >/dev/null
container="$(cat "$cid_file")"

for ((attempt = 0; attempt < 30; attempt++)); do
  # initdb의 임시 서버가 종료되고 PID 1의 최종 서버가 준비될 때까지 기다린다.
  if docker exec "$container" sh -c '
    test "$(cat /proc/1/comm)" = postgres &&
      pg_isready --quiet --host /var/run/postgresql --username postgres --dbname commerce_foundry
  ' >/dev/null 2>&1; then
    docker exec --interactive "$container" \
      psql --no-psqlrc --set=ON_ERROR_STOP=1 --host=/var/run/postgresql \
      --username=postgres --dbname=commerce_foundry \
      < "$script_dir/auth-role-isolation-test.sql"
    exit 0
  fi
  sleep 1
done

echo '격리 PostgreSQL이 30초 안에 준비되지 않았습니다.' >&2
docker logs "$container" >&2 || true
exit 1
