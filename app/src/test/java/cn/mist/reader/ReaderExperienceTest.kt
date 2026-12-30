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
    @Test fun simplifiedModeChoicesMigrateLegacyModes() {
        val expected=listOf(0,1,2,1,2,1,2,0)
        for (mode in 0..7) {
            assertEquals(expected[mode],readerModeChoice(mode))
            assertEquals(expected[mode],ReaderProfile(mode=mode).normalized().mode)
        }
        val p=gson.fromJson("{\"mode\":1}",ReaderProfile::class.java).normalized()
        assertTrue(p.chapterPreload)
        assertFalse(p.crop)
        assertFalse(p.wifiPreload)
        assertFalse(p.doubleTap)
        assertFalse(p.showPage)
        assertTrue(p.flip)
        assertFalse(p.gap)
        assertEquals(2,p.background)
        assertEquals(0,p.filter)
        assertEquals(0,p.stayAwake)
        assertEquals(2,p.preload)
    }
    @Test fun legacyRemovedTogglesCannotSurviveRestore() {
        val p=ReaderProfile(showPage=true,gap=true,flip=false,fit=3,wide=2,filter=3,
            tapZones=2,doubleTap=true,preload=0,wifiPreload=true,chapterPreload=false,
            animation=1).normalized()
        assertFalse(p.showPage);assertFalse(p.gap);assertTrue(p.flip)
        assertEquals(0,p.fit);assertEquals(0,p.wide);assertEquals(0,p.filter)
        assertEquals(0,p.tapZones);assertFalse(p.doubleTap)
        assertEquals(2,p.preload);assertFalse(p.wifiPreload);assertTrue(p.chapterPreload)
        assertEquals(0,p.animation)
    }
    @Test fun quickControlsPreserveHorizontalDirectionAndCycleOptions(){
        val rtl=ReaderProfile(mode=2).normalized()
        val strip=rtl.toggledReadingMode()
        assertEquals(0,strip.mode)
        assertEquals(2,strip.horizontalMode)
        assertEquals(2,strip.toggledReadingMode().mode)
        assertEquals(1,ReaderProfile().toggledReadingMode().mode)
        assertEquals(0,ReaderProfile(orientation=2).cycleReaderOrientation().orientation)
        assertEquals(1,ReaderProfile().cycleReaderOrientation().orientation)
        assertEquals(2,ReaderProfile().background)
        assertEquals(0,ReaderProfile().cycleReaderBackground().background)
        assertEquals(1,ReaderProfile(background=0).cycleReaderBackground().background)
        assertEquals(2,ReaderProfile(background=1).cycleReaderBackground().background)
        assertEquals(0,ReaderProfile(stayAwake=2).normalized().stayAwake)
        assertTrue(readerStatusUsesDarkIcons(1f))
        assertFalse(readerStatusUsesDarkIcons(0f))
        assertFalse(readerStatusUsesDarkIcons(Float.NaN))
    }
    @Test fun quickPanelsAreMutuallyExclusiveAndLayoutIdentityDoesNotOwnChrome(){
        val closed=ReaderQuickPanel.None
        val screen=closed.toggled(ReaderQuickPanel.Screen)
        assertEquals(ReaderQuickPanel.Screen,screen)
        val picture=screen.toggled(ReaderQuickPanel.Picture)
        assertEquals(ReaderQuickPanel.Picture,picture)
        assertEquals(closed,picture.toggled(ReaderQuickPanel.Picture))
        assertEquals(closed,picture.toggled(ReaderQuickPanel.None))
        assertNotEquals(ReaderLayoutIdentity(3,0,false,true),ReaderLayoutIdentity(4,0,false,true))
    }
    @Test fun globalOptionsOverrideRemovedIndependentSettings(){
        val p=ReaderProfile(crop=false,volume=true,stayAwake=1).withGlobalReaderOptions(true,false,false)
        assertTrue(p.crop);assertFalse(p.volume);assertEquals(0,p.stayAwake)
        val updated=p.withGlobalReaderOptions(false,true,true)
        assertFalse(updated.crop);assertTrue(updated.volume);assertEquals(1,updated.stayAwake)
        assertEquals(0,updated.mode)
    }
    @Test fun brightnessRailIsContinuousAndBoundedAndStatusIconsHaveHysteresis(){
        assertEquals(.025f,readerBrightnessValue(-100f,200f,10f),.0001f)
        assertEquals(.5125f,readerBrightnessValue(100f,200f,10f),.0001f)
        assertEquals(1f,readerBrightnessValue(999f,200f,10f),.0001f)
        assertEquals(.65f,readerBrightnessValue(Float.NaN,200f,10f),.0001f)
        assertEquals(.65f,readerBrightnessValue(1f,0f,10f),.0001f)
        assertTrue(readerStatusHysteresis(.18f,true));assertFalse(readerStatusHysteresis(.18f,false))
        assertTrue(readerStatusHysteresis(.9f,false));assertFalse(readerStatusHysteresis(.1f,true))
        assertTrue(readerStatusHysteresis(Float.NaN,true))
    }
    @Test fun screenAwakeAndPrefetchRespectForegroundAndNetworkPolicy() {
        assertFalse(readerShouldStayAwake(0,true,true,false))
        assertFalse(readerShouldStayAwake(0,true,true,true))
        assertTrue(readerShouldStayAwake(1,true,false,true))
        assertFalse(readerShouldStayAwake(1,false,true,false))
        assertFalse(readerShouldStayAwake(2,true,true,false))
        assertTrue(readerPrefetchPolicy(false,false,true,true,false))
        assertFalse(readerPrefetchPolicy(false,false,true,true,true))
        assertTrue(readerPrefetchPolicy(false,true,true,false,true))
        assertFalse(readerPrefetchPolicy(true,false,true,false,false))
        assertFalse(readerPrefetchPolicy(false,true,false,false,false))
    }
    @Test fun endSwipeMustBeDeliberateAndInReadingDirection() {
        assertTrue(readerEndSwipe(-80f,4f,true,false,40f))
        assertTrue(readerEndSwipe(80f,4f,true,true,40f))
        assertTrue(readerEndSwipe(3f,-80f,false,false,40f))
        assertFalse(readerEndSwipe(80f,4f,true,false,40f))
        assertFalse(readerEndSwipe(-30f,0f,true,false,40f))
        assertFalse(readerEndSwipe(-80f,70f,true,false,40f))
        assertFalse(readerEndSwipe(Float.NaN,-80f,false,false,40f))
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
        assertEquals(0,p.mode)
        assertEquals(.65f,p.manual,0.001f)
        assertEquals(0,p.wide)
        assertEquals(2,p.preload)
        assertEquals(0,p.fit)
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
        assertEquals(90,trimmed.width)
        assertEquals(90,trimmed.height)
        assertEquals(Color.WHITE,trimmed.getPixel(0,0))
        assertEquals(Color.RED,trimmed.getPixel(5,5))
    }
    @Test fun preservesTinyCornerInkAndNearEdgeLettering() = runBlocking {
        val b=Bitmap.createBitmap(200,200,Bitmap.Config.ARGB_8888)
        b.eraseColor(Color.WHITE)
        for(x in 20 until 180)for(y in 20 until 180)b.setPixel(x,y,Color.GRAY)
        b.setPixel(0,0,Color.BLACK) // cannot be skipped as a corner artifact
        b.setPixel(198,55,Color.BLACK) // isolated text stroke near right edge
        val trimmed=ReaderImageTransform(true,false,0).transform(b,Size.ORIGINAL)
        assertEquals(200,trimmed.width)
        assertEquals(0xff000000.toInt(),trimmed.getPixel(0,0))
        assertEquals(0xff000000.toInt(),trimmed.getPixel(198,55))
    }
    @Test fun blackArtworkBorderIsNotTreatedAsWhiteMargin() = runBlocking {
        val b=Bitmap.createBitmap(100,100,Bitmap.Config.ARGB_8888)
        b.eraseColor(Color.BLACK)
        assertSame(b,ReaderImageTransform(true,false,0).transform(b,Size.ORIGINAL))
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

    @Test fun nextLeadPublishedBeforeSecondCatalogAndBothLeadsBeforeRemainder() = runBlocking {
        val root=Files.createTempDirectory("mist-cache-lead").toFile()
        try {
            val events=mutableListOf<String>()
            val first=chapters[1]
            val second=chapters[2]
            val cache=RollingChapterCache(root,fetchImage={p,file,_->
                events+="image:$p"
                file.writeBytes(ByteArray(128))
                true
            })
            cache.prefetchWithLead(book,listOf(first,second),"rules",emptyList(),2,
                allowNetwork={true},onLeadReady={c,p->
                    assertNotNull(cache.imageFile(p))
                    events+="lead:${c.name}"
                }) { chapter->
                    events+="catalog:${chapter.name}"
                    listOf(path(chapter),path(chapter)+"-later")
                }
            assertEquals(listOf(
                "catalog:${first.name}","image:${path(first)}","lead:${first.name}",
                "catalog:${second.name}","image:${path(second)}","lead:${second.name}",
                "image:${path(first)}-later","image:${path(second)}-later"),events)
            assertEquals(listOf(path(first),path(first)+"-later"),cache.pages(book,first,"rules",false))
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

    @Test fun changedNetworkPolicyStopsBeforeImageFetch() = runBlocking {
        val root=Files.createTempDirectory("mist-cache-policy").toFile()
        try {
            var allowed=true
            var downloads=0
            val cache=RollingChapterCache(root,fetchImage={_,_,_-> downloads++;true})
            cache.prefetch(book,listOf(chapters[1]),"rules",emptyList(),1,
                allowNetwork={allowed}) {
                allowed=false
                listOf(path(it))
            }
            assertEquals(0,downloads)
            assertNull(cache.imageFile(path(chapters[1])))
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
