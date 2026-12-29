package cn.mist.reader

/** User-facing metadata remains separate from the source's original title and rules. */
internal fun sourceDisplayName(p: Provider): String =
    p.rules["bookSourceDisplayName"]?.trim()?.takeIf(String::isNotEmpty) ?: p.name

internal fun sourceDisplayRemark(p: Provider): String =
    p.rules["sourceDisplayRemark"] ?: p["bookSourceComment"].ifBlank { p["sourceRemark"] }

internal fun sourceGroups(p: Provider): List<String> {
    val local = p.rules["sourceDisplayGroup"]
    return if(local!=null) local.lineSequence().map(String::trim).filter(String::isNotEmpty).distinct().take(32).toList()
    else listOfNotNull(p["bookSourceGroup"].trim().takeIf(String::isNotEmpty))
}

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
