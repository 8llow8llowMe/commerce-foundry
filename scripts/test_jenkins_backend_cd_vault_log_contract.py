"""Run the shared Jenkins deploy shell with synthetic Vault and local command stubs."""

import base64
import json
import os
from pathlib import Path
import re
import shlex
import shutil
import stat
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest

TEST_FILE = Path(__file__).resolve()
JENKINSFILE = TEST_FILE.parents[1] / "Jenkinsfile.backend-common.groovy"
PRODUCT_COMPOSE = TEST_FILE.parents[1] / "backend/service/product-service/docker-compose-product-service.yml"
ROLE = "synthetic-role"
APPROLE_SECRET = "synthetic-approle-secret"
TOKEN = "synthetic-vault-token"
VALUES = {
    "APP_PASSWORD": "synthetic-overlap with #$literal",
    "APP_TOKEN": "t9!",
    "EUREKA_PASSWORD": "synthetic-registry-pass",
    "COMMERCE_DOCKER_NETWORK": "synthetic-net",
    "DEV_PORT": 18421,
    "PROD_PORT": 18422,
    "UNUSED_CONFIG": "synthetic-overlap",
    "UNUSED_PEM_KEY": "synthetic-pem-first\r\nsynthetic-pem-last",
}
RUNTIME_ENV = (
    f"APP_PASSWORD='{VALUES['APP_PASSWORD']}'\n"
    f"APP_TOKEN='{VALUES['APP_TOKEN']}'\n"
    f"COMMERCE_DOCKER_NETWORK='{VALUES['COMMERCE_DOCKER_NETWORK']}'\n"
    "DEV_PORT='18421'\n"
    "PROD_PORT='0'\n"
)
LOG_LINES = {
    "password": str(VALUES["APP_PASSWORD"]),
    "short token": str(VALUES["APP_TOKEN"]),
    "unused config": str(VALUES["UNUSED_CONFIG"]),
    "unused key first line": "synthetic-pem-first",
    "unused key last line": "synthetic-pem-last",
}
AFTER_VAULT = ["login", "read", "revoke"]
AFTER_START = AFTER_VAULT + ["rsync", "config", "up", "health"]
LOCAL_TOOLS = ("bash", "chmod", "find", "install", "mkdir", "rm", "sed", "sort", "tail", "tr", "wc")
GATEWAY_APPS = (
    "AUTH-SERVICE", "PRODUCT-SERVICE", "ORDER-SERVICE", "PAYMENT-SERVICE", "DELIVERY-SERVICE",
    "OPERATIONS-SERVICE", "SUPPORT-SERVICE",
)
GATEWAY_ROUTES = {
    "/api/v1/admin/me/otp": ("auth-service", {"enrolled": False}),
    "/api/v1/categories": ("product-service", {"categories": []}),
    "/api/v1/admin/orders?size=1": ("order-service", {"contents": []}),
    "/api/v1/admin/payments?size=1": ("payment-service", {"contents": []}),
    "/api/v1/shipping-fees/policy": ("delivery-service", None),
    "/api/v1/admin/notifications/unread-count": ("operations-service", {"count": 0}),
    "/api/v1/support/faqs?locale=KO&size=1": ("support-service", {"contents": []}),
}
GATEWAY_BASE = "http://127.0.0.1:8000"
GATEWAY_BODY_MARKER = "synthetic-private-gateway-body"
GATEWAY_ROUTE_CALLS = [f"route:{service}" for service, _ in GATEWAY_ROUTES.values()]
GATEWAY_BEARER = "synthetic-admin-bearer"
GATEWAY_HEADER = f"Authorization: Bearer {GATEWAY_BEARER}"
PRODUCT_KAFKA_USERNAME = "PRODUCT_DEV_KAFKA_SASL_USERNAME"
PRODUCT_KAFKA_PASSWORD = "PRODUCT_DEV_KAFKA_SASL_PASSWORD"
SCAN_REQUEST = "MULTIPART_UPLOAD_SCAN_REQUEST_ENABLED"
SCAN_RESULT = "MULTIPART_UPLOAD_SCAN_RESULT_ENABLED"
SHARED_KAFKA = {"KAFKA_SASL_USERNAME": "synthetic-shared-user", "KAFKA_SASL_PASSWORD": "synthetic-shared-kafka"}
PRODUCT_KAFKA_SECRET = "synthetic-product-kafka"
PRODUCT_KAFKA_VALUES = {
    "product_kafka_shared": {SCAN_REQUEST: "false", SCAN_RESULT: "off"},
    "product_kafka_dedicated": {
        PRODUCT_KAFKA_USERNAME: "commerce-foundry-dev-product-service",
        PRODUCT_KAFKA_PASSWORD: PRODUCT_KAFKA_SECRET,
        SCAN_REQUEST: "true",
        SCAN_RESULT: "true",
    },
    "product_kafka_user_only": {PRODUCT_KAFKA_USERNAME: "commerce-foundry-dev-product-service"},
    "product_kafka_password_only": {PRODUCT_KAFKA_PASSWORD: PRODUCT_KAFKA_SECRET},
    "product_kafka_blank_password": {
        PRODUCT_KAFKA_USERNAME: "commerce-foundry-dev-product-service", PRODUCT_KAFKA_PASSWORD: "  ",
    },
    "product_kafka_wrong_identity": {
        PRODUCT_KAFKA_USERNAME: SHARED_KAFKA["KAFKA_SASL_USERNAME"], PRODUCT_KAFKA_PASSWORD: PRODUCT_KAFKA_SECRET,
    },
    "product_kafka_request_shared": {SCAN_REQUEST: " YES "},
    "product_kafka_result_shared": {SCAN_RESULT: "1"},
    "product_kafka_prod": {PRODUCT_KAFKA_PASSWORD: PRODUCT_KAFKA_SECRET, SCAN_REQUEST: "true"},
    "product_kafka_other": {SCAN_RESULT: "true"},
}
KAFKA_SHELL_OVERRIDE = "synthetic-shell-override"


