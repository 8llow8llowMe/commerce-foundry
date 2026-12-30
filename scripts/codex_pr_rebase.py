"""Verify and request an explicitly authorized Cloud PR rebase merge."""
from __future__ import annotations

import json
import re
import subprocess

from codex_cloud_reports import REPO, cloud_jobs
from codex_supervisor_ownership import effect, owner, prepared
from codex_team import ROOT

PR_FIELDS = ("number,url,state,isDraft,isCrossRepository,baseRefName,headRefName,headRefOid,"
             "author,body,title,mergeable,mergeStateStatus,mergeCommit,reviewDecision,"
             "reviewRequests,autoMergeRequest,statusCheckRollup")
SHA = re.compile(r"[0-9a-f]{40}")
WORK_TITLE = re.compile(
    r"\[(?:BE|FE|DOCS|INFRA)\] (?:feat|fix|chore|refactor|docs|test|style): \S(?:[^\r\n]*\S)?"
)
WORKFLOWS = {
    "backend-ci": ("Gradle check", "실행된 테스트 건수 집계"),
    "frontend-ci": ("Test", "Test count"),
    "codex-team-check": ("독립 세션 도구 회귀 및 Windows 프로세스 종료 검증",),
}



def gh_api(path, *arguments):
    result = subprocess.run(["gh", "api", "--hostname", "github.com", path, *arguments], cwd=ROOT,
                            capture_output=True, text=True, encoding="utf-8", timeout=25,
                            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
    if result.returncode:
        raise RuntimeError(f"GitHub API 조회 실패: {path} ({result.returncode})")
    return json.loads(result.stdout)


def merge_pr(number, head):
    return subprocess.run(["gh", "pr", "merge", str(number), "--repo", f"github.com/{REPO}",
                           "--match-head-commit", head, "--rebase"], cwd=ROOT,
                          capture_output=True, text=True, encoding="utf-8", timeout=25,
                          creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0)).returncode


def opt_in(config):
    """Resolve explicitly opted-in branches to their Cloud assignment and expected CI."""
    branches = {}
    if not any("auto_rebase" in job for job in config["branches"].values()):
        return branches
    cloud = cloud_jobs(config)
    for branch, job in config["branches"].items():
        if "auto_rebase" not in job:
            continue
        workflows = job["auto_rebase"]
        issue, cloud_key = job["issue"], job.get("cloud_key")
        assignment = cloud.get(issue, {}).get(cloud_key) if type(issue) is int and isinstance(cloud_key, str) else None
        if (not isinstance(workflows, list) or not workflows
                or any(not isinstance(name, str) or name not in WORKFLOWS for name in workflows)
                or not assignment or assignment[0] != job["role"]):
            raise ValueError(f"자동 rebase Cloud 배정 또는 CI 설정 오류: {branch}")
        branches[branch] = (set(workflows), assignment[1])
    return branches


def sections(body):
    """Read Markdown sections from visible text, ignoring code fences and HTML comments."""
    result = {}
    headings = []
    current = None
    fence = None
    for line in re.sub(r"<!--.*?-->", "", body, flags=re.S).splitlines():
        marker = re.match(r"^ {0,3}(\x60{3,}|~{3,})(.*)$", line)
        if fence:
            if (marker and marker[1][0] == fence[0] and len(marker[1]) >= len(fence)
                    and not marker[2].strip()):
                fence = None
            continue
        if marker:
            fence = marker[1]
            continue
        if re.match(r"^#{1,6} +", line):
            current = line.strip()
            headings.append(current)
            result[current] = []
        elif current is not None and line.strip():
            result[current].append(line.strip())
    return headings, result


def filled_template(body, path, *, required_sections=None, filled=()):
    headings, fields = sections(body)
    expected, defaults = sections((ROOT / path).read_text(encoding="utf-8"))
    required = expected[:required_sections]
    if [heading for heading in headings if heading in required] != required:
        return None
    if any(not fields[heading] or fields[heading] == defaults[heading] for heading in filled):
        return None
    return fields


def valid_work_title(title):
    return isinstance(title, str) and WORK_TITLE.fullmatch(title) is not None


def linked_issue(pr, number, api):
    fields = filled_template(pr.get("body") or "", ".github/PULL_REQUEST_TEMPLATE.md",
                             filled=("## 📝 작업 내용", "### 주요 변경 사항", "## 검증 내역"))
    if (fields is None or fields["## 연관된 이슈"] != [f"Issue Number: #{number}"]
            or not valid_work_title(pr.get("title"))):
        return False
    issue = api(f"repos/{REPO}/issues/{number}")
    if (issue.get("html_url") != f"https://github.com/{REPO}/issues/{number}"
            or "pull_request" in issue or issue.get("state") != "open"
            or not valid_work_title(issue.get("title"))):
        return False
    for kind in ("feature", "bug"):
        path = f".github/ISSUE_TEMPLATE/{kind}-issue.md"
        headings, _ = sections((ROOT / path).read_text(encoding="utf-8"))
        if filled_template(issue.get("body") or "", path, required_sections=3, filled=headings[:3]):
            return True
    return False


