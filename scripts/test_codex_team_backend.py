from contextlib import redirect_stderr, redirect_stdout
from io import StringIO
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import uuid

import codex_team as team_cli

from codex_team_backend import CAPABILITIES, message_backend, select_backend


class BackendSelectionTest(unittest.TestCase):
    def test_local_default_and_explicit_configuration_precedence(self):
        self.assertEqual("local", select_backend(None, None))
        self.assertEqual("cloud", select_backend(None, "cloud"))
        self.assertEqual("local", select_backend("local", "cloud"))
        with self.assertRaisesRegex(ValueError, "local 또는 cloud"):
            select_backend(None, "")

    def test_cloud_send_and_steering_never_fall_back_implicitly(self):
        self.assertFalse(CAPABILITIES["cloud"]["send"])
        self.assertFalse(CAPABILITIES["cloud"]["steer"])
        for live in (False, True):
            with self.subTest(live=live):
                with self.assertRaisesRegex(ValueError, "미지원"):
                    message_backend("cloud", live=live)
                self.assertEqual("local", message_backend("cloud", live=live, fallback_local=True))

    def test_local_uses_existing_route(self):
        self.assertEqual("local", message_backend("local"))
        self.assertEqual("local", message_backend("local", live=True))
        with self.assertRaisesRegex(ValueError, "Cloud 실행 방식"):
            message_backend("local", fallback_local=True)

    def test_capabilities_and_blocked_cloud_send_do_not_open_database(self):
        with (patch.dict(os.environ, {"CODEX_TEAM_BACKEND": "cloud"}),
              patch.object(team_cli, "state_path") as path,
              patch.object(team_cli.sys, "argv", ["team", "capabilities"]),
              redirect_stdout(StringIO()) as output):
            team_cli.main()
        self.assertEqual({"backend": "cloud", "send": False, "steer": False}, json.loads(output.getvalue()))
        path.assert_not_called()
        with (patch.dict(os.environ, {"CODEX_TEAM_BACKEND": "cloud"}),
              patch.object(team_cli, "state_path") as path,
              patch.object(team_cli.sys, "argv", ["team", "send", "S1", "--from-role", "supervisor",
                                                 "--live", "--message", "fixture"]),
              redirect_stderr(StringIO()) as error):
            with self.assertRaises(SystemExit) as result:
                team_cli.main()
        self.assertEqual(2, result.exception.code)
        self.assertIn("Cloud steer 미지원", error.getvalue())
        path.assert_not_called()

    def test_explicit_fallback_reuses_registered_local_role(self):
        with tempfile.TemporaryDirectory() as temp:
            db = Path(temp) / "team.sqlite"
            supervisor, worker = str(uuid.uuid4()), str(uuid.uuid4())
            with team_cli.closing(team_cli.Team(db)) as state:
                state.join("supervisor", supervisor, temp)
                state.join("S1", worker, temp)
            with (patch.dict(os.environ, {"CODEX_THREAD_ID": supervisor, "CODEX_TEAM_BACKEND": "cloud"}),
                  patch.object(team_cli, "state_path", return_value=db),
                  patch.object(team_cli.sys, "argv", ["team", "send", "S1", "--from-role", "supervisor",
                                                     "--fallback-local", "--message", "fixture"]),
                  patch.object(team_cli, "codex", return_value="fixture"),
                  patch.object(team_cli, "queue_message") as queue,
                  redirect_stderr(StringIO()) as error, redirect_stdout(StringIO())):
                team_cli.main()
            self.assertIn("명시적 Local 대체", error.getvalue())
            queue.assert_not_called()
            with team_cli.closing(team_cli.Team(db)) as state:
                row = state.inbox("S1", worker)[0]
                self.assertEqual("fixture", row["body"])
