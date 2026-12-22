"""Read scoped Codex preferences and keep supervisor environment evidence in the team DB."""

from __future__ import annotations

from contextlib import contextmanager
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import re
import sqlite3
import tomllib

from codex_cloud_result import REPO
from codex_cloud_session import ENV_ID, SESSION_ID
from codex_team import SUPERVISOR


PLUGINS = ("context7", "context-mode", "tokeneconomizer")
RESULTS = ("PASS", "FAIL", "UNSUPPORTED", "NOT VERIFIED", "N/A")
POLICIES = ("warn", "hold", "review")
SLOTS = tuple(f"S{i}" for i in range(1, 11))
DEFAULT_MODEL = "gpt-6.2-sol"
DEFAULT_EFFORT = "high"
VERSION_MARKER = re.compile(r"[A-Za-z0-9][A-Za-z0-9_.-]{0,127}")


def utc_now():
    return datetime.now(timezone.utc).isoformat(timespec="seconds")


def codex_home(environ=None):
    values = os.environ if environ is None else environ
    path = Path(values["CODEX_HOME"]).expanduser() if values.get("CODEX_HOME") else Path.home() / ".codex"
    return path.resolve()


def preference_entries(home, project):
    """Read the Codex 0.179 user-config table for one canonical local project."""
    try:
        with (home / "config.toml").open("rb") as stream:
            config = tomllib.load(stream)
    except FileNotFoundError:
        return {}, "missing"
    except (OSError, ValueError):
        return {}, "unreadable"
    tui = config.get("tui")
    defaults = tui.get("default_cloud_environments") if isinstance(tui, dict) else None
    key = str(project.resolve())
    # Codex strips the Windows extended-length path prefix on Windows.
    if os.name == "nt":
        key = key.translate(str.maketrans("ABCDEFGHIJKLMNOPQRSTUVWXYZ", "abcdefghijklmnopqrstuvwxyz")).removeprefix("\\\\?\\")
    scoped = defaults.get(key) if isinstance(defaults, dict) else None
    if not isinstance(scoped, dict):
        return {}, "no_exact_project"
    return {key: value for key, value in scoped.items() if valid_env(value)}, "exact_project"


def preferences(home, project, scope=None):
    scoped, status = preference_entries(home, project)
    if status != "exact_project":
        return None, status
    if not scope:
        return None, "account_scope_required"
    value = scoped.get(scope)
    return (value, "saved_preference") if valid_env(value) else (None, "no_exact_account")


def valid_env(value):
    return isinstance(value, str) and ENV_ID.fullmatch(value) is not None


def mask(value):
    if not isinstance(value, str) or not value:
        return None
    return f"…{value[-6:]}" if len(value) > 8 else "…"


def read_json(path, default=None):
    try:
        return json.loads(path.read_text(encoding="utf-8-sig"))
    except FileNotFoundError:
        return default


def table_exists(db, name):
    return db.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?", (name,)).fetchone() is not None


def profile(db):
    if not table_exists(db, "cloud_supervisor_profile"):
        return None
    row = db.execute("SELECT data FROM cloud_supervisor_profile WHERE id=1").fetchone()
    return json.loads(row[0]) if row else None


def put_profile(db, value):
    db.execute("""INSERT INTO cloud_supervisor_profile (id,data) VALUES (1,?)
                  ON CONFLICT(id) DO UPDATE SET data=excluded.data""", (json.dumps(value, ensure_ascii=False),))


def workers(db):
    if not table_exists(db, "cloud_supervisor_workers"):
        return {}
    return {row[0]: json.loads(row[1]) for row in db.execute("SELECT slot,data FROM cloud_supervisor_workers")}


def put_worker(db, slot, value):
    previous = db.execute("SELECT data FROM cloud_supervisor_workers WHERE slot=?", (slot,)).fetchone()
    if previous and json.loads(previous[0]) != value:
        db.execute("INSERT INTO cloud_supervisor_worker_history (slot,archived_at,data) VALUES (?,?,?)",
                   (slot, utc_now(), previous[0]))
    db.execute("""INSERT INTO cloud_supervisor_workers (slot,data) VALUES (?,?)
                  ON CONFLICT(slot) DO UPDATE SET data=excluded.data""", (slot, json.dumps(value, ensure_ascii=False)))


def operations(db):
    if not table_exists(db, "cloud_supervisor_operations"):
        return {}
    return {row[0]: json.loads(row[1]) for row in db.execute("SELECT key,data FROM cloud_supervisor_operations")}


def put_operation(db, key, value):
    db.execute("""INSERT INTO cloud_supervisor_operations (key,data) VALUES (?,?)
                  ON CONFLICT(key) DO UPDATE SET data=excluded.data""", (key, json.dumps(value, ensure_ascii=False)))


@contextmanager
def update(team, actor):
    """Use the existing supervisor identity and SQLite write fence; migrate additively."""
    with team.transaction():
        team.actor(SUPERVISOR, actor)
        team.db.execute("""CREATE TABLE IF NOT EXISTS cloud_supervisor_profile (
                          id INTEGER PRIMARY KEY CHECK (id=1), data TEXT NOT NULL)""")
        team.db.execute("""CREATE TABLE IF NOT EXISTS cloud_supervisor_workers (
                          slot TEXT PRIMARY KEY, data TEXT NOT NULL)""")
        team.db.execute("""CREATE TABLE IF NOT EXISTS cloud_supervisor_worker_history (
                          slot TEXT NOT NULL, archived_at TEXT NOT NULL, data TEXT NOT NULL)""")
        team.db.execute("""CREATE TABLE IF NOT EXISTS cloud_supervisor_operations (
                          key TEXT PRIMARY KEY, data TEXT NOT NULL)""")
        yield team.db


