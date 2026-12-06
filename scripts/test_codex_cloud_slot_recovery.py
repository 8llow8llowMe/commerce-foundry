"""Exercise supervisor recovery after Cloud reports without ready PR evidence."""
from contextlib import closing, redirect_stdout
from dataclasses import dataclass
from datetime import datetime, timedelta
from io import StringIO
import json
from pathlib import Path
from subprocess import CompletedProcess
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
from uuid import uuid4

from codex_cloud_reports import REPO
from codex_cloud_task_state import CloudTaskLedger
import codex_pr_watch as watch
from codex_team import Team


SINCE = "2026-12-04T02:00:00Z"
FIRST_TICK = datetime.fromisoformat("2026-12-04T03:00:00+00:00")
BASE = "a" * 40


@dataclass(frozen=True)
class Assignment:
    key: str
    issue: int
    slot: str
    branch: str

    def reserve(self, ledger):
        return ledger.reserve(self.key, self.issue, self.slot, BASE,
                              branch=self.branch, environment="fixture")

    def report(self, number, status):
        return {
            "id": number, "issue_url": f"https://api.github.com/repos/{REPO}/issues/{self.issue}",
            "user": {"login": "fixture"}, "created_at": SINCE,
            "body": f"<!-- commerce-foundry-cloud v1 {self.key} {status} -->\n합성 상태 보고",
        }

    def pr(self, number):
        return {
            "number": number, "headRefName": self.branch, "headRefOid": f"{number:040x}",
            "state": "OPEN", "isDraft": False, "isCrossRepository": False, "createdAt": SINCE,
            "headRepositoryOwner": {"login": REPO.split("/")[0]},
            "url": f"https://github.com/{REPO}/pull/{number}",
        }

    @property
    def work_key(self):
        return f"#{self.issue} / {self.slot} / {self.key}"


HANDOFF = Assignment("fixture-handoff", 12301, "S1", "test/infra/12301-initial")
BLOCKED = Assignment("fixture-blocked", 12302, "S2", "test/infra/12302-initial")
NO_REPLY = Assignment("fixture-no-reply", 12303, "S3", "test/infra/12303-initial")
STALE = Assignment("fixture-stale", HANDOFF.issue, HANDOFF.slot, "test/infra/12301-old")
NEXT = Assignment("fixture-next", HANDOFF.issue, HANDOFF.slot, "test/infra/12301-followup")


def watch_config(*assignments):
    return {
        "since": SINCE,
        "cloud": {item.key: {"issue": item.issue, "role": item.slot, "authors": ["fixture"]}
                  for item in assignments},
        "branches": {item.branch: {"issue": item.issue, "role": item.slot, "cloud_key": item.key}
                     for item in (*assignments, STALE)},
    }


