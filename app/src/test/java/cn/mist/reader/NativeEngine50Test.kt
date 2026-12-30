package cn.mist.reader

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import org.junit.Assert.*
import org.junit.Test

/** Synthetic public fixtures only. Exercises actual search/catalog/page parsers. */
class NativeEngine50Test {
    private val origin="https://fixture.invalid"
    private fun pipe(text:String)="@pipe:"+text.trimIndent()
    private fun provider(extra:Map<String,String> = emptyMap())=Provider(mapOf(
        "bookSourceName" to "合成公开图源", "bookSourceUrl" to origin,"bookSourceType" to "comic",
        "ruleSearchUrl" to "/search?q={{key}}", "ruleSearchList" to "$.books[*]",
        "ruleSearchName" to "$.title","ruleSearchNoteUrl" to "$.url",
        "ruleChapterList" to "$.chapters[*]", "ruleChapterName" to "$.title",
        "ruleContentUrl" to "$.url", "ruleBookContent" to "$.images[*]"
    )+extra,true)
    private fun wrap(p:Provider)=Gson().toJson(mapOf("format" to "mist-source","version" to 2,"rules" to p.rules))

    @Test fun nestedChapterGroupsRetainExplicitParentFieldsInProductionCatalog() {
        val root=Rules.root("""{"volumes":[{"name":"卷一","chapters":[{"title":"开端","url":"/c1"},{"title":"旅程","url":"/c2"}]},{"name":"卷二","chapters":[{"title":"归家","url":"/c3"}]}]}""")
        val rule=pipe("""
            {"select":"$.volumes[*]","steps":[
              {"op":"children","rule":"$.chapters[*]","parentFields":{"volume":"$.name"},"fields":{"title":"$.title","url":"$.url"}},
              {"op":"object","fields":{"title":"$.title","url":"$.url","volume":"$.volume"}}
            ]}
        """)
        val p=provider(mapOf("ruleChapterList" to rule))
        assertTrue(p.readUnsupportedReason,p.readUsable)
        assertEquals(1,importSourceBatch(wrap(p)).fullNative)
        val catalog=Network.catalogEntries(p,root,origin,emptyMap(),true)
        assertEquals(listOf("开端","旅程","归家"),catalog.map{it.name})
        assertEquals(listOf("$origin/c1","$origin/c2","$origin/c3"),catalog.map{it.url})
        assertEquals(listOf("卷一","卷一","卷二"),Rules.values(root,rule,true).map{Rules.value(it,"$.volume")})
        val missing=Rules.root("""{"volumes":[{"name":"卷一","chapters":[{"url":"/c1"}]},{"name":"卷二","chapters":[]}]}""")
        assertTrue(runCatching{Network.catalogEntries(p,missing,origin,emptyMap(),true)}.isFailure)
        val conflict=rule.replace("\"volume\":\"$.name\"","\"url\":\"$.name\"")
        assertFalse(provider(mapOf("ruleChapterList" to conflict)).readUsable)
    }

    @Test fun objectEntryMapPreservesOpaqueKeysAndSearchResultsWithoutGuessing() {
        val rule=pipe("""{"select":"$.library","steps":[{"op":"entries"},{"op":"object","fields":{"title":"$.value.title","url":"$.value.url","key":"$.key"}}]}""")
        val p=provider(mapOf("ruleSearchList" to rule))
        val root=Rules.root("""{"library":{"A.1":{"title":"甲","url":"/works/a"},"B-2":{"title":"乙","url":"/works/b"}}}""")
        assertTrue(p.searchUnsupportedReason,p.searchUsable)
        val rows=Network.searchBooks(p,root,origin,"fixture")
        assertEquals(listOf("甲","乙"),rows.map{it.title})
        assertEquals(listOf("$origin/works/a","$origin/works/b"),rows.map{it.url})
        assertEquals(listOf("A.1","B-2"),Rules.values(root,rule,true).map{Rules.value(it,"$.key")})
        val bad=Rules.root("""{"library":{"token":{"title":"凭证字段","url":"/not-a-book"}}}""")
        assertEquals(emptyList<Book>(),Network.searchBooks(p,bad,origin,"fixture"))
    }

