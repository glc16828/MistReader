package cn.mist.reader

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.StringReader
import java.util.Locale
import java.util.concurrent.CancellationException
import org.jsoup.nodes.Document

/**
 * Strict JSON hydration data from an ordinary public HTML response, NOT a
 * JavaScript engine. Publisher-provided state must explicitly identify the
 * selected chapter as free/public. No script is run, no hidden API is guessed,
 * and no response data is retained beyond the extraction.
 */
internal const val HYDRATION_DOM_MODE = "hydrationDom"
internal val hydrationDeclarationKeys = setOf("ruleHydrationScript", "ruleHydrationBinding", "ruleHydrationArray")

private const val MAX_HYDRATION_BYTES = 96_000
private const val MAX_HYDRATION_NODES = 10_000
private const val MAX_HYDRATION_DEPTH = 32
private const val MAX_HYDRATION_IMAGES = 96
private val scriptIdSyntax = Regex("[A-Za-z_][A-Za-z0-9_:-]{0,79}")
private val bindingSyntax = Regex("window\\.[A-Za-z_][A-Za-z0-9_]{0,79}")
private val pathKey = Regex("[A-Za-z_][A-Za-z0-9_-]{0,79}")
private val directPathPart = Regex("""\.([A-Za-z_][A-Za-z0-9_-]{0,79})|\[([0-9]{1,4})\]|\[['"]([A-Za-z_][A-Za-z0-9_-]{0,79})['"]\]""")

private fun hydrationFail(reason: String): Nothing =
    throw IllegalStateException("公开 JSON 装载：$reason")

private fun checkCancelled() {
    if (Thread.currentThread().isInterrupted) throw CancellationException("公开 JSON 装载已取消")
}

/** A single direct path: no wildcard, recursive descent, predicates, slices,
 * variables, transformations or string interpolation. The exact original
 * array, not a JSONPath projection that can silently skip elements, is checked. */
private sealed interface HydrationPathPart {
    data class Field(val key: String) : HydrationPathPart
    data class Index(val index: Int) : HydrationPathPart
}

private fun directHydrationPath(raw: String): List<HydrationPathPart> {
    require(raw.length in 1..512 && raw.startsWith('$')) { "仅接受以 $ 开头的直接 JSON 路径" }
    val result = mutableListOf<HydrationPathPart>()
    var offset = 1
    while (offset < raw.length) {
        val match = directPathPart.find(raw, offset)?.takeIf { it.range.first == offset }
            ?: error("JSON 装载路径不支持通配、过滤及计算")
        val token = match.value
        val part = if (match.groupValues[2].isNotEmpty()) {
            val index = match.groupValues[2].toInt()
            require(index in 0..999 && match.groupValues[2] == index.toString()) { "JSON 装载索引无效" }
            HydrationPathPart.Index(index)
        } else {
            // Bracket-quoted field names must use matching quote characters.
            require(token.startsWith('.') || token[1] == token[token.length - 2]) { "JSON 装载属性引号不匹配" }
            val key = match.groupValues[1].ifEmpty { match.groupValues[3] }
            require(pathKey.matches(key) && !sensitivePipelineKey(key) &&
                key !in setOf("__proto__", "constructor", "prototype")) { "JSON 装载路径不能引用凭据或特殊属性" }
            HydrationPathPart.Field(key)
        }
        result += part
        require(result.size <= 16) { "JSON 装载路径过深" }
        offset = match.range.last + 1
    }
    return result
}

private data class HydrationRule(
    val scriptId: String,
    val binding: String,
    val arrayPath: List<HydrationPathPart>,
    val imagePath: List<HydrationPathPart>,
)

private fun hydrationRule(p: Provider): HydrationRule {
    val scriptId = p["ruleHydrationScript"].trim()
    val binding = p["ruleHydrationBinding"].trim()
    require(scriptId.isEmpty() && binding.isNotEmpty() || scriptIdSyntax.matches(scriptId)) {
        "需要明确的 script id 或唯一固定装载绑定"
    }
    require(binding.isEmpty() || bindingSyntax.matches(binding)) { "装载绑定只能是固定 window.属性名" }
    if (binding.isNotEmpty()) {
        require(!sensitivePipelineKey(binding.substringAfter('.')) &&
            binding.substringAfter('.') !in setOf("__proto__", "constructor", "prototype")) { "装载绑定不能引用凭据或特殊属性" }
    }
    val array = directHydrationPath(p["ruleHydrationArray"].trim())
    require(array.lastOrNull() is HydrationPathPart.Field) { "图片数组必须是明确对象字段" }
    val image = directHydrationPath(p["ruleBookContent"].trim())
    return HydrationRule(scriptId, binding, array, image)
}

