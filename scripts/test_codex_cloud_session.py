from argparse import Namespace
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from codex_cloud_session import check_branch, check_cli, launch_args, require_terminal, resume_args


BASE = "a" * 40
BRANCH = "feature/infra/1013-cloud-worker-dispatch"
THREAD_ID = "01900000-0000-8000-8000-000000000001"


class CloudSessionTests(unittest.TestCase):
    def test_checkout_requires_exact_published_ref_in_expected_repo(self):
        ref = f"refs/heads/{BRANCH}"
        output = ["https://github.com/8llow8llowMe/commerce-foundry.git", BRANCH, BASE, f"{BASE}\t{ref}"]
        with patch("codex_cloud_session.git", side_effect=output) as git:
            check_branch(BRANCH, BASE)
            git.assert_called_with("ls-remote", "--exit-code", "origin", ref)
        with patch("codex_cloud_session.git", side_effect=[*output[:3], f"{'b' * 40}\t{ref}"]):
            with self.assertRaisesRegex(ValueError, "원격 전용 브랜치"):
                check_branch(BRANCH, BASE)
        with patch("codex_cloud_session.git", return_value="https://github.com/fork/commerce-foundry.git"):
            with self.assertRaisesRegex(ValueError, "공식 GitHub origin"):
                check_branch(BRANCH, BASE)

    def test_help_change_fails_before_dispatch(self):
        with (patch("codex_cloud_session.codex", return_value="codex"),
              patch("codex_cloud_session.inspect", return_value=("  --help\n          Use --cloud", None))):
            with self.assertRaisesRegex(ValueError, "플래그"):
                check_cli(options=("--cloud",))

    def test_non_interactive_call_is_rejected(self):
        with patch("codex_cloud_session.sys.stdin.isatty", return_value=False):
            with self.assertRaisesRegex(ValueError, "대화형 터미널"):
                require_terminal()

    def test_launch_passes_full_assignment_only_to_interactive_cloud(self):
        with TemporaryDirectory() as directory:
            message = Path(directory) / "handoff.txt"
            message.write_text("범위\n완료 기준", encoding="utf-8")
            args = Namespace(issue=1013, branch=BRANCH, base=BASE, env="environment-1",
                             attempt="cf-1013-a", slot="S1", message_file=message)
            with (patch("codex_cloud_session.require_terminal"),
                  patch("codex_cloud_session.check_cli", return_value="codex"),
                  patch("codex_cloud_session.check_branch") as checkout):
                command = launch_args(args)
                checkout.assert_called_once_with(BRANCH, BASE)
                args.env = None
                default = launch_args(args)
        self.assertEqual(["codex", "--no-daemon", "--cloud", "--env", "environment-1", "--"], command[:-1])
        self.assertEqual(["codex", "--no-daemon", "--cloud", "--"], default[:-1])
        self.assertIn(f"배정 기준 SHA: {BASE}", command[-1])
        self.assertIn("범위\n완료 기준", command[-1])
        self.assertIn("전문을 확인했다는 응답의 첫 비어 있지 않은 줄", command[-1])
        self.assertIn("\n배정 전문 수신 확인: cf-1013-a\n", command[-1])
        self.assertTrue(command[-1].endswith("배정 전문 수신 표식: cf-1013-a"))

    def test_resume_uses_explicit_full_cloud_session_id(self):
        with (patch("codex_cloud_session.require_terminal"),
              patch("codex_cloud_session.check_cli", return_value="codex")):
            self.assertEqual(["codex", "resume", "--no-daemon", "--cloud", THREAD_ID], resume_args(THREAD_ID))
            with self.assertRaisesRegex(ValueError, "전체 ID"):
                resume_args("short-id")
