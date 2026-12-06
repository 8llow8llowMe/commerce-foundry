"""Import a reviewed interactive Cloud patch into a detached result worktree."""
from __future__ import annotations

import argparse
from contextlib import closing, contextmanager
import hashlib
import json
import os
from pathlib import Path
import sqlite3
import subprocess
import sys

from codex_cloud_result import REPO, ROOT, SHA, git, git_apply, git_path, index_delta, inspect_patch, validate_worktree
from codex_cloud_session import SESSION_ID
from codex_team import SUPERVISOR, Team, state_path


def recorded_result(team, supervisor, attempt):
    with team.db:
        team.db.execute("BEGIN")
        team.actor(SUPERVISOR, supervisor)
        columns = {row["name"] for row in team.db.execute("PRAGMA table_info(cloud_task_attempts)")}
        if "thread_id" not in columns:
            raise ValueError("대화형 Cloud 배정 장부가 없습니다")
        row = team.db.execute(
            "SELECT thread_id, branch, base_sha, state FROM cloud_task_attempts WHERE attempt=?", (attempt,)
        ).fetchone()
        if (row is None or row["state"] != "SUCCEEDED" or not row["branch"]
                or not SESSION_ID.fullmatch(row["thread_id"] or "") or not SHA.fullmatch(row["base_sha"])):
            raise ValueError("감독이 성공과 세션 ID를 기록한 대화형 Cloud 배정을 지정하세요")
        return dict(row)


def detached(root, worktree, base, *, clean):
    validate_worktree(root, worktree, base, clean=clean)
    if git(worktree, "symbolic-ref", "--quiet", "HEAD", check=False).returncode != 1:
        raise ValueError("별도 detached 결과 워크트리를 지정하세요")


def exact_staged_result(worktree, base, delta):
    return (index_delta(worktree, base) == delta
            and git(worktree, "diff", "--quiet", "--no-ext-diff", "--no-textconv", "--", check=False).returncode == 0
            and not git(worktree, "ls-files", "--others", "--exclude-standard", "-z").stdout)


@contextmanager
def result_lock(worktree):
    # Keep the lock inode in the worktree's Git metadata. Closing the handle
    # releases the lock on both normal exit and interruption.
    with (git_path(worktree, "--git-dir") / "cloud-result-import.lock").open("a+b") as lock:
        lock.seek(0)
        try:
            if os.name == "nt":
                import msvcrt

                msvcrt.locking(lock.fileno(), msvcrt.LK_NBLCK, 1)
            else:
                import fcntl

                fcntl.flock(lock.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
        except OSError as exc:
            raise ValueError("결과 워크트리의 다른 가져오기가 진행 중인지 확인하세요") from exc
        yield


def import_patch(root, worktree, record, evidence, patch, owned_paths):
    base = record["base_sha"]
    digest = hashlib.sha256(patch).hexdigest()
    expected_evidence = {
        "repo": REPO, "branch": record["branch"], "base_sha": base,
        "session_id": record["thread_id"], "patch_sha256": digest,
    }
    if evidence != expected_evidence:
        raise ValueError("Cloud 결과의 세션·저장소·브랜치·기준 SHA·SHA-256을 배정 및 patch와 대조하세요")

    worktree = worktree.resolve()
    detached(root, worktree, base, clean=False)
    with result_lock(worktree):
        state, paths, delta = inspect_patch(worktree, base, patch, owned_paths)
        result = {**expected_evidence, "state": state, "paths": paths}
        if state != "READY":
            detached(root, worktree, base, clean=True)
            return result
        if exact_staged_result(worktree, base, delta):
            detached(root, worktree, base, clean=False)
            return {**result, "state": "ALREADY_PRESENT"}

        detached(root, worktree, base, clean=True)
        applied = git_apply(worktree, "--index", patch=patch, check=False)
        detached(root, worktree, base, clean=False)
        if not exact_staged_result(worktree, base, delta):
            raise ValueError("Cloud 결과 적용 상태를 확정할 수 없습니다. 결과 워크트리를 검토하세요")
        return {**result, "state": "APPLIED" if applied.returncode == 0 else "ALREADY_PRESENT"}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--attempt", required=True)
    parser.add_argument("--worktree", type=Path, required=True)
    parser.add_argument("--evidence", type=Path, required=True)
    parser.add_argument("--patch", type=Path, required=True)
    parser.add_argument("--owned-path", action="append", required=True)
    args = parser.parse_args()
    supervisor = os.environ.get("CODEX_THREAD_ID")
    if not supervisor:
        parser.error("등록된 감독의 CODEX_THREAD_ID가 필요합니다")

    try:
        with closing(Team(state_path(), readonly=True)) as team:
            record = recorded_result(team, supervisor, args.attempt)
        evidence = json.loads(args.evidence.read_text(encoding="utf-8-sig"))
        result = import_patch(ROOT, args.worktree, record, evidence, args.patch.read_bytes(), args.owned_path)
    except (OSError, ValueError, sqlite3.Error, subprocess.SubprocessError) as exc:
        print(f"Cloud 결과 수집 실패: {exc}", file=sys.stderr)
        return 1
    print(json.dumps({"attempt": args.attempt, **result}, ensure_ascii=False))
    return int(result["state"] == "CONFLICT")


if __name__ == "__main__":
    raise SystemExit(main())
