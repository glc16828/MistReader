package cn.mist.reader

/** A rendered chapter carries its exact owner/part/rule proof. A window never
 * synthesizes chapter or page IDs from a previous edition/source. */
internal data class ReaderSlice49(
    val part:Int,
    val chapter:Chapter,
    val paths:List<String>,
    val sourceFingerprint:String?=null,
) {
    fun pages()=paths.mapIndexed{index,path->ReaderWindowPage49(this,index,path)}
}

internal data class ReaderWindowPage49(val slice:ReaderSlice49,val index:Int,val path:String) {
    // Stable across prepend/append/prune; adjacent chapters can reuse identical URLs.
    val key:String get()="${slice.part}:${index}"
}
internal data class ReaderWindowPosition49(val page:ReaderWindowPage49,val offset:Int=0)

/** Keep one preceding and two succeeding chapters. While scrolling on an
 * interchapter boundary, a still-visible preceding chapter may survive until
 * scroll settles. The bounded fifth slice is therefore only transitional. */
internal data class ReaderWindow49(val slices:List<ReaderSlice49>) {
    fun add(next:ReaderSlice49):ReaderWindow49 {
        if(next.paths.isEmpty() || slices.any{it.part==next.part} || slices.size>=5)return this
        if(slices.isNotEmpty() && next.part!=slices.first().part-1 && next.part!=slices.last().part+1)return this
        return ReaderWindow49((slices+next).sortedBy{it.part})
    }
    fun retain(active:Int,visible:Set<Int>):ReaderWindow49 {
        val kept=slices.filter{it.part in (active-1)..(active+2) || it.part in visible}
        // Explicit jumps start a new window. Do not introduce holes in a live list.
        if(kept.isEmpty()||kept.none{it.part==active}||kept.zipWithNext().any{(a,b)->b.part!=a.part+1})return this
        return if(kept==slices)this else ReaderWindow49(kept)
    }
    fun pages()=slices.flatMap{it.pages()}
    fun spreads(dual:Boolean,coverSingle:Boolean):List<List<ReaderWindowPage49>> =
        slices.flatMap{slice->
            val pages=slice.pages()
            readerSpreads(pages.size,dual,coverSingle).map{row->row.map(pages::get)}
        }
}

/** Session-local catalogue cache: no private-session read/write and no use after
 * an exact rule change. TTL limits the time stale online directories can win. */
internal class ReaderCatalog49(private val now:()->Long=System::currentTimeMillis) {
    private data class Entry(val book:Book,val chapters:List<Chapter>,val at:Long)
    private val entries=LinkedHashMap<String,Entry>(8,.75f,true)
    private fun key(book:Book,fingerprint:String)="${book.sid}\u0000${book.id}\u0000${book.url}\u0000$fingerprint"
    fun put(book:Book,fingerprint:String,chapters:List<Chapter>) {
        if(chapters.isEmpty() || chapters.size>5000 || book.id.isBlank())return
        entries[key(book,fingerprint)]=Entry(book,chapters,now())
        while(entries.size>8)entries.remove(entries.keys.first())
    }
    fun get(book:Book,fingerprint:String,target:Chapter):Pair<Book,List<Chapter>>? {
        val k=key(book,fingerprint)
        val entry=entries[k]?:return null
        if(now()-entry.at !in 0..600_000L){entries.remove(k);return null}
        if(entry.book.comicId!=book.comicId||entry.book.variables!=book.variables||
            entry.book.requestHeaders!=book.requestHeaders)return null
        if(entry.chapters.count{chapterKey(it)==chapterKey(target)}!=1)return null
        return entry.book to entry.chapters
    }
    fun clear()=entries.clear()
}

/** Technical failure may use the existing foreground read/smart-switch path.
 * Restricted/locked chapters, private/offline sessions and reverse-tail
 * recovery never silently migrate or jump to an unrelated first page. */
internal fun forwardWindowSmartFallback(direction:Int,smart:Boolean,incognito:Boolean,
    offline:Boolean,sourceAvailable:Boolean,failure:Throwable):Boolean =
    direction==1&&smart&&!incognito&&!offline&&sourceAvailable&&smartSwitchFailureAllowed(failure)

/** Validate saved chapter contents without following a stored path outside the
 * application's private root. Checking the row alone is not enough. */
internal fun readerSavedChapterIntact(root:java.io.File,folder:String,count:Int):Boolean=runCatching{
    if(!validCachePageCount501(count))return@runCatching false
    val base=root.canonicalFile
    val dir=java.io.File(base,folder).canonicalFile
    if(!dir.isDirectory||!dir.path.startsWith(base.path+java.io.File.separator))return@runCatching false
    (0 until count).all{i->
        val file=java.io.File(dir,i.toString()).canonicalFile
        file.path.startsWith(dir.path+java.io.File.separator)&&file.isFile&&file.length()>0
    }
}.getOrDefault(false)
