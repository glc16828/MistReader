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


// The discovery page is now a website directory. Only Home requests recommendation content.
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
private const val HOME_REQUEST_TIMEOUT = 15 * 1000L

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

internal data class RecommendationCacheEntry(
    val fingerprint: String,
    val section: DiscoverySection,
)

/** Persist a small number of real results, never the provider rule maps. */
internal fun decodeRecommendationCache(raw: String): List<RecommendationCacheEntry> {
    if (raw.length > 800_000) return emptyList()
    return runCatching {
        val parsed = com.google.gson.Gson().fromJson(raw,
            Array<RecommendationCacheEntry>::class.java).orEmpty()
        parsed.filter { row ->
            runCatching { row.fingerprint.length == 64 && row.section.books.isNotEmpty() &&
                row.section.books.size <= HOME_BOOK_LIMIT && row.section.providerId.isNotBlank() &&
                (row.section.kind == DiscoveryKind.Recommendation || row.section.searchFallback) }.getOrDefault(false)
        }.take(HOME_CACHE_ENTRIES)
    }.getOrDefault(emptyList())
}

internal fun encodeRecommendationCache(entries: List<RecommendationCacheEntry>): String {
    val accepted=entries.take(HOME_CACHE_ENTRIES).map { row ->
        row.copy(section=row.section.copy(books=row.section.books.take(HOME_BOOK_LIMIT),loading=false,error=null))
    }.toMutableList()
    val gson=com.google.gson.Gson()
    while(accepted.isNotEmpty()){
        val text=gson.toJson(accepted)
        if(text.length<=800_000)return text
        accepted.removeAt(accepted.lastIndex)
    }
    return "[]"
}

internal data class HomeRecommendationPlan(val explicit: List<DiscoveryTask>, val fallback: List<DiscoveryTask>)

/** First one actual recommendation feed per source. The fallback is an ordinary search, never a fake ranking. */
internal suspend fun buildHomeRecommendationPlan(
    enabled: List<Provider>, priority: Map<String,Int> = emptyMap(),
): HomeRecommendationPlan {
    val sorted = enabled.filter { it.active }.distinctBy { it.id }
        .sortedByDescending { priority[it.id] ?: 0 }
    val explicit = mutableListOf<DiscoveryTask>()
    for (provider in sorted) {
        currentCoroutineContext().ensureActive()
        discoveryFeeds(provider).firstOrNull { it.kind == DiscoveryKind.Recommendation }?.let {
            explicit += DiscoveryTask(provider,it)
        }
    }
    return HomeRecommendationPlan(explicit,sorted.map { DiscoveryTask(it,null) })
}

