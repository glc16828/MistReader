// Home, library and provider management. No automatic probes or remote discovery.
const searchReport = new Map();
let shelfTerm = "",
  shelfType = 0,
  shelfSort = 0,
  historyEdit = false;
function resetShelf() {
  shelfTerm = "";
  shelfType = 0;
  shelfSort = 0;
}
function homeBooks() {
  const seen = new Set();
  return [...historyList.slice(0, 5), ...samples].filter((b) => {
    if (seen.has(b.id)) return false;
    seen.add(b.id);
    return true;
  });
}
function homeMeta(b) {
  const last = recent(b);
  return last
    ? last.chapter + " · 第 " + (last.pos + 1) + " 页"
    : b.source + " · 全 " + b.pages.length + " 页";
}
function homeSection() {
  if (shelf.length)
    return (
      sec("最近收藏", '<button class=red onclick="go(1)">全部 ›</button>') +
      grid(shelf.slice(0, 6))
    );
  return sec("我的漫画");
}
function drawShelf() {
  main.insertAdjacentHTML(
    "beforeend",
    '<input class="field" type="search" id="shelfQuery" aria-label="筛选书架" placeholder="搜索书名、作者或来源" value="' +
      esc(shelfTerm) +
      '" oninput="shelfTerm=this.value;updateShelf()"><div id=shelfContent></div>',
  );
  updateShelf();
}
function updateShelf() {
  const modes = ["全部", "在读", "未读", "本地", "书签"];
  const terms = shelfTerm.toLocaleLowerCase().trim();
  const books = shelf.filter((b) => {
    const r = recent(b);
    return (
      [true, !!r, !r, !!b.local, !!localStorage.getItem("marks:" + b.id)][
        shelfType
      ] &&
      [b.title, b.author, b.source]
        .join(" ")
        .toLocaleLowerCase()
        .includes(terms)
    );
  });
  if (shelfSort === 1)
    books.sort((a, b) =>
      a.title.localeCompare(b.title, "zh", { numeric: true }),
    );
  if (shelfSort === 2) {
    const order = new Map(historyList.map((b, i) => [b.id, i]));
    books.sort(
      (a, b) => (order.get(a.id) ?? Infinity) - (order.get(b.id) ?? Infinity),
    );
  }
  const chips = modes
    .map(
      (m, i) =>
        '<button aria-pressed="' +
        (i === shelfType) +
        '" onclick="shelfType=' +
        i +
        ';updateShelf()">' +
        m +
        "</button>",
    )
    .join("");
  $("#shelfContent").innerHTML =
    "<div class=libraryFilters>" +
    chips +
    "</div>" +
    sec(
      "收藏 · " + books.length,
      '<button class="red sortOption" onclick="shelfSort=(shelfSort+1)%3;updateShelf()">' +
        ["收藏顺序", "书名顺序", "最近阅读"][shelfSort] +
        " ⇅</button>",
    ) +
    (books.length
      ? grid(books)
      : shelf.length
        ? empty("books", "没有符合条件的收藏", "重置筛选", "resetShelf();go(1)")
        : empty("books", "书架还是空的", "导入本地漫画", "imports()"));
}
function drawHistory() {
  if (!historyList.length) {
    historyEdit = false;
    main.insertAdjacentHTML(
      "beforeend",
      empty("time", "还没有阅读记录", "去看短漫", "go(0)"),
    );
    return;
  }
  let html = sec(
    "最近阅读",
    "<div class=line>" +
      (historyEdit
        ? '<button class=red onclick="clearRecent()">清空</button>'
        : "") +
      '<button class=red onclick="historyEdit=!historyEdit;go(2)">' +
      (historyEdit ? "完成" : "编辑") +
      "</button></div>",
  );
  html +=
    "<div class=box>" +
    historyList
      .map((b, i) => {
        const date = b.lastReadAt
          ? new Date(b.lastReadAt).toLocaleDateString("zh-CN", {
              month: "short",
              day: "numeric",
            })
          : "";
        const pct =
          Math.min(
            100,
            Math.round(((b.pos + 1) * 100) / Math.max(b.count, 1)),
          ) || 0;
        return (
          '<div class="line historyItem"><button class="row grow" onclick="detail(historyList[' +
          i +
          '],true)">' +
          img(b) +
          "<div class=grow><b class=clip>" +
          esc(b.title) +
          '</b><span class="small clip">' +
          esc(b.chapter) +
          " · " +
          (b.pos + 1) +
          " / " +
          b.count +
          ' 页</span><span class=readingLine><i style="width:' +
          pct +
          '%"></i></span></div>' +
          '<span class="small date">' +
          date +
          "</span></button>" +
          (historyEdit
            ? '<button class=red onclick="removeRecent(' +
              i +
              ')">删除</button>'
            : "") +
          "</div>"
        );
      })
      .join("") +
    "</div>";
  main.insertAdjacentHTML("beforeend", html);
}
function removeRecent(i) {
  historyList.splice(i, 1);
  save();
  go(2);
}
function manageSource(i) {
  const s = sources[i];
  if (!s) return;
  start("provider");
  const valid = supported(s);
  main.innerHTML =
    "<header>" +
    btn("back", "back()") +
    "<h2>图源管理</h2><span></span></header>" +
    '<div class="box providerInfo"><b>' +
    esc(s.bookSourceName) +
    "</b><p class=small>" +
    esc(s.bookSourceUrl || "未填写站点") +
    "</p><p class=small>" +
    esc(s.bookSourceGroup || "未分组") +
    " · " +
    (valid ? (s.active ? "已启用" : "已停用") : "需专用规则") +
    "</p></div>" +
    (valid
      ? sec("测试搜索") +
        '<form class=line onsubmit="probeSource(' +
        i +
        ');return false"><input class=field id=probeTerm required maxlength=80 placeholder="输入测试关键词"><button type=submit class=primary id=probeButton>测试</button></form><p class=small id=probeResult>仅向此图源发送本次搜索词。耗时包括网络请求和结果解析。</p>'
      : "<p class=small>此规则缺少必要字段或使用了暂不支持的脚本。</p>") +
    '<button class="pill red removeSource" onclick="deleteSource(' +
    i +
    ')">删除此图源</button>';
}
async function probeSource(i) {
  const input = $("#probeTerm"),
    q = input.value.trim(),
    node = $("#probeResult"),
    button = $("#probeButton");
  if (!q || button.disabled) return;
  input.blur();
  button.disabled = true;
  node.textContent = "正在测试…";
  const begin = performance.now();
  try {
    const data = await search(sources[i], q);
    node.textContent =
      Math.round(performance.now() - begin) +
      " 毫秒 · " +
      (data.length
        ? "解析到 " + data.length + " 部，首条为《" + data[0].title + "》"
        : "无结果，请换关键词或检查规则");
  } catch (e) {
    node.textContent = "测试失败 · " + e.message;
  } finally {
    button.disabled = false;
  }
}
function deleteSource(i) {
  if (!confirm("删除此图源？书架记录保留，重新导入后可以继续在线阅读。"))
    return;
  sources.splice(i, 1);
  results = [];
  query = "";
  status = "";
  canLoad = false;
  searchReport.clear();
  persist();
  go(3);
}
function searchBreakdown() {
  if (!searchReport.size) return "";
  return (
    "<details class=searchBreakdown><summary>各图源搜索情况</summary>" +
    Array.from(
      searchReport.values(),
      (r) =>
        '<div class=line><b class="grow clip">' +
        esc(r.name) +
        "</b><span>" +
        esc(r.error || r.count + " 部") +
        " · " +
        r.elapsed +
        " ms</span></div>",
    ).join("") +
    "</details>"
  );
}
