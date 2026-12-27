// Reader settings and bookmarks are local. No remote chapter is requested here.
const readerPaths = {
  bookmark: "M6 4Q6 3 7 3H17Q18 3 18 4V21L12 17L6 21Z",
  list: "M3 5h1M3 12h1M3 19h1M8 5h13M8 12h13M8 19h13",
  settings:
    "M3 7h4M12 7h9M3 17h9M17 17h4M12 7a2.5 2.5 0 1 1-5 0a2.5 2.5 0 1 1 5 0M17 17a2.5 2.5 0 1 1-5 0a2.5 2.5 0 1 1 5 0",
  scroll: "M6 3H18V8H6ZM6 12H18V21H6Z",
  sheet: "M5 3H19V21H5ZM9 7H15M9 11H15",
  before: "M6 5V19M18 5L10 12L18 19",
  after: "M18 5V19M6 5L14 12L6 19",
  markList: "M4 4H12V17L8 14L4 17ZM16 6H21M16 12H21M16 18H21",
  sort: "M7 20V4L3 8M17 4V20L21 16",
};
function readerIcon(k) {
  return readerPaths[k]
    ? '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round"><path d="' +
        readerPaths[k] +
        '"/></svg>'
    : ic(k);
}
function readerControl(k, label, fn, attr = "") {
  return (
    '<button aria-label="' +
    label +
    '" onclick="' +
    fn +
    '" ' +
    attr +
    ">" +
    readerIcon(k) +
    "</button>"
  );
}
function chapterMarks(id = current.id) {
  return JSON.parse(localStorage.getItem("marks:" + id) || "[]");
}
function updateMarks(items) {
  try {
    const key = "marks:" + current.id;
    if (items.length) localStorage.setItem(key, JSON.stringify(items));
    else localStorage.removeItem(key);
    return true;
  } catch {
    toast("保存失败，请检查剩余空间");
    return false;
  }
}
function here(m) {
  return m.url === chapters[ci]?.url && m.page === pos;
}
function refreshMark() {
  const el = $("#bookmark");
  if (!el) return;
  const marked = chapterMarks().some(here);
  el.setAttribute("aria-pressed", String(marked));
  el.setAttribute("aria-label", marked ? "移除书签" : "添加书签");
}
function toggleMark() {
  const a = chapterMarks(),
    exists = a.some(here);
  if (
    !updateMarks(
      exists
        ? a.filter((m) => !here(m))
        : [
            { url: chapters[ci].url, label: chapters[ci].name, page: pos },
            ...a,
          ],
    )
  )
    return;
  refreshMark();
  toast(exists ? "已移除书签" : "已加入书签 · 第 " + (pos + 1) + " 页");
}
function gotoMark(index) {
  const mark = chapterMarks()[index];
  if (!mark) return;
  const i = chapters.findIndex((c) => c.url === mark.url);
  if (i < 0) return toast("该章节暂时不在目录中");
  closeReaderPanel();
  if (view === "reader" && i === ci) jump(mark.page);
  else read(i, mark.page);
}
function deleteMark(index) {
  let a = chapterMarks();
  a.splice(index, 1);
  if (updateMarks(a)) {
    refreshMark();
    if (view === "detail") drawDetail();
    marksPanel();
  }
}
function marksPanel() {
  const list = chapterMarks();
  readerPanel(
    "书签 · " + list.length,
    list.length
      ? list
          .map(
            (m, i) =>
              '<div class="line mark-item"><button class=grow onclick="gotoMark(' +
              i +
              ')"><b class=clip>' +
              esc(m.label) +
              "</b><span>第 " +
              (m.page + 1) +
              " 页</span></button>" +
              readerControl("close", "删除书签", "deleteMark(" + i + ")") +
              "</div>",
          )
          .join("")
      : '<p class="mark-empty">阅读时点击右上角的书签图标<br>就能留住喜欢的画面</p>',
  );
}
function readerPanel(title, html) {
  $("aside").style.display = "none";
  closeReaderPanel();
  const overlay = document.createElement("div");
  overlay.id = "readerPanel";
  overlay.onclick = (e) => {
    if (e.target === overlay) closeReaderPanel();
  };
  overlay.innerHTML =
    '<section role="dialog" aria-modal="true" class="reader-sheet glass"><header><h2>' +
    title +
    "</h2>" +
    readerControl("close", "关闭", "closeReaderPanel()") +
    "</header>" +
    html +
    "</section>";
  main.appendChild(overlay);
  setReaderVolume(false);
}
function closeReaderPanel() {
  const overlay = $("#readerPanel");
  if (!overlay) return false;
  overlay.remove();
  setReaderVolume(true);
  return true;
}
function readerSettings() {
  const dim = Number(ls.dim) || 0;
  readerPanel(
    "阅读设置",
    '<div class="reader-setting"><b>翻页方式</b><div class=reader-tabs>' +
      ["条漫", "左翻", "右翻"]
        .map(
          (label, n) =>
            '<button class="' +
            (n === (single ? (ls.rtl === "1" ? 2 : 1) : 0) ? "chosen" : "") +
            '" onclick="chooseMode(' +
            n +
            ')">' +
            label +
            "</button>",
        )
        .join("") +
      "</div></div>" +
      '<p class="mode-hint">左翻向左滑动前进，右翻向右滑动前进</p>' +
      "<div class=reader-setting><b>画面亮度</b><output id=lightValue>" +
      (100 - dim) +
      '%</output></div><div class="line light-range">' +
      ic("moon") +
      '<input type=range aria-label="画面亮度" min=30 max=100 value="' +
      (100 - dim) +
      '" oninput="setLight(+this.value)">' +
      ic("sun") +
      "</div>" +
      readerSwitch("showPage", "隐藏工具栏时显示页码", ls.showPage !== "0") +
      (window.Mist?.volumeEnabled
        ? readerSwitch("volume", "音量键翻页", ls.volume === "1") +
          "<p class=mode-hint>音量减向前阅读，音量加返回上一页</p>"
        : "") +
      '<div class="reader-setting">' +
      readerControl("markList", "查看书签", "marksPanel()", "class=chip") +
      '<button class=grow onclick="marksPanel()">全部书签 · ' +
      chapterMarks().length +
      "</button>" +
      ic("arrow") +
      "</div>" +
      (typeof offlineButton === "function"
        ? offlineButton(current, chapters)
        : ""),
  );
}
function readerSwitch(key, label, on) {
  return (
    '<label class="reader-setting"><b>' +
    label +
    "</b><input class=reader-switch type=checkbox " +
    (on ? "checked" : "") +
    " onchange=\"readerPreference('" +
    key +
    "',this.checked)\"></label>"
  );
}
function readerPreference(key, on) {
  ls[key] = on ? "1" : "0";
  if (key === "showPage") $("#quietPage").hidden = !on;
}
function setLight(value) {
  ls.dim = 100 - value;
  $("#lightValue").textContent = value + "%";
  $("#dimmer").style.opacity = ls.dim / 100;
}
function chooseMode(n) {
  single = n !== 0;
  ls.single = +single;
  if (single) ls.rtl = +(n === 2);
  renderReader();
}
function setReaderVolume(ready) {
  window.Mist?.volumeEnabled?.(
    !!(ready && view === "reader" && ls.volume === "1" && $("#paper")),
  );
}
window.volumeStep = (direction) => {
  if (
    view === "reader" &&
    $("#paper") &&
    !$("#readerPanel") &&
    ls.volume === "1"
  )
    step(Math.sign(direction));
};
function seekPanel() {
  readerPanel(
    "跳转到第几页",
    '<form id=seekForm class=line><input id=pageNumber type=number inputmode=numeric min=1 max="' +
      pages.length +
      '" value="' +
      (pos + 1) +
      '" required aria-label="页码"><span>共 ' +
      pages.length +
      " 页</span><button class=primary>跳转</button></form>",
  );
  $("#seekForm").onsubmit = (e) => {
    e.preventDefault();
    const page = Number($("#pageNumber").value) - 1;
    closeReaderPanel();
    jump(page);
  };
  $("#pageNumber").focus();
  $("#pageNumber").select();
}
function renderReader() {
  const c = chapters[ci],
    total = pages.length;
  const tools = [
    ["list", "目录", "back()"],
    ["back", "上一页", "step(-1)"],
    [single ? "scroll" : "sheet", single ? "切换条漫" : "切换单页", "mode()"],
    ["arrow", "下一页", "step(1)"],
    ["settings", "设置", "readerSettings()"],
  ];
  main.innerHTML =
    '<div class="readerbar reader-top">' +
    readerControl("back", "返回目录", "back()") +
    "<div class=grow><b class=clip>" +
    esc(current.title) +
    "</b><span class=clip>" +
    esc(c.name) +
    "</span></div>" +
    readerControl("markList", "全部书签", "marksPanel()") +
    readerControl("bookmark", "添加书签", "toggleMark()", "id=bookmark") +
    "</div>" +
    '<div id=paper class="' +
    (single ? "single" : "") +
    '" onclick="tap(event)"></div><div id=dimmer style="opacity:' +
    (Number(ls.dim) || 0) / 100 +
    '"></div>' +
    "<span id=quietPage " +
    (ls.showPage === "0" ? "hidden" : "") +
    "></span>" +
    '<div class="readerbar bottom"><div class="page-controls">' +
    readerControl(
      "before",
      "上一话",
      "read(ci-1)",
      ci === 0 ? "disabled" : "",
    ) +
    '<input type=range aria-label="阅读进度" min=0 max="' +
    (total - 1) +
    '" id=slider oninput="showPosition(+this.value)" onchange="jump(+this.value)">' +
    '<button id=progress aria-label="跳转页码" onclick="seekPanel()"></button>' +
    readerControl(
      "after",
      "下一话",
      "read(ci+1)",
      ci + 1 === chapters.length ? "disabled" : "",
    ) +
    "</div><div class=reader-tools>" +
    tools
      .map(
        ([icon, label, fn]) =>
          '<button onclick="' +
          fn +
          '">' +
          readerIcon(icon) +
          "<span>" +
          label +
          "</span></button>",
      )
      .join("") +
    "</div></div>";
  if (!single)
    $("#paper").innerHTML =
      pages.map((p, i) => "<div class=page>" + pic(i) + "</div>").join("") +
      '<div class="center reader-end"><button class=pill onclick="event.stopPropagation();' +
      (ci + 1 < chapters.length ? "read(ci+1)" : "back()") +
      '">' +
      (ci + 1 < chapters.length ? "下一话" : "已读完 · 返回目录") +
      "</button></div>";
  jump(pos);
  setReaderVolume(true);
}
function showPosition(i) {
  const text = i + 1 + " / " + pages.length;
  $("#progress").textContent = text;
  $("#quietPage").textContent = text;
}

function bookMarksFor(b) {
  return chapterMarks(b.id);
}
function filterDirectory(term = "") {
  const q = term.trim().toLowerCase();
  let sequence = chapters
    .map((c, i) => i)
    .filter((i) => chapters[i].name.toLowerCase().includes(q));
  if (reversed) sequence.reverse();
  let last = recent(current);
  $("#chapterGrid").innerHTML =
    sequence
      .map(
        (i) =>
          '<button class="clip ' +
          (last && last.chapterUrl === chapters[i].url ? "red" : "") +
          '" onclick="read(' +
          i +
          ')">' +
          esc(chapters[i].name) +
          "</button>",
      )
      .join("") || "<p class=small>没有匹配的章节</p>";
}
function sortChapters() {
  reversed = !reversed;
  $("#sortChapters").innerHTML =
    readerIcon("sort") + (reversed ? "恢复顺序" : "倒序");
  filterDirectory($("#chapterSearch")?.value || "");
}
