"""Check required order deployment inputs with Docker Compose config and synthetic values."""

import json
import os
from pathlib import Path
import re
import shutil
import subprocess
from tempfile import TemporaryDirectory
import unittest


ROOT = Path(__file__).resolve().parents[1]
COMPOSE = ROOT / "backend/service/order-service/docker-compose-order-service.yml"
STAGES = ("dev", "prod")
REQUIRED_ENVIRONMENT = (
    "EUREKA_HOST",
    "EUREKA_PASSWORD",
    "DB_URL",
    "SNOWFLAKE_DATACENTER_ID",
    "JWT_PUBLIC_KEY",
    "INTERNAL_JWT_SECRET",
)
# Compose interpolates both service definitions even when config selects only one.
# The external network's required input is covered in test_deploy_compose_scope.py.
REQUIRED_INPUTS = REQUIRED_ENVIRONMENT + (
    "DB_USERNAME",
    "DB_PASSWORD",
    "ORDER_SERVICE_PORT_DEV",
    "ORDER_SERVICE_PORT_PROD",
)
ROTATION_KEYS = ("JWT_PUBLIC_KEY_PREVIOUS", "INTERNAL_JWT_SECRET_PREVIOUS")


def fixture(stage):
    return {
        "EUREKA_HOST": f"discovery-{stage}.invalid",
        "EUREKA_PASSWORD": f"fixture-discovery-{stage}",
        "DB_URL": f"jdbc:postgresql://db-{stage}.invalid/fixture",
        "DB_USERNAME": f"fixture-db-user-{stage}",
        "DB_PASSWORD": f"fixture-db-password-{stage}",
        "SNOWFLAKE_DATACENTER_ID": "17" if stage == "dev" else "18",
        "JWT_PUBLIC_KEY": f"fixture-public-key-{stage}",
        "INTERNAL_JWT_SECRET": f"fixture-internal-key-{stage}",
        "JWT_PRIVATE_KEY": f"fixture-unrelated-private-key-{stage}",
        "ORDER_SERVICE_PORT_DEV": "18183",
        "ORDER_SERVICE_PORT_PROD": "18283",
        "COMMERCE_DOCKER_NETWORK": f"fixture-order-network-{stage}",
    }


class OrderDeployComposeInputsTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        docker = shutil.which("docker")
        if docker is None:
            raise unittest.SkipTest("Docker Compose v2 CLI is required")
        directory = TemporaryDirectory()
        cls.addClassCleanup(directory.cleanup)
        cls.scratch = Path(directory.name)
        config = cls.scratch / "docker-config"
        config.mkdir()
        cls.env = {
            name: os.environ[name]
            for name in ("PATH", "SystemRoot", "PATHEXT", "TEMP", "TMP")
            if name in os.environ
        }
        cls.env.update(DOCKER_CONFIG=str(config), DOCKER_HOST="tcp://127.0.0.1:1")
        cls.command = [docker, "compose"]
        version = cls.run_compose("version", "--short")
        if version.returncode != 0 or not version.stdout.strip().removeprefix("v").startswith("2."):
            raise unittest.SkipTest("Docker Compose v2 CLI could not be found in the isolated configuration")
        cls.compose_file = cls.scratch / COMPOSE.name
        cls.compose_file.write_bytes(COMPOSE.read_bytes())

    @classmethod
    def run_compose(cls, *args):
        return subprocess.run(
            [*cls.command, *args], cwd=cls.scratch, env=cls.env,
            capture_output=True, text=True, encoding="utf-8", timeout=20,
        )

    def config(self, stage, variables):
        env_file = self.scratch / "fixture.env"
        env_file.write_text(
            "".join(f"{key}={value}\n" for key, value in variables.items()),
            encoding="utf-8",
        )
        return self.run_compose(
            "--env-file", str(env_file), "-f", str(self.compose_file), "-p", f"fixture-order-{stage}",
            "config", "--no-env-resolution", "--format", "json", f"order-service-{stage}",
        )

    def service(self, stage, variables):
        rendered = self.config(stage, variables)
        self.assertEqual(0, rendered.returncode, f"Could not render order-service-{stage}: {rendered.stderr}")
        services = json.loads(rendered.stdout)["services"]
        self.assertEqual([f"order-service-{stage}"], list(services))
        return services[f"order-service-{stage}"]

    def test_selected_service_receives_stage_values_and_rotation_keys(self):
        for stage in STAGES:
            with self.subTest(stage=stage):
                variables = fixture(stage)
                variables.update({key: f"fixture-previous-{key.lower()}-{stage}" for key in ROTATION_KEYS})
                service = self.service(stage, variables)
                environment = service["environment"]
                expected = {key: variables[key] for key in REQUIRED_ENVIRONMENT + ROTATION_KEYS}
                expected["SPRING_PROFILES_ACTIVE"] = stage
                for key in ("DB_USERNAME", "DB_PASSWORD"):
                    target = f"ORDER_{key}" if stage == "dev" else key
                    expected[target] = variables[key]
                self.assertEqual(expected, {key: environment.get(key) for key in expected})
                self.assertNotIn("JWT_PRIVATE_KEY", environment)
                self.assertEqual(variables[f"ORDER_SERVICE_PORT_{stage.upper()}"], service["ports"][0]["published"])

    def test_rotation_keys_default_to_empty(self):
        for stage in STAGES:
            for supply_empty in (False, True):
                with self.subTest(stage=stage, supply_empty=supply_empty):
                    variables = fixture(stage)
                    if supply_empty:
                        variables.update(dict.fromkeys(ROTATION_KEYS, ""))
                    environment = self.service(stage, variables)["environment"]
                    self.assertEqual(["", ""], [environment.get(key) for key in ROTATION_KEYS])

    def test_missing_or_empty_required_input_rejects_config(self):
        for stage in STAGES:
            for key in REQUIRED_INPUTS:
                for supply_empty in (False, True):
                    with self.subTest(stage=stage, key=key, supply_empty=supply_empty):
                        variables = fixture(stage)
                        if supply_empty:
                            variables[key] = ""
                        else:
                            del variables[key]
                        result = self.config(stage, variables)
                        self.assertNotEqual(0, result.returncode)
                        self.assertRegex(result.stderr, rf"required variable {re.escape(key)}\b")
                        self.assertFalse(result.stdout.strip(), "Rejected config produced a service model")


if __name__ == "__main__":
    unittest.main()
