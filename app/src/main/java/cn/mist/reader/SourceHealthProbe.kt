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

internal val healthStatuses=setOf("正常","待检查","失败","原生待适配","仅预览","需要授权","部分可用","网络异常","暂无匹配")
private val healthLabels=setOf("搜索","发现","目录","画页","图片","样本","校验","阅读")
private val healthOutcomes=setOf("通过","未确认","失败","跳过","重试","部分","需要授权","预览","暂不可达")

/** Preserve historical proof while reporting the most recent live attempt independently.
 * A cache decode is evidence of readability, never a replacement for a live network result. */
internal fun mergeSourceHealth(previous:SourceHealth?,incoming:SourceHealth,now:Long,startedAt:Long):SourceHealth {
    val old=previous?.takeIf { it.fingerprint==incoming.fingerprint }
    val verified=maxOf(old?.lastVerifiedAt ?: 0,if(old?.status=="正常")old.checkedAt else 0,
        if(incoming.status=="正常") now else 0)
    val attempt=SourceHealthAttempt(now,incoming.status,incoming.detail.take(300),incoming.ms,incoming.stages.takeLast(24))
    // A successful reading update may not re-check recommendations. Carry their latest
    // independent verdict forward, rather than losing it after five reader updates.
    val older=old!=null && old.checkedAt>startedAt
    val attempts=((old?.attempts ?: emptyList())+attempt).takeLast(5)
    val priorDiscovery=old?.stages.orEmpty().filter{it.label=="发现"}.ifEmpty {
        old?.attempts.orEmpty().asReversed().firstOrNull{a->a.stages.any{it.label=="发现"}}?.stages.orEmpty().filter{it.label=="发现"}
    }
    val discovery=if(incoming.stages.none{it.label=="发现"})priorDiscovery.takeLast(4) else emptyList()
    val repeated=attempts.asReversed().takeWhile(::deterministicContentAttempt).size
    val adjusted=when {
        incoming.status=="失败" && verified>0 -> incoming.copy(status="待检查",detail=("此前验证可读；"+incoming.detail).take(300))
        incoming.status=="待检查" && repeated>=3 && verified==0L -> incoming.copy(status="失败",detail=("连续 $repeated 次确认解析失败；"+incoming.detail).take(300))
        else -> incoming
    }
    return (if(older)old!! else adjusted.copy(checkedAt=now,stages=discovery+adjusted.stages.takeLast(24-discovery.size))).copy(
        lastVerifiedAt=verified,lastCachedAt=maxOf(old?.lastCachedAt ?: 0,incoming.lastCachedAt),
        attempts=attempts)
}

/** Only explicit failures of content extraction/decoding count, not network errors,
 * unavailable authorization, empty search, or a successfully decoded sample. */
internal fun deterministicContentAttempt(a:SourceHealthAttempt):Boolean {
    if(a.status !in setOf("失败","待检查"))return false
    val content=a.stages.filter{it.label in setOf("目录","画页","图片","阅读","校验")}
    return content.any{it.outcome=="失败"} && content.none{it.outcome in setOf("未确认","暂不可达","需要授权","预览","部分")} &&
        content.none{it.label in setOf("图片","阅读")&&it.outcome=="通过"}
}