def kafka_fixture(case):
    if case not in PRODUCT_KAFKA_VALUES:
        return {}
    return {**SHARED_KAFKA, **PRODUCT_KAFKA_VALUES[case]}


def deploy_shell():
    source = JENKINSFILE.read_text(encoding="utf-8")
    literals = re.findall(
        r"^String deployShellScript\(\)\s*\{\s*return ('''(?:(?!''').)*''')\s*^}",
        source, re.MULTILINE | re.DOTALL,
    )
    if len(literals) != 1:
        raise ValueError("Expected one deployShellScript method returning a shell literal")
    # Evaluate only the literal-producing method, never the Jenkins pipeline.
    return run_groovy(f"print({literals[0]})")


def run_groovy(script, *args):
    if lib_dir := os.environ.get("GROOVY_LIB_DIR"):
        groovy = ["java", "-cp", f"{lib_dir}/*", "groovy.ui.GroovyMain"]
    else:
        groovy = ["groovy"]
    return subprocess.check_output([*groovy, "-e", script, *args], encoding="utf-8", timeout=30)


def product_deploy_keys():
    source = JENKINSFILE.read_text(encoding="utf-8")
    methods = re.findall(r"^(?:(?:Map|String) (?:composeInterpolation|modulePortKey|planRuntimeKeys)\(.*?^})",
                         source, re.MULTILINE | re.DOTALL)
    if len(methods) != 3:
        raise ValueError("Expected three Compose key planning methods")
    script = "\n".join(methods) + """
def compose = new File(args[0]).getText('UTF-8')
print(groovy.json.JsonOutput.toJson(['dev', 'prod'].collectEntries { env ->
    [env, planRuntimeKeys('product-service', env, compose)]
}))
"""
    return json.loads(run_groovy(script, str(PRODUCT_COMPOSE)))


def mode(path):
    return stat.S_IMODE(path.stat().st_mode)


def record(root, event):
    with (root / "calls").open("a", encoding="utf-8") as calls:
        calls.write(event + "\n")


