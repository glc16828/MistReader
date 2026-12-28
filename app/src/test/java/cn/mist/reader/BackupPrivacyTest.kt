package cn.mist.reader

import com.google.gson.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class BackupPrivacyTest {
    private val fixture=Provider(mapOf(
        "bookSourceName" to "公开测试","bookSourceUrl" to "https://example.invalid",
        "ruleSearchUrl" to "/search?q={{key}}","ruleSearchList" to "li",
        "ruleSearchName" to "a@text","ruleSearchNoteUrl" to "a@href"
    ))
    @Test fun allowlistRemovesUnknownSecretsAndObsoletePrefs(){
        val p=fixture.copy(rules=fixture.rules+mapOf("authorization" to "secret-value","loginUrl" to "https://example.invalid/private","arbitrary" to "opaque secret"))
        val b=Book("book","示例",sid=p.id,url="https://example.invalid/book",requestHeaders=mapOf("Cookie" to "server-password"),variables=mapOf("session" to "secret-session"))
        val spot=Spot(b,Chapter("第一话","https://example.invalid/chapter",mapOf("Authorization" to "some-secret"),mapOf("token" to "opaque")),1,3)
        val raw=ReaderBackup(providers=listOf(p),shelf=listOf(b),history=listOf(spot),settings=mapOf(
            "dark" to JsonPrimitive(false),"touch" to JsonPrimitive(false),"reduce" to JsonPrimitive(true),
            "accessToken" to JsonPrimitive("user-token"),"accountCookie" to JsonPrimitive("cookie-value")
        ))
        val clean=BackupPreview.of(raw)
        assertEquals(fixture.rules,clean.backup.providers.single().rules)
        assertNull(clean.backup.shelf.single().variables)
        assertNull(clean.backup.shelf.single().requestHeaders)
        assertNull(clean.backup.history.single().chapter.variables)
        assertNull(clean.backup.history.single().chapter.requestHeaders)
        assertEquals(setOf("dark"),clean.backup.settings.keys)
        assertEquals(1,clean.books)
        val exported=gson.toJson(clean.backup)
        listOf("secret-value","server-password","secret-session","some-secret","opaque secret","user-token","cookie-value").forEach{assertFalse(exported.contains(it))}
    }

    @Test fun globalChoicesPortableButBackupLocationsAreDeviceSpecific(){
        val keys=setOf("readerAutoCrop","readerVolumePaging","readerAlwaysOn","readerShowStatusBar",
            "resumeOnStartup","remindFavorite","interfaceHaptics","reduceMotionPreference")
        val clean=portableSettings(keys.associateWith{JsonPrimitive(true)}+mapOf(
            "appearance_customColor" to JsonPrimitive(0xff123456.toInt()),
            "backupFolderUri" to JsonPrimitive("content://fixture.invalid/tree/private"),
            "automaticBackupDocumentUri" to JsonPrimitive("content://fixture.invalid/document/private"),
            "lastBackupAt" to JsonPrimitive(12345L)
        ))
        assertEquals(keys+"appearance_customColor",clean.keys)
    }

    @Test fun encodedCredentialsAndInlineHeadersAreOmittedBeforePreview(){
        val p=fixture.copy(rules=fixture.rules+("ruleSearchUrl" to "/search?access%5Ftoken=abc123"))
        val q=fixture.copy(rules=fixture.rules+mapOf("bookSourceName" to "另一个","ruleSearchName" to "a@text@header:{Referer:'https://example.invalid'}"))
        val b=Book("https://example.invalid/book?session=private","漫画",sid=fixture.id,url="https://example.invalid/book")
        val safe=Book("safe","正常",sid=fixture.id,url="https://example.invalid/book")
        val spot=Spot(safe,Chapter("第一话","https://example.invalid/c?signature=private"),1,3)
        val preview=BackupPreview.of(ReaderBackup(providers=listOf(p,q,fixture),shelf=listOf(b,safe),history=listOf(spot)))
        assertEquals(listOf(fixture),preview.backup.providers)
        assertEquals(listOf(safe),preview.backup.shelf)
        assertTrue(preview.backup.history.isEmpty())
        assertEquals(4,preview.skipped)
        assertFalse(portableText("https://user:pass@example.invalid/book"))
        assertTrue(portableText("https://example.invalid/search?q={{key}}"))
    }
}
