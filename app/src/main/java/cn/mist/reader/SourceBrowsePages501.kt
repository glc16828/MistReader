package cn.mist.reader

internal enum class SourceBrowseStop501(val label:String){
    More(""),
    End("到底了～"),
    Limit("已达展示上限"),
    Repeated("连续重复内容，已停止加载"),
    Empty("暂无更多有效内容"),
}

/** A bounded cursor for browsing one source or its own search results.
 * Accept a response only after a successful request and normalization.
 * Distinctness follows the displayed source/url identity; duplicates cannot
 * inflate the list or consume its size limit. One full overlapping response
 * with a valid next signal is harmless; a second consecutive repeat stops. */
internal data class SourceBrowsePages501(
    val books:List<Book> = emptyList(),
    val repeats:Int=0,
    val stop:SourceBrowseStop501=SourceBrowseStop501.More,
){
    fun accept(page:Int,fresh:List<Book>,hasNext:Boolean,engineLimitReached:Boolean=false):SourceBrowsePages501{
        val merged=(books+fresh).distinctBy{it.sid to it.url}
        val overlap=if(fresh.isNotEmpty()&&merged.size==books.size)repeats+1 else 0
        val status=when{
            // A single page can overflow the display capacity even when
            // the server explicitly says it was the last page.
            merged.size>1600 || (engineLimitReached&&fresh.isNotEmpty()) -> SourceBrowseStop501.Limit
            !hasNext -> SourceBrowseStop501.End
            fresh.isEmpty() -> SourceBrowseStop501.Empty
            overlap>=2 -> SourceBrowseStop501.Repeated
            page>=20||merged.size>=1600 -> SourceBrowseStop501.Limit
            else -> SourceBrowseStop501.More
        }
        return SourceBrowsePages501(merged.take(1600),overlap,status)
    }
}
