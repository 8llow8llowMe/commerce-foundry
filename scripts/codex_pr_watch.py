#!/usr/bin/env python3
"""Observe registered PRs once and write durable supervisor inbox events."""
from __future__ import annotations

import argparse
from contextlib import closing
from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import sqlite3
import subprocess
import sys

from codex_cloud_reports import record_cloud_reports, record_cloud_summary
from codex_pr_rebase import opt_in, run_auto_rebase
from codex_supervisor_ownership import current_session, owner
from codex_team import ROOT, Team, state_path


REPO = "8llow8llowMe/commerce-foundry"
LIST_FIELDS = ("number,state,headRefName,headRefOid,headRepositoryOwner,"
               "isCrossRepository,isDraft,createdAt,url,mergeCommit")
DETAIL_FIELDS = "headRefOid,mergeable,mergeStateStatus,statusCheckRollup"
FAILED = {"FAILURE", "TIMED_OUT", "STARTUP_FAILURE", "ACTION_REQUIRED"}
PASSED = {"SUCCESS", "SKIPPED", "NEUTRAL"}
INTERRUPTED = {"CANCELLED", "STALE"}
FINISHED_CONTEXT = {"SUCCESS", "FAILURE", "ERROR"}
LOOKUP_ERRORS = (RuntimeError, ValueError, OSError, subprocess.SubprocessError)
FOLLOWUPS = {
    "merged": ("GitHub 머지를 감지했습니다. develop 통합, 정확한 PR HEAD, 검증과 소유 해제를 대조하세요. "
               "clean 상태와 반영을 확인한 워크트리·브랜치만 정리하고, 실제 완료 항목만 이슈에 반영하세요."),
    "conflict": "충돌 범위와 담당 슬롯을 확인하고 담당 세션에 충돌 해결과 재검증을 요청하세요.",
    "failed": "실패 로그를 확인하고 담당 세션에 최소 수정, 재검증과 같은 PR 갱신을 요청하세요.",
    "interrupted": "최신 PR HEAD와 체크를 대조하고, 새 실행이 없으면 해당 CI의 재검증 필요 여부를 확인하세요.",
}


