"""Check cross-backend assignment conflicts inside the caller's team transaction."""
import json
from pathlib import Path
import re


ACTIVE_CLOUD_SQL = "state IN ('RESERVED', 'UNKNOWN', 'ACCEPTED', 'RUNNING')"
ISSUE_TASK_KEY = re.compile(r"#?([0-9]{1,19})")


def issue_from_task_key(task_key):
    prefix = task_key.partition("/")[0].strip()
    match = ISSUE_TASK_KEY.fullmatch(prefix)
    if match:
        issue = int(match[1])
        if 0 < issue < 2**63:
            return issue
    return None


def dispatch_key(job):
    return f"cf-five-minute-{job['slot'].lower()}-{job['issue']}-{job['branch'].split('/')[-1]}"


def last_scheduled_job(queue, state, slot):
    return next((entry for entry in reversed(queue["queue"])
                 if entry["slot"] == slot and dispatch_key(entry) in state["sent"]), None)


def scheduled_cloud_conflicts(db, slot, issue):
    """Read the 5-minute ledger under the same SQLite write lock as its updater."""
    if not db.execute("SELECT 1 FROM sqlite_master WHERE name='cloud_supervisor_profile'").fetchone():
        return False
    row = db.execute("SELECT data FROM cloud_supervisor_profile WHERE id=1").fetchone()
    root = json.loads(row[0]).get("runtime_dir") if row else None
    if not root:
        return False
    runtime = Path(root)
    queue = json.loads((runtime / "cloud-slot-queue.json").read_text(encoding="utf-8-sig"))
    state = json.loads((runtime / "cloud-slot-state.json").read_text(encoding="utf-8-sig"))
    if slot in state["active"] or slot in state["held"]:
        return True
    if issue is None:
        return False
    if any(row["issue"] == issue for row in state["active"].values()):
        return True
    for waiting in state["held"]:
        previous = last_scheduled_job(queue, state, waiting)
        if previous and previous["issue"] == issue:
            return True
    return False


def cloud_assignment_conflicts(db, slot, task_key, *, include_scheduled=True):
    issue = issue_from_task_key(task_key)
    if include_scheduled and scheduled_cloud_conflicts(db, slot, issue):
        return True
    has_ledger = db.execute("""SELECT 1 FROM sqlite_master
        WHERE type='table' AND name='cloud_task_attempts'""").fetchone()
    if not has_ledger:
        return False
    return db.execute(f"""SELECT 1 FROM cloud_task_attempts
        WHERE {ACTIVE_CLOUD_SQL} AND (slot=? OR issue=?)""",
        (slot, issue)).fetchone() is not None


def local_assignment_conflicts(db, slot, issue, *, cloud=False):
    query = "SELECT recipient, task_key FROM messages WHERE task_key IS NOT NULL AND state!='completed'"
    if cloud and db.execute("""SELECT 1 FROM sqlite_master
                             WHERE type='table' AND name='cloud_merged_assignments'""").fetchone():
        query += " AND NOT EXISTS (SELECT 1 FROM cloud_merged_assignments WHERE message_id=messages.id)"
    assignments = db.execute(query)
    return any(row["recipient"] == slot or (issue is not None and issue_from_task_key(row["task_key"]) == issue)
               for row in assignments)
