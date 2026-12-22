"""Rehearse recording and recovering a saved Cloud receipt through offline CLIs."""

from contextlib import closing
import json
import os
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest
from uuid import uuid4

from codex_cloud_task_state import CloudTaskLedger
from codex_team import Team


SCRIPTS = Path(__file__).resolve().parent
OFFLINE_COMMANDS = {
    "join": "codex_team.py",
    "send": "codex_team.py",
    "reserve": "codex_cloud_task_state.py",
    "observe": "codex_cloud_task_state.py",
    "inspect-resume": "codex_cloud_task_state.py",
    "list": "codex_cloud_task_state.py",
}
ISSUE = 1020
ATTEMPT = "fixture-1020-receipt-takeover"
BASE = "a" * 40
SLOT = "S1"
RECEIPT_REPORT = {"session_reopened": True, "turn_accepted": True,
                  "turn_outcome": "completed", "worker_receipt": True}


def write_saved_stdout(path, session_id, attempt):
    events = (
        {"type": "thread.started", "thread_id": session_id},
        {"type": "turn.started"},
        {"type": "item.completed", "item": {"id": "item_0", "type": "agent_message",
                                           "phase": "final_answer", "text": f"배정 전문 수신 확인: {attempt}"}},
        {"type": "turn.completed", "usage": {"input_tokens": 0, "cached_input_tokens": 0,
                                            "cache_write_input_tokens": 0, "output_tokens": 0,
                                            "reasoning_output_tokens": 0}},
    )
    path.write_bytes("".join(json.dumps(event, ensure_ascii=False) + "\n" for event in events).encode("utf-8"))
    return ("--events-file", str(path))


