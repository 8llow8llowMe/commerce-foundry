"""Exercise the Cloud CLI's recovery contract with synthetic supervisor evidence."""

from contextlib import closing, redirect_stdout
from io import StringIO
import json
import os
from pathlib import Path
from subprocess import CompletedProcess
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import Mock, patch
from uuid import uuid4

from codex_cloud_reports import REPO, record_cloud_reports
import codex_cloud_session as session
import codex_cloud_task_state as cli
from codex_team import Team


ISSUE = 1020
ATTEMPT = "fixture-1020-capacity"
BASE = "a" * 40
BRANCH = "test/infra/1020-capacity-fixture"
SINCE = "2026-12-04T02:00:00Z"
SESSION_ID = "01900000-0000-8000-8000-000000000001"
HELP = "  --cloud\n  --no-daemon\n  --env <ID>\n"
CONFIG = {"since": SINCE, "cloud": {ATTEMPT: {"issue": ISSUE, "role": "S1", "authors": ["fixture"]}}}
USAGE = "합성 관측: Cloud 화면이 사용량 한도 도달을 표시했습니다. 기존 세션 종료는 미확인입니다."
CONNECTION = "합성 관측: Cloud에 연결할 수 없습니다."
PERMISSION = "합성 관측: 배정 환경 접근 권한이 거부됐습니다."


