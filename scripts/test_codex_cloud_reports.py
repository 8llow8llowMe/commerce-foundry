import contextlib
from pathlib import Path
import tempfile
import unittest

from codex_cloud_reports import REPO, fetch_comments, record_cloud_reports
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
