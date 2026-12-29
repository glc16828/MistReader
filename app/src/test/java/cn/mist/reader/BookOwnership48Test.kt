package cn.mist.reader

import org.junit.Assert.*
import org.junit.Test

class BookOwnership48Test {
    private val address="https://same.invalid/work/5"
    private val legacy="同名|"+address
    private val a=Book(legacy,"测试",source="同名",sid="a",url=address)
    private val b=a.copy(sid="b")
    private val c=Chapter("第1话","https://same.invalid/chapter/1")
    @Test fun legacyBooksHaveDistinctStableOwnershipAndDownloadsStayWithA(){
        val na=canonicalOwnedBook(a);val nb=canonicalOwnedBook(b)
        assertNotEquals(na.id,nb.id)
        assertEquals(na,canonicalOwnedBook(na))
        assertFalse(sameOwnedBook(a,b))
        assertTrue(sameOwnedBook(a,na))
        val saved=Saved(a,c,"file-a",8,12,0)
        assertFalse(sameOwnedBook(saved.book,nb))
        assertTrue(sameOwnedBook(saved.book,na))
        val local=a.copy(id="42",local=true,pages=listOf("/local/42/0"))
        assertEquals(local,canonicalOwnedBook(local))
    }
    @Test fun searchAndDiscoveryProduceSourceOwnedKeys(){
        fun source(images:String)=Provider(mapOf("bookSourceName" to "同名",
            "bookSourceUrl" to "https://same.invalid","ruleSearchUrl" to "/search?q={{key}}",
            "ruleSearchList" to "$.books","ruleSearchName" to "$.title","ruleSearchNoteUrl" to "$.url",
            "ruleFindUrl" to "推荐::/list","ruleFindList" to "$.books","ruleFindName" to "$.title",
            "ruleFindNoteUrl" to "$.url","ruleChapterList" to "a","ruleChapterName" to "text",
            "ruleContentUrl" to "href","ruleBookContent" to images),true).withCurrentRemoteId()
        val pa=source("img.a@src");val pb=source("img.b@src")
        val node=Rules.root("""{"books":[{"title":"作品","url":"/work/5"}]}""")
        val ba=Network.searchBooks(pa,node,pa.host,"作品").single()
        val bb=Network.searchBooks(pb,node,pb.host,"作品").single()
        val da=Network.discoveryBooks(pa,discoveryFeeds(pa).single(),node,pa.host).single()
        assertEquals(ba.id,da.id)
        assertNotEquals(ba.id,bb.id)
        assertEquals(ownedBookId(pa.id,address),ba.id)
    }

    @Test fun ambiguousLegacyMetadataIsPreservedButNotAssigned(){
        val aliases=uniquelyOwnedLegacyIds(listOf(a,b))
        assertTrue(aliases.isEmpty())
        val map=mapOf(legacy to "cover.jpg")
        assertEquals(map,migrateOwnedValues(map,aliases))
        assertFalse(migrateOwnedValues(map,aliases).containsKey(canonicalOwnedBook(a).id))
    }
    @Test fun uniquelyOwnedLegacyCoverAndProgressMetadataSurviveUpgrade(){
        val aliases=uniquelyOwnedLegacyIds(listOf(a,a.copy(title="更新")))
        val result=migrateOwnedValues(mapOf(legacy to "cover.jpg"),aliases)
        assertEquals("cover.jpg",result[canonicalOwnedBook(a).id])
        assertFalse(result.containsKey(canonicalOwnedBook(b).id))
        val spot=Spot(a,c,7,10,1)
        assertEquals(spot,collectionResumeSpot(canonicalOwnedBook(a),listOf(spot),false,null,c))
        assertNull(collectionResumeSpot(canonicalOwnedBook(b),listOf(spot),false,null,c))
    }
    @Test fun downloadedResumeUsesOnlyPrivateSessionForExactOwnedChapter(){
        val ordinary=Spot(a,c,7,10,1)
        val private=Spot(a,c,2,10,2)
        assertNull(collectionResumeSpot(a,listOf(ordinary),true,null,c))
        assertEquals(private,collectionResumeSpot(a,listOf(ordinary),true,private,c))
        assertNull(collectionResumeSpot(b,listOf(ordinary),true,private,c))
        assertNull(collectionResumeSpot(a,listOf(ordinary),true,private,Chapter("第2话","https://same.invalid/chapter/2")))
        assertEquals(ordinary,collectionResumeSpot(a,listOf(ordinary),false,private,c))
    }
    @Test fun normalizedBackupRetainsBothOwnersAndIndependentProgress(){
        val old=ReaderBackup(shelf=listOf(a,b),history=listOf(Spot(a,c,7,10,1),Spot(b,c,3,10,2)),
            marks=listOf(Spot(a,c,2,10,3),Spot(b,c,4,10,4)))
        val upgraded=normalizeOwnedBackup(old)
        assertEquals(2,upgraded.shelf.map{it.id}.distinct().size)
        assertEquals(listOf(7,3),upgraded.history.map{it.page})
        assertEquals(listOf(2,4),upgraded.marks.map{it.page})
        assertEquals(upgraded,normalizeOwnedBackup(upgraded))
    }
}
