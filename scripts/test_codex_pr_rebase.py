from contextlib import closing
from copy import deepcopy
from pathlib import Path
import json
import subprocess
import tempfile
import unittest
from unittest.mock import Mock, patch
from uuid import uuid4

from codex_cloud_reports import record_cloud_reports
from codex_cloud_task_state import CloudTaskLedger, PROJECT_DEFAULT
import codex_pr_rebase as rebase
import codex_pr_watch as watch
from codex_team import ROOT, Team

REPO = rebase.REPO
BASE = "a" * 40
HEAD = "b" * 40
MERGED = "c" * 40
BRANCH = "feature/infra/123-example"
WORKFLOW = "codex-team-check"
TEST_URL = f"https://github.com/{REPO}/actions/runs/50/job/2"


class AutoRebaseTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.path = Path(self.temp.name) / "team.sqlite"
        self.team = Team(self.path)
        self.team.join("supervisor", "01900000-0000-8000-8000-000000000001", Path(self.temp.name))
        self.addCleanup(self.team.close)
        self.config = {
            "since": "2026-12-04T00:00:00Z",
            "branches": {
                BRANCH: {"role": "S1", "issue": 123, "cloud_key": "cf-123", "auto_rebase": [WORKFLOW]},
                "feature/infra/124-example": {"role": "S2", "issue": 124},
            },
            "cloud": {"cf-123": {"role": "S1", "issue": 123, "authors": ["Cloud-Owner"]}},
        }
        issue_body = (ROOT / ".github/ISSUE_TEMPLATE/feature-issue.md").read_text(encoding="utf-8")
        issue_body = (issue_body.replace("추가하려는 기능에 대해 간결하게 설명해주세요", "도구 출력을 검증한다")
                      .replace("해야할 일", "감시 테스트 실행")
                      .replace("이 이슈가 끝났다고 말할 수 있는 조건 (API 응답, 화면 동작, 테스트 등)", "테스트 통과"))
        self.issue = {"html_url": f"https://github.com/{REPO}/issues/123", "state": "open",
                      "title": "[INFRA] feat: 감시 검증", "body": issue_body}
        pr_body = (ROOT / ".github/PULL_REQUEST_TEMPLATE.md").read_text(encoding="utf-8")
        pr_body = (pr_body.replace("[작업 내용을 2~4문장으로 요약]", "감시 결과를 저장한다.")
                   .replace("[주요 변경 1]", "결과 저장")
                   .replace("[실제로 실행한 명령과 결과. 미실행·실패는 숨기지 않고 적습니다]", "unittest 통과")
                   .replace("Issue Number: #", "Issue Number: #123"))
        self.pr = {"number": 20, "state": "OPEN", "headRefOid": HEAD, "headRefName": BRANCH,
                   "url": f"https://github.com/{REPO}/pull/20", "baseRefName": "develop",
                   "headRepositoryOwner": {"login": REPO.split("/")[0]}, "createdAt": "2026-12-04T03:00:00Z",
                   "author": {"login": "cloud-owner"}, "isDraft": False, "isCrossRepository": False,
                   "mergeable": "MERGEABLE", "mergeStateStatus": "CLEAN", "reviewDecision": "",
                   "reviewRequests": [], "autoMergeRequest": None, "body": pr_body, "title": self.issue["title"],
                   "statusCheckRollup": [{"name": "test", "workflowName": WORKFLOW, "status": "COMPLETED",
                                          "conclusion": "SUCCESS", "detailsUrl": TEST_URL}]}
        self.listed = deepcopy(self.pr)
        self.run = {"id": 50, "run_attempt": 1, "event": "pull_request", "head_branch": BRANCH,
                    "head_sha": HEAD, "head_repository": {"full_name": REPO},
                    "path": f".github/workflows/{WORKFLOW}.yml", "pull_requests": [],
                    "status": "completed", "conclusion": "success"}
        self.job = {"name": "test", "head_sha": HEAD, "html_url": TEST_URL,
                    "status": "completed", "conclusion": "success",
                    "steps": [{"name": rebase.WORKFLOWS[WORKFLOW][0],
                               "status": "completed", "conclusion": "success"}]}
        self.compare = {"status": "ahead", "behind_by": 0, "merge_base_commit": {"sha": BASE},
                        "files": [{"filename": "scripts/feature.py"}]}
        self.merge_queue = None
        self.timeline = []
        self.api = Mock(side_effect=self.github_api)
        self.fetch = Mock(side_effect=self.github_pr)
        self.merge = Mock(return_value=0)

    def github_api(self, path, *args):
        if path == "graphql":
            self.assertIn('mergeQueue(branch: "develop")', args[1])
            return {"data": {"repository": {"mergeQueue": self.merge_queue, "pullRequest": {
                "baseRefName": "develop", "headRefOid": HEAD, "timelineItems": {"nodes": self.timeline}}}}}
        self.assertTrue(path.startswith(f"repos/{REPO}/"))
        if path.endswith("/issues/123"):
            return self.issue
        if path.endswith(f"/actions/workflows/{WORKFLOW}.yml/runs?event=pull_request&head_sha={HEAD}&per_page=100"):
            return {"workflow_runs": [self.run], "total_count": 1}
        if path.endswith("/actions/runs/50/attempts/1/jobs?per_page=100"):
            return {"jobs": [self.job], "total_count": 1}
        if path.endswith("/git/ref/heads/develop"):
            return {"object": {"sha": BASE}}
        if path.endswith(f"/compare/{BASE}...{HEAD}?per_page=1"):
            return self.compare
        self.fail(f"Unexpected GitHub API path {path}")

    def github_pr(self, command, *args):
        self.assertEqual(command, "view")
        self.assertEqual(args[0], "20")
        return deepcopy(self.pr)

    def tick(self, team=None, prs=None):
        return rebase.run_auto_rebase(team or self.team, self.config, rebase.opt_in(self.config),
                                      [self.listed] if prs is None else prs,
                                      self.fetch, self.api, self.merge)

    def test_default_cli_only_observes_and_imports_reports(self):
        config_path = Path(self.temp.name) / "config.json"
        config_path.write_text(json.dumps(self.config), encoding="utf-8")
        with (patch("sys.argv", ["watch", "--config", str(config_path)]),
              patch.object(watch, "state_path", return_value=self.path),
              patch.object(watch, "fetch_prs", return_value=[]),
              patch.object(watch, "record_cloud_reports", return_value=0) as reports,
              patch.object(watch, "run_auto_rebase") as auto):
            watch.main()
        reports.assert_called_once()
        auto.assert_not_called()

    def test_opt_in_requires_matching_cloud_assignment(self):
        self.assertEqual(set(rebase.opt_in(self.config)), {BRANCH})
        self.config["cloud"]["cf-123"]["issue"] = 124
        with self.assertRaises(ValueError):
            rebase.opt_in(self.config)

    def test_allowed_pr_requests_head_matched_merge_and_records_observed_result(self):
        def merged(number, head):
            self.assertTrue(self.team.auto_rebase_reserved(number))
            self.pr.update(state="MERGED", mergeCommit={"oid": MERGED})
            return 0

        self.merge.side_effect = merged
        self.assertTrue(self.tick())
        self.merge.assert_called_once_with(20, HEAD)
        row = self.team.db.execute("SELECT body,action_required FROM messages").fetchone()
        self.assertIn(MERGED, row["body"])
        self.assertEqual(row["action_required"], 0)

    def test_delayed_cloud_receipts_do_not_reconcile_or_repeat_a_rebase_request(self):
        supervisor = str(uuid4())
        self.team.join("supervisor", supervisor, self.temp.name, takeover=True)
        unconfirmed = CloudTaskLedger(self.team, supervisor).reserve(
            "cf-123", 123, "S1", BASE, branch=BRANCH, environment=PROJECT_DEFAULT)
        self.assertEqual("UNKNOWN", unconfirmed["state"])
        report = {"issue_url": f"https://api.github.com/repos/{REPO}/issues/123",
                  "user": {"login": "Cloud-Owner"}, "created_at": "2026-12-04T03:05:00Z"}
        receipt_note = f"PR #20 · HEAD {HEAD} 수신"
        # PR thread markers copied into a registered issue are outside the issue-report format.
        comments = [{**report, "id": 501, "body": f"<!-- cf-supervisor-20-{HEAD}-rebase -->\n기준 갱신 요청"}]
        pr_receipt = {**report, "id": 502,
                      "body": f"<!-- commerce-foundry-cloud-rebase v1 20 {HEAD} received -->\n{receipt_note}"}
        issue_receipt = {**report, "id": 503,
                         "body": f"<!-- commerce-foundry-cloud v1 cf-123 received -->\n{receipt_note}"}

        def issue_comments(issue, since):
            self.assertEqual((123, self.config["since"]), (issue, since))
            return comments

        def submit(number, head):
            self.merge.assert_called_once_with(20, HEAD)
            self.assertEqual((20, HEAD), (number, head))
            with closing(Team(self.path)) as other_observer:
                self.assertTrue(other_observer.auto_rebase_reserved(number))
                self.assertFalse(self.tick(other_observer))
            return 0

        self.merge.side_effect = submit
        self.assertEqual(0, record_cloud_reports(self.team, self.config, issue_comments))
        self.assertTrue(self.tick())
        request, = self.team.inbox("supervisor", supervisor, actions_only=True)
        self.assertEqual(("auto-rebase:20", "pending", "held"),
                         (request["event_key"], request["state"], request["transport"]))
        self.assertIn("명령 응답 후 GitHub 머지 확인 대기", request["body"])
        self.assertIn(f"HEAD {HEAD}", request["body"])

        with (closing(Team(self.path)) as restarted,
              patch("codex_team.time.time", return_value=request["created"] + 600)):
            ledger = CloudTaskLedger(restarted, supervisor)
            self.fetch.reset_mock()
            self.assertFalse(self.tick(restarted))
            self.assertEqual([request], restarted.inbox("supervisor", supervisor, actions_only=True))
            comments.extend([pr_receipt, issue_receipt])
            self.assertEqual(1, record_cloud_reports(restarted, self.config, issue_comments))
            receipt, = [row for row in restarted.inbox("supervisor", supervisor) if row["sender"] == "Cloud 감시"]
            self.assertEqual(("github-comment:503", "#123 / S1 / cf-123", "pending", "held", 0),
                             (receipt["event_key"], receipt["work_key"], receipt["state"], receipt["transport"],
                              receipt["action_required"]))
            self.assertIn(receipt_note, receipt["body"])
            self.assertFalse(self.tick(restarted))
            self.assertEqual([unconfirmed], ledger.list())
            with self.assertRaisesRegex(ValueError, "활성 Cloud 시도"):
                ledger.reserve("cf-123-retry", 123, "S1", BASE, branch=BRANCH, environment=PROJECT_DEFAULT)
            running = ledger.observe("cf-123", "RUNNING", thread_id=str(uuid4()))

            new_head = "d" * 40
            current = dict(self.listed, headRefOid=new_head, statusCheckRollup=[{
                **self.listed["statusCheckRollup"][0], "detailsUrl": f"https://github.com/{REPO}/actions/runs/51/job/2",
            }])

            def fetch_current(command, *_):
                return [current] if command == "list" else current

            self.assertEqual((1, 2), watch.record_prs(restarted, self.config, {}, fetch_current))
            comments.extend([
                {**pr_receipt, "id": 504, "created_at": "2026-12-04T03:15:00Z"},
                {**issue_receipt, "id": 505, "created_at": "2026-12-04T03:15:00Z"},
            ])
            self.assertEqual(1, record_cloud_reports(restarted, self.config, issue_comments))
            self.assertEqual(0, record_cloud_reports(restarted, self.config, issue_comments))
            self.assertFalse(self.tick(restarted, [current]))
            self.fetch.assert_not_called()
            self.assertEqual((1, 0), watch.record_prs(restarted, self.config, {}, fetch_current))
            rows = restarted.inbox("supervisor", supervisor)
            late, = [row for row in rows if row["event_key"] == "github-comment:505"]
            self.assertIn(receipt_note, late["body"])
            self.assertNotIn(new_head, late["body"])
            ready, = [row for row in rows if row["body"].startswith("CI 완료 감지")]
            self.assertIn(f"HEAD {new_head}", ready["body"])
            self.assertEqual([request], restarted.inbox("supervisor", supervisor, actions_only=True))
            self.assertIn(receipt, rows)
            self.assertEqual([running], ledger.list())
            with self.assertRaisesRegex(ValueError, "활성 Cloud 시도"):
                ledger.reserve("cf-123-retry", 123, "S1", BASE, branch=BRANCH, environment=PROJECT_DEFAULT)
        self.merge.assert_called_once_with(20, HEAD)

    def test_merge_cli_has_no_queue_admin_or_headless_merge_override(self):
        with patch.object(rebase.subprocess, "run", return_value=Mock(returncode=0)) as run:
            self.assertEqual(rebase.merge_pr(20, HEAD), 0)
        self.assertEqual(run.call_args.args[0],
                         ["gh", "pr", "merge", "20", "--repo", f"github.com/{REPO}", "--match-head-commit", HEAD, "--rebase"])

    def test_cloud_pr_state_and_review_fail_closed(self):
        for field, value in (
            ("state", "CLOSED"), ("isDraft", True), ("isCrossRepository", True), ("baseRefName", "main"),
            ("author", {"login": "other"}), ("headRefOid", MERGED), ("mergeable", "CONFLICTING"),
            ("mergeStateStatus", "BLOCKED"), ("reviewDecision", "CHANGES_REQUESTED"),
            ("reviewDecision", "REVIEW_REQUIRED"), ("reviewRequests", [{"login": "reviewer"}]),
            ("autoMergeRequest", {"enabledAt": "now"}),
        ):
            with self.subTest(field=field, value=value), patch.dict(self.pr, {field: value}):
                self.assertFalse(self.tick())
        self.merge.assert_not_called()
        self.api.assert_not_called()

    def test_wrong_issue_template_or_pr_link_prevents_request(self):
        for body in ("Issue Number: #123", self.pr["body"].replace("#123", "#124"),
                     self.pr["body"].replace("## 타입", "## 변경 유형")):
            with self.subTest(body=body[:60]), patch.dict(self.pr, body=body):
                self.assertFalse(self.tick())
        with patch.dict(self.issue, body="요약만"), patch.dict(self.pr, title=self.issue["title"]):
            self.assertFalse(self.tick())
        self.merge.assert_not_called()

    def test_test_pr_can_link_to_feature_issue_with_different_summary(self):
        with patch.dict(self.pr, title="[INFRA] test: 자동 감시 경계값 검증"):
            self.assertTrue(self.tick())
        self.merge.assert_called_once_with(20, HEAD)

    def test_malformed_issue_or_pr_title_prevents_request(self):
        for obj in (self.issue, self.pr):
            for title in ("요약만", "[OPS] test: 감시 검증", "[INFRA] feature: 감시 검증",
                          "[INFRA] test:   ", "[INFRA] test: 요약\n추가 문구", None):
                with self.subTest(target="issue" if obj is self.issue else "pr", title=title), \
                        patch.dict(obj, title=title):
                    self.assertFalse(self.tick())
        with patch.dict(self.issue, title="같은 잘못된 제목"), patch.dict(self.pr, title="같은 잘못된 제목"):
            self.assertFalse(self.tick())
        self.merge.assert_not_called()

    def test_test_steps_and_exact_current_run_are_required(self):
        for obj, flattened in (
            (self.run, {"head_sha": BASE}), (self.run, {"conclusion": "cancelled"}),
            (self.run, {"pull_requests": [{"number": 21}]}), (self.job, {"steps": []}),
            (self.job, {"html_url": TEST_URL + "0"}), (self.job, {"conclusion": "skipped"}),
            (self.pr, {"statusCheckRollup": []}),
            (self.pr, {"statusCheckRollup": [{"name": "label", "status": "IN_PROGRESS"}]}),
        ):
            with self.subTest(change=flattened), patch.dict(obj, flattened):
                self.assertFalse(self.tick())
        self.merge.assert_not_called()

    def test_latest_develop_ref_uses_compare_and_rejects_changes(self):
        self.pr["baseRefOid"] = HEAD
        with patch.dict(self.compare, status="diverged", behind_by=1):
            self.assertFalse(self.tick())
        original_api = self.api.side_effect
        reads = iter((BASE, MERGED))

        def advancing(path, *args):
            if path.endswith("/git/ref/heads/develop"):
                return {"object": {"sha": next(reads)}}
            return original_api(path, *args)

        self.api.side_effect = advancing
        self.assertFalse(self.tick())
        self.assertIn(f"repos/{REPO}/compare/{BASE}...{HEAD}?per_page=1",
                      [call.args[0] for call in self.api.call_args_list])
        self.merge.assert_not_called()

    def test_changed_paths_must_preserve_workflow_integrity_and_have_ci_coverage(self):
        for files in (
            [{"filename": ".github/workflows/codex-team-check.yml"}],
            [{"filename": "docs/renamed.md", "previous_filename": ".github/actions/ci/action.yml"}],
            [{"filename": ".github/scripts/backend-test-count.py"}],
            [{"filename": "backend/service/src/Product.java"}],
            [{"filename": "frontend/shop/page.tsx"}],
            [{"filename": f"docs/{index}.md"} for index in range(300)],
            [],
            None,
        ):
            with self.subTest(files=str(files)[:90]), patch.dict(self.compare, files=files):
                self.assertFalse(self.tick())
        self.merge.assert_not_called()

    def test_merge_queue_is_ineligible(self):
        self.merge_queue = {"id": "queue-1"}
        self.assertFalse(self.tick())
        self.merge.assert_not_called()

    def test_retargeted_pr_cannot_reuse_successful_jobs_from_previous_base(self):
        self.timeline = [{"__typename": "BaseRefChangedEvent"}]
        self.assertFalse(self.tick())
        self.merge.assert_not_called()

    def test_timeout_does_not_retry_after_restart_and_later_merge_exact_head_reconciles(self):
        self.merge.side_effect = subprocess.TimeoutExpired("gh", 25)
        self.assertTrue(self.tick())
        row = self.team.db.execute("SELECT body,action_required FROM messages").fetchone()
        self.assertIn("결과 불명", row["body"])
        self.assertIn("시간 초과", row["body"])
        self.assertEqual(row["action_required"], 1)
        with closing(Team(self.path)) as restarted, patch("codex_team.time.time", return_value=9999999900):
            self.assertFalse(self.tick(restarted))
            new_head = dict(self.listed, headRefOid=BASE)
            self.assertFalse(self.tick(restarted, [new_head]))
            self.assertFalse(self.tick(restarted, [dict(new_head, state="MERGED", mergeCommit={"oid": MERGED})]))
            self.assertEqual(restarted.db.execute("SELECT action_required FROM messages").fetchone()[0], 1)
            self.assertFalse(self.tick(restarted, [dict(self.listed, state="MERGED", mergeCommit={"oid": MERGED})]))
            self.assertEqual(restarted.db.execute("SELECT action_required FROM messages").fetchone()[0], 0)
        self.merge.assert_called_once()

    def test_process_loss_during_dispatch_and_shared_interval_reservation(self):
        self.merge.side_effect = KeyboardInterrupt
        with patch("codex_team.time.time", return_value=300):
            with self.assertRaises(KeyboardInterrupt):
                self.tick()
            with closing(Team(self.path)) as restarted:
                self.assertFalse(self.tick(restarted))
                self.assertFalse(restarted.reserve_auto_rebase(21, HEAD, "#124 / PR #21", "other PR"))
                row = restarted.db.execute("SELECT body,action_required FROM messages").fetchone()
                self.assertIn("결과 불명", row["body"])
                self.assertEqual(row["action_required"], 1)
                with patch("codex_team.time.time", return_value=600):
                    self.assertTrue(restarted.reserve_auto_rebase(21, HEAD, "#124 / PR #21", "other PR"))
        self.merge.assert_called_once()
