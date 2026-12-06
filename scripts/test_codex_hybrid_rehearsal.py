"""One slot rehearsal using isolated Git and SQLite plus fixture GitHub responses."""
from contextlib import closing, redirect_stderr, redirect_stdout
from datetime import datetime
import hashlib
from io import StringIO
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
import uuid

from codex_cloud_reports import REPO, record_cloud_reports
from codex_cloud_result import preflight
import codex_cloud_result_import as importer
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
            branch, assignment = "feature/infra/1020-fixture", "cf-1020-fixture"
            self.git(source, "switch", "--quiet", "--create", branch)
            (source / "result.txt").write_bytes(b"fixture result\n")
            self.git(source, "-c", "user.name=Fixture", "-c", "user.email=fixture@example.com",
                     "commit", "-qam", "fixture result")
            head = self.git(source, "rev-parse", branch)
            verification = ["git", "diff", "--check", base, head]
            checked = subprocess.run(verification, cwd=source, check=True, capture_output=True)
            diff = subprocess.check_output(["git", "-C", str(source), "diff", "--no-ext-diff", "--no-textconv",
                                            "--no-color", "--binary", "--full-index", base, head, "--", "result.txt"])

            session = str(uuid.uuid4())
            evidence = {"repo": REPO, "branch": branch, "base_sha": base, "session_id": session,
                        "patch_sha256": hashlib.sha256(diff).hexdigest()}
            evidence_file, patch_file = root / "evidence.json", root / "result.patch"
            note = (f"배정 {assignment}\n기준 SHA {base}\n게시 HEAD {head}\n"
                    f"diff SHA-256 {evidence['patch_sha256']}\n"
                    f"검증 {' '.join(verification)} (exit {checked.returncode})")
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
                       "body": f"<!-- commerce-foundry-cloud v1 {assignment} handoff -->\n{note}"}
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
                        importer.recorded_result(resumed, new_supervisor, assignment)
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
                    report, = [row for row in rows if row["event_key"] == "github-comment:20"]
                    self.assertEqual(f"#1020 / S1 / {assignment}", report["work_key"])
                    self.assertTrue(report["body"].endswith(note))
                    self.assertEqual("received", resumed.inbox("S2", local)[0]["state"])
                    self.assertEqual(0, resumed.db.execute("SELECT COUNT(*) FROM auto_rebase_attempts").fetchone()[0])
                    ledger.observe(assignment, "SUCCEEDED", thread_id=session)
                    other_attempt = "cf-1020-other"
                    ledger.reserve(other_attempt, 1020, "S1", base, branch="feature/infra/1020-other",
                                   environment="fixture")
                    ledger.observe(other_attempt, "SUCCEEDED", thread_id=str(uuid.uuid4()))
                auto.assert_not_called()

            self.assertEqual("READY", preflight(source, worker, base, session, diff, ["result.txt"])["state"])
            self.assertEqual(base, self.git(worker, "rev-parse", "HEAD"))
            self.assertEqual(original, (worker / "result.txt").read_bytes())
            self.assertEqual("", self.git(worker, "status", "--porcelain"))

            before = database.read_bytes()
            with closing(Team(database, readonly=True)) as reader:
                with self.assertRaisesRegex(ValueError, "소유자가 아닙니다"):
                    importer.recorded_result(reader, supervisor, assignment)

            def import_result(attempt_key):
                args = ["codex_cloud_result_import.py", "--attempt", attempt_key, "--worktree", str(worker),
                        "--evidence", str(evidence_file), "--patch", str(patch_file), "--owned-path", "result.txt"]
                output, errors = StringIO(), StringIO()
                with (patch.object(importer, "ROOT", source), patch.object(sys, "argv", args),
                      patch.dict(os.environ, CODEX_TEAM_DB=str(database), CODEX_THREAD_ID=new_supervisor),
                      redirect_stdout(output), redirect_stderr(errors)):
                    status = importer.main()
                return status, output.getvalue(), errors.getvalue()

            different_bytes = diff + b"\n"
            self.assertEqual("READY", preflight(source, worker, base, session, different_bytes, ["result.txt"])["state"])
            for label, attempt_key, receipt, patch_bytes in (
                ("다른 성공 배정", other_attempt, evidence, diff),
                ("다른 기준 SHA", assignment, {**evidence, "base_sha": head}, diff),
                ("다른 diff 바이트", assignment, evidence, different_bytes),
            ):
                with self.subTest(label=label):
                    evidence_file.write_text(json.dumps(receipt), encoding="utf-8")
                    patch_file.write_bytes(patch_bytes)
                    status, output, errors = import_result(attempt_key)
                    self.assertEqual((1, ""), (status, output))
                    self.assertIn("배정 및 patch와 대조하세요", errors)
                    self.assertEqual(base, self.git(worker, "rev-parse", "HEAD"))
                    self.assertEqual("", self.git(worker, "status", "--porcelain"))
                    self.assertEqual(original, (worker / "result.txt").read_bytes())

            evidence_file.write_text(json.dumps(evidence), encoding="utf-8")
            patch_file.write_bytes(diff)
            status, output, errors = import_result(assignment)
            self.assertEqual((0, ""), (status, errors))
            applied = {**evidence, "attempt": assignment, "state": "APPLIED", "paths": ["result.txt"]}
            self.assertEqual(applied, json.loads(output))
            status, output, errors = import_result(assignment)
            self.assertEqual((0, ""), (status, errors))
            self.assertEqual({**applied, "state": "ALREADY_PRESENT"}, json.loads(output))
            self.assertEqual(before, database.read_bytes())
            self.assertEqual(self.git(source, "rev-parse", "HEAD^{tree}"), self.git(worker, "write-tree"))
            self.assertEqual(base, self.git(worker, "rev-parse", "HEAD"))
            self.assertEqual(head, self.git(source, "rev-parse", "HEAD"))
            self.assertEqual("M  result.txt", self.git(worker, "status", "--porcelain"))
            self.assertEqual("", self.git(source, "status", "--porcelain"))

            with closing(Team(database)) as final:
                reviewer = str(uuid.uuid4())
                final.join("S1", reviewer, source)
                review = final.send("supervisor", new_supervisor, "S1", report["body"], "1020/review",
                                    work_key=report["work_key"])
                final.ack("S1", reviewer, review, "received")
                received, = final.inbox("S1", reviewer)
                self.assertEqual(("received", "1020/review", report["work_key"], report["body"]),
                                 (received["state"], received["task_key"], received["work_key"], received["body"]))
                self.assertEqual(mid, final.inbox("S2", local)[0]["id"])
