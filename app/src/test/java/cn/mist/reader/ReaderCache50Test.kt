package cn.mist.reader

import org.junit.Assert.*
import org.junit.Test

class ReaderCache50Test {
    @Test fun rangeDragIncludesBothEndsAndCanDeselectWithoutChangingOtherRows(){
        val keys=listOf("a","b","c","d","e")
        assertEquals(setOf("a","b","c","d"),cacheSelectRange50(keys,"d","b",setOf("a"),true))
        assertEquals(setOf("a","e"),cacheSelectRange50(keys,"b","d",keys.toSet(),false))
        assertEquals(setOf("a"),cacheSelectRange50(keys,"missing","b",setOf("a","hidden"),true))
    }

    @Test fun decodedAddressMetadataRequiresExactOwnerRequestAndRuleAndExpires(){
        var now=1_000L
        val cache=ReaderPageMetadata50{now}
        val b=Book("owned","示例",sid="source-a",url="https://fixture.invalid/work",
            requestHeaders=mapOf("Referer" to "https://fixture.invalid/"))
        val c=Chapter("一","https://fixture.invalid/chapter",variables=mapOf("id" to "1"))
        val paths=listOf("/img?url=https%3A%2F%2Ffixture.invalid%2F01.webp")
        cache.put(b,c,"fingerprint",paths)
        assertEquals(paths,cache.get(b,c,"fingerprint"))
        assertNull(cache.get(b.copy(sid="source-b"),c,"fingerprint"))
        assertNull(cache.get(b.copy(requestHeaders=null),c,"fingerprint"))
        assertNull(cache.get(b,c.copy(variables=null),"fingerprint"))
        assertNull(cache.get(b,c,"updated"))
        now+=120_001L
        assertNull(cache.get(b,c,"fingerprint"))
        cache.put(b,c,"fingerprint",listOf("/local/other/0"))
        assertNull(cache.get(b,c,"fingerprint"))
    }

    @Test fun visibleCacheStatusesDoNotRequirePersistentQueueMigration(){
        assertEquals("缓存中",cacheStatus50("下载中"))
        assertEquals("等待缓存",cacheStatus50("等待"))
        assertEquals("失败",cacheStatus50("失败"))
    }
}
