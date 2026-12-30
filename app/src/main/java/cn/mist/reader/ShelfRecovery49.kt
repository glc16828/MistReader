package cn.mist.reader

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.coroutineContext

/** The remote identifiers stay source-owned. Only the membership row for the
 * confirmed equivalent work is rebound; old history/downloads/metadata are retained. */
internal fun reboundFavorite49(shelf:List<Book>,original:Book,target:Book):List<Book> {
    if(shelf.none{sameOwnedBook(it,original)})return shelf
    var inserted=false
    return shelf.mapNotNull { row ->
        if(sameOwnedBook(row,original)||sameOwnedBook(row,target)){
            if(inserted)null else target.also{inserted=true}
        }else row
    }
}

/** Keep chapter titles/URLs only, without requests, cookies or variables. The
 * catalogue must have been enumerated by a source with an explicit title rule.
 * Never derive cross-source matches from URL indices or a missing catalogue. */
internal fun favoriteCatalog49(chapters:List<Chapter>,named:Boolean):List<Chapter> =
    if(!named || chapters.isEmpty() || chapters.size>4000 ||
        chapters.any{it.syntheticName||it.name.isBlank()||it.name.length>300||chapterKey(it).length>2000})emptyList()
    else chapters.map{Chapter(it.name,it.url)}.distinctBy(::chapterKey)

internal fun confirmedShelfChapter49(old:Chapter,oldCatalog:List<Chapter>,targetCatalog:List<Chapter>):Chapter? {
    if(oldCatalog.none{chapterKey(it)==chapterKey(old) && chapterIdentity(it.name)==chapterIdentity(old.name)})return null
    return equivalentChapter(old,oldCatalog,targetCatalog)
}

internal data class ShelfRecoveryTarget49(
    val provider:Provider,val book:Book,val catalog:List<Chapter>,val chapter:Chapter,val pages:List<String>,
)

/** Probe one eligible actual image, not simply an HTTP 200/list of references.
 * Every operation is budgeted; ambiguity never picks the first same-name hit. */
internal suspend fun verifyOrphanFavorite49(
    original:Book,oldCatalog:List<Chapter>,progress:Spot?,providers:List<Provider>,
    stillOrphan:()->Boolean,eligible:(Provider)->Boolean,
    search:suspend (Provider,String)->List<Book>,
    catalog:suspend (Provider,Book)->Pair<Book,List<Chapter>>,
    pages:suspend (Provider,Book,Chapter)->List<String>,
    decode:suspend (String)->HealthImageEvidence,
):ShelfRecoveryTarget49? = withTimeoutOrNull(26_000L) {
    for(source in providers.distinctBy{it.id}.take(12)){
        coroutineContext.ensureActive()
        if(!stillOrphan())return@withTimeoutOrNull null
        if(!eligible(source))continue
        try {
            val hits=withTimeoutOrNull(5_000L){search(source,original.title.take(160))}
                ?.mapNotNull(::normalizedComicBook)?.filter{it.sid==source.id&&it.url.isNotBlank()}
                ?:continue
            val hit=uniqueConfirmedAlternative(original,hits,source.id)?:continue
            val data=withTimeoutOrNull(5_000L){catalog(source,hit)}?:continue
            val target=data.first
            val chapters=data.second.distinctBy(::chapterKey)
            if(!sameOwnedBook(hit,target)||alternativeMatch(original,target)!=AlternativeMatch.Confirmed)continue
            if(!stillOrphan()||!eligible(source))continue
            val part=if(progress!=null){
                if(source["ruleChapterName"].isBlank())continue
                confirmedShelfChapter49(progress.chapter,oldCatalog,chapters)?:continue
            }else chapters.firstOrNull()?:continue
            val images=withTimeoutOrNull(6_000L){pages(source,target,part)}?:continue
            if(images.isEmpty()||images.any{!it.startsWith("/img?")})continue
            val page=if(progress!=null)switchedReaderPosition(progress.page,0,progress.total,images.size).page else 0
            val evidence=withTimeoutOrNull(6_000L){decode(images[page])}?:continue
            if(!evidence.isSubstantive(images.distinct().size==1))continue
            coroutineContext.ensureActive()
            if(stillOrphan()&&eligible(source))
                return@withTimeoutOrNull ShelfRecoveryTarget49(source,target,chapters,part,images)
        }catch(e:CancellationException){throw e}
        catch(_:Exception){ /* another enabled source may provide the equivalent work */ }
    }
    null
}

/** Preserve the freshest confirmed progress and do not invent unknown offsets.
 * Mapped marks in other, unprobed chapters are kept under the old owner. */
internal fun reboundSpot49(old:Spot,target:Book,chapter:Chapter,newCount:Int):Spot? {
    if(old.total<=0||old.page<0||old.page>=old.total||newCount<=0)return null
    val position=switchedReaderPosition(old.page,0,old.total,newCount)
    return old.copy(book=target,chapter=chapter,page=position.page,total=newCount)
}


/** A manual chapter selection is not evidence of equivalence. The old spot
 * may be dropped by progress compaction once its shelf row is replaced, so do
 * not permit that membership change until the original spot can be mapped.
 * Explicit reset is an independent, visible user decision. */
internal fun permitsFavoriteRebound501(old:Spot?,mapped:Spot?,confirmedReset:Boolean):Boolean =
    old==null||mapped!=null||confirmedReset

/** Newer destination progress wins. Never rewind it solely because another
 * source has been selected. The destination catalogue must still identify the
 * recorded chapter before its saved position is used. */
internal fun newerDestinationSpot501(old:Spot?,target:Spot?):Spot? =
    target?.takeIf{it.total>0&&it.page in 0 until it.total&&(old==null||it.time>=old.time)}

internal fun matchedDestinationChapter501(spot:Spot,catalog:List<Chapter>):Chapter? =
    catalog.singleOrNull{chapterKey(it)==chapterKey(spot.chapter)&&
        chapterIdentity(it.name)==chapterIdentity(spot.chapter.name)}


/** SharedPreferences may update memory even when commit returns false. Reapply
 * the original complete snapshot; no caller may publish the proposed records
 * unless the checked replacement was durable. */
internal fun commitReboundPreference501(before:Map<String,String>,after:Map<String,String>,
                                        write:(Map<String,String>)->Boolean):Boolean{
    if(runCatching{write(after)}.getOrDefault(false))return true
    runCatching{write(before)}
    return false
}
