package cn.mist.reader

import android.content.pm.ActivityInfo
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.*
import java.security.MessageDigest
import java.util.WeakHashMap

/** Global reader controls. Historical profile field names are retained for backup compatibility. */
data class ReaderProfile(
    val mode: Int = 0,
    val light: Int = 1,
    val manual: Float = .65f,
    val volume: Boolean = false,
    val showPage: Boolean = false,
    val gap: Boolean = false,
    val flip: Boolean = true,
    val fit: Int = 0,
    val wide: Int = 0,
    val crop: Boolean = false,
    val filter: Int = 0,
    val background: Int = 2,
    val tapZones: Int = 0,
    val doubleTap: Boolean = false,
    val coverSingle: Boolean = true,
    val preload: Int = 2,
    val wifiPreload: Boolean = false,
    val chapterPreload: Boolean = true,
    val animation: Int = 0,
    val orientation: Int = 0,
    val stayAwake: Int = 0, // follow system, always
    val horizontalMode: Int = 1, // preserve the chosen LTR/RTL direction when returning to strip mode
) {
    fun normalized() =
        copy(
            mode = readerModeChoice(mode), light = if (light == 2) 2 else 1,
            horizontalMode = if (readerModeChoice(mode) != 0) readerModeChoice(mode) else if(horizontalMode == 2) 2 else 1,
            manual = manual.takeIf { it.isFinite() }?.coerceIn(.025f, 1f) ?: .65f,
            // Removed settings are fixed policy, even when restored from a legacy backup.
            // Existing serialized field names remain for compatibility, never as hidden toggles.
            showPage = false, gap = false, flip = true, fit = 0, wide = 0,
            filter = 0, background = if (background in 0..2) background else 2,
            tapZones = 0, doubleTap = false, coverSingle = true,
            preload = 2, wifiPreload = false, chapterPreload = true,
            animation = 0, orientation = orientation.coerceIn(0, 2), stayAwake = if (stayAwake == 1) 1 else 0,
        )
}

private const val GlobalProfileKey = "reader.profile"
private const val ScrollKey = "reader.scrolls"

private fun legacyProfile(l: Library) = ReaderProfile(
    mode = l.prefs.getInt("mode", 0),
    light = l.prefs.getInt("light", 1),
    manual = l.prefs.getFloat("manual", .65f),
    volume = l.prefs.getBoolean("volume", false),
    showPage = l.prefs.getBoolean("showPage", false),
    gap = l.prefs.getBoolean("gap", false),
    flip = l.prefs.getBoolean("flip", true),
    stayAwake = if (l.prefs.getBoolean("awake", false)) 1 else 0,
).normalized()

private fun defaults(l: Library): ReaderProfile {
    val stored = runCatching {
        l.prefs.getString(GlobalProfileKey, null)?.let { raw ->
            val value = gson.fromJson(raw, ReaderProfile::class.java)
            if (!com.google.gson.JsonParser.parseString(raw).asJsonObject.has("stayAwake") && l.prefs.getBoolean("awake",false))
                value.copy(stayAwake=1) else value
        }
    }.getOrNull()
    // Keep legacy keys authoritative for compatibility with old backups and other existing toggles.
    val old = legacyProfile(l)
    return (stored ?: old).copy(
        mode = if(l.prefs.contains("mode")) old.mode else stored?.mode ?: old.mode,
        light = if(l.prefs.contains("light")) old.light else stored?.light ?: old.light,
        manual = if(l.prefs.contains("manual")) old.manual else stored?.manual ?: old.manual,
        orientation = stored?.orientation ?: 0, // follow system by default; a user choice is global
    ).normalized().withGlobalReaderOptions(l.readerAutoCrop,l.readerVolumePaging,l.readerAlwaysOn)
}

// Old per-work profile JSON is intentionally retained on disk for backup compatibility,
// but no longer applied. Global options have one authority in Library.
internal fun ReaderProfile.withGlobalReaderOptions(crop:Boolean,volume:Boolean,awake:Boolean):ReaderProfile =
    copy(crop=crop,volume=volume,stayAwake=if(awake)1 else 0)

internal data class ReaderStripAnchor(val request:Int,val page:Int,val offset:Int)

/** Chrome state is independent from request identity; only page/layout state restarts. */
internal data class ReaderLayoutIdentity(val request:Int,val mode:Int,val dual:Boolean,val coverSingle:Boolean)
internal enum class ReaderQuickPanel {
    None, Screen, Picture;
    fun toggled(target:ReaderQuickPanel):ReaderQuickPanel =
        if(target==this)None else target
}