class CloudSlotRecoveryTest(unittest.TestCase):
    def tick(self, team, config, comments, prs, at):
        by_number = {str(pr["number"]): (pr["headRefOid"], check) for pr, check in prs}

        def github(command, **_):
            if command[:3] == ["gh", "pr", "list"]:
                result = [pr for pr, _ in prs]
            elif command[:3] == ["gh", "pr", "view"]:
                head, conclusion = by_number[command[3]]
                check = {"status": "COMPLETED", "conclusion": conclusion} if conclusion else {
                    "status": "IN_PROGRESS",
                }
                result = {"headRefOid": head, "mergeable": "MERGEABLE", "mergeStateStatus": "CLEAN",
                          "statusCheckRollup": [{"name": "test", **check}]}
            else:
                self.assertEqual(["gh", "api", "--method", "GET", "--paginate", "--slurp"], command[:6])
                match = [issue for issue in comments if command[6] == f"repos/{REPO}/issues/{issue}/comments"]
                issue, = match
                result = [comments[issue]]
            return CompletedProcess(command, 0, stdout=json.dumps(result), stderr="")

        with (patch.object(watch.subprocess, "run", side_effect=github),
              patch.object(watch, "datetime", wraps=datetime) as clock,
              patch.object(watch, "run_auto_rebase", side_effect=AssertionError("읽기 전용 합성 감시")) as merge,
              redirect_stdout(StringIO())):
            clock.now.return_value = at
            result = watch.watch_tick(team, config, {}, {}, summary=True)
            merge.assert_not_called()
        self.assertEqual(0, team.db.execute("SELECT COUNT(*) FROM auto_rebase_attempts").fetchone()[0])
        return result

    def latest_summary(self, team, supervisor):
        rows = team.inbox("supervisor", supervisor)
        return [row["body"] for row in rows if row["event_key"].startswith("cloud-summary:")][-1]

    def test_supervisor_recovery_preserves_occupancy_and_matches_followup_by_branch_and_key(self):
        supervisor, successor, local, handoff_thread, blocked_thread = (str(uuid4()) for _ in range(5))
        config = watch_config(HANDOFF, BLOCKED, NO_REPLY)
        # The newest-looking PR shares the issue and slot, but its assignment key is retired.
        prs = [(HANDOFF.pr(41), None), (STALE.pr(49), "CANCELLED")]
        comments = {
            HANDOFF.issue: [HANDOFF.report(21, "handoff")],
            BLOCKED.issue: [BLOCKED.report(22, "blocked")],
            NO_REPLY.issue: [],
        }
        with TemporaryDirectory() as directory:
            db = Path(directory) / "team.sqlite"
            with closing(Team(db)) as team:
                team.join("supervisor", supervisor, directory)
                team.join(BLOCKED.slot, local, directory)
                ledger = CloudTaskLedger(team, supervisor)
                HANDOFF.reserve(ledger)
                ledger.observe(HANDOFF.key, "RUNNING", thread_id=handoff_thread)
                BLOCKED.reserve(ledger)
                ledger.observe(BLOCKED.key, "RUNNING", thread_id=blocked_thread)
                NO_REPLY.reserve(ledger)
                states = ledger.list()

                self.assertEqual((2, 2, 2), self.tick(team, config, comments, prs, FIRST_TICK))
                observed = team.inbox("supervisor", supervisor)
                ids = [row["id"] for row in observed]
                self.assertEqual(states, ledger.list())
                summary = self.latest_summary(team, supervisor)
                self.assertRegex(summary, r"S1 · #12301 · fixture-handoff \| 인계 보고.*\| PR #41 열림 · CI 결과 대기")
                self.assertRegex(summary, r"S2 · #12302 · fixture-blocked \| 차단 보고.*\| 등록된 PR 확인 불가")
                self.assertIn("S3 · #12303 · fixture-no-reply | 등록된 보고 확인 불가 | 등록된 PR 확인 불가", summary)
                self.assertNotIn("PR #49", summary)
                self.assertNotIn("조회 실패", summary)

            with closing(Team(db)) as team:
                team.join("supervisor", successor, directory, takeover=True)
                ledger = CloudTaskLedger(team, successor)
                self.assertEqual((2, 0, 0), self.tick(team, config, comments, prs, FIRST_TICK))
                self.assertEqual(ids, [row["id"] for row in team.inbox("supervisor", successor)])
                self.assertEqual(states, ledger.list())
                blocker, = team.inbox("supervisor", successor, actions_only=True)
                self.assertEqual(("github-comment:22", BLOCKED.work_key),
                                 (blocker["event_key"], blocker["work_key"]))
                team.ack("supervisor", successor, blocker["id"], "received")
                self.assertEqual(states, ledger.list())
                with self.assertRaisesRegex(ValueError, "활성 Cloud 시도"):
                    NEXT.reserve(ledger)
                with self.assertRaisesRegex(ValueError, "활성 Cloud 배정"):
                    team.send("supervisor", successor, BLOCKED.slot, "아직 전환할 수 없음", f"{BLOCKED.issue}/local")
                with self.assertRaisesRegex(ValueError, "미생성이 확인"):
                    ledger.release_unsubmitted(BLOCKED.key, "합성 차단 보고")
                with self.assertRaisesRegex(ValueError, "이미 기록한 시도"):
                    NO_REPLY.reserve(ledger)

                # The supervisor has separately confirmed that the old PR is closed and the run ended.
                prior, _ = prs[0]
                prs[0] = (dict(prior, state="CLOSED"), None)
                ledger.observe(HANDOFF.key, "SUCCEEDED", thread_id=handoff_thread)
                with self.assertRaisesRegex(ValueError, "이미 기록한 시도"):
                    HANDOFF.reserve(ledger)
                self.assertEqual("UNKNOWN", NEXT.reserve(ledger)["state"])
                with self.assertRaisesRegex(ValueError, "이미 기록한 시도"):
                    NEXT.reserve(ledger)
                ledger.observe(BLOCKED.key, "FAILED", thread_id=blocked_thread)
                args = ("supervisor", successor, BLOCKED.slot, "승인된 합성 Local 후속", f"{BLOCKED.issue}/local")
                followup, created = team.enqueue(*args, event_key="fixture-local-followup")
                self.assertTrue(created)
                self.assertEqual((followup, False), team.enqueue(*args, event_key="fixture-local-followup"))
                with self.assertRaisesRegex(ValueError, "미완료 Local 배정"):
                    ledger.reserve("fixture-retry-blocked", BLOCKED.issue, "S4", BASE)

                config = watch_config(HANDOFF, BLOCKED, NO_REPLY, NEXT)
                comments[HANDOFF.issue].append(NEXT.report(23, "started"))
                prs.append((NEXT.pr(42), "CANCELLED"))
                next_tick = FIRST_TICK + timedelta(minutes=5)
                self.assertEqual((3, 2, 1), self.tick(team, config, comments, prs, next_tick))
                self.assertEqual((3, 0, 0), self.tick(team, config, comments, prs, next_tick))
                summary = self.latest_summary(team, successor)
                self.assertRegex(summary, r"S1 · #12301 · fixture-next \| 착수 보고.*\| PR #42 열림 · CI 취소·만료 있음")
                self.assertRegex(summary, r"S1 · #12301 · fixture-handoff \| 인계 보고.*\| PR #41 닫힘 · CI 조회 대상 아님")
                recorded_blocker, interrupted = team.inbox("supervisor", successor, actions_only=True)
                self.assertEqual(blocker["id"], recorded_blocker["id"])
                self.assertEqual(watch.event_key(f"interrupted:42:{42:040x}:test (CANCELLED)"),
                                 interrupted["event_key"])
                self.assertEqual(f"#{NEXT.issue} / PR #42", interrupted["work_key"])
                self.assertEqual([followup], [row["id"] for row in team.inbox(BLOCKED.slot, local)])
                for issue, slot in ((NO_REPLY.issue, "S4"), (12304, NO_REPLY.slot)):
                    with self.assertRaisesRegex(ValueError, "활성 Cloud 시도"):
                        ledger.reserve("fixture-retry-no-reply", issue, slot, BASE)
                self.assertEqual("UNKNOWN", ledger.list(NO_REPLY.key)[0]["state"])

            with closing(Team(db)) as team:
                later_tick = next_tick + timedelta(minutes=5)
                self.assertEqual((3, 0, 0), self.tick(team, config, comments, prs, later_tick))
                rows = team.inbox("supervisor", successor)
                self.assertEqual(3, sum(row["event_key"].startswith("cloud-summary:") for row in rows))
                self.assertEqual(
                    [recorded_blocker["id"], interrupted["id"]],
                    [row["id"] for row in team.inbox("supervisor", successor, actions_only=True)],
                )
