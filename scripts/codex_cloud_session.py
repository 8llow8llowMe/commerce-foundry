"""Use the public Codex Cloud CLI and inspect saved Cloud resume events."""

from contextlib import nullcontext
import json
from pathlib import Path
import re
import subprocess
import sys

from codex_cloud_cli import OPTION_DECLARATION, inspect
from codex_cloud_result import ORIGIN, REPO, SHA
from codex_team_local import codex


PROJECT_DEFAULT = "@project-default"
# Codex 0.179's saved environment can be scoped (e.g. ws~asenvcfg_saved).
# Preserve the opaque value as one argument but never accept an option token.
ENV_ID = re.compile(r"(?=.{1,160}\Z)(?!-)[A-Za-z0-9_-]+(?:~(?!-)[A-Za-z0-9_-]+)?")
SESSION_ID = re.compile(r"[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}", re.IGNORECASE)
ASSIGNMENT_KEY = re.compile(r"[A-Za-z0-9_-]{1,160}")
SLOT = re.compile(r"S[1-9][0-9]*")
RECEIPT_PREFIX = "배정 전문 수신 확인: "
WORKSPACE_BLOCK_PREFIX = "Cloud 사전 확인 차단: "
WORKSPACE_CHECK = (
    "기본 셸에서 읽기 전용 오류가 나면 같은 명령을 Cloud가 제공하는 공식 승인·자동 심사 경로로 요청하세요. "
    "해당 경로가 없거나 승인되지 않으면 실패한 동작과 오류를 보고하세요. "
    "Commerce Foundry의 실제 Git 루트와 origin을 확인하세요. Git 루트에 고유한 임시 파일 하나를 생성해 "
    "읽고, 다른 내용으로 수정해 다시 읽은 뒤 삭제를 확인하세요. 중간에 실패해도 검증에서 생성한 파일만 "
    "정리하고 Git 상태를 비교해 기존 작업 트리를 보존하세요. git fetch origin 결과와 origin/develop SHA를 확인하세요."
)
ITEM_EVENTS = ("item.started", "item.updated", "item.completed")
# Union of ThreadItemDetails variants from the supported exec JSONL versions.
ITEM_TYPES = {
    "agent_message", "reasoning", "command_execution", "file_change", "mcp_tool_call", "tool_call",
    "function_call_output", "hook_prompt", "sub_agent_activity", "collab_tool_call", "web_search",
    "todo_list", "error",
}
USAGE_FIELDS = {
    "input_tokens", "cached_input_tokens", "cache_write_input_tokens", "output_tokens", "reasoning_output_tokens",
}


def check_cli(*subcommand, options):
    executable = codex()
    help_text, error = inspect(executable, (*subcommand, "--help"))
    if not error:
        declared = {match.group(1) for line in help_text.splitlines()
                    if (match := OPTION_DECLARATION.match(line))}
        if set(options) <= declared:
            return executable
    raise ValueError("설치한 Codex가 이 대화형 Cloud 명령의 플래그를 표시하지 않습니다")


def require_terminal():
    if not sys.stdin.isatty() or not sys.stdout.isatty():
        raise ValueError("Cloud 실행 및 재개에는 대화형 터미널이 필요합니다")


def git(*arguments):
    try:
        result = subprocess.run(["git", *arguments], stdin=subprocess.DEVNULL,
                                capture_output=True, text=True, encoding="utf-8",
                                timeout=15, check=True,
                                creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
    except (subprocess.SubprocessError, UnicodeError) as error:
        raise ValueError(f"Git에서 {arguments[0]} 결과를 확인하지 못했습니다") from error
    return result.stdout.strip()


def check_branch(branch, base):
    origin = git("remote", "get-url", "origin")
    if not ORIGIN.fullmatch(origin):
        raise ValueError("commerce-foundry의 공식 GitHub origin에서 배정하세요")
    if git("branch", "--show-current") != branch or git("rev-parse", "HEAD") != base:
        raise ValueError("현재 작업 트리의 브랜치와 HEAD가 배정 기준에 일치해야 합니다")
    ref = f"refs/heads/{branch}"
    if git("ls-remote", "--exit-code", "origin", ref) != f"{base}\t{ref}":
        raise ValueError("원격 전용 브랜치가 배정 SHA를 가리키는지 확인하세요")


def new_cloud_args(executable, command, environment, *, project_default=False):
    if environment is None:
        if not project_default:
            raise ValueError("승인된 Cloud 환경 ID를 확인하세요")
        return [executable, *command, "--cloud"]
    if project_default or not ENV_ID.fullmatch(environment):
        raise ValueError("승인된 Cloud 환경 ID를 확인하세요")
    return [executable, *command, "--cloud", "--env", environment]


def exec_args(*, output, environment=None, thread=None, model=None):
    """Native Cloud flags only. The saved environment and model are immutable on resume."""
    if thread is not None:
        if environment is not None or model is not None or not SESSION_ID.fullmatch(thread):
            raise ValueError("Cloud exec resume에는 전체 UUID와 입출력 옵션만 지정하세요")
        executable = check_cli("exec", "resume", options=("--cloud", "--json", "--output-last-message"))
        return [executable, "exec", "resume", "--cloud", "--json", "-o", str(output), thread, "-"]
    options = ["--cloud", "--env", "--json", "--output-last-message"]
    if model:
        options.append("--model")
    executable = check_cli("exec", options=options)
    command = new_cloud_args(executable, ("exec",), environment)
    if model:
        command.extend(("--model", model))
    return [*command, "--json", "-o", str(output), "-"]


def start_exec(command, stdout, stderr, *, cwd, input_file=None):
    """Open complete immutable input before spawn when a prompt file is available."""
    with stdout.open("xb") as out, stderr.open("xb") as err, (
        input_file.open("rb") if input_file is not None else nullcontext(subprocess.PIPE)
    ) as prompt:
        return subprocess.Popen(command, cwd=cwd, stdin=prompt, stdout=out, stderr=err,
                                creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))


