package cn.mist.reader

import java.text.Normalizer
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Exact identity is deliberately conservative. More permissive normalization only
 * contributes candidates for explicit user review; it never authorizes migration.
 */
internal fun sourceIdentity(value: String): String =
    Normalizer.normalize(value.trim(), Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT).replace(Regex("\\s+"), " ").trim()

internal enum class AlternativeMatch { Confirmed, Unverified, Different }

private val unknownAuthor = setOf("", "未知", "佚名", "匿名", "unknown", "anonymous", "-", "n/a")
private fun candidateTitle(value:String):String =
    sourceIdentity(value).replace(Regex("""[\p{P}\p{Z}\s]"""),"")

private val editionNote=Regex("""[（(【\[]\s*(?:漫画|中文版|简体版|繁体版|彩色版|完整版|连载版)\s*[）)】\]]\s*$""")
internal fun alternativeQuery(title:String):String =
    sourceIdentity(title).replace(editionNote,"").trim()

/** Confirmed requires exact title and known, equal author. Same-title or conservative
 * title variants with differing/incomplete author are candidates, not established identity.
 * An unrelated search result is manually selectable but cannot import old progress. */
internal fun alternativeMatch(original: Book, candidate: Book): AlternativeMatch {
    if (original.sid.isBlank() || candidate.sid.isBlank() || original.sid == candidate.sid ||
        original.id == candidate.id || sourceIdentity(original.title).isBlank() ||
        sourceIdentity(candidate.title).isBlank()) return AlternativeMatch.Different
    val title = sourceIdentity(original.title)
    val other = sourceIdentity(candidate.title)
    val a = sourceIdentity(original.author)
    val b = sourceIdentity(candidate.author)
    if(title==other && a !in unknownAuthor && b !in unknownAuthor && a==b) return AlternativeMatch.Confirmed
    if(title==other) return AlternativeMatch.Unverified
    val x=candidateTitle(alternativeQuery(title)); val y=candidateTitle(alternativeQuery(other))
    if(x.isNotEmpty() && x==y) return AlternativeMatch.Unverified
    // Only a long contained title with same known author is a plausible alias.
    // Numeric edition/volume differences must not become an exact match.
    if(minOf(x.length,y.length)>=4 && (x.contains(y)||y.contains(x)) &&
        a !in unknownAuthor && a==b) return AlternativeMatch.Unverified
    return AlternativeMatch.Different
}

internal fun dockSpotEligible(spot:Spot, onlineIds:Set<String>, localReadable:(Spot)->Boolean):Boolean =
    spot.page>=0 && spot.total>0 &&
        (spot.book.id !in setOf("s0","s1","s2") || spot.book.local || spot.book.sid.isNotBlank()) &&
        (spot.book.sid in onlineIds || localReadable(spot))

internal fun sessionDockSpot(history:List<Spot>, incognito:Boolean, session:Spot?,
    eligible:(Spot)->Boolean):Spot? =
    if(incognito) session?.takeIf(eligible) else history.sortedByDescending { it.time }.firstOrNull(eligible)

/** All accepted chapters are exact labels. Only an entirely numeric chapter label may normalize
 * formatting (e.g. 第 001 话 and 第1话); specials, decimals and subtitles remain distinct. */
internal fun chapterIdentity(name: String): String {
    val label = sourceIdentity(name)
    val numbered = Regex("^第\\s*([0-9]{1,9})\\s*(话|章|集|回)$").matchEntire(label)
    return if (numbered != null) "第" + numbered.groupValues[1].toLong() + numbered.groupValues[2] else label
}

/** Refuse ambiguous titles in either catalogue. Do not match by ordinal/index. */
internal fun equivalentChapter(chapter: Chapter, from: List<Chapter>, to: List<Chapter>): Chapter? {
    val key = chapterIdentity(chapter.name)
    if (key.isBlank() || from.count { chapterIdentity(it.name) == key } != 1) return null
    return to.singleOrNull { chapterIdentity(it.name) == key }
}

internal data class ReaderPosition(val page: Int, val offset: Int)

/** Same-length editions retain the exact page and offset; different pagination preserves
 * relative progress, but not the pixel offset of a differently-sized page. */
internal fun switchedReaderPosition(page: Int, offset: Int, oldCount: Int, newCount: Int): ReaderPosition {
    require(newCount > 0)
    if (oldCount == newCount) return ReaderPosition(page.coerceIn(0, newCount-1),
        if (page in 0 until newCount) offset.coerceAtLeast(0) else 0)
    val next = if (oldCount > 1) {
        (page.coerceIn(0, oldCount-1).toDouble() / (oldCount-1) * (newCount-1)).roundToInt()
    } else page.coerceIn(0, newCount-1)
    return ReaderPosition(next, 0)
}

internal const val AlternativeBatchSize = 12
internal const val AlternativeParallelism = 3

/** Every bounded batch advances fairly through the remaining enabled sources.
 * Health may affect initial ordering but never permanently excludes a source. */
internal fun nextAlternativeBatch(ids: List<String>, attempted: Set<String>): List<String> =
    ids.distinct().filterNot { it in attempted }.take(AlternativeBatchSize)