def curl_stub(args, root, case):
    endpoint = args[-1]
    assert all(value not in arg for arg in args for value in (ROLE, APPROLE_SECRET, TOKEN))
    if endpoint == "https://vault.invalid/v1/auth/approle/login":
        assert args[args.index("--request") + 1] == "POST"
        record(root, "login")
        work = root / ".deploy-secrets"
        assert not (root / "home/service/.env.runtime").exists()
        assert mode(work) == 0o700 and not any(work.iterdir())
        assert args[args.index("--data") + 1] == "@-"
        assert json.load(sys.stdin) == {"role_id": ROLE, "secret_id": APPROLE_SECRET}
        print(json.dumps({"auth": {"client_token": TOKEN}}))
        return 0

    assert args[args.index("--header") + 1] == "@-"
    assert sys.stdin.read() == f"X-Vault-Token: {TOKEN}\n"
    if endpoint == "https://vault.invalid/v1/auth/token/revoke-self":
        assert args[args.index("--request") + 1] == "POST"
        record(root, "revoke")
        return 0

    assert endpoint == "https://vault.invalid/v1/kv/data/synthetic/env"
    record(root, "read")
    if case == "read_failure":
        return 22
    data = {**VALUES, **kafka_fixture(case)}
    if case == "missing_required":
        data["APP_PASSWORD"] = "   "
    print(json.dumps({"data": {"data": data}}))
    return 0


def gateway_stub(args, root, case):
    path = args[-1][len(GATEWAY_BASE):]
    service, body = GATEWAY_ROUTES[path]
    authenticated = path.startswith("/api/v1/admin/")
    expected_flags = [
        "-q", "--noproxy", "*", "--silent", "--connect-timeout", "2", "--max-time", "5",
        "--max-filesize", "1048576", "--request", "GET", "--header", "Accept: application/json",
        "--write-out", r"\n%{http_code}",
    ]
    if authenticated:
        expected_flags += ["--header", "@-"]
    assert args[:4] == ["exec", "-i", "commerce-api-gateway-dev", "curl"]
    assert args[4:-1] == expected_flags
    assert GATEWAY_BEARER not in " ".join(args)
    assert sys.stdin.read() == (GATEWAY_HEADER if authenticated else "") + "\n"
    call = f"route:{service}"
    record(root, call)
    status = 200
    header = {"success": True, "resultCode": None}
    if service == "operations-service":
        if case == "registry_gateway_unroutable" or (
            case == "registry_gateway_recovers" and (root / "calls").read_text().splitlines().count(call) == 1
        ):
            status, header = 503, {"success": False, "resultCode": "GATEWAY_002"}
        elif case == "registry_gateway_bad_body":
            body = {"count": 0.5}
        elif case == "registry_gateway_bad_json":
            print(f"{GATEWAY_BODY_MARKER}\n200")
            return 0
        elif case == "registry_gateway_transport":
            print(GATEWAY_BODY_MARKER, file=sys.stderr)
            return 7
        elif case == "registry_gateway_not_found":
            status = 404
    if service == "auth-service" and case == "registry_gateway_auth_failures":
        status = 401
    if service == "payment-service" and case == "registry_gateway_auth_failures":
        status = 403
    if service == "support-service" and case == "registry_gateway_auth_failures":
        status = 503
    response = {"dataHeader": header, "untrusted": GATEWAY_BODY_MARKER}
    if service != "delivery-service" or case != "registry_gateway_bad_body":
        response["dataBody"] = body
    print(json.dumps(response))
    print(status)
    return 0


