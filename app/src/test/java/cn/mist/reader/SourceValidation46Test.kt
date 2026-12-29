package cn.mist.reader

import org.junit.Assert.*
import org.junit.Test

class SourceValidation46Test {
    private fun p(name:String)=Provider(mapOf(
        "bookSourceName" to name,"bookSourceUrl" to "https://fixture.invalid",
        "ruleSearchUrl" to "/search?q={{key}}","ruleSearchList" to "li",
        "ruleSearchName" to "text","ruleSearchNoteUrl" to "a@href",
        "ruleChapterList" to "li","ruleChapterName" to "text","ruleContentUrl" to "a@href",
        "ruleBookContent" to "img@src"
    ),true)

    @Test fun duplicateQueueAndManualUpgrade() {
        val a=p("a");val b=p("b")
        val queue=SourceValidationQueue()
        assertEquals(2 to 0,queue.enqueue(listOf(a,b,b),"",false){true})
        val first=queue.take()!!
        assertEquals(a.id,first.provider.id)
        assertEquals(0 to 1,queue.enqueue(listOf(a,b),"漫画名",true){true})
        assertEquals(0 to 0,queue.enqueue(listOf(b),"another",true){true})
        val second=queue.take()!!
        assertEquals("漫画名",second.word)
        assertTrue(second.manual)
        assertNull(queue.take())
        queue.finish(first);queue.finish(second)
        assertEquals(1 to 0,queue.enqueue(listOf(b),"after batch",true){true})
    }

    @Test fun pruneDeletedPendingAndEditedActive() {
        val a=p("a");val b=p("b");val c=p("c")
        val queue=SourceValidationQueue()
        queue.enqueue(listOf(a,b,c),"",false){true}
        val running=queue.take()!!
        val changed=a.copy(rules=a.rules+("ruleSearchList" to "div"))
        val current=mapOf(a.id to changed.rules,c.id to c.rules)
        val removed=queue.prune{sameEffectiveSourceRules(current[it.id],it.rules)}
        assertEquals(1,removed.first)
        assertEquals(setOf(a.id),removed.second)
        queue.finish(running)
        assertEquals(c.id,queue.take()!!.provider.id)
        queue.clear()
        assertNull(queue.take())
    }

    @Test fun autoValidationOnlyNewSavedActiveCompatibleIdentities() {
        val old=p("old");val fresh=p("new")
        val disabled=p("disabled").copy(active=false)
        val bad=Provider(mapOf("bookSourceName" to "bad","bookSourceUrl" to "https://fixture.invalid"),true)
        assertEquals(listOf(fresh),newlyAddedSources(listOf(old),listOf(old.copy(active=false),fresh,disabled,bad)))
        assertEquals(emptyList<Provider>(),newlyAddedSources(listOf(old,fresh),listOf(old,fresh)))
    }
}
