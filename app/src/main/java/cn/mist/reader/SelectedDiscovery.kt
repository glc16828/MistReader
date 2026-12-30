package cn.mist.reader

import androidx.compose.runtime.*
import kotlinx.coroutines.*

private const val SELECTED_SECTION_BATCH=6
private const val SELECTED_SECTION_BOOKS=240
private const val SELECTED_CACHE_ROWS=64
private const val SELECTED_CACHE_FRESH=30*60*1000L
private const val SELECTED_REQUEST_TIMEOUT=12_000L
private const val SELECTED_MAX_PAGES=10

internal fun discoveryCarouselIndex(keys:List<String>,anchor:String?,previous:Int):Int {
    if(keys.isEmpty())return 0
    return keys.indexOf(anchor).takeIf{it>=0}?:previous.coerceIn(0,keys.lastIndex)
}

internal enum class DiscoveryLoadKind { Initial, Automatic, Manual, MoreSections, MorePage, Retry }

/** Main page displays only a verified single source. Native readable/search
 * capability is independent of recommendation eligibility. All mutable cache state
 * is owned by the scope (Main in production); expensive parse/aggregation/encoding
 * use immutable snapshots on a background dispatcher. */
internal class SelectedDiscoveryController(
    private val scope:CoroutineScope,
    private val fetch:suspend (DiscoveryTask)->List<Book>,
    private val now:()->Long=System::currentTimeMillis,
    private val debounceMs:Long=250L,
    private val readCache:()->String={"[]"},
    private val writeCache:(String)->Unit={},
    private val readChoice:()->String={""},
    private val writeChoice:(String)->Unit={},
    private val healthPriority:(String)->Int={0},
    private val readManualChoice:()->Boolean={true},
    private val writeManualChoice:(Boolean)->Unit={},
    private val recommendationEligible:(Provider)->Boolean,
    private val recommendationVerified:(Provider,DiscoveryFeedRule,List<Book>)->Unit={_,_,_->},
    private val permitMarkedSource:(String)->Boolean={false},
    private val defaultChoiceAllowed:(Provider)->Boolean=::homeSafeSource,
) {
    private val cache=linkedMapOf<String,RecommendationCacheEntry>()
    private val currentSession=mutableSetOf<String>()
    private val attempted=mutableSetOf<String>()
    private val fingerprints=mutableMapOf<String,String>()
    private val plans=mutableMapOf<String,Pair<Boolean,List<DiscoveryTask>>>()
    private val records=linkedMapOf<String,Pair<String,HomeFeedDiagnostic>>()
    private var candidates=emptyList<Provider>()
    private var initialized=false
    private var cacheLoaded=false
    private var cacheRevision=0L
    private var persistedRevision=0L
    private var cacheCleanup:Job?=null
    private var manualChoice=false
    private var homeVisible=true
    private var needsLoad=true
    private var generation=0
    private var job:Job?=null

    /** Transport errors may be retried deliberately, never automatically in a
     * near-end observer. A failed refresh keeps the last successful rows. */
    var failedSections by mutableStateOf<Set<String>>(emptySet())
        private set
    val hasFailures get()=failedSections.isNotEmpty()
    var choices by mutableStateOf<List<Provider>>(emptyList())
        private set
    var selectedId by mutableStateOf("")
        private set
    var sections by mutableStateOf<List<DiscoverySection>>(emptyList())
        private set
    var presentation by mutableStateOf(HomePresentation())
        private set
    var loading by mutableStateOf(false)
        private set
    var loadKind by mutableStateOf<DiscoveryLoadKind?>(null)
        private set
    val manualRefreshing get()=loadKind==DiscoveryLoadKind.Manual
    val loadingMoreSections get()=loadKind==DiscoveryLoadKind.MoreSections
    var loadingSection by mutableStateOf<String?>(null)
        private set
    var hasMore by mutableStateOf(false)
        private set
    var diagnostics by mutableStateOf<Map<String,List<HomeFeedDiagnostic>>>(emptyMap())
        private set
    val capableSources get()=choices.size
    val status:String get()=when {
        choices.isEmpty()->"请先校验支持推荐栏目的图源。"
        sections.isEmpty()&&loading->"正在加载当前图源…"
        sections.isEmpty()->"该图源暂无可展示推荐，可切换图源或搜索。"
        loading->"正在更新…"
        else->""
    }

    private fun tasks(p:Provider):List<DiscoveryTask>{
        val allowed=permitMarkedSource(p.id)
        return plans[p.id]?.takeIf{it.first==allowed}?.second
            ?:discoveryFeeds(p).filter{homeDisplayableSection50(it.title,allowed)}.map{DiscoveryTask(p,it)}
                .also{plans[p.id]=allowed to it}
    }
    private fun selected()=choices.firstOrNull{it.id==selectedId}
    // At ingress entries are validated and normalized once. Publishing never
    // re-parses every cover and book just to check cache age and identity.
    private fun valid(row:RecommendationCacheEntry):Boolean =
        fingerprints[row.section.providerId]==row.fingerprint &&
            now()>=row.section.updatedAt && now()-row.section.updatedAt<=HOME_CACHE_MAX_AGE &&
            !row.section.searchFallback && row.section.books.isNotEmpty() &&
            homeDisplayableSection50(row.section.title,permitMarkedSource(row.section.providerId))&&
            row.section.books.all{homeDisplayableBook50(it,permitMarkedSource(row.section.providerId))}

    private suspend fun restoreCache(gen:Int){
        if(cacheLoaded)return
        val decoded=withContext(Dispatchers.IO){
            decodeRecommendationCache(runCatching(readCache).getOrDefault("[]"),SELECTED_SECTION_BOOKS,SELECTED_CACHE_ROWS)
        }
        ensureGeneration(gen)
        val valid=decoded.filter(::valid)
        valid.forEach{cache[it.section.id]=it}
        cacheLoaded=true
        if(valid.size!=decoded.size)cacheRevision++
    }
    private suspend fun persist(gen:Int){
        if(!cacheLoaded)return
        while(cacheRevision!=persistedRevision){
            val rev=cacheRevision
            val rows=cache.values.filter(::valid).sortedWith(
                compareByDescending<RecommendationCacheEntry>{it.section.providerId==selectedId}.thenByDescending{it.section.updatedAt}).take(SELECTED_CACHE_ROWS)
            val keep=rows.map{it.section.id}.toSet()
            cache.keys.retainAll(keep);currentSession.retainAll(keep)
            val encoded=withContext(Dispatchers.Default){encodeRecommendationCache(rows,SELECTED_SECTION_BOOKS,SELECTED_CACHE_ROWS)}
            ensureGeneration(gen)
            // A source was deleted or changed while encoding. Never write a
            // snapshot that would resurrect its now-obsolete rows.
            if(cacheRevision!=rev)continue
            if(runCatching{writeCache(encoded)}.isSuccess)persistedRevision=rev
            break
        }
    }
    private fun persistCleanup(){
        if(!cacheLoaded||cacheRevision==persistedRevision||loading)return
        cacheCleanup?.cancel()
        val gen=generation
        cacheCleanup=scope.launch{persist(gen)}
    }

    private suspend fun publish(gen:Int){
        ensureGeneration(gen)
        if(cache.entries.removeAll{!valid(it.value)})cacheRevision++
        val p=selected()
        val id=selectedId
        val plan=p?.let(::tasks).orEmpty()
        val order=plan.withIndex().associate{it.value.id to it.index}
        val rows=cache.values.filter{it.section.providerId==id&&it.section.id in order}.sortedBy{order[it.section.id]?:Int.MAX_VALUE}
            .map{r->r.section.copy(loading=false,error=null,cached=r.section.id !in currentSession)}
        // Section page/marker and presentation are committed together on Main.
        // New rows can animate/append without repeatedly parsing them in readers.
        if(rows!=sections || presentation.sourceId!=id){
            val previous=presentation.takeIf{it.sourceId==id}
            val allowMarked=permitMarkedSource(id)
            val ui=withContext(Dispatchers.Default){buildHomePresentation(id,rows,previous?.hero,previous?.rows.orEmpty(),allowMarked)}
            ensureGeneration(gen)
            sections=rows
            presentation=ui
        }
        hasMore=p!=null&&plan.any{it.id !in attempted&&it.id !in cache}
    }

    private fun diagnostic(task:DiscoveryTask,msg:String){
        records[task.id]=task.provider.id to HomeFeedDiagnostic(task.section().title,msg,now())
        diagnostics=records.values.groupBy({it.first},{it.second})
    }

    fun sourcesChanged(providers:List<Provider>){
        val enabled=providers.filter{it.active&&it.readUsable&&(homeSafeSource(it)||permitMarkedSource(it.id))&&it.discoveryUsable}.distinctBy{it.id}
        val displayChanged=enabled.any{p->plans[p.id]?.first?.let{it!=permitMarkedSource(p.id)}==true}
        if(initialized&&enabled==candidates&&!displayChanged){healthChanged();return}
        if(displayChanged)plans.keys.retainAll(enabled.map{it.id}.filter{plans[it]?.first==permitMarkedSource(it)}.toSet())
        val oldById=candidates.associateBy{it.id}
        val fresh=enabled.associate{p->
            p.id to (fingerprints[p.id]?.takeIf{oldById[p.id]?.rules==p.rules}
                ?:effectiveSourceFingerprint(p.rules))
        }
        val changed=(fingerprints.keys+fresh.keys).filter{fingerprints[it]!=fresh[it]}.toSet()
        fingerprints.clear();fingerprints.putAll(fresh)
        candidates=enabled
        changed.forEach{plans.remove(it)}
        records.entries.removeAll{it.value.first in changed}
        diagnostics=records.values.groupBy({it.first},{it.second})
        if(!initialized){
            initialized=true
            selectedId=runCatching(readChoice).getOrDefault("")
            manualChoice=selectedId.isNotBlank()&&runCatching(readManualChoice).getOrDefault(true)
        }
        if(cache.entries.removeAll{!valid(it.value)})cacheRevision++
        currentSession.retainAll(cache.keys)
        val oldId=selectedId
        choices=candidates.filter(recommendationEligible)
        if(selected()==null){selectedId=defaultChoice();manualChoice=false;persistChoice()}
        // Do not reset a running selected-source request whenever another
        // candidate is imported, removed, or its health updates.
        if(!displayChanged&&oldId==selectedId && oldId.isNotBlank() && oldId !in changed && presentation.sourceId==oldId){
            persistCleanup()
            return
        }
        resetSelection()
    }
    private fun defaultChoice():String=choices.filter(defaultChoiceAllowed).sortedByDescending{healthPriority(it.id)}.firstOrNull()?.id.orEmpty()
    private fun persistChoice(){
        runCatching{writeChoice(selectedId);writeManualChoice(manualChoice)}
    }
    private fun resetSelection(){
        cancel();attempted.clear();failedSections=emptySet();needsLoad=true
        sections=emptyList();presentation=HomePresentation(selectedId);hasMore=false
        if(homeVisible&&selectedId.isNotBlank())startInitial(DiscoveryLoadKind.Initial) else persistCleanup()
    }
    private fun switchTo(id:String){
        if(id==selectedId){
            persistChoice()
            // Choosing the same source after an empty/failing response is a
            // genuine explicit retry, not a no-op. A healthy cached page stays.
            if(homeVisible&&!loading&&(presentation.rows.isEmpty()||hasFailures)){attempted.clear();failedSections=emptySet();startInitial(DiscoveryLoadKind.Retry,true)}
            return
        }
        selectedId=id;persistChoice();resetSelection()
    }
    fun choose(id:String){
        if(choices.none{it.id==id})return
        manualChoice=true
        switchTo(id)
    }
    fun healthChanged(){
        if(!initialized)return
        val fresh=candidates.filter(recommendationEligible)
        if(fresh==choices)return
        choices=fresh
        if(selected()==null){
            val id=defaultChoice()
            if(id!=selectedId){manualChoice=false;switchTo(id)}
        }
    }
    fun setHomeVisible(visible:Boolean){
        if(homeVisible==visible)return
        homeVisible=visible
        if(!visible){needsLoad=needsLoad||loading;cancel();persistCleanup()}
        else if(needsLoad||sections.isEmpty()||sections.any{now()-it.updatedAt>=SELECTED_CACHE_FRESH})
            startInitial(if(sections.isEmpty())DiscoveryLoadKind.Initial else DiscoveryLoadKind.Automatic)
    }
    private fun cancel(){
        generation++;job?.cancel();job=null;cacheCleanup?.cancel();cacheCleanup=null;loading=false;loadingSection=null;loadKind=null
    }
    private fun launchFor(kind:DiscoveryLoadKind,section:String?=null,block:suspend (Int)->Unit){
        cancel()
        val gen=generation
        loading=true;loadingSection=section;loadKind=kind
        job=scope.launch {
            try{
                restoreCache(gen)
                publish(gen)
                block(gen)
                publish(gen)
                persist(gen)
            }finally{
                if(generation==gen){loading=false;loadingSection=null;loadKind=null}
            }
        }
    }
    private suspend fun collect(task:DiscoveryTask,gen:Int,force:Boolean=false,preserveLaterPages:Boolean=false){
        val id=task.id
        val prior=cache[id]
        if(task.page==1&&!force&&prior!=null&&valid(prior)&&now()-prior.section.updatedAt<SELECTED_CACHE_FRESH){
            if(task.provider.id==selectedId)attempted+=id
            return
        }
        try{
            val result=withTimeoutOrNull(SELECTED_REQUEST_TIMEOUT){fetch(task)}
                ?: throw java.io.IOException("Read timed out")
            val old=if(task.page>1)prior?.section?.books.orEmpty() else emptyList()
            val allowMarked=permitMarkedSource(task.provider.id)
            val new=withContext(Dispatchers.Default){
                val seen=old.mapTo(mutableSetOf()){it.url}
                result.asSequence().mapNotNull(::normalizedComicBook)
                    .filter{homeDisplayableBook50(it,allowMarked)&&it.sid==task.provider.id&&seen.add(it.url)}
                    .take((SELECTED_SECTION_BOOKS-old.size).coerceAtLeast(0)).toList()
            }
            ensureGeneration(gen)
            if(task.provider.id==selectedId){attempted+=id;failedSections=failedSections-id}
            // A return-time refresh must not discard already expanded later pages.
            // Keep their existing entries, re-deduped by URL against the new first
            // page. A fresh first page never fabricates additional page cursors.
            val carried=prior?.takeIf{preserveLaterPages&&task.page==1&&it.section.page>1&&valid(it)}?.section
            val books=if(carried==null)old+new else (new+carried.books).distinctBy{it.url}.take(SELECTED_SECTION_BOOKS)
            val lastPage=carried?.page?:task.page
            val next=task.rule?.let{discoveryCanRequestPage(task.provider,it,lastPage+1)}==true &&
                lastPage<SELECTED_MAX_PAGES&&books.size<SELECTED_SECTION_BOOKS&&new.isNotEmpty()&&
                (carried?.canLoadMore!=false)
            if(new.isNotEmpty()){
                val fingerprint=fingerprints[task.provider.id]?:return
                cache[id]=RecommendationCacheEntry(fingerprint,task.section().copy(books=books,updatedAt=now(),
                    page=lastPage,canLoadMore=next))
                cacheRevision++
                currentSession+=id
                diagnostic(task,"成功 · ${new.size} 部漫画")
            }else{
                if(task.page>1&&prior!=null){cache[id]=prior.copy(section=prior.section.copy(canLoadMore=false));cacheRevision++}
                if(task.page==1)currentSession.remove(id)
                diagnostic(task,if(result.isEmpty())"网站返回空栏目" else "没有新增可展示漫画")
            }
            task.rule?.let{feed->if(result.isNotEmpty())scope.launch{recommendationVerified(task.provider,feed,result)}}
        }catch(e:CancellationException){throw e}
        catch(e:Exception){
            ensureGeneration(gen)
            if(task.provider.id==selectedId){attempted+=id;failedSections=failedSections+id}
            if(task.page==1)currentSession.remove(id)
            diagnostic(task,sourceDiagnostic(e.message))
        }
    }
    private suspend fun ensureGeneration(gen:Int){
        currentCoroutineContext().ensureActive()
        if(gen!=generation)throw CancellationException("图源已切换")
    }
    private suspend fun batch(feeds:List<DiscoveryTask>,gen:Int,force:Boolean=false,preserveLaterPages:Boolean=false){
        for(chunk in feeds.chunked(3)){
            coroutineScope{chunk.map{task->async{collect(task,gen,force,preserveLaterPages)}}.awaitAll()}
            // Publish at most once for a group of network results; write disk
            // only at the end of the request, not once per category.
            publish(gen)
        }
    }
    private suspend fun firstBatch(p:Provider,gen:Int,force:Boolean,refreshExisting:Boolean=false){
        val plan=tasks(p)
        // Any additional sections already exposed by paging also need expiry
        // maintenance; otherwise one stale lower section forces endless returns.
        val exposed=if(refreshExisting)plan.filter{it.id in cache}.take(SELECTED_CACHE_ROWS) else emptyList()
        batch((plan.take(SELECTED_SECTION_BATCH)+exposed).distinctBy{it.id},gen,force,refreshExisting)
        // A recommendation feed must be real site-declared discovery.
        // The same source may still support ordinary search independently.
    }
    private fun startInitial(kind:DiscoveryLoadKind,force:Boolean=false){
        val p=selected()?:return
        if(!homeVisible)return
        needsLoad=false
        launchFor(kind){gen->
            if(!force&&debounceMs>0)delay(debounceMs)
            firstBatch(p,gen,force,refreshExisting=kind!=DiscoveryLoadKind.Retry)
        }
    }
    fun refresh(){
        if(!homeVisible||manualRefreshing)return
        attempted.clear();failedSections=emptySet()
        startInitial(DiscoveryLoadKind.Manual,true)
    }
    /** Explicit diagnostics retry may inspect a declared candidate without
     * changing the visible choice. It does not certify reading or expose it. */
    fun retry(providerId:String){
        val p=candidates.firstOrNull{it.id==providerId}?:return
        if(loading)return
        if(providerId==selectedId){attempted.clear();failedSections=emptySet()}
        launchFor(DiscoveryLoadKind.Retry){gen->firstBatch(p,gen,true)}
    }
    fun loadMore(){
        val p=selected()?:return
        if(!homeVisible||loading)return
        val pending=tasks(p).filter{it.id !in attempted && it.id !in cache}.take(SELECTED_SECTION_BATCH)
        if(pending.isEmpty())return
        launchFor(DiscoveryLoadKind.MoreSections){gen->batch(pending,gen)}
    }
    fun loadMore(sectionId:String){
        val p=selected()?:return
        if(!homeVisible||loading)return
        if(sectionId in failedSections)return
        val section=sections.firstOrNull{it.id==sectionId&&it.canLoadMore}?:return
        val task=tasks(p).firstOrNull{it.id==sectionId}?:return
        val page=section.page.coerceAtLeast(1)+1
        if(page>SELECTED_MAX_PAGES||task.rule?.let{discoveryCanRequestPage(p,it,page)}!=true)return
        launchFor(DiscoveryLoadKind.MorePage,sectionId){gen->collect(task.copy(page=page),gen)}
    }
}