internal fun hydrationDomRuleIssue(p: Provider): String? =
    try { hydrationRule(p); null } catch (e: Exception) { "公开 JSON 装载规则：${e.message ?: "声明无效"}" }

/** Strict JSON parse with duplicate-key rejection; the last of two conflicting
 * access flags must never override the first. Bounds are enforced while parsing
 * instead of relying on a permissive JSON tree parser or truncating data. */
private fun strictHydrationObject(raw: String): JsonObject {
    if (raw.toByteArray(Charsets.UTF_8).size !in 2..MAX_HYDRATION_BYTES)
        hydrationFail("数据块超限")
    val result = try {
        JsonReader(StringReader(raw)).use { reader ->
            reader.strictness = Strictness.STRICT
            var count = 0
            fun read(depth: Int): JsonElement {
                checkCancelled()
                require(++count <= MAX_HYDRATION_NODES && depth <= MAX_HYDRATION_DEPTH)
                return when (reader.peek()) {
                    JsonToken.BEGIN_OBJECT -> JsonObject().apply {
                        reader.beginObject()
                        while (reader.hasNext()) {
                            val key = reader.nextName()
                            require(key.length in 1..256 && !has(key))
                            add(key, read(depth + 1))
                        }
                        reader.endObject()
                    }
                    JsonToken.BEGIN_ARRAY -> JsonArray().apply {
                        reader.beginArray()
                        while (reader.hasNext()) add(read(depth + 1))
                        reader.endArray()
                    }
                    JsonToken.STRING -> JsonPrimitive(reader.nextString().also { require(it.length <= 32_768) })
                    JsonToken.NUMBER -> JsonPrimitive(reader.nextString().also { require(it.length <= 64) }.toBigDecimal())
                    JsonToken.BOOLEAN -> JsonPrimitive(reader.nextBoolean())
                    JsonToken.NULL -> { reader.nextNull(); JsonNull.INSTANCE }
                    else -> error("invalid JSON")
                }
            }
            val node = read(0)
            require(reader.peek() == JsonToken.END_DOCUMENT && node.isJsonObject)
            node.asJsonObject
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // Never put raw page data, access fields, or server text in diagnostics.
        hydrationFail("需要完整且无重复键的严格 JSON 对象（不执行任何脚本）")
    }
    return result
}

private val grantFlags = setOf("free", "isfree", "ispublic", "freetoread",
    "public", "publiclyreadable")
private val readabilityFlags = setOf("canread", "canview", "readable", "available", "isreadable")
private val paymentFlags = setOf("paid", "ispaid", "payrequired", "requirespayment", "needpay",
    "requirespurchase", "needpurchase", "ispay", "vip", "isvip", "viponly", "onlyvip",
    "memberonly", "membersonly", "subscribersonly", "requiressubscription",
    "locked", "islocked", "needunlock", "requireunlock", "requiresunlock", "preview", "ispreview",
    "previewonly", "ispreviewonly", "trialonly", "istrial")
private val accountFlags = setOf("requireslogin", "requirelogin", "needlogin", "loginrequired",
    "requiresauthentication", "authrequired", "requiresauth", "accountrequired")
private val accessFields = setOf("access", "accessstate", "readaccess", "visibility", "chapteraccess")
private val accessGrantValues = setOf("free", "public")
private val accessAllowedValues = accessGrantValues + setOf("unlocked", "readable")
private val noticeFields = setOf("message", "msg", "error", "errormessage", "notice", "chapternotice")
private val countFields = setOf("pagecount", "imagecount", "totalpages", "totalimages")
private fun normalizedFlag(name: String) = name.lowercase(Locale.ROOT).filter(Char::isLetterOrDigit)

private fun flagBoolean(value: JsonElement): Boolean? =
    value.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean

/** Test explicit access markers only; never search hidden endpoints or work
 * around authorization. A known flag with ambiguous/non-boolean value is not
 * accepted. Only a positive public/free grant adjacent to the chosen array is
 * sufficient; "canRead=true" alone may describe a credentialed account. */
private fun checkAccessObject(obj: JsonObject): Boolean {
    detectSourcePageRestriction(obj)?.let { throw SourceAccessException(it) }
    var directGrant = false
    val recognized = mutableSetOf<String>()
    for ((rawKey, value) in obj.entrySet()) {
        checkCancelled()
        val key = normalizedFlag(rawKey)
        if (key in grantFlags || key in readabilityFlags || key in paymentFlags ||
            key in accountFlags || key in accessFields || key in noticeFields || key in countFields) {
            if (!recognized.add(key)) hydrationFail("访问或画页字段存在歧义")
        }
        when (key) {
            in grantFlags -> {
                if (flagBoolean(value) != true) throw SourceAccessException(SourcePageResult.Locked)
                directGrant = true
            }
            in readabilityFlags -> if (flagBoolean(value) != true) throw SourceAccessException(SourcePageResult.Locked)
            in paymentFlags -> if (flagBoolean(value) != false) throw SourceAccessException(SourcePageResult.Locked)
            in accountFlags -> if (flagBoolean(value) != false) throw SourceAccessException(SourcePageResult.AccountRequired)
            in accessFields -> {
                val state = value.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
                    ?.asString?.trim()?.lowercase(Locale.ROOT)
                if (state !in accessAllowedValues) throw SourceAccessException(
                    if (state in setOf("login", "loginrequired", "accountrequired")) SourcePageResult.AccountRequired else SourcePageResult.Locked)
                if (state in accessGrantValues) directGrant = true
            }
            in noticeFields -> {
                val notice = value.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
                if (notice != null) {
                    detectSourcePageRestriction(JsonObject().apply { addProperty("notice",notice) })
                        ?.let { throw SourceAccessException(it) }
                    if (publicProjectionForbiddenNotice.containsMatchIn(notice))
                        throw SourceAccessException(SourcePageResult.Locked)
                }
            }
        }
        // Refuse data structures carrying live credentials or secrets, even if
        // the requested path would otherwise ignore those fields.
        if (sensitivePipelineKey(rawKey) && !value.isJsonNull &&
            !(value.isJsonPrimitive && value.asJsonPrimitive.isString && value.asString.isBlank()))
            hydrationFail("响应装载内容包含凭据状态，不支持读取")
    }
    return directGrant
}

private fun resolvePath(root: JsonElement, path: List<HydrationPathPart>, inspect: (JsonObject)->Unit = {}): JsonElement {
    var value = root
    for (part in path) {
        checkCancelled()
        if (value.isJsonObject) inspect(value.asJsonObject)
        value = when (part) {
            is HydrationPathPart.Field -> value.takeIf { it.isJsonObject }?.asJsonObject?.get(part.key)
            is HydrationPathPart.Index -> value.takeIf { it.isJsonArray }?.asJsonArray?.let {
                if (part.index < it.size()) it[part.index] else null
            }
        } ?: hydrationFail("声明的直接 JSON 路径不存在")
    }
    return value
}

/** Check everything in the chosen chapter's state, including image-level
 * access flags: an ostensibly free chapter with one locked/preview page does
 * not produce a partial output. Already bounded by strict parser. */
private fun checkChapterState(root: JsonElement) {
    val pending = ArrayDeque<JsonElement>()
    pending.addLast(root)
    while (pending.isNotEmpty()) {
        checkCancelled()
        val node = pending.removeLast()
        when {
            node.isJsonObject -> {
                checkAccessObject(node.asJsonObject)
                for ((_, value) in node.asJsonObject.entrySet()) pending.addLast(value)
            }
            node.isJsonArray -> for (value in node.asJsonArray) pending.addLast(value)
        }
    }
}

internal fun selectHydrationDomPageValues(p: Provider, document: Document, base: String): List<String> {
    val rule = hydrationRule(p)
    // No base override, refresh/HTTP-EQUIV, detached/template content or
    // externally sourced payload. Unrelated script bundles are never run.
    if (document.select("base, meta[http-equiv], iframe, frame, object, embed").isNotEmpty())
        hydrationFail("网页包含地址重写或外部文档，不支持装载")
    val elements = document.allElements.toList()
    // A site may publish its initial-state assignment without an id. In this
    // case the rule must name the exact binding and only an entire inline
    // script starting with that assignment is a candidate. Never search
    // inside functions, loops or other code for a matching fragment.
    val bindingScripts = if (rule.binding.isEmpty()) emptyList() else elements.filter { element ->
        if (element.normalName() != "script") false else {
            val text = element.data().trimStart()
            text.startsWith(rule.binding) && text.substring(rule.binding.length).trimStart().startsWith("=")
        }
    }
    val matches = if (rule.scriptId.isEmpty()) bindingScripts else elements.filter { it.id() == rule.scriptId }
    val script = matches.singleOrNull()?.takeIf { it.normalName() == "script" }
        ?: hydrationFail("声明的 script 不存在或不唯一")
    if (rule.binding.isNotEmpty() && (bindingScripts.size != 1 || bindingScripts.single() !== script))
        hydrationFail("装载绑定不存在或不唯一")
    if (script.attributes().any { it.key !in setOf("id", "type") } ||
        script.parents().any { it.normalName() in setOf("template", "noscript", "textarea", "select") ||
            it.hasAttr("hidden") || it.attr("aria-hidden").equals("true", true) ||
            it.attr("style").lowercase(Locale.ROOT).filterNot(Char::isWhitespace).contains("display:none") })
        hydrationFail("script 不是普通页面中的独立公开数据块")
    val type = script.attr("type").trim().lowercase(Locale.ROOT)
    val raw = script.data()
    if (raw.toByteArray(Charsets.UTF_8).size !in 2..MAX_HYDRATION_BYTES)
        hydrationFail("数据块超限")
    val payload = if (rule.binding.isEmpty()) {
        if (type !in setOf("application/json", "application/ld+json"))
            hydrationFail("需要 type=application/json 的数据块或明确的字面装载绑定")
        raw
    } else {
        if (type !in setOf("", "text/javascript", "application/javascript"))
            hydrationFail("装载绑定的 script 类型不支持")
        // Recognize EXACTLY one complete assignment. No JS parse or eval;
        // trailing statements/comments, JSON.parse, strings with escapes in
        // the binding, concatenation, computed keys and expressions all fail.
        val trimmed = raw.trim()
        if (!trimmed.startsWith(rule.binding) || !trimmed.endsWith(';'))
            hydrationFail("需要完整固定绑定的 JSON 赋值")
        val remainder = trimmed.substring(rule.binding.length).trimStart()
        if (remainder.length < 3 || !remainder.startsWith("=")) hydrationFail("装载绑定不是固定赋值")
        remainder.substring(1, remainder.length - 1).trim()
    }
    val root = strictHydrationObject(payload)
    val owner = resolvePath(root, rule.arrayPath.dropLast(1)) { checkAccessObject(it) }
        .takeIf { it.isJsonObject }?.asJsonObject ?: hydrationFail("画页数组必须属于明确对象")
    if (!checkAccessObject(owner)) hydrationFail("画页数组所属章节未明确声明免费或公开")
    // Verify nested chapter access before exposing even one picture reference.
    checkChapterState(owner)
    val arrayKey = (rule.arrayPath.last() as HydrationPathPart.Field).key
    val array = owner.get(arrayKey)?.takeIf { it.isJsonArray }?.asJsonArray
        ?: hydrationFail("声明的画页字段不是数组")
    if (array.size() !in 1..MAX_HYDRATION_IMAGES) hydrationFail("画页数组为空或数量超限")
    for ((key, value) in owner.entrySet()) if (normalizedFlag(key) in countFields) {
        if (!value.isJsonPrimitive || !value.asJsonPrimitive.isNumber ||
            value.asBigDecimal.compareTo(array.size().toBigDecimal()) != 0) hydrationFail("页面声明数量与公开画页数组不一致")
    }
    val references = array.map { value ->
        checkCancelled()
        val item = resolvePath(value, rule.imagePath)
        if (!item.isJsonPrimitive || !item.asJsonPrimitive.isString)
            hydrationFail("数组中存在未解析的图片字段，拒绝部分画页")
        publicProjectionImageAddress(base, item.asString)
    }
    if (references.distinct().size != references.size) hydrationFail("存在重复画页地址，完整性待确认")
    return references
}
