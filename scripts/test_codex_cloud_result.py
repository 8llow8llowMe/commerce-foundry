import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

from codex_cloud_result import preflight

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
