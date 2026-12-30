package cn.mist.reader

import org.junit.Assert.*
import org.junit.Test

class Progress501Test {
    private fun book(i:Int,sid:String="one",legacy:Boolean=false):Book {
        val url="https://fixture.invalid/work/$i"
        val id=if(legacy)"作品|$url" else ownedBookId(sid,url)
        return Book(id,"同名作品",sid=sid,url=url)
    }
    private val chapter=Chapter("第1话","https://fixture.invalid/chapter")
    private fun spot(book:Book,time:Long,page:Int=0)=Spot(book,chapter,page,20,time)

    @Test fun warmTenHundredAndThreeHundredShelfNeverRehashesEachTurn(){
        for(n in listOf(10,100,300)){
            val shelf=List(n){book(it)}
            val noLocal=emptyList<Book>();val noSaved=emptyList<Saved>()
            val keys=ReadingOwnerKeys501()
            val index=ReadingOwners501(keys)
            var history=shelf.reversed().mapIndexed{j,b->spot(b,(n-j).toLong())}
            val owners=index.get(shelf,noLocal,noSaved)
            assertEquals(n,keys.digestComputations)
            repeat(40){p->
                val next=spot(shelf[p%n],(n+p+1).toLong(),p%20)
                val result=advanceReadingSpots501(next,history,index.get(shelf,noLocal,noSaved),keys)
                assertEquals(n,result.spots.size)
                assertEquals(next,result.spots.first())
                assertTrue(result.retired.isEmpty())
                history=result.spots
            }
            assertEquals("cached owner snapshot",1,index.rebuilds)
            assertEquals("no repeated SHA-256 on warm page changes",n,keys.digestComputations)
            assertSame(owners,index.get(shelf,noLocal,noSaved))
        }
    }

    @Test fun mixedLegacyOpaqueLocalAndSourceIdsStayIsolatedAndInvalidateOnMembership(){
        val a=book(1,"a");val legacy=book(1,"a",true)
        val b=book(1,"b")
        val opaque=book(1,"a").copy(id="opaque")
        val local=a.copy(local=true,id="local-id")
        val temporary=book(9,"a")
        val retainedCache=book(8,"c")
        val shelf=listOf(a,opaque);val localBooks=listOf(local)
        val cache=listOf(Saved(retainedCache,chapter,"fixture",20,100,0))
        val keys=ReadingOwnerKeys501();val index=ReadingOwners501(keys)
        assertEquals(keys.key(a),keys.key(legacy))
        assertNotEquals(keys.key(a),keys.key(b))
        assertNotEquals(keys.key(a),keys.key(opaque))
        assertNotEquals(keys.key(a),keys.key(local))
        val original=listOf(spot(temporary,99),spot(a,9),spot(legacy,10),spot(b,8),
            spot(opaque,7),spot(local,6),spot(retainedCache,5))
        val next=advanceReadingSpots501(spot(a,100,2),original,index.get(shelf,localBooks,cache),keys)
        assertEquals(setOf(a,opaque,local,retainedCache),next.spots.map{it.book}.toSet())
        assertEquals(setOf(temporary,b),next.retired.map{it.book}.toSet())
        val updatedShelf=shelf+b
        assertTrue(keys.key(b) in index.get(updatedShelf,localBooks,cache))
        assertEquals(2,index.rebuilds)
        assertFalse(keys.key(retainedCache) in index.get(updatedShelf,localBooks,emptyList()))
        assertEquals(3,index.rebuilds)
        // The retained owner/index semantics are unchanged with stale title/id rows.
        assertEquals(canonicalOwnedBook(legacy).id,keys.key(legacy).second)
    }

    @Test fun missingOrAmbiguousOldChapterNeverAuthorizesReplacementWithoutExplicitReset(){
        val old=spot(book(1,"old"),10,4)
        val target=book(1,"new")
        val same=Chapter(chapter.name,"https://new.invalid/one")
        val different=Chapter("特别篇","https://new.invalid/special")
        assertNull(confirmedShelfChapter49(chapter,listOf(chapter),listOf(different)))
        assertNull(confirmedShelfChapter49(chapter,listOf(chapter),listOf(same,same.copy(url="duplicate"))))
        assertNull(confirmedShelfChapter49(chapter,listOf(chapter,chapter.copy(url="duplicate")),listOf(same)))
        assertFalse(permitsFavoriteRebound501(old,null,false))
        assertTrue(permitsFavoriteRebound501(old,null,true))
        val unique=confirmedShelfChapter49(chapter,listOf(chapter),listOf(same))!!
        assertTrue(permitsFavoriteRebound501(old,reboundSpot49(old,target,unique,35),false))
        assertTrue(permitsFavoriteRebound501(null,null,false))
    }

    @Test fun newerTargetUsesItsOwnChapterAndNeverGuessesAReplacement(){
        val old=spot(book(1,"old"),10,4)
        val freshChapter=Chapter("第12话","https://new.invalid/twelve")
        val fresh=Spot(book(1,"new"),freshChapter,12,20,100)
        assertEquals(fresh,newerDestinationSpot501(old,fresh))
        assertEquals(fresh,newerDestinationSpot501(old,fresh.copy(time=10))?.copy(time=100))
        assertNull(newerDestinationSpot501(old,fresh.copy(time=8)))
        assertNull(newerDestinationSpot501(old,fresh.copy(page=100)))
        assertEquals(freshChapter,matchedDestinationChapter501(fresh,listOf(freshChapter)))
        assertNull(matchedDestinationChapter501(fresh,listOf(freshChapter.copy(url="other"))))
        assertNull(matchedDestinationChapter501(fresh,listOf(freshChapter,freshChapter)))
    }
    @Test fun atomicReplacementRestoresAllOriginalKeysIfPersistenceFails(){
        val original=mapOf("shelf" to "old", "recent" to "old-progress","marks" to "old-marks",
            "bookMeta" to "old-meta","reader.scrolls" to "old-offset")
        val proposal=original.mapValues{(_,v)->"new-$v"}
        var persisted=original
        val writes=mutableListOf<Map<String,String>>()
        // Match SharedPreferences behavior: disk failure can still alter
        // the in-memory map. Failure must trigger full original snapshot rollback.
        assertFalse(commitReboundPreference501(original,proposal){rows->
            writes+=rows;persisted=rows;rows==original
        })
        assertEquals(listOf(proposal,original),writes)
        assertEquals(original,persisted)
        writes.clear()
        assertFalse(commitReboundPreference501(original,proposal){rows->
            writes+=rows;persisted=rows
            if(rows==proposal)throw java.io.IOException("fixture write failure")
            true
        })
        assertEquals(original,persisted)
        assertTrue(commitReboundPreference501(original,proposal){rows->persisted=rows;true})
        assertEquals(proposal,persisted)
    }
}
