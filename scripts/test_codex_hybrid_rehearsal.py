"""One slot rehearsal using isolated Git and SQLite plus fixture GitHub responses."""
from contextlib import closing
from datetime import datetime
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch
import uuid

from codex_cloud_reports import REPO, record_cloud_reports
from codex_cloud_result import preflight
from codex_cloud_task_state import CloudTaskLedger
import codex_pr_watch as watch
from codex_team import Team


class FixedDatetime(datetime):
    @classmethod
    def now(cls, tz=None):
        return cls.fromisoformat("2026-12-04T03:00:00+00:00").astimezone(tz)


class HybridRehearsalTest(unittest.TestCase):
    def git(self, path, *args):
        result = subprocess.run(["git", "-C", str(path), *args], check=True, capture_output=True)
        return result.stdout.decode("utf-8").strip()

    def test_one_cloud_fixture_survives_restart_and_reuses_clean_local_worktree(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            source, worker = root / "source", root / "worker"
            source.mkdir()
            self.git(source, "init", "-q")
            self.git(source, "remote", "add", "origin", f"https://github.com/{REPO}.git")
            (source / "result.txt").write_bytes(b"baseline\n")
            self.git(source, "add", "result.txt")
            self.git(source, "-c", "user.name=Fixture", "-c", "user.email=fixture@example.com",
                     "commit", "-qm", "baseline")
            base = self.git(source, "rev-parse", "HEAD")
            self.git(source, "worktree", "add", "--detach", str(worker), base)
            original = (worker / "result.txt").read_bytes()
            (source / "result.txt").write_bytes(b"fixture result\n")
            self.git(source, "-c", "user.name=Fixture", "-c", "user.email=fixture@example.com",
                     "commit", "-qam", "fixture result")
            head = self.git(source, "rev-parse", "HEAD")
            diff = subprocess.check_output(["git", "-C", str(source), "diff", base, head])

            branch, assignment, task = "feature/infra/1020-fixture", "cf-1020-fixture", "task_fixture"
            since = "2026-12-04T02:00:00Z"
            config = {"since": since, "branches": {branch: {"issue": 1020, "role": "S1", "cloud_key": assignment}},
                      "cloud": {assignment: {"role": "S1", "issue": 1020, "authors": ["fixture"]}}}
            pr = {"number": 42, "headRefName": branch, "headRefOid": head, "state": "OPEN",
                  "headRepositoryOwner": {"login": REPO.split("/")[0]}, "isCrossRepository": False,
                  "isDraft": False, "createdAt": since, "url": f"https://github.com/{REPO}/pull/42"}
            detail = {"headRefOid": head, "mergeable": "MERGEABLE", "mergeStateStatus": "CLEAN",
                      "statusCheckRollup": [{"conclusion": "SUCCESS", "status": "COMPLETED"}]}
            comment = {"id": 20, "issue_url": f"https://api.github.com/repos/{REPO}/issues/1020",
                       "user": {"login": "fixture"}, "created_at": since,
                       "body": f"<!-- commerce-foundry-cloud v1 {assignment} handoff -->\nfixture result"}
            actual_record = watch.record_prs
            database = root / "team.sqlite"
            supervisor, new_supervisor, local = (str(uuid.uuid4()) for _ in range(3))

            def record_fixture(team, config, legacy, **options):
                return actual_record(team, config, legacy, lambda command, *_: [pr] if command == "list" else detail,
                                     **options)

            with (patch.object(watch, "datetime", FixedDatetime),
                  patch.object(watch, "record_prs", side_effect=record_fixture),
                  patch.object(watch, "record_cloud_reports",
                               side_effect=lambda team, cfg: record_cloud_reports(team, cfg, lambda *_: [comment])),
                  patch.object(watch, "run_auto_rebase") as auto):
                with closing(Team(database)) as initial:
                    initial.join("supervisor", supervisor, source)
                    initial.join("S2", local, source)
                    CloudTaskLedger(initial, supervisor).reserve(assignment, 1020, "S1", base,
                                                                 branch=branch, environment="fixture")
                    with self.assertRaisesRegex(ValueError, "활성 Cloud 배정"):
                        initial.send("supervisor", supervisor, "S2", "Duplicate fixture", "1020/local")
                    mid = initial.send("supervisor", supervisor, "S2", "Local fixture", "1021/local")
                    initial.ack("S2", local, mid, "received")
                    self.assertEqual((1, 2, 1), watch.watch_tick(initial, config, {}, {}, summary=True))
                with closing(Team(database)) as resumed:
                    resumed.join("supervisor", new_supervisor, source, takeover=True)
                    with self.assertRaises(ValueError):
                        resumed.inbox("supervisor", supervisor)
                    ledger = CloudTaskLedger(resumed, new_supervisor)
                    self.assertEqual("UNKNOWN", ledger.list(assignment)[0]["state"])
                    with self.assertRaisesRegex(ValueError, "미완료 Local 배정"):
                        ledger.reserve("cf-1021-duplicate", 1021, "S3", base)
                    self.assertEqual((1, 0, 0), watch.watch_tick(resumed, config, {}, {}, summary=True))
                    rows = resumed.inbox("supervisor", new_supervisor)
                    summary = [row for row in rows if row["event_key"].startswith("cloud-summary:")]
                    self.assertEqual(1, len(summary))
                    self.assertIn("인계 보고", summary[0]["body"])
                    self.assertIn("PR #42 열림 · CI 체크 완료", summary[0]["body"])
                    self.assertEqual("received", resumed.inbox("S2", local)[0]["state"])
                    self.assertEqual(0, resumed.db.execute("SELECT COUNT(*) FROM auto_rebase_attempts").fetchone()[0])
                auto.assert_not_called()

            self.assertEqual("READY", preflight(source, worker, base, task, diff, ["result.txt"])["state"])
            self.assertEqual(base, self.git(worker, "rev-parse", "HEAD"))
            self.assertEqual(original, (worker / "result.txt").read_bytes())
            self.assertEqual("", self.git(worker, "status", "--porcelain"))
