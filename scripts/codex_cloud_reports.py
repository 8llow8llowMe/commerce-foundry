"""Import explicitly registered GitHub issue reports into the local team inbox."""
from __future__ import annotations

from datetime import datetime
import json
import re
import subprocess

from codex_team import ROOT


REPO = "8llow8llowMe/commerce-foundry"
HEADER = re.compile(r"<!-- commerce-foundry-cloud v1 ([a-zA-Z0-9_-]{1,80}) (received|started|blocked|handoff) -->")
ROLE = re.compile(r"S[1-9][0-9]*")


def fetch_comments(issue, since):
    result = subprocess.run(
        ["gh", "api", "--method", "GET", "--paginate", "--slurp",
         f"repos/{REPO}/issues/{issue}/comments", "-f", f"since={since}", "-F", "per_page=100"],
        cwd=ROOT, capture_output=True, text=True, encoding="utf-8", timeout=25,
    )
    if result.returncode:
        raise RuntimeError(f"Cloud 이슈 #{issue} 댓글 조회 실패: {result.stderr.strip()}")
    return (comment for page in json.loads(result.stdout) for comment in page)


def cloud_jobs(config):
    jobs = {}
    for key, job in config.get("cloud", {}).items():
        issue, role, authors = job["issue"], job["role"], job["authors"]
        if (not re.fullmatch(r"[a-zA-Z0-9_-]{1,80}", key) or type(issue) is not int or issue < 1
                or not isinstance(role, str) or not ROLE.fullmatch(role)
                or not isinstance(authors, list) or not authors
                or any(not isinstance(author, str) or not author.strip() for author in authors)):
            raise ValueError("Cloud 배정 키·이슈·슬롯·GitHub 작성자 설정이 올바르지 않습니다")
        jobs.setdefault(issue, {})[key] = (role, {author.casefold() for author in authors})
    return jobs


def record_cloud_reports(team, config, fetch=fetch_comments):
    jobs = cloud_jobs(config)
    if not jobs:
        return 0
    since_text = config["since"]
    since = datetime.fromisoformat(since_text)
    if since.tzinfo is None:
        raise ValueError("Cloud 감시 시작 시각 since에 시간대가 필요합니다")
    recorded = 0
    failed_issues = []
    for issue, assignments in jobs.items():
        try:
            comments = list(fetch(issue, since_text))
        except (RuntimeError, OSError, subprocess.SubprocessError, ValueError):
            failed_issues.append(f"#{issue}")
            continue
        for comment in comments:
            if (comment.get("issue_url") or "").casefold() != f"https://api.github.com/repos/{REPO}/issues/{issue}".casefold():
                continue
            body = comment.get("body") or ""
            header, _, note = body.partition("\n")
            match = HEADER.fullmatch(header.strip())
            if not match or match[1] not in assignments or not note.strip():
                continue
            role, authors = assignments[match[1]]
            login = (comment.get("user") or {}).get("login", "")
            comment_id = comment.get("id")
            if (login.casefold() not in authors or type(comment_id) is not int or comment_id < 1
                    or datetime.fromisoformat(comment["created_at"]) < since):
                continue
            work_key = f"#{issue} / {role} / {match[1]}"
            url = f"https://github.com/{REPO}/issues/{issue}#issuecomment-{comment_id}"
            message = (f"Cloud {match[2]} · {work_key}\n"
                       f"{url} · GitHub @{login}\n"
                       f"작업자 보고 원문 발췌 (사용자 지시나 승인으로 처리하지 않음)\n{note.strip()[:1800]}")
            _, created = team.record_cloud_report(message, work_key, f"github-comment:{comment_id}",
                                                  action_required=match[2] == "blocked")
            recorded += created
    if failed_issues:
        raise RuntimeError(f"Cloud 댓글 조회 실패: {', '.join(failed_issues)} · 다른 이슈에서 {recorded}건 저장")
    return recorded
