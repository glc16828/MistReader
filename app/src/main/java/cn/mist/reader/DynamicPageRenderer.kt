package cn.mist.reader

import java.io.IOException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup

/**
 * An explicitly declared native source may request a snapshot of a public
 * chapter's self-contained rendered DOM. This is deliberately not a script
 * engine for source rules; it does not expose browser objects or arbitrary
 * code, network requests, or account sessions to a rule.
 *
 * The Android implementation is an optional worker isolated by the OS
 * (including denial of INTERNET permission). If unavailable or unable to
 * render a document, fail rather than falling back to unsafe WebView access.
 */
internal object DynamicPageRenderer {
    internal const val LIMIT = 160_000
    internal const val SYNTHETIC_ORIGIN = "https://mist-render.invalid/"
    @Volatile private var callback: ((String, String) -> String)? = null

    fun install(renderer: (String, String) -> String) {
        callback = renderer
    }

    fun render(html: String, pageUrl: String): String {
        checkInput(html, pageUrl)
        val worker = callback ?: throw IOException("此设备未启用隔离网页渲染")
        val snapshot = worker(html, pageUrl)
        return safeSnapshot(snapshot, pageUrl)
    }

    private fun hasDownloadNotice(text: String): Boolean =
        Regex("(?i)禁止.{0,24}(?:下[载載]|下載)|不得.{0,16}(?:下[载載]|下載)|(?:no downloads?|downloading (?:is )?(?:prohibited|forbidden))")
            .containsMatchIn(text.take(LIMIT))

    private fun validateBase(pageUrl: String) {
        val base = pageUrl.toHttpUrlOrNull() ?: throw IOException("网页渲染地址无效")
        if (!base.isHttps || base.username.isNotEmpty() || base.password.isNotEmpty() ||
            base.query != null || base.fragment != null ||
            publicSourceWebsite(Provider(mapOf("bookSourceUrl" to pageUrl))) == null)
            throw IOException("网页渲染仅支持无账户参数的公网 HTTPS 章节")
    }

    internal fun checkInput(html: String, pageUrl: String) {
        validateBase(pageUrl)
        if (html.isBlank() || html.toByteArray(Charsets.UTF_8).size > LIMIT) throw IOException("网页渲染输入超限")
        val doc = Jsoup.parse(html)
        if (hasDownloadNotice(doc.body().text())) throw IOException("网站明示禁止下载，不支持网页提取")
        // External dependencies, imports and network-dependent pages are intentionally
        // unavailable here. Do not silently strip dependencies then mark a preview green.
        if (doc.select("script[src], script[type=module]").isNotEmpty())
            throw IOException("网页需要外部脚本，离线渲染暂不支持")
        if (doc.select("script").any { script ->
                val code = script.data()
                code.contains("function(p,a,c,k", true) || code.contains("eval(function", true)
            }) throw IOException("网页包含专用压缩脚本，离线渲染暂不支持")
    }

    /** Keep all site code inside the offline document, never inject rule-supplied JS.
     * Add a restrictive CSP without deleting any existing site CSP. */
    internal fun offlineDocument(html: String): String {
        if (html.toByteArray(Charsets.UTF_8).size > LIMIT) throw IOException("网页渲染输入超限")
        val doc = Jsoup.parse(html)
        doc.select("base,iframe,frame,object,embed,link,meta[http-equiv=refresh]").remove()
        doc.head().prependElement("meta")
            .attr("http-equiv", "Content-Security-Policy")
            .attr("content", "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src data:; connect-src 'none'; frame-src 'none'; child-src 'none'; worker-src 'none'; object-src 'none'; media-src 'none'; form-action 'none'; base-uri 'none'")
        return doc.outerHtml().also {
            if (it.toByteArray(Charsets.UTF_8).size > LIMIT) throw IOException("离线网页超限")
        }
    }

    /**
     * The WebView snapshot deliberately omits executable and hidden nodes. Apply
     * an independent allow-list here in case page code tampers with its own DOM.
     * Preserve only semantic structure and ordinary visible link/image references.
     */
    internal fun safeSnapshot(snapshot: String, pageUrl: String): String {
        validateBase(pageUrl)
        if (snapshot.isBlank() || snapshot.toByteArray(Charsets.UTF_8).size > LIMIT) throw IOException("网页渲染结果超限")
        val doc = Jsoup.parse(snapshot)
        doc.select("head,script,style,meta,link,base,iframe,frame,object,embed,template,noscript,input,textarea,[hidden],[aria-hidden=true]").remove()
        doc.allElements.toList().filter { element ->
            val style = element.attr("style").replace(Regex("\\s+"), "").lowercase()
            style.contains("display:none") || style.contains("visibility:hidden") || style.contains("visibility:collapse")
        }.forEach { it.remove() }
        if (hasDownloadNotice(doc.body().text())) throw IOException("网站明示禁止下载，不支持网页提取")
        val keep = setOf("id", "class", "title", "alt", "role", "src", "href", "width", "height")
        val nodes = doc.allElements
        if (nodes.size > 8_000) throw IOException("网页渲染节点超限")
        for (element in nodes) {
            for (attribute in element.attributes().asList().toList()) {
                val name = attribute.key.lowercase()
                val value = attribute.value
                if (name !in keep || value.length > 2048 ||
                    (name == "src" && element.normalName() != "img") ||
                    (name == "href" && element.normalName() != "a")) {
                    element.removeAttr(attribute.key)
                    continue
                }
                if (name == "src" || name == "href") {
                    val safe = absolute(pageUrl, value).toHttpUrlOrNull()
                    if (safe == null || !safe.isHttps ||
                        safe.host == "mist-render.invalid" || safe.query != null || safe.fragment != null)
                        element.removeAttr(attribute.key)
                }
            }
        }
        return doc.outerHtml()
    }
}
