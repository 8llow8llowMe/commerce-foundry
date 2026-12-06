"""Verify the dev delivery Compose credential pair without starting Java or a database."""
import json
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory

SERVICE_DIR = Path(__file__).resolve().parent
COMPOSE = SERVICE_DIR / "docker-compose-delivery-service.yml"
LEGACY = {"DB_USERNAME": "synthetic_shared", "DB_PASSWORD": "legacy $ password #"}
DEDICATED = {"DELIVERY_DB_USERNAME": "delivery_app", "DELIVERY_DB_PASSWORD": "delivery $ password #"}
REQUIRED = {
    "DB_URL": "jdbc:postgresql://synthetic.invalid/commerce_foundry",
    "DELIVERY_SERVICE_PORT_DEV": "18085",
    "DELIVERY_SERVICE_PORT_PROD": "28085",
    "COMMERCE_DOCKER_NETWORK": "synthetic-delivery-network",
    "EUREKA_HOST": "synthetic-eureka",
    "SNOWFLAKE_DATACENTER_ID": "1",
    **dict.fromkeys(
        ("EUREKA_PASSWORD", "JWT_PUBLIC_KEY", "INTERNAL_JWT_SECRET"),
        "synthetic",
    ),
}
PROBE = """
test "$DB_USERNAME" = "$1"
test "$DB_PASSWORD" = "$2"
test -z "${DELIVERY_DB_USERNAME+x}${DELIVERY_DB_PASSWORD+x}${DELIVERY_DB_CREDENTIAL_STATE+x}"
echo 'Java environment checked'
"""
REJECTION = "Set both DELIVERY_DB_USERNAME and DELIVERY_DB_PASSWORD, or leave both empty."


def require(condition, detail):
    if not condition:
        raise AssertionError(detail)


def main():
    legacy_pair = tuple(LEGACY.values())
    dedicated_pair = tuple(DEDICATED.values())
    cases = [
        ("both unset", {}, legacy_pair),
        ("both empty", dict.fromkeys(DEDICATED, ""), legacy_pair),
        ("dedicated pair", DEDICATED, dedicated_pair),
        ("username only", {"DELIVERY_DB_USERNAME": "delivery_app"}, None),
        ("password only", {"DELIVERY_DB_PASSWORD": "synthetic"}, None),
        ("explicit empty password", DEDICATED | {"DELIVERY_DB_PASSWORD": ""}, None),
        ("explicit empty username", DEDICATED | {"DELIVERY_DB_USERNAME": ""}, None),
    ]
    startup = next(
        line.removeprefix("ENTRYPOINT ")
        for line in (SERVICE_DIR / "delivery-service.Dockerfile").read_text(encoding="utf-8").splitlines()
        if line.startswith("ENTRYPOINT ")
    )
    env = {name: os.environ[name] for name in ("PATH", "HOME", "DOCKER_CONTEXT", "DOCKER_HOST", "DOCKER_CONFIG")
           if name in os.environ}

    with TemporaryDirectory(prefix="cf-delivery-db-") as directory:
        scratch = Path(directory)
        env_file = scratch / "synthetic.env"
        override = scratch / "probe.yml"
        override.write_text(
            """services:
  delivery-service-dev:
    image: postgres:17-alpine
    build: !reset null
    network_mode: none
    networks: !reset []
    ports: !reset []
    healthcheck:
      disable: true
    restart: "no"
""",
            encoding="utf-8",
        )
        compose = [
            "docker", "compose", "--project-name", scratch.name, "--env-file", str(env_file),
            "--file", str(COMPOSE),
        ]
        for label, override_keys, expected_pair in cases:
            values = REQUIRED | LEGACY | override_keys
            env_file.write_text("".join(f"{key}='{value}'\n" for key, value in values.items()), encoding="utf-8")
            rendered = subprocess.run(
                [*compose, "config", "--format", "json"], env=env, check=True, capture_output=True, text=True,
            )
            # Compose escapes literal dollars when serializing the resolved model.
            services = json.loads(rendered.stdout)["services"]
            prod = services["delivery-service-prod"]
            require(all(prod["environment"][key].replace("$$", "$") == value
                        for key, value in LEGACY.items()), (label, "prod credentials"))
            require(not any(key.startswith("DELIVERY_DB_") for key in prod["environment"]), (label, "prod delivery inputs"))
            require(prod.get("entrypoint") is None, (label, "prod entrypoint"))
            dev = services["delivery-service-dev"]
            require(not LEGACY.keys() & dev["environment"].keys(), (label, "dev mapped DB keys before guard"))
            require([part.replace("$$", "$") for part in dev["command"]] == json.loads(startup),
                    (label, "Java command matches Dockerfile"))
            if expected_pair is not None:
                require(tuple(dev["environment"][key].replace("$$", "$") for key in DEDICATED) == expected_pair,
                        (label, "rendered delivery inputs"))

            probe = ["sh", "-eu", "-c", PROBE, "probe", *(expected_pair or legacy_pair)]
            result = subprocess.run(
                [*compose, "--file", str(override), "run", "--rm", "--no-deps", "-T", "delivery-service-dev", *probe],
                env=env, capture_output=True, text=True,
            )
            if expected_pair is None:
                require(result.returncode == 1 and REJECTION in result.stderr, (label, result.stderr))
                require("Java environment checked" not in result.stdout, (label, "Java probe must not start"))
            else:
                require(result.returncode == 0 and "Java environment checked" in result.stdout, (label, result.stderr))
            print(f"PASS {label}", flush=True)


if __name__ == "__main__":
    main()
