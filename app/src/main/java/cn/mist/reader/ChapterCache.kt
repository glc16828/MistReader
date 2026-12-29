package cn.mist.reader

import android.graphics.BitmapFactory
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.WeakHashMap
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response

private const val MiB = 1024L * 1024L
private const val MaxPageBytes = 32L * MiB
private const val MaxMetadataBytes = 2L * MiB
private const val CompleteLifetime = 24L * 60L * 60L * 1000L
private const val PartialLifetime = 15L * 60L * 1000L

/** A separate temporary chapter cache consumes at most half the configured image cache budget. */
internal fun rollingChapterBudgetMb(totalMb: Int): Int = (totalMb.coerceIn(64, 2048) / 2).coerceAtMost(256)

/** Only the next two entries of the original ordered chapter list, without wraparound. */
internal fun upcomingChapters(count: Int, current: Int): List<Int> =
    if (count <= 0 || current !in 0 until count) emptyList()
    else (current+1..minOf(count-1, current+2)).toList()

private fun stableCacheHash(value: String): String =
    MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 255) }

private data class ChapterCacheRecord(
    val key: String = "", val paths: List<String> = emptyList(), val timestamp: Long = 0L,
)

/**
 * Private, evictable rolling cache. Metadata and full response bytes are committed atomically;
 * partial writes are never exposed to the reader. No public files or download history are created.
 */