class CloudReceiptTakeoverRoundtripTest(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve()

    def run_cli(self, database, actor, command, *args):
        self.assertNotIn("--live", args)
        env = {key: value for key, value in os.environ.items() if not key.upper().startswith("CODEX_")}
        env.update(CODEX_TEAM_DB=str(database), CODEX_THREAD_ID=actor, PATH=str(self.root))
        return subprocess.run(
            [sys.executable, "-B", "-X", "utf8", str(SCRIPTS / OFFLINE_COMMANDS[command]), command, *args],
            cwd=self.root, env=env, encoding="utf-8", capture_output=True, timeout=15, check=False,
        )

    def successful_cli(self, *args):
        result = self.run_cli(*args)
        self.assertEqual((0, ""), (result.returncode, result.stderr))
        return result.stdout

    def json_cli(self, *args):
        return json.loads(self.successful_cli(*args))

    def assert_rejected(self, database, actor, error, *args):
        result = self.run_cli(database, actor, *args)
        self.assertEqual((1, ""), (result.returncode, result.stdout), result.stderr)
        self.assertIn(error, result.stderr)

    def seed_interactive_attempt(self, database, actor, session_id):
        branch = f"test/be/{ISSUE}-receipt-takeover-fixture"
        # Public reserve creates legacy rows. Seed the interactive reservation without launching Cloud.
        with closing(Team(database, existing=True)) as team:
            reserved = CloudTaskLedger(team, actor).reserve(
                ATTEMPT, ISSUE, SLOT, BASE, branch=branch, environment="fixture-env",
            )
        unknown = self.json_cli(database, actor, "observe", ATTEMPT, "UNKNOWN", "--thread-id", session_id)
        self.assertIsInstance(unknown["observed_at"], float)
        self.assertEqual({
            "attempt": ATTEMPT, "issue": ISSUE, "slot": SLOT, "base_sha": BASE,
            "task_id": None, "state": "UNKNOWN", "last_confirmed_state": None, "release_evidence": None,
            "reserved_at": reserved["reserved_at"], "observed_at": unknown["observed_at"],
            "branch": branch, "environment": "fixture-env", "thread_id": session_id,
        }, unknown)
        return unknown

    def test_saved_receipt_survives_process_restart_and_supervisor_takeover(self):
        primary = self.root / "primary.sqlite"
        secondary = self.root / "secondary.sqlite"
        former, successor, other_supervisor = (str(uuid4()) for _ in range(3))
        session_id, other_session = str(uuid4()), str(uuid4())
        self.successful_cli(primary, former, "join", "supervisor")
        for role in (SLOT, "S2"):
            self.successful_cli(primary, str(uuid4()), "join", role)
        unknown = self.seed_interactive_attempt(primary, former, session_id)

        receipt_path = self.root / "resume.stdout.jsonl"
        receipt = write_saved_stdout(receipt_path, session_id, ATTEMPT)
        raw_stdout = receipt_path.read_bytes()
        primary_before_inspection = primary.read_bytes()
        self.assertEqual(RECEIPT_REPORT, self.json_cli(primary, former, "inspect-resume", ATTEMPT, *receipt))
        self.assertEqual(primary_before_inspection, primary.read_bytes())
        self.assertEqual(raw_stdout, receipt_path.read_bytes())
        self.assertEqual({"state": "ACCEPTED", "recorded": True},
                         self.json_cli(primary, former, "observe", ATTEMPT, "ACCEPTED", *receipt))
        accepted, = self.json_cli(primary, former, "list", "--attempt", ATTEMPT)
        self.assertIsInstance(accepted["observed_at"], float)
        self.assertEqual({**unknown, "state": "ACCEPTED", "last_confirmed_state": "ACCEPTED",
                          "observed_at": accepted["observed_at"]}, accepted)

        self.successful_cli(primary, successor, "join", "supervisor", "--takeover")
        after_takeover = primary.read_bytes()
        self.assertEqual([accepted], self.json_cli(primary, successor, "list", "--attempt", ATTEMPT))
        self.assertEqual(RECEIPT_REPORT, self.json_cli(primary, successor, "inspect-resume", ATTEMPT, *receipt))
        self.assertEqual({"state": "ACCEPTED", "recorded": False},
                         self.json_cli(primary, successor, "observe", ATTEMPT, "ACCEPTED", *receipt))
        self.assertEqual([accepted], self.json_cli(primary, successor, "list", "--attempt", ATTEMPT))
        self.assertEqual(after_takeover, primary.read_bytes())

        # Keep the same attempt key in a populated second team, with its own supervisor and approved UUID.
        self.successful_cli(secondary, other_supervisor, "join", "supervisor")
        other_unknown = self.seed_interactive_attempt(secondary, other_supervisor, other_session)
        other_receipt = write_saved_stdout(self.root / "secondary.stdout.jsonl", other_session, ATTEMPT)
        wrong_key = write_saved_stdout(self.root / "wrong-key.jsonl", session_id, "fixture-1020-different-key")
        primary_before_rejections, secondary_before_rejections = primary.read_bytes(), secondary.read_bytes()
        self.assertEqual(RECEIPT_REPORT,
                         self.json_cli(secondary, other_supervisor, "inspect-resume", ATTEMPT, *other_receipt))

        self.assert_rejected(primary, former, "소유자", "inspect-resume", ATTEMPT, *receipt)
        self.assert_rejected(primary, former, "소유자", "observe", ATTEMPT, "ACCEPTED", *receipt)
        self.assert_rejected(primary, successor, "장부의 세션 UUID", "inspect-resume", ATTEMPT, *other_receipt)
        self.assert_rejected(primary, successor, "장부의 세션 UUID", "observe", ATTEMPT, "ACCEPTED", *other_receipt)
        self.assert_rejected(primary, successor, "배정 키가 장부와 일치하지", "observe", ATTEMPT, "ACCEPTED", *wrong_key)
        self.assert_rejected(secondary, other_supervisor, "장부의 세션 UUID", "inspect-resume", ATTEMPT, *receipt)
        self.assert_rejected(secondary, other_supervisor, "장부의 세션 UUID", "observe", ATTEMPT, "ACCEPTED", *receipt)

        for issue, slot in ((ISSUE, "S2"), (ISSUE + 2, SLOT)):
            with self.subTest(issue=issue, slot=slot):
                self.assert_rejected(primary, successor, "활성 Cloud 시도", "reserve", "fixture-conflict",
                                     "--issue", str(issue), "--slot", slot, "--base", BASE)
                self.assert_rejected(primary, successor, "활성 Cloud 배정", "send", slot, "--from-role", "supervisor",
                                     "--backend", "local", "--message", "합성 중복 배정", "--task-key", f"#{issue}/retry")

        self.assertEqual([accepted], self.json_cli(primary, successor, "list"))
        self.assertEqual([other_unknown], self.json_cli(secondary, other_supervisor, "list"))
        self.assertEqual(primary_before_rejections, primary.read_bytes())
        self.assertEqual(secondary_before_rejections, secondary.read_bytes())
        self.assertEqual(raw_stdout, receipt_path.read_bytes())


if __name__ == "__main__":
    unittest.main()
