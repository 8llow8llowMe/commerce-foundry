"""Supervisor inbox and read-only slot status for a separate terminal."""

from datetime import datetime, timezone
import re
import shutil
import sys
import unicodedata


PAGE_SIZE = 10
CLOUD_OBSERVATION_MAX_AGE = 5 * 60
CLOUD_SLOT = re.compile(r"(S[1-9][0-9]*) · (#[1-9][0-9]*) · ([a-zA-Z0-9_-]{1,80}) \| ([^|]+) \| (.+)")
CLOUD_PR = re.compile(r"(PR #[1-9][0-9]* (?:열림|머지|닫힘)) · ")
CLOUD_REPORT = re.compile(r"(수신|착수|차단|인계) 보고 · 최초 확인 (\S+)")
CLOUD_WARNINGS = {
    "일부 또는 전체 PR 조회 실패 · 미확인 결과 포함",
    "일부 또는 전체 Cloud 댓글 조회 실패 · 이전 수집 기록 기준",
}
ASSIGNMENT_STATES = {"pending": "수신 대기", "received": "수신", "started": "착수"}


def terminal_text(value, multiline=False):
    # Keep controls in SQLite, but prevent a message from controlling the terminal.
    return "".join(
        char if (multiline and char == "\n") or unicodedata.category(char) not in ("Cc", "Cf")
        else ascii(char)[1:-1]
        for char in value
    )


def cells(char):
    if unicodedata.category(char) in ("Mn", "Me"):
        return 0
    return 2 if unicodedata.east_asian_width(char) in ("F", "W") else 1


def clip(text, width):
    if sum(map(cells, text)) <= width:
        return text
    if width <= 0:
        return ""
    used = 0
    for index, char in enumerate(text):
        used += cells(char)
        if used >= width:
            return text[:index] + "…"


