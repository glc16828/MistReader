package cn.mist.reader

import android.graphics.BitmapFactory
import com.google.gson.JsonParser
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi

/** The Activity may be recreated while a noncancellable atomic health write is
 * in flight. Share latest in-process snapshot and one disk lane per process. */
@OptIn(ExperimentalCoroutinesApi::class)
internal object SourceHealthPersistence {
    val writes=Dispatchers.IO.limitedParallelism(1)
    private val snapshots=java.util.concurrent.ConcurrentHashMap<String,Map<String,SourceHealth>>()
    fun get(path:String):Map<String,SourceHealth>?=snapshots[path]
    fun stage(path:String,records:Map<String,SourceHealth>) { snapshots[path]=records }
}

enum class SourceHealthTone { Green, Yellow, Red }

fun sourceTestKeyword(p:Provider):String = sequenceOf("sourceTestKeyword","checkKeyWord","checkKeyword","ruleTestKeyword","testKeyword")
    .map { p[it].trim() }.firstOrNull { it.isNotBlank() && it.length <= 100 && it.none(Char::isISOControl) }.orEmpty()

/** Fully decode a bounded, sampled bitmap instead of trusting a header or MIME type.
 * Oversized images are inconclusive, not incompatible. */
internal fun decodeHealthProbeImage(bytes:ByteArray) {
    val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
    try { BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds) }
    catch(_:OutOfMemoryError){throw IOException("图像内存超过校验限制")}
    val w=bounds.outWidth; val h=bounds.outHeight
    require(w>0 && h>0) { "图片无法解码" }
    if(w>100_000 || h>100_000 || w.toLong()*h>1_000_000_000L) throw IOException("图像尺寸超过校验限制")
    var sample=1
    while ((w.toLong()/sample).coerceAtLeast(1)*(h.toLong()/sample).coerceAtLeast(1)>4_000_000 ||
        maxOf(w,h)/sample>8192) sample*=2
    val options=BitmapFactory.Options().apply { inSampleSize=sample;inPreferredConfig=android.graphics.Bitmap.Config.RGB_565 }
    val bitmap=try { BitmapFactory.decodeByteArray(bytes,0,bytes.size,options) }
        catch(_:OutOfMemoryError){throw IOException("图像内存超过校验限制")}
        ?: error("图片无法解码")
    try { require(bitmap.width>0 && bitmap.height>0) { "图片无法解码" } }
    finally { bitmap.recycle() }
}

internal interface SourceHealthBackend {
    suspend fun search(source:Provider,query:String):List<Book>
    suspend fun discover(source:Provider,feed:DiscoveryFeedRule):List<Book>
    suspend fun catalog(source:Provider,book:Book):Pair<Book,List<Chapter>>
    suspend fun pages(source:Provider,book:Book,chapter:Chapter):List<String>
    suspend fun decode(path:String)
}

private fun transientHealthError(e:Exception):Boolean {
    val message=e.message.orEmpty().lowercase()
    // A throttle, access challenge, bad certificate or locked chapter needs user action /
    // time, not an immediate burst of additional requests.
    if(e is SourceAccessException || listOf("http 401","http 403","http 404","http 410","http 429","captcha",
            "certificate","证书","限流","访问验证","访问受限","授权","登录","超过","验证码").any { it in message }) return false
    return e is IOException || Regex("http 5[0-9]{2}").containsMatchIn(message) ||
        listOf("timeout","timed out","stream was reset","connection reset","unable to resolve host").any { it in message }
}
private fun definiteHealthError(e:Exception):Boolean =
    e !is SourceAccessException && (sourceFailureStatus(e.message)=="失败" ||
        e.message in setOf("图片无法解码","已匹配漫画，但未获取章节","已获取章节，但没有画页"))

/** Source-level grading, rather than one brittle request. Only a decoded sampled bitmap
 * is green; a no-match, limited source or ambiguous transport is yellow; repeated
 * explicit content failures on distinct samples can be red. Never circumvents login. */