def successful(obj):
    return ((obj.get("status") or "").casefold() == "completed"
            and (obj.get("conclusion") or "").casefold() == "success")


def test_job(name, workflow):
    return name == "test" or (workflow == "backend-ci" and name.startswith("test (") and name.endswith(")"))


def workflow_succeeded(pr, workflow, api):
    head, branch = pr["headRefOid"], pr["headRefName"]
    results = api(f"repos/{REPO}/actions/workflows/{workflow}.yml/runs"
                  f"?event=pull_request&head_sha={head}&per_page=100")
    runs = results["workflow_runs"]
    if results["total_count"] != len(runs):
        return False
    matching = [run for run in runs if run.get("event") == "pull_request" and run.get("head_sha") == head
                and run.get("head_branch") == branch
                and (run.get("head_repository") or {}).get("full_name") == REPO
                and run.get("path") == f".github/workflows/{workflow}.yml"
                and (not run.get("pull_requests")
                     or any(item.get("number") == pr["number"] for item in run["pull_requests"]))]
    if not matching:
        return False
    run = max(matching, key=lambda item: item["id"])
    if not successful(run):
        return False
    response = api(f"repos/{REPO}/actions/runs/{run['id']}/attempts/{run['run_attempt']}/jobs?per_page=100")
    jobs = response["jobs"]
    if response["total_count"] != len(jobs):
        return False
    # GitHub can omit pull_requests in the runs endpoint. Match this run's job URLs
    # against the exact PR rollup as well as the run's repository, branch and SHA.
    urls = {check.get("detailsUrl") for check in pr["statusCheckRollup"]
            if check.get("workflowName") == workflow and check.get("detailsUrl") and successful(check)}
    checks = [job for job in jobs if job.get("name") == "check"]
    tests = [job for job in jobs if test_job(job.get("name", ""), workflow)]
    required = set(WORKFLOWS[workflow])
    return (bool(tests) and (workflow == "codex-team-check" or bool(checks))
            and all(job.get("head_sha") == head and job.get("html_url") in urls and successful(job)
                    for job in checks + tests)
            and all(required <= {step.get("name") for step in job.get("steps", []) if successful(step)}
                    for job in tests))


def eligible(pr, listed, authors):
    number, branch, head = listed["number"], listed["headRefName"], listed["headRefOid"]
    return (type(number) is int and number > 0 and pr.get("number") == number
            and pr.get("url") == f"https://github.com/{REPO}/pull/{number}"
            and pr.get("baseRefName") == "develop" and pr.get("state") == "OPEN"
            and pr.get("isCrossRepository") is False and pr.get("isDraft") is False
            and pr.get("headRefName") == branch and pr.get("headRefOid") == head and SHA.fullmatch(head)
            and (pr.get("author") or {}).get("login", "").casefold() in authors
            and pr.get("mergeable") == "MERGEABLE" and pr.get("mergeStateStatus") == "CLEAN"
            and pr.get("reviewDecision") in ("", "APPROVED") and pr.get("reviewRequests") == []
            and "autoMergeRequest" in pr and pr["autoMergeRequest"] is None)


def ci_succeeded(pr, workflows, api):
    checks = pr.get("statusCheckRollup") or []
    if not checks or not all(
        check.get("state") == "SUCCESS" or (check.get("status") == "COMPLETED"
            and check.get("conclusion") in {"SUCCESS", "SKIPPED", "NEUTRAL"})
        for check in checks
    ):
        return False
    return all(workflow_succeeded(pr, name, api) for name in sorted(workflows))


def changed_paths_covered(files, workflows):
    # GitHub returns at most 300 changed files and only on the compare's first page.
    if not isinstance(files, list) or not 0 < len(files) < 300:
        return False
    paths = {file["filename"] for file in files}
    paths.update(file["previous_filename"] for file in files if file.get("previous_filename"))
    if any(path.startswith((".github/workflows/", ".github/actions/", ".github/scripts/")) for path in paths):
        return False
    required = set()
    if any(path.startswith("backend/") for path in paths):
        required.add("backend-ci")
    if any(path.startswith("frontend/") for path in paths):
        required.add("frontend-ci")
    if any(re.fullmatch(r"scripts/[^/]+\.py", path) or path == ".codex/agent-models.json"
           or path.startswith((".codex/agents/", ".claude/agents/", ".claude/skills/", ".agents/", ".cursor/agents/"))
           for path in paths):
        required.add("codex-team-check")
    return required <= workflows


