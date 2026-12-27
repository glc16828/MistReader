let sources = [],
  db,
  filter = "",
  usable = true;
const keys =
  "ruleSearchUrl ruleSearchList ruleSearchName ruleSearchNoteUrl ruleChapterList ruleContentUrl ruleBookContent".split(
    " ",
  );
// Expand only the two supported tokens. Expressions never reach a JS engine.
function queryUrl(s, q, page) {
  const template = clean(s.ruleSearchUrl).replace(
    /\{\{\s*(searchKey|searchPage)\s*\}\}/g,
    "$1",
  );
  if (/\{\{/.test(template)) return "";
  const url = template
    .replace(/searchPage/g, page)
    .replace(/searchKey/g, () => encodeURIComponent(q));
  return absolute(url, s.bookSourceUrl || undefined);
}
function supported(s) {
  return (
    keys.every(
      (k) =>
        typeof s[k] == "string" &&
        s[k].trim() &&
        !/js:|:_\w+_|<js|@http|@web|java\.|@\{|@\w+=/i.test(s[k]) &&
        (k === "ruleSearchUrl" || !s[k].includes("{{")),
    ) &&
    !s.ruleBookContentDecoder &&
    !!queryUrl(s, "demo", 1)
  );
}
function init() {
  let req = indexedDB.open("mist", 1);
  req.onupgradeneeded = () => req.result.createObjectStore("data");
  req.onerror = () => toast("图源存储不可用，请检查 WebView");
  req.onsuccess = () => {
    let q = req.result.transaction("data").objectStore("data").get("sources");
    q.onsuccess = () => {
      db = req.result;
      sources = q.result || [];
      // Older builds persisted an enabled default alongside imports. Keep the user's list, require opt-in.
      if (!localStorage.sourceConsentV1) {
        for (const s of sources) s.active = false;
        persist();
        localStorage.sourceConsentV1 = "1";
      }
      if (tab === 3 && view === "main") sourcesUI();
    };
  };
}
function persist() {
  db.transaction("data", "readwrite")
    .objectStore("data")
    .put(sources, "sources");
}
function absolute(s, base) {
  if (!s || /^javascript:|^#/.test(s)) return "";
  try {
    let u = new URL(s, base);
    return /^https?:$/.test(u.protocol) ? u.href : "";
  } catch {
    return "";
  }
}
function endpoint(type, url, ref = "") {
  return (
    "/" +
    type +
    "?url=" +
    encodeURIComponent(url) +
    "&ref=" +
    encodeURIComponent(ref)
  );
}
async function get(url, ref, signal) {
  let r = await fetch(url === "/rules" ? url : endpoint("get", url, ref), {
    cache: "no-store",
    signal,
  });
  if (!r.ok) {
    let err = await r.text();
    throw Error((err.match(/HTTP \d+/) || [])[0] || "网络请求失败");
  }
  return [await r.text(), r.headers.get("X-Base") || url];
}
async function importFile(url = "/rules") {
  try {
    if (!db) throw Error("图源存储尚未就绪");
    if (url !== "/rules" && !absolute(url))
      throw Error("请填写有效的 HTTP 或 HTTPS 图源链接");
    toast("正在读取图源…");
    let [raw] = await get(url),
      a = JSON.parse(raw);
    if (!Array.isArray(a)) a = [a];
    a = a.filter(
      (s) =>
        s &&
        typeof s.bookSourceName == "string" &&
        s.bookSourceName.trim() &&
        ["bookSourceUrl", "ruleSearchUrl", "ruleChapterUrl"].every(
          (k) => s[k] == null || typeof s[k] === "string",
        ),
    );
    if (!a.length) throw Error("未识别到异次元图源");
    let map = new Map(sources.map((s) => [s.id, s]));
    for (let s of a) {
      let id = [s.bookSourceName, s.bookSourceUrl, s.ruleSearchUrl].join("|");
      s.id = id;
      s.active = !!map.get(id)?.active && supported(s);
      map.set(id, s);
    }
    sources = [...map.values()];
    persist();
    filter = "";
    usable = true;
    go(3);
    toast("读取 " + a.length + " 条，去重后共 " + sources.length + " 条");
  } catch (e) {
    toast(
      e instanceof SyntaxError ? "格式错误，请使用异次元 JSON 文件" : e.message,
    );
  }
}
function clean(r) {
  return String(r || "")
    .split(/@put:|@js:|@header:|@charset:/i)[0]
    .trim()
    .replace(/^@(?:json|xpath|css):/i, "")
    .trim();
}
function parse(t) {
  try {
    return JSON.parse(t);
  } catch {
    return new DOMParser().parseFromString(t, "text/html");
  }
}
function steps(root, r, list) {
  if (!r) return [];
  if (r.startsWith("$")) {
    let nodes = [root];
    for (let k of r
      .replace(/\.\./g, ".*.")
      .replace(/^\$\.?/, "")
      .replace(/\[['"]([^'"\].]+)['"]\]/g, ".$1")
      .replace(/\[([*\d]+)\]/g, ".$1")
      .split(".")
      .filter(Boolean))
      nodes = nodes
        .flatMap((n) =>
          k === "*" && n && typeof n === "object" ? Object.values(n) : [n?.[k]],
        )
        .filter((n) => n != null);
    return nodes.flat();
  }
  if (r.includes("{$"))
    return [r.replace(/\{(\$[^}]+)\}/g, (_, k) => steps(root, k)[0] ?? "")];
  if (!root?.querySelectorAll) return [];
  if (/^\.?\//.test(r)) {
    let doc = root.ownerDocument || root,
      seq = doc.evaluate(
        root.ownerDocument && r.startsWith("//") ? "." + r : r,
        root,
        null,
        7,
        null,
      );
    return Array.from({ length: seq.snapshotLength }, (_, i) => {
      let n = seq.snapshotItem(i);
      return n.nodeType === 1 ? n : n.nodeValue;
    });
  }
  let parts = r.split("@").filter(Boolean),
    attr = list ? "" : parts.pop(),
    nodes = [root];
  for (let part of parts) {
    let m = part.match(/\.(-?\d+)$/);
    if (m) part = part.slice(0, -m[0].length);
    if (part.startsWith("class."))
      part = "." + part.slice(6).trim().replace(/\s+/g, ".");
    else part = part.replace(/^id\./, "#").replace(/^tag\./, "");
    nodes = nodes.flatMap((n) => {
      let a = [...n.querySelectorAll(part)];
      if (!a.length && n.matches?.(part)) a = [n];
      return m
        ? [a[+m[1] < 0 ? a.length + Number(m[1]) : +m[1]]].filter(Boolean)
        : a;
    });
  }
  return list
    ? nodes
    : nodes.map((n) =>
        /^text/i.test(attr) ? n.textContent : n.getAttribute(attr),
      );
}
function values(n, rule, list = false) {
  let r = clean(rule),
    rev = r.startsWith("-");
  if (rev) r = r.slice(1);
  for (let branch of r.split("||")) {
    let a = branch.split("&&").flatMap((p) => {
      try {
        // In CSS, a leading # identifies an element. A # after the
        // attribute still introduces a literal substitution.
        let boundary = list
          ? -1
          : p.indexOf("#", Math.max(1, p.lastIndexOf("@") + 1));
        let [q, from, to] =
            boundary < 0
              ? [p]
              : [p.slice(0, boundary), ...p.slice(boundary + 1).split("#")],
          arr = steps(n, q.trim(), list);
        if (list) return arr;
        return arr
          .filter((x) => x != null)
          .map((x) => String(x).trim())
          .map((x) => (from ? x.split(from).join(to || "") : x))
          .filter(Boolean);
      } catch {
        return [];
      }
    });
    if (a.length) return rev ? a.reverse() : a;
  }
  return [];
}
const val = (n, r) => values(n, r)[0] || "";
function photo(url, base, rule) {
  let u = absolute(url, base),
    h = String(rule).match(/referer['"]?\s*:\s*['"]?(https?:[^'",}\s]+)/i);
  return u ? endpoint("img", u, h ? h[1] : base) : "";
}
async function search(s, q, page = 1) {
  let url = queryUrl(s, q, page);
  if (!url) throw Error("搜索地址无效");
  let [t, base] = await get(url, s.bookSourceUrl),
    root = parse(t);
  return values(root, s.ruleSearchList, true)
    .slice(0, 80)
    .map((n) => {
      let title = val(n, s.ruleSearchName),
        url = absolute(val(n, s.ruleSearchNoteUrl), base);
      return {
        title,
        url,
        id: s.bookSourceName + "|" + url,
        source: s.bookSourceName,
        sid: s.id,
        cover: photo(val(n, s.ruleSearchCoverUrl), base, s.ruleSearchCoverUrl),
        comicId: val(n, "$.comic_id"),
        author: val(n, s.ruleSearchAuthor),
      };
    })
    .filter((b) => b.title && b.url);
}
function source(b) {
  let s = sources.find((s) => s.id === b.sid);
  if (!s) throw Error("请重新导入对应图源");
  if (!s.active) throw Error("请先启用对应图源");
  return s;
}
async function networkCatalog(b) {
  let s = source(b),
    [t, base] = await get(b.url, s.bookSourceUrl),
    root = parse(t);
  let chapterRoot = root;
  if (s.ruleChapterUrl && s.ruleChapterUrl.startsWith("http")) {
    let chapterUrl = absolute(val(root, s.ruleChapterUrl), base);
    if (chapterUrl) {
      let [raw, finalUrl] = await get(chapterUrl, b.url);
      chapterRoot = parse(raw);
      base = finalUrl;
    }
  }
  let chapters = values(chapterRoot, s.ruleChapterList, true)
    .map((n, i) => ({
      name: val(n, s.ruleChapterName) || "第 " + (i + 1) + " 话",
      url: absolute(
        val(n, s.ruleContentUrl).replace(
          /@get:\{comic_id\}/g,
          encodeURIComponent(b.comicId || ""),
        ),
        base,
      ),
    }))
    .filter((c) => c.url);
  if (!chapters.length) throw Error("未解析到章节，请尝试其他图源");
  b.intro = val(root, s.ruleIntroduce).slice(0, 190);
  return chapters;
}
async function networkPages(b, c, signal) {
  if (c.pages) return c.pages;
  let s = source(b),
    [t, base] = await get(c.url, b.url, signal);
  let pages = values(parse(t), s.ruleBookContent)
    .map((x) => photo(x, base, s.ruleBookContent))
    .filter(Boolean);
  if (!pages.length) throw Error("未解析到图片，可能需要专用规则");
  return pages;
}
