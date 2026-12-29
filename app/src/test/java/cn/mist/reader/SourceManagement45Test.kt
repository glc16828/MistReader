package cn.mist.reader

import org.junit.Assert.*
import org.junit.Test

class SourceManagement45Test {
    private fun p(name:String,variant:String=name)=Provider(mapOf(
        "bookSourceName" to name,"bookSourceUrl" to "https://fixture.invalid/",
        "bookSourceGroup" to "原始分类","bookSourceComment" to "正文需要授权的原始说明",
        "ruleSearchUrl" to "/search?q={{key}}&variant="+variant,
        "ruleSearchList" to "@css:.row","ruleSearchName" to "@css:.name@text"
    ))
    @Test fun allAndInvertAffectVisibleOnly() {
        val visible=setOf("a","b","c")
        assertEquals(setOf("a"),sourceVisibleSelection(setOf("a","hidden"),visible))
        assertEquals(visible,sourceSelectAll(setOf("a","hidden"),visible))
        assertEquals(emptySet<String>(),sourceSelectAll(visible+"hidden",visible))
        assertEquals(setOf("b","c"),sourceInvertSelection(setOf("a","hidden"),visible))
    }
    @Test fun stableBulkOrderPreservesVariantsAndHiddenRelativeOrder() {
        val a=p("同站","a");val b=p("同站","b");val c=p("域名相同","c");val d=p("域名相同","d")
        val list=listOf(a,b,c,d)
        assertEquals(4,list.map{it.id}.distinct().size)
        assertEquals(listOf(b,d,a,c),sourceMove(list,setOf(b.id,d.id),true))
        assertEquals(listOf(a,c,b,d),sourceMove(list,setOf(b.id,d.id),false))
    }
    @Test fun editChangesOnlyPresentationMetadata() {
        val source=p("原始名称","one")
        val edited=sourceWithPresentation(source,"显示名称",listOf("自定义","漫画","自定义"),"自己的备注")
        assertEquals(source.id,edited.id)
        assertEquals(source.name,edited.name)
        assertEquals(source["bookSourceComment"],edited["bookSourceComment"])
        assertEquals(source["ruleSearchUrl"],edited["ruleSearchUrl"])
        assertEquals("显示名称",sourceDisplayName(edited))
        assertEquals("自己的备注",sourceDisplayRemark(edited))
        assertEquals(listOf("自定义","漫画"),sourceGroups(edited))
        // Regression: clearing groups is explicit and cannot resurrect authored fallback.
        assertEquals(emptyList<String>(),sourceGroups(sourceRemoveGroup(edited,null)))
        assertEquals(emptyList<String>(),sourceGroups(source))
        assertEquals("原始分类",originalSourceGroup(source))
        assertEquals(listOf("新分组"),sourceGroups(sourceAddGroup(source,"新分组")))
    }
    @Test fun actualPinsAreNotTheSameAsFirstPosition() {
        val a=p("a");val b=p("b");val c=p("c")
        assertFalse(sourceIsPinned(a))
        val pinned=sourceSetPinned(listOf(a,b,c),setOf(b.id),true)
        assertEquals(listOf(b.id,a.id,c.id),pinned.map{it.id})
        assertTrue(sourceIsPinned(pinned.first()))
        assertEquals(b.remoteIdentity,pinned.first().remoteIdentity)
        assertTrue(sameEffectiveSourceRules(b.rules,pinned.first().rules))
        val next=sourceSetPinned(pinned,setOf(c.id),true)
        assertEquals(listOf(c.id,b.id,a.id),next.map{it.id})
        val unpin=sourceSetPinned(next,setOf(b.id),false)
        assertEquals(listOf(c.id,b.id,a.id),unpin.map{it.id})
        assertFalse(sourceIsPinned(unpin[1]))
        val bottom=sourceBulkPosition(next,setOf(c.id),false)
        assertEquals(listOf(b.id,a.id,c.id),bottom.map{it.id})
        assertFalse(sourceIsPinned(bottom.last()))
    }

    @Test fun importedDisplayGroupAndPinAreNotUserCreated() {
        val original=p("原")
        val raw=original.copy(rules=original.rules+mapOf("sourceDisplayGroup" to "其它人的组","sourceDisplayPinned" to "true"))
        val clean=sourceForOrdinaryImport(raw)
        assertFalse(sourceIsPinned(clean))
        assertEquals(emptyList<String>(),sourceGroups(clean))
        assertEquals("原始分类",originalSourceGroup(clean))
        assertEquals(raw.remoteIdentity,clean.remoteIdentity)
        assertSame(original,sourceForOrdinaryImport(original))
    }

    @Test fun onlyLeftwardSwipeCrossingThresholdOpens() {
        assertFalse(sourceSwipeShouldOpen(80f,200f))
        assertFalse(sourceSwipeShouldOpen(-20f,200f))
        assertTrue(sourceSwipeShouldOpen(-90f,200f))
        assertFalse(sourceSwipeShouldOpen(-100f,0f))
    }
}
