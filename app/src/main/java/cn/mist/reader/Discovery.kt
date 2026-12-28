package cn.mist.reader

import androidx.compose.runtime.*
import kotlinx.coroutines.*

private const val DISCOVERY_BATCH = 12
private const val DISCOVERY_VISIBLE_LIMIT = 72
private const val DISCOVERY_RESULT_LIMIT = 24
private const val DISCOVERY_WORKERS = 3
private const val DISCOVERY_TTL = 20 * 60 * 1000L
private const val DISCOVERY_ERROR_TTL = 2 * 60 * 1000L

internal data class DiscoveryTask(val provider: Provider, val rule: DiscoveryFeedRule?) {
    val id: String = rule?.id ?: stableRulesFingerprint(mapOf("fallback" to provider.id))
    fun section() = DiscoverySection(id, provider.id, provider.name,
        rule?.title ?: "搜索发现 · 漫画", rule?.kind ?: DiscoveryKind.Other, searchFallback = rule == null)
}

internal data class DiscoveryPlan(val tasks: List<DiscoveryTask>, val capableSources: Int, val totalSections: Int)

/** Only enabled, compatible sources are supplied by Library. Each source has a fair chance
 * to contribute before we fill another slot from the same source. Explicit recommended
 * sections come first, and any search fallback is labelled separately from site data. */
internal suspend fun buildDiscoveryPlan(enabled: List<Provider>): DiscoveryPlan {
    val sourceGroups=mutableListOf<List<DiscoveryTask>>()
    for(p in enabled) {
        currentCoroutineContext().ensureActive()
        if(!p.active) continue
        val rules=discoveryFeeds(p)
        if(rules.isNotEmpty()) sourceGroups+=rules.sortedBy { if(it.kind==DiscoveryKind.Recommendation) 0 else 1 }
            .map { DiscoveryTask(p,it) }
    }
    val explicitRec=sourceGroups.any { group->group.any { it.rule?.kind==DiscoveryKind.Recommendation } }
    val fallback=if(!explicitRec) enabled.filter { it.active }.take(3).map { DiscoveryTask(it,null) } else emptyList()
    val total=sourceGroups.sumOf { it.size } + fallback.size
    val plan=mutableListOf<DiscoveryTask>()
    val plannedIds=mutableSetOf<String>()
    fun add(task:DiscoveryTask):Boolean {
        if(plan.size>=DISCOVERY_VISIBLE_LIMIT || !plannedIds.add(task.id))return false
        plan+=task;return true
    }
    // Keep recommendations at the start, but reserve first-batch slots for real rank,
    // category, update and other entries. Hundreds of recommendation sources must not
    // crowd out every other type before the global cap is reached.
    fun reserve(kind:DiscoveryKind,limit:Int) {
        var count=0
        for(group in sourceGroups) {
            if(count>=limit)break
            val task=group.firstOrNull { it.rule?.kind==kind && it.id !in plannedIds } ?: continue
            if(add(task))count++
        }
        // If only one source exposes this type, its additional named sections can fill
        // the unused reserved slots without preventing other types from appearing.
        if(count<limit)for(group in sourceGroups)for(task in group) {
            if(count>=limit) break
            if(task.rule?.kind==kind && add(task))count++
        }
    }
    reserve(DiscoveryKind.Recommendation,4)
    for(task in fallback)add(task)
    reserve(DiscoveryKind.Ranking,3)
    reserve(DiscoveryKind.Category,3)
    reserve(DiscoveryKind.Updates,1)
    reserve(DiscoveryKind.Other,1)
    for(i in 0 until (sourceGroups.maxOfOrNull { it.size } ?: 0)) {
        for(group in sourceGroups) {
            if(plan.size>=DISCOVERY_VISIBLE_LIMIT)break
            group.getOrNull(i)?.let(::add)
        }
        if(plan.size>=DISCOVERY_VISIBLE_LIMIT)break
    }
    return DiscoveryPlan(plan,sourceGroups.size,total)
}


// The source tab is independent of Home: recommendation work only starts when Home is visible.
internal const val HOME_RECOMMENDATION_TARGET = 4
internal const val HOME_REQUEST_LIMIT = 16
internal const val HOME_EXPLICIT_LIMIT = 8
internal const val HOME_BOOK_LIMIT = 12
internal const val HOME_CACHE_ENTRIES = 12
internal const val HOME_CACHE_MAX_AGE = 48 * 60 * 60 * 1000L
private const val HOME_CACHE_FRESH = 30 * 60 * 1000L
private const val HOME_FAILURE_COOLDOWN = 3 * 60 * 1000L
private const val HOME_HARD_FAILURE_COOLDOWN = 30 * 60 * 1000L
private const val HOME_REFRESH_INTERVAL = 15 * 1000L
private const val HOME_REQUEST_TIMEOUT = 12 * 1000L

