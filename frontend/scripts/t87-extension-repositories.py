"""T87: multi-repository management + protobuf index through the packaged UI (native host).

  python -B -X utf8 frontend/scripts/t87-extension-repositories.py \
    --package build/release/Shiori --apk "$env:LOCALAPPDATA/Tachidesk/extensions/base(6)-v1.6.76.jar" \
    --out docs/evidence/t87/repositories

The script serves two loopback repositories and never touches the network:

  * repo A is the upstream v2 shape: repo.json advertises index_v2 → a gzip-compressed protobuf
    index.pb that lists a real Komga jar;
  * repo B is the legacy shape: index.min.json (array) + repo.json without index_v2.

It then drives the real 扩展 page: add both repositories, read the merged catalogue, disable and
delete the legacy one, install the extension from the protobuf repository, and read back the
installed version. Every check writes a named assertion into t87-repositories.json.
"""
import argparse
import functools
import gzip
import http.server
import json
import os
import queue
import re
import shutil
import subprocess
import tempfile
import threading
from contextlib import contextmanager
from pathlib import Path

from playwright.sync_api import expect, sync_playwright

ROOT = Path(__file__).resolve().parents[2]
SIGNING_KEY = "feedface" * 8


# --- protobuf (index.pb) ---------------------------------------------------------------

def _varint(value: int) -> bytes:
    out = bytearray()
    while True:
        byte = value & 0x7F
        value >>= 7
        out.append(byte | (0x80 if value else 0))
        if not value:
            return bytes(out)


def _field(number: int, wire: int, payload: bytes) -> bytes:
    tag = _varint((number << 3) | wire)
    if wire == 2:
        return tag + _varint(len(payload)) + payload
    return tag + payload


def _string(number: int, text: str) -> bytes:
    return _field(number, 2, text.encode("utf-8"))


def _message(number: int, body: bytes) -> bytes:
    return _field(number, 2, body)


def _int(number: int, value: int) -> bytes:
    return _field(number, 0, _varint(value))


def _source(language: str, name: str, source_id: int) -> bytes:
    return _int(1, source_id) + _string(2, name) + _string(3, language) + _string(4, "https://loopback.test")


def _extension(name: str, package: str, apk_url: str, code: int, version: str, languages) -> bytes:
    body = (
        _string(1, name)
        + _string(2, package)
        + _message(3, _string(1, apk_url) + _string(2, "https://loopback.test/icon.png"))
        + _string(4, "1.6")
        + _int(5, code)
        + _string(6, version)
        + _int(7, 2)
    )
    for index, language in enumerate(languages, start=1):
        body += _message(8, _source(language, f"{name} {index}", index))
    return body


def build_store(apk_url: str) -> bytes:
    # The jar is served under the upstream naming convention; the host's installer derives the
    # package/version from it when the jar itself carries no Tachiyomi manifest metadata (the real
    # Suwayomi-converted Komga jar does not).
    komga = _extension("Komga", "eu.kanade.tachiyomi.extension.all.komga", apk_url, 10676, "1.6.76", ["all"])
    alpha = _extension(
        "Alpha", "eu.kanade.tachiyomi.extension.all.alpha",
        apk_url.replace("tachiyomi-all.komga-v1.6.76.jar", "tachiyomi-all.alpha-v1.0.0.jar"),
        100, "1.0.0", ["en", "ja"],
    )
    return (
        _string(1, "Loopback Protobuf")
        + _string(2, "LPB")
        + _string(3, SIGNING_KEY)
        + _message(4, _string(1, "https://loopback.test") + _string(2, "https://discord.test/loopback"))
        + _string(5, "https://loopback.test/icon.png")
        + _int(99, 7)
        # One length-delimited field per extension: concatenating the message bodies would produce
        # a single message with duplicate fields, and the parser would silently keep the last one.
        + _message(101, _message(1, komga) + _message(1, alpha))
    )


# --- app harness -----------------------------------------------------------------------