/**
 * Activity scoped; all state writes occur in the caller's Main scope. Bounded batches
 * progressively fill Home with verified nonempty feeds; failing sources never appear
 * as broken cards. Last-known-good data is retained for at most 48 hours and is tied
 * to an exact source-rule fingerprint, including across restarts.
 */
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
            row.section.books.isNotEmpty()

    private fun persist() {
        val rows=cache.values.sortedByDescending { it.section.updatedAt }
        runCatching { writeCache(encodeRecommendationCache(rows)) }
    }

    private fun publish() {
        cache.entries.removeAll { !valid(it.value,now()) }
        sections=cache.values.sortedWith(compareBy<RecommendationCacheEntry>{it.section.searchFallback}
                .thenByDescending{it.section.updatedAt})
            .map { it.section.copy(loading=false,error=null) }
            .distinctBy { it.providerId }.take(HOME_RECOMMENDATION_TARGET)
        status = when {
            sourceSnapshot.isEmpty() -> "请先导入并启用图源。"
            sections.isEmpty() && loading -> "正在寻找可用图源…"
            sections.isEmpty() -> "暂未取得推荐内容，请稍后刷新或搜索漫画。"
            loading -> "正在补充可用图源内容…"
            else -> ""
        }
    }

    fun sourcesChanged(providers:List<Provider>) {
        val enabled=providers.filter { it.active }.distinctBy { it.id }
        if(enabled==sourceSnapshot && cacheLoaded)return
        val previous=sourceSnapshot.associateBy { it.id }
        val current=enabled.associateBy { it.id }
        // Only fingerprint new or changed records; not on repeated enables or progress callbacks.
        fingerprints.keys.retainAll(current.keys)
        for(p in enabled) if(previous[p.id]?.rules != p.rules)
            fingerprints[p.id]=stableRulesFingerprint(p.rules)
        val changed=(previous.keys+current.keys).filter { previous[it]!=current[it] }.toSet()
        sourceSnapshot=enabled
        if(!cacheLoaded){
            cacheLoaded=true
            for(row in decodeRecommendationCache(runCatching(readCache).getOrDefault("[]"))) {
                if(valid(row,now())) cache[row.section.id]=row
            }
        }
        cache.entries.removeAll{!valid(it.value,now())}
        // Failure cooldowns and attempts are generation-local for an edited/removed source.
        for(id in changed){cooldown.remove(id)}
        persist()
        needsLoad=true
        publish()
        if(homeVisible) restart(force=false,debounce=true)
    }

    /** Source import and management must not launch recommendation requests. Resume only
     * on return to Home; cancellation never clears a last-known-good row. */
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
        } else if(needsLoad || sections.isEmpty() ||
            sections.any{now()-it.updatedAt>=HOME_CACHE_FRESH}) {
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
                capableSources=plan.explicit.size
                load(gen,plan,force)
            } catch(e:CancellationException){throw e}
            catch(_:Exception){ /* keep good cache on unexpected errors */ }
            finally {
                if(gen==generation){loading=false;publish();persist()}
            }
        }
    }

    private suspend fun load(gen:Int,plan:HomeRecommendationPlan,force:Boolean) {
        var budget=HOME_REQUEST_LIMIT
        val attempted=mutableSetOf<String>()
        fun fresh(task:DiscoveryTask):Boolean {
            val cached=cache[task.id] ?: return false
            return valid(cached,now()) && now()-cached.section.updatedAt<HOME_CACHE_FRESH
        }
        fun eligible(task:DiscoveryTask):Boolean {
            val clock=now()
            val id=task.provider.id
            return task.id !in attempted &&
                (cooldown[id]?.let{clock<it}!=true) &&
                (force || !fresh(task))
        }
        fun explicitGood()=sections.count{!it.searchFallback}
        // Fetch small batches, no more than three concurrent requests, stopping as soon
        // as usable rows suffice. Reserve at least half the budget for alternate search.
        suspend fun phase(tasks:List<DiscoveryTask>, limit:Int, target:()->Boolean) {
            var remaining=minOf(limit,budget)
            for (batchStart in tasks.indices step DISCOVERY_WORKERS) {
                if(remaining<=0 || target()) break
                // Build next eligible batch from current index; excluded tasks consume no budget.
                val batch=tasks.drop(batchStart).take(DISCOVERY_WORKERS).filter(::eligible).take(remaining)
                if(batch.isEmpty())continue
                remaining-=batch.size;budget-=batch.size
                attempted+=batch.map{it.id}
                coroutineScope {
                    for(task in batch) launch {
                        val id=task.provider.id
                        try {
                            val response=withTimeoutOrNull(HOME_REQUEST_TIMEOUT){fetch(task)}
                                ?: throw java.io.IOException("Read timed out")
                            val books=response.filter { it.sid==id && it.title.isNotBlank() && it.url.isNotBlank() }
                                .distinctBy { it.sid to it.url }.take(HOME_BOOK_LIMIT)
                            ensureActive()
                            if(gen!=generation)return@launch
                            if(books.isNotEmpty()){
                                val fingerprint=fingerprints[id] ?: return@launch
                                cache[task.id]=RecommendationCacheEntry(fingerprint,
                                    task.section().copy(title=task.rule?.title ?: "搜索结果 · 漫画",
                                        books=books,updatedAt=now()))
                                cooldown.remove(id)
                                // Keep only bounded recent entries.
                                val allowed=cache.values.sortedByDescending { it.section.updatedAt }
                                    .take(HOME_CACHE_ENTRIES).map{it.section.id}.toSet()
                                cache.keys.retainAll(allowed)
                                publish()
                            }
                            // An empty explicit feed does not condemn its regular search endpoint.
                        } catch(e:CancellationException){throw e}
                        catch(e:Exception) {
                            if(gen!=generation)return@launch
                            val diagnostic=sourceDiagnostic(e.message)
                            val hard=diagnostic=="HTTPS 证书验证失败" || diagnostic=="网站拒绝访问"
                            cooldown[id]=now()+if(hard)HOME_HARD_FAILURE_COOLDOWN else HOME_FAILURE_COOLDOWN
                            // Never replace an existing successful cache entry with an error.
                        }
                    }
                }
            }
        }
        fun needsDisplayedRefresh(tasks:List<DiscoveryTask>) =
            tasks.any { t->sections.any{it.id==t.id} && eligible(t) }
        phase(plan.explicit,HOME_EXPLICIT_LIMIT){
            explicitGood()>=HOME_RECOMMENDATION_TARGET && !needsDisplayedRefresh(plan.explicit)
        }
        val fallback=plan.fallback.filter{task->sections.none{it.providerId==task.provider.id && !it.searchFallback}}
        // If cached rows fill Home, only refresh existing fallback rows; otherwise
        // walk alternate sources up to the strictly bounded request budget.
        val toRefresh=if(sections.size>=HOME_RECOMMENDATION_TARGET)
            fallback.filter{task->sections.any{it.id==task.id}}
            else fallback
        phase(toRefresh,budget){
            sections.size>=HOME_RECOMMENDATION_TARGET && !needsDisplayedRefresh(toRefresh)
        }
    }
}
