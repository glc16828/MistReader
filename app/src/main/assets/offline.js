// Downloads are stored in a separate database so clearing a source never removes
// a user's saved chapters. The last metadata write publishes a complete chapter.
const offlineStore = (() => {
  let opening;
  const records = new Map();
  const key = (book, chapter) => JSON.stringify([book.id, chapter.url]);
  const range = (id) =>
    IDBKeyRange.bound([id, 0], [id, Number.MAX_SAFE_INTEGER]);

  function transaction(db, stores, mode, perform) {
    return new Promise((resolve, reject) => {
      const tx = db.transaction(stores, mode);
      const request = perform(tx);
      tx.oncomplete = () => resolve(request?.result);
      tx.onabort = () => reject(tx.error || Error("离线存储写入中断"));
    });
  }
  function remove(db, id) {
    return transaction(db, ["index", "images"], "readwrite", (tx) => {
      tx.objectStore("index").delete(id);
      tx.objectStore("images").delete(range(id));
    });
  }
  function open() {
    if (!opening)
      opening = new Promise((resolve, reject) => {
        const req = indexedDB.open("mist-offline", 1);
        req.onupgradeneeded = () => {
          req.result.createObjectStore("index", { keyPath: "id" });
          req.result.createObjectStore("images");
        };
        req.onerror = () => reject(req.error);
        req.onsuccess = async () => {
          const db = req.result;
          try {
            const entries = await transaction(db, "index", "readonly", (tx) =>
              tx.objectStore("index").getAll(),
            );
            for (const entry of entries) {
              // Clean up interrupted downloads after process termination.
              if (entry.pending) await remove(db, entry.id);
              else records.set(entry.id, entry);
            }
            resolve(db);
          } catch (e) {
            reject(e);
          }
        };
      });
    return opening;
  }
  async function saveChapter(book, chapter, order, job) {
    const db = await open();
    const id = key(book, chapter);
    if (records.has(id)) return;
    const signal = job.controller.signal;
    const check = () => {
      if (signal.aborted) throw Error("已取消下载");
      source(book);
    };
    check();
    const urls = await networkPages(book, chapter, signal);
    check();
    const entry = {
      id,
      book,
      chapter: { name: chapter.name, url: chapter.url },
      order,
      size: 0,
      count: urls.length,
      date: Date.now(),
    };
    const write = (row) =>
      transaction(db, "index", "readwrite", (tx) =>
        tx.objectStore("index").put(row),
      );
    await write({ id, pending: true });
    try {
      job.total = urls.length;
      for (const [i, url] of urls.entries()) {
        check();
        const response = await fetch(url, { signal, cache: "no-store" });
        if (!response.ok) throw Error("第 " + (i + 1) + " 页无法下载");
        const blob = await response.blob();
        if (blob.size > 32 * 1024 * 1024 || !blob.size)
          throw Error("第 " + (i + 1) + " 页为空或超过 32 MB");
        // Some servers return HTML error pages even when the status is 200.
        const preview = new Image();
        const tmp = URL.createObjectURL(blob);
        try {
          await new Promise((resolve, reject) => {
            preview.onload = () => resolve();
            preview.onerror = () =>
              reject(Error("第 " + (i + 1) + " 页图片无效"));
            preview.src = tmp;
          });
        } finally {
          URL.revokeObjectURL(tmp);
        }
        check();
        await transaction(db, "images", "readwrite", (tx) =>
          tx.objectStore("images").put(blob, [id, i]),
        );
        entry.size += blob.size;
        job.done = i + 1;
        offlineProgress();
      }
      check();
      await write(entry);
      records.set(id, entry);
    } catch (e) {
      await remove(db, id).catch(() => {});
      throw e;
    }
  }
  async function erase(id) {
    await remove(await open(), id);
    records.delete(id);
  }
  async function images(id) {
    const db = await open();
    return transaction(db, "images", "readonly", (tx) =>
      tx.objectStore("images").getAll(range(id)),
    );
  }
  function saved(book) {
    return [...records.values()]
      .filter((e) => !book || e.book.id === book.id)
      .sort((a, b) => (book ? a.order - b.order : b.date - a.date));
  }
  return { open, records, key, saveChapter, erase, images, saved };
})();

const offlineLinks = new Set();
const offlineOnly = new WeakSet();
function releaseOfflinePages() {
  for (const link of offlineLinks) URL.revokeObjectURL(link);
  offlineLinks.clear();
}
window.addEventListener("pagehide", releaseOfflinePages);

