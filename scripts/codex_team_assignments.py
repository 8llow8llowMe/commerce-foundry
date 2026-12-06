"""Check cross-backend assignment conflicts inside the caller's team transaction."""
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


def cloud_assignment_conflicts(db, slot, task_key):
    has_ledger = db.execute("""SELECT 1 FROM sqlite_master
        WHERE type='table' AND name='cloud_task_attempts'""").fetchone()
    if not has_ledger:
        return False
    return db.execute(f"""SELECT 1 FROM cloud_task_attempts
        WHERE {ACTIVE_CLOUD_SQL} AND (slot=? OR issue=?)""",
        (slot, issue_from_task_key(task_key))).fetchone() is not None


def local_assignment_conflicts(db, slot, issue):
    assignments = db.execute("""SELECT recipient, task_key FROM messages
        WHERE task_key IS NOT NULL AND state!='completed'""")
    return any(row["recipient"] == slot or issue_from_task_key(row["task_key"]) == issue
               for row in assignments)