class ReaderProfileState(initial: ReaderProfile) {
    internal var stripAnchor:ReaderStripAnchor?=null
    internal var panelBackground by mutableStateOf(androidx.compose.ui.graphics.Color(0xff17171c))
    var profile by mutableStateOf(initial)
    var bookId by mutableStateOf<String?>(null)
}

private val readerStates = WeakHashMap<Library, ReaderProfileState>()
fun readerState(l: Library): ReaderProfileState =
    readerStates.getOrPut(l) { ReaderProfileState(defaults(l)) }

private fun applyProfile(l: Library, p: ReaderProfile) {
    l.mode = p.mode; l.light = p.light; l.manual = p.manual; l.volume = p.volume
    l.showPage = p.showPage; l.gap = p.gap; l.flip = p.flip
}

private fun applyOrientation(l: Library, p: ReaderProfile) {
    val requested = when (p.orientation) {
        1 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        2 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }
    if (l.host.requestedOrientation != requested) l.host.requestedOrientation = requested
}

fun applyReaderOverrides(l: Library, bookId: String) {
    val state = readerState(l)
    // Mode, background and orientation share the same global profile. Apply
    // orientation only in the reader; no per-work overrides are used.
    if (state.bookId != bookId) {
        state.stripAnchor=null
        state.panelBackground=androidx.compose.ui.graphics.Color(0xff17171c)
    }
    state.bookId = bookId
    state.profile = defaults(l)
    applyProfile(l, state.profile)
    applyOrientation(l, state.profile)
}

fun restoreReaderDefaults(l: Library) {
    val state = readerState(l)
    state.bookId = null
    state.stripAnchor=null
    state.panelBackground=androidx.compose.ui.graphics.Color(0xff17171c)
    state.profile = defaults(l)
    applyProfile(l, state.profile)
    if (l.host.requestedOrientation != ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED)
        l.host.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
}

/** Updates quick controls globally; crop, audio keys and keep-awake are global settings only. */
fun changeReaderProfile(l: Library, edit: (ReaderProfile) -> ReaderProfile) {
    val state = readerState(l)
    val result = edit(state.profile).normalized().withGlobalReaderOptions(l.readerAutoCrop,l.readerVolumePaging,l.readerAlwaysOn)
    if(l.screen==Screen.Reader && state.profile.mode==0 && result.mode!=0 && l.pages.isNotEmpty())
        state.stripAnchor=ReaderStripAnchor(l.requestId,l.pos,l.scrollOffset)
    state.profile = result
    applyProfile(l, result)
    if(state.bookId!=null && l.screen==Screen.Reader)applyOrientation(l,result)
    l.prefs.edit().putString(GlobalProfileKey,gson.toJson(result))
        .putInt("mode",result.mode).putInt("light",result.light).putFloat("manual",result.manual)
        .putBoolean("showPage",result.showPage).putBoolean("gap",result.gap).putBoolean("flip",result.flip).apply()
    l.readerPrefsChanged()
}

private data class ScrollEntry(val key: String = "", val page: Int = 0, val offset: Int = 0)
private const val RatiosKey = "reader.ratios"
private data class RatioEntry(val key: String = "", val ratio: Float = .73f)

private fun hashedKey(text: String): String =
    MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 255) }

/** 4.7 offsets were keyed by a one-way hash. Copy only offsets whose chapter
 * and single source ownership can be recovered from actual legacy progress. */
internal fun migratedOwnedScrolls(raw:String, aliases:Map<String,String>, spots:List<Spot>):String {
    if(aliases.isEmpty())return raw
    val rows=decode<ScrollEntry>(raw).associateBy{it.key}.toMutableMap()
    for(spot in spots) {
        val newId=aliases[spot.book.id]?:continue
        val chapter=chapterKey(spot.chapter)
        val old=hashedKey(spot.book.id+'\u0000'+chapter)
        val next=hashedKey(newId+'\u0000'+chapter)
        val entry=rows[old]?:continue
        if(next !in rows)rows[next]=entry.copy(key=next)
        if(rows[next]?.copy(key=old)==entry)rows.remove(old)
    }
    return gson.toJson(rows.values.toList())
}

/** Avoid parsing/serializing hundreds of entries or hashing keys on every animation frame.
 * Main-thread cache is invalidated if backup restoration changes the underlying preferences.
 * Writes are coalesced and flushed when the reader exits or the activity pauses. */
