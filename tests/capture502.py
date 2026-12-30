#!/usr/bin/env python3
"""Capture actual 5.0.2 UI, from disposable rootable emulator and repo demo art only."""
import json, pathlib, subprocess, time, tempfile, shutil
from xml.etree import ElementTree as ET
import verify_signed501_ui as ui
PKG=ui.PKG
BASE=f"/data/user/0/{PKG}"
OUT=pathlib.Path("showcase502")
OUT.mkdir(exist_ok=True)
def adb(*args):return subprocess.check_output(["adb",*args],timeout=45)
def shell(*args):return adb("shell",*args)
def actual(name,label=None,exact=False):
    if label:ui.wait_label(label,exact,20)
    path=OUT/(name+".png")
    time.sleep(1)
    path.write_bytes(adb("exec-out","screencap","-p"))
    if not path.read_bytes().startswith(b"\x89PNG"):raise AssertionError(name)
    if shutil.which("convert"):
        web=path.with_suffix(".webp")
        subprocess.run(["convert",str(path),"-resize","540x","-quality","85",str(web)],check=True)
        path.unlink()
    print("CAPTURE",name)
def seed_demo():
    assert shell("getprop","ro.kernel.qemu").strip()==b"1"
    assert shell("id","-u").strip()==b"0"
    shell("am","force-stop",PKG)
    owner=shell("stat","-c","%u:%g",BASE).decode().strip()
    assert ":" in owner
    prefs=ET.fromstring(adb("exec-out","cat",BASE+"/shared_prefs/display.xml"))
    def field(name,value,tag="string"):
        node=next((n for n in prefs if n.get("name")==name),None)
        if node is not None:prefs.remove(node)
        node=ET.SubElement(prefs,tag,{"name":name})
        if tag=="string":node.text=value
        else:node.set("value",value)
    demo=[]
    for i,title in enumerate(("火星上的树","鲸落云端","晴天来信")):
        id=str(9000000000001+i)
        images=[f"/local/{id}/{j}" for j in range(4)]
        demo.append(dict(id=id,title=title,source="本地示例",cover=images[0],pages=images,
                         sid="",url="",intro="雾漫原创演示素材",author="雾漫演示",comicId="",local=True))
        folder=BASE+"/files/"+id
        shell("mkdir","-p",folder)
        for j in range(4):
            local=pathlib.Path(f"app/src/main/assets/p{i}{j}.jpg")
            assert local.is_file()
            adb("push",str(local),"/data/local/tmp/mist502-demo-page")
            shell("cp","/data/local/tmp/mist502-demo-page",folder+f"/{j}")
        shell("chown","-R",owner,folder)
        shell("chmod","700",folder)
        shell("chmod","600",folder+"/*")
    field("shelf",json.dumps(demo,ensure_ascii=False))
    field("retainedLocalBooks","[]")
    field("recent","[]")
    field("resumeOnStartup","false","boolean")
    field("appearance_theme","1","int")
    field("dockResumeCleared50","true","boolean")
    # Actual reader will work without any network; suppress automatic metadata check.
    field("automaticUpdate502","false","boolean")
    with tempfile.NamedTemporaryFile(suffix=".xml") as f:
        f.write(ET.tostring(prefs,encoding="utf-8",xml_declaration=True));f.flush()
        adb("push",f.name,"/data/local/tmp/mist502-demo-prefs")
        shell("cp","/data/local/tmp/mist502-demo-prefs",BASE+"/shared_prefs/display.xml")
    shell("chown",owner,BASE+"/shared_prefs/display.xml")
    shell("chmod","600",BASE+"/shared_prefs/display.xml")
    shell("restorecon","-RF",BASE)
    shell("rm","-f","/data/local/tmp/mist502-demo-prefs","/data/local/tmp/mist502-demo-page")
    shell("am","start","-W","-n",PKG+"/cn.mist.reader.IconDawn")
    time.sleep(5)
def main():
    seed_demo()
    errors=[]
    def attempt(label,fn):
        try:fn()
        except Exception as e:
            errors.append(label+": "+type(e).__name__)
            print("CAPTURE SKIPPED",label,type(e).__name__)
    attempt("recommendation",lambda:actual("01-recommendation","推荐"))
    def shelf():
        ui.tap("收藏",exact=True);actual("02-shelf","火星上的树")
    attempt("shelf",shelf)
    def detail():
        ui.tap("火星上的树",exact=True);actual("03-detail","开始阅读")
    attempt("detail",detail)
    def reader():
        ui.tap("开始阅读",exact=True);time.sleep(3)
        # Reader toolbars can be hidden. If needed reveal with one tap.
        try:ui.wait_label("章节",False,8)
        except AssertionError:
            sz=shell("wm","size").decode().strip().split()[-1]
            w,h=map(int,sz.split("x"));shell("input","tap",str(w//2),str(h//2))
        actual("04-reader","章节")
    attempt("reader",reader)
    # Always restart to a known root, including if the detail/reader capture failed.
    shell("am","force-stop",PKG)
    shell("am","start","-W","-n",PKG+"/cn.mist.reader.IconDawn");time.sleep(4)
    def sources():
        ui.tap("图源",exact=True);actual("05-sources","迁移501")
    attempt("sources",sources)
    def settings():
        ui.tap("设置",exact=True);actual("06-settings","关于雾漫")
    attempt("settings",settings)
    def dark():
        shell("cmd","uimode","night","yes");time.sleep(3)
        actual("07-dark","关于雾漫")
    attempt("dark",dark)
    (OUT/"capture-report.txt").write_text("Synthetic repo artwork, real Android 15 application UI.\n"+
        "\n".join("Captured "+p.name for p in sorted(OUT.glob("*")) if p.suffix in (".png",".webp"))+
        "\n"+("Skipped: "+", ".join(errors) if errors else "All requested views captured."))
if __name__=="__main__":main()
