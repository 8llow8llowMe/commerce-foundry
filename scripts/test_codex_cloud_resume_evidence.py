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
from uuid import uuid4

from codex_cloud_session import inspect_resume_events
from codex_cloud_task_state import CloudTaskLedger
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
            self.recorded = ledger.observe(ATTEMPT, "UNKNOWN", thread_id=THREAD)

    def cli(self, data, *, thread=None, attempt=ATTEMPT, db_path=None):
        self.events_path.write_bytes(data)
        return subprocess.run(
            [sys.executable, "-B", "-X", "utf8", str(SCRIPT), "inspect-resume", attempt,
             "--events-file", str(self.events_path)],
            env={**os.environ, "CODEX_TEAM_DB": str(db_path or self.db_path),
                 "CODEX_THREAD_ID": self.supervisor if thread is None else thread},
            encoding="utf-8", capture_output=True, timeout=15, check=False,
        )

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
                result = self.cli(valid, attempt=attempt)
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
                result = self.cli(saved_stdout(OPEN, START, COMPLETED), db_path=path)
                self.assertEqual((1, ""), (result.returncode, result.stdout))
        self.assertEqual(before, other_db.read_bytes())
        self.assertFalse(missing_db.exists())