@contextmanager
def app(args, extensions_dir):
    parent = ROOT / "build/t87-run"
    parent.mkdir(parents=True, exist_ok=True)
    run = Path(tempfile.mkdtemp(dir=parent, prefix="run-"))
    shell, data, home, tmp = (run / name for name in ("desktop-shell", "data", "home", "temp"))
    for directory in (shell, data, home / "AppData/Local", home / "AppData/Roaming", tmp, run / "frontend/dist"):
        directory.mkdir(parents=True, exist_ok=True)
    package = args.package
    source = package / "resources/app/desktop-shell"
    shutil.copyfile(source.parent / "package.json", run / "package.json")
    for name in ("main.js", "preload.js", "engine.js", "splash.html", "icon.png"):
        shutil.copyfile(source / name, shell / name)
    shutil.copyfile(package / "frontend/dist/index.html", run / "frontend/dist/index.html")
    shutil.copytree(package / "frontend/dist/assets", run / "frontend/dist/assets")
    env = {k: v for k, v in os.environ.items()
           if not k.upper().startswith(("SHIORI_", "ELECTRON_", "DEBUG"))}
    env.update(
        HOME=str(home), USERPROFILE=str(home), LOCALAPPDATA=str(home / "AppData/Local"),
        APPDATA=str(home / "AppData/Roaming"), TMP=str(tmp), TEMP=str(tmp), TMPDIR=str(tmp),
        NO_PROXY="127.0.0.1,localhost", SHIORI_JAVA=str(package / "runtime/bin/java.exe"),
        SHIORI_ENGINE_DATA_DIR=str(data), SHIORI_ENGINE_LIB_DIR=str(package / "engine/lib"),
        SHIORI_HOST_DIST=str(package / "host"), SHIORI_SKIP_ENGINE_BUILD="1",
        SHIORI_CONTENT_WIDTH="1160", SHIORI_CONTENT_HEIGHT="900",
        JAVA_TOOL_OPTIONS=f'"-Duser.home={home}" "-Djava.io.tmpdir={tmp}" '
                          f'"-Dshiori.extensionsDir={extensions_dir}" -XX:-UsePerfData',
    )
    proc = subprocess.Popen(
        [str(ROOT / "desktop-shell/node_modules/electron/dist/electron.exe"), str(run),
         "--remote-debugging-port=0", "--remote-debugging-address=127.0.0.1",
         "--disable-background-networking"],
        cwd=run, env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
        text=True, encoding="utf-8", errors="replace")
    ready = queue.Queue()

    def drain():
        for line in proc.stdout:
            match = re.search(r"DevTools listening on (ws://127\.0\.0\.1:\d+/devtools/browser/[\w-]+)", line)
            if match:
                ready.put(match.group(1))
        ready.put(None)

    threading.Thread(target=drain, daemon=True).start()
    ws = ready.get(timeout=90)
    assert ws, "Electron exited before exposing a debugging endpoint"
    with sync_playwright() as pw:
        browser = pw.chromium.connect_over_cdp(ws)
        ctx = browser.contexts[0]
        page = ctx.pages[0] if ctx.pages else ctx.wait_for_event("page", timeout=60000)
        page.set_default_timeout(30000)
        yield page
        browser.close()
    proc.terminate()
    try:
        proc.wait(timeout=10)
    except subprocess.TimeoutExpired:
        proc.kill()


