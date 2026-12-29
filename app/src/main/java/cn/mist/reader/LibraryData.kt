package cn.mist.reader

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.util.AtomicFile
import com.google.gson.*
import com.google.gson.reflect.TypeToken
import java.io.File
import java.io.OutputStreamWriter
import java.util.Locale

/** Extra metadata is keyed by stable book/chapter identity; existing v3 records remain compatible. */
data class BookMeta(
    val categories: List<String> = emptyList(),
    val status: String = "待看",
    val read: Set<String> = emptySet(),
    val chapterCount: Int = 0,
    val unread: Int = 0,
    val known: Set<String> = emptySet(),
    /** Historical IDs prevent a transient partial catalog from appearing as a new release later. */
    val seen: Set<String> = emptySet(),
    /** Confirmed newly observed chapters; not the entire unread back-catalog. */
    val updates: Set<String> = emptySet(),
)

internal fun BookMeta.unreadUpdateCount(): Int = (updates - read).size

internal fun catalogObservation(old: BookMeta, keys: Set<String>, trackNew: Boolean): BookMeta {
    val clean = keys.filter { it.isNotBlank() }.toSet()
    // Empty or failed directory reads never replace a last-known valid catalog.
    if (clean.isEmpty()) return old
    val previouslySeen = old.seen + old.known
    val added = if (trackNew && previouslySeen.isNotEmpty()) clean - previouslySeen else emptySet()
    return old.copy(
        known = clean,
        seen = previouslySeen + clean,
        chapterCount = clean.size,
        unread = (clean - old.read).size,
        updates = (old.updates + added) - old.read,
    )
}


internal fun <T> rotateShelfBatch(books: List<T>, cursor: Int, max: Int): List<T> {
    if(books.isEmpty() || max<=0)return emptyList()
    val start=cursor.coerceAtLeast(0)%books.size
    return List(minOf(max,books.size)){books[(start+it)%books.size]}
}

fun chapterKey(chapter: Chapter) = chapter.url.ifBlank { chapter.name }

data class SourceHealth(
    val status: String, val detail: String = "", val ms: Long = 0,
    val fingerprint:String = "", val checkedAt:Long = 0,
    val lastVerifiedAt:Long = 0, val lastCachedAt:Long = 0,
    val stages:List<SourceHealthStage> = emptyList(),
    val attempts:List<SourceHealthAttempt> = emptyList(),
) {
    val tone:SourceHealthTone get()=when(status) {
        "正常" -> SourceHealthTone.Green
        "失败","原生待适配" -> SourceHealthTone.Red
        else -> SourceHealthTone.Yellow
    }
}

/** New, compatible user-imported sources are enabled; preserve existing user choices. */
fun mergeImportedSources(old:List<Provider>,incoming:List<Provider>):List<Provider> {
    val byId=old.associateBy { it.id }.toMutableMap()
    val byRemote=old.groupBy { it.remoteIdentity }
    incoming.distinctBy { it.remoteIdentity }.forEach { p ->
        if(isRetiredPlugin(p)) return@forEach
        val previous=byRemote[p.remoteIdentity]?.firstOrNull()
        // A new variant gets its full fingerprint; old records and their history stay untouched.
        if(previous!=null)return@forEach // preserve rule bytes, health, active state and presentation
        val targetId=allocateSourceLocalId(p,byId)
        val retained=p.copy(active=true,
            stableId=targetId.takeIf { p.validStableSourceId(it) })
        byId[retained.id]=retained
    }
    return byId.values.toList()
}

/** Distinguish content/rule failures from transport errors or an inconclusive search. */
fun sourceFailureStatus(message:String?,explicitContentFailure:Boolean=false):String =
    if (explicitContentFailure || message in setOf("未解析到章节，请检查图源","没有可读图片","响应不是图片")) "失败"
    else "待检查"

fun mergeMigratedMeta(old:BookMeta?,existing:BookMeta?,mappedRead:Set<String>,known:Set<String>):BookMeta {
    val read=mappedRead+existing?.read.orEmpty()
    return (existing ?: old ?: BookMeta()).copy(
        categories=(existing?.categories.orEmpty()+old?.categories.orEmpty()).distinct(),
        read=read,known=known,chapterCount=known.size,unread=(known-read).size,
        seen=existing?.seen.orEmpty()+existing?.known.orEmpty()+known,
        updates=existing?.updates.orEmpty().intersect(known)-read)
}


