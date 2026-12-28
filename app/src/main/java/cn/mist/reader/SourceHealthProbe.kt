package cn.mist.reader

import android.graphics.BitmapFactory
import com.google.gson.JsonParser
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.FutureTask
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** The Activity may be recreated while a noncancellable atomic health write is
 * in flight. Share latest in-process snapshot and one disk lane per process. */
@OptIn(ExperimentalCoroutinesApi::class)
internal object SourceHealthPersistence {
    val writes=Dispatchers.IO.limitedParallelism(1)
    private val snapshots=java.util.concurrent.ConcurrentHashMap<String,Map<String,SourceHealth>>()
    fun get(path:String):Map<String,SourceHealth>?=snapshots[path]
    fun stage(path:String,records:Map<String,SourceHealth>) { snapshots[path]=records }
}

enum class SourceHealthTone { Gray, Green, Yellow, Red }

data class SourceHealthStage(val label:String,val outcome:String,val detail:String)
data class SourceHealthAttempt(val time:Long,val status:String,val detail:String,val ms:Long,val stages:List<SourceHealthStage>)

private val healthStatuses=setOf("正常","待检查","失败","原生待适配")
private val healthLabels=setOf("搜索","发现","目录","画页","图片","样本","校验","阅读")
private val healthOutcomes=setOf("通过","未确认","失败","跳过","重试")

/** Preserve historical proof while reporting the most recent live attempt independently.
 * A cache decode is evidence of readability, never a replacement for a live network result. */
internal fun mergeSourceHealth(previous:SourceHealth?,incoming:SourceHealth,now:Long,startedAt:Long):SourceHealth {
    val old=previous?.takeIf { it.fingerprint==incoming.fingerprint }
    val verified=maxOf(old?.lastVerifiedAt ?: 0,if(old?.status=="正常")old.checkedAt else 0,
        if(incoming.status=="正常") now else 0)
    val attempt=SourceHealthAttempt(now,incoming.status,incoming.detail.take(300),incoming.ms,incoming.stages.takeLast(24))
    val older=old!=null && old.checkedAt>startedAt
    return (if(older)old!! else incoming.copy(checkedAt=now)).copy(
        lastVerifiedAt=verified,lastCachedAt=maxOf(old?.lastCachedAt ?: 0,incoming.lastCachedAt),
        attempts=((old?.attempts ?: emptyList())+attempt).takeLast(5))
}

internal fun mergeCachedSourceHealth(previous:SourceHealth?,fingerprint:String,now:Long):SourceHealth {
    val old=previous?.takeIf { it.fingerprint==fingerprint }
    return (old ?: SourceHealth("待检查","已实际解码缓存图片，尚未联网校验",fingerprint=fingerprint))
        .copy(lastCachedAt=now)
}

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

/** The callback returns immediately to the coroutine, even if a blocking DNS or
 * server call has not yet unwound. On timeout cancel every registered OkHttp call,
 * interrupt the worker, and remove queued jobs. A bounded pool prevents thread growth. */
private val sourceHealthPool=ThreadPoolExecutor(4,4,30L,TimeUnit.SECONDS,ArrayBlockingQueue(16),
    { r->Thread(r,"mist-source-probe").apply{isDaemon=true} })

