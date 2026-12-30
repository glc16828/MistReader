package cn.mist.reader

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ShelfRecovery49Test {
    private val source=Provider(mapOf("bookSourceName" to "测试新源","bookSourceUrl" to "https://new.invalid",
        "ruleChapterName" to "text"),true)
    private val old=Book("old-work","同一漫画",sid="old-provider",url="https://old.invalid/work",author="测试作者")
    private val replacement=Book("new-work","同一漫画",sid=source.id,url="https://new.invalid/work",author="测试作者")
    private val oldChapter=Chapter("第01话","https://old.invalid/1")
    private val targetChapter=Chapter("第1话","https://new.invalid/1")
    private val progress=Spot(old,oldChapter,7,11,123L)

    @Test fun confirmedExistingFavoriteReplacesMembershipOnlyAndNoDuplicates(){
        val unrelated=old.copy(id="another-edition",sid="other",title=old.title,author="其他作者")
        assertEquals(listOf(unrelated,replacement),reboundFavorite49(listOf(unrelated,old,replacement),old,replacement))
        assertEquals(listOf(replacement),reboundFavorite49(listOf(replacement,old),old,replacement))
        assertEquals(listOf(unrelated),reboundFavorite49(listOf(unrelated),old,replacement))
        assertFalse(sameOwnedBook(old,replacement))
    }

    @Test fun requiresRealUniqueOldAndNewChapterAndDoesNotMapByIndex(){
        assertNull(confirmedShelfChapter49(oldChapter,emptyList(),listOf(targetChapter)))
        assertNull(confirmedShelfChapter49(oldChapter,listOf(oldChapter.copy(url="other")),listOf(targetChapter)))
        assertNull(confirmedShelfChapter49(oldChapter,listOf(oldChapter),listOf(targetChapter,targetChapter.copy(url="other"))))
        assertNull(confirmedShelfChapter49(oldChapter,listOf(oldChapter,oldChapter.copy(url="other")),listOf(targetChapter)))
        assertNull(confirmedShelfChapter49(oldChapter,listOf(oldChapter),listOf(Chapter("特别篇","same-index"))))
        assertEquals(targetChapter,confirmedShelfChapter49(oldChapter,listOf(oldChapter),listOf(targetChapter)))
        assertTrue(favoriteCatalog49(listOf(oldChapter),false).isEmpty())
        assertTrue(favoriteCatalog49(listOf(oldChapter.copy(syntheticName=true)),true).isEmpty())
        assertNull(confirmedShelfChapter49(oldChapter,listOf(oldChapter),listOf(targetChapter.copy(syntheticName=true))))
        assertNull(equivalentChapter(oldChapter.copy(syntheticName=true),listOf(oldChapter),listOf(targetChapter)))
        val sensitive=oldChapter.copy(requestHeaders=mapOf("x" to "credential"),variables=mapOf("x" to "secret"))
        assertEquals(listOf(oldChapter),favoriteCatalog49(listOf(sensitive),true))
    }

    @Test fun chapterResumeRebindsRelativePositionAndRetainsOriginalRecord(){
        val next=reboundSpot49(progress,replacement,targetChapter,21)
        assertEquals(14,next!!.page);assertEquals(21,next.total);assertEquals(123L,next.time)
        assertEquals(7,progress.page);assertEquals(old,progress.book)
        assertNull(reboundSpot49(progress.copy(page=99),replacement,targetChapter,10))
    }

    private suspend fun probe(
        found:List<Book> = listOf(replacement),
        original:Book=old,oldCatalog:List<Chapter> = listOf(oldChapter),spot:Spot?=progress,
        targetCatalog:List<Chapter> = listOf(targetChapter),
        readEvidence:HealthImageEvidence=HealthImageEvidence(720,1080),
        pages:List<String> = List(21){"/img?url=page-$it"},
        stillOrphan:()->Boolean={true},
        onDecode:(String)->Unit={}
    )=verifyOrphanFavorite49(original,oldCatalog,spot,listOf(source),stillOrphan,{true},
        {_,_->found},{_,book->book to targetCatalog},{_,_,_->pages},
        {path->onDecode(path);readEvidence})

    @Test fun automaticRecoveryProvesMatchingChapterAndActuallyDecodesTargetPage()=runBlocking{
        var page=""
        val target=probe(onDecode={page=it})
        assertEquals(replacement,target?.book)
        assertEquals(targetChapter,target?.chapter)
        assertEquals("/img?url=page-14",page)
        assertEquals(21,target?.pages?.size)
    }

    @Test fun unknownAuthorAndAmbiguousCandidatesNeverAutoMerge()=runBlocking{
        fun unknown(author:String)=old.copy(author=author)
        for(label in listOf("","未知","不详","无","作者未知","unknown","null"))
            assertNull(probe(found=listOf(replacement.copy(author=label)),original=unknown(label)))
        assertNull(probe(found=listOf(replacement,replacement.copy(id="other",url="https://new.invalid/other"))))
        assertNull(probe(found=listOf(replacement.copy(author="另一作者"))))
    }

    @Test fun cannotRecoverWithoutReadEvidenceOrLostOldCatalogueAndNeverCommitStaleProbe()=runBlocking{
        assertNull(probe(oldCatalog=emptyList()))
        assertNull(probe(targetCatalog=listOf(targetChapter,targetChapter.copy(url="another"))))
        assertNull(probe(readEvidence=HealthImageEvidence(30,30)))
        assertNull(probe(readEvidence=HealthImageEvidence(120,120),pages=listOf("/img?url=preview")))
        assertNull(probe(pages=listOf("/local/test/0")))
        var valid=true
        assertNull(probe(stillOrphan={valid},onDecode={valid=false}))
        assertNotNull(probe(spot=null,oldCatalog=emptyList()))
    }
}
