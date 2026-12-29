package cn.mist.reader

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class Recommendation43Test {
    private fun source(name:String,feeds:String="/home?p={{page}}")=Provider(mapOf(
        "bookSourceName" to name,"bookSourceUrl" to "https://${name}.invalid",
        "ruleSearchUrl" to "/search?q={{key}}","ruleSearchList" to "$.books","ruleSearchName" to "$.title",
        "ruleSearchNoteUrl" to "$.url","ruleChapterList" to "li","ruleChapterName" to "a@text",
        "ruleContentUrl" to "a@href","ruleBookContent" to "img@src","ruleFindUrl" to feeds),true)
    private fun rows(task:DiscoveryTask)=List(8){n->
        val url="https://fixture.invalid/${task.page}-$n"
        Book(url,"合成作品 $n",task.provider.name,sid=task.provider.id,url=url)
    }
    private suspend fun idle(c:SelectedDiscoveryController)=withTimeout(5000){while(c.loading)delay(5)}

    @Test fun sourcePlaceholdersAreNotBooksAndLegacyCacheIsSanitized(){
        val p=source("fixture")
        val genuine=Book("1","合成作品",p.name,sid=p.id,url="https://fixture.invalid/1")
        val placeholder=genuine.copy(id="2",title="{{name}}")
        val bogus=genuine.copy(id="3",url="https://fixture.invalid/%7B%7Burl%7D%7D")
        val local=genuine.copy(id="4",url="http://127.0.0.1/a")
        assertNull(normalizedComicBook(placeholder));assertNull(normalizedComicBook(bogus));assertNull(normalizedComicBook(local))
        assertEquals("恋爱",cleanSectionTitle("○ 恋爱"))
        val row=RecommendationCacheEntry("a".repeat(64),DiscoverySection("sec",p.id,p.name,"○ 恋爱",DiscoveryKind.Category,listOf(genuine,placeholder,bogus)))
        val disk=com.google.gson.Gson().toJson(listOf(row))
        val decoded=decodeRecommendationCache(disk)
        assertEquals(listOf(genuine),decoded.single().section.books)
        assertEquals("恋爱",decoded.single().section.title)
    }

    @Test fun verifiedChoicesOnlyAndHealthLossCannotBeOverriddenManually()=runBlocking{
        val a=source("alpha");val b=source("beta")
        val searchOnly=source("searchonly","")
        var saved="";var manual=false
        var verified=setOf(b.id)
        val seen=mutableListOf<String>()
        val c=SelectedDiscoveryController(this,fetch={seen+=it.provider.id;rows(it)},debounceMs=0,
            readChoice={saved},writeChoice={saved=it},readManualChoice={manual},writeManualChoice={manual=it},
            healthPriority={if(it==a.id)-10 else 10},
            recommendationEligible={it.id in verified})
        assertTrue(searchOnly.searchUsable&&searchOnly.readUsable)
        c.sourcesChanged(listOf(a,b,searchOnly));idle(c)
        assertEquals(listOf(b.id),c.choices.map{it.id})
        assertEquals(b.id,c.selectedId);assertFalse(manual)
        assertEquals(setOf(b.id),seen.toSet())
        c.choose(a.id);idle(c);assertFalse(manual);assertEquals(b.id,c.selectedId)
        verified=setOf(a.id,b.id,searchOnly.id);c.healthChanged();idle(c)
        assertEquals(b.id,c.selectedId);assertEquals(1,seen.size)
        c.choose(a.id);idle(c);assertTrue(manual)
        verified=setOf(b.id,searchOnly.id);c.healthChanged();idle(c)
        assertEquals(b.id,c.selectedId)
        assertTrue(c.sections.all{it.providerId==b.id})
    }

    @Test fun pageTransportFailureIsNotAnEndAndNoAutomaticRetryLoop()=runBlocking{
        val p=source("fixture")
        var attempts=0
        val c=SelectedDiscoveryController(this,fetch={task->
            if(task.page>1&&++attempts==1)throw IOException("timeout")
            rows(task)
        },debounceMs=0,recommendationEligible={true})
        c.sourcesChanged(listOf(p));idle(c)
        val section=c.sections.single()
        c.loadMore(section.id);idle(c)
        assertTrue(c.sections.single().canLoadMore)
        assertTrue(section.id in c.failedSections)
        repeat(5){c.loadMore(section.id);idle(c)}
        assertEquals(1,attempts)
        c.refresh();idle(c)
        assertTrue(c.failedSections.isEmpty())
        c.loadMore(section.id);idle(c)
        assertEquals(2,attempts)
        assertEquals(16,c.sections.single().books.size)
    }

    @Test fun linkedFavoritesRequireExplicitPublicUrlAndSameOrigin(){
        val p=source("fixture")
        assertEquals("https://fixture.invalid/comic/22",canonicalFavoriteUrl("https://fixture.invalid/comic/22#part"))
        assertTrue(sameFavoriteOrigin(p,"https://fixture.invalid/comic/22"))
        assertFalse(sameFavoriteOrigin(p,"https://other.invalid/comic/22"))
        assertFalse(sameFavoriteOrigin(p,"http://fixture.invalid/comic/22"))
        assertNull(canonicalFavoriteUrl("https://name:password@fixture.invalid/comic/22"))
        assertNull(canonicalFavoriteUrl("https://fixture.invalid/comic/22?token=secret"))
        assertNull(canonicalFavoriteUrl("http://127.0.0.1/comic/22"))
        assertNull(canonicalFavoriteUrl("https://fixture.invalid/{{name}}"))
    }
}
