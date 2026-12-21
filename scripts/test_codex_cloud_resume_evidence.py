from codecs import BOM_UTF8
from contextlib import closing
from io import BytesIO
import json
import os
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
from uuid import uuid4

from codex_cloud_session import inspect_resume_events
from codex_cloud_task_state import CloudTaskLedger, _observe_worker_receipt
from codex_team import Team


ATTEMPT = "cf-42-a"
THREAD = "01900000-0000-8000-8000-00000000a001"
OTHER_THREAD = "01900000-0000-8000-8000-00000000a002"
RECEIPT = f"배정 전문 수신 확인: {ATTEMPT}"
WRONG_RECEIPT = "배정 전문 수신 확인: cf-42-b"
BASE = "a" * 40
SCRIPT = Path(__file__).with_name("codex_cloud_task_state.py")
OPEN = {"type": "thread.started", "thread_id": THREAD}
START = {"type": "turn.started"}
COMPLETED = {"type": "turn.completed", "usage": {
    "input_tokens": 0, "cached_input_tokens": 0, "cache_write_input_tokens": 0,
    "output_tokens": 0, "reasoning_output_tokens": 0,
}}
FAILED = {"type": "turn.failed", "error": {"message": "private failure detail"}}


def saved_stdout(*events):
    return b"".join((json.dumps(event, ensure_ascii=False) + "\n").encode("utf-8") for event in events)


def message(text, *, item_id="item_0", **data):
    return {"type": "item.completed", "item": {"id": item_id, "type": "agent_message", "text": text, **data}}


VALID_RECEIPT = saved_stdout(OPEN, START, message(f"{RECEIPT}\nprivate response body"), COMPLETED)


