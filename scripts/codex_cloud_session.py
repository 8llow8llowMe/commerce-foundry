"""Launch and resume interactive Codex Cloud sessions using the public CLI."""

from pathlib import Path
import re
import subprocess
import sys

from codex_cloud_cli import OPTION_DECLARATION, inspect
from codex_cloud_result import ORIGIN, REPO, SHA
from codex_team_local import codex


PROJECT_DEFAULT = "@project-default"
ENV_ID = re.compile(r"[A-Za-z0-9_-]{1,160}")
SESSION_ID = re.compile(r"[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}", re.IGNORECASE)
ASSIGNMENT_KEY = re.compile(r"[A-Za-z0-9_-]{1,160}")
SLOT = re.compile(r"S[1-9][0-9]*")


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
                                timeout=15, check=True)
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
        "AGENTS.md와 아래 배정 전문을 따르세요. 끝에 있는 배정 키까지 확인한 뒤 작업을 시작하세요.\n\n"
        f"{body}\n\n배정 전문 수신 표식: {args.attempt}"
    )
    command = [executable, "--no-daemon", "--cloud"]
    if args.env is not None:
        command.extend(("--env", args.env))
    return [*command, "--", prompt]


def resume_args(thread_id):
    require_terminal()
    if not SESSION_ID.fullmatch(thread_id):
        raise ValueError("대화형 Cloud 세션의 전체 ID가 필요합니다")
    executable = check_cli("resume", options=("--cloud", "--no-daemon"))
    return [executable, "resume", "--no-daemon", "--cloud", thread_id]


def run_session(command):
    try:
        return subprocess.run(command).returncode
    except KeyboardInterrupt:
        return 130
