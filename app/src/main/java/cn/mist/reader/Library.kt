@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package cn.mist.reader

import android.content.*
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.AtomicFile
import android.widget.Toast
import androidx.compose.runtime.*
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.*
import java.util.UUID
import java.util.zip.ZipInputStream
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

val stories =
    listOf("火星上的树", "鲸落云端", "晴天来信")
        .mapIndexed { i, title ->
            Book(
                "s$i",
                title,
                listOf("科幻", "奇幻", "治愈")[i],
                "p${i}0.jpg",
                (0..3).map { "p$i$it.jpg" },
                intro = listOf("荒星上最后一格电，能换来怎样的春天？", "白猫跃出屋檐，搭上了开往夜色的鲸。", "一封没有寄件人的信，送到了雨季的尽头。")[i],
            )
        }
        .let { listOf(it[1], it[2], it[0]) }
val gson = Gson()

inline fun <reified T> decode(text: String): List<T> =
    runCatching { gson.fromJson<List<T>>(text, object : TypeToken<List<T>>() {}.type).orEmpty() }
        .getOrDefault(emptyList())

fun refPair(path: String): Pair<String, String> {
    val u = Uri.parse(path)
    return u.getQueryParameter("url").orEmpty() to u.getQueryParameter("ref").orEmpty()
}

fun natural(s: String) = Regex("[0-9]+").replace(s.lowercase()) { it.value.padStart(15, '0') }

enum class Screen {
    Home,
    Shelf,
    History,
    Settings,
    Search,
    Sources,
    Downloads,
    Detail,
    Reader,
}

class Library(val host: Main, val scope: CoroutineScope) {
    val prefs = host.getSharedPreferences("display", Context.MODE_PRIVATE)
    val files = host.filesDir
    val providerFile = AtomicFile(File(files, "providers.json"))
    val writes = Dispatchers.IO.limitedParallelism(1)
    var screen by mutableStateOf(Screen.Home)
    var previous by mutableStateOf(Screen.Home)
    var dark by mutableStateOf(prefs.getBoolean("dark", false))
    var reduce by mutableStateOf(prefs.getBoolean("reduce", false))
    var lens by mutableStateOf(prefs.getBoolean("lens", true))
    var immersive by mutableStateOf(prefs.getBoolean("immersive", true))
    var awake by mutableStateOf(prefs.getBoolean("awake", false))
    var touch by mutableStateOf(prefs.getBoolean("touch", false))
    var volume by mutableStateOf(prefs.getBoolean("volume", false))
    var showPage by mutableStateOf(prefs.getBoolean("showPage", true))
    var mode by mutableIntStateOf(prefs.getInt("mode", 0))
    var light by mutableIntStateOf(prefs.getInt("light", 0))
    var manual by mutableFloatStateOf(prefs.getFloat("manual", 0.65f))
    var gap by mutableStateOf(prefs.getBoolean("gap", false))
    var flip by mutableStateOf(prefs.getBoolean("flip", false))
    var shelf by mutableStateOf(decode<Book>(prefs.getString("shelf", "[]")!!))
    var history by mutableStateOf(decode<Spot>(prefs.getString("recent", "[]")!!))
    var marks by mutableStateOf(decode<Spot>(prefs.getString("marks", "[]")!!))
    var saved by mutableStateOf(decode<Saved>(prefs.getString("saved", "[]")!!))
    var providers by mutableStateOf<List<Provider>>(emptyList())
    var ready by mutableStateOf(false)
    var query by mutableStateOf("")
    var activeQuery = ""
    var results by mutableStateOf<List<Book>>(emptyList())
    var reports by mutableStateOf<List<String>>(emptyList())
    var pending by mutableIntStateOf(0)
    var searchPage = 0
    var searchJob: Job? = null
    var current by mutableStateOf(stories.first())
    var chapters by mutableStateOf<List<Chapter>>(emptyList())
    var part by mutableIntStateOf(0)
    var pages by mutableStateOf<List<String>>(emptyList())
    var pos by mutableIntStateOf(0)
    var requestId by mutableIntStateOf(0)
    var busy by mutableStateOf(false)
    var error by mutableStateOf("")
    var loading: Job? = null
    var transfer: Job? = null
    var progress by mutableStateOf("")
    var importing by mutableStateOf(false)
    var offlineOnly = false
    var lastBack = 0L
    var sheet by mutableStateOf("")
    var sourceText by mutableStateOf("")
    var shelfFilter by mutableIntStateOf(0)
    var shelfTerm by mutableStateOf("")
    var shelfOrder by mutableIntStateOf(0)
    var autoScroll by mutableIntStateOf(0)

