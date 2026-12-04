import contextlib
from datetime import datetime, timedelta
from pathlib import Path
import tempfile
import unittest

from codex_cloud_reports import REPO, fetch_comments, record_cloud_reports, record_cloud_summary
import codex_pr_watch as watch
from codex_team import Team
from unittest.mock import patch


SINCE = "2026-12-04T00:00:00Z"
CONFIG = {"since": SINCE, "cloud": {"job-A": {"issue": 19, "role": "S3", "authors": ["reviewer"]}}}


def report(comment_id=1, issue=19, author="Reviewer", key="job-A", kind="blocked", created=SINCE):
    return {
        "id": comment_id, "issue_url": f"https://api.github.com/repos/{REPO}/issues/{issue}",
        "user": {"login": author}, "created_at": created,
        "body": f"<!-- commerce-foundry-cloud v1 {key} {kind} -->\n근거 링크와 작업 상태",
    }


class CloudReportTest(unittest.TestCase):
    def test_import_is_scoped_durable_and_marks_only_blockers(self):
        comments = [
            report(), report(2, kind="started"),
            report(3, issue=20), report(4, author="outsider"), report(5, key="other"),
            report(6, kind="completed"), report(7, created="2026-12-03T23:59:00Z"),
            {**report(8), "body": "인용문\n<!-- commerce-foundry-cloud v1 job-A blocked -->\n내용"},
            {**report(9), "body": "<!-- commerce-foundry-cloud v1 job-A blocked -->\n "},
        ]
        with tempfile.TemporaryDirectory() as directory:
            database = Path(directory) / "team.sqlite"
            with contextlib.closing(Team(database)) as team:
                self.assertEqual(2, record_cloud_reports(team, CONFIG, lambda issue, since: comments))
            with contextlib.closing(Team(database)) as team:
                edited = {**comments[0], "body": comments[0]["body"] + "\n나중에 수정한 내용"}
                self.assertEqual(0, record_cloud_reports(team, CONFIG, lambda issue, since: [edited]))
                rows = team.db.execute(
                    "SELECT sender, recipient, transport, action_required, body FROM messages ORDER BY created"
                ).fetchall()
                self.assertEqual([1, 0], [row["action_required"] for row in rows])
                self.assertTrue(all(row["sender"] == "Cloud 감시" and row["recipient"] == "supervisor"
                                    and row["transport"] == "held" for row in rows))
                self.assertIn("issuecomment-1", rows[0]["body"])
                self.assertNotIn("나중에 수정한", rows[0]["body"])

    def test_one_github_failure_does_not_hide_other_issue_reports(self):
        config = {"since": SINCE, "cloud": {**CONFIG["cloud"],
                  "job-B": {"issue": 20, "role": "S4", "authors": ["reviewer"]}}}

        def fetch(issue, since):
            if issue == 19:
                raise RuntimeError("GitHub 조회 실패")
            return [report(issue=20, key="job-B")]

        with tempfile.TemporaryDirectory() as directory:
            with contextlib.closing(Team(Path(directory) / "team.sqlite")) as team:
                with self.assertRaisesRegex(RuntimeError, "#19"):
                    record_cloud_reports(team, config, fetch)
                row = team.db.execute("SELECT work_key FROM messages").fetchone()
                self.assertEqual("#20 / S4 / job-B", row["work_key"])

    def test_no_cloud_config_does_not_call_github(self):
        self.assertEqual(0, record_cloud_reports(None, {}, lambda *_: self.fail("GitHub를 호출했습니다")))

    def test_invalid_configuration_is_rejected_before_fetch(self):
        invalid = {"since": SINCE, "cloud": {"job-A": {"issue": 19, "role": "S3", "authors": "reviewer"}}}
        with self.assertRaises(ValueError):
            record_cloud_reports(None, invalid, lambda *_: self.fail("GitHub를 호출했습니다"))

    @patch("codex_cloud_reports.subprocess.run")
    def test_fetch_reads_get_pages(self, run):
        run.return_value.returncode = 0
        run.return_value.stdout = '[[{"id": 1}], [{"id": 2}]]'
        self.assertEqual([{"id": 1}, {"id": 2}], list(fetch_comments(19, SINCE)))
        command = run.call_args.args[0]
        self.assertIn("GET", command)
        self.assertIn("--paginate", command)
        self.assertIn(f"since={SINCE}", command)


class CloudSummaryTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.path = Path(temp.name) / "team.sqlite"
        self.team = Team(self.path)
        self.addCleanup(self.team.close)
        self.config = {**CONFIG, "branches": {
            "feature/infra/19-example": {"cloud_key": "job-A", "role": "S3", "issue": 19},
            "feature/infra/20-example": {"cloud_key": "job-A", "role": "S3", "issue": 20},
        }, "cloud": {**CONFIG["cloud"], "job-B": {"issue": 20, "role": "S4", "authors": ["reviewer"]}}}
        self.at = datetime.fromisoformat("2026-12-04T05:05:00Z")
        self.pr = {"number": 42, "state": "OPEN", "headRefName": "feature/infra/19-example",
                   "url": f"https://github.com/{REPO}/pull/42"}

    def rows(self):
        return self.team.db.execute("SELECT * FROM messages WHERE event_key LIKE 'cloud-summary:%'").fetchall()

    def test_summary_uses_only_registered_github_evidence_and_omits_report_text(self):
        record_cloud_reports(self.team, self.config, lambda issue, _: [
            report(12, kind="handoff"), report(11, kind="received"), report(15, author="outsider"),
        ] if issue == 19 else [])
        false_match = dict(self.pr, number=43, headRefName="feature/infra/20-example")
        self.assertTrue(record_cloud_summary(self.team, self.config, [self.pr, false_match],
                                             {42: "CI 체크 완료"}, self.at))
        row = self.rows()[0]
        self.assertIn("인계 보고 · 최초 확인", row["body"])
        self.assertIn("PR #42 열림 · CI 체크 완료", row["body"])
        self.assertIn("S4 · #20 · job-B | 등록된 보고 확인 불가 | 등록된 PR 확인 불가", row["body"])
        self.assertIn("Cloud 세션 내부 진행은 확인할 수 없습니다", row["body"])
        self.assertNotIn("PR #43", row["body"])
        self.assertNotIn("근거 링크와 작업 상태", row["body"])
        self.assertEqual(("supervisor", "held", 0), (row["recipient"], row["transport"], row["action_required"]))

    def test_same_five_minute_bucket_is_idempotent_across_connections(self):
        self.assertTrue(record_cloud_summary(self.team, self.config, [], {}, self.at))
        with contextlib.closing(Team(self.path)) as reopened:
            self.assertFalse(record_cloud_summary(reopened, self.config, [], {}, self.at + timedelta(seconds=290)))
            self.assertTrue(record_cloud_summary(reopened, self.config, [], {}, self.at + timedelta(seconds=300)))
        self.assertEqual(2, len(self.rows()))

    def test_watch_stores_summary_and_preserves_error_even_without_a_registered_thread(self):
        record_cloud_reports(self.team, self.config, lambda issue, _: [report(kind="started")] if issue == 19 else [])
        with (patch.object(watch, "record_prs", side_effect=RuntimeError("PR query failed")),
              patch.object(watch, "record_cloud_reports", side_effect=RuntimeError("comment query failed")),
              patch.object(watch, "run_auto_rebase") as merge):
            with self.assertRaisesRegex(RuntimeError, "PR query failed.*comment query failed"):
                watch.watch_tick(self.team, self.config, {}, {"feature/infra/19-example": object()}, summary=True)
        merge.assert_not_called()
        row = self.rows()[0]
        self.assertIn("이전 수집 기록 기준", row["body"])
        self.assertIn("착수 보고 · 최초 확인", row["body"])
        self.assertIn("등록된 PR 확인 불가", row["body"])

    def test_changed_head_does_not_reuse_ci_result(self):
        pr = dict(self.pr, headRefOid="a" * 40)
        ci = {}
        events = list(watch.events(pr, lambda *_: {"headRefOid": "b" * 40}, ci))
        self.assertEqual(["opened"], [kind for kind, *_ in events])
        record_cloud_summary(self.team, self.config, [pr], ci, self.at)
        self.assertIn("PR #42 열림 · CI 확인 불가", self.rows()[0]["body"])

    def test_detail_read_failure_preserves_next_pr_and_terminal_ci_status(self):
        first = dict(self.pr, headRefOid="a" * 40, isCrossRepository=False, isDraft=False,
                     headRepositoryOwner={"login": REPO.split("/")[0]}, createdAt=SINCE)
        second = dict(first, number=43)
        ci, candidates = {}, []

        def fetch(command, *args):
            if command == "list":
                return [first, second]
            if args[0] == "42":
                raise RuntimeError("GitHub returned a timeout")
            return {"headRefOid": second["headRefOid"], "mergeable": "MERGEABLE", "mergeStateStatus": "CLEAN",
                    "statusCheckRollup": [{"status": "COMPLETED", "conclusion": "CANCELLED"}]}

        with self.assertRaisesRegex(RuntimeError, "PR 상세 조회 실패: #42"):
            watch.record_prs(self.team, self.config, {}, fetch, candidates=candidates, ci=ci)
        self.assertEqual([first, second], candidates)
        record_cloud_summary(self.team, self.config, candidates, ci, self.at, pr_lookup_failed=True)
        self.assertIn("PR #43 열림 · CI 취소·만료 있음", self.rows()[0]["body"])