internal class RollingChapterCache(
    private val root: File,
    private val now: () -> Long = System::currentTimeMillis,
    private val fetchImage: suspend (String, File, Long) -> Boolean = ::downloadChapterImage,
) {
    private val lock = Mutex()
    private val images = File(root, "images")
    private val records = File(root, "chapters")
    private val hashes = LinkedHashMap<String, String>(64, .75f, true)

    private fun imageKey(path: String): String = synchronized(hashes) {
        hashes[path]?.let { return@synchronized it }
        stableCacheHash(path).also {
            hashes[path] = it
            if (hashes.size > 512) hashes.remove(hashes.keys.first())
        }
    }

    private fun recordKey(book: Book, chapter: Chapter, fingerprint: String): String =
        stableCacheHash(gson.toJson(listOf(fingerprint, book.id, book.url, book.comicId, chapter.url, chapter.name,
            gson.toJson(book.requestHeaders?.toSortedMap()), gson.toJson(book.variables?.toSortedMap()),
            gson.toJson(chapter.requestHeaders?.toSortedMap()), gson.toJson(chapter.variables?.toSortedMap()))))

    private fun fresh(time: Long, lifetime: Long): Boolean = (now() - time) in 0..lifetime
    private fun validPath(path: String): Boolean = path.startsWith("/img?") && path.length <= 32_768
    private fun imageTarget(path: String): File = File(images, imageKey(path) + ".img")

    fun imageFile(path: String): File? {
        if (!validPath(path)) return null
        val file = imageTarget(path)
        return file.takeIf { it.isFile && it.length() in 1..MaxPageBytes &&
            fresh(it.lastModified(), CompleteLifetime) }
    }

    private fun recordFile(key: String) = File(records, "$key.json")

    private fun readRecord(key: String): ChapterCacheRecord? = runCatching {
        val file = recordFile(key)
        if (!file.isFile || file.length() !in 1..MaxMetadataBytes) return@runCatching null
        gson.fromJson(file.readText(Charsets.UTF_8), ChapterCacheRecord::class.java)
            ?.takeIf { it.key == key && fresh(it.timestamp, CompleteLifetime) &&
                it.paths.isNotEmpty() && it.paths.size <= 2000 && it.paths.all(::validPath) }
    }.getOrNull()

    private fun complete(record: ChapterCacheRecord): Boolean =
        record.paths.all { imageFile(it) != null }

    /** An online reader may reuse fresh, partially warmed metadata; an offline reader requires all pages. */
    suspend fun pages(book: Book, chapter: Chapter, fingerprint: String, allowPartial: Boolean = true): List<String>? =
        withContext(Dispatchers.IO) {
            val record = readRecord(recordKey(book, chapter, fingerprint)) ?: return@withContext null
            // The online caller can immediately use a fresh metadata record;
            // do not stat every image file on the chapter-transition critical path.
            record.paths.takeIf { (allowPartial && fresh(record.timestamp, PartialLifetime)) || complete(record) }
        }

    suspend fun invalidateMetadata(book: Book, chapter: Chapter, fingerprint: String) = withContext(Dispatchers.IO) {
        recordFile(recordKey(book, chapter, fingerprint)).delete()
        Unit
    }

    suspend fun invalidateImage(path: String) = withContext(Dispatchers.IO) {
        if (validPath(path)) imageTarget(path).delete()
        Unit
    }

    suspend fun clear() = lock.withLock {
        withContext(Dispatchers.IO) { root.deleteRecursively(); synchronized(hashes) { hashes.clear() } }
    }

    /**
     * A single look-ahead worker prioritizes the immediate next chapter, then the following one.
     * Cancellation stops catalog and image calls. Only the current + next two chapters are protected
     * from LRU eviction; earlier content is retained opportunistically within the total budget.
     */
    suspend fun prefetch(
        book: Book, next: List<Chapter>, fingerprint: String, currentPaths: List<String>,
        budgetMb: Int, fetchPages: suspend (Chapter) -> List<String>,
    ) = prefetch(book,next,fingerprint,currentPaths,budgetMb,{true},fetchPages)

    suspend fun prefetch(
        book: Book, next: List<Chapter>, fingerprint: String, currentPaths: List<String>,
        budgetMb: Int, allowNetwork: () -> Boolean, fetchPages: suspend (Chapter) -> List<String>,
    ) = prefetchWithLead(book,next,fingerprint,currentPaths,budgetMb,allowNetwork,{_,_->},fetchPages)

    /**
     * Publish the immediate next chapter's metadata and its first image before
     * waiting on the following chapter. onLeadReady is called only after an
     * atomic, valid local file exists. The caller may separately warm one decoded
     * bitmap without delaying metadata access or this byte-cache worker.
     */
    suspend fun prefetchWithLead(
        book: Book, next: List<Chapter>, fingerprint: String, currentPaths: List<String>,
        budgetMb: Int, allowNetwork: () -> Boolean, onLeadReady: (Chapter,String) -> Unit,
        fetchPages: suspend (Chapter) -> List<String>,
    ) = lock.withLock {
        withContext(Dispatchers.IO) {
            if (next.isEmpty() || budgetMb <= 0 || !allowNetwork()) return@withContext
            val budget = budgetMb.coerceAtMost(256).toLong() * MiB
            images.mkdirs(); records.mkdirs()
            images.listFiles().orEmpty().forEach { file ->
                if (!file.name.endsWith(".img") || !fresh(file.lastModified(), CompleteLifetime)) file.delete()
            }
            records.listFiles().orEmpty().forEach { file ->
                if (!file.name.endsWith(".json") || !fresh(file.lastModified(), CompleteLifetime)) file.delete()
            }
            val currentKeys = currentPaths.asSequence().filter(::validPath).map(::imageKey).toSet()
            val protected = currentKeys.toMutableSet()
            val targets = next.take(2).map { chapter -> chapter to recordKey(book,chapter,fingerprint) }
            val recordsBefore = targets.associate { (_,key) -> key to readRecord(key) }
            // Keep already-warmed future content when reserving room for the first next chapter.
            recordsBefore.values.filterNotNull().forEach { protected += it.paths.map(::imageKey) }
            val targetNames = targets.map { it.second + ".json" }.toSet()
            records.listFiles().orEmpty().filter { it.name.endsWith(".json") }
                .sortedByDescending { it.lastModified() }.drop(24)
                .filter { it.name !in targetNames }.forEach { it.delete() }

            val oldFiles = images.listFiles().orEmpty().filter { it.name.endsWith(".img") }
                .sortedBy { it.lastModified() }.toMutableList()
            var used = oldFiles.sumOf { it.length() } + records.listFiles().orEmpty().sumOf { it.length() }
            fun makeRoom(wanted: Long): Long {
                val it = oldFiles.iterator()
                while (budget - used < wanted && it.hasNext()) {
                    val file = it.next()
                    if (file.name.removeSuffix(".img") in protected) continue
                    val bytes = file.length()
                    if (file.delete()) used -= bytes
                    it.remove()
                }
                return (budget - used).coerceAtLeast(0)
            }
            // If the budget was reduced, evict non-window files first, then
            // future files, and only finally current reader pages.
            makeRoom(0)
            if (used > budget) {
                for (file in oldFiles.sortedBy { if (it.name.removeSuffix(".img") in currentKeys) 1 else 0 }) {
                    if (used <= budget) break
                    val bytes = file.length()
                    if (file.delete()) used -= bytes
                }
            }
            if (used > budget) {
                for (file in records.listFiles().orEmpty().sortedBy { it.lastModified() }) {
                    if (used <= budget) break
                    val bytes = file.length()
                    if (file.delete()) used -= bytes
                }
                if (used > budget) return@withContext
            }
            suspend fun warm(path:String):Boolean {
                currentCoroutineContext().ensureActive()
                if (imageFile(path) != null) return true
                if (!allowNetwork()) return false
                val available = minOf(MaxPageBytes, makeRoom(MaxPageBytes))
                if (available < 1024L) return false
                val target = imageTarget(path)
                val tmp = File(images, UUID.randomUUID().toString() + ".part")
                try {
                    val okay = fetchImage(path, tmp, available)
                    currentCoroutineContext().ensureActive()
                    if (okay && tmp.length() in 1..available) {
                        val replaced = target.length()
                        atomicReplace(tmp, target)
                        target.setLastModified(now())
                        used += target.length() - replaced
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { /* failed or over-limit page stays a cache miss */ }
                finally { tmp.delete() }
                return imageFile(path) != null
            }

            val planned = mutableListOf<ChapterCacheRecord>()
            for ((chapter,key) in targets) {
                currentCoroutineContext().ensureActive()
                if(!allowNetwork())return@withContext
                val old = recordsBefore[key]?.takeIf { recordFile(key).isFile }
                val record = if(old!=null && (fresh(old.timestamp,PartialLifetime)||complete(old))) old
                else {
                    val result = try { fetchPages(chapter) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { continue }
                    if (result.isEmpty() || result.size > 2000 || result.any { !validPath(it) }) continue
                    val candidate = ChapterCacheRecord(key,result,now())
                    val bytes = gson.toJson(candidate).toByteArray(Charsets.UTF_8)
                    if (bytes.size > MaxMetadataBytes) continue
                    // Include metadata's temporary file in the hard total budget.
                    protected += candidate.paths.map(::imageKey)
                    if (makeRoom(bytes.size.toLong()) < bytes.size) continue
                    val target = recordFile(key)
                    val tmp = File(records,UUID.randomUUID().toString()+".part")
                    try {
                        val replaced=target.length()
                        tmp.writeBytes(bytes)
                        atomicReplace(tmp,target)
                        target.setLastModified(now())
                        used+=target.length()-replaced
                    } catch (_:IOException) { continue }
                    finally { tmp.delete() }
                    candidate
                }
                planned += record
                protected += record.paths.map(::imageKey)
                val lead=record.paths.first()
                if(warm(lead) && allowNetwork())onLeadReady(chapter,lead)
            }

            // Both leads now have priority over the rest of the byte-cache window.
            // A failed lead is retried only by explicit opening, not in this pass.
            for (record in planned) for (path in record.paths.drop(1).distinct().filter{it!=record.paths.first()}) {
                currentCoroutineContext().ensureActive()
                if (!recordFile(record.key).isFile || !allowNetwork()) break
                warm(path)
            }
        }
    }
}

private fun atomicReplace(from: File, to: File) {
    try {
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
}

private val rollingCaches = WeakHashMap<Library, RollingChapterCache>()
internal fun rollingChapterCache(l: Library): RollingChapterCache = synchronized(rollingCaches) {
    rollingCaches.getOrPut(l) { RollingChapterCache(File(l.host.cacheDir, "rolling_chapters")) }
}

/** Stream exact original bytes through the same safe request builder; cancel immediately when
 * the reader leaves, changes chapter, or Wi-Fi-only warming loses Wi-Fi. */
private suspend fun downloadChapterImage(path: String, target: File, limit: Long): Boolean =
    suspendCancellableCoroutine { cont ->
        val call = try { Network.client.newCall(Network.imageRequest(path)) }
        catch (_: Exception) { cont.resumeWith(Result.success(false)); return@suspendCancellableCoroutine }
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                target.delete()
                if (cont.isActive) cont.resumeWith(Result.success(false))
            }
            override fun onResponse(call: Call, response: Response) {
                var success = false
                try {
                    response.use { res ->
                        if (!cont.isActive || !res.isSuccessful) return@use
                        val body = res.body ?: return@use
                        if (body.contentLength() > limit) return@use
                        body.byteStream().use { input ->
                            FileOutputStream(target).use { out ->
                                val buffer = ByteArray(32 * 1024)
                                var bytes = 0L
                                while (cont.isActive) {
                                    val n = input.read(buffer)
                                    if (n < 0) break
                                    bytes += n
                                    if (bytes > limit) throw IOException("cache image too large")
                                    out.write(buffer, 0, n)
                                }
                            }
                        }
                        if (!cont.isActive || target.length() <= 0L) return@use
                        val header = FileInputStream(target).use(::readImagePrefix)
                        checkImageProbe(header, res.header("Content-Type").orEmpty())
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeFile(target.path, bounds)
                        success = bounds.outWidth > 0 && bounds.outHeight > 0
                    }
                } catch (_: Exception) { success = false }
                finally {
                    if (!success || !cont.isActive) target.delete()
                    if (cont.isActive) cont.resumeWith(Result.success(success))
                }
            }
        })
    }
