"""Exercise the same-host ownership fence without Cloud or scheduler mutations."""

from concurrent.futures import ThreadPoolExecutor
from contextlib import closing, redirect_stdout
from io import StringIO
from pathlib import Path
from tempfile import TemporaryDirectory
from threading import Barrier
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch

from codex_cloud_environment import profile, put_profile, put_worker, update, workers
from codex_cloud_result import REPO
from codex_cloud_supervisor import enter, environment_match, explicit_handoff, main
from codex_pr_rebase import request_rebase
from codex_supervisor_ownership import check, current_session, effect, history, role_status
from codex_team import Team


A = "01900000-0000-8000-8000-000000000001"
B = "01900000-0000-8000-8000-000000000002"
C = "01900000-0000-8000-8000-000000000003"


class SupervisorOwnershipTest(unittest.TestCase):
    def setUp(self):
        temporary = TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.db = self.root / "team.sqlite"
        self.args = SimpleNamespace()

    def join(self, thread, generation=0):
        with closing(Team(self.db)) as team:
            return team.join("supervisor", thread, self.root, takeover=True, expected_generation=generation)

    def enter(self, thread):
        with patch("codex_cloud_supervisor.current_session", return_value=thread), patch(
            "codex_cloud_supervisor.status", return_value={"pending_queue": []},
        ):
            return enter(self.args, self.root, self.db)

    def test_identity_uses_thread_metadata_only(self):
        self.assertEqual(A, current_session({"CODEX_THREAD_ID": A, "CODEX_SESSION_ID": B}))
        self.assertIsNone(current_session({"CODEX_SESSION_ID": A}))
        self.assertIsNone(current_session({"CODEX_THREAD_ID": "last"}))

    def test_enter_registers_and_repeated_enter_retains_generation(self):
        self.assertEqual("registered", self.enter(A)["handoff"])
        retained = self.enter(A)
        self.assertEqual("retained", retained["handoff"])
        self.assertEqual(1, retained["ownership"]["generation"])
        with closing(Team(self.db, readonly=True)) as team:
            self.assertEqual(["registered"], [entry["action"] for entry in history(team.db)])

    def test_missing_current_identity_does_not_create_db(self):
        result = self.enter(None)
        self.assertEqual("identity_unavailable", result["handoff"])
        self.assertFalse(self.db.exists())

    def test_read_only_commands_do_not_claim(self):
        self.join(A)
        before = self.db.read_bytes()
        for command in ("whoami", "history", "environment-inspect", "plugins-status", "help"):
            with self.subTest(command=command), patch("codex_cloud_supervisor.current_session", return_value=B), patch(
                "codex_cloud_supervisor.git", side_effect=[f"https://github.com/{REPO}.git", str(self.root)],
            ), patch("codex_cloud_supervisor.state_path", return_value=self.db), redirect_stdout(StringIO()):
                main([command])
        self.assertEqual(before, self.db.read_bytes())

    def test_transfer_keeps_profile_workers_and_pending_messages(self):
        self.join(A)
        with closing(Team(self.db)) as team:
            team.join("S1", C, self.root)
            work_key = team.send("supervisor", A, "S1", "기존 배정", "101/fixture")
            with update(team, A) as db:
                put_profile(db, {"repo": REPO, "environment": "team~fixture"})
                put_worker(db, "S1", {"thread": C, "observed_env": "team~fixture"})
        result = self.enter(B)
        self.assertEqual("transferred", result["handoff"])
        self.assertEqual(2, result["ownership"]["generation"])
        with closing(Team(self.db)) as team:
            self.assertEqual("team~fixture", profile(team.db)["environment"])
            self.assertEqual(C, workers(team.db)["S1"]["thread"])
            self.assertIsNotNone(team.db.execute("SELECT 1 FROM messages WHERE id=?", (work_key,)).fetchone())
            with self.assertRaises(ValueError):
                team.send("supervisor", A, "S1", "이전 감독의 신규 배정", "102/late")
            with self.assertRaises(ValueError), effect(team, thread=A, generation=1):
                self.fail("stale owner started a request")

    def test_two_claims_for_same_generation_choose_one_owner(self):
        self.join(A)
        ready = Barrier(2)
        def take(thread):
            with closing(Team(self.db, existing=True)) as team:
                ready.wait(10)
                try:
                    return team.join("supervisor", thread, self.root, takeover=True, expected_generation=1)
                except ValueError:
                    return "stale"
        with ThreadPoolExecutor(max_workers=2) as pool:
            results = list(pool.map(take, (B, C)))
        self.assertCountEqual(["transferred", "stale"], results)

    def test_inflight_call_blocks_claim_until_reconciled(self):
        self.join(A)
        with closing(Team(self.db)) as team, effect(team, thread=A, generation=1):
            with self.assertRaisesRegex(ValueError, "외부 요청"):
                self.join(B, 1)
        self.assertEqual("transferred", self.join(B, 1))

    def test_enter_reports_pending_handoff_without_assigning(self):
        self.join(A)
        with closing(Team(self.db)) as team, effect(team, thread=A, generation=1):
            blocked = self.enter(B)
            self.assertEqual("blocked", blocked["handoff"])
            self.assertFalse(blocked["ownership"]["active_supervisor"])
            self.assertEqual(1, blocked["ownership"]["generation"])

    def test_prepared_owner_cannot_start_dispatch_and_next_owner_can(self):
        self.join(A)
        with closing(Team(self.db)) as team:
            self.assertTrue(explicit_handoff(team, A)["handoff_prepared"])
            explicit_handoff(team, A)
            self.assertEqual(["prepared", "registered"], [entry["action"] for entry in history(team.db)])
            with self.assertRaisesRegex(ValueError, "준비"):
                check(team.db, thread=A)
        self.join(B, 1)
        with closing(Team(self.db, readonly=True)) as team:
            self.assertFalse(role_status(team.db, B)["handoff_prepared"])

    def test_old_generation_cannot_submit_remote_merge(self):
        self.join(A)
        self.join(B, 1)
        remote = Mock()
        pr = {"number": 9, "headRefOid": "a"*40, "headRefName": "feature/infra/9-test", "url": "https://example.com/9"}
        with closing(Team(self.db)) as team, self.assertRaisesRegex(ValueError, "감독 권한"):
            request_rebase(team, pr, {"role": "S1", "issue": 9}, Mock(), remote, generation=1)
        remote.assert_not_called()

    def test_dead_launcher_allows_recovery(self):
        self.join(A)
        with closing(Team(self.db)) as team:
            with effect(team, thread=A, generation=1):
                with patch("codex_supervisor_ownership.process_is_gone", return_value=True):
                    self.assertEqual("transferred", self.join(B, 1))

    def test_abandoned_delivery_stays_occupied_and_is_not_resent(self):
        self.join(A)
        with closing(Team(self.db)) as team:
            team.join("S1", C, self.root)
            mid = team.send("supervisor", A, "S1", "기존 배정", "101/fixture")
            with team.transaction():
                team.db.execute("UPDATE messages SET transport='dispatching' WHERE id=?", (mid,))
                team.track_delivery(mid)
            with self.assertRaisesRegex(ValueError, "메시지 전달"):
                self.join(B, 1)
            with patch("codex_team.process_is_gone", return_value=True):
                self.assertEqual("transferred", self.join(B, 1))
            row = team.db.execute("SELECT state,transport FROM messages WHERE id=?", (mid,)).fetchone()
            self.assertEqual(("pending", "unknown"), tuple(row))
            with self.assertRaises(ValueError):
                team.send("supervisor", B, "S1", "같은 이슈", "101/fixture")

    def test_legacy_delivery_requires_an_explicit_reconciliation(self):
        self.join(A)
        with closing(Team(self.db)) as team:
            team.join("S1", C, self.root)
            mid = team.send("supervisor", A, "S1", "기존 배정", "101/fixture")
            team.db.execute("UPDATE messages SET transport='dispatching' WHERE id=?", (mid,))
            with self.assertRaisesRegex(ValueError, "대조"):
                self.join(B, 1)
            outcome = team.join("supervisor", B, self.root, takeover=True, expected_generation=1,
                                reviewed_delivery=(mid, "종료된 전달 프로세스를 확인"))
            self.assertEqual("transferred", outcome)
            self.assertEqual("unknown", team.db.execute("SELECT transport FROM messages WHERE id=?", (mid,)).fetchone()[0])

    def test_bind_from_old_supervisor_cannot_replace_new_owner_or_worker(self):
        self.join(A)
        self.join(B, 1)
        with closing(Team(self.db)) as team, self.assertRaisesRegex(ValueError, "감독 권한"):
            team.join("S1", C, self.root, takeover=True, supervisor_guard=(A, 1))

    def test_environment_revision_mismatch_is_separate_from_wrong_environment(self):
        current = {"environment": "team~sample", "revision": "r2", "generation": 2}
        worker = {"repo": REPO, "observed_env": "team~sample", "revision": "r1",
                  "identity": [1, "team~sample", "r1", None]}
        self.assertEqual("REVISION_MISMATCH", environment_match(current, worker))
        self.assertEqual("MISMATCH", environment_match(current, {**worker, "observed_env": "other"}))
        self.assertEqual("UNKNOWN", environment_match(current, {"requested_env": "team~sample"}))
        worker.update(revision="r2", identity=[2, "team~sample", "r2", None])
        self.assertEqual("MATCH", environment_match(current, worker))


if __name__ == "__main__":
    unittest.main()
