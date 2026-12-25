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
        # 이관 이미지는 비공개 준비 · 승인 뒤 공개 방식이 구현된 뒤에 연결한다 (#678)
        "PRODUCT_DETAIL_IMAGE_MIGRATION_ENABLED",
    },
    "support": {
        # 답변을 먼저 보내는 기능은 아직 배포에서 켜지 않는다. 켤 때 Compose 에 전달하고 이 항목을 지운다 (#222)
        "SUPPORT_FAQ_ANSWER_STREAM_ENABLED",
    },
    "operations": {
        # 위와 같다 (#678)
        "CAFE24_DETAIL_IMAGE_ENABLED",
        "CAFE24_DETAIL_IMAGE_ALLOWED_HOSTS",
        "CAFE24_DETAIL_IMAGE_MEDIA_BASE_URL",
        "CAFE24_DETAIL_IMAGE_STORAGE_ENDPOINT",
        "CAFE24_DETAIL_IMAGE_STORAGE_REGION",
        "CAFE24_DETAIL_IMAGE_STORAGE_BUCKET",
        "CAFE24_DETAIL_IMAGE_STORAGE_ACCESS_KEY",
        "CAFE24_DETAIL_IMAGE_STORAGE_SECRET_KEY",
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
