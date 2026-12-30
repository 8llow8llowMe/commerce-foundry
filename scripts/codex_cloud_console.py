#!/usr/bin/env python3
"""Inspect the public Codex Cloud terminal in a Windows pseudoconsole."""

import argparse
import json
from pathlib import Path
import re
import subprocess
import sys
from tempfile import TemporaryDirectory
from time import monotonic, sleep

from codex_cloud_session import SESSION_ID, check_cli
from codex_win_pty import Console, run_in_pseudoconsole


TITLE = re.compile(r"Commerce Foundry S(?:[1-9]|10) - [0-9]{8}")
FOOTER = re.compile(r"(?m)^[ \t]+[^\n]+?·[ \t]*/workspace(?:/[^\s·]+)?[ \t]*(?:·[ \t]*([^\n]+))?$")
STATUS_HEADER = re.compile(r"(?m)^[ \t]*>_[ \t]+Session status\b")
STATUS_SERVER = re.compile(r"(?m)^[ \t]*Server:[ \t]+Cloud[ \t]*$")
STATUS_MODEL = re.compile(r"(?m)^[ \t]*Model:[ \t]+([^\n]+)")
CLOUD = "\u2601"


def footer(screen):
    tail = "\n".join(screen.splitlines()[-12:])
    matches = list(FOOTER.finditer(tail))
    if not matches or any(word in tail for word in ("Resuming session", "Waiting for startup", "Working (")):
        return None
    return (matches[-1][1] or "").lstrip(f"{CLOUD}\ufe0f ").strip()


def wait_screen(console, process, ready, seconds, phase):
    end = monotonic() + seconds
    while monotonic() < end:
        screen = console.screen()
        if ready(screen):
            return screen
        if process.poll() is not None:
            raise ValueError("Codex가 Cloud 화면을 표시하기 전에 종료됐습니다")
        sleep(0.25)
    raise ValueError(f"지정한 시간 안에 Cloud 화면 확인이 완료되지 않았습니다 ({phase})")


def stable(project):
    previous = None

    def ready(screen):
        nonlocal previous
        current = project(screen)
        matched = current is not None and current == previous
        previous = current
        return matched

    return ready


def read_list(console, process, seconds):
    def lines(screen):
        return [line.split("\u2502", 1)[0].rstrip() for line in screen.splitlines()]

    def rows(screen):
        return tuple(line for line in lines(screen) if CLOUD in line) or None

    screen = wait_screen(console, process, stable(rows), seconds, "세션 목록")
    visible = [line for line in lines(screen) if line.strip()]
    return {"lines": visible, "count": sum(CLOUD in line for line in visible)}


def status_panel(screen):
    tail = "\n".join(screen.splitlines()[-24:])
    headings = list(STATUS_HEADER.finditer(tail))
    if not headings:
        return None
    heading = headings[-1]
    body = tail[heading.end():]
    server, model = STATUS_SERVER.search(body), STATUS_MODEL.search(body)
    if server and model:
        panel = tail[heading.start():heading.end() + max(server.end(), model.end())]
        return (len(STATUS_HEADER.findall(screen)), panel), model[1].strip()
    return None


def read_session(console, process, title, seconds):
    screen = wait_screen(console, process, stable(footer), seconds, "세션 입력창")
    if title and footer(screen) != title:
        console.send(f"/rename {title}\r")
        screen = wait_screen(console, process, lambda value: footer(value) == title, seconds, "제목 적용")
    observed_title = footer(screen)
    previous = status_panel(screen)
    console.send("/status\r")

    def fresh_status(value):
        observed = status_panel(value)
        return observed is not None and observed != previous

    status = wait_screen(console, process, fresh_status, seconds, "공식 상태")
    return {"server": "Cloud", "model": status_panel(status)[1], "title": observed_title}


