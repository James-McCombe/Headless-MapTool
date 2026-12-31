# SPDX-License-Identifier: AGPL-3.0-or-later
"""Cache MediaWiki revisions for the published registry, independently of rendering."""
import argparse
from datetime import datetime, timezone
from hashlib import sha256
import json
from pathlib import Path
import time
from urllib.error import URLError
from urllib.parse import quote, urlencode
from urllib.request import Request, urlopen

BASE = "https://wiki.rptools.info"
CATEGORY = "Category:Macro Function"


def page_url(title):
    return f"{BASE}/index.php/{quote(title.replace(' ', '_'), safe='.:')}"


def save_json(path, value):
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")


def load_registry(path):
    # Log4j may emit diagnostics before the Java extractor's JSON line.
    lines = path.read_text(encoding="utf-8-sig").splitlines()
    records = [line for line in lines if line.startswith('{"') and '"registrations"' in line]
    if len(records) != 1:
        raise ValueError("Expected one registry record from ExportNativeRegistry")
    return json.loads(records[0])


def query(**params):
    time.sleep(0.75)
    url = f"{BASE}/api.php?" + urlencode({"action": "query", "format": "json", "formatversion": 2,
                                        "maxlag": 5, **params})
    request = Request(url, headers={"User-Agent": "HeadlessMapToolFunctionIndex/1.0 (RPTools documentation audit)"})
    for retry in range(2):
        try:
            with urlopen(request, timeout=25) as response:
                result = json.load(response)
            if "error" not in result:
                return result
            if result["error"]["code"] != "maxlag" or retry:
                raise ValueError(result["error"]["code"])
        except (URLError, TimeoutError):
            if retry:
                raise
        time.sleep(4)
    raise RuntimeError("MediaWiki retry exhausted")


def capture(registry, output, refresh=False):
    if (output / "wiki-capture.json").is_file() and not refresh:
        raise SystemExit("Cached capture exists. Use it offline or pass --refresh explicitly.")
    output.mkdir(parents=True, exist_ok=True)
    snapshots = output / "wiki-snapshots"
    snapshots.mkdir(exist_ok=True)
    names = sorted({name for row in registry["registrations"] for name in row["aliases"]}, key=str.casefold)
    # Vertical bar and the single dot/empty titles are reserved by MediaWiki.
    queryable = [name for name in names if "|" not in name and name not in {".", ".."}]
    entries = {}
    captured = datetime.now(timezone.utc).isoformat(timespec="seconds")
    for start in range(0, len(queryable), 30):
        batch = queryable[start:start + 30]
        try:
            reply = query(prop="revisions|categories", cllimit=500, rvprop="ids|timestamp|content",
                          rvslots="main", titles="|".join(batch), redirects=1)
            data = reply["query"]
            if "continue" in reply:
                raise ValueError("Page query unexpectedly paginated")
            resolved = {x["from"]: x["to"] for x in data.get("normalized", [])}
            redirects = {x["from"]: x["to"] for x in data.get("redirects", [])}
            pages = {x["title"]: x for x in data["pages"]}
            for name in batch:
                title = resolved.get(name, name)
                path = []
                while title in redirects and title not in path:
                    path.append(title)
                    title = redirects[title]
                page = pages.get(title, {})
                versions = page.get("revisions", [])
                revision = versions[0] if versions else {}
                original = revision.get("slots", {}).get("main", {}).get("content")
                record = {"status": "missing" if page.get("missing") else "unavailable",
                          "url": page_url(name), "title": page.get("title"), "redirectFrom": path,
                          "capturedAt": captured}
                if original is not None:
                    content = original.encode("utf-8")
                    digest = sha256(content).hexdigest()
                    filename = f"wiki-snapshots/{digest}.txt"
                    (output / filename).write_bytes(content)
                    revision_id = revision["revid"]
                    record.update(status="captured", revision=revision_id,
                                  revisionTimestamp=revision["timestamp"], snapshot=filename,
                                  sha256=digest, revisionUrl=f"{BASE}/index.php?oldid={revision_id}",
                                  mediaType="text/x-wiki", categories=sorted(
                                      x["title"].removeprefix("Category:") for x in page.get("categories", [])))
                entries[name] = record
        except (URLError, TimeoutError, ValueError, KeyError) as failure:
            for name in batch:
                if name not in entries:
                    entries[name] = {"status": "unavailable", "url": page_url(name),
                                     "capturedAt": captured, "error": str(failure)}
    for name in set(names) - set(queryable):
        entries[name] = {"status": "unsupported_title", "url": page_url(name), "capturedAt": captured}
    category = {"url": page_url(CATEGORY), "capturedAt": captured, "titles": [], "status": "captured"}
    try:
        cursor = {}
        while True:
            response = query(list="categorymembers", cmtitle=CATEGORY, cmtype="page", cmlimit=500, **cursor)
            category["titles"].extend(page["title"] for page in response["query"]["categorymembers"])
            if not (cursor := response.get("continue")):
                break
    except (URLError, TimeoutError, ValueError, KeyError) as failure:
        category.update(status="incomplete", error=str(failure))
    save_json(output / "wiki-capture.json", {"pages": entries, "category": category})
    print(f"Recorded {len(entries)} Wiki lookups and {len(category['titles'])} category entries")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("registry", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--refresh", action="store_true")
    args = parser.parse_args()
    capture(load_registry(args.registry), args.output, args.refresh)
