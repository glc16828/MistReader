#!/usr/bin/env python3
"""Strict source/favorite rendering probe on the actual signed app.
Capture visual and accessibility evidence; stabilize only the disposable
emulator's system animation settings so the UIAutomator dump can become idle.
"""
import pathlib, subprocess, time, re
import verify_signed501_ui as ui
PKG=ui.PKG
OUT=pathlib.Path("app/build/signed501-501")
OUT.mkdir(parents=True,exist_ok=True)
def adb(*args):return subprocess.check_output(["adb",*args],timeout=40)
def shell(*args):return adb("shell",*args)
def screenshot(name):
    path=OUT/(name+".png")
    data=adb("exec-out","screencap","-p");assert data.startswith(b"\x89PNG")
    path.write_bytes(data)
def wait_and_tap(text,exact=True,timeout=12):
    matches=ui.wait_label(text,exact,timeout)
    node,b=max(matches,key=lambda pair:pair[1][3])
    shell("input","tap",str((b[0]+b[2])//2),str((b[1]+b[3])//2))
    time.sleep(1.5)
def main():
    assert shell("getprop","ro.kernel.qemu").strip()==b"1"
    shell("input","keyevent","82")
    for scale in ("window_animation_scale","transition_animation_scale","animator_duration_scale"):
        shell("settings","put","global",scale,"0")
    shell("am","start","-W","-n",PKG+"/cn.mist.reader.IconDawn")
    time.sleep(4)
    screenshot("verified-restart")
    try:
        # The real home CTA and the real Dock are equivalent supported entry points.
        try:wait_and_tap("图源",True)
        except AssertionError:wait_and_tap("管理图源",False,15)
        ui.wait_label("迁移501",False,20)
        screenshot("verified-source")
        wait_and_tap("收藏",True,20)
        ui.wait_label("收藏作品",False,20)
        screenshot("verified-shelf")
        print("PASS real signed APK UI: original source and favorite rendered")
    except Exception:
        screenshot("ui-failure")
        try:
            shell("uiautomator","dump","--compressed","/data/local/tmp/mist502-ui.xml")
            (OUT/"ui-failure.xml").write_bytes(adb("exec-out","cat","/data/local/tmp/mist502-ui.xml"))
        except subprocess.SubprocessError:pass
        try:(OUT/"ui-focus.txt").write_bytes(shell("dumpsys","activity","activities"))
        except subprocess.SubprocessError:pass
        try:(OUT/"ui-crash.txt").write_bytes(adb("logcat","-b","crash","-d"))
        except subprocess.SubprocessError:pass
        raise
if __name__=="__main__":main()
