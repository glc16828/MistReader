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
for check_attempt in range(3):
    try:
        ui.tap("检查更新",exact=True)
        ui.wait_label("发现新版本 5.0.2",False,45)
        break
    except AssertionError:
        print("Metadata check attempt",check_attempt+1,"did not show expected label")
        subprocess.run(["adb","shell","uiautomator","dump","/sdcard/update-ui.xml"],capture_output=True,text=True)
        print(shell("cat","/sdcard/update-ui.xml").decode(errors="replace"))
        if check_attempt==2:raise
        time.sleep(15)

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
# PackageInstaller can still be finishing a replacing install. Wait for it
# to release the app, then launch using the device's normal launcher.
time.sleep(12)
shell("input","keyevent","KEYCODE_HOME")
time.sleep(2)
resolved=shell("cmd","package","resolve-activity","--brief","-a","android.intent.action.MAIN","-c","android.intent.category.LAUNCHER",PKG).decode().strip().splitlines()[-1]
assert resolved.startswith(PKG+"/"),resolved
print("Resolved",resolved)
print(shell("dumpsys","package",PKG).decode(errors="replace").split("User 0:")[-1][-4000:])
try:
    started=subprocess.run(["adb","shell","am","start","-W","-n",resolved],capture_output=True,text=True,timeout=60)
    print("Activity launch result",started.returncode,started.stdout,started.stderr)
    if started.returncode!=0:
        print("Retry using normal launcher monkey, not changing component states")
        launched=subprocess.run(["adb","shell","monkey","-p",PKG,"-c","android.intent.category.LAUNCHER","1"],capture_output=True,text=True,timeout=30)
        print(launched.returncode,launched.stdout,launched.stderr)
        assert launched.returncode==0,launched.stdout+launched.stderr
    time.sleep(5)
    assert shell("pidof",PKG).strip()
    ui.wait_label("推荐",True,20)
except Exception:
    print(shell("logcat","-d","-b","crash").decode(errors="replace"))
    print(shell("logcat","-d","-t","250").decode(errors="replace"))
    raise
print("PASS real public in-app update and startup via registered launcher")
