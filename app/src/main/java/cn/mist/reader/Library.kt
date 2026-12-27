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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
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
    Discover,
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
    private val sourceLock = Mutex()
    private val recommendationPrefs = host.getSharedPreferences("recommendation_cache", Context.MODE_PRIVATE)
    private val discovery = DiscoveryController(scope, fetch = { task ->
        // Only actual enabled sources; search-only fallback is explicitly labelled in the UI.
        network {
            if(task.rule!=null) Network.discover(task.provider,task.rule)
            else Network.search(task.provider,"漫画",1).take(HOME_BOOK_LIMIT)
        }
    }, readCache={ recommendationPrefs.getString("good_rows","[]") ?: "[]" },
        writeCache={ value -> recommendationPrefs.edit().putString("good_rows",value).apply() },
        healthPriority={ id -> when(sourceInfo[id]?.status) {
            "正常" -> 10
            "失败" -> -10
            "待检查" -> -2
            else -> 0
        } })
    val discoverySections:List<DiscoverySection> get()=discovery.sections
    val discoveryLoading:Boolean get()=discovery.loading
    val discoveryCapableSources:Int get()=discovery.capableSources
    val discoveryStatus:String get()=discovery.status
    val discoveryHasMore:Boolean get()=discovery.hasMore
    fun refreshDiscovery()=discovery.refresh()
    fun loadMoreDiscovery()=discovery.loadMore()
    private fun onDiscoverySourcesChanged() {
        if(ready) {
            discovery.setHomeVisible(screen==Screen.Home)
            discovery.sourcesChanged(providers.filter { it.active &&
                sourceReasons.containsKey(it.id) && sourceReasons[it.id]==null })
        }
    }
    private val chapterFingerprints=LinkedHashMap<String,Pair<Map<String,String>,String>>()
    private var sourceTestJob: Job? = null
    private var sourceTestGeneration = 0
    private var sourceTestPendingIds = mutableSetOf<String>()
    private var sourceRulesById = emptyMap<String, Map<String,String>>()
    private var sourceWriteJob: Job? = null
    private var sourceRevision = 0L
    private var durableProviders = emptyList<Provider>()
    private var durableSourceReasons = emptyMap<String, String?>()
    var sourceReasons by mutableStateOf<Map<String, String?>>(emptyMap())
        private set
    val failedSourceIds: Set<String>
        get() = sourceInfo.filterValues { it.status == "失败" }.keys
            .intersect(providers.map { it.id }.toSet())
    var sourceTestDone by mutableIntStateOf(0)
        private set
    var sourceTestTotal by mutableIntStateOf(0)
        private set
    private var updateJob: Job? = null
    private var backupJob: Job? = null
    private var historySaveJob: Job? = null
    private val settingsListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key != null && (key.startsWith("appearance_") || key.startsWith("reader.") ||
                key in setOf("incognito","wifiOnly","updateFrequency","manual","light","mode"))) scheduleBackup()
    }
    private var searchGeneration = 0
    private val exhaustedSources = mutableSetOf<String>()
    private var sourceReadBlocked=false
    private var downloadRevision=0L
    private var downloadCommittedRevision=0L
    private var downloadSaveJob:Job?=null
    var searchConcurrency by mutableIntStateOf(prefs.getInt("searchConcurrency",8).coerceIn(2,8))
        private set
    var sourcesSaving by mutableStateOf(false)
        private set
    var previewSources by mutableStateOf<List<Provider>>(emptyList())
        private set
    var importSummary by mutableStateOf("")
        private set
    var sourceInfo by mutableStateOf<Map<String, SourceHealth>>(emptyMap())
        private set
    var testingSources by mutableStateOf(false)
        private set
    var categories by mutableStateOf(decode<String>(prefs.getString("categories", "[]")!!))
        private set
    var bookMeta by mutableStateOf(decodeValue<Map<String, BookMeta>>(prefs.getString("bookMeta", "{}"), emptyMap()))
        private set
    var alternatives by mutableStateOf<List<Book>>(emptyList())
        private set
    var findingAlternatives by mutableStateOf(false)
        private set
    private var alternativeJob:Job?=null
    private var alternativeGeneration=0
    var updating by mutableStateOf(false)
        private set
    var newUpdates by mutableStateOf<List<Book>>(emptyList())
        private set
    var updateFrequency by mutableIntStateOf(prefs.getInt("updateFrequency", 0))
        private set
    var incognito by mutableStateOf(prefs.getBoolean("incognito", false))
        private set
    var autoBackup by mutableStateOf(prefs.getBoolean("autoBackup", false))
        private set
    var wifiOnly by mutableStateOf(prefs.getBoolean("wifiOnly", false))
        private set
    var cacheLimitMb by mutableIntStateOf(prefs.getInt("cacheLimitMb",256).coerceIn(64,2048))
        private set
    var queue by mutableStateOf(
        decode<DownloadTask>(prefs.getString("downloadQueue", "[]")!!).map {
            if (it.status == "下载中" || it.status == "等待") it.copy(status = "已暂停") else it
        }
    )
        private set
    var scrollOffset by mutableIntStateOf(0)

    var screen by mutableStateOf(Screen.Home)
    var previous by mutableStateOf(Screen.Home)
    private var backStack by mutableStateOf<List<Screen>>(emptyList())
    var navigationIsBack by mutableStateOf(false)
        private set
    val backPreview: Screen
        get() = backStack.lastOrNull() ?: Screen.Home
    var dark by mutableStateOf(prefs.getBoolean("dark", false))
    var reduce by mutableStateOf(prefs.getBoolean("reduce", false))
    var lens by mutableStateOf(prefs.getBoolean("lens", true))
    var immersive by mutableStateOf(prefs.getBoolean("immersive", true))
    var awake by mutableStateOf(prefs.getBoolean("awake", false))
    var touch by mutableStateOf(prefs.getBoolean("touch", false))
    var volume by mutableStateOf(prefs.getBoolean("volume", false))
    var showPage by mutableStateOf(prefs.getBoolean("showPage", true))
    var mode by mutableIntStateOf(prefs.getInt("mode", 0))
    var light by mutableIntStateOf(if (prefs.getInt("light", 1) == 2) 2 else 1)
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
    var readerRefreshRequestId by mutableIntStateOf(-1)
        private set
    var busy by mutableStateOf(false)
    var error by mutableStateOf("")
    var loading: Job? = null
    private var loadingGeneration=0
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
        prefs.registerOnSharedPreferenceChangeListener(settingsListener)
        scope.coroutineContext[Job]?.invokeOnCompletion {
            prefs.unregisterOnSharedPreferenceChangeListener(settingsListener)
        }
        scope.launch {
            val loaded=withContext(writes) {
                var warning=""
                val items=try {
                    val raw=providerFile.openRead().use { readLimit(it,48_000_000) }
                    try {
                        validatedProviderRecords(com.google.gson.JsonParser.parseString(String(raw,Charsets.UTF_8)).asJsonArray)
                    } catch(e:Exception) {
                        // Preserve malformed original bytes before accepting a new import.
                        val copy=File(files,"providers-recovery-${System.currentTimeMillis()}.json")
                        copy.writeBytes(raw)
                        warning="旧图源文件无法解析，已保留原文件副本，可重新导入"
                        emptyList()
                    }
                } catch(e:java.io.FileNotFoundException) {
                    if(providerFile.baseFile.exists() || File(providerFile.baseFile.path+".bak").exists()) {
                        sourceReadBlocked=true; warning="图源文件无法读取，请检查存储空间"
                    }
                    emptyList()
                } catch(e:Exception) {
                    sourceReadBlocked=true; warning="图源文件无法读取，已保留原文件"
                    emptyList()
                }
                Triple(items, warning, items.associate { it.id to it.unsupportedReason })
            }
            providers=loaded.first
            durableProviders=providers
            sourceRulesById=providers.associate { it.id to it.rules }
            sourceReasons=loaded.third
            durableSourceReasons=sourceReasons
            if(loaded.second.isNotBlank()) notify(loaded.second)
            try { migrate() }
            catch(e:CancellationException) { throw e }
            catch(e:Exception) { notify("旧版迁移暂不可用，已保留原始记录") }
            queue = queue.filterNot { task -> saved.any { it.book.id == task.book.id && chapterKey(it.chapter) == chapterKey(task.chapter) } }
            saveQueue()
            val seenUpdates = decode<String>(prefs.getString("newUpdates", "[]")!!).toSet()
            newUpdates = shelf.filter { it.id in seenUpdates }
            ready = true
            onDiscoverySourcesChanged()
            if (autoBackup) scheduleBackup()
            if (updateFrequency > 0 && wifiConnected(host)) maybeUpdateShelf()
            while (isActive) {
                delay(15 * 60 * 1000L)
                if (updateFrequency > 0 && wifiConnected(host)) maybeUpdateShelf()
            }
        }
    }

    fun toggle(key: String, on: Boolean) {
        prefs.edit().putBoolean(key, on).apply()
        if(key!="native3") scheduleBackup()
    }

    fun notify(text: String) {
        Toast.makeText(host, text, Toast.LENGTH_SHORT).show()
    }

    private fun resetSourceSearch() {
        searchJob?.cancel()
        searchGeneration++
        pending = 0
        results = emptyList()
        reports = emptyList()
        searchPage = 0
        exhaustedSources.clear()
    }

    private fun installSourceState(next: List<Provider>, reasons: Map<String, String?>) {
        val oldRules = providers.associate { it.id to it.rules }
        val nextRules = next.associate { it.id to it.rules }
        sourceInfo = sourceInfo.filterKeys { id -> oldRules[id] != null && oldRules[id] == nextRules[id] }
        sourceRulesById=nextRules
        if (testingSources && sourceTestPendingIds.none { it in nextRules }) cancelSourceTests()
        val changed = providers != next
        providers = next
        sourceReasons = reasons
        if (changed) resetSourceSearch()
        onDiscoverySourcesChanged()
        synchronized(chapterFingerprints) {
            chapterFingerprints.entries.removeAll { (id,entry)->nextRules[id]!=entry.first }
        }
    }

    // Validate only changed rule records, not every enable/disable tap.
    private fun validateSources(next: List<Provider>, baseline: List<Provider>,
                                known: Map<String, String?>): Pair<List<Provider>, Map<String, String?>> {
        val old = baseline.associateBy { it.id }
        val list = next.distinctBy { it.id }
        val reasons = list.associate { p ->
            p.id to if (old[p.id]?.rules == p.rules && known.containsKey(p.id)) known[p.id] else p.unsupportedReason
        }
        return list.map { p -> if (p.active && reasons[p.id] != null) p.copy(active = false) else p } to reasons
    }

    /** Imports/migrations await pending switch edits and are acknowledged only after durable commit. */
    suspend fun commitSources(transform: (List<Provider>) -> List<Provider>): List<Provider> {
        sourceWriteJob?.join()
        return sourceLock.withLock {
            sourcesSaving = true
            try {
                check(!sourceReadBlocked) { "原图源文件无法读取，为防止丢失暂时禁止写入" }
                val old = durableProviders
                val known = durableSourceReasons
                val result = withContext(writes + NonCancellable) {
                    val checked = validateSources(transform(old), old, known)
                    writeAtomic(providerFile, checked.first)
                    checked
                }
                durableProviders = result.first
                durableSourceReasons = result.second
                installSourceState(result.first, result.second)
                scheduleBackup()
                result.first
            } finally { sourcesSaving = false }
        }
    }

    /** Optimistic UI; one coalescing writer persists the newest revision and rolls back on error. */
    fun persistSources(a: List<Provider>) {
        if (importing || !ready) {
            notify("正在导入，请稍候")
            return
        }
        if (sourceReadBlocked) {
            notify("图源原文件无法读取，暂不能修改")
            return
        }
        val old = providers.associateBy { it.id }
        val next = a.distinctBy { it.id }
        val unchanged = next.filter { it.rules == old[it.id]?.rules }.map { it.id }.toSet()
        val cached = sourceReasons.filterKeys { it in unchanged }
        val optimistic = next.map { if (it.active && cached[it.id] != null) it.copy(active = false) else it }
        if (optimistic == providers) return
        sourceRevision++
        installSourceState(optimistic, cached)
        sourcesSaving = true
        if (sourceWriteJob?.isActive == true) return
        sourceWriteJob = scope.launch {
            try {
                sourceLock.withLock {
                    while (true) {
                        val revision = sourceRevision
                        val desired = providers
                        val baseline = durableProviders
                        val known = durableSourceReasons
                        val checked = withContext(writes + NonCancellable) {
                            val validated = validateSources(desired, baseline, known)
                            writeAtomic(providerFile, validated.first)
                            validated
                        }
                        durableProviders = checked.first
                        durableSourceReasons = checked.second
                        if (sourceRevision == revision) {
                            installSourceState(checked.first, checked.second)
                            scheduleBackup()
                            break
                        }
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                installSourceState(durableProviders, durableSourceReasons)
                notify("图源保存失败，已恢复最后成功保存的状态：${e.message ?: "请检查存储空间"}")
            } finally { sourcesSaving = false }
        }
    }

    fun setSourceEnabled(ids: Set<String>, enabled: Boolean) {
        persistSources(providers.map { p ->
            if (p.id in ids && (!enabled || sourceReasons.containsKey(p.id) && sourceReasons[p.id] == null))
                p.copy(active = enabled) else p
        })
    }

    fun deleteSources(ids: Set<String>) {
        if (ids.isNotEmpty()) persistSources(providers.filterNot { it.id in ids })
    }

    fun keep(key: String, list: List<*>) {
        // One-off writes must finish even if the reader Activity is destroyed immediately.
        scope.launch(writes+NonCancellable) {
            prefs.edit().putString(key, gson.toJson(list)).commit()
        }
        scheduleBackup()
    }

    private fun saveMeta() {
        val snapshot = bookMeta
        val cats = categories
        scope.launch(writes+NonCancellable) {
            prefs.edit().putString("bookMeta", gson.toJson(snapshot))
                .putString("categories", gson.toJson(cats)).commit()
        }
        scheduleBackup()
    }

    fun addCategory(name: String) {
        val n = name.trim().take(60)
        if (n.isBlank() || n in categories || categories.size >= 100) return
        categories = categories + n
        saveMeta()
    }

    fun deleteCategory(name: String) {
        categories = categories.filterNot { it == name }
        bookMeta = bookMeta.mapValues { (_, m) -> m.copy(categories = m.categories - name) }
        saveMeta()
    }

    fun setCategories(books: List<Book>, names: List<String>) {
        val allowed = names.filter { it in categories }.distinct()
        val copy = bookMeta.toMutableMap()
        books.forEach { b -> copy[b.id] = (copy[b.id] ?: BookMeta()).copy(categories = allowed) }
        bookMeta = copy
        saveMeta()
    }

    fun setStatus(books: List<Book>, status: String) {
        require(status in listOf("待看", "在看", "已完结"))
        val copy = bookMeta.toMutableMap()
        books.forEach { b -> copy[b.id] = (copy[b.id] ?: BookMeta()).copy(status = status) }
        bookMeta = copy
        saveMeta()
    }

    fun markChapters(book: Book, chapters: List<Chapter>, read: Boolean) {
        if (incognito) return
        val old = bookMeta[book.id] ?: BookMeta()
        val keys = chapters.map(::chapterKey).filter { it.isNotBlank() }.toSet()
        val set = if (read) old.read + keys else old.read - keys
        val known = if (old.known.isEmpty()) keys else old.known
        bookMeta = bookMeta + (book.id to old.copy(
            status = if (read && old.status == "待看") "在看" else old.status,
            read = set, known = known, chapterCount = known.size, unread = (known - set).size
        ))
        if ((known - set).isEmpty() && newUpdates.any { it.id == book.id }) {
            newUpdates = newUpdates.filterNot { it.id == book.id }
            prefs.edit().putString("newUpdates", gson.toJson(newUpdates.map { it.id })).apply()
        }
        saveMeta()
    }

    private fun noteCatalog(book: Book, chapters: List<Chapter>) {
        if (incognito) return
        val keys = chapters.map(::chapterKey).filter { it.isNotBlank() }.toSet()
        val old = bookMeta[book.id] ?: BookMeta()
        bookMeta = bookMeta + (book.id to old.copy(
            known = keys, chapterCount = keys.size, unread = (keys - old.read).size
        ))
        saveMeta()
    }

    fun changeUpdateFrequency(hours: Int) {
        updateFrequency = hours.coerceIn(0, 168)
        prefs.edit().putInt("updateFrequency", updateFrequency).apply()
    }

    private fun maybeUpdateShelf() {
        if (updateFrequency <= 0 || !wifiConnected(host)) return
        val now = System.currentTimeMillis()
        if (now - prefs.getLong("lastShelfUpdate", 0) >= updateFrequency * 3_600_000L)
            updateShelf()
    }

    fun updateShelf() {
        if (updating || incognito || shelf.isEmpty()) return
        updating = true
        val snapshot = shelf.filter { it.sid.isNotBlank() && it.pages == null &&
            bookMeta[it.id]?.status != "已完结" }
        updateJob = scope.launch {
            val updates = mutableListOf<Book>()
            var successes = 0
            try {
                for (b in snapshot) {
                    ensureActive()
                    val provider = providers.find { it.id == b.sid && it.active } ?: continue
                    try {
                        val data = network { Network.catalog(provider, b) }
                        val keys = data.second.map(::chapterKey).toSet()
                        val old = bookMeta[b.id]
                        if (old != null && old.known.isNotEmpty() && (keys - old.known).isNotEmpty()) updates += b
                        noteCatalog(data.first, data.second)
                        successes++
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { /* inaccessible sources are not marked read */ }
                }
                val unreadUpdates = (newUpdates + updates).distinctBy { it.id }.filter { b ->
                    shelf.any { it.id == b.id } && (bookMeta[b.id]?.unread ?: 0) > 0
                }
                newUpdates = unreadUpdates
                val editor = prefs.edit().putString("newUpdates",gson.toJson(unreadUpdates.map { it.id }))
                if (successes > 0 && successes == snapshot.size) editor.putLong("lastShelfUpdate", System.currentTimeMillis())
                editor.apply()
                notify("检查完成：${successes}/${snapshot.size} 部，${updates.size} 部有更新")
            } finally { updating = false }
        }
    }

    /** Query only sources the user already enabled, only after explicit "换源". */
    fun findAlternatives(book:Book=current) {
        alternativeJob?.cancel()
        val gen=++alternativeGeneration
        alternatives=emptyList()
        findingAlternatives=true
        val selected=providers.filter { it.active && it.id != book.sid }
        alternativeJob=scope.launch {
            val found=mutableListOf<Book>()
            val sem=Semaphore(4)
            try {
                coroutineScope {
                    for(provider in selected) launch {
                        sem.withPermit {
                            try {
                                val result=network { Network.search(provider,book.title,1) }
                                ensureActive()
                                if(gen==alternativeGeneration) {
                                    found+=result.filter { normalizeBookTitle(it.title)==normalizeBookTitle(book.title) }
                                    alternatives=found.distinctBy { it.id }
                                }
                            } catch(e:CancellationException) { throw e }
                            catch(_:Exception) { }
                        }
                    }
                }
                if(gen==alternativeGeneration && alternatives.isEmpty()) notify("没有匹配的其他图源")
            } finally { if(gen==alternativeGeneration) findingAlternatives=false }
        }
    }

    fun cancelAlternatives() {
        alternativeGeneration++
        alternativeJob?.cancel()
        findingAlternatives=false
        alternatives=emptyList()
    }

    fun migrateTo(target:Book) {
        val original=current
        if(original.id==target.id || busy || target.sid.isBlank()) return
        busy=true
        val oldChapters=chapters
        val initialScreen=screen
        val originalPart=part
        val originalPage=pos
        val originalOffset=scrollOffset
        val originalChapter=oldChapters.getOrNull(originalPart)
        val generation=++loadingGeneration
        loading?.cancel()
        loading=scope.launch {
            try {
                val provider=source(target)
                val (book,newChapters)=network { Network.catalog(provider,target) }
                ensureActive()
                if(generation!=loadingGeneration || current.id!=original.id || screen!=initialScreen) return@launch
                fun match(c:Chapter):Chapter? {
                    val key=normalizeBookTitle(c.name)
                    return newChapters.singleOrNull { normalizeBookTitle(it.name)==key }
                }
                // Reader migrations must have a unique chapter match and successfully load the
                // replacement pages before changing the visible book. A failed target leaves
                // the original chapter and its pictures untouched.
                val mappedReaderChapter=if(initialScreen==Screen.Reader) {
                    requireNotNull(originalChapter?.let(::match)) { "目标图源没有唯一匹配的当前章节，已保留原阅读页" }
                } else null
                val mappedReaderPages=if(mappedReaderChapter!=null) {
                    val local=saved.find{it.book.id==book.id && chapterKey(it.chapter)==chapterKey(mappedReaderChapter)}
                    val items=if(local!=null) List(local.count){"/local/"+local.folder+"/"+it}
                        else network { Network.pages(provider,book,mappedReaderChapter) }
                    require(items.isNotEmpty()) {"目标图源没有画页，已保留原阅读页"}
                    items
                } else null
                ensureActive()
                if(generation!=loadingGeneration || current.id!=original.id || screen!=initialScreen ||
                    (initialScreen==Screen.Reader && part!=originalPart))return@launch
                val oldProgress=history.find { it.book.id==original.id }
                val progress=oldProgress?.let { spot -> match(spot.chapter)?.let { spot.copy(book=book,chapter=it) } }
                val transferredMarks=marks.filter { it.book.id==original.id }.mapNotNull { spot ->
                    match(spot.chapter)?.let { spot.copy(book=book,chapter=it) }
                }
                val oldMeta=bookMeta[original.id]
                val transferredRead=oldChapters.filter { chapterKey(it) in oldMeta?.read.orEmpty() }
                    .mapNotNull(::match).map(::chapterKey).toSet()
                val known=newChapters.map(::chapterKey).toSet()
                val newMeta=mergeMigratedMeta(oldMeta,bookMeta[book.id],transferredRead,known)
                // Keep old records and downloads; migrate progress only by an exact, unambiguous chapter title.
                val nextShelf=if(shelf.any { it.id==original.id }) (listOf(book)+shelf).distinctBy { it.id } else shelf
                val nextHistory=if(progress!=null && history.none { it.book.id == book.id })
                    (listOf(progress)+history).sortedByDescending { it.time }.distinctBy { it.book.id }.take(100) else history
                val nextMarks=(marks+transferredMarks).distinctBy { Triple(it.book.id,chapterKey(it.chapter),it.page) }
                val nextMeta=bookMeta+(book.id to newMeta)
                withContext(writes+NonCancellable) {
                    check(prefs.edit().putString("shelf",gson.toJson(nextShelf)).putString("recent",gson.toJson(nextHistory))
                        .putString("marks",gson.toJson(nextMarks)).putString("bookMeta",gson.toJson(nextMeta)).commit()) { "迁移记录保存失败" }
                }
                shelf=nextShelf;history=nextHistory;marks=nextMarks;bookMeta=nextMeta
                if (generation==loadingGeneration && current.id == original.id && screen == initialScreen) {
                    current=book;chapters=newChapters;offlineOnly=false;error="";sheet=""
                    if(mappedReaderChapter!=null && mappedReaderPages!=null) {
                        part=newChapters.indexOf(mappedReaderChapter)
                        pos=originalPage.coerceIn(mappedReaderPages.indices)
                        scrollOffset=if(pos==originalPage)originalOffset.coerceAtLeast(0)else 0
                        pages=mappedReaderPages
                        requestId++
                        readerRefreshRequestId=-1
                        applyReaderOverrides(this@Library,book.id)
                        saveHistory()
                    }
                }
                scheduleBackup()
                notify("已换源，匹配迁移 ${transferredMarks.size} 个书签" + if(oldProgress!=null && progress==null) "；阅读章节未匹配，原记录保留" else "")
            } catch(e:CancellationException) { throw e }
            catch(e:Exception) { if(generation==loadingGeneration) notify("换源失败：${sourceDiagnostic(e.message)}") }
            finally { if(generation==loadingGeneration) busy=false }
        }
    }

    fun changeIncognito(value: Boolean) {
        incognito = value
        prefs.edit().putBoolean("incognito", value).apply()
    }

    fun changeAutoBackup(value: Boolean) {
        autoBackup = value
        prefs.edit().putBoolean("autoBackup", value).apply()
        if (value) scheduleBackup() else backupJob?.cancel()
    }

    fun changeWifiOnly(value: Boolean) {
        wifiOnly = value
        prefs.edit().putBoolean("wifiOnly", value).apply()
        if (value && !wifiConnected(host)) pauseDownloads()
    }

    fun changeSearchConcurrency(value:Int) {
        searchConcurrency=value.coerceIn(2,8)
        prefs.edit().putInt("searchConcurrency",searchConcurrency).apply()
        scheduleBackup()
    }

    fun changeCacheLimitMb(value:Int) {
        cacheLimitMb=value.coerceIn(64,2048)
        prefs.edit().putInt("cacheLimitMb",cacheLimitMb).apply()
        scheduleBackup()
    }

    fun clearImageCache() {
        scope.launch {
            try {
                host.images.memoryCache?.clear()
                withContext(Dispatchers.IO) { host.images.diskCache?.clear() }
                rollingChapterCache(this@Library).clear()
                notify("已清理临时图片与章节缓存")
            } catch(e:CancellationException) { throw e }
            catch(_:Exception) { notify("暂时无法清理部分缓存，请重试") }
        }
    }

    private fun backupSnapshot(): ReaderBackup {
        val settingKeys = prefs.all.filterKeys {
            it !in setOf("shelf","recent","marks","saved","bookMeta","categories","native3","downloadQueue","newUpdates") &&
                !it.startsWith("last")
        }.mapValues { gson.toJsonTree(it.value) }
        return ReaderBackup(providers = providers, shelf = shelf.filter(::safeBookForBackup),
            history = history.filter { safeBookForBackup(it.book) },
            marks = marks.filter { safeBookForBackup(it.book) }, categories = categories,
            metadata = bookMeta.filterKeys { id -> shelf.any { it.id == id && safeBookForBackup(it) } },
            settings = settingKeys.filterValues { it.isJsonPrimitive })
    }

    fun readerPrefsChanged() { scheduleBackup() }

    private fun scheduleBackup() {
        if (!autoBackup || !ready) return
        backupJob?.cancel()
        backupJob = scope.launch {
            delay(2000L)
            val snapshot = backupSnapshot()
            try { withContext(writes) { writeAtomic(AtomicFile(File(files, "library-backup.json")), snapshot) } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { notify("自动备份失败") }
        }
    }

    fun exportBackup(uri: Uri) {
        val snapshot = backupSnapshot()
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    requireNotNull(host.contentResolver.openOutputStream(uri, "wt")) { "无法打开备份文件" }.use {
                        it.writer().use { writer -> gson.toJson(snapshot, writer) }
                    }
                }
                notify("备份已保存（不含本地/下载漫画文件）")
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { notify("备份失败：${e.message.orEmpty()}") }
        }
    }

    fun restoreBackup(uri: Uri) = restoreFrom {
        requireNotNull(host.contentResolver.openInputStream(uri)) { "无法读取备份" }.use {
            validatedBackup(String(readLimit(it, 24_000_000), Charsets.UTF_8))
        }
    }

    fun restoreAutomaticBackup() = restoreFrom {
        val file=AtomicFile(File(files,"library-backup.json"))
        file.openRead().use { validatedBackup(String(readLimit(it,24_000_000),Charsets.UTF_8)) }
    }

    private fun restoreFrom(load: () -> ReaderBackup) {
        if (importing || sourcesSaving || !ready) return
        importing = true
        scope.launch {
            try {
                val backup = withContext(Dispatchers.IO) { load() }
                // Add/merge rather than remove existing data. Keep local books and downloads untouched.
                val oldSnapshot = backupSnapshot()
                val oldPreferences = prefs.all.toMap()
                val restoredKeys=mutableSetOf("shelf","recent","marks","categories","bookMeta")
                withContext(writes) { writeAtomic(AtomicFile(File(files, "before-restore.json")), oldSnapshot) }
                val newShelf = (shelf + backup.shelf).distinctBy { it.id }
                val newHistory = (history + backup.history).sortedByDescending { it.time }.distinctBy { it.book.id }.take(100)
                val newMarks = (marks + backup.marks).distinctBy { Triple(it.book.id, chapterKey(it.chapter), it.page) }
                val newCats = (categories + backup.categories).distinct().take(100)
                val newMetadata = (backup.metadata + bookMeta)
                commitSources { old -> (backup.providers + old).associateBy { it.id }.values.toList() }
                try {
                withContext(writes + NonCancellable) {
                    val editor = prefs.edit().putString("shelf", gson.toJson(newShelf))
                        .putString("recent", gson.toJson(newHistory)).putString("marks", gson.toJson(newMarks))
                        .putString("categories", gson.toJson(newCats)).putString("bookMeta", gson.toJson(newMetadata))
                    // Only known settings with matching stored types; never restore internal state flags.
                    val safe = setOf("dark","reduce","lens","immersive","awake","touch","volume","showPage","gap","flip",
                        "mode","light","manual","wifiOnly","incognito","autoBackup","updateFrequency",
                        "appearance_theme","appearance_quality","appearance_palette","appearance_compact",
                        "reader.profile","reader.bookProfiles","reader.scrolls","reader.ratios","cacheLimitMb","searchConcurrency")
                    for ((key, el) in backup.settings) {
                        if (key !in safe) continue
                        restoredKeys.add(key)
                        val v = el.asJsonPrimitive
                        when (key) {
                            "mode" -> if(v.isNumber) editor.putInt(key, v.asInt.coerceIn(0, 7))
                            "light" -> if(v.isNumber) editor.putInt(key,if(v.asInt==2)2 else 1)
                            "appearance_theme","appearance_quality" -> if(v.isNumber) editor.putInt(key,v.asInt.coerceIn(0,2))
                            "appearance_palette" -> if(v.isNumber) editor.putInt(key,v.asInt.coerceIn(0,7))
                            "reader.profile","reader.bookProfiles","reader.scrolls","reader.ratios" ->
                                if(v.isString) safeReaderSetting(key,v.asString)?.let { editor.putString(key,it) }
                            "searchConcurrency" -> if(v.isNumber) editor.putInt(key,v.asInt.coerceIn(2,8))
                            "cacheLimitMb" -> if(v.isNumber) editor.putInt(key,v.asInt.coerceIn(64,2048))
                            "updateFrequency" -> if(v.isNumber) editor.putInt(key,v.asInt.coerceIn(0,168))
                            "manual" -> if(v.isNumber) editor.putFloat(key,v.asFloat.coerceIn(0f,1f))
                            else -> if(v.isBoolean) editor.putBoolean(key,v.asBoolean)
                        }
                    }
                    check(editor.commit()) { "设置写入失败" }
                }
                } catch(e:Exception) {
                    // Restore is additive; retain the original backup on partial preference failure.
                    withContext(NonCancellable) {
                        runCatching { commitSources { oldSnapshot.providers } }
                        runCatching {
                            withContext(writes) {
                                val editor=prefs.edit()
                                for(key in restoredKeys) when(val value=oldPreferences[key]) {
                                    is Boolean -> editor.putBoolean(key,value)
                                    is Int -> editor.putInt(key,value)
                                    is Float -> editor.putFloat(key,value)
                                    is Long -> editor.putLong(key,value)
                                    is String -> editor.putString(key,value)
                                    else -> editor.remove(key)
                                }
                                editor.commit()
                            }
                        }
                    }
                    throw e
                }
                shelf=newShelf; history=newHistory; marks=newMarks; categories=newCats; bookMeta=newMetadata
                dark=prefs.getBoolean("dark",dark); reduce=prefs.getBoolean("reduce",reduce); lens=prefs.getBoolean("lens",lens)
                immersive=prefs.getBoolean("immersive",immersive); awake=prefs.getBoolean("awake",awake)
                touch=prefs.getBoolean("touch",touch); volume=prefs.getBoolean("volume",volume)
                showPage=prefs.getBoolean("showPage",showPage); gap=prefs.getBoolean("gap",gap); flip=prefs.getBoolean("flip",flip)
                mode=prefs.getInt("mode",mode); light=if(prefs.getInt("light",light)==2) 2 else 1; manual=prefs.getFloat("manual",manual)
                incognito=prefs.getBoolean("incognito",incognito); autoBackup=prefs.getBoolean("autoBackup",autoBackup)
                wifiOnly=prefs.getBoolean("wifiOnly",wifiOnly); updateFrequency=prefs.getInt("updateFrequency",updateFrequency)
                cacheLimitMb=prefs.getInt("cacheLimitMb",cacheLimitMb).coerceIn(64,2048)
                searchConcurrency=prefs.getInt("searchConcurrency",searchConcurrency).coerceIn(2,8)
                restoreReaderDefaults(this@Library)
                host.appearance.reload()
                scheduleBackup()
                notify("恢复完成，已合并图源与书架")
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { notify("恢复失败：${e.message.orEmpty()}") }
            finally { importing=false }
        }
    }

    private suspend fun <T> network(operation: () -> T): T = withContext(Dispatchers.IO) {
        suspendCancellableCoroutine { cont ->
            val lock = Any()
            val calls = mutableListOf<okhttp3.Call>()
            cont.invokeOnCancellation { synchronized(lock) { calls.forEach { it.cancel() } } }
            try {
                val value = Network.trackCalls({ call ->
                    synchronized(lock) {
                        if (cont.isActive) calls += call else call.cancel()
                    }
                }, operation)
                if (cont.isActive) cont.resumeWith(Result.success(value))
            } catch (t: Throwable) {
                if (cont.isActive) cont.resumeWith(Result.failure(t))
            }
        }
    }

    fun saveHistory(lastVisiblePage: Int = pos) {
        if (incognito || pages.isEmpty() || part !in chapters.indices) return
        val spot = Spot(current, chapters[part], pos, pages.size)
        history = (listOf(spot) + history.filterNot { it.book.id == current.id }).take(100)
        historySaveJob?.cancel()
        historySaveJob=scope.launch { delay(160L); keep("recent",history) }
        if (lastVisiblePage >= pages.lastIndex && chapterKey(chapters[part]) !in bookMeta[current.id]?.read.orEmpty())
            markChapters(current, listOf(chapters[part]), true)
    }

    fun flushHistory() {
        historySaveJob?.cancel()
        if(ready) keep("recent",history)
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
                it.book.id == current.id && chapterKey(it.chapter) == chapterKey(spot.chapter) && it.page == pos
            }
        marks = if (rest.size == marks.size) listOf(spot) + marks else rest
        keep("marks", marks)
    }

    private fun navigate(dest: Screen) {
        if (screen == Screen.Search && dest != Screen.Detail) {
            searchJob?.cancel()
            searchGeneration++
            pending = 0
        }
        if (screen == Screen.Reader && dest != Screen.Reader) {
            flushHistory()
            restoreReaderDefaults(this)
        }
        if (screen != Screen.Reader && dest == Screen.Reader) applyReaderOverrides(this, current.id)
        sheet = ""
        screen = dest
        if(ready) discovery.setHomeVisible(dest==Screen.Home)
        lastBack = 0
        autoScroll = 0
    }

    fun go(dest: Screen) {
        if (dest == screen) { sheet = ""; return }
        navigationIsBack=false
        // A bottom navigation tab is a new top-level destination. Secondary pages push.
        backStack = when {
            dest == Screen.Home -> emptyList()
            dest in rootTabs -> listOf(Screen.Home)
            dest == Screen.Detail && screen == Screen.Reader -> backStack.dropLast(1)
            else -> backStack + screen
        }
        navigate(dest)
    }

    fun back() {
        if (sheet.isNotEmpty()) { sheet = ""; return }
        if (screen == Screen.Home) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (lastBack != 0L && now - lastBack < 2000) {
                lastBack = 0
                host.moveTaskToBack(true)
            } else {
                lastBack = now
                notify("再按一次返回桌面")
            }
            return
        }
        if (screen == Screen.Reader || screen == Screen.Detail) {
            loadingGeneration++
            loading?.cancel()
            busy = false
            error = ""
        }
        val dest = backPreview
        navigationIsBack=true
        backStack = backStack.dropLast(1)
        navigate(dest)
    }

    fun source(b: Book) =
        providers.firstOrNull { it.id == b.sid && it.active } ?: error("请先导入并启用对应图源")

    /** Bind temporary chapter metadata to exact enabled rules, not only editable source names. */
    fun chapterCacheSourceFingerprint(b:Book):String? {
        val provider=providers.firstOrNull { it.id==b.sid && it.active } ?: return null
        return synchronized(chapterFingerprints) {
            val cached=chapterFingerprints[provider.id]
            if(cached!=null && cached.first==provider.rules) cached.second
            else stableRulesFingerprint(provider.rules).also { fingerprint->
                chapterFingerprints[provider.id]=provider.rules to fingerprint
                if(chapterFingerprints.size>64)chapterFingerprints.remove(chapterFingerprints.keys.first())
            }
        }
    }

    suspend fun fetchChapterForCache(b:Book,c:Chapter):List<String> {
        val provider=source(b)
        return network { Network.pages(provider,b,c) }
    }

    fun open(b: Book, resume: Boolean = false, offline: Boolean = false, target: Spot? = null) {
        if (screen != Screen.Detail && screen != Screen.Reader) previous = screen
        current = b
        chapters = emptyList()
        error = ""
        go(Screen.Detail)
        offlineOnly = offline
        loadingGeneration++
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
                            val data = network { Network.catalog(provider, b) }
                            current = data.first
                            chapters = data.second.distinctBy { chapterKey(it) }
                            noteCatalog(current, chapters)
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
        val i = chapters.indexOfFirst { r != null && chapterKey(it) == chapterKey(r.chapter) }
        if (target != null && i < 0) {
            notify("目录中没有该章节")
            return
        }
        val page = if (i < 0) 0 else r?.page ?: 0
        read(maxOf(i, 0), page, if (target == null && i >= 0) readerScrollFor(this, chapters[i], page) else 0)
    }

    fun read(i: Int, p: Int = 0, offset: Int = 0, refresh:Boolean=false) {
        if (i !in chapters.indices) {
            notify("已到章节边界")
            return
        }
        val keepPrevious=refresh && screen==Screen.Reader && i==part && pages.isNotEmpty()
        val previousPages=if(keepPrevious)pages else emptyList()
        val previousPos=pos
        val previousOffset=scrollOffset
        val refreshedPaths=if(keepPrevious)pages.distinct()else emptyList()
        val generation=++loadingGeneration
        loading?.cancel()
        go(Screen.Reader)
        applyReaderOverrides(this, current.id)
        busy = true
        part = i
        if(!keepPrevious) pages = emptyList()
        error = ""
        val b = current
        val c = chapters[i]
        loading =
            scope.launch {
                try {
                    val download = saved.find { it.book.id == b.id && chapterKey(it.chapter) == chapterKey(c) }
                    val items =
                        b.pages
                            ?: if (download != null)
                                List(download.count) { "/local/" + download.folder + "/" + it }
                            else {
                                val fingerprint=if(!incognito)chapterCacheSourceFingerprint(b) else null
                                val temporary=rollingChapterCache(this@Library)
                                val cached=if(!refresh && fingerprint!=null)
                                    temporary.pages(b,c,fingerprint,allowPartial=!offlineOnly) else null
                                cached ?: run {
                                    require(!offlineOnly) { "离线文件已删除" }
                                    val fetched=fetchChapterForCache(b,c)
                                    require(fetched.isNotEmpty()) { "没有画页" }
                                    // Refresh may fail due to a temporary network outage. Only
                                    // invalidate the old temporary cache after replacement metadata
                                    // has been confirmed; never delete permanent downloads.
                                    if(refresh && fingerprint!=null){
                                        try {
                                            temporary.invalidateMetadata(b,c,fingerprint)
                                            for(path in refreshedPaths)temporary.invalidateImage(path)
                                        }catch(e:CancellationException){throw e}
                                        catch(_:Exception){ /* visible images still force a fresh request */ }
                                    }
                                    fetched
                                }
                            }
                    require(items.isNotEmpty()) { "没有画页" }
                    ensureActive()
                    if(generation!=loadingGeneration || screen!=Screen.Reader || current.id!=b.id || part!=i)return@launch
                    pos = p.coerceIn(items.indices)
                    scrollOffset = if (pos == p) offset.coerceAtLeast(0) else 0
                    pages = items
                    requestId++
                    readerRefreshRequestId=if(refresh)requestId else -1
                    saveHistory()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if(generation==loadingGeneration && current.id==b.id && part==i){
                        val diagnostic=sourceDiagnostic(e.message)
                        if(keepPrevious){
                            pages=previousPages
                            pos=previousPos.coerceIn(previousPages.indices)
                            scrollOffset=previousOffset.coerceAtLeast(0)
                            readerRefreshRequestId=-1
                            notify("刷新失败：$diagnostic，已保留当前阅读页")
                        }else error=diagnostic
                    }
                } finally {
                    if(generation==loadingGeneration)busy=false
                }
            }
    }

    fun search(more: Boolean = false) {
        val word = query.trim()
        if (word.isEmpty()) { notify("请输入漫画名"); return }
        if (more && pending > 0) return
        searchJob?.cancel()
        val gen = ++searchGeneration
        val append = more && activeQuery == word
        activeQuery = word
        val page = if (append) searchPage + 1 else 1
        if (!append) {
            exhaustedSources.clear()
            val sampleIds=stories.map { it.id }.toSet()
            results = (shelf+history.map { it.book }).distinctBy { it.id }
                .filter { it.id !in sampleIds && (it.local || it in shelf) && it.title.contains(word,true) }
        }
        reports = emptyList()
        val selected = providers.filter { it.active && it.id !in exhaustedSources }
        pending = selected.size
        searchPage = page
        val seen = results.map { it.id }.toMutableSet()
        searchJob = scope.launch {
            val slots = Semaphore(searchConcurrency)
            for (provider in selected) launch {
                slots.withPermit {
                    val start = System.currentTimeMillis()
                    var result = ""
                    try {
                        val found = network { Network.search(provider, word, page) }
                        ensureActive()
                        if (gen != searchGeneration) return@withPermit
                        val fresh = found.filter { seen.add(it.id) }
                        results = results + fresh
                        if (fresh.isEmpty()) exhaustedSources.add(provider.id)
                        result = "${fresh.size} 部"
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { result = sourceDiagnostic(e.message) }
                    finally {
                        if (gen == searchGeneration && isActive) {
                            reports = reports + "${provider.name} · $result · ${System.currentTimeMillis()-start} ms"
                            pending = (pending-1).coerceAtLeast(0)
                        }
                    }
                }
            }
        }
    }

    suspend fun readSourceInput(uri: Uri?, address: String): List<Provider> {
        val bytes = if (uri != null) withContext(Dispatchers.IO) {
            requireNotNull(host.contentResolver.openInputStream(uri)) { "无法打开图源文件" }.use {
                readLimit(it, 16_000_000)
            }
        } else network { Network.bytes(address) }
        return withContext(Dispatchers.IO) {
            parseSources(unpack(bytes)).distinctBy { it.id }
        }
    }

    private fun summary(old: List<Provider>, incoming: List<Provider>, usable: Int): String {
        val ids = old.map { it.id }.toSet()
        val duplicates = incoming.count { it.id in ids }
        return "读取 ${incoming.size} 条 · 新增 ${incoming.size - duplicates} · 重复 $duplicates · 原生规则通过 $usable · 原生待适配 ${incoming.size - usable}"
    }

    private suspend fun commitImported(data: List<Provider>) {
        val old = providers
        val usable = withContext(Dispatchers.IO) { data.count { runCatching { it.usable }.getOrDefault(false) } }
        commitSources { existing -> mergeImportedSources(existing,data) }
        importSummary = summary(old, data, usable)
        previewSources = emptyList()
        sourceText = ""
        notify("保存成功，$importSummary")
        // Online source tests are user-initiated only. Home's lightweight recommendation
        // fetch is independent of full search/catalog/page health diagnostics.
    }

    fun importSource(uri: Uri? = null) {
        if (importing || sourcesSaving || !ready) return
        val address = sourceText.trim()
        importing = true
        scope.launch {
            try { commitImported(readSourceInput(uri, address)) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { notify("导入失败：${e.message ?: "请检查文件、链接或存储空间"}") }
            finally { importing = false }
        }
    }

    fun prepareSourceImport(uri: Uri? = null) {
        if (importing || sourcesSaving || !ready) return
        val address = sourceText.trim()
        importing = true
        scope.launch {
            try {
                val data = readSourceInput(uri, address)
                val usable = withContext(Dispatchers.IO) { data.count { runCatching { it.usable }.getOrDefault(false) } }
                previewSources = data
                importSummary = summary(providers,data,usable)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { notify("导入预览失败：${e.message.orEmpty()}") }
            finally { importing=false }
        }
    }

    fun confirmSourceImport() {
        if (previewSources.isEmpty() || importing || sourcesSaving) return
        val list = previewSources
        importing=true
        scope.launch {
            try { commitImported(list) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { notify("图源保存失败：${e.message.orEmpty()}") }
            finally { importing=false }
        }
    }

    fun cancelSourceImport() { previewSources=emptyList(); importSummary="" }

    fun exportSources(uri: Uri, items: List<Provider> = providers) {
        val data = items.map { it.rules }
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    requireNotNull(host.contentResolver.openOutputStream(uri,"wt")) { "无法创建图源文件" }.use {
                        it.writer().use { w -> gson.toJson(data,w) }
                    }
                }
                notify("已导出 ${items.size} 条图源")
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { notify("导出失败：${e.message.orEmpty()}") }
        }
    }

    private class SourceContentFailure(message: String): IllegalStateException(message)

    fun testSources(items: List<Provider>, word: String = "") {
        if (items.isEmpty()) return
        sourceTestJob?.cancel()
        val generation = ++sourceTestGeneration
        val selected = items.distinctBy { it.id }
        val ids = selected.map { it.id }.toSet()
        val incompatible = selected.mapNotNull { p -> sourceReasons[p.id]?.let { p.id to SourceHealth("原生待适配",it) } }.toMap()
        val candidates = selected.filterNot { it.id in incompatible }
        testingSources = candidates.isNotEmpty()
        sourceTestPendingIds = candidates.map { it.id }.toMutableSet()
        sourceTestDone = incompatible.size
        sourceTestTotal = selected.size
        sourceInfo = sourceInfo.filterKeys { it !in ids } + incompatible
        if (candidates.isEmpty()) return
        sourceTestJob = scope.launch {
            val iterator = candidates.iterator()
            try {
                coroutineScope {
                    repeat(minOf(4, candidates.size)) {
                        launch {
                            while (iterator.hasNext()) {
                                ensureActive()
                                val provider = iterator.next()
                                if (sourceRulesById[provider.id] != provider.rules) {
                                    sourceTestPendingIds.remove(provider.id)
                                    sourceTestDone++
                                    continue
                                }
                                val start = System.currentTimeMillis()
                                var stage = "规则"
                                val health = try {
                                    val reason = sourceReasons[provider.id] ?: if (!sourceReasons.containsKey(provider.id))
                                        withContext(Dispatchers.Default) { provider.unsupportedReason } else null
                                    if (reason != null) SourceHealth("原生待适配",reason)
                                    else {
                                        stage = "搜索"
                                        val words = if (word.isBlank()) listOf("漫画","冒险","恋爱") else listOf(word.trim())
                                        var books = emptyList<Book>()
                                        for (term in words) {
                                            books = network { Network.search(provider, term, 1) }
                                            if (books.isNotEmpty()) break
                                        }
                                        if (books.isEmpty()) error("未找到匹配漫画；请尝试其他关键词")
                                        var success:SourceHealth?=null
                                        var lastFailure:Exception?=null
                                        for (book in books.take(2)) {
                                            try {
                                                stage = "目录"
                                                val data = network { Network.catalog(provider, book) }
                                                val chapter = data.second.firstOrNull() ?: throw SourceContentFailure("已匹配漫画，但未获取章节")
                                                stage = "画页"
                                                val pages = network { Network.pages(provider,data.first,chapter) }
                                                if (pages.isEmpty()) throw SourceContentFailure("已获取章节，但没有画页")
                                                stage = "图片"
                                                network { Network.testImage(pages.first()) }
                                                success=SourceHealth("正常", "${books.size} 部 · ${data.second.size} 话 · ${pages.size} 页 · 图片响应",System.currentTimeMillis()-start)
                                                break
                                            } catch(e:CancellationException) { throw e }
                                            catch(e:Exception) {
                                                lastFailure=e
                                                // Transport failures (timeout, DNS, rate limiting, etc.) are inconclusive.
                                                if (sourceFailureStatus(e.message,e is SourceContentFailure) != "失败") throw e
                                            }
                                        }
                                        success ?: throw (lastFailure ?: SourceContentFailure("没有可用画页"))
                                    }
                                } catch(e: CancellationException) { throw e }
                                catch(e: Exception) {
                                    val status = sourceFailureStatus(e.message,e is SourceContentFailure)
                                    SourceHealth(status, "$stage：${sourceDiagnostic(e.message)}",System.currentTimeMillis()-start)
                                }
                                if (generation != sourceTestGeneration) return@launch
                                // A result for old rules must never be displayed after an edit/delete.
                                if (sourceRulesById[provider.id] == provider.rules)
                                    sourceInfo = sourceInfo + (provider.id to health)
                                sourceTestPendingIds.remove(provider.id)
                                sourceTestDone++
                            }
                        }
                    }
                }
            } finally { if (generation == sourceTestGeneration) testingSources=false }
        }
    }

    fun cancelSourceTests() {
        sourceTestGeneration++
        sourceTestJob?.cancel()
        sourceTestPendingIds.clear()
        testingSources=false
    }

    fun enableHealthySources() {
        setSourceEnabled(sourceInfo.filterValues { it.status == "正常" }.keys, true)
    }

    fun addLocal(uris: List<Uri>, archive: Boolean) {
        if(uris.isEmpty()) return
        addLocalInternal(uris,archive,null)
    }

    fun addFolder(uri: Uri) { addLocalInternal(emptyList(),false,uri) }

    private fun addLocalInternal(uris: List<Uri>, archive: Boolean, folder:Uri?) {
        if(importing || !ready) return
        importing=true
        scope.launch {
            var nextId=System.currentTimeMillis()
            while (File(files,nextId.toString()).exists()) nextId++
            val dir=File(files,nextId.toString())
            var committed=false
            try {
                val book=withContext(Dispatchers.IO) { importLocalBook(host.contentResolver,uris,archive,dir,folder) }
                val next=listOf(book)+shelf
                withContext(writes+NonCancellable) {
                    check(prefs.edit().putString("shelf",gson.toJson(next)).commit()) { "无法保存漫画记录" }
                    committed=true
                }
                shelf=next
                shelfFilter=0; shelfTerm=""
                go(Screen.Shelf); open(book)
            } catch(e:CancellationException) {
                if(!committed) withContext(NonCancellable+Dispatchers.IO) { dir.deleteRecursively() }
                throw e
            } catch(e:Exception) {
                if(!committed) withContext(Dispatchers.IO) { dir.deleteRecursively() }
                notify(e.message ?: "导入失败")
            } finally { importing=false }
        }
    }

    /** Queue and completed chapters always persist together; the writer never overwrites newer UI state. */
    private fun saveQueue(): Long {
        val revision = ++downloadRevision
        if (downloadSaveJob?.isActive != true) downloadSaveJob=scope.launch {
            try {
                while (true) {
                    val writing = downloadRevision
                    val queueSnapshot = queue
                    val savedSnapshot = saved
                    withContext(writes+NonCancellable) {
                        check(prefs.edit().putString("saved",gson.toJson(savedSnapshot))
                            .putString("downloadQueue",gson.toJson(queueSnapshot)).commit()) { "下载记录保存失败" }
                    }
                    downloadCommittedRevision = writing
                    if (downloadRevision == writing) break
                }
            } catch(e:CancellationException) { throw e }
            catch(e:Exception) { notify("下载记录保存失败，未删除原有文件，请检查存储空间") }
        }
        return revision
    }

    private suspend fun awaitDownloadWrite(revision:Long):Boolean {
        while (downloadCommittedRevision < revision) {
            val writer=downloadSaveJob ?: return false
            writer.join()
            if (downloadCommittedRevision < revision && writer==downloadSaveJob) return false
        }
        return true
    }

    private fun updateTask(id:String, transform:(DownloadTask)->DownloadTask) {
        queue=queue.map { if (it.id==id) transform(it) else it }
        saveQueue()
    }

    fun download(indices: List<Int>) {
        val b=current
        val list=chapters
        val tasks=indices.distinct().mapNotNull { i ->
            val c=list.getOrNull(i) ?: return@mapNotNull null
            if (saved.any { it.book.id==b.id && chapterKey(it.chapter)==chapterKey(c) } ||
                queue.any { it.book.id==b.id && chapterKey(it.chapter)==chapterKey(c) }) null
            else DownloadTask(UUID.randomUUID().toString(),b,c,i)
        }
        if (tasks.isEmpty()) { notify("所选章节已下载或在队列中"); return }
        queue=queue+tasks
        saveQueue()
        resumeDownloads()
    }

    fun pauseDownloads() {
        queue=queue.map { if(it.status=="下载中" || it.status=="等待") it.copy(status="已暂停") else it }
        saveQueue()
        transfer?.cancel()
        progress=""
    }

    fun resumeDownloads() {
        if(transfer?.isActive == true) return
        if(wifiOnly && !wifiConnected(host)) {
            queue=queue.map { if(it.status=="下载中"||it.status=="等待") it.copy(status="已暂停") else it }
            saveQueue()
            notify("已暂停：请连接 Wi-Fi")
            return
        }
        queue=queue.map { if(it.status=="已暂停") it.copy(status="等待",error="") else it }
        saveQueue()
        if(queue.none { it.status=="等待" }) return
        transfer=scope.launch {
            // Cancel blocking tracked requests immediately if the user-required Wi-Fi disappears.
            val wifiGuard=launch {
                while(isActive) {
                    if(wifiOnly && !wifiConnected(host)) { pauseDownloads(); break }
                    delay(500L)
                }
            }
            try {
                while (isActive) {
                    val job=queue.firstOrNull { it.status=="等待" } ?: break
                    if(wifiOnly && !wifiConnected(host)) { pauseDownloads(); break }
                    val id=job.id
                    if(saved.any { it.book.id==job.book.id && chapterKey(it.chapter)==chapterKey(job.chapter) }) {
                        queue=queue.filterNot { it.id==id }; saveQueue(); continue
                    }
                    try {
                        // Queue IDs only point inside the app's private directory.
                        require(id.matches(Regex("[a-f0-9-]{36}"))) { "无效任务编号" }
                        updateTask(id) { it.copy(status="下载中",error="") }
                        val provider=source(job.book)
                        progress="正在读取 · ${job.chapter.name}"
                        val urls=network { Network.pages(provider,job.book,job.chapter) }
                        require(urls.isNotEmpty()) { "没有画页" }
                        val dir=File(files,id)
                        var completed=withContext(Dispatchers.IO) {
                            // URL order changes invalidate the partial chapter safely.
                            if(job.urls!=urls && dir.exists()) dir.deleteRecursively()
                            check(dir.isDirectory || dir.mkdir()) { "无法创建下载目录" }
                            var n=0
                            while(n<urls.size && File(dir,"$n").isFile && File(dir,"$n").length()>0) n++
                            n
                        }
                        updateTask(id) { it.copy(urls=urls,completed=completed,total=urls.size) }
                        for(j in completed until urls.size) {
                            ensureActive()
                            if(wifiOnly && !wifiConnected(host)) { pauseDownloads(); throw CancellationException("Wi-Fi changed") }
                            source(job.book)
                            progress="${job.chapter.name} · ${j+1} / ${urls.size}"
                            val data=network { Network.imageBytes(urls[j],32_000_000) }
                            withContext(Dispatchers.IO) {
                                val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
                                BitmapFactory.decodeByteArray(data,0,data.size,bounds)
                                require(bounds.outWidth>0 && bounds.outHeight>0) { "第 ${j+1} 页图片无效" }
                                val tmp=File(dir,"$j.part")
                                tmp.writeBytes(data)
                                check(tmp.renameTo(File(dir,"$j"))) { "画页写入失败" }
                            }
                            completed=j+1
                            updateTask(id) { it.copy(completed=completed) }
                        }
                        val bytes=withContext(Dispatchers.IO) {
                            (0 until urls.size).sumOf { File(dir,"$it").length() }
                        }
                        ensureActive()
                        if (queue.none { it.id==id }) continue
                        // Publish this change to the latest state before yielding, then commit the pair.
                        val record=Saved(job.book,job.chapter,id,urls.size,bytes,job.order)
                        saved=(listOf(record)+saved).distinctBy { it.book.id to chapterKey(it.chapter) }
                        queue=queue.filterNot { it.id==id }
                        val revision=saveQueue()
                        if (!awaitDownloadWrite(revision)) {
                            // Keep completed files recoverable: resume sees them and re-commits without re-downloading.
                            saved=saved.filterNot { it.folder==id }
                            if (queue.none { it.id==id }) queue=queue+job.copy(
                                status="失败",error="下载记录保存失败",urls=urls,completed=urls.size,total=urls.size)
                            saveQueue()
                        }
                    } catch(e:CancellationException) {
                        updateTask(id) { if(it.status=="下载中") it.copy(status="已暂停") else it }
                        throw e
                    } catch(e:Exception) {
                        updateTask(id) { it.copy(status="失败",error=e.message.orEmpty().take(150)) }
                    }
                }
                if(queue.isEmpty()) notify("离线下载完成")
            } finally {
                wifiGuard.cancel()
                progress=""
            }
        }
    }

    fun retryDownload(id: String) {
        if(queue.none { it.id==id }) return
        updateTask(id) { it.copy(status="等待",error="") }
        resumeDownloads()
    }

    fun removeDownload(id: String) {
        val active=queue.find { it.id==id } ?: return
        val wasActive=active.status=="下载中"
        val running=if(wasActive) transfer else null
        running?.cancel()
        queue=queue.filterNot { it.id==id }
        val revision=saveQueue()
        scope.launch {
            running?.join()
            if (awaitDownloadWrite(revision)) {
                if (queue.none { it.id==id } && saved.none { it.folder==id } && id.matches(Regex("[a-f0-9-]{36}")))
                    withContext(Dispatchers.IO) { File(files,id).deleteRecursively() }
            } else if (queue.none { it.id==id } && saved.none { it.folder==id }) {
                queue=queue+active.copy(status="已暂停")
                saveQueue()
            }
            if(wasActive) resumeDownloads()
        }
    }

    fun erase(items: List<Saved>) {
        val removing=saved.filter { it in items }
        if (removing.isEmpty()) return
        saved = saved - removing.toSet()
        val revision=saveQueue()
        scope.launch {
            if (awaitDownloadWrite(revision)) {
                val folders=removing.map { it.folder }.distinct().filter { folder ->
                    folder.matches(Regex("[a-f0-9-]{36}")) && saved.none { it.folder==folder } && queue.none { it.id==folder }
                }
                withContext(Dispatchers.IO) { folders.forEach { File(files,it).deleteRecursively() } }
            } else {
                saved=(saved+removing).distinctBy { it.book.id to chapterKey(it.chapter) }
                saveQueue()
            }
        }
    }
}