def gh_json(*arguments):
    result = subprocess.run(["gh", "pr", *arguments, "--repo", REPO], cwd=ROOT,
                            capture_output=True, text=True, encoding="utf-8", timeout=25,
                            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
    if result.returncode:
        raise RuntimeError(f"GitHub PR {arguments[0]} 조회 실패: {result.stderr.strip()}")
    return json.loads(result.stdout)


def match_pr(pr, config, since):
    job = config["branches"].get(pr["headRefName"])
    owner = (pr.get("headRepositoryOwner") or {}).get("login", "").casefold()
    if job and not pr["isCrossRepository"] and not pr["isDraft"] and owner == REPO.split("/")[0].casefold():
        if datetime.fromisoformat(pr["createdAt"]) >= since:
            return job
    return None


def interruption_names(interruptions, checks):
    passed = {}
    for check in checks:
        if check.get("name") and check.get("status") == "COMPLETED" and check.get("conclusion") in PASSED:
            identity = check.get("workflowName"), check["name"]
            passed.setdefault(identity, []).append(check)

    names = set()
    for check in interruptions:
        identity = check.get("workflowName"), check.get("name")
        matching = passed.get(identity)
        if matching:
            try:
                started = datetime.fromisoformat(check["startedAt"])
                if any(datetime.fromisoformat(other["startedAt"]) >= started for other in matching):
                    continue
            except (KeyError, TypeError, ValueError):
                # The rollup may contain old cancelled runs beside a passed retry.
                continue
        names.add(f"{check.get('name') or 'check'} ({check['conclusion']})")
    return ", ".join(sorted(names))


def events(pr, fetch, ci=None, *, report_interruption=False):
    number, head = pr["number"], pr["headRefOid"]
    if pr["state"] == "MERGED":
        merged = (pr.get("mergeCommit") or {}).get("oid")
        if merged:
            yield "merged", f"merged:{number}:{merged}", f"머지 감지 · {merged}"
        return
    if pr["state"] != "OPEN":
        return
    yield "opened", f"opened:{number}", "열린 PR 감지"
    details = fetch("view", str(number), "--json", DETAIL_FIELDS)
    if details["headRefOid"] != head:
        return
    if details["mergeable"] == "CONFLICTING" or details["mergeStateStatus"] == "DIRTY":
        yield "conflict", f"conflict:{number}:{head}", "머지 충돌 감지"
    checks = details.get("statusCheckRollup") or []
    failures = sorted({check.get("name") or check.get("context") or "check" for check in checks
                       if check.get("conclusion") in FAILED or check.get("state") in {"FAILURE", "ERROR"}})
    interruptions = [check for check in checks if check.get("conclusion") in INTERRUPTED]
    complete = bool(checks) and all(
        (check.get("status") == "COMPLETED" and check.get("conclusion") in PASSED)
        or check.get("state") == "SUCCESS" for check in checks
    )
    if ci is not None:
        if failures:
            ci[number] = "CI 실패"
        elif interruptions:
            ci[number] = "CI 취소·만료 있음"
        elif complete:
            ci[number] = "CI 체크 완료"
        elif checks:
            ci[number] = "CI 결과 대기"
    if failures:
        names = ", ".join(failures)
        yield "failed", f"failed:{number}:{head}:{names}", f"CI 실패 감지 · {names}"
    elif complete:
        yield "ready", f"ready:{number}:{head}", "CI 완료 감지 · PR HEAD와 검증·리뷰 대조 필요"
    elif report_interruption and interruptions and all(
        check.get("status") == "COMPLETED" if "status" in check else check.get("state") in FINISHED_CONTEXT
        for check in checks
    ):
        if names := interruption_names(interruptions, checks):
            yield "interrupted", f"interrupted:{number}:{head}:{names}", f"CI 취소·만료 감지 · {names}"


def event_key(key):
    # A long list of failing checks may exceed the team's key limit.
    return hashlib.sha256(key.encode("utf-8")).hexdigest()


def legacy_events(state):
    for key, entry in state.items():
        parts = key.split(":", 2)
        kind = parts[0]
        if len(parts) >= 2 and parts[1].isdecimal() and kind in (*FOLLOWUPS, "opened", "ready"):
            if mid := entry.get("message"):
                yield mid, event_key(key), parts[1], kind in FOLLOWUPS


def fetch_prs(fetch=gh_json):
    return fetch("list", "--state", "all", "--base", "develop", "--limit", "100",
                 "--json", LIST_FIELDS)


def record_prs(team, config, legacy_state, fetch=gh_json, *, candidates=None, ci=None):
    since = datetime.fromisoformat(config["since"])
    if since.tzinfo is None:
        raise ValueError("감시 시작 시각 since에 시간대가 필요합니다")
    team.adopt_pr_events(legacy_events(legacy_state))
    prs = fetch_prs(fetch)
    observed = recorded = 0
    unavailable = []
    for pr in prs:
        job = match_pr(pr, config, since)
        if job is None:
            continue
        observed += 1
        if candidates is not None:
            candidates.append(pr)
        try:
            cloud_key = job.get("cloud_key")
            cloud = config.get("cloud", {}).get(cloud_key) if isinstance(cloud_key, str) else None
            cloud_matches = (isinstance(cloud, dict) and cloud.get("issue") == job["issue"]
                             and cloud.get("role") == job["role"])
            for kind, key, summary in events(pr, fetch, ci, report_interruption=cloud_matches):
                work = f"#{job['issue']} / PR #{pr['number']}"
                body = (f"{summary}\n{job['role']} · {work} · {pr['headRefName']} · HEAD {pr['headRefOid']}\n"
                        f"{pr['url']}")
                if kind in FOLLOWUPS:
                    body += "\n" + FOLLOWUPS[kind]
                _, created = team.record_pr_event(body, work, event_key(key), action_required=kind in FOLLOWUPS)
                recorded += created
        except LOOKUP_ERRORS:
            if ci is None:
                raise
            unavailable.append(f"#{pr['number']}")
    if unavailable:
        raise RuntimeError(f"PR 상세 조회 실패: {', '.join(unavailable)}")
    return observed, recorded


def watch_tick(team, config, legacy, branches, *, summary=False, caller=None):
    supervisor = owner(team.db) if branches else None
    observed_at = datetime.now(timezone.utc)
    candidates = [] if branches or summary else None
    ci = {} if summary else None
    pr_error = cloud_error = None
    try:
        observed, recorded = record_prs(team, config, legacy, candidates=candidates, ci=ci)
    except LOOKUP_ERRORS as exc:
        if not summary:
            raise
        pr_error = exc
    try:
        cloud_count = record_cloud_reports(team, config)
    except LOOKUP_ERRORS as exc:
        if not summary:
            raise
        cloud_error = exc

    if summary and record_cloud_summary(team, config, candidates, ci, observed_at,
                                       pr_lookup_failed=pr_error is not None, cloud_lookup_failed=cloud_error is not None):
        print("Cloud 슬롯 요약을 감독 inbox에 저장했습니다")
    if pr_error or cloud_error:
        detail = " · ".join(str(error) for error in (pr_error, cloud_error) if error is not None)
        raise RuntimeError(detail)
    if branches and (not caller or (supervisor and supervisor["thread"] == caller)):
        generation = supervisor["generation"] if supervisor else 0
        run_auto_rebase(team, config, branches, candidates, gh_json, generation=generation)
    return observed, recorded, cloud_count


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--config", required=True, type=Path, help="since 및 branches 등록 JSON")
    parser.add_argument("--legacy-state", type=Path, help="기존 감시 JSON의 저장된 메시지를 재사용")
    parser.add_argument("--auto-rebase", action="store_true", help="옵트인 Cloud PR에서 검증 후 rebase 요청")
    parser.add_argument("--scheduled", action="store_true", help="승인된 PR 예약 실행에서 사용")
    parser.add_argument("--cloud-summary", action="store_true", help="등록 Cloud 슬롯의 5분 요약을 감독 inbox에 보관")
    args = parser.parse_args()
    config = json.loads(args.config.read_text(encoding="utf-8"))
    legacy = json.loads(args.legacy_state.read_text(encoding="utf-8")) if args.legacy_state else {}
    caller = current_session()
    if args.auto_rebase and not caller and not args.scheduled:
        raise ValueError("자동 rebase는 현재 감독 또는 승인된 예약 실행 경로에서 실행하세요")
    branches = opt_in(config) if args.auto_rebase else {}
    with closing(Team(state_path())) as team:
        observed, recorded, cloud_count = watch_tick(
            team, config, legacy, branches, summary=args.cloud_summary, caller=caller,
        )
    if config.get("cloud"):
        print(f"새 Cloud inbox 이벤트 {cloud_count}건")
    print(f"관측 PR {observed}건 · 새 inbox 이벤트 {recorded}건")


if __name__ == "__main__":
    try:
        main()
    except (KeyError, ValueError, RuntimeError, OSError, sqlite3.Error, subprocess.SubprocessError) as exc:
        print(f"감시 오류: {exc}", file=sys.stderr)
        raise SystemExit(1)
