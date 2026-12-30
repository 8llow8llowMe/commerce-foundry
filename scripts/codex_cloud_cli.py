#!/usr/bin/env python3
"""Codex Cloud CLI의 버전과 도움말 표면을 읽기 전용으로 진단한다."""

from __future__ import annotations

import argparse
import json
import re
import subprocess

from codex_team_local import codex


COMMANDS = ("exec", "list", "status", "diff", "apply")
OPTIONS = ("--env", "--branch", "--json")
TIMEOUT_SECONDS = 10
VERSION = re.compile(
    r"(?:codex-cli|codex) ([0-9]{1,8}\.[0-9]{1,8}\.[0-9]{1,8}"
    r"(?:-(?:alpha|beta|rc|dev)(?:[.-][0-9]{1,8})?)?)"
)
OPTION_DECLARATION = re.compile(
    r"^[ \t]{2,8}(?:-[A-Za-z], )?(--[a-z][a-z0-9-]*)(?=[ \t]*(?:$|[<\[]))"
)


def unknown(reason, exit_code=None):
    return {"state": "unknown", "reason": reason, "exit_code": exit_code}


def inspect(executable, arguments):
    try:
        result = subprocess.run(
            [executable, *arguments],
            stdin=subprocess.DEVNULL,
            stdout=subprocess.PIPE,
            stderr=subprocess.DEVNULL,
            timeout=TIMEOUT_SECONDS,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
        )
    except subprocess.TimeoutExpired:
        return None, unknown("timeout")
    except OSError:
        return None, unknown("process_start_failed")

    if result.returncode != 0:
        return None, unknown("nonzero_exit", result.returncode)
    try:
        return result.stdout.decode("utf-8"), None
    except UnicodeDecodeError:
        return None, unknown("unrecognized_output", 0)


def version_report(executable):
    output, error = inspect(executable, ("--version",))
    if error:
        return error
    match = VERSION.fullmatch(output.strip())
    if not match:
        return unknown("unrecognized_output", 0)
    return {"state": "confirmed", "exit_code": 0, "value": match.group(1)}


def option_report(executable, name):
    output, error = inspect(executable, ("cloud", name, "--help"))
    if not error:
        lines = output.splitlines()
        usage = re.compile(rf"^Usage:[ \t]+codex(?:\.exe)?[ \t]+cloud[ \t]+{name}(?:[ \t]|$)")
        if any(usage.match(line) for line in lines) and "Options:" in lines:
            declarations = set()
            for line in lines[lines.index("Options:") + 1:]:
                option = OPTION_DECLARATION.match(line)
                if option:
                    declarations.add(option.group(1))
            if "--help" in declarations:
                return {
                    "state": "confirmed",
                    "exit_code": 0,
                    "options": {option: option in declarations for option in OPTIONS},
                }
        error = unknown("unrecognized_output", 0)
    return {**error, "options": dict.fromkeys(OPTIONS)}


def preflight():
    try:
        executable = codex()
    except (OSError, ValueError):
        error = unknown("executable_unavailable")
        return {
            "scope": "local_version_and_help_only",
            "version": error,
            "commands": {
                name: {**error, "options": dict.fromkeys(OPTIONS)} for name in COMMANDS
            },
        }
    return {
        "scope": "local_version_and_help_only",
        "version": version_report(executable),
        "commands": {name: option_report(executable, name) for name in COMMANDS},
    }


def native_report(executable):
    commands = {}
    for name, command in (("interactive", ()), ("exec", ("exec",)), ("resume", ("resume",)),
                          ("exec_resume", ("exec", "resume")), ("agents", ("agents",))):
        output, error = inspect(executable, (*command, "--help"))
        if error:
            commands[name] = error
        else:
            commands[name] = sorted({match.group(1) for line in output.splitlines()
                                     if (match := OPTION_DECLARATION.match(line))})
    return {"version": version_report(executable), "native": commands,
            "native_reasoning_override": "unsupported on 0.179.0; confirm actual reasoning in Cloud"}


def main():
    parser = argparse.ArgumentParser(
        description=(
            "로컬 Codex 버전과 Cloud 하위 명령 도움말만 읽습니다. "
            "지원 플래그 값 false는 읽은 도움말에 표기되지 않았다는 뜻입니다. "
            "계정, Cloud 환경, 작업 제출 및 조회 가능 여부는 확인하지 않습니다."
        ),
    )
    parser.add_argument("--legacy", action="store_true", help="구형 CLI의 Cloud Task 도움말 확인")
    args = parser.parse_args()
    if args.legacy:
        report = preflight()
        checks = (report["version"], *report["commands"].values())
        success = all(check["state"] == "confirmed" for check in checks)
    else:
        try:
            executable = codex()
        except (OSError, ValueError):
            report = unknown("executable_unavailable")
            success = False
        else:
            report = native_report(executable)
            success = report["version"]["state"] == "confirmed" and all(
                "--cloud" in report["native"][name] for name in ("interactive", "exec", "exec_resume")
            )
    print(json.dumps(report, ensure_ascii=False, indent=2))
    return 0 if success else 1


if __name__ == "__main__":
    raise SystemExit(main())
