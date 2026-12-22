"""Same-host Codex supervisor fencing on the existing team SQLite database."""

from contextlib import contextmanager
import os
import re
import time
import uuid


THREAD = re.compile(r"[a-fA-F0-9]{8}(?:-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}")


def current_session(environ=None):
    environ = os.environ if environ is None else environ
    thread = environ.get("CODEX_THREAD_ID")
    return thread.lower() if thread and THREAD.fullmatch(thread) else None


def table_exists(db, name):
    return db.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?", (name,)).fetchone() is not None


def owner(db):
    if db is None or not table_exists(db, "members"):
        return None
    row = db.execute("SELECT thread,generation FROM members WHERE role='supervisor'").fetchone()
    return dict(row) if row else None


def history(db, limit=20):
    if db is None or not table_exists(db, "supervisor_handoff_history"):
        return []
    return [dict(row) for row in db.execute(
        "SELECT generation,action,at FROM supervisor_handoff_history ORDER BY id DESC LIMIT ?", (limit,)
    )]


def record(db, generation, action):
    db.execute("""CREATE TABLE IF NOT EXISTS supervisor_handoff_history (
                  id INTEGER PRIMARY KEY, generation INTEGER NOT NULL, action TEXT NOT NULL, at REAL NOT NULL)""")
    db.execute("INSERT INTO supervisor_handoff_history (generation,action,at) VALUES (?,?,?)",
               (generation, action, time.time()))


def prepared(db, generation):
    if not table_exists(db, "supervisor_handoff_history"):
        return False
    row = db.execute("""SELECT action FROM supervisor_handoff_history WHERE generation=?
                        ORDER BY id DESC LIMIT 1""", (generation,)).fetchone()
    return bool(row and row[0] == "prepared")


def check(db, *, thread=None, generation=None, allow_prepared=False):
    member = owner(db)
    if not member or not member["thread"] or (thread is not None and member["thread"] != thread) or (
        generation is not None and member["generation"] != generation
    ):
        raise ValueError("현재 감독 권한을 다시 확인하세요")
    if prepared(db, member["generation"]) and not allow_prepared:
        raise ValueError("감독 권한 인계를 준비 중입니다")
    return member


def role_status(db, thread):
    member = owner(db)
    return {"identity": "runtime" if thread else "unavailable",
            "active_supervisor": bool(thread and member and thread == member["thread"]),
            "generation": member["generation"] if member else None,
            "handoff_prepared": bool(member and prepared(db, member["generation"]))}


def process_is_gone(pid):
    if os.name == "nt":
        import ctypes
        from ctypes import wintypes
        kernel = ctypes.WinDLL("kernel32", use_last_error=True)
        kernel.OpenProcess.argtypes = (wintypes.DWORD, wintypes.BOOL, wintypes.DWORD)
        kernel.OpenProcess.restype = wintypes.HANDLE
        kernel.CloseHandle.argtypes = (wintypes.HANDLE,)
        handle = kernel.OpenProcess(0x1000, False, pid)
        if not handle:
            return ctypes.get_last_error() == 87  # invalid PID
        kernel.CloseHandle(handle)
        return False
    try:
        os.kill(pid, 0)
    except ProcessLookupError:
        return True
    except PermissionError:
        pass
    return False


def active_effect(db):
    if not table_exists(db, "supervisor_effects"):
        return False
    # Crashed launchers cannot issue new calls. Their existing per-item attempt
    # remains occupied until reconciliation, even when this process fence expires.
    for row in db.execute("SELECT token,pid FROM supervisor_effects").fetchall():
        if not process_is_gone(row["pid"]):
            return True
        db.execute("DELETE FROM supervisor_effects WHERE token=?", (row["token"],))
    return False


@contextmanager
def effect(team, *, thread=None, generation=None):
    """Fence ownership from just before I/O until the local request returns."""
    token = uuid.uuid4().hex
    with team.transaction():
        member = check(team.db, thread=thread, generation=generation)
        team.db.execute("""CREATE TABLE IF NOT EXISTS supervisor_effects (
                           token TEXT PRIMARY KEY,generation INTEGER NOT NULL,pid INTEGER NOT NULL)""")
        team.db.execute("INSERT INTO supervisor_effects VALUES (?,?,?)",
                        (token, member["generation"], os.getpid()))
    try:
        yield
    finally:
        with team.transaction():
            team.db.execute("DELETE FROM supervisor_effects WHERE token=?", (token,))
