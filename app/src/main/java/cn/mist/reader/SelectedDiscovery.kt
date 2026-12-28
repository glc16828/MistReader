package cn.mist.reader

import androidx.compose.runtime.*
import kotlinx.coroutines.*

private const val SELECTED_SECTION_BATCH=6
private const val SELECTED_SECTION_BOOKS=240
private const val SELECTED_CACHE_ROWS=64
private const val SELECTED_CACHE_FRESH=30*60*1000L
private const val SELECTED_REQUEST_TIMEOUT=12_000L
private const val SELECTED_MAX_PAGES=10

/** The main page renders a single enabled native source. Other sources' rows may be
 * kept on disk for switching, but never leak into the active page. */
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
) {
    private val cache=linkedMapOf<String,RecommendationCacheEntry>()
    private val currentSession=mutableSetOf<String>()
    private val attempted=mutableSetOf<String>()
    private val fingerprints=mutableMapOf<String,String>()
    private val records=linkedMapOf<String,Pair<String,HomeFeedDiagnostic>>()
    private var initialized=false
    private var homeVisible=true
    private var needsLoad=true
    private var generation=0
    private var job:Job?=null
    private var runningTarget:String?=null

    var choices by mutableStateOf<List<Provider>>(emptyList())
        private set
    var selectedId by mutableStateOf("")
        private set
    var sections by mutableStateOf<List<DiscoverySection>>(emptyList())
        private set
    var loading by mutableStateOf(false)
        private set
    var loadingSection by mutableStateOf<String?>(null)
        private set
    var hasMore by mutableStateOf(false)
        private set
    var diagnostics by mutableStateOf<Map<String,List<HomeFeedDiagnostic>>>(emptyMap())
        private set
    val capableSources get()=choices.size
    val status:String get()=when {
        choices.isEmpty()->"请先导入并启用图源。"
        sections.isEmpty()&&loading->"正在加载当前图源…"
        sections.isEmpty()->"该图源暂无可展示推荐，可切换图源或搜索。"
        loading->"正在更新…"
        else->""
    }

    private fun tasks(p:Provider):List<DiscoveryTask> =
        discoveryFeeds(p).filter{homeSafeSectionLabel(it.title)}.map{DiscoveryTask(p,it)}
    private fun selected()=choices.firstOrNull{it.id==selectedId}
    private fun valid(row:RecommendationCacheEntry):Boolean =
        fingerprints[row.section.providerId]==row.fingerprint &&
            now()>=row.section.updatedAt && now()-row.section.updatedAt<=HOME_CACHE_MAX_AGE &&
            homeSafeSectionLabel(row.section.title) && row.section.books.isNotEmpty() &&
            row.section.books.all{it.sid==row.section.providerId&&homeSafeBook(it)}
    private fun persist(){
        // The selected source is first on disk, so other providers can't evict its current content.
        val rows=cache.values.filter(::valid).sortedWith(
            compareByDescending<RecommendationCacheEntry>{it.section.providerId==selectedId}.thenByDescending{it.section.updatedAt}).take(SELECTED_CACHE_ROWS)
        cache.keys.retainAll(rows.map{it.section.id}.toSet())
        currentSession.retainAll(cache.keys)
        runCatching{writeCache(encodeRecommendationCache(rows,SELECTED_SECTION_BOOKS,SELECTED_CACHE_ROWS))}
    }
    private fun publish(){
        cache.entries.removeAll{!valid(it.value)}
        val p=selected()
        val plan=p?.let(::tasks).orEmpty().map{it.id}
        val order=plan.withIndex().associate{it.value to it.index}
        sections=cache.values.filter{it.section.providerId==selectedId}.sortedBy{order[it.section.id]?:Int.MAX_VALUE}
            .map{r->r.section.copy(loading=false,error=null,cached=r.section.id !in currentSession)}
        hasMore=p!=null && tasks(p).any { it.id !in attempted && it.id !in cache }
    }
    private fun diagnostic(task:DiscoveryTask,msg:String){
        records[task.id]=task.provider.id to HomeFeedDiagnostic(task.section().title,msg,now())
        diagnostics=records.values.groupBy({it.first},{it.second})
    }
    fun sourcesChanged(providers:List<Provider>){
        val enabled=providers.filter{it.active&&it.readUsable&&homeSafeSource(it)&&(it.discoveryUsable||it.searchUsable)}.distinctBy{it.id}
        if(initialized&&enabled==choices)return
        val fresh=enabled.associate{it.id to stableRulesFingerprint(it.rules)}
        val changed=(fingerprints.keys+fresh.keys).filter{fingerprints[it]!=fresh[it]}.toSet()
        fingerprints.clear();fingerprints.putAll(fresh);choices=enabled
        records.entries.removeAll{it.value.first in changed};diagnostics=records.values.groupBy({it.first},{it.second})
        if(!initialized){
            initialized=true
            selectedId=runCatching(readChoice).getOrDefault("")
            decodeRecommendationCache(runCatching(readCache).getOrDefault("[]"),SELECTED_SECTION_BOOKS,SELECTED_CACHE_ROWS)
                .filter(::valid).forEach{cache[it.section.id]=it}
        }
        cache.entries.removeAll{!valid(it.value)}
        currentSession.retainAll(cache.keys)
        if(selected()==null){
            selectedId=enabled.sortedWith(compareByDescending<Provider>{it.discoveryUsable}
                .thenByDescending{healthPriority(it.id)}).firstOrNull()?.id.orEmpty()
            runCatching{writeChoice(selectedId)}
        }
        attempted.clear();needsLoad=true
        cancel()
        publish();persist()
        if(homeVisible)startInitial()
    }
    fun choose(id:String){
        if(id==selectedId||choices.none{it.id==id})return
        cancel();selectedId=id;attempted.clear();needsLoad=true
        runCatching{writeChoice(id)}
        publish();persist()
        if(homeVisible)startInitial()
    }
    fun setHomeVisible(visible:Boolean){
        if(homeVisible==visible)return
        homeVisible=visible
        if(!visible){needsLoad=needsLoad||loading;cancel();publish();persist()}
        else if(needsLoad||sections.isEmpty()||sections.any{now()-it.updatedAt>=SELECTED_CACHE_FRESH})startInitial()
    }
    private fun cancel(){
        generation++;job?.cancel();job=null;runningTarget=null;loading=false;loadingSection=null
    }
    private fun launchFor(p:Provider,section:String?=null,block:suspend (Int)->Unit){
        cancel()
        val gen=generation
        runningTarget=p.id;loading=true;loadingSection=section
        job=scope.launch {
            try{block(gen)}
            finally{if(generation==gen){loading=false;loadingSection=null;runningTarget=null;publish();persist()}}
        }
    }

    private suspend fun collect(task:DiscoveryTask,gen:Int,force:Boolean=false){
        val id=task.id
        val prior=cache[id]
        if(task.page==1&&!force&&prior!=null&&valid(prior)&&now()-prior.section.updatedAt<SELECTED_CACHE_FRESH){
            if(task.provider.id==selectedId)attempted+=id
            return
        }
        if(task.provider.id==selectedId)attempted+=id
        try{
            val result=withTimeoutOrNull(SELECTED_REQUEST_TIMEOUT){fetch(task)}
                ?: throw java.io.IOException("Read timed out")
            ensureGeneration(gen)
            val all=result.mapNotNull(::normalizedComicBook).filter{homeSafeBook(it)&&it.sid==task.provider.id}
                .distinctBy{it.sid to it.url}
            val old=if(task.page>1)prior?.section?.books.orEmpty() else emptyList()
            val new=all.filter{b->old.none{it.url==b.url}}
            val books=(old+new).take(SELECTED_SECTION_BOOKS)
            val next=task.rule?.let{discoveryPageAddress(task.provider,it,task.page+1)}!=null &&
                task.page<SELECTED_MAX_PAGES&&books.size<SELECTED_SECTION_BOOKS&&new.isNotEmpty()
            if(new.isNotEmpty()){
                val fingerprint=fingerprints[task.provider.id]?:return
                cache[id]=RecommendationCacheEntry(fingerprint,task.section().copy(books=books,updatedAt=now(),
                    page=task.page,canLoadMore=next))
                currentSession+=id
                diagnostic(task,"成功 · ${new.size} 部漫画")
            }else{
                if(task.page>1&&prior!=null)cache[id]=prior.copy(section=prior.section.copy(canLoadMore=false))
                if(task.page==1)currentSession.remove(id)
                diagnostic(task,if(result.isEmpty())"网站返回空栏目" else "没有新增可展示漫画")
            }
        }catch(e:CancellationException){throw e}
        catch(e:Exception){
            ensureGeneration(gen)
            if(task.page==1)currentSession.remove(id)
            diagnostic(task,sourceDiagnostic(e.message))
        }
        publish();persist()
    }
    private suspend fun ensureGeneration(gen:Int){
        currentCoroutineContext().ensureActive()
        if(gen!=generation)throw CancellationException("图源已切换")
    }
    private suspend fun firstBatch(p:Provider,gen:Int,force:Boolean){
        val feeds=tasks(p)
        if(feeds.isEmpty()){
            records["none:${p.id}"]=p.id to HomeFeedDiagnostic("推荐栏目","未提供可用推荐栏目",now())
            diagnostics=records.values.groupBy({it.first},{it.second})
        }
        for(batch in feeds.take(SELECTED_SECTION_BATCH).chunked(3))coroutineScope{
            batch.map{task->async{collect(task,gen,force)}}.awaitAll()
        }
        // Search is only a labelled fallback, and only ever from this source.
        val discovered=cache.values.filter{it.section.providerId==p.id&&!it.section.searchFallback}
            .flatMap{it.section.books}.distinctBy{it.url}.size
        if(discovered<8&&p.searchUsable){
            collect(DiscoveryTask(p,null,"漫画"),gen,force)
        }
    }
    private fun startInitial(force:Boolean=false){
        val p=selected()?:return
        if(!homeVisible)return
        needsLoad=false
        launchFor(p){gen->
            if(!force&&debounceMs>0)delay(debounceMs)
            firstBatch(p,gen,force)
        }
    }
    fun refresh(){
        if(!homeVisible||loading)return
        startInitial(true)
    }
    /** Explicit diagnostics retry also works off Home, without changing the visible choice. */
    fun retry(providerId:String){
        val p=choices.firstOrNull{it.id==providerId}?:return
        launchFor(p){gen->firstBatch(p,gen,true)}
    }
    fun loadMore(){
        val p=selected()?:return
        if(!homeVisible||loading)return
        val pending=tasks(p).filter{it.id !in attempted && it.id !in cache}.take(SELECTED_SECTION_BATCH)
        if(pending.isEmpty())return
        launchFor(p){gen->for(batch in pending.chunked(3))coroutineScope{batch.map{task->async{collect(task,gen)}}.awaitAll()}}
    }
    fun loadMore(sectionId:String){
        val p=selected()?:return
        if(!homeVisible||loading)return
        val section=sections.firstOrNull{it.id==sectionId&&it.canLoadMore}?:return
        val task=tasks(p).firstOrNull{it.id==sectionId}?:return
        val page=section.page.coerceAtLeast(1)+1
        if(page>SELECTED_MAX_PAGES||task.rule?.let{discoveryPageAddress(p,it,page)}==null)return
        launchFor(p,sectionId){gen->collect(task.copy(page=page),gen)}
    }
}
