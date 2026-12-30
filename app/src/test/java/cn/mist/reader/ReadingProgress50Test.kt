package cn.mist.reader

import org.junit.Assert.*
import org.junit.Test

class ReadingProgress50Test {
    private fun book(id:String, sid:String="fixture")=Book(id,"同名作品",sid=sid,url="https://fixture.invalid/"+id)
    private fun spot(book:Book,time:Long)=Spot(book,Chapter("第1话","https://fixture.invalid/c1"),0,2,time)

    @Test fun onlyActualLatestAndRetainedOwnershipAreStored(){
        val favorite=book("same","favorite")
        val otherSameId=book("same","other-owner")
        val offline=book("cache","cache-owner")
        val latest=book("latest")
        val old=book("old")
        val input=listOf(spot(favorite,3),spot(otherSameId,8),spot(offline,4),spot(latest,12),spot(old,2),spot(favorite,1))
        val result=compactReadingSpots50(input,listOf(favorite,offline))
        assertEquals(listOf(latest,offline,favorite),result.map{it.book})
        assertEquals(latest,latestReadingSpot50(result,false){true}?.book)
        assertNull(latestReadingSpot50(result,false){it.book!=latest})
        assertNull(latestReadingSpot50(result,true){true})
        assertEquals(listOf(offline,favorite),compactReadingSpots50(result,listOf(favorite,offline),false).map{it.book})
    }

    @Test fun coverChoiceRankingNeverAssertsUnknownIdentity(){
        val original=book("one").copy(author="作者")
        val same=book("two","other").copy(title=original.title,author="作者")
        val unknown=same.copy(author="未知")
        val different=same.copy(author="另一作者")
        val alias=same.copy(title=original.title+"（漫画）")
        val unrelated=same.copy(title="其他作品")
        assertEquals(0,coverMatchRank50(original,same))
        assertEquals(1,coverMatchRank50(original,unknown))
        assertEquals(1,coverMatchRank50(original,different))
        assertEquals(2,coverMatchRank50(original,alias))
        assertEquals(3,coverMatchRank50(original,unrelated))
    }
}