class ResumeEventTests(unittest.TestCase):
    def inspect(self, data):
        return inspect_resume_events(BytesIO(data), THREAD, ATTEMPT)

    def test_completed_turn_reports_exact_receipt_for_supported_phases(self):
        response = f"\r\n\t\r\n{RECEIPT}\r\nprivate response body"
        for phase in ({}, {"phase": None}, {"phase": "commentary"}, {"phase": "final_answer"}):
            with self.subTest(phase=phase):
                stream = saved_stdout({**OPEN, "thread_id": THREAD.upper()}, START,
                                      message(response, **phase), COMPLETED)
                self.assertEqual({"session_reopened": True, "turn_accepted": True,
                                  "turn_outcome": "completed", "worker_receipt": True},
                                 self.inspect(stream.replace(b"\n", b"\r\n")))

    def test_utf8_bom_is_allowed_only_on_first_line(self):
        valid = saved_stdout(OPEN, START, message(RECEIPT), COMPLETED)
        self.assertTrue(self.inspect(BOM_UTF8 + valid)["worker_receipt"])
        with self.assertRaises(ValueError):
            self.inspect(saved_stdout(OPEN) + BOM_UTF8 + saved_stdout(START, COMPLETED))
        with self.assertRaises(ValueError):
            self.inspect(valid.decode("utf-8").encode("utf-16"))

    def test_a_later_agent_message_can_acknowledge_the_assignment(self):
        stream = saved_stdout(OPEN, START, message("상태를 확인합니다.", phase="commentary"),
                              message(RECEIPT, item_id="item_1", phase="final_answer"), COMPLETED)
        self.assertTrue(self.inspect(stream)["worker_receipt"])

    def test_weak_or_unrelated_output_does_not_prove_receipt(self):
        weak = (
            message("배정은 수신했고 작업을 시작했습니다."),
            message(f"배정 전문 수신 표식: {ATTEMPT}"),
            message(f"```\n{RECEIPT}\n```"),
            message(f"설명\n{RECEIPT}"),
            message(f"> {RECEIPT}"),
            message(f" {RECEIPT} "),
            message(RECEIPT, phase="partial_answer"),
            {**message(RECEIPT), "type": "item.started"},
            {**message(RECEIPT), "type": "item.updated"},
            {"type": "item.completed", "item": {"id": "item_0", "type": "reasoning", "text": RECEIPT}},
            {"type": "item.completed", "item": {"id": "item_0", "type": "command_execution",
                "command": "printf", "aggregated_output": RECEIPT, "exit_code": 0, "status": "completed"}},
            {"type": "item.completed", "item": {"id": "item_0", "type": "mcp_tool_call", "server": "test",
                "tool": "read", "result": {"content": [{"type": "text", "text": RECEIPT}]}, "status": "completed"}},
        )
        for event in weak:
            with self.subTest(event=event):
                result = self.inspect(saved_stdout(OPEN, START, event, COMPLETED))
                self.assertEqual("completed", result["turn_outcome"])
                self.assertFalse(result["worker_receipt"])
        self.assertFalse(self.inspect(saved_stdout(OPEN, START, COMPLETED))["worker_receipt"])

    def test_failed_turn_retains_acceptance_only(self):
        result = self.inspect(saved_stdout(OPEN, START, message(RECEIPT),
                                           {"type": "error", "message": "private"}, FAILED))
        self.assertEqual({"session_reopened": True, "turn_accepted": True,
                          "turn_outcome": "failed", "worker_receipt": False}, result)

    def test_wrong_worker_receipt_conflicts_even_with_a_matching_message(self):
        for messages in ((message(WRONG_RECEIPT),), (message(f"{RECEIPT}\n{WRONG_RECEIPT}"),),
                         (message(RECEIPT), message(WRONG_RECEIPT, item_id="item_1"))):
            with self.subTest(messages=messages):
                with self.assertRaisesRegex(ValueError, "배정 키"):
                    self.inspect(saved_stdout(OPEN, START, *messages, COMPLETED))

    def test_malformed_receipt_conflicts_even_with_a_matching_message(self):
        for malformed in ("배정 전문 수신 확인: cf/42/b", "배정 전문 수신 확인: ", f"{RECEIPT} (확인)"):
            with self.subTest(malformed=malformed):
                with self.assertRaisesRegex(ValueError, "배정 키 형식"):
                    self.inspect(saved_stdout(OPEN, START, message(f"{RECEIPT}\n{malformed}"), COMPLETED))

    def test_rejects_mismatched_truncated_or_concatenated_contexts(self):
        valid = saved_stdout(OPEN, START, message(RECEIPT), COMPLETED)
        cases = (
            saved_stdout({**OPEN, "thread_id": OTHER_THREAD}, START, message(RECEIPT), COMPLETED),
            saved_stdout({**OPEN, "thread_id": "01900000"}, START, COMPLETED),
            saved_stdout(OPEN),
            saved_stdout(OPEN, START, message(RECEIPT)),
            valid[:-1],
            valid + valid,
            valid + saved_stdout(FAILED),
            saved_stdout(OPEN, START, START, COMPLETED),
            saved_stdout(OPEN, START, OPEN, COMPLETED),
            saved_stdout(OPEN, message(RECEIPT), START, COMPLETED),
            saved_stdout(OPEN, {**START, "thread_id": OTHER_THREAD}, COMPLETED),
            saved_stdout(OPEN, START, {"type": "error", "message": "fatal"}, COMPLETED),
            saved_stdout(OPEN, START, message(RECEIPT), message("second item with same ID"), COMPLETED),
        )
        for data in cases:
            with self.subTest(data=data):
                with self.assertRaises(ValueError):
                    self.inspect(data)

    def test_rejects_malformed_json_or_event_payloads(self):
        prefix = saved_stdout(OPEN, START)
        terminal = saved_stdout(COMPLETED)
        for data in (b"\xff\n" + terminal, b"not json\n" + terminal, b"\n" + terminal, b"[]\n" + terminal,
                     b'{"type":0}\n' + terminal, b'{"type":"error","type":"turn.completed","usage":{}}\n',
                     b'{"type":"turn.completed","usage":{"input_tokens":NaN}}\n',
                     saved_stdout({"type": "item.completed", "item": {"type": "agent_message"}}, COMPLETED),
                     saved_stdout({"type": "item.completed", "item": {"id": "item_1", "type": "unknown"}}, COMPLETED),
                     saved_stdout(message(42), COMPLETED), saved_stdout(message(RECEIPT, phase=[]), COMPLETED),
                     saved_stdout({"type": "turn.completed", "usage": "unknown"}),
                     saved_stdout({"type": "turn.failed", "error": "unknown"}),
                     saved_stdout({"type": "turn.failed", "error": {"message": "test", "unexpected": "field"}})):
            with self.subTest(data=data):
                with self.assertRaises(ValueError):
                    self.inspect(prefix + data)

    def test_invalid_usage_shape_does_not_confirm_receipt(self):
        for usage in ({}, {**COMPLETED["usage"], "unknown": 0},
                      *({**COMPLETED["usage"], "input_tokens": value} for value in (False, 0.0, -1, 2**63, "0"))):
            with self.subTest(usage=usage):
                with self.assertRaisesRegex(ValueError, "턴 완료"):
                    self.inspect(saved_stdout(OPEN, START, message(RECEIPT), {**COMPLETED, "usage": usage}))