# --- main ------------------------------------------------------------------------------

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--package", required=True)
    parser.add_argument("--apk", required=True, help="real extension .jar served by repo A")
    parser.add_argument("--out", required=True)
    args = parser.parse_args()
    args.package = Path(args.package).resolve()
    apk = Path(args.apk).resolve()
    assert apk.exists(), apk
    out = Path(args.out)
    if out.exists() and any(out.iterdir()):
        raise SystemExit(f"--out must be new or empty: {out}")
    out.mkdir(parents=True, exist_ok=True)

    repo_dir = out / "repo"
    (repo_dir / "a/apk").mkdir(parents=True)
    (repo_dir / "b").mkdir()
    shutil.copyfile(apk, repo_dir / "a/apk/tachiyomi-all.komga-v1.6.76.jar")

    handler = functools.partial(http.server.SimpleHTTPRequestHandler, directory=str(repo_dir))
    handler.log_message = lambda *a, **k: None
    server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), handler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    base = f"http://127.0.0.1:{server.server_address[1]}"
    repo_a = f"{base}/a/repo.json"
    repo_b = f"{base}/b/index.min.json"

    # Repo A: upstream v2 shape. The protobuf index is written after the port is known.
    (repo_dir / "a/repo.json").write_text(json.dumps({
        "index_v2": f"{base}/a/index.pb",
        "meta": {
            "name": "Loopback Protobuf",
            "shortName": "LPB",
            "website": "https://loopback.test",
            "signingKeyFingerprint": SIGNING_KEY,
        },
    }, ensure_ascii=False), encoding="utf-8")
    (repo_dir / "a/index.pb").write_bytes(
        gzip.compress(build_store(f"{base}/a/apk/tachiyomi-all.komga-v1.6.76.jar"))
    )

    # Repo B: legacy array + repo.json without index_v2.
    (repo_dir / "b/index.min.json").write_text(json.dumps([{
        "name": "Tachiyomi: Legacy Entry",
        "pkg": "eu.kanade.tachiyomi.extension.all.legacy",
        "apk": "not-used.jar",
        "lang": "all",
        "code": 1,
        "version": "1.0.0",
        "nsfw": 0,
        "sources": [],
    }], ensure_ascii=False), encoding="utf-8")
    (repo_dir / "b/repo.json").write_text(json.dumps({
        "meta": {
            "name": "Loopback Legacy",
            "shortName": "LLG",
            "website": "https://legacy.test",
            "signingKeyFingerprint": "cafebabe" * 8,
        },
    }, ensure_ascii=False), encoding="utf-8")

    extensions_dir = (out / "extensions").resolve()
    extensions_dir.mkdir(exist_ok=True)
    checks = []
    result = {"repoA": repo_a, "repoB": repo_b}
    renderer_errors = []

    def check(name, condition, detail=""):
        checks.append({"check": name, "ok": bool(condition), "detail": str(detail)})

    try:
        with app(args, extensions_dir) as page:
            page.on("pageerror", lambda error: renderer_errors.append(str(error)))
            page.wait_for_selector('[data-library-empty="shelf"], [data-manga-id]', timeout=180000)
            page.click('.rail .rail-item:has-text("更多")')
            page.wait_for_selector('[data-more-entry="extensions"]', timeout=30000)
            page.click('[data-more-entry="extensions"]')
            page.wait_for_selector("[data-repositories-section]", timeout=60000)
            page.wait_for_selector('[data-repositories-state="ready"]', timeout=60000)

            check("首次进入没有仓库", page.get_attribute("[data-repositories-section]", "data-repositories-count") == "0",
                   page.get_attribute("[data-repositories-section]", "data-repositories-count"))
            check("空状态提示可见", page.locator("[data-repositories-empty]").count() == 1)

            # 1. Add repo A (proto via repo.json → index_v2 → index.pb).
            page.fill("[data-repository-add-url]", repo_a)
            page.click('[data-action="repository-add"]')
            page.wait_for_selector("[data-repository-store]", timeout=60000)
            expect(page.locator("[data-repository-store]")).to_have_count(1, timeout=60000)
            check("添加 protobuf 仓库后计数为 1",
                   page.get_attribute("[data-repositories-section]", "data-repositories-count") == "1")
            store_a = page.locator("[data-repository-store]").first
            check("仓库名取自 protobuf 索引",
                   "Loopback Protobuf" in (store_a.inner_text() or ""), store_a.inner_text())
            check("仓库启停状态为已启用",
                   store_a.get_attribute("data-store-enabled") == "true")
            page.wait_for_selector(
                '[data-repository-available][data-package="eu.kanade.tachiyomi.extension.all.komga"]',
                timeout=60000,
            )
            check("合并目录读取到 protobuf 仓库的扩展",
                   page.get_attribute("[data-repositories-section]", "data-repositories-extensions") == "2",
                   page.get_attribute("[data-repositories-section]", "data-repositories-extensions"))
            page.screenshot(path=str(out / "01-repositories.png"), full_page=True)

            # 2. Add repo B (legacy array + repo.json, no index_v2).
            page.fill("[data-repository-add-url]", repo_b)
            page.click('[data-action="repository-add"]')
            expect(page.locator("[data-repository-store]")).to_have_count(2, timeout=60000)
            check("添加旧版仓库后计数为 2",
                   page.get_attribute("[data-repositories-section]", "data-repositories-count") == "2")
            text = page.inner_text("[data-repositories-section]")
            check("旧版仓库名取自 repo.json", "Loopback Legacy" in text, text[:500])
            check("旧版索引条目已列出", "Legacy Entry" in text)

            # 3. Disable repo B → it leaves the merged catalogue.
            store_b = page.locator('[data-repository-store][data-index-url*="/b/repo.json"]')
            check("定位到旧版仓库行", store_b.count() == 1, store_b.count())
            store_b.locator('[data-action="repository-toggle"]').click()
            expect(
                page.locator('[data-repository-store][data-index-url*="/b/repo.json"]')
            ).to_have_attribute("data-store-enabled", "false", timeout=60000)
            page.wait_for_timeout(800)
            check("停用后目录只剩 protobuf 仓库的 2 个扩展",
                   page.get_attribute("[data-repositories-section]", "data-repositories-extensions") == "2",
                   page.get_attribute("[data-repositories-section]", "data-repositories-extensions"))
            skipped = page.locator('[data-repository-store-block][data-store-skipped="true"]')
            check("停用的仓库在目录里标记为跳过", skipped.count() == 1, skipped.count())

            # 4. Delete repo B.
            page.click('[data-repository-store][data-index-url*="/b/repo.json"] [data-action="repository-delete"]')
            page.wait_for_selector("[data-repository-delete-confirm]", timeout=30000)
            page.click('[data-action="repository-delete-run"]')
            expect(page.locator("[data-repository-store]")).to_have_count(1, timeout=60000)
            check("删除后只剩 1 个仓库",
                   page.get_attribute("[data-repositories-section]", "data-repositories-count") == "1")

            # 5. Install the Komga extension from the protobuf repo.
            page.click('[data-repository-available][data-package="eu.kanade.tachiyomi.extension.all.komga"] '
                       '[data-action="repository-store-install"]')
            try:
                page.wait_for_selector('[data-extensions-count="1"]', timeout=180000)
            except Exception:
                page.screenshot(path=str(out / "99-install-failed.png"), full_page=True)
                result["debugText"] = page.inner_text("[data-extensions-page]")[:4000]
                raise
            page.wait_for_timeout(2000)
            check("安装后扩展计数为 1",
                   page.get_attribute("[data-extensions-page]", "data-extensions-count") == "1")
            sources = int(page.get_attribute("[data-extensions-page]", "data-extensions-sources") or 0)
            check("安装后宿主列出扩展源", sources >= 3, sources)
            installed = page.inner_text("[data-extensions-page]")
            check("扩展清单显示 1.6.76", "1.6.76" in installed)
            expect(
                page.locator(
                    '[data-repository-available]'
                    '[data-package="eu.kanade.tachiyomi.extension.all.komga"]'
                )
            ).to_have_attribute("data-installed-version", re.compile(r"1\.6\.76"), timeout=60000)
            check(
                "目录行回读已安装版本 1.6.76",
                "1.6.76" in (
                    page.locator(
                        '[data-repository-available]'
                        '[data-package="eu.kanade.tachiyomi.extension.all.komga"]'
                    )
                    .get_attribute("data-installed-version") or ""
                ),
            )
            page.screenshot(path=str(out / "02-installed.png"), full_page=True)
    finally:
        server.shutdown()

    result["checks"] = checks
    result["rendererErrors"] = renderer_errors
    result["passed"] = all(item["ok"] for item in checks) and not renderer_errors
    (out / "t87-repositories.json").write_text(
        json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
    )
    print(json.dumps(result, ensure_ascii=False, indent=2))
    raise SystemExit(0 if result["passed"] else 1)


if __name__ == "__main__":
    main()
