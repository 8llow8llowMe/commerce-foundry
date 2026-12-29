"""합성 Cloud 이벤트와 예약 장부를 사용하는 환경 전환 회귀 시험."""

from contextlib import closing, redirect_stdout
from io import StringIO
import json
import os
import sys
from pathlib import Path
from tempfile import TemporaryDirectory
from types import SimpleNamespace
import unittest
from unittest.mock import patch
from uuid import uuid4

from codex_cloud_dispatch import apply_plan, plan, run_slot
from codex_cloud_environment import (
    PLUGINS, candidates, codex_home, gate_worker, identity, operations, preferences, profile, put_operation, put_profile,
    read_db, slot_busy, table_exists, update, workers,
)
from codex_cloud_reconcile import reconcile_merged_assignment, verified_merge
from codex_cloud_result import REPO
from codex_cloud_session import RECEIPT_PREFIX, USAGE_FIELDS, WORKSPACE_BLOCK_PREFIX, exec_args
from codex_cloud_supervisor import (
    approve, attest, captured_session, main, preference_snapshot, probe_prompt, provision, reject_probe, selected_preference,
)
from codex_team import Team
from codex_team_assignments import cloud_assignment_conflicts, dispatch_key as key, local_assignment_conflicts


THREAD = "01900000-0000-8000-8000-000000000001"
OLD_THREAD = "01900000-0000-8000-8000-000000000002"
ENV = "fixture-cloud-environment"
ORIGIN = f"https://github.com/{REPO}.git"
JOB = {"slot": "S1", "issue": 101, "branch": "test/infra/101-cloud", "scope": "합성 작업"}
PROOFS = {name: dict(installed="PASS", hosted="PASS", hook="N/A", evidence="합성 근거") for name in PLUGINS}


def write(path, value):
    path.write_text(json.dumps(value, ensure_ascii=False), encoding="utf-8")


