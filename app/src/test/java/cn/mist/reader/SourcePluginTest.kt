package cn.mist.reader

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

/** Everything here is an invented, local fixture. No production account, URI or credentials. */
class SourcePluginTest {
    private val rules = mapOf(
        "bookSourceName" to "本地合成测试站", "bookSourceUrl" to "https://fictional.invalid",
        "ruleSearchUrl" to "/search?q={{searchKey}}", "ruleSearchList" to "$.books",
        "ruleSearchName" to "$.title", "ruleSearchNoteUrl" to "$.url",
        "ruleRecommendUrl" to "/recommended", "ruleChapterList" to "$.chapters",
        "ruleChapterName" to "$.name", "ruleContentUrl" to "$.url", "ruleBookContent" to "$.images",
    )

    private fun manifest(capabilities: String = """["search","discover","catalog","pages","account"]"""): Provider {
        val json = JsonParser.parseString(
            """{
                "format":"mistplugin","apiVersion":1,
                "id":"cn.mist.fixture","version":"1.2.0","capabilities":$capabilities,"rules":{
                    ${rules.entries.joinToString(",") { "\"${it.key}\":\"${it.value}\"" }}
                }
            }"""
        ).asJsonObject
        return requireNotNull(MistPluginManifest.parse(json)).copy(active = true)
    }

    private class FixtureBackend : NativeSourceBackend {
        var calls = 0
        private val signedIn = mutableSetOf<String>()
        private fun book(p: Provider) = Book("fixture/book", "合成漫画", p.name, sid = p.id, url = p.host + "/comic")
        val free = Chapter("公开试读", "/free")
        val accountFree = Chapter("登录后免费", "/account-free")
        val paid = Chapter("未授权的付费话", "/locked")
        val fixturePages = listOf("fixture-page-01", "fixture-page-02")

        override fun search(p: Provider, query: String, page: Int): List<Book> {
            calls++
            return listOf(book(p))
        }

        override fun discover(p: Provider, feed: DiscoveryFeedRule): List<Book> {
            calls++
            return listOf(book(p))
        }

        override fun catalog(p: Provider, b: Book): Pair<Book, List<Chapter>> {
            calls++
            return b to listOf(free, accountFree, paid)
        }

        fun signIn(p: Provider) { signedIn += p.id }
        fun signOut(p: Provider) { signedIn -= p.id }
        override fun accountStatus(p: Provider) = if (p.id in signedIn) SourceAccountStatus.SignedIn else SourceAccountStatus.SignedOut

        override fun pages(p: Provider, b: Book, c: Chapter): SourcePageResult {
            calls++
            return when (c.url) {
                free.url -> SourcePageResult.Pages(fixturePages)
                accountFree.url -> if (accountStatus(p) == SourceAccountStatus.SignedIn)
                    SourcePageResult.Pages(fixturePages) else SourcePageResult.AccountRequired
                else -> SourcePageResult.Locked
            }
        }
    }

    @Test fun legacySourceStillUsesSameSearchCatalogAndPagesTypes() {
        val p = Provider(rules, active = true)
        val backend = FixtureBackend()
        val router = SourceDispatcher(backend)
        assertNull(MistPluginManifest.ofProvider(p))
        val book = router.search(p, "合成", 1).single()
        val catalog = router.catalog(p, book)
        assertEquals(p.id, catalog.first.sid)
        assertEquals(backend.fixturePages, router.pages(p, catalog.first, catalog.second.first()))
        assertEquals(3, backend.calls)
        assertEquals(SourceAccountStatus.Unsupported, router.accountStatus(p))
    }

    @Test fun manifestHasValidatedMetadataAndFlatRoundTrip() {
        val p = manifest()
        val descriptor = MistPluginManifest.ofProvider(p)!!
        assertEquals("cn.mist.fixture", descriptor.id)
        assertEquals("1.2.0", descriptor.version)
        assertEquals(SourceCapability.entries.toSet(), descriptor.capabilities)
        val restored = MistPluginManifest.validateFlat(p.copy(rules = p.rules.toMap()))
        assertEquals(p.id, restored.id)
        assertEquals(p.rules, restored.rules)
        // Untrusted persisted metadata cannot silently fall back to legacy execution.
        val broken = p.copy(rules = p.rules + ("mistPluginApiVersion" to "2"))
        assertNull(MistPluginManifest.ofProvider(broken))
        assertFalse(MistPluginManifest.permits(broken, SourceCapability.SEARCH))
        assertTrue(runCatching { MistPluginManifest.validateFlat(broken) }.isFailure)
        assertTrue(runCatching { manifest("""["search","script"]""") }.isFailure)
        assertTrue(runCatching { manifest("""["search","pages"]""") }.isFailure)
        // Account language in a manifest is a reserved capability, no actual auth implementation.
        assertEquals(SourceAccountStatus.Unsupported, SourceRouter.accountStatus(p))
    }

