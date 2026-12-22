"""합성 자료로 Cloud 환경을 선택하고 검증하는 경계를 확인한다."""

import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from codex_cloud_environment import (
    PLUGINS, PLUGIN_CHECKS, candidates, checked_plugins, mask, preference_entries, preferences,
    rank_catalog, unconfirmed_preference, valid_env,
)
from codex_cloud_result import REPO
from codex_cloud_session import exec_args, new_cloud_args


class CloudDiscoveryTest(unittest.TestCase):
    def test_scoped_id_is_selected_as_a_single_opaque_argument(self):
        env = "fixture-workspace~fixture-config"
        self.assertTrue(valid_env(env))
        self.assertNotIn(env, mask(env))
        with patch("codex_cloud_session.check_cli", return_value="codex"):
            args = exec_args(output="last.txt", environment=env)
        self.assertEqual(args[args.index("--env") + 1], env)
        for unsafe in ("-option", "workspace~-option", "workspace~configuration~extra",
                       "workspace~", "~configuration", "not valid", "a\n", "a" * 161):
            with self.subTest(unsafe=unsafe):
                self.assertFalse(valid_env(unsafe))
                with self.assertRaises(ValueError):
                    new_cloud_args("codex", ("exec",), unsafe)

    def test_exact_preference_without_current_account_is_unconfirmed_only(self):
        with tempfile.TemporaryDirectory() as directory:
            home = Path(directory)
            project = home / "current"
            elsewhere = home / "elsewhere"
            def path_key(path):
                key = str(path.resolve())
                return key.lower() if os.name == "nt" else key
            cfg = home / "config.toml"
            setup = (
                f"[tui.default_cloud_environments.{json.dumps(path_key(project))}]\n"
                '"chatgpt:test-account" = "fixture-ws~fixture-cfg"\n'
            )
            cfg.write_text(setup + f"[tui.default_cloud_environments.{json.dumps(path_key(elsewhere))}]\n"
                           '"chatgpt:other-account" = "different"\n', encoding="utf-8")
            first, scope = unconfirmed_preference(home, project)
            self.assertEqual((first, scope), ("fixture-ws~fixture-cfg", "unconfirmed_account"))
            self.assertEqual(preferences(home, project), (None, "account_scope_required"))
            self.assertEqual(preferences(home, project, "chatgpt:other-account"), (None, "no_exact_account"))
            self.assertEqual(preferences(home, project, "chatgpt:test-account"), (first, "saved_preference"))
            self.assertEqual(candidates(None, None, unconfirmed_preference=first), [
                {"id": first, "sources": ["unconfirmed_account"], "access": "NOT VERIFIED"},
            ])
            cfg.write_text(setup + '"chatgpt:second-account" = "second"\n', encoding="utf-8")
            self.assertEqual(unconfirmed_preference(home, project), (None, "account_scope_required"))
            self.assertEqual(preference_entries(home, elsewhere), ({}, "no_exact_project"))

    def test_observed_matching_published_repo_ranks_before_name_only(self):
        rows = [
            {"id": "first", "name": "commerce-foundry", "workspace": "work-a"},
            {"id": "second", "name": "commerce-foundry", "workspace": "work-b", "repo": REPO, "status": "published"},
            {"id": "third", "name": "commerce-foundry", "workspace": "work-a",
             "repo": "example/unrelated", "status": "published"},
            {"id": None, "name": "Default environment", "is_default": True},
        ]
        ranked = rank_catalog(rows)
        self.assertEqual([row["id"] for row in ranked], ["second", "first", None, "third"])
        self.assertEqual([row["recommended"] for row in ranked], [True, False, False, False])
        self.assertEqual(ranked[0]["access"], "NOT VERIFIED")
        self.assertEqual({row["workspace"] for row in ranked if row["name"] == "commerce-foundry"},
                         {"work-a", "work-b"})
        scoped = rank_catalog(rows, {"repo": REPO, "environment": "first", "workspace": "work-a"})
        self.assertEqual(scoped[0]["id"], "first")
        self.assertEqual(next(row["workspace_match"] for row in scoped if row["id"] == "second"), "MISMATCH")

    def test_ambiguous_equal_names_are_preserved_without_approval(self):
        rows = [{"id": value, "name": "commerce-foundry", "workspace": value, "repo": REPO, "status": "published"}
                for value in ("first", "second")]
        ranked = rank_catalog(rows)
        self.assertTrue(all(row["recommended"] for row in ranked))
        found = candidates(None, None, catalog=rows)
        self.assertEqual(len(found), 2)
        self.assertTrue(all(row["sources"] == ["official_ui_observation"] for row in found))
        self.assertTrue(all(not row["project_default"] for row in found))
        with self.assertRaises(ValueError):
            rank_catalog([rows[0], rows[0]])

    def test_plugin_installation_alone_is_not_hosted_function_evidence(self):
        result = {name: {"installed": "PASS", "hosted": "NOT VERIFIED", "hook": "N/A", "evidence": "fixture"}
                  for name in PLUGINS}
        self.assertEqual(checked_plugins(result), result)
        target = result["context7"]
        target["checks"] = {"install": "PASS"}
        self.assertEqual(set(checked_plugins(result)["context7"]["checks"]), set(PLUGIN_CHECKS))
        self.assertEqual(checked_plugins(result)["context7"]["checks"]["tool_call"], "NOT VERIFIED")
        target["hosted"] = "PASS"
        with self.assertRaises(ValueError):
            checked_plugins(result)
        target["checks"].update(tool_call="PASS", function="PASS")
        self.assertEqual(checked_plugins(result)["context7"]["hosted"], "PASS")


if __name__ == "__main__":
    unittest.main()
