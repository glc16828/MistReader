package cn.mist.reader

import org.junit.Assert.*
import org.junit.Test

class SourceBrowsePages501Test {
    private fun book(id:String)=Book(id,id,url="https://fixture.invalid/$id")
    private fun SourceBrowsePages501.reply(page:Int,vararg ids:String,more:Boolean)=
        accept(page,ids.map(::book),more)

    @Test fun fullOverlapDoesNotHideThirdPageAndNewContentResetsRepeat(){
        val first=SourceBrowsePages501().reply(1,"A","B",more=true)
        val second=first.reply(2,"B","A",more=true)
        assertEquals(SourceBrowseStop501.More,second.stop)
        assertEquals(2,second.books.size)
        val third=second.reply(3,"B","C",more=true)
        assertEquals(listOf("A","B","C"),third.books.map{it.title})
        assertEquals(0,third.repeats)
        assertEquals(SourceBrowseStop501.More,third.reply(4,"A",more=true).stop)
        assertEquals(SourceBrowseStop501.End,third.reply(4,"A",more=false).stop)
    }

    @Test fun repeatedEmptyAndTrueEndHaveDistinctMessages(){
        val first=SourceBrowsePages501().reply(1,"A",more=true)
        val repeat=first.reply(2,"A",more=true)
        assertEquals(SourceBrowseStop501.Repeated,repeat.reply(3,"A",more=true).stop)
        assertEquals(SourceBrowseStop501.Empty,first.reply(2,more=true).stop)
        assertEquals(SourceBrowseStop501.End,first.reply(2,more=false).stop)
        assertNotEquals(SourceBrowseStop501.End.label,SourceBrowseStop501.Limit.label)
    }

    @Test fun hardCapsDoNotMisreportARealEnd(){
        val start=SourceBrowsePages501().reply(1,"A",more=true)
        assertEquals(SourceBrowseStop501.Limit,start.reply(20,"B",more=true).stop)
        assertEquals(SourceBrowseStop501.End,start.reply(20,"B",more=false).stop)
        // Discovery has its own earlier engine cap, independent of the
        // search cap. Do not describe unknown further data as exhausted.
        assertEquals(SourceBrowseStop501.Limit,start.accept(10,listOf(book("B")),false,true).stop)
        assertEquals(SourceBrowseStop501.End,start.accept(10,emptyList(),false,true).stop)
        val full=(1..1600).map{book("$it")}
        assertEquals(SourceBrowseStop501.End,SourceBrowsePages501().accept(1,full,false).stop)
        assertEquals(SourceBrowseStop501.Limit,SourceBrowsePages501().accept(1,full,true).stop)
        val overflow=SourceBrowsePages501().accept(1,full+book("1601"),false)
        assertEquals(SourceBrowseStop501.Limit,overflow.stop)
        assertEquals(1600,overflow.books.size)
    }

    @Test fun failedRequestDoesNotAdvanceOrLosePriorBooks(){
        val first=SourceBrowsePages501().reply(1,"A",more=true)
        // Network exception does not call accept. The screen retries page 2
        // on the same snapshot, not the first page or a skipped page 3.
        val retry=first.reply(2,"B",more=false)
        assertEquals(listOf("A","B"),retry.books.map{it.title})
        assertEquals(listOf("A"),first.books.map{it.title})
    }
}