def finish_exec(child, prompt, timeout):
    with child:
        try:
            child.communicate(input=prompt, timeout=timeout)
        except subprocess.TimeoutExpired:
            child.kill()
            child.communicate()
            # The remote turn may still exist. Keep the reservation.
            return None
        return child.returncode


def run_exec(command, prompt, stdout, stderr, *, cwd, timeout=1800):
    return finish_exec(start_exec(command, stdout, stderr, cwd=cwd), prompt, timeout)


def launch_args(args):
    require_terminal()
    branch_pattern = rf"(?:feature|fix|refactor|chore|docs|style|test)/(?:be|fe|infra|common)/{args.issue}-[a-z0-9]+(?:-[a-z0-9]+)*"
    if not re.fullmatch(branch_pattern, args.branch) or not SHA.fullmatch(args.base):
        raise ValueError("이슈 전용 브랜치와 소문자 40자리 배정 SHA를 입력하세요")
    if not ASSIGNMENT_KEY.fullmatch(args.attempt) or not SLOT.fullmatch(args.slot):
        raise ValueError("배정 키와 S번호 슬롯을 확인하세요")
    if args.env is not None and not ENV_ID.fullmatch(args.env):
        raise ValueError("승인된 Cloud 환경 ID를 입력하세요")
    body = Path(args.message_file).read_text(encoding="utf-8-sig").strip()
    if not body or len(body.encode("utf-8")) > 16_000 or "\0" in body:
        raise ValueError("배정 전문은 비어 있지 않은 16,000바이트 이하 UTF-8 파일이어야 합니다")
    executable = check_cli(options=("--cloud", "--no-daemon", "--env"))
    check_branch(args.branch, args.base)
    prompt = (
        f"[Cloud 배정 #{args.issue} · {args.slot} · {args.attempt}]\n"
        f"저장소: {REPO}\n전용 브랜치: {args.branch}\n배정 기준 SHA: {args.base}\n"
        "시작 전에 실제 origin, HEAD와 작업 트리 상태를 확인하세요. 저장소가 다르거나 작업 트리가 "
        "깨끗하지 않으면 중단하세요. 원격 전용 브랜치와 배정 SHA를 대조하고 지정 브랜치를 "
        "체크아웃한 뒤 HEAD가 정확한 기준 SHA일 때만 구현하세요. 초기 브랜치가 Cloud 작업용 "
        "이름이고 전용 로컬 ref가 없다면 원격 ref와 SHA를 확인한 뒤 같은 SHA에서 전용 브랜치를 만드세요. "
        "전용 브랜치를 확인할 수 없거나 SHA가 다르면 다른 브랜치를 변경하지 말고 차단 사유를 보고하세요. "
        "AGENTS.md와 아래 배정 전문을 따르세요. 끝에 있는 배정 키까지 확인한 뒤 작업을 시작하세요. "
        "전문을 확인했다는 응답의 첫 비어 있지 않은 줄에 다음 한 줄을 그대로 적으세요.\n"
        f"{RECEIPT_PREFIX}{args.attempt}\n\n"
        f"{body}\n\n배정 전문 수신 표식: {args.attempt}"
    )
    command = new_cloud_args(executable, ("--no-daemon",), args.env,
                             project_default=getattr(args, "project_default", args.env is None))
    return [*command, "--", prompt]


def resume_args(thread_id):
    require_terminal()
    if not SESSION_ID.fullmatch(thread_id):
        raise ValueError("대화형 Cloud 세션의 전체 ID가 필요합니다")
    executable = check_cli("resume", options=("--cloud", "--no-daemon"))
    return [executable, "resume", "--no-daemon", "--cloud", thread_id]


def _unique_json_fields(pairs):
    fields = dict(pairs)
    if len(fields) != len(pairs):
        raise ValueError("duplicate JSON fields")
    return fields


def _reject_json_constant(_constant):
    raise ValueError("invalid JSON constant")


def _resume_events(stream):
    for number, line in enumerate(stream, 1):
        if not line.endswith(b"\n"):
            raise ValueError("Cloud JSONL의 마지막 줄에 개행이 필요합니다")
        try:
            encoding = "utf-8-sig" if number == 1 else "utf-8"
            event = json.loads(line.decode(encoding), object_pairs_hook=_unique_json_fields,
                               parse_constant=_reject_json_constant)
        except (ValueError, RecursionError):
            raise ValueError(f"Cloud JSONL의 {number}번째 줄이 올바르지 않습니다") from None
        if not isinstance(event, dict) or not isinstance(event.get("type"), str):
            raise ValueError(f"Cloud JSONL의 {number}번째 줄에 이벤트 종류가 필요합니다")
        yield event


