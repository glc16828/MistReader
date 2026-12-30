#!/usr/bin/env python3
"""Exercise real public updater from the previously signed 5.0.1 APK.
Dedicated disposable Android emulator only. No user account or source data.
"""
import subprocess, time, sys
import verify_signed501_ui as ui
PKG=ui.PKG
def adb(*args):return subprocess.check_output(["adb",*args],timeout=60)
def shell(*args):return adb("shell",*args)
def wait_version():
    end=time.monotonic()+90
    while time.monotonic()<end:
        metadata=shell("dumpsys","package",PKG).decode(errors="replace")
        if "versionCode=25 " in metadata and "versionName=5.0.2" in metadata:
            print("PASS system package updater installed real v5.0.2");return
        time.sleep(2)
    raise AssertionError("system package version did not update")
assert shell("getprop","ro.kernel.qemu").strip()==b"1"
assert not shell("pm","list","packages",PKG).strip()
print(adb("install",sys.argv[1]).decode())
shell("am","start","-W","-n",PKG+"/cn.mist.reader.IconClassic")
time.sleep(5)
ui.tap("设置",exact=True)
ui.tap("关于雾漫",exact=True)
ui.tap("检查更新",exact=True)
ui.wait_label("发现新版本 5.0.2",False,90)
print("PASS public GitHub latest metadata served 5.0.2")
ui.tap("获取更新包",exact=True)
ui.wait_label("安装包已验证",False,120)
print("PASS public APK download, SHA-256, version, package and same certificate validation")
# Test-only appops grant on a dedicated emulator, then use the app's actual
# ACTION_INSTALL_PACKAGE and Android confirmation UI. Never grant this on a user's phone.
shell("appops","set",PKG,"REQUEST_INSTALL_PACKAGES","allow")
ui.tap("安装更新",exact=True)
for label in ("Update","Install","更新","安装"):
    try:
        ui.tap(label,exact=True)
        break
    except AssertionError:
        continue
else:raise AssertionError("System installer confirmation not found")
wait_version()
# 5.x can change the enabled launcher alias according to the configured icon.
# Launch the currently registered MAIN/LAUNCHER intent, not a hard-coded alias.
print(shell("cmd","package","resolve-activity","--brief","-a","android.intent.action.MAIN","-c","android.intent.category.LAUNCHER",PKG).decode())
shell("am","force-stop",PKG)
print(shell("am","start","-W","-a","android.intent.action.MAIN","-c","android.intent.category.LAUNCHER","-p",PKG).decode())
time.sleep(5)
try:
    assert shell("pidof",PKG).strip()
    ui.wait_label("推荐",True,20)
except Exception:
    print(shell("logcat","-d","-t","120").decode(errors="replace"))
    raise
print("PASS real public in-app update and startup via registered launcher")
