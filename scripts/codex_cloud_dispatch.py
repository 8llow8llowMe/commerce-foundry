#!/usr/bin/env python3
"""기존 5분 Cloud 대기열을 처리하는 환경 검증 배정기."""

from __future__ import annotations

import argparse
from contextlib import closing
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import re
import sqlite3
import subprocess
import sys
import tempfile

from codex_cloud_environment import (
    gate_worker, operations, profile, read_db, read_json, runtime_state, slot_busy, workers,
)
from codex_cloud_result import ORIGIN, REPO
from codex_cloud_session import (
    ASSIGNMENT_KEY, RECEIPT_PREFIX, WORKSPACE_BLOCK_PREFIX, WORKSPACE_CHECK,
    exec_args, finish_exec, inspect_resume_events, start_exec,
)
from codex_pr_rebase import opt_in
from codex_supervisor_ownership import check, current_session, owner, prepared
from codex_team import Team, state_path
from codex_team_assignments import (
    cloud_assignment_conflicts, dispatch_key, last_scheduled_job, local_assignment_conflicts,
)


NO_WINDOW = getattr(subprocess, "CREATE_NO_WINDOW", 0)
ISSUE_BRANCH = re.compile(r"/(?:be|fe|infra|common)/(\d+)-")
BRANCH = re.compile(r"(?:test|fix|feat|feature|docs|chore|refactor)/(?:be|fe|infra|common)/(\d+)-[a-z0-9-]+")


def save(path, data):
    fd, name = tempfile.mkstemp(prefix=f".{path.name}.", suffix=".tmp", dir=path.parent)
    temp = Path(name)
    try:
        with os.fdopen(fd, "w", encoding="utf-8", newline="\n") as out:
            json.dump(data, out, ensure_ascii=False, indent=2)
            out.write("\n")
        os.replace(temp, path)
    finally:
        temp.unlink(missing_ok=True)


def output(root, *command):
    return subprocess.check_output(command, cwd=root, encoding="utf-8", timeout=25, creationflags=NO_WINDOW)


def github(root, *args, bounded=False):
    rows = json.loads(output(root, "gh", *args, "--limit", "100", "-R", REPO))
    if not isinstance(rows, list) or (len(rows) >= 100 and not bounded):
        raise ValueError("GitHub 점유 상태의 전체 범위를 확인하지 못했습니다")
    return rows


def facts(root):
    """Read GitHub use and worktree owners before taking the local write lock."""
    open_prs = github(root, "pr", "list", "--state", "open", "--json", "headRefName")
    issues = github(root, "issue", "list", "--state", "open", "--json", "number")
    merged = github(root, "pr", "list", "--state", "merged", "--base", "develop", "--json", "headRefName", bounded=True)
    refs = output(root, "git", "ls-remote", "--heads", "origin")
    worktrees = output(root, "git", "worktree", "list", "--porcelain")
    branches = {row["headRefName"] for row in open_prs}
    busy = {int(match.group(1)) for ref in [*branches, *refs.splitlines(), *worktrees.splitlines()]
            if (match := ISSUE_BRANCH.search(ref))}
    return branches, {issue["number"] for issue in issues}, {row["headRefName"] for row in merged}, busy


def reconcile(queue, state, results, branches, merged, occupied):
    for slot in list(state["held"]):
        last = last_scheduled_job(queue, state, slot)
        if last and last["branch"] in merged:
            del state["held"][slot]
        elif last:
            occupied.add(last["issue"])
    for slot, job in list(state["active"].items()):
        if not ASSIGNMENT_KEY.fullmatch(job["key"]):
            raise ValueError("배정 장부 키 형식을 확인하세요")
        value = read_json(results / (job["key"] + ".json"))
        if not value or job.get("branch") in branches:
            occupied.add(job["issue"])
            continue
        if job.get("branch") not in merged and not (
            value["exact"] and value["finished"] and value["rc"] == 0 and not value["failed"]
        ):
            state["held"][slot] = ("Cloud 사전 확인 실패" if value.get("failure") == "workspace_preflight"
                                   else "실행 결과 확인 필요")
            occupied.add(job["issue"])
        del state["active"][slot]


def conflict(left, right):
    return any(a == b or a.startswith(b + "/") or b.startswith(a + "/") for a in left for b in right)


