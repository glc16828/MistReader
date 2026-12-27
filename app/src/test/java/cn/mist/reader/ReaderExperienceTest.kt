package cn.mist.reader

import android.graphics.Bitmap
import android.graphics.Color
import coil.size.Size
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

class ReaderProfileTest {
    @Test fun groupsCoverAndOddRemainder() {
        assertEquals(listOf(listOf(0),listOf(1,2),listOf(3,4),listOf(5)), readerSpreads(6,true,true))
        assertEquals(listOf(listOf(0,1),listOf(2)), readerSpreads(3,true,false))
        assertEquals(listOf(listOf(0),listOf(1)), readerSpreads(2,false,true))
        assertTrue(readerSpreads(0,true,true).isEmpty())
        assertTrue(readerUsesDouble(3,true))
        assertFalse(readerUsesDouble(3,false))
        assertTrue(readerUsesDouble(6,false))
        assertTrue(readerRtl(6))
        assertFalse(readerRtl(5))
    }
    @Test fun migrateAmbientBrightnessToSystem() {
        assertEquals(1, ReaderProfile(light = 0).normalized().light)
        assertEquals(1, ReaderProfile(light = 1).normalized().light)
        assertEquals(2, ReaderProfile(light = 2).normalized().light)
        assertEquals(1, ReaderProfile(light = -1).normalized().light)
        assertEquals(1, ReaderProfile().light)
    }
    @Test fun finalDoubleSpreadIncludesLastPageWhileResumeRemainsFirst() {
        val spread = readerSpreads(6, true, false).last()
        assertEquals(4, spread.first())
        assertEquals(5, spread.last())
    }
    @Test fun stripFooterDoesNotSupplyAnImageOffset() {
        assertEquals(2 to 140, readerStripPosition(4, 2, 140))
        assertEquals(3 to 0, readerStripPosition(4, 4, 75))
        assertEquals(0 to 0, readerStripPosition(0, 3, 100))
    }
    @Test fun simplifiedModeChoicesKeepStoredModes() {
        for (mode in 0..7) {
            assertEquals(mode, readerModeFromChoice(readerModeChoice(mode), mode in 3..4))
        }
        assertTrue(gson.fromJson("{\"mode\":1}", ReaderProfile::class.java).chapterPreload)
    }
    @Test fun imageRetryIsBoundedAndBacksOff() {
        assertEquals(650L, readerRetryDelay(0))
        assertEquals(1500L, readerRetryDelay(1))
        assertNull(readerRetryDelay(2))
        assertNull(readerRetryDelay(100))
    }
    @Test fun readerProgressRailMapsContinuousPositionAndClampsEdges() {
        assertEquals(0f, readerProgressValue(-30f, 116f, 8f, 11), .001f)
        assertEquals(0f, readerProgressValue(8f, 116f, 8f, 11), .001f)
        assertEquals(2.5f, readerProgressValue(33f, 116f, 8f, 11), .001f)
        assertEquals(5f, readerProgressValue(58f, 116f, 8f, 11), .001f)
        assertEquals(10f, readerProgressValue(108f, 116f, 8f, 11), .001f)
        assertEquals(10f, readerProgressValue(160f, 116f, 8f, 11), .001f)
    }
    @Test fun readerProgressRailHandlesDisabledAndInvalidGeometry() {
        assertEquals(0f, readerProgressValue(50f, 100f, 8f, 1), .001f)
        assertEquals(0f, readerProgressValue(50f, 0f, 8f, 10), .001f)
        assertEquals(0f, readerProgressValue(Float.NaN, 100f, 8f, 10), .001f)
        assertEquals(0f, readerProgressValue(5f, 10f, 8f, 10), .001f)
    }
    @Test fun sanitizeProfile() {
        val p = ReaderProfile(mode=100,manual=Float.NaN,wide=9,preload=-1,fit=9).normalized()
        assertEquals(7,p.mode)
        assertEquals(.65f,p.manual,0.001f)
        assertEquals(2,p.wide)
        assertEquals(0,p.preload)
        assertEquals(3,p.fit)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReaderImageTransformTest {
    @Test fun cropWhiteMarginsWithoutCroppingContent() = runBlocking {
        val b = Bitmap.createBitmap(100,100,Bitmap.Config.ARGB_8888)
        b.eraseColor(Color.WHITE)
        for (x in 10 until 90) for (y in 10 until 90) b.setPixel(x,y,Color.RED)
        val trimmed = ReaderImageTransform(true,false,0).transform(b,Size.ORIGINAL)
        assertEquals(80,trimmed.width)
        assertEquals(80,trimmed.height)
        assertEquals(Color.RED,trimmed.getPixel(0,0))
    }
    @Test fun rotateAndSplitWideArtwork() = runBlocking {
        val b = Bitmap.createBitmap(160,100,Bitmap.Config.ARGB_8888)
        b.eraseColor(Color.CYAN)
        val rotated = ReaderImageTransform(false,true,0).transform(b,Size.ORIGINAL)
        assertEquals(100,rotated.width)
        assertEquals(160,rotated.height)
        val half = ReaderImageTransform(false,false,2).transform(b,Size.ORIGINAL)
        assertEquals(80,half.width)
        assertEquals(100,half.height)
    }
}


class RollingChapterCacheTest {
    private val book = Book("fixture", "Synthetic comic", sid = "fixture-source")
    private val chapters = (1..4).map { Chapter("chapter $it", "https://example.invalid/c$it") }
    private fun path(c: Chapter) = "/img?synthetic-" + c.name

    @Test fun warmsNextTwoThenRollsForwardWithoutRefetchingExistingChapter() = runBlocking {
        val root = Files.createTempDirectory("mist-cache-test").toFile()
        try {
            val fetched = mutableListOf<String>()
            val images = mutableListOf<String>()
            val cache = RollingChapterCache(root, fetchImage = { p, file, limit ->
                images += p
                assertTrue(limit > 1024L)
                file.writeBytes(ByteArray(128))
                true
            })
            suspend fun metadata(c: Chapter): List<String> {
                fetched += c.name
                return listOf(path(c))
            }
            assertEquals(listOf(1,2), upcomingChapters(4,0))
            cache.prefetch(book, upcomingChapters(4,0).map(chapters::get), "rules-v1", emptyList(), 2, ::metadata)
            assertEquals(listOf("chapter 2","chapter 3"), fetched)
            assertEquals(listOf(path(chapters[1])), cache.pages(book, chapters[1], "rules-v1", false))
            assertEquals(listOf(path(chapters[2])), cache.pages(book, chapters[2], "rules-v1", false))
            assertNull(cache.pages(book, chapters[2], "rules-v2", false))
            assertNotNull(cache.imageFile(path(chapters[1])))
            cache.prefetch(book, upcomingChapters(4,1).map(chapters::get), "rules-v1", listOf(path(chapters[1])), 2, ::metadata)
            assertEquals(listOf("chapter 2","chapter 3","chapter 4"), fetched)
            assertEquals(listOf(path(chapters[1]),path(chapters[2]),path(chapters[3])), images)
            assertTrue(upcomingChapters(4,3).isEmpty())
            cache.clear()
            assertNull(cache.imageFile(path(chapters[1])))
        } finally { root.deleteRecursively() }
    }

    @Test fun partialAndOversizedPagesNeverPretendToBeAvailableOffline() = runBlocking {
        val root = Files.createTempDirectory("mist-cache-bound").toFile()
        try {
            var now = System.currentTimeMillis()
            val p1 = path(chapters[1])
            val p2 = path(chapters[2])
            val cache = RollingChapterCache(root, now = { now }, fetchImage = { p, file, limit ->
                val size = 700 * 1024
                if (p == p2 || size > limit) {
                    // Simulate an incomplete stream; it cannot be published as an image.
                    file.writeBytes(ByteArray(100))
                    false
                } else {
                    file.writeBytes(ByteArray(size))
                    true
                }
            })
            cache.prefetch(book, listOf(chapters[1]), "rules", emptyList(), 1) { listOf(p1,p2) }
            assertNotNull(cache.imageFile(p1))
            assertNull(cache.imageFile(p2))
            assertEquals(listOf(p1,p2), cache.pages(book, chapters[1], "rules", true))
            assertNull(cache.pages(book, chapters[1], "rules", false))
            assertTrue(root.walkTopDown().filter { it.isFile }.sumOf { it.length() } <= 1024L * 1024L)
            assertFalse(root.walkTopDown().any { it.name.endsWith(".part") })
            now += 16L * 60L * 1000L
            assertNull(cache.pages(book, chapters[1], "rules", true))
        } finally { root.deleteRecursively() }
    }

    @Test fun cancellationRemovesUncommittedByteFiles() = runBlocking {
        val root = Files.createTempDirectory("mist-cache-cancel").toFile()
        try {
            val started = CompletableDeferred<Unit>()
            val page = path(chapters[1])
            val cache = RollingChapterCache(root, fetchImage = { _, file, _ ->
                file.writeBytes(ByteArray(123))
                started.complete(Unit)
                awaitCancellation()
            })
            val job = launch {
                cache.prefetch(book, listOf(chapters[1]), "rules", emptyList(), 1) { listOf(page) }
            }
            started.await()
            job.cancelAndJoin()
            assertNull(cache.imageFile(page))
            assertNull(cache.pages(book, chapters[1], "rules", false))
            assertFalse(root.walkTopDown().any { it.name.endsWith(".part") })
        } finally { root.deleteRecursively() }
    }
}