/** Return localized transport diagnostics without echoing raw server URLs, credentials or stack traces. */
internal fun sourceDiagnostic(message: String?): String {
    val text = message.orEmpty()
    val lower = text.lowercase()
    return when {
        "certificate" in lower || "certpath" in lower || "chain validation" in lower ||
            "sslhandshake" in lower || "pkix" in lower || "trust anchor" in lower || "hostname" in lower && "verified" in lower ->
            "HTTPS 证书验证失败"
        "timed out" in lower || "timeout" in lower -> "连接超时"
        "unable to resolve host" in lower || "unknownhost" in lower || "no address associated" in lower ->
            "域名无法解析"
        "http 403" in lower || "http 401" in lower -> "网站拒绝访问"
        "http 429" in lower -> "网站请求限流"
        "http 404" in lower || "http 410" in lower -> "网页不存在"
        Regex("http 5[0-9]{2}").containsMatchIn(lower) -> "网站服务异常"
        "stream was reset" in lower || "protocol_error" in lower || "connection reset" in lower ||
            "unexpected end" in lower || "broken pipe" in lower -> "网络连接中断"
        "failed to connect" in lower || "connection refused" in lower || "network is unreachable" in lower ->
            "网络不可达"
        // Locally generated rule messages are short CJK strings. Do not reflect arbitrary response
        // bodies or addresses in a diagnostic displayed in the management list.
        text.length in 1..120 && text.any { it in '一'..'鿿' } &&
            !text.contains("://") && !text.contains("www.") -> text
        else -> "请求或解析失败"
    }
}

/** Suppress explicitly marked adult sources/works from the default public-facing feed.
 * This is metadata filtering, not image classification or an age-rating guarantee. */
private val adultLabel=Regex("""(?i)18\s*\+|r[ -]?18|nsfw|hentai|adult[ -]?manga|成人|色情|污漫|色漫|限制级|限制級|十八禁|🔞|成人向""")
private fun normalizedMetadata(value:String)=java.text.Normalizer.normalize(value,java.text.Normalizer.Form.NFKC)
internal fun homeSafeSource(p:Provider):Boolean = !adultLabel.containsMatchIn(normalizedMetadata(
    listOf(p.name,p["bookSourceGroup"],p["bookSourceType"],p["sourceRemark"]).joinToString(" ")))
private fun homeSafeBook(book:Book):Boolean =
    book.title.isNotBlank() && book.url.isNotBlank() && book.sid.isNotBlank() && book.id !in setOf("s0","s1","s2") &&
        !adultLabel.containsMatchIn(normalizedMetadata(listOf(book.title,book.source,book.intro).joinToString(" ")))

internal data class HomeFeedBook(val key:String, val book:Book, val alternatives:List<Book>, val kind:DiscoveryKind)
private fun canonicalWorkField(s:String)=normalizedMetadata(s).trim().replace(Regex("""\s+""")," ").lowercase(java.util.Locale.ROOT)
private fun exactWorkKey(book:Book):String? {
    val title=canonicalWorkField(book.title)
    val author=canonicalWorkField(book.author)
    return if(title.isNotBlank() && author.isNotBlank() && author !in setOf("未知","佚名","unknown","匿名","-","无","n/a"))
        stableRulesFingerprint(mapOf("title" to title,"author" to author)) else null
}
private fun kindPriority(kind:DiscoveryKind)=when(kind){
    DiscoveryKind.Recommendation->0
    DiscoveryKind.Ranking->1
    DiscoveryKind.Updates->2
    else->3
}

/** Stable, conservative identity. Same URL is a duplicate; cross-source works merge
 * only when nonempty normalized title AND author agree. No fuzzy same-title matching. */
