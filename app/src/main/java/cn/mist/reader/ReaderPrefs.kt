package cn.mist.reader

import android.content.pm.ActivityInfo
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.*
import java.security.MessageDigest
import java.util.WeakHashMap

/** Global defaults plus an optional per-work configuration. Existing preference names are retained. */
data class ReaderProfile(
    val mode: Int = 0,
    val light: Int = 1,
    val manual: Float = .65f,
    val volume: Boolean = false,
    val showPage: Boolean = true,
    val gap: Boolean = false,
    val flip: Boolean = false,
    val fit: Int = 0,
    val wide: Int = 0,
    val crop: Boolean = false,
    val filter: Int = 0,
    val background: Int = 0,
    val tapZones: Int = 0,
    val doubleTap: Boolean = true,
    val coverSingle: Boolean = true,
    val preload: Int = 2,
    val wifiPreload: Boolean = true,
    val chapterPreload: Boolean = true,
    val animation: Int = 0,
    val orientation: Int = 0,
) {
    fun normalized() =
        copy(
            mode = mode.coerceIn(0, 7), light = if (light == 2) 2 else 1,
            manual = manual.takeIf { it.isFinite() }?.coerceIn(.025f, 1f) ?: .65f,
            fit = fit.coerceIn(0, 3), wide = wide.coerceIn(0, 2),
            filter = filter.coerceIn(0, 3), background = background.coerceIn(0, 3),
            tapZones = tapZones.coerceIn(0, 2), preload = preload.coerceIn(0, 3),
            animation = animation.coerceIn(0, 1), orientation = orientation.coerceIn(0, 2),
        )
}

private const val GlobalProfileKey = "reader.profile"
private const val BookProfilesKey = "reader.bookProfiles"
private const val ScrollKey = "reader.scrolls"

private fun legacyProfile(l: Library) = ReaderProfile(
    mode = l.prefs.getInt("mode", 0),
    light = l.prefs.getInt("light", 1),
    manual = l.prefs.getFloat("manual", .65f),
    volume = l.prefs.getBoolean("volume", false),
    showPage = l.prefs.getBoolean("showPage", true),
    gap = l.prefs.getBoolean("gap", false),
    flip = l.prefs.getBoolean("flip", false),
).normalized()

private fun defaults(l: Library): ReaderProfile {
    val stored = runCatching {
        l.prefs.getString(GlobalProfileKey, null)?.let { gson.fromJson(it, ReaderProfile::class.java) }
    }.getOrNull()
    // Keep legacy keys authoritative for compatibility with old backups and other existing toggles.
    val old = legacyProfile(l)
    return (stored ?: old).copy(
        mode = old.mode, light = old.light, manual = old.manual, volume = old.volume,
        showPage = old.showPage, gap = old.gap, flip = old.flip,
    ).normalized()
}

private data class BookProfile(val bookId: String = "", val profile: ReaderProfile = ReaderProfile())
private fun bookProfiles(l: Library) =
    decode<BookProfile>(l.prefs.getString(BookProfilesKey, "[]") ?: "[]")
        .filter { it.bookId.isNotBlank() }
        .associate { it.bookId to it.profile.normalized() }

class ReaderProfileState(initial: ReaderProfile) {
    var profile by mutableStateOf(initial)
    var bookId by mutableStateOf<String?>(null)
    var independent by mutableStateOf(false)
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
    val override = bookProfiles(l)[bookId]
    state.bookId = bookId
    state.independent = override != null
    state.profile = override ?: defaults(l)
    applyProfile(l, state.profile)
    applyOrientation(l, state.profile)
}

fun restoreReaderDefaults(l: Library) {
    val state = readerState(l)
    state.bookId = null
    state.independent = false
    state.profile = defaults(l)
    applyProfile(l, state.profile)
    if (l.host.requestedOrientation != ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED)
        l.host.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
}

/** Updates one profile, never silently changing a global default when an independent work is selected. */
fun changeReaderProfile(l: Library, edit: (ReaderProfile) -> ReaderProfile) {
    val state = readerState(l)
    val result = edit(state.profile).normalized()
    if (result.mode != state.profile.mode) l.autoScroll = 0
    state.profile = result
    applyProfile(l, result)
    val book = state.bookId
    if (book != null) applyOrientation(l, result)
    if (state.independent && book != null) {
        val all = bookProfiles(l).toMutableMap()
        all[book] = result
        l.prefs.edit().putString(BookProfilesKey, gson.toJson(all.entries.map {
            BookProfile(it.key, it.value)
        })).apply()
    } else {
        l.prefs.edit().putString(GlobalProfileKey, gson.toJson(result))
            .putInt("mode", result.mode).putInt("light", result.light).putFloat("manual", result.manual)
            .putBoolean("volume", result.volume).putBoolean("showPage", result.showPage)
            .putBoolean("gap", result.gap).putBoolean("flip", result.flip).apply()
    }
    l.readerPrefsChanged()
}

fun enableIndependentReaderProfile(l: Library, enabled: Boolean) {
    val state = readerState(l)
    val book = state.bookId ?: return
    if (enabled == state.independent) return
    state.independent = enabled
    if (enabled) changeReaderProfile(l) { it }
    else {
        val all = bookProfiles(l).filterKeys { it != book }
        l.prefs.edit().putString(BookProfilesKey, gson.toJson(all.entries.map {
            BookProfile(it.key, it.value)
        })).apply()
        state.profile = defaults(l)
        applyProfile(l, state.profile)
        applyOrientation(l, state.profile)
        l.autoScroll = 0
        l.readerPrefsChanged()
    }
}

private data class ScrollEntry(val key: String = "", val page: Int = 0, val offset: Int = 0)
private const val RatiosKey = "reader.ratios"
private data class RatioEntry(val key: String = "", val ratio: Float = .73f)

private fun hashedKey(text: String): String =
    MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 255) }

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

private fun scrollKey(cache: ReaderProgressCache, bookId: String, chapter: Chapter): String =
    cache.hash(bookId + '\u0000' + chapter.url.ifBlank { chapter.name })

fun readerScrollFor(l: Library, chapter: Chapter, page: Int): Int {
    val cache = progressCache(l)
    return cache.scrolls[scrollKey(cache, l.current.id, chapter)]?.takeIf { it.page == page }
        ?.offset?.coerceIn(0, 1_000_000) ?: 0
}

fun storeReaderScrollFor(l: Library, bookId: String, chapter: Chapter, page: Int, offset: Int) {
    if (l.incognito) return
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

/** The UI combines adaptive horizontal modes with their single-page counterpart; stored IDs stay compatible. */
internal fun readerModeChoice(mode: Int): Int = when (mode) {
    1, 3 -> 1
    2, 4 -> 2
    7 -> 3
    5 -> 4
    6 -> 5
    else -> 0
}
internal fun readerModeFromChoice(choice: Int, adaptive: Boolean): Int = when (choice) {
    1 -> if (adaptive) 3 else 1
    2 -> if (adaptive) 4 else 2
    3 -> 7
    4 -> 5
    5 -> 6
    else -> 0
}