async function catalog(book) {
  const only = offlineOnly.has(book) || navigator.onLine === false;
  if (!only) {
    try {
      return await networkCatalog(book);
    } catch (error) {
      await offlineStore.open().catch(() => {});
      if (!offlineStore.saved(book).length) throw error;
    }
  }
  await offlineStore.open();
  const saved = offlineStore.saved(book);
  if (!saved.length) throw Error("当前无法联网，本书没有离线章节");
  if (!offlineOnly.has(book)) toast("当前仅展示已下载章节");
  return saved.map((e) => e.chapter);
}
async function pagesOf(book, chapter) {
  if (chapter.pages) return chapter.pages;
  const token = serial;
  await offlineStore.open().catch(() => {});
  const id = offlineStore.key(book, chapter);
  const entry = offlineStore.records.get(id);
  if (!entry) {
    if (offlineOnly.has(book)) throw Error("该离线章节已删除");
    return networkPages(book, chapter);
  }
  const blobs = await offlineStore.images(id);
  if (token !== serial) return [];
  if (blobs.length !== entry.count)
    throw Error("离线文件不完整，请删除后重新下载");
  return blobs.map((blob) => {
    const url = URL.createObjectURL(blob);
    offlineLinks.add(url);
    return url;
  });
}

let offlineTask = null,
  offlineSheet = null;