internal suspend fun <T> boundedSourceHealthIO(operation:()->T):T = suspendCancellableCoroutine { cont ->
    val lock=Any()
    val calls=mutableListOf<okhttp3.Call>()
    val task=FutureTask<Unit> {
        try {
            val value=Network.trackCalls({call->
                synchronized(lock){if(cont.isActive)calls+=call else call.cancel()}
            },operation)
            if(cont.isActive)cont.resumeWith(Result.success(value))
        }catch(t:Throwable){if(cont.isActive)cont.resumeWith(Result.failure(t))}
    }
    cont.invokeOnCancellation {
        synchronized(lock){calls.forEach{it.cancel()}}
        task.cancel(true)
        sourceHealthPool.remove(task)
    }
    if(cont.isActive)try{sourceHealthPool.execute(task)}
    catch(e:java.util.concurrent.RejectedExecutionException){if(cont.isActive)cont.resumeWith(Result.failure(IOException("校验任务暂时繁忙",e)))}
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
    pause:suspend (Long)->Unit={delay(it)}, preferredBook:Book?=null, timeoutMs:Long=55_000):SourceHealth {
    val began=System.currentTimeMillis()
    val stages=mutableListOf<SourceHealthStage>()
    fun stage(label:String,outcome:String,detail:String) {
        if(stages.size>=24)stages.removeAt(0)
        stages+=SourceHealthStage(label,outcome,detail.take(150))
    }
    fun health(status:String, detail:String)=SourceHealth(status,detail,System.currentTimeMillis()-began,stages=stages.toList())
    val p=source.copy(active=true)
    if(!p.canEnable)return health("原生待适配",p.enableUnsupportedReason ?: "没有可用声明式入口")
    var currentStage="校验"
    suspend fun <T> retry(label:String,block:suspend ()->T):T {
        currentStage=label
        try { return block() } catch(e:CancellationException) { throw e }
        catch(e:Exception) {
            if(!transientHealthError(e))throw e
            stage(label,"重试",sourceDiagnostic(e.message))
        }
        pause(450)
        return block()
    }
    var last="未获取漫画资料"
    var uncertain=false
    val books=linkedMapOf<String,Book>()
    fun collect(rows:List<Book>) {
        rows.take(2).forEach { books.putIfAbsent(it.id,it) }
    }
    fun failure(label:String,e:Exception) {
        stage(label,if(definiteHealthError(e))"失败" else "未确认",sourceDiagnostic(e.message))
    }
    suspend fun searchEntries() {
        if(!p.searchUsable){stage("搜索","跳过","未声明搜索能力");return}
        val explicit=word.trim().take(100)
        val terms=if(explicit.isNotBlank())listOf(explicit) else
            (listOf(sourceTestKeyword(p))+listOf("漫画","冒险","恋爱")).filter{it.isNotBlank()}.distinct().take(3)
        for(term in terms) {
            try {
                val rows=retry("搜索"){backend.search(p,term)}
                collect(rows)
                stage("搜索",if(rows.isNotEmpty())"通过" else "未确认","找到 ${rows.size} 部")
                if(rows.isNotEmpty())break
            }catch(e:CancellationException){throw e}
            catch(e:Exception){ uncertain=true;last="搜索：${sourceDiagnostic(e.message)}";failure("搜索",e);break }
        }
    }
    suspend fun discoveryEntries() {
        if(!p.discoveryUsable){stage("发现","跳过","未声明发现能力");return}
        for(feed in discoveryFeeds(p).take(2)) {
            try {
                val before=books.size
                val rows=retry("发现"){backend.discover(p,feed)}
                collect(rows)
                stage("发现",if(rows.isNotEmpty())"通过" else "未确认","获取 ${rows.size} 部")
                if(books.size>before)break
            }catch(e:CancellationException){throw e}
            catch(e:Exception){uncertain=true;last="发现：${sourceDiagnostic(e.message)}";failure("发现",e)}
        }
    }
    var definite=0
    var chapterCount=0
    val attempted=mutableSetOf<String>()
    suspend fun tryBooks():SourceHealth? {
        for(b in books.values.filter { it.id !in attempted }.take(2)) {
            attempted+=b.id
            val data=try {
                retry("目录"){backend.catalog(p,b)}.also { if(it.second.isEmpty())error("已匹配漫画，但未获取章节") }
            }catch(e:CancellationException){throw e}
            catch(e:Exception){
                if(definiteHealthError(e))definite++ else uncertain=true
                failure("目录",e);last="目录：${sourceDiagnostic(e.message)}";continue
            }
            chapterCount+=data.second.size
            stage("目录","通过","获取 ${data.second.size} 话")
            if(!p.readUsable){stage("画页","跳过","未声明画页能力");return health("待检查","漫画与目录可用 · ${p.readUnsupportedReason ?: "未提供画页能力"}")}
            for(c in data.second.distinctBy(::chapterKey).take(2)) {
                val pages=try {
                    retry("画页"){backend.pages(p,data.first,c)}.also { if(it.isEmpty())error("已获取章节，但没有画页") }
                }catch(e:CancellationException){throw e}
                catch(e:Exception){
                    if(definiteHealthError(e))definite++ else uncertain=true
                    failure("画页",e);last="画页：${sourceDiagnostic(e.message)}";continue
                }
                stage("画页","通过","获取 ${pages.size} 页")
                var chapterDefinite=true
                for(path in pages.distinct().take(2)) {
                    try {
                        retry("图片"){backend.decode(path)}
                        stage("图片","通过","实际解码成功")
                        return health("正常","${books.size} 部 · ${data.second.size} 话 · ${pages.size} 页 · 已解码图片")
                    }catch(e:CancellationException){throw e}
                    catch(e:Exception){
                        if(!definiteHealthError(e)){uncertain=true;chapterDefinite=false}
                        failure("图片",e);last="图片：${sourceDiagnostic(e.message)}"
                    }
                }
                if(chapterDefinite)definite++
            }
        }
        return null
    }
    val result=withTimeoutOrNull(timeoutMs.coerceAtLeast(1)){
        if(word.isBlank() && preferredBook?.sid==p.id && preferredBook.url.isNotBlank() && p.catalogUsable){
            books[preferredBook.id]=preferredBook
            stage("样本","通过","复测本源阅读记录")
            tryBooks()?.let{return@withTimeoutOrNull it}
        }
        searchEntries()
        if(books.values.none{it.id !in attempted})discoveryEntries()
        if(books.isEmpty())return@withTimeoutOrNull health("待检查",if(uncertain)last else "未找到匹配漫画；更换关键词或发现栏目")
        if(!p.catalogUsable){stage("目录","跳过","未声明目录能力");return@withTimeoutOrNull health("待检查","漫画资料可用 · ${p.catalogUnsupportedReason ?: "未提供目录能力"}")}
        tryBooks()?.let{return@withTimeoutOrNull it}
        if(p.discoveryUsable&&p.searchUsable) {
            discoveryEntries()
            tryBooks()?.let{return@withTimeoutOrNull it}
        }
        val prefix=if(chapterCount>0)"已获取目录；" else "已获取漫画资料；"
        health(if(definite>=2&&!uncertain)"失败" else "待检查",prefix+last)
    }
    return result ?: run {
        stage(currentStage,"未确认","单源校验达到时间上限")
        health("待检查","$currentStage：校验总时间超时，可手动重试")
    }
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
        fun long(key:String)=runCatching{obj.get(key).asLong}.getOrDefault(0).coerceAtLeast(0)
        fun stages(node:com.google.gson.JsonElement?):List<SourceHealthStage> =
            node?.takeIf{it.isJsonArray}?.asJsonArray?.toList()?.takeLast(24)?.mapNotNull { item ->
                runCatching{
                    val row=item.asJsonObject
                    val label=row.get("label").asString
                    val outcome=row.get("outcome").asString
                    if(label !in healthLabels || outcome !in healthOutcomes)null
                    else SourceHealthStage(label,outcome,row.get("detail").asString.filterNot(Char::isISOControl).take(150))
                }.getOrNull()
            }.orEmpty()
        val attempts=obj.get("attempts")?.takeIf{it.isJsonArray}?.asJsonArray?.toList()?.takeLast(5)?.mapNotNull { row ->
            runCatching{
                val a=row.asJsonObject
                val st=a.get("status").asString
                if(st !in healthStatuses)null else SourceHealthAttempt(a.get("time").asLong.coerceAtLeast(0),st,
                    a.get("detail").asString.filterNot(Char::isISOControl).take(300),
                    a.get("ms").asLong.coerceAtLeast(0),stages(a.get("stages")))
            }.getOrNull()
        }.orEmpty()
        id to SourceHealth(status,detail,ms,fp,checkedAt,long("lastVerifiedAt"),long("lastCachedAt"),stages(obj.get("stages")),attempts)
    }.toMap()
}

internal fun matchingSourceHealth(records:Map<String,SourceHealth>,providers:List<Provider>):Map<String,SourceHealth> {
    val exact=providers.associateBy { it.id }
    return records.filter { (id,health) -> exact[id]?.let { stableRulesFingerprint(it.rules)==health.fingerprint }==true }
}