    @Test fun explicitJsonImageCandidatesResolveQualityInProductionPageReferences() {
        val rule=pipe("""{"select":"$.images[*]","steps":[{"op":"jsonImageCandidate","fields":["largeSrcset","large","small"]}]}""")
        val p=provider(mapOf("ruleBookContent" to rule))
        assertTrue(p.readUnsupportedReason,p.readUsable)
        assertEquals(1,importSourceBatch(wrap(p)).fullNative)
        val root=Rules.root("""{"images":[{"largeSrcset":"/a.webp 320w, /b.webp 800w"},{"large":"/c.png","small":"/c-small.png"},{"small":"../d.jpg"}]}""")
        val base="$origin/chapter/1"
        assertEquals(listOf("$origin/b.webp","$origin/c.png","$origin/d.jpg"),Network.pageReferences(p,root,base,emptyMap(),true).map{it.first})
        for(raw in listOf(
            """{"images":[{"large":"/a.png"},{"small":""}]}""",
            """{"images":[{"large":"/bad.png?signature=abc","small":"/fallback.png"}]}""",
            """{"images":[{"large":"https://127.0.0.1/image.png","small":"/fallback.png"}]}""",
            """{"images":[{"large":"/blocked.png","requiresPurchase":true}]}"""
        ))assertTrue(raw,runCatching{Network.pageReferences(p,Rules.root(raw),base,emptyMap(),true)}.isFailure)
        assertFalse(provider(mapOf("ruleBookContent" to rule.replace("largeSrcset","accessToken"))).readUsable)
    }

    @Test fun quotedFixedFieldsAndArrayIndexesInJsonFiltersAndBomRoot() {
        val root=Rules.root("\uFEFF"+"""{"items":[{"access.state":{"flags":[true]},"value":"one"},{"access.state":{"flags":[false]},"value":"two"}],"*":"literal"}""")
        assertEquals(listOf("one"),Rules.values(root,"$.items[?(@['access.state'].flags[0] == true)].value"))
        assertEquals("literal",Rules.value(root,"$['*']"))
        assertEquals(emptyList<Any>(),Rules.values(root,"$.items[?(@['access.state'].flags[*] == true)].value"))
        assertFalse(provider(mapOf("ruleBookContent" to "$.items[?(@['access.state'].flags[*] == true)].value")).readUsable)
    }

    @Test fun structuredRequiredDataDoesNotHideMissingRowsOrTruncation() {
        val direct=provider(mapOf("ruleBookContent" to "$.images[*].url"))
        val broken=Rules.root("""{"images":[{"url":"/one.png"},{"caption":"no address"}]}""")
        assertTrue(runCatching{Network.pageReferences(direct,broken,origin,emptyMap(),true)}.isFailure)
        val recurse=Rules.root("""{"image":"/one.png","children":["""+List(4001){"0"}.joinToString(",")+"]}")
        val recursive=provider(mapOf("ruleBookContent" to "$..image"))
        assertTrue(runCatching{Network.pageReferences(recursive,recurse,origin,emptyMap(),true)}.isFailure)
        val dataRule="""@data:{"select":"script.data","path":"$.images[*]"}"""
        val data=provider(mapOf("ruleBookContent" to dataRule))
        val markup="""<script class="data" type="application/json">{"images":["/one.png"]}</script><script class="data" type="application/json">bad</script>"""
        assertTrue(runCatching{Network.pageReferences(data,Rules.root(markup),origin,emptyMap(),true)}.isFailure)
        val forbidden="""<script class="data" type="application/json">{"requiresLogin":true,"images":["/danger.png"]}</script><img src="/fallback.png">"""
        val fallback=provider(mapOf("ruleBookContent" to "$dataRule||@css:img@src"))
        assertTrue(runCatching{Network.pageReferences(fallback,Rules.root(forbidden),origin,emptyMap(),true)}.exceptionOrNull() is SourceAccessException)
        val childRule=pipe("""{"select":"$.images[*]","steps":[{"op":"select","rule":"$.url","mode":"values"}]}""")
        assertTrue(runCatching{Network.pageReferences(provider(mapOf("ruleBookContent" to childRule)),broken,origin,emptyMap(),true)}.isFailure)
    }

    @Test fun pageNumberCountEvidenceChecksCompleteDirectoryAndRedirection() {
        val raw="""{"mode":"page","parameter":"page","currentRule":"$.page","totalRule":"$.pages","pageSizeRule":"$.size","itemTotalRule":"$.total"}"""
        val p=provider(mapOf("ruleChapterPaging" to raw))
        assertTrue(p.readUnsupportedReason,p.readUsable)
        val paging=parsePublicPaging(raw)
        fun response(page:Int,total:Int=3,entries:Int=if(page==1)2 else 1):Pair<Any,String> {
            val body=JsonObject().apply{
                addProperty("page",page);addProperty("pages",2);addProperty("size",2);addProperty("total",total)
                add("chapters",JsonArray().apply{
                    repeat(entries){n->add(JsonObject().apply{addProperty("title","章节 "+((page-1)*2+n+1));addProperty("url","/c"+((page-1)*2+n+1))})}
                })
            }
            return body to "$origin/list?page=$page"
        }
        fun read(first:Pair<Any,String>,fetch:(String,String)->Pair<Any,String>)=
            publicStructuredPages(first,origin,paging,4,emptyMap(),fetch){node,address->Network.catalogEntries(p,node,address,emptyMap(),true)}
        assertEquals(3,read(response(1)){_,_->response(2)}.size)
        assertTrue(runCatching{read(response(1,entries=1)){_,_->error("must not fetch")}}.isFailure)
        assertTrue(runCatching{read(response(1)){_,_->response(2,total=4)}}.isFailure)
        assertTrue(runCatching{read(response(2)){_,_->error("must start from declared first page")}}.isFailure)
        assertTrue(runCatching{read(response(1)){_,_->response(2).first to "$origin/list?page=3"}}.isFailure)
        assertTrue(runCatching{publicStructuredResponse(response(1),origin,paging,2,emptyMap()){_,_->response(2).first to "$origin/list?page=3"}}.isFailure)
        assertTrue(runCatching{parsePublicPaging(raw.replace(",\"itemTotalRule\":\"$.total\"",""))}.isFailure)
    }

