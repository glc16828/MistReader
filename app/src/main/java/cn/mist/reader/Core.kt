package cn.mist.reader

import com.google.gson.*
import java.io.*
import java.net.*
import java.util.zip.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.*

data class Book(
    val id: String,
    val title: String,
    val source: String = "",
    val cover: String = "",
    val pages: List<String>? = null,
    val sid: String = "",
    val url: String = "",
    val intro: String = "",
    val author: String = "",
    val comicId: String = "",
    val local: Boolean = false,
)

data class Chapter(val name: String, val url: String = "")

data class Spot(
    val book: Book,
    val chapter: Chapter,
    val page: Int,
    val total: Int,
    val time: Long = System.currentTimeMillis(),
)

data class Saved(
    val book: Book,
    val chapter: Chapter,
    val folder: String,
    val count: Int,
    val bytes: Long,
    val order: Int,
)

data class Provider(val rules: Map<String, String>, val active: Boolean = false) {
    operator fun get(k: String) = rules[k].orEmpty()

    val name
        get() = this["bookSourceName"]

    val host
        get() = this["bookSourceUrl"]

    val id
        get() = listOf(name, host, this["ruleSearchUrl"]).joinToString("|")

    val usable: Boolean
        get() {
            return keys.all { this[it].isNotBlank() && !unsafe.containsMatchIn(this[it]) } &&
                this["ruleBookContentDecoder"].isBlank() &&
                query("test", 1).isNotEmpty()
        }

    fun query(word: String, page: Int): String {
        val raw =
            clean(this["ruleSearchUrl"])
                .replace(Regex("\\{\\{\\s*(searchKey|searchPage)\\s*}}"), "$1")
        if (raw.contains("{{")) return ""
        return absolute(
            host,
            raw.replace("searchPage", page.toString()).replace("searchKey", encode(word)),
        )
    }

    companion object {
        val keys =
            "ruleSearchUrl ruleSearchList ruleSearchName ruleSearchNoteUrl ruleChapterList ruleContentUrl ruleBookContent"
                .split(" ")
        val unsafe =
            Regex("js:|:_\\w+_|<js|@http|@web|java\\.|@\\{|@\\w+=", RegexOption.IGNORE_CASE)
    }
}

fun parseSources(text: String): List<Provider> {
    val data = JsonParser.parseString(text)
    return (if (data.isJsonArray) data.asJsonArray.toList() else listOf(data))
        .filter { it.isJsonObject }
        .mapNotNull { obj ->
            val fields =
                obj.asJsonObject
                    .entrySet()
                    .filter {
                        it.value.isJsonPrimitive && it.key !in setOf("id", "active", "enable")
                    }
                    .associate { it.key to it.value.asString }
            Provider(fields).takeIf { it.name.isNotBlank() }
        }
        .distinctBy { it.id }
        .also { require(it.isNotEmpty()) { "未识别到图源" } }
}

fun merge(old: List<Provider>, incoming: List<Provider>): List<Provider> {
    val byId = old.associateBy { it.id }.toMutableMap()
    incoming.forEach { byId[it.id] = it.copy(active = byId[it.id]?.active == true && it.usable) }
    return byId.values.toList()
}

