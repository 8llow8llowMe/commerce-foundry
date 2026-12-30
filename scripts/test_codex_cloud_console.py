from contextlib import redirect_stdout
from io import StringIO
import os
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import Mock, patch

from codex_cloud_console import captured, main, read_list, read_session
from codex_win_pty import Console, W, run_in_pseudoconsole


TITLE = "Commerce Foundry S5 - 20261230"
THREAD = "01900000-0000-8000-8000-000000000001"
FAKE = """
import ctypes as C
from ctypes import wintypes as W
from pathlib import Path
import os
import sys

k = C.windll.kernel32
k.GetConsoleWindow.restype = W.HWND
u = C.windll.user32
u.IsWindowVisible.argtypes = [W.HWND]
assert os.isatty(0) and os.isatty(1)
assert not u.IsWindowVisible(k.GetConsoleWindow())

path = Path(sys.argv[1])
def footer():
    print("  GPT-6.2 Sol default · /workspace · " + path.read_text(encoding="utf-8"), flush=True)

footer()
for line in sys.stdin:
    line = line.strip()
    if line.startswith("/rename "):
        path.write_text(line.removeprefix("/rename "), encoding="utf-8")
        footer()
    elif line == "/status":
        print("  >_ Session status\\n  Server: Cloud\\n  Model: GPT-6.2 Sol (reasoning high)", flush=True)
"""


class CloudConsoleTest(unittest.TestCase):
    def test_rename_requires_reopened_title_on_same_cloud_uuid(self):
        with patch("codex_cloud_console.check_cli", return_value="codex.exe"), patch(
            "codex_cloud_console.captured", side_effect=[{"title": TITLE}, {"title": "old"}],
        ) as capture, self.assertRaisesRegex(ValueError, "같은 Cloud UUID"):
            main(["rename", THREAD, TITLE])

        first, second = capture.call_args_list
        self.assertEqual(first.args[0], second.args[0])
        self.assertEqual(THREAD, first.args[0][-1])
        self.assertEqual(TITLE, first.kwargs["title"])
        self.assertNotIn("title", second.kwargs)

    def test_cloud_uuid_validation_precedes_process_start(self):
        with patch("codex_cloud_console.check_cli") as check, self.assertRaisesRegex(ValueError, "전체 UUID"):
            main(["inspect", "--", "--cloud"])
        check.assert_not_called()

    def test_empty_rename_title_is_rejected(self):
        with patch("codex_cloud_console.check_cli") as check, self.assertRaisesRegex(ValueError, "제목 형식"):
            main(["rename", THREAD, ""])
        check.assert_not_called()

    def test_status_reads_fresh_panel_after_command(self):
        old_panel = "  >_ Session status\n  Server: Cloud\n  Model: Old model"
        prompt = f"{old_panel}\n  Sol default · /workspace · {TITLE}"
        new_panel = "  >_ Session status\n  Server: Cloud\n  Model: GPT-6.2 Sol (reasoning high)"
        console = Mock()
        console.screen.side_effect = [prompt, prompt, f"{prompt}\n› /status", f"{prompt}\n{new_panel}"]
        with patch("codex_cloud_console.sleep"):
            status = read_session(console, Mock(poll=Mock(return_value=None)), None, 1)

        self.assertEqual({"title": TITLE, "server": "Cloud", "model": "GPT-6.2 Sol (reasoning high)"}, status)
        console.send.assert_called_once_with("/status\r")

    def test_status_accepts_same_model_in_a_new_panel(self):
        panel = "  >_ Session status\n  Server: Cloud\n  Model: GPT-6.2 Sol (reasoning high)"
        prompt = f"{panel}\n  Sol default · /workspace"
        console = Mock()
        console.screen.side_effect = [prompt, prompt, f"{prompt}\n{panel}"]
        with patch("codex_cloud_console.sleep"):
            result = read_session(console, Mock(poll=Mock(return_value=None)), None, 1)
        self.assertEqual("GPT-6.2 Sol (reasoning high)", result["model"])

    def test_list_waits_until_cloud_rows_stabilize(self):
        partial = "  ☁ First │ details"
        complete = f"{partial}\n  ☁ Second │ details"
        console = Mock()
        console.screen.side_effect = [partial, complete, complete]
        with patch("codex_cloud_console.sleep"):
            result = read_list(console, Mock(poll=Mock(return_value=None)), 1)
        self.assertEqual({"count": 2, "lines": ["  ☁ First", "  ☁ Second"]}, result)

    def test_list_failure_prints_zero_count(self):
        output = StringIO()
        with patch("codex_cloud_console.check_cli"), patch(
            "codex_cloud_console.captured", side_effect=ValueError("목록 확인 실패"),
        ), redirect_stdout(output), self.assertRaisesRegex(ValueError, "목록 확인 실패"):
            main(["list"])
        self.assertEqual("CLOUD_SESSIONS_SHOWN=0\n", output.getvalue())

    @unittest.skipUnless(os.name == "nt", "Windows 가상 콘솔 검증")
    def test_windowless_terminal_reads_status_and_persists_title(self):
        with TemporaryDirectory() as folder:
            cwd = Path(folder)
            fake = cwd / "console_fixture.py"
            fake.write_text(FAKE, encoding="utf-8")
            title_file = cwd / "title.txt"
            title_file.write_text("old", encoding="utf-8")
            command = [sys.executable, "-X", "utf8", str(fake), str(title_file)]
            first = captured(command, cwd, title=TITLE, seconds=4)
            reopened = captured(command, cwd, seconds=4)
            self.assertEqual({"title": TITLE, "server": "Cloud", "model": "GPT-6.2 Sol (reasoning high)"}, first)
            self.assertEqual(first, reopened)

    @unittest.skipUnless(os.name == "nt", "Windows 가상 콘솔 검증")
    def test_windowless_process_timeout_closes_console_child(self):
        worker = (
            "import pathlib, subprocess, sys, time\n"
            "child = subprocess.Popen([sys.executable, '-c', 'import time; time.sleep(30)'])\n"
            "pathlib.Path(sys.argv[1]).write_text(str(child.pid), encoding='ascii')\n"
            "time.sleep(30)\n"
        )
        with TemporaryDirectory() as folder:
            child_pid = Path(folder) / "child.pid"
            with self.assertRaises(subprocess.TimeoutExpired):
                run_in_pseudoconsole([sys.executable, "-c", worker, str(child_pid)], Path(folder), 3)
            pid = int(child_pid.read_text(encoding="ascii"))

        api = Console()
        open_process = api.function("OpenProcess", W.HANDLE, W.DWORD, W.BOOL, W.DWORD)
        handle = open_process(0x00100000, False, pid)
        if handle:
            try:
                wait = api.function("WaitForSingleObject", W.DWORD, W.HANDLE, W.DWORD)
                self.assertEqual(0, wait(handle, 5000))
            finally:
                api.close(handle)


if __name__ == "__main__":
    unittest.main()
