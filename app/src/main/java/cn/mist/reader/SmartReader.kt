package cn.mist.reader

import java.text.Normalizer
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Cross-source matching deliberately keeps punctuation and version markers. Relax only
 * Unicode width, case and repeated whitespace; never substring/fuzzy-match comic names.
 */
internal fun sourceIdentity(value: String): String =
    Normalizer.normalize(value.trim(), Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT).replace(Regex("\\s+"), " ").trim()

internal enum class AlternativeMatch { Confirmed, Unverified, Different }

internal fun alternativeMatch(original: Book, candidate: Book): AlternativeMatch {
    if (original.sid.isBlank() || candidate.sid.isBlank() || original.sid == candidate.sid ||
        original.id == candidate.id || sourceIdentity(original.title).isBlank() ||
        sourceIdentity(original.title) != sourceIdentity(candidate.title)) return AlternativeMatch.Different
    val a = sourceIdentity(original.author)
    val b = sourceIdentity(candidate.author)
    // Missing author metadata must never be presented as a verified link.
    val unknown = setOf("", "未知", "佚名", "unknown", "-", "n/a")
    if (a in unknown || b in unknown) return AlternativeMatch.Unverified
    return if (a == b) AlternativeMatch.Confirmed else AlternativeMatch.Different
}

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

/** Repeated explicit retries fairly advance through the remaining enabled sources.
 * Health may affect initial ordering but never permanently excludes a source. */
internal fun nextAlternativeBatch(ids: List<String>, attempted: Set<String>): List<String> =
    ids.distinct().filterNot { it in attempted }.take(AlternativeBatchSize)