    @Test fun explicitAccessDenialOnSelectedJsonAncestorsDoesNotAffectUnrelatedSibling() {
        val json="""{"chapters":[{"id":"paid","requiresPurchase":true,"images":[{"url":"/denied.png"}]},{"id":"free","images":[{"url":"/public.png"}]}],"fallback":"/wrong.png"}"""
        val root=Rules.root(json)
        val paid=provider(mapOf("ruleBookContent" to "$.chapters[?(@.id == 'paid')].images[*].url||$.fallback"))
        assertTrue(runCatching{Network.pageReferences(paid,root,origin,emptyMap(),false)}.exceptionOrNull() is SourceAccessException)
        val free=provider(mapOf("ruleBookContent" to "$.chapters[?(@.id == 'free')].images[*].url"))
        assertEquals(listOf("/public.png" to origin),Network.pageReferences(free,root,origin,emptyMap(),true))
        val nested=Rules.root("""{"chapter":{"requiresLogin":true,"images":["/denied.png"]},"other":"/wrong.png"}""")
        val nestedRule=provider(mapOf("ruleBookContent" to "$.chapter.images[*]||$.other"))
        assertTrue(runCatching{Network.pageReferences(nestedRule,nested,origin,emptyMap(),false)}.exceptionOrNull() is SourceAccessException)
        val noPages=Rules.root("""{"chapter":{"requiresLogin":true},"other":"/wrong.png"}""")
        assertTrue(runCatching{Network.pageReferences(nestedRule,noPages,origin,emptyMap(),true)}.exceptionOrNull() is SourceAccessException)

        val jsonPipe=pipe("""{"select":"$.chapters[*]","steps":[{"op":"filter","rule":"$.id","match":"equals","value":"free"},{"op":"select","rule":"$.images[*]"},{"op":"jsonImageCandidate","fields":["url"]}]}""")
        val pipeFree=provider(mapOf("ruleBookContent" to jsonPipe))
        assertEquals(listOf("$origin/public.png" to origin),Network.pageReferences(pipeFree,root,origin,emptyMap(),true))
        val pipePaid=provider(mapOf("ruleBookContent" to jsonPipe.replace("\"value\":\"free\"","\"value\":\"paid\"")+"||$.fallback"))
        assertTrue(runCatching{Network.pageReferences(pipePaid,root,origin,emptyMap(),true)}.exceptionOrNull() is SourceAccessException)

        val html=Rules.root("""<script id="data" type="application/json">$json</script>""")
        val dataPaid=provider(mapOf("ruleBookContent" to """@data:{"select":"#data","path":"$.chapters[0].images[*].url"}"""))
        val dataFree=provider(mapOf("ruleBookContent" to """@data:{"select":"#data","path":"$.chapters[1].images[*].url"}"""))
        assertTrue(runCatching{Network.pageReferences(dataPaid,html,origin,emptyMap(),true)}.exceptionOrNull() is SourceAccessException)
        assertEquals(listOf("/public.png" to origin),Network.pageReferences(dataFree,html,origin,emptyMap(),true))
        // Access ancestry context is scoped to chapter page extraction. A
        // subsequent ordinary catalog is allowed to enumerate restricted titles.
        val catalog=provider(mapOf("ruleChapterList" to "$.chapters[*]","ruleChapterName" to "$.id","ruleContentUrl" to "$.images[0].url"))
        assertEquals(2,Network.catalogEntries(catalog,root,origin,emptyMap(),true).size)
    }

    @Test fun strictCatalogRejectsDistinctAmbiguousLinksAndAllowsSameCanonicalAddress() {
        val p=provider(mapOf("ruleContentUrl" to "$.urls[*]"))
        val bad=Rules.root("""{"chapters":[{"title":"one","urls":["/a","/b"]}]}""")
        val same=Rules.root("""{"chapters":[{"title":"one","urls":["/a","https://fixture.invalid/a"]}]}""")
        assertTrue(runCatching{Network.catalogEntries(p,bad,origin,emptyMap(),true)}.isFailure)
        assertEquals("$origin/a",Network.catalogEntries(p,same,origin,emptyMap(),true).single().url)
        assertEquals("$origin/a",Network.catalogEntries(p,bad,origin,emptyMap(),false).single().url)
    }
}