def current_base_is_ancestor(head, workflows, api):
    ref = f"repos/{REPO}/git/ref/heads/develop"
    base = api(ref)["object"]["sha"]
    if not SHA.fullmatch(base) or base == head:
        return False
    compare = api(f"repos/{REPO}/compare/{base}...{head}?per_page=1")
    return (compare.get("status") == "ahead" and compare.get("behind_by") == 0
            and (compare.get("merge_base_commit") or {}).get("sha") == base
            and changed_paths_covered(compare.get("files"), workflows)
            and api(ref)["object"]["sha"] == base)


def can_direct_rebase(number, head, api):
    owner, name = REPO.split("/")
    query = f"""{{
        repository(owner: "{owner}", name: "{name}") {{
            mergeQueue(branch: "develop") {{ id }}
            pullRequest(number: {number}) {{
                baseRefName
                headRefOid
                timelineItems(last: 1, itemTypes: [BASE_REF_CHANGED_EVENT]) {{ nodes {{ __typename }} }}
            }}
        }}
    }}"""
    repository = api("graphql", "-f", f"query={query}")["data"]["repository"]
    pr = repository.get("pullRequest") or {}
    # Retargeting can leave successful Actions jobs from the previous base on the same HEAD.
    return (repository["mergeQueue"] is None and pr.get("baseRefName") == "develop"
            and pr.get("headRefOid") == head and (pr.get("timelineItems") or {}).get("nodes") == [])


def request_rebase(team, pr, job, fetch, merge, generation=None):
    number, head = pr["number"], pr["headRefOid"]
    summary = (f"{job['role']} · #{job['issue']} / PR #{number} · {pr['headRefName']} · HEAD {head}\n"
               f"{pr['url']}")
    with effect(team, generation=generation):
        if not team.reserve_auto_rebase(number, head, f"#{job['issue']} / PR #{number}", summary):
            return False
        try:
            status = merge(number, head)
            note = "명령 응답 후 GitHub 머지 확인 대기" if status == 0 else f"머지 명령 종료 코드 {status}"
        except subprocess.TimeoutExpired:
            note = "머지 명령 시간 초과"
        except OSError:
            note = "머지 명령 실행 오류"
    team.annotate_auto_rebase(number, f"{note}\n{summary}")
    try:
        outcome = fetch("view", str(number), "--json", "number,state,headRefOid,mergeCommit")
    except (RuntimeError, ValueError, OSError, subprocess.SubprocessError):
        return True
    reconcile(team, outcome)
    return True


def reconcile(team, pr):
    merged = (pr.get("mergeCommit") or {}).get("oid") or ""
    if pr["state"] == "MERGED" and SHA.fullmatch(merged):
        team.confirm_auto_rebase(pr["number"], pr["headRefOid"], merged)


def run_auto_rebase(team, config, branches, prs, fetch, api=gh_api, merge=merge_pr, *, generation=None):
    snapshot = owner(team.db)
    if generation is None:
        generation = snapshot["generation"] if snapshot else 0
    for pr in prs:
        reconcile(team, pr)
    if not snapshot or not snapshot["thread"] or prepared(team.db, snapshot["generation"]):
        return False
    for listed in prs:
        branch, number = listed["headRefName"], listed["number"]
        if listed["state"] != "OPEN" or branch not in branches or team.auto_rebase_reserved(number):
            continue
        workflows, authors = branches[branch]
        job = config["branches"][branch]
        pr = fetch("view", str(number), "--json", PR_FIELDS)
        if not eligible(pr, listed, authors) or not linked_issue(pr, job["issue"], api):
            continue
        present = {check.get("workflowName") for check in pr.get("statusCheckRollup") or []}
        workflows = workflows | (present & WORKFLOWS.keys())
        if not ci_succeeded(pr, workflows, api):
            continue
        # Recheck mutable PR state and template on the same HEAD after the remote reads.
        latest = fetch("view", str(number), "--json", PR_FIELDS)
        if (eligible(latest, listed, authors)
                and all(latest.get(key) == pr.get(key) for key in ("body", "title", "statusCheckRollup"))
                and can_direct_rebase(number, pr["headRefOid"], api)
                and current_base_is_ancestor(pr["headRefOid"], workflows, api)):
            return request_rebase(team, pr, job, fetch, merge, generation=generation)
    return False