internal fun sourceHasVerifiedRecommendation(health:SourceHealth):Boolean {
    val current=health.stages.filter{it.label=="发现"}
    if(current.isNotEmpty())return current.any{it.outcome=="通过"}
    return health.attempts.asReversed().firstOrNull{a->a.stages.any{it.label=="发现"}}
        ?.stages?.any{it.label=="发现"&&it.outcome=="通过"}==true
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
/** Dimensions are evidence, not a verdict about the subject of a manga. A single
 * long strip can be a real chapter, while a tiny/short solitary graphic cannot
 * prove readability. Never infer payment or authorship from an image alone. */
internal data class HealthImageEvidence(val width:Int=0,val height:Int=0) {
    fun isSubstantive(single:Boolean):Boolean {
        if(width==0 || height==0)return !single // old fixture/backend; unknown single is inconclusive
        if(width<120 || height<120)return false
        if(single)return height>=240 && height.toDouble()/width>=1.30
        return true
    }
}
internal fun decodeHealthProbeImage(bytes:ByteArray):HealthImageEvidence {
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
    return HealthImageEvidence(w,h)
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
    suspend fun decodeEvidence(path:String):HealthImageEvidence {
        decode(path)
        return HealthImageEvidence()
    }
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

/** Source-level grading. Green means a decoded substantive sample, not a full
 * series/chapter guarantee. Record declared/actual access limits and partial
 * evidence separately. Failed transport is temporary; explicit repeated content
 * failures can be red only when no readable sample was found. */
internal suspend fun probeSourceHealth(source:Provider, word:String, backend:SourceHealthBackend,
    pause:suspend (Long)->Unit={delay(it)}, preferredBook:Book?=null, timeoutMs:Long=55_000):SourceHealth {
    val began=System.currentTimeMillis()
    val stages=mutableListOf<SourceHealthStage>()
    fun stage(label:String,outcome:String,detail:String) {
        if(stages.size>=24){ val i=stages.indexOfFirst{it.label!="发现"};stages.removeAt(if(i<0)0 else i) }
        stages+=SourceHealthStage(label,outcome,auditText(detail,150))
    }
    fun health(status:String, detail:String)=SourceHealth(status,auditText(detail,300),System.currentTimeMillis()-began,stages=stages.toList())
    val p=source.copy(active=true)
    if(!p.canEnable)return health("原生待适配",p.enableUnsupportedReason ?: "没有可用声明式入口")
    val declaredPreview=sourceDeclaredPreview(p)
    var currentStage="校验"
    var last="未获取漫画资料"
    var uncertain=false
    var access=false
    var networkIssue=false
    var decodedSuspect=false
    var decodedSubstantive=0
    var decodedPartial=false
    var chapterCount=0
    var maxPages=0
    val books=linkedMapOf<String,Book>()
    fun collect(rows:List<Book>) { rows.take(2).forEach { books.putIfAbsent(it.id,it) } }
    fun failure(label:String,e:Exception) {
        val diagnostic=sourceDiagnostic(e.message)
        val restricted=e is SourceAccessException
        val net=diagnostic in setOf("HTTPS 证书验证失败","连接超时","域名无法解析","网站请求限流","网站服务异常","网络连接中断","网络不可达")
        if(restricted)access=true
        if(net) networkIssue=true
        val outcome=when{
            restricted->"需要授权"
            net->"暂不可达"
            definiteHealthError(e)->"失败"
            else->"未确认"
        }
        stage(label,outcome,diagnostic)
        last="$label：$diagnostic"
    }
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
    suspend fun searchEntries() {
        if(!p.searchUsable){stage("搜索","跳过","未声明搜索能力");return}
        val explicit=word.trim().take(100)
        val terms=if(explicit.isNotBlank())listOf(explicit) else
            (listOf(sourceTestKeyword(p))+listOf("漫画","冒险","恋爱")).filter{it.isNotBlank()}.distinct().take(3)
        for(term in terms) {
            try {
                val rows=retry("搜索"){backend.search(p,term)}.mapNotNull(::normalizedComicBook)
                    .filter{it.sid==p.id && it.url.isNotBlank()}
                collect(rows)
                stage("搜索",if(rows.isNotEmpty())"通过" else "未确认","找到 ${rows.size} 部")
                if(rows.isNotEmpty())break
            }catch(e:CancellationException){throw e}
            catch(e:Exception){ uncertain=true;failure("搜索",e);break }
        }
    }
    suspend fun discoveryEntries() {
        if(!p.discoveryUsable){stage("发现","跳过","未声明推荐能力");return}
        for(feed in discoveryFeeds(p).take(2)) {
            try {
                val rows=retry("发现"){backend.discover(p,feed)}.mapNotNull(::normalizedComicBook)
                    .filter{it.sid==p.id && it.url.isNotBlank()}
                collect(rows)
                val valid=rows.distinctBy{it.url}
                val defaultCount=if(homeSafeSource(p)&&homeSafeSectionLabel(feed.title))valid.count(::homeSafeNormalizedBook)else 0
                stage("发现",if(valid.isNotEmpty())"通过" else "未确认","获取 ${valid.size} 部有效漫画 · 有封面 ${valid.count{it.cover.isNotBlank()}} 部 · 默认可展示 $defaultCount 部")
                // Discovery evidence is independent of the home display preference.
                // Try another declared feed if this sample had no default cards.
                if(defaultCount>0)break
            }catch(e:CancellationException){throw e}
            catch(e:Exception){uncertain=true;failure("发现",e)}
        }
    }
    var definite=0
    val attempted=mutableSetOf<String>()
    suspend fun tryBooks() {
        for(b in books.values.filter { it.id !in attempted }.take(3)) {
            attempted+=b.id
            val data=try {
                retry("目录"){backend.catalog(p,b)}.also { if(it.second.isEmpty())error("已匹配漫画，但未获取章节") }
            }catch(e:CancellationException){throw e}
            catch(e:Exception){
                if(definiteHealthError(e))definite++ else uncertain=true
                failure("目录",e);continue
            }
            chapterCount+=data.second.size
            stage("目录","通过","获取 ${data.second.size} 话；目录完整性未确认")
            if(!p.readUsable){stage("画页","跳过","未声明画页能力");return}
            for(c in data.second.distinctBy(::chapterKey).take(2)) {
                val pages=try {
                    retry("画页"){backend.pages(p,data.first,c)}.also { if(it.isEmpty())error("已获取章节，但没有画页") }
                }catch(e:CancellationException){throw e}
                catch(e:Exception){
                    if(definiteHealthError(e))definite++ else uncertain=true
                    failure("画页",e);continue
                }
                val unique=pages.distinct()
                maxPages=maxOf(maxPages,unique.size)
                stage("画页","通过","获取 ${unique.size} 个不同画页地址；内容完整性未确认")
                var chapterDefinite=true
                var valid=0
                var failures=0
                val samples=unique.take(2)
                for(path in samples) {
                    try {
                        val image=retry("图片"){backend.decodeEvidence(path)}
                        val dimensions=if(image.width>0&&image.height>0)" · ${image.width}×${image.height}" else ""
                        if(image.isSubstantive(unique.size==1)){
                            valid++
                            decodedSubstantive++
                            stage("图片","通过","样本图片已解码$dimensions")
                        }else{
                            decodedSuspect=true
                            chapterDefinite=false
                            stage("图片","部分","已解码$dimensions；短图或占位提示无法确认正文")
                        }
                    }catch(e:CancellationException){throw e}
                    catch(e:Exception){
                        failures++
                        if(!definiteHealthError(e)){uncertain=true;chapterDefinite=false}
                        failure("图片",e)
                    }
                }
                if(valid>0){
                    decodedPartial=failures>0 || valid<samples.size
                    // Stop at the first substantive chapter sample; do not
                    // repeatedly fetch paid or locked chapters to test access.
                    return
                }
                if(chapterDefinite)definite++
                if(access)break
            }
            if(access&&!decodedSuspect)break
        }
    }
    fun summary():SourceHealth {
        val count="${books.size} 部 · $chapterCount 话 · $maxPages 个画页地址"
        return when {
            declaredPreview->{
                stage("画页","预览","图源明确标为网页预览；不是完整阅读")
                health("仅预览","$count · 仅预览，完整章节未验证")
            }
            decodedSubstantive>0 && (access || decodedPartial || decodedSuspect)->
                health("部分可用","$count · 已解码 $decodedSubstantive 张正文样本；部分图片或章节未确认/需授权")
            decodedSubstantive>0->
                health("正常","$count · 已解码 $decodedSubstantive 张正文样本（完整性未确认）")
            access->health("需要授权","$count · 本次章节需要官方授权，未尝试绕过")
            decodedSuspect->health("部分可用","$count · 已解码短图/提示图，正文未确认")
            books.isEmpty()->health(if(networkIssue)"网络异常" else if(uncertain)"待检查" else "暂无匹配",
                if(uncertain)last else "未找到匹配漫画；更换关键词或发现栏目")
            !p.catalogUsable->health("部分可用","漫画资料可用 · ${p.catalogUnsupportedReason ?: "未提供目录能力"}")
            !p.readUsable->health("部分可用","漫画与目录可用 · ${p.readUnsupportedReason ?: "未提供画页能力"}")
            else->{
                val prefix=if(chapterCount>0)"已获取目录；" else "已获取漫画资料；"
                health(if(definite>=2&&!uncertain)"失败" else if(networkIssue)"网络异常" else "待检查",prefix+last)
            }
        }
    }
    val result=withTimeoutOrNull(timeoutMs.coerceAtLeast(1)){
        if(word.isBlank() && preferredBook?.sid==p.id && preferredBook.url.isNotBlank() && p.catalogUsable){
            books[preferredBook.id]=preferredBook
            stage("样本","通过","复测本源阅读记录")
        }
        // Check both dimensions independently, even when search found a book.
        searchEntries()
        discoveryEntries()
        if(books.isNotEmpty()&&p.catalogUsable)tryBooks()
        else if(books.isNotEmpty())stage("目录","跳过","未声明目录能力")
        summary()
    }
    return result ?: run {
        stage(currentStage,"未确认","单源校验达到时间上限")
        if(decodedSubstantive>0 || decodedSuspect || access || declaredPreview) summary()
        else health("网络异常","$currentStage：校验总时间超时，可手动重试")
    }
}

/** Persist only bounded, recognized diagnostics matching exact rules; stale entries
 * from old imports/other rule versions are not restored. */
internal fun validatedSourceHealth(text:String, providers:List<Provider>):Map<String,SourceHealth> {
    val root=JsonParser.parseString(text)
    require(root.isJsonObject)
    val fingerprints=providers.associate { it.id to effectiveSourceFingerprint(it.rules) }
    return root.asJsonObject.entrySet().mapNotNull { (id,node) ->
        if(!node.isJsonObject)return@mapNotNull null
        val obj=node.asJsonObject
        fun str(key:String)=obj.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString.orEmpty()
        val fp=str("fingerprint")
        val status=str("status")
        if(fp.isBlank() || fingerprints[id]!=fp || status !in healthStatuses)return@mapNotNull null
        validatedHealthNode(obj,fp)?.let{id to it}
    }.toMap()
}

/** Shared defensive decoder for live and archived entries. Legacy records
 * remain readable; archived snapshots do not carry rule fingerprints. */
internal fun validatedHealthNode(obj:com.google.gson.JsonObject,fingerprint:String):SourceHealth? {
    fun str(key:String)=obj.get(key)?.takeIf{it.isJsonPrimitive&&it.asJsonPrimitive.isString}?.asString.orEmpty()
    fun long(key:String)=runCatching{obj.get(key).asLong}.getOrDefault(0).coerceAtLeast(0)
    val status=str("status")
    if(status !in healthStatuses)return null
    fun stages(node:com.google.gson.JsonElement?):List<SourceHealthStage> =
        node?.takeIf{it.isJsonArray}?.asJsonArray?.toList()?.takeLast(24)?.mapNotNull { item ->
            runCatching{
                val row=item.asJsonObject
                val label=row.get("label").asString
                val outcome=row.get("outcome").asString
                if(label !in healthLabels || outcome !in healthOutcomes)null
                else SourceHealthStage(label,outcome,auditText(row.get("detail").asString,150))
            }.getOrNull()
        }.orEmpty()
    val attempts=obj.get("attempts")?.takeIf{it.isJsonArray}?.asJsonArray?.toList()?.takeLast(5)?.mapNotNull { row ->
        runCatching{
            val a=row.asJsonObject
            val st=a.get("status").asString
            if(st !in healthStatuses)null else SourceHealthAttempt(a.get("time").asLong.coerceAtLeast(0),st,
                auditText(a.get("detail").asString,300),a.get("ms").asLong.coerceAtLeast(0),stages(a.get("stages")))
        }.getOrNull()
    }.orEmpty()
    return SourceHealth(status,auditText(str("detail"),300),long("ms"),fingerprint,long("checkedAt"),
        long("lastVerifiedAt"),long("lastCachedAt"),stages(obj.get("stages")),attempts)
}

internal fun matchingSourceHealth(records:Map<String,SourceHealth>,providers:List<Provider>):Map<String,SourceHealth> {
    val exact=providers.associateBy { it.id }
    return records.filter { (id,health) -> exact[id]?.let { effectiveSourceFingerprint(it.rules)==health.fingerprint }==true }
}

/** Old releases treated any decoded bitmap as green, including pay notices.
 * Keep historical timestamps but ask for a new check before advertising them
 * as正文. Declared preview adapters stay yellow even if they used to be green. */
internal fun upgradeSourceHealthEvidence(records:Map<String,SourceHealth>,providers:List<Provider>):Map<String,SourceHealth> {
    val byId=providers.associateBy{it.id}
    return records.mapValues{(id,h)->
        val provider=byId[id]
        when{
            h.status=="正常"&&provider!=null&&sourceDeclaredPreview(provider)->
                h.copy(status="仅预览",detail="旧版曾解码图片；图源声明仅网页预览，完整性未确认")
            h.status=="正常"&&!h.detail.contains("完整性未确认")->
                h.copy(status="待检查",detail="旧版曾解码图片；尚未按新版正文样本规则复核")
            else->h
        }
    }
}
