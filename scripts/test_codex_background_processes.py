"""비대화형 Cloud 감독 명령에서 콘솔 창 생성 플래그를 검증한다."""

import json
import os
import subprocess
import unittest
from unittest.mock import patch

import codex_cloud_cli as cli
import codex_cloud_reconcile as reconcile
import codex_cloud_reports as reports
import codex_cloud_result as result
import codex_cloud_session as session
import codex_pr_rebase as rebase
import codex_pr_watch as watch
import codex_team as team


NO_WINDOW = 0x08000000


class BackgroundProcessTest(unittest.TestCase):
    def test_captured_commands_use_windows_no_window_flag(self):
        gh_result = {"number": 1979}
        diff = b"diff --git a/file b/file\n"
        calls = (
            ("cli-help", cli.inspect, ("codex.exe", ("exec", "--help")), b"usage\n",
             ("usage\n", None)),
            ("session-git", session.git, ("rev-parse", "HEAD"), "sha\n", "sha"),
            ("cloud-report", lambda: list(reports.fetch_comments(1979, "2026-12-30T00:00:00Z")),
             (), '[[{"id": 1979}]]', [{"id": 1979}]),
            ("pr-watch", watch.gh_json, ("view", "1979"), json.dumps(gh_result), gh_result),
            ("pr-api", rebase.gh_api, ("repos/example/test",), json.dumps(gh_result), gh_result),
            ("pr-merge", rebase.merge_pr, (1979, "a" * 40), "", 0),
            ("patch-git", lambda: result.git(team.ROOT, "diff").stdout, (), diff, diff),
        )
        with patch.object(subprocess, "CREATE_NO_WINDOW", NO_WINDOW, create=True):
            for name, call, args, stdout, expected in calls:
                with self.subTest(call=name), patch.object(subprocess, "run") as launch:
                    launch.return_value = subprocess.CompletedProcess([], 0, stdout, "")
                    self.assertEqual(expected, call(*args))
                    self.assertEqual(NO_WINDOW, launch.call_args.kwargs.get("creationflags"))

    def test_merge_evidence_query_uses_windows_no_window_flag(self):
        branch = "fix/infra/1979-cloud-supervisor-no-window"
        sha = "a" * 40
        pr = {
            "number": 1979, "state": "MERGED", "baseRefName": "develop",
            "headRefName": branch, "headRefOid": "b" * 40,
            "mergeCommit": {"oid": sha}, "isCrossRepository": False,
        }
        with (
            patch.object(subprocess, "CREATE_NO_WINDOW", NO_WINDOW, create=True),
            patch.object(subprocess, "check_output", return_value=json.dumps(pr)) as launch,
            patch.object(reconcile, "git", side_effect=["", ""]),
        ):
            self.assertEqual((branch, sha), reconcile.verified_merge(1979))
        self.assertEqual(NO_WINDOW, launch.call_args.kwargs.get("creationflags"))

    def test_team_worktree_lookup_uses_windows_no_window_flag(self):
        with (
            patch.dict(os.environ, {}, clear=True),
            patch.object(subprocess, "CREATE_NO_WINDOW", NO_WINDOW, create=True),
            patch.object(subprocess, "check_output", return_value=f"{team.ROOT / '.git'}\n") as launch,
        ):
            self.assertEqual(team.ROOT.parent / f".{team.ROOT.name}-codex-team" / "team.sqlite", team.state_path())
        self.assertEqual(NO_WINDOW, launch.call_args.kwargs.get("creationflags"))

    def test_interactive_session_still_inherits_terminal(self):
        command = ["codex.exe", "resume", "--cloud", "session-id"]
        with (
            patch.object(subprocess, "CREATE_NO_WINDOW", NO_WINDOW, create=True),
            patch.object(subprocess, "run", return_value=subprocess.CompletedProcess(command, 0)) as launch,
        ):
            self.assertEqual(0, session.run_session(command))
        launch.assert_called_once_with(command)


if __name__ == "__main__":
    unittest.main()
