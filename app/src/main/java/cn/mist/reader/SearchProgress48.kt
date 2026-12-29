package cn.mist.reader

/** Raw source identity is independent of the shelf/history or cross-source UI deduplication. */
internal data class SourceSearchProgress(
    val page:Int=1,
    val ended:Boolean=false,
    val seen:Set<String> = emptySet(),
    val repeatCount:Int=0,
) {
    fun accept(response:SearchPageResult):SourceSearchProgress {
        val digest=java.security.MessageDigest.getInstance("SHA-256")
        val keys=response.books.map{book->
            java.util.Base64.getEncoder().encodeToString(digest.digest(book.url.ifBlank{book.id}.toByteArray(Charsets.UTF_8)))
        }.toSet()
        val repeated=if(keys.isNotEmpty() && seen.containsAll(keys))repeatCount+1 else 0
        // Empty raw responses and explicit end signals stop. Two repeated pages bound broken
        // endpoints, while allowing one overlapping page when a genuine next signal exists.
        return SourceSearchProgress(page+1,!response.hasNext || keys.isEmpty() || repeated>=2 || page>=50,seen+keys,repeated)
    }
}