function offlineButton(book, list) {
  if (!book?.sid || !list?.length) return "";
  return (
    '<button class="offline-pill" onclick="openOfflineSheet()">' +
    ic("download") +
    "<span>离线阅读</span></button>"
  );
}
function closeOfflineSheet() {
  if (!offlineSheet) return false;
  document.body.style.overflow = offlineSheet.previous;
  offlineSheet.el.remove();
  offlineSheet = null;
  return true;
}
function formatStorage(bytes) {
  return bytes < 1048576
    ? Math.ceil(bytes / 1024) + " KB"
    : (bytes / 1048576).toFixed(1) + " MB";
}
function offlineProgress() {
  const container = document.querySelector("#offline-progress");
  if (!container) return;
  const job = offlineTask;
  container.hidden = !job;
  if (!job) return;
  container.innerHTML =
    '<div class="line"><span class="grow clip">' +
    esc(job.title) +
    " · " +
    (job.index + 1) +
    " / " +
    job.length +
    " 话</span>" +
    '<button class="red" onclick="offlineTask?.controller.abort()">取消</button></div>' +
    '<div class="line small"><progress class="grow" max="' +
    Math.max(job.total, 1) +
    '" value="' +
    job.done +
    '"></progress>' +
    (job.total ? job.done + " / " + job.total + " 页" : "读取章节…") +
    "</div>";
}
function openDownloads() {
  return showOffline(null, []);
}
function openOfflineSheet() {
  return showOffline(current, chapters);
}
async function showOffline(book, list) {
  closeOfflineSheet();
  const el = document.createElement("div");
  const state = { el, book, list, previous: document.body.style.overflow };
  offlineSheet = state;
  el.className = "offline-layer";
  el.onclick = (e) => {
    if (e.target === el) closeOfflineSheet();
  };
  document.body.style.overflow = "hidden";
  document.body.append(el);
  el.innerHTML =
    '<section role="dialog" aria-modal="true" class="offline-sheet">' +
    '<header><h2 class="clip">' +
    (book ? "下载章节" : "离线下载") +
    "</h2>" +
    '<button class="circle" aria-label="关闭" onclick="closeOfflineSheet()">' +
    ic("close") +
    "</button></header>" +
    '<div id="offline-progress" hidden></div><div class="small" id="offline-summary">读取中…</div>' +
    '<div id="offline-items"></div><div class="line" id="offline-actions"></div></section>';
  try {
    await offlineStore.open();
    if (state === offlineSheet) drawOffline();
  } catch {
    if (state === offlineSheet)
      $("#offline-summary").textContent = "离线存储不可用，请检查可用空间";
  }
}
function drawOffline(message = "") {
  if (!offlineSheet) return;
  const { book, list } = offlineSheet;
  const entries = offlineStore.saved(book);
  offlineSheet.entries = entries;
  const size = entries.reduce((a, e) => a + e.size, 0);
  const items = $("#offline-items"),
    actions = $("#offline-actions");
  const progressText = entries.length + " 话 · " + formatStorage(size);
  offlineProgress();
  $("#offline-summary").textContent =
    message ||
    (book
      ? book.title + " · 已下载 " + progressText
      : "已保存 " + progressText);
  if (!book) {
    items.innerHTML =
      entries
        .map(
          (entry, i) =>
            '<div class="row"><button class="grow" onclick="readOffline(' +
            i +
            ')">' +
            '<b class="clip">' +
            esc(entry.book.title) +
            '</b><span class="small clip">' +
            esc(entry.chapter.name) +
            " · " +
            entry.count +
            " 页 · " +
            formatStorage(entry.size) +
            "</span></button>" +
            '<button class="red" onclick="removeOffline(' +
            i +
            ')">删除</button></div>',
        )
        .join("") ||
      '<div class="empty">' +
        ic("download") +
        '<br>还没有离线章节<br><span class="small">从在线作品详情页选择章节下载</span></div>';
    actions.innerHTML = entries.length
      ? '<button class="pill red" onclick="removeOffline(-1)">清空下载</button>'
      : "";
    return;
  }
  const available =
    !offlineOnly.has(book) &&
    sources.some((s) => s.id === book.sid && s.active);
  const focus =
    view === "reader"
      ? ci
      : Math.max(
          0,
          list.findIndex((c) => c.url === recent(book)?.chapterUrl),
        );
  items.innerHTML = list
    .map((chapter, i) => {
      const stored = offlineStore.records.has(offlineStore.key(book, chapter));
      return (
        '<label class="row"><span class="grow clip">' +
        esc(chapter.name) +
        "</span>" +
        (stored
          ? '<span class="small">已保存</span>'
          : '<input type="checkbox" value="' +
            i +
            '" ' +
            (available && !offlineTask
              ? i === focus
                ? "checked"
                : ""
              : "disabled") +
            ">") +
        "</label>"
      );
    })
    .join("");
  actions.innerHTML =
    '<button class="pill" onclick="openDownloads()">管理下载</button>' +
    (available &&
    !offlineTask &&
    list.some((c) => !offlineStore.records.has(offlineStore.key(book, c)))
      ? '<button class="primary grow" onclick="downloadSelection()">下载所选</button>'
      : "");
  if (!message && available && !offlineTask)
    $("#offline-summary").textContent += "。请仅下载有权保存的内容。";
}
async function downloadSelection() {
  if (!offlineSheet || offlineTask) return;
  const { book, list } = offlineSheet;
  const chosen = [
    ...document.querySelectorAll("#offline-items input:checked"),
  ].map((node) => Number(node.value));
  if (!chosen.length) {
    $("#offline-summary").textContent = "请先勾选章节";
    return;
  }
  const job = (offlineTask = {
    controller: new AbortController(),
    length: chosen.length,
    index: 0,
    total: 0,
    done: 0,
    title: book.title,
  });
  drawOffline();
  let message = "";
  try {
    for (const [index, order] of chosen.entries()) {
      if (job.controller.signal.aborted) break;
      Object.assign(job, { index, total: 0, done: 0, title: list[order].name });
      offlineProgress();
      await offlineStore.saveChapter(book, list[order], order, job);
    }
    message = "已保存 " + chosen.length + " 话";
  } catch (e) {
    message =
      e.name === "QuotaExceededError"
        ? "存储空间不足，请清理下载"
        : "下载失败 · " + e.message;
  } finally {
    if (job.controller.signal.aborted) message = "已取消，完整章节已保留";
    offlineTask = null;
    if (offlineSheet) drawOffline(message);
    else toast(message);
  }
}
async function removeOffline(i) {
  const state = offlineSheet;
  if (
    !state ||
    !confirm(
      i < 0
        ? "删除全部已下载章节？书架和历史将保留。"
        : "删除该章节的离线副本？",
    )
  )
    return;
  try {
    for (const entry of i < 0 ? state.entries : [state.entries[i]])
      await offlineStore.erase(entry.id);
    if (state === offlineSheet) drawOffline();
  } catch {
    if (state === offlineSheet) drawOffline("删除失败，请稍后重试");
  }
}
async function readOffline(i) {
  const row = offlineSheet.entries[i];
  const book = { ...row.book, cover: "" };
  offlineOnly.add(book);
  closeOfflineSheet();
  await detail(book);
  if (current !== book || view !== "detail") return;
  const index = chapters.findIndex((c) => c.url === row.chapter.url);
  const r = recent(book);
  if (index >= 0) read(index, r?.chapterUrl === row.chapter.url ? r.pos : 0);
}