internal fun aggregateHomeBooks(sections:List<DiscoverySection>):List<HomeFeedBook>{
    data class Cluster(val key:String,val books:MutableList<Book>,var kind:DiscoveryKind)
    val byWork=mutableMapOf<String,Cluster>()
    val byUrl=mutableMapOf<Pair<String,String>,Cluster>()
    val ordered=mutableListOf<Cluster>()
    for(section in sections) {
        if(section.loading || section.error!=null || section.searchFallback || adultLabel.containsMatchIn(normalizedMetadata(section.title)))continue
        for(book in section.books) {
            if(book.sid!=section.providerId || !homeSafeBook(book))continue
            val urlKey=book.sid to book.url
            val workKey=exactWorkKey(book)
            val existing=byUrl[urlKey] ?: workKey?.let{byWork[it]}
            val group=existing ?: Cluster(workKey ?: stableRulesFingerprint(mapOf("sid" to book.sid,"url" to book.url)),
                mutableListOf(),section.kind).also{ordered+=it}
            // Preserve the first real representative, prefer an actual cover if it was absent.
            val previous=group.books.indexOfFirst{it.sid==book.sid && it.url==book.url}
            if(previous<0)group.books+=book
            else if(group.books[previous].cover.isBlank()&&book.cover.isNotBlank())group.books[previous]=book
            byUrl[urlKey]=group
            workKey?.let{byWork.putIfAbsent(it,group)}
            if(kindPriority(section.kind)<kindPriority(group.kind))group.kind=section.kind
        }
    }
    return ordered.mapNotNull{group->
        val primary=group.books.firstOrNull{it.cover.isNotBlank()} ?: group.books.firstOrNull() ?: return@mapNotNull null
        HomeFeedBook(group.key,primary,group.books.filter{it.sid!=primary.sid||it.url!=primary.url},group.kind)
    }
}

internal data class RecommendationCacheEntry(
    val fingerprint: String,
    val section: DiscoverySection,
)

/** Old 3.4 keyword-search snapshots are deliberately invalidated. */
internal fun decodeRecommendationCache(raw: String): List<RecommendationCacheEntry> {
    if (raw.length > 800_000) return emptyList()
    return runCatching {
        val parsed = com.google.gson.Gson().fromJson(raw,
            Array<RecommendationCacheEntry>::class.java).orEmpty()
        parsed.filter { row ->
            runCatching { row.fingerprint.length == 64 && row.section.books.isNotEmpty() &&
                row.section.books.size <= HOME_BOOK_LIMIT && row.section.books.all(::homeSafeBook) && row.section.providerId.isNotBlank() &&
                !row.section.searchFallback && row.section.title.isNotBlank() && row.section.kind in DiscoveryKind.entries }.getOrDefault(false)
        }.take(HOME_CACHE_ENTRIES)
    }.getOrDefault(emptyList())
}

internal fun encodeRecommendationCache(entries: List<RecommendationCacheEntry>): String {
    val accepted=entries.filter{!it.section.searchFallback}.take(HOME_CACHE_ENTRIES).map { row ->
        row.copy(section=row.section.copy(books=row.section.books.filter(::homeSafeBook).take(HOME_BOOK_LIMIT),loading=false,error=null))
    }.filter{it.section.books.isNotEmpty()}.toMutableList()
    val gson=com.google.gson.Gson()
    while(accepted.isNotEmpty()){
        val text=gson.toJson(accepted)
        if(text.length<=800_000)return text
        accepted.removeAt(accepted.lastIndex)
    }
    return "[]"
}

internal data class HomeRecommendationPlan(val explicit: List<DiscoveryTask>, val fallback: List<DiscoveryTask>)

/** Candidate tasks correspond to actual declared feed endpoints. The fallback is
 * explicitly provided browse/category data; never a fixed keyword or fake ranking. */
internal suspend fun buildHomeRecommendationPlan(
    enabled: List<Provider>, priority: Map<String,Int> = emptyMap(),
): HomeRecommendationPlan {
    val sorted = enabled.filter { it.active && homeSafeSource(it) }.distinctBy { it.id }
        .sortedByDescending { priority[it.id] ?: 0 }
    val explicit=mutableListOf<DiscoveryTask>()
    val fallback=mutableListOf<DiscoveryTask>()
    for(provider in sorted) {
        currentCoroutineContext().ensureActive()
        val rules=discoveryFeeds(provider).filter{!adultLabel.containsMatchIn(normalizedMetadata(it.title))}
        rules.filter{kindPriority(it.kind)<3}.distinctBy{it.kind}.sortedBy{kindPriority(it.kind)}
            .forEach{explicit+=DiscoveryTask(provider,it)}
        // One browse entry per source is plenty; users can inspect the remaining categories in 图源.
        rules.firstOrNull{kindPriority(it.kind)==3}?.let{fallback+=DiscoveryTask(provider,it)}
    }
    return HomeRecommendationPlan(explicit,fallback)
}

/** All writes happen on the caller's Main scope. Refresh results are staged in
 * plan order and committed once; old successful content stays visible on failure. */