def docker_stub(args, root, case):
    if args[:2] == ["exec", "-i"] and args[3] == "curl":
        if args[-1].startswith(GATEWAY_BASE):
            return gateway_stub(args, root, case)
        client = "commerce-api-gateway-dev" if case.startswith("registry_gateway_") else "commerce-service-discovery-dev"
        assert args[2] == client
        assert args[args.index("--noproxy") + 1] == "*"
        record(root, "registry")
        assert args[-1] == "http://commerce-service-discovery-dev:8761/eureka/apps"
        assert args[args.index("--header") + 1] == "@-"
        assert sys.stdin.read() == registry_header() + "\n"
        assert all(VALUES["EUREKA_PASSWORD"] not in arg and registry_header() not in arg for arg in args)
        if case == "registry_forbidden":
            print('{"message": "untrusted diagnostic"}\n403')
        else:
            app = "OPERATIONS-SERVICE"
            if case == "registry_missing":
                app = "WRONG-SERVICE"
            elif case.startswith("product_kafka_"):
                app = "PRODUCT-SERVICE"
            ip = "172.20.0.3" if case == "registry_stale" else "172.20.0.2"
            down_app = None
            names = [app]
            if case.startswith("registry_gateway_"):
                names = list(GATEWAY_APPS)
                if case == "registry_gateway_missing":
                    names.remove("SUPPORT-SERVICE")
                elif case == "registry_gateway_multiple_failures":
                    names.remove("AUTH-SERVICE")
                    names.remove("SUPPORT-SERVICE")
                    down_app = "ORDER-SERVICE"
            apps = [
                {"name": name, "instance": [{"status": "DOWN" if name == down_app else "UP", "ipAddr": ip}]}
                for name in names
            ]
            print(json.dumps({"applications": {"application": apps}}))
            print(200)
        return 0
    if args[:2] == ["network", "inspect"]:
        return 0
    if args[0] == "inspect":
        if ".NetworkSettings.Networks" in args[2]:
            print("172.20.0.2")
            return 0
        if ".State.Status" in args[2]:
            record(root, "health")
            health = "healthy" if case in ("success", "prod_gateway") or case.startswith(("registry_", "product_kafka_")) else "unhealthy"
            print(f"synthetic-container-id 0 running {health}")
        return 0
    if args == ["logs", "--tail", "100", "synthetic-container"]:
        record(root, "logs")
        for label, value in LOG_LINES.items():
            print(f"{label}: {value}", file=sys.stderr if label == "short token" else sys.stdout)
        print("synthetic diagnostic marker")
        return 0

    assert args[:7] == [
        "compose", "-p", "synthetic-project", "--env-file", ".env.runtime", "-f", "compose.yml",
    ]
    operation = args[7]
    assert operation in ("config", "up", "ps")
    record(root, operation)
    if operation == "config":
        assert args[8:] == ["-q"]
        assert mode(Path(".env.runtime")) == 0o600
        expected_env = RUNTIME_ENV.splitlines() + [f"{key}='{value}'" for key, value in kafka_fixture(case).items()]
        assert Path(".env.runtime").read_text(encoding="utf-8").splitlines() == sorted(expected_env)
        if case in ("product_kafka_shared", "product_kafka_dedicated"):
            assert PRODUCT_KAFKA_PASSWORD not in os.environ
            assert "KAFKA_SASL_PASSWORD" not in os.environ
            assert SCAN_REQUEST not in os.environ
        work = root / ".deploy-secrets"
        assert mode(work) == 0o700
        assert mode(work / "values.json") == mode(work / "masks.json") == 0o600
        if case == "config_failure":
            return 19
    return 0


def registry_header():
    value = base64.b64encode(f"eureka:{VALUES['EUREKA_PASSWORD']}".encode()).decode()
    return f"Authorization: Basic {value}"


def run_stub(tool, root, case, jq, args):
    if tool == "curl":
        return curl_stub(args, root, case)
    if tool == "docker":
        return docker_stub(args, root, case)
    if tool == "jq":
        if case == "mask_failure" and args[0] == "-Rr":
            record(root, "mask_failure")
            return 3
        return subprocess.run([jq, *args], check=False).returncode

    assert tool == "rsync"
    record(root, "rsync")
    assert args == ["-a", "--delete", f"{root}/module/", f"{root}/home/service/"]
    shutil.copytree(args[2], args[3], dirs_exist_ok=True)
    return 0


