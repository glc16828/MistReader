package cn.mist.reader
import org.junit.Assert.*
import org.junit.Test
class NativeComposition44Test {
    private val root=Rules.root("""{"main":"code=12 code=34","fallback":"abc","csv":" a,b,,c ","empty":""}""")
    private val capture="""@native:{"select":"$.main","op":"captureFirst","pattern":"code=([0-9]+)","group":1}"""
    private val missing="""@native:{"select":"$.empty","op":"captureFirst","pattern":"code=([0-9]+)","group":1}"""
    private val split="""@native:{"select":"$.csv","op":"splitLiteral","delimiter":","}"""
    @Test fun composition() {
        assertEquals(listOf("12"),Rules.values(root,capture))
        assertEquals(listOf("abc"),Rules.values(root,"$missing||$.fallback"))
        assertEquals(listOf("12"),Rules.values(root,"$.missing||$capture"))
        assertEquals(listOf("12","abc"),Rules.values(root,"$capture&&$.fallback"))
        assertEquals(listOf("a","b","c"),Rules.values(root,split))
        assertEquals(listOf("34","12"),Rules.values(root,"-"+capture.replace("captureFirst","capture")))
    }
    @Test fun safeAliasesAndStructuredComposition() {
        assertEquals(listOf("12"),Rules.values(root,"$.main@js:result.match(/code=([0-9]+)/)[1]"))
        assertEquals(listOf("a","b","c"),Rules.values(root,"""$.csv@js:result.split(",")"""))
        val dataRoot=Rules.root("""<script id="data" type="application/json">{"values":["code=12 code=34"]}</script>""")
        val rule="""@native:{"select":"@data:{\"select\":\"script#data\",\"path\":\"$.values[*]\"}","op":"captureFirst","pattern":"code=([0-9]+)","group":1}"""
        assertEquals(listOf("12"),Rules.values(dataRoot,rule))
        assertTrue(Rules.values(root,"$.csv@js:result.split(delimiter)").isEmpty())
        assertTrue(Rules.values(root,"$.main@js:result.match(/code=([0-9]+)/)[1];danger()").isEmpty())
    }
    @Test fun valueTransformCannotMasqueradeAsNodeListAndOptionalRulesStayOptional() {
        val base=mapOf(
            "bookSourceName" to "合成规则", "bookSourceUrl" to "https://fixture.invalid",
            "ruleSearchUrl" to "/search?q={{key}}", "ruleSearchList" to "$.books",
            "ruleSearchName" to "$.title", "ruleSearchNoteUrl" to "$.url",
            "ruleChapterList" to "$.chapters", "ruleContentUrl" to "$.url",
            "ruleBookContent" to "$.images", "ruleRecommendUrl" to "/recommend")
        val p=Provider(base+("ruleSearchAuthor" to "$.author@js:unrecognized()"),active=true)
        assertTrue(p.searchUsable)
        assertTrue(p.readUsable)
        assertTrue(p.compatibilityWarnings.any{it.contains("ruleSearchAuthor")})
        assertFalse(p.copy(rules=p.rules+("ruleSearchList" to "$.missing||$capture")).searchUsable)
        assertFalse(p.copy(rules=p.rules+("ruleChapterList" to "$capture&&$.chapters")).readUsable)
        assertFalse(p.copy(rules=p.rules+("ruleRecommendList" to "$capture||$.books")).discoveryUsable)
    }
    @Test fun rejectsUnsafeOrInvalid() {
        assertTrue(Rules.values(root,split.replace("\",\"","\"x\"")).isEmpty())
        assertTrue(Rules.values(root,capture.replace("group\":1","group\":9")).isEmpty())
        assertTrue(Rules.values(root,capture.replace("code=([0-9]+)","(?=code)([0-9]+)")).isEmpty())
        assertTrue(Rules.values(root,capture,true).isEmpty())
        assertTrue(Rules.values(root,split+";danger()").isEmpty())
        assertTrue(Rules.values(root,split.replace("\",\"","\".....\"")).isEmpty())
        assertTrue(Rules.values(root,capture.replace("\"group\":1","\"group\":1,")).isEmpty())
        val nested="""@nodes:{"select":"$.fallback||@native:{\"select\":\"$.main\",\"op\":\"trim\"}"}"""
        assertTrue(Rules.values(root,nested).isEmpty())
    }
}
