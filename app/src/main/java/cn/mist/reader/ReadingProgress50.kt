package cn.mist.reader

/** 5.0 retains progress for material intentionally kept by the reader and a
 * single last-read item, not a browsing history. A cleared Dock does not
 * discard the progress of a favorite or cached comic. */
internal fun compactReadingSpots50(
    spots: List<Spot>,
    retained: List<Book>,
    keepLatest: Boolean = true,
): List<Spot> {
    val keys=ReadingOwnerKeys501()
    return compactReadingSpotsWithKeys501(spots,retained.mapTo(HashSet(),keys::key),keepLatest,keys)
}

/** Memoize the exact input to canonicalOwnedBook, not a title or URL alone.
 * The bounded cache is scoped to the Library or a one-shot compaction. A book
 * arriving with changed source/id/url is not mistaken for the previous owner. */
internal class ReadingOwnerKeys501(private val capacity:Int=8192) {
    private data class FingerprintInput(val sid:String,val url:String)
    private val canonical=object:LinkedHashMap<FingerprintInput,String>(16,.75f,true){
        override fun removeEldestEntry(eldest:MutableMap.MutableEntry<FingerprintInput,String>?)=size>capacity
    }
    internal var digestComputations=0
        private set
    fun key(book:Book):Pair<String,String>{
        val nativeRemote=!book.local&&book.pages==null&&book.sid.isNotBlank()&&book.url.isNotBlank()&&
            (book.id.startsWith("source48:")||book.id.endsWith("|"+book.url))
        val id=if(nativeRemote)canonical.getOrPut(FingerprintInput(book.sid,book.url)){
            digestComputations++
            ownedBookId(book.sid,book.url)
        }else book.id
        return book.sid to id
    }
}

/** Library replaces these list snapshots on membership changes. Rebuild only
 * when the snapshots change, including restored/imported ownership. */
internal class ReadingOwners501(private val keys:ReadingOwnerKeys501){
    private var oldShelf:List<Book>?=null
    private var oldLocal:List<Book>?=null
    private var oldSaved:List<Saved>?=null
    private var owners:Set<Pair<String,String>> = emptySet()
    private var rawIds:Set<String> = emptySet()
    internal var rebuilds=0
        private set
    fun get(shelf:List<Book>,local:List<Book>,saved:List<Saved>):Set<Pair<String,String>> {
        if(shelf!==oldShelf||local!==oldLocal||saved!==oldSaved){
            val books=shelf.asSequence()+local.asSequence()+saved.asSequence().map{it.book}
            val all=books.toList()
            owners=all.mapTo(HashSet(),keys::key)
            rawIds=all.mapTo(HashSet()){it.id}
            oldShelf=shelf;oldLocal=local;oldSaved=saved;rebuilds++
        }
        return owners
    }
    fun ids(shelf:List<Book>,local:List<Book>,saved:List<Saved>):Set<String> {
        get(shelf,local,saved)
        return rawIds
    }
}

internal fun compactReadingSpotsWithKeys501(
    spots:List<Spot>,owners:Set<Pair<String,String>>,keepLatest:Boolean,keys:ReadingOwnerKeys501
):List<Spot>{
    // Normal hot path already comes in descending time order. Sort only when a
    // restore/other producer passes an unordered list. Preserve stable tie order.
    val sorted=if((1 until spots.size).any{spots[it-1].time<spots[it].time})
        spots.sortedByDescending{it.time} else spots
    val seen=HashSet<Pair<String,String>>()
    val result=ArrayList<Spot>()
    var first=true
    for(spot in sorted){
        if(spot.total<=0||spot.page<0||chapterKey(spot.chapter).isBlank())continue
        val key=keys.key(spot.book)
        if(!seen.add(key))continue
        if((first&&keepLatest)||key in owners)result.add(spot)
        first=false
    }
    return result
}

internal data class ReadingAdvance501(val spots:List<Spot>,val retired:List<Spot>)

internal fun advanceReadingSpots501(spot:Spot,previous:List<Spot>,owners:Set<Pair<String,String>>,keys:ReadingOwnerKeys501):ReadingAdvance501 {
    val currentKey=keys.key(spot.book)
    val next=compactReadingSpotsWithKeys501(listOf(spot)+previous.filter{keys.key(it.book)!=currentKey},owners,true,keys)
    val nextKeys=next.mapTo(HashSet()){keys.key(it.book) to chapterKey(it.chapter)}
    val removed=previous.filter{old->
        val key=keys.key(old.book)
        key !in owners&&(key to chapterKey(old.chapter)) !in nextKeys
    }
    return ReadingAdvance501(next,removed)
}

/** No fallback to a much older collection when the actual latest source fails. */
internal fun latestReadingSpot50(
    spots: List<Spot>, cleared: Boolean, eligible: (Spot) -> Boolean
): Spot? = if (cleared) null else spots.maxByOrNull { it.time }?.takeIf(eligible)

/** Cover matching is a ranking aid, not a proof of identity: uncertain results
 * are explicit manual choices. No result changes the source of a favorite. */
internal fun coverMatchRank50(original:Book,candidate:Book):Int {
    val title=sourceIdentity(original.title)
    val other=sourceIdentity(candidate.title)
    val a=sourceIdentity(original.author)
    val b=sourceIdentity(candidate.author)
    if(title.isNotBlank() && title==other)
        return if(knownSourceAuthor49(a)&&knownSourceAuthor49(b)&&a==b)0 else 1
    if(alternativeQuery(title).isNotBlank() && alternativeQuery(title)==alternativeQuery(other))return 2
    return if(alternativeMatch(original,candidate)==AlternativeMatch.Unverified)2 else 3
}
