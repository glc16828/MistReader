package cn.mist.reader

import java.util.Locale
import java.util.concurrent.CancellationException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

/**
 * Narrow public literal DOM projection, not a JavaScript runtime or browser.
 *
 * Recognises only a full sequence of literal IMG declarations, attribute
 * assignments and appendChild calls into pre-existing empty visible containers.
 * No expression, arbitrary statement, source-supplied code, host object,
 * network, account state or browser API is executed. Unknown syntax fails the
 * entire chapter, so a partial interpretation cannot be advertised as readable.
 *
 * This is intentionally much narrower than a browser runtime. The hydration
 * mode added in 4.9 extracts strict, already public JSON data without running
 * code. A general "dom" browser render mode remains unsupported.
 */
internal const val LITERAL_DOM_MODE = "literalDom"
internal const val LITERAL_DOM_INPUT_LIMIT = 160_000
private val domMissingMarkers = setOf("", "\"\"", "''", "#", "-")

internal fun isLiteralDom(p: Provider): Boolean = p["rulePageRender"].trim() == LITERAL_DOM_MODE

internal fun isPublicDomProjection(p: Provider): Boolean =
    p["rulePageRender"].trim() in setOf(LITERAL_DOM_MODE, HYDRATION_DOM_MODE)

internal fun literalDomRuleIssue(p: Provider): String? {
    val mode = p["rulePageRender"].trim()
    if (mode != HYDRATION_DOM_MODE && hydrationDeclarationKeys.any { p[it].isNotBlank() })
        return "公开 JSON 装载字段必须显式使用 hydrationDom 模式"
    if (mode in domMissingMarkers) return null
    if (!isPublicDomProjection(p)) return "此版本不执行网页脚本；仅支持公开字面 DOM 或严格 JSON 装载"
    val origin = p.host.toHttpUrlOrNull()
    if (origin?.isHttps != true || origin.query != null || origin.fragment != null)
        return "公开 DOM 投影仅支持无参数公网 HTTPS 图源"
    if (p["ruleImageResolve"].trim() !in domMissingMarkers ||
        p["ruleContentNextUrl"].trim() !in domMissingMarkers ||
        p["ruleContentRequestSteps"].trim() !in domMissingMarkers ||
        p["ruleContentPaging"].trim() !in domMissingMarkers)
        return "公开 DOM 投影仅支持单个直接章节，不支持组合后续请求或中间画页"
    return if (mode == HYDRATION_DOM_MODE) hydrationDomRuleIssue(p) else null
}

private object LiteralDomLimits {
    const val INPUT_BYTES = LITERAL_DOM_INPUT_LIMIT
    const val NODES = 8_000
    const val DEPTH = 96
    const val SCRIPT_BYTES = 24_000
    const val SCRIPTS = 8
    const val STATEMENTS = 384
    const val IMAGES = 96
}

// This is a declaration/response incompatibility, not a transient transport
// error. Do not cause a redundant network retry on an unsupported document.
private fun domFail(reason: String): Nothing = throw IllegalStateException("公开字面 DOM：$reason")

internal val publicProjectionForbiddenNotice = Regex(
    "(?i)禁止.{0,24}(?:下[载載]|下載)|不得.{0,16}(?:下[载載]|下載)|no downloads?|downloading (?:is )?(?:prohibited|forbidden)|" +
        "验证码|驗證碼|访问验证|captcha|verify (?:you are|that you are) human|仅提供预览|本章(?:节)?仅供试读|this (?:chapter|episode) is preview.only|" +
        "登录后(?:阅读|观看|继续)|登入後(?:閱讀|觀看|繼續)|请先登录|請先登入|会员专享|會員專享|vip专享|vip專享|please log in|login required|subscriber.only"
)

internal fun checkPublicProjectionNotices(doc: Document) {
    detectSourcePageRestriction(doc)?.let { throw SourceAccessException(it) }
    if (publicProjectionForbiddenNotice.containsMatchIn(doc.body().text().take(LiteralDomLimits.INPUT_BYTES)))
        domFail("网站明确提示访问验证、预览或禁止下载，不支持投影")
}

