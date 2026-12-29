package cn.mist.reader

import org.junit.Assert.*
import org.junit.Test

class SiteTemplate44Test {
    private val base="https://fixture.invalid/"
    private val target=NativeSiteRebuildTarget(1,"示例公开漫画",base,"待适配")
    private val home="""<article class="comic"><a href="/book/a"><h3>晨光</h3><img src="/cover/a.jpg"></a></article>
        <article class="comic"><a href="/book/b"><h3>星光</h3><img src="/cover/b.jpg"></a></article>"""
    private val toc="""<div class="chapter-list"><a href="/chapter/1">第1话</a><a href="/chapter/2">第2话</a></div>"""
    private val pages="""<div class="reader-content"><img data-src="/img/one.jpg"><img data-src="/img/two.jpg"></div>"""

    @Test fun authorizedObservedLinksProduceOnlyStaticNativeCandidate() {
        val fetched=mutableListOf<String>()
        val result=rebuildPublicSiteTemplate(target,true){url,_->
            fetched+=url
            NativeSiteFixtureResponse(url,when(url){
                base->home
                base+"book/a"->toc
                base+"chapter/1"->pages
                else->error("no guessed endpoint permitted")
            })
        }
        assertEquals(result.reason,listOf(base,base+"book/a",base+"chapter/1"),fetched)
        val p=assertNotNullAndReturn(result.candidate)
        assertTrue(p.discoveryUsable);assertTrue(p.readUsable);assertFalse(p.searchUsable)
        assertTrue(result.reason.contains("尚未确认阅读"))
        val old=SourceImportBatch(emptyList(),listOf(SourceImportIssue(1,target.name,"旧规则","不兼容")),0,0,0)
        val rebuilt=applyRebuiltSource(old,target,result)
        assertEquals(1,rebuilt.total);assertEquals(1,rebuilt.fullNative);assertTrue(rebuilt.rejected.isEmpty())
    }

    @Test fun refusesNoPermissionCrossOriginAndNoReaderImages() {
        assertNull(rebuildPublicSiteTemplate(target,false){_,_->error("forbidden network")}.candidate)
        assertNull(rebuildPublicSiteTemplate(target,true){_,_->NativeSiteFixtureResponse("https://other.invalid/",home)}.candidate)
        val result=rebuildPublicSiteTemplate(target,true){url,_->
            NativeSiteFixtureResponse(url,when(url){base->home;base+"book/a"->toc;else->"""<p>本章节为付费章节</p>$pages"""})
        }
        assertNull(result.candidate)
        assertNull(rebuildPublicSiteTemplate(target,true){url,_->
            NativeSiteFixtureResponse(url,when(url){base->home;base+"book/a"->toc;else->"<img src='/logo.jpg'>"})
        }.candidate)
    }

    private fun <T:Any> assertNotNullAndReturn(value:T?):T {
        assertNotNull(value)
        return requireNotNull(value)
    }
}