fun readLimit(input: InputStream, max: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(16384)
    while (true) {
        val n = input.read(buf)
        if (n < 0) break
        require(out.size() + n <= max) { "内容超过大小限制" }
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

fun unpack(bytes: ByteArray): String {
    val raw = bytes.toString(Charsets.UTF_8).trim().removePrefix("\uFEFF")
    if (raw.startsWith("[") || raw.startsWith("{")) return raw
    val data =
        if (bytes.firstOrNull()?.toInt() in listOf(31, 120)) bytes
        else java.util.Base64.getMimeDecoder().decode(raw)
    val stream = data.inputStream()
    val decoded =
        when (data.firstOrNull()?.toInt()) {
            31 -> GZIPInputStream(stream)
            120 -> InflaterInputStream(stream)
            else -> stream
        }
    return decoded.use { readLimit(it, 24000000) }.toString(Charsets.UTF_8)
}

fun encode(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

fun absolute(base: String, path: String): String {
    if (path.isBlank() || path.startsWith("#")) return ""
    val u = path.toHttpUrlOrNull() ?: base.toHttpUrlOrNull()?.resolve(path) ?: return ""
    return if (u.username.isEmpty() && u.password.isEmpty()) u.toString() else ""
}

private fun clean(rule: String) =
    rule
        .split(Regex("@put:|@js:|@header:|@charset:", RegexOption.IGNORE_CASE), 2)[0]
        .trim()
        .replace(Regex("^@(?:json|xpath|css):", RegexOption.IGNORE_CASE), "")
        .trim()

object Rules {
    fun root(text: String): Any =
        if (text.trimStart().startsWith("{") || text.trimStart().startsWith("["))
            JsonParser.parseString(text)
        else Jsoup.parse(text)

    private fun step(root: Any, path: String, list: Boolean): List<Any> {
        if (path.isBlank()) return emptyList()
        if (path.startsWith("$")) {
            var nodes = listOfNotNull(root as? JsonElement)
            val parts =
                path
                    .removePrefix("$")
                    .replace("..", ".*.")
                    .replace(Regex("""\[['"]([^'"\].]+)['"]\]"""), ".$1")
                    .replace(Regex("""\[([*\d]+)\]"""), ".$1")
                    .split(".")
                    .filter { it.isNotEmpty() }
            for (k in parts) nodes =
                nodes.flatMap { j ->
                    when {
                        j.isJsonArray && k == "*" -> j.asJsonArray.toList()
                        j.isJsonObject && k == "*" -> j.asJsonObject.entrySet().map { it.value }
                        j.isJsonObject -> listOfNotNull(j.asJsonObject.get(k))
                        j.isJsonArray ->
                            listOfNotNull(
                                k.toIntOrNull()
                                    ?.takeIf { it in 0 until j.asJsonArray.size() }
                                    ?.let { j.asJsonArray[it] }
                            )
                        else -> emptyList()
                    }
                }
            return nodes
                .flatMap { if (it.isJsonArray) it.asJsonArray.toList() else listOf(it) }
                .filterNot { it.isJsonNull }
        }
        if (path.contains("{$"))
            return listOf(
                Regex("""\{(\$[^}]+)}""").replace(path) { value(root, it.groupValues[1]) }
            )
        if (root !is Element) return emptyList()
        if (path.startsWith("/") || path.startsWith("./")) {
            val tail = Regex("""/(?:@([\w:-]+)|text\(\))$""").find(path)
            val selector = path.removeSuffix(tail?.value.orEmpty())
            val result =
                root.selectXpath(
                    if (root !is Document && selector.startsWith("//")) ".$selector" else selector
                )
            if (tail == null) return result.toList()
            return result.map {
                if (tail.groupValues[1].isEmpty()) it.text() else it.attr(tail.groupValues[1])
            }
        }
        val parts = path.split("@").filter { it.isNotEmpty() }.toMutableList()
        val attr = if (list) "" else parts.removeAt(parts.lastIndex)
        var nodes = listOf(root)
        for (p in parts) {
            val index = Regex("""\.(-?\d+)$""").find(p)
            val q = p.removeSuffix(index?.value.orEmpty())
            val css =
                when {
                    q.startsWith("class.") -> "." + q.drop(6).trim().replace(Regex("\\s+"), ".")
                    q.startsWith("id.") -> "#" + q.drop(3)
                    else -> q.removePrefix("tag.")
                }
            nodes =
                nodes.flatMap { node ->
                    val matches = node.select(css)
                    val a = matches.filterNot { it === node }.ifEmpty { matches.toList() }
                    val i = index?.groupValues?.get(1)?.toIntOrNull()
                    if (i == null) a else listOfNotNull(a.getOrNull(if (i < 0) a.size + i else i))
                }
        }
        return if (list) nodes
        else nodes.map { if (attr.startsWith("text", true)) it.text() else it.attr(attr) }
    }

    fun values(node: Any, rule: String, list: Boolean = false): List<Any> {
        val r = clean(rule)
        for (branch in r.removePrefix("-").split("||")) {
            val a =
                branch.split("&&").flatMap { p ->
                    runCatching {
                            val at =
                                if (list) -1 else p.indexOf('#', maxOf(1, p.lastIndexOf('@') + 1))
                            val parts = if (at < 0) emptyList() else p.drop(at + 1).split("#")
                            val items = step(node, (if (at < 0) p else p.take(at)).trim(), list)
                            if (list) items
                            else
                                items
                                    .map {
                                        val v =
                                            (if (it is JsonPrimitive) it.asString
                                                else it.toString())
                                                .trim()
                                        if (parts.firstOrNull().isNullOrEmpty()) v
                                        else v.replace(parts[0], parts.getOrNull(1).orEmpty())
                                    }
                                    .filter { it.isNotBlank() }
                        }
                        .getOrDefault(emptyList())
                }
            if (a.isNotEmpty()) return if (r.startsWith("-")) a.asReversed() else a
        }
        return emptyList()
    }

    fun value(n: Any, r: String) = values(n, r).firstOrNull()?.toString().orEmpty()
}

object Network {
    val client =
        OkHttpClient.Builder()
            .dns(
                object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> {
                        val found = Dns.SYSTEM.lookup(hostname)
                        if (
                            found.any { a ->
                                a.isAnyLocalAddress ||
                                    a.isLinkLocalAddress ||
                                    a.isLoopbackAddress ||
                                    a.isSiteLocalAddress ||
                                    a.isMulticastAddress ||
                                    (a.address.size == 16 && (a.address[0].toInt() and 254) == 252)
                            }
                        )
                            throw UnknownHostException("仅支持公网地址")
                        return found
                    }
                }
            )
            .connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
            .callTimeout(25, java.util.concurrent.TimeUnit.SECONDS)
            .addInterceptor { chain ->
                chain.proceed(
                    chain
                        .request()
                        .newBuilder()
                        .header(
                            "User-Agent",
                            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/128.0 Mobile Safari/537.36",
                        )
                        .build()
                )
            }
            .build()

    fun request(url: String, ref: String = ""): Request {
        require(absolute("", url).isNotEmpty()) { "地址无效" }
        return Request.Builder()
            .url(url)
            .apply {
                if (ref.startsWith("http") && ref.all { it.code in 32..126 }) header("Referer", ref)
            }
            .build()
    }

    fun bytes(url: String, ref: String = "", limit: Int = 12000000) =
        client.newCall(request(url, ref)).execute().use {
            require(it.isSuccessful) { "HTTP ${it.code}" }
            readLimit(it.body!!.byteStream(), limit)
        }

    private fun fetch(url: String, ref: String): Pair<Any, String> =
        client.newCall(request(url, ref)).execute().use {
            require(it.isSuccessful) { "HTTP ${it.code}" }
            val cs =
                if (it.header("Content-Type").orEmpty().contains("gb", true)) charset("GB18030")
                else Charsets.UTF_8
            Rules.root(
                readLimit(it.body!!.byteStream(), 12000000).toString(cs).removePrefix("\uFEFF")
            ) to it.request.url.toString()
        }

    private fun picture(base: String, path: String, rule: String): String {
        val u = absolute(base, path)
        if (u.isEmpty()) return ""
        val ref =
            Regex("""referer['"]?\s*:\s*['"]?(https?://[^'",}\s]+)""", RegexOption.IGNORE_CASE)
                .find(rule)
                ?.groupValues
                ?.get(1) ?: base
        return "/img?url=" + encode(u) + "&ref=" + encode(ref)
    }

    fun search(s: Provider, q: String, page: Int): List<Book> {
        val (root, base) = fetch(s.query(q, page), s.host)
        return Rules.values(root, s["ruleSearchList"], true).take(80).mapNotNull { n ->
            val title = Rules.value(n, s["ruleSearchName"])
            val link = absolute(base, Rules.value(n, s["ruleSearchNoteUrl"]))
            if (title.isEmpty() || link.isEmpty()) null
            else
                Book(
                    s.name + "|" + link,
                    title,
                    s.name,
                    picture(base, Rules.value(n, s["ruleSearchCoverUrl"]), s["ruleSearchCoverUrl"]),
                    sid = s.id,
                    url = link,
                    author = Rules.value(n, s["ruleSearchAuthor"]),
                    comicId = Rules.value(n, "$.comic_id"),
                )
        }
    }

    fun catalog(s: Provider, b: Book): Pair<Book, List<Chapter>> {
        val (root, base) = fetch(b.url, s.host)
        val other = absolute(base, Rules.value(root, s["ruleChapterUrl"]))
        val (node, address) = if (other.isNotEmpty()) fetch(other, b.url) else root to base
        val chapters =
            Rules.values(node, s["ruleChapterList"], true).mapIndexedNotNull { i, n ->
                val name = Rules.value(n, s["ruleChapterName"]).ifBlank { "第 ${i+1} 话" }
                val url =
                    absolute(
                        address,
                        Rules.value(n, s["ruleContentUrl"])
                            .replace("@get:{comic_id}", encode(b.comicId)),
                    )
                if (url.isEmpty()) null else Chapter(name, url)
            }
        require(chapters.isNotEmpty()) { "未解析到章节，请检查图源" }
        return b.copy(intro = Rules.value(root, s["ruleIntroduce"]).take(350)) to chapters
    }

    fun pages(s: Provider, b: Book, c: Chapter): List<String> {
        val (node, base) = fetch(c.url, b.url)
        return Rules.values(node, s["ruleBookContent"])
            .map { picture(base, it.toString(), s["ruleBookContent"]) }
            .filter { it.isNotBlank() }
            .also { require(it.isNotEmpty()) { "没有可读图片" } }
    }
}