internal fun checkLiteralDomAddress(origin: String, address: String): String {
    val safe = samePublicPipelineUrl(origin, address)?.toHttpUrlOrNull()
        ?: domFail("仅支持同源公开 HTTPS 章节")
    if (safe.query != null || safe.fragment != null) domFail("仅支持无账户或签名参数的章节地址")
    return safe.toString()
}

/** Literal projection cannot prove that an HTTP policy permits inline DOM,
 * and must never turn a download/challenge response into ordinary reading. */
internal fun checkLiteralDomResponse(
    contentType: String?, hasCsp: Boolean, hasChallenge: Boolean,
    disposition: String? = null,
) {
    if (contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT) !in
        setOf("text/html", "application/xhtml+xml") || hasCsp || hasChallenge ||
        disposition?.substringBefore(';')?.trim()?.equals("attachment", ignoreCase = true) == true)
        domFail("响应不是普通公开 HTML 或含网页访问/脚本限制")
}

private val imageExtension = setOf("png", "jpeg", "jpg", "gif", "webp", "avif", "bmp", "heic", "heif")

internal fun publicProjectionImageAddress(address: String, raw: String): String {
    // Permit only the explicitly supplied ordinary same-origin HTTPS image
    // references. No token-bearing URLs, inferred endpoints or URL generators.
    if (raw.length !in 1..2048 || raw.any { it.isISOControl() || it.isWhitespace() } ||
        raw.contains('\\') || raw.startsWith("#"))
        domFail("图片字面地址无效")
    val url = samePublicPipelineUrl(address, raw)?.toHttpUrlOrNull()
        ?: domFail("图片须为同源公开 HTTPS 地址")
    if (url.query != null || url.fragment != null ||
        url.encodedPath.substringAfterLast('.', "").lowercase(Locale.ROOT) !in imageExtension)
        domFail("图片须为无参数的普通图片地址")
    return url.toString()
}

private fun invisible(el: Element): Boolean =
    el.normalName() in setOf("template", "noscript", "head", "script", "aside", "header", "footer", "nav",
        "details", "dialog", "select", "textarea", "button", "option", "optgroup", "svg", "math", "canvas", "picture") ||
        el.hasAttr("hidden") || el.attr("aria-hidden").equals("true", ignoreCase = true)

/**
 * Exact recogniser, not tokenizing or interpreting general JavaScript.
 * Statements must be separated by explicit semicolons; strings have no
 * escapes, interpolation or multiline syntax. Valid fragments embedded in
 * any unknown surrounding code are deliberately rejected, never extracted.
 */