internal suspend fun probeSourceHealth(source:Provider, word:String, backend:SourceHealthBackend,
    pause:suspend (Long)->Unit={delay(it)}):SourceHealth {
    val began=System.currentTimeMillis()
    fun health(status:String, detail:String)=SourceHealth(status,detail,System.currentTimeMillis()-began)
    val p=source.copy(active=true)
    if(!p.canEnable) return health("原生待适配",p.enableUnsupportedReason ?: "没有可用声明式入口")
    suspend fun <T> retry(block:suspend ()->T):T {
        try { return block() } catch(e:CancellationException) { throw e }
        catch(e:Exception) { if(!transientHealthError(e))throw e }
        pause(450)
        return block()
    }
    var last="未获取漫画资料"
    var uncertain=false
    val books=linkedMapOf<String,Book>()
    fun collect(rows:List<Book>) {
        rows.take(2).forEach { books.putIfAbsent(it.id,it) }
    }
    suspend fun searchEntries() {
        if(!p.searchUsable)return
        val explicit=word.trim().take(100)
        val terms=if(explicit.isNotBlank())listOf(explicit) else
            (listOf(sourceTestKeyword(p))+listOf("漫画","冒险","恋爱")).filter { it.isNotBlank() }.distinct().take(3)
        for(term in terms) {
            try {
                collect(retry { backend.search(p,term) })
                if(books.isNotEmpty())break
            }catch(e:CancellationException){throw e}
            catch(e:Exception){ uncertain=true;last="搜索：${sourceDiagnostic(e.message)}";break }
        }
    }
    suspend fun discoveryEntries() {
        if(!p.discoveryUsable)return
        for(feed in discoveryFeeds(p).take(2)) {
            try {
                val before=books.size
                collect(retry { backend.discover(p,feed) })
                if(books.size>before)break
            }catch(e:CancellationException){throw e}
            catch(e:Exception){uncertain=true;last="发现：${sourceDiagnostic(e.message)}"}
        }
    }
    searchEntries()
    if(books.isEmpty()) discoveryEntries()
    if(books.isEmpty())return health("待检查",if(uncertain)last else "未找到匹配漫画；更换关键词或发现栏目")
    if(!p.catalogUsable)return health("待检查","漫画资料可用 · ${p.catalogUnsupportedReason ?: "未提供目录能力"}")
    var definite=0
    var chapterCount=0
    val attempted=mutableSetOf<String>()
    suspend fun tryBooks():SourceHealth? {
        for(b in books.values.filter { it.id !in attempted }.take(2)) {
            attempted+=b.id
            val data=try {
                retry { backend.catalog(p,b) }.also { if(it.second.isEmpty())error("已匹配漫画，但未获取章节") }
            }catch(e:CancellationException){throw e}
            catch(e:Exception){
                if(definiteHealthError(e))definite++ else uncertain=true
                last="目录：${sourceDiagnostic(e.message)}";continue
            }
            chapterCount+=data.second.size
            if(!p.readUsable)return health("待检查","漫画与目录可用 · ${p.readUnsupportedReason ?: "未提供画页能力"}")
            for(c in data.second.distinctBy(::chapterKey).take(2)) {
                val pages=try {
                    retry { backend.pages(p,data.first,c) }.also { if(it.isEmpty())error("已获取章节，但没有画页") }
                }catch(e:CancellationException){throw e}
                catch(e:Exception){
                    if(definiteHealthError(e))definite++ else uncertain=true
                    last="画页：${sourceDiagnostic(e.message)}";continue
                }
                var chapterDefinite=true
                for(path in pages.distinct().take(2)) {
                    try {
                        retry { backend.decode(path) }
                        return health("正常","${books.size} 部 · ${data.second.size} 话 · ${pages.size} 页 · 已解码图片")
                    }catch(e:CancellationException){throw e}
                    catch(e:Exception){
                        if(!definiteHealthError(e)){uncertain=true;chapterDefinite=false}
                        last="图片：${sourceDiagnostic(e.message)}"
                    }
                }
                if(chapterDefinite)definite++
            }
        }
        return null
    }
    tryBooks()?.let { return it }
    // A valid search result can point to an unavailable work. Try an independent
    // declared discovery endpoint before judging the entire source.
    if(p.discoveryUsable && p.searchUsable) {
        discoveryEntries()
        tryBooks()?.let { return it }
    }
    val prefix=if(chapterCount>0)"已获取目录；" else "已获取漫画资料；"
    return health(if(definite>=2&&!uncertain)"失败" else "待检查",prefix+last)
}

/** Persist only bounded, recognized diagnostics matching exact rules; stale entries
 * from old imports/other rule versions are not restored. */
internal fun validatedSourceHealth(text:String, providers:List<Provider>):Map<String,SourceHealth> {
    val root=JsonParser.parseString(text)
    require(root.isJsonObject)
    val fingerprints=providers.associate { it.id to stableRulesFingerprint(it.rules) }
    return root.asJsonObject.entrySet().mapNotNull { (id,node) ->
        if(!node.isJsonObject)return@mapNotNull null
        val obj=node.asJsonObject
        fun str(key:String)=obj.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString.orEmpty()
        val fp=str("fingerprint")
        val status=str("status")
        if(fp.isBlank() || fingerprints[id]!=fp || status !in setOf("正常","待检查","失败","原生待适配"))return@mapNotNull null
        val detail=str("detail").filterNot(Char::isISOControl).take(300)
        val checkedAt=runCatching { obj.get("checkedAt").asLong }.getOrDefault(0)
        val ms=runCatching { obj.get("ms").asLong }.getOrDefault(0).coerceAtLeast(0)
        id to SourceHealth(status,detail,ms,fp,checkedAt)
    }.toMap()
}

internal fun matchingSourceHealth(records:Map<String,SourceHealth>,providers:List<Provider>):Map<String,SourceHealth> {
    val exact=providers.associateBy { it.id }
    return records.filter { (id,health) -> exact[id]?.let { stableRulesFingerprint(it.rules)==health.fingerprint }==true }
}
