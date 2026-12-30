package cn.mist.reader

/** User-facing metadata remains separate from the source's original title and rules. */
internal fun sourceDisplayName(p: Provider): String =
    p.rules["bookSourceDisplayName"]?.trim()?.takeIf(String::isNotEmpty) ?: p.name

internal fun sourceDisplayRemark(p: Provider): String =
    p.rules["sourceDisplayRemark"] ?: p["bookSourceComment"].ifBlank { p["sourceRemark"] }

internal fun sourceGroups(p: Provider): List<String> {
    val local = p.rules["sourceDisplayGroup"]
    return local?.lineSequence()?.map(String::trim)?.filter(String::isNotEmpty)?.distinct()?.take(32)?.toList().orEmpty()
}

/** Authored grouping is informational only; user groups are created locally. */
internal fun originalSourceGroup(p:Provider):String =
    p["bookSourceGroup"].ifBlank { p["sourceGroup"] }.trim().take(150)

internal fun sourceIsPinned(p:Provider):Boolean = p.rules["sourceDisplayPinned"]=="true"

/** A source import never supplies personal grouping or pin state. The local
 * backup restore path is separate and may restore user's own metadata. */
internal fun sourceForOrdinaryImport(p:Provider):Provider =
    if("sourceDisplayGroup" !in p.rules && "sourceDisplayPinned" !in p.rules)p
    else p.copy(rules=p.rules-"sourceDisplayGroup"-"sourceDisplayPinned")

internal fun sourceGroupNames(providers: List<Provider>): List<String> =
    providers.flatMap(::sourceGroups).distinct().sortedWith(String.CASE_INSENSITIVE_ORDER)

internal fun sourceVisibleSelection(selected:Set<String>, visible:Set<String>):Set<String> =
    selected.intersect(visible)

internal fun sourceSelectAll(selected:Set<String>, visible:Set<String>):Set<String> =
    if(visible.isNotEmpty() && visible.all(selected::contains))emptySet() else visible.toSet()

internal fun sourceInvertSelection(selected:Set<String>, visible:Set<String>):Set<String> =
    visible - selected

/** Keep order within both selected and unselected partitions; never reorder hidden entries. */
internal fun sourceMove(providers:List<Provider>, ids:Set<String>, toTop:Boolean):List<Provider> {
    val (selected,remaining)=providers.partition { it.id in ids }
    return if(toTop) selected+remaining else remaining+selected
}

internal fun sourceWithPresentation(p:Provider, name:String, groups:List<String>, remark:String):Provider =
    p.copy(rules=p.rules+mapOf(
        "bookSourceDisplayName" to name.trim().take(100),
        "sourceDisplayGroup" to groups.map{it.trim().take(50)}.filter{it.isNotBlank()}.distinct().take(32).joinToString("\n"),
        "sourceDisplayRemark" to remark.trim().take(1000)
    ))

internal fun sourceAddGroup(p:Provider, group:String):Provider {
    val cleaned=group.trim().take(50)
    if(cleaned.isEmpty()||cleaned.any{it=='\n'||it=='\r'})return p
    return p.copy(rules=p.rules+("sourceDisplayGroup" to (sourceGroups(p)+cleaned).distinct().take(32).joinToString("\n")))
}

internal fun sourceRemoveGroup(p:Provider, group:String?):Provider =
    p.copy(rules=p.rules+("sourceDisplayGroup" to (if(group==null)emptyList() else sourceGroups(p).filterNot{it==group}).joinToString("\n")))


/** Explicit single-item pin/unpin; pinned providers remain a partition instead
 * of conflating the first list position with pin state. */
internal fun sourceSetPinned(providers:List<Provider>,ids:Set<String>,pinned:Boolean):List<Provider> {
    if(ids.isEmpty())return providers
    val changed=providers.map { p ->
        if(p.id in ids && sourceIsPinned(p)!=pinned)
            p.copy(rules=if(pinned)p.rules+("sourceDisplayPinned" to "true") else p.rules-"sourceDisplayPinned")
        else p
    }
    val (selected,remaining)=changed.partition { it.id in ids }
    if(pinned)return selected+remaining.filter(::sourceIsPinned)+remaining.filterNot(::sourceIsPinned)
    return remaining.filter(::sourceIsPinned)+selected+remaining.filterNot(::sourceIsPinned)
}

/** Batch top pins the set; low-frequency explicit bottom unpins and moves
 * the set to the end, preserving order within each partition. */
internal fun sourceBulkPosition(providers:List<Provider>, ids:Set<String>, toTop:Boolean):List<Provider> {
    if(toTop)return sourceSetPinned(providers,ids,true)
    return sourceMove(sourceSetPinned(providers,ids,false),ids,false)
}


/** Offset is non-positive for leftward reveal; rightward swipes cannot open. */
internal fun sourceSwipeShouldOpen(offset:Float,revealWidth:Float):Boolean =
    revealWidth>0f && offset < -revealWidth*.30f

/** Already revealed rows close on a short forward drag instead of traversing the entire rail. */
internal fun sourceSwipeSettlesOpen(wasOpen:Boolean,delta:Float,offset:Float,reveal:Float,closeThreshold:Float):Boolean =
    if(wasOpen) delta < minOf(closeThreshold,reveal*.25f) else sourceSwipeShouldOpen(offset,reveal)

/** Lock direction once for a single gesture. A vertical-first motion or a
 * closed-row right swipe never starts horizontal reveal (or triggers haptics). */
internal enum class SourceSwipeIntent49 { Pending, Vertical, Horizontal }
internal fun sourceSwipeIntent49(dx:Float,dy:Float,slop:Float,wasOpen:Boolean):SourceSwipeIntent49 {
    val x=kotlin.math.abs(dx);val y=kotlin.math.abs(dy)
    if(!wasOpen&&dx>=slop)return SourceSwipeIntent49.Vertical
    if(y>=slop && y*1.5f>=x)return SourceSwipeIntent49.Vertical
    if(x>=slop && x>=y*1.5f)return SourceSwipeIntent49.Horizontal
    return SourceSwipeIntent49.Pending
}