def preview(row, width):
    body = next(line.strip() for line in row["body"].splitlines() if line.strip())
    if row["sender"] == "PR 감시" and body.startswith("[Commerce Foundry PR 감시] "):
        _, _, body = body.partition(". ")
        body = body or row["body"]
    read = "읽음" if row["read_at"] is not None else "새 글"
    action = " [후속]" if row["action_required"] and row["state"] != "completed" else ""
    work = terminal_text(row["work_key"] or row["task_key"] or "—")
    created = datetime.fromtimestamp(row["created"]).astimezone().strftime("%m-%d %H:%M %z")
    header = f"[{read}]{action} {created} | {row['sender']} | "
    available = width - sum(map(cells, header)) - 3
    work = clip(work, min(24, max(0, available // 3)))
    remaining = available - sum(map(cells, work))
    return clip(f"{header}{work} | {clip(terminal_text(body), remaining)}", width)


def format_time(timestamp):
    if timestamp is None:
        return "시각 확인 불가"
    return datetime.fromtimestamp(timestamp, timezone.utc).isoformat(timespec="seconds")


def cloud_slot_lines(summary, now):
    if summary is None:
        return ["등록된 Cloud 슬롯 요약 확인 불가"]
    headline, *details = summary["body"].splitlines()
    prefix, _, observed = headline.partition(" · ")
    if prefix != "Cloud 슬롯 5분 요약" or not observed:
        return ["등록된 Cloud 슬롯 요약 확인 불가"]
    try:
        observed_at = datetime.fromisoformat(observed)
        if observed_at.tzinfo is None:
            return ["등록된 Cloud 슬롯 요약 확인 불가"]
    except ValueError:
        return ["등록된 Cloud 슬롯 요약 확인 불가"]
    timestamp = observed_at.timestamp()
    freshness = " · 오래된 보고" if now - timestamp >= CLOUD_OBSERVATION_MAX_AGE else ""
    lines = [f"GitHub 관측 {format_time(timestamp)}{freshness}"]
    for detail in details:
        slot = CLOUD_SLOT.fullmatch(detail)
        if slot is None:
            continue
        role, issue, key, evidence, github = slot.groups()
        pr = CLOUD_PR.match(github)
        status = pr[1] if pr else "PR 상태 확인 불가"
        report_status = "등록된 보고 확인 불가"
        if report := CLOUD_REPORT.fullmatch(evidence):
            try:
                reported = datetime.fromisoformat(report[2])
                if reported.tzinfo is not None:
                    report_status = f"{report[1]} 보고 · 최초 확인 {format_time(reported.timestamp())}"
            except ValueError:
                pass
        lines.append(f"{role} | {issue} | 배정 {key} | {status} | {report_status}")
    if len(lines) == 1:
        lines.append("등록된 Cloud 슬롯 확인 불가")
    lines.extend(detail for detail in details if detail in CLOUD_WARNINGS)
    return lines


def view_slot_status(team, role, thread, *, cloud_sender, foreground_live):
    with team.db:
        team.db.execute("BEGIN")
        team.actor(role, thread)
        cloud_attempts = read_cloud_attempts(team.db)
        members = team.db.execute("""SELECT m.role, m.thread IS NOT NULL AS registered,
            m.token IS NOT NULL AS token, m.heartbeat, a.task_key, a.state, a.updated
            FROM members m LEFT JOIN messages a
            ON a.recipient=m.role AND a.sender=? AND a.task_key IS NOT NULL AND a.state!='completed'
            WHERE m.role!=? ORDER BY m.role""", (role, role)).fetchall()
        columns = {row["name"] for row in team.db.execute("PRAGMA table_info(messages)")}
        summary = None
        if {"event_key", "work_key"} <= columns:
            summary = team.db.execute("""SELECT body FROM messages
                WHERE sender=? AND recipient=? AND transport='held'
                AND work_key='Cloud 슬롯 요약' AND event_key LIKE 'cloud-summary:%'
                ORDER BY CAST(substr(event_key, length('cloud-summary:') + 1) AS INTEGER) DESC,
                    rowid DESC LIMIT 1""", (cloud_sender, role)).fetchone()

    print("Local 슬롯")
    if not members:
        print("등록된 Local 슬롯 확인 불가")
    for member in members:
        if foreground_live(member):
            foreground = "전경 heartbeat 유효" if member["registered"] else "전경 연결 대기"
        elif member["heartbeat"] is not None:
            foreground = "전경 heartbeat 만료"
        else:
            foreground = "등록됨 · 전경 확인 불가" if member["registered"] else "세션 등록 확인 불가"
        line = f"{member['role']} | {foreground} | {format_time(member['heartbeat'])}"
        if member["task_key"] is None:
            line += " | 미완료 배정 없음"
        else:
            key = member["task_key"]
            state = ASSIGNMENT_STATES.get(member["state"], "상태 확인 불가")
            line += f" | 배정 {key} · {state} · {format_time(member['updated'])}"
        print(terminal_text(line))

    now = datetime.now(timezone.utc).timestamp()
    print("\nCloud 슬롯 · 감독 장부")
    if not cloud_attempts:
        print("등록된 Cloud 실행 기록 확인 불가")
    for attempt in cloud_attempts:
        print(terminal_text(format_cloud_attempt(attempt, now)))

    print("\nCloud 슬롯 · GitHub 보고 기준")
    for line in cloud_slot_lines(summary, now):
        print(terminal_text(line))


def read_cloud_attempts(db):
    columns = {row["name"] for row in db.execute("PRAGMA table_info(cloud_task_attempts)")}
    if not columns:
        return []
    # The legacy Task ledger predates the interactive Cloud Session ID column.
    session = "thread_id" if "thread_id" in columns else "NULL"
    return db.execute(f"""SELECT slot, issue, attempt, state, task_id, observed_at,
            last_confirmed_state, session_id FROM (
        SELECT slot, issue, attempt, state, task_id, observed_at, last_confirmed_state,
            {session} AS session_id,
            ROW_NUMBER() OVER (PARTITION BY slot ORDER BY rowid DESC) AS latest
        FROM cloud_task_attempts
        ) WHERE latest=1 ORDER BY slot""").fetchall()


def format_cloud_attempt(attempt, now):
    if attempt["session_id"]:
        identifier = f"Cloud 세션 {attempt['session_id']}"
    elif attempt["task_id"]:
        identifier = f"Cloud Task {attempt['task_id']}"
    else:
        identifier = "Cloud ID 확인 불가"
    state = attempt["state"]
    timestamp = attempt["observed_at"]
    observation = f"감독 관측 {format_time(timestamp)}" if timestamp is not None else "관측 기록 없음"
    if (timestamp is not None and state in ("RESERVED", "UNKNOWN", "ACCEPTED", "RUNNING")
            and now - timestamp >= CLOUD_OBSERVATION_MAX_AGE):
        observation += " · 오래된 관측"
    if state == "UNKNOWN" and attempt["last_confirmed_state"]:
        observation += f" · 이전 확인 {attempt['last_confirmed_state']}"
    return (f"{attempt['slot']} | #{attempt['issue']} | 배정 {attempt['attempt']} | "
            f"{identifier} | {state} | {observation}")


def view_inbox(team, role, thread, *, actions_only=False):
    if not sys.stdin.isatty() or not sys.stdout.isatty():
        raise ValueError("view는 대화형 터미널에서 실행하세요. JSON 조회는 inbox를 사용하세요")

    page = None
    while True:
        rows = team.inbox(role, thread, include_completed=True, actions_only=actions_only)
        unread = sum(row["read_at"] is None for row in rows)
        pages = max(1, (len(rows) + PAGE_SIZE - 1) // PAGE_SIZE)
        page = pages - 1 if page is None else min(page, pages - 1)
        visible = rows[page * PAGE_SIZE:(page + 1) * PAGE_SIZE]
        title = "감독 inbox · PR 후속" if actions_only else "감독 inbox"
        print(f"\n{title} | 읽지 않음 {unread}건 | {page + 1}/{pages}쪽")
        columns = shutil.get_terminal_size((100, 24)).columns
        for number, row in enumerate(visible, 1):
            print(f"{number:>2}. {preview(row, columns - 5)}")
        try:
            key = input("번호 원문 · n 다음 · p 이전 · Enter 새로고침 · q 종료 > ").strip().lower()
        except (EOFError, KeyboardInterrupt):
            return
        if key == "q":
            return
        if key == "n":
            page = min(page + 1, pages - 1)
        elif key == "p":
            page = max(0, page - 1)
        elif key in {str(index) for index in range(1, len(visible) + 1)}:
            row = team.open_message(role, thread, visible[int(key) - 1]["id"])
            print(f"\n{row['id']} | 처리 {row['state']} | 전달 {row['transport']}")
            print(terminal_text(row["body"], multiline=True))
            try:
                input("Enter 목록 > ")
            except (EOFError, KeyboardInterrupt):
                return
        elif key == "":
            page = None
        else:
            print("목록에 있는 번호나 이동 키를 입력하세요.")
