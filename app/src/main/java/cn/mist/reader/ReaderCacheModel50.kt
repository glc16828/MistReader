package cn.mist.reader

internal fun cacheSelectRange50(visibleKeys:List<String>,start:String,end:String,baseline:Set<String>,add:Boolean):Set<String>{
    val from=visibleKeys.indexOf(start)
    val to=visibleKeys.indexOf(end)
    if(from<0||to<0)return baseline.intersect(visibleKeys.toSet())
    val segment=visibleKeys.subList(minOf(from,to),maxOf(from,to)+1).toSet()
    return (if(add)baseline+segment else baseline-segment).intersect(visibleKeys.toSet())
}

/** Preserve legacy persisted queue states, without showing obsolete wording. */
internal fun cacheStatus50(status:String):String=when(status){
    "下载中"->"缓存中"
    "等待"->"等待缓存"
    else->status
}

/** Very short-lived metadata for an already-opened, actually decoded chapter.
 * This avoids re-requesting its page-address list (including the first chapter,
 * which is not covered by the lookahead cache). URLs are still ordinary image
 * requests and must be decoded; this never claims an offline file exists. The
 * exact rule, owner, URL, request headers/variables and chapter are the key. */
internal class ReaderPageMetadata50(private val now:()->Long=System::currentTimeMillis) {
    private data class Key(val sid:String,val id:String,val url:String,val comicId:String?,
        val headers:Map<String,String>?,val variables:Map<String,String>?,val chapter:Chapter,val fingerprint:String)
    private data class Entry(val paths:List<String>,val until:Long)
    private val entries=LinkedHashMap<Key,Entry>(8,.75f,true)
    private fun key(book:Book,chapter:Chapter,fingerprint:String)=
        Key(book.sid,book.id,book.url,book.comicId,book.requestHeaders,book.variables,chapter,fingerprint)
    fun put(book:Book,chapter:Chapter,fingerprint:String,paths:List<String>){
        if(book.sid.isBlank()||fingerprint.isBlank()||paths.isEmpty()||paths.size>2000||
            paths.any{!it.startsWith("/img?")||it.length>32768}||paths.sumOf{it.length.toLong()}>500_000)return
        entries[key(book,chapter,fingerprint)]=Entry(paths.toList(),now()+120_000L)
        while(entries.size>12||entries.values.sumOf{e->e.paths.sumOf{it.length.toLong()}}>1_000_000L)
            entries.remove(entries.keys.first())
    }
    fun get(book:Book,chapter:Chapter,fingerprint:String):List<String>?{
        val k=key(book,chapter,fingerprint)
        val entry=entries[k]?:return null
        return if(entry.until-now() in 0L..120_000L)entry.paths else null.also{entries.remove(k)}
    }
    fun clear(){entries.clear()}
}
