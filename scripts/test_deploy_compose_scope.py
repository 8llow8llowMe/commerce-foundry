"""Render deployment Compose files with synthetic inputs, without a Docker engine."""

import json
import os
from pathlib import Path
import re
import shutil
import subprocess
from tempfile import TemporaryDirectory
import unittest


ROOT = Path(__file__).resolve().parents[1]
DEPLOYMENT_MODULES = {
    "backend/cloud": ("api-gateway", "service-discovery"),
    "backend/service": ("auth-service", "delivery-service", "operations-service", "order-service",
                        "payment-service", "product-service", "support-service"),
    "frontend/apps": ("admin", "storefront"),
}
STAGES = ("dev", "prod")
NETWORK_VARIABLE = "COMMERCE_DOCKER_NETWORK"
REQUIRED_VARIABLE = re.compile(r"(?<!\$)\$\{([A-Z][A-Z0-9_]*):\?")


class DeployComposeScopeTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        docker = shutil.which("docker")
        if docker is None:
            raise unittest.SkipTest("Docker Compose v2 이상 실행 파일이 필요합니다")
        temp = TemporaryDirectory()
        cls.addClassCleanup(temp.cleanup)
        cls.scratch = Path(temp.name)
        config = cls.scratch / "docker-config"
        config.mkdir()
        cls.env = {key: os.environ[key] for key in ("PATH", "SystemRoot", "PATHEXT", "TEMP", "TMP")
                   if key in os.environ}
        cls.env.update(DOCKER_CONFIG=str(config), DOCKER_HOST="tcp://127.0.0.1:1")
        cls.command = [docker, "compose"]
        version = subprocess.run([*cls.command, "version", "--short"], cwd=cls.scratch, env=cls.env,
                                 capture_output=True, text=True, timeout=20)
        if version.returncode != 0 or not re.match(r"v?([2-9]|\d{2,})\.", version.stdout.strip()):
            raise unittest.SkipTest("Docker Compose v2 이상 CLI를 확인할 수 없습니다")

        cls.files = []
        for directory, modules in DEPLOYMENT_MODULES.items():
            for module in modules:
                relative = Path(directory) / module / f"docker-compose-{module}.yml"
                source = ROOT / relative
                copy = cls.scratch / relative
                copy.parent.mkdir(parents=True, exist_ok=True)
                copy.write_bytes(source.read_bytes())
                cls.files.append(copy)

    def compose(self, file, stage, *, project, network):
        required = set(REQUIRED_VARIABLE.findall(file.read_text(encoding="utf-8")))
        required.discard(NETWORK_VARIABLE)
        variables = {key: "18080" if key.endswith("_PORT") or "_PORT_" in key else "1"
                     for key in required}
        if network is not None:
            variables[NETWORK_VARIABLE] = network
        env_file = self.scratch / "fixture.env"
        env_file.write_text("".join(f"{key}={value}\n" for key, value in sorted(variables.items())), encoding="utf-8")
        command = [*self.command, "--env-file", str(env_file), "-f", str(file)]
        if project is not None:
            command.extend(["-p", project])
        return subprocess.run([*command, "config", "--no-env-resolution", "--format", "json",
                               f"{file.parent.name}-{stage}"], cwd=self.scratch, env=self.env,
                              capture_output=True, text=True, encoding="utf-8", timeout=20)

    def render(self, file, stage, *, project, network):
        result = self.compose(file, stage, project=project, network=network)
        self.assertEqual(0, result.returncode, f"합성 Compose 렌더링 실패: {file.name} [{stage}]")
        return json.loads(result.stdout)

    def test_explicit_projects_select_only_the_service_and_network_for_each_stage(self):
        for file in self.files:
            module = file.parent.name
            network_key = "commerce" if file.relative_to(self.scratch).parts[0] == "frontend" else "backend"
            for stage in STAGES:
                with self.subTest(file=file.name, stage=stage):
                    service = f"{module}-{stage}"
                    project = f"commerce-{service}"
                    network = f"fixture-network-{stage}"
                    model = self.render(file, stage, project=project, network=network)
                    self.assertEqual(project, model["name"])
                    self.assertEqual([service], list(model["services"]))
                    self.assertEqual(project, model["services"][service]["container_name"])
                    self.assertEqual([network_key], list(model["services"][service]["networks"]))
                    self.assertEqual([network_key], list(model["networks"]))
                    self.assertEqual(network, model["networks"][network_key]["name"])
                    self.assertIs(model["networks"][network_key]["external"], True)

    def test_external_network_name_is_required_and_has_no_default(self):
        for file in self.files:
            for network in (None, ""):
                with self.subTest(file=file.name, network=network):
                    result = self.compose(file, "dev", project="fixture-project-dev", network=network)
                    self.assertNotEqual(0, result.returncode)
                    self.assertTrue(NETWORK_VARIABLE in result.stderr, "외부 네트워크 이름 검증 오류가 필요합니다")

    def test_omitted_project_name_uses_the_same_directory_name_for_both_stages(self):
        for file in self.files:
            with self.subTest(file=file.name):
                projects = [self.render(file, stage, project=None, network=f"fixture-network-{stage}")["name"]
                            for stage in STAGES]
                self.assertEqual([file.parent.name] * len(STAGES), projects)

    def test_distinct_projects_can_render_with_the_same_external_network(self):
        network = "fixture-shared-network"
        for file in self.files:
            with self.subTest(file=file.name):
                dev, prod = [self.render(file, stage, project=f"fixture-project-{stage}", network=network)
                             for stage in STAGES]
                self.assertNotEqual(dev["name"], prod["name"])
                for model in (dev, prod):
                    self.assertEqual([network], [value["name"] for value in model["networks"].values()])