class ResumeEvidenceCLITests(unittest.TestCase):
    def setUp(self):
        directory = TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.db_path = self.root / "team.sqlite"
        self.events_path = self.root / "events.jsonl"
        self.supervisor, self.worker = str(uuid4()), str(uuid4())
        with closing(Team(self.db_path)) as team:
            team.join("supervisor", self.supervisor, self.root)
            team.join("S1", self.worker, self.root)
            team.join("S2", str(uuid4()), self.root)
            ledger = CloudTaskLedger(team, self.supervisor)
            ledger.reserve(ATTEMPT, 42, "S1", BASE, branch="fix/be/42-example", environment="test-env")
            with patch("codex_cloud_task_state.time.time", return_value=1.0):
                self.recorded = ledger.observe(ATTEMPT, "UNKNOWN", thread_id=THREAD)

    def cli(self, data, *, thread=None, attempt=ATTEMPT, db_path=None):
        self.events_path.write_bytes(data)
        return self.run_cli("inspect-resume", attempt, "--events-file", str(self.events_path),
                            thread=thread, db_path=db_path)

    def run_cli(self, *args, thread=None, db_path=None):
        return subprocess.run(
            [sys.executable, "-B", "-X", "utf8", str(SCRIPT), *args],
            env={**os.environ, "CODEX_TEAM_DB": str(db_path or self.db_path),
                 "CODEX_THREAD_ID": self.supervisor if thread is None else thread},
            encoding="utf-8", capture_output=True, timeout=15, check=False,
        )

    def accept(self, data=VALID_RECEIPT, *, attempt=ATTEMPT, **kwargs):
        if data is not None:
            self.events_path.write_bytes(data)
        return self.run_cli("observe", attempt, "ACCEPTED", "--events-file", str(self.events_path), **kwargs)

    def record(self):
        with closing(Team(self.db_path, readonly=True)) as team:
            return dict(team.db.execute("SELECT * FROM cloud_task_attempts WHERE attempt=?", (ATTEMPT,)).fetchone())

    def test_report_is_fixed_and_ledger_and_conflicts_survive_reopen(self):
        before = self.db_path.read_bytes()
        for data, code, outcome, receipt in (
            (saved_stdout(OPEN, START, message(f"{RECEIPT}\nprivate response body"), COMPLETED), 0, "completed", True),
            (saved_stdout(OPEN, START, COMPLETED), 0, "completed", False),
            (saved_stdout(OPEN, START, message(RECEIPT), FAILED), 0, "failed", False),
            (saved_stdout(OPEN, START, message(RECEIPT)), 1, None, False),
            (saved_stdout({**OPEN, "thread_id": OTHER_THREAD}, START, COMPLETED), 1, None, False),
            (saved_stdout(OPEN, START, message(WRONG_RECEIPT), COMPLETED), 1, None, False),
        ):
            with self.subTest(code=code, outcome=outcome, receipt=receipt):
                result = self.cli(data)
                self.assertEqual(code, result.returncode, result.stderr)
                if code == 0:
                    self.assertEqual("", result.stderr)
                    self.assertEqual({"session_reopened": True, "turn_accepted": True,
                                      "turn_outcome": outcome, "worker_receipt": receipt}, json.loads(result.stdout))
                else:
                    self.assertEqual("", result.stdout)
                    self.assertIn("오류", result.stderr)
                for withheld in (THREAD, OTHER_THREAD, ATTEMPT, "private", "input_tokens"):
                    self.assertNotIn(withheld, result.stdout + result.stderr)
                self.assertEqual(before, self.db_path.read_bytes())

        with closing(Team(self.db_path)) as reopened:
            ledger = CloudTaskLedger(reopened, self.supervisor)
            self.assertEqual([self.recorded], ledger.list())
            for issue, slot in ((42, "S2"), (43, "S1")):
                with self.assertRaisesRegex(ValueError, "활성 Cloud 시도"):
                    ledger.reserve("cf-conflict", issue, slot, BASE)
                with self.assertRaisesRegex(ValueError, "활성 Cloud 배정"):
                    reopened.send("supervisor", self.supervisor, slot, "중복", f"#{issue}/retry")
            with self.assertRaisesRegex(ValueError, "미생성"):
                ledger.release_unsubmitted(ATTEMPT, "turn failed")

    def test_authorization_precedes_evidence_and_tracks_current_supervisor(self):
        valid = saved_stdout(OPEN, START, message(RECEIPT), COMPLETED)
        before = self.db_path.read_bytes()
        denied = self.cli(b"malformed", thread=self.worker)
        self.assertEqual((1, ""), (denied.returncode, denied.stdout))
        self.assertIn("소유자", denied.stderr)
        self.assertEqual(2, self.cli(valid, thread="").returncode)
        self.assertEqual(before, self.db_path.read_bytes())
        successor = str(uuid4())
        with closing(Team(self.db_path)) as reopened:
            reopened.join("supervisor", successor, self.root, takeover=True)
        self.assertEqual(1, self.cli(valid).returncode)
        replacement = self.cli(valid, thread=successor)
        self.assertEqual(0, replacement.returncode, replacement.stderr)
        self.assertTrue(json.loads(replacement.stdout)["worker_receipt"])

    def test_requires_active_interactive_record_with_a_stored_uuid(self):
        valid = saved_stdout(OPEN, START, message(RECEIPT), COMPLETED)
        with closing(Team(self.db_path)) as team:
            ledger = CloudTaskLedger(team, self.supervisor)
            ledger.reserve("interactive-no-id", 43, "S2", BASE, branch="fix/be/43-example", environment="test-env")
            ledger.reserve("legacy-task", 44, "S3", BASE)
            ledger.observe("legacy-task", "ACCEPTED", "legacy-44")
            ledger.observe(ATTEMPT, "SUCCEEDED")
        before = self.db_path.read_bytes()
        for attempt in (ATTEMPT, "interactive-no-id", "legacy-task", "unknown"):
            with self.subTest(attempt=attempt):
                for run in (self.cli, self.accept):
                    result = run(valid, attempt=attempt)
                    self.assertEqual((1, ""), (result.returncode, result.stdout))
                    self.assertIn("활성 대화형", result.stderr)
        self.assertEqual(before, self.db_path.read_bytes())

    def test_missing_ledger_or_db_is_never_created(self):
        other_db = self.root / "empty-team.sqlite"
        missing_db = self.root / "missing-team.sqlite"
        with closing(Team(other_db)) as team:
            team.join("supervisor", self.supervisor, self.root)
        before = other_db.read_bytes()
        for path in (other_db, missing_db):
            with self.subTest(path=path):
                for run in (self.cli, self.accept):
                    result = run(VALID_RECEIPT, db_path=path)
                    self.assertEqual((1, ""), (result.returncode, result.stdout))
        self.assertEqual(before, other_db.read_bytes())
        self.assertFalse(missing_db.exists())

    def test_receipt_records_only_acceptance_and_survives_reopen_and_takeover(self):
        result = self.accept()
        self.assertEqual((0, ""), (result.returncode, result.stderr))
        self.assertEqual({"state": "ACCEPTED", "recorded": True}, json.loads(result.stdout))
        accepted = self.record()
        self.assertGreater(accepted["observed_at"], self.recorded["observed_at"])
        self.assertEqual({**self.recorded, "state": "ACCEPTED", "last_confirmed_state": "ACCEPTED",
                          "observed_at": accepted["observed_at"]}, accepted)

        successor = str(uuid4())
        with closing(Team(self.db_path)) as reopened:
            reopened.join("supervisor", successor, self.root, takeover=True)
            ledger = CloudTaskLedger(reopened, successor)
            for issue, slot in ((42, "S2"), (43, "S1")):
                with self.assertRaisesRegex(ValueError, "활성 Cloud 시도"):
                    ledger.reserve("cf-conflict", issue, slot, BASE)
                with self.assertRaisesRegex(ValueError, "활성 Cloud 배정"):
                    reopened.send("supervisor", successor, slot, "중복", f"#{issue}/retry")
            with self.assertRaisesRegex(ValueError, "미생성"):
                ledger.release_unsubmitted(ATTEMPT, "synthetic no creation")

        denied = self.accept(thread=self.supervisor)
        self.assertEqual((1, ""), (denied.returncode, denied.stdout))
        before = self.db_path.read_bytes()
        for _ in range(2):
            replay = self.accept(thread=successor)
            self.assertEqual((0, ""), (replay.returncode, replay.stderr))
            self.assertEqual({"state": "ACCEPTED", "recorded": False}, json.loads(replay.stdout))
        self.assertEqual(accepted, self.record())
        self.assertEqual(before, self.db_path.read_bytes())

    def test_manual_observation_returns_full_row_and_existing_acceptance_is_preserved(self):
        manual = self.run_cli("observe", ATTEMPT, "ACCEPTED", "--thread-id", THREAD)
        self.assertEqual((0, ""), (manual.returncode, manual.stderr))
        self.assertEqual(json.dumps(self.record(), ensure_ascii=False, indent=2) + "\n", manual.stdout)
        manual_row = self.record()
        self.assertEqual(("ACCEPTED", "ACCEPTED"), (manual_row["state"], manual_row["last_confirmed_state"]))
        replay = self.accept()
        self.assertEqual(0, replay.returncode, replay.stderr)
        self.assertEqual({"state": "ACCEPTED", "recorded": False}, json.loads(replay.stdout))
        self.assertEqual(manual_row, self.record())

    def test_replay_preserves_unknown_recorded_after_acceptance(self):
        first = self.accept()
        self.assertEqual(0, first.returncode, first.stderr)
        self.assertEqual({"state": "ACCEPTED", "recorded": True}, json.loads(first.stdout))
        result = self.run_cli("observe", ATTEMPT, "UNKNOWN")
        self.assertEqual(0, result.returncode, result.stderr)
        unknown = self.record()
        self.assertEqual(("UNKNOWN", "ACCEPTED"), (unknown["state"], unknown["last_confirmed_state"]))
        before = self.db_path.read_bytes()
        receipt = self.accept(None)
        self.assertEqual(0, receipt.returncode, receipt.stderr)
        self.assertEqual({"state": "UNKNOWN", "recorded": False}, json.loads(receipt.stdout))
        self.assertEqual(unknown, self.record())
        self.assertEqual(before, self.db_path.read_bytes())

    def test_unsuccessful_evidence_never_updates_ledger_or_discloses_content(self):
        before = self.db_path.read_bytes()
        for data in (None, b"malformed\n", VALID_RECEIPT[:-1], saved_stdout(OPEN, START, COMPLETED),
                     saved_stdout(OPEN, START, message(RECEIPT), FAILED),
                     saved_stdout(OPEN, START, message(RECEIPT, phase="partial_answer"), COMPLETED),
                     saved_stdout({**OPEN, "thread_id": OTHER_THREAD}, START, message(RECEIPT), COMPLETED),
                     saved_stdout(OPEN, START, message(WRONG_RECEIPT), COMPLETED)):
            with self.subTest(data=data):
                result = self.accept(data)
                self.assertEqual((1, ""), (result.returncode, result.stdout))
                self.assertIn("오류", result.stderr)
                for withheld in (THREAD, OTHER_THREAD, ATTEMPT, str(self.events_path), "private", "input_tokens"):
                    self.assertNotIn(withheld, result.stderr)
                self.assertEqual(before, self.db_path.read_bytes())

    def test_events_flags_are_rejected_before_opening_database(self):
        missing = self.root / "missing" / "db.sqlite"
        flags = ([(state,) for state in ("UNKNOWN", "RUNNING", "SUCCEEDED", "FAILED", "CANCELLED", "EXPIRED")]
                 + [("ACCEPTED", "--task-id", "task-42"), ("ACCEPTED", "--thread-id", THREAD)])
        for args in flags:
            with self.subTest(args=args):
                result = self.run_cli("observe", ATTEMPT, *args, "--events-file", str(self.events_path), db_path=missing)
                self.assertEqual((2, ""), (result.returncode, result.stdout))
                self.assertIn("--events-file", result.stderr)
        self.assertFalse(missing.parent.exists())

    def test_running_or_previously_running_receipts_are_rejected(self):
        for state in ("RUNNING", "UNKNOWN"):
            with self.subTest(state=state):
                observed = self.run_cli("observe", ATTEMPT, state)
                self.assertEqual(0, observed.returncode, observed.stderr)
                before = self.db_path.read_bytes()
                result = self.accept()
                self.assertEqual((1, ""), (result.returncode, result.stdout))
                self.assertEqual("RUNNING", self.record()["last_confirmed_state"])
                self.assertEqual(before, self.db_path.read_bytes())

    def test_existing_database_open_leaves_older_schema_untouched(self):
        old_db = self.root / "old-team.sqlite"
        with closing(Team(old_db)) as team:
            team.join("supervisor", self.supervisor, self.root)
            team.db.executescript("""DROP TABLE messages;
                DROP TABLE auto_rebase_attempts;
                CREATE TABLE cloud_task_attempts (
                    attempt TEXT PRIMARY KEY, issue INTEGER NOT NULL, slot TEXT NOT NULL,
                    base_sha TEXT NOT NULL, task_id TEXT UNIQUE, state TEXT NOT NULL,
                    reserved_at REAL NOT NULL, observed_at REAL, last_confirmed_state TEXT);""")
        before = old_db.read_bytes()
        result = self.accept(db_path=old_db)
        self.assertEqual((1, ""), (result.returncode, result.stdout))
        self.assertIn("장부가 없습니다", result.stderr)
        self.assertEqual(before, old_db.read_bytes())

        with closing(Team(self.db_path, existing=True)) as team:
            team.db.executescript("DROP TABLE messages; DROP TABLE auto_rebase_attempts; DROP INDEX cloud_task_thread;")
            schema = "SELECT type, name, sql FROM sqlite_master ORDER BY name"
            before = [tuple(row) for row in team.db.execute(schema)]
        result = self.accept()
        self.assertEqual(0, result.returncode, result.stderr)
        with closing(Team(self.db_path, readonly=True)) as team:
            self.assertEqual(before, [tuple(row) for row in team.db.execute(schema)])

    def accept_during(self, concurrent_change):
        self.events_path.write_bytes(VALID_RECEIPT)

        def parse_then_change(*args):
            result = inspect_resume_events(*args)
            concurrent_change()
            return result

        with closing(Team(self.db_path, existing=True)) as team, \
                patch.object(Path, "open", autospec=True, side_effect=Path.open) as open_file, \
                patch("codex_cloud_task_state.inspect_resume_events", side_effect=parse_then_change) as parser:
            try:
                return _observe_worker_receipt(team, self.supervisor, ATTEMPT, self.events_path)
            finally:
                parser.assert_called_once()
                open_file.assert_called_once_with(self.events_path, "rb")

    def assert_stale_observation_is_preserved(self, state, error):
        def observe_concurrently():
            with closing(Team(self.db_path)) as other:
                ledger = CloudTaskLedger(other, self.supervisor)
                with patch("codex_cloud_task_state.time.time", return_value=self.recorded["observed_at"] + 1):
                    expected.update(ledger.observe(ATTEMPT, state))

        expected = {}
        with self.assertRaisesRegex(ValueError, error):
            self.accept_during(observe_concurrently)
        self.assertEqual(expected, self.record())

    def test_newer_unknown_observation_wins_over_stale_receipt(self):
        self.assert_stale_observation_is_preserved("UNKNOWN", "장부가 변경")

    def test_concurrent_running_observation_wins_over_stale_receipt(self):
        self.assert_stale_observation_is_preserved("RUNNING", "장부가 변경")

    def test_concurrent_terminal_observation_wins_over_stale_receipt(self):
        self.assert_stale_observation_is_preserved("SUCCEEDED", "활성 대화형")

    def test_concurrent_identical_receipts_record_once(self):
        def accept_concurrently():
            result = self.accept(None)
            self.assertEqual(0, result.returncode, result.stderr)
            self.assertEqual({"state": "ACCEPTED", "recorded": True}, json.loads(result.stdout))
            accepted.update(self.record())

        accepted = {}
        self.assertEqual({"state": "ACCEPTED", "recorded": False}, self.accept_during(accept_concurrently))
        self.assertEqual(accepted, self.record())

    def test_supervisor_takeover_and_return_invalidates_snapshot(self):
        def retake():
            with closing(Team(self.db_path)) as other:
                other.join("supervisor", str(uuid4()), self.root, takeover=True)
                other.join("supervisor", self.supervisor, self.root, takeover=True)

        with self.assertRaisesRegex(ValueError, "감독 등록이 변경"):
            self.accept_during(retake)
        self.assertEqual(self.recorded, self.record())

    def test_concurrent_change_to_accepted_assignment_identity_is_rejected(self):
        def accept_other_context():
            with closing(Team(self.db_path, existing=True)) as other, other.transaction():
                other.db.execute("""UPDATE cloud_task_attempts SET base_sha=?, state='ACCEPTED',
                    last_confirmed_state='ACCEPTED', observed_at=? WHERE attempt=?""",
                    ("b" * 40, self.recorded["observed_at"] + 1, ATTEMPT))
            expected.update(self.record())

        expected = {}
        with self.assertRaisesRegex(ValueError, "장부가 변경"):
            self.accept_during(accept_other_context)
        self.assertEqual(expected, self.record())