@contextmanager
def read_db(path):
    if not path.is_file():
        yield None
        return
    db = sqlite3.connect(f"{path.resolve().as_uri()}?mode=ro", uri=True, timeout=15)
    db.row_factory = sqlite3.Row
    try:
        db.execute("BEGIN")
        yield db
    finally:
        db.close()


def candidates(db, current, preferred=None, explicit=None, configured=None):
    available = {}

    def add(value, source):
        if valid_env(value):
            candidate = available.setdefault(value, {"id": value, "sources": [], "access": "NOT VERIFIED"})
            if source not in candidate["sources"]:
                candidate["sources"].append(source)

    add(explicit, "user")
    if current and current.get("repo") == REPO:
        add(current["environment"], "approved_profile")
        available[current["environment"]].update(name=current.get("name"), access=current["access"])
    add(configured, "CODEX_CLOUD_ENV_ID")
    add(preferred, "codex_preference")
    if db is not None and table_exists(db, "cloud_task_attempts"):
        names = {row[1] for row in db.execute("PRAGMA table_info(cloud_task_attempts)")}
        if "environment" in names:
            for (value,) in db.execute("SELECT DISTINCT environment FROM cloud_task_attempts ORDER BY environment"):
                add(value, "assignment_history")
    return list(available.values())


def identity(current):
    return current["generation"], current["environment"], current["revision"], current.get("marker")


def checked_plugins(value):
    if not isinstance(value, dict) or set(value) != set(PLUGINS):
        raise ValueError("세 플러그인의 검증 결과가 필요합니다")
    checked = {}
    for name, record in value.items():
        if not isinstance(record, dict):
            raise ValueError("플러그인 검증 결과의 형식이 올바르지 않습니다")
        if any(record.get(key) not in RESULTS for key in ("installed", "hosted", "hook")):
            raise ValueError("설치·Hosted 실행·Hook 결과 상태를 각각 기록하세요")
        evidence = record.get("evidence")
        if not isinstance(evidence, str) or not evidence.strip() or len(evidence) > 1000:
            raise ValueError("플러그인별 검증 근거 요약이 필요합니다")
        checked[name] = {key: record[key] for key in ("installed", "hosted", "hook", "evidence")}
    return checked


def gate_profile(current, *, dispatch=True):
    if not current or current.get("repo") != REPO or not valid_env(current.get("environment")):
        raise ValueError("현재 저장소의 승인 Cloud 환경을 먼저 설정하세요")
    if dispatch and not current.get("enabled", True):
        raise ValueError("Cloud 작업 배정이 일시 중지되었습니다")
    return current


def gate_worker(current, worker, pending, slot):
    """Gate only new work. Existing assignment reconciliation is independent."""
    gate_profile(current)
    if any(op["state"] in ("SUBMITTING", "UNKNOWN") and op["slot"] == slot for op in pending.values()):
        raise ValueError("슬롯의 세션 생성 결과를 먼저 확인하세요")
    if not current.get("validated") or current.get("access") != "PASS":
        raise ValueError("승인 환경의 전체 검증이 필요합니다")
    if not worker or tuple(worker.get("identity", ())) != identity(current):
        raise ValueError("슬롯의 승인 환경 또는 구성 일치 여부를 확인하세요")
    if not SESSION_ID.fullmatch(worker.get("thread", "")) or worker.get("repo") != REPO:
        raise ValueError("슬롯의 전체 UUID와 실제 저장소 확인이 필요합니다")
    if (worker.get("model"), worker.get("effort")) != (current["model"], current["effort"]):
        raise ValueError("슬롯의 실제 모델과 추론 수준을 확인하세요")
    if current["policy"] == "warn":
        missing = [name for name in PLUGINS if any(
            results.get(name, {}).get("hosted") != "PASS" or results.get(name, {}).get("hook") not in ("PASS", "N/A")
            for results in (current["plugins"], worker["plugins"]))]
        return missing
    required = set(current["required"]) if current["policy"] == "hold" else set(PLUGINS)
    for name in required:
        for record in (current["plugins"].get(name, {}), worker["plugins"].get(name, {})):
            if record.get("hosted") != "PASS" or record.get("hook") not in ("PASS", "N/A"):
                raise ValueError(f"플러그인 검증 정책으로 배정 보류({name})")
    return []


def runtime_state(current):
    root = current.get("runtime_dir") if current else None
    if not root:
        return {}, {}
    path = Path(root)
    queue = read_json(path / "cloud-slot-queue.json")
    state = read_json(path / "cloud-slot-state.json")
    if not isinstance(queue, dict) or not isinstance(state, dict):
        raise ValueError("기존 Cloud 대기열과 배정 장부를 읽을 수 없습니다")
    return queue, state


def slot_busy(db, slot, state):
    from codex_team_assignments import ACTIVE_CLOUD_SQL

    if slot in state.get("active", {}) or slot in state.get("held", {}):
        return True
    if table_exists(db, "cloud_task_attempts") and db.execute(
        f"SELECT 1 FROM cloud_task_attempts WHERE slot=? AND {ACTIVE_CLOUD_SQL}", (slot,)
    ).fetchone():
        return True
    return table_exists(db, "messages") and db.execute(
        """SELECT 1 FROM messages WHERE recipient=? AND task_key IS NOT NULL
           AND state!='completed'""", (slot,)
    ).fetchone() is not None
