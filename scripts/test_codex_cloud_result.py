from contextlib import closing
import hashlib
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch
from uuid import uuid4

from codex_cloud_result import REPO, preflight
from codex_cloud_result_import import import_patch, recorded_result, result_lock
from codex_cloud_task_state import CloudTaskLedger
from codex_team import Team

PATCH = b"diff --git a/owned.txt b/owned.txt\n--- a/owned.txt\n+++ b/owned.txt\n@@ -1 +1 @@\n-before\n+after\n"


class CloudResultTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        root = Path(temp.name)
        self.repo, self.worktree = root / "root", root / "worker"
        self.repo.mkdir()
        self.git("init", "-q")
        self.git("remote", "add", "origin", "https://github.com/8llow8llowMe/commerce-foundry.git")
        (self.repo / "owned.txt").write_bytes(b"before\n")
        (self.repo / "protected.txt").write_bytes(b"before\n")
        self.git("add", "--", "owned.txt", "protected.txt")
        self.git("-c", "user.name=Fixture", "-c", "user.email=fixture@example.com", "commit", "-qm", "base")
        self.base = self.git("rev-parse", "HEAD").strip()
        self.git("worktree", "add", "--detach", str(self.worktree), self.base)

    def git(self, *args, cwd=None):
        return subprocess.check_output(["git", "-C", str(cwd or self.repo), *args],
                                       encoding="utf-8", stderr=subprocess.PIPE)

    def inspect(self, patch=PATCH, paths=("owned.txt",), base=None, target=None):
        return preflight(self.repo, target or self.worktree, base or self.base, "task_example", patch, paths)

    def receipt(self, content):
        record = {"branch": "feature/infra/1016-cloud-result-import", "base_sha": self.base,
                  "thread_id": str(uuid4())}
        evidence = {"repo": REPO, "branch": record["branch"], "base_sha": self.base,
                    "session_id": record["thread_id"], "patch_sha256": hashlib.sha256(content).hexdigest()}
        return record, evidence

    def test_exact_patch_returns_hash_without_touching_index_or_files(self):
        before = self.git("rev-parse", "--git-path", "index", cwd=self.worktree).strip()
        index = Path(before)
        data = index.read_bytes()
        owned_before = (self.worktree / "owned.txt").read_bytes()
        first = self.inspect()
        self.assertEqual("READY", first["state"])
        self.assertEqual(["owned.txt"], first["paths"])
        self.assertEqual(first, self.inspect())
        self.assertEqual(owned_before, (self.worktree / "owned.txt").read_bytes())
        self.assertEqual(data, index.read_bytes())

    def test_reverse_only_is_already_present(self):
        flipped = PATCH.replace(b"-before\n+after", b"-after\n+before")
        self.assertEqual("ALREADY_PRESENT", self.inspect(flipped)["state"])

    def test_conflicting_patch_is_not_ready(self):
        conflict = PATCH.replace(b"-before", b"-other")
        self.assertEqual("CONFLICT", self.inspect(conflict)["state"])

    def test_nonowned_path_is_rejected(self):
        outside = PATCH.replace(b"owned.txt", b"protected.txt")
        with self.assertRaisesRegex(ValueError, "소유 범위"):
            self.inspect(outside)
        with self.assertRaisesRegex(ValueError, "상대 경로"):
            self.inspect(paths=("../owned.txt",))

    def test_dirty_wrong_base_origin_and_primary_checkout_are_rejected(self):
        with self.assertRaisesRegex(ValueError, "기준 SHA"):
            self.inspect(base="a" * 40)
        with self.assertRaisesRegex(ValueError, "별도 워크트리"):
            self.inspect(target=self.repo)
        (self.worktree / "untracked.txt").write_bytes(b"local")
        with self.assertRaisesRegex(ValueError, "미추적 변경"):
            self.inspect()
        self.git("remote", "set-url", "origin", "https://github.com/other/repo.git")
        with self.assertRaisesRegex(ValueError, "원격 저장소"):
            self.inspect()


    def test_alternate_index_environment_cannot_hide_staged_change(self):
        index = Path(self.git("rev-parse", "--git-path", "index", cwd=self.worktree).strip())
        saved_index = self.worktree.parent / "saved-index"
        saved_index.write_bytes(index.read_bytes())
        file = self.worktree / "owned.txt"
        before = file.read_bytes()
        file.write_bytes(b"staged\n")
        self.git("add", "--", "owned.txt", cwd=self.worktree)
        file.write_bytes(before)
        with patch.dict(os.environ, GIT_INDEX_FILE=str(saved_index)):
            with self.assertRaisesRegex(ValueError, "미추적 변경"):
                self.inspect()

    def test_import_stages_exact_patch_in_detached_worktree_and_retry_is_read_only(self):
        added = (b"diff --git a/new.txt b/new.txt\nnew file mode 100644\n"
                 b"--- /dev/null\n+++ b/new.txt\n@@ -0,0 +1 @@\n+new\n")
        content = PATCH + added
        record, evidence = self.receipt(content)
        args = (self.repo, self.worktree, record, evidence, content, ("owned.txt", "new.txt"))
        result = import_patch(*args)
        self.assertEqual(("APPLIED", ["new.txt", "owned.txt"]), (result["state"], result["paths"]))
        self.assertEqual("after\n", (self.worktree / "owned.txt").read_text(encoding="utf-8"))
        self.assertEqual("new\n", (self.worktree / "new.txt").read_text(encoding="utf-8"))
        self.assertEqual("before\n", (self.repo / "owned.txt").read_text(encoding="utf-8"))
        self.assertEqual(self.base, self.git("rev-parse", "HEAD", cwd=self.worktree).strip())
        self.assertEqual("A  new.txt\nM  owned.txt", self.git("status", "--short", cwd=self.worktree).strip())
        index = Path(self.git("rev-parse", "--git-path", "index", cwd=self.worktree).strip())
        before = index.read_bytes()
        self.assertEqual("ALREADY_PRESENT", import_patch(*args)["state"])
        self.assertEqual(before, index.read_bytes())
        (self.worktree / "owned.txt").write_bytes(b"unsaved edits\n")
        with self.assertRaisesRegex(ValueError, "미추적 변경"):
            import_patch(*args)
        self.assertEqual(b"unsaved edits\n", (self.worktree / "owned.txt").read_bytes())

    def test_import_rejects_mismatched_source_or_digest_before_touching_target(self):
        record, evidence = self.receipt(PATCH)
        for field in evidence:
            with self.subTest(field=field), self.assertRaisesRegex(ValueError, "Cloud 결과의 세션"):
                import_patch(self.repo, self.worktree, record, {**evidence, field: "wrong"},
                             PATCH, ("owned.txt",))
        self.assertEqual("", self.git("status", "--short", cwd=self.worktree))

    def test_import_preserves_reviewed_whitespace_and_rejects_overlapping_import(self):
        self.git("config", "apply.whitespace", "fix")
        content = PATCH.replace(b"+after\n", b"+after  \n")
        record, evidence = self.receipt(content)
        args = (self.repo, self.worktree, record, evidence, content, ("owned.txt",))
        with result_lock(self.worktree):
            with self.assertRaisesRegex(ValueError, "다른 가져오기가 진행 중"):
                import_patch(*args)
        self.assertEqual("", self.git("status", "--short", cwd=self.worktree))
        self.assertEqual("APPLIED", import_patch(*args)["state"])
        staged = subprocess.check_output(["git", "-C", str(self.worktree), "show", ":owned.txt"])
        self.assertEqual(b"after  \n", staged)

    def test_import_stale_conflict_nonowned_and_attached_worktree_are_safe(self):
        content = PATCH.replace(b"-before", b"-other")
        record, evidence = self.receipt(content)
        result = import_patch(self.repo, self.worktree, record, evidence, content, ("owned.txt",))
        self.assertEqual("CONFLICT", result["state"])
        record, evidence = self.receipt(PATCH)
        with self.assertRaisesRegex(ValueError, "소유 범위"):
            import_patch(self.repo, self.worktree, record, evidence, PATCH, ("protected.txt",))
        self.git("switch", "-c", "test-attached", cwd=self.worktree)
        with self.assertRaisesRegex(ValueError, "detached"):
            import_patch(self.repo, self.worktree, record, evidence, PATCH, ("owned.txt",))
        with self.assertRaisesRegex(ValueError, "기준 SHA"):
            base = "a" * 40
            import_patch(self.repo, self.worktree, {**record, "base_sha": base},
                         {**evidence, "base_sha": base}, PATCH, ("owned.txt",))
        self.assertEqual("", self.git("status", "--short", cwd=self.worktree))

    def test_recorded_result_requires_supervisor_success_and_confirmed_interactive_session(self):
        path = self.worktree.parent / "team.sqlite"
        owner, worker = str(uuid4()), str(uuid4())
        record, _ = self.receipt(PATCH)
        with closing(Team(path)) as team:
            team.join("supervisor", owner, self.repo)
            team.join("S1", worker, self.repo)
            ledger = CloudTaskLedger(team, owner)
            ledger.reserve("attempt-legacy", 1017, "S2", self.base)
            ledger.observe("attempt-legacy", "SUCCEEDED", "task_legacy")
            ledger.reserve("attempt-interactive", 1016, "S1", self.base,
                           branch=record["branch"], environment="env-fixture")
        with closing(Team(path, readonly=True)) as team:
            for attempt in ("attempt-legacy", "attempt-interactive", "absent"):
                with self.assertRaisesRegex(ValueError, "성공과 세션 ID"):
                    recorded_result(team, owner, attempt)
            with self.assertRaisesRegex(ValueError, "소유자가 아닙니다"):
                recorded_result(team, worker, "attempt-interactive")
        with closing(Team(path)) as team:
            CloudTaskLedger(team, owner).observe("attempt-interactive", "SUCCEEDED", thread_id=record["thread_id"])
        before = path.read_bytes()
        with closing(Team(path, readonly=True)) as team:
            self.assertEqual({**record, "state": "SUCCEEDED"}, recorded_result(team, owner, "attempt-interactive"))
        self.assertEqual(before, path.read_bytes())
