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
  start("main");
  tab = i;
  offset = 0;
  main.innerHTML = head();
  if (i === 0) {
    let h = new Date().getHours();
    main.innerHTML +=
      sec(
        h < 6 ? "夜深了" : h < 12 ? "早上好" : h < 18 ? "下午好" : "晚上好",
        "<span class=small>原创短漫</span>",
      ) +
      "<div class=rail>" +
      samples
        .map(
          (b) =>
            "<button class=hero " +
            action(b) +
            ">" +
            img(b) +
            '<div class="caption line"><div class=grow><b>' +
            b.title +
            "</b><span>" +
            b.source +
            "　·　全 4 页</span></div><div class=circle>" +
            ic("book") +
            "</div></div></button>",
        )
        .join("") +
      "</div>" +
      sec(
        shelf.length ? "最近收藏" : "短漫精选",
        shelf.length ? '<button class=red onclick="go(1)">全部 ›</button>' : "",
      ) +
      grid(
        shelf.length
          ? shelf.slice(0, 6)
          : [samples[2], samples[0], samples[1]].map((b, i) => ({
              ...b,
              cover: ["p01.jpg", "p12.jpg", "p22.jpg"][i],
            })),
      ) +
      "<div class=box>" +
      row(
        "source",
        "在线图源",
        sources.length
          ? "已启用 " + sources.filter((s) => s.active).length + " 个"
          : "导入异次元图源，搜索更多漫画",
        "go(3)",
      ) +
      row("download", "本地导入", "CBZ、ZIP 或多张图片", "imports()") +
      "</div>";
  }
  if (i === 1)
    main.innerHTML +=
      sec("我的收藏", "<span class=small>" + shelf.length + " 部</span>") +
      (shelf.length
        ? grid(shelf)
        : empty("books", "书架还是空的", "导入本地漫画", "imports()"));
  if (i === 2)
    main.innerHTML += historyList.length
      ? sec(
          "最近阅读",
          '<button class=red onclick="clearRecent()">清空</button>',
        ) +
        "<div class=box>" +
        historyList
          .map(
            (b) =>
              "<button class=row " +
              action(b) +
              ">" +
              img(b) +
              "<div class=grow><b class=clip>" +
              esc(b.title) +
              '</b><span class="small clip">' +
              esc(b.chapter) +
              " · " +
              (b.pos + 1) +
              " / " +
              b.count +
              " 页</span></div>" +
              ic("arrow") +
              "</button>",
          )
          .join("") +
        "</div>"
      : empty("time", "还没有阅读记录", "去看短漫", "go(0)");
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
          "<button class=row " +
          (ok ? "" : "disabled") +
          ' onclick="toggle(' +
          i +
          ')"><span class=grow><b class=clip>' +
          esc(s.bookSourceName) +
          '</b><span class="small clip">' +
          esc(s.bookSourceUrl) +
          "</span></span><span class=red>" +
          (ok ? (s.active ? "已启用" : "启用") : "需专用规则") +
          "</span></button>"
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
      let books = [];
      try {
        books = await search(s, query, page);
      } catch {
        fail++;
      }
      if (serial !== token) return;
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
  let b = current,
    r = recent(b),
    a = chapters.map((c, i) => i);
  if (reversed) a.reverse();
  main.innerHTML =
    '<div style="position:absolute;inset:0;overflow:hidden;height:360px;z-index:-1">' +
    img(b, "tint") +
    "</div><header>" +
    btn("back", "back()") +
    btn(has(b) ? "check" : "plus", "favorite()") +
    "</header><div class=center>" +
    img(b, "poster") +
    "<h2>" +
    esc(b.title) +
    "</h2><p class=small>" +
    esc(
      [b.author, b.source, b.pages ? b.pages.length + " 页" : ""]
        .filter(Boolean)
        .join(" · "),
    ) +
    '</p><button class=primary style="margin:16px 0;width:75%" onclick="resume()">' +
    (r ? "继续阅读 · 第 " + (r.pos + 1) + " 页" : "开始阅读") +
    "</button></div><p class=small>" +
    esc(b.intro) +
    "</p>" +
    sec(
      "目录 · " + a.length,
      '<button class=red onclick="reversed=!reversed;drawDetail()">' +
        (reversed ? "恢复顺序" : "倒序") +
        "</button>",
    ) +
    "<div class=chapters>" +
    a
      .map(
        (i) =>
          '<button class="clip ' +
          (r && r.chapterUrl === chapters[i].url ? "red" : "") +
          '" onclick="read(' +
          i +
          ')">' +
          esc(chapters[i].name) +
          "</button>",
      )
      .join("") +
    "</div>";
}
function favorite() {
  let b = current;
  if (has(b)) {
    if (b.local && !confirm("删除本地漫画副本？原文件会保留。")) return;
    shelf = shelf.filter((x) => x.id !== b.id);
    if (b.local) {
      Mist.remove(b.id);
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
  start("reader");
  document.body.classList.add("reading");
  ci = i;
  let token = serial;
  main.innerHTML =
    btn("back", "back()") + "<div class=empty>正在载入画页…</div>";
  try {
    let a = await pagesOf(current, chapters[i]);
    if (token !== serial) return;
    pages = a;
    pos = Math.min(p, a.length - 1);
    renderReader();
  } catch (e) {
    if (token === serial)
      main.innerHTML =
        btn("back", "back()") + empty("book", e.message, "重试", "read(ci)");
  }
}
function track() {
  if (!$("#progress")) return;
  $("#progress").textContent = pos + 1 + " / " + pages.length;
  $("#slider").value = pos;
  let c = chapters[ci],
    b = {
      ...current,
      pos,
      count: pages.length,
      chapter: c.name,
      chapterUrl: c.url,
    };
  historyList = [b, ...historyList.filter((x) => x.id !== b.id)].slice(0, 80);
  save();
}
let jumping = false;
function renderReader() {
  let c = chapters[ci];
  main.innerHTML =
    '<div class=readerbar><button onclick="back()">' +
    ic("back") +
    '</button><b class="grow clip">' +
    esc(current.title) +
    " · " +
    esc(c.name) +
    '</b><button onclick="mode()">' +
    (single ? "切换条漫" : "切换单页") +
    '</button></div><div id=paper class="' +
    (single ? "single" : "") +
    '" onclick="tap(event)"></div><div class="readerbar bottom"><div class=line><button onclick="read(ci-1)">上一话</button><span class="grow center" id=progress></span><button onclick="read(ci+1)">下一话</button></div><input type=range min=0 max="' +
    (pages.length - 1) +
    '" id=slider onchange="jump(+this.value)"><div class=line><button onclick="step(-1)">上一页</button><button class="grow center" onclick="back()">目录</button><button onclick="step(1)">下一页</button></div></div>';
  if (!single)
    $("#paper").innerHTML =
      pages.map((p, i) => "<div class=page>" + pic(i) + "</div>").join("") +
      '<div class=center style="padding:26px 0 170px"><button class=pill onclick="event.stopPropagation();' +
      (ci + 1 < chapters.length ? "read(ci+1)" : "back()") +
      '">' +
      (ci + 1 < chapters.length ? "下一话" : "已读完 · 返回目录") +
      "</button></div>";
  jump(pos);
}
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
  if (pos + d < 0 || pos + d >= pages.length)
    return toast(d < 0 ? "已经是第一页" : "已经是最后一页");
  jump(pos + d);
}
function jump(p) {
  pos = p;
  jumping = true;
  if (single) {
    $("#paper").innerHTML = pic(p);
    scrollTo(0, 0);
  } else document.querySelectorAll(".page")[p].scrollIntoView();
  track();
  requestAnimationFrame(() => requestAnimationFrame(() => (jumping = false)));
}
function tap(e) {
  if (single && e.clientX < innerWidth * 0.3) step(-1);
  else if (single && e.clientX > innerWidth * 0.7) step(1);
  else document.body.classList.toggle("hidden");
}
window.addEventListener("scroll", () => {
  if (jumping || view !== "reader" || single || !$("#paper")) return;
  let a = document.querySelectorAll(".page"),
    l = 0,
    h = a.length - 1;
  while (l < h) {
    let m = (l + h) >> 1;
    if (a[m].getBoundingClientRect().bottom < innerHeight * 0.45) l = m + 1;
    else h = m;
  }
  if (l !== pos) {
    pos = l;
    track();
  }
});
let sx, sy;
window.addEventListener(
  "touchstart",
  (e) => {
    sx = e.touches[0].clientX;
    sy = e.touches[0].clientY;
  },
  { passive: true },
);
window.addEventListener("touchend", (e) => {
  if (single && view === "reader" && e.target.closest("#paper")) {
    let d = e.changedTouches[0].clientX - sx;
    if (Math.abs(d) > 55 && Math.abs(e.changedTouches[0].clientY - sy) < 60)
      step(d < 0 ? 1 : -1);
  }
});
theme();
go(0);
init();
