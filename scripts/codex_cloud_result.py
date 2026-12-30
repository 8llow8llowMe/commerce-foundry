"""Validate a reviewed Cloud patch against an isolated worktree without applying it."""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import subprocess
import sys
import tempfile

REPO = "8llow8llowMe/commerce-foundry"
ROOT = Path(__file__).resolve().parents[1]
SHA = re.compile(r"[0-9a-f]{40}")
TASK_ID = re.compile(r"[a-zA-Z0-9_-]{1,160}")
ORIGIN = re.compile(r"(?:https://github\.com/|ssh://git@github\.com/|git@github\.com:)"
                    + re.escape(REPO) + r"(?:\.git)?", re.I)


def git_environment():
    # The real worktree and index must be checked even when invoked from a Git hook.
    return {key: value for key, value in os.environ.items() if not key.startswith("GIT_")}


def git(cwd, *args, env=None, patch=None, check=True):
    return subprocess.run(["git", "--no-optional-locks", "-C", str(cwd), *args],
                          env=git_environment() if env is None else env, input=patch,
                          capture_output=True, timeout=20, check=check,
                          creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))


def git_apply(worktree, *args, patch, env=None, check=True):
    return git(worktree, "-c", "apply.ignoreWhitespace=no", "apply", "--whitespace=nowarn",
               *args, "-", env=env, patch=patch, check=check)


def git_path(cwd, *args):
    value = git(cwd, "rev-parse", "--path-format=absolute", *args).stdout.decode("utf-8").rstrip("\r\n")
    return Path(value).resolve()


def validate_worktree(root, worktree, base, *, clean=True):
    common = git_path(root, "--git-common-dir")
    if (git_path(worktree, "--show-toplevel") != worktree
            or git_path(worktree, "--git-common-dir") != common
            or git_path(worktree, "--git-dir") == common):
        raise ValueError("이 저장소에 연결된 별도 워크트리의 루트를 지정하세요")
    origin = git(worktree, "remote", "get-url", "origin").stdout.decode("utf-8").strip()
    if not ORIGIN.fullmatch(origin):
        raise ValueError("워크트리 원격 저장소가 배정 저장소와 다릅니다")
    if git(worktree, "rev-parse", "HEAD").stdout.decode("ascii").strip() != base:
        raise ValueError("워크트리 HEAD가 기록한 배정 기준 SHA와 다릅니다")
    if clean and git(worktree, "status", "--porcelain=v1", "-z", "--untracked-files=all").stdout:
        raise ValueError("워크트리에 추적 또는 미추적 변경이 있습니다")


def repo_path(value):
    path = PurePosixPath(value)
    if (not path.parts or path.is_absolute() or value != path.as_posix()
            or any(part in {".", ".."} for part in path.parts)
            or any(char in value for char in ("\\", ":", "\x00", "\r", "\n"))):
        raise ValueError("소유 경로는 저장소 기준의 정확한 상대 경로여야 합니다")
    return value


def index_delta(worktree, base, env=None):
    return git(worktree, "diff", "--cached", "--raw", "--no-abbrev", "-z", "--no-renames",
               base, "--", env=env).stdout


def changed_paths(raw):
    fields = raw.split(b"\0")[:-1]
    paths = set()
    for record, path in zip(fields[::2], fields[1::2], strict=True):
        before, after, *_ = record[1:].split()
        if before in {b"120000", b"160000"} or after in {b"120000", b"160000"}:
            raise ValueError("심볼릭 링크 또는 서브모듈 변경은 별도 검토가 필요합니다")
        paths.add(repo_path(path.decode("utf-8")))
    return paths


def inspect_patch(worktree, base, patch, owned_paths):
    owned = {repo_path(path) for path in owned_paths}
    if not patch.strip() or not owned:
        raise ValueError("검토한 patch와 소유 경로가 필요합니다")
    with tempfile.TemporaryDirectory(prefix="cf-cloud-result-") as directory:
        temp = Path(directory)
        objects = temp / "objects"
        objects.mkdir()
        info = objects / "info"
        info.mkdir()
        alternates = git_path(worktree, "--git-path", "objects")
        (info / "alternates").write_text(f"{alternates.as_posix()}\n", encoding="utf-8", newline="\n")
        env = {**git_environment(), "GIT_INDEX_FILE": str(temp / "index"), "GIT_OBJECT_DIRECTORY": str(objects)}
        git(worktree, "read-tree", base, env=env)
        for flags, candidate in (([], "READY"), (["--reverse"], "ALREADY_PRESENT")):
            check = git_apply(worktree, "--cached", "--check", *flags, env=env, patch=patch, check=False)
            if check.returncode:
                continue
            git_apply(worktree, "--cached", *flags, env=env, patch=patch)
            delta = index_delta(worktree, base, env)
            paths = changed_paths(delta)
            if not paths:
                raise ValueError("적용 가능한 변경 경로가 없습니다")
            if not paths <= owned:
                raise ValueError("소유 범위를 벗어난 변경이 있습니다")
            return candidate, sorted(paths), delta
    return "CONFLICT", [], b""


def preflight(root, worktree, base, task, patch, owned_paths):
    if not SHA.fullmatch(base) or not TASK_ID.fullmatch(task):
        raise ValueError("배정 기준은 40자리 SHA와 확인한 Cloud Task ID가 필요합니다")
    worktree = worktree.resolve()
    validate_worktree(root, worktree, base)
    state, paths, _ = inspect_patch(worktree, base, patch, owned_paths)
    validate_worktree(root, worktree, base)
    return {"state": state, "task": task, "base": base, "patch_sha256": hashlib.sha256(patch).hexdigest(),
            "paths": paths}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--worktree", type=Path, required=True)
    parser.add_argument("--base", required=True)
    parser.add_argument("--task", required=True)
    parser.add_argument("--patch", type=Path, required=True)
    parser.add_argument("--owned-path", action="append", required=True)
    args = parser.parse_args()
    try:
        result = preflight(ROOT, args.worktree, args.base, args.task, args.patch.read_bytes(), args.owned_path)
    except (OSError, ValueError, subprocess.SubprocessError) as exc:
        print(f"Cloud 결과 사전 검증 실패: {exc}", file=sys.stderr)
        return 1
    print(json.dumps(result, ensure_ascii=False))
    return int(result["state"] == "CONFLICT")


if __name__ == "__main__":
    raise SystemExit(main())
