package cn.mist.reader

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

class SourceScriptTransformTest {
    @Test fun mapsFiltersAndProjectsJson() {
        val out=SourceScriptTransform.evaluate("input.items.filter(x => x.ok).map(x => ({title:x.title, score:x.score*2}))",
            """{"items":[{"ok":true,"title":"A","score":2},{"ok":false,"title":"B","score":4}]}""")
        assertEquals(JsonParser.parseString("""[{"title":"A","score":4}]"""),JsonParser.parseString(out))
    }
    @Test fun readsIndexesAndConditionals() {
        assertEquals("\"ok\"",SourceScriptTransform.evaluate("input[0].length === 2 ? 'ok' : 'bad'","[[1,2]]"))
    }
    @Test fun rejectsHostApisAndAllUnapprovedSyntax() {
        val expressions=listOf(
            "Packages.java.lang.System", "java.io.File('/tmp/x')", "fetch('https://example.org')",
            "input.constructor", "input['__proto__']", "input.map.constructor", "input.map(x=>x).constructor",
            "false ? eval('1') : 0", "input.map(x => { while(true) {} })", "input.map(x => x = 1)",
            "input; 2", "new input.map(x=>x)", "input.map(x=>x).map(x=>x) ; input",
            "({get x(){return 1}})", "this", "input.unknown('x')", "input['prototype']"
        )
        expressions.forEach { exp ->
            assertTrue("Accepted: $exp",runCatching{SourceScriptTransform.evaluate(exp,"[1,2]")}.isFailure)
        }
    }
    @Test fun boundsInputDepthOutputAndInstructionBudget() {
        val big="[" + List(257){"null"}.joinToString(",") + "]"
        assertTrue(runCatching{SourceScriptTransform.evaluate("input",big)}.isFailure)
        assertTrue(runCatching{SourceScriptTransform.evaluate("input","[".repeat(25)+"1"+"]".repeat(25))}.isFailure)
        assertTrue(runCatching{SourceScriptTransform.evaluate("input","0".repeat(32769))}.isFailure)
        val list="["+List(240){"1"}.joinToString(",")+"]"
        assertTrue(runCatching{SourceScriptTransform.evaluate("input.map(x=>input.map(y=>x+y))",list)}.isFailure)
        assertTrue(runCatching{SourceScriptTransform.evaluate("1/0","null")}.isFailure)
    }
    @Test fun strictJsonAndForbiddenKeys() {
        listOf("{x:1}","[1,]","true false","{\"constructor\":1}","{\"a\":NaN}").forEach {
            assertTrue("Accepted: $it",runCatching{SourceScriptTransform.evaluate("input",it)}.isFailure)
        }
    }
}
