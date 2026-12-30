@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package cn.mist.reader

import android.content.*
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.provider.DocumentsContract
import android.util.AtomicFile
import android.widget.Toast
import androidx.compose.runtime.*
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.*
import java.util.UUID
import java.util.zip.ZipInputStream
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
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
    Discover,
    Settings,
    Search,
    Sources,
    SourceBrowse,
    Downloads,
    Cache,
    Detail,
    Reader,
}

class Library(val host: Main, val scope: CoroutineScope, private val allowStartupResume:Boolean=true) {
    val prefs = host.getSharedPreferences("display", Context.MODE_PRIVATE)
    val files = host.filesDir
    val providerFile = AtomicFile(File(files, "providers.json"))
    val writes = Dispatchers.IO.limitedParallelism(1)
    private val sourceLock = Mutex()
    private val subscriptionFile = AtomicFile(File(files, "source-subscriptions.json"))
    private val sourceHealthFile=AtomicFile(File(files,"source-health.json"))
    private var retainedSourceHealth=emptyMap<String,SourceHealth>()
    var sourceHealthArchive by mutableStateOf(validatedHealthArchive(prefs.getString("sourceHealthArchive43",null)))
        private set
    private val healthWriteMonitor=Any()
    private var healthWriteRunning=false
    private var healthWriteRevision=0L
    private var pendingHealthSnapshot=emptyMap<String,SourceHealth>()
    private var healthSaveWarned=false
    private var readerSourceProof:Pair<String,String>?=null
    private val batchReportedIds=mutableSetOf<String>()
    private val batchValidationResults=mutableMapOf<String,SourceHealthTone>()
    private var sourceTestSkipped=0
    private var subscriptionReadBlocked = false
    var subscriptions by mutableStateOf<List<SourceSubscription>>(emptyList())
        private set
    var subscriptionBusy by mutableStateOf<String?>(null)
        private set
    private var previewSubscriptionAddress: String? = null
    private val recommendationPrefs = host.getSharedPreferences("recommendation_cache", Context.MODE_PRIVATE)
    private var recommendationProof50 by mutableStateOf(validatedRecommendationEvidence50(
        recommendationPrefs.getString("discovery_proof_50",null),System.currentTimeMillis()))
    private var excludedRecommendations50 by mutableStateOf(
        recommendationPrefs.getStringSet("excluded_recommendations_50",emptySet())?.toSet().orEmpty())
    private val recommendationFingerprints50=mutableMapOf<String,Pair<Map<String,String>,String>>()
    private fun recommendationFingerprint50(p:Provider):String=
        recommendationFingerprints50[p.id]?.takeIf{it.first===p.rules||it.first==p.rules}?.second
            ?:effectiveSourceFingerprint(p.rules).also{recommendationFingerprints50[p.id]=p.rules to it}
    private var explicitRecommendations50 by mutableStateOf(
        recommendationPrefs.getStringSet("explicit_recommendations_50",emptySet())?.toSet().orEmpty())
    var sourceBrowseId by mutableStateOf("")
        private set
    fun openSourceBrowse(id:String){
        if(providers.none{it.id==id})return
        sourceBrowseId=id
        go(Screen.SourceBrowse)
    }
    private fun hasRecommendationProof50(p:Provider)= recommendationEvidence50(p,sourceInfo[p.id],
        recommendationProof50[p.id],System.currentTimeMillis(),recommendationFingerprint50(p))
    private fun defaultRecommendationProof50(p:Provider)=defaultRecommendationEvidence50(p,sourceInfo[p.id],
        recommendationProof50[p.id],System.currentTimeMillis(),recommendationFingerprint50(p))
    fun recommendationIncluded50(p:Provider):Boolean =
        p.active&&p.readUsable&&p.id !in excludedRecommendations50&&hasRecommendationProof50(p)&&
            (p.id in explicitRecommendations50||defaultRecommendationProof50(p))
    fun recommendationLabel50(p:Provider):String=when{
        !p.discoveryUsable->"未声明推荐"
        hasRecommendationProof50(p)&&!recommendationIncluded50(p)->"推荐已确认 · 未加入"
        hasRecommendationProof50(p)->"推荐已确认"
        p.id in excludedRecommendations50->"未加入 · 尚未确认"
        else->"推荐尚未确认"
    }
    fun updateRecommendationInclusion50(p:Provider,include:Boolean){
        if(!sameEffectiveSourceRules(sourceRulesById[p.id],p.rules))return
        excludedRecommendations50=if(include)excludedRecommendations50-p.id else excludedRecommendations50+p.id
        explicitRecommendations50=if(include)explicitRecommendations50+p.id else explicitRecommendations50-p.id
        recommendationPrefs.edit().putStringSet("excluded_recommendations_50",excludedRecommendations50)
            .putStringSet("explicit_recommendations_50",explicitRecommendations50).apply()
        if(ready)onDiscoverySourcesChanged()
        notify(when{
            !include -> "已移出推荐"
            hasRecommendationProof50(p) -> "已加入推荐"
            else -> "已启用推荐，等待有效栏目验证"
        })
    }
    fun setHomeRecommendation50(p:Provider) {
        if(!sameEffectiveSourceRules(sourceRulesById[p.id],p.rules))return
        if(!hasRecommendationProof50(p)){notify("请先加载有效推荐栏目");return}
        excludedRecommendations50=excludedRecommendations50-p.id
        if(!defaultRecommendationProof50(p))explicitRecommendations50=explicitRecommendations50+p.id
        recommendationPrefs.edit().putStringSet("excluded_recommendations_50",excludedRecommendations50)
            .putStringSet("explicit_recommendations_50",explicitRecommendations50).apply()
        onDiscoverySourcesChanged()
        discovery.choose(p.id)
        go(Screen.Home)
    }
    internal fun noteBrowseRecommendation50(p:Provider,feed:DiscoveryFeedRule,rows:List<Book>) {
        if(!p.active||!p.discoveryUsable||
            !sameEffectiveSourceRules(sourceRulesById[p.id],p.rules)||
            providers.none{it.id==p.id&&it.active}||
            discoveryFeeds(p).none{it==feed})return
        val valid=rows.asSequence().mapNotNull(::normalizedComicBook).filter{it.sid==p.id&&it.url.isNotBlank()}.distinctBy{it.url}.take(4000).toList()
        val count=valid.size
        if(count==0)return
        val defaultCount=if(homeSafeSource(p)&&homeSafeSectionLabel(feed.title))valid.count(::homeSafeNormalizedBook)else 0
        recordRecommendationEvidence50(p,count,defaultCount)
    }
    private fun recordRecommendationProbe50(p:Provider,health:SourceHealth){
        val samples=health.stages.filter{it.label=="发现"&&it.outcome=="通过"}.mapNotNull{stage->
            val count=Regex("获取 ([0-9]+) 部有效漫画").find(stage.detail)?.groupValues?.get(1)?.toIntOrNull()
            val safe=Regex("默认可展示 ([0-9]+)").find(stage.detail)?.groupValues?.get(1)?.toIntOrNull()
            if(count!=null&&safe!=null&&count in 1..4000&&safe in 0..count)count to safe else null
        }
        if(samples.isNotEmpty())recordRecommendationEvidence50(p,samples.maxOf{it.first},samples.maxOf{it.second})
    }
    private fun recordRecommendationEvidence50(p:Provider,count:Int,defaultCount:Int){
        val now=System.currentTimeMillis()
        val fingerprint=recommendationFingerprint50(p)
        val old=recommendationProof50[p.id]
        if(old?.fingerprint==fingerprint&&now>=old.checkedAt&&now-old.checkedAt<10*60*1000L&&
            (defaultCount==0||now>=old.defaultCheckedAt&&now-old.defaultCheckedAt<10*60*1000L))return
        val retained=old?.takeIf{it.fingerprint==fingerprint&&freshRecommendationTime50(it.defaultCheckedAt,now)}
        val actualDefault=if(defaultCount>0)defaultCount else retained?.defaultCount?:0
        val defaultAt=if(defaultCount>0)now else retained?.defaultCheckedAt?:0L
        recommendationProof50=(recommendationProof50.filterValues{freshRecommendationTime50(it.checkedAt,now)}+
            (p.id to SourceRecommendationEvidence50(fingerprint,now,maxOf(count,actualDefault),actualDefault,defaultAt)))
            .entries.sortedByDescending{it.value.checkedAt}.take(12_000).associate{it.key to it.value}
        recommendationPrefs.edit().putString("discovery_proof_50",encodeRecommendationEvidence50(recommendationProof50)).apply()
        if(ready)discovery.healthChanged()
    }
    private val discovery = SelectedDiscoveryController(scope, fetch = { task ->
        network {
            if(task.rule!=null) SourceRouter.discover(task.provider,task.rule,page=task.page)
            else task.query?.let{SourceRouter.search(task.provider,it,1)} ?: emptyList()
        }
    }, readCache={ recommendationPrefs.getString("home_rows_42",null)
            ?: recommendationPrefs.getString("home_rows_41","[]") ?: "[]" },
        writeCache={ value -> recommendationPrefs.edit().putString("home_rows_42",value).apply() },
        readChoice={ recommendationPrefs.getString("home_source_42","") ?: "" },
        writeChoice={ recommendationPrefs.edit().putString("home_source_42",it).apply() },
        healthPriority={ id -> when(sourceInfo[id]?.status) {
            "正常" -> 10
            "失败","仅预览","需要授权","原生待适配" -> -10
            "待检查","网络异常","暂无匹配" -> -2
            else -> 0
        } },
        readManualChoice={recommendationPrefs.getBoolean("home_manual_choice_43",true)},
        writeManualChoice={recommendationPrefs.edit().putBoolean("home_manual_choice_43",it).apply()},
        recommendationEligible={p->recommendationIncluded50(p)},
        recommendationVerified=::noteBrowseRecommendation50,
        permitMarkedSource={id->id in explicitRecommendations50&&id !in excludedRecommendations50},
        defaultChoiceAllowed={p->defaultRecommendationProof50(p)})
    val discoverySources:List<Provider> get()=discovery.choices
    val discoverySelectedId:String get()=discovery.selectedId
    fun selectDiscoverySource(id:String)=discovery.choose(id)
    val discoverySections:List<DiscoverySection> get()=discovery.sections
    internal val discoveryPresentation:HomePresentation get()=discovery.presentation
    val discoveryLoading:Boolean get()=discovery.loading
    val discoveryManualRefreshing:Boolean get()=discovery.manualRefreshing
    val discoveryLoadingMoreSections:Boolean get()=discovery.loadingMoreSections
    val discoveryLoadingSection:String? get()=discovery.loadingSection
    val discoveryCapableSources:Int get()=discovery.capableSources
    val discoveryStatus:String get()=discovery.status
    val discoveryHasMore:Boolean get()=discovery.hasMore
    val discoveryFailedSections:Set<String> get()=discovery.failedSections
    fun refreshDiscovery()=discovery.refresh()
    fun refreshDiscoveryHealth()=discovery.healthChanged()
    internal val discoveryDiagnostics:Map<String,List<HomeFeedDiagnostic>> get()=discovery.diagnostics
    fun retryDiscovery(providerId:String)=discovery.retry(providerId)
    fun loadMoreDiscovery()=discovery.loadMore()
    fun loadMoreDiscovery(sectionId:String)=discovery.loadMore(sectionId)
    private fun onDiscoverySourcesChanged() {
        if(ready) {
            // Synchronize providers before exposing Home; no stale snapshot restart.
            discovery.sourcesChanged(providers.filter { it.active && it.readUsable &&
                sourceReasons.containsKey(it.id) && sourceReasons[it.id]==null })
            discovery.setHomeVisible(screen==Screen.Home)
        }
    }
    private val chapterFingerprints=LinkedHashMap<String,Pair<Map<String,String>,String>>()
    private var pendingSourceImportJob:Job?=null
        private set
    val sourceImportCancelable:Boolean get()=importing && pendingSourceImportJob?.isActive==true && !sourcesSaving
    fun cancelPendingSourceImport() { if(sourceImportCancelable)pendingSourceImportJob?.cancel() }

    private var sourceTestJob: Job? = null
    private var sourceTestGeneration = 0
    private var sourceTestCompleted by mutableStateOf(false)
    var sourceTestCompletion by mutableIntStateOf(0)
        private set
    private val sourceValidationQueue=SourceValidationQueue()
    private val sourceValidationJobs=mutableMapOf<String,Deferred<SourceHealth>>()
    // Instrumentation can inject a deterministic offline result; production uses the native probe.
    internal var sourceHealthProbeOverride:(suspend (Provider,String)->SourceHealth)?=null
    private var sourceRulesById = emptyMap<String, Map<String,String>>()
    private var sourceWriteJob: Job? = null
    private var sourceRevision = 0L
    private var durableProviders = emptyList<Provider>()
    private var durableSourceReasons = emptyMap<String, String?>()
    var sourceReasons by mutableStateOf<Map<String, String?>>(emptyMap())
        private set
    val failedSourceIds: Set<String>
        get() = if(testingSources || !sourceTestCompleted)emptySet() else sourceInfo.filterValues { it.status == "失败" }.keys
            .intersect(batchReportedIds).intersect(providers.map { it.id }.toSet())
    var sourceTestDone by mutableIntStateOf(0)
        private set
    var sourceTestTotal by mutableIntStateOf(0)
        private set
    private var updateJob: Job? = null
    private var orphanRecoveryJob49:Job?=null
    internal var rebindMutationBusy501 by mutableStateOf(false)
        private set
    internal var restoreMutationBusy502 by mutableStateOf(false)
        private set
    internal val readingMutationBusy502:Boolean get()=rebindMutationBusy501||restoreMutationBusy502||deletingLocalCopy
    internal val shelfMutationBusy501:Boolean get()=cacheMutationBusy501||readingMutationBusy502
    private val orphanRecoveryLock49=Mutex()
    private val recoveredFavoriteAliases49=linkedMapOf<Pair<String,String>,Book>()
    private var favoriteCatalogs49=decodeValue<Map<String,List<Chapter>>>(
        prefs.getString("favoriteCatalogs49","{}"),emptyMap()).entries.toList().takeLast(120).associate{it.key to it.value}