    init {
        scope.launch {
            providers =
                withContext(writes) {
                    runCatching { decode<Provider>(String(providerFile.readFully())) }
                        .getOrDefault(emptyList())
                }
            migrate()
            ready = true
        }
    }

    fun toggle(key: String, on: Boolean) {
        prefs.edit().putBoolean(key, on).apply()
    }

    fun notify(text: String) {
        Toast.makeText(host, text, Toast.LENGTH_SHORT).show()
    }

    fun persistSources(a: List<Provider>) {
        providers = a
        searchJob?.cancel()
        pending = 0
        results = emptyList()
        reports = emptyList()
        searchPage = 0
        scope.launch {
            runCatching {
                    withContext(writes) {
                        val out = providerFile.startWrite()
                        try {
                            out.writer().apply {
                                write(gson.toJson(a))
                                flush()
                            }
                            providerFile.finishWrite(out)
                        } catch (e: Exception) {
                            providerFile.failWrite(out)
                            throw e
                        }
                    }
                }
                .onFailure { notify("图源保存失败，请检查剩余空间") }
        }
    }

    fun keep(key: String, list: List<*>) {
        scope.launch(writes) { prefs.edit().putString(key, gson.toJson(list)).apply() }
    }

    fun saveHistory() {
        if (pages.isEmpty() || part !in chapters.indices) return
        val spot = Spot(current, chapters[part], pos, pages.size)
        history = (listOf(spot) + history.filterNot { it.book.id == current.id }).take(100)
        keep("recent", history)
    }

    fun favorite() {
        val b = current
        if (shelf.any { it.id == b.id }) {
            shelf = shelf.filterNot { it.id == b.id }
            if (b.local) {
                if (b.id.matches(Regex("[0-9]+")))
                    scope.launch(Dispatchers.IO) { File(files, b.id).deleteRecursively() }
                history = history.filterNot { it.book.id == b.id }
                keep("recent", history)
                marks = marks.filterNot { it.book.id == b.id }
                keep("marks", marks)
                results = results.filterNot { it.id == b.id }
                back()
            }
            notify("已移出书架")
        } else {
            shelf = listOf(b) + shelf
            notify("已加入书架")
        }
        keep("shelf", shelf)
    }

    fun mark() {
        val spot = Spot(current, chapters[part], pos, pages.size)
        val rest =
            marks.filterNot {
                it.book.id == current.id && it.chapter.url == spot.chapter.url && it.page == pos
            }
        marks = if (rest.size == marks.size) listOf(spot) + marks else rest
        keep("marks", marks)
    }

    fun go(dest: Screen) {
        if (screen == Screen.Search && dest != Screen.Detail) {
            searchJob?.cancel()
            pending = 0
        }
        sheet = ""
        screen = dest
        lastBack = 0
        autoScroll = 0
    }

    fun back() {
        if (sheet.isNotEmpty()) {
            sheet = ""
            return
        }
        loading?.cancel()
        busy = false
        error = ""
        when (screen) {
            Screen.Reader -> go(Screen.Detail)
            Screen.Detail -> go(previous)
            Screen.Home -> {
                val now = android.os.SystemClock.elapsedRealtime()
                if (lastBack != 0L && now - lastBack < 2000) {
                    lastBack = 0
                    host.moveTaskToBack(true)
                } else {
                    lastBack = now
                    notify("再按一次返回桌面")
                }
            }
            else -> go(Screen.Home)
        }
    }

    fun source(b: Book) =
        providers.firstOrNull { it.id == b.sid && it.active } ?: error("请先导入并启用对应图源")