internal class DiscoveryController(
    private val scope: CoroutineScope,
    private val fetch: suspend (DiscoveryTask) -> List<Book>,
    private val now: () -> Long = System::currentTimeMillis,
    private val debounceMs: Long = 450L,
    private val readCache: () -> String = { "[]" },
    private val writeCache: (String) -> Unit = {},
    private val healthPriority: (String) -> Int = { 0 },
) {
    private var sourceSnapshot=emptyList<Provider>()
    private val fingerprints=mutableMapOf<String,String>()
    private val cache=linkedMapOf<String,RecommendationCacheEntry>()
    private val cooldown=mutableMapOf<String,Long>()
    // Least-recently-attempted rotation across refreshes, by feed capability (not entire source).
    private val lastAttempt=mutableMapOf<String,Long>()
    private var attemptSequence=0L
    private var cacheLoaded=false
    private var homeVisible=true
    private var needsLoad=true
    private var generation=0
    private var job:Job?=null
    private var lastRefresh:Long?=null
    var sections by mutableStateOf<List<DiscoverySection>>(emptyList())
        private set
    var loading by mutableStateOf(false)
        private set
    var capableSources by mutableIntStateOf(0)
        private set
    var status by mutableStateOf("请先导入并启用图源。")
        private set
    val hasMore:Boolean get()=false

    private fun valid(row:RecommendationCacheEntry, clock:Long):Boolean =
        fingerprints[row.section.providerId]==row.fingerprint &&
            clock>=row.section.updatedAt && clock-row.section.updatedAt<=HOME_CACHE_MAX_AGE &&
            !row.section.searchFallback && row.section.books.any(::homeSafeBook) &&
            !adultLabel.containsMatchIn(normalizedMetadata(row.section.title))

    private fun persist() {
        runCatching { writeCache(encodeRecommendationCache(cache.values.toList())) }
    }

    private fun publish() {
        cache.entries.removeAll { !valid(it.value,now()) }
        // Linked insertion order is retained across successful refreshes and restarts.
        // Never sort cards by the request that happened to finish last.
        sections=cache.values.map { it.section.copy(books=it.section.books.filter(::homeSafeBook),loading=false,error=null) }
        status = when {
            sourceSnapshot.isEmpty() -> "请先导入并启用图源。"
            sections.isEmpty() && loading -> "正在寻找可用图源…"
            sections.isEmpty() -> "暂无可展示的图源推荐，试试搜索或浏览图源。"
            loading -> "正在后台更新…"
            else -> ""
        }
    }

    fun sourcesChanged(providers:List<Provider>) {
        val enabled=providers.filter { it.active && homeSafeSource(it) }.distinctBy { it.id }
        if(enabled==sourceSnapshot && cacheLoaded)return
        val previous=sourceSnapshot.associateBy { it.id }
        val current=enabled.associateBy { it.id }
        fingerprints.keys.retainAll(current.keys)
        for(p in enabled) if(previous[p.id]?.rules != p.rules)
            fingerprints[p.id]=stableRulesFingerprint(p.rules)
        sourceSnapshot=enabled
        if(!cacheLoaded){
            cacheLoaded=true
            for(row in decodeRecommendationCache(runCatching(readCache).getOrDefault("[]"))) {
                if(valid(row,now())) cache[row.section.id]=row
            }
        }
        cache.entries.removeAll{!valid(it.value,now())}
        cooldown.clear()
        lastAttempt.clear()
        persist()
        needsLoad=true
        publish()
        if(homeVisible) restart(force=false,debounce=true)
    }

    fun setHomeVisible(visible:Boolean) {
        if(homeVisible==visible)return
        homeVisible=visible
        if(!visible) {
            if(loading)needsLoad=true
            generation++
            job?.cancel()
            loading=false
            publish()
            persist()
        } else if(needsLoad || sections.any{now()-it.updatedAt>=HOME_CACHE_FRESH} ||
            (sections.isEmpty() && sourceSnapshot.isNotEmpty())) {
            restart(force=false,debounce=true)
        }
    }

    fun refresh() {
        if(!homeVisible || sourceSnapshot.isEmpty() || loading) return
        val clock=now()
        val last=lastRefresh
        if(last!=null && clock>=last && clock-last<HOME_REFRESH_INTERVAL) return
        lastRefresh=clock
        restart(force=true,debounce=false)
    }

    fun loadMore() = Unit

    private fun restart(force:Boolean,debounce:Boolean) {
        val gen=++generation
        job?.cancel()
        if(sourceSnapshot.isEmpty()){
            cache.clear();loading=false;capableSources=0;publish();persist();return
        }
        loading=true
        needsLoad=false
        publish()
        val input=sourceSnapshot
        val priority=input.associate { p ->
            p.id to (if(cache.values.any { it.section.providerId==p.id }) 100 else 0) + healthPriority(p.id)
        }
        job=scope.launch {
            try {
                if(debounce && debounceMs>0)delay(debounceMs)
                val plan=withContext(Dispatchers.Default){buildHomeRecommendationPlan(input,priority)}
                ensureActive()
                if(gen!=generation)return@launch
                capableSources=(plan.explicit+plan.fallback).map{it.provider.id}.distinct().size
                val updates=load(plan,force)
                ensureActive()
                if(gen!=generation)return@launch
                // Preserve surviving row order, append newly successful feeds in plan order.
                cache.putAll(updates)
                // Evict oldest cached rows when bounded storage is full. The remaining
                // rows retain their original ordering, not transient completion order.
                val keep=cache.values.sortedByDescending{it.section.updatedAt}.take(HOME_CACHE_ENTRIES).map{it.section.id}.toSet()
                cache.keys.retainAll(keep)
            } catch(e:CancellationException){throw e}
            catch(_:Exception){ /* retain last successful data */ }
            finally {
                if(gen==generation){loading=false;publish();persist()}
            }
        }
    }

    private suspend fun load(plan:HomeRecommendationPlan,force:Boolean):Map<String,RecommendationCacheEntry> {
        val updates=linkedMapOf<String,RecommendationCacheEntry>()
        var budget=HOME_REQUEST_LIMIT
        val all=plan.explicit+plan.fallback
        val ids=all.map{it.id}.toSet()
        cooldown.keys.retainAll(ids);lastAttempt.keys.retainAll(ids)
        fun fresh(task:DiscoveryTask):Boolean {
            val cached=cache[task.id] ?: return false
            return valid(cached,now()) && now()-cached.section.updatedAt<HOME_CACHE_FRESH
        }
        fun eligible(task:DiscoveryTask):Boolean =
            (cooldown[task.id]?.let{now()<it}!=true) && (force || !fresh(task))
        // Each phase is ordered by least recently attempted. Health/cache priority of
        // the initial plan breaks ties; unhealthy capability cooldown never hides other endpoints.
        suspend fun phase(tasks:List<DiscoveryTask>,limit:Int) {
            val pending=tasks.filter(::eligible).sortedBy{lastAttempt[it.id] ?: -1L}.toMutableList()
            var remaining=minOf(budget,limit)
            while(pending.isNotEmpty() && remaining>0) {
                currentCoroutineContext().ensureActive()
                val batch=pending.distinctBy{it.provider.id}.take(minOf(DISCOVERY_WORKERS,remaining))
                pending.removeAll(batch.toSet())
                remaining-=batch.size;budget-=batch.size
                for(task in batch)lastAttempt[task.id]=++attemptSequence
                val responses=coroutineScope{
                    batch.map{task->async{
                        try {
                            val response=withTimeoutOrNull(HOME_REQUEST_TIMEOUT){fetch(task)}
                                ?: throw java.io.IOException("Read timed out")
                            val books=response.filter{it.sid==task.provider.id&&homeSafeBook(it)}
                                .distinctBy{it.sid to it.url}.take(HOME_BOOK_LIMIT)
                            task to Result.success(books)
                        } catch(e:CancellationException){throw e}
                        catch(e:Exception){task to Result.failure<List<Book>>(e)}
                    }}.awaitAll()
                }
                for((task,response) in responses) {
                    val books=response.getOrNull().orEmpty()
                    if(books.isNotEmpty()) {
                        val fingerprint=fingerprints[task.provider.id] ?: continue
                        updates[task.id]=RecommendationCacheEntry(fingerprint,task.section().copy(books=books,updatedAt=now()))
                        cooldown.remove(task.id)
                    } else {
                        val diagnostic=sourceDiagnostic(response.exceptionOrNull()?.message)
                        val hard=diagnostic=="HTTPS 证书验证失败" || diagnostic=="网站拒绝访问"
                        cooldown[task.id]=now()+if(hard)HOME_HARD_FAILURE_COOLDOWN else HOME_FAILURE_COOLDOWN
                    }
                }
                // Cold start: publish a complete, useful snapshot quickly instead of waiting
                // through every timeout. The next user refresh rotates through remaining feeds.
                if(cache.isEmpty() && aggregateHomeBooks(updates.values.map{it.section}).size>=12)return
            }
        }
        // Keep genuine editorial/rank/update content primary. A real site browse
        // endpoint may supplement it, but is labelled only as 站点发现.
        phase(plan.explicit,if(plan.fallback.isEmpty())budget else HOME_EXPLICIT_LIMIT)
        if(aggregateHomeBooks((cache.values+updates.values).map{it.section}).size<12 || cache.isNotEmpty())
            phase(plan.fallback,budget)
        return updates
    }
}
