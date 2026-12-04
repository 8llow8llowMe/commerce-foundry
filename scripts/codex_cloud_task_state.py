#!/usr/bin/env python3
"""Record Cloud Task attempts and observations in the existing local team DB."""

from __future__ import annotations

import argparse
from contextlib import closing
import json
import os
import re
import sqlite3
import sys
import time

from codex_team import SUPERVISOR, Team, state_path


KEY = re.compile(r"[A-Za-z0-9_-]{1,160}")
SLOT = re.compile(r"S[1-9][0-9]*")
SHA = re.compile(r"[0-9a-f]{40}")
ACTIVE_SQL = "state IN ('RESERVED', 'UNKNOWN', 'ACCEPTED', 'RUNNING')"
TERMINAL = ("SUCCEEDED", "FAILED", "CANCELLED", "EXPIRED")
OBSERVED = ("UNKNOWN", "ACCEPTED", "RUNNING", *TERMINAL)


class CloudTaskLedger:
    def __init__(self, team: Team, thread: str):
        self.team = team
        self.db = team.db
        self.thread = thread
        with team.transaction():
            self._authorize()
            self.db.execute("""CREATE TABLE IF NOT EXISTS cloud_task_attempts (
                attempt TEXT PRIMARY KEY, issue INTEGER NOT NULL, slot TEXT NOT NULL,
                base_sha TEXT NOT NULL, task_id TEXT UNIQUE, state TEXT NOT NULL,
                reserved_at REAL NOT NULL, observed_at REAL, last_confirmed_state TEXT)""")
            self.db.execute(f"""CREATE UNIQUE INDEX IF NOT EXISTS cloud_task_active_issue
                ON cloud_task_attempts(issue) WHERE {ACTIVE_SQL}""")
            self.db.execute(f"""CREATE UNIQUE INDEX IF NOT EXISTS cloud_task_active_slot
                ON cloud_task_attempts(slot) WHERE {ACTIVE_SQL}""")

    def _authorize(self):
        if not self.thread:
            raise ValueError("등록된 감독의 CODEX_THREAD_ID가 필요합니다")
        self.team.actor(SUPERVISOR, self.thread)

    def _find(self, attempt):
        return self.db.execute(
            "SELECT * FROM cloud_task_attempts WHERE attempt=?", (attempt,)
        ).fetchone()

    def reserve(self, attempt, issue, slot, base_sha):
        if not KEY.fullmatch(attempt) or not SLOT.fullmatch(slot) or not SHA.fullmatch(base_sha):
            raise ValueError("시도 키, S번호 슬롯과 소문자 40자리 기준 SHA를 확인하세요")
        if not 0 < issue < 2**63:
            raise ValueError("이슈 번호는 양의 정수여야 합니다")
        with self.team.transaction():
            self._authorize()
            row = self._find(attempt)
            if row:
                if (row["issue"], row["slot"], row["base_sha"]) != (issue, slot, base_sha):
                    raise ValueError("같은 시도 키를 다른 배정에 사용할 수 없습니다")
                return dict(row)
            if self.db.execute(
                f"SELECT 1 FROM cloud_task_attempts WHERE {ACTIVE_SQL} AND (issue=? OR slot=?)",
                (issue, slot),
            ).fetchone():
                raise ValueError("같은 이슈 또는 슬롯에 활성 Cloud 시도가 있습니다")
            self.db.execute(
                """INSERT INTO cloud_task_attempts(attempt, issue, slot, base_sha, state, reserved_at)
                   VALUES (?, ?, ?, ?, 'RESERVED', ?)""",
                (attempt, issue, slot, base_sha, time.time()),
            )
            return dict(self._find(attempt))

    def observe(self, attempt, state, task_id=None):
        if state not in OBSERVED or (task_id is not None and not KEY.fullmatch(task_id)):
            raise ValueError("관측 상태와 확인한 Cloud Task ID를 확인하세요")
        with self.team.transaction():
            self._authorize()
            row = self._find(attempt)
            if not row:
                raise ValueError("먼저 시도 키를 예약하세요")
            recorded_id = row["task_id"]
            if task_id is not None and recorded_id is not None and task_id != recorded_id:
                raise ValueError("확인된 Cloud Task ID를 바꿀 수 없습니다")
            if row["state"] in TERMINAL:
                if row["state"] != state:
                    raise ValueError("종료 상태를 바꿀 수 없습니다")
                return dict(row)
            if row["last_confirmed_state"] == "RUNNING" and state == "ACCEPTED":
                raise ValueError("실행 중인 시도를 접수 상태로 되돌릴 수 없습니다")
            task_id = task_id or recorded_id
            if state != "UNKNOWN" and task_id is None:
                raise ValueError("응답 불명 외의 상태는 확인한 Cloud Task ID가 필요합니다")
            if task_id is not None and self.db.execute(
                "SELECT 1 FROM cloud_task_attempts WHERE task_id=? AND attempt<>?",
                (task_id, attempt),
            ).fetchone():
                raise ValueError("이미 다른 시도에 저장한 Cloud Task ID입니다")
            confirmed = row["last_confirmed_state"] if state == "UNKNOWN" else state
            self.db.execute(
                """UPDATE cloud_task_attempts SET task_id=?, state=?, observed_at=?, last_confirmed_state=?
                   WHERE attempt=?""",
                (task_id, state, time.time(), confirmed, attempt),
            )
            return dict(self._find(attempt))

    def list(self, attempt=None):
        with self.team.transaction():
            self._authorize()
            if attempt is not None:
                row = self._find(attempt)
                return [dict(row)] if row else []
            rows = self.db.execute("SELECT * FROM cloud_task_attempts ORDER BY reserved_at, attempt")
            return [dict(row) for row in rows]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)
    reserve = sub.add_parser("reserve", help="사람이 확인할 배정 시도 예약")
    reserve.add_argument("attempt")
    reserve.add_argument("--issue", required=True, type=int)
    reserve.add_argument("--slot", required=True)
    reserve.add_argument("--base", required=True)
    observe = sub.add_parser("observe", help="확인한 원격 결과를 기록")
    observe.add_argument("attempt")
    observe.add_argument("state", choices=OBSERVED)
    observe.add_argument("--task-id")
    listing = sub.add_parser("list", help="기록한 배정 시도 조회")
    listing.add_argument("--attempt")
    args = parser.parse_args()
    thread = os.environ.get("CODEX_THREAD_ID")
    if not thread:
        parser.error("등록된 감독의 CODEX_THREAD_ID가 필요합니다")

    with closing(Team(state_path())) as team:
        ledger = CloudTaskLedger(team, thread)
        if args.command == "reserve":
            result = ledger.reserve(args.attempt, args.issue, args.slot, args.base)
        elif args.command == "observe":
            result = ledger.observe(args.attempt, args.state, args.task_id)
        else:
            result = ledger.list(args.attempt)
        print(json.dumps(result, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except (ValueError, OSError, sqlite3.Error) as error:
        print(f"오류: {error}", file=sys.stderr)
        raise SystemExit(1)
