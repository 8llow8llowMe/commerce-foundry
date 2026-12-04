"""Regression coverage for the GitHub alternative to direct Cloud steering."""
from contextlib import closing, redirect_stderr
from io import StringIO
import os
from pathlib import Path
from subprocess import TimeoutExpired
import tempfile
import unittest
from unittest.mock import patch
from uuid import uuid4

from codex_cloud_reports import REPO, record_cloud_reports
import codex_team as cli


class CloudHandoffRecoveryTest(unittest.TestCase):
    def test_unsupported_steer_and_github_handoff_after_timeout(self):
        supervisor, successor, worker = (str(uuid4()) for _ in range(3))
        since = "2026-12-04T00:00:00Z"
        issue = 1015
        assignment = "cf-1015-one"
        config = {"since": since, "cloud": {assignment: {"issue": issue, "role": "S1", "authors": ["fixture"]}}}
        report = {"id": 21, "issue_url": f"https://api.github.com/repos/{REPO}/issues/{issue}",
                  "user": {"login": "fixture"}, "created_at": since,
                  "body": f"<!-- commerce-foundry-cloud v1 {assignment} blocked -->\n합성 검증 보고"}
        with tempfile.TemporaryDirectory() as temp:
            db = Path(temp) / "team.sqlite"
            with closing(cli.Team(db)) as team:
                team.join("supervisor", supervisor, temp)
                team.join("S1", worker, temp)

            args = ["team", "send", "S1", "--backend", "cloud", "--from-role", "supervisor", "--live",
                    "--event-key", "cf-1015-steer", "--message", "fixture"]
            with (patch.dict(os.environ, CODEX_THREAD_ID=supervisor),
                  patch.object(cli.sys, "argv", args), patch.object(cli, "state_path", return_value=db) as path,
                  redirect_stderr(StringIO()) as error):
                with self.assertRaises(SystemExit) as result:
                    cli.main()
                self.assertEqual(2, result.exception.code)
                self.assertIn("Cloud steer 미지원", error.getvalue())
                path.assert_not_called()

            def unavailable(*_):
                raise TimeoutExpired("fixture", 25)

            with closing(cli.Team(db)) as team:
                self.assertEqual([], team.inbox("S1", worker))
                self.assertEqual(1, record_cloud_reports(team, config, lambda *_: [report]))
                event = team.inbox("supervisor", supervisor, actions_only=True)[0]
                self.assertEqual("held", event["transport"])
                with self.assertRaisesRegex(RuntimeError, "#1015"):
                    record_cloud_reports(team, config, unavailable)

            with closing(cli.Team(db)) as restarted:
                restarted.join("supervisor", successor, temp, takeover=True)
                outsider = {**report, "id": 22, "user": {"login": "different-fixture"}}
                self.assertEqual(0, record_cloud_reports(restarted, config, lambda *_: [report, outsider]))
                rows = restarted.inbox("supervisor", successor, actions_only=True)
                self.assertEqual([event["id"]], [row["id"] for row in rows])
                self.assertEqual("github-comment:21", rows[0]["event_key"])
                self.assertEqual([], restarted.inbox("S1", worker))
