package cn.mist.reader

import org.junit.Assert.*
import org.junit.Test

class SmartSwitch44Test {
    private val original=Book("a","测试作品",sid="one",author="作者 A",url="https://one.invalid/work")
    private val replacement=original.copy(id="b",sid="two",url="https://two.invalid/work")
    @Test fun failoverRequiresWholeRemoteChapterAndNoDecodedPage(){
        val a="/img?url=a"
        val b="/img?url=b"
        assertFalse(wholeChapterImagesFailed(listOf(a,b),setOf(a),false))
        assertFalse(wholeChapterImagesFailed(listOf(a,b),setOf(a,b),true))
        assertTrue(wholeChapterImagesFailed(listOf(a,b,a),setOf(a,b),false))
        assertTrue(wholeChapterImagesFailed(listOf(a),setOf(a),false))
        assertFalse(wholeChapterImagesFailed(listOf(a,"/local/b"),setOf(a,"/local/b"),false))
        assertFalse(wholeChapterImagesFailed(emptyList(),emptySet(),false))
    }
    @Test fun accessFailureDoesNotTriggerAutomaticRetryOrSwitch(){
        for(message in listOf("HTTP 401","HTTP 403","HTTP 429","本话需要官方账号登录","此章节需官方授权",
                "访问验证","HTTPS 证书验证失败","仅预览","会员章节","Access denied")){
            assertFalse(message,smartSwitchFailureAllowed(IllegalStateException(message)))
        }
        assertFalse(smartSwitchFailureAllowed(IllegalStateException("包装异常",IllegalStateException("HTTP 403"))))
        assertTrue(smartSwitchFailureAllowed(IllegalStateException("没有可读图片")))
        assertTrue(smartSwitchFailureAllowed(java.io.IOException("连接超时")))
    }
    @Test fun sameWorkMustBeUniqueOnEachSource(){
        assertEquals(replacement,uniqueConfirmedAlternative(original,listOf(replacement,replacement),"two"))
        assertNull(uniqueConfirmedAlternative(original,listOf(replacement,replacement.copy(id="c",url="https://two.invalid/other")),"two"))
        assertNull(uniqueConfirmedAlternative(original,listOf(replacement.copy(author="未知")),"two"))
        assertNull(uniqueConfirmedAlternative(original,listOf(replacement.copy(title="不同作品")),"two"))
        assertNull(uniqueConfirmedAlternative(original,listOf(replacement),"three"))
    }
    @Test fun onlyOneAttemptPerExactWorkChapterAcrossSourcesAndRetries(){
        val budget=SmartSwitchBudget(2)
        assertTrue(budget.take(original,Chapter("第01话")))
        assertFalse(budget.take(replacement,Chapter("第1话")))
        assertTrue(budget.take(original,Chapter("第2话")))
        assertFalse(budget.take(original,Chapter("第3话")))
        budget.clear()
        assertTrue(budget.take(original,Chapter("第3话")))
        assertFalse(budget.take(original.copy(title=""),Chapter("第4话")))
    }
    @org.junit.Test fun sameSiteRuleVariantsCanMatchAcrossDistinctSourceIds() {
        val a=Book("site|work","同一作品",sid="variant1",url="https://fixture.invalid/work",author="作者")
        val b=a.copy(sid="variant2")
        org.junit.Assert.assertEquals(AlternativeMatch.Confirmed,alternativeMatch(a,b))
    }
}
