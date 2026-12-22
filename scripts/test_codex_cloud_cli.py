from contextlib import redirect_stdout
from io import StringIO
import json
import subprocess
import unittest
from unittest.mock import patch

import codex_cloud_cli as preflight


def completed(stdout, code=0):
    return subprocess.CompletedProcess([], code, stdout)


def help_for(command, declarations=b""):
    return (
        b"Task prompt, account, environment and Task ID are inputs.\n"
        + f"Usage: codex cloud {command} [OPTIONS]\n".encode()
        + b"Options:\n"
        + declarations
        + b"  -h, --help\n          Print help\n"
    )


class CloudCLIPreflightTests(unittest.TestCase):
    def test_runs_only_fixed_version_and_help_argv(self):
        executable = "bin/codex.exe"

        def response(args, **kwargs):
            if args[1:] == ["--version"]:
                return completed(b"codex-cli 0.174.0\n")
            declarations = {
                "exec": b"      --env <ENV_ID>\n      --branch <BRANCH>\n",
                "list": b"  -e, --env <ENV_ID>\n      --json\n",
                "status": b"      --json-file <OUTPUT>\n          Examples: --env <ENV_ID>\n",
            }
            return completed(help_for(args[2], declarations.get(args[2], b"")))

        with (
            patch.object(preflight, "codex", return_value=executable) as resolve,
            patch.object(preflight.subprocess, "run", side_effect=response) as run,
        ):
            report = preflight.preflight()

        resolve.assert_called_once_with()
        self.assertEqual(
            [
                [executable, "--version"],
                *[[executable, "cloud", name, "--help"] for name in preflight.COMMANDS],
            ],
            [call.args[0] for call in run.call_args_list],
        )
        for call in run.call_args_list:
            self.assertEqual(subprocess.DEVNULL, call.kwargs["stdin"])
            self.assertEqual(subprocess.DEVNULL, call.kwargs["stderr"])
            self.assertEqual(preflight.TIMEOUT_SECONDS, call.kwargs["timeout"])
        self.assertEqual("local_version_and_help_only", report["scope"])
        self.assertEqual("0.174.0", report["version"]["value"])
        self.assertEqual(
            {"--env": True, "--branch": True, "--json": False},
            report["commands"]["exec"]["options"],
        )
        self.assertEqual(
            {"--env": True, "--branch": False, "--json": True},
            report["commands"]["list"]["options"],
        )
        self.assertEqual(
            dict.fromkeys(preflight.OPTIONS, False), report["commands"]["status"]["options"]
        )

    def test_rejects_wrong_command_missing_options_and_truncated_help(self):
        examples = (
            b"Usage: codex cloud exec [OPTIONS]\n--env <ENV_ID>\n",
            help_for("list", b"      --env <ENV_ID>\n"),
            b"Usage: codex cloud exec [OPTIONS]\nOptions:\n      --env <ENV_ID>\n",
            b"\xff",
        )
        for example in examples:
            with (
                self.subTest(example=example),
                patch.object(preflight.subprocess, "run", return_value=completed(example)),
            ):
                report = preflight.option_report("codex", "exec")
                self.assertEqual("unknown", report["state"])
                self.assertEqual("unrecognized_output", report["reason"])
                self.assertEqual(0, report["exit_code"])
                self.assertEqual(dict.fromkeys(preflight.OPTIONS), report["options"])

    def test_process_failure_and_resolution_errors_do_not_disclose_output(self):
        secret = "ENV-real-account / Task-real-id / prompt-to-run"
        example_calls = (
            (completed(secret.encode(), 13), None, "nonzero_exit", 13),
            (None, subprocess.TimeoutExpired(secret, 1, output=secret), "timeout", None),
            (None, OSError(secret), "process_start_failed", None),
        )
        for result, exception, reason, code in example_calls:
            with (
                self.subTest(reason=reason),
                patch.object(preflight.subprocess, "run", return_value=result, side_effect=exception),
            ):
                report = preflight.option_report("codex", "exec")
                self.assertEqual("unknown", report["state"])
                self.assertEqual(reason, report["reason"])
                self.assertEqual(code, report["exit_code"])
                self.assertNotIn(secret, json.dumps(report))
        with (
            patch.object(preflight, "codex", side_effect=ValueError(secret)),
            patch.object(preflight.subprocess, "run") as run,
        ):
            report = preflight.preflight()
        run.assert_not_called()
        self.assertEqual("executable_unavailable", report["version"]["reason"])
        self.assertTrue(all(check["state"] == "unknown" for check in report["commands"].values()))
        self.assertNotIn(secret, json.dumps(report))

    def test_version_rejects_free_form_data(self):
        for stdout in (b"account=actual codex-cli 0.174.0", b"codex-cli 0.174.0-private-token"):
            with (
                self.subTest(stdout=stdout),
                patch.object(preflight.subprocess, "run", return_value=completed(stdout)),
            ):
                self.assertEqual(
                    preflight.unknown("unrecognized_output", 0), preflight.version_report("codex")
                )

    def test_main_exits_nonzero_on_unknown_but_keeps_remaining_checks(self):
        def response(args, **kwargs):
            if args[1:] == ["--version"]:
                return completed(b"codex-cli 0.174.0-alpha.1\n")
            if args[2] == "exec":
                raise subprocess.TimeoutExpired(args, 10)
            return completed(help_for(args[2]))

        output = StringIO()
        with (
            patch.object(preflight, "codex", return_value="codex"),
            patch.object(preflight.subprocess, "run", side_effect=response) as run,
            patch("sys.argv", ["codex_cloud_cli.py", "--legacy"]),
            redirect_stdout(output),
        ):
            self.assertEqual(1, preflight.main())
        report = json.loads(output.getvalue())
        self.assertEqual(6, run.call_count)
        self.assertEqual("0.174.0-alpha.1", report["version"]["value"])
        self.assertEqual("timeout", report["commands"]["exec"]["reason"])
        self.assertEqual("confirmed", report["commands"]["apply"]["state"])


if __name__ == "__main__":
    unittest.main()