private class AppendLiteralImages(
    private val code: String,
    private val doc: Document,
    private val script: Element,
    private val address: String,
    private val documentOrder: Map<Element, Int>,
    private val globalNames: MutableSet<String>,
    private val generated: MutableList<Element>,
    private val appendTargets: MutableSet<Element>,
    private val remainingStatements: () -> Unit,
) {
    private var offset = 0
    private val declarations = linkedMapOf<String, Element>()
    private val reservedNames = setOf("document", "window", "globalThis", "this", "let", "var", "const",
        "undefined", "null", "true", "false", "eval", "Function", "location", "navigator", "arguments",
        "await", "break", "case", "catch", "class", "continue", "debugger", "default", "delete", "do",
        "else", "enum", "export", "extends", "finally", "for", "function", "if", "implements", "import",
        "in", "instanceof", "interface", "new", "package", "private", "protected", "public", "return",
        "static", "super", "switch", "throw", "try", "typeof", "void", "while", "with", "yield")
    private val appended = hashSetOf<String>()

    private fun whitespace() {
        while (offset < code.length && code[offset] in " \r\n\t") offset++
    }

    private fun unknown(): Nothing = domFail("含非白名单 DOM 字面语句，未执行任何脚本")
    private fun identifierStart(c: Char): Boolean = c in 'a'..'z' || c in 'A'..'Z' || c == '_'
    private fun identifierPart(c: Char): Boolean = identifierStart(c) || c in '0'..'9'
    private fun identifier(): String {
        whitespace()
        val start = offset
        if (offset >= code.length || !identifierStart(code[offset])) unknown()
        offset++
        while (offset < code.length && identifierPart(code[offset])) offset++
        if (offset - start > 32) unknown()
        return code.substring(start, offset)
    }

    private fun word(expected: String) {
        if (identifier() != expected) unknown()
    }

    private fun punctuation(expected: Char) {
        whitespace()
        if (offset >= code.length || code[offset] != expected) unknown()
        offset++
    }

    private fun stringLiteral(): String {
        whitespace()
        if (offset >= code.length || code[offset].code !in setOf(39, 34)) unknown()
        val quote = code[offset++]
        val start = offset
        while (offset < code.length && code[offset] != quote) {
            if (code[offset] == '\\' || code[offset].isISOControl() || offset - start >= 2048) unknown()
            offset++
        }
        if (offset == code.length) unknown()
        return code.substring(start, offset++)
    }

    private fun declaration() {
        val name = identifier()
        if (name in reservedNames ||
            !globalNames.add(name) || globalNames.size > LiteralDomLimits.IMAGES) unknown()
        punctuation('=')
        word("document")
        punctuation('.')
        word("createElement")
        punctuation('(')
        if (stringLiteral() != "img") unknown()
        punctuation(')')
        punctuation(';')
        declarations[name] = Element("img")
    }

    private fun setAttribute(name: String, attr: String, value: String) {
        val image = declarations[name] ?: unknown()
        if (name in appended || image.hasAttr(attr)) unknown()
        when (attr) {
            "src" -> image.attr("src", publicProjectionImageAddress(address, value))
            "alt", "title" -> {
                if (value.length > 256 || value.any { it == '<' || it == '>' }) unknown()
                image.attr(attr, value)
            }
            "class" -> {
                if (value.length !in 1..128 || value.any {
                    !identifierPart(it) && it != '-' && it != ' '
                }) unknown()
                image.attr("class", value)
            }
            "width", "height" -> {
                val dimension = value.toIntOrNull() ?: unknown()
                if (dimension !in 1..16000 || value != dimension.toString()) unknown()
                image.attr(attr, value)
            }
            else -> unknown()
        }
    }

    private fun assignment(name: String) {
        punctuation('.')
        val property = identifier()
        if (property == "setAttribute") {
            punctuation('(')
            val attribute = stringLiteral()
            punctuation(',')
            val value = stringLiteral()
            punctuation(')')
            punctuation(';')
            setAttribute(name, attribute, value)
        } else {
            punctuation('=')
            val value = stringLiteral()
            punctuation(';')
            val attr = if (property == "className") "class" else property
            setAttribute(name, attr, value)
        }
    }

    private fun appendImage() {
        punctuation('.')
        word("getElementById")
        punctuation('(')
        val id = stringLiteral()
        punctuation(')')
        punctuation('.')
        word("appendChild")
        punctuation('(')
        val name = identifier()
        punctuation(')')
        punctuation(';')
        if (id.length !in 1..100 || id.any { !identifierPart(it) && it !in "-:" }) unknown()
        val hits = doc.allElements.toList().filter { it.id() == id }
        if (hits.size != 1) domFail("DOM 目标不存在或不唯一")
        val target = hits.single()
        // Only ordinary containers already present when the site's inline
        // script appears. No replacing an authorization notice or hidden UI.
        if (target.normalName() !in setOf("div", "section", "article", "main", "figure") ||
            invisible(target) || target.parents().any(::invisible) ||
            (documentOrder[target] ?: Int.MAX_VALUE) >= (documentOrder[script] ?: -1))
            domFail("DOM 目标必须为先于字面语句出现的可见容器")
        if (target !in appendTargets) {
            if (target.childrenSize() != 0 || target.text().isNotBlank())
                domFail("DOM 目标不是空容器，拒绝覆盖或遗漏原始内容")
            appendTargets += target
        }
        val image = declarations[name] ?: unknown()
        if (!image.hasAttr("src") || !appended.add(name) || generated.size >= LiteralDomLimits.IMAGES)
            domFail("图片声明未完成、重复或数量超限")
        target.appendChild(image)
        generated += image
    }

    fun project() {
        while (true) {
            whitespace()
            if (offset >= code.length) break
            if (Thread.currentThread().isInterrupted) throw CancellationException("字面 DOM 投影已取消")
            remainingStatements()
            when (val first = identifier()) {
                "const", "let", "var" -> declaration()
                "document" -> appendImage()
                else -> assignment(first)
            }
        }
        if (declarations.keys != appended) domFail("存在未添加到可见容器的图片声明")
    }
}

