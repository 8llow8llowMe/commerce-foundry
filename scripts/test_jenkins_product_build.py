"""Regression tests for the Jenkins product build's cgroup snapshots and exit status."""

import os
from pathlib import Path
import shutil
import subprocess
from tempfile import TemporaryDirectory
import unittest


BUILD_SCRIPT = Path(__file__).with_name("jenkins-product-build.sh")
CGROUP_EVENTS = "/sys/fs/cgroup/memory.events"
BEFORE = "low 0\nhigh 2\nmax 3\noom 5\noom_kill 2\noom_group_kill 0\n"
AFTER_OOM = "low 0\nhigh 4\nmax 7\noom 6\noom_kill 3\noom_group_kill 1\n"

GRADLE_STUB = """#!/bin/bash
set -euo pipefail
if [[ -f memory.events.after ]]; then
  cp memory.events.after memory.events
else
  rm -f memory.events
fi
exit {status}
"""


def bash_executable():
    if os.name == "nt" and (git := shutil.which("git")):
        # The Windows check uses Git for Windows. Its Bash does not require WSL.
        git_bash = Path(git).resolve().parent.parent / "bin" / "bash.exe"
        if git_bash.is_file():
            return str(git_bash)
    return "bash"


class JenkinsProductBuildTest(unittest.TestCase):
    def assert_build(self, before, after, status, expected_output):
        with TemporaryDirectory() as directory:
            workdir = Path(directory)
            script = BUILD_SCRIPT.read_text(encoding="utf-8")
            # Redirect only the path literal so Bash still runs the checked-in logic.
            self.assertEqual(script.count(CGROUP_EVENTS), 1)
            (workdir / BUILD_SCRIPT.name).write_text(
                script.replace(CGROUP_EVENTS, "memory.events"),
                encoding="utf-8",
                newline="\n",
            )
            for name, contents in (("memory.events", before), ("memory.events.after", after)):
                if contents is not None:
                    (workdir / name).write_text(contents, encoding="utf-8", newline="\n")
            (workdir / "gradlew").write_text(
                GRADLE_STUB.format(status=status), encoding="utf-8", newline="\n"
            )

            run = subprocess.run(
                [bash_executable(), "--noprofile", "--norc", f"./{BUILD_SCRIPT.name}"],
                cwd=workdir,
                env={**os.environ, "BASH_ENV": ""},
                capture_output=True,
                text=True,
                timeout=15,
            )

        self.assertEqual(run.returncode, status, run.stdout + run.stderr)
        self.assertEqual(run.stderr, "")
        self.assertEqual([line.rstrip() for line in run.stdout.splitlines()], expected_output)

    def test_failed_build_reports_increased_oom_counters(self):
        for status in (1, 137):
            with self.subTest(status=status):
                self.assert_build(BEFORE, AFTER_OOM, status, [
                    "Builder cgroup memory.events before: oom=5 oom_kill=2",
                    "Builder cgroup memory.events after: oom=6 oom_kill=3",
                ])

    def test_exit_137_can_have_unchanged_oom_counters(self):
        self.assert_build(BEFORE, BEFORE, 137, [
            "Builder cgroup memory.events before: oom=5 oom_kill=2",
            "Builder cgroup memory.events after: oom=5 oom_kill=2",
        ])

    def test_reports_unavailable_if_file_appears_during_the_build(self):
        self.assert_build(None, "oom 0\noom_kill 0\n", 23, [
            "Builder cgroup memory.events before: unavailable",
            "Builder cgroup memory.events after: oom=0 oom_kill=0",
        ])

    def test_reports_unavailable_if_file_disappears_during_the_build(self):
        self.assert_build(BEFORE, None, 23, [
            "Builder cgroup memory.events before: oom=5 oom_kill=2",
            "Builder cgroup memory.events after: unavailable",
        ])

    def test_reports_unavailable_if_neither_snapshot_exists(self):
        self.assert_build(None, None, 23, [
            "Builder cgroup memory.events before: unavailable",
            "Builder cgroup memory.events after: unavailable",
        ])

    def test_success_does_not_log_counters(self):
        self.assert_build(BEFORE, AFTER_OOM, 0, [])