class CloudCapacityResumeTest(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.directory = Path(temp.name)
        self.database = self.directory / "team.sqlite"
        self.message = self.directory / "assignment.txt"
        self.message.write_text("합성 배정", encoding="utf-8")
        self.supervisor = str(uuid4())
        self.child = Mock()
        with closing(Team(self.database)) as team:
            team.join("supervisor", self.supervisor, self.directory)

    def invoke(self, *args):
        # Run the real argument handling, state_path, argv builders, and ledger.
        # The fixture subprocess never opens a terminal, invokes Git, or contacts Cloud.
        with (
            patch.dict(os.environ, CODEX_THREAD_ID=self.supervisor, CODEX_TEAM_DB=str(self.database)),
            patch.object(cli.sys, "argv", ["fixture-state", *args]),
            patch.object(session, "require_terminal"),
            patch.object(session, "check_branch"),
            patch.object(session, "codex", return_value="fixture-codex"),
            patch.object(session, "inspect", return_value=(HELP, None)),
            patch.object(session.subprocess, "run", self.child),
            redirect_stdout(StringIO()) as stdout,
        ):
            self.assertEqual(self.database, cli.state_path())
            result = cli.main()
        value = stdout.getvalue()
        return result, json.loads(value) if value else None

    def launch(self, attempt=ATTEMPT, slot="S1"):
        return self.invoke("launch", attempt, "--issue", str(ISSUE), "--slot", slot,
                           "--base", BASE, "--branch", BRANCH, "--env", "fixture-env",
                           "--message-file", str(self.message))

    def record(self, report_id, status, evidence):
        comment = {
            "id": report_id, "issue_url": f"https://api.github.com/repos/{REPO}/issues/{ISSUE}",
            "user": {"login": "fixture"}, "created_at": SINCE,
            "body": f"<!-- commerce-foundry-cloud v1 {ATTEMPT} {status} -->\n{evidence}",
        }
        with closing(Team(self.database)) as team:
            self.assertEqual(1, record_cloud_reports(team, CONFIG, lambda *_: [comment]))
            self.assertEqual(0, record_cloud_reports(team, CONFIG, lambda *_: [comment]))
            row, = [row for row in team.inbox("supervisor", self.supervisor)
                    if row["event_key"] == f"github-comment:{report_id}"]
            self.assertEqual(f"#{ISSUE} / S1 / {ATTEMPT}", row["work_key"])
            self.assertIn(evidence, row["body"])
            self.assertEqual(status == "blocked", bool(row["action_required"]))

    def current(self):
        _, rows = self.invoke("list", "--attempt", ATTEMPT)
        row, = rows
        self.assertEqual((ATTEMPT, ISSUE, BRANCH), (row["attempt"], row["issue"], row["branch"]))
        return row

    def test_failed_launch_keeps_unknown_after_blocked_report(self):
        # These are human-readable observations, not claimed CLI error strings or codes.
        evidence = (USAGE, CONNECTION, PERMISSION)
        with TemporaryDirectory() as root:
            for number, note in enumerate(evidence, start=1):
                with self.subTest(cause=note):
                    self.database = Path(root) / f"ledger-{number}.sqlite"
                    with closing(Team(self.database)) as team:
                        team.join("supervisor", self.supervisor, self.directory)
                    self.child.reset_mock()
                    self.child.return_value = CompletedProcess([], 1)
                    self.assertEqual((1, None), self.launch())
                    unknown = self.current()
                    self.assertEqual("UNKNOWN", unknown["state"])
                    self.assertIsNone(unknown["thread_id"])
                    self.assertIsNone(unknown["last_confirmed_state"])

                    self.record(number, "blocked", note)
                    self.assertEqual(unknown, self.current())
                    with self.assertRaisesRegex(ValueError, "먼저 확인한 Cloud 세션 ID"):
                        self.invoke("resume", ATTEMPT)
                    with self.assertRaisesRegex(ValueError, "이미 기록한 시도"):
                        self.launch()
                    with self.assertRaisesRegex(ValueError, "같은 이슈 또는 슬롯"):
                        self.launch("fixture-other-attempt", "S2")
                    self.child.assert_called_once()
                    self.assertEqual([unknown], self.invoke("list")[1])

    def test_capacity_block_recovers_only_the_same_confirmed_session(self):
        with closing(Team(self.database)) as team:
            ledger = cli.CloudTaskLedger(team, self.supervisor)
            ledger.reserve("fixture-neighbor", 1021, "S2", BASE,
                           branch="test/infra/1021-neighbor", environment="fixture-env")
            neighbor = ledger.observe("fixture-neighbor", "RUNNING",
                                      thread_id="01900000-0000-8000-8000-000000000002")
        self.child.return_value = CompletedProcess([], 0)
        self.assertEqual((0, None), self.launch())
        self.invoke("observe", ATTEMPT, "RUNNING", "--thread-id", SESSION_ID)
        running = self.current()
        self.record(11, "blocked", USAGE)
        self.assertEqual(running, self.current())
        self.invoke("observe", ATTEMPT, "UNKNOWN")
        unknown = self.current()
        self.assertEqual(("UNKNOWN", "RUNNING", SESSION_ID),
                         (unknown["state"], unknown["last_confirmed_state"], unknown["thread_id"]))

        successor = str(uuid4())
        with closing(Team(self.database)) as team:
            team.join("supervisor", successor, self.directory, takeover=True)
        self.child.reset_mock()
        with self.assertRaisesRegex(ValueError, "소유자"):
            self.invoke("resume", ATTEMPT)
        self.child.assert_not_called()
        self.supervisor = successor

        self.child.side_effect = [CompletedProcess([], 1), CompletedProcess([], 0)]
        command = ["fixture-codex", "resume", "--no-daemon", "--cloud", SESSION_ID]
        self.assertEqual((1, None), self.invoke("resume", ATTEMPT))
        self.assertEqual(unknown, self.current())
        with self.assertRaisesRegex(ValueError, "이미 기록한 시도"):
            self.launch()
        with self.assertRaisesRegex(ValueError, "같은 이슈 또는 슬롯"):
            self.launch("fixture-other-attempt", "S3")
        with self.assertRaisesRegex(ValueError, "미생성이 확인"):
            self.invoke("release-unsubmitted", ATTEMPT, "--evidence", "합성 사용량 제한 보고")

        self.assertEqual((0, None), self.invoke("resume", ATTEMPT))
        self.assertEqual([command, command], [entry.args[0] for entry in self.child.call_args_list])
        self.assertEqual(unknown, self.current())
        self.record(12, "handoff", "합성 관측: 동일 세션을 다시 열고 결과를 확인했습니다.")
        self.assertEqual(unknown, self.current())
        self.invoke("observe", ATTEMPT, "SUCCEEDED", "--thread-id", SESSION_ID)
        recovered = self.current()
        self.assertEqual(("SUCCEEDED", SESSION_ID), (recovered["state"], recovered["thread_id"]))
        self.assertCountEqual([neighbor, recovered], self.invoke("list")[1])
        with closing(Team(self.database)) as team:
            blocker, = team.inbox("supervisor", successor, actions_only=True)
            self.assertEqual("github-comment:11", blocker["event_key"])
