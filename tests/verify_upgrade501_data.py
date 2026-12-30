#!/usr/bin/env python3
"""Validate synthetic fixture bytes on a dedicated, rootable Android CI emulator.

This checks startup of the *actual minified* baseline and replacement APKs,
separately from the non-minified instrumentation pass. No user device/data.
"""
from pathlib import Path
import argparse
import json
import hashlib
import subprocess
from xml.etree import ElementTree as ET

PKG = "cn.mist.reader.next.preview.stable"
ROOT = f"/data/user/0/{PKG}"
FOLDER = "00000000-0000-0000-0000-000000000501"
COVER = "00000000-0000-0000-0000-000000000502.jpg"
ORIGIN = "https://migration501.invalid/"
def adb(*args):
    return subprocess.check_output(["adb", *args], timeout=30)
def data(path):
    return adb("exec-out", "cat", f"{ROOT}/{path}")
def expect(condition, detail):
    if not condition:
        raise AssertionError(detail)
def matching_book(items, suffix):
    rows = [row for row in items if row.get("url") == ORIGIN + suffix]
    expect(len(rows) == 1, f"Expected exactly one {suffix} owner")
    return rows[0]
def json_pref(prefs, name):
    return json.loads(prefs[name].text)
def sha(contents):
    return hashlib.sha256(contents).hexdigest()

def snapshot():
    expect(adb("shell", "getprop", "ro.kernel.qemu").strip() == b"1", "Test emulator required")
    expect(adb("shell", "id", "-u").strip() == b"0", "Root CI emulator required")
    xml = ET.fromstring(data("shared_prefs/display.xml"))
    prefs = {v.attrib["name"]: v for v in xml}
    book = matching_book(json_pref(prefs, "shelf"), "favorite")
    recent = json_pref(prefs, "recent")
    recent_books = {r["book"]["url"]:r for r in recent}
    progress = recent_books[ORIGIN+"favorite"]
    expect(progress["book"]["id"] == book["id"] and progress["page"] == 2 and progress["total"] == 4,
           "Favorite position changed")
    expect(recent_books[ORIGIN+"latest"]["page"] == 3, "Latest resume lost")
    marks = json_pref(prefs,"marks")
    expect(any(m["book"]["id"] == book["id"] and m["chapter"]["url"] == ORIGIN+"chapter3" and m["page"]==1 for m in marks), "Legacy bookmark lost")
    offset_key = sha((book["id"]+"\0"+ORIGIN+"chapter3").encode("utf-8"))
    offsets = json_pref(prefs,"reader.scrolls")
    expect(any(s["key"] == offset_key and s["page"] == 2 and s["offset"] == 1400 for s in offsets),
           "Long-strip viewport offset lost")
    saved = json_pref(prefs, "saved")
    expect(any(r["book"]["id"] == book["id"] and r["folder"] == FOLDER and r["count"] == 4 and r["chapter"]["url"] == ORIGIN+"chapter3" for r in saved), "Saved chapter record lost")
    covers = json_pref(prefs, "shelfCoverOverrides")
    expect(covers.get(book["id"]) == COVER, "User cover override lost")
    sources = json.loads(data("files/providers.json"))
    source = next((r for r in sources if r.get("stableId") == book["sid"]),None)
    expect(source is not None and source["rules"]["bookSourceUrl"] == ORIGIN.rstrip("/") and source["rules"]["ruleBookContent"] == "img@src", "Source rule lost")
    expect(prefs["readerAutoCrop"].attrib.get("value") == "true" and prefs["readerShowStatusBar"].attrib.get("value") == "false", "Reader settings lost")
    imgs = {f"{FOLDER}/{i}":data(f"files/{FOLDER}/{i}") for i in range(4)}
    expect(all(v.startswith(b"\x89PNG\r\n\x1a\n") for v in imgs.values()),"Cache fixture missing or not PNG")
    imgs[f"shelf-covers/{COVER}"] = data(f"files/shelf-covers/{COVER}")
    expect(imgs[f"shelf-covers/{COVER}"].startswith(b"\xff\xd8"),"Cover fixture missing or not JPEG")
    return {"book":book["id"],"source":source,"progress":progress,
            "latest":recent_books[ORIGIN+"latest"],
            "old_retained":ORIGIN+"older" in recent_books,
            "bottom_info":prefs.get("readerShowBottomInfo").attrib.get("value") if "readerShowBottomInfo" in prefs else None,
            "file_digests":{name:sha(blob) for name,blob in imgs.items()}}

def main():
    parser=argparse.ArgumentParser()
    parser.add_argument("state",type=Path,help="synthetic fixture state JSON")
    parser.add_argument("--compare",action="store_true",help="validate replacement against baseline")
    parser.add_argument("--export-fixture",type=Path,help="copy ONLY synthetic baseline files for signed test emulator")
    args=parser.parse_args()
    current=snapshot()
    if args.compare:
        old=json.loads(args.state.read_text())
        for key in ("book","source","progress","latest","file_digests"):
            expect(current[key]==old[key], f"Minified upgrade changed {key}")
        expect(not current["old_retained"],"Obsolete unowned browse record retained")
        expect(current["bottom_info"]=="true","Old bottom indicator preference was not migrated")
        print("PASS production minified replacement: favorite, resume, bookmark, long-strip offset, source, image hashes, cover and preferences; old browse history compacted")
    else:
        args.state.write_text(json.dumps(current,ensure_ascii=False,sort_keys=True,indent=2))
        if args.export_fixture:
            # Export only the synthetic fixture on the test-only emulator.
            # No account files, app logs or device settings outside our app.
            for relative in ("shared_prefs/display.xml","files/providers.json",
                             *(f"files/{name}" for name in current["file_digests"])):
                target=args.export_fixture/relative
                target.parent.mkdir(parents=True,exist_ok=True)
                target.write_bytes(data(relative))
        print("PASS production minified baseline: seeded synthetic data still readable in storage")
if __name__=="__main__":
    main()
