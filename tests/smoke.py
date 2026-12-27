"""Offline browser checks. No live providers or credentials required."""
import os
from pathlib import Path
from urllib.parse import parse_qs, urlsplit
from playwright.sync_api import sync_playwright

assets = Path(__file__).resolve().parents[1] / "app/src/main/assets"
requests = []
errors = []
sample = {
    "bookSourceName": "测试", "bookSourceUrl": "https://test.invalid",
    "ruleSearchUrl": "https://test.invalid/search?q=searchKey&p=searchPage",
    "ruleSearchList": "$.books", "ruleSearchName": "$.title",
    "ruleSearchNoteUrl": "$.url", "ruleChapterList": "li",
    "ruleChapterName": "a@text", "ruleContentUrl": "a@href",
    "ruleBookContent": "img@src", "active": True,
}


def serve(route):
    url = urlsplit(route.request.url)
    assert url.hostname == "reader.invalid"
    if url.path == "/get":
        target = urlsplit(parse_qs(url.query)["url"][0])
        requests.append(target.path)
        if target.path == "/rules":
            return route.fulfill(json=[sample])
        if target.path == "/search":
            assert parse_qs(target.query)["q"] == ["云"]
            return route.fulfill(json={"books": [{"title": "云海", "url": "/book"}]})
        if target.path == "/book":
            return route.fulfill(body='<li><a href="/one">第一话</a></li>')
        if target.path == "/one":
            return route.fulfill(body='<img src="/page.jpg">')
        raise AssertionError(target)
    if url.path == "/img":
        return route.fulfill(path=assets / "p10.jpg")
    return route.fulfill(path=assets / url.path.lstrip("/"))


with sync_playwright() as pw:
    browser = pw.chromium.launch(executable_path=os.getenv("CHROME_BIN"))
    page = browser.new_page(viewport={"width": 390, "height": 844})
    def until(expression):
        for _ in range(80):
            if page.evaluate(expression):
                return
            page.wait_for_timeout(50)
        raise AssertionError(expression)

    page.set_default_timeout(4500)
    page.route("**/*", serve)
    page.on("pageerror", lambda error: errors.append(str(error)))
    page.on("dialog", lambda dialog: dialog.accept())
    page.goto("https://reader.invalid/index.html")
    until("!!db")
    assert page.evaluate("sources.length") == 0
    page.locator(".hero").first.click()
    page.locator(".primary").click()
    page.wait_for_selector("#paper")
    page.evaluate("jump(2);mode();back();back()")
    page.reload()
    page.locator(".mini").click()
    until("view==='reader' && pos===2 && single")
    page.evaluate("back();back()")
    bar = page.locator("nav").bounding_box()
    x, y = bar["x"], bar["y"] + 22
    page.mouse.move(x + 27, y)
    page.mouse.down()
    page.mouse.move(x+bar["width"]-30, y, steps=8)
    page.mouse.up()
    assert page.input_value("#url") == ""
    assert not requests
    page.fill("#url", "https://test.invalid/rules")
    page.get_by_text("链接导入", exact=True).click()
    until("sources.length===1 && !sources[0].active")
    page.locator("#list .row").first.click()
    until("sources[0].active")
    page.reload()
    until("sources[0]?.active")
    page.locator("footer .circle").click()
    page.fill("#q", "云")
    page.press("#q", "Enter")
    page.get_by_text("云海", exact=True).click()
    page.get_by_text("第一话", exact=True).click()
    until("document.querySelector('#paper img')?.naturalWidth>0")
    page.evaluate("back();go(3)")
    page.get_by_text("清空", exact=True).click()
    page.reload()
    until("!!db")
    assert page.evaluate("sources.length") == 0
    assert requests == ["/rules", "/search", "/book", "/one"]
    assert not errors, errors
    print("PASS offline, resume, drag, source import, search, reader, clear")
    browser.close()
