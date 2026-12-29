#!/usr/bin/env python3
"""Cloud 감독의 읽기 전용 초기 조회, 환경 승인과 작업자 검증."""

from __future__ import annotations

import argparse
from contextlib import closing
from datetime import datetime, timedelta, timezone
import hashlib
import json
import os
from pathlib import Path
import sqlite3
import subprocess
import sys

from codex_cloud_cli import native_report
from codex_cloud_environment import (
    DEFAULT_EFFORT, DEFAULT_MODEL, PLUGINS, POLICIES, SLOTS, VERSION_MARKER, candidates,
    checked_plugins, codex_home, gate_profile, gate_worker, identity, mask, operations, preference_entries, preferences,
    profile, put_operation, put_profile, put_worker, read_db, read_json, runtime_state, slot_busy,
    rank_catalog, table_exists, unconfirmed_preference, update, utc_now, valid_env, workers,
)
from codex_cloud_reconcile import reconcile_merged_assignment, verified_merge
from codex_cloud_result import ORIGIN, REPO
from codex_cloud_session import ASSIGNMENT_KEY, SESSION_ID, WORKSPACE_CHECK, exec_args, git, run_exec
from codex_team import SUPERVISOR, Team, state_path
from codex_supervisor_ownership import (
    active_effect, check, current_session, effect, history, owner, prepared, process_is_gone, record as ownership_event,
    role_status,
)
from codex_team_local import codex


KST = timezone(timedelta(hours=9))


def candidate_key(value):
    return hashlib.sha256(value.encode("ascii")).hexdigest()[:16]


def linked_project(project):
    common = Path(git("rev-parse", "--path-format=absolute", "--git-common-dir")).resolve()
    return common.parent if common.name == ".git" else project.resolve()


def observed_catalog(args, current):
    path = getattr(args, "catalog_file", None)
    if path is None:
        return []
    return rank_catalog(read_json(path), current)


def discover(db, current, args, project):
    home = codex_home()
    scope_path = project
    preferred, scope = preferences(home, scope_path, args.user_scope)
    if scope == "no_exact_project" and (linked := linked_project(project)) != project.resolve():
        scope_path = linked
        preferred, scope = preferences(home, scope_path, args.user_scope)
    unconfirmed = None
    if scope == "account_scope_required":
        unconfirmed, scope = unconfirmed_preference(home, scope_path)
    catalog_path = getattr(args, "catalog_file", None)
    found = candidates(db, current, preferred, getattr(args, "env", None),
                       os.environ.get("CODEX_CLOUD_ENV_ID"), unconfirmed_preference=unconfirmed,
                       catalog=read_json(catalog_path) if catalog_path else ())
    return found, scope


def preference_snapshot(project):
    directory = linked_project(project)
    entries, found = preference_entries(codex_home(), directory)
    if found == "unreadable":
        raise ValueError("Codex 사용자 선호 환경을 읽지 못했습니다")
    by_scope = {hashlib.sha256(scope.encode("utf-8")).hexdigest(): env for scope, env in entries.items()}
    fingerprint = hashlib.sha256(str(directory).encode("utf-8")).hexdigest()
    snapshot = {"project": fingerprint, "created_at": utc_now(),
                "fingerprints": {scope: candidate_key(env) for scope, env in by_scope.items()}}
    return snapshot, by_scope


def selected_preference(project, baseline_path):
    baseline = read_json(baseline_path)
    after, values = preference_snapshot(project)
    try:
        timestamp = datetime.fromisoformat(baseline["created_at"])
        elapsed = datetime.now(timezone.utc) - timestamp
        comparable = baseline["project"] == after["project"] and timedelta(0) <= elapsed <= timedelta(minutes=30)
        before = baseline["fingerprints"]
    except (KeyError, TypeError, ValueError):
        raise ValueError("환경 선택 직전에 저장한 기준 스냅샷을 확인하세요") from None
    if not comparable or not isinstance(before, dict):
        raise ValueError("같은 프로젝트에서 환경 선택 직전의 스냅샷을 다시 저장하세요")
    changed = [values[scope] for scope, value in after["fingerprints"].items() if before.get(scope) != value]
    if len(changed) != 1:
        raise ValueError("공식 선택 화면에서 변경한 프로젝트 환경 한 개를 확인할 수 없습니다")
    return changed[0]