private fun checkProjectionDocumentBounds(original: Document) {
    val originalElements = original.allElements.toList()
    if (originalElements.size > LiteralDomLimits.NODES) domFail("章节响应节点超限")
    // Check depth before serialization; pretty-printing very deep HTML can
    // otherwise amplify a small response quadratically with indentation.
    for (element in originalElements) {
        if (Thread.currentThread().isInterrupted) throw CancellationException("字面 DOM 投影已取消")
        var parent = element.parent()
        var depth = 0
        while (parent != null) {
            if (++depth > LiteralDomLimits.DEPTH) domFail("章节响应嵌套超限")
            parent = parent.parent()
        }
    }
    if (original.outerHtml().toByteArray(Charsets.UTF_8).size > LiteralDomLimits.INPUT_BYTES)
        domFail("章节响应尺寸超限")
}

/**
 * The exact extraction entry point used from Network.pages.
 * Input is an already fetched public document; this function performs no I/O.
 * Reference output must equal all generated IMG nodes in document order.
 */
internal fun selectLiteralDomPageValues(
    p: Provider,
    node: Any,
    pageAddress: String,
    vars: Map<String, String> = emptyMap(),
): List<Any> {
    literalDomRuleIssue(p)?.let(::domFail)
    if (!isPublicDomProjection(p)) domFail("未指定公开投影模式")
    val base = checkLiteralDomAddress(p.host, pageAddress)
    val original = node as? Document ?: domFail("章节响应不是 HTML")
    checkProjectionDocumentBounds(original)
    checkPublicProjectionNotices(original)
    if (!isLiteralDom(p)) return selectHydrationDomPageValues(p, original, base)

    val doc = original.clone()
    val elements = doc.allElements.toList()
    // CSS and other state can change what a browser actually displays. Since
    // projection does not evaluate styles or events, reject rather than guess.
    if (doc.select("style, link, [style], iframe, frame, object, embed, form, input, textarea, base, meta[http-equiv]").isNotEmpty() ||
        elements.any { e -> e.attributes().any { it.key.startsWith("on", ignoreCase = true) } })
        domFail("网页包含样式、事件、表单或外部文档依赖，未执行动态逻辑")

    val order = elements.withIndex().associate { it.value to it.index }
    val scripts = doc.select("script").toList()
    if (scripts.size !in 1..LiteralDomLimits.SCRIPTS)
        domFail("没有字面 DOM 声明或脚本数量超限")
    val generated = mutableListOf<Element>()
    val names = mutableSetOf<String>()
    val targets = mutableSetOf<Element>()
    var statements = 0
    for (script in scripts) {
        if (Thread.currentThread().isInterrupted) throw CancellationException("字面 DOM 投影已取消")
        val type = script.attr("type").trim().lowercase(Locale.ROOT)
        if (script.hasAttr("src") || script.attributes().any { it.key != "type" && it.key != "id" } ||
            script.parents().any { invisible(it) && it.normalName() != "head" })
            domFail("网页含外部、配置型或不可见脚本")
        if (type in setOf("application/json", "application/ld+json")) continue
        if (type !in setOf("", "text/javascript", "application/javascript"))
            domFail("网页含不支持的脚本类型")
        val code = script.data()
        if (code.toByteArray(Charsets.UTF_8).size > LiteralDomLimits.SCRIPT_BYTES)
            domFail("单个字面声明超限")
        AppendLiteralImages(code, doc, script, base, order, names, generated, targets) {
            if (++statements > LiteralDomLimits.STATEMENTS) domFail("字面语句数量超限")
        }.project()
    }
    if (generated.isEmpty()) domFail("未发现完整公开字面图片声明")
    // No script or hidden/template content is returned to the rule evaluator.
    doc.select("script, head, template, noscript, [hidden], [aria-hidden=true]").remove()
    checkPublicProjectionNotices(doc)
    val generatedSet = generated.toSet()
    val expected = doc.select("img[src]").toList().filter { it in generatedSet }.map { it.attr("src") }
    if (expected.size != generated.size) domFail("字面图片不可见或缺失")
    val selected = Rules.values(doc, p["ruleBookContent"], false, vars, base)
        .map { publicProjectionImageAddress(base, it.toString()) }
    if (selected != expected) domFail("画页选择器没有按 DOM 顺序覆盖全部投影图片")
    return selected
}