@unittest.skipUnless(sys.platform == "linux", "Requires Linux file permissions and Bash")
class JenkinsVaultLogContractTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.shell = deploy_shell()

    def run_case(self, case, status, header=GATEWAY_HEADER):
        with TemporaryDirectory() as directory:
            root = Path(directory).resolve()
            home = root / "home"
            service = home / "service"
            secrets_dir = root / ".deploy-secrets"
            runtime = service / ".env.runtime"
            service.mkdir(parents=True)
            secrets_dir.mkdir()
            (secrets_dir / "stale").touch()
            runtime.touch()
            module = root / "module"
            (module / "build/libs").mkdir(parents=True)
            (module / "build/libs/test.jar").write_bytes(b"synthetic jar")
            (module / ".dockerignore").write_text("*\n!app.jar\n", encoding="utf-8")

            bin_dir = root / "bin"
            bin_dir.mkdir()
            for tool in (*LOCAL_TOOLS, "jq", "sleep"):
                executable = shutil.which("true" if tool == "sleep" else tool)
                self.assertIsNotNone(executable, f"Required local command missing: {tool}")
                if tool == "jq":
                    jq = executable
                    if case == "mask_failure":
                        continue
                (bin_dir / tool).symlink_to(executable)
            stubs = ("curl", "docker", "rsync", "jq") if case == "mask_failure" else ("curl", "docker", "rsync")
            for tool in stubs:
                wrapper = bin_dir / tool
                stub_command = shlex.join([sys.executable, str(TEST_FILE), tool, str(root), case, jq])
                wrapper.write_text(f'#!/bin/bash\nexec {stub_command} "$@"\n', encoding="utf-8")
                wrapper.chmod(0o700)

            env = {
                "PATH": str(bin_dir),
                "HOME": str(home),
                "LC_ALL": "C.UTF-8",
                "DEPLOY_SUBDIR": "service",
                "FS_PATH": str(module),
                "VAULT_BASE": "https://vault.invalid",
                "VAULT_AUTH_PATH": "approle",
                "VAULT_API_PATH": "kv/data/synthetic/env",
                "VAULT_SECRET_PATH": "kv/synthetic/env",
                "VAULT_ROLE_ID": ROLE,
                "VAULT_SECRET_ID": APPROLE_SECRET,
                "KEEP_KEYS": "APP_PASSWORD APP_TOKEN COMMERCE_DOCKER_NETWORK DEV_PORT PROD_PORT",
                "REQUIRED_KEYS": "APP_PASSWORD APP_TOKEN COMMERCE_DOCKER_NETWORK DEV_PORT",
                "PLACEHOLDER_KEY": "PROD_PORT",
                "OWN_PORT_KEY": "DEV_PORT",
                "COMPOSE_PROJECT": "synthetic-project",
                "COMPOSE_FILE": "compose.yml",
                "COMPOSE_SERVICE": ("api-gateway-dev" if case.startswith("registry_gateway_")
                                    else "operations-service-dev" if case.startswith("registry_")
                                    else "synthetic-service-dev"),
                "CONTAINER_NAME": "synthetic-container",
                "DEPLOY_ENV": "dev",
                "OPPOSITE_ENV": "prod",
                "WAIT_TIMEOUT": "1",
                "SETTLE_SECONDS": "0",
            }
            if case == "prod_gateway":
                env.update(DEPLOY_ENV="prod", OPPOSITE_ENV="dev", COMPOSE_SERVICE="api-gateway-prod")
            elif env["COMPOSE_SERVICE"] in ("api-gateway-dev", "operations-service-dev") and header is not None:
                header_file = root / "probe-header"
                header_file.write_text(header + "\n", encoding="utf-8")
                header_file.chmod(0o600)
                env["DEV_GATEWAY_PROBE_HEADER_FILE"] = str(header_file)
            if case in PRODUCT_KAFKA_VALUES:
                env["KEEP_KEYS"] += " " + " ".join(kafka_fixture(case))
                if case == "product_kafka_prod":
                    env.update(DEPLOY_ENV="prod", OPPOSITE_ENV="dev", COMPOSE_SERVICE="product-service-prod")
                elif case != "product_kafka_other":
                    env["COMPOSE_SERVICE"] = "product-service-dev"
                    env.update({
                        PRODUCT_KAFKA_PASSWORD: KAFKA_SHELL_OVERRIDE,
                        "KAFKA_SASL_PASSWORD": KAFKA_SHELL_OVERRIDE,
                        SCAN_REQUEST: "true",
                    })
            # Simulate a tracing shell and check both output streams without printing secret values.
            run = subprocess.run(
                [str(bin_dir / "bash"), "-x", "-c", self.shell],
                cwd=root, env=env, umask=0o022, capture_output=True, encoding="utf-8", timeout=60, check=False,
            )
            output = run.stdout + run.stderr
            hidden_values = [ROLE, APPROLE_SECRET, TOKEN, *LOG_LINES.values(), str(VALUES["COMMERCE_DOCKER_NETWORK"]),
                             VALUES["EUREKA_PASSWORD"], registry_header(), GATEWAY_BEARER, PRODUCT_KAFKA_SECRET,
                             *SHARED_KAFKA.values(), KAFKA_SHELL_OVERRIDE]
            self.assertFalse(any(value in output for value in hidden_values), "Synthetic secret appeared in shell output")
            self.assertNotIn(GATEWAY_BODY_MARKER, output)
            self.assertFalse(runtime.exists(), "Runtime env persisted after the shell exited")
            self.assertFalse(secrets_dir.exists(), "Vault work directory persisted after the shell exited")
            self.assertEqual(run.returncode, status, f"Unexpected deploy shell exit in {case}")
            calls = root / "calls"
            return output, calls.read_text(encoding="utf-8").splitlines() if calls.exists() else []

    def test_success_keeps_runtime_private_without_printing_logs(self):
        output, calls = self.run_case("success", 0)
        self.assertEqual(calls, AFTER_START + ["ps"])
        self.assertIn(".env.runtime 키 5개", output)

    def test_dev_service_accepts_up_registration(self):
        output, calls = self.run_case("registry_up", 0)
        self.assertEqual(calls, AFTER_START + ["registry", "route:operations-service", "ps"])
        self.assertIn("OPERATIONS-SERVICE UP", output)
        self.assertIn("개발 Gateway 조회 확인 — operations-service HTTP_200", output)

    def test_dev_service_rejects_registration_under_a_different_name(self):
        output, calls = self.run_case("registry_missing", 1)
        self.assertEqual(calls, AFTER_START + ["registry"] * 6 + ["logs"])
        self.assertIn("미확인: OPERATIONS-SERVICE", output)

    def test_dev_service_rejects_up_registration_for_an_old_ip(self):
        output, calls = self.run_case("registry_stale", 1)
        self.assertIn("미확인: OPERATIONS-SERVICE", output)
        self.assertEqual(calls.count("registry"), 6)

    def assert_all_gateway_registrations(self, output):
        self.assertCountEqual(
            [line for line in output.splitlines() if line.startswith("개발 Eureka 등록 확인 — ")],
            [f"개발 Eureka 등록 확인 — {app} UP" for app in GATEWAY_APPS],
        )

    def test_dev_gateway_requires_all_seven_registrations_and_representative_reads(self):
        output, calls = self.run_case("registry_gateway_up", 0)
        self.assert_all_gateway_registrations(output)
        self.assertEqual(calls, AFTER_START + ["registry"] + GATEWAY_ROUTE_CALLS + ["ps"])
        self.assertCountEqual(
            [line for line in output.splitlines() if line.startswith("개발 Gateway 조회 확인 — ")],
            [f"개발 Gateway 조회 확인 — {service} HTTP_200" for service, _ in GATEWAY_ROUTES.values()],
        )

    def test_dev_gateway_rejects_unroutable_operations_despite_all_up_registrations(self):
        output, calls = self.run_case("registry_gateway_unroutable", 1)
        self.assert_all_gateway_registrations(output)
        self.assertIn("개발 Gateway 조회 실패 — operations-service ROUTE_UNAVAILABLE HTTP_503 GATEWAY_002", output)
        self.assertEqual(calls, AFTER_START + ["registry"] + GATEWAY_ROUTE_CALLS[:-1]
                         + ["route:operations-service"] * 2 + GATEWAY_ROUTE_CALLS[-1:])

    def test_dev_gateway_can_recover_from_a_transient_route_failure(self):
        output, calls = self.run_case("registry_gateway_recovers", 0)
        self.assertEqual(calls.count("route:operations-service"), 2)
        self.assertNotIn("개발 Gateway 조회 실패", output)

    def test_dev_gateway_distinguishes_and_aggregates_auth_and_generic_503_failures(self):
        output, calls = self.run_case("registry_gateway_auth_failures", 1)
        self.assertIn("auth-service AUTHENTICATION_FAILED HTTP_401", output)
        self.assertIn("payment-service AUTHORIZATION_FAILED HTTP_403", output)
        self.assertIn("support-service HTTP_ERROR HTTP_503", output)
        self.assertEqual(calls.count("route:auth-service"), 1)
        self.assertEqual(calls.count("route:payment-service"), 1)
        self.assertEqual(calls.count("route:support-service"), 3)
        self.assertNotIn("logs", calls)

    def test_dev_gateway_distinguishes_invalid_success_http_and_transport_failures(self):
        for case, reason, attempts in (
            ("registry_gateway_bad_body", "INVALID_RESPONSE HTTP_200", 1),
            ("registry_gateway_bad_json", "INVALID_RESPONSE HTTP_200", 1),
            ("registry_gateway_not_found", "HTTP_ERROR HTTP_404", 1),
            ("registry_gateway_transport", "TRANSPORT_FAILED", 3),
        ):
            with self.subTest(case=case):
                output, calls = self.run_case(case, 1)
                self.assertIn(f"operations-service {reason}", output)
                self.assertEqual(calls.count("route:operations-service"), attempts)
                if case == "registry_gateway_bad_body":
                    self.assertIn("delivery-service INVALID_RESPONSE HTTP_200", output)
                self.assertNotIn("ps", calls)
                self.assertNotIn("logs", calls)

    def test_dev_gateway_credential_is_validated_before_vault_or_compose(self):
        for header in (None, "", GATEWAY_HEADER + "\nX-Additional: disallowed"):
            with self.subTest(header_present=header is not None):
                output, calls = self.run_case("registry_gateway_up", 1, header=header)
                self.assertIn("CREDENTIAL_MISSING_OR_INVALID", output)
                self.assertEqual(calls, [])

    def test_prod_gateway_does_not_read_the_dev_registry_or_routes(self):
        _, calls = self.run_case("prod_gateway", 0)
        self.assertEqual(calls, AFTER_START + ["ps"])

    def test_dev_gateway_rejects_a_missing_required_service(self):
        output, calls = self.run_case("registry_gateway_missing", 1)
        self.assertIn("미확인: SUPPORT-SERVICE", output)
        self.assertEqual(calls, AFTER_START + ["registry"] * 6 + ["logs"])

    def test_dev_gateway_reports_all_required_services_without_up_registrations(self):
        output, calls = self.run_case("registry_gateway_multiple_failures", 1)
        self.assertEqual(calls, AFTER_START + ["registry"] * 6 + ["logs"])
        summary = [
            line for line in output.splitlines() if line.startswith("개발 Eureka UP 등록 확인 실패")
        ]
        self.assertEqual(summary, [
            "개발 Eureka UP 등록 확인 실패 (상태 200, 미확인: AUTH-SERVICE, ORDER-SERVICE, SUPPORT-SERVICE).",
        ])

    def test_dev_service_does_not_retry_registry_auth_failure(self):
        output, calls = self.run_case("registry_forbidden", 1)
        self.assertEqual(calls, AFTER_START + ["registry", "logs"])
        self.assertIn("HTTP 403", output)
        self.assertNotIn("untrusted diagnostic", output)

    def test_unhealthy_container_log_masks_vault_values_from_both_streams(self):
        output, calls = self.run_case("unhealthy", 1)
        self.assertEqual(calls, AFTER_START + ["logs"])
        self.assertIn("synthetic diagnostic marker", output)
        for label in LOG_LINES:
            self.assertIn(f"{label}: ****", output.splitlines())

    def test_masker_failure_suppresses_unfiltered_container_logs(self):
        output, calls = self.run_case("mask_failure", 1)
        self.assertEqual(calls[:len(AFTER_START)], AFTER_START)
        self.assertCountEqual(calls[len(AFTER_START):], ["logs", "mask_failure"])
        self.assertNotIn("synthetic diagnostic marker", output)
        self.assertIn("로그를 가리지 못해 출력하지 않습니다", output)

    def test_vault_read_failure_preserves_status_and_revokes_token_on_exit(self):
        _, calls = self.run_case("read_failure", 22)
        self.assertEqual(calls, AFTER_VAULT)

    def test_blank_required_key_stops_before_rsync_and_reports_only_key(self):
        output, calls = self.run_case("missing_required", 1)
        self.assertEqual(calls, AFTER_VAULT)
        self.assertIn("필수 키가 없거나 비어 있습니다(deploy-guide.md §4): APP_PASSWORD", output)

    def test_compose_config_failure_removes_runtime_env_without_collecting_logs(self):
        _, calls = self.run_case("config_failure", 19)
        self.assertEqual(calls, AFTER_VAULT + ["rsync", "config"])

    def test_dev_product_accepts_complete_credentials_or_shared_fallback_with_scanning_off(self):
        for case in ("product_kafka_dedicated", "product_kafka_shared"):
            with self.subTest(case=case):
                _, calls = self.run_case(case, 0)
                self.assertEqual(calls, AFTER_START + ["registry", "route:product-service", "ps"])

    def test_dev_product_rejects_invalid_dedicated_credentials_before_compose(self):
        for case in ("product_kafka_user_only", "product_kafka_password_only",
                     "product_kafka_blank_password", "product_kafka_wrong_identity"):
            with self.subTest(case=case):
                output, calls = self.run_case(case, 1)
                self.assertEqual(calls, AFTER_VAULT)
                self.assertIn("dev 상품 Kafka 전용 계정 이름과 비밀번호", output)

    def test_dev_product_requires_dedicated_credentials_when_either_scan_is_enabled(self):
        for case in ("product_kafka_request_shared", "product_kafka_result_shared"):
            with self.subTest(case=case):
                output, calls = self.run_case(case, 1)
                self.assertEqual(calls, AFTER_VAULT)
                self.assertIn(PRODUCT_KAFKA_PASSWORD, output)

    def test_dev_product_guard_does_not_apply_to_prod_product_or_other_services(self):
        for case in ("product_kafka_prod", "product_kafka_other"):
            with self.subTest(case=case):
                _, calls = self.run_case(case, 0)
                self.assertEqual(calls, AFTER_START + ["ps"])

    def test_prod_product_runtime_key_plan_excludes_dev_credentials(self):
        plans = product_deploy_keys()
        for key in (PRODUCT_KAFKA_USERNAME, PRODUCT_KAFKA_PASSWORD):
            self.assertIn(key, plans["dev"]["keep"])
            self.assertNotIn(key, plans["dev"]["required"])
            self.assertNotIn(key, plans["prod"]["keep"])
        for key in SHARED_KAFKA:
            self.assertIn(key, plans["dev"]["keep"])
            self.assertIn(key, plans["prod"]["keep"])
        self.assertFalse(plans["dev"]["errors"])
        self.assertFalse(plans["prod"]["errors"])


if __name__ == "__main__":
    if len(sys.argv) > 1 and sys.argv[1] in ("curl", "docker", "rsync", "jq", "sleep"):
        tool, root, case, jq, *args = sys.argv[1:]
        sys.exit(run_stub(tool, Path(root), case, jq, args))
    unittest.main()
