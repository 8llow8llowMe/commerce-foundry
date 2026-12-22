#!/usr/bin/env python3
"""Record Cloud Task attempts and observations in the existing local team DB."""

from __future__ import annotations

import argparse
from contextlib import closing
import json
import os
from pathlib import Path
import sqlite3
import sys
import time

from codex_supervisor_ownership import check, effect
from codex_team import SUPERVISOR, Team, state_path
from codex_team_assignments import ACTIVE_CLOUD_SQL, scheduled_cloud_conflicts, local_assignment_conflicts
from codex_cloud_session import (
    ASSIGNMENT_KEY as KEY, ENV_ID, PROJECT_DEFAULT, SESSION_ID, SHA, SLOT,
    inspect_resume_events, launch_args, resume_args, run_session,
)


TASK_TERMINAL = ("SUCCEEDED", "FAILED", "CANCELLED", "EXPIRED")
TERMINAL = (*TASK_TERMINAL, "NOT_CREATED")
OBSERVED = ("UNKNOWN", "ACCEPTED", "RUNNING", *TASK_TERMINAL)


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
                reserved_at REAL NOT NULL, observed_at REAL, last_confirmed_state TEXT,
                release_evidence TEXT)""")
            columns = {row["name"] for row in self.db.execute("PRAGMA table_info(cloud_task_attempts)")}
            if "release_evidence" not in columns:
                self.db.execute("ALTER TABLE cloud_task_attempts ADD COLUMN release_evidence TEXT")
            for name in ("branch", "environment", "thread_id"):
                if name not in columns:
                    self.db.execute(f"ALTER TABLE cloud_task_attempts ADD COLUMN {name} TEXT")
            self.db.execute("""CREATE UNIQUE INDEX IF NOT EXISTS cloud_task_thread
                ON cloud_task_attempts(thread_id) WHERE thread_id IS NOT NULL""")
            self.db.execute(f"""CREATE UNIQUE INDEX IF NOT EXISTS cloud_task_active_issue
                ON cloud_task_attempts(issue) WHERE {ACTIVE_CLOUD_SQL}""")
            self.db.execute(f"""CREATE UNIQUE INDEX IF NOT EXISTS cloud_task_active_slot
                ON cloud_task_attempts(slot) WHERE {ACTIVE_CLOUD_SQL}""")

    def _authorize(self):
        if not self.thread:
            raise ValueError("등록된 감독의 CODEX_THREAD_ID가 필요합니다")
        self.team.actor(SUPERVISOR, self.thread)

    def _find(self, attempt):
        return self.db.execute(
            "SELECT * FROM cloud_task_attempts WHERE attempt=?", (attempt,)
        ).fetchone()

    def reserve(self, attempt, issue, slot, base_sha, *, branch=None, environment=None,
                legacy_launch=False):
        if not KEY.fullmatch(attempt) or not SLOT.fullmatch(slot) or not SHA.fullmatch(base_sha):
            raise ValueError("시도 키, S번호 슬롯과 소문자 40자리 기준 SHA를 확인하세요")
        if not 0 < issue < 2**63:
            raise ValueError("이슈 번호는 양의 정수여야 합니다")
        if branch is not None and not (environment == PROJECT_DEFAULT or ENV_ID.fullmatch(environment or "")):
            raise ValueError("승인된 Cloud 환경 ID가 필요합니다")
        with self.team.transaction():
            self._authorize()
            if legacy_launch:
                from codex_cloud_environment import profile
                if profile(self.db) or environment != PROJECT_DEFAULT:
                    raise ValueError("관리 환경의 신규 작업자는 provision과 attest를 거쳐 배정하세요")
            row = self._find(attempt)
            if row:
                if branch is not None:
                    raise ValueError("이미 기록한 시도입니다. 조회 또는 Cloud 세션 재개를 사용하세요")
                if (row["issue"], row["slot"], row["base_sha"]) != (issue, slot, base_sha):
                    raise ValueError("같은 시도 키를 다른 배정에 사용할 수 없습니다")
                return dict(row)
            if self.db.execute(
                f"SELECT 1 FROM cloud_task_attempts WHERE {ACTIVE_CLOUD_SQL} AND (issue=? OR slot=?)",
                (issue, slot),
            ).fetchone():
                raise ValueError("같은 이슈 또는 슬롯에 활성 Cloud 시도가 있습니다")
            if scheduled_cloud_conflicts(self.db, slot, issue):
                raise ValueError("같은 이슈 또는 슬롯에 미완료 예약 Cloud 배정이 있습니다")
            if local_assignment_conflicts(self.db, slot, issue):
                raise ValueError("같은 이슈 또는 슬롯에 미완료 Local 배정이 있습니다")
            initial = "UNKNOWN" if branch is not None else "RESERVED"
            self.db.execute("""INSERT INTO cloud_task_attempts
                (attempt, issue, slot, base_sha, state, reserved_at, branch, environment)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)""",
                (attempt, issue, slot, base_sha, initial, time.time(), branch, environment))
            return dict(self._find(attempt))

    def observe(self, attempt, state, task_id=None, *, thread_id=None):
        if state not in OBSERVED or (task_id is not None and not KEY.fullmatch(task_id)):
            raise ValueError("관측 상태와 확인한 Cloud Task ID를 확인하세요")
        with self.team.transaction():
            self._authorize()
            row = self._find(attempt)
            if not row:
                raise ValueError("먼저 시도 키를 예약하세요")
            if thread_id is not None:
                if not row["branch"] or not SESSION_ID.fullmatch(thread_id):
                    raise ValueError("대화형 Cloud 배정과 /status의 전체 Cloud 세션 ID를 확인하세요")
                thread_id = thread_id.lower()
                if row["thread_id"] and row["thread_id"] != thread_id:
                    raise ValueError("확인된 Cloud 세션 ID를 바꿀 수 없습니다")
            if row["branch"] and task_id is not None:
                raise ValueError("대화형 배정에는 --thread-id를 사용하세요")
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
            thread_id = thread_id or row["thread_id"]
            if state != "UNKNOWN" and task_id is None and thread_id is None:
                raise ValueError("응답 불명 외의 상태는 확인한 Cloud Task ID 또는 세션 ID가 필요합니다")
            if task_id is not None and self.db.execute(
                "SELECT 1 FROM cloud_task_attempts WHERE task_id=? AND attempt<>?",
                (task_id, attempt),
            ).fetchone():
                raise ValueError("이미 다른 시도에 저장한 Cloud Task ID입니다")
            if thread_id is not None and self.db.execute(
                "SELECT 1 FROM cloud_task_attempts WHERE thread_id=? AND attempt<>?",
                (thread_id, attempt),
            ).fetchone():
                raise ValueError("이미 다른 시도에 저장한 Cloud 세션 ID입니다")
            confirmed = row["last_confirmed_state"] if state == "UNKNOWN" else state
            self.db.execute(
                """UPDATE cloud_task_attempts SET task_id=?, thread_id=?, state=?, observed_at=?, last_confirmed_state=?
                   WHERE attempt=?""",
                (task_id, thread_id, state, time.time(), confirmed, attempt),
            )
            return dict(self._find(attempt))

    def release_unsubmitted(self, attempt, evidence):
        if not KEY.fullmatch(attempt) or not evidence.strip() or len(evidence) > 512:
            raise ValueError("시도 키와 Task가 미생성된 확인 근거를 적으세요")
        with self.team.transaction():
            self._authorize()
            row = self._find(attempt)
            if not row:
                raise ValueError("먼저 시도 키를 예약하세요")
            if row["state"] == "NOT_CREATED" and row["release_evidence"] == evidence:
                return dict(row)
            if (row["state"] not in ("RESERVED", "UNKNOWN") or row["task_id"] is not None
                    or row["thread_id"] is not None or row["last_confirmed_state"] is not None):
                raise ValueError("Task 관측 없이 미생성이 확인된 예약만 해제할 수 있습니다")
            self.db.execute("""UPDATE cloud_task_attempts
                SET state='NOT_CREATED',observed_at=?,release_evidence=? WHERE attempt=?""",
                            (time.time(), evidence, attempt))
            return dict(self._find(attempt))

    def list(self, attempt=None):
        with self.team.transaction():
            self._authorize()
            if attempt is not None:
                row = self._find(attempt)
                return [dict(row)] if row else []
            rows = self.db.execute("SELECT * FROM cloud_task_attempts ORDER BY reserved_at, attempt")
            return [dict(row) for row in rows]


def _active_session_row(db, attempt):
    columns = {row["name"] for row in db.execute("PRAGMA table_info(cloud_task_attempts)")}
    if not {"branch", "thread_id"} <= columns:
        raise ValueError("대화형 Cloud 배정 장부가 없습니다")
    row = db.execute(f"""SELECT * FROM cloud_task_attempts
        WHERE attempt=? AND {ACTIVE_CLOUD_SQL} AND branch IS NOT NULL AND branch!=''""",
        (attempt,)).fetchone()
    thread_id = row["thread_id"] if row else None
    if not isinstance(thread_id, str) or not SESSION_ID.fullmatch(thread_id):
        raise ValueError("전체 세션 UUID가 기록된 활성 대화형 Cloud 배정을 지정하세요")
    return dict(row)


def _resume_snapshot(team, supervisor, attempt):
    if not KEY.fullmatch(attempt):
        raise ValueError("Cloud 배정 키를 확인하세요")
    with team.db:
        team.db.execute("BEGIN")
        actor = team.actor(SUPERVISOR, supervisor)
        return actor["generation"], _active_session_row(team.db, attempt)


def _read_resume_evidence(events_file, thread_id, attempt):
    try:
        with events_file.open("rb") as stream:
            return inspect_resume_events(stream, thread_id, attempt)
    except OSError:
        raise ValueError("저장한 Cloud JSONL 파일을 읽을 수 없습니다") from None


def _observe_worker_receipt(team, supervisor, attempt, events_file):
    generation, snapshot = _resume_snapshot(team, supervisor, attempt)
    state, confirmed = snapshot["state"], snapshot["last_confirmed_state"]
    if (snapshot["task_id"] is not None
            or (state, confirmed) not in (("UNKNOWN", None), ("UNKNOWN", "ACCEPTED"), ("ACCEPTED", "ACCEPTED"))):
        raise ValueError("Cloud 수신은 응답 불명 또는 이미 접수된 대화형 배정에만 기록할 수 있습니다")

    evidence = _read_resume_evidence(events_file, snapshot["thread_id"], attempt)
    if not evidence["worker_receipt"]:
        raise ValueError("성공한 Cloud 턴에서 작업자 수신 확인을 찾을 수 없습니다")

    with team.transaction():
        if team.actor(SUPERVISOR, supervisor)["generation"] != generation:
            raise ValueError("Cloud 수신 확인 중 감독 등록이 변경되었습니다")
        current = _active_session_row(team.db, attempt)
        # The same assignment may have been accepted by a concurrent writer.
        accepted = {**snapshot, "state": "ACCEPTED", "last_confirmed_state": "ACCEPTED",
                    "observed_at": current["observed_at"]}
        if current == accepted:
            return {"state": "ACCEPTED", "recorded": False}
        if current != snapshot:
            raise ValueError("Cloud 수신 확인 중 배정 장부가 변경되었습니다")
        if confirmed == "ACCEPTED":
            # A saved capture can replay the prior receipt after a newer UNKNOWN observation.
            return {"state": "UNKNOWN", "recorded": False}
        team.db.execute("""UPDATE cloud_task_attempts
            SET state='ACCEPTED', last_confirmed_state='ACCEPTED', observed_at=? WHERE attempt=?""",
            (time.time(), attempt))
    return {"state": "ACCEPTED", "recorded": True}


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
    identifier = observe.add_mutually_exclusive_group()
    identifier.add_argument("--task-id")
    identifier.add_argument("--thread-id")
    identifier.add_argument("--events-file", type=Path, help="ACCEPTED를 확인할 저장된 Cloud 재개 stdout JSONL")
    launch = sub.add_parser("launch", help="전용 브랜치의 작업을 대화형 Codex Cloud에 배정")
    launch.add_argument("attempt")
    launch.add_argument("--issue", required=True, type=int)
    launch.add_argument("--slot", required=True)
    launch.add_argument("--base", required=True)
    launch.add_argument("--branch", required=True)
    environment = launch.add_mutually_exclusive_group(required=True)
    environment.add_argument("--env", help="이전 호출 형식. 관리 환경은 supervisor provision으로 실행")
    environment.add_argument("--project-default", action="store_true",
                             help="현재 프로젝트의 기본 Cloud 환경을 명시적으로 선택")
    launch.add_argument("--message-file", required=True)
    resume = sub.add_parser("resume", help="기록된 Cloud 세션을 전체 ID로 재개")
    resume.add_argument("attempt")
    inspect_resume = sub.add_parser("inspect-resume", help="저장한 Cloud 재개 stdout JSONL 관측 확인")
    inspect_resume.add_argument("attempt")
    inspect_resume.add_argument("--events-file", type=Path, required=True)
    release = sub.add_parser("release-unsubmitted", help="공식 기록의 Task 미생성을 확인하고 예약 해제")
    release.add_argument("attempt")
    release.add_argument("--evidence", required=True, help="미생성을 확인한 근거의 요약 또는 참조")
    listing = sub.add_parser("list", help="기록한 배정 시도 조회")
    listing.add_argument("--attempt")
    args = parser.parse_args()
    receipt_observation = args.command == "observe" and args.events_file is not None
    if receipt_observation and args.state != "ACCEPTED":
        observe.error("--events-file은 ACCEPTED 상태에만 사용할 수 있습니다")
    thread = os.environ.get("CODEX_THREAD_ID")
    if not thread:
        parser.error("등록된 감독의 CODEX_THREAD_ID가 필요합니다")

    if args.command == "inspect-resume":
        with closing(Team(state_path(), readonly=True)) as team:
            _, snapshot = _resume_snapshot(team, thread, args.attempt)
        result = _read_resume_evidence(args.events_file, snapshot["thread_id"], args.attempt)
        print(json.dumps(result, ensure_ascii=False, indent=2))
        return 0

    if receipt_observation:
        with closing(Team(state_path(), existing=True)) as team:
            result = _observe_worker_receipt(team, thread, args.attempt, args.events_file)
        print(json.dumps(result, ensure_ascii=False, indent=2))
        return 0

    with closing(Team(state_path())) as team:
        ledger = CloudTaskLedger(team, thread)
        if args.command in ("launch", "resume"):
            generation = check(team.db, thread=thread)["generation"]
        if args.command == "launch":
            command = launch_args(args)
            ledger.reserve(args.attempt, args.issue, args.slot, args.base,
                           branch=args.branch, environment=args.env or PROJECT_DEFAULT,
                           legacy_launch=True)
        elif args.command == "resume":
            rows = ledger.list(args.attempt)
            if not rows or not rows[0]["thread_id"]:
                raise ValueError("먼저 확인한 Cloud 세션 ID를 관측 기록에 연결하세요")
            command = resume_args(rows[0]["thread_id"])
        elif args.command == "reserve":
            result = ledger.reserve(args.attempt, args.issue, args.slot, args.base)
        elif args.command == "observe":
            result = ledger.observe(args.attempt, args.state, args.task_id, thread_id=args.thread_id)
        elif args.command == "release-unsubmitted":
            result = ledger.release_unsubmitted(args.attempt, args.evidence)
        else:
            result = ledger.list(args.attempt)
        if args.command in ("launch", "resume"):
            with effect(team, thread=thread, generation=generation):
                return run_session(command)
    print(json.dumps(result, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except (ValueError, OSError, sqlite3.Error) as error:
        print(f"오류: {error}", file=sys.stderr)
        raise SystemExit(1)