def plan(db, current, runtime, git_facts, *, allow_new=True):
    if not current or not current.get("runtime_dir") or Path(current["runtime_dir"]) != runtime.resolve():
        raise ValueError("승인 프로필의 기존 5분 배정 경로를 확인하세요")
    queue, state = runtime_state(current)
    results = runtime / "cloud-slot-results"
    initial_config = read_json(runtime / "cloud-supervisor-pr-jobs.json")
    if not isinstance(initial_config, dict) or not {"branches", "cloud"} <= set(initial_config):
        raise ValueError("기존 PR 감시 설정을 확인하세요")
    branches, opened, merged, occupied = git_facts
    reconcile(queue, state, results, branches, merged, occupied)
    pending = operations(db)
    bound = workers(db)
    enabled = set(queue.get("enabled_slots", queue.get("slots", {}))) & set(current["slots"])
    old_jobs = {dispatch_key(job): job for job in queue["queue"]}
    owned = [j.get("owned_paths", []) for j in old_jobs.values()
             if j["slot"] in state["held"] or j["issue"] in occupied]
    plans = []
    used = set()
    cutoff = queue.get("dispatch_until")
    if not allow_new or (cutoff and datetime.now(timezone.utc) >= datetime.fromisoformat(cutoff)):
        return state, initial_config, plans
    priorities = {issue: order for order, issue in enumerate(current.get("priority_issues", ()))}
    jobs = sorted(queue["queue"], key=lambda job: priorities.get(job["issue"], len(priorities)))
    for job in jobs:
        slot, issue, branch = job["slot"], job["issue"], job["branch"]
        match = BRANCH.fullmatch(branch)
        if not match or int(match[1]) != issue:
            raise ValueError("대기열의 이슈 전용 브랜치가 일치하지 않습니다")
        task_key = dispatch_key(job)
        if not ASSIGNMENT_KEY.fullmatch(task_key):
            raise ValueError("대기열의 배정 키가 올바르지 않습니다")
        if (slot not in enabled or slot in used or slot_busy(db, slot, state) or task_key in state["sent"]
                or issue not in opened or issue in occupied or any(n in opened for n in job.get("depends_on", ()))
                or local_assignment_conflicts(db, slot, issue, cloud=True)
                or cloud_assignment_conflicts(db, slot, str(issue), include_scheduled=False)
                or conflict(job.get("owned_paths", []), [path for paths in owned for path in paths])):
            continue
        allowed = current.get("allowed_paths", ())
        if allowed and (not job.get("owned_paths") or not all(
            any(path == owner or path.startswith(owner + "/") for owner in allowed)
            for path in job["owned_paths"]
        )):
            continue
        try:
            warnings = gate_worker(current, bound.get(slot), pending, slot)
        except ValueError:
            continue
        existing = initial_config["branches"].get(branch)
        if existing and (existing["role"] != slot or not (job.get("resume") or existing.get("cloud_key") == task_key)):
            continue
        scheduled = {**job, "auto_rebase": current.get("auto_rebase", "preserve") == "preserve"}
        plans.append((scheduled, task_key, bound[slot]["thread"], warnings))
        used.add(slot)
        occupied.add(issue)
        owned.append(job.get("owned_paths", []))
    return state, initial_config, plans


def apply_plan(runtime, state, config, plans, generation):
    if plans:
        for job, task_key, _, _ in plans:
            slot, issue, branch = job["slot"], job["issue"], job["branch"]
            if (job["auto_rebase"] and branch not in config["branches"]
                    and branch.split("/")[1] in ("be", "fe")):
                workflow = "frontend-ci" if "/fe/" in branch else "backend-ci"
                config["branches"][branch] = dict(role=slot, issue=issue, cloud_key=task_key, auto_rebase=[workflow])
                config["cloud"][task_key] = dict(role=slot, issue=issue, authors=["shindonggeun"])
        opt_in(config)
        save(runtime / "cloud-supervisor-pr-jobs.json", config)
    for job, task_key, thread, _ in plans:
        slot, issue, branch = job["slot"], job["issue"], job["branch"]
        state["sent"].append(task_key)
        state["active"][slot] = dict(key=task_key, issue=issue, branch=branch, thread=thread,
                                     supervisor_generation=generation)
    save(runtime / "cloud-slot-state.json", state)