    @Test fun discoveryOnlyPluginCannotSearchOrAttemptNativeReading() {
        val p = manifest("""["discover"]""")
        val backend = FixtureBackend()
        val router = SourceDispatcher(backend)
        val feed = discoveryFeeds(p).single()
        val book = router.discover(p, feed).single()
        assertEquals(1, backend.calls)
        assertTrue(runCatching { router.search(p, "合成", 1) }.isFailure)
        assertTrue(runCatching { router.catalog(p, book) }.isFailure)
        assertTrue(runCatching { router.pages(p, book, backend.free) }.isFailure)
        assertEquals(1, backend.calls)
    }

    @Test fun manifestIdentitySurvivesRuleChangesAndRealDiscoveryParser() {
        val p = manifest()
        val feed = discoveryFeeds(p).single()
        val response = JsonParser.parseString(
            """{"books":[{"title":"本地样本","url":"/comic/one"}]}"""
        )
        val first = Network.discoveryBooks(p, feed, response, p.host).single()
        assertEquals(p.id, first.sid)
        assertEquals("本地样本", first.title)
        assertEquals(p.host + "/comic/one", first.url)
        val updated = p.copy(rules = p.rules + mapOf(
            "mistPluginVersion" to "2.0.0", "ruleSearchUrl" to "/new-search?q={{searchKey}}"
        ))
        assertEquals(p.id, updated.id)
        val other = p.copy(rules = p.rules + ("mistPluginId" to "cn.mist.another"))
        assertNotEquals(p.id, other.id)
        val otherBook = Network.discoveryBooks(other, discoveryFeeds(other).single(), response, other.host).single()
        assertNotEquals(first.id, otherBook.id)
    }

    @Test fun disabledOrMismatchedSourceNeverHitsBackendAndRecordsRemainIntact() {
        val p = manifest()
        val backend = FixtureBackend()
        val router = SourceDispatcher(backend)
        val book = router.search(p, "合成", 1).single()
        val disabled = p.copy(active = false)
        assertTrue(runCatching { router.catalog(disabled, book) }.isFailure)
        assertTrue(runCatching { router.catalog(p, book.copy(sid = "another-source")) }.isFailure)
        assertEquals(1, backend.calls)
        // Explicit debugger override is temporary, never a persisted enable.
        assertEquals(book, router.search(disabled, "合成", 1, allowDisabled = true).single())
        assertFalse(disabled.active)
        assertEquals(book.sid, disabled.id)
    }

    @Test fun mockAccountProvesFreeAndLockedAreSeparateStates() {
        val p = manifest()
        val backend = FixtureBackend()
        val router = SourceDispatcher(backend)
        val book = router.search(p, "合成", 1).single()
        assertEquals(SourceAccountStatus.SignedOut, router.accountStatus(p))
        assertEquals(backend.fixturePages, router.pages(p, book, backend.free))
        assertEquals(SourcePageResult.AccountRequired, router.read(p, book, backend.accountFree))
        assertEquals(SourcePageResult.Locked, router.read(p, book, backend.paid))
        backend.signIn(p)
        assertEquals(SourceAccountStatus.SignedIn, router.accountStatus(p))
        assertEquals(backend.fixturePages, router.pages(p, book, backend.accountFree))
        val denied = runCatching { router.pages(p, book, backend.paid) }.exceptionOrNull()
        assertTrue(denied is SourceAccessException)
        assertEquals(SourcePageResult.Locked, (denied as SourceAccessException).state)
        backend.signOut(p)
        assertEquals(SourcePageResult.AccountRequired, router.read(p, book, backend.accountFree))
    }
}
