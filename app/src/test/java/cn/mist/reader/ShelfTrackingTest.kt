package cn.mist.reader

import org.junit.Assert.*
import org.junit.Test

class ShelfTrackingTest {
    @Test fun firstCatalogDoesNotPretendOldChaptersAreUpdates() {
        val initial=catalogObservation(BookMeta(),setOf("one","two"),true)
        assertEquals(2,initial.unread)
        assertEquals(0,initial.unreadUpdateCount())
        val changed=catalogObservation(initial,setOf("one","two","three"),true)
        assertEquals(3,changed.unread)
        assertEquals(setOf("three"),changed.updates)
        assertEquals(1,changed.unreadUpdateCount())
    }

    @Test fun emptyOrPartialCatalogDoesNotLoseConfirmedNewChaptersOrRepeatOldOnes() {
        val full=catalogObservation(BookMeta(),setOf("one","two"),true)
        val added=catalogObservation(full,setOf("one","two","three"),true)
        assertEquals(added,catalogObservation(added,emptySet(),true))
        val partial=catalogObservation(added,setOf("one"),true)
        assertEquals(setOf("three"), partial.updates)
        val restored=catalogObservation(partial,setOf("one","two","three","four"),true)
        assertEquals(setOf("three","four"),restored.updates)
        assertEquals(1, restored.copy(read=setOf("three")).unreadUpdateCount())
    }

    @Test fun nonFavoriteDoesNotCreateBadgeAndLegacyMetaWorks() {
        val old=gson.fromJson("""{"known":["one"],"read":[],"chapterCount":1,"unread":1}""",BookMeta::class.java)
        assertEquals(emptySet<String>(),old.seen)
        assertEquals(0,old.unreadUpdateCount())
        val notFavorite=catalogObservation(old,setOf("one","two"),false)
        assertEquals(0,notFavorite.unreadUpdateCount())
        assertEquals(setOf("three"),catalogObservation(notFavorite,setOf("one","two","three"),true).updates)
    }

    @Test fun automaticBatchesAreBoundedAndRotate() {
        val all=(0..16).toList()
        assertEquals((0..7).toList(),rotateShelfBatch(all,0,8))
        assertEquals((8..15).toList(),rotateShelfBatch(all,8,8))
        assertEquals(listOf(16,0,1,2,3,4,5,6),rotateShelfBatch(all,16,8))
        assertEquals(all.take(3),rotateShelfBatch(all.take(3),0,8))
        assertTrue(rotateShelfBatch(emptyList<Int>(),0,8).isEmpty())
    }
}