class SupervisorEnvironmentTest(unittest.TestCase):
    def setUp(self):
        tmp = TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.db_path = self.root / "team.sqlite"
        self.team = Team(self.db_path)
        self.addCleanup(self.team.db.close)
        self.actor = str(uuid4())
        self.team.join("supervisor", self.actor, self.root)
        self.runtime = self.root / "runtime"
        self.runtime.mkdir()
        self.queue = {"slots": {"S1": OLD_THREAD}, "queue": [JOB]}
        self.state = {"sent": [], "active": {}, "held": {}}
        self.set_runtime()
        self.artifacts = self.root / "cloud-environment-runs"

    def set_runtime(self):
        write(self.runtime / "cloud-slot-queue.json", self.queue)
        write(self.runtime / "cloud-slot-state.json", self.state)
        write(self.runtime / "cloud-supervisor-pr-jobs.json", {"since": "2026-12-01T00:00:00Z",
                                                               "branches": {}, "cloud": {}})

    def approve(self, **settings):
        args = SimpleNamespace(env=ENV, user_scope=None, candidate=None, runtime_dir=self.runtime,
                               name="합성 Cloud", revision="r1", marker="commerce-foundry", slots=2,
                               model=None, effort=None, policy="warn", required=None, republish=False)
        vars(args).update(settings)
        with update(self.team, self.actor) as db, patch("codex_cloud_supervisor.preferences",
                                                       return_value=(None, "missing")):
            return approve(db, args, self.root)

    def launch(self, name="probe-r1", slot="S1", idle=False, return_code=0):
        def fake_exec(command, prompt, stdout, stderr, **kwargs):
            self.assertEqual(ENV, command[command.index("--env") + 1])
            self.assertIn("검증".encode("utf-8"), prompt)
            message = prompt.decode("utf-8")
            self.assertIn("파일 읽기·쓰기(생성)·수정·삭제와 git fetch origin", message.splitlines()[1])
            if return_code is not None:
                result = ["thread.started", "turn.started", "turn.completed"]
                stdout.write_text("\n".join(json.dumps(dict(type=kind, **(
                    {"thread_id": THREAD} if i == 0 else {}))) for i, kind in enumerate(result)), encoding="utf-8")
                (stdout.parent / "response.txt").write_text(name, encoding="utf-8")
            return return_code
        with patch("codex_cloud_session.check_cli", return_value="mock.exe"), patch(
            "codex_cloud_supervisor.run_exec", side_effect=fake_exec,
        ):
            return provision(self.team, self.actor, SimpleNamespace(key=name, slot=slot,
                             idle_confirmed=idle, timeout=5), self.root, self.artifacts)

    def attest(self, name="probe-r1", idle=True, recovered=False, slot=None, **fields):
        path = self.root / "evidence.json"
        data = dict(thread=THREAD, origin=ORIGIN, model="gpt-6.2-sol", effort="high",
                    status_evidence="합성 /status 관측", revision="r1", marker="commerce-foundry", plugins=PROOFS)
        with update(self.team, self.actor) as db:
            expected = operations(db).get(name, {}).get("expected_title")
            if expected:
                data.update(title=expected, title_evidence="합성 Cloud 화면 관측")
            data.update(fields)
            write(path, data)
            return attest(db, SimpleNamespace(key=name, slot=slot, evidence_file=path,
                                              idle_confirmed=idle, recovered=recovered), self.artifacts)

    def test_home_respects_override_and_default(self):
        self.assertEqual(self.root.resolve(), codex_home({"CODEX_HOME": str(self.root)}))
        self.assertEqual((Path.home() / ".codex").resolve(), codex_home({}))

    def test_preferences_require_exact_project_and_account(self):
        project_key = str(self.root.resolve())
        if os.name == "nt":
            project_key = project_key.lower()
        (self.root / "config.toml").write_text(
            f"[tui.default_cloud_environments.{json.dumps(project_key)}]\n"
            '"chatgpt:one" = "first-env"\n"chatgpt:two" = "second-env"\n'
            '[tui.default_cloud_environments.other]\n"chatgpt:one" = "other-env"\n',
            encoding="utf-8",
        )
        self.assertEqual(("first-env", "saved_preference"), preferences(self.root, self.root, "chatgpt:one"))
        self.assertEqual((None, "account_scope_required"), preferences(self.root, self.root))
        self.assertEqual((None, "no_exact_account"), preferences(self.root, self.root, "chatgpt:unknown"))
        self.assertEqual((None, "no_exact_project"), preferences(self.root, self.root / "other", "chatgpt:one"))

    def test_official_picker_delta_requires_one_local_change_and_explicit_approval(self):
        baseline = self.root / "baseline.json"
        with patch("codex_cloud_supervisor.linked_project", return_value=self.root):
            with patch("codex_cloud_supervisor.preference_entries", return_value=({"chatgpt:other": "old"}, "exact_project")):
                before, _ = preference_snapshot(self.root)
            write(baseline, before)
            self.assertNotIn("chatgpt:other", baseline.read_text(encoding="utf-8"))
            with patch("codex_cloud_supervisor.preference_entries", return_value=(
                {"chatgpt:other": "old", "chatgpt:current": ENV}, "exact_project",
            )):
                self.assertEqual(ENV, selected_preference(self.root, baseline))
            with patch("codex_cloud_supervisor.preference_entries", return_value=(
                {"chatgpt:other": "new", "chatgpt:current": ENV}, "exact_project",
            )), self.assertRaisesRegex(ValueError, "한 개"):
                selected_preference(self.root, baseline)

    def test_first_status_does_not_write_or_submit(self):
        with (
            patch("codex_cloud_supervisor.state_path", return_value=self.db_path),
            patch("codex_cloud_supervisor.git", side_effect=[ORIGIN, str(self.root), str(self.root / ".git"), "develop"]),
            patch("codex_cloud_supervisor.preferences", return_value=(None, "no_exact_project")),
            patch("codex_cloud_supervisor.open_prs", return_value=[]),
            patch("codex_cloud_supervisor.scheduled_tasks", return_value=[]),
            patch("codex_cloud_supervisor.codex", side_effect=ValueError),
            patch("codex_cloud_supervisor.run_exec") as remote, redirect_stdout(StringIO()) as output,
        ):
            main(["--runtime-dir", str(self.runtime)])
        remote.assert_not_called()
        data = json.loads(output.getvalue())
        self.assertEqual("environment select", data["recommendation"])
        self.assertEqual("blocked", data["slots"]["S1"]["eligibility"])
        self.assertFalse(table_exists(self.team.db, "cloud_supervisor_profile"))

    def test_candidates_keep_approval_history_distinct_from_access(self):
        self.approve()
        with read_db(self.db_path) as db:
            current = profile(db)
            result = candidates(db, current, preferred="codex-env", configured="user-env")
        self.assertEqual([ENV, "user-env", "codex-env"], [item["id"] for item in result])
        self.assertTrue(all(item["access"] == "NOT VERIFIED" for item in result))

    def test_native_creation_and_resume_arguments(self):
        with patch("codex_cloud_session.check_cli", return_value="codex"):
            new = exec_args(environment=ENV, output="result", model="gpt-6.2-sol")
            reuse = exec_args(thread=THREAD, output="result")
            with self.assertRaises(ValueError):
                exec_args(thread=THREAD, output="result", environment=ENV)
        self.assertEqual(["codex", "exec", "--cloud", "--env", ENV, "--model", "gpt-6.2-sol",
                          "--json", "-o", "result", "-"], new)
        self.assertEqual(["codex", "exec", "resume", "--cloud", "--json", "-o", "result", THREAD, "-"], reuse)

    def test_provision_uses_korean_creation_date_for_full_probe_and_replacement(self):
        self.approve(slots=10)
        with patch("codex_cloud_supervisor.utc_now", return_value="2026-12-28T14:59:59+00:00"):
            first = self.launch()
        self.assertEqual("Commerce Foundry S1 - 20261228", first["expected_title"])
        self.assertEqual(first["expected_title"], (self.artifacts / "probe-r1" / "message.txt")
                         .read_text(encoding="utf-8").splitlines()[0])
        with patch("codex_cloud_supervisor.utc_now", return_value="2026-12-28T15:00:00+00:00"):
            self.attest()
            self.queue["slots"]["S10"] = "01900000-0000-8000-8000-000000000010"
            self.set_runtime()
            replacement = self.launch(name="replacement", slot="S10", idle=True)
        self.assertEqual("Commerce Foundry S1 - 20261228", workers(self.team.db)["S1"]["title"])
        self.assertEqual("Commerce Foundry S10 - 20261229", replacement["expected_title"])
        self.assertFalse(operations(self.team.db)["replacement"]["full"])
        self.assertEqual(replacement["expected_title"], operations(self.team.db)["replacement"]["expected_title"])

    def test_new_title_needs_official_evidence_for_same_session(self):
        self.approve()
        expected = self.launch()["expected_title"]
        for fields in (
            {"title": None},
            {"title": "Commerce Foundry S1"},
            {"title_evidence": "  "},
        ):
            with self.subTest(fields=fields), self.assertRaisesRegex(ValueError, expected):
                self.attest(**fields)
        with self.assertRaisesRegex(ValueError, "검증 키"):
            self.attest(name=None, slot="S1", environment=ENV, environment_evidence="합성 환경")
        with self.assertRaisesRegex(ValueError, "UUID"):
            self.attest(recovered=True, thread=OLD_THREAD)
        self.assertEqual("UNKNOWN", operations(self.team.db)["probe-r1"]["state"])
        self.assertNotIn("S1", workers(self.team.db))
        self.attest(recovered=True, environment=ENV, environment_evidence="합성 환경")
        worker = workers(self.team.db)["S1"]
        self.assertEqual(expected, worker["title"])
        self.assertEqual("합성 Cloud 화면 관측", worker["title_evidence"])

    def test_legacy_launch_can_keep_its_existing_title(self):
        self.approve()
        self.launch()
        with update(self.team, self.actor) as db:
            record = operations(db)["probe-r1"]
            del record["expected_title"]
            put_operation(db, "probe-r1", record)
        self.attest(title="기존 Cloud 제목")
        self.assertEqual("기존 Cloud 제목", workers(self.team.db)["S1"]["title"])

    def test_takeover_reuses_profile_without_resetting_slot_or_history(self):
        self.approve()
        self.launch()
        self.attest()
        successor = str(uuid4())
        self.team.join("supervisor", successor, self.root, takeover=True)
        with update(self.team, successor) as db:
            self.assertEqual(ENV, profile(db)["environment"])
            self.assertEqual(THREAD, workers(db)["S1"]["thread"])
        self.assertEqual(OLD_THREAD, json.loads((self.runtime / "cloud-slot-queue.json").read_text())["slots"]["S1"])
        with self.assertRaises(ValueError), update(self.team, self.actor):
            pass

    def test_full_probe_preserves_busy_slot_and_can_bind_after_completion(self):
        self.approve()
        self.state["active"] = {"S1": {"key": key(JOB), "issue": 101, "branch": JOB["branch"]}}
        self.set_runtime()
        self.launch()
        self.assertIsNone(self.attest()["slot"])
        self.assertEqual({}, workers(self.team.db))
        self.assertTrue(profile(self.team.db)["validated"])
        self.state["active"] = {}
        self.set_runtime()
        self.assertEqual("S1", self.attest()["slot"])

    def test_probe_requires_expected_model_revision_and_capture(self):
        self.approve()
        self.launch()
        with self.assertRaisesRegex(ValueError, "추론"):
            self.attest(effort="medium")
        with self.assertRaisesRegex(ValueError, "구성"):
            self.attest(revision="old")
        with self.assertRaisesRegex(ValueError, "UUID"):
            self.attest(thread=OLD_THREAD)
        self.assertEqual("UNKNOWN", operations(self.team.db)["probe-r1"]["state"])

    def test_timeout_reserves_and_does_not_create_another_session(self):
        self.approve()
        self.assertIsNone(self.launch(return_code=None)["exit_code"])
        with self.assertRaisesRegex(ValueError, "이전 Cloud 생성"):
            self.launch("probe-other", "S2")
        self.assertEqual("UNKNOWN", operations(self.team.db)["probe-r1"]["state"])

    def test_publish_invalidates_previous_verification_even_under_same_id(self):
        self.approve()
        self.launch()
        self.attest()
        self.approve(revision="r2", republish=True)
        current = profile(self.team.db)
        worker = workers(self.team.db)["S1"]
        self.assertFalse(current["validated"])
        self.assertEqual({}, current["plugins"])
        self.assertNotEqual(identity(current), tuple(worker["identity"]))
        with self.assertRaisesRegex(ValueError, "전체 검증"):
            gate_worker(current, worker, {}, "S1")
        self.assertEqual([], plan(self.team.db, current, self.runtime, (set(), {101}, set(), set()))[2])

    def test_hosted_plugin_policy_separates_install_and_hook_surfaces(self):
        self.approve()
        self.launch()
        limited = {**PROOFS, "context-mode": dict(installed="PASS", hosted="NOT VERIFIED",
                                                   hook="UNSUPPORTED", evidence="VM doctor 통과")}
        self.attest(plugins=limited)
        current = profile(self.team.db)
        worker = workers(self.team.db)["S1"]
        self.assertEqual(["context-mode"], gate_worker(current, worker, {}, "S1"))
        with self.assertRaisesRegex(ValueError, "배정 보류"):
            gate_worker({**current, "policy": "hold"}, worker, {}, "S1")

    def test_dispatch_only_plans_verified_idle_worker_and_preserves_dry_state(self):
        self.approve()
        self.launch()
        self.attest()
        current = profile(self.team.db)
        inputs = (set(), {101}, set(), set())
        self.assertEqual(THREAD, plan(self.team.db, current, self.runtime, inputs)[2][0][2])
        self.state["held"] = {"S1": "UNKNOWN"}
        self.set_runtime()
        self.assertEqual([], plan(self.team.db, current, self.runtime, inputs)[2])
        self.assertEqual(self.state, json.loads((self.runtime / "cloud-slot-state.json").read_text()))

    def test_running_and_held_issues_reserve_other_slots(self):
        self.approve()
        self.launch()
        self.attest()
        self.state["active"] = {"S1": {"key": key(JOB), "issue": 101, "branch": JOB["branch"]}}
        self.state["sent"] = [key(JOB)]
        self.set_runtime()
        self.assertTrue(cloud_assignment_conflicts(self.team.db, "S2", "101"))
        self.state["active"] = {}
        self.state["held"] = {"S1": "UNKNOWN"}
        self.queue["queue"].append({**JOB, "slot": "S2"})
        self.set_runtime()
        self.assertTrue(cloud_assignment_conflicts(self.team.db, "S2", "101"))
        current = profile(self.team.db)
        self.assertEqual([], plan(self.team.db, current, self.runtime, (set(), {101}, set(), set()))[2])

    def test_real_creation_can_be_closed_as_failed_verification(self):
        self.approve()
        self.launch()
        with update(self.team, self.actor) as db:
            reject_probe(db, SimpleNamespace(key="probe-r1", thread=None, evidence="모델이 정책과 다름"),
                         self.artifacts)
        self.assertEqual("VERIFICATION_FAILED", operations(self.team.db)["probe-r1"]["state"])
        self.assertFalse(profile(self.team.db)["validated"])
        self.assertEqual(0, self.launch("new-probe", "S2")["exit_code"])

    def test_republish_requires_changed_marker(self):
        self.approve()
        with self.assertRaisesRegex(ValueError, "CF_CLOUD_REVISION"):
            self.approve(republish=True)

    def test_observed_publication_change_also_requires_new_vm_marker(self):
        catalog = self.root / "catalog.json"
        observed = dict(id=ENV, name="합성 Cloud", repo=REPO, status="published", revision="build-one")
        write(catalog, [observed])
        self.approve(catalog_file=catalog)
        write(catalog, [{**observed, "revision": "build-two"}])
        with self.assertRaisesRegex(ValueError, "CF_CLOUD_REVISION"):
            self.approve(catalog_file=catalog)

    def test_full_and_light_probe_check_workspace_using_cloud_approval(self):
        self.approve()
        current = profile(self.team.db)
        title = "Commerce Foundry S1 - 20261229"
        full = probe_prompt("full-probe", current, full=True, title=title).decode("utf-8")
        light = probe_prompt("light-probe", current, full=False, title=title).decode("utf-8")
        self.assertIn("고유한 임시 파일 하나", full)
        self.assertIn("파일 생성·읽기·수정·삭제와 fetch 각각의 결과", full)
        self.assertIn("고유한 임시 파일 하나", light)
        self.assertIn("공식 승인·자동 심사 경로", light)
        self.assertNotIn("합성 로그로", light)

    def deliver_scheduled_worker_response(self, *, blocked=False):
        self.approve()
        self.launch()
        self.attest()
        ledger, config, plans = plan(self.team.db, profile(self.team.db), self.runtime, (set(), {101}, set(), set()))
        generation = self.team.member("supervisor")["generation"]
        apply_plan(self.runtime, ledger, config, plans, generation)
        task_key = key(JOB)
        results = self.runtime / "cloud-slot-results"
        message = f"{RECEIPT_PREFIX}{task_key}"
        if blocked:
            message += f"  \n{WORKSPACE_BLOCK_PREFIX}{task_key}  \n임시 파일 생성: 읽기 전용 파일 시스템"
        events = [
            {"type": "thread.started", "thread_id": THREAD},
            {"type": "turn.started"},
            {"type": "item.completed", "item": {"type": "agent_message", "id": "one",
                                                "text": message}},
            {"type": "turn.completed", "usage": dict.fromkeys(USAGE_FIELDS, 0)},
        ]
        child = (
            "from pathlib import Path; import sys; "
            f"Path({str(self.root / 'received.txt')!r}).write_bytes(sys.stdin.buffer.read()); "
            f"sys.stdout.buffer.write({(''.join(json.dumps(event, ensure_ascii=False) + chr(10) for event in events)).encode('utf-8')!r})"
        )
        command = [sys.executable, "-B", "-X", "utf8", "-c", child]
        with patch("codex_cloud_dispatch.state_path", return_value=self.db_path), patch(
            "codex_cloud_dispatch.exec_args", return_value=command,
        ) as build:
            run_slot(self.root, self.runtime.resolve(), "S1", task_key)
            run_slot(self.root, self.runtime.resolve(), "S1", task_key)
        build.assert_called_once_with(output=results.resolve() / (task_key + ".response.md"), thread=THREAD)
        return results, task_key

    def test_scheduled_worker_receives_exact_utf8_and_saves_receipt(self):
        results, task_key = self.deliver_scheduled_worker_response()
        received = (self.root / "received.txt").read_bytes()
        prompt = received.decode("utf-8")
        self.assertIn("합성 작업", prompt)
        self.assertIn("권한 — 배정 범위의 파일 읽기·쓰기(생성)·수정·삭제", prompt.splitlines()[1])
        self.assertIn("성공한 기록이 있으면 재사용하세요", prompt)
        self.assertIn("고유한 임시 파일 하나", prompt)
        self.assertIn("공식 승인·자동 심사 경로", prompt)
        self.assertIn("같은 턴에서 아래 작업을 시작하세요", prompt)
        self.assertIn(f"{WORKSPACE_BLOCK_PREFIX}{task_key}", prompt)
        self.assertEqual(received, (results / (task_key + ".prompt.md")).read_bytes())
        self.assertTrue(json.loads((results / (task_key + ".receipt.json")).read_text())["worker_receipt"])

    def test_blocked_workspace_retains_assignment_despite_successful_receipt_and_exit(self):
        results, task_key = self.deliver_scheduled_worker_response(blocked=True)
        self.assertTrue(json.loads((results / (task_key + ".receipt.json")).read_text())["worker_receipt"])
        result = json.loads((results / (task_key + ".json")).read_text())
        self.assertEqual(0, result["rc"])
        self.assertFalse(result["finished"])
        self.assertEqual("workspace_preflight", result["failure"])
        ledger, _, plans = plan(self.team.db, profile(self.team.db), self.runtime, (set(), {101}, set(), set()))
        self.assertEqual("Cloud 사전 확인 실패", ledger["held"]["S1"])
        self.assertFalse(plans)

    def test_merged_legacy_receipt_unblocks_only_the_exact_cloud_assignment(self):
        branch = "feature/be/220-sales-report-ai-summary"
        task = "20261203-220-sales-report-ai-summary"
        db = self.team.db
        db.execute("""INSERT INTO messages (id,sender,recipient,body,task_key,state,created,updated)
                      VALUES (?, 'supervisor', ?, ?, ?, 'started', 1, 1)""",
                   ("message-s1", "S1", f"전용 브랜치 {branch}.", task))
        db.execute("""INSERT INTO messages (id,sender,recipient,body,task_key,state,created,updated)
                      VALUES ('old-message', 'supervisor', 'S1', '이전 기록', ?, 'completed', 0, 0)""", (task,))
        self.assertTrue(slot_busy(db, "S1", self.state))
        with self.assertRaises(ValueError):
            reconcile_merged_assignment(db, "S1", task, 1024, "feature/be/220-another-task", "a"*40, 1)
        self.assertTrue(slot_busy(db, "S1", self.state))
        reconcile_merged_assignment(db, "S1", task, 1024, branch, "a"*40, 1)
        reconcile_merged_assignment(db, "S1", task, 1024, branch, "a"*40, 1)
        self.assertFalse(slot_busy(db, "S1", self.state))
        self.assertFalse(local_assignment_conflicts(db, "S1", 220, cloud=True))
        self.assertTrue(local_assignment_conflicts(db, "S1", 220))
        self.assertEqual("started", db.execute("SELECT state FROM messages WHERE id='message-s1'").fetchone()[0])
        self.assertTrue(slot_busy(db, "S1", {"active": {"S1": {}}}))

    def test_merged_pr_requires_matching_branch_history(self):
        branch = "feature/be/220-sales-report-ai-summary"
        sha = "a"*40
        pr = dict(number=1024, state="MERGED", baseRefName="develop", headRefName=branch,
                  headRefOid="b"*40, mergeCommit={"oid": sha}, isCrossRepository=False)
        with patch("codex_cloud_reconcile.subprocess.check_output", return_value=json.dumps(pr)), patch(
            "codex_cloud_reconcile.git", side_effect=["", f"{'c'*40}\trefs/heads/{branch}"]
        ) as git:
            with self.assertRaises(ValueError):
                verified_merge(1024)
            git.assert_any_call("merge-base", "--is-ancestor", sha, "origin/develop")
        pr["baseRefName"] = "main"
        with patch("codex_cloud_reconcile.subprocess.check_output", return_value=json.dumps(pr)), patch(
            "codex_cloud_reconcile.git"
        ) as git:
            with self.assertRaises(ValueError):
                verified_merge(1024)
            git.assert_not_called()

    def test_malformed_capture_never_confirms_creation(self):
        path = self.root / "invalid.jsonl"
        path.write_text('{"type":"turn.completed"}\n', encoding="utf-8")
        with self.assertRaises(ValueError):
            captured_session(path)


if __name__ == "__main__":
    unittest.main()