def capture(spec):
    console = Console()
    import msvcrt
    import os

    # A GUI caller can pass redirected standard handles even into a pseudoconsole.
    # Give Codex the actual pseudoconsole handles and let it inherit that console.
    with os.fdopen(msvcrt.open_osfhandle(console.open("CONIN$"), os.O_RDONLY), "rb") as source, \
            os.fdopen(msvcrt.open_osfhandle(console.open("CONOUT$"), os.O_WRONLY), "wb") as screen:
        process = subprocess.Popen(spec["command"], stdin=source, stdout=screen, stderr=screen)
        try:
            if spec["list"]:
                return read_list(console, process, spec["seconds"])
            return read_session(console, process, spec["title"], spec["seconds"])
        finally:
            if process.poll() is None:
                process.terminate()
                process.wait(timeout=5)


def captured(command, cwd, *, listing=False, title=None, seconds=20):
    with TemporaryDirectory(prefix="cf-cloud-console-") as folder:
        spec = Path(folder) / "request.json"
        output = Path(folder) / "result.json"
        spec.write_text(json.dumps({"command": command, "list": listing, "title": title, "seconds": seconds}),
                        encoding="utf-8")
        worker = [sys.executable, "-B", "-X", "utf8", str(Path(__file__).resolve()), "_capture", str(spec), str(output)]
        status = run_in_pseudoconsole(worker, cwd, timeout=seconds * (3 if title else 2) + 8)
        if not output.exists():
            raise ValueError(f"가상 콘솔에서 확인 결과를 얻지 못했습니다 (종료 코드 {status})")
        result = json.loads(output.read_text(encoding="utf-8"))
        if "error" in result or status != 0:
            raise ValueError(result.get("error", f"가상 콘솔 실행 실패 (종료 코드 {status})"))
        return result


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="operation", required=True)
    listing = commands.add_parser("list")
    listing.add_argument("--timeout", type=int, choices=range(1, 61), default=12, metavar="SECONDS")
    for action in ("inspect", "rename"):
        session = commands.add_parser(action)
        session.add_argument("thread")
        if action == "rename":
            session.add_argument("title")
    inner = commands.add_parser("_capture", help=argparse.SUPPRESS)
    inner.add_argument("spec", type=Path)
    inner.add_argument("output", type=Path)
    args = parser.parse_args(argv)

    if args.operation == "_capture":
        try:
            result = capture(json.loads(args.spec.read_text(encoding="utf-8")))
        except (OSError, ValueError, subprocess.SubprocessError) as error:
            args.output.write_text(json.dumps({"error": str(error)}, ensure_ascii=False), encoding="utf-8")
            return 1
        args.output.write_text(json.dumps(result, ensure_ascii=False), encoding="utf-8")
        return 0

    cwd = Path.cwd()
    if args.operation == "list":
        exe = check_cli("agents", options=("--cloud", "--no-daemon"))
        try:
            result = captured([exe, "agents", "--cloud", "--no-daemon"], cwd, listing=True, seconds=args.timeout)
        except (OSError, ValueError, subprocess.SubprocessError):
            print("CLOUD_SESSIONS_SHOWN=0")
            raise
        print("\n".join(result["lines"]))
        print(f"CLOUD_SESSIONS_SHOWN={result['count']}")
        return 0

    if not SESSION_ID.fullmatch(args.thread):
        raise ValueError("공식 Cloud 세션의 전체 UUID를 지정하세요")
    title = getattr(args, "title", None)
    if title is not None and not TITLE.fullmatch(title):
        raise ValueError("신규 제목 형식은 Commerce Foundry S<번호> - YYYYMMDD입니다")
    exe = check_cli("resume", options=("--cloud", "--no-daemon", "--no-alt-screen"))
    command = [exe, "resume", "--cloud", "--no-daemon", "--no-alt-screen", args.thread]
    result = captured(command, cwd, title=title)
    if title:
        result = captured(command, cwd)
        if result["title"] != title:
            raise ValueError("같은 Cloud UUID를 다시 열었을 때 실제 제목이 일치하지 않습니다")
    print(json.dumps(result, ensure_ascii=False))
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except (OSError, ValueError, subprocess.SubprocessError) as error:
        print(f"Cloud 콘솔 확인 실패: {error}", file=sys.stderr)
        raise SystemExit(1)
