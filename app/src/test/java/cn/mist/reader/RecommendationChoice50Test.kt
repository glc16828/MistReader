package cn.mist.reader

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class RecommendationChoice50Test {
    @Test fun verifiedMarkedSourceRequiresExplicitSelectionAndOptOutDoesNotDeleteProof()= runBlocking {
        val p=Provider(mapOf("bookSourceName" to "合成图源","bookSourceUrl" to "https://fixture.invalid",
            "bookSourceGroup" to "R18","ruleFindUrl" to "合成栏目::/discover",
            "ruleSearchUrl" to "/q?q={{key}}","ruleSearchList" to "li","ruleSearchName" to "a@text",
            "ruleSearchNoteUrl" to "a@href","ruleChapterList" to "li","ruleChapterName" to "a@text",
            "ruleContentUrl" to "a@href","ruleBookContent" to "img@src"),true)
        assertTrue(p.discoveryUsable&&p.readUsable)
        var optedIn=false
        var fetches=0
        val c=SelectedDiscoveryController(this,fetch={task->
            fetches++
            val url="https://fixture.invalid/title"
            listOf(Book(url,"合成标题",task.provider.name,sid=p.id,url=url))
        },debounceMs=0,recommendationEligible={optedIn},permitMarkedSource={optedIn})
        suspend fun idle(){withTimeout(5000){while(c.loading)delay(10)}}
        c.sourcesChanged(listOf(p));idle()
        assertTrue(c.choices.isEmpty());assertEquals(0,fetches)
        optedIn=true
        c.sourcesChanged(listOf(p));idle()
        assertEquals(listOf(p.id),c.choices.map{it.id})
        assertTrue(c.selectedId.isBlank());assertEquals(0,fetches)
        c.choose(p.id);idle()
        assertEquals(p.id,c.selectedId);assertEquals(1,fetches)
        assertEquals("合成标题",c.presentation.rows.single().entries.single().book.title)
        optedIn=false
        c.sourcesChanged(listOf(p));idle()
        assertTrue(c.choices.isEmpty());assertTrue(c.presentation.rows.isEmpty())
    }
}