def _worker_receipt(text, attempt):
    first_line = None
    for line in text.replace("\r\n", "\n").split("\n"):
        stripped = line.strip()
        if not stripped:
            continue
        if first_line is None:
            first_line = line.rstrip(" \t")
        if stripped.startswith(RECEIPT_PREFIX.rstrip()):
            key = stripped.removeprefix(RECEIPT_PREFIX)
            if not ASSIGNMENT_KEY.fullmatch(key):
                raise ValueError("Cloud 작업자 수신 표식의 배정 키 형식이 올바르지 않습니다")
            if key != attempt:
                raise ValueError("Cloud 작업자 수신 표식의 배정 키가 장부와 일치하지 않습니다")
    return first_line == f"{RECEIPT_PREFIX}{attempt}"


def inspect_resume_events(stream, thread_id, attempt):
    """Read one saved stdout stream for a known Cloud thread and assignment."""
    events = _resume_events(stream)
    opened = next(events, {})
    observed_id = opened.get("thread_id")
    if (opened.get("type") != "thread.started" or opened.keys() != {"type", "thread_id"}
            or not isinstance(observed_id, str) or not SESSION_ID.fullmatch(observed_id)
            or observed_id.lower() != thread_id.lower()):
        raise ValueError("첫 Cloud 이벤트에서 장부의 세션 UUID를 확인할 수 없습니다")
    if next(events, None) != {"type": "turn.started"}:
        raise ValueError("Cloud 세션 재개 뒤에 턴 접수 이벤트가 필요합니다")

    outcome = None
    stream_error = False
    worker_receipt = False
    workspace_blocked = False
    items = {}
    for event in events:
        kind = event["type"]
        if outcome is not None:
            raise ValueError("Cloud 턴 종료 뒤에 다른 이벤트가 있습니다")
        if kind == "turn.completed" and event.keys() == {"type", "usage"}:
            usage = event["usage"]
            if (stream_error or not isinstance(usage, dict) or usage.keys() != USAGE_FIELDS
                    or any(type(value) is not int or not 0 <= value < 2**63 for value in usage.values())):
                raise ValueError("Cloud 턴 완료 이벤트가 스트림과 일치하지 않습니다")
            outcome = "completed"
        elif kind == "turn.failed" and event.keys() == {"type", "error"}:
            error = event["error"]
            if (not isinstance(error, dict) or error.keys() != {"message"}
                    or not isinstance(error["message"], str)):
                raise ValueError("Cloud 턴 실패 이벤트가 올바르지 않습니다")
            outcome = "failed"
        elif kind == "error" and event.keys() == {"type", "message"} and isinstance(event["message"], str):
            stream_error = True
        elif kind in ITEM_EVENTS and event.keys() == {"type", "item"}:
            item = event["item"]
            if not isinstance(item, dict):
                raise ValueError("Cloud 턴의 항목 이벤트가 올바르지 않습니다")
            item_id, item_type = item.get("id"), item.get("type")
            if (not isinstance(item_id, str) or not item_id
                    or not isinstance(item_type, str) or item_type not in ITEM_TYPES):
                raise ValueError("Cloud 턴의 항목 ID 또는 종류가 올바르지 않습니다")
            previous_type, previously_completed = items.get(item_id, (item_type, False))
            if previous_type != item_type or previously_completed:
                raise ValueError("Cloud 턴에서 같은 항목의 종류 또는 순서가 충돌합니다")
            completed = kind == "item.completed"
            items[item_id] = (item_type, completed)
            if item_type == "agent_message":
                text, phase = item.get("text"), item.get("phase")
                if (item.keys() - {"type", "id", "text", "phase"} or not isinstance(text, str)
                        or phase not in (None, "commentary", "partial_answer", "final_answer")):
                    raise ValueError("Cloud 작업자 메시지 항목이 올바르지 않습니다")
                if completed and phase != "partial_answer":
                    worker_receipt = _worker_receipt(text, attempt) or worker_receipt
                    marker = f"{WORKSPACE_BLOCK_PREFIX}{attempt}"
                    workspace_blocked = workspace_blocked or any(
                        line.rstrip(" \t") == marker for line in text.splitlines()
                    )
        else:
            raise ValueError("Cloud 턴 이벤트의 종류 또는 순서가 올바르지 않습니다")

    if outcome is None:
        raise ValueError("Cloud 턴 종료 이벤트가 필요합니다")
    result = {"session_reopened": True, "turn_accepted": True, "turn_outcome": outcome,
              "worker_receipt": outcome == "completed" and worker_receipt}
    if result["worker_receipt"] and workspace_blocked:
        result["workspace_blocked"] = True
    return result


def run_session(command):
    try:
        return subprocess.run(command).returncode
    except KeyboardInterrupt:
        return 130