private class ReaderProgressCache {
    val hashes = LinkedHashMap<String, String>(64, .75f, true)
    var scrollRaw: String? = null
    var ratioRaw: String? = null
    val scrolls = LinkedHashMap<String, ScrollEntry>()
    val ratios = LinkedHashMap<String, RatioEntry>()
    var scrollDirty = false
    var ratioDirty = false
    var pending: Runnable? = null
    fun hash(text: String): String {
        hashes[text]?.let { return it }
        val result = hashedKey(text)
        hashes[text] = result
        if (hashes.size > 512) hashes.remove(hashes.keys.first())
        return result
    }
    fun sync(l: Library) {
        val savedScroll = l.prefs.getString(ScrollKey, "[]") ?: "[]"
        if (savedScroll != scrollRaw) {
            scrollRaw = savedScroll
            scrollDirty = false
            scrolls.clear()
            decode<ScrollEntry>(savedScroll).take(400).asReversed().forEach { scrolls[it.key] = it }
        }
        val savedRatio = l.prefs.getString(RatiosKey, "[]") ?: "[]"
        if (savedRatio != ratioRaw) {
            ratioRaw = savedRatio
            ratioDirty = false
            ratios.clear()
            decode<RatioEntry>(savedRatio).take(750).asReversed().forEach { ratios[it.key] = it }
        }
    }
}
private val progressCaches = WeakHashMap<Library, ReaderProgressCache>()
private fun progressCache(l: Library) = progressCaches.getOrPut(l) { ReaderProgressCache() }.also { it.sync(l) }
private val progressHandler by lazy { Handler(Looper.getMainLooper()) }

private fun queueProgressFlush(l: Library, cache: ReaderProgressCache) {
    // Bounded write delay even during continuous scrolling.
    if (cache.pending != null) return
    cache.pending = Runnable { flushReaderProgress(l) }.also { progressHandler.postDelayed(it, 1000L) }
}

fun flushReaderProgress(l: Library) {
    val cache = progressCaches[l] ?: return
    cache.pending?.let(progressHandler::removeCallbacks)
    cache.pending = null
    if(l.readingMutationBusy502)return
    cache.sync(l)
    if (!cache.scrollDirty && !cache.ratioDirty) return
    val edit = l.prefs.edit()
    if (cache.scrollDirty) {
        val json = gson.toJson(cache.scrolls.values.toList().asReversed())
        edit.putString(ScrollKey, json)
        cache.scrollRaw = json
        cache.scrollDirty = false
    }
    if (cache.ratioDirty) {
        val json = gson.toJson(cache.ratios.values.toList().asReversed())
        edit.putString(RatiosKey, json)
        cache.ratioRaw = json
        cache.ratioDirty = false
    }
    edit.apply()
    l.readerPrefsChanged()
}

/** Remove offsets only for the discarded transient reading positions. Favorite
 * progress, other owned media and decoded image proportions remain intact. */
internal fun forgetReaderOffsets50(l:Library,spots:List<Spot>){
    if(spots.isEmpty())return
    val cache=progressCache(l)
    var changed=false
    for(spot in spots){
        if(cache.scrolls.remove(scrollKey(cache,spot.book.id,spot.chapter))!=null)changed=true
    }
    if(changed){cache.scrollDirty=true;queueProgressFlush(l,cache)}
}

private fun scrollKey(cache: ReaderProgressCache, bookId: String, chapter: Chapter): String =
    cache.hash(bookId + '\u0000' + chapterKey(chapter))

/** Snapshot includes offsets still queued for the one-second write; this is
 * read-only and does not reenter the automatic backup debounce. */
internal fun snapshotReaderScrolls501(l:Library):String {
    val cache=progressCache(l)
    return if(cache.scrollDirty)gson.toJson(cache.scrolls.values.toList().asReversed())
        else cache.scrollRaw ?: "[]"
}

internal fun readerScrollForBook(l: Library,bookId:String,chapter: Chapter,page:Int):Int {
    if(l.incognito)return 0
    val cache = progressCache(l)
    return cache.scrolls[scrollKey(cache,bookId,chapter)]?.takeIf { it.page == page }
        ?.offset?.coerceIn(0, 1_000_000) ?: 0
}
fun readerScrollFor(l: Library, chapter: Chapter, page: Int): Int =
    readerScrollForBook(l,l.current.id,chapter,page)

/** Stage the transferred viewport while retaining the original. No cache or
 * preference mutation happens before the replacement transaction succeeds. */
internal fun projectReboundScrolls501(l:Library,spot:Spot?,offset:Int):String {
    val cache=progressCache(l)
    val rows=LinkedHashMap(cache.scrolls)
    if(spot!=null){
        val key=scrollKey(cache,spot.book.id,spot.chapter)
        rows.remove(key)
        rows[key]=ScrollEntry(key,spot.page.coerceAtLeast(0),offset.coerceIn(0,1_000_000))
        while(rows.size>400)rows.remove(rows.keys.first())
    }
    return gson.toJson(rows.values.toList().asReversed())
}

