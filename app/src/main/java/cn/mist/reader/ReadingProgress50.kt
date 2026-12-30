package cn.mist.reader

/** 5.0 retains progress for material intentionally kept by the reader and a
 * single last-read item, not a browsing history. A cleared Dock does not
 * discard the progress of a favorite or cached comic. */
internal fun compactReadingSpots50(
    spots: List<Spot>,
    retained: List<Book>,
    keepLatest: Boolean = true,
): List<Spot> {
    val owners = retained.map { canonicalOwnedBook(it).let { b -> b.sid to b.id } }.toSet()
    val sorted = spots.filter { it.total > 0 && it.page >= 0 && chapterKey(it.chapter).isNotBlank() }
        .sortedByDescending { it.time }
        .distinctBy { canonicalOwnedBook(it.book).let { b -> b.sid to b.id } }
    val latest = if (keepLatest) sorted.firstOrNull() else null
    return sorted.filter {
        it == latest || canonicalOwnedBook(it.book).let { b -> (b.sid to b.id) in owners }
    }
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
