"""Record merged legacy assignments for Cloud scheduling."""

from datetime import datetime, timezone
import json
import re
import subprocess

from codex_cloud_result import REPO, SHA
from codex_cloud_session import ASSIGNMENT_KEY, git


LEGACY_BRANCH = re.compile(
    r"(?:feature|feat|fix|test|refactor|chore|docs|style)/(?:be|fe|infra|common)/[1-9][0-9]*-[a-z0-9-]+"
)


def verified_merge(number):
    if number < 1:
        raise ValueError("머지된 PR 번호가 필요합니다")
    try:
        output = subprocess.check_output(
            ["gh", "pr", "view", str(number), "--repo", REPO,
             "--json", "number,state,baseRefName,headRefName,headRefOid,mergeCommit,isCrossRepository"],
            encoding="utf-8", timeout=25,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
        )
        pr = json.loads(output)
    except (subprocess.SubprocessError, UnicodeError, ValueError) as error:
        raise ValueError("GitHub에서 PR 머지 근거를 읽지 못했습니다") from error
    if not isinstance(pr, dict):
        raise ValueError("GitHub PR 응답을 확인하세요")
    branch = pr.get("headRefName")
    commit = pr.get("mergeCommit")
    merge_sha = commit.get("oid") if isinstance(commit, dict) else None
    head_sha = pr.get("headRefOid")
    if (pr.get("number") != number or pr.get("state") != "MERGED" or pr.get("baseRefName") != "develop"
            or pr.get("isCrossRepository") is not False or not isinstance(branch, str)
            or not LEGACY_BRANCH.fullmatch(branch) or not isinstance(merge_sha, str)
            or not SHA.fullmatch(merge_sha) or not isinstance(head_sha, str) or not SHA.fullmatch(head_sha)):
        raise ValueError("같은 저장소의 develop에 머지된 전용 PR만 대조할 수 있습니다")
    git("merge-base", "--is-ancestor", merge_sha, "origin/develop")
    remote = git("ls-remote", "--heads", "origin", f"refs/heads/{branch}")
    if remote and remote != f"{head_sha}\trefs/heads/{branch}":
        raise ValueError("머지된 전용 브랜치에 원격 후속 변경이 있습니다")
    return branch, merge_sha


def reconcile_merged_assignment(db, slot, task_key, pr_number, branch, merge_sha, generation):
    slug = branch.rsplit("/", 1)[-1]
    if not ASSIGNMENT_KEY.fullmatch(task_key) or not (
        task_key == slug or task_key.endswith("-" + slug)
    ):
        raise ValueError("레거시 배정 키가 머지된 전용 브랜치와 일치하지 않습니다")
    rows = db.execute("""SELECT id, body FROM messages
                         WHERE sender='supervisor' AND recipient=? AND task_key=? AND state='started'""",
                      (slot, task_key)).fetchall()
    branch_token = rf"(?<![A-Za-z0-9_./-]){re.escape(branch)}(?![A-Za-z0-9_/-]|\.[A-Za-z0-9_/-])"
    if len(rows) != 1 or not re.search(branch_token, rows[0]["body"]):
        raise ValueError("해당 슬롯에서 착수한 단일 레거시 배정의 전용 브랜치를 확인하세요")
    message_id = rows[0]["id"]
    db.execute("""CREATE TABLE IF NOT EXISTS cloud_merged_assignments (
        message_id TEXT PRIMARY KEY REFERENCES messages(id),
        pr_number INTEGER NOT NULL UNIQUE, branch TEXT NOT NULL, merge_sha TEXT NOT NULL,
        supervisor_generation INTEGER NOT NULL, recorded_at TEXT NOT NULL)""")
    before = db.execute("""SELECT pr_number, branch, merge_sha FROM cloud_merged_assignments
                           WHERE message_id=?""", (message_id,)).fetchone()
    evidence = (pr_number, branch, merge_sha)
    if before is not None and tuple(before) != evidence:
        raise ValueError("동일 배정에 다른 머지 근거가 이미 기록되어 있습니다")
    if before is None:
        db.execute("INSERT INTO cloud_merged_assignments VALUES (?, ?, ?, ?, ?, ?)",
                   (message_id, *evidence, generation, datetime.now(timezone.utc).isoformat()))
    return {"slot": slot, "task_key": task_key, "pr": pr_number, "merge_sha": merge_sha}
