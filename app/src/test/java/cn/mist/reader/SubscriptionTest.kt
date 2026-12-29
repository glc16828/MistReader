package cn.mist.reader

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

class SubscriptionTest {
    private val address = "https://collection.invalid/sources.json"
    private fun source(name: String, search: String="/search?q=searchKey", active:Boolean=false) =
        Provider(mapOf(
            "bookSourceName" to name,
            "bookSourceUrl" to "https://test.invalid",
            "ruleSearchUrl" to search,
            "ruleSearchList" to "li",
            "ruleSearchName" to "a@text",
            "ruleSearchNoteUrl" to "a@href",
            "ruleChapterList" to "li",
            "ruleContentUrl" to "a@href",
            "ruleBookContent" to "img@src",
        ), active)

    @Test fun remembersOnlyOrdinaryPublicCollectionAddress() {
        assertEquals(address, safeSubscriptionAddress(address))
        assertEquals("https://collection.invalid/list?id=74",safeSubscriptionAddress("https://collection.invalid/list?id=74"))
        listOf("", "file:///tmp/list.json", "http://127.0.0.1/list", "https://user:secret@collection.invalid/list",
            "https://collection.invalid/list?token=secret","https://collection.invalid/list?signature=abcd",
            "https://collection.invalid/list#secret","http://192.168.0.1/list").forEach {
            assertNull(it,safeSubscriptionAddress(it))
        }
    }

    @Test fun refreshPreservesStableIdentityEnableSwitchAndExistingRecords() {
        val a=source("甲")
        val b=source("乙",active=true)
        val first=planSubscriptionUpdate(listOf(a,b),listOf(a,b),address,null,now=10L)
        val changedA=source("甲","/new/search?keyword=searchKey")
        val c=source("丙")
        val refresh=planSubscriptionUpdate(first.providers,listOf(changedA,c),address,first.subscription,now=20L)
        val newA=refresh.providers.first{it.name=="甲"}
        assertEquals(a.id,newA.id)
        assertEquals(changedA.remoteIdentity,newA.remoteIdentity)
        assertFalse(newA.active)
        assertEquals("/new/search?keyword=searchKey",newA["ruleSearchUrl"])
        assertTrue(refresh.providers.any{it.id==b.id && it.active})
        assertTrue(refresh.providers.any{it.id==c.remoteIdentity && it.active})
        assertEquals(1,refresh.subscription.added)
        assertEquals(1,refresh.subscription.updated)
        assertEquals(1,refresh.subscription.disappeared)
        val restoredProviders=validatedProviderRecords(JsonParser.parseString(gson.toJson(refresh.providers)).asJsonArray)
        assertEquals(newA.id,restoredProviders.first{it.name=="甲"}.id)
        val book=Book("reading-id","测试漫画",sid=a.id,url="https://test.invalid/book/1")
        val backup=validatedBackup(gson.toJson(ReaderBackup(providers=refresh.providers,shelf=listOf(book))))
        assertEquals(a.id, backup.providers.first{it.name=="甲"}.id)
        assertEquals(a.id, backup.shelf.single().sid)
        val restoredSubscription=validatedSubscriptions(gson.toJson(listOf(refresh.subscription))).single()
        assertEquals(refresh.subscription,restoredSubscription)
        val next=planSubscriptionUpdate(restoredProviders,listOf(changedA,c),address,restoredSubscription)
        assertEquals(1,next.subscription.disappeared)
        assertEquals(0,next.subscription.added)
        assertEquals(0,next.subscription.updated)
    }

    @Test fun deletedSourcesAreNotRevivedUnlessExplicitlyReimported() {
        val a=source("甲")
        val first=planSubscriptionUpdate(emptyList(),listOf(a),address,null)
        val changedA=source("甲","/new?q=searchKey")
        val refresh=planSubscriptionUpdate(emptyList(),listOf(changedA),address,first.subscription)
        assertTrue(refresh.providers.isEmpty())
        assertEquals(1,refresh.subscription.skippedDeleted)
        val explicit=planSubscriptionUpdate(emptyList(),listOf(changedA),address,refresh.subscription,true)
        assertEquals(a.remoteIdentity,explicit.providers.single().id)
        assertTrue(explicit.providers.single().active)
    }

    @Test fun ambiguousSameSiteDoesNotGuessIdentityOrEraseOldRules() {
        val a=source("甲","/a?q=searchKey")
        val b=source("甲","/b?q=searchKey")
        val first=planSubscriptionUpdate(listOf(a,b),listOf(a,b),address,null)
        val c=source("甲","/c?q=searchKey")
        val refresh=planSubscriptionUpdate(first.providers,listOf(c),address,first.subscription)
        // Existing providers retain their local legacy IDs; only the new variant receives a fingerprint ID.
        assertEquals(setOf(a.id,b.id,c.remoteIdentity),refresh.providers.map{it.id}.toSet())
        assertEquals(setOf(a.remoteIdentity,b.remoteIdentity,c.remoteIdentity),refresh.providers.map{it.remoteIdentity}.toSet())
        assertEquals(a.rules,refresh.providers.first{it.id==a.id}.rules)
        assertEquals(b.rules,refresh.providers.first{it.id==b.id}.rules)
        assertEquals(1,refresh.subscription.added)
        assertEquals(2,refresh.subscription.disappeared)
    }

    @Test fun plainFileReimportMatchesCurrentRulesOfRenamedSearchTemplate() {
        val a=source("甲")
        val changed=source("甲","/new?q=searchKey")
        val first=planSubscriptionUpdate(listOf(a),listOf(a),address,null)
        val updated=planSubscriptionUpdate(first.providers,listOf(changed),address,first.subscription)
        val imported=mergeImportedSources(updated.providers,listOf(changed))
        assertEquals(1,imported.size)
        assertEquals(a.id,imported.single().id)
        assertFalse(imported.single().active)
    }

    @Test fun rejectsCorruptedSubscriptionAndIgnoresUnrelatedInjectedId() {
        val a=source("甲",active=true)
        val forged=a.copy(stableId="different|https://else.invalid|/search")
        assertEquals(a.id,forged.id)
        assertEquals(a.id,validatedProviderRecords(JsonParser.parseString(gson.toJson(listOf(forged))).asJsonArray).single().id)
        assertTrue(runCatching{validatedSubscriptions("""[{"url":"$address","members":[{"sourceName":"甲","website":"https://test.invalid","remoteId":"wrong","localId":"wrong"}]}]""")}.isFailure)
    }
}