fun storeReaderScrollFor(l: Library, bookId: String, chapter: Chapter, page: Int, offset: Int) {
    if (l.incognito || l.readingMutationBusy502) return
    // Do not record viewport offsets for an unowned chapter before a genuine
    // decoded page has established the single recent resume position.
    if(l.history.none{it.book.id==bookId&&chapterKey(it.chapter)==chapterKey(chapter)} &&
        l.shelf.none{it.id==bookId} && l.saved.none{it.book.id==bookId} &&
        l.localCopies.none{it.id==bookId})return
    val cache = progressCache(l)
    val entry = ScrollEntry(scrollKey(cache, bookId, chapter), page.coerceAtLeast(0), offset.coerceIn(0, 1_000_000))
    if (cache.scrolls[entry.key] == entry) return
    cache.scrolls.remove(entry.key)
    cache.scrolls[entry.key] = entry
    if (cache.scrolls.size > 400) cache.scrolls.remove(cache.scrolls.keys.first())
    cache.scrollDirty = true
    queueProgressFlush(l, cache)
}

fun storeReaderScroll(l: Library, chapter: Chapter, page: Int, offset: Int) =
    storeReaderScrollFor(l, l.current.id, chapter, page, offset)

fun readerSpreads(count: Int, dual: Boolean, coverSingle: Boolean): List<List<Int>> {
    if (count <= 0) return emptyList()
    if (!dual) return (0 until count).map { listOf(it) }
    return if (coverSingle) listOf(listOf(0)) + (1 until count).toList().chunked(2)
    else (0 until count).toList().chunked(2)
}

/** The trailing chapter button is not a page: never persist its pixel offset as an image offset. */
internal fun readerStripPosition(count: Int, index: Int, offset: Int): Pair<Int, Int> {
    if (count <= 0) return 0 to 0
    return index.coerceIn(0, count - 1) to
        if (index in 0 until count) offset.coerceAtLeast(0) else 0
}

fun readerUsesDouble(mode: Int, landscape: Boolean): Boolean =
    mode == 5 || mode == 6 || (landscape && mode in 3..4)
fun readerRtl(mode: Int): Boolean = mode == 2 || mode == 4 || mode == 6

/** Remember measured strip dimensions so a restored pixel offset is applied to the correct page. */
fun readerImageRatio(l: Library, path: String, trim: Boolean): Float {
    val cache = progressCache(l)
    return cache.ratios[cache.hash(path + '\u0000' + trim)]?.ratio?.takeIf { it.isFinite() }
        ?.coerceIn(.035f, 12f) ?: .73f
}

fun storeReaderImageRatio(l: Library, path: String, trim: Boolean, ratio: Float) {
    if (l.incognito || !ratio.isFinite()) return
    val cache = progressCache(l)
    val key = cache.hash(path + '\u0000' + trim)
    val normalized = ratio.coerceIn(.035f, 12f)
    if (cache.ratios[key]?.ratio == normalized) return
    cache.ratios.remove(key)
    cache.ratios[key] = RatioEntry(key, normalized)
    if (cache.ratios.size > 750) cache.ratios.remove(cache.ratios.keys.first())
    cache.ratioDirty = true
    queueProgressFlush(l, cache)
}

/** Map legacy adaptive, double-spread and vertical pager variants to three stable modes. */
internal fun readerModeChoice(mode: Int): Int = when (mode) {
    1, 3, 5 -> 1
    2, 4, 6 -> 2
    else -> 0
}
@Suppress("UNUSED_PARAMETER")
internal fun readerModeFromChoice(choice: Int, adaptive: Boolean = false): Int =
    choice.takeIf { it in 0..2 } ?: 0

/** Two explicit modes: follow the system, or keep the foreground reader awake. */
@Suppress("UNUSED_PARAMETER")
internal fun readerShouldStayAwake(mode:Int, foreground:Boolean, hasPages:Boolean, panelOpen:Boolean):Boolean =
    foreground && mode == 1

internal fun ReaderProfile.toggledReadingMode():ReaderProfile =
    copy(mode=if(readerModeChoice(mode)==0)if(horizontalMode==2)2 else 1 else 0).normalized()

internal fun ReaderProfile.cycleReaderOrientation():ReaderProfile =
    copy(orientation=(orientation.coerceIn(0,2)+1)%3)

internal fun ReaderProfile.cycleReaderBackground():ReaderProfile =
    copy(background=when(background){2->0;0->1;else->2})
