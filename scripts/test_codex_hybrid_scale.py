"""Exercise multiple Cloud slots with an isolated ledger and fixed GitHub responses."""
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
from dataclasses import dataclass, field
from datetime import datetime, timedelta
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
from uuid import uuid4

from codex_cloud_reports import REPO, record_cloud_reports
from codex_cloud_task_state import CloudTaskLedger
import codex_pr_watch as watch
from codex_team import Team


SINCE = "2026-12-04T02:00:00+00:00"
FIRST_TICK = datetime.fromisoformat("2026-12-04T03:00:00+00:00")
BASE = "a" * 40


@dataclass(frozen=True)
class Slot:
    number: int
    thread: str = field(default_factory=lambda: str(uuid4()))

    @property
    def role(self):
        return f"S{self.number}"

    @property
    def issue(self):
        return 200 + self.number

    @property
    def attempt(self):
        return f"cf-{self.issue}-fixture"

    @property
    def branch(self):
        return f"test/infra/{self.issue}-fixture"

    @property
    def pr(self):
        return 1200 + self.number

    @property
    def head(self):
        return f"{self.pr:040x}"

    @property
    def event_key(self):
        return f"github-comment:{self.pr}"


class MultiSlotRehearsalTest(unittest.TestCase):
    def tick(self, team, slots, *, at, unavailable=None):
        assignments = {slot.attempt: {"issue": slot.issue, "role": slot.role, "authors": ["fixture"]}
                       for slot in slots}
        config = {
            "since": SINCE,
            "cloud": assignments,
            "branches": {slot.branch: {"cloud_key": slot.attempt, "issue": slot.issue, "role": slot.role}
                         for slot in slots},
        }
        prs = [{
            "number": slot.pr, "headRefName": slot.branch, "headRefOid": slot.head,
            "state": "OPEN", "isDraft": False, "isCrossRepository": False, "createdAt": SINCE,
            "headRepositoryOwner": {"login": REPO.split("/")[0]}, "url": f"https://github.com/{REPO}/pull/{slot.pr}",
        } for slot in slots]
        by_pr = {str(slot.pr): slot for slot in slots}
        by_issue = {slot.issue: slot for slot in slots}

        def fetch_pr(command, *args):
            if command == "list":
                return prs
            self.assertEqual("view", command)
            slot = by_pr[args[0]]
            if slot == unavailable:
                raise RuntimeError("Fixture PR detail unavailable")
            return {"headRefOid": slot.head, "mergeable": "MERGEABLE", "mergeStateStatus": "CLEAN",
                    "statusCheckRollup": [{"name": "test", "status": "COMPLETED", "conclusion": "SUCCESS"}]}

        def fetch_comments(issue, since):
            self.assertEqual(SINCE, since)
            slot = by_issue[issue]
            if slot == unavailable:
                raise RuntimeError("Fixture issue comments unavailable")
            return [{"id": slot.pr, "issue_url": f"https://api.github.com/repos/{REPO}/issues/{issue}",
                     "user": {"login": "fixture"}, "created_at": SINCE,
                     "body": f"<!-- commerce-foundry-cloud v1 {slot.attempt} handoff -->\nFixture result"}]

        record_prs = watch.record_prs
        with (
            patch.object(watch, "datetime", wraps=datetime) as clock,
            patch.object(watch, "record_prs", side_effect=lambda t, c, l, **kw: record_prs(t, c, l, fetch_pr, **kw)),
            patch.object(watch, "record_cloud_reports", side_effect=lambda t, c: record_cloud_reports(t, c, fetch_comments)),
            patch.object(watch, "run_auto_rebase", side_effect=AssertionError("Rehearsal must not request a merge")),
        ):
            clock.now.return_value = at
            return watch.watch_tick(team, config, {}, {}, summary=True)

    def test_partial_lookup_failure_preserves_other_slots_and_allows_followup_after_takeover(self):
        for width in (2, 4, 6):
            with self.subTest(cloud_slots=width), TemporaryDirectory() as directory:
                self.rehearse(Path(directory), width)

    def rehearse(self, directory, width):
        database = directory / "team.sqlite"
        supervisor, successor, local, reviewer = (str(uuid4()) for _ in range(4))
        local_role = f"S{width + 1}"
        slots = [Slot(number) for number in range(1, width + 1)]
        unavailable = slots[width // 2]

        with closing(Team(database)) as initial:
            initial.join("supervisor", supervisor, directory)
            initial.join(local_role, local, directory)
            initial.join(unavailable.role, reviewer, directory)
            CloudTaskLedger(initial, supervisor)
            local_mid = initial.send("supervisor", supervisor, local_role, "Independent Local fixture", "990/local")
            initial.ack(local_role, local, local_mid, "received")

            def reserve(slot):
                with closing(Team(database)) as connection:
                    ledger = CloudTaskLedger(connection, supervisor)
                    ledger.reserve(slot.attempt, slot.issue, slot.role, BASE, branch=slot.branch, environment="fixture")
                    return ledger.observe(slot.attempt, "RUNNING", thread_id=slot.thread)["thread_id"]

            with ThreadPoolExecutor(max_workers=width) as pool:
                self.assertEqual([slot.thread for slot in slots], list(pool.map(reserve, slots)))

            CloudTaskLedger(initial, supervisor).observe(unavailable.attempt, "UNKNOWN")
            with self.assertRaisesRegex(RuntimeError, "PR 상세 조회 실패.*Cloud 댓글 조회 실패"):
                self.tick(initial, slots, at=FIRST_TICK, unavailable=unavailable)
            self.assert_summary(initial, supervisor, slots, unavailable=unavailable)

        with closing(Team(database)) as resumed:
            resumed.join("supervisor", successor, directory, takeover=True)
            with self.assertRaisesRegex(ValueError, "소유자"):
                resumed.inbox("supervisor", supervisor)
            ledger = CloudTaskLedger(resumed, successor)
            self.assertEqual({
                slot.thread: "UNKNOWN" if slot == unavailable else "RUNNING" for slot in slots
            }, {row["thread_id"]: row["state"] for row in ledger.list()})
            with self.assertRaisesRegex(ValueError, "활성 Cloud 배정"):
                resumed.send("supervisor", successor, unavailable.role, "Early Local fixture", "991/review")

            next_tick = FIRST_TICK + timedelta(minutes=5)
            self.assertEqual((width, 1, 1), self.tick(resumed, slots, at=next_tick))
            self.assertEqual((width, 0, 0), self.tick(resumed, slots, at=next_tick))
            self.assert_summary(resumed, successor, slots)
            recovered, = ledger.list(unavailable.attempt)
            self.assertEqual("UNKNOWN", recovered["state"])
            with self.assertRaisesRegex(ValueError, "활성 Cloud 배정"):
                resumed.send("supervisor", successor, unavailable.role, "CI recovered", f"{unavailable.issue}/review")

            ledger.observe(unavailable.attempt, "SUCCEEDED", thread_id=unavailable.thread)
            review_mid = resumed.send("supervisor", successor, unavailable.role, "Recovered result", f"{unavailable.issue}/review")
            resumed.ack(unavailable.role, reviewer, review_mid, "received")
            self.assertEqual("received", resumed.inbox(unavailable.role, reviewer)[0]["state"])
            self.assertEqual(local_mid, resumed.inbox(local_role, local)[0]["id"])
            self.assertEqual("received", resumed.inbox(local_role, local)[0]["state"])
            self.assertEqual(width - 1, sum(row["state"] == "RUNNING" for row in ledger.list()))
            self.assertEqual(0, resumed.db.execute("SELECT COUNT(*) FROM auto_rebase_attempts").fetchone()[0])

    def assert_summary(self, team, supervisor, slots, *, unavailable=None):
        rows = team.inbox("supervisor", supervisor)
        summaries = [row["body"] for row in rows if row["event_key"].startswith("cloud-summary:")]
        self.assertEqual(1 if unavailable else 2, len(summaries))
        marker = "일부 또는 전체 PR 조회 실패"
        summary, = [body for body in summaries if (marker in body) == bool(unavailable)]
        self.assertEqual(bool(unavailable), "일부 또는 전체 Cloud 댓글 조회 실패" in summary)
        for slot in slots:
            line, = [line for line in summary.splitlines() if line.startswith(f"{slot.role} · #{slot.issue} · {slot.attempt} |")]
            evidence = [row for row in rows if row["event_key"] == slot.event_key]
            if slot == unavailable:
                self.assertIn(f"PR #{slot.pr} 열림 · CI 확인 불가", line)
                self.assertIn("등록된 보고 확인 불가", line)
                self.assertEqual([], evidence)
            else:
                self.assertIn(f"PR #{slot.pr} 열림 · CI 체크 완료", line)
                self.assertIn("인계 보고 · 최초 확인", line)
                report, = evidence
                self.assertEqual(f"#{slot.issue} / {slot.role} / {slot.attempt}", report["work_key"])