data class DownloadTask(
    val id: String,
    val book: Book,
    val chapter: Chapter,
    val order: Int,
    val status: String = "等待",
    val completed: Int = 0,
    val total: Int = 0,
    val error: String = "",
    val urls: List<String> = emptyList(),
)

data class ReaderBackup(
    val version: Int = 1,
    val providers: List<Provider> = emptyList(),
    val shelf: List<Book> = emptyList(),
    val history: List<Spot> = emptyList(),
    val marks: List<Spot> = emptyList(),
    val categories: List<String> = emptyList(),
    val metadata: Map<String, BookMeta> = emptyMap(),
    val settings: Map<String, JsonElement> = emptyMap(),
)

internal const val SOURCE_STORAGE_LIMIT = 48_000_000
internal const val BACKUP_STORAGE_LIMIT = 24_000_000

/** Count actual UTF-8 bytes while serializing. A too-large replacement never opens
 * the old file for writing, nor allocates an unbounded buffer. */
internal fun boundedJsonBytes(value:Any,limit:Int):ByteArray {
    val output=java.io.ByteArrayOutputStream()
    val bounded=object:java.io.OutputStream() {
        private var size=0
        private fun checkRoom(n:Int) {
            require(n>=0 && n<=limit-size) { "数据超过 ${limit} 字节上限，请清理数据或分批导出图源" }
            size+=n
        }
        override fun write(b:Int) { checkRoom(1);output.write(b) }
        override fun write(bytes:ByteArray,off:Int,len:Int) { checkRoom(len);output.write(bytes,off,len) }
    }
    OutputStreamWriter(bounded,Charsets.UTF_8).use { gson.toJson(value,it) }
    return output.toByteArray()
}

internal fun verifyBackupBytes(input:java.io.InputStream,expected:ByteArray) {
    val actual=readLimit(input,BACKUP_STORAGE_LIMIT)
    check(expected.contentEquals(actual)) { "备份读回校验失败" }
}

fun writeAtomic(file: AtomicFile, value: Any,limit:Int=SOURCE_STORAGE_LIMIT) {
    writeAtomicBytes(file,boundedJsonBytes(value,limit),limit)
}

internal fun writeAtomicBytes(file:AtomicFile,bytes:ByteArray,limit:Int) {
    require(bytes.size<=limit) { "数据超过 ${limit} 字节上限，请清理数据或分批导出图源" }
    val out = file.startWrite()
    var finished=false
    try {
        out.write(bytes)
        file.finishWrite(out)
        finished=true
        file.openRead().use { input ->
            check(bytes.contentEquals(readLimit(input,limit))) { "文件写入验证失败" }
        }
    } catch (t: Throwable) {
        if(!finished) file.failWrite(out)
        throw t
    }
}

fun validatedProviderRecords(root: JsonArray): List<Provider> = root.map { node ->
    val item=node.asJsonObject
    val rules=item.getAsJsonObject("rules").entrySet().associate { (k,v) ->
        require(v.isJsonPrimitive && v.asJsonPrimitive.isString) { "图源规则格式有误" }
        k to v.asString
    }
    val plain=Provider(rules)
    val stored=item.get("stableId")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
    val p=plain.copy(stableId=stored?.takeIf { plain.validStableSourceId(it) })
    require(p.name.isNotBlank()) { "发现空名称图源" }
    p.copy(active=!isRetiredPlugin(p) && item.get("active")?.asBoolean==true && runCatching { p.canEnable }.getOrDefault(false))
}.distinctBy { it.id }

inline fun <reified T> decodeValue(text: String?, fallback: T): T =
    runCatching {
        if (text.isNullOrBlank()) fallback
        else gson.fromJson<T>(text, object : TypeToken<T>() {}.type) ?: fallback
    }.getOrDefault(fallback)

fun wifiConnected(context: Context): Boolean = runCatching {
    val cm = context.getSystemService(ConnectivityManager::class.java)
    val capabilities = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
    capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
}.getOrDefault(false)

fun safeBookForBackup(book: Book): Boolean =
    !book.local && book.id.isNotBlank() && (book.sid.isNotBlank() || stories.any { it.id == book.id })

fun normalizeBookTitle(title: String): String =
    title.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }

fun validatedBackup(json: String): ReaderBackup {
    val root = JsonParser.parseString(json)
    require(root.isJsonObject) { "无效备份文件" }
    val o = root.asJsonObject
    require(o.get("version")?.asInt == 1) { "不支持的备份版本" }
    require(listOf("providers", "shelf", "history", "marks", "categories").all {
        o.get(it)?.isJsonArray == true
    }) { "备份缺少必要字段" }
    require(o.get("metadata")?.isJsonObject == true && o.get("settings")?.isJsonObject == true) {
        "无效的备份结构"
    }
    // Gson may create a Kotlin object with null/nonconforming values from hostile JSON.
    // Normalize each field explicitly and reject malformed objects before any write.
    val src = validatedProviderRecords(o.getAsJsonArray("providers"))
    val parsed = gson.fromJson(root, ReaderBackup::class.java)
    fun validBook(b: Book): Boolean {
        require(b.id.isNotBlank() && b.title.isNotBlank()) { "漫画记录格式有误" }
        require(b.pages == null || b.pages.all { it.isNotBlank() }) { "画页记录格式有误" }
        if (!safeBookForBackup(b)) return false
        // Restore only remote books or shipped demo assets. No external backup may inject file paths.
        require(b.pages == null || stories.any { it.id == b.id && it.pages == b.pages }) { "备份画页路径不安全" }
        return true
    }
    val books = parsed.shelf.filter(::validBook).distinctBy { it.sid to it.id }
    fun spots(items: List<Spot>) = items.filter { s ->
        validBook(s.book) && s.page >= 0 && s.total >= 0 && s.chapter.name.isNotBlank()
    }
    val cats = parsed.categories.map { it.trim() }.filter { it.isNotBlank() && it.length <= 60 }.distinct().take(100)
    val metadata = parsed.metadata.mapValues { (_, m) ->
        val clean = m.categories.filter { it in cats }.distinct()
        val read = m.read.filter { it.isNotBlank() }.toSet()
        val known = m.known.filter { it.isNotBlank() }.toSet()
        BookMeta(clean, m.status.takeIf { it in listOf("待看","在看","已完结") } ?: "待看",
            read, known.size, (known - read).size, known,
            m.seen.filter { it.isNotBlank() }.toSet() + known,
            (m.updates.filter { it.isNotBlank() }.toSet().intersect(m.seen + known)) - read)
    }
    return ReaderBackup(
        providers=src, shelf=books, history=spots(parsed.history), marks=spots(parsed.marks),
        categories=cats, metadata=metadata, settings=parsed.settings.filterValues { it.isJsonPrimitive }
    )
}

/** Restore only known preference shapes and bounded records; malformed profile JSON cannot crash the next reader. */
fun safeReaderSetting(key:String, value:String):String? = runCatching {
    require(value.length <= 500_000)
    val root=JsonParser.parseString(value)
    when(key) {
        "reader.profile" -> {
            require(root.isJsonObject)
            gson.toJson(gson.fromJson(root,ReaderProfile::class.java).normalized())
        }
        "reader.bookProfiles" -> {
            require(root.isJsonArray)
            val safe=JsonArray()
            for(node in root.asJsonArray.take(1000)) {
                val obj=node.asJsonObject
                val id=obj.get("bookId")?.asString.orEmpty()
                require(id.isNotBlank() && id.length<4096)
                val profile=gson.fromJson(obj.getAsJsonObject("profile"),ReaderProfile::class.java).normalized()
                safe.add(JsonObject().apply { addProperty("bookId",id); add("profile",gson.toJsonTree(profile)) })
            }
            safe.toString()
        }
        "reader.scrolls","reader.ratios" -> {
            require(root.isJsonArray)
            val safe=JsonArray()
            for(node in root.asJsonArray.take(if(key=="reader.scrolls")400 else 750)) {
                val obj=node.asJsonObject
                val id=obj.get("key")?.asString.orEmpty()
                require(id.matches(Regex("[0-9a-f]{64}")))
                safe.add(JsonObject().apply {
                    addProperty("key",id)
                    if(key=="reader.scrolls") {
                        addProperty("page",obj.get("page").asInt.coerceIn(0,1000000))
                        addProperty("offset",obj.get("offset").asInt.coerceIn(0,1000000))
                    } else {
                        val v=obj.get("ratio").asFloat
                        require(v.isFinite()); addProperty("ratio",v.coerceIn(.035f,12f))
                    }
                })
            }
            safe.toString()
        }
        else -> null
    }
}.getOrNull()


/** A generation is always newly created; never truncate the previous verified copy. */
internal fun <T> verifiedBackupGeneration(create:()->T,write:(T)->Unit,verify:(T)->Unit,discard:(T)->Unit):T {
    val new=create()
    try { write(new); verify(new); return new }
    catch(t:Throwable) { runCatching{discard(new)};throw t }
}
