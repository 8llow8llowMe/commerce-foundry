from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
import json
import os
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
from threading import Barrier
import unittest
from uuid import uuid4

from codex_cloud_task_state import CloudTaskLedger
from codex_team import STATES, Team


BASE = "a" * 40
SCRIPT = Path(__file__).with_name("codex_cloud_task_state.py")


class CloudTaskLedgerTests(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.directory = Path(temp.name)
        self.db_path = self.directory / "team.sqlite"
        self.team = Team(self.db_path)
        self.addCleanup(self.team.close)
        self.supervisor = str(uuid4())
        self.worker = str(uuid4())
        self.team.join("supervisor", self.supervisor, self.directory)
        self.team.join("S1", self.worker, self.directory)

    def ledger(self):
        return CloudTaskLedger(self.team, self.supervisor)

    def test_interactive_launch_reservation_survives_restart_and_binds_distinct_id(self):
        ledger = self.ledger()
        params = {"branch": "feature/infra/42-cloud", "environment": "env-one"}
        launched = ledger.reserve("cloud-a", 42, "S1", BASE, **params)
        self.assertEqual(("UNKNOWN", None, None), (launched["state"], launched["task_id"], launched["thread_id"]))
        self.assertIsNone(launched["observed_at"])
        thread_id = str(uuid4())
        with closing(Team(self.db_path)) as reopened:
            restored = CloudTaskLedger(reopened, self.supervisor)
            self.assertEqual([launched], restored.list())
            with self.assertRaisesRegex(ValueError, "이미 기록한 시도"):
                restored.reserve("cloud-a", 42, "S1", BASE, **params)
            with self.assertRaisesRegex(ValueError, "활성"):
                restored.reserve("cloud-b", 42, "S2", BASE, **params)
            with self.assertRaisesRegex(ValueError, "활성"):
                restored.reserve("cloud-b", 43, "S1", BASE, **params)
            with self.assertRaisesRegex(ValueError, "--thread-id"):
                restored.observe("cloud-a", "ACCEPTED", "task_wrong")
            row = restored.observe("cloud-a", "ACCEPTED", thread_id=thread_id)
            self.assertEqual((thread_id, None), (row["thread_id"], row["task_id"]))
            restored.observe("cloud-a", "UNKNOWN")
            with self.assertRaisesRegex(ValueError, "미생성이 확인"):
                restored.release_unsubmitted("cloud-a", "evidence")
            restored.observe("cloud-a", "SUCCEEDED")
            restored.reserve("cloud-b", 42, "S1", BASE, **params)
            with self.assertRaisesRegex(ValueError, "다른 시도에 저장"):
                restored.observe("cloud-b", "ACCEPTED", thread_id=thread_id)

    def test_release_requires_unsubmitted_attempt_and_keeps_audit(self):
        ledger = CloudTaskLedger(self.team, self.supervisor)
        ledger.reserve("release-1", 61, "S1", BASE)
        ledger.observe("release-1", "UNKNOWN")
        with self.assertRaisesRegex(ValueError, "확인 근거"):
            ledger.release_unsubmitted("release-1", " ")
        with self.assertRaises(ValueError):
            ledger.reserve("release-2", 61, "S1", BASE)
        evidence = "시험 환경의 공식 제출 기록에서 Task 미생성을 확인"
        row = ledger.release_unsubmitted("release-1", evidence)
        self.assertEqual(("NOT_CREATED", evidence), (row["state"], row["release_evidence"]))
        self.assertEqual(row, ledger.release_unsubmitted("release-1", evidence))
        ledger.reserve("release-2", 61, "S1", BASE)
        ledger.observe("release-2", "UNKNOWN", "task-present")
        with self.assertRaisesRegex(ValueError, "미생성"):
            ledger.release_unsubmitted("release-2", evidence)

    def test_persistent_unknown_holds_issue_and_slot_after_reopen(self):
        ledger = self.ledger()
        reserved = ledger.reserve("cf-42-a", 42, "S1", BASE)
        self.assertEqual("RESERVED", reserved["state"])
        self.assertIsNone(reserved["observed_at"])
        unknown = ledger.observe("cf-42-a", "UNKNOWN")
        self.assertIsNone(unknown["task_id"])
        self.assertIsNotNone(unknown["observed_at"])

        with closing(Team(self.db_path)) as reopened:
            restored = CloudTaskLedger(reopened, self.supervisor)
            self.assertEqual([unknown], restored.list())
            self.assertEqual(unknown, restored.reserve("cf-42-a", 42, "S1", BASE))
            with self.assertRaisesRegex(ValueError, "다른 배정"):
                restored.reserve("cf-42-a", 42, "S2", BASE)
            with self.assertRaisesRegex(ValueError, "활성"):
                restored.reserve("cf-42-b", 42, "S2", BASE)
            with self.assertRaisesRegex(ValueError, "활성"):
                restored.reserve("cf-43-a", 43, "S1", BASE)

    def test_observation_binds_id_and_terminal_state_once(self):
        ledger = self.ledger()
        ledger.reserve("cf-42-a", 42, "S1", BASE)
        with self.assertRaisesRegex(ValueError, "Cloud Task ID"):
            ledger.observe("cf-42-a", "SUCCEEDED")
        ledger.observe("cf-42-a", "ACCEPTED", "task-42")
        ledger.observe("cf-42-a", "RUNNING")
        with self.assertRaisesRegex(ValueError, "되돌릴"):
            ledger.observe("cf-42-a", "ACCEPTED")
        unknown = ledger.observe("cf-42-a", "UNKNOWN")
        self.assertEqual("RUNNING", unknown["last_confirmed_state"])
        with self.assertRaisesRegex(ValueError, "접수 상태"):
            ledger.observe("cf-42-a", "ACCEPTED")
        self.assertEqual("task-42", unknown["task_id"])
        with self.assertRaisesRegex(ValueError, "바꿀 수 없"):
            ledger.observe("cf-42-a", "SUCCEEDED", "task-wrong")
        finished = ledger.observe("cf-42-a", "SUCCEEDED")
        self.assertEqual(finished, ledger.observe("cf-42-a", "SUCCEEDED", "task-42"))
        with self.assertRaisesRegex(ValueError, "종료 상태"):
            ledger.observe("cf-42-a", "FAILED")
        with self.assertRaisesRegex(ValueError, "종료 상태"):
            ledger.observe("cf-42-a", "UNKNOWN")

        again = ledger.reserve("cf-42-b", 42, "S1", BASE)
        self.assertEqual("RESERVED", again["state"])
        with self.assertRaisesRegex(ValueError, "다른 시도"):
            ledger.observe("cf-42-b", "RUNNING", "task-42")
        self.assertEqual([again], ledger.list("cf-42-b"))

    def test_concurrent_reservations_have_one_winner(self):
        for conflict, issues, slots in (
            ("issue", (42, 42), ("S1", "S2")),
            ("slot", (43, 44), ("S3", "S3")),
        ):
            with self.subTest(conflict=conflict):
                barrier = Barrier(2)

                def reserve(index):
                    with closing(Team(self.db_path)) as connection:
                        ledger = CloudTaskLedger(connection, self.supervisor)
                        barrier.wait(timeout=10)
                        try:
                            ledger.reserve(f"race-{conflict}-{index}", issues[index], slots[index], BASE)
                        except ValueError:
                            return False
                        return True

                with ThreadPoolExecutor(max_workers=2) as pool:
                    self.assertCountEqual([True, False], pool.map(reserve, range(2)))

    def test_local_issue_and_slot_block_cloud_until_local_ack_completion(self):
        assignment = ("supervisor", self.supervisor, "S1", "기존 작업", "42/restoration")
        mid, created = self.team.enqueue(*assignment, event_key="local-42")
        self.assertTrue(created)
        ledger = self.ledger()
        for issue, slot in ((42, "S2"), (43, "S1")):
            with self.assertRaisesRegex(ValueError, "미완료 Local 배정"):
                ledger.reserve("cloud", issue, slot, BASE)
        self.assertEqual([], ledger.list())
        for state in STATES:
            self.team.ack("S1", self.worker, mid, state)
        self.assertEqual("RESERVED", ledger.reserve("cloud", 42, "S1", BASE)["state"])
        self.assertEqual((mid, False), self.team.enqueue(*assignment, event_key="local-42"))

    def test_unknown_cloud_blocks_local_issue_and_slot_but_allows_other_messages(self):
        self.team.join("S2", str(uuid4()), self.directory)
        ledger = self.ledger()
        ledger.reserve("cloud", 42, "S1", BASE)
        ledger.observe("cloud", "UNKNOWN")
        with closing(Team(self.db_path)) as reopened:
            for task_key in ("", " \t"):
                with self.assertRaisesRegex(ValueError, "배정 작업 키가 비어"):
                    reopened.send("supervisor", self.supervisor, "S1", "빈 키 배정", task_key)
            for task_key, slot in (("#42", "S2"), ("42/rollback", "S2"), ("opaque-key", "S1")):
                with self.assertRaisesRegex(ValueError, "활성 Cloud 배정"):
                    reopened.send("supervisor", self.supervisor, slot, "새 작업", task_key)
            reopened.send("supervisor", self.supervisor, "S1", "배정 없는 일반 메시지")
            reopened.send("supervisor", self.supervisor, "S2", "별개 이슈", "#43")
            CloudTaskLedger(reopened, self.supervisor).release_unsubmitted("cloud", "원격 미생성 확인")
            reopened.send("supervisor", self.supervisor, "S1", "확인 후 전환", "#42")

    def test_local_and_cloud_racing_for_one_issue_have_one_winner(self):
        barrier = Barrier(2)
        self.ledger()

        def assign(backend):
            with closing(Team(self.db_path)) as connection:
                ledger = CloudTaskLedger(connection, self.supervisor) if backend == "cloud" else None
                barrier.wait(timeout=10)
                try:
                    if ledger:
                        ledger.reserve("race", 42, "S2", BASE)
                    else:
                        connection.send("supervisor", self.supervisor, "S1", "경합", "#42/recovery")
                except ValueError as exc:
                    self.assertRegex(str(exc), "미완료 Local 배정|활성 Cloud 배정")
                    return False
                return True

        with ThreadPoolExecutor(max_workers=2) as pool:
            self.assertCountEqual([True, False], pool.map(assign, ("local", "cloud")))

    def test_existing_inbox_survives_supervisor_takeover(self):
        message, _ = self.team.enqueue("supervisor", self.supervisor, "S1", "작업 인계")
        ledger = self.ledger()
        reserved = ledger.reserve("cf-42-a", 42, "S1", BASE)
        with self.assertRaisesRegex(ValueError, "소유자"):
            CloudTaskLedger(self.team, self.worker)
        successor = str(uuid4())
        self.team.join("supervisor", successor, self.directory, takeover=True)
        with self.assertRaisesRegex(ValueError, "소유자"):
            ledger.observe("cf-42-a", "UNKNOWN")
        self.assertEqual([reserved], CloudTaskLedger(self.team, successor).list())
        self.assertEqual(message, self.team.inbox("S1", self.worker)[0]["id"])

    def test_cli_scope_and_json_output(self):
        def cli(*args, thread=self.supervisor):
            return subprocess.run(
                [sys.executable, "-B", "-X", "utf8", str(SCRIPT), *args],
                env={**os.environ, "CODEX_TEAM_DB": str(self.db_path), "CODEX_THREAD_ID": thread},
                encoding="utf-8", capture_output=True, timeout=15, check=False,
            )

        denied = cli("list", thread=self.worker)
        self.assertEqual(1, denied.returncode)
        self.assertEqual("", denied.stdout)
        self.assertIn("소유자", denied.stderr)
        self.assertEqual(2, cli("list", thread="").returncode)
        invalid = cli("reserve", "invalid key", "--issue", "1014", "--slot", "S1", "--base", BASE)
        self.assertEqual(1, invalid.returncode)
        reserved = cli("reserve", "cf-1014-a", "--issue", "1014", "--slot", "S1", "--base", BASE)
        self.assertEqual(0, reserved.returncode, reserved.stderr)
        observed = cli("observe", "cf-1014-a", "UNKNOWN")
        self.assertEqual(0, observed.returncode, observed.stderr)
        listing = cli("list", "--attempt", "cf-1014-a")
        self.assertEqual([json.loads(observed.stdout)], json.loads(listing.stdout))
        self.assertEqual("UNKNOWN", json.loads(observed.stdout)["state"])


if __name__ == "__main__":
    unittest.main()
