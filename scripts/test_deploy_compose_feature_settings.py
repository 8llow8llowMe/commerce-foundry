"""Check that deployed Compose files forward the settings each service reads (#1881).

A setting that application.yml reads but Compose omits cannot be turned on in any deployed
environment, and nothing fails to reveal it. This is a text contract: it does not need Docker.
"""

from pathlib import Path
import re
import unittest


ROOT = Path(__file__).resolve().parents[1]
SERVICES = ROOT / "backend/service"
MODULES = ("order", "payment", "product", "support", "operations")
APPLICATION_VARIABLE = re.compile(r"\$\{([A-Z][A-Z0-9_]*)(?::([^}]*))?\}")
COMPOSE_ENTRY = re.compile(r"^\s+([A-Z][A-Z0-9_]*): (.+?)\s*$", re.MULTILINE)
COMPOSE_DEFAULT = re.compile(r"^\$\{([A-Z][A-Z0-9_]*):-([^}]*)\}$")

# Settings that are deliberately not forwarded. Remove an entry when Compose starts forwarding it.
NOT_FORWARDED = {
    "product": {
        # dev 프로파일 yml 이 켠다. 넘기면 빈 기본값이 그것을 끈다 (deploy-guide.md 4-1절)
        "STORE_SELECTABLE_CURRENCIES",
        # dev 는 docker-compose-product-service-dev-storage.yml 오버레이가 넣는다 (#451)
        "STORAGE_ENABLED",
    },
}
# application-dev.yml 이 켜는 설정이다. 환경 변수가 프로파일 yml 보다 우선하므로 넘기면 dev 에서 꺼진다.
DEV_PROFILE_OWNED = {
    "order": {"ORDER_CANCELLATION_RETRY_ENABLED"},
    "payment": {"PAYMENT_ENABLED"},
}


def without_comments(text):
    return "\n".join(line for line in text.splitlines() if not line.lstrip().startswith("#"))


def application_variables(module):
    path = SERVICES / f"{module}-service/src/main/resources/application.yml"
    return {
        name: default
        for name, default in APPLICATION_VARIABLE.findall(without_comments(path.read_text(encoding="utf-8")))
    }


def compose_entries(module):
    path = SERVICES / f"{module}-service/docker-compose-{module}-service.yml"
    return dict(COMPOSE_ENTRY.findall(without_comments(path.read_text(encoding="utf-8"))))


class DeployComposeFeatureSettingsTest(unittest.TestCase):
    def test_every_enabled_or_ai_setting_is_forwarded_or_listed(self):
        for module in MODULES:
            with self.subTest(module=module):
                read = {
                    name for name in application_variables(module)
                    if name.endswith("_ENABLED") or name.startswith(("AI_", "CAFE24_", "STORE_", "OPERATIONS_AI_"))
                }
                self.assertTrue(read, "No settings were extracted")
                missing = read - set(compose_entries(module))
                self.assertEqual(NOT_FORWARDED.get(module, set()), missing)

    def test_forwarded_switches_keep_the_application_default(self):
        for module in MODULES:
            defaults = application_variables(module)
            for name, expression in compose_entries(module).items():
                matched = COMPOSE_DEFAULT.match(expression)
                if not name.endswith("_ENABLED") or name not in defaults or matched is None:
                    continue
                with self.subTest(module=module, name=name):
                    self.assertEqual(defaults[name], matched.group(2))

    def test_product_switches_forward_the_same_variable_with_an_off_default(self):
        defaults = application_variables("product")
        entries = compose_entries("product")
        for name in (
            "REORDER_SUGGESTION_ENABLED",
            "ADDITIONAL_CURRENCY_PRICING_ADMIN_EDIT_ENABLED",
            "PRODUCT_DETAIL_IMAGE_MIGRATION_ENABLED",
            "PAGE_DOCUMENT_SCHEMA_V2_WRITE_ENABLED",
        ):
            with self.subTest(name=name):
                self.assertEqual("false", defaults[name])
                self.assertEqual("${" + name + ":-false}", entries[name])

    def test_operations_forwards_every_setting_it_reads(self):
        missing = set(application_variables("operations")) - set(compose_entries("operations"))
        self.assertEqual(set(), missing)

    def test_operations_storage_never_reads_the_product_storage_names(self):
        # 같은 이름을 읽으면 원본 주소가 든 작업 결과 파일이 product 의 공개 미디어 버킷에 놓인다 (#678).
        entries = compose_entries("operations")
        for suffix in ("ENDPOINT", "REGION", "BUCKET", "ACCESS_KEY", "SECRET_KEY", "PUBLIC_BASE_URL"):
            with self.subTest(suffix=suffix):
                self.assertEqual("${OPERATIONS_STORAGE_" + suffix + ":-}", entries["STORAGE_" + suffix])
        self.assertEqual("${OPERATIONS_STORAGE_ENABLED:-false}", entries["STORAGE_ENABLED"])
        path = SERVICES / "operations-service/docker-compose-operations-service.yml"
        self.assertNotRegex(without_comments(path.read_text(encoding="utf-8")), r"\$\{?STORAGE_")

    def test_deployment_names_are_listed_in_the_env_example(self):
        listed = set(re.findall(r"^([A-Z][A-Z0-9_]*)=", (ROOT / "backend/.env.example").read_text(encoding="utf-8"), re.MULTILINE))
        for module in ("operations", "product"):
            path = SERVICES / f"{module}-service/docker-compose-{module}-service.yml"
            read = set(re.findall(r"\$\{([A-Z][A-Z0-9_]*)", without_comments(path.read_text(encoding="utf-8"))))
            with self.subTest(module=module):
                self.assertEqual(set(), {name for name in read if name.startswith(
                    ("OPERATIONS_STORAGE_", "OPERATIONS_ASSISTANT_", "CAFE24_", "PAGE_DOCUMENT_"))} - listed)

    def test_support_ai_client_follows_the_support_switch(self):
        # ai.enabled 만 켜지면 support 는 계량 인터셉터가 없어 기동하지 않는다. operations 용 AI_ENABLED 를 그대로 넘기지 않는다.
        entries = compose_entries("support")
        self.assertEqual("${SUPPORT_AI_ENABLED:-false}", entries["AI_ENABLED"])
        self.assertEqual("${SUPPORT_AI_PROVIDER:-anthropic}", entries["AI_PROVIDER"])

    def test_settings_owned_by_the_dev_profile_are_not_forwarded(self):
        for module, names in DEV_PROFILE_OWNED.items():
            with self.subTest(module=module):
                self.assertEqual(set(), names & set(compose_entries(module)))


if __name__ == "__main__":
    unittest.main()
