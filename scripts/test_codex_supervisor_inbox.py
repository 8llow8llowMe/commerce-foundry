from contextlib import closing, redirect_stdout
from datetime import datetime, timedelta, timezone
from io import StringIO
import os
from pathlib import Path
import sqlite3
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import Mock, patch
import uuid

from codex_cloud_reports import record_cloud_summary
from codex_cloud_task_state import CloudTaskLedger
import codex_pr_watch as watch
import codex_team
from codex_team_inbox import cells, preview, view_inbox


class SupervisorInboxTests(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.path = Path(temp.name) / "team.sqlite"
        self.team = codex_team.Team(self.path)
        self.addCleanup(self.team.close)
        self.owner, self.worker, self.second = (str(uuid.uuid4()) for _ in range(3))
        for role, thread in (("supervisor", self.owner), ("S1", self.worker), ("S2", self.second)):
            self.team.join(role, thread, temp.name)

    def report(self, body, **kwargs):
        return self.team.send("S1", self.worker, "supervisor", body, **kwargs)

    def test_new_and_legacy_reports_never_enter_foreground_or_live(self):
        token, _ = self.team.reserve("supervisor", self.path.parent)
        legacy = self.report("기존 보고")
        self.team.db.execute("UPDATE messages SET transport='pending' WHERE id=?", (legacy,))
        report = self.report("새 보고")
        client = Mock()
        with patch.object(codex_team.subprocess, "run") as run:
            for _ in range(2):
                self.team.deliver("supervisor", token)
            run.assert_not_called()
        for mid in (legacy, report):
            with self.assertRaises(ValueError):
                self.team.deliver_live(mid, client)
        client.target.assert_not_called()
        rows = self.team.inbox("supervisor", self.owner)
        self.assertEqual([(legacy, "pending"), (report, "held")],
                         [(row["id"], row["transport"]) for row in rows])

    def test_display_opens_original_and_read_is_independent_of_ack(self):
        self.team.send("supervisor", self.owner, "S1", "배정", "#777")
        first = self.report("첫 줄\n두 번째 줄\n\x1b[2J콘솔 이스케이프")
        second = self.team.send("S2", self.second, "supervisor", "다른 보고", work_key="#888")
        out = StringIO()
        with patch.object(sys.stdin, "isatty", return_value=True), \
             patch.object(out, "isatty", return_value=True), \
             patch("builtins.input", side_effect=["1", "", "q"]), redirect_stdout(out):
            view_inbox(self.team, "supervisor", self.owner)
        display = out.getvalue()
        self.assertIn("읽지 않음 2건", display)
        self.assertIn("S1 | #777 | 첫 줄", display)
        self.assertIn("S2 | #888 | 다른 보고", display)
        self.assertIn("두 번째 줄\n\\x1b[2J콘솔 이스케이프", display)
        self.assertIn("읽지 않음 1건", display)
        self.team.join("supervisor", str(uuid.uuid4()), self.path.parent, takeover=True)
        with self.assertRaisesRegex(ValueError, "소유자"):
            self.team.open_message("supervisor", self.owner, second)
        with closing(codex_team.Team(self.path)) as reopened:
            owner = reopened.member("supervisor")["thread"]
            rows = reopened.inbox("supervisor", owner)
            self.assertEqual([first, second], [row["id"] for row in rows])
            self.assertIsNotNone(rows[0]["read_at"])
            self.assertEqual("pending", rows[0]["state"])
            self.assertIsNone(rows[1]["read_at"])
            self.assertEqual("첫 줄\n두 번째 줄\n\x1b[2J콘솔 이스케이프", rows[0]["body"])

    def slot_status(self, thread=None, path=None):
        args = ["codex_team.py", "view", "--slot-status", "--thread", thread or self.owner]
        out = StringIO()
        with patch.object(sys, "argv", args), \
             patch.object(codex_team, "state_path", return_value=path or self.path), \
             patch.object(codex_team.subprocess, "run") as run, \
             patch.object(codex_team.subprocess, "Popen") as popen, redirect_stdout(out):
            self.assertEqual(0, codex_team.main())
            run.assert_not_called()
            popen.assert_not_called()
        return out.getvalue()

    def test_slot_status_shows_local_observation_and_only_projected_cloud_summary(self):
        mid = self.team.send("supervisor", self.owner, "S1", "...비공개 배정 원문", "#1019")
        self.team.ack("S1", self.worker, mid, "received")
        self.team.ack("S1", self.worker, mid, "started")
        self.team.reserve("S1", self.path.parent)
        self.team.reserve("S2", self.path.parent)
        self.team.db.execute("UPDATE members SET heartbeat=1 WHERE role='S2'")
        observed = datetime.now(timezone.utc) - timedelta(minutes=7)
        config = {"since": "2026-12-01T00:00:00+00:00",
                  "cloud": {"retained-key": {"issue": 410, "role": "S1", "authors": ["worker"]}},
                  "branches": {"feature/cloud": {"issue": 410, "role": "S1", "cloud_key": "retained-key"}}}
        prs = [{"number": 123, "state": "OPEN", "headRefName": "feature/cloud",
                "url": "https://github.com/8llow8llowMe/commerce-foundry/pull/123"}]
        record_cloud_summary(self.team, config, prs, {123: "CI 성공"}, observed)
        self.team.record_cloud_summary("Cloud 슬롯 5분 요약 · 2026-12-04T00:00:00+00:00\n"
                                       "S1 · #410 · older | 보고 | PR #555 닫힘 · 링크",
                                       int(observed.timestamp()) // 300 - 1)
        self.team.record_cloud_summary("Cloud 슬롯 5분 요약 · 2026-12-04T00:15:00+00:00\n"
                                       "S1 · #410 · not-held | 보고 | PR #333 머지 · 링크",
                                       int(observed.timestamp()) // 300 + 1)
        self.team.db.execute("UPDATE messages SET transport='live_accepted' WHERE body LIKE '%not-held%'")
        self.report("Cloud 슬롯 5분 요약 · 2026-12-04T00:20:00+00:00\n"
                    "S2 · #410 · impostor | 보고 | PR #444 머지 · 링크")
        old_content = self.path.read_bytes()

        display = self.slot_status()

        self.assertIn("S1 | 전경 heartbeat 유효", display)
        self.assertIn("배정 #1019 · 착수", display)
        self.assertIn("S2 | 전경 heartbeat 만료", display)
        self.assertIn("오래된 보고", display)
        self.assertIn("S1 | #410 | 배정 retained-key | PR #123 열림", display)
        for hidden in (self.owner, self.worker, "비공개 배정 원문", "CI 성공", "github.com",
                       "older", "not-held", "impostor"):
            self.assertNotIn(hidden, display)
        self.assertEqual(old_content, self.path.read_bytes())
        self.assertIsNone(self.team.db.execute("SELECT read_at FROM messages WHERE id=?", (mid,)).fetchone()[0])

    def test_slot_status_displays_blocked_report_before_pr_and_query_failure(self):
        now = datetime.now(timezone.utc)
        self.team.record_cloud_summary(
            f"Cloud 슬롯 5분 요약 · {now.isoformat()}\n"
            "일부 또는 전체 Cloud 댓글 조회 실패 · 이전 수집 기록 기준\n"
            f"S2 · #410 · slot-2 | 차단 보고 · 최초 확인 {now.isoformat(timespec='seconds')} | 등록된 PR 확인 불가",
            int(now.timestamp()) // 300,
        )
        display = self.slot_status()
        self.assertIn("PR 상태 확인 불가 | 차단 보고 · 최초 확인", display)
        self.assertIn("Cloud 댓글 조회 실패", display)

    def test_slot_status_requires_supervisor_and_preserves_missing_database(self):
        self.assertIn("등록된 Cloud 슬롯 요약 확인 불가", self.slot_status())
        with self.assertRaisesRegex(ValueError, "소유자"):
            self.slot_status(thread=self.worker)
        missing = self.path.with_name("missing.sqlite")
        with self.assertRaises(sqlite3.OperationalError):
            self.slot_status(path=missing)
        self.assertFalse(missing.exists())

    def test_slot_status_reads_legacy_cloud_task_and_flags_stale_unknown(self):
        self.team.db.executescript("""CREATE TABLE cloud_task_attempts (
            attempt TEXT PRIMARY KEY, issue INTEGER NOT NULL, slot TEXT NOT NULL,
            base_sha TEXT NOT NULL, task_id TEXT UNIQUE, state TEXT NOT NULL,
            reserved_at REAL NOT NULL, observed_at REAL, last_confirmed_state TEXT,
            release_evidence TEXT);
            INSERT INTO cloud_task_attempts VALUES (
                'legacy-cf', 1019, 'S1', 'unused', 'task_older', 'UNKNOWN', 1, 1, 'RUNNING', NULL);
        """)
        old_content = self.path.read_bytes()

        display = self.slot_status()

        self.assertIn("S1 | #1019 | 배정 legacy-cf | Cloud Task task_older | UNKNOWN", display)
        self.assertIn("오래된 관측 · 이전 확인 RUNNING", display)
        self.assertIn("등록된 Cloud 슬롯 요약 확인 불가", display)
        self.assertEqual(old_content, self.path.read_bytes())

    def test_slot_status_shows_latest_cloud_session_and_missing_observation(self):
        ledger = CloudTaskLedger(self.team, self.owner)
        ledger.reserve("older-cf", 1013, "S1", "a" * 40)
        ledger.observe("older-cf", "SUCCEEDED", "task_superseded")
        ledger.reserve("new-cf", 1019, "S1", "a" * 40)
        ledger.reserve("pending-cf", 1020, "S2", "a" * 40)
        session = str(uuid.uuid4())
        columns = {row["name"] for row in self.team.db.execute("PRAGMA table_info(cloud_task_attempts)")}
        if "thread_id" not in columns:
            self.team.db.execute("ALTER TABLE cloud_task_attempts ADD COLUMN thread_id TEXT")
        self.team.db.execute("""UPDATE cloud_task_attempts SET thread_id=?, state='RUNNING', observed_at=?
            WHERE attempt='new-cf'""", (session, datetime.now(timezone.utc).timestamp()))

        display = self.slot_status()

        self.assertIn(f"S1 | #1019 | 배정 new-cf | Cloud 세션 {session} | RUNNING", display)
        self.assertIn("S2 | #1020 | 배정 pending-cf | Cloud ID 확인 불가 | RESERVED | 관측 기록 없음", display)
        self.assertNotIn("task_superseded", display)
        self.assertNotIn("오래된 관측", display)
        self.assertNotIn(self.worker, display)

    def test_preview_fits_an_80_column_terminal_with_wide_text(self):
        self.report("미리보기" * 70, work_key="#777/" + "업무" * 100)
        row, = self.team.inbox("supervisor", self.owner)
        line = preview(row, 75)
        self.assertLessEqual(sum(map(cells, line)), 75)
        self.assertIn("S1 | #777/", line)
        self.assertIn("미리보기", line)

    def test_same_event_keeps_original_and_is_scoped_to_sender(self):
        first = self.report("처음", event_key="777/started")
        self.assertEqual(first, self.report("다시 보고", event_key="777/started"))
        self.team.send("S2", self.second, "supervisor", "다른 보낸 사람", event_key="777/started")
        self.assertEqual(["처음", "다른 보낸 사람"],
                         [row["body"] for row in self.team.inbox("supervisor", self.owner)])

    def test_urgent_requires_event_key_and_cli_does_not_redeliver(self):
        with self.assertRaisesRegex(ValueError, "--event-key"):
            self.report("결정 요청", live_delivery=True)
        args = ["codex_team.py", "send", "supervisor", "--from-role", "S1", "--message",
                "결정 요청", "--event-key", "777/blocked", "--live"]
        client = Mock()
        client.target.return_value = {"cwd": str(codex_team.ROOT)}
        client.push.return_value = "turn"
        with patch.object(sys, "argv", args), \
             patch.dict(os.environ, {"CODEX_TEAM_DB": str(self.path), "CODEX_THREAD_ID": self.worker}), \
             patch.object(codex_team, "codex", return_value="codex"), \
             patch("codex_live.Client", return_value=client) as connect, redirect_stdout(StringIO()):
            self.assertEqual(0, codex_team.main())
            self.assertEqual(0, codex_team.main())
        connect.assert_called_once_with("codex")
        client.push.assert_called_once()
        self.assertIn("사용자 승인이나 권한 확대가 아닙니다", client.push.call_args.args[1])
        self.assertIn("일반 보고는 inbox", client.push.call_args.args[1])
        row, = self.team.inbox("supervisor", self.owner)
        self.assertEqual(("live_accepted", "pending", None),
                         (row["transport"], row["state"], row["read_at"]))

    def test_parallel_cli_sessions_share_storage_and_assignment_ack(self):
        script = Path(codex_team.__file__).resolve()

        def process(thread, *args):
            env = dict(os.environ, CODEX_TEAM_DB=str(self.path), CODEX_THREAD_ID=thread)
            return subprocess.Popen([sys.executable, "-B", "-X", "utf8", str(script), *args],
                                    env=env, text=True, encoding="utf-8", stdout=subprocess.PIPE,
                                    stderr=subprocess.PIPE)

        commands = (
            (self.worker, "send", "supervisor", "--from-role", "S1", "--message", "첫 보고",
             "--event-key", "같은-이벤트"),
            (self.worker, "send", "supervisor", "--from-role", "S1", "--message", "첫 보고",
             "--event-key", "같은-이벤트"),
            (self.second, "send", "supervisor", "--from-role", "S2", "--message", "둘째 보고"),
        )
        children = [process(*command) for command in commands]
        for child in children:
            self.addCleanup(child.wait)
            self.addCleanup(child.kill)
            stdout, stderr = child.communicate(timeout=25)
            self.assertEqual(child.returncode, 0, (stdout, stderr))
        rows = self.team.inbox("supervisor", self.owner)
        self.assertCountEqual(["첫 보고", "둘째 보고"], [row["body"] for row in rows])

        assignment = self.team.send("supervisor", self.owner, "S1", "새 배정", "#777")
        for state in codex_team.STATES:
            with process(self.worker, "ack", "S1", assignment, state) as child:
                stdout, stderr = child.communicate(timeout=25)
                self.assertEqual(child.returncode, 0, (stdout, stderr))
        row = self.team.inbox("S1", self.worker, include_completed=True)[0]
        self.assertEqual(("completed", None), (row["state"], row["read_at"]))

    def test_watcher_deduplicates_preserves_worker_actions_and_adopts_old_notification(self):
        config = {"since": "2026-11-27T00:00:00Z", "branches": {
            "feature/be/777-test": {"role": "S1", "issue": 777},
            "feature/be/888-test": {"role": "S2", "issue": 888},
        }}
        pr = {"number": 14, "state": "OPEN", "headRefName": "feature/be/777-test",
              "headRefOid": "head-1", "headRepositoryOwner": {"login": "8llow8llowme"},
              "isCrossRepository": False, "isDraft": False, "createdAt": "2026-11-27T04:00:00Z",
              "url": "https://example.invalid/pr/14", "mergeCommit": None}
        merged = dict(pr, number=15, state="MERGED", headRefName="feature/be/888-test",
                      mergeCommit={"oid": "merge-1"})
        details = {"headRefOid": "head-1", "mergeable": "CONFLICTING", "mergeStateStatus": "DIRTY",
                   "statusCheckRollup": [{"name": "backend-ci", "conclusion": "FAILURE"}]}
        listed = [pr, merged, dict(pr, number=16, isCrossRepository=True),
                  dict(pr, number=17, createdAt="2026-11-26T01:00:00Z"),
                  dict(pr, number=18, isDraft=True)]

        def fetch(command, *args):
            if command == "list":
                self.assertIn("develop", args)
                return listed
            self.assertEqual("14", args[0])
            return details

        previous = "[Commerce Foundry PR 감시] S2 PR #15 · 이슈 #888 · 기존 머지 후속 안내"
        old_merge = self.team.send("supervisor", self.owner, "supervisor", previous)
        outdated = self.team.send("supervisor", self.owner, "supervisor",
                                  "[Commerce Foundry PR 감시] S1 PR #14 · 이슈 #777 · 이전 HEAD CI 실패")
        baseline = {"merged:15:merge-1": {"message": old_merge, "state": "accepted"},
                    "failed:14:earlier:check": {"message": outdated, "state": "pending"}}
        self.assertEqual((2, 3), watch.record_prs(self.team, config, baseline, fetch))
        self.assertEqual((2, 0), watch.record_prs(self.team, config, baseline, fetch))
        actions = self.team.inbox("supervisor", self.owner, actions_only=True)
        self.assertEqual(old_merge, actions[0]["id"])
        self.assertEqual(previous, actions[0]["body"])
        self.assertEqual("#888 / PR #15", actions[0]["work_key"])
        self.assertEqual(outdated, actions[1]["id"])
        self.assertEqual("PR 감시", actions[1]["sender"])
        self.assertIn("담당 세션에 충돌 해결", actions[2]["body"])
        self.assertIn("backend-ci", actions[3]["body"])
        self.assertEqual((2, 0), watch.record_prs(self.team, config, {}, fetch))
        for row in actions:
            self.team.open_message("supervisor", self.owner, row["id"])
        self.assertEqual(4, len(self.team.inbox("supervisor", self.owner, actions_only=True)))
        for state in codex_team.STATES:
            self.team.ack("supervisor", self.owner, old_merge, state)
        self.assertEqual(3, len(self.team.inbox("supervisor", self.owner, actions_only=True)))
        pr["headRefOid"] = "head-2"
        self.assertEqual((2, 0), watch.record_prs(self.team, config, baseline, fetch))
        details.update(headRefOid="head-2", mergeable="MERGEABLE", mergeStateStatus="CLEAN",
                       statusCheckRollup=[{"status": "COMPLETED", "conclusion": "SUCCESS"}])
        self.assertEqual((2, 1), watch.record_prs(self.team, config, baseline, fetch))
        self.assertTrue(self.team.inbox("supervisor", self.owner)[-1]["body"].startswith("CI 완료"))

    def test_ten_prs_keep_followups_distinct_across_replay_and_head_changes(self):
        since = "2026-11-27T00:00:00Z"
        prs = {
            number: {"number": number, "state": "OPEN", "headRefName": f"test/infra/{700 + number}-fixture",
                     "headRefOid": f"{number:040x}", "headRepositoryOwner": {"login": watch.REPO.split("/")[0]},
                     "isCrossRepository": False, "isDraft": False, "createdAt": since,
                     "url": f"https://example.invalid/pr/{number}"}
            for number in range(1, 11)
        }
        prs[9].update(headRefName="test/infra/703-alternate-fixture", headRefOid=prs[3]["headRefOid"])
        branches = {pr["headRefName"]: {"issue": 700 + number, "role": f"S{number}"}
                    for number, pr in prs.items()}
        branches[prs[9]["headRefName"]] = branches[prs[3]["headRefName"]].copy()
        config = {"since": since, "branches": branches}
        pending = [{"name": "test", "status": "IN_PROGRESS", "conclusion": None}]
        success = [{"name": "test", "status": "COMPLETED", "conclusion": "SUCCESS"}]
        failures = [{"name": name, "status": "COMPLETED", "conclusion": "FAILURE"} for name in ("test", "lint")]
        for number in (6, 7):
            prs[number].update(state="MERGED", mergeCommit={"oid": f"{100 + number:040x}"})
        details = {number: {"headRefOid": pr["headRefOid"], "mergeable": "MERGEABLE", "mergeStateStatus": "CLEAN",
                            "statusCheckRollup": pending} for number, pr in prs.items() if pr["state"] == "OPEN"}
        details[1]["statusCheckRollup"] = success
        details[3]["statusCheckRollup"] = failures
        details[4].update(mergeable="CONFLICTING", mergeStateStatus="DIRTY")
        details[5].update(mergeStateStatus="BEHIND", statusCheckRollup=success)
        details[9]["statusCheckRollup"] = failures
        listed = list(prs.values())

        def fetch(command, *args):
            if command == "list":
                self.assertIn("develop", args)
                return listed
            self.assertEqual("view", command)
            return details[int(args[0])]

        def inbox(team, **options):
            return team.inbox("supervisor", self.owner, **options)

        def event(row):
            return row["work_key"], row["body"].split("\n", 1)[0].split(" · ", 1)[0]

        self.assertEqual((10, 15), watch.record_prs(self.team, config, {}, fetch))
        initial = inbox(self.team)
        self.assertEqual(15, len(initial))
        self.assertCountEqual([f"#{branches[pr['headRefName']]['issue']} / PR #{number}"
                               for number, pr in prs.items() if pr["state"] == "OPEN"],
                              [row["work_key"] for row in initial if event(row)[1] == "열린 PR 감지"])
        actions = inbox(self.team, actions_only=True)
        self.assertCountEqual([("#703 / PR #3", "CI 실패 감지"), ("#703 / PR #9", "CI 실패 감지"),
                               ("#704 / PR #4", "머지 충돌 감지"), ("#706 / PR #6", "머지 감지"),
                               ("#707 / PR #7", "머지 감지")], [event(row) for row in actions])
        self.assertCountEqual(["#701 / PR #1", "#705 / PR #5"],
                              [row["work_key"] for row in initial if event(row)[1] == "CI 완료 감지"])
        old_failure, = [row for row in actions if row["work_key"] == "#703 / PR #3"]
        for state in codex_team.STATES:
            self.team.ack("supervisor", self.owner, old_failure["id"], state)

        with closing(codex_team.Team(self.path)) as reopened:
            original = inbox(reopened, include_completed=True)
            original_by_id = {row["id"]: row for row in original}
            completed_failure = original_by_id[old_failure["id"]]
            self.assertEqual("completed", completed_failure["state"])
            self.assertEqual(old_failure["body"], completed_failure["body"])
            listed.reverse()
            details[3]["statusCheckRollup"] = list(reversed(failures))
            self.assertEqual((10, 0), watch.record_prs(reopened, config, {}, fetch))
            self.assertEqual(original, inbox(reopened, include_completed=True))

            for number in (3, 4, 5):
                prs[number]["headRefOid"] = f"{200 + number:040x}"
            self.assertEqual((10, 0), watch.record_prs(reopened, config, {}, fetch))
            self.assertEqual(original, inbox(reopened, include_completed=True))

            for number in (3, 4, 5):
                details[number]["headRefOid"] = prs[number]["headRefOid"]
            details[5].update(mergeStateStatus="CLEAN", statusCheckRollup=pending)
            details[2]["statusCheckRollup"] = success
            self.assertEqual((10, 3), watch.record_prs(reopened, config, {}, fetch))
            new = [row for row in inbox(reopened, include_completed=True) if row["id"] not in original_by_id]
            self.assertCountEqual([("#703 / PR #3", "CI 실패 감지"), ("#704 / PR #4", "머지 충돌 감지"),
                                   ("#702 / PR #2", "CI 완료 감지")], [event(row) for row in new])
            new_failure, = [row for row in new if row["work_key"] == "#703 / PR #3"]
            new_conflict, = [row for row in new if row["work_key"] == "#704 / PR #4"]
            self.assertIn(f"HEAD {prs[3]['headRefOid']}", new_failure["body"])
            self.assertIn(f"HEAD {prs[4]['headRefOid']}", new_conflict["body"])
            self.assertEqual(("pending", "held", 1),
                             (new_failure["state"], new_failure["transport"], new_failure["action_required"]))
            self.assertEqual((10, 0), watch.record_prs(reopened, config, {}, fetch))

            for number in (3, 5):
                details[number]["statusCheckRollup"] = success
            self.assertEqual((10, 2), watch.record_prs(reopened, config, {}, fetch))
            ready = [row for row in inbox(reopened) if event(row)[1] == "CI 완료 감지"]
            for number in (3, 5):
                work = f"#{700 + number} / PR #{number}"
                head = prs[number]["headRefOid"]
                self.assertEqual(1, sum(row["work_key"] == work and f"HEAD {head}" in row["body"] for row in ready))
            prs[5].update(state="MERGED", mergeCommit={"oid": f"{105:040x}"})
            self.assertEqual((10, 1), watch.record_prs(reopened, config, {}, fetch))
            final = inbox(reopened, include_completed=True)
            self.assertEqual((10, 0), watch.record_prs(reopened, config, {}, fetch))
            self.assertEqual(final, inbox(reopened, include_completed=True))
            self.assertEqual(original, [row for row in final if row["id"] in original_by_id])
            current_actions = inbox(reopened, actions_only=True)
            self.assertNotIn(old_failure["id"], [row["id"] for row in current_actions])
            self.assertIn(new_failure, current_actions)
            self.assertIn(("#705 / PR #5", "머지 감지"), [event(row) for row in current_actions])

    def test_legacy_schema_migrates_without_losing_original(self):
        path = self.path.with_name("legacy.sqlite")
        with closing(sqlite3.connect(path)) as connection:
            connection.executescript("""
                CREATE TABLE messages (
                    id TEXT PRIMARY KEY, sender TEXT NOT NULL, recipient TEXT NOT NULL,
                    body TEXT NOT NULL, task_key TEXT, state TEXT NOT NULL DEFAULT 'pending',
                    transport TEXT NOT NULL DEFAULT 'pending', error TEXT,
                    created REAL NOT NULL, updated REAL NOT NULL);
                INSERT INTO messages VALUES ('old','S1','supervisor','이전 원문',NULL,
                    'received','live_accepted',NULL,1,2);
            """)
            connection.execute("""CREATE TABLE members (
                role TEXT PRIMARY KEY, thread TEXT UNIQUE, generation INTEGER NOT NULL,
                token TEXT, heartbeat REAL, cwd TEXT NOT NULL)""")
            connection.execute("INSERT INTO members VALUES('supervisor',?,1,NULL,NULL,?)",
                               (self.owner, str(self.path.parent)))
            connection.commit()
        before = path.read_bytes()
        self.assertIn("등록된 Cloud 슬롯 요약 확인 불가", self.slot_status(path=path))
        self.assertEqual(before, path.read_bytes())
        with closing(codex_team.Team(path)) as migrated:
            migrated.join("supervisor", self.owner, self.path.parent)
            row, = migrated.inbox("supervisor", self.owner)
            self.assertEqual(("이전 원문", "received", "live_accepted", None),
                             (row["body"], row["state"], row["transport"], row["read_at"]))
