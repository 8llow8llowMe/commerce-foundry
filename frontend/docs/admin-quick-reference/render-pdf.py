"""Render the Korean operator manual using Pandoc, Chromium, and local fonts."""

import argparse
from functools import partial
from html import escape
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from io import BytesIO
from pathlib import Path
import re
import shutil
import subprocess
from tempfile import TemporaryDirectory
from threading import Thread

from playwright.sync_api import sync_playwright
from pypdf import PdfWriter


MANUAL = Path(__file__).resolve().parent
PDF = MANUAL.parents[1] / "apps/admin/public/manuals/admin-quick-reference-ko.pdf"


def markdown_html(source):
    return subprocess.run(
        ["pandoc", "--from=gfm", "--to=html5", "--wrap=none"],
        input=source,
        text=True,
        capture_output=True,
        check=True,
    ).stdout


def manual_html():
    cover = (MANUAL / "README.md").read_text(encoding="utf-8")
    guide = (MANUAL / "verified-workflows.md").read_text(encoding="utf-8")
    date = re.search(r"화면 기준 (\d{4}-\d{2}-\d{2})", cover)
    if date is None:
        raise ValueError("README.md must contain the manual baseline date")
    title = cover.splitlines()[0].removeprefix("# ")
    cover = cover.replace("](verified-workflows.md#", "](#")
    chapters = guide[guide.index("\n## ") :]
    html = f"""<!DOCTYPE html>
<html lang="ko">
<head>
<meta charset="utf-8">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'self'; img-src 'self'">
<title>{escape(title)}</title>
<link rel="stylesheet" href="print.css">
</head>
<body>
<div class="cover">{markdown_html(cover)}</div>
<main>{markdown_html(chapters)}</main>
</body>
</html>
"""
    return html, title, date.group(1)


class QuietHandler(SimpleHTTPRequestHandler):
    def log_message(self, format, *args):
        pass


def print_pdf(directory, chromium):
    raw_pdf = directory / "printed.pdf"
    handler = partial(QuietHandler, directory=directory)
    with ThreadingHTTPServer(("127.0.0.1", 0), handler) as server:
        thread = Thread(target=server.serve_forever)
        thread.start()
        try:
            origin = f"http://127.0.0.1:{server.server_port}"
            with sync_playwright() as playwright:
                browser = playwright.chromium.launch(executable_path=chromium)
                try:
                    page = browser.new_page()
                    page.route("**/*", lambda route: (
                        route.continue_()
                        if route.request.url.startswith(origin + "/")
                        else route.abort()
                    ))
                    page.goto(origin + "/manual.html", wait_until="load")
                    page.evaluate("document.fonts.ready")
                    errors = page.evaluate("""() => [
                      ...Array.from(document.images)
                        .filter(image => !image.complete || !image.naturalWidth)
                        .map(image => image.getAttribute('src')),
                      ...Array.from(document.querySelectorAll('a[href^="#"]'))
                        .filter(link => !document.getElementById(decodeURIComponent(link.hash.slice(1))))
                        .map(link => link.getAttribute('href')),
                    ]""")
                    if errors:
                        raise ValueError(f"Missing image or chapter destination: {errors}")
                    page.pdf(
                        path=raw_pdf,
                        prefer_css_page_size=True,
                        print_background=True,
                        tagged=True,
                    )
                finally:
                    browser.close()
        finally:
            server.shutdown()
            thread.join()
    return raw_pdf


def export_pdf(chromium, output):
    html, title, date = manual_html()
    with TemporaryDirectory(prefix="cf-admin-manual-") as temporary:
        directory = Path(temporary)
        (directory / "manual.html").write_text(html, encoding="utf-8")
        shutil.copy(MANUAL / "print.css", directory)
        shutil.copytree(MANUAL / "images", directory / "images")
        raw_pdf = print_pdf(directory, chromium)
        writer = PdfWriter(clone_from=raw_pdf, keep_initial_header=True)
        pdf_date = f"D:{date.replace('-', '')}000000Z"
        writer.metadata = {
            "/Title": title,
            "/Subject": "Commerce Foundry 어드민 빠른 참조",
            "/CreationDate": pdf_date,
            "/ModDate": pdf_date,
        }
        writer.generate_file_identifiers()
        buffer = BytesIO()
        writer.write(buffer)
        output.parent.mkdir(parents=True, exist_ok=True)
        output.write_bytes(buffer.getvalue())
        if output.resolve() == PDF:
            output.parent.chmod(0o755)
            output.chmod(0o644)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--chromium", default="chromium", help="Chromium executable path")
    parser.add_argument("--output", type=Path, default=PDF, help="destination PDF path")
    arguments = parser.parse_args()
    executable = shutil.which(arguments.chromium)
    if executable is None:
        parser.error(f"Chromium executable not found: {arguments.chromium}")
    export_pdf(executable, arguments.output)
