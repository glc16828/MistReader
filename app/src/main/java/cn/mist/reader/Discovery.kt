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

/** Activity-scoped controller; all state mutations happen in the caller's main scope.
 * The network callback uses Library's tracked/cancellable requests. Cache is deliberately
 * in-memory, bounded to this session and invalidated on any source rule or enable change. */
internal class DiscoveryController(
    private val scope: CoroutineScope,
    private val fetch: suspend (DiscoveryTask) -> List<Book>,
    private val now: () -> Long = System::currentTimeMillis,
    private val debounceMs: Long = 450L,
) {
    private data class Cached(val provider: Provider, val section: DiscoverySection, val attemptedAt: Long)
    private val cache=linkedMapOf<String,Cached>()
    private var sourceSnapshot=emptyList<Provider>()
    private var plan=DiscoveryPlan(emptyList(),0,0)
    private var generation=0
    private var job:Job?=null
    private var visibleLimit=DISCOVERY_BATCH
    var sections by mutableStateOf<List<DiscoverySection>>(emptyList())
        private set
    var loading by mutableStateOf(false)
        private set
    var capableSources by mutableIntStateOf(0)
        private set
    var status by mutableStateOf("请先导入并启用图源，发现漫画来自图源实际内容。")
        private set
    var hasMore by mutableStateOf(false)
        private set

    fun sourcesChanged(providers:List<Provider>) {
        val enabled=providers.filter { it.active }.distinctBy { it.id }
        if(enabled==sourceSnapshot)return
        val previous=sourceSnapshot.associateBy { it.id }
        val current=enabled.associateBy { it.id }
        sourceSnapshot=enabled
        // Immediately hide disabled/deleted/edited source content, while retaining unchanged data.
        cache.entries.removeAll { (_,value)->current[value.provider.id]!=value.provider }
        sections=sections.filter { section->previous[section.providerId]!=null &&
            previous[section.providerId]==current[section.providerId] }
        visibleLimit=DISCOVERY_BATCH
        restart(force=false,debounce=true)
    }

    fun refresh() {
        if(sourceSnapshot.isEmpty()) return
        restart(force=true,debounce=false)
    }

    fun loadMore() {
        if(loading || !hasMore)return
        visibleLimit=(visibleLimit+DISCOVERY_BATCH).coerceAtMost(plan.tasks.size)
        val gen=++generation
        job?.cancel()
        loading=true
        job=scope.launch { load(gen,force=false) }
    }

    private fun restart(force:Boolean,debounce:Boolean) {
        val gen=++generation
        job?.cancel()
        if(sourceSnapshot.isEmpty()) {
            sections=emptyList(); plan=DiscoveryPlan(emptyList(),0,0);capableSources=0;loading=false;hasMore=false
            status="请先导入并启用图源，发现漫画来自图源实际内容。";return
        }
        loading=true; hasMore=false
        status="正在识别已启用图源的发现规则…"
        val input=sourceSnapshot
        job=scope.launch {
            try {
                if(debounce && debounceMs>0) delay(debounceMs)
                val next=withContext(Dispatchers.Default) { buildDiscoveryPlan(input) }
                ensureActive()
                if(gen!=generation)return@launch
                plan=next;capableSources=next.capableSources
                cache.keys.retainAll(next.tasks.map { it.id }.toSet())
                load(gen,force)
            } catch(e:CancellationException){throw e}
            catch(_:Exception){ if(gen==generation){loading=false;status="暂时无法识别发现规则，请刷新重试。"} }
        }
    }

    private fun updateStatus() {
        val visible=sections.size
        val good=sections.count { it.books.isNotEmpty() }
        val fallback=sections.any { it.searchFallback }
        status=buildString {
            if(capableSources==0) append("已启用 ${sourceSnapshot.size} 个图源，未提供可解析的发现规则。")
            else append("$capableSources 个图源提供发现栏目 · 已显示 $visible/${plan.totalSections} 栏。")
            if(fallback) append("搜索发现仅为少量图源对“漫画”的搜索结果，不是网站排行榜或推荐。")
            if(plan.totalSections>DISCOVERY_VISIBLE_LIMIT) append("当前最多显示 $DISCOVERY_VISIBLE_LIMIT 栏。")
            if(loading) append(" 正在加载…")
            else if(good==0) append(" 暂无可展示漫画，可以刷新或主动搜索。")
        }
    }

    private suspend fun load(gen:Int,force:Boolean) {
        val tasks=plan.tasks.take(visibleLimit)
        val clock=now()
        val needed=tasks.filter { task->
            val cached=cache[task.id]?.takeIf { it.provider==task.provider }
            val ttl=if(cached?.section?.error!=null)DISCOVERY_ERROR_TTL else DISCOVERY_TTL
            force || cached==null || clock<cached.attemptedAt || clock-cached.attemptedAt>=ttl
        }
        val pendingIds=needed.map { it.id }.toSet()
        sections=tasks.map { task->(cache[task.id]?.section ?: task.section()).copy(loading=task.id in pendingIds) }
        loading=needed.isNotEmpty();hasMore=tasks.size<plan.tasks.size
        updateStatus()
        try {
            val iterator=needed.iterator()
            coroutineScope {
                repeat(minOf(DISCOVERY_WORKERS,needed.size)) {
                    launch {
                        while(iterator.hasNext()) {
                            ensureActive()
                            val task=iterator.next()
                            val previous=cache[task.id]?.section ?: task.section()
                            val updated=try {
                                val books=fetch(task).distinctBy { it.sid to it.url }.take(DISCOVERY_RESULT_LIMIT)
                                ensureActive()
                                task.section().copy(books=books,error=if(books.isEmpty())"未取得漫画" else null,updatedAt=now())
                            }catch(e:CancellationException){throw e}
                            catch(e:Exception){ previous.copy(loading=false,error=e.message?.take(100) ?: "加载失败") }
                            if(gen!=generation)return@launch
                            cache[task.id]=Cached(task.provider,updated,now())
                            sections=sections.map { if(it.id==task.id)updated else it }
                        }
                    }
                }
            }
        } finally {
            if(gen==generation){ loading=false;sections=sections.map{it.copy(loading=false)};updateStatus() }
        }
    }
}
