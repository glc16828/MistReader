#!/usr/bin/env python3
"""Probe real signed-package UI on the isolated emulator after raw migration checks."""
import re
import subprocess
import time
from xml.etree import ElementTree as ET

PKG="cn.mist.reader.next.preview.stable"
PATH="/data/local/tmp/mist501-upgrade-ui.xml"

def adb(*args):
    return subprocess.check_output(["adb", *args],timeout=35)
def nodes():
    adb("shell","uiautomator","dump",PATH)
    return list(ET.fromstring(adb("exec-out","cat",PATH)).iter("node"))
def label(n):
    return " ".join((n.attrib.get("text",""), n.attrib.get("content-desc",""))).strip()
def bounds(n):
    coords=[int(i) for i in re.findall(r"\d+",n.attrib.get("bounds",""))]
    if len(coords)!=4 or coords[2]<=coords[0] or coords[3]<=coords[1]:return None
    return coords
def wait_label(text,exact=False,timeout=45):
    stop=time.monotonic()+timeout
    while time.monotonic()<stop:
        try:
            matches=[(n,bounds(n)) for n in nodes()
                     if (text in (n.attrib.get("text",""),n.attrib.get("content-desc",""),label(n)) if exact else text in label(n))]
            matches=[(node,b) for node,b in matches if b is not None]
            if matches:return matches
        except (subprocess.SubprocessError,ET.ParseError):
            pass
        time.sleep(1)
    raise AssertionError(f"UI did not expose label {text}")
def tap(text,exact=False):
    # For tab titles duplicated in page header, prefer the lower dock entry.
    node,b=max(wait_label(text,exact),key=lambda pair:pair[1][3])
    adb("shell","input","tap",str((b[0]+b[2])//2),str((b[1]+b[3])//2))
    time.sleep(1.5)
def main():
    if adb("shell","getprop","ro.kernel.qemu").strip()!=b"1":
        raise AssertionError("Dedicated emulator required")
    try:
        tap("图源",exact=True)
        wait_label("迁移501")
        tap("收藏",exact=True)
        wait_label("收藏作品")
        print("PASS real signed APK UI: original source and favorite rendered")
    finally:
        adb("shell","rm","-f",PATH)

if __name__=="__main__":
    main()