    private var backupJob: Job? = null
    private val backupLock=Mutex()
    private var historySaveJob: Job? = null
    private var historyDirty=false
    private var historyRevision=0L
    private val readingOwnerKeys501=ReadingOwnerKeys501()
    private val readingOwners501=ReadingOwners501(readingOwnerKeys501)
    private val settingsListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key != null && (key.startsWith("appearance_") || key.startsWith("reader.") ||
                key in portablePreferenceKeys)) scheduleBackup()
    }
    private var searchGeneration = 0
    private val sourceSearchPages = mutableMapOf<String,SourceSearchProgress>()
    var canSearchMore by mutableStateOf(false)
        private set
    private var sourceReadBlocked=false
    private var downloadRevision=0L
    private var downloadCommittedRevision=0L
    private var downloadSaveJob:Job?=null
    private val precedingIndexMutation501=ShelfIndexCoordinator501.active
    internal var cacheMutationBusy501 by mutableStateOf(false)
        private set
    private var pauseAfterCacheMutation501=false
    internal var pendingCacheCleanup501 by mutableStateOf(
        prefs.getStringSet("pendingCacheCleanup501",emptySet()).orEmpty().filter(::validCacheFolder501).toSet())
        private set
    private var cacheCleanupJob501:Job?=null
    private var committedCacheCleanup501=pendingCacheCleanup501
    internal var pendingLocalCleanup502 by mutableStateOf(
        prefs.getStringSet("pendingLocalCleanup502",emptySet()).orEmpty().filter(::validLocalCopyId502).toSet())
        private set
    private var localCleanupJob502:Job?=null
    internal var cacheIntegrity501 by mutableStateOf<Map<String,Boolean>>(emptyMap())
        private set
    private val cachedDecodeFailures501=mutableMapOf<String,MutableSet<Int>>()
    private val visibleCacheChecks502=Semaphore(2)
    private val cacheStamps502=object:LinkedHashMap<String,CacheStamp502>(64,.75f,true){
        override fun removeEldestEntry(eldest:MutableMap.MutableEntry<String,CacheStamp502>?)=size>512
    }
    // Deterministic instrumentation seams for the real cache worker and index
    // transaction. Production defaults always use the native engine and disk.
    internal var cacheCatalogOverride501:(suspend (Provider,Book)->Pair<Book,List<Chapter>>)?=null
    internal var cachePagesOverride501:(suspend (Provider,Book,Chapter)->List<String>)?=null
    internal var cacheImageOverride501:(suspend (String)->ByteArray)?=null
    internal var cacheIndexPermit501:((CacheIndexSnapshot501)->Boolean)?=null
    var searchConcurrency by mutableIntStateOf(prefs.getInt("searchConcurrency",8).coerceIn(2,8))
        private set
    var sourcesSaving by mutableStateOf(false)
        private set
    var previewSources by mutableStateOf<List<Provider>>(emptyList())
        private set
    var previewImportReport by mutableStateOf<SourceImportBatch?>(null)
        private set
    var importSummary by mutableStateOf("")
        private set
    var lastImportDiagnostics by mutableStateOf(validatedImportDiagnostics(prefs.getString("lastSourceImportDiagnostics",null)))
        private set
    var sourceImportAudit by mutableStateOf(validatedImportAudit(prefs.getString("sourceImportAudit42",null)))
        private set
    private var importAuditPreviewTime:Long?=null
    var sourceInfo by mutableStateOf<Map<String, SourceHealth>>(emptyMap())
        private set
    var testingSources by mutableStateOf(false)
        private set
    var smartSourceValidation by mutableStateOf(prefs.getBoolean("smartSourceValidation",true))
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
    private var alternativeBook=""
    private val alternativeAttempted=mutableSetOf<String>()
    private data class AlternativeCache(val rules:Map<String,String>,val time:Long,val books:List<Book>)
    private val alternativeCache=LinkedHashMap<Pair<String,String>,AlternativeCache>()
    var alternativeHasMore by mutableStateOf(false)
        private set
    var alternativeDone by mutableIntStateOf(0)
        private set
    var alternativeTotal by mutableIntStateOf(0)
        private set
    var alternativeReports by mutableStateOf<List<String>>(emptyList())
        private set
    var pendingAlternativeBook by mutableStateOf<Book?>(null)
        private set
    var pendingAlternativeChapters by mutableStateOf<List<Chapter>>(emptyList())
        private set
    var pendingAlternativeSameWork49 by mutableStateOf(false)
        private set
    var updating by mutableStateOf(false)
        private set
    val newUpdates: List<Book> get() = shelf.filter { (bookMeta[it.id]?.unreadUpdateCount() ?: 0) > 0 }
    var shelfUpdateFailures by mutableStateOf<Map<String,String>>(emptyMap())
        private set
    var shelfUpdateDone by mutableIntStateOf(0)
        private set
    var shelfUpdateTotal by mutableIntStateOf(0)
        private set
    var updateFrequency by mutableIntStateOf(prefs.getInt("updateFrequency", 0))
        private set
    var incognito by mutableStateOf(prefs.getBoolean("incognito", false))
        private set
    var autoBackup by mutableStateOf(prefs.getBoolean("autoBackup", false))
        private set
    var resumeOnStartup by mutableStateOf(prefs.getBoolean("resumeOnStartup",false))
        private set
    var remindFavorite by mutableStateOf(prefs.getBoolean("remindFavorite",true))
        private set
    var readerAlwaysOn by mutableStateOf(prefs.getBoolean("readerAlwaysOn",false))
        private set
    var readerShowStatusBar by mutableStateOf(prefs.getBoolean("readerShowStatusBar",true))
        private set
    var readerShowBottomInfo by mutableStateOf(readerBottomInfoPreference501(prefs))
        private set
    var readerAutoCrop by mutableStateOf(prefs.getBoolean("readerAutoCrop",false))
        private set
    var readerVolumePaging by mutableStateOf(prefs.getBoolean("readerVolumePaging",false))
        private set
    var readerSmartSwitch by mutableStateOf(prefs.getBoolean("readerSmartSwitch",true))
        private set
    var reduceMotionPreference by mutableStateOf(prefs.getBoolean("reduceMotionPreference",false))
        private set
    // SAF tree and document URIs belong to this device and must not be exported.
    var backupFolder by mutableStateOf(prefs.getString("backupFolderUri","").orEmpty())
        private set
    var lastBackupAt by mutableLongStateOf(prefs.getLong("localBackupAt",0L))
        private set
    var lastExternalBackupAt by mutableLongStateOf(prefs.getLong("externalBackupAt",0L))
        private set
    var backupFailure by mutableStateOf("")
        private set
    var backupCoverage501 by mutableStateOf("")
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
    private var backStack by mutableStateOf<List<Screen>>(emptyList())
    var navigationIsBack by mutableStateOf(false)
        private set
    val backPreview: Screen
        get() = backStack.lastOrNull() ?: Screen.Home
    var dark by mutableStateOf(prefs.getBoolean("dark", false))
    var reduce by mutableStateOf(prefs.getBoolean("reduce", false))
    var lens by mutableStateOf(prefs.getBoolean("lens", true))
    var immersive by mutableStateOf(prefs.getBoolean("immersive", true))
    var awake by mutableStateOf(prefs.getBoolean("awake", false))
    var touch by mutableStateOf(prefs.getBoolean("interfaceHaptics", true))
    var volume by mutableStateOf(prefs.getBoolean("volume", false))
    var showPage by mutableStateOf(prefs.getBoolean("showPage", true))
    var mode by mutableIntStateOf(prefs.getInt("mode", 0))
    var light by mutableIntStateOf(if (prefs.getInt("light", 1) == 2) 2 else 1)
    var manual by mutableFloatStateOf(prefs.getFloat("manual", 0.65f))
    var gap by mutableStateOf(prefs.getBoolean("gap", false))
    var flip by mutableStateOf(prefs.getBoolean("flip", false))
    var shelf by mutableStateOf(decode<Book>(prefs.getString("shelf", "[]")!!))
    var history by mutableStateOf(decode<Spot>(prefs.getString("recent", "[]")!!))
    private var historySavedSnapshot=history
    private var dockResumeCleared50 by mutableStateOf(prefs.getBoolean("dockResumeCleared50",false))
    private var sessionReadingSpot by mutableStateOf<Spot?>(null)
    private var sessionReadingOffset=0
    private var actualReadingRequest=-1
    private var actualReadingBook:Book?=null
    private val remindedFavorites=mutableSetOf<String>()
    var favoritePrompt by mutableStateOf<Book?>(null)
        private set
    private var startupResumeAttempted=false
    var marks by mutableStateOf(decode<Spot>(prefs.getString("marks", "[]")!!))
    // Unlike history, removed local books are not capped at 100 entries. Keep
    // their original metadata and media reachable even after unfavoriting.
    private var retainedLocalBooks by mutableStateOf(decode<Book>(prefs.getString("retainedLocalBooks","[]")!!))
    val localCopies:List<Book> get() =
        (shelf+retainedLocalBooks+history.map{it.book}+marks.map{it.book})
            .filter{it.local&&it.id.matches(Regex("[0-9]+"))&&it.pages?.isNotEmpty()==true}
            .distinctBy{it.id}
    private var deletingLocalCopy by mutableStateOf(false)
    var saved by mutableStateOf(decode<Saved>(prefs.getString("saved", "[]")!!))
    var providers by mutableStateOf<List<Provider>>(emptyList())
    var ready by mutableStateOf(false)
    var query by mutableStateOf("")
    var activeQuery = ""
    var results by mutableStateOf<List<Book>>(emptyList())
    var pending by mutableIntStateOf(0)
    var searchPage by mutableIntStateOf(0)
        private set
    var searchRevision49 by mutableIntStateOf(0)
        private set
    var searchFocusRequested49 by mutableStateOf(false)
        private set
    var searchHistory49 by mutableStateOf(if(incognito)emptyList()else readSearchHistory49())
        private set
    var searchFailureCount49 by mutableIntStateOf(0)
        private set
    var searchJob: Job? = null
        private set

    private fun readSearchHistory49():List<String> = runCatching {
        normalizeSearchHistory49(decode<String?>(prefs.getString(SearchHistoryKey49,"[]").orEmpty()).filterNotNull())
    }.getOrDefault(emptyList())
    private fun storeSearchHistory49(value:List<String>){
        if(incognito)return
        searchHistory49=value
        prefs.edit().putString(SearchHistoryKey49,gson.toJson(value)).apply()
    }
    fun clearSearchHistory49(){storeSearchHistory49(emptyList())}
    fun removeSearchHistory49(word:String){storeSearchHistory49(forgetSearchWord49(searchHistory49,word))}
    fun consumeSearchFocus49(){searchFocusRequested49=false}
    /** Editing a submitted word starts a fresh, unsubmitted session; late responses
     * from the previous word cannot populate cards or advance its old cursors. */
    fun editSearchQuery501(value:String){
        val next=value.take(160)
        if(query==next)return
        query=next
        if(activeQuery.isNotEmpty()&&normalizeSearchWord49(next)!=activeQuery)
            resetSourceSearch()
    }
    fun stopSearch49(){
        searchGeneration++
        searchJob?.cancel()
        pending=0
    }
    private fun refreshSearchPrivacy49(){
        // A private session must not render a previous ordinary query or result, and
        // no old history is loaded from disk while private. Leaving privacy restores
        // only ordinary history, never the private query/result collection.
        query="";activeQuery=""
        searchHistory49=if(incognito)emptyList()else readSearchHistory49()
        resetSourceSearch()
    }
    var current by mutableStateOf(stories.first())
    var chapters by mutableStateOf<List<Chapter>>(emptyList())
    var part by mutableIntStateOf(0)
    var pages by mutableStateOf<List<String>>(emptyList())
    var pos by mutableIntStateOf(0)
    var requestId by mutableIntStateOf(0)
    /** Only an explicit chapter request/reload, not a continuous crossing, resets viewport. */
    var readerWindowRevision by mutableIntStateOf(0)
        private set
    private val readerCatalog=ReaderCatalog49()
    private val readerPageMetadata50=ReaderPageMetadata50()
    var readerRefreshRequestId by mutableIntStateOf(-1)
        private set
    var busy by mutableStateOf(false)
    var error by mutableStateOf("")
    var loading: Job? = null
    private var loadingGeneration=0
    private val smartSwitchBudget=SmartSwitchBudget()
    private var imageFailureProbeRequest=-1
    private var imageFailureRequest=-1
    private val terminalImageFailures=mutableSetOf<String>()
    private var terminalImageAccessBlocked=false
    var transfer: Job? = null
    private val resumeTransfer=DownloadResumeBarrier()
    private var transferTaskId:String?=null
    var progress by mutableStateOf("")
    var importing by mutableStateOf(false)
    var sourceImportPhase by mutableStateOf("")
        private set
    var offlineOnly = false
    var lastBack = 0L
    var sheet by mutableStateOf("")
    var sourceText by mutableStateOf("")
    var shelfSort by mutableIntStateOf(prefs.getInt("shelfSort",0).coerceIn(0,2))
        private set
    fun changeShelfSort(value:Int){
        shelfSort=value.coerceIn(0,2)
        prefs.edit().putInt("shelfSort",shelfSort).apply()
    }
    var shelfFilter by mutableIntStateOf(0)
    var shelfTerm by mutableStateOf("")
    var shelfOrder by mutableIntStateOf(0)

    init {
        migrateReaderBottomInfo501(prefs)
        prefs.registerOnSharedPreferenceChangeListener(settingsListener)
        scope.coroutineContext[Job]?.invokeOnCompletion {
            prefs.unregisterOnSharedPreferenceChangeListener(settingsListener)
        }
        scope.launch {
            precedingIndexMutation501?.let{gate->
                gate.await()
                // Constructor state may predate the preceding durable commit.
                shelf=decode<Book>(prefs.getString("shelf","[]").orEmpty())
                retainedLocalBooks=decode<Book>(prefs.getString("retainedLocalBooks","[]").orEmpty())
                history=decode<Spot>(prefs.getString("recent","[]").orEmpty())
                historySavedSnapshot=history
                marks=decode<Spot>(prefs.getString("marks","[]").orEmpty())
                bookMeta=decodeValue<Map<String,BookMeta>>(prefs.getString("bookMeta","{}"),emptyMap())
                saved=decode<Saved>(prefs.getString("saved","[]").orEmpty())
                queue=decode<DownloadTask>(prefs.getString("downloadQueue","[]").orEmpty()).map{
                    if(it.status=="下载中"||it.status=="等待")it.copy(status="已暂停")else it
                }
                pendingCacheCleanup501=prefs.getStringSet("pendingCacheCleanup501",emptySet()).orEmpty()
                    .filter(::validCacheFolder501).toSet()
                committedCacheCleanup501=pendingCacheCleanup501
                pendingLocalCleanup502=prefs.getStringSet("pendingLocalCleanup502",emptySet()).orEmpty().filter(::validLocalCopyId502).toSet()
            }
            val loaded=withContext(writes) {
                var warning=""
                val items=try {
                    val raw=providerFile.openRead().use { readLimit(it,SOURCE_STORAGE_LIMIT) }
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
                Triple(items, warning, items.associate { it.id to it.enableUnsupportedReason })
            }
            providers=loaded.first
            durableProviders=providers
            sourceRulesById=providers.associate { it.id to it.rules }
            sourceReasons=loaded.third
            durableSourceReasons=sourceReasons
            retainedSourceHealth=withContext(SourceHealthPersistence.writes) {
                val pending=SourceHealthPersistence.get(sourceHealthFile.baseFile.path)
                if(pending!=null)return@withContext matchingSourceHealth(pending,loaded.first)
                try {
                    val raw=sourceHealthFile.openRead().use { readLimit(it,SOURCE_STORAGE_LIMIT) }
                    runCatching { validatedSourceHealth(raw.toString(Charsets.UTF_8),loaded.first) }.getOrElse {
                        // Diagnostics are reconstructible; preserve corrupt original separately.
                        runCatching { File(files,"source-health-recovery-${System.currentTimeMillis()}.json").writeBytes(raw) }
                        emptyMap()
                    }
                } catch (_:Exception) { emptyMap() }
            }
            val upgradedHealth=upgradeSourceHealthEvidence(retainedSourceHealth,loaded.first)
            val evidenceChanged=upgradedHealth!=retainedSourceHealth
            retainedSourceHealth=upgradedHealth
            sourceInfo=retainedSourceHealth
            if(evidenceChanged)saveSourceHealth()
            if(loaded.second.isNotBlank()) notify(loaded.second)
            subscriptions = withContext(writes) {
                try {
                    subscriptionFile.openRead().use {
                        validatedSubscriptions(String(readLimit(it,SOURCE_STORAGE_LIMIT),Charsets.UTF_8))
                    }
                } catch (e:java.io.FileNotFoundException) {
                    subscriptionReadBlocked=subscriptionFile.baseFile.exists() ||
                        File(subscriptionFile.baseFile.path+".bak").exists()
                    emptyList()
                } catch (_:Exception) {
                    subscriptionReadBlocked=true
                    emptyList()
                }
            }
            if(subscriptionReadBlocked) notify("订阅记录无法读取，原文件已保留，暂不能修改订阅")
            try { migrate() }
            catch(e:CancellationException) { throw e }
            catch(e:Exception) { notify("旧版迁移暂不可用，已保留原始记录") }
            migrateBookOwnership48()
            migrateReadingProgress50()
            // A queued repair can coexist with its original damaged completed record.
            // Do not drop it on restart; the worker rechecks actual files before skipping.
            saveQueue()
            ready = true
            retryCacheCleanup501()
            maybeResumeStartup()
            onDiscoverySourcesChanged()
            if (autoBackup) scheduleBackup()
            if (updateFrequency > 0 && wifiConnected(host)) maybeUpdateShelf()
            while (isActive) {
                delay(15 * 60 * 1000L)
                if (updateFrequency > 0 && wifiConnected(host)) maybeUpdateShelf()
            }
        }
    }

    private suspend fun migrateBookOwnership48(){
        val oldBooks=shelf+retainedLocalBooks+history.map{it.book}+marks.map{it.book}+saved.map{it.book}+queue.map{it.book}
        val aliases=uniquelyOwnedLegacyIds(oldBooks)
        if(oldBooks.none{canonicalOwnedBook(it)!=it})return
        val books=shelf.map(::canonicalOwnedBook).distinctBy{it.sid to it.id}
        val local=retainedLocalBooks.map(::canonicalOwnedBook)
        val recent=history.map{it.copy(book=canonicalOwnedBook(it.book))}
        val bookmarks=marks.map{it.copy(book=canonicalOwnedBook(it.book))}
        val downloads=saved.map{it.copy(book=canonicalOwnedBook(it.book))}
        val tasks=queue.map{it.copy(book=canonicalOwnedBook(it.book))}
        val metadata=migrateOwnedValues(bookMeta,aliases)
        val coverMap=decodeValue<Map<String,String>>(prefs.getString("shelfCoverOverrides","{}"),emptyMap())
        val covers=migrateOwnedValues(coverMap,aliases)
        val scrolls=migratedOwnedScrolls(prefs.getString("reader.scrolls","[]")?:"[]",aliases,
            history+marks+saved.map{Spot(it.book,it.chapter,0,it.count)})
        // One preference transaction; no download file or cover is moved or deleted.
        val ok=withContext(writes){
            prefs.edit().putString("shelf",gson.toJson(books)).putString("retainedLocalBooks",gson.toJson(local))
                .putString("recent",gson.toJson(recent)).putString("marks",gson.toJson(bookmarks))
                .putString("saved",gson.toJson(downloads)).putString("downloadQueue",gson.toJson(tasks))
                .putString("bookMeta",gson.toJson(metadata)).putString("shelfCoverOverrides",gson.toJson(covers))
                .putString("reader.scrolls",scrolls).commit()
        }
        if(ok){
            shelf=books;retainedLocalBooks=local;history=recent;historySavedSnapshot=recent
            marks=bookmarks;saved=downloads;queue=tasks;bookMeta=metadata
            reloadOwnedCovers(this)
        }else notify("旧阅读记录归属升级暂未保存，原文件仍保留")
    }

    private fun progressOwners50():List<Book> = shelf+retainedLocalBooks+saved.map{it.book}

    private fun retireTransientProgress50(removed:List<Spot>){
        if(removed.isEmpty())return
        forgetReaderOffsets50(this,removed)
        val retained=readingOwners501.ids(shelf,retainedLocalBooks,saved)+history.map{it.book.id}
        val retireIds=removed.map{it.book.id}.filterNot{it in retained}.toSet()
        val next=bookMeta-retireIds
        if(next!=bookMeta){bookMeta=next;saveMeta()}
    }

    private fun compactProgress50(keepLatest:Boolean=!dockResumeCleared50) {
        if(restoreMutationBusy502||deletingLocalCopy)return
        val compact=compactReadingSpotsWithKeys501(history,readingOwners501.get(shelf,retainedLocalBooks,saved),
            keepLatest,readingOwnerKeys501)
        if(compact!=history){
            val kept=compact.mapTo(HashSet()){readingOwnerKeys501.key(it.book)}
            val removed=history.filter{old->readingOwnerKeys501.key(old.book) !in kept}
            history=compact
            retireTransientProgress50(removed)
            historyDirty=true;historyRevision++
        }
    }

    /** Old local media discovered through legacy history must remain reachable
     * after conversion. An old private-mode user's stale Dock is not revived. */
    private suspend fun migrateReadingProgress50(){
        val local=(retainedLocalBooks+history.map{it.book}.filter{it.local&&it.pages?.isNotEmpty()==true&&
            it.id.matches(Regex("[0-9]+"))}).distinctBy{it.id}
        val wasPrivate=incognito
        val cleared=dockResumeCleared50||wasPrivate
        val compact=compactReadingSpots50(history,shelf+local+saved.map{it.book},!cleared)
        if(compact==history && local==retainedLocalBooks && !wasPrivate &&
            prefs.getBoolean("readingProgress50",false))return
        val ok=withContext(writes){
            prefs.edit().putString("recent",gson.toJson(compact))
                .putString("retainedLocalBooks",gson.toJson(local))
                .putBoolean("dockResumeCleared50",cleared).putBoolean("readingProgress50",true)
                .remove("incognito").commit()
        }
        if(ok){
            val removed=history.filter{old->compact.none{sameOwnedBook(old.book,it.book)}}
            history=compact;historySavedSnapshot=compact
            retainedLocalBooks=local;dockResumeCleared50=cleared
            if(wasPrivate){
                incognito=false;endReadingSession();refreshSearchPrivacy49()
                notify("5.0 不再保存浏览历史；收藏进度与最近续读可独立保存")
            }
            retireTransientProgress50(removed)
        }else notify("阅读进度升级未保存，旧记录已保留")
    }

    fun toggle(key: String, on: Boolean) {
        prefs.edit().putBoolean(key, on).apply()
        if(key!="native3") scheduleBackup()
    }

    internal var automaticUpdate502 by mutableStateOf(prefs.getBoolean("automaticUpdate502",true))
        private set
    internal var automaticReleaseOffer502 by mutableStateOf<ReleaseOffer50?>(null)
        private set
    private var automaticUpdateJob502:Job?=null
    fun changeAutomaticUpdate502(enabled:Boolean){
        automaticUpdate502=enabled
        prefs.edit().putBoolean("automaticUpdate502",enabled).apply()
        if(!enabled){automaticUpdateJob502?.cancel();automaticReleaseOffer502=null}
        else {
            prefs.edit().putBoolean("automaticUpdateSeen502",true).apply()
            checkAutomaticUpdate502()
        }
    }
    internal fun stopAutomaticUpdate502(){
        automaticUpdateJob502?.cancel()
        automaticUpdateJob502=null
    }
    internal fun checkAutomaticUpdate502(){
        if(!prefs.getBoolean("automaticUpdateSeen502",false)){
            // First run, including upgrades from old versions: no network.
            prefs.edit().putBoolean("automaticUpdateSeen502",true).apply()
            return
        }
        if(!automaticUpdate502||automaticUpdateJob502?.isActive==true)return
        automaticUpdateJob502=scope.launch{
            delay(1500)
            if(!ready||!automaticUpdate502||!host.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED))return@launch
            val now=System.currentTimeMillis()
            if(!automaticCheckDue502(now,prefs.getLong("automaticUpdateAttempt502",0L)))return@launch
            try{
                val installed=withContext(Dispatchers.IO){installedRelease50(host)}
                // The release channel is the exact stable package and public
                // maintainer certificate. Debug/test apps never auto-network.
                if(installed.packageName!="cn.mist.reader.next.preview.stable"||
                    installed.signerDigests!=setOf("a679c14066d985f24e169e2ccf6adb7a30bff180c04d295e745161b1754b8f3c"))return@launch
                if(!automaticUpdate502)return@launch
                prefs.edit().putLong("automaticUpdateAttempt502",now).apply()
                val found=withTimeoutOrNull(20_000){ReleaseTransport50().check(installed)}
                if(automaticUpdate502&&found!=null&&automaticReleaseOffer502?.version!=found.version){
                    automaticReleaseOffer502=found
                    notify("雾漫 ${found.version} 已发行，可前往关于雾漫查看")
                }
            }catch(e:CancellationException){throw e}
            catch(_:Exception){/* automatic errors are silent; manual check remains available */}
        }
    }

    fun notify(text: String) {
        Toast.makeText(host, text, Toast.LENGTH_SHORT).show()
    }

    private fun resetSourceSearch() {
        searchJob?.cancel()
        searchGeneration++
        pending = 0
        activeQuery = ""
        results = emptyList()
        searchPage = 0
        searchRevision49++
        searchFailureCount49=0
        sourceSearchPages.clear()
        canSearchMore=false
    }

    private fun installSourceState(next: List<Provider>, reasons: Map<String, String?>) {
        val oldRules = providers.associate { it.id to it.rules }
        val nextRules = next.associate { it.id to it.rules }
        if(oldRules.size!=nextRules.size||nextRules.any{(id,rules)->!sameEffectiveSourceRules(oldRules[id],rules)}) {
            // Keep diagnostics in the private retained cache through optimistic writes:
            // a failed edit restores the old rules AND its previous health.
            sourceInfo=matchingSourceHealth(retainedSourceHealth,next)
        }
        sourceRulesById=nextRules
        recommendationFingerprints50.keys.retainAll(nextRules.keys)
        if(testingSources) {
            val (removed,obsolete)=sourceValidationQueue.prune { sameEffectiveSourceRules(nextRules[it.id],it.rules) }
            sourceTestSkipped+=removed
            sourceTestDone+=removed
            obsolete.forEach { id->sourceValidationJobs[id]?.cancel() }
        }
        val changed = providers != next
        providers = next
        sourceReasons = reasons
        if (changed) resetSourceSearch()
        onDiscoverySourcesChanged()
        synchronized(chapterFingerprints) {
            chapterFingerprints.entries.removeAll { (id,entry)->nextRules[id]!=entry.first }
        }
    }

    /** Serialize/coalesce health snapshots off the UI thread, including Activity recreation.
     * A delayed writer cannot overwrite a newer health snapshot. */
    private fun saveSourceHealth() {
        SourceHealthPersistence.stage(sourceHealthFile.baseFile.path,retainedSourceHealth)
        synchronized(healthWriteMonitor) {
            pendingHealthSnapshot=retainedSourceHealth
            healthWriteRevision++
            if(healthWriteRunning)return
            healthWriteRunning=true
        }
        scope.launch(SourceHealthPersistence.writes+NonCancellable) {
            while(true) {
                val (revision,snapshot)=synchronized(healthWriteMonitor) { healthWriteRevision to pendingHealthSnapshot }
                val latest=SourceHealthPersistence.get(sourceHealthFile.baseFile.path) ?: snapshot
                val result=runCatching { writeAtomic(sourceHealthFile,latest) }
                if(result.isFailure && !healthSaveWarned) {
                    healthSaveWarned=true
                    withContext(Dispatchers.Main) { notify("图源校验记录无法保存，请检查存储空间") }
                } else if(result.isSuccess)healthSaveWarned=false
                val finished=synchronized(healthWriteMonitor) {
                    if(revision==healthWriteRevision) { healthWriteRunning=false;true } else false
                }
                if(finished)break
            }
        }
    }

    private fun pruneDurableHealth(old:List<Provider>,next:List<Provider>) {
        val oldRules=old.associate{it.id to it.rules}
        if(oldRules.size==next.size&&next.all{sameEffectiveSourceRules(oldRules[it.id],it.rules)})return
        val archive=archiveObsoleteSourceHealth(old,next,retainedSourceHealth,sourceHealthArchive,System.currentTimeMillis())
        if(archive!=sourceHealthArchive) {
            sourceHealthArchive=archive
            prefs.edit().putString("sourceHealthArchive43",gson.toJson(archive)).apply()
        }
        val valid=matchingSourceHealth(retainedSourceHealth,next)
        if(valid!=retainedSourceHealth) { retainedSourceHealth=valid;saveSourceHealth() }
    }

    private fun publishSourceHealth(provider:Provider,health:SourceHealth,startedAt:Long=0L) {
        if(!sameEffectiveSourceRules(sourceRulesById[provider.id],provider.rules))return
        val previous=retainedSourceHealth[provider.id]
        val fingerprint=effectiveSourceFingerprint(provider.rules)
        val now=System.currentTimeMillis()
        val next=mergeSourceHealth(previous,health.copy(fingerprint=fingerprint),now,if(startedAt==0L)now else startedAt)
        retainedSourceHealth=retainedSourceHealth+(provider.id to next)
        sourceInfo=sourceInfo+(provider.id to next)
        recordRecommendationProbe50(provider,health)
        if(ready)discovery.healthChanged()
        saveSourceHealth()
    }

    /** Proof is tied to the exact rules producing reader metadata, including cached images. */
    fun readerSourceProofFor(path:String):Pair<String,String>? =
        readerSourceProof?.takeIf { !incognito && !offlineOnly && screen==Screen.Reader &&
            current.sid==it.first && path.startsWith("/img?") && path in pages }

    fun markSourcePageDecoded(sourceId:String,fingerprint:String,fromNetwork:Boolean=true,width:Int=0,height:Int=0) {
        if(incognito || offlineOnly || screen!=Screen.Reader || current.sid!=sourceId)return
        val p=providers.firstOrNull { it.id==sourceId && it.active } ?: return
        if(chapterCacheSourceFingerprint(current)!=fingerprint)return
        val existing=sourceInfo[sourceId]
        val now=System.currentTimeMillis()
        if(!fromNetwork) {
            if(existing?.fingerprint==fingerprint && now-existing.lastCachedAt<60*60*1000L)return
            val next=mergeCachedSourceHealth(existing,fingerprint,now)
            retainedSourceHealth=retainedSourceHealth+(sourceId to next)
            sourceInfo=sourceInfo+(sourceId to next)
            saveSourceHealth()
            return
        }
        if(existing?.tone==SourceHealthTone.Green && existing.fingerprint==fingerprint && now-existing.checkedAt<10*60*1000L)return
        // A decoded notice or single short graphic is not proof of正文.
        // The source-declared preview guard and substantive image evidence prevent false green.
        if(sourceDeclaredPreview(p)) {
            if(existing?.status!="仅预览")
                publishSourceHealth(p,SourceHealth("仅预览","实际阅读 · 网页预览，内容完整性未验证",
                    stages=listOf(SourceHealthStage("阅读","预览","图源仅声明预览"))))
            return
        }
        if(!HealthImageEvidence(width,height).isSubstantive(pages.distinct().size==1)) {
            if(existing?.fingerprint!=fingerprint || existing?.status!="部分可用")
                publishSourceHealth(p,SourceHealth("部分可用","实际图片已解码；短图或提示图，正文未确认",
                    stages=listOf(SourceHealthStage("阅读","部分","解码成功但不足以确认正文"))))
            return
        }
        publishSourceHealth(p,SourceHealth("正常","实际阅读 · 网络正文样本已解码（完整性未确认）",
            stages=listOf(SourceHealthStage("阅读","通过","网络图片样本已解码"))))
    }

    // Validate only changed rule records, not every enable/disable tap.
    private fun validateSources(next: List<Provider>, baseline: List<Provider>,
                                known: Map<String, String?>): Pair<List<Provider>, Map<String, String?>> {
        val old = baseline.associateBy { it.id }
        val list = next.distinctBy { it.id }
        val reasons = list.associate { p ->
            p.id to if (sameEffectiveSourceRules(old[p.id]?.rules,p.rules) && known.containsKey(p.id)) known[p.id] else p.enableUnsupportedReason
        }
        return list.map { p -> if (p.active && reasons[p.id] != null) p.copy(active = false) else p } to reasons
    }

    /** Imports/migrations await pending switch edits and are acknowledged only after durable commit. */
    suspend fun commitSources(transform: (List<Provider>) -> List<Provider>): List<Provider> {
        sourceWriteJob?.join()
        return sourceLock.withLock {
            sourcesSaving = true
            try {
                check(!sourceReadBlocked) { "原图源文件无法读取，为防止丢失暂时禁止写入" }
                val old = durableProviders
                val known = durableSourceReasons
                val result = withContext(writes + NonCancellable) {
                    val checked = validateSources(transform(old), old, known)
                    if(checked.first!=old)writeAtomic(providerFile, checked.first)
                    checked
                }
                pruneDurableHealth(old,result.first)
                durableProviders = result.first
                durableSourceReasons = result.second
                installSourceState(result.first, result.second)
                scheduleBackup()
                scheduleOrphanRecovery49(old,result.first)
                result.first
            } finally { sourcesSaving = false }
        }
    }

    /** Optimistic UI; one coalescing writer persists the newest revision and rolls back on error. */
    fun persistSources(a: List<Provider>) {
        if (importing || !ready) {
            notify("正在导入，请稍候")
            return
        }
        if (sourceReadBlocked) {
            notify("图源原文件无法读取，暂不能修改")
            return
        }
        val old = providers.associateBy { it.id }
        val next = a.distinctBy { it.id }
        val unchanged = next.filter { sameEffectiveSourceRules(old[it.id]?.rules,it.rules) }.map { it.id }.toSet()
        val cached = sourceReasons.filterKeys { it in unchanged }
        val optimistic = next.map { if (it.active && cached[it.id] != null) it.copy(active = false) else it }
        if (optimistic == providers) return
        if(!incognito){
            val removed=providers.filter{it.active&&optimistic.none{next->next.id==it.id&&next.active}}.map{it.id}.toSet()
            shelf.filter{it.sid in removed}.take(12).forEach{recoverCachedFavoriteCover49(this,it)}
        }
        sourceRevision++
        installSourceState(optimistic, cached)
        sourcesSaving = true
        if (sourceWriteJob?.isActive == true) return
        val recoveryBaseline49=durableProviders
        sourceWriteJob = scope.launch {
            try {
                sourceLock.withLock {
                    while (true) {
                        val revision = sourceRevision
                        val desired = providers
                        val baseline = durableProviders
                        val known = durableSourceReasons
                        val checked = withContext(writes + NonCancellable) {
                            val validated = validateSources(desired, baseline, known)
                            writeAtomic(providerFile, validated.first)
                            validated
                        }
                        pruneDurableHealth(baseline,checked.first)
                        durableProviders = checked.first
                        durableSourceReasons = checked.second
                        if (sourceRevision == revision) {
                            installSourceState(checked.first, checked.second)
                            scheduleBackup()
                            scheduleOrphanRecovery49(recoveryBaseline49,checked.first)
                            break
                        }
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                installSourceState(durableProviders, durableSourceReasons)
                notify("图源保存失败，已恢复最后成功保存的状态：${e.message ?: "请检查存储空间"}")
            } finally { sourcesSaving = false }
        }
    }

    fun setSourceEnabled(ids: Set<String>, enabled: Boolean) {
        persistSources(providers.map { p ->
            if (p.id in ids && (!enabled || sourceReasons.containsKey(p.id) && sourceReasons[p.id] == null))
                p.copy(active = enabled) else p
        })
    }

    fun deleteSources(ids: Set<String>) {
        if(ids.isEmpty())return
        val removed=providers.filter{it.id in ids}.mapTo(hashSetOf()){it.id}
        if(removed.isEmpty())return
        persistSources(providers.filterNot{it.id in removed})
        scope.launch {
            sourceWriteJob?.join()
            if(durableProviders.none{it.id in removed} && providers.none{it.id in removed})
                notify("已删除 ${removed.size} 个图源")
        }
    }

    fun keep(key: String, list: List<*>) {
        // One-off writes must finish even if the reader Activity is destroyed immediately.
        scope.launch(writes+NonCancellable) {
            prefs.edit().putString(key, gson.toJson(list)).commit()
        }
        scheduleBackup()
    }

    private fun saveMeta() {
        val snapshot = bookMeta
        val cats = categories
        scope.launch(writes+NonCancellable) {
            prefs.edit().putString("bookMeta", gson.toJson(snapshot))
                .putString("categories", gson.toJson(cats)).commit()
        }
        scheduleBackup()
    }

    fun addCategory(name: String) {
        if(readingMutationBusy502){notify("正在恢复或保存记录，请稍后");return}
        val n = name.trim().take(60)
        if (n.isBlank() || n in categories || categories.size >= 100) return
        categories = categories + n
        saveMeta()
    }

    fun deleteCategory(name: String) {
        if(readingMutationBusy502)return
        categories = categories.filterNot { it == name }
        bookMeta = bookMeta.mapValues { (_, m) -> m.copy(categories = m.categories - name) }
        saveMeta()
    }

    fun setCategories(books: List<Book>, names: List<String>) {
        if(readingMutationBusy502)return
        val allowed = names.filter { it in categories }.distinct()
        val copy = bookMeta.toMutableMap()
        books.forEach { b -> copy[b.id] = (copy[b.id] ?: BookMeta()).copy(categories = allowed) }
        bookMeta = copy
        saveMeta()
    }

    fun setStatus(books: List<Book>, status: String) {
        if(readingMutationBusy502)return
        require(status in listOf("待看", "在看", "已完结"))
        val copy = bookMeta.toMutableMap()
        books.forEach { b -> copy[b.id] = (copy[b.id] ?: BookMeta()).copy(status = status) }
        bookMeta = copy
        saveMeta()
    }

    fun markChapters(book: Book, chapters: List<Chapter>, read: Boolean) {
        if(readingMutationBusy502)return
        if (incognito) return
        val old = bookMeta[book.id] ?: BookMeta()
        val keys = chapters.map(::chapterKey).filter { it.isNotBlank() }.toSet()
        val set = if (read) old.read + keys else old.read - keys
        val known = if (old.known.isEmpty()) keys else old.known
        bookMeta = bookMeta + (book.id to old.copy(
            status = if (read && old.status == "待看") "在看" else old.status,
            read = set, known = known, chapterCount = known.size, unread = (known - set).size,
            seen = old.seen + known, updates = old.updates - set
        ))
        saveMeta()
    }

    private fun noteCatalog(book: Book, chapters: List<Chapter>): Int {
        if (incognito || readingMutationBusy502 || chapters.isEmpty()) return 0
        val favorite=shelf.firstOrNull{sameOwnedBook(it,book)}
        if(favorite!=null){
            // A search card may omit authors, while its detail catalogue knows
            // them. Refresh only the same exact source-owned work, not metadata
            // guessed from another source or a common title.
            val observed=favorite.copy(title=book.title.ifBlank{favorite.title},
                author=book.author.takeIf(::knownSourceAuthor49)?:favorite.author,
                cover=book.cover.ifBlank{favorite.cover},intro=book.intro.ifBlank{favorite.intro})
            if(observed!=favorite&&!shelfMutationBusy501){
                shelf=shelf.map{if(sameOwnedBook(it,favorite))observed else it}
                keep("shelf",shelf)
            }
            rememberFavoriteCatalog49(observed,chapters)
        }
        if(favorite==null && progressOwners50().none{sameOwnedBook(it,book)})return 0
        val keys = chapters.map(::chapterKey).filter { it.isNotBlank() }.toSet()
        val old = bookMeta[book.id] ?: BookMeta()
        val next = catalogObservation(old,keys,shelf.any{it.id==book.id})
        if(next!=old){
            bookMeta = bookMeta + (book.id to next)
            saveMeta()
        }
        return (next.updates - old.updates).size
    }

    /** Only a catalogue observed through an explicitly named chapter rule can
     * authorize a later key/title mapping after the provider has been removed. */
    private fun rememberFavoriteCatalog49(book:Book,catalog:List<Chapter>) {
        if(incognito||shelf.none{sameOwnedBook(it,book)})return
        val named=providers.firstOrNull{it.id==book.sid&&it.active}?.get("ruleChapterName").orEmpty().isNotBlank()
        val clean=favoriteCatalog49(catalog,named)
        if(clean.isEmpty()||clean.sumOf{it.name.length+it.url.length}>240_000)return
        if(favoriteCatalogs49[book.id]==clean)return
        // Keep newest catalogues within a private, bounded metadata budget.
        val ordered=(favoriteCatalogs49-book.id)+(book.id to clean)
        val limited=linkedMapOf<String,List<Chapter>>()
        var chars=0
        for((key,value) in ordered.toList().asReversed()){
            val size=value.sumOf{it.name.length+it.url.length}
            if(limited.size>=120||chars+size>800_000)continue
            limited[key]=value;chars+=size
        }
        favoriteCatalogs49=limited.toList().asReversed().toMap()
        val snapshot=favoriteCatalogs49
        scope.launch(writes+NonCancellable){
            prefs.edit().putString("favoriteCatalogs49",gson.toJson(snapshot)).commit()
        }
    }

    private fun sourceOwnedFavoriteUnavailable49(book:Book):Boolean =
        !book.local&&book.pages==null&&book.sid.isNotBlank()&&
            providers.none{it.id==book.sid&&it.active&&it.readUsable}

    private fun oldFavoriteCatalog49(book:Book,live:List<Chapter>):List<Chapter> {
        val named=!offlineOnly&&providers.firstOrNull{it.id==book.sid&&it.active}?.get("ruleChapterName").orEmpty().isNotBlank()
        // A catalogue request can fall back to downloaded chapters only.
        // That subset cannot prove uniqueness of an old chapter title.
        val downloaded=saved.filter{sameOwnedBook(it.book,book)}.map{chapterKey(it.chapter)}.toSet()
        val trustworthyLive=live.any{chapterKey(it) !in downloaded}
        return favoriteCatalog49(live,named&&trustworthyLive).ifEmpty{favoriteCatalogs49[book.id].orEmpty()}
    }

    /** Rebind the confirmed shelf row, not the old source-owned identity. Only
     * a chapter whose replacement image was actually decoded may carry page
     * progress/marks; all other historical records remain under their old owner. */
    internal suspend fun commitFavoriteRebound49(
        original:Book,target:Book,targetCatalog:List<Chapter>,oldCatalog:List<Chapter>,
        provedChapter:Chapter?,provedPageCount:Int,confirmedReset:Boolean=false
    ):Boolean{
        if(incognito||shelfMutationBusy501||importing||deletingLocalCopy)return false
        fun match(chapter:Chapter)=confirmedShelfChapter49(chapter,oldCatalog,targetCatalog)
        fun transfer(spot:Spot):Spot? {
            val destination=match(spot.chapter) ?: return null
            if(provedChapter==null||chapterKey(destination)!=chapterKey(provedChapter))return null
            return reboundSpot49(spot,target,destination,provedPageCount)
        }
        val oldSpot=history.firstOrNull{sameOwnedBook(it.book,original)}
        val newSpot=oldSpot?.let(::transfer)
        val wasFavorite=shelf.any{sameOwnedBook(it,original)}
        // A different/ambiguous chapter can be opened, but does not authorize
        // replacement of the old favorite unless reset was explicitly approved.
        if(!permitsFavoriteRebound501(oldSpot,newSpot,confirmedReset&&wasFavorite)||
            (wasFavorite&&(provedChapter==null||provedPageCount<=0)))return false
        val targetSpot=history.firstOrNull{sameOwnedBook(it.book,target)}
        val mapped=newSpot?.takeIf{targetSpot==null||it.time>targetSpot.time}
        val offset=if(mapped!=null&&oldSpot!=null)
            switchedReaderPosition(oldSpot.page,readerScrollForBook(this,original.id,oldSpot.chapter,oldSpot.page),
                oldSpot.total,mapped.total).offset else 0
        val previousShelf=shelf
        val previousHistory=history
        val previousMarks=marks
        val previousMeta=bookMeta
        val nextShelf=if(wasFavorite)reboundFavorite49(previousShelf,original,target) else previousShelf
        // Include the original row even when compactProgress will discard it
        // after durable replacement. A failed commit or process death before the
        // transaction cannot orphan the old favorite's progress/viewport.
        val nextHistory=if(mapped!=null)(listOf(mapped)+previousHistory.filterNot{sameOwnedBook(it.book,target)})
            .sortedByDescending{it.time} else previousHistory
        val transferredMarks=previousMarks.filter{sameOwnedBook(it.book,original)}.mapNotNull(::transfer)
        val nextMarks=(previousMarks+transferredMarks).distinctBy{Triple(it.book.sid to it.book.id,chapterKey(it.chapter),it.page)}
        val oldMeta=previousMeta[original.id]
        val mappedRead=oldCatalog.filter{chapterKey(it) in oldMeta?.read.orEmpty()}.mapNotNull(::match).map(::chapterKey).toSet()
        val mappedUpdates=oldCatalog.filter{chapterKey(it) in oldMeta?.updates.orEmpty()}.mapNotNull(::match).map(::chapterKey).toSet()
        val known=targetCatalog.map(::chapterKey).toSet()
        val existingMeta=previousMeta[target.id]
        val meta=mergeMigratedMeta(oldMeta,existingMeta,mappedRead,known)
        val status=existingMeta?.status?.takeUnless{it=="待看"} ?: oldMeta?.status ?: meta.status
        val nextMeta=previousMeta+(target.id to meta.copy(status=status,updates=(meta.updates+mappedUpdates)-meta.read))
        val previousScroll=snapshotReaderScrolls501(this)
        val nextScroll=projectReboundScrolls501(this,mapped,offset)
        currentCoroutineContext().ensureActive()
        val gate=ShelfIndexCoordinator501.begin()?:return false
        return try {
            rebindMutationBusy501=true
            // No pending old recent write may follow the replacement commit.
            historySaveJob?.cancel()
            historySaveJob=null
            withContext(NonCancellable){
                val persisted=withContext(writes){
                    val before=mapOf("shelf" to gson.toJson(previousShelf),"recent" to gson.toJson(previousHistory),
                        "marks" to gson.toJson(previousMarks),"bookMeta" to gson.toJson(previousMeta),
                        "reader.scrolls" to previousScroll)
                    val after=mapOf("shelf" to gson.toJson(nextShelf),"recent" to gson.toJson(nextHistory),
                        "marks" to gson.toJson(nextMarks),"bookMeta" to gson.toJson(nextMeta),
                        "reader.scrolls" to nextScroll)
                    commitReboundPreference501(before,after){rows->
                        val editor=prefs.edit()
                        rows.forEach{(key,value)->editor.putString(key,value)}
                        editor.commit()
                    }
                }
                if(!persisted){
                    // SharedPreferences may modify its in-memory map even when a
                    // disk write fails. The rollback uses original live snapshots;
                    // nothing in the Library or the cache folders was modified.
                    rebindMutationBusy501=false
                    historyDirty=true;historyRevision++
                    flushHistory()
                    flushReaderProgress(this@Library)
                    notify("换源记录保存失败，未替换原收藏")
                    return@withContext false
                }
                // Publish only after the single checked receipt. Existing queued
                // cache writes do not touch these keys; shelf mutations/restore
                // and progress writes were excluded during this short interval.
                shelf=nextShelf;history=nextHistory;marks=nextMarks;bookMeta=nextMeta
                historySavedSnapshot=nextHistory;historyDirty=false;historyRevision++
                rebindMutationBusy501=false
                if(wasFavorite){
                    shelfUpdateFailures=shelfUpdateFailures-original.id-target.id
                    rebindFavoriteCovers49(this@Library,original,target)
                    rememberFavoriteCatalog49(target,targetCatalog)
                    captureFavoriteCover49(this@Library,target)
                    recoveredFavoriteAliases49[original.sid to original.id]=target
                    while(recoveredFavoriteAliases49.size>64)recoveredFavoriteAliases49.remove(recoveredFavoriteAliases49.keys.first())
                }
                compactProgress50();flushHistory();flushReaderProgress(this@Library)
                scheduleBackup()
                // Drain queued secondary metadata writes before a recreated Activity
                // reads the durable shelf index after this process gate releases.
                rebindMutationBusy501=true
                withContext(writes){ Unit }
                true
            }
        }finally{
            rebindMutationBusy501=false
            ShelfIndexCoordinator501.finish(gate)
        }
    }

    /** Only user changes (import/disable/delete/re-enable) and explicit shelf
     * actions trigger recovery; a fresh launch never crawls orphan websites. */
    private fun scheduleOrphanRecovery49(old:List<Provider>,next:List<Provider>){
        val previous=old.filter{it.active&&it.readUsable}.map{it.id}.toSet()
        val now=next.filter{it.active&&it.readUsable}.map{it.id}.toSet()
        if(previous==now||now.isEmpty()||!readerSmartSwitch||incognito||!ready)return
        if(shelf.none(::sourceOwnedFavoriteUnavailable49))return
        orphanRecoveryJob49?.cancel()
        orphanRecoveryJob49=scope.launch {
            // Let the source import's own commit/acknowledgement finish first.
            repeat(20){if(importing||sourcesSaving)delay(150)}
            if(importing||sourcesSaving||incognito||screen==Screen.Reader)return@launch
            val batch=shelf.filter(::sourceOwnedFavoriteUnavailable49).take(4)
            for(b in batch){
                if(incognito||screen==Screen.Reader||!readerSmartSwitch)break
                val recovered=recoverOrphanFavorite49(b)
                if(recovered==null&&sourceOwnedFavoriteUnavailable49(b)&&shelf.any{sameOwnedBook(it,b)})
                    shelfUpdateFailures=shelfUpdateFailures+(b.id to "暂无已确认可读的同一作品，可手动换源")
            }
        }
    }

    private suspend fun recoverOrphanFavorite49(original:Book):Book?=orphanRecoveryLock49.withLock {
        recoveredFavoriteAliases49[original.sid to original.id]?.takeIf{candidate->
            shelf.none{sameOwnedBook(it,original)}&&shelf.any{sameOwnedBook(it,candidate)}&&!sourceOwnedFavoriteUnavailable49(candidate)
        }?.let{return@withLock it}
        val oldProgress=history.firstOrNull{sameOwnedBook(it.book,original)}
        fun stillOrphan()=ready&&!incognito&&!importing&&!sourcesSaving&&readerSmartSwitch&&screen!=Screen.Reader&&
            sourceOwnedFavoriteUnavailable49(original)&&shelf.any{sameOwnedBook(it,original)}&&
            (!sameOwnedBook(current,original)||screen!=Screen.Detail||sheet.isBlank()&&!busy)&&
            history.firstOrNull{sameOwnedBook(it.book,original)}==oldProgress &&
            host.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
        fun eligible(p:Provider)=providers.any{it.id==p.id&&it.rules==p.rules&&smartSourceAllowed(it)&&it.searchUsable}
        if(!stillOrphan()||original.title.isBlank()||!knownSourceAuthor49(original.author))return@withLock null
        val oldCatalog=oldFavoriteCatalog49(original,if(sameOwnedBook(current,original))chapters else emptyList())
        // There is no old named catalogue in many 4.8 saves. Do not guess an
        // offset/match from a single recorded title; leave manual chapter choice.
        if(oldProgress!=null&&oldCatalog.isEmpty())return@withLock null
        val choices=providers.filter{it.id!=original.sid&&smartSourceAllowed(it)&&it.searchUsable}
            .sortedByDescending{sourceInfo[it.id]?.status=="正常"}
        val result=verifyOrphanFavorite49(original,oldCatalog,oldProgress,choices,::stillOrphan,::eligible,
            {p,q->boundedSourceHealthIO{SourceRouter.search(p,q,1)}},
            {p,b->boundedSourceHealthIO{SourceRouter.catalog(p,b)}},
            {p,b,c->boundedSourceHealthIO{SourceRouter.pages(p,b,c)}},
            {path->boundedSourceHealthIO{decodeHealthProbeImage(Network.imageBytesForProbe(path))}})
            ?:return@withLock null
        currentCoroutineContext().ensureActive()
        if(!stillOrphan()||!eligible(result.provider))return@withLock null
        if(commitFavoriteRebound49(original,result.book,result.catalog,
            oldCatalog.takeIf{result.provider["ruleChapterName"].isNotBlank()}.orEmpty(),result.chapter,result.pages.size))
            result.book else null
    }

    fun changeUpdateFrequency(hours: Int) {
        updateFrequency = hours.coerceIn(0, 168)
        prefs.edit().putInt("updateFrequency", updateFrequency).apply()
        scheduleBackup()
    }

    private fun maybeUpdateShelf() {
        if (updateFrequency <= 0 || incognito || screen==Screen.Reader || !wifiConnected(host)) return
        val now = System.currentTimeMillis()
        if (now - prefs.getLong("lastShelfUpdate", 0) >= updateFrequency * 3_600_000L)
            updateShelf(automatic=true)
    }

    /** Selected/manual refresh checks only the selected works; automatic attempts visit
     * at most eight works per interval with a rotating cursor and stop on metered links. */
    fun clearShelfUpdateReminders50(ids:Set<String>){
        if(readingMutationBusy502)return
        val eligible=shelf.filter{it.id in ids}.map{it.id}.toSet()
        if(eligible.isEmpty())return
        bookMeta=bookMeta.mapValues{(id,meta)->if(id in eligible)meta.copy(updates=emptySet()) else meta}
        saveMeta()
        notify("已清除更新提醒")
    }

    fun updateShelf(ids:Set<String>?=null, automatic:Boolean=false) {
        if(updating||shelf.isEmpty()||restoreMutationBusy502||deletingLocalCopy)return
        if(incognito){if(!automatic)notify("当前会话暂不更新收藏记录");return}
        fun eligibleProvider(b:Book)=providers.firstOrNull{it.id==b.sid&&it.active&&it.readUsable}
        val candidates=shelf.filter{it.sid.isNotBlank()&&it.pages==null&&
            (bookMeta[it.id]?.status!="已完结"||eligibleProvider(it)==null)&&(ids==null||it.id in ids)&&
            (!automatic||eligibleProvider(it)!=null)}
        if(candidates.isEmpty()){
            if(!automatic)notify("所选漫画暂无待检查的在线章节")
            return
        }
        val cursor=if(automatic)prefs.getInt("lastShelfCursor",0).coerceAtLeast(0)%candidates.size else 0
        val snapshot=if(automatic)rotateShelfBatch(candidates,cursor,8) else candidates
        updating=true
        shelfUpdateDone=0;shelfUpdateTotal=snapshot.size
        shelfUpdateFailures=shelfUpdateFailures.filterKeys{it !in snapshot.map{b->b.id}.toSet()}
        if(automatic)prefs.edit()
            .putInt("lastShelfCursor",(cursor+snapshot.size)%candidates.size)
            .putLong("lastShelfUpdate",System.currentTimeMillis()).apply()
        updateJob=scope.launch {
            var changedBooks=0
            var successes=0
            fun failure(b:Book,reason:String){
                if(shelf.any{sameOwnedBook(it,b)}&&!incognito)shelfUpdateFailures=shelfUpdateFailures+(b.id to reason)
            }
            try{
                for(b in snapshot){
                    ensureActive()
                    if(incognito||(automatic&&(!wifiConnected(host)||screen==Screen.Reader)))break
                    try{
                        if(shelf.none{sameOwnedBook(it,b)})continue
                        val provider=eligibleProvider(b)
                        if(provider==null){
                            val replacement=if(!automatic)recoverOrphanFavorite49(b) else null
                            if(replacement!=null){successes++;continue}
                            failure(b,"图源已删除、停用或不支持阅读；未确认可阅读的同一作品，请手动换源")
                            continue
                        }
                        val data=withTimeoutOrNull(18_000L){network{SourceRouter.catalog(provider,b)}}
                        if(data==null){failure(b,"连接超时");continue}
                        if(providers.none{it.id==provider.id&&it.active&&it.rules==provider.rules}||
                            shelf.none{sameOwnedBook(it,b)}||incognito){
                            failure(b,"检查期间图源或收藏发生变化");continue
                        }
                        if(noteCatalog(data.first,data.second)>0)changedBooks++
                        successes++
                    }catch(e:CancellationException){throw e}
                    catch(e:Exception){failure(b,sourceDiagnostic(e.message))}
                    finally{shelfUpdateDone++}
                }
                if(!automatic&&!incognito){
                    val failed=snapshot.count{it.id in shelfUpdateFailures}
                    notify("检查完成：${successes}/${snapshot.size} 部，${changedBooks} 部有新章节" +
                        if(failed>0)"，$failed 部更新失败" else "")
                }
            }finally{updating=false}
        }
    }

    /** Search every enabled native-readable/searchable source in cancellable, bounded batches.
     * A source's health controls ordering only. Other search results remain manual choices. */
    fun findAlternatives(book:Book=current, more:Boolean=false, queryOverride:String?=null) {
        if(offlineOnly || book.sid.isBlank() || book.title.isBlank())return
        alternativeJob?.cancel()
        val gen=++alternativeGeneration
        val selected=providers.filter { it.id!=book.sid && it.active && it.searchUsable && it.readUsable }
            .sortedByDescending { when(sourceInfo[it.id]?.status) { "正常" -> 2; "失败" -> -1; else -> 0 } }
        val eligible=selected.associateBy { it.id }
        val queryText=queryOverride?.trim()?.take(160)?.takeIf{it.isNotBlank()} ?: book.title.trim().take(160)
        val fallback=alternativeQuery(queryText).takeIf{it.isNotBlank()&&it!=sourceIdentity(queryText)}
        val identity=sourceIdentity(book.title)+"|"+sourceIdentity(book.author)+"|"+sourceIdentity(queryText)
        alternativeAttempted.clear()
        alternatives=emptyList()
        alternativeReports=emptyList()
        alternativeDone=0
        alternativeTotal=selected.size
        cancelAlternativeChapterChoice()
        alternativeBook=book.id
        val found=linkedMapOf<Pair<String,String>,Book>()
        fun stillCurrent()=gen==alternativeGeneration && current.id==book.id && current.sid==book.sid
        fun eligibleNow(p:Provider)=providers.any { it.id==p.id && it.active && it.rules==p.rules && it.searchUsable && it.readUsable }
        fun add(books:List<Book>, includeOther:Boolean=false) {
            if(!stillCurrent())return
            for (raw in books) {
                val candidate=normalizedComicBook(raw) ?: continue
                val p=eligible[candidate.sid] ?: continue
                if(!eligibleNow(p) || candidate.sid==book.sid || candidate.url.isBlank())continue
                if(candidate.title.contains("{{")||candidate.url.contains("{{"))continue
                val match=alternativeMatch(book,candidate)
                if(!includeOther && match==AlternativeMatch.Different)continue
                val key=candidate.sid to candidate.url
                val old=found[key]
                if(old==null || alternativeMatch(book,old).ordinal > match.ordinal)found[key]=candidate
            }
            alternatives=found.values.sortedWith(compareBy<Book> { alternativeMatch(book,it).ordinal }
                .thenByDescending { it.cover.isNotBlank() }).take(100)
        }
        add(results+shelf+history.map { it.book }+marks.map { it.book }+discoverySections.flatMap { it.books })
        val now=android.os.SystemClock.elapsedRealtime()
        fun report(provider:Provider,status:String){
            if(!stillCurrent() || !alternativeAttempted.add(provider.id))return
            alternativeDone=alternativeAttempted.size
            alternativeReports=(alternativeReports+"${provider.name} · $status").takeLast(500)
        }
        if(!incognito) for (provider in selected) {
            val cached=alternativeCache[identity to provider.id]
            if(cached!=null && cached.rules==provider.rules && now-cached.time in 0..300_000L) {
                add(cached.books,true)
                report(provider,"${cached.books.size} 个候选（近期结果）")
            }
        }
        findingAlternatives=alternativeDone<alternativeTotal
        alternativeHasMore=false
        alternativeJob=scope.launch {
            val sem=Semaphore(AlternativeParallelism)
            try {
                while(stillCurrent()) {
                    val ids=nextAlternativeBatch(selected.map { it.id },alternativeAttempted).toSet()
                    if(ids.isEmpty())break
                    coroutineScope {
                        for(provider in selected.filter { it.id in ids }) launch {
                            sem.withPermit {
                                try {
                                    if(!eligibleNow(provider)) {
                                        report(provider,"已停用或规则已更改")
                                        return@withPermit
                                    }
                                    val result=withTimeoutOrNull(12_000L) {
                                        val first=network { SourceRouter.search(provider,queryText,1) }
                                        if(fallback!=null && first.none { alternativeMatch(book,it)!=AlternativeMatch.Different }) {
                                            val extra=withTimeoutOrNull(4_000L) { network { SourceRouter.search(provider,fallback,1) } }.orEmpty()
                                            (first+extra).distinctBy{it.sid to it.url}
                                        }else first
                                    }
                                    ensureActive()
                                    if(stillCurrent() && eligibleNow(provider)) {
                                        if(result==null)report(provider,"搜索超时")
                                        else {
                                            val candidates=result.filter{it.sid==provider.id}.take(30)
                                            if(!incognito) {
                                                val key=identity to provider.id
                                                alternativeCache.remove(key)
                                                alternativeCache[key]=AlternativeCache(provider.rules,android.os.SystemClock.elapsedRealtime(),candidates)
                                                while(alternativeCache.size>96) alternativeCache.remove(alternativeCache.keys.first())
                                            }
                                            add(candidates,true)
                                            report(provider,"${candidates.size} 个候选")
                                        }
                                    }else report(provider,"已停用或规则已更改")
                                } catch(e:CancellationException) { throw e }
                                catch(e:Exception) { report(provider,sourceDiagnostic(e.message)) }
                            }
                        }
                    }
                }
            } finally {
                if(gen==alternativeGeneration) {
                    findingAlternatives=false
                    alternativeHasMore=false
                }
            }
        }
    }

    fun cancelAlternativeChapterChoice(){
        pendingAlternativeBook=null
        pendingAlternativeChapters=emptyList()
        pendingAlternativeSameWork49=false
    }

    fun cancelAlternatives() {
        alternativeGeneration++
        alternativeJob?.cancel()
        findingAlternatives=false
        alternatives=emptyList()
        alternativeHasMore=false
        alternativeAttempted.clear()
        alternativeDone=0
        alternativeTotal=0
        alternativeReports=emptyList()
        cancelAlternativeChapterChoice()
    }

    internal fun alternativeResetNeeded501(chosen:Chapter):Boolean {
        val target=pendingAlternativeBook?:return false
        if(!pendingAlternativeSameWork49||shelf.none{sameOwnedBook(it,current)})return false
        val old=history.firstOrNull{sameOwnedBook(it.book,current)}?:return false
        val named=providers.firstOrNull{it.id==target.sid&&it.active}?.get("ruleChapterName").orEmpty().isNotBlank()
        val matched=if(named)confirmedShelfChapter49(old.chapter,oldFavoriteCatalog49(current,chapters),
            pendingAlternativeChapters) else null
        return matched==null||chapterKey(matched)!=chapterKey(chosen)
    }

    fun migrateTo(target:Book, chosenChapter:Chapter?=null, matchConfirmed:Boolean=false,allowMerge:Boolean=true,
                  confirmedReset:Boolean=false) {
        val original=current
        if(shelfMutationBusy501){notify("缓存与收藏正在保存，请稍后换源");return}
        if(busy || target.sid.isBlank() || target.sid==original.sid) return
        if(chosenChapter!=null &&
            (!sameOwnedBook(pendingAlternativeBook ?: return,target) || chosenChapter !in pendingAlternativeChapters)) {
            notify("选择的章节已过期，请重新换源");return
        }
        if(!providers.any { it.id==target.sid && it.active && it.readUsable }) {
            notify("目标图源未启用或已不兼容");return
        }
        val resetApproved=confirmedReset&&chosenChapter!=null&&alternativeResetNeeded501(chosenChapter)
        busy=true
        val oldChapters=chapters
        val oldCatalog=oldFavoriteCatalog49(original,oldChapters)
        val initialScreen=screen
        val initialSheet=sheet
        val originalPart=part
        val originalPage=pos
        val originalOffset=scrollOffset
        val originalCount=pages.size.takeIf { it>0 } ?: if(incognito)0 else history
            .find { sameOwnedBook(it.book,original) && chapterKey(it.chapter)==chapterKey(oldChapters.getOrNull(originalPart) ?: Chapter("")) }
            ?.total ?: 0
        val originalChapter=oldChapters.getOrNull(originalPart)
        val oldProgress=if(incognito)null else history.firstOrNull{sameOwnedBook(it.book,original)}
        val oldFavorite=!incognito&&shelf.any{sameOwnedBook(it,original)}
        val generation=++loadingGeneration
        loading?.cancel()
        loading=scope.launch {
            try {
                val provider=source(target)
                val (book,parsedChapters)=network { SourceRouter.catalog(provider,target) }
                val newChapters=parsedChapters.distinctBy(::chapterKey)
                ensureActive()
                if(generation!=loadingGeneration || !sameOwnedBook(current,original) || screen!=initialScreen ||
                    sheet!=initialSheet) return@launch
                require(sameOwnedBook(book,target)) { "目标作品已改变，请重新确认" }
                val tier=alternativeMatch(original,book)
                // An explicit same-work confirmation applies only to the candidate
                // identity actually reviewed, never to a changed author/title.
                val reviewed=sourceIdentity(book.title)==sourceIdentity(target.title)&&sourceIdentity(book.author)==sourceIdentity(target.author)
                val sameWork=allowMerge&&(tier==AlternativeMatch.Confirmed ||
                    (tier==AlternativeMatch.Unverified && matchConfirmed&&reviewed))
                if(tier==AlternativeMatch.Unverified&&matchConfirmed&&!reviewed)
                    error("目标作品信息已变化，请重新核对")
                fun match(c:Chapter):Chapter? {
                    if(!sameWork||provider["ruleChapterName"].isBlank())return null
                    return confirmedShelfChapter49(c,oldCatalog,newChapters)
                }
                fun choose():Chapter? {
                    pendingAlternativeBook=book
                    pendingAlternativeChapters=newChapters
                    pendingAlternativeSameWork49=sameWork
                    return null
                }
                val selected=chosenChapter?.let{chosen->
                    requireNotNull(newChapters.singleOrNull { chapterKey(it)==chapterKey(chosen)&&
                        chapterIdentity(it.name)==chapterIdentity(chosen.name) }) {
                        "目标目录已更新，请重新选择章节"
                    }
                }
                val equivalent=originalChapter?.let(::match)
                val progressChapter=oldProgress?.chapter?.let(::match)
                val existingTarget=if(incognito)null else history.firstOrNull{sameOwnedBook(it.book,book)}
                val newerTarget=newerDestinationSpot501(oldProgress,existingTarget)
                val newerChapter=newerTarget?.let{matchedDestinationChapter501(it,newChapters)}
                // A reader switch must not rewind a destination's newer resume
                // simply as a side effect of the old reader's initial decode.
                // If the destination chapter has vanished, leave it untouched.
                if(initialScreen==Screen.Reader&&newerTarget!=null&&newerChapter==null){
                    notify("目标图源已有较新进度，但原章节不在新目录中；已保留原收藏与进度")
                    return@launch
                }
                val mappedReaderChapter=if(initialScreen==Screen.Reader) {
                    newerChapter ?: selected ?: if(sameWork && equivalent!=null) equivalent else choose()
                        ?:return@launch
                } else null
                // A confirmed replacement of a collection row must prove that
                // the new source can actually display a page. With no old named
                // catalogue, ask the user to select the corresponding chapter.
                val mustProve=initialScreen==Screen.Reader||sameWork&&(oldFavorite||oldProgress!=null)
                val proofChapter=if(initialScreen==Screen.Reader)mappedReaderChapter
                    else if(mustProve) selected ?: if(oldProgress!=null) progressChapter ?: choose()
                        else newChapters.firstOrNull() else null
                if(mustProve&&proofChapter==null)return@launch
                val preserveReaderPosition=mappedReaderChapter!=null && mappedReaderChapter==equivalent
                val provedPages=if(proofChapter!=null){
                    val local=saved.find{sameOwnedBook(it.book,book)&&chapterKey(it.chapter)==chapterKey(proofChapter)}
                        ?.takeIf{row->checkCacheRecord501(row)}
                    val items=if(local!=null)List(local.count){"/local/"+local.folder+"/"+it}
                        else network { SourceRouter.pages(provider,book,proofChapter) }
                    require(items.isNotEmpty()){"目标图源没有画页，已保留原收藏"}
                    val candidatePosition=when{
                        newerTarget!=null&&proofChapter==newerChapter->switchedReaderPosition(newerTarget.page,
                            readerScrollForBook(this@Library,book.id,newerTarget.chapter,newerTarget.page),newerTarget.total,items.size)
                        preserveReaderPosition->switchedReaderPosition(originalPage,originalOffset,originalCount,items.size)
                        oldProgress!=null&&proofChapter==progressChapter->
                            switchedReaderPosition(oldProgress.page,0,oldProgress.total,items.size)
                        else->ReaderPosition(0,0)
                    }
                    val evidence=if(local==null){
                        val path=items[candidatePosition.page]
                        require(path.startsWith("/img?")){"目标画页地址无效"}
                        network{decodeHealthProbeImage(Network.imageBytesForProbe(path))}
                    }else withContext(Dispatchers.IO){
                        val path=File(files,items[candidatePosition.page].removePrefix("/local/")).canonicalFile
                        require(path.path.startsWith(files.canonicalPath+File.separator)&&path.isFile&&path.length()<=12_000_000L){
                            "目标离线画页不可验证"
                        }
                        decodeHealthProbeImage(path.readBytes())
                    }
                    require(evidence.isSubstantive(items.distinct().size==1)){"目标画页尚不能确认可读"}
                    items
                }else null
                ensureActive()
                if(generation!=loadingGeneration || !sameOwnedBook(current,original) || screen!=initialScreen || sheet!=initialSheet ||
                    (initialScreen==Screen.Reader && part!=originalPart))return@launch
                require(providers.any { it.id==provider.id && it.active && it.rules==provider.rules }) {
                    "目标图源已更改，已保留原阅读页"
                }
                // Revalidate after the asynchronous probe. A restore/newer
                // reading or concurrent membership mutation may invalidate the
                // chapter/offset and the user's reset decision.
                if(!incognito&&(history.firstOrNull{sameOwnedBook(it.book,original)}!=oldProgress||
                    history.firstOrNull{sameOwnedBook(it.book,book)}!=existingTarget)){
                    notify("阅读进度已变化，请重新换源")
                    return@launch
                }
                val reset=resetApproved&&sameWork&&selected!=null&&
                    (proofChapter==selected||(newerTarget!=null&&proofChapter==newerChapter))
                val rebound=if(sameWork&&!incognito)
                    commitFavoriteRebound49(original,book,newChapters,
                        oldCatalog.takeIf{provider["ruleChapterName"].isNotBlank()}.orEmpty(),proofChapter,provedPages?.size?:0,
                        confirmedReset=reset) else false
                ensureActive()
                if(generation==loadingGeneration && sameOwnedBook(current,original) && screen==initialScreen && sheet==initialSheet) {
                    current=book;chapters=newChapters;offlineOnly=false;error="";sheet=""
                    cancelAlternativeChapterChoice()
                    if(mappedReaderChapter!=null&&provedPages!=null) {
                        part=newChapters.indexOf(mappedReaderChapter)
                        val destination=when{
                            newerTarget!=null&&mappedReaderChapter==newerChapter->
                                switchedReaderPosition(newerTarget.page,
                                    readerScrollForBook(this@Library,book.id,newerTarget.chapter,newerTarget.page),newerTarget.total,provedPages.size)
                            preserveReaderPosition->switchedReaderPosition(originalPage,originalOffset,originalCount,provedPages.size)
                            else->ReaderPosition(0,0)
                        }
                        pos=destination.page;scrollOffset=destination.offset
                        pages=provedPages
                        requestId++
                        readerWindowRevision++
                        readerRefreshRequestId=-1
                        readerSourceProof=if(!incognito)chapterCacheSourceFingerprint(book)?.let{book.sid to it} else null
                        applyReaderOverrides(this@Library,book.id)
                        // The visible Reader must decode its page before recording a fresh reading.
                    }
                }
                scheduleBackup()
                notify(when {
                    incognito -> "已换源，本次会话不保存进度"
                    !sameWork||!rebound -> "已打开所选图源，未替换原收藏"
                    reset&&oldFavorite -> "已确认替换收藏，不迁移无法匹配的旧位置；原离线缓存及目标源已有进度保留"
                    oldFavorite -> "已更新收藏图源，已匹配阅读进度，原离线缓存保留"
                    initialScreen==Screen.Reader && !preserveReaderPosition -> "已打开所选章节"
                    else -> "已换源，原阅读记录与缓存已保留"
                } + (if(preserveReaderPosition && newerTarget==null && provedPages!=null && originalCount>0 && originalCount!=provedPages.size)
                    "；已按阅读比例定位" else "") + (if(newerTarget!=null&&mappedReaderChapter!=null&&mappedReaderChapter==newerChapter)
                    "；继续目标源较新的阅读进度" else ""))
            } catch(e:CancellationException) { throw e }
            catch(e:Exception) { if(generation==loadingGeneration) notify("换源失败：${sourceDiagnostic(e.message)}") }
            finally { if(generation==loadingGeneration) busy=false }
        }
    }

    fun changeIncognito(value: Boolean) {
        if(readingMutationBusy502)return
        if(incognito==value)return
        if(!incognito)flushHistory()
        val visibleRead=screen==Screen.Reader && actualReadingRequest==requestId &&
            actualReadingBook?.id==current.id && pages.isNotEmpty()
        endReadingSession()
        incognito = value
        readerCatalog.clear()
        readerPageMetadata50.clear()
        prefs.edit().putBoolean("incognito", value).apply()
        refreshSearchPrivacy49()
        if(value && visibleRead) {
            // Switching privacy on inside an already decoded Reader begins a new
            // in-memory session. Switching it off must not publish the old private spot.
            actualReadingRequest=requestId
            actualReadingBook=current
            saveHistory(forceRecord=true)
        }
    }

    fun changeReadingPreference(key:String,value:Boolean) {
        when(key){
            "resumeOnStartup"->resumeOnStartup=value
            "remindFavorite"->remindFavorite=value
            "readerAlwaysOn"->readerAlwaysOn=value
            "readerShowStatusBar"->readerShowStatusBar=value
            ReaderBottomInfoKey501->readerShowBottomInfo=value
            "readerAutoCrop"->readerAutoCrop=value
            "readerVolumePaging"->readerVolumePaging=value
            "readerSmartSwitch"->readerSmartSwitch=value
            else->return
        }
        prefs.edit().putBoolean(key,value).apply()
        host.bars()
        scheduleBackup()
    }
    fun changeSmartSourceValidation(value:Boolean) {
        smartSourceValidation=value
        prefs.edit().putBoolean("smartSourceValidation",value).apply()
        scheduleBackup()
    }

    fun changeInterfaceHaptics(value:Boolean) {
        touch=value
        prefs.edit().putBoolean("interfaceHaptics",value).apply()
        scheduleBackup()
    }
    fun changeReduceMotion(value:Boolean) {
        reduceMotionPreference=value
        prefs.edit().putBoolean("reduceMotionPreference",value).apply()
        scheduleBackup()
    }
    private fun reloadReadingSettings() {
        readerCatalog.clear()
        readerPageMetadata50.clear()
        smartSourceValidation=prefs.getBoolean("smartSourceValidation",true)
        resumeOnStartup=prefs.getBoolean("resumeOnStartup",false)
        remindFavorite=prefs.getBoolean("remindFavorite",true)
        readerAlwaysOn=prefs.getBoolean("readerAlwaysOn",false)
        readerShowStatusBar=prefs.getBoolean("readerShowStatusBar",true)
        migrateReaderBottomInfo501(prefs)
        readerShowBottomInfo=readerBottomInfoPreference501(prefs)
        readerAutoCrop=prefs.getBoolean("readerAutoCrop",false)
        readerVolumePaging=prefs.getBoolean("readerVolumePaging",false)
        readerSmartSwitch=prefs.getBoolean("readerSmartSwitch",true)
        touch=prefs.getBoolean("interfaceHaptics",true)
        reduceMotionPreference=prefs.getBoolean("reduceMotionPreference",false)
        host.bars()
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

    fun clearImageCache() {
        scope.launch {
            try {
                host.images.memoryCache?.clear()
                withContext(Dispatchers.IO) { host.images.diskCache?.clear() }
                rollingChapterCache(this@Library).clear()
                notify("已清理临时图片与章节缓存")
            } catch(e:CancellationException) { throw e }
            catch(_:Exception) { notify("暂时无法清理部分缓存，请重试") }
        }
    }

    private fun backupSnapshot(): ReaderBackup {
        val settings = prefs.all.filterKeys { it in portablePreferenceKeys }.mapValues { gson.toJsonTree(it.value) }.toMutableMap()
        settings["reader.scrolls"]=com.google.gson.JsonPrimitive(snapshotReaderScrolls501(this))
        return ReaderBackup(providers = providers, shelf = shelf,
            history = history, marks = marks, categories = categories,
            metadata = bookMeta, settings = settings)
    }

    private fun backupRetention501():List<Book> = saved.map{it.book}
    private fun recordBackupCoverage501(report:BackupPreview) {
        backupCoverage501=buildString {
            append("最近保存："+report.coverage)
            if(report.skippedProgress>0)append("\n已跳过 ${report.skippedProgress} 项不可移植或无归属进度")
            if(report.sourceIssues.isNotEmpty()){
                append("\n图源跳过原因：")
                report.sourceIssues.take(20).forEach{append("\n"+it)}
                if(report.sourceIssues.size>20)append("\n另有 ${report.sourceIssues.size-20} 项")
            }
        }
    }
    fun readerPrefsChanged() { scheduleBackup() }

    private fun recordLocalBackupSaved() {
        lastBackupAt=System.currentTimeMillis()
        prefs.edit().putLong("localBackupAt",lastBackupAt).apply()
    }
    private fun recordExternalBackupSaved() {
        lastExternalBackupAt=System.currentTimeMillis()
        prefs.edit().putLong("externalBackupAt",lastExternalBackupAt).apply()
    }
    fun changeBackupFolder(uri:Uri) {
        try {
            require(uri.scheme=="content"&&DocumentsContract.isTreeUri(uri))
            val resolver=host.contentResolver
            val flags=Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            resolver.takePersistableUriPermission(uri,flags)
            val previous=backupFolder
            backupFolder=uri.toString()
            if(previous!=backupFolder){
                prefs.edit().putString("backupFolderUri",backupFolder).remove("automaticBackupDocumentUri")
                    .remove("previousBackupDocumentUri").remove("externalBackupAt").apply()
                lastExternalBackupAt=0L
                // Release only this app's superseded backup tree permission.
                if(previous.isNotBlank())runCatching {resolver.releasePersistableUriPermission(Uri.parse(previous),flags)}
            }
            notify("备份位置已设置")
            scheduleBackup()
        }catch(_:Exception){notify("无法获取文件夹读写权限，请重新选择")}
    }
    fun useDefaultBackupFolder() {
        val previous=backupFolder
        backupFolder=""
        prefs.edit().remove("backupFolderUri").remove("automaticBackupDocumentUri")
            .remove("previousBackupDocumentUri").remove("externalBackupAt").apply()
        lastExternalBackupAt=0L
        if(previous.isNotBlank())runCatching {
            host.contentResolver.releasePersistableUriPermission(Uri.parse(previous),
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        scheduleBackup()
    }
    private fun belongsToBackupTree(tree:Uri,target:Uri):Boolean =
        target.scheme=="content" && target.authority==tree.authority &&
            runCatching{DocumentsContract.getTreeDocumentId(target)==DocumentsContract.getTreeDocumentId(tree)}.getOrDefault(false)

    private fun writeFolderBackup(tree:Uri,bytes:ByteArray,automatic:Boolean):Uri {
        val resolver=host.contentResolver
        require(resolver.persistedUriPermissions.any{it.uri==tree&&it.isWritePermission&&it.isReadPermission}) { "文件夹授权失效" }
        val folder=DocumentsContract.buildDocumentUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree))
        val prefix=if(automatic)"雾漫自动备份" else "雾漫备份"
        return verifiedBackupGeneration(
            create={requireNotNull(DocumentsContract.createDocument(resolver,folder,"application/json",
                "$prefix-${System.currentTimeMillis()}-${java.util.UUID.randomUUID()}.json"))},
            write={target->requireNotNull(resolver.openOutputStream(target,"wt")).use{it.write(bytes)}},
            verify={target->requireNotNull(resolver.openInputStream(target)).use{verifyBackupBytes(it,bytes)}},
            discard={target->DocumentsContract.deleteDocument(resolver,target)}
        )
    }
    fun exportBackupToFolder() {
        val location=backupFolder.takeIf{it.isNotBlank()}?:return
        scope.launch {
            try {
                // A shelf mutation writes preferences and publishes model state
                // as one transaction; do not snapshot its intermediate state.
                while(importing||sourcesSaving||shelfMutationBusy501)delay(100)
                val snapshot=backupSnapshot()
                val retained=backupRetention501()
                val report=withContext(writes){
                    BackupPreview.of(snapshot,retained).also{
                        writeFolderBackup(Uri.parse(location),boundedJsonBytes(it.backup,BACKUP_STORAGE_LIMIT),false)
                    }
                }
                recordExternalBackupSaved()
                recordBackupCoverage501(report)
                notify("备份已保存："+report.coverage)
            }catch(e:CancellationException){throw e}
            catch(e:Exception){notify("外部备份失败：${e.message ?: "请重新选择备份位置"}")}
        }
    }

    private fun scheduleBackup() {
        if (!autoBackup || !ready) return
        backupJob?.cancel()
        backupJob = scope.launch {
            delay(2000L)
            while(importing||sourcesSaving||shelfMutationBusy501)delay(250)
            if(!autoBackup||!ready)return@launch
            val snapshot=backupSnapshot()
            val retained=backupRetention501()
            val location=backupFolder
            // Do not leave a committed generation unrecorded if a new preference
            // change cancels the debounce job during a blocking SAF write.
            withContext(NonCancellable) { backupLock.withLock {
                val (report,bytes)=try {
                    withContext(writes){
                        val report=BackupPreview.of(snapshot,retained)
                        report to boundedJsonBytes(report.backup,BACKUP_STORAGE_LIMIT)
                    }
                } catch(e:Exception) {
                    backupFailure="本机备份失败：${e.message ?: "数据无法保存"}"
                    notify(backupFailure);return@withLock
                }
                try {
                    withContext(writes){writeAtomicBytes(AtomicFile(File(files,"library-backup.json")),bytes,BACKUP_STORAGE_LIMIT)}
                    recordLocalBackupSaved()
                    recordBackupCoverage501(report)
                    backupFailure=""
                } catch(e:Exception) {
                    backupFailure="本机备份失败：${e.message ?: "请检查存储空间"}"
                    notify(backupFailure);return@withLock
                }
                if(location.isNotBlank() && location==backupFolder && autoBackup) {
                    try {
                        val tree=Uri.parse(location)
                        val target=withContext(writes){writeFolderBackup(tree,bytes,true)}
                        if(location==backupFolder) {
                            val current=prefs.getString("automaticBackupDocumentUri",null)
                            val retired=prefs.getString("previousBackupDocumentUri",null)
                            // Commit the pointer first. Keep current as previous; only
                            // retire the oldest app-tracked generation after commit.
                            val at=System.currentTimeMillis()
                            check(prefs.edit().putString("automaticBackupDocumentUri",target.toString())
                                .putString("previousBackupDocumentUri",current).putLong("externalBackupAt",at).commit()) { "无法记录外部备份" }
                            lastExternalBackupAt=at
                            if(retired!=null && retired!=current && retired!=target.toString()){
                                val old=Uri.parse(retired)
                                if(belongsToBackupTree(tree,old))withContext(writes){
                                    runCatching{DocumentsContract.deleteDocument(host.contentResolver,old)}
                                }
                            }
                        }
                    } catch(e:Exception) {
                        backupFailure="外部备份失败（本机备份已保存）：${e.message ?: "请检查外部位置"}"
                        notify(backupFailure)
                    }
                }
            } }
        }
    }

    fun exportBackup(uri: Uri) {
        scope.launch {
            try {
                while(importing||sourcesSaving||shelfMutationBusy501)delay(100)
                val snapshot=backupSnapshot()
                val retained=backupRetention501()
                val report=withContext(Dispatchers.IO) {
                    val report=BackupPreview.of(snapshot,retained)
                    val bytes=boundedJsonBytes(report.backup,BACKUP_STORAGE_LIMIT)
                    requireNotNull(host.contentResolver.openOutputStream(uri,"wt")){"无法打开备份文件"}.use{it.write(bytes)}
                    requireNotNull(host.contentResolver.openInputStream(uri)).use{verifyBackupBytes(it,bytes)}
                    report
                }
                recordExternalBackupSaved()
                recordBackupCoverage501(report)
                notify("备份已保存："+report.coverage)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { notify("备份失败：${e.message ?: "请检查文件保存位置"}") }
        }
    }

    internal suspend fun previewBackup(uri: Uri?): BackupPreview {
        val retained=backupRetention501()
        return withContext(Dispatchers.IO) {
            val raw = if(uri != null) {
                requireNotNull(host.contentResolver.openInputStream(uri)) { "无法读取备份" }.use {
                    validatedBackup(String(readLimit(it, BACKUP_STORAGE_LIMIT), Charsets.UTF_8))
                }
            } else {
                AtomicFile(File(files,"library-backup.json")).openRead().use {
                    validatedBackup(String(readLimit(it,BACKUP_STORAGE_LIMIT),Charsets.UTF_8))
                }
            }
            BackupPreview.of(raw,retained)
        }
    }

    internal fun restorePreviewedBackup(preview: BackupPreview) = restoreFrom { preview.backup }

    private fun restoreFrom(load: () -> ReaderBackup) {
        if (importing || sourcesSaving || !ready || shelfMutationBusy501 || transfer?.isActive==true) { notify("数据或缓存正在保存，请稍后恢复");return }
        val gate=ShelfIndexCoordinator501.begin()?:run{notify("数据正在保存，请稍后恢复");return}
        flushHistory()
        flushReaderProgress(this)
        importing = true
        restoreMutationBusy502=true
        updateJob?.cancel()
        orphanRecoveryJob49?.cancel()
        scope.launch(NonCancellable) {
            try {
                // Drain old queued writes before taking the rollback snapshot.
                // The same process gate excludes a recreated Activity until
                // the durable source/shelf/preference transaction is complete.
                withContext(writes){Unit}
                val backup = withContext(Dispatchers.IO) { normalizeOwnedBackup(load()) }
                // Add/merge rather than remove existing data. Keep local books and downloads untouched.
                val oldSnapshot = backupSnapshot()
                val oldProviders = providers
                val oldPreferences = prefs.all.toMap()
                val restoredKeys=mutableSetOf("shelf","recent","marks","categories","bookMeta")
                val retained=backupRetention501()
                withContext(writes) { writeAtomic(AtomicFile(File(files, "before-restore.json")), portableBackup(oldSnapshot,retained),BACKUP_STORAGE_LIMIT) }
                val newShelf = (shelf + backup.shelf).distinctBy { it.id }
                val newHistory = compactReadingSpots50(history+backup.history,newShelf+retainedLocalBooks+saved.map{it.book},!dockResumeCleared50)
                val newMarks = (marks + backup.marks).distinctBy { Triple(it.book.sid to it.book.id, chapterKey(it.chapter), it.page) }
                val newCats = (categories + backup.categories).distinct().take(100)
                val newMetadata = mergeRestoredMetadata502(bookMeta,backup.metadata)
                val mergedScrolls=withContext(Dispatchers.Default){
                    mergeRestoredScrolls501(oldPreferences["reader.scrolls"] as? String,
                        backup.settings["reader.scrolls"]?.takeIf{it.isJsonPrimitive&&it.asJsonPrimitive.isString}?.asString,
                        oldSnapshot.history,backup.history,newHistory)
                }
                commitSources { old -> (backup.providers + old).associateBy { it.id }.values.toList() }
                try {
                withContext(writes + NonCancellable) {
                    val editor = prefs.edit().putString("shelf", gson.toJson(newShelf))
                        .putString("recent", gson.toJson(newHistory)).putString("marks", gson.toJson(newMarks))
                        .putString("categories", gson.toJson(newCats)).putString("bookMeta", gson.toJson(newMetadata))
                    restoredKeys.add("reader.scrolls")
                    editor.putString("reader.scrolls",mergedScrolls)
                    // Only known settings with matching stored types; never restore internal state flags.
                    val safe = portablePreferenceKeys
                    for ((key, el) in backup.settings) {
                        if (key !in safe || key=="reader.scrolls") continue
                        restoredKeys.add(key)
                        val v = el.asJsonPrimitive
                        when (key) {
                            "mode" -> if(v.isNumber) editor.putInt(key, v.asInt.coerceIn(0, 7))
                            "light" -> if(v.isNumber) editor.putInt(key,if(v.asInt==2)2 else 1)
                            "appearance_theme","appearance_quality" -> if(v.isNumber) editor.putInt(key,v.asInt.coerceIn(0,2))
                            "appearance_palette" -> if(v.isNumber) editor.putInt(key,paletteSelection(v.asInt))
                            "reader.profile","reader.bookProfiles","reader.scrolls","reader.ratios" ->
                                if(v.isString) safeReaderSetting(key,v.asString)?.let { editor.putString(key,it) }
                            "searchConcurrency" -> if(v.isNumber) editor.putInt(key,v.asInt.coerceIn(2,8))
                            "cacheLimitMb" -> if(v.isNumber) editor.putInt(key,v.asInt.coerceIn(64,2048))
                            "updateFrequency" -> if(v.isNumber) editor.putInt(key,v.asInt.coerceIn(0,168))
                            "shelfSort" -> if(v.isNumber) editor.putInt(key,v.asInt.coerceIn(0,2))
                            "manual" -> if(v.isNumber) editor.putFloat(key,v.asFloat.coerceIn(0f,1f))
                            else -> if(v.isBoolean) editor.putBoolean(key,v.asBoolean)
                        }
                    }
                    check(editor.commit()) { "设置写入失败" }
                }
                } catch(e:Exception) {
                    // Restore is additive; retain the original backup on partial preference failure.
                    withContext(NonCancellable) {
                        runCatching { commitSources { oldProviders } }
                        runCatching {
                            withContext(writes) {
                                val editor=prefs.edit()
                                for(key in restoredKeys) when(val value=oldPreferences[key]) {
                                    is Boolean -> editor.putBoolean(key,value)
                                    is Int -> editor.putInt(key,value)
                                    is Float -> editor.putFloat(key,value)
                                    is Long -> editor.putLong(key,value)
                                    is String -> editor.putString(key,value)
                                    else -> editor.remove(key)
                                }
                                editor.commit()
                            }
                        }
                    }
                    throw e
                }
                shelf=newShelf; history=newHistory;historySavedSnapshot=newHistory;historyDirty=false;historyRevision++; marks=newMarks; categories=newCats; bookMeta=newMetadata
                dark=prefs.getBoolean("dark",dark); lens=prefs.getBoolean("lens",lens)
                immersive=prefs.getBoolean("immersive",immersive); awake=prefs.getBoolean("awake",awake)
                volume=prefs.getBoolean("volume",volume)
                showPage=prefs.getBoolean("showPage",showPage); gap=prefs.getBoolean("gap",gap); flip=prefs.getBoolean("flip",flip)
                mode=prefs.getInt("mode",mode); light=if(prefs.getInt("light",light)==2) 2 else 1; manual=prefs.getFloat("manual",manual)
                endReadingSession()
                autoBackup=prefs.getBoolean("autoBackup",autoBackup)
                refreshSearchPrivacy49()
                wifiOnly=prefs.getBoolean("wifiOnly",wifiOnly); updateFrequency=prefs.getInt("updateFrequency",updateFrequency)
                shelfSort=prefs.getInt("shelfSort",shelfSort).coerceIn(0,2)
                cacheLimitMb=prefs.getInt("cacheLimitMb",cacheLimitMb).coerceIn(64,2048)
                searchConcurrency=prefs.getInt("searchConcurrency",searchConcurrency).coerceIn(2,8)
                reloadReadingSettings()
                restoreReaderDefaults(this@Library)
                host.appearance.reload()
                scheduleBackup()
                notify("恢复完成，已合并图源与书架")
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { notify("恢复失败，本机记录已尽量保留") }
            finally {
                restoreMutationBusy502=false;importing=false
                ShelfIndexCoordinator501.finish(gate)
            }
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

    private fun readableOnlineIds():Set<String> =
        providers.asSequence().filter{it.active && it.readUsable}.map{it.id}.toSet()

    private fun offlineSpotReadable(spot:Spot):Boolean {
        val book=spot.book
        if(book.local && !book.pages.isNullOrEmpty()) {
            // Imported local files use the owned /local/<book-id>/... path;
            // legacy demo assets are excluded by the common eligibility gate.
            val page=book.pages[spot.page.coerceIn(book.pages.indices)]
            return if(page.startsWith("/local/")) runCatching {
                val file=File(files,page.removePrefix("/local/")).canonicalFile
                file.path.startsWith(files.canonicalPath+File.separator) && file.isFile
            }.getOrDefault(false) else page.matches(Regex("p[0-2][0-3]\\.jpg"))
        }
        val copy=saved.firstOrNull{sameOwnedBook(it.book,book) &&
            chapterKey(it.chapter)==chapterKey(spot.chapter) && it.count>0} ?: return false
        return runCatching {
            val file=File(files,copy.folder+"/"+spot.page.coerceIn(0,copy.count-1)).canonicalFile
            file.path.startsWith(files.canonicalPath+File.separator) && file.isFile
        }.getOrDefault(false)
    }

    val dockSpot:Spot? get() {
        if(!ready)return null
        val online=readableOnlineIds()
        val eligible:(Spot)->Boolean={dockSpotEligible(it,online,::offlineSpotReadable)}
        return if(incognito)sessionReadingSpot?.takeIf(eligible)
            else latestReadingSpot50(history,dockResumeCleared50,eligible)
    }

    fun clearDockResume50(){
        if(readingMutationBusy502)return
        if(incognito){sessionReadingSpot=null;sessionReadingOffset=0;return}
        dockResumeCleared50=true
        prefs.edit().putBoolean("dockResumeCleared50",true).apply()
        compactProgress50(keepLatest=false);flushHistory()
        notify("已清除最近续读")
    }

    /** A collection tile uses only a real, current reading record. In private
     * mode the transient session is the sole progress source. If its original
     * source is unavailable, keep the detail recovery route (e.g.换源). */
    fun readingSpotFor(book:Book):Spot?=collectionResumeSpot(book,history,incognito,sessionReadingSpot)

    fun openDownloaded(download:Saved){
        val book=download.book
        val spot=collectionResumeSpot(book,history,incognito,sessionReadingSpot,download.chapter)
            ?:Spot(book,download.chapter,0,download.count)
        val offset=if(incognito && sessionReadingSpot==spot)sessionReadingOffset else null
        open(book,true,true,spot,targetOffset=offset,skipDetail=true)
    }

    fun openFavoriteSourceChoice50(book:Book){
        open(book)
        val pending=loading
        scope.launch{
            pending?.join()
            if(screen==Screen.Detail&&sameOwnedBook(current,book)&&sheet.isBlank()&&!busy){
                sheet="alternatives";findAlternatives(book)
            }
        }
    }

    fun openFavorite(book:Book) {
        val spot=readingSpotFor(book)
        val online=readableOnlineIds()
        if(spot==null || !dockSpotEligible(spot,online,::offlineSpotReadable)) {
            open(book)
            if(sourceOwnedFavoriteUnavailable49(book)&&!incognito&&readerSmartSwitch){
                val firstLoad=loading
                scope.launch{
                    firstLoad?.join()
                    if(screen!=Screen.Detail||!sameOwnedBook(current,book)||sheet.isNotBlank())return@launch
                    val recovered=recoverOrphanFavorite49(book)
                    // Do not replace a different work or close the manual chooser
                    // if the user navigated while the probe was underway.
                    if(screen==Screen.Detail&&sameOwnedBook(current,book)&&sheet.isBlank()&&!busy){
                        if(recovered!=null)openFavorite(recovered)
                        else {sheet="alternatives";findAlternatives(book)}
                    }
                }
            }
            return
        }
        val offline=!book.local && book.pages==null && book.sid !in online
        val offset=if(incognito && sessionReadingSpot==spot)sessionReadingOffset else null
        open(book,resume=true,offline=offline,target=spot,targetOffset=offset,skipDetail=true)
    }

    fun openFromSpot(spot:Spot) {
        val online=readableOnlineIds()
        if(!dockSpotEligible(spot,online,::offlineSpotReadable)) {
            notify("原图源未启用或离线章节已删除，请重新查找图源")
            return
        }
        val offline=!spot.book.local && spot.book.sid !in online
        val offset=if(incognito && sessionReadingSpot==spot)sessionReadingOffset else null
        open(spot.book,resume=true,offline=offline,target=spot,targetOffset=offset,skipDetail=true)
    }

    private fun maybeResumeStartup(){
        if(startupResumeAttempted)return
        startupResumeAttempted=true
        if(!allowStartupResume || !resumeOnStartup || incognito || screen!=Screen.Home || sheet.isNotEmpty())return
        dockSpot?.let(::openFromSpot)
    }

    /** Visible decoded page has arrived; URL metadata alone is not a reading session. */
    fun noteActualReading() {
        if(screen!=Screen.Reader || pages.isEmpty() || part !in chapters.indices)return
        if(actualReadingRequest==requestId)return
        actualReadingRequest=requestId
        actualReadingBook=current
        if(!incognito&&!offlineOnly)readerSourceProof?.takeIf{ it.first==current.sid &&
            chapterCacheSourceFingerprint(current)==it.second }?.let{ proof->
                readerPageMetadata50.put(current,chapters[part],proof.second,pages)
            }
        saveHistory(forceRecord=true)
    }

    fun saveHistory(lastVisiblePage: Int = pos,forceRecord:Boolean=false,terminalVisibleDecoded:Boolean=false) {
        if (readingMutationBusy502 || screen!=Screen.Reader || actualReadingRequest!=requestId || actualReadingBook?.id!=current.id ||
            pages.isEmpty() || part !in chapters.indices) return
        // Clock corrections must never make a just-read item look older than
        // a retained favorite. Ties retain the newly observed first entry.
        val lastTime=history.maxOfOrNull{it.time}?.coerceAtMost(Long.MAX_VALUE-1)?:0L
        val spot = Spot(current, chapters[part], pos.coerceIn(pages.indices), pages.size,
            maxOf(System.currentTimeMillis(),lastTime+1L))
        fun samePosition(old:Spot?)=old!=null && readingOwnerKeys501.key(old.book)==readingOwnerKeys501.key(spot.book) &&
            chapterKey(old.chapter)==chapterKey(spot.chapter) && old.page==spot.page && old.total==spot.total
        if(incognito) {
            if(forceRecord || !samePosition(sessionReadingSpot))sessionReadingSpot=spot
            sessionReadingOffset=scrollOffset.coerceAtLeast(0)
            return
        }
        if(forceRecord || dockResumeCleared50 || !samePosition(history.firstOrNull())) {
            val change=advanceReadingSpots501(spot,history,readingOwners501.get(shelf,retainedLocalBooks,saved),readingOwnerKeys501)
            history=change.spots
            // Offset only belongs to the current chapter of the sole transient
            // item; never accrue per-chapter scroll history for browsing.
            retireTransientProgress50(change.retired)
            dockResumeCleared50=false
            storeReaderScrollFor(this,current.id,spot.chapter,spot.page,scrollOffset)
            historyDirty=true;historyRevision++
            // Bound writes even while continuously scrolling; only real page changes
            // change the history list. Serialization happens off the UI thread.
            if(historySaveJob?.isActive!=true)historySaveJob=scope.launch {
                while(historyDirty) {
                    delay(250L)
                    val revision=historyRevision
                    val snapshot=history
                    val json=withContext(Dispatchers.Default){gson.toJson(snapshot)}
                    if(revision==historyRevision && historyDirty) {
                        prefs.edit().putString("recent",json).putBoolean("dockResumeCleared50",dockResumeCleared50).apply()
                        historySavedSnapshot=snapshot
                        historyDirty=false
                        scheduleBackup()
                    }
                }
            }
        }
        if (terminalVisibleDecoded && lastVisiblePage >= pages.lastIndex && chapterKey(chapters[part]) !in bookMeta[current.id]?.read.orEmpty())
            markChapters(current, listOf(chapters[part]), true)
    }

    private fun persistHistoryNow(){
        if(!historyDirty && history==historySavedSnapshot)return
        // Explicit clear or lifecycle exit wins over any older background snapshot:
        // apply updates preference memory immediately; disk writes follow its order.
        prefs.edit().putString("recent",gson.toJson(history)).putBoolean("dockResumeCleared50",dockResumeCleared50).apply()
        historySavedSnapshot=history
        historyDirty=false
        scheduleBackup()
    }

    fun flushHistory() {
        if(readingMutationBusy502)return
        historySaveJob?.cancel()
        historySaveJob=null
        if(ready)persistHistoryNow()
    }

    fun endReadingSession(){
        sessionReadingSpot=null
        sessionReadingOffset=0
        actualReadingBook=null
        actualReadingRequest=-1
        favoritePrompt=null
        remindedFavorites.clear()
        alternativeCache.clear()
    }

    private fun maybePromptFavoriteOnExit(){
        val book=actualReadingBook
        actualReadingBook=null
        actualReadingRequest=-1
        if(incognito || !remindFavorite || book==null || shelf.any{it.id==book.id} ||
            (book.id in setOf("s0","s1","s2") && !book.local && book.sid.isBlank()) ||
            book.pages?.takeIf{it.isNotEmpty()}?.all{it.matches(Regex("p[0-2][0-3]\\.jpg"))}==true)return
        if(remindedFavorites.add(book.id))favoritePrompt=book
    }

    fun confirmFavoritePrompt(add:Boolean){
        val book=favoritePrompt ?: return
        favoritePrompt=null
        if(add && !incognito && shelf.none{it.id==book.id}){
            addFavoriteBook49(book)
        }
    }

    /** Shelf deletion includes only exact-owner caches. Membership-only removal
     * (detail heart) uses the same durable shelf transaction but retains caches. */
    fun deleteFavorites50(ids:Set<String>){
        removeCacheIndexes501(favoriteIds=ids,includeFavoriteCaches=true)
    }

    fun removeFavorites(ids:Set<String>) {
        removeCacheIndexes501(favoriteIds=ids)
    }

    /** The pasted URL itself is never fetched. Match exact, previously parsed works first;
     * optionally search a matching configured origin by the user-supplied title. */
    suspend fun resolveLinkedFavorites(raw:String,titleHint:String):List<Book>{
        val address=canonicalFavoriteUrl(raw)?:error("仅支持不含凭据的公网漫画链接")
        val eligible=providers.filter{it.active&&it.readUsable}
        fun stillEligible(p:Provider)=providers.any{it.id==p.id&&it.active&&it.readUsable&&it.rules==p.rules}
        fun matching(items:List<Book>)=items.mapNotNull(::normalizedComicBook)
            .filter{candidate->eligible.any{it.id==candidate.sid&&stillEligible(it)}&&
                canonicalFavoriteUrl(candidate.url)==address}
            .distinctBy{it.sid to it.url}.take(20)
        val known=matching(shelf+results+history.map{it.book}+discoverySections.flatMap{it.books})
        if(known.isNotEmpty())return known
        val candidates=eligible.filter{it.searchUsable&&sameFavoriteOrigin(it,address)}
        require(candidates.isNotEmpty()){"链接尚未被已启用图源识别，请从对应图源搜索作品"}
        val query=titleHint.trim().take(160)
        require(query.isNotBlank()){"首次收藏此链接，请填写漫画名以核对作品"}
        val found=mutableListOf<Book>()
        // Bounded search only; an exact public work URL must appear in the declared rules.
        for(p in candidates.take(6)){
            currentCoroutineContext().ensureActive()
            if(!stillEligible(p))continue
            try{
                val books=withTimeoutOrNull(7000L){network{SourceRouter.search(p,query,1)}}.orEmpty()
                if(stillEligible(p))found+=matching(books.filter{it.sid==p.id})
            }catch(e:CancellationException){throw e}
            catch(_:Exception){}
        }
        return found.distinctBy{it.sid to it.url}.take(20)
    }
    suspend fun favoriteCoverCandidates50(book:Book):List<Book>{
        val candidates=providers.filter{it.active&&it.searchUsable}.take(24)
        fun current(p:Provider)=providers.any{it.id==p.id&&it.active&&it.searchUsable&&it.rules==p.rules}
        fun ranked(items:List<Book>)=items.mapNotNull(::normalizedComicBook).filter{b->
            coverMatchRank50(book,b)<3&&b.cover.startsWith("/img?")&&
                candidates.any{it.id==b.sid&&current(it)}&&
                runCatching{Network.imageRequest(b.cover)}.isSuccess
        }.distinctBy{it.sid to it.cover}.sortedWith(compareBy<Book>{coverMatchRank50(book,it)}
            .thenBy{it.title}).take(60)
        val found=mutableListOf<Book>()
        found+=results+shelf+discoverySections.flatMap{it.books}
        val query=book.title.trim().take(160)
        if(query.isBlank())return emptyList()
        withTimeoutOrNull(28_000L){
            for(group in candidates.chunked(4)){
                val batch=coroutineScope{
                    group.map{p->async{
                        if(!current(p))emptyList() else try{
                            val rows=withTimeoutOrNull(6500L){network{SourceRouter.search(p,query,1)}}.orEmpty()
                            if(current(p))rows.filter{it.sid==p.id}.take(40)else emptyList()
                        }catch(e:CancellationException){throw e}
                        catch(_:Exception){emptyList()}
                    }}.awaitAll().flatten()
                }
                found+=batch
            }
        }
        return ranked(found)
    }

    fun addLinkedFavorite(book:Book):Boolean{
        if(!ready||shelfMutationBusy501||importing){notify("正在保存收藏，请稍后");return false}
        if(canonicalFavoriteUrl(book.url)==null||normalizedComicBook(book)==null||
            providers.none{it.id==book.sid&&it.active&&it.readUsable}){notify("图源已失效，请重新识别");return false}
        if(shelf.any{sameOwnedBook(it,book)||it.sid==book.sid&&canonicalFavoriteUrl(it.url)==canonicalFavoriteUrl(book.url)}){
            notify("已经收藏");return true
        }
        addFavoriteBook49(book)
        return true
    }

    internal fun addFavoriteBook49(book:Book) {
        if(!ready||shelfMutationBusy501||importing){notify("正在保存缓存与收藏，请稍后");return}
        if(shelf.any{sameOwnedBook(it,book)})return
        shelf=listOf(book)+shelf
        keep("shelf",shelf)
        captureFavoriteCover49(this,book)
        if(sameOwnedBook(current,book)&&chapters.isNotEmpty()){
            rememberFavoriteCatalog49(book,oldFavoriteCatalog49(book,chapters));noteCatalog(book,chapters)
        }
        notify("已加入收藏")
    }

    fun favorite() {
        val b=current
        if(shelf.any{sameOwnedBook(it,b)}) {
            removeFavorites(shelf.filter{sameOwnedBook(it,b)}.map{it.id}.toSet())
        }else{
            addFavoriteBook49(b)
        }
    }

    /** Only used by the dedicated, confirmed delete-local-copy action. */
    internal fun retryLocalCleanup502(){
        if(shelfMutationBusy501||!ready||pendingLocalCleanup502.isEmpty()||localCleanupJob502?.isActive==true)return
        localCleanupJob502=scope.launch{cleanupLocalCopies502()}
    }
    private suspend fun cleanupLocalCopies502(){
        val eligible=pendingLocalCleanup502.filter{candidate->localCopies.none{it.id==candidate}}
        val cleaned=withContext(Dispatchers.IO){eligible.filterTo(linkedSetOf()){eraseLocalCopy502(files,it)}}
        if(cleaned.isNotEmpty()){
            val remaining=pendingLocalCleanup502-cleaned
            if(withContext(writes+NonCancellable){prefs.edit().putStringSet("pendingLocalCleanup502",remaining).commit()})
                pendingLocalCleanup502=remaining
        }
    }
    fun deleteLocalCopy() {
        val b=current
        if(!b.local || !validLocalCopyId502(b.id) || deletingLocalCopy || shelfMutationBusy501||importing||!ready)return
        val gate=ShelfIndexCoordinator501.begin()?:run{notify("正在保存记录，请稍后");return}
        flushHistory();flushReaderProgress(this)
        deletingLocalCopy=true
        scope.launch(NonCancellable){
            var committed=false
            try{
                localCleanupJob502?.join()
                val previous=mapOf("shelf" to gson.toJson(shelf),"retainedLocalBooks" to gson.toJson(retainedLocalBooks),
                    "recent" to gson.toJson(history),"marks" to gson.toJson(marks),"bookMeta" to gson.toJson(bookMeta))
                val nextShelf=shelf.filterNot{it.id==b.id}
                val nextLocal=retainedLocalBooks.filterNot{it.id==b.id}
                val nextHistory=history.filterNot{sameOwnedBook(it.book,b)}
                val nextMarks=marks.filterNot{sameOwnedBook(it.book,b)}
                val nextMeta=bookMeta-b.id
                val beforeJournal=pendingLocalCleanup502
                val afterJournal=beforeJournal+b.id
                val next=mapOf("shelf" to gson.toJson(nextShelf),"retainedLocalBooks" to gson.toJson(nextLocal),
                    "recent" to gson.toJson(nextHistory),"marks" to gson.toJson(nextMarks),"bookMeta" to gson.toJson(nextMeta))
                committed=withContext(writes){
                    fun write(rows:Map<String,String>,journal:Set<String>):Boolean{
                        val editor=prefs.edit().putStringSet("pendingLocalCleanup502",journal)
                        rows.forEach{(key,value)->editor.putString(key,value)}
                        return editor.commit()
                    }
                    commitLocalCopyIndex502(previous,next,beforeJournal,afterJournal,::write)
                }
                if(!committed){notify("本地副本记录保存失败，原文件已保留");return@launch}
                shelf=nextShelf;retainedLocalBooks=nextLocal;history=nextHistory;marks=nextMarks;bookMeta=nextMeta
                historySavedSnapshot=nextHistory;historyDirty=false;historyRevision++
                if(sessionReadingSpot?.book?.id==b.id){sessionReadingSpot=null;sessionReadingOffset=0}
                results=results.filterNot{it.id==b.id};pendingLocalCleanup502=afterJournal
                cleanupLocalCopies502()
                scheduleBackup()
                notify(if(b.id in pendingLocalCleanup502)"记录已移除，文件待清理；可在离线缓存重试" else "已删除应用内副本")
            }catch(e:Exception){notify(if(committed)"记录已移除，文件可稍后重试清理" else "本地副本删除失败，未删除文件")}
            finally{
                deletingLocalCopy=false;ShelfIndexCoordinator501.finish(gate)
                if(committed&&current.id==b.id&&screen==Screen.Detail)back()
            }
        }
    }

    fun mark() {
        if(readingMutationBusy502)return
        if(incognito||part !in chapters.indices||pages.isEmpty())return
        val spot = Spot(current, chapters[part], pos, pages.size)
        val rest =
            marks.filterNot {
                sameOwnedBook(it.book,current) && chapterKey(it.chapter) == chapterKey(spot.chapter) && it.page == pos
            }
        marks = if (rest.size == marks.size) listOf(spot) + marks else rest
        keep("marks", marks)
    }

    private fun navigate(dest: Screen) {
        if (screen == Screen.Search && dest != Screen.Detail) {
            stopSearch49()
        }
        if(dest!=Screen.Search)consumeSearchFocus49()
        if (screen == Screen.Reader && dest != Screen.Reader) {
            chapters.getOrNull(part)?.takeIf{pages.isNotEmpty()}?.let{storeReaderScroll(this,it,pos,scrollOffset)}
            saveHistory()
            flushReaderProgress(this)
            flushHistory()
            restoreReaderDefaults(this)
            if(dest!=Screen.Settings)maybePromptFavoriteOnExit()
        }
        if (screen != Screen.Reader && dest == Screen.Reader) applyReaderOverrides(this, current.id)
        sheet = ""
        screen = dest
        if(dest!=Screen.Reader && ready)retryCacheCleanup501()
        if(ready) { if(dest==Screen.Home)discovery.healthChanged();discovery.setHomeVisible(dest==Screen.Home) }
        lastBack = 0
    }

    fun go(dest: Screen) {
        if(readingMutationBusy502)return
        if (dest == screen) { sheet = ""; return }
        if(dest==Screen.Search){
            // Back navigation uses navigate() instead: the exact result set and
            // SaveableStateProvider's scroll position survive returning from detail.
            // An explicit Search entry from a root/other page is a NEW search.
            query=""
            resetSourceSearch()
            searchFocusRequested49=true
        }
        navigationIsBack=false
        // A bottom navigation tab is a new top-level destination. Secondary pages push.
        backStack = when {
            dest == Screen.Home -> emptyList()
            dest in rootTabs -> listOf(Screen.Home)
            dest == Screen.Detail && screen == Screen.Reader -> backStack.dropLast(1)
            else -> backStack + screen
        }
        navigate(dest)
    }

    fun back() {
        if(readingMutationBusy502)return
        if (sheet.isNotEmpty()) { sheet = ""; return }
        if (screen == Screen.Home) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (lastBack != 0L && now - lastBack < 2000) {
                lastBack = 0
                endReadingSession()
                host.moveTaskToBack(true)
            } else {
                lastBack = now
                notify("再按一次返回桌面")
            }
            return
        }
        if (screen == Screen.Reader || screen == Screen.Detail) {
            loadingGeneration++
            loading?.cancel()
            busy = false
            error = ""
        }
        val dest = backPreview
        navigationIsBack=true
        backStack = backStack.dropLast(1)
        navigate(dest)
    }

    fun source(b: Book) =
        providers.firstOrNull { it.id == b.sid && it.active } ?: error("请先导入并启用对应图源")

    /** Bind temporary chapter metadata to exact enabled rules, not only editable source names. */
    fun chapterCacheSourceFingerprint(b:Book):String? {
        val provider=providers.firstOrNull { it.id==b.sid && it.active } ?: return null
        return synchronized(chapterFingerprints) {
            val cached=chapterFingerprints[provider.id]
            if(cached!=null && cached.first==provider.rules) cached.second
            else effectiveSourceFingerprint(provider.rules).also { fingerprint->
                chapterFingerprints[provider.id]=provider.rules to fingerprint
                if(chapterFingerprints.size>64)chapterFingerprints.remove(chapterFingerprints.keys.first())
            }
        }
    }

    suspend fun fetchChapterForCache(b:Book,c:Chapter):List<String> {
        val provider=source(b)
        return network { SourceRouter.pages(provider,b,c) }
    }

    /** Adjacent chapter metadata is transient until it is actually visible. Offline
     * reading only accepts an exact saved chapter; private reading never consults/warms
     * the persistent rolling cache. Even an in-flight source edit invalidates this result. */
    internal suspend fun readerWindowSlice(index:Int,book:Book,revision:Int,allowNetwork:Boolean):ReaderSlice49? {
        val chapter=chapters.getOrNull(index)?:return null
        val privateMode=incognito
        val offline=offlineOnly
        fun valid()=screen==Screen.Reader && readerWindowRevision==revision && sameOwnedBook(current,book) &&
            incognito==privateMode && offlineOnly==offline && chapters.getOrNull(index)==chapter
        if(!valid())return null
        val download=saved.firstOrNull{sameOwnedBook(it.book,book)&&chapterKey(it.chapter)==chapterKey(chapter)}
        val localPaths=book.pages ?: download?.takeIf{d->
            checkCacheRecord501(d)
        }?.let{d->List(d.count){"/local/"+d.folder+"/"+it}}
        ensureActiveReaderWindow(valid())
        if(localPaths!=null)return localPaths.takeIf{it.isNotEmpty()}?.let{ReaderSlice49(index,chapter,it)}
        if(offline)return null
        val provider=providers.firstOrNull{it.id==book.sid&&it.active&&it.readUsable}?:return null
        val fingerprint=chapterCacheSourceFingerprint(book)?:return null
        val cached=if(!privateMode)rollingChapterCache(this).pages(book,chapter,fingerprint) else null
        ensureActiveReaderWindow(valid())
        if(chapterCacheSourceFingerprint(book)!=fingerprint||providers.none{it.id==provider.id&&it.active&&it.rules==provider.rules})return null
        val items=cached ?: if(allowNetwork)withTimeoutOrNull(18_000L){network{SourceRouter.pages(provider,book,chapter)}} else null
        ensureActiveReaderWindow(valid())
        if(chapterCacheSourceFingerprint(book)!=fingerprint || providers.none{it.id==provider.id&&it.active&&it.rules==provider.rules})return null
        return items?.takeIf{it.isNotEmpty()&&it.size<=2000&&it.sumOf{path->path.length.toLong()}<=2_000_000L}
            ?.let{ReaderSlice49(index,chapter,it,fingerprint)}
    }

    private suspend fun ensureActiveReaderWindow(valid:Boolean){
        currentCoroutineContext().ensureActive()
        if(!valid)throw CancellationException("阅读窗口已更改")
    }

    /** Explicit page navigator selection starts a new viewport at that page. */
    internal fun seekReaderPage(index:Int) {
        if(screen!=Screen.Reader||index !in pages.indices||busy)return
        pos=index
        scrollOffset=0
        chapters.getOrNull(part)?.let{storeReaderScroll(this,it,index,0)}
        requestId++
        readerWindowRevision++
        readerRefreshRequestId=-1
    }

    /** Change the *logical* chapter without remounting its visible list. The read
     * request generation still changes to invalidate old retry/health callbacks. */
    internal fun activateReaderWindowPage(book:Book,revision:Int,slice:ReaderSlice49,page:Int,offset:Int):Boolean{
        if(screen!=Screen.Reader || readerWindowRevision!=revision || busy || sheet.isNotBlank() ||
            current.id!=book.id || current.sid!=book.sid || chapters.getOrNull(slice.part)!=slice.chapter || page !in slice.paths.indices)return false
        if(slice.part!=part){
            if(slice.sourceFingerprint!=null && chapterCacheSourceFingerprint(book)!=slice.sourceFingerprint)return false
            saveHistory()
            part=slice.part
            pages=slice.paths
            readerSourceProof=if(incognito||offlineOnly)null else slice.sourceFingerprint?.let{book.sid to it}
            requestId++
            readerRefreshRequestId=-1
        }
        pos=page
        scrollOffset=offset.coerceAtLeast(0)
        return true
    }

    fun websiteOnly(b:Book):Boolean = !b.local && b.pages==null && providers.any { it.id==b.sid && it.active && !it.readUsable }
    fun nativeResultAvailable(b:Book):Boolean = b.local || b.pages!=null ||
        providers.any{it.id==b.sid && it.active && it.readUsable} ||
        saved.any{sameOwnedBook(it.book,b) && it.count>0}
    /** A smart switch verifies the destination, but never treats one decoded sample
     * as a full-chapter guarantee. Old shelf/history/downloads stay intact. The new
     * request records progress only when the actual Reader view decodes a page. */
    internal var smartReaderFixture502:SmartReaderFixture502?=null
    private data class SmartReaderTarget(
        val provider:Provider,val book:Book,val chapters:List<Chapter>,val chapter:Chapter,
        val pages:List<String>,val position:ReaderPosition,val destinationBefore:Spot?,val preserveDestination:Boolean
    )

    private fun smartSourceAllowed(p:Provider):Boolean =
        p.active && p.readUsable && !isRetiredPlugin(p) &&
            sourceInfo[p.id]?.status !in setOf("仅预览","需要授权","原生待适配")

    private suspend fun tryAutomaticReaderSwitch(
        original:Book,oldChapters:List<Chapter>,failedChapter:Chapter,requestedPage:Int,requestedOffset:Int,
        oldCount:Int,generation:Int,visiblePart:Int,directResume:Boolean=false,
        requireNoDecoded:Boolean=false
    ):Boolean {
        val initialRequest=requestId
        val oldProvider=providers.firstOrNull{it.id==original.sid} ?: return false
        fun stillCurrent()= generation==loadingGeneration && requestId==initialRequest && screen==Screen.Reader &&
            current.id==original.id && current.sid==original.sid && part==visiblePart && sheet.isEmpty() &&
            readerSmartSwitch && !incognito && !offlineOnly && !readingMutationBusy502 &&
            host.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) &&
            (!requireNoDecoded || pages.isEmpty() || actualReadingRequest!=initialRequest || actualReadingBook?.id!=original.id)
        fun providerCurrent(p:Provider)=providers.any{it.id==p.id && it.rules==p.rules && smartSourceAllowed(it)}
        if(!stillCurrent() || !smartSourceAllowed(oldProvider) || oldProvider["ruleChapterName"].isBlank() ||
            oldChapters.count{chapterIdentity(it.name)==chapterIdentity(failedChapter.name)}!=1)return false
        val eligible=providers.filter{it.id!=original.sid && smartSourceAllowed(it) && it.searchUsable &&
            it["ruleChapterName"].isNotBlank() && sourceInfo[it.id]?.status!="失败"}
            .sortedByDescending{sourceInfo[it.id]?.status=="正常"}.take(6)
        if(eligible.isEmpty() || !smartSwitchBudget.take(original,failedChapter))return false
        val possible=linkedMapOf<Pair<String,String>,Book>()
        var checked=0
        // Strict total and per-operation timeouts, no unbounded background lookup.
        // The bounded worker cancels OkHttp calls even if DNS/transport winds down late.
        val result=withTimeoutOrNull(24_000L) {
            for(provider in eligible){
                if(!stillCurrent())return@withTimeoutOrNull null
                if(!providerCurrent(provider))continue
                checked++
                val hits=try {
                    withTimeoutOrNull(5_000L){smartReaderFixture502?.search?.invoke(provider,original.title.take(160)) ?: boundedSourceHealthIO{SourceRouter.search(provider,original.title.take(160),1)}}
                        .orEmpty().mapNotNull(::normalizedComicBook)
                        .filter{it.sid==provider.id && it.url.isNotBlank()}.take(30)
                }catch(e:CancellationException){throw e}
                catch(_:Exception){emptyList()}
                for(hit in hits.filter{alternativeMatch(original,it)!=AlternativeMatch.Different})
                    possible[hit.sid to hit.url]=hit
                val candidate=uniqueConfirmedAlternative(original,hits,provider.id) ?: continue
                try {
                    val data=withTimeoutOrNull(5_000L){smartReaderFixture502?.catalog?.invoke(provider,candidate) ?: boundedSourceHealthIO{SourceRouter.catalog(provider,candidate)}} ?: continue
                    if(data.first.id!=candidate.id || data.first.sid!=provider.id ||
                        alternativeMatch(original,data.first)!=AlternativeMatch.Confirmed)continue
                    val equivalent=equivalentChapter(failedChapter,oldChapters,data.second) ?: continue
                    val destinationBefore=history.firstOrNull{sameOwnedBook(it.book,data.first)}
                    val originalSpot=history.firstOrNull{sameOwnedBook(it.book,original)}
                    val destination=newerDestinationSpot501(originalSpot,destinationBefore)
                    // Do not destroy a destination's existing newer resume.
                    // Missing destination chapter is not authority to rewind.
                    val chapter=if(destination!=null)
                        matchedDestinationChapter501(destination,data.second) ?: continue
                        else equivalent
                    if(!stillCurrent() || !providerCurrent(provider))return@withTimeoutOrNull null
                    val items=withTimeoutOrNull(6_000L){smartReaderFixture502?.pages?.invoke(provider,data.first,chapter) ?: boundedSourceHealthIO{SourceRouter.pages(provider,data.first,chapter)}} ?: continue
                    val unique=items.distinct()
                    if(items.isEmpty() || items.any{!it.startsWith("/img?")})continue
                    val position=if(destination!=null) switchedReaderPosition(destination.page,
                        readerScrollForBook(this@Library,data.first.id,destination.chapter,destination.page),destination.total,items.size)
                        else switchedReaderPosition(requestedPage,requestedOffset,oldCount,items.size)
                    val path=items[position.page]
                    val evidence=withTimeoutOrNull(6_000L){boundedSourceHealthIO{
                        decodeHealthProbeImage(smartReaderFixture502?.image?.invoke(path) ?: Network.imageBytesForProbe(path))
                    }} ?: continue
                    if(!evidence.isSubstantive(unique.size==1))continue
                    if(!stillCurrent() || !providerCurrent(provider))return@withTimeoutOrNull null
                    return@withTimeoutOrNull SmartReaderTarget(provider,data.first,data.second,chapter,items,position,destinationBefore,destination!=null)
                }catch(e:CancellationException){throw e}
                catch(_:Exception){/* failed/locked candidate; never guessed or committed */}
            }
            null
        }
        currentCoroutineContext().ensureActive()
        if(!stillCurrent())return false
        if(result==null){
            // Only show these explicit candidates when the reader is actually on the
            // failed chapter. With old pages retained while advancing, the manual
            // switch dialog would otherwise refer to the wrong visible chapter.
            if(possible.isNotEmpty() && oldChapters.getOrNull(visiblePart)==failedChapter){
                cancelAlternatives()
                alternatives=possible.values.sortedBy{alternativeMatch(original,it).ordinal}.take(100)
                alternativeTotal=eligible.size
                alternativeDone=checked
                sheet="alternatives"
            }
            return false
        }
        if(!providerCurrent(result.provider)||!providerCurrent(oldProvider)||
            history.firstOrNull{sameOwnedBook(it.book,result.book)}!=result.destinationBefore)return false
        // No suspension from the final guard through the UI commit.
        saveHistory();flushHistory()
        val rebound=if(result.preserveDestination)false else
            commitFavoriteRebound49(original,result.book,result.chapters,oldChapters,result.chapter,result.pages.size)
        currentCoroutineContext().ensureActive()
        if(!stillCurrent())return false
        current=result.book
        chapters=result.chapters
        part=result.chapters.indexOf(result.chapter)
        pos=result.position.page
        scrollOffset=result.position.offset
        pages=result.pages
        error=""
        readerSourceProof=chapterCacheSourceFingerprint(result.book)?.let{result.book.sid to it}
        if(directResume && backStack.lastOrNull()==Screen.Detail)backStack=backStack.dropLast(1)
        requestId++
        readerWindowRevision++
        readerRefreshRequestId=-1
        applyReaderOverrides(this,result.book.id)
        notify("已智能切换至 ${result.provider.name}，"+if(rebound)"已匹配收藏进度，原离线缓存保留" else if(result.preserveDestination)"保留原收藏，并继续目标源较新进度" else "原收藏与缓存保留")
        return true
    }

    /** Called only after the existing per-image retries have been exhausted.
     * All distinct remote pages of the chapter must have failed and none have
     * decoded before attempting automatic migration. A failed individual page
     * stays in its normal manual retry UI. */
    fun readerPageTerminalFailure(readRequest:Int,bookId:String,path:String,failure:Throwable) {
        if(screen!=Screen.Reader || requestId!=readRequest || current.id!=bookId || path !in pages ||
            !readerSmartSwitch || incognito || offlineOnly)return
        if(imageFailureRequest!=readRequest){
            imageFailureRequest=readRequest;terminalImageFailures.clear();terminalImageAccessBlocked=false
        }
        if(!smartSwitchFailureAllowed(failure))terminalImageAccessBlocked=true
        terminalImageFailures+=path
        if(terminalImageAccessBlocked || busy || sheet.isNotEmpty() || imageFailureProbeRequest==readRequest ||
            !wholeChapterImagesFailed(pages,terminalImageFailures,actualReadingRequest==readRequest))return
        imageFailureProbeRequest=readRequest
        val original=current
        val oldChapters=chapters
        val visiblePart=part
        val chapter=oldChapters.getOrNull(visiblePart) ?: return
        val page=pos
        val offset=scrollOffset
        val count=pages.size
        val generation=++loadingGeneration
        loading?.cancel()
        busy=true
        loading=scope.launch {
            try {
                // Coil's generic decode exception can hide an HTTP 200 login or
                // challenge page. Inspect only one original public image prefix;
                // an ambiguous non-image response is manual-only, never bypassed.
                val technicalFailure=try {
                    withTimeoutOrNull(6_000L){if(smartReaderFixture502!=null)true else boundedSourceHealthIO{Network.testImage(path);true}} ?: true
                }catch(e:CancellationException){throw e}
                catch(e:Exception){smartSwitchFailureAllowed(e) && e.message!="响应不是图片"}
                if(technicalFailure)tryAutomaticReaderSwitch(original,oldChapters,chapter,page,offset,count,generation,visiblePart,requireNoDecoded=true)
            }finally{
                if(generation==loadingGeneration)busy=false
            }
        }
    }

    // Only for a direct collection/reader recovery launch. On catalogue failure
    // a Retry action restarts the catalogue request instead of reading index 0.
    private var pendingDirectResume:Spot?=null
    private var pendingDirectOffset:Int?=null

    fun retryReaderLoad(){
        val pending=pendingDirectResume
        if(screen==Screen.Reader && pages.isEmpty() && pending!=null && pending.book.id==current.id &&
            chapters.none{chapterKey(it)==chapterKey(pending.chapter)}){
            open(current,resume=true,offline=offlineOnly,target=pending,targetOffset=pendingDirectOffset,skipDetail=true)
        }else read(part,pos,scrollOffset,refresh=true)
    }

    fun open(b: Book, resume: Boolean = false, offline: Boolean = false, target: Spot? = null,
             targetOffset:Int?=null,skipDetail:Boolean=false) {
        if(readingMutationBusy502)return
        val directResume=(resume || target!=null) && screen!=Screen.Detail && screen!=Screen.Reader
        val immediate=skipDetail && target!=null
        val destination=if(immediate)Screen.Reader else Screen.Detail
        if (screen != Screen.Detail && screen != Screen.Reader) previous = screen
        smartSwitchBudget.clear()
        pendingDirectResume=if(immediate)target else null
        pendingDirectOffset=if(immediate)targetOffset else null
        val generation=++loadingGeneration
        loading?.cancel()
        if(immediate){
            // No previous chapter pixels can leak into the new reader loading
            // frame. Commit the final destination once, never a Detail bridge.
            pages=emptyList()
            part=0
            pos=target?.page?.coerceAtLeast(0) ?: 0
            scrollOffset=targetOffset?.coerceAtLeast(0) ?: 0
        }
        current = b
        chapters = emptyList()
        error = ""
        offlineOnly = offline
        busy = true
        go(destination)
        loading =
            scope.launch {
                val local =
                    saved.filter { sameOwnedBook(it.book,b) }.sortedBy { it.order }.map { it.chapter }
                try {
                    when {
                        b.pages != null -> chapters = listOf(Chapter("全一话"))
                        offline -> chapters = local
                        else -> {
                            val provider = source(b)
                            require(provider.readUsable) { "此图源不支持原生阅读，请换用可阅读的图源" }
                            val fingerprint=if(!incognito)chapterCacheSourceFingerprint(b) else null
                            val cached=if(immediate && target!=null && fingerprint!=null)
                                readerCatalog.get(b,fingerprint,target.chapter) else null
                            val data = cached ?: network { SourceRouter.catalog(provider, b) }
                            ensureActive()
                            if(generation!=loadingGeneration || screen!=destination || current.id!=b.id)return@launch
                            require(providers.any{it.id==provider.id && it.active && it.rules==provider.rules}){"图源已更改，请重新打开"}
                            current = data.first
                            chapters = data.second.distinctBy { chapterKey(it) }
                            if(cached==null){
                                if(!incognito && fingerprint!=null)readerCatalog.put(current,fingerprint,chapters)
                                noteCatalog(current, chapters)
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if(generation!=loadingGeneration || screen!=destination || current.id!=b.id)return@launch
                    if (local.isEmpty()) error = sourceDiagnostic(e.message)
                    else {
                        chapters = local
                        notify("当前仅显示离线章节")
                    }
                }
                if(generation!=loadingGeneration || screen!=destination || current.id!=b.id)return@launch
                busy = false
                if(immediate && target!=null && chapters.none{chapterKey(it)==chapterKey(target.chapter)}){
                    error=error.ifBlank{"目录中未找到上次阅读的章节，可重试或选择其他章节"}
                    return@launch
                }
                if (chapters.isNotEmpty() && (resume || target != null)){
                    pendingDirectResume=null;pendingDirectOffset=null
                    // Already at Reader in the immediate route; the existing
                    // Detail stack-pop path applies only to legacy opens.
                    resumeFrom(target,directResume&&!immediate,targetOffset=targetOffset,restoreTargetOffset=resume)
                }
            }
    }

    fun resumeFrom(target: Spot? = null,directResume:Boolean=false,
                   targetOffset:Int?=null,restoreTargetOffset:Boolean=false) {
        val r = target?.takeIf{sameOwnedBook(it.book,current)} ?: readingSpotFor(current)
        val i = chapters.indexOfFirst { r != null && chapterKey(it) == chapterKey(r.chapter) }
        if (target != null && i < 0) {
            notify("目录中没有该章节")
            return
        }
        val page = if (i < 0) 0 else r?.page ?: 0
        val offset=if(i<0)0 else targetOffset ?: when {
            incognito -> if(sessionReadingSpot==r)sessionReadingOffset else 0
            target==null||restoreTargetOffset -> readerScrollFor(this,chapters[i],page)
            else -> 0
        }
        read(maxOf(i, 0), page, offset,directResume=directResume)
    }

    fun read(i: Int, p: Int = 0, offset: Int = 0, refresh:Boolean=false,directResume:Boolean=false) {
        if(readingMutationBusy502)return
        if (i !in chapters.indices) {
            notify("已到章节边界")
            return
        }
        pendingDirectResume=null;pendingDirectOffset=null
        val keepPrevious=screen==Screen.Reader && pages.isNotEmpty()
        val previousPart=part
        val previousPages=if(keepPrevious)pages else emptyList()
        val refreshedPaths=if(keepPrevious && refresh && i==previousPart)pages.distinct()else emptyList()
        val generation=++loadingGeneration
        loading?.cancel()
        go(Screen.Reader)
        // navigate() applies the profile on entry. Ordinary next-chapter
        // transitions keep the active controls and avoid reparsing preferences.
        if(readerState(this).bookId!=current.id)applyReaderOverrides(this,current.id)
        busy = true
        if(!keepPrevious) {
            part=i
            pages=emptyList()
            pos=p.coerceAtLeast(0)
            scrollOffset=offset.coerceAtLeast(0)
        }
        error = ""
        val b = current
        val oldCatalog=chapters
        val c = chapters[i]
        val visiblePart=if(keepPrevious)previousPart else i
        val oldCount=if(keepPrevious && previousPart==i)previousPages.size else
            history.firstOrNull{sameOwnedBook(it.book,b) && chapterKey(it.chapter)==chapterKey(c)}?.total ?: 0
        fun mayRetryChapter(failure:Throwable)=readerSmartSwitch && !incognito && !offlineOnly &&
            providers.firstOrNull{it.id==b.sid}?.let(::smartSourceAllowed)==true && smartSwitchFailureAllowed(failure)
        loading =
            scope.launch {
                try {
                    val stored = saved.find { sameOwnedBook(it.book,b) && chapterKey(it.chapter) == chapterKey(c) }
                    val download = stored?.takeIf{row->checkCacheRecord501(row)}
                    val damaged=stored!=null && download==null
                    var proof:Pair<String,String>?=null
                    val items =
                        b.pages
                            ?: if (download != null)
                                List(download.count) { "/local/" + download.folder + "/" + it }
                            else {
                                val fingerprint=if(!incognito)chapterCacheSourceFingerprint(b) else null
                                proof=fingerprint?.let { b.sid to it }
                                val temporary=rollingChapterCache(this@Library)
                                val cached=if(!refresh && fingerprint!=null)
                                    (if(!offlineOnly)readerPageMetadata50.get(b,c,fingerprint) else null)
                                        ?:temporary.pages(b,c,fingerprint,allowPartial=!offlineOnly) else null
                                cached ?: run {
                                    require(!offlineOnly) { if(damaged)"缓存不完整，请联网修复本话" else "离线文件已删除" }
                                    suspend fun fresh():List<String> = fetchChapterForCache(b,c).also{
                                        require(it.isNotEmpty()){"没有画页"}
                                    }
                                    val fetched=try{fresh()}
                                    catch(e:CancellationException){throw e}
                                    catch(e:Exception){
                                        if(!mayRetryChapter(e))throw e
                                        delay(450L)
                                        if(generation!=loadingGeneration || screen!=Screen.Reader || current.id!=b.id ||
                                            part!=visiblePart || sheet.isNotEmpty())throw e
                                        withTimeoutOrNull(12_000L){fresh()} ?: throw IOException("连接超时")
                                    }
                                    // Refresh may fail due to a temporary network outage. Only
                                    // invalidate the old temporary cache after replacement metadata
                                    // has been confirmed; never delete permanent downloads.
                                    if(refresh && fingerprint!=null){
                                        readerPageMetadata50.clear()
                                        try {
                                            temporary.invalidateMetadata(b,c,fingerprint)
                                            for(path in refreshedPaths)temporary.invalidateImage(path)
                                        }catch(e:CancellationException){throw e}
                                        catch(_:Exception){ /* visible images still force a fresh request */ }
                                    }
                                    fetched
                                }
                            }
                    require(items.isNotEmpty()) { "没有画页" }
                    ensureActive()
                    if(generation!=loadingGeneration || screen!=Screen.Reader || current.id!=b.id ||
                        part!=(if(keepPrevious)previousPart else i))return@launch
                    part=i
                    pos = p.coerceIn(items.indices)
                    scrollOffset = if (pos == p) offset.coerceAtLeast(0) else 0
                    readerSourceProof=proof
                    pages = items
                    if(directResume && backStack.lastOrNull()==Screen.Detail) {
                        // A History/Dock shortcut opens an intermediate Detail to fetch the
                        // catalogue. Once actual reading succeeds, it is not a destination the
                        // user visited; Back returns directly to History or the root tab.
                        backStack=backStack.dropLast(1)
                    }
                    requestId++
                    readerWindowRevision++
                    readerRefreshRequestId=if(refresh)requestId else -1
                    saveHistory()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if(generation==loadingGeneration && current.id==b.id &&
                        part==(if(keepPrevious)previousPart else i)){
                        val damaged=saved.any{sameOwnedBook(it.book,b)&&chapterKey(it.chapter)==chapterKey(c)&&cacheIntegrity501[it.folder]==false}
                        val reason=sourceDiagnostic(e.message)
                        val diagnostic=(if(damaged&&!reason.startsWith("缓存不完整"))"缓存不完整 · " else "")+reason
                        // A refresh of a successfully decoded chapter is not a whole-chapter
                        // failure. A failed transition to a different chapter may be recovered.
                        if(mayRetryChapter(e) && (!keepPrevious || previousPart!=i || actualReadingRequest!=requestId)){
                            if(tryAutomaticReaderSwitch(b,oldCatalog,c,p.coerceAtLeast(0),offset.coerceAtLeast(0),
                                    oldCount,generation,visiblePart,directResume,
                                    requireNoDecoded=!keepPrevious || previousPart==i))return@launch
                            if(generation!=loadingGeneration || screen!=Screen.Reader || current.id!=b.id ||
                                part!=visiblePart)return@launch
                        }
                        if(keepPrevious){
                            pages=previousPages
                            // The old reader was still displayed, so its live position is
                            // authoritative; don't reset it to a stale captured offset.
                            pos=pos.coerceIn(previousPages.indices)
                            scrollOffset=scrollOffset.coerceAtLeast(0)
                            readerRefreshRequestId=-1
                            notify((if(refresh) "刷新失败：" else "章节加载失败：") + "$diagnostic，已保留当前阅读页")
                        }else error=diagnostic
                    }
                } finally {
                    if(generation==loadingGeneration)busy=false
                }
            }
    }

    fun search(more: Boolean = false) {
        val word = normalizeSearchWord49(query)
        if (word.isEmpty()) { notify("请输入漫画名"); return }
        if (more && pending > 0) return
        searchJob?.cancel()
        val gen = ++searchGeneration
        val append = more && activeQuery == word
        activeQuery = word
        val sourceSnapshot=providers
        val localCandidates=if(append)emptyList() else shelf+(if(incognito)emptyList()else history.map{it.book})
        val savedSnapshot=saved
        if (!append) {
            sourceSearchPages.clear()
            searchRevision49++
            results=emptyList()
            if(!incognito)storeSearchHistory49(rememberSearchWord49(searchHistory49,word))
        }
        searchFailureCount49=0
        val selected = sourceSnapshot.filter { it.active && it.searchUsable && it.readUsable && sourceSearchPages[it.id]?.ended != true }
        // Local candidates and network results are normalized off the UI thread.
        pending = selected.size + if(localCandidates.isNotEmpty())1 else 0
        searchPage = if(append) searchPage+1 else 1
        canSearchMore=selected.isNotEmpty()
        val cursors=selected.associate{it.id to (sourceSearchPages[it.id]?:SourceSearchProgress())}
        searchJob = scope.launch {
            if(localCandidates.isNotEmpty()){
                val candidates=withContext(Dispatchers.Default){
                    val readable=sourceSnapshot.filter{it.active&&it.readUsable}.map{it.id}.toSet()
                    val downloads=savedSnapshot.filter{it.count>0}.map{it.book.sid to canonicalOwnedBook(it.book).id}.toSet()
                    val sampleIds=stories.map{it.id}.toSet()
                    localCandidates.asSequence().distinctBy{it.sid to it.id}
                        .filter{it.id !in sampleIds&&displayComicText(it.title).contains(word,true)}
                        .filter{it.local||it.pages!=null||it.sid in readable||(it.sid to canonicalOwnedBook(it).id) in downloads}
                        .mapNotNull(::normalizedComicBook).toList()
                }
                ensureActive()
                if(gen!=searchGeneration)return@launch
                results=candidates;pending=(pending-1).coerceAtLeast(0)
            }
            if(selected.isEmpty())return@launch
            data class Arrival(val sourceId:String,val books:List<Book>,val progress:SourceSearchProgress?,val failed:Boolean)
            val seen=results.map{it.sid to it.url.ifBlank{it.id}}.toMutableSet()
            val completed=Channel<Arrival>(searchConcurrency*2)
            val slots=Semaphore(searchConcurrency)
            val producers=launch {
                try{
                    coroutineScope {
                        for(provider in selected)launch {
                            slots.withPermit {
                                val arrival=try{
                                    val cursor=cursors.getValue(provider.id)
                                    val response=withTimeoutOrNull(55_000L){network{SourceRouter.searchPage(provider,word,cursor.page)}}
                                        ?:throw IOException("搜索超时")
                                    withContext(Dispatchers.Default){
                                        Arrival(provider.id,response.books.mapNotNull(::normalizedComicBook).filter{it.sid==provider.id},
                                            cursor.accept(response),false)
                                    }
                                }catch(e:CancellationException){throw e}
                                catch(_:Exception){Arrival(provider.id,emptyList(),null,true)}
                                completed.send(arrival)
                            }
                        }
                    }
                }finally{completed.close()}
            }
            try{
                for(first in completed){
                    // At most one UI publication per short burst. Advancing cursors and
                    // publishing the actual books are one transaction, so Stop/Back
                    // never skip unpublished results on the next page.
                    delay(90L)
                    val batch=buildList{
                        add(first)
                        while(true){add(completed.tryReceive().getOrNull()?:break)}
                    }
                    ensureActive()
                    if(gen!=searchGeneration)return@launch
                    val added=mutableListOf<Book>()
                    for(item in batch){
                        for(book in item.books)if(seen.add(book.sid to book.url.ifBlank{book.id}))added+=book
                        item.progress?.let{sourceSearchPages[item.sourceId]=it}
                        if(item.failed)searchFailureCount49++
                    }
                    if(added.isNotEmpty())results=results+added
                    pending=(pending-batch.size).coerceAtLeast(0)
                    canSearchMore=selected.any{sourceSearchPages[it.id]?.ended!=true}
                }
            } finally {
                producers.cancel()
                completed.cancel()
                if(gen==searchGeneration)pending=0
            }
        }
    }

    suspend fun readSourceInput(uri: Uri?, address: String): SourceImportBatch {
        if(importing)sourceImportPhase="正在读取图源…"
        val bytes = if (uri != null) withContext(Dispatchers.IO) {
            requireNotNull(host.contentResolver.openInputStream(uri)) { "无法打开图源文件" }.use {
                readLimit(it, 16_000_000)
            }
        } else withTimeoutOrNull(45_000L) {
            boundedSourceHealthIO { Network.bytes(address,limit=16_000_000) }
        } ?: throw IOException("读取图源超时")
        if(importing)sourceImportPhase="正在检查并过滤规则…"
        return runInterruptible(Dispatchers.Default) {
            val text=runCatching{unpack(bytes)}.getOrElse{bytes.toString(Charsets.UTF_8)}
            importSourceBatch(text)
        }
    }

    private suspend fun saveSubscriptions(next: List<SourceSubscription>) {
        check(!subscriptionReadBlocked) { "订阅记录无法读取" }
        check(next.size <= MAX_SOURCE_SUBSCRIPTIONS && next.sumOf { item ->
            item.url.length.toLong() + item.members.sumOf {
                it.localId.length.toLong()+it.remoteId.length+it.sourceName.length+it.website.length+128L
            }
        } <= 6_000_000L) { "订阅记录过多" }
        withContext(writes+NonCancellable) { writeAtomic(subscriptionFile,next) }
        subscriptions=next
    }

    /** Build import reports on the worker pool. The UI thread must never
     * re-run static rules or redact hundreds of audit rows to open a preview. */
    private suspend fun recordImportReport(report:SourceImportBatch,existing:List<Provider>,phase:String) {
        if(importing)sourceImportPhase="正在整理导入报告…"
        val time=importAuditPreviewTime ?: System.currentTimeMillis()
        val (diagnostic,audit)=runInterruptible(Dispatchers.Default) {
            val info=report.diagnostics(existing)
            info to importAudit(report,existing,time,phase,info.summary)
        }
        lastImportDiagnostics=diagnostic
        importSummary=diagnostic.summary
        installImportAudit(audit,diagnostic)
    }

    private fun installImportAudit(audit:SourceImportAudit,diagnostic:SourceImportDiagnostics?=null) {
        sourceImportAudit=compactImportAudit(listOf(audit)+sourceImportAudit.filter{it.time!=audit.time})
        val snapshot=sourceImportAudit
        scope.launch(SourceHealthPersistence.writes+NonCancellable) {
            val editor=prefs.edit().putString("sourceImportAudit42",gson.toJson(snapshot))
            if(diagnostic!=null)editor.putString("lastSourceImportDiagnostics",gson.toJson(diagnostic))
            editor.apply()
        }
        importAuditPreviewTime=if(audit.phase=="预览")audit.time else null
    }

    /** Cancellation or failure preserves the existing bounded audit, rather than
     * performing a second full validation pass while closing the preview. */
    private fun rememberImportOutcome(phase:String,message:String="") {
        val time=importAuditPreviewTime ?: System.currentTimeMillis()
        val previous=sourceImportAudit.firstOrNull{it.time==time}
        val audit=previous?.copy(phase=phase,summary=if(message.isBlank())previous.summary else message.take(300))
            ?: SourceImportAudit(time,phase,message.take(300),0,emptyList())
        installImportAudit(audit)
    }

    private var lastNativeExportIssues502:List<NativeExportIssue502> = emptyList()
    internal fun noteNativeExport502(report:NativeSourcePackExport){
        // Diagnostics hold only redacted names and fixed reason categories,
        // never copied rules, URLs or payloads. Remain local until user exports.
        lastNativeExportIssues502=report.issues
    }
    fun exportSourceAudit(uri:Uri) {
        val imports=sourceImportAudit
        val nativeExportIssues=lastNativeExportIssues502
        // Both live and removed checks are sanitized snapshots. No rule payload,
        // book metadata, image URL, raw source ID or fingerprint leaves the app.
        fun exportCheck(name:String,h:SourceHealth):Map<String,Any> {
            fun redact(stages:List<SourceHealthStage>)=stages.map{stage->stage.copy(detail=auditText(stage.detail,150))}
            return mapOf("name" to auditText(name,100),"status" to h.status,"detail" to auditText(h.detail,300),"checkedAt" to h.checkedAt,
                "lastVerifiedAt" to h.lastVerifiedAt,"lastCachedAt" to h.lastCachedAt,"stages" to redact(h.stages),
                "attempts" to h.attempts.map{a->a.copy(detail=auditText(a.detail,300),stages=redact(a.stages))})
        }
        val checks=providers.mapNotNull { p->sourceInfo[p.id]?.let { exportCheck(p.name,it) } }
        val recommendationChecks=providers.map{p->mapOf("name" to auditText(p.name,100),
            "result" to recommendationLabel50(p), "manuallyVerifiedAt" to
                (recommendationProof50[p.id]?.takeIf{it.fingerprint==effectiveSourceFingerprint(p.rules)}?.checkedAt?:0L))}
        val archivedChecks=sourceHealthArchive.map{r->exportCheck(r.name,r.health)+
            mapOf("archivedAt" to r.archivedAt,"reason" to r.reason)}
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    requireNotNull(host.contentResolver.openOutputStream(uri,"wt")) { "无法创建报告文件" }.use {
                        it.writer().use { w->gson.toJson(mapOf("imports" to imports,"checks" to checks,"archivedChecks" to archivedChecks,"recommendations" to recommendationChecks,"lastNativeExportIssues" to nativeExportIssues),w) }
                    }
                }
                notify("已导出图源诊断报告")
            }catch(e:CancellationException){throw e}
            catch(_:Exception){notify("报告导出失败")}
        }
    }

    private suspend fun commitImported(report: SourceImportBatch, address: String? = null) {
        sourceImportPhase="正在保存图源…"
        var old = providers
        val data = report.accepted.map(::sourceForOrdinaryImport)
        if(data.isEmpty())recordImportReport(report,old,"失败")
        require(data.isNotEmpty()) { "没有兼容图源，已跳过 ${report.rejected.size} 条" }
        val safeAddress = address?.let(::safeSubscriptionAddress)
        val previous = subscriptions.firstOrNull { it.url == safeAddress }
        val canRemember=!subscriptionReadBlocked && (previous!=null || subscriptions.size<MAX_SOURCE_SUBSCRIPTIONS)
        var plan: SubscriptionPlan? = null
        var subscriptionWarning = false
        val savedSources=commitSources { existing ->
            old=existing // Re-plan against the durable library, not a stale preview snapshot.
            if (safeAddress != null && canRemember) {
                // Explicit import can restore removed members; routine refresh cannot.
                plan = runCatching {
                    planSubscriptionUpdate(existing,data,safeAddress,previous,allowRestoreDeleted=true)
                }.getOrNull()
                plan?.providers ?: mergeImportedSources(existing,data)
            } else mergeImportedSources(existing,data)
        }
        if (address != null) {
            val result=plan?.subscription
            if (result != null) {
                try { saveSubscriptions(subscriptions.filterNot { it.url==result.url } + result) }
                catch (e:CancellationException) { throw e }
                catch (_:Exception) { subscriptionWarning=true }
            } else subscriptionWarning=true
        }
        recordImportReport(report,old,"已保存")

        previewSources = emptyList()
        previewImportReport = null
        previewSubscriptionAddress = null
        sourceText = ""
        notify("保存成功，$importSummary" +
            if(subscriptionWarning) "；链接未保存为订阅" else if(address!=null) "；已保存订阅" else "")
        // Queue only durably saved new sources, never re-check duplicates or start
        // networking during preview/failed writes. The setting governs future imports.
        if(smartSourceValidation)enqueueSourceValidation(newlyAddedSources(old,savedSources),"",manual=false)
    }

    fun importSource(uri: Uri? = null) {
        if (importing || sourcesSaving || !ready) return
        val address = sourceText.trim()
        sourceImportPhase="正在读取图源…"
        importing = true
        pendingSourceImportJob=scope.launch {
            try {
                val raw=readSourceInput(uri,address)
                val report=withContext(Dispatchers.Default){raw.nativeOnly()}
                pendingSourceImportJob=null
                commitImported(report,address.takeIf { uri==null })
            }
            catch (e: CancellationException) { rememberImportOutcome("已取消","已取消读取或检查");throw e }
            catch (e: Exception) { rememberImportOutcome("失败",sourceDiagnostic(e.message));notify("导入失败：${sourceDiagnostic(e.message)}") }
            finally { pendingSourceImportJob=null;importing = false;sourceImportPhase="" }
        }
    }

    fun prepareSourceImport(uri: Uri? = null) {
        if (importing || sourcesSaving || !ready) return
        val address = sourceText.trim()
        sourceImportPhase="正在读取图源…"
        importing = true

        previewSources=emptyList()
        previewImportReport=null
        previewSubscriptionAddress=null
        pendingSourceImportJob=scope.launch {
            try {
                val raw = readSourceInput(uri, address)
                val report=runInterruptible(Dispatchers.Default){raw.nativeOnly()}
                recordImportReport(report,providers,"预览")
                previewSources = report.accepted
                previewImportReport = report
                previewSubscriptionAddress=address.takeIf { uri==null }
            } catch (e: CancellationException) { rememberImportOutcome("已取消","已取消读取或检查");throw e }
            catch (e: Exception) { rememberImportOutcome("失败",sourceDiagnostic(e.message));notify("导入预览失败：${sourceDiagnostic(e.message)}") }
            finally { pendingSourceImportJob=null;importing=false;sourceImportPhase="" }
        }
    }

    fun confirmSourceImport() {
        if (previewSources.isEmpty() || importing || sourcesSaving) return
        val report = previewImportReport ?: return
        val address=previewSubscriptionAddress
        sourceImportPhase="正在保存图源…"
        importing=true
        scope.launch {
            try { commitImported(report,address) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { rememberImportOutcome("失败",sourceDiagnostic(e.message));notify("图源保存失败：${sourceDiagnostic(e.message)}") }
            finally { importing=false;sourceImportPhase="" }
        }
    }

    fun cancelSourceImport() {
        if(importAuditPreviewTime!=null)rememberImportOutcome("已取消")
        previewSources=emptyList()
        previewImportReport=null
        previewSubscriptionAddress=null
        importSummary=""
    }

    /** Refresh one subscription explicitly. Never remove sources missing upstream or resurrect
     * a source deleted by the user; preserve local IDs/enable switches for updated records. */
    fun refreshSourceSubscription(url: String) {
        if(importing || sourcesSaving || !ready) return
        if(subscriptionReadBlocked) { notify("订阅记录无法读取，暂不能刷新");return }
        val record=subscriptions.firstOrNull { it.url==url } ?: return
        if(safeSubscriptionAddress(record.url)!=record.url) { notify("订阅地址无效");return }
        importing=true
        subscriptionBusy=record.url
        scope.launch {
            var committed=false
            try {
                // Existing explicitly imported metadata-only sources may continue to
                // refresh by exact remote identity. Never downgrade a native source.
                val allowedMetadata=providers.filter { !it.usable }.map { it.remoteIdentity }.toSet()
                val report=readSourceInput(null,record.url).nativeOnly(allowedMetadata)
                recordImportReport(report,providers,"订阅刷新")
                val before=providers
                val incoming=report.accepted.map(::sourceForOrdinaryImport)
                require(incoming.isNotEmpty()) { "没有兼容图源" }
                var planned: SubscriptionPlan?=null
                val savedSources=commitSources { existing ->
                    planSubscriptionUpdate(existing,incoming,record.url,record).also { planned=it }.providers
                }
                committed=true
                if(smartSourceValidation){
                    val previousById=before.associateBy{it.id}
                    enqueueSourceValidation(savedSources.filter { p->previousById[p.id]?.let{!sameEffectiveSourceRules(it.rules,p.rules)} ?: true },"",manual=false)
                }
                val result=checkNotNull(planned).subscription
                saveSubscriptions(subscriptions.map { if(it.url==record.url) result else it })
                notify("订阅更新：新增 ${result.added} · 更新 ${result.updated} · 上游缺少 ${result.disappeared}（保留）" +
                    (if(result.skippedDeleted>0) " · 跳过已删除 ${result.skippedDeleted}" else "") +
                    (if(report.rejected.isNotEmpty()) " · 跳过不兼容 ${report.rejected.size}" else ""))
            } catch (e:CancellationException) { throw e }
            catch (_:Exception) {
                notify(if(committed) "图源规则已保存，但订阅状态保存失败，请稍后重试"
                    else "订阅刷新失败，请检查网络、链接或存储空间，原图源已保留")
            } finally { subscriptionBusy=null;importing=false;sourceImportPhase="" }
        }
    }

    /** Forget the link only; current providers, enable state and reading history remain intact. */
    fun removeSourceSubscription(url: String) {
        if(importing || sourcesSaving || !ready || subscriptions.none { it.url==url }) return
        importing=true
        scope.launch {
            try {
                saveSubscriptions(subscriptions.filterNot { it.url==url })
                notify("已移除订阅，图源和阅读记录保留")
            } catch(e:CancellationException) { throw e }
            catch(_:Exception) { notify("移除订阅失败，请检查存储空间") }
            finally { importing=false }
        }
    }

    fun exportSources(uri: Uri, items: List<Provider> = providers) {
        val selected=items.toList()
        scope.launch {
            try {
                val result=runInterruptible(Dispatchers.Default){exportNativeSourcePackReport(selected.map { p->
                    p.copy(rules=p.rules.filterKeys{key->key !in localSourcePresentationKeys})
                })}
                withContext(Dispatchers.IO) {
                    requireNotNull(host.contentResolver.openOutputStream(uri,"wt")) { "无法创建图源文件" }.use {
                        it.writer().use { w -> w.write(result.json) }
                    }
                }
                noteNativeExport502(result)
                notify("已导出 ${result.exported} 条原生图源"+
                    (if(result.duplicates>0)" · 重复 ${result.duplicates} 条" else "")+
                    (if(result.incompatible>0)" · 不可安全移植 ${result.incompatible} 条（见图源诊断）" else ""))
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { notify("导出失败，请检查文件与存储空间") }
        }
    }

    /** Manual checks enter the same background actor; an already running source
     * is not duplicated. A queued automatic task may take the manual keyword. */
    fun testSources(items: List<Provider>, word: String = ""):Boolean =
        enqueueSourceValidation(items,word.trim().take(100),manual=true)

    private fun currentSourceValidation(p:Provider):Boolean =
        sameEffectiveSourceRules(sourceRulesById[p.id],p.rules)

    private fun enqueueSourceValidation(items:List<Provider>,word:String,manual:Boolean):Boolean {
        if(items.isEmpty()||!ready)return false
        val current=items.distinctBy{it.id}.filter(::currentSourceValidation)
        // Static incompatibility is a local result, not a network operation:
        // a batch containing only already-known invalid rules completes now.
        // In particular no trailing pacing delay can hold the progress UI open.
        if(!testingSources&&current.isNotEmpty()&&current.all{sourceReasons[it.id]!=null}) {
            sourceTestGeneration++
            sourceTestCompleted=false
            batchReportedIds.clear()
            batchValidationResults.clear()
            sourceTestSkipped=0
            sourceTestTotal=current.size
            sourceTestDone=0
            for(p in current) {
                publishSourceHealth(p,SourceHealth("原生待适配",sourceReasons[p.id].orEmpty()),System.currentTimeMillis())
                batchValidationResults[p.id]=sourceInfo[p.id]?.tone ?: SourceHealthTone.Red
                if(manual)batchReportedIds+=p.id
                sourceTestDone++
            }
            sourceTestCompleted=true
            sourceTestCompletion++
            notify("校验完成 · 不可用 ${sourceTestDone}")
            return true
        }
        val (added,upgraded)=sourceValidationQueue.enqueue(current,word,manual,::currentSourceValidation)
        if(added+upgraded==0) {
            if(manual)notify("所选图源正在校验或已失效")
            return false
        }
        if(testingSources) {
            sourceTestTotal+=added
            if(manual)notify("已加入后台校验")
            return true
        }
        val generation=++sourceTestGeneration
        sourceTestCompleted=false
        batchReportedIds.clear()
        batchValidationResults.clear()
        sourceTestSkipped=0
        sourceTestDone=0
        sourceTestTotal=added
        testingSources=true
        val samples=if(incognito)emptyMap() else history.filter{spot->
            val previous=sourceInfo[spot.book.sid]
            val rules=sourceRulesById[spot.book.sid]
            previous!=null&&rules!=null&&previous.fingerprint==effectiveSourceFingerprint(rules)&&
                (previous.lastVerifiedAt>0||previous.lastCachedAt>0||previous.status=="正常")
        }.distinctBy{it.book.sid}.associate{it.book.sid to it.book}
        val backend=object:SourceHealthBackend {
            override suspend fun search(source:Provider,query:String)=boundedSourceHealthIO { SourceRouter.search(source,query,1,allowDisabled=true) }
            override suspend fun discover(source:Provider,feed:DiscoveryFeedRule)=boundedSourceHealthIO { SourceRouter.discover(source,feed,allowDisabled=true) }
            override suspend fun catalog(source:Provider,book:Book)=boundedSourceHealthIO { SourceRouter.catalog(source,book,allowDisabled=true) }
            override suspend fun pages(source:Provider,book:Book,chapter:Chapter)=boundedSourceHealthIO { SourceRouter.pages(source,book,chapter,allowDisabled=true) }
            override suspend fun decode(path:String) { decodeEvidence(path) }
            override suspend fun decodeEvidence(path:String):HealthImageEvidence {
                val bytes=boundedSourceHealthIO { Network.imageBytesForProbe(path) }
                return boundedSourceHealthIO { decodeHealthProbeImage(bytes) }
            }
        }
        if(manual)notify("正在后台校验")
        sourceTestJob=scope.launch {
            try {
                // Two workers bound concurrent I/O; the app still prioritizes
                // its foreground navigation and image requests. Main owns queue,
                // result counters and publication; parsing happens off Main.
                do {
                    coroutineScope {
                        repeat(2) {
                            launch {
                                while(isActive && generation==sourceTestGeneration) {
                                    val task=sourceValidationQueue.take()?:break
                                    val p=task.provider
                                    val started=System.currentTimeMillis()
                                    var recorded=false
                                    try {
                                        if(currentSourceValidation(p)) {
                                            val reason=sourceReasons[p.id]
                                            val preferred=if(incognito)null else samples[p.id]
                                            val probeOverride=sourceHealthProbeOverride
                                            val health=if(reason!=null)SourceHealth("原生待适配",reason)
                                                else supervisorScope {
                                                    val probe=async(Dispatchers.Default,start=CoroutineStart.LAZY) {
                                                        try { probeOverride?.invoke(p,task.word) ?: probeSourceHealth(p,task.word,backend,preferredBook=preferred) }
                                                        catch(e:CancellationException){throw e}
                                                        catch(e:Exception){SourceHealth("待检查",sourceDiagnostic(e.message),System.currentTimeMillis()-started)}
                                                    }
                                                    sourceValidationJobs[p.id]=probe
                                                    probe.start()
                                                    try{probe.await()}finally{if(sourceValidationJobs[p.id]===probe)sourceValidationJobs.remove(p.id)}
                                                }
                                            if(generation==sourceTestGeneration&&currentSourceValidation(p)) {
                                                publishSourceHealth(p,health,started)
                                                batchValidationResults[p.id]=sourceInfo[p.id]?.tone ?: health.tone
                                                // Only explicit manual batches may select red;
                                                // auto-import never disrupts the user's selection.
                                                if(task.manual)batchReportedIds+=p.id
                                                recorded=true
                                            }
                                        }
                                    }catch(e:CancellationException) {
                                        // Deleting/editing a specific source cancels only its
                                        // probe, not other queued sources.
                                        ensureActive()
                                        if(generation!=sourceTestGeneration)throw e
                                    }finally{
                                        if(generation==sourceTestGeneration) {
                                            sourceValidationQueue.finish(task)
                                            if(!recorded)sourceTestSkipped++
                                            sourceTestDone++
                                        }
                                    }
                                    // Pace only when more work remains; a finished batch
                                    // must publish its result without a useless timer.
                                    if(sourceValidationQueue.hasWaiting)delay(65)
                                }
                            }
                        }
                    }
                }while(sourceValidationQueue.hasWaiting && generation==sourceTestGeneration)
            }finally{
                if(generation==sourceTestGeneration) {
                    testingSources=false
                    sourceValidationJobs.clear()
                    sourceValidationQueue.clear()
                    if(sourceTestDone==sourceTestTotal && isActive) {
                        sourceTestCompleted=true
                        sourceTestCompletion++
                        val statuses=batchValidationResults.filterKeys{it in sourceRulesById}.values
                        notify("校验完成 · 正常 ${statuses.count{it==SourceHealthTone.Green}} · 部分可用或待确认 ${statuses.count{it==SourceHealthTone.Yellow}} · 不可用 ${statuses.count{it==SourceHealthTone.Red}}"+
                            if(sourceTestSkipped>0)" · 跳过 $sourceTestSkipped" else "")
                    }
                }
            }
        }
        return true
    }

    fun cancelSourceTests() {
        if(!testingSources)return
        sourceTestGeneration++
        sourceTestCompleted=false
        batchReportedIds.clear()
        batchValidationResults.clear()
        sourceTestJob?.cancel()
        sourceValidationJobs.values.forEach{it.cancel()}
        sourceValidationJobs.clear()
        sourceValidationQueue.clear()
        testingSources=false
        notify("校验已停止，已完成 $sourceTestDone/$sourceTestTotal")
    }

    fun enableHealthySources() {
        setSourceEnabled(sourceInfo.filterValues { it.status == "正常" }.keys, true)
    }

    fun addLocal(uris: List<Uri>, archive: Boolean) {
        if(uris.isEmpty()) return
        addLocalInternal(uris,archive,null)
    }

    fun addFolder(uri: Uri) { addLocalInternal(emptyList(),false,uri) }

    private fun addLocalInternal(uris: List<Uri>, archive: Boolean, folder:Uri?) {
        if(importing || !ready || shelfMutationBusy501) return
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

    /** Queue and completed chapters always persist together; the writer never overwrites newer UI state. */
    private fun saveQueue(): Long {
        val revision = ++downloadRevision
        if (downloadSaveJob?.isActive != true) downloadSaveJob=scope.launch {
            try {
                while (true) {
                    val writing = downloadRevision
                    val queueSnapshot = queue
                    val savedSnapshot = saved
                    val cleanupSnapshot=pendingCacheCleanup501
                    withContext(writes+NonCancellable) {
                        check(prefs.edit().putString("saved",gson.toJson(savedSnapshot))
                            .putString("downloadQueue",gson.toJson(queueSnapshot))
                            .putStringSet("pendingCacheCleanup501",cleanupSnapshot).commit()) { "缓存记录保存失败" }
                    }
                    committedCacheCleanup501=cleanupSnapshot
                    downloadCommittedRevision = writing
                    if (downloadRevision == writing) break
                }
            } catch(e:CancellationException) { throw e }
            catch(e:Exception) { notify("缓存记录保存失败，未删除原有文件，请检查存储空间") }
        }
        return revision
    }

    private suspend fun awaitDownloadWrite(revision:Long):Boolean {
        while (downloadCommittedRevision < revision) {
            val writer=downloadSaveJob ?: return false
            writer.join()
            if (downloadCommittedRevision < revision && writer==downloadSaveJob) return false
        }
        return true
    }

    private fun updateTask(id:String, transform:(DownloadTask)->DownloadTask) {
        queue=queue.map { if (it.id==id) transform(it) else it }
        saveQueue()
    }

    private fun cacheSnapshot501()=CacheIndexSnapshot501(shelf,retainedLocalBooks,saved,queue,pendingCacheCleanup501)

    private fun writeCacheIndex501(snapshot:CacheIndexSnapshot501):Boolean {
        if(cacheIndexPermit501?.invoke(snapshot)==false)return false
        return prefs.edit().putString("shelf",gson.toJson(snapshot.shelf))
            .putString("retainedLocalBooks",gson.toJson(snapshot.retained))
            .putString("saved",gson.toJson(snapshot.saved))
            .putString("downloadQueue",gson.toJson(snapshot.queue))
            .putStringSet("pendingCacheCleanup501",snapshot.pendingCleanup).commit()
    }

    private fun cacheImageDecodable501(file:File):Boolean = runCatching{
        val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
        BitmapFactory.decodeFile(file.absolutePath,bounds)
        if(bounds.outWidth<=0||bounds.outHeight<=0)return@runCatching false
        // A valid-looking header alone is not enough (a truncated file can
        // have one). Decode a bounded sample off-main, never a full long strip.
        var sample=1
        while(bounds.outWidth/sample>2048||bounds.outHeight/sample>2048||
            (bounds.outWidth.toLong()/sample)*(bounds.outHeight.toLong()/sample)>1_000_000L){
            if(sample >= (1 shl 29))return@runCatching false
            sample*=2
        }
        val bitmap=BitmapFactory.decodeFile(file.absolutePath,BitmapFactory.Options().apply{inSampleSize=sample})
            ?:return@runCatching false
        bitmap.recycle()
        true
    }.getOrDefault(false)

    /** The UI may hold an unknown row until an asynchronous check completes.
     * A known decode failure is never upgraded by a length-only check. */
    internal suspend fun checkCacheRecord501(row:Saved,deep:Boolean=false):Boolean {
        val verifyImage=deep || cacheIntegrity501[row.folder]==false
        val failedPages=cachedDecodeFailures501[row.folder].orEmpty().toSet()
        val intact=withContext(Dispatchers.IO){
            val dir=readCacheDir501(files,row.folder)
            val checking=currentCoroutineContext()
            dir!=null && validCachePageCount501(row.count) &&
                failedPages.isEmpty() &&
                checkedCachedPages501(dir,row.count){checking.ensureActive();!verifyImage||cacheImageDecodable501(it)}.size==row.count
        }
        currentCoroutineContext().ensureActive()
        val usable=intact&&cachedDecodeFailures501[row.folder].isNullOrEmpty()
        if(saved.any{it==row})cacheIntegrity501=cacheIntegrity501+(row.folder to usable)
        return usable
    }

    internal suspend fun checkVisibleCacheRecord502(row:Saved)=visibleCacheChecks502.withPermit{
        // Only visible list rows get a lightweight metadata fingerprint.
        // A repeated visit with unchanged files does not decode every page.
        val stamp=withContext(Dispatchers.IO){cacheFileStamp502(files,row)}
        if(cacheIntegrity501[row.folder]==null||cacheStamps502[row.folder]!=stamp){
            checkCacheRecord501(row,deep=true)
            if(saved.any{it==row})cacheStamps502[row.folder]=stamp
        }
    }

    internal suspend fun checkCacheRecords501(rows:List<Saved>,all:Boolean=true){
        // Scan once on entering/checking a cache view. With newly added rows
        // only the unknown records need checking; completion already verified.
        for(row in rows.distinctBy{it.folder}){
            currentCoroutineContext().ensureActive()
            if(saved.any{it==row}&&(all||row.folder !in cacheIntegrity501))checkCacheRecord501(row,deep=true)
        }
    }

    internal fun reportCachedPageFailure501(path:String){
        if(!path.startsWith("/local/"))return
        val folder=path.removePrefix("/local/").substringBefore('/')
        val index=path.substringAfterLast('/').toIntOrNull()?:return
        if(saved.any{it.folder==folder&&index in 0 until it.count}){
            cachedDecodeFailures501.getOrPut(folder){mutableSetOf()}.add(index)
            cacheIntegrity501=cacheIntegrity501+(folder to false)
        }
    }

    // Success can repair this exact page's failure evidence, but does not
    // imply the entire chapter has been decoded or verified yet.
    internal fun reportCachedPageSuccess502(path:String){
        if(!path.startsWith("/local/"))return
        val folder=path.removePrefix("/local/").substringBefore('/')
        val index=path.substringAfterLast('/').toIntOrNull()?:return
        val failed=cachedDecodeFailures501[folder]?:return
        if(!saved.any{it.folder==folder&&index in 0 until it.count}||!failed.remove(index))return
        if(failed.isEmpty()){
            cachedDecodeFailures501.remove(folder)
            cacheIntegrity501=cacheIntegrity501-folder
        }
    }

    internal fun damagedSavedForPath501(path:String):Saved? {
        if(!path.startsWith("/local/"))return null
        val folder=path.removePrefix("/local/").substringBefore('/')
        return saved.firstOrNull{it.folder==folder&&cacheIntegrity501[folder]==false}
    }

    internal fun repairedReaderPath501(path:String):Boolean {
        val folder=path.removePrefix("/local/").substringBefore('/')
        if(!path.startsWith("/local/")||folder !in pendingCacheCleanup501)return false
        val chapter=chapters.getOrNull(part)?:return false
        return saved.any{sameOwnedBook(it.book,current)&&chapterKey(it.chapter)==chapterKey(chapter)&&
            it.folder!=folder&&cacheIntegrity501[it.folder]==true}
    }

    internal val damagedReaderCache501:Saved?
        get()=chapters.getOrNull(part)?.let { chapter->
            saved.firstOrNull{sameOwnedBook(it.book,current)&&chapterKey(it.chapter)==chapterKey(chapter)&&
                cacheIntegrity501[it.folder]==false}
        }

    internal fun repairCachedChapter501(row:Saved){
        if(shelfMutationBusy501){notify("正在保存缓存，请稍后");return}
        if(saved.none{it==row}){notify("缓存记录已变更");return}
        if(providers.none{it.id==row.book.sid&&it.active&&it.readUsable}){
            notify("请先导入并启用原图源，再修复本话");return
        }
        val task=queue.firstOrNull{sameOwnedBook(it.book,row.book)&&chapterKey(it.chapter)==chapterKey(row.chapter)}
        if(task!=null){
            if(task.status in setOf("失败","已暂停"))retryDownload(task.id)
            else notify("本话已在缓存队列中")
            return
        }
        queue=queue+DownloadTask(UUID.randomUUID().toString(),row.book,row.chapter,row.order)
        saveQueue()
        resumeDownloads(resumePaused=false)
    }

    private suspend fun cleanupOrphans501(){
        // The vertical reader retains neighboring slices too. Defer old folder
        // deletion until leaving the reader, not merely changing visible chapter.
        if(screen==Screen.Reader || pendingCacheCleanup501.isEmpty())return
        val candidates=cacheCleanupCandidates501(cacheSnapshot501(),pendingCacheCleanup501.intersect(committedCacheCleanup501))
        if(candidates.isEmpty())return
        val cleaned=withContext(Dispatchers.IO){
            candidates.filterTo(linkedSetOf()){eraseOwnedCacheFolder501(files,it)}
        }
        if(cleaned.isNotEmpty()){
            pendingCacheCleanup501=pendingCacheCleanup501-cleaned
            cacheIntegrity501=cacheIntegrity501-cleaned
            cleaned.forEach{cachedDecodeFailures501.remove(it);cacheStamps502.remove(it)}
            saveQueue()
        }
    }

    internal fun retryCacheCleanup501(){
        retryLocalCleanup502()
        if(shelfMutationBusy501||screen==Screen.Reader||pendingCacheCleanup501.isEmpty()||cacheCleanupJob501?.isActive==true)return
        cacheCleanupJob501=scope.launch{cleanupOrphans501()}
    }

    /**
     * Stop a writer before calculating an index snapshot. Publish shelf, local
     * retention, completed/queued chapters and a cleanup journal in ONE checked
     * editor, then expose the new lists. Failed writes leave both indexes and
     * physical files present. The journal permits restart/retry after deletion
     * errors without accidentally reusing an orphan folder.
     */
    private fun removeCacheIndexes501(
        favoriteIds:Set<String> = emptySet(),
        includeFavoriteCaches:Boolean=false,
        selectedSaved:(Saved)->Boolean={false},
        selectedTask:(DownloadTask)->Boolean={false}
    ){
        if(!ready||shelfMutationBusy501||importing||deletingLocalCopy){notify("正在保存记录，请稍后");return}
        val favorites=shelf.filter{it.id in favoriteIds}
        val owners=favorites.filter{!it.local&&it.sid.isNotBlank()&&it.pages==null}
        fun favoriteCache(book:Book)=includeFavoriteCaches&&owners.any{sameOwnedBook(it,book)}
        fun removeSaved(row:Saved)=selectedSaved(row)||favoriteCache(row.book)
        fun removeTask(row:DownloadTask)=selectedTask(row)||favoriteCache(row.book)
        if(favorites.isEmpty()&&saved.none(::removeSaved)&&queue.none(::removeTask))return
        val token=ShelfIndexCoordinator501.begin()?:run{notify("正在保存记录，请稍后");return}
        cacheMutationBusy501=true
        pauseAfterCacheMutation501=false
        val previous=transfer
        val activeId=transferTaskId?.takeIf{previous?.isActive==true}
        val shouldContinue=previous?.isActive==true||queue.any{it.status=="等待"}
        // Cancel any previous resume callback and wait for exactly this writer.
        // Other work is requeued (not dropped) once the transaction is durable.
        resumeTransfer.cancel()
        previous?.cancel()
        orphanRecoveryJob49?.cancel()
        scope.launch(NonCancellable){
            var indexCommitted=false
            try{
                previous?.join()
                cacheCleanupJob501?.join()
                downloadSaveJob?.join()
                val before=cacheSnapshot501()
                val removedFavorites=before.shelf.filter{it.id in favoriteIds}
                val removedSaved=before.saved.filter(::removeSaved)
                val removedTasks=before.queue.filter(::removeTask)
                val folders=(removedSaved.map{it.folder}+removedTasks.map{it.id}).toSet()
                val projected=before.copy(
                    shelf=before.shelf.filterNot{it.id in favoriteIds},
                    retained=(removedFavorites.filter{it.local}+before.retained).distinctBy{it.id},
                    saved=before.saved-removedSaved.toSet(),
                    queue=before.queue-removedTasks.toSet()
                )
                val after=projected.copy(pendingCleanup=projected.pendingCleanup+cacheCleanupCandidates501(projected,folders))
                if(!withContext(writes+NonCancellable){commitCacheIndex501(before,after,::writeCacheIndex501)}){
                    notify("收藏与缓存记录保存失败，原记录和文件已保留")
                    return@launch
                }
                indexCommitted=true
                shelf=after.shelf
                retainedLocalBooks=after.retained
                saved=after.saved
                queue=after.queue
                pendingCacheCleanup501=after.pendingCleanup
                committedCacheCleanup501=after.pendingCleanup
                cacheIntegrity501=cacheIntegrity501-removedSaved.map{it.folder}.toSet()
                removedSaved.forEach{cacheStamps502.remove(it.folder)}
                compactProgress50();flushHistory()
                scheduleBackup()
                cleanupOrphans501()
                val remaining=folders.intersect(pendingCacheCleanup501).size
                val unsafe=folders.count{!validCacheFolder501(it)}
                val visibleResult=when{
                    removedFavorites.isNotEmpty()&&includeFavoriteCaches->"已删除 ${removedFavorites.size} 部收藏"
                    removedFavorites.isNotEmpty()->"已移出收藏，已缓存章节仍保留"
                    else->"已移除 ${folders.size} 项缓存记录"
                }
                notify(visibleResult+(if(remaining>0)"；${remaining} 项文件待清理，可在离线缓存重试" else "")+
                    (if(unsafe>0)"；${unsafe} 个无效目录未删除" else ""))
            }catch(e:Exception){
                notify(if(indexCommitted)"记录已保存，剩余文件可在离线缓存重试清理" else "记录保存失败，原文件仍保留")
            }finally{
                cacheMutationBusy501=false
                ShelfIndexCoordinator501.finish(token)
                scheduleBackup()
                if(pauseAfterCacheMutation501 || wifiOnly&&!wifiConnected(host)){
                    pauseDownloads()
                }else if(shouldContinue){
                    if(activeId!=null)queue=queue.map{if(it.id==activeId&&it.status=="已暂停")it.copy(status="等待")else it}
                    saveQueue()
                    resumeDownloads(resumePaused=false)
                }
            }
        }
    }

    fun download(indices: List<Int>) {
        if(shelfMutationBusy501){notify("正在保存缓存，请稍后");return}
        val b=current
        val list=chapters
        val tasks=indices.distinct().mapNotNull { i ->
            val c=list.getOrNull(i) ?: return@mapNotNull null
            if (queue.any { sameOwnedBook(it.book,b) && chapterKey(it.chapter)==chapterKey(c) }) null
            else DownloadTask(UUID.randomUUID().toString(),b,c,i)
        }
        if (tasks.isEmpty()) { notify("所选章节已在队列中"); return }
        queue=queue+tasks
        saveQueue()
        resumeDownloads(resumePaused=false)
    }

    fun pauseDownloads() {
        if(cacheMutationBusy501){pauseAfterCacheMutation501=true;return}
        resumeTransfer.cancel()
        queue=queue.map { if(it.status=="下载中" || it.status=="等待") it.copy(status="已暂停") else it }
        saveQueue()
        transfer?.cancel()
        progress=""
    }

    fun resumeDownloads(resumePaused:Boolean=true) {
        if(shelfMutationBusy501){notify("正在保存缓存，请稍后");return}
        if(wifiOnly && !wifiConnected(host)) {
            pauseDownloads()
            notify("已暂停：请连接 Wi-Fi")
            return
        }
        if(resumePaused){
            // The active worker will process these after its current task.
            // Mark waiting BEFORE the barrier's active-writer early return.
            val next=resumePausedCacheTasks501(queue)
            if(next!=queue){queue=next;saveQueue()}
        }
        if(resumeTransfer.awaitPrevious(scope,transfer){resumeDownloads(false)})return
        if(queue.none { it.status=="等待" }) return
        transfer=scope.launch {
            // Cancel blocking tracked requests immediately if the user-required Wi-Fi disappears.
            val wifiGuard=launch {
                while(isActive) {
                    if(wifiOnly && !wifiConnected(host)) { pauseDownloads(); break }
                    delay(500L)
                }
            }
            try {
                while (isActive) {
                    val job=queue.firstOrNull { it.status=="等待" } ?: break
                    if(wifiOnly && !wifiConnected(host)) { pauseDownloads(); break }
                    val id=job.id
                    transferTaskId=id
                    try {
                        // A repaired chapter keeps its previous record & bytes until
                        // all new pages are verified and the replacement index commits.
                        val existing=saved.firstOrNull{sameOwnedBook(it.book,job.book)&&chapterKey(it.chapter)==chapterKey(job.chapter)}
                        if(existing!=null&&checkCacheRecord501(existing,deep=true)){
                            queue=queue.filterNot{it.id==id};saveQueue();continue
                        }
                        val dir=ownedCacheDir501(files,id)?:error("无效任务编号")
                        require(existing?.folder!=id && saved.none{it.folder==id}){"缓存目录冲突，原文件已保留"}
                        updateTask(id) { it.copy(status="下载中",error="") }
                        val provider=source(job.book)
                        progress="正在读取 · ${job.chapter.name}"
                        val target=if(existing==null)job.book to job.chapter else{
                            // Never assume a stale chapter URL (or a matching title)
                            // still denotes this chapter. Require the original owner/key.
                            val data=cacheCatalogOverride501?.invoke(provider,job.book)?:network{SourceRouter.catalog(provider,job.book)}
                            require(sameOwnedBook(data.first,job.book)){"修复目录与原作品不一致"}
                            val chapter=data.second.filter{chapterKey(it)==chapterKey(job.chapter)}.singleOrNull()
                                ?:error("新目录中未找到唯一对应章节，原文件已保留")
                            data.first to chapter
                        }
                        val urls=cachePagesOverride501?.invoke(provider,target.first,target.second)
                            ?:network{SourceRouter.pages(provider,target.first,target.second)}
                        require(validCachePageCount501(urls.size)){
                            if(urls.isEmpty())"没有画页" else "章节超过 ${OFFLINE_CACHE_PAGE_LIMIT} 页缓存上限"
                        }
                        val reusable=existing?.takeIf{cacheMayReusePages501(it,urls)}
                        val failedReusePages=reusable?.let{cachedDecodeFailures501[it.folder].orEmpty().toSet()}.orEmpty()
                        val present=withContext(Dispatchers.IO) {
                            // Only this task's temp directory can be invalidated when
                            // address order changed. Never delete the previous Saved.
                            if(job.urls!=urls && dir.exists())check(eraseOwnedCacheFolder501(files,id)){"旧临时缓存清理失败"}
                            check((dir.isDirectory||dir.mkdir())&&ownedCacheDir501(files,id)==dir){"无法创建缓存目录"}
                            val checking=currentCoroutineContext()
                            val available=checkedCachedPages501(dir,urls.size){checking.ensureActive();cacheImageDecodable501(it)}.toMutableSet()
                            val oldDir=reusable?.let{readCacheDir501(files,it.folder)}
                            if(oldDir!=null)copyReusableCachePages501(oldDir,dir,urls.size,available,failedReusePages,
                                valid=::cacheImageDecodable501,checkActive={checking.ensureActive()})
                            available
                        }
                        updateTask(id) { it.copy(urls=urls,completed=present.size,total=urls.size) }
                        for(j in urls.indices) {
                            ensureActive()
                            if(j in present)continue
                            if(wifiOnly && !wifiConnected(host)) { pauseDownloads(); throw CancellationException("Wi-Fi changed") }
                            require(providers.any{it.id==provider.id&&it.active&&it.rules==provider.rules}){"图源已更改，请重新缓存"}
                            progress="${job.chapter.name} · ${j+1} / ${urls.size}"
                            val data=cacheImageOverride501?.invoke(urls[j])?:network { Network.imageBytes(urls[j],32_000_000) }
                            withContext(Dispatchers.IO) {
                                val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
                                BitmapFactory.decodeByteArray(data,0,data.size,bounds)
                                require(bounds.outWidth>0 && bounds.outHeight>0) { "第 ${j+1} 页图片无效" }
                                val tmp=File.createTempFile("page-$j-",".part",dir)
                                try {
                                    tmp.writeBytes(data)
                                    check(tmp.renameTo(File(dir,"$j"))) { "画页写入失败" }
                                } finally { tmp.delete() }
                            }
                            present+=j
                            updateTask(id) { it.copy(completed=present.size) }
                        }
                        val bytes=withContext(Dispatchers.IO) {
                            val checking=currentCoroutineContext()
                            check(checkedCachedPages501(dir,urls.size){checking.ensureActive();cacheImageDecodable501(it)}.size==urls.size){
                                "缓存不完整，请重试本话"
                            }
                            (urls.indices).sumOf { File(dir,"$it").length() }
                        }
                        ensureActive()
                        if (queue.none { it.id==id }) continue
                        require(providers.any{it.id==provider.id&&it.active&&it.rules==provider.rules}){"图源已更改，请重新缓存"}
                        val record=Saved(job.book,job.chapter,id,urls.size,bytes,job.order,cacheAddressFingerprint501(urls))
                        val replacing=saved.filter{sameOwnedBook(it.book,job.book)&&chapterKey(it.chapter)==chapterKey(job.chapter)}
                        // On successful replacement, schedule old UUID cleanup in the
                        // same durable queue+saved write. Original files survive failure.
                        val oldPending=pendingCacheCleanup501
                        saved=listOf(record)+saved-replacing.toSet()
                        queue=queue.filterNot { it.id==id }
                        val retire=cacheCleanupCandidates501(cacheSnapshot501(),replacing.map{it.folder})
                        pendingCacheCleanup501=oldPending+retire
                        val revision=saveQueue()
                        // A user pause must not interrupt index acknowledgement and
                        // accidentally retire the sole good copy.
                        val committed=withContext(NonCancellable){awaitDownloadWrite(revision)}
                        if (!committed) {
                            saved=saved.filterNot { it.folder==id }+replacing
                            pendingCacheCleanup501=pendingCacheCleanup501-retire+oldPending
                            if (queue.none { it.id==id }) queue=queue+job.copy(
                                status="失败",error="缓存记录保存失败",urls=urls,completed=urls.size,total=urls.size)
                            saveQueue()
                        }else{
                            cacheIntegrity501=cacheIntegrity501+(id to true)
                            retryCacheCleanup501()
                        }
                    } catch(e:CancellationException) {
                        // withContext may finish an atomic page write after cancellation while
                        // suppressing its normal UI callback. Reconcile the present files
                        // before this generation exits; the resume barrier waits for this.
                        val task=queue.firstOrNull{it.id==id}
                        if(task!=null && validCacheFolder501(id)) {
                            val count=withContext(NonCancellable+Dispatchers.IO) {
                                ownedCacheDir501(files,id)?.let{checkedCachedPages501(it,task.urls.size).size}?:0
                            }
                            if(queue.any{it.id==id})updateTask(id) {
                                it.copy(status=if(it.status=="下载中")"已暂停" else it.status,completed=count)
                            }
                        }
                        throw e
                    } catch(e:Exception) {
                        updateTask(id) { it.copy(status="失败",error=e.message.orEmpty().take(150)) }
                    }
                }
                if(queue.isEmpty()) notify("离线缓存完成")
            } finally {
                wifiGuard.cancel()
                transferTaskId=null
                progress=""
            }
        }
    }

    fun retryDownload(id: String) = retryDownloads50(setOf(id))

    internal fun retryDownloads50(ids:Set<String>) {
        if(shelfMutationBusy501){notify("正在保存缓存，请稍后");return}
        if(queue.none { it.id in ids && it.status in setOf("失败","已暂停") }) return
        queue=queue.map{if(it.id in ids && it.status in setOf("失败","已暂停"))
            it.copy(status="等待",error="") else it}
        saveQueue()
        resumeDownloads(resumePaused=false)
    }

    /** User-triggered chapter/task cleanup shares the journalled transaction. */
    fun clearBookCaches(books:List<Book>,chapterKeys:Set<String>?=null) {
        val owners=books.filter{!it.local&&it.sid.isNotBlank()&&it.pages==null}
        if(owners.isEmpty())return
        fun matches(book:Book,chapter:Chapter)=owners.any{sameOwnedBook(it,book)}&&
            (chapterKeys==null||chapterKey(chapter) in chapterKeys)
        removeCacheIndexes501(selectedSaved={matches(it.book,it.chapter)},selectedTask={matches(it.book,it.chapter)})
    }

    fun removeDownload(id:String){
        removeCacheIndexes501(selectedTask={it.id==id})
    }

    fun erase(items:List<Saved>){
        val selected=items.toSet()
        removeCacheIndexes501(selectedSaved={it in selected},selectedTask={task->
            selected.any{sameOwnedBook(it.book,task.book)&&chapterKey(it.chapter)==chapterKey(task.chapter)}})
    }

}

