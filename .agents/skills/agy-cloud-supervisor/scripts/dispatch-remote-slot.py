#!/usr/bin/env python3
"""Dispatch a task to a Google-managed Antigravity Remote Agent (ACE uVM) without opening a terminal window.

`agy --remote-agent` does not currently support `--print` (-p), so this launcher runs
`agy --remote-agent --dangerously-skip-permissions --model <id> --log-file <log> -i <prompt>` headlessly (`CREATE_NO_WINDOW` on Windows),
monitors the CLI log until the cloud conversation is created, the prompt is delivered, and the
cloud microVM (`ACE uVM`) starts, then detaches cleanly and prints structured JSON metadata.
"""

import argparse
import json
import os
import re
import subprocess
import sys
import tempfile
import time
from pathlib import Path


RE_PROJECT = re.compile(r'Using cloud project "([^"]+)" \(id=([0-9a-f-]+)\)')
RE_CREATED_PROJECT = re.compile(r'Created cloud project "([^"]+)" \(id=([0-9a-f-]+)\)')
RE_CONVERSATION = re.compile(r'Created conversation ([0-9a-f-]+) \(backend=BACKEND_TYPE_REMOTE_AICODE\)')
RE_SENT = re.compile(r'Sending user message to conversation ([0-9a-f-]+)')
RE_VM = re.compile(r'cloudproxy: starting on ACE uVM (\S+)')
RE_AUTH_ERROR = re.compile(r'error getting token source: You are not logged into Antigravity')
RE_CLOUD_DISABLED = re.compile(r'Starting a conversation for the message failed:.*?(cloud conversations are not enabled[^\r\n]*)')
RE_EXPERIMENTS_OK = re.compile(r'Experiments refreshed after login')


def parse_log(text: str) -> dict:
    project_match = RE_PROJECT.search(text) or RE_CREATED_PROJECT.search(text)
    conv_match = RE_CONVERSATION.search(text)
    sent_match = RE_SENT.search(text)
    vm_match = RE_VM.search(text)
    return {
        "projectName": project_match.group(1) if project_match else None,
        "projectId": project_match.group(2) if project_match else None,
        "conversationId": conv_match.group(1) if conv_match else (sent_match.group(1) if sent_match else None),
        "messageSent": bool(sent_match),
        "vmId": vm_match.group(1) if vm_match else None,
        "experimentsRefreshed": bool(RE_EXPERIMENTS_OK.search(text)),
        "cloudDisabledError": RE_CLOUD_DISABLED.search(text).group(1) if RE_CLOUD_DISABLED.search(text) else None,
    }


def terminate_process(proc: subprocess.Popen) -> None:
    if proc.poll() is not None:
        return
    try:
        proc.terminate()
        proc.wait(timeout=5)
    except (OSError, subprocess.TimeoutExpired):
        try:
            proc.kill()
            proc.wait(timeout=3)
        except (OSError, subprocess.TimeoutExpired):
            pass


def main() -> int:
    parser = argparse.ArgumentParser(description="Dispatch a prompt to an Antigravity Remote Agent (Google Cloud VM).")
    parser.add_argument("--message-file", type=Path, required=True, help="UTF-8 file containing the assignment prompt.")
    parser.add_argument("--model", default="gemini-4-neon-high", help="Antigravity model ID (default: gemini-4-neon-high).")
    parser.add_argument("--project", default="", help="Remote project name or UUID (omit for default remote project).")
    parser.add_argument("--log-file", type=Path, default=None, help="Path for CLI log file (defaults to a temp file).")
    parser.add_argument("--timeout", type=int, default=60, help="Max seconds to wait for remote VM startup (default: 60).")
    parser.add_argument("--no-wait-vm", action="store_true", help="Return as soon as the message is sent without waiting for ACE uVM boot.")
    parser.add_argument("--cwd", type=Path, default=Path.cwd(), help="Working directory for launching agy CLI.")
    args = parser.parse_args()

    if not args.message_file.is_file():
        print(json.dumps({"ok": False, "error": f"Message file not found: {args.message_file}"}, ensure_ascii=False))
        return 1

    prompt = args.message_file.read_text(encoding="utf-8").strip()
    if not prompt:
        print(json.dumps({"ok": False, "error": "Message file is empty."}, ensure_ascii=False))
        return 1

    if args.log_file is not None:
        log_path = args.log_file.resolve()
        log_path.parent.mkdir(parents=True, exist_ok=True)
        log_path.unlink(missing_ok=True)
    else:
        fd, tmp_name = tempfile.mkstemp(prefix="agy-remote-slot-", suffix=".log")
        os.close(fd)
        log_path = Path(tmp_name)

    cmd = ["agy", "--remote-agent", "--dangerously-skip-permissions", "--model", args.model, "--log-file", str(log_path)]
    if args.project:
        cmd.extend(["--project", args.project])
    cmd.extend(["-i", prompt])

    creationflags = subprocess.CREATE_NO_WINDOW if sys.platform == "win32" else 0
    proc = subprocess.Popen(
        cmd,
        cwd=str(args.cwd),
        stdin=subprocess.DEVNULL,
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
        creationflags=creationflags,
    )

    deadline = time.monotonic() + args.timeout
    state = {}
    try:
        while time.monotonic() < deadline:
            text = log_path.read_text(encoding="utf-8", errors="replace") if log_path.exists() else ""
            state = parse_log(text)
            ready = bool(state.get("conversationId") and state.get("messageSent") and (args.no_wait_vm or state.get("vmId")))
            if ready:
                # Brief grace period so the initial stream handshake settles on the remote side.
                time.sleep(2)
                break
            if proc.poll() is not None:
                break
            time.sleep(0.5)
    finally:
        terminate_process(proc)

    final_text = log_path.read_text(encoding="utf-8", errors="replace") if log_path.exists() else ""
    state = parse_log(final_text)
    ok = bool(state.get("conversationId") and state.get("messageSent") and (args.no_wait_vm or state.get("vmId")))

    resume_parts = ["agy", "--remote-agent"]
    if state.get("projectId"):
        resume_parts.extend(["--project", state["projectId"]])
    if state.get("conversationId"):
        resume_parts.extend(["-r", state["conversationId"]])

    result = {
        "ok": ok,
        "projectName": state.get("projectName"),
        "projectId": state.get("projectId"),
        "conversationId": state.get("conversationId"),
        "vmId": state.get("vmId"),
        "model": args.model,
        "messageSent": state.get("messageSent", False),
        "resumeCommand": " ".join(resume_parts) if state.get("conversationId") else None,
        "logFile": str(log_path),
    }
    if not ok:
        if state.get("cloudDisabledError") and not state.get("experimentsRefreshed"):
            result["error"] = "Experiments did not finish refreshing before initial prompt; retry once or pass explicit --project <id>."
        elif state.get("cloudDisabledError"):
            result["error"] = state["cloudDisabledError"]
        elif RE_AUTH_ERROR.search(final_text) and not state.get("projectId"):
            result["error"] = "Antigravity login not available; run `agy login` first."
        else:
            result["error"] = f"Timed out ({args.timeout}s) waiting for remote cloud conversation/uVM startup. Check logFile."

    print(json.dumps(result, ensure_ascii=False, indent=2))
    return 0 if ok else 1


if __name__ == "__main__":
    raise SystemExit(main())
