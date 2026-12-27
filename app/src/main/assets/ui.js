const $ = (s) => document.querySelector(s),
  main = $("main"),
  foot = $("footer"),
  ls = localStorage;
const esc = (s) =>
  String(s ?? "").replace(
    /[&<>"']/g,
    (a) =>
      ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[
        a
      ],
  );
const icons = {
  preferences:
    "M3 7H7M12 7H21M3 17H12M17 17H21M12 7a2.5 2.5 0 1 1-5 0a2.5 2.5 0 1 1 5 0M17 17a2.5 2.5 0 1 1-5 0a2.5 2.5 0 1 1 5 0",
  home: "M3 10L12 2L21 10V21H15V14H9V21H3Z",
  books: "M3 4H7V20H3ZM10 4V20M14 5L18 4L22 19L18 20Z",
  time: "M3 12A9 9 0 1 0 12 3A9 9 0 0 0 3 12M12 7V12L16 14",
  source: "M2 7L12 2L22 7L12 12ZM2 12L12 17L22 12M2 17L12 22L22 17",
  search: "M17 17L22 22M19 10.5A8.5 8.5 0 1 1 2 10.5A8.5 8.5 0 0 1 19 10.5",
  plus: "M12 4V20M4 12H20",
  moon: "M20 15A9 9 0 0 1 9 4A9 9 0 1 0 20 15Z",
  arrow: "M9 5L16 12L9 19",
  back: "M15 5L8 12L15 19",
  check: "M4 12L10 18L21 6",
  book: "M12 6Q8 3 2 4V19Q8 18 12 21Q16 18 22 19V4Q16 3 12 6V21",
  sun: "M7 12A5 5 0 1 0 17 12A5 5 0 1 0 7 12M12 2V4M12 20V22M2 12H4M20 12H22M5 5L6 6M18 18L19 19M5 19L6 18M18 6L19 5",
  close: "M5 5L19 19M19 5L5 19",
  download: "M12 3V16M6 10L12 16L18 10M3 17V21H21V17",
};
const ic = (k) =>
  '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="' +
  icons[k] +
  '"/></svg>';
const btn = (icon, fn) =>
  '<button class=circle onclick="' + fn + '">' + ic(icon) + "</button>";
let timer;
function toast(msg) {
  let el = $("aside");
  el.textContent = msg;
  el.style.display = "block";
  clearTimeout(timer);
  timer = setTimeout(() => (el.style.display = "none"), 3000);
}
let tab = 0,
  view = "main",
  serial = 0,
  refs = [],
  current,
  chapters = [],
  results = [],
  query = "",
  status = "",
  offset = 0;
let shelf = JSON.parse(ls.shelf || "[]"),
  historyList = JSON.parse(ls.recent || "[]");
const samples = [1, 2, 0].map((i) => ({
  id: "s" + i,
  title: ["火星上的树", "鲸落云端", "晴天来信"][i],
  source: ["科幻", "奇幻", "治愈"][i],
  cover: "p" + i + "0.jpg",
  pages: [0, 1, 2, 3].map((j) => "p" + i + j + ".jpg"),
  intro: [
    "荒星上最后一格电，能换来怎样的春天？",
    "白猫跃出屋檐，搭上了开往夜色的鲸。",
    "一封没有寄件人的信，送到了雨季的尽头。",
  ][i],
}));
const recent = (b) => historyList.find((x) => x.id === b.id),
  has = (b) => shelf.some((x) => x.id === b.id);
function save() {
  try {
    ls.shelf = JSON.stringify(shelf);
    ls.recent = JSON.stringify(historyList);
  } catch {
    toast("存储空间不足，请清理历史记录");
  }
}
function theme() {
  let dark = ls.dark === "1";
  document.body.classList.toggle("dark", dark);
  window.Mist?.theme(dark);
}
function change() {
  ls.dark = ls.dark === "1" ? "0" : "1";
  theme();
  go(tab);
}
function pick(i) {
  window.Mist?.choose(i);
}
function localBook(id, title, items) {
  let pages = items
    .sort((a, b) => a[0].localeCompare(b[0], "zh", { numeric: true }))
    .map((a) => "/local/" + id + "/" + a[1]);
  let b = { id, title, source: "本地", cover: pages[0], pages, local: true };
  resetShelf();
  shelf.unshift(b);
  save();
  go(1);
  detail(b);
}
const tabs = ["首页", "书架", "历史", "图源", "搜索"],
  names = ["home", "books", "time", "source"];
function img(b, cls = "") {
  if (b.sid && !sources.some((s) => s.active && s.id === b.sid))
    b = { ...b, cover: "" };
  return (
    '<img loading=lazy class="' +
    cls +
    '" src="' +
    esc(b.cover || "p13.jpg") +
    '" onerror="this.onerror=null;this.src=\'p13.jpg\'">'
  );
}
function action(b) {
  return 'onclick="detail(refs[' + (refs.push(b) - 1) + '])"';
}
function head() {
  return (
    "<header><h1>" +
    tabs[tab] +
    "</h1><div class=line>" +
    (tab === 0 && window.Mist?.settings
      ? '<button class=circle aria-label="偏好设置" onclick="Mist.settings()">' +
        ic("preferences") +
        "</button>"
      : "") +
    (tab === 1 ? btn("download", "openDownloads()") : "") +
    btn("plus", "imports()") +
    btn(ls.dark === "1" ? "sun" : "moon", "change()") +
    "</div></header>"
  );
}
function nav() {
  let b = historyList[0];
  foot.innerHTML =
    (b
      ? "<button class=mini " +
        action(b) +
        ">" +
        img(b) +
        "<span class=grow><b class=clip>" +
        esc(b.title) +
        '</b><span class="clip small">继续阅读 · ' +
        esc(b.chapter) +
        " · 第 " +
        (b.pos + 1) +
        " 页</span></span>" +
        ic("book") +
        "</button>"
      : "") +
    "<div><nav>" +
    names
      .map(
        (n, i) =>
          '<button class="' +
          (tab === i ? "on" : "") +
          '" onclick="go(' +
          i +
          ')">' +
          ic(n) +
          tabs[i] +
          "</button>",
      )
      .join("") +
    "</nav>" +
    btn("search", "go(4)") +
    "</div>";
  mountLens(tab);
  if (b) $(".mini").onclick = () => detail(b, true);
}
function grid(a) {
  return (
    "<div class=grid>" +
    a
      .map(
        (b) =>
          "<button class=tile " +
          action(b) +
          ">" +
          img(b, "cover") +
          "<span class=clip>" +
          esc(b.title) +
          '</span><small class="clip small">' +
          esc(recent(b) ? "读到第 " + (recent(b).pos + 1) + " 页" : b.source) +
          "</small></button>",
      )
      .join("") +
    "</div>"
  );
}
function sec(t, extra = "") {
  return "<div class=section><h2>" + t + "</h2>" + extra + "</div>";
}
function row(icon, title, sub, fn) {
  return (
    '<button class=row onclick="' +
    fn +
    '"><span class=red>' +
    ic(icon) +
    "</span><span class=grow><b>" +
    title +
    '</b><span class="small clip">' +
    sub +
    "</span></span>" +
    ic("arrow") +
    "</button>"
  );
}
function start(v) {
  window.Mist?.lens?.(0, 0, 0, 0);
  if (view === "reader" && v !== "reader") {
    window.Mist?.immersive?.(false);
    window.setReaderVolume?.(false);
  }
  window.releaseOfflinePages?.();
  document.body.dataset.view = v;

  serial++;
  view = v;
  refs = [];
  $("aside").style.display = "none";
  document.body.classList.remove("reading", "hidden");
  foot.innerHTML = "";
  main.innerHTML = "";
  scrollTo(0, 0);
}
function go(i) {
  if (view === "main" && tab !== i) window.Mist?.feedback?.();
  start("main");
  tab = i;
  document.body.dataset.tab = i;
  offset = 0;
  main.innerHTML = head();
  if (i === 0) {
    let h = new Date().getHours();
    main.innerHTML +=
      sec(
        h < 6 ? "夜深了" : h < 12 ? "早上好" : h < 18 ? "下午好" : "晚上好",
        historyList.length
          ? '<button class=red onclick="go(2)">继续阅读 ›</button>'
          : "<span class=small>原创短漫</span>",
      ) +
      "<div class=rail>" +
      homeBooks()
        .map(
          (b) =>
            "<button class=hero " +
            action(b) +
            ">" +
            img(b) +
            '<div class="caption line"><div class=grow><b>' +
            esc(b.title) +
            "</b><span>" +
            esc(homeMeta(b)) +
            "</span></div><div class=circle>" +
            ic("book") +
            "</div></div></button>",
        )
        .join("") +
      "</div>" +
      homeSection() +
      "<div class=box>" +
      row(
        "source",
        "在线图源",
        sources.length
          ? "已启用 " + sources.filter((s) => s.active).length + " 个"
          : "导入异次元图源，搜索更多漫画",
        "go(3)",
      ) +
      row("books", "本地导入", "CBZ、ZIP 或多张图片", "imports()") +
      row(
        "download",
        "离线下载",
        "查看已保存的章节与存储占用",
        "openDownloads()",
      ) +
      "</div>";
  }
  if (i === 1) drawShelf();
  if (i === 2) drawHistory();
  if (i === 3) sourcesUI();
  if (i === 4) {
    main.innerHTML +=
      '<form class=line onsubmit="runSearch();return false"><input class=field type=search id=q placeholder="漫画名或关键词" value="' +
      esc(query) +
      '"><button class=red style="flex:none">搜索</button></form><button class="small red" onclick="go(3)">已启用 ' +
      sources.filter((s) => s.active).length +
      " 个图源 ›</button><div id=results></div>";
    showResults();
    $("#q").focus();
  }
  nav();
}
function empty(k, t, b, fn) {
  return (
    "<div class=empty>" +
    ic(k) +
    "<br>" +
    esc(t) +
    '<button class=primary onclick="' +
    fn +
    '">' +
    b +
    "</button></div>"
  );
}
function clearRecent() {
  if (confirm("清空阅读历史和续读位置？")) {
    historyList = [];
    save();
    go(2);
  }
}
function imports() {
  start("imports");
  main.innerHTML =
    "<header>" +
    btn("back", "back()") +
    "<h2>添加漫画</h2><div></div></header><div class=box>" +
    row("books", "漫画压缩包", "选择 ZIP 或 CBZ 文件", "pick(1)") +
    row("download", "从相册导入", "多选图片，按文件名排序", "pick(2)") +
    row("download", "下载管理", "阅读与管理离线章节", "openDownloads()") +
    row("source", "在线图源", "从链接或文件导入", "go(3)") +
    "</div><p class=small>本地漫画会复制到应用中，移出书架时删除副本。</p>";
}
function sourcesUI() {
  main.innerHTML =
    head() +
    '<input id=url class=field type=url placeholder="粘贴你的图源链接" autocomplete=off><div class=actions><button class=primary onclick="importFile(document.getElementById(\'url\').value.trim())">链接导入</button><button class=pill onclick="pick(0)">文件导入</button></div><p class=small>支持异次元 JSON 和压缩分享包。仅启用你信任的站点。可尝试表示规则格式匹配，网站可能失效。部分站点使用明文 HTTP。</p>';
  if (!sources.length) {
    main.innerHTML +=
      "<div class=empty>" +
      ic("source") +
      "<br>还没有图源<br><span class=small>可以先导入本地漫画，离线阅读。</span></div>";
    return;
  }
  main.innerHTML +=
    sec("我的图源", '<button class=red onclick="removeAll()">清空</button>') +
    '<input class=field placeholder="筛选名称、分组或网址" value="' +
    esc(filter) +
    '" oninput="filter=this.value;listSources()"><div id=list></div>';
  listSources();
}
let limit = 40;
function listSources() {
  let a = sources
    .map((s, i) => i)
    .filter((i) => {
      let s = sources[i];
      return (
        (!usable || supported(s)) &&
        [s.bookSourceName, s.bookSourceGroup, s.bookSourceUrl]
          .join(" ")
          .toLowerCase()
          .includes(filter.toLowerCase())
      );
    })
    .sort((i, j) => Number(!!sources[j].active) - Number(!!sources[i].active));
  $("#list").innerHTML =
    '<div class=actions><button class=pill onclick="usable=!usable;listSources()">' +
    (usable ? "可尝试" : "全部") +
    " " +
    a.length +
    ' ⇄</button><button class=red onclick="go(4)">搜索 · 已选 ' +
    sources.filter((s) => s.active).length +
    "</button></div><div class=box>" +
    a
      .slice(0, limit)
      .map((i) => {
        let s = sources[i],
          ok = supported(s);
        return (
          '<div class="sourceItem line"><button class=row ' +
          (ok ? "" : "disabled") +
          ' onclick="toggle(' +
          i +
          ')"><span class=grow><b class=clip>' +
          esc(s.bookSourceName) +
          '</b><span class="small clip">' +
          esc(s.bookSourceUrl) +
          "</span></span><span class=red>" +
          (ok ? (s.active ? "已启用" : "启用") : "需专用规则") +
          '</span></button><button type=button class="moreSource" aria-label="管理此图源" onclick="manageSource(' +
          i +
          ')">•••</button></div>'
        );
      })
      .join("") +
    "</div>" +
    (a.length > limit
      ? '<button class=pill onclick="limit+=40;listSources()">显示更多</button>'
      : "");
}
function toggle(i) {
  let s = sources[i];
  if (!s.active && sources.filter((s) => s.active).length >= 6)
    return toast("最多同时搜索 6 个图源");
  s.active = !s.active;
  results = [];
  status = "";
  searchReport.clear();
  canLoad = false;
  persist();
  listSources();
}
function removeAll() {
  if (confirm("清空所有图源？在线收藏需重新导入对应图源才能阅读。")) {
    sources = [];
    canLoad = false;
    results = [];
    status = "";
    searchReport.clear();
    persist();
    go(3);
  }
}
let nextPage = 1,
  canLoad = false;
function showResults() {
  $("#results").innerHTML =
    sec(query ? "搜索结果" : "离线短漫") +
    "<p class=small>" +
    esc(status) +
    "</p>" +
    (query ? searchBreakdown() : "") +
    grid(query ? results : samples) +
    (canLoad
      ? '<button class=pill style="display:block;margin:20px auto" onclick="runSearch(true)">加载更多</button>'
      : "") +
    (sources.some((s) => s.active)
      ? ""
      : empty("source", "联网搜索需先启用图源", "管理图源", "go(3)"));
}
async function runSearch(more = false) {
  if (!more || query !== $("#q").value.trim()) {
    nextPage = 1;
    more = false;
  }
  canLoad = false;
  let page = nextPage,
    added = 0;
  query = $("#q").value.trim();
  $("#q").blur();
  if (!more) searchReport.clear();
  let token = ++serial;
  if (!more)
    results = [...shelf.filter((b) => b.pages), ...samples].filter(
      (b, i, a) =>
        b.title.includes(query) && a.findIndex((x) => x.id === b.id) === i,
    );
  let a = query ? sources.filter((s) => s.active) : [],
    left = a.length,
    fail = 0;
  status = left ? "正在搜索…" : "";
  showResults();
  await Promise.all(
    a.map(async (s) => {
      let books = [],
        error = "",
        began = performance.now();
      try {
        books = await search(s, query, page);
      } catch (e) {
        error = e.message;
        fail++;
      }
      if (serial !== token) return;
      searchReport.set(s.id, {
        name: s.bookSourceName,
        count: books.length,
        error,
        elapsed: Math.round(performance.now() - began),
      });
      for (let b of books)
        if (!results.some((ex) => ex.id === b.id)) {
          results.push(b);
          added++;
        }
      left--;
      if (!left && added) {
        nextPage = page + 1;
        canLoad = true;
      }
      status = left
        ? "仍有 " + left + " 个图源正在搜索"
        : "找到 " +
          results.length +
          " 部" +
          (fail ? " · " + fail + " 个请求失败" : "") +
          (results.length ? "" : "，试试其他图源或关键词");
      if (more && !left && !added)
        status = fail ? "部分请求失败，请重新搜索" : "没有更多结果了";
      showResults();
    }),
  );
}
let reversed = false,
  ci = 0,
  pos = 0,
  pages = [],
  single = ls.single === "1",
  resumeY = 0;
function back() {
  if (typeof closeOfflineSheet === "function" && closeOfflineSheet())
    return true;
  if (closeReaderPanel()) return true;
  if (view === "reader") {
    start("detail");
    drawDetail();
    return true;
  }
  if (view !== "main") {
    let y = resumeY;
    go(tab);
    scrollTo(0, y);
    return true;
  }
  if (tab) {
    go(0);
    return true;
  }
  return false;
}
async function detail(b, auto = false) {
  resumeY = scrollY;
  start("detail");
  current = b;
  chapters = [];
  reversed = false;
  let token = serial;
  main.innerHTML =
    btn("back", "back()") + "<div class=empty>正在读取目录…</div>";
  try {
    let data = b.pages
      ? [{ name: "全一话", pages: b.pages }]
      : await catalog(b);
    if (token !== serial) return;
    chapters = data;
    drawDetail();
    if (auto) resume();
  } catch (e) {
    if (token === serial)
      main.innerHTML =
        btn("back", "back()") +
        empty("book", e.message, "重试", "detail(current)") +
        (has(b)
          ? '<button class=red onclick="favorite()">移出书架</button>'
          : "");
  }
}
function resume() {
  let r = recent(current),
    i = r ? chapters.findIndex((c) => c.url === r.chapterUrl) : -1;
  read(Math.max(i, 0), i >= 0 ? r.pos : 0);
}
function drawDetail() {
  const b = current,
    r = recent(b),
    marks = chapterMarks();
  const canResume = r && chapters.some((c) => c.url === r.chapterUrl);
  const summary = [b.author, b.source, b.pages ? b.pages.length + " 页" : ""]
    .filter(Boolean)
    .join(" · ");
  main.innerHTML =
    "<div class=reader-cover>" +
    img(b, "tint") +
    "</div><header>" +
    btn("back", "back()") +
    "<div class=line>" +
    (marks.length
      ? readerControl("markList", "查看书签", "marksPanel()", "class=circle")
      : "") +
    btn(has(b) ? "check" : "plus", "favorite()") +
    '</div></header><div class="center reader-intro">' +
    img(b, "poster") +
    "<h2>" +
    esc(b.title) +
    '</h2><p class="small clip">' +
    esc(summary) +
    "</p>" +
    '<button class="primary clip" onclick="resume()">' +
    (canResume ? "继续阅读 · 第 " + (r.pos + 1) + " 页" : "开始阅读") +
    "</button>" +
    (canResume
      ? '<div class=reader-fraction><span style="width:' +
        Math.min(100, (100 * (r.pos + 1)) / r.count) +
        '%"></span></div>'
      : "") +
    (typeof offlineButton === "function" ? offlineButton(b, chapters) : "") +
    '</div><p class="small reader-description">' +
    esc(b.intro) +
    "</p>" +
    sec(
      "目录 · " + chapters.length,
      chapters.length > 1
        ? '<button id=sortChapters class=red onclick="sortChapters()">' +
            readerIcon("sort") +
            (reversed ? "恢复顺序" : "倒序") +
            "</button>"
        : "",
    ) +
    (chapters.length > 18
      ? '<input id=chapterSearch class=field type=search placeholder="搜索章节" oninput="filterDirectory(this.value)">'
      : "") +
    "<div class=chapters id=chapterGrid></div>";
  filterDirectory();
}
function favorite() {
  let b = current;
  if (has(b)) {
    if (b.local && !confirm("删除本地漫画副本？原文件会保留。")) return;
    shelf = shelf.filter((x) => x.id !== b.id);
    if (b.local) {
      Mist.remove(b.id);
      updateMarks([]);
      historyList = historyList.filter((x) => x.id !== b.id);
      results = results.filter((x) => x.id !== b.id);
    }
    save();
    back();
    toast("已移出书架");
  } else {
    shelf.unshift(b);
    save();
    drawDetail();
    toast("已加入书架");
  }
}
async function read(i, p = 0) {
  if (i < 0 || i >= chapters.length) return toast("已到章节边界");
  setReaderVolume(false);
  start("reader");
  window.Mist?.immersive?.(true);
  document.body.classList.add("reading");
  ci = i;
  let token = serial;
  main.innerHTML =
    btn("back", "back()") + "<div class=empty>正在载入画页…</div>";
  try {
    let a = await pagesOf(current, chapters[i]);
    if (token !== serial) return;
    if (!a.length) throw Error("暂无可读画页");
    pages = a;
    pos = Math.max(0, Math.min(p, a.length - 1));
    renderReader();
  } catch (e) {
    if (token === serial)
      main.innerHTML =
        btn("back", "back()") + empty("book", e.message, "重试", "read(ci)");
  }
}
function track() {
  if (!$("#progress")) return;
  showPosition(pos);
  refreshMark();
  $("#slider").value = pos;
  let c = chapters[ci],
    b = {
      ...current,
      pos,
      count: pages.length,
      lastReadAt: Date.now(),
      chapter: c.name,
      chapterUrl: c.url,
    };
  historyList = [b, ...historyList.filter((x) => x.id !== b.id)].slice(0, 80);
  save();
}
let jumping = false;
function pic(i) {
  return (
    '<img alt="第 ' +
    (i + 1) +
    ' 页" loading="' +
    (single ? "eager" : "lazy") +
    '" style="aspect-ratio:auto 1 / 1" src="' +
    esc(pages[i]) +
    '" onerror="broken(this,' +
    i +
    ')">'
  );
}
function broken(el, i) {
  el.outerHTML =
    '<button class=failed style="width:100%" onclick="event.stopPropagation();this.outerHTML=pic(' +
    i +
    ')">第 ' +
    (i + 1) +
    " 页加载失败 · 点击重试</button>";
}
function mode() {
  single = !single;
  ls.single = +single;
  renderReader();
}
function step(d) {
  const p = pos + d;
  if (p < 0 || p >= pages.length)
    return toast(d < 0 ? "已经是第一页" : "已经是最后一页");
  jump(p);
}
function jump(p) {
  if (!$("#paper") || !pages.length) return;
  pos = Math.max(0, Math.min(p, pages.length - 1));
  jumping = true;
  if (single) {
    $("#paper").innerHTML = pic(pos);
    scrollTo(0, 0);
  } else $("#paper").children[pos].scrollIntoView();
  track();
  requestAnimationFrame(() =>
    requestAnimationFrame(() => {
      jumping = false;
    }),
  );
}
function tap(e) {
  if (window.visualViewport?.scale > 1.03) return;
  const shift = ls.rtl === "1" ? -1 : 1;
  if (single && e.clientX < innerWidth * 0.3) step(-shift);
  else if (single && e.clientX > innerWidth * 0.7) step(shift);
  else document.body.classList.toggle("hidden");
}
window.addEventListener("scroll", () => {
  if (
    jumping ||
    view !== "reader" ||
    single ||
    !$("#paper") ||
    $("#readerPanel")
  )
    return;
  const a = $("#paper").children;
  let l = 0,
    h = pages.length - 1;
  if (
    scrollY > 0 &&
    scrollY + innerHeight >= document.documentElement.scrollHeight - 2
  )
    l = h;
  // In a strip choose the upper visible page. Preserve the target of explicit jumps.
  while (l < h) {
    const m = (l + h) >> 1;
    if (a[m].getBoundingClientRect().bottom < Math.min(innerHeight * 0.23, 120))
      l = m + 1;
    else h = m;
  }
  if (l !== pos) {
    pos = l;
    track();
  }
});
let swipe = null;
window.addEventListener(
  "touchstart",
  (e) => {
    swipe =
      single &&
      view === "reader" &&
      e.touches.length === 1 &&
      e.target.closest("#paper") &&
      !e.target.closest("button")
        ? e.touches[0]
        : null;
  },
  { passive: true },
);
window.addEventListener("touchcancel", () => (swipe = null));
window.addEventListener(
  "touchend",
  (e) => {
    if (!swipe || view !== "reader" || !single) return;
    let origin = swipe;
    swipe = null;
    const pt = e.changedTouches[0],
      dx = pt.clientX - origin.clientX;
    if (
      window.visualViewport?.scale > 1.03 ||
      e.touches.length ||
      Math.abs(dx) < 48 ||
      Math.abs(dx) < Math.abs(pt.clientY - origin.clientY) * 1.3
    )
      return;
    if (e.cancelable) e.preventDefault();
    step((dx < 0 ? 1 : -1) * (ls.rtl === "1" ? -1 : 1));
  },
  { passive: false },
);
function refreshAppearance() {
  document.body.classList.toggle("reduced", !!window.Mist?.reduceMotion?.());
  window.dispatchEvent(new Event("resize"));
}
refreshAppearance();
theme();
go(0);
init();