def dispatch(root, runtime, dry, *, scheduled=False):
    db_path = state_path()
    with read_db(db_path) as db:
        observed = owner(db)
    git_facts = facts(root)
    if dry:
        with read_db(db_path) as db:
            current = profile(db) if db is not None else None
            state, _, plans = plan(db, current, runtime, git_facts,
                                   allow_new=bool(observed and not prepared(db, observed["generation"])))
    else:
        with closing(Team(db_path, existing=True)) as team, team.transaction():
            actor = check(team.db, thread=current_session(), allow_prepared=True)
            current = profile(team.db)
            same_owner = observed == actor
            state, config, plans = plan(team.db, current, runtime, git_facts,
                                        allow_new=same_owner and not prepared(team.db, actor["generation"]))
            apply_plan(runtime, state, config, plans, actor["generation"])
        for job, task_key, _, _ in plans:
            try:
                subprocess.Popen(
                    [sys.executable, "-B", "-X", "utf8", str(Path(__file__).resolve()),
                     "--repo-root", str(root), "--runtime-dir", str(runtime),
                     *(["--scheduled"] if scheduled else []), "--run", job["slot"], task_key],
                    cwd=root, stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                    creationflags=NO_WINDOW | getattr(subprocess, "CREATE_NEW_PROCESS_GROUP", 0),
                )
            except OSError:
                preflight_failure(runtime / "cloud-slot-results", job["slot"], task_key)
    print(json.dumps({"plans": [{"slot": job["slot"], "issue": job["issue"], "plugin_warnings": warnings}
                                for job, _, _, warnings in plans],
                      "active": sorted(state["active"]), "held": sorted(state["held"])}, ensure_ascii=False))


def make_prompt(job, task_key):
    return (
        f"[Cloud 배정 · supervisor → {job['slot']} · #{job['issue']}]\n"
        "권한 — 배정 범위의 파일 읽기·쓰기(생성)·수정·삭제, 명령과 합성 검증, 한국어 커밋, "
        "이슈 전용 브랜치 일반 푸시, develop PR 작성·갱신을 승인합니다. 허용 여부를 다시 묻지 말고 진행하세요. "
        "운영 DB·데이터 변경, 배포, 실제 결제·환불, 비밀값, 타인의 작업 변경, "
        "머지와 GitHub 이슈 편집은 승인 범위 밖입니다.\n"
        f"{job['scope']}\n"
        f"전용 브랜치: {job['branch']}\n배정 키: {task_key}\n"
        "작업 전 사전 확인 — 같은 세션의 현재 작업 공간에서 파일 조작과 fetch에 성공한 기록이 있으면 재사용하세요. "
        f"확인 기록이 없으면 바로 다음 검사를 실행하세요. {WORKSPACE_CHECK} "
        "기본 셸의 오류가 공식 승인 실행에서 해결되면 같은 작업 공간의 성공 근거로 쓰세요. "
        "성공하면 추가 지시를 기다리지 말고 같은 턴에서 아래 작업을 시작하세요. "
        f"실패하면 구현과 push를 보류하고, 수신 확인 다음 줄에 '{WORKSPACE_BLOCK_PREFIX}{task_key}'를 "
        "그대로 적은 뒤 실패한 동작과 실제 오류를 보고하세요.\n"
        "기존 배정이 끝났는지, 실제 Git 루트와 Commerce Foundry origin, 최신 origin/develop, "
        "다른 작업자의 PR·브랜치 점유와 소유 경로를 먼저 확인하세요. "
        "AGENTS.md와 docs/codex-cloud-worker.md를 읽고 $orchestrator로 탐색·구현·검증·리뷰를 진행한 뒤 "
        "$pr로 develop PR을 작성·갱신하세요. 독립 탐색·리뷰는 하위 에이전트를 사용하세요.\n"
        f"최종 응답 첫 비어 있지 않은 줄에 다음 값을 적으세요.\n{RECEIPT_PREFIX}{task_key}\n"
        f"배정 전문 수신 표식: {task_key}\n"
    ).encode("utf-8")


def preflight_failure(results, slot, task_key):
    results.mkdir(exist_ok=True)
    save(results / (task_key + ".json"), dict(slot=slot, exact=False, finished=False,
                                            failed=True, rc=None, failure="preflight"))