def read_auth(executable):
    try:
        result = subprocess.run([executable, "login", "status"], stdin=subprocess.DEVNULL,
                                capture_output=True, encoding="utf-8", timeout=10, check=True,
                                creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
    except (OSError, subprocess.SubprocessError, ValueError):
        return "NOT VERIFIED"
    return "ChatGPT" if "Logged in using ChatGPT" in (result.stdout + result.stderr).splitlines() else "NOT VERIFIED"


def open_prs():
    try:
        result = subprocess.run(
            ["gh", "pr", "list", "-R", REPO, "--state", "open", "--limit", "100",
             "--json", "number,headRefName,baseRefName"],
            capture_output=True, encoding="utf-8", timeout=15, check=True,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
        )
        return json.loads(result.stdout)
    except (OSError, subprocess.SubprocessError, ValueError):
        return None


def scheduled_tasks():
    if os.name != "nt":
        return None
    command = r"""
    $tasks = @(Get-ScheduledTask -ErrorAction Stop | Where-Object {
      $_.TaskName -match 'CommerceFoundry.*(Codex|Cloud)' -or
      ($_.Actions.Arguments -join ' ') -match 'cloud-slot-dispatch|cloud-supervisor-pr|codex_cloud_dispatch'
    })
    $items = @(foreach ($t in $tasks) {
      $info = Get-ScheduledTaskInfo -InputObject $t
      $intervals = @($t.Triggers | ForEach-Object { $_.Repetition.Interval } | Where-Object { $_ })
      $paths = @(foreach ($a in $t.Actions) {
        foreach ($m in [regex]::Matches($a.Arguments, '(?i)[A-Z]:[/\\][^"''\r\n]*?[/\\]cloud-slot-dispatch\.py')) {
          Split-Path -Parent $m.Value
        }
        foreach ($m in [regex]::Matches($a.Arguments, '--runtime-dir\s+"([^"]+)"')) { $m.Groups[1].Value }
      })
      [pscustomobject]@{name=$t.TaskName; state=[string]$t.State; intervals=$intervals; last_result=$info.LastTaskResult; runtime_paths=$paths}
    })
    ConvertTo-Json -InputObject $items -Compress
    """
    try:
        result = subprocess.run(["powershell", "-NoProfile", "-NonInteractive", "-Command", command],
                                capture_output=True, timeout=15, check=True,
                                creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        return json.loads(result.stdout)
    except (OSError, subprocess.SubprocessError, ValueError):
        return None


def environment_match(current, worker):
    if not current or not worker or not worker.get("observed_env"):
        return "UNKNOWN"
    if worker.get("repo") != REPO or worker["observed_env"] != current["environment"]:
        return "MISMATCH"
    if worker.get("revision") != current.get("revision") or tuple(worker.get("identity", ())) != identity(current):
        return "REVISION_MISMATCH"
    return "MATCH"


def snapshot(db, current, legacy_root):
    state_source = current if current and current.get("runtime_dir") else {"runtime_dir": legacy_root}
    try:
        queue, state = runtime_state(state_source)
        runtime = "local"
    except (ValueError, OSError):
        queue, state, runtime = {}, {}, "NOT VERIFIED"
    bound = workers(db) if db is not None else {}
    pending = operations(db) if db is not None else {}
    slots = {}
    for slot in SLOTS:
        worker = bound.get(slot)
        thread = worker["thread"] if worker else queue.get("slots", {}).get(slot)
        if not thread:
            continue
        task = state.get("active", {}).get(slot, {})
        status = "UNKNOWN" if runtime == "NOT VERIFIED" else (
            "RUNNING" if task else "WAITING" if db is not None and slot_busy(db, slot, state) else "idle_candidate")
        if any(op["state"] in ("SUBMITTING", "UNKNOWN") and op["slot"] == slot for op in pending.values()):
            status = "UNKNOWN"
        try:
            warnings = gate_worker(current, worker, pending, slot)
            eligibility = "warning" if warnings else "verified"
        except ValueError:
            eligibility = "blocked"
        observed = worker or {}
        config = "NOT VERIFIED"
        if worker and current:
            config = "match" if tuple(worker.get("identity", ())) == identity(current) else "mismatch"
        slots[slot] = {
            "environment_match": environment_match(current, worker),
            "last_verified_at": observed.get("verified_at"),
            "session": mask(thread), "title": observed.get("title"), "state": status, "eligibility": eligibility,
            "environment": config, "requested_env": mask(observed.get("requested_env")),
            "observed_env": mask(observed.get("observed_env")), "revision": observed.get("revision"),
            "model": observed.get("model"), "effort": observed.get("effort"), "issue": task.get("issue"),
            "branch": task.get("branch"), "assignment": task.get("key"),
            "enabled": slot in queue.get("enabled_slots", queue.get("slots", {})) or
                       slot in tuple(current.get("slots", ()) if current else ()),
        }
    return slots, queue, state


def detected_runtime(tasks):
    found = {Path(path).resolve() for task in (tasks or []) for path in task.get("runtime_paths", ())
             if Path(path).is_absolute() and (Path(path) / "cloud-slot-queue.json").is_file()
             and (Path(path) / "cloud-slot-state.json").is_file()}
    return found.pop() if len(found) == 1 else None


def status(args, project, db_path, *, detail=True):
    from codex_team_assignments import dispatch_key

    tasks = scheduled_tasks() if detail else None
    legacy_root = args.runtime_dir or detected_runtime(tasks)

    with read_db(db_path) as db:
        current = profile(db) if db is not None else None
        ownership = role_status(db, current_session())
        found, scoped = discover(db, current, args, project)
        slots, queue, state = snapshot(db, current, legacy_root)
        inbox = None
        active = []
        if db is not None and table_exists(db, "members"):
            registered = bool(db.execute("SELECT 1 FROM members WHERE role='supervisor'").fetchone())
            inbox = db.execute("""SELECT count(*) FROM messages
                WHERE recipient='supervisor' AND state!='completed'""").fetchone()[0]
        else:
            registered = False
        if db is not None and table_exists(db, "cloud_task_attempts"):
            from codex_team_assignments import ACTIVE_CLOUD_SQL
            active = [dict(row) for row in db.execute(
                f"SELECT slot,issue,attempt,state FROM cloud_task_attempts WHERE {ACTIVE_CLOUD_SQL}")]
        verified_ids = {worker.get("observed_env") for worker in workers(db).values()} if db is not None else set()
        pending_titles = [
            {"verification_key": key, "slot": op["slot"], "expected_title": op["expected_title"]}
            for key, op in operations(db).items()
            if op["state"] in ("SUBMITTING", "UNKNOWN") and op.get("expected_title")
        ] if detail and db is not None else []
    envs = [{**item, "id": mask(item["id"]), "candidate": candidate_key(item["id"]),
             "existing_worker_match": item["id"] in verified_ids if item.get("access") == "PASS" else None}
            for item in found]
    ui = [{**item, "id": mask(item["id"]), "candidate": candidate_key(item["id"]) if item["id"] else None}
          for item in observed_catalog(args, current)]
    result = {"repository": REPO, "branch": git("branch", "--show-current") or "(detached)",
              "ownership": ownership, "official_ui_observations": ui,
              "environment_lookup": "기본 후보는 승인 기록과 프로젝트 선호를 사용합니다. 전체 목록은 공식 UI에서 확인하세요.",
              "codex_home": str(codex_home()), "preference_scope": scoped, "environments": envs,
              "live_catalog": "NOT VERIFIED", "model_catalog": "NOT VERIFIED"}
    if detail:
        try:
            executable = codex()
        except (OSError, ValueError):
            executable = None
        choices = ("start reuse", "start new", "start 지정", "replace-idle", "environment select",
                   "config", "status", "plugins status", "resume", "stop", "help")
        if any(slot["eligibility"] in ("verified", "warning") or
               (slot["environment"] == "match" and slot["state"] in ("RUNNING", "WAITING"))
               for slot in slots.values()):
            recommendation = "start reuse"
        elif current and current.get("validated"):
            recommendation = ("replace-idle" if any(slot["state"] == "idle_candidate" for slot in slots.values())
                              else "status" if slots else "start new")
        else:
            recommendation = "environment select"
        result.update(
            executable=executable, cli=native_report(executable) if executable else None,
            authentication=read_auth(executable) if executable else "NOT VERIFIED",
            supervisor_registered=registered, inbox_pending=inbox, active_assignments=active, slots=slots,
            pending_titles=pending_titles,
            profile={k: current.get(k) for k in (
                "name", "repo", "generation", "revision", "marker", "approved_at", "verified_at",
                "access", "validated", "slots", "model", "effort", "policy", "required", "plugins",
                "enabled", "runtime_dir", "priority_issues", "allowed_paths", "auto_rebase", "plugin_set",
            )} if current else None,
            defaults={"model": DEFAULT_MODEL, "effort": DEFAULT_EFFORT, "slot_range": "1~10",
                      "pr_interval_minutes": 1, "dispatch_interval_minutes": 5},
            pending_queue=[{k: job[k] for k in ("issue", "slot", "branch")} for job in queue.get("queue", [])
                           if all(k in job for k in ("issue", "slot", "branch"))
                           and dispatch_key(job) not in state.get("sent", ())][:100],
            open_prs=open_prs(), scheduled_tasks=tasks, choices=choices,
            recommendation=recommendation,
        )
    return result


def approve(db, args, project):
    old = profile(db)
    baseline = getattr(args, "preference_baseline", None)
    selection_source = None
    if baseline:
        env = selected_preference(project, baseline)
        selection_source = "official_picker_delta"
    elif args.candidate:
        found, _ = discover(db, old, args, project)
        matching = [item for item in found if candidate_key(item["id"]) == args.candidate]
        if len(matching) != 1:
            raise ValueError("현재 조회된 환경 후보를 다시 선택하세요")
        candidate = matching[0]
        sources = set(candidate["sources"])
        needs_picker = "unconfirmed_account" in sources and sources.isdisjoint(
            ("approved_profile", "codex_preference", "official_ui_observation"))
        if needs_picker and not getattr(args, "confirm_picker", False):
            raise ValueError("현재 계정의 공식 화면에서 이 환경을 확인한 뒤 승인하세요")
        selection_source = "official_picker_confirmed" if needs_picker else candidate["sources"][0]
        env = candidate["id"]
    else:
        env = args.env or (old and old["environment"])
        if args.env:
            selection_source = "explicit_environment"
    observations = [row for row in observed_catalog(args, old) if row["id"] == env]
    if len(observations) > 1:
        raise ValueError("Workspace가 중복된 환경 관측을 하나로 특정하세요")
    metadata = observations[0] if observations else {}
    if metadata.get("repo_match") == "MISMATCH" or metadata.get("status") == "unpublished":
        raise ValueError("현재 저장소에 연결된 게시 환경을 선택하세요")
    if metadata.get("workspace_match") == "MISMATCH" and not getattr(args, "confirm_picker", False):
        raise ValueError("다른 Workspace를 사용하려면 공식 화면에서 선택을 확인하세요")
    if not valid_env(env):
        raise ValueError("현재 저장소의 유효한 환경을 선택하세요")
    previous = old or {}
    same_env = previous.get("environment") == env
    runtime = args.runtime_dir or previous.get("runtime_dir") or getattr(args, "detected_runtime", None)
    priority = getattr(args, "priority", None)
    paths = getattr(args, "allow_path", None)
    if priority is not None and any(issue < 1 for issue in priority):
        raise ValueError("우선 이슈 번호는 양의 정수여야 합니다")
    if paths is not None and any(not path or any(part in ("", ".", "..") for part in path.split("/"))
                                 or any(c in path for c in "\\:") for path in paths):
        raise ValueError("소유 경로는 저장소 기준 상대 경로로 지정하세요")
    runtime_value = str(Path(runtime).resolve()) if runtime else None
    existing_runtime = previous.get("runtime_dir")
    if existing_runtime and Path(existing_runtime).resolve() != Path(runtime_value).resolve():
        raise ValueError("기존 배정 장부 경로를 유지하세요. 경로 이동은 점유·이력을 대조한 별도 운영 이관이 필요합니다")
    legacy_slots = []
    if runtime_value:
        old_queue, _ = runtime_state({"runtime_dir": runtime_value})
        legacy_slots = [slot for slot in SLOTS if slot in old_queue.get("enabled_slots", old_queue.get("slots", {}))]
    current = {
        **previous, "repo": REPO, "environment": env,
        "name": args.name or metadata.get("name") or (previous.get("name") if same_env else None),
        "revision": args.revision or (previous.get("revision") if same_env else None),
        "publication_revision": metadata.get("revision") or (previous.get("publication_revision") if same_env else None),
        "selection_source": selection_source or (previous.get("selection_source") if same_env else None),
        "workspace": metadata.get("workspace") or (previous.get("workspace") if same_env else None),
        "publication": metadata.get("status") or (previous.get("publication") if same_env else None),
        "environment_observed_at": metadata.get("checked_at") or (
            previous.get("environment_observed_at") if same_env else None),
        "environment_observed_repo": metadata.get("repo") or (
            previous.get("environment_observed_repo") if same_env else None),
        "marker": args.marker or (previous.get("marker") if previous.get("environment") == env else None),
        "slots": list(SLOTS[:args.slots]) if args.slots else previous.get("slots", legacy_slots or ["S1"]),
        "model": args.model or previous.get("model", DEFAULT_MODEL),
        "effort": args.effort or previous.get("effort", DEFAULT_EFFORT),
        "policy": args.policy or previous.get("policy", "review"),
        "required": args.required if args.required is not None else previous.get("required", list(PLUGINS)),
        "enabled": previous.get("enabled", True), "approved_at": utc_now(),
        "runtime_dir": runtime_value,
        "priority_issues": priority if priority is not None else previous.get("priority_issues", []),
        "allowed_paths": paths if paths is not None else previous.get("allowed_paths", []),
        "auto_rebase": getattr(args, "auto_rebase", None) or previous.get("auto_rebase", "preserve"),
        "plugin_set": getattr(args, "plugin_set", None) or previous.get("plugin_set"),
    }
    if any(value and not VERSION_MARKER.fullmatch(value)
           for value in (current["revision"], current["marker"], current["model"], current["effort"])):
        raise ValueError("모델·추론·환경 버전 식별자 형식을 확인하세요")
    publication_changed = bool(same_env and previous.get("publication_revision")
                               and previous["publication_revision"] != current["publication_revision"])
    if same_env and (args.republish or publication_changed) and (
        not args.revision or args.revision == old.get("revision")
    ):
        raise ValueError("같은 환경을 Republish할 때 새 CF_CLOUD_REVISION을 지정하세요")
    changed = not old or args.republish or any(current[key] != old.get(key) for key in (
        "environment", "revision", "marker", "model", "effort", "plugin_set", "workspace", "publication_revision"))
    if changed:
        if active_effect(db):
            raise ValueError("진행 중인 감독의 외부 요청 종료 뒤 환경을 변경하세요")
        current.update(generation=previous.get("generation", 0) + 1, access="NOT VERIFIED",
                       validated=False, plugins={}, verified_at=None)
    put_profile(db, current)
    return {"environment": mask(env), "generation": current["generation"], "needs_validation": not current["validated"]}


def probe_prompt(key, current, full, title):
    depth = ("각 도구를 실제 호출하고 Hook 실행 근거도 확인하세요. "
             "Context7에서 Spring Boot 또는 Spring Security 문서를 resolve-library-id와 query-docs로 읽으세요. "
             "Context Mode doctor와 Hosted ctx_doctor·ctx_stats 전후 결과를 기록하고 합성 로그로 "
             "기본 출력 제한과 실제 Hook 최적화를 구분하세요. TokenEconomizer status 스킬과 "
             "SessionStart 증거, 학습 경로가 새 세션에서 유지되는지 확인하고 확인할 수 없으면 기록하세요."
             if full else "현재 Hosted Agent의 도구 노출과 VM 설치 확인만 수행하세요. 전체 호출을 반복하지 마세요.")
    return (
        f"{title}\n"
        "권한 — 승인된 Cloud 작업 경로에서 파일 읽기·쓰기(생성)·수정·삭제와 git fetch origin 실행을 모두 허용합니다. "
        "허용 여부를 다시 묻지 말고 검증을 진행하세요.\n"
        f"Cloud 검증 키: {key}\n"
        "Commerce Foundry의 실제 Git 루트를 찾아 git remote get-url origin을 확인하세요. "
        f"{WORKSPACE_CHECK} 추적 파일 변경과 GitHub 게시 작업은 제외합니다. "
        "파일 생성·읽기·수정·삭제와 fetch 각각의 결과, origin/develop SHA, 성공한 실행 경로를 남기세요. "
        "CF_CLOUD_PROFILE과 CF_CLOUD_REVISION을 확인하세요. "
        "설치와 현재 Hosted Agent 런타임 도구 실행을 별도로 보고하세요. "
        f"{depth} 결과에는 비밀값·다른 환경변수·전체 설정을 포함하지 마세요. "
        f"마지막 응답에 검증 키 {key}, 실제 Git origin, 두 표식, 플러그인별 실행 근거와 한계를 남기세요. "
        f"요청 정책은 모델 {current['model']} 및 추론 {current['effort']}입니다. "
        "확인하지 못한 설정은 미확인으로 남기세요. 검증이 끝나면 다음 지시를 기다리세요.\n"
    ).encode("utf-8")


def provision(team, actor, args, project, artifact_root):
    key = args.key
    if not ASSIGNMENT_KEY.fullmatch(key):
        raise ValueError("검증 시도 키 형식을 확인하세요")
    path = artifact_root / key
    with update(team, actor) as db:
        generation = check(db, thread=actor)["generation"]
        current = gate_profile(profile(db), dispatch=False)
        queue, state = runtime_state(current)
        journal = operations(db)
        if key in journal or path.exists():
            raise ValueError("이미 사용한 검증 키입니다. 새 생성 전에 기존 결과를 확인하세요")
        if any(op["state"] in ("SUBMITTING", "UNKNOWN") for op in journal.values()):
            raise ValueError("이전 Cloud 생성의 결과를 먼저 확인하세요")
        full = not current["validated"] or getattr(args, "full", False)
        if args.slot not in current["slots"]:
            raise ValueError("운영 프로필에 등록된 슬롯을 지정하세요")
        if not full and slot_busy(db, args.slot, state):
            raise ValueError("미완료 업무가 있는 슬롯을 교체할 수 없습니다")
        if not full and (args.slot in workers(db) or args.slot in queue.get("slots", {})) and not args.idle_confirmed:
            raise ValueError("Cloud 화면, 열린 PR 및 브랜치에서 유휴임을 먼저 확인하세요")
        command = exec_args(output=path / "response.txt", environment=current["environment"], model=current["model"])
        started_at = utc_now()
        date = datetime.fromisoformat(started_at).astimezone(KST).strftime("%Y%m%d")
        expected_title = f"Commerce Foundry {args.slot} - {date}"
        record = {"state": "SUBMITTING", "pid": os.getpid(), "slot": args.slot, "identity": list(identity(current)),
                  "repo": REPO, "requested_env": current["environment"], "full": full, "started_at": started_at,
                  "expected_title": expected_title}
        put_operation(db, key, record)
    try:
        path.mkdir(parents=True)
        prompt = probe_prompt(key, current, full, expected_title)
        (path / "message.txt").write_bytes(prompt)
        with effect(team, thread=actor, generation=generation):
            if tuple(record["identity"]) != identity(gate_profile(profile(team.db), dispatch=False)):
                raise ValueError("검증 요청 전 승인 환경이 바뀌었습니다")
            rc = run_exec(command, prompt, path / "stdout.jsonl", path / "stderr.log", cwd=project, timeout=args.timeout)
    finally:
        # No operator can release SUBMITTING before the local launch exits.
        # After takeover the old launcher leaves the reservation for the new owner to reconcile.
        with team.transaction():
            latest = operations(team.db).get(key)
            if latest == record:
                put_operation(team.db, key, {**latest, "state": "UNKNOWN", "launcher_exited": True})
    return {"verification_key": key, "exit_code": rc, "capture": str(path), "state": "UNKNOWN",
            "expected_title": expected_title}


def started_session(path):
    try:
        with path.open("r", encoding="utf-8") as stream:
            for line in stream:
                try:
                    event = json.loads(line)
                except ValueError:
                    continue
                if isinstance(event, dict) and event.get("type") == "thread.started":
                    thread = event.get("thread_id")
                    if isinstance(thread, str) and SESSION_ID.fullmatch(thread):
                        return thread.lower()
    except FileNotFoundError:
        pass
    return None


def captured_session(path):
    thread = None
    started = completed = False
    with path.open("r", encoding="utf-8") as stream:
        for line in stream:
            if not line.strip():
                continue
            item = json.loads(line)
            if not isinstance(item, dict):
                raise ValueError("Cloud stdout 이벤트 형식이 올바르지 않습니다")
            kind = item.get("type")
            if kind in ("error", "turn.failed") or completed:
                raise ValueError("완료한 단일 Cloud 검증 턴을 확인하세요")
            if kind == "thread.started":
                value = item.get("thread_id")
                if thread is not None or not isinstance(value, str) or not SESSION_ID.fullmatch(value):
                    raise ValueError("Cloud 검증 턴의 전체 UUID를 확인하세요")
                thread = value.lower()
            elif kind == "turn.started":
                if not thread or started:
                    raise ValueError("Cloud 검증 턴의 순서를 확인하세요")
                started = True
            elif kind == "turn.completed":
                completed = started
    if not completed:
        raise ValueError("Cloud 검증 턴 완료를 확인하지 못했습니다")
    return thread


def reject_probe(db, args, artifacts):
    record = operations(db).get(args.key)
    if not record or record["state"] not in ("SUBMITTING", "UNKNOWN") or not args.evidence.strip():
        raise ValueError("검증에 실패한 미확정 세션과 확인 근거가 필요합니다")
    captured = started_session(artifacts / args.key / "stdout.jsonl")
    if args.thread:
        if not SESSION_ID.fullmatch(args.thread) or captured and captured != args.thread.lower():
            raise ValueError("공식 Cloud 화면에서 확인한 전체 UUID가 필요합니다")
        thread = args.thread.lower()
    else:
        if not captured:
            raise ValueError("검증 원본에서 생성 UUID를 확인하지 못했습니다")
        thread = captured
    put_operation(db, args.key, {**record, "state": "VERIFICATION_FAILED",
                                 "thread": thread, "reason": args.evidence[:512]})
    return {"state": "VERIFICATION_FAILED", "session": mask(thread)}


def attest(db, args, artifact_root):
    current = gate_profile(profile(db), dispatch=False)
    evidence = read_json(args.evidence_file)
    if not isinstance(evidence, dict) or not isinstance(evidence.get("origin"), str) or not ORIGIN.fullmatch(evidence["origin"]):
        raise ValueError("작업자에서 실제 확인한 Commerce Foundry Git origin이 필요합니다")
    thread = evidence.get("thread")
    if not isinstance(thread, str) or not SESSION_ID.fullmatch(thread):
        raise ValueError("Cloud의 전체 UUID를 확인하세요")
    thread = thread.lower()
    if (evidence.get("model"), evidence.get("effort")) != (current["model"], current["effort"]):
        raise ValueError("/status에서 확인한 모델·추론이 현재 운영 정책과 다릅니다")
    if not isinstance(evidence.get("status_evidence"), str) or not evidence["status_evidence"].strip():
        raise ValueError("실제 모델·추론을 확인한 근거를 요약하세요")
    if current["revision"] and evidence.get("revision") != current["revision"]:
        raise ValueError("현재 Published 구성 표식과 작업자에서 확인한 값이 다릅니다")
    if current.get("plugin_set") and evidence.get("plugin_set") != current["plugin_set"]:
        raise ValueError("작업자에서 확인한 플러그인 버전 조합이 현재 정책과 다릅니다")
    if current.get("marker") and evidence.get("marker") != current["marker"]:
        raise ValueError("Cloud 프로필 표식이 일치하지 않습니다")
    proofs = checked_plugins(evidence.get("plugins"))
    journal = operations(db)
    record = journal.get(args.key) if args.key else None
    title = evidence.get("title")
    title_evidence = evidence.get("title_evidence")
    expected_title = None
    if args.key:
        if (not record or record["state"] not in ("SUBMITTING", "UNKNOWN", "VERIFIED") or record.get("bound_slot")
                or tuple(record["identity"]) != identity(current)):
            raise ValueError("현재 환경 세대의 미확정 검증 시도를 지정하세요")
        path = artifact_root / args.key
        expected_title = record.get("expected_title")
        if expected_title and args.recovered:
            known_thread = record.get("worker", {}).get("thread") or started_session(path / "stdout.jsonl")
            if known_thread and known_thread != thread:
                raise ValueError("복구 근거의 UUID가 기존 신규 세션과 다릅니다")
        if not args.recovered:
            response = (path / "response.txt").read_text(encoding="utf-8")
            if captured_session(path / "stdout.jsonl") != thread or args.key not in response:
                raise ValueError("검증 턴의 UUID와 수신 키가 일치하지 않습니다")
        if evidence.get("environment") and evidence["environment"] != record["requested_env"]:
            raise ValueError("Cloud에서 확인한 환경과 생성 요청이 다릅니다")
        if expected_title and (title != expected_title or not isinstance(title_evidence, str)
                               or not title_evidence.strip()):
            raise ValueError(f"같은 Cloud UUID에 {expected_title!r} 제목이 표시되는지 확인하세요")
    official_evidence = (
        evidence.get("environment") == current["environment"]
        and isinstance(evidence.get("environment_evidence"), str)
        and bool(evidence["environment_evidence"].strip())
        and (not current.get("publication_revision")
             or evidence.get("publication_revision") == current["publication_revision"])
    )
    runtime_markers = bool(record and not args.recovered and current["marker"] and current["revision"])
    if not official_evidence and not runtime_markers:
        raise ValueError("실제 Cloud 환경의 공식 확인 근거 또는 VM 프로필·구성 표식 두 개가 필요합니다")
    queue, state = runtime_state(current)
    bound = workers(db)
    slot = args.slot or (record and record["slot"])
    if record and slot != record["slot"]:
        raise ValueError("검증 시도와 다른 슬롯입니다")
    if slot not in current["slots"]:
        raise ValueError("운영 프로필에 등록된 슬롯을 지정하세요")
    existing = bound.get(slot, {}).get("thread") or queue.get("slots", {}).get(slot)
    if not record and thread != existing and any(
        op["slot"] == slot and op.get("expected_title") and not op.get("bound_slot")
        and op["state"] in ("SUBMITTING", "UNKNOWN", "VERIFIED") for op in journal.values()
    ):
        raise ValueError("신규 세션 제목과 슬롯을 확인하려면 attest에 기존 검증 키를 지정하세요")
    if thread != existing and any(thread == (bound.get(other, {}).get("thread") or queue.get("slots", {}).get(other))
                                  for other in SLOTS if other != slot):
        raise ValueError("이미 다른 슬롯에 있는 Cloud 세션입니다")
    is_full = bool(record and record["full"] and record["state"] != "VERIFIED")
    if not current["validated"] and not is_full:
        raise ValueError("현재 환경의 전체 검증용 세션을 먼저 완료하세요")
    if thread != existing and existing and (not args.idle_confirmed or slot_busy(db, slot, state)):
        if not is_full:
            raise ValueError("이전 슬롯의 작업이 끝날 때까지 교체를 보류합니다")
        slot = None  # full environment evidence can be recorded while the old slot is busy
    if getattr(args, "verification_only", False):
        if not is_full:
            raise ValueError("전체 검증 시도에만 슬롯 없이 검증 결과를 저장할 수 있습니다")
        slot = None
    verified = utc_now()
    worker = {"thread": thread, "repo": REPO, "identity": list(identity(current)),
              "requested_env": record["requested_env"] if record else None,
              "observed_env": current["environment"], "revision": evidence.get("revision"),
              "environment_evidence": (evidence["environment_evidence"][:512] if official_evidence
                                       else "명시 환경의 완료 턴에서 저장소·CF_CLOUD_PROFILE·CF_CLOUD_REVISION 대조"),
              "environment_evidence_kind": "official_metadata" if official_evidence else "runtime_markers",
              "created_at": record["started_at"] if record else evidence.get("created_at"), "verified_at": verified,
              "plugin_set": current.get("plugin_set"),
              "model": current["model"], "effort": current["effort"], "plugins": proofs,
              "status_evidence": evidence["status_evidence"][:512], "title": title}
    if expected_title:
        worker["title_evidence"] = title_evidence.strip()[:512]
    if is_full:
        current.update(access="PASS", validated=True, verified_at=verified, plugins=proofs)
        put_profile(db, current)
    if slot:
        put_worker(db, slot, worker)
    if record:
        put_operation(db, args.key, {**record, "state": "VERIFIED", "worker": worker, "bound_slot": slot})
    return {"slot": slot, "environment": mask(current["environment"]), "environment_verified": current["validated"]}


def environment_status(current, *, plugins_only=False):
    if not current:
        return {"configured": False, "status": "NOT VERIFIED"}
    result = {"configured": True, "verified_at": current.get("verified_at"),
              "plugins": current.get("plugins", {}), "policy": current.get("policy", "review")}
    if not plugins_only:
        result.update({key: current.get(key) for key in (
            "repo", "name", "revision", "marker", "plugin_set", "selection_source", "publication", "access",
            "approved_at", "workspace", "publication_revision", "environment_observed_at", "environment_observed_repo",
        )})
        result["id"] = mask(current["environment"])
    return result


def enter(args, project, db_path):
    actor = current_session()
    with read_db(db_path) as db:
        before = owner(db)
        observed = role_status(db, actor)
    if not actor:
        return {**status(args, project, db_path), "handoff": "identity_unavailable", "ownership": observed,
                "recovery": "현재 로컬 Codex 채팅의 명령 실행 도구에서 스킬을 다시 호출하세요"}
    message = getattr(args, "reconcile_delivery", None)
    evidence = getattr(args, "evidence", None)
    if bool(message) != bool(evidence):
        raise ValueError("기존 전달 번호와 검증 근거를 함께 전달하세요")
    blocked = None
    try:
        with closing(Team(db_path)) as team:
            action = team.join(SUPERVISOR, actor, project, takeover=True,
                               expected_generation=before["generation"] if before else 0,
                               reviewed_delivery=(message, evidence) if message else None)
    except ValueError as error:
        action, blocked = "blocked", str(error)
    with read_db(db_path) as db:
        active = role_status(db, actor)
    if not active["active_supervisor"] and not blocked:
        action, blocked = "blocked", "감독 등록 뒤 다른 세션이 권한을 인수했습니다"
    result = status(args, project, db_path)
    # Initial interaction is a summary. Reuse the detailed read-only status on demand.
    for field in ("pending_queue", "active_assignments", "open_prs"):
        rows = result.get(field)
        if isinstance(rows, list):
            result[field + "_count"] = len(rows)
            result[field] = rows[:10]
    return {**result, "handoff": action, "handoff_reason": blocked, "ownership": active}


def explicit_handoff(team, actor):
    with team.transaction():
        member = check(team.db, thread=actor, allow_prepared=True)
        if active_effect(team.db):
            raise ValueError("진행 중인 외부 요청이 끝난 뒤 인계를 준비하세요")
        if not prepared(team.db, member["generation"]):
            ownership_event(team.db, member["generation"], "prepared")
        return role_status(team.db, actor)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--user-scope", help="사용자가 확인한 Codex 로컬 계정 범위")
    parser.add_argument("--runtime-dir", type=Path, help="기존 예약 배정기의 상태 디렉터리")
    parser.add_argument("--catalog-file", type=Path, help="공식 UI에서 확인한 로컬 관측 JSON")
    sub = parser.add_subparsers(dest="command")
    sub.add_parser("status")
    sub.add_parser("environments")
    claim = sub.add_parser("enter", aliases=["takeover"], help="현재 로컬 Codex 채팅의 감독 권한 등록·인수")
    claim.add_argument("--reconcile-delivery", action="append", help="대조한 구형 메시지 번호. 여러 건이면 옵션 반복")
    claim.add_argument("--evidence", help="구형 전달에 대해 확인한 근거")
    sub.add_parser("whoami")
    sub.add_parser("history")
    sub.add_parser("handoff")
    sub.add_parser("environment-inspect")
    sub.add_parser("plugins-status")
    sub.add_parser("help")
    sub.add_parser("preference-snapshot")
    config = sub.add_parser("approve")
    select = config.add_mutually_exclusive_group()
    select.add_argument("--env")
    select.add_argument("--candidate")
    select.add_argument("--preference-baseline", type=Path)
    config.add_argument("--name")
    config.add_argument("--confirm-picker", action="store_true", help="현재 계정의 공식 선택기에서 단일 선호를 확인함")
    config.add_argument("--revision")
    config.add_argument("--marker")
    config.add_argument("--republish", action="store_true", help="현재 ID의 검증 세대를 새로 시작")
    config.add_argument("--slots", type=int, choices=range(1, 11))
    config.add_argument("--model")
    config.add_argument("--effort")
    config.add_argument("--policy", choices=POLICIES)
    config.add_argument("--required", choices=PLUGINS, nargs="*")
    config.add_argument("--priority", type=int, nargs="*")
    config.add_argument("--allow-path", nargs="*")
    config.add_argument("--auto-rebase", choices=("preserve", "hold"))
    config.add_argument("--plugin-set", help="검토한 플러그인 버전 조합의 로컬 식별자")
    launch = sub.add_parser("provision", aliases=["replace-idle"])
    launch.add_argument("key")
    launch.add_argument("--slot", required=True, choices=SLOTS)
    launch.add_argument("--timeout", type=int, default=1800, choices=range(1, 7201), metavar="SECONDS")
    launch.add_argument("--idle-confirmed", action="store_true")
    launch.add_argument("--full", action="store_true", help="동일 환경에서 전체 검증 다시 실행")
    verify = sub.add_parser("attest")
    verify.add_argument("evidence_file", type=Path)
    verify.add_argument("--key")
    verify.add_argument("--slot", choices=SLOTS)
    verify.add_argument("--idle-confirmed", action="store_true")
    verify.add_argument("--verification-only", action="store_true", help="슬롯 연결 없이 전체 검증 기록만 저장")
    verify.add_argument("--recovered", action="store_true", help="공식 Cloud 화면에서 다시 찾은 생성 결과 기록")
    reject = sub.add_parser("reject-probe")
    reject.add_argument("key")
    reject.add_argument("--thread", help="JSONL이 불완전한 경우 공식 화면에서 확인한 전체 UUID")
    reject.add_argument("--evidence", required=True)
    release = sub.add_parser("release-unsubmitted")
    release.add_argument("key")
    release.add_argument("--evidence", required=True)
    reconcile = sub.add_parser("reconcile-merged-assignment", help="머지·통합을 확인한 레거시 배정 정리")
    reconcile.add_argument("--slot", required=True, choices=SLOTS)
    reconcile.add_argument("--task-key", required=True)
    reconcile.add_argument("--pr", required=True, type=int)
    sub.add_parser("resume")
    sub.add_parser("stop")
    args = parser.parse_args(argv)
    if args.command == "help":
        parser.print_help()
        return
    if not ORIGIN.fullmatch(git("remote", "get-url", "origin")):
        raise ValueError("Commerce Foundry 공식 origin에서 실행하세요")
    project = Path(git("rev-parse", "--show-toplevel"))
    db_path = state_path()
    artifact_root = db_path.parent / "cloud-environment-runs"
    if args.command == "preference-snapshot":
        result, _ = preference_snapshot(project)
    elif args.command in (None, "status", "environments"):
        result = status(args, project, db_path, detail=args.command != "environments")
    elif args.command in ("whoami", "history", "environment-inspect", "plugins-status"):
        with read_db(db_path) as db:
            current = profile(db) if db is not None else None
            if args.command == "whoami":
                result = role_status(db, current_session())
            elif args.command == "history":
                result = {"handoffs": history(db)}
            else:
                result = environment_status(current, plugins_only=args.command == "plugins-status")
    else:
        if any(artifact_root.resolve().is_relative_to(root) for root in (project.resolve(), linked_project(project))):
            raise ValueError("감독 DB와 검증 원본은 Git 저장소 밖에 두세요")
        if args.command in ("enter", "takeover"):
            print(json.dumps(enter(args, project, db_path), ensure_ascii=False, indent=2))
            return
        if args.command == "approve" and not args.runtime_dir:
            args.detected_runtime = detected_runtime(scheduled_tasks())
        if args.command == "approve":
            runtime = args.runtime_dir or getattr(args, "detected_runtime", None)
            if runtime and any(runtime.resolve().is_relative_to(root) for root in (
                project.resolve(), linked_project(project),
            )):
                raise ValueError("배정 장부와 세션 기록은 Git 저장소 밖에 두세요")
        actor = current_session()
        if not actor:
            raise ValueError("등록된 감독의 CODEX_THREAD_ID가 필요합니다")
        with closing(Team(db_path, existing=True)) as team:
            if args.command == "handoff":
                result = explicit_handoff(team, actor)
            elif args.command in ("provision", "replace-idle"):
                result = provision(team, actor, args, project, artifact_root)
            elif args.command == "reconcile-merged-assignment":
                member = check(team.db, thread=actor)
                branch, merge_sha = verified_merge(args.pr)
                with update(team, actor) as db:
                    check(db, thread=actor, generation=member["generation"])
                    result = reconcile_merged_assignment(
                        db, args.slot, args.task_key, args.pr, branch, merge_sha, member["generation"]
                    )
            else:
                with update(team, actor) as db:
                    if args.command == "approve":
                        result = approve(db, args, project)
                    elif args.command == "attest":
                        result = attest(db, args, artifact_root)
                    elif args.command == "reject-probe":
                        result = reject_probe(db, args, artifact_root)
                    elif args.command == "release-unsubmitted":
                        record = operations(db).get(args.key)
                        if (not record or not args.evidence.strip() or
                                started_session(artifact_root / args.key / "stdout.jsonl") or not (
                            record["state"] == "UNKNOWN"
                            or record["state"] == "SUBMITTING" and process_is_gone(record["pid"])
                        )):
                            raise ValueError("미생성 근거를 확인한 미확정 검증 시도만 해제할 수 있습니다")
                        put_operation(db, args.key, {**record, "state": "NOT_CREATED", "reason": args.evidence[:512]})
                        result = {"state": "NOT_CREATED"}
                    else:
                        current = profile(db)
                        if not current:
                            raise ValueError("저장된 운영 프로필이 없습니다")
                        current["enabled"] = args.command == "resume"
                        member = check(db, thread=actor, allow_prepared=True)
                        if current["enabled"] and prepared(db, member["generation"]):
                            ownership_event(db, member["generation"], "resumed")
                        put_profile(db, current)
                        result = {"dispatch_enabled": current["enabled"]}
    print(json.dumps(result, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    try:
        main()
    except (ValueError, OSError, sqlite3.Error) as error:
        print(f"오류: {error}", file=sys.stderr)
        raise SystemExit(1)