    fun open(b: Book, resume: Boolean = false, offline: Boolean = false, target: Spot? = null) {
        if (screen != Screen.Detail && screen != Screen.Reader) previous = screen
        current = b
        chapters = emptyList()
        error = ""
        go(Screen.Detail)
        offlineOnly = offline
        loading?.cancel()
        busy = true
        loading =
            scope.launch {
                val local =
                    saved.filter { it.book.id == b.id }.sortedBy { it.order }.map { it.chapter }
                try {
                    when {
                        b.pages != null -> chapters = listOf(Chapter("全一话"))
                        offline -> chapters = local
                        else -> {
                            val provider = source(b)
                            val data = withContext(Dispatchers.IO) { Network.catalog(provider, b) }
                            current = data.first
                            chapters = data.second
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (local.isEmpty()) error = e.message ?: "无法读取目录"
                    else {
                        chapters = local
                        notify("当前仅显示离线章节")
                    }
                }
                busy = false
                if (chapters.isNotEmpty() && (resume || target != null)) resumeFrom(target)
            }
    }

    fun resumeFrom(target: Spot? = null) {
        val r = target ?: history.find { it.book.id == current.id }
        val i = chapters.indexOfFirst { it.url == r?.chapter?.url }
        if (target != null && i < 0) {
            notify("目录中没有该章节")
            return
        }
        read(maxOf(i, 0), if (i < 0) 0 else r?.page ?: 0)
    }

    fun read(i: Int, p: Int = 0) {
        if (i !in chapters.indices) {
            notify("已到章节边界")
            return
        }
        loading?.cancel()
        go(Screen.Reader)
        busy = true
        part = i
        pages = emptyList()
        error = ""
        val b = current
        val c = chapters[i]
        loading =
            scope.launch {
                try {
                    val download = saved.find { it.book.id == b.id && it.chapter.url == c.url }
                    val items =
                        b.pages
                            ?: if (download != null)
                                List(download.count) { "/local/" + download.folder + "/" + it }
                            else {
                                require(!offlineOnly) { "离线文件已删除" }
                                val provider = source(b)
                                withContext(Dispatchers.IO) { Network.pages(provider, b, c) }
                            }
                    require(items.isNotEmpty()) { "没有画页" }
                    pos = p.coerceIn(items.indices)
                    pages = items
                    requestId++
                    saveHistory()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    error = e.message ?: "无法加载画页"
                }
                busy = false
            }
    }

    fun search(more: Boolean = false) {
        val word = query.trim()
        if (word.isEmpty()) {
            notify("请输入漫画名")
            return
        }
        searchJob?.cancel()
        val append = more && activeQuery == word
        activeQuery = word
        val page = if (append) searchPage + 1 else 1
        if (!append)
            results =
                (shelf + stories).distinctBy { it.id }.filter { it.title.contains(word, true) }
        reports = emptyList()
        val selected = providers.filter { it.active }
        pending = selected.size
        searchPage = page
        val seen = results.map { it.id }.toMutableSet()
        searchJob =
            scope.launch {
                val slots = Semaphore(8)
                for (s in selected) launch {
                    slots.withPermit {
                        val start = System.currentTimeMillis()
                        val result =
                            try {
                                val found =
                                    withContext(Dispatchers.IO) { Network.search(s, word, page) }
                                results = results + found.filter { seen.add(it.id) }
                                "${found.size} 部"
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                "请求失败"
                            }
                        reports =
                            reports + "${s.name} · $result · ${System.currentTimeMillis()-start} ms"
                        pending--
                    }
                }
            }
    }

    fun importSource(uri: Uri? = null) {
        if (importing || !ready) return
        val address = sourceText.trim()
        importing = true
        scope.launch {
            try {
                val data =
                    withContext(Dispatchers.IO) {
                        val bytes =
                            if (uri != null)
                                host.contentResolver.openInputStream(uri)!!.use {
                                    readLimit(it, 16000000)
                                }
                            else Network.bytes(address)
                        parseSources(unpack(bytes))
                    }
                persistSources(merge(providers, data))
                sourceText = ""
                notify("读取 ${data.size} 条图源，请按需启用")
            } catch (e: Exception) {
                notify("导入失败，请检查文件或链接")
            } finally {
                importing = false
            }
        }
    }

    fun addLocal(uris: List<Uri>, archive: Boolean) {
        if (uris.isEmpty() || importing) return
        importing = true
        scope.launch {
            val id = System.currentTimeMillis().toString()
            val dir = File(files, id)
            try {
                val book =
                    withContext(Dispatchers.IO) {
                        require(dir.mkdir())
                        val names = mutableListOf<Pair<String, Int>>()
                        var size = 0L
                        val cr = host.contentResolver
                        fun name(uri: Uri) =
                            cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                                ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "本地漫画"
                        fun write(n: String, input: InputStream, keep: Boolean) {
                            require(names.size < 3000) { "请按卷拆分漫画" }
                            val index = names.size
                            val out = if (keep) File(dir, "$index").outputStream() else null
                            var pageSize = 0
                            val buf = ByteArray(32768)
                            out.use {
                                while (true) {
                                    val count = input.read(buf)
                                    if (count < 0) break
                                    size += count
                                    pageSize += count
                                    require(size < 1100000000L && pageSize <= 32000000) {
                                        "请拆分文件或压缩图片"
                                    }
                                    it?.write(buf, 0, count)
                                }
                            }
                            if (keep) names.add(natural(n) to index)
                        }
                        if (archive) {
                            ZipInputStream(
                                    cr.openInputStream(uris.first())!!.buffered(),
                                    charset("GB18030"),
                                )
                                .use { zip ->
                                    while (true) {
                                        val entry = zip.nextEntry ?: break
                                        if (!entry.isDirectory)
                                            write(
                                                entry.name,
                                                zip,
                                                !entry.name.startsWith("__MACOSX") &&
                                                    entry.name
                                                        .substringAfterLast('.')
                                                        .lowercase() in
                                                        listOf(
                                                            "png",
                                                            "jpg",
                                                            "jpeg",
                                                            "webp",
                                                            "avif",
                                                            "gif",
                                                        ),
                                            )
                                    }
                                }
                        } else
                            for (uri in uris) cr.openInputStream(uri)!!.use {
                                write(name(uri), it, true)
                            }
                        require(names.isNotEmpty()) { "没有找到图片" }
                        val pages = names.sortedBy { it.first }.map { "/local/$id/" + it.second }
                        Book(
                            id,
                            if (archive) name(uris.first()).substringBeforeLast('.')
                            else "相册 · ${pages.size} 页",
                            "本地",
                            pages.first(),
                            pages,
                            local = true,
                        )
                    }
                shelf = listOf(book) + shelf
                keep("shelf", shelf)
                shelfFilter = 0
                shelfTerm = ""
                go(Screen.Shelf)
                open(book)
            } catch (e: Exception) {
                dir.deleteRecursively()
                notify(e.message ?: "导入失败")
            } finally {
                importing = false
            }
        }
    }

    fun download(indices: List<Int>) {
        if (transfer?.isActive == true || indices.isEmpty()) return
        val b = current
        val list = chapters
        transfer =
            scope.launch {
                try {
                    for (i in indices) {
                        val c = list[i]
                        if (saved.any { it.book.id == b.id && it.chapter.url == c.url }) continue
                        val provider = source(b)
                        progress = "正在读取 · ${c.name}"
                        val urls = withContext(Dispatchers.IO) { Network.pages(provider, b, c) }
                        val dir = File(files, UUID.randomUUID().toString())
                        var complete = false
                        try {
                            require(dir.mkdir())
                            var size = 0L
                            for ((j, path) in urls.withIndex()) {
                                source(b)
                                progress = "${c.name} · ${j+1} / ${urls.size}"
                                size +=
                                    withContext(Dispatchers.IO) {
                                        val (url, ref) = refPair(path)
                                        val data = Network.bytes(url, ref, 32000000)
                                        val bounds =
                                            BitmapFactory.Options().apply {
                                                inJustDecodeBounds = true
                                            }
                                        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
                                        require(bounds.outWidth > 0) { "图片无效" }
                                        File(dir, "$j").writeBytes(data)
                                        data.size
                                    }
                            }
                            saved = listOf(Saved(b, c, dir.name, urls.size, size, i)) + saved
                            keep("saved", saved)
                            complete = true
                        } finally {
                            if (!complete) dir.deleteRecursively()
                        }
                    }
                    notify("离线下载完成")
                } catch (e: CancellationException) {
                    notify("已取消，完整章节已保留")
                } catch (e: Exception) {
                    notify(e.message ?: "下载失败")
                } finally {
                    progress = ""
                }
            }
    }

    fun erase(items: List<Saved>) {
        saved = saved - items.toSet()
        keep("saved", saved)
        scope.launch(Dispatchers.IO) {
            items.forEach {
                if (it.folder.matches(Regex("[a-f0-9-]{36}")))
                    File(files, it.folder).deleteRecursively()
            }
        }
    }
}