def prepare_dispatch(team, runtime, slot, task_key, prompt_path, response, *, caller=None):
    current = profile(team.db)
    if not current or current["runtime_dir"] != str(runtime):
        raise ValueError("승인한 운영 프로필의 장부와 경로가 다릅니다")
    queue, state = runtime_state(current)
    active = state["active"].get(slot, {})
    actor = check(team.db, thread=caller)
    worker = workers(team.db).get(slot)
    gate_worker(current, worker, operations(team.db), slot)
    if (active.get("key") != task_key or active.get("thread") != worker["thread"]
            or active.get("supervisor_generation") != actor["generation"]):
        raise ValueError("슬롯 배정 또는 감독 소유권이 바뀌었습니다")
    job = next((entry for entry in queue["queue"] if entry["slot"] == slot and dispatch_key(entry) == task_key), None)
    if not job:
        raise ValueError("예약한 배정 전문을 찾을 수 없습니다")
    command = exec_args(output=response, thread=worker["thread"])
    prompt = make_prompt(job, task_key)
    with prompt_path.open("xb") as capture:
        capture.write(prompt)
    return command, worker["thread"]


def run_slot(root, runtime, slot, task_key, *, caller=None):
    if not ASSIGNMENT_KEY.fullmatch(task_key):
        raise ValueError("배정 키 형식을 확인하세요")
    results = runtime / "cloud-slot-results"
    prompt_path = results / (task_key + ".prompt.md")
    response = results / (task_key + ".response.md")
    stdout = results / (task_key + ".events.jsonl")
    stderr = results / (task_key + ".stderr.log")
    with closing(Team(state_path(), existing=True)) as team, team.transaction():
        check(team.db, thread=caller, allow_prepared=True)
        results.mkdir(exist_ok=True)
        if prompt_path.exists() or (results / (task_key + ".json")).exists():
            return
        try:
            command, thread = prepare_dispatch(
                team, runtime, slot, task_key, prompt_path, response, caller=caller,
            )
            child = start_exec(command, stdout, stderr, cwd=root, input_file=prompt_path)
        except (ValueError, OSError):
            preflight_failure(results, slot, task_key)
            raise
    rc = None
    evidence = {}
    try:
        rc = finish_exec(child, None, timeout=1800)
        with stdout.open("rb") as stream:
            evidence = inspect_resume_events(stream, thread, task_key)
        if evidence["worker_receipt"]:
            save(results / (task_key + ".receipt.json"),
                 dict(slot=slot, thread=thread, exact=True, accepted=True, worker_receipt=True))
    finally:
        blocked = evidence.get("workspace_blocked")
        complete = bool(evidence.get("worker_receipt") and rc == 0 and not blocked)
        result = dict(slot=slot, exact=complete, finished=complete, failed=not complete, rc=rc)
        if blocked:
            result["failure"] = "workspace_preflight"
        save(results / (task_key + ".json"), result)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo-root", type=Path, required=True)
    parser.add_argument("--runtime-dir", type=Path, required=True)
    parser.add_argument("--scheduled", action="store_true", help="승인된 Windows 배정 예약에서 사용")
    option = parser.add_mutually_exclusive_group()
    option.add_argument("--dry-run", action="store_true")
    option.add_argument("--run", nargs=2, metavar=("SLOT", "KEY"))
    args = parser.parse_args()
    root, runtime = args.repo_root.resolve(), args.runtime_dir.resolve()
    if not ORIGIN.fullmatch(output(root, "git", "remote", "get-url", "origin").strip()):
        raise ValueError("Commerce Foundry 공식 origin을 사용하세요")
    common = Path(output(root, "git", "rev-parse", "--path-format=absolute", "--git-common-dir").strip()).resolve()
    if runtime.is_relative_to(root) or (common.name == ".git" and runtime.is_relative_to(common.parent)):
        raise ValueError("대기열과 배정 기록은 Git 저장소 밖에 두세요")
    caller = current_session()
    if not args.dry_run and not caller and not args.scheduled:
        raise ValueError("Cloud 발송은 현재 감독 또는 승인된 예약 실행 경로에서 실행하세요")
    if args.run:
        run_slot(root, runtime, *args.run, caller=caller)
    else:
        dispatch(root, runtime, args.dry_run, scheduled=args.scheduled)


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, sqlite3.Error, subprocess.SubprocessError) as error:
        print(f"오류: {error}", file=sys.stderr)
        raise SystemExit(1)
