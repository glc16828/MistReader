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

private val unknownAuthor = setOf("", "未知", "佚名", "匿名", "无", "不详", "未知作者", "作者未知",
    "未注明", "暂缺", "unknown", "anonymous", "none", "null", "-", "n/a", "n.a.")
internal fun knownSourceAuthor49(value:String):Boolean=sourceIdentity(value) !in unknownAuthor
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
        sourceIdentity(original.title).isBlank() ||
        sourceIdentity(candidate.title).isBlank()) return AlternativeMatch.Different
    val title = sourceIdentity(original.title)
    val other = sourceIdentity(candidate.title)
    val a = sourceIdentity(original.author)
    val b = sourceIdentity(candidate.author)
    if(title==other && knownSourceAuthor49(a) && knownSourceAuthor49(b) && a==b) return AlternativeMatch.Confirmed
    if(title==other) return AlternativeMatch.Unverified
    val x=candidateTitle(alternativeQuery(title)); val y=candidateTitle(alternativeQuery(other))
    if(x.isNotEmpty() && x==y) return AlternativeMatch.Unverified
    // Only a long contained title with same known author is a plausible alias.
    // Numeric edition/volume differences must not become an exact match.
    if(minOf(x.length,y.length)>=4 && (x.contains(y)||y.contains(x)) &&
        knownSourceAuthor49(a) && a==b) return AlternativeMatch.Unverified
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
    if (chapter.syntheticName || key.isBlank() || from.count { chapterIdentity(it.name) == key } != 1 ||
        from.none { !it.syntheticName && chapterIdentity(it.name) == key }) return null
    return to.singleOrNull { chapterIdentity(it.name) == key }?.takeUnless { it.syntheticName }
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

/** One attempt per exact work/chapter for the current opened reader session. The
 * cap also prevents an arbitrarily large session from growing memory or flooding
 * sources. Manual retries and refreshes deliberately do not clear the budget. */
internal class SmartSwitchBudget(private val limit:Int=16) {
    private val attempted=mutableSetOf<Triple<String,String,String>>()
    fun take(book:Book,chapter:Chapter):Boolean {
        val title=sourceIdentity(book.title)
        val part=chapterIdentity(chapter.name)
        if(title.isBlank() || part.isBlank() || attempted.size>=limit)return false
        return attempted.add(Triple(title,sourceIdentity(book.author),part))
    }
    fun clear(){attempted.clear()}
}

/** A locked/preview/access-limited page is not a technical failure to work
 * around. SourceRouter may emit an explicit access exception or a transport
 * rejection; avoid retrying or searching for another copy when so indicated. */
internal fun smartSwitchFailureAllowed(error:Throwable):Boolean {
    var e:Throwable?=error
    repeat(5){
        val value=e ?: return true
        val message=value.message.orEmpty().lowercase(Locale.ROOT)
        if(value.javaClass.simpleName=="SourceAccessException" ||
            listOf("http 401","http 403","http 429","unauthorized","forbidden","access denied","captcha","cloudflare",
                "certificate","sslhandshake","授权","登录","付费","会员","预览","拒绝访问","访问受限","访问验证","限流","验证码","证书")
                .any{it in message})return false
        val next=value.cause
        if(next===value)return true
        e=next
    }
    return true
}

/** A single bad picture in a multi-page chapter cannot authorize source migration.
 * Duplicate references count once, and a mixed local/remote list is never inferred
 * to be wholly unavailable from remote failures. */
internal fun wholeChapterImagesFailed(pages:List<String>,failed:Set<String>,hasDecoded:Boolean):Boolean =
    !hasDecoded && pages.isNotEmpty() && pages.all{it.startsWith("/img?") && it in failed}

/** Same-source duplicate search hits at different URLs are ambiguous even when
 * title and known author match. Deduplicate identical hits, never pick one at random. */
internal fun uniqueConfirmedAlternative(original:Book, hits:List<Book>,sourceId:String):Book? =
    hits.filter{it.sid==sourceId && it.url.isNotBlank() && alternativeMatch(original,it)==AlternativeMatch.Confirmed}
        .distinctBy{it.url}.singleOrNull()
