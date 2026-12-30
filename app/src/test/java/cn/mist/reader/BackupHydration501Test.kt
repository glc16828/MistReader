package cn.mist.reader

import org.junit.Assert.*
import org.junit.Test

class BackupHydration501Test {
    private val host="https://fixture.invalid"
    private val state="""{"chapter":{"access":"free","isVip":false,"requiresLogin":false,"pageCount":2,"pages":[{"image":"/art/1.webp"},{"image":"/art/2.jpg"}]}}"""
    private fun source(binding:Boolean):Provider {
        val rules=mapOf(
            "bookSourceName" to if(binding)"备用固定绑定" else "固定脚本标识",
            "bookSourceUrl" to host,"bookSourceType" to "comic",
            "ruleSearchUrl" to "/search?q={{key}}","ruleSearchList" to "$.works[*]",
            "ruleSearchName" to "$.title","ruleSearchNoteUrl" to "$.url",
            "ruleChapterList" to "$.chapters[*]","ruleChapterName" to "$.title",
            "ruleContentUrl" to "$.url","rulePageRender" to HYDRATION_DOM_MODE,
            "ruleHydrationArray" to "$.chapter.pages","ruleBookContent" to "$.image"
        )+(if(binding)mapOf("ruleHydrationBinding" to "window.__CHAPTER_DATA__")
            else mapOf("ruleHydrationScript" to "reader-state"))
        return Provider(rules,true).withCurrentRemoteId()
    }
    private fun page(binding:Boolean):String = if(binding)
        """<html><body><script>window.__CHAPTER_DATA__ = $state;</script></body></html>"""
        else """<html><body><script id="reader-state" type="application/json">$state</script></body></html>"""
    private fun refs(source:Provider,binding:Boolean) =
        selectLiteralDomPageValues(source, Rules.root(page(binding)),"$host/episode/one")

    @Test fun bothHydrationStylesSurviveApplicationBackupNotJustNativeExport(){
        val providers=listOf(source(false),source(true))
        providers.forEach { assertTrue(it.readUnsupportedReason.orEmpty(),it.readUsable) }
        val backup=ReaderBackup(providers=providers)
        val saved=boundedJsonBytes(portableBackup(backup),BACKUP_STORAGE_LIMIT)
        val restored=BackupPreview.of(validatedBackup(String(saved,Charsets.UTF_8))).backup
        assertEquals(providers.map{it.id},restored.providers.map{it.id})
        providers.zip(restored.providers).forEachIndexed { i,(original,p)->
            assertTrue(p.readUnsupportedReason.orEmpty(),p.readUsable)
            assertEquals(original.rules,p.rules)
            assertEquals(original.active,p.active)
            assertEquals(listOf("$host/art/1.webp","$host/art/2.jpg"),refs(p,i==1))
            assertEquals(refs(original,i==1),refs(p,i==1))
        }
    }
}
