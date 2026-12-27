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
    private var sourceTestJob: Job? = null
    private var updateJob: Job? = null
    private var backupJob: Job? = null
    private var searchGeneration = 0
    private val exhaustedSources = mutableSetOf<String>()
    private var sourceReadBlocked=false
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
                items to warning
            }
            providers=loaded.first
            if(loaded.second.isNotBlank()) notify(loaded.second)
            try { migrate() }
            catch(e:CancellationException) { throw e }
            catch(e:Exception) { notify("旧版迁移暂不可用，已保留原始记录") }
            queue = queue.filterNot { task -> saved.any { it.book.id == task.book.id && chapterKey(it.chapter) == chapterKey(task.chapter) } }
            saveQueue()
            val seenUpdates = decode<String>(prefs.getString("newUpdates", "[]")!!).toSet()
            newUpdates = shelf.filter { it.id in seenUpdates }
            ready = true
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

    /** State changes only after the on-disk AtomicFile has committed. */
    suspend fun commitSources(transform: (List<Provider>) -> List<Provider>): List<Provider> =
        sourceLock.withLock {
            sourcesSaving = true
            try {
                check(!sourceReadBlocked) { "原图源文件无法读取，为防止丢失暂时禁止写入" }
                val old = providers
                val list = withContext(writes + NonCancellable) {
                    val next = transform(old).distinctBy { it.id }.map { p ->
                        // Run on IO; reject enablement of malformed rules without dropping them.
                        p.copy(active = p.active && runCatching { p.usable }.getOrDefault(false))
                    }
                    writeAtomic(providerFile, next)
                    next
                }
                providers = list
                searchJob?.cancel()
                searchGeneration++
                pending = 0
                results = emptyList()
                reports = emptyList()
                searchPage = 0
                exhaustedSources.clear()
                scheduleBackup()
                list
            } finally {
                sourcesSaving = false
            }
        }

    fun persistSources(a: List<Provider>) {
        if (sourcesSaving || importing) return
        // Source actions are serialized, not optimistic. The UI should disable toggles while saving.
        sourcesSaving = true
        scope.launch {
            try { commitSources { a } }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { notify("图源保存失败：${e.message ?: "请检查存储空间"}") }
            finally { sourcesSaving = false }
        }
    }

    fun keep(key: String, list: List<*>) {
        scope.launch(writes) {
            prefs.edit().putString(key, gson.toJson(list)).commit()
        }
        scheduleBackup()
    }

    private fun saveMeta() {
        val snapshot = bookMeta
        val cats = categories
        scope.launch(writes) {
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
                newUpdates = updates
                prefs.edit().putLong("lastShelfUpdate", System.currentTimeMillis())
                    .putString("newUpdates",gson.toJson(updates.map { it.id })).apply()
                notify("检查完成：${successes} 部，${updates.size} 部有更新")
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
        loading?.cancel()
        loading=scope.launch {
            try {
                val provider=source(target)
                val (book,newChapters)=network { Network.catalog(provider,target) }
                ensureActive()
                if(current.id!=original.id || screen!=initialScreen) return@launch
                fun match(c:Chapter):Chapter? {
                    val key=normalizeBookTitle(c.name)
                    return newChapters.singleOrNull { normalizeBookTitle(it.name)==key }
                }
                val oldProgress=history.find { it.book.id==original.id }
                val progress=oldProgress?.let { spot -> match(spot.chapter)?.let { spot.copy(book=book,chapter=it) } }
                val transferredMarks=marks.filter { it.book.id==original.id }.mapNotNull { spot ->
                    match(spot.chapter)?.let { spot.copy(book=book,chapter=it) }
                }
                val oldMeta=bookMeta[original.id]
                val transferredRead=oldChapters.filter { chapterKey(it) in oldMeta?.read.orEmpty() }
                    .mapNotNull(::match).map(::chapterKey).toSet()
                val known=newChapters.map(::chapterKey).toSet()
                val newMeta=(oldMeta ?: BookMeta()).copy(read=transferredRead,known=known,
                    chapterCount=known.size,unread=(known-transferredRead).size)
                // Keep old records and downloads; migrate progress only by an exact, unambiguous chapter title.
                val nextShelf=if(shelf.any { it.id==original.id }) (listOf(book)+shelf).distinctBy { it.id } else shelf
                val nextHistory=if(progress!=null) (listOf(progress)+history).distinctBy { it.book.id }.take(100) else history
                val nextMarks=(marks+transferredMarks).distinctBy { Triple(it.book.id,chapterKey(it.chapter),it.page) }
                val nextMeta=bookMeta+(book.id to newMeta)
                withContext(writes+NonCancellable) {
                    check(prefs.edit().putString("shelf",gson.toJson(nextShelf)).putString("recent",gson.toJson(nextHistory))
                        .putString("marks",gson.toJson(nextMarks)).putString("bookMeta",gson.toJson(nextMeta)).commit()) { "迁移记录保存失败" }
                }
                shelf=nextShelf;history=nextHistory;marks=nextMarks;bookMeta=nextMeta
                current=book;chapters=newChapters;offlineOnly=false;error="";sheet=""
                scheduleBackup()
                notify("已换源，匹配迁移 ${transferredMarks.size} 个书签" + if(oldProgress!=null && progress==null) "；阅读章节未匹配，原记录保留" else "")
            } catch(e:CancellationException) { throw e }
            catch(e:Exception) { notify("换源失败：${e.message.orEmpty()}") }
            finally { if(current.id==original.id || current.id==target.id) busy=false }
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
                withContext(writes) { writeAtomic(AtomicFile(File(files, "before-restore.json")), oldSnapshot) }
                val newShelf = (shelf + backup.shelf).distinctBy { it.id }
                val newHistory = (history + backup.history).sortedByDescending { it.time }.distinctBy { it.book.id }.take(100)
                val newMarks = (marks + backup.marks).distinctBy { Triple(it.book.id, chapterKey(it.chapter), it.page) }
                val newCats = (categories + backup.categories).distinct().take(100)
                val newMetadata = (backup.metadata + bookMeta)
                commitSources { old -> (backup.providers + old).associateBy { it.id }.values.toList() }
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
                        val v = el.asJsonPrimitive
                        when (key) {
                            "mode" -> if(v.isNumber) editor.putInt(key, v.asInt.coerceIn(0, 7))
                            "light","appearance_theme","appearance_quality" -> if(v.isNumber) editor.putInt(key,v.asInt.coerceIn(0,2))
                            "appearance_palette" -> if(v.isNumber) editor.putInt(key,v.asInt.coerceIn(0,3))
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
                shelf=newShelf; history=newHistory; marks=newMarks; categories=newCats; bookMeta=newMetadata
                dark=prefs.getBoolean("dark",dark); reduce=prefs.getBoolean("reduce",reduce); lens=prefs.getBoolean("lens",lens)
                immersive=prefs.getBoolean("immersive",immersive); awake=prefs.getBoolean("awake",awake)
                touch=prefs.getBoolean("touch",touch); volume=prefs.getBoolean("volume",volume)
                showPage=prefs.getBoolean("showPage",showPage); gap=prefs.getBoolean("gap",gap); flip=prefs.getBoolean("flip",flip)
                mode=prefs.getInt("mode",mode); light=prefs.getInt("light",light); manual=prefs.getFloat("manual",manual)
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

    fun saveHistory() {
        if (incognito || pages.isEmpty() || part !in chapters.indices) return
        val spot = Spot(current, chapters[part], pos, pages.size)
        history = (listOf(spot) + history.filterNot { it.book.id == current.id }).take(100)
        keep("recent", history)
        if (pos >= pages.lastIndex && chapterKey(chapters[part]) !in bookMeta[current.id]?.read.orEmpty())
            markChapters(current, listOf(chapters[part]), true)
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

    fun go(dest: Screen) {
        if (screen == Screen.Search && dest != Screen.Detail) {
            searchJob?.cancel()
            searchGeneration++
            pending = 0
        }
        if (screen == Screen.Reader && dest != Screen.Reader) restoreReaderDefaults(this)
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

    fun read(i: Int, p: Int = 0, offset: Int = 0) {
        if (i !in chapters.indices) {
            notify("已到章节边界")
            return
        }
        loading?.cancel()
        go(Screen.Reader)
        applyReaderOverrides(this, current.id)
        busy = true
        part = i
        pages = emptyList()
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
                                require(!offlineOnly) { "离线文件已删除" }
                                val provider = source(b)
                                network { Network.pages(provider, b, c) }
                            }
                    require(items.isNotEmpty()) { "没有画页" }
                    pos = p.coerceIn(items.indices)
                    scrollOffset = if (pos == p) offset.coerceAtLeast(0) else 0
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
        if (word.isEmpty()) { notify("请输入漫画名"); return }
        if (more && pending > 0) return
        searchJob?.cancel()
        val gen = ++searchGeneration
        val append = more && activeQuery == word
        activeQuery = word
        val page = if (append) searchPage + 1 else 1
        if (!append) {
            exhaustedSources.clear()
            results = (shelf + stories).distinctBy { it.id }.filter { it.title.contains(word, true) }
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
                    catch (e: Exception) { result = e.message ?: "请求失败" }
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
        return "读取 ${incoming.size} 条 · 新增 ${incoming.size - duplicates} · 重复 $duplicates · 规则通过 $usable · 不兼容 ${incoming.size - usable}"
    }

    private suspend fun commitImported(data: List<Provider>) {
        val old = providers
        val usable = withContext(Dispatchers.IO) { data.count { runCatching { it.usable }.getOrDefault(false) } }
        commitSources { merge(it, data) }
        importSummary = summary(old, data, usable)
        previewSources = emptyList()
        sourceText = ""
        notify("保存成功，$importSummary")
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

    fun testSources(items: List<Provider>, word: String = "漫画") {
        if (testingSources || items.isEmpty()) return
        testingSources = true
        sourceTestJob = scope.launch {
            val slots = Semaphore(3)
            try {
                coroutineScope {
                    for (provider in items.distinctBy { it.id }) launch {
                        slots.withPermit {
                            val start = System.currentTimeMillis()
                            var stage = "规则"
                            val health = try {
                                require(provider.usable) { provider.unsupportedReason ?: "规则不兼容" }
                                stage = "搜索"
                                val books = network { Network.search(provider, word.ifBlank { "漫画" }, 1) }
                                val book = books.firstOrNull() ?: error("没有匹配结果（不代表图源失效）")
                                stage = "目录"
                                val data = network { Network.catalog(provider, book) }
                                val chapter = data.second.firstOrNull() ?: error("未获取章节")
                                stage = "画页"
                                val pages = network { Network.pages(provider, data.first, chapter) }
                                val first = pages.firstOrNull() ?: error("没有画页")
                                stage = "图片"
                                network {
                                    val (url, ref) = refPair(first)
                                    Network.client.newCall(Network.request(url, ref).newBuilder()
                                        .header("Range", "bytes=0-255").build()).execute().use {
                                        require(it.isSuccessful) { "HTTP ${it.code}" }
                                        val bytes=ByteArray(16)
                                        val count=requireNotNull(it.body).byteStream().read(bytes)
                                        val header=(it.header("Content-Type") ?: "").lowercase()
                                        val knownMagic = count >= 4 && (
                                            ((bytes[0].toInt() and 255)==255 && (bytes[1].toInt() and 255)==216) ||
                                            ((bytes[0].toInt() and 255)==137 && bytes[1]==80.toByte() && bytes[2]==78.toByte() && bytes[3]==71.toByte()) ||
                                            bytes.copyOfRange(0,4).toString(Charsets.US_ASCII).let { str -> str=="RIFF" || str.startsWith("GIF") } ||
                                            (count>=12 && bytes.copyOfRange(4,8).toString(Charsets.US_ASCII)=="ftyp"))
                                        require(count>0 && (knownMagic || header.startsWith("image/") &&
                                            !bytes.copyOf(minOf(count,bytes.size)).toString(Charsets.US_ASCII).trimStart().startsWith("<"))) { "响应不是图片" }
                                    }
                                }
                                SourceHealth("正常", "${books.size} 部 · ${data.second.size} 话 · ${pages.size} 页 · 图片响应", System.currentTimeMillis()-start)
                            } catch(e: CancellationException) { throw e }
                            catch(e: Exception) { SourceHealth("待检查", "$stage：${e.message.orEmpty().take(120)}",System.currentTimeMillis()-start) }
                            sourceInfo=sourceInfo+(provider.id to health)
                        }
                    }
                }
            } finally { testingSources=false }
        }
    }

    fun cancelSourceTests() { sourceTestJob?.cancel() }

    fun enableHealthySources() {
        persistSources(providers.map { if (sourceInfo[it.id]?.status == "正常") it.copy(active=true) else it })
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

    private fun saveQueue() {
        val snapshot=queue
        scope.launch(writes) { prefs.edit().putString("downloadQueue",gson.toJson(snapshot)).commit() }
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
                            val (url,ref)=refPair(urls[j])
                            val data=network { Network.bytes(url,ref,32_000_000) }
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
                        val nextSaved=(listOf(Saved(job.book,job.chapter,id,urls.size,bytes,job.order))+saved)
                            .distinctBy { it.book.id to chapterKey(it.chapter) }
                        val nextQueue=queue.filterNot { it.id==id }
                        // Commit complete record and remove queue entry in one durable preference transaction.
                        withContext(writes+NonCancellable) {
                            check(prefs.edit().putString("saved",gson.toJson(nextSaved))
                                .putString("downloadQueue",gson.toJson(nextQueue)).commit()) { "下载记录保存失败" }
                        }
                        saved=nextSaved
                        queue=nextQueue
                    } catch(e:CancellationException) {
                        updateTask(id) { if(it.status=="下载中") it.copy(status="已暂停") else it }
                        throw e
                    } catch(e:Exception) {
                        updateTask(id) { it.copy(status="失败",error=e.message.orEmpty().take(150)) }
                    }
                }
                if(queue.isEmpty()) notify("离线下载完成")
            } finally {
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
        if(wasActive) {
            val job=transfer
            job?.cancel()
            queue=queue.filterNot { it.id==id }
            saveQueue()
            scope.launch {
                job?.join()
                withContext(Dispatchers.IO) { if(id.matches(Regex("[a-f0-9-]{36}")) && saved.none { it.folder==id }) File(files,id).deleteRecursively() }
                resumeDownloads()
            }
        } else {
            queue=queue.filterNot { it.id==id }
            saveQueue()
            scope.launch(Dispatchers.IO) { if(id.matches(Regex("[a-f0-9-]{36}")) && saved.none { it.folder==id }) File(files,id).deleteRecursively() }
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
