package cn.mist.reader

/** Search history is a small explicit preference, never part of reading/backup records. */
internal const val SearchHistoryKey49 = "searchHistory49"
internal const val SearchHistoryLimit49 = 30
internal fun normalizeSearchWord49(value:String):String = value.trim().take(160).trim()
internal fun normalizeSearchHistory49(values:List<String>):List<String> =
    values.asSequence().map(::normalizeSearchWord49).filter{it.isNotBlank()}
        .distinctBy(::sourceIdentity).take(SearchHistoryLimit49).toList()
internal fun rememberSearchWord49(values:List<String>,word:String):List<String> =
    normalizeSearchHistory49(listOf(word)+values)
internal fun forgetSearchWord49(values:List<String>,word:String):List<String> =
    values.filterNot{sourceIdentity(it)==sourceIdentity(word)}

internal data class SearchCard49(
    val key:String,val representative:Book,val confirmed:List<Book>,val ambiguous:List<Book> = emptyList()
)
private fun searchOwnedKey49(book:Book):String =
    stableRulesFingerprint(mapOf("sid" to book.sid,"url" to book.url.ifBlank{book.id}))

private val unknownSearchAuthors49=setOf("","未知","佚名","匿名","作者未知","不详","作者不详","暫無","暂无","unknown","anonymous","-","无","n/a")
private fun unknownAuthor49(book:Book)=sourceIdentity(book.author) in unknownSearchAuthors49
private fun sourceRank49(book:Book,health:Map<String,SourceHealth>):Int {
    if(book.local||book.pages!=null)return 4
    val value=health[book.sid]
    return when {
        value?.tone==SourceHealthTone.Green -> 3
        value?.status in setOf("失败","原生待适配","需要授权","仅预览","访问受限")->0
        value!=null&&value.lastVerifiedAt>0 -> 2
        else -> 1
    }
}

/**
 * Search cards are computed from immutable snapshots on a worker. Same-title unknown
 * authors and duplicate same-source URLs are not proof of the same edition. A proven
 * title+author cross-source group can open the highest-ranked available candidate,
 * but unresolved entries are kept distinct with a deliberate chooser.
 */
internal fun searchCards49(
    input:List<Book>,providers:List<Provider>,health:Map<String,SourceHealth>,saved:List<Saved>
):List<SearchCard49> {
    val readable=providers.asSequence().filter{it.active&&it.readUsable}.map{it.id}.toSet()
    val downloaded=saved.asSequence().filter{it.count>0}.map{it.book.sid to canonicalOwnedBook(it.book).id}.toSet()
    val sampleIds=setOf("s0","s1","s2")
    val filtered=input.asSequence().filter{
        it.id !in sampleIds || it.local || it.sid.isNotBlank()
    }.filter{it.local||it.pages!=null||it.sid in readable||
        (it.sid to canonicalOwnedBook(it).id) in downloaded}.mapNotNull(::normalizedComicBook)
        .distinctBy{it.sid to it.url.ifBlank{it.id}}.toList()
    val ordered=linkedMapOf<String,MutableList<Book>>()
    for(book in filtered) {
        val key=if(book.local||book.pages!=null||unknownAuthor49(book))searchOwnedKey49(book) else searchGroupKey(book)
        ordered.getOrPut(key){mutableListOf()}.add(book)
    }
    val ranked=compareByDescending<Book>{sourceRank49(it,health)}
        .thenByDescending{it.cover.isNotBlank()}
    val titleMatches=filtered.filterNot{it.local||it.pages!=null}.groupBy{sourceIdentity(it.title)}
    // Compute bounded choices once per title, rather than sort every result's
    // entire same-name cluster (which could be hundreds of unverified hits).
    val rankedTitles=titleMatches.mapValues{(_,books)->books.sortedWith(ranked).take(40)}
    val unknownTitles=titleMatches.mapValues{(_,books)->books.filter(::unknownAuthor49).sortedWith(ranked).take(40)}
    val output=mutableListOf<SearchCard49>()
    for((key,raw) in ordered){
        val books=raw.sortedWith(ranked)
        // One source unexpectedly reporting multiple URLs for identical author/title:
        // preserve each candidate and request confirmation, not an automatic merge.
        if(books.groupingBy{it.sid}.eachCount().values.any{it>1}) {
            books.forEach{book->output+=SearchCard49(searchOwnedKey49(book),book,listOf(book),
                listOf(book)+books.asSequence().filterNot{it==book}.take(39).toList())}
            continue
        }
        val best=books.first()
        val title=sourceIdentity(best.title)
        val uncertain=if(books.size==1&&!best.local&&best.pages==null)
            (if(unknownAuthor49(best))rankedTitles[title] else unknownTitles[title])
                .orEmpty().filterNot{it==best}.take(39)
            else emptyList()
        // For independently displayed, known distinct authors, never automatically
        // merge; if the cluster also contains unknown metadata, offer a deliberate choice.
        output+=SearchCard49(key,best,books,
            if(uncertain.isEmpty())emptyList() else listOf(best)+uncertain)
    }
    return output
}
