"""One slot rehearsal using isolated Git and SQLite plus fixture GitHub responses."""
from contextlib import closing
from datetime import datetime
import hashlib
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch
import uuid

from codex_cloud_reports import REPO, record_cloud_reports
from codex_cloud_result import preflight
from codex_cloud_result_import import import_patch, recorded_result
from codex_cloud_task_state import CloudTaskLedger
import codex_pr_watch as watch
from codex_team import Team


class FixedDatetime(datetime):
    observed = "2026-12-04T03:00:00+00:00"

    @classmethod
    def now(cls, tz=None):
        return cls.fromisoformat(cls.observed).astimezone(tz)


class HybridRehearsalTest(unittest.TestCase):
    def git(self, path, *args):
        result = subprocess.run(["git", "-C", str(path), *args], check=True, capture_output=True)
        return result.stdout.decode("utf-8").strip()

    def test_interactive_slot_recovers_ci_and_imports_reviewed_result_after_takeover(self):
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
            self.git(source, "diff", "--check", base, head)
            diff = subprocess.check_output(["git", "-C", str(source), "diff", "--no-ext-diff", "--no-textconv",
                                            "--binary", "--full-index", base, head])

            branch, assignment = "feature/infra/1020-fixture", "cf-1020-fixture"
            session = str(uuid.uuid4())
            evidence = {"repo": REPO, "branch": branch, "base_sha": base, "session_id": session,
                        "patch_sha256": hashlib.sha256(diff).hexdigest()}
            since = "2026-12-04T02:00:00Z"
            config = {"since": since, "branches": {branch: {"issue": 1020, "role": "S1", "cloud_key": assignment}},
                      "cloud": {assignment: {"role": "S1", "issue": 1020, "authors": ["fixture"]}}}
            pr = {"number": 42, "headRefName": branch, "headRefOid": head, "state": "OPEN",
                  "headRepositoryOwner": {"login": REPO.split("/")[0]}, "isCrossRepository": False,
                  "isDraft": False, "createdAt": since, "url": f"https://github.com/{REPO}/pull/42"}
            detail = {"headRefOid": head, "mergeable": "MERGEABLE", "mergeStateStatus": "CLEAN",
                      "statusCheckRollup": [{"name": "test", "conclusion": "FAILURE", "status": "COMPLETED"}]}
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
                    ledger = CloudTaskLedger(initial, supervisor)
                    ledger.reserve(assignment, 1020, "S1", base, branch=branch, environment="fixture")
                    ledger.observe(assignment, "RUNNING", thread_id=session)
                    ledger.observe(assignment, "UNKNOWN")
                    with self.assertRaisesRegex(ValueError, "활성 Cloud 배정"):
                        initial.send("supervisor", supervisor, "S2", "Duplicate fixture", "1020/local")
                    mid = initial.send("supervisor", supervisor, "S2", "Local fixture", "1021/local")
                    initial.ack("S2", local, mid, "received")
                    self.assertEqual((1, 2, 1), watch.watch_tick(initial, config, {}, {}, summary=True))
                    failure = [row for row in initial.inbox("supervisor", supervisor)
                               if row["body"].startswith("CI 실패 감지")]
                    self.assertEqual(1, len(failure))
                    self.assertTrue(failure[0]["action_required"])
                    self.assertIn(f"HEAD {head}", failure[0]["body"])
                with closing(Team(database)) as resumed:
                    resumed.join("supervisor", new_supervisor, source, takeover=True)
                    with self.assertRaises(ValueError):
                        resumed.inbox("supervisor", supervisor)
                    ledger = CloudTaskLedger(resumed, new_supervisor)
                    attempt, = ledger.list(assignment)
                    self.assertEqual(("UNKNOWN", session), (attempt["state"], attempt["thread_id"]))
                    with self.assertRaisesRegex(ValueError, "성공과 세션 ID"):
                        recorded_result(resumed, new_supervisor, assignment)
                    with self.assertRaisesRegex(ValueError, "미완료 Local 배정"):
                        ledger.reserve("cf-1021-duplicate", 1021, "S3", base)
                    detail["statusCheckRollup"][0]["conclusion"] = "SUCCESS"
                    with patch.object(FixedDatetime, "observed", "2026-12-04T03:05:00+00:00"):
                        self.assertEqual((1, 1, 0), watch.watch_tick(resumed, config, {}, {}, summary=True))
                        self.assertEqual((1, 0, 0), watch.watch_tick(resumed, config, {}, {}, summary=True))
                    rows = resumed.inbox("supervisor", new_supervisor)
                    summary = [row for row in rows if row["event_key"].startswith("cloud-summary:")]
                    self.assertEqual(2, len(summary))
                    self.assertTrue(any("PR #42 열림 · CI 실패" in row["body"] for row in summary))
                    recovered, = [row for row in summary if "PR #42 열림 · CI 체크 완료" in row["body"]]
                    self.assertIn("인계 보고", recovered["body"])
                    ready, = [row for row in rows if row["body"].startswith("CI 완료 감지")]
                    self.assertIn(f"HEAD {head}", ready["body"])
                    self.assertEqual("received", resumed.inbox("S2", local)[0]["state"])
                    self.assertEqual(0, resumed.db.execute("SELECT COUNT(*) FROM auto_rebase_attempts").fetchone()[0])
                    ledger.observe(assignment, "SUCCEEDED", thread_id=session)
                auto.assert_not_called()

            self.assertEqual("READY", preflight(source, worker, base, session, diff, ["result.txt"])["state"])
            self.assertEqual(base, self.git(worker, "rev-parse", "HEAD"))
            self.assertEqual(original, (worker / "result.txt").read_bytes())
            self.assertEqual("", self.git(worker, "status", "--porcelain"))

            before = database.read_bytes()
            with closing(Team(database, readonly=True)) as reader:
                with self.assertRaisesRegex(ValueError, "소유자가 아닙니다"):
                    recorded_result(reader, supervisor, assignment)
                record = recorded_result(reader, new_supervisor, assignment)
            self.assertEqual(before, database.read_bytes())
            args = (source, worker, record, evidence, diff, ["result.txt"])
            applied = import_patch(*args)
            self.assertEqual(("APPLIED", ["result.txt"]), (applied["state"], applied["paths"]))
            self.assertEqual("ALREADY_PRESENT", import_patch(*args)["state"])
            self.assertEqual(self.git(source, "rev-parse", "HEAD^{tree}"), self.git(worker, "write-tree"))
            self.assertEqual(base, self.git(worker, "rev-parse", "HEAD"))
            self.assertEqual(head, self.git(source, "rev-parse", "HEAD"))
            self.assertEqual("M  result.txt", self.git(worker, "status", "--porcelain"))
            self.assertEqual("", self.git(source, "status", "--porcelain"))

            with closing(Team(database)) as final:
                reviewer = str(uuid.uuid4())
                final.join("S1", reviewer, source)
                review = final.send("supervisor", new_supervisor, "S1", "Review the imported result", "1020/review")
                final.ack("S1", reviewer, review, "received")
                self.assertEqual("received", final.inbox("S1", reviewer)[0]["state"])
                self.assertEqual(mid, final.inbox("S2", local)[0]["id"])
