package cn.mist.reader

import com.google.gson.*
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import org.jsoup.nodes.Element
import org.jsoup.select.QueryParser
import java.io.StringReader

/**
 * Bounded extraction of already-public, inert structured data. Neither rule is a
 * JavaScript runtime. @data reads strictly valid JSON in a typed JSON script,
 * data-* attribute, or JSON string field; @nodes filters/order-limits selected nodes.
 * No host objects, callbacks, computed keys, URL discovery, or network execution.
 */
internal const val DATA_RULE_PREFIX = "@data:"
internal const val NODES_RULE_PREFIX = "@nodes:"
internal fun structuredRulePrefix(raw:String):Boolean =
    raw.startsWith(DATA_RULE_PREFIX,true) || raw.startsWith(NODES_RULE_PREFIX,true)

internal data class StructuredSelection(
    val data:Boolean,
    val select:String,
    val path:String = "",
    val attribute:String = "",
    val distinctBy:String="",
    val reverse:Boolean=false,
    val limit:Int=4000,
)

internal fun parseStructuredSelection(raw:String):StructuredSelection {
    require(structuredRulePrefix(raw) && raw.length<=4096) { "结构化规则格式无效" }
    val data=raw.startsWith(DATA_RULE_PREFIX,true)
    val obj=boundedStrictJson(raw.substringAfter(':'))?.takeIf { it.isJsonObject }?.asJsonObject
        ?: error("结构化规则必须是 JSON 对象")
    val allowed=if(data)setOf("select","path","attribute","distinctBy","reverse","limit")
        else setOf("select","distinctBy","reverse","limit")
    require(obj.keySet().all { it in allowed } && obj.has("select")) { "结构化规则包含未知字段" }
    fun str(key:String,required:Boolean=false):String {
        val value=obj.get(key) ?: if(required)error("缺少结构化字段") else return ""
        require(value.isJsonPrimitive && value.asJsonPrimitive.isString) { "结构化字段必须为字符串" }
        return value.asString.trim().also {
            require(it.length<=1024 && it.none(Char::isISOControl) &&
                !Provider.unsafe.containsMatchIn(it) && !it.contains("{{") && !it.contains("}}") &&
                !it.contains("@header:",true) && !it.contains("@put:",true) && !it.contains("@charset:",true)) {
                "结构化字段过长或不安全"
            }
        }
    }
    fun jsonPath(key:String):String {
        val path=str(key,true)
        require(path.startsWith('$')) { "结构化 JSONPath 必须以 $ 开头" }
        Rules.validateDataPath(path)
        return path
    }
    val select=str("select",true)
    require(select.isNotBlank() && !select.contains(DATA_RULE_PREFIX,true) && !select.contains(NODES_RULE_PREFIX,true) &&
        !select.contains(NATIVE_VALUE_PREFIX,true) && !select.startsWith("http",true)) {
        "结构化规则仅允许一层静态选择器"
    }
    val attr=str("attribute")
    val path=if(data)jsonPath("path") else ""
    if(data) {
        if(select.startsWith('$')) {
            require(attr.isEmpty()) { "JSON 字符串选择器不能声明 HTML 属性" }
            Rules.validateDataPath(select)
        }else {
            val css=select.removePrefix("@css:")
            require(css.isNotBlank() && !css.contains('@')) { "仅支持静态 CSS 节点选择器" }
            validateSelection("@css:$css")
            QueryParser.parse(css)
            require(attr.isEmpty() || attr.matches(Regex("data-[a-zA-Z0-9_-]{1,64}"))) {
                "仅支持 data-* JSON 属性"
            }
        }
    } else validateSelection(select)
    val unique=str("distinctBy")
    if(unique.isNotEmpty()) {
        require(!unique.contains(DATA_RULE_PREFIX,true) && !unique.contains(NODES_RULE_PREFIX,true) && !unique.contains(NATIVE_VALUE_PREFIX,true) &&
            !unique.startsWith("http",true) && !unique.equals("@pageUrl",true)) { "去重键必须是节点内的字段" }
        if(data) { require(unique.startsWith('$'));Rules.validateDataPath(unique) }
        else validateSelection(unique)
    }
    val reverse=obj.get("reverse")?.let {
        require(it.isJsonPrimitive && it.asJsonPrimitive.isBoolean) { "reverse 必须为布尔值" }
        it.asBoolean
    } ?: false
    val limit=obj.get("limit")?.let {
        require(it.isJsonPrimitive && it.asJsonPrimitive.isNumber && it.toString().matches(Regex("[1-9][0-9]{0,3}"))) { "limit 必须是整数" }
        it.asInt.also { n->require(n in 1..4000) }
    } ?: 4000
    return StructuredSelection(data,select,path,attr,unique,reverse,limit)
}

private const val MAX_EMBEDDED_JSON = 2_000_000
/** Strict JSON reader with independent text/depth/node bounds. No lenient JS literals. */
internal fun boundedStrictJson(text:String):JsonElement? =
    boundedJsonTree(text,MAX_EMBEDDED_JSON,50_000)

/** Network JSON has the existing 12 MB byte limit; unlike arbitrary foreign
 * snippets, its ordinary structured responses may need more than 2 MB. */
internal fun boundedResponseJson(text:String):JsonElement? =
    boundedJsonTree(text,12_000_000,160_000)

private fun boundedJsonTree(text:String,maxChars:Int,maxNodes:Int):JsonElement? {
    if(text.length !in 2..maxChars)return null
    val raw=text.trim()
    if(!raw.startsWith('{') && !raw.startsWith('['))return null
    // Enforce limits *before* allocating the tree. Gson's ordinary parseReader
    // allocates oversized node collections and overwrites duplicate object keys.
    // Repeated visibility/auth state cannot silently replace an earlier flag.
    return try {
        JsonReader(StringReader(raw)).use{ reader->
            reader.strictness=Strictness.STRICT
            var visited=0
            fun read(depth:Int):JsonElement {
                if(++visited%512==0&&Thread.currentThread().isInterrupted)
                    throw java.util.concurrent.CancellationException("JSON 已取消")
                require(depth<=48&&visited<=maxNodes){"JSON 数据超出边界"}
                return when(reader.peek()) {
                    JsonToken.BEGIN_ARRAY -> {
                        reader.beginArray()
                        val result=JsonArray()
                        while(reader.hasNext())result.add(read(depth+1))
                        reader.endArray()
                        result
                    }
                    JsonToken.BEGIN_OBJECT -> {
                        reader.beginObject()
                        val result=JsonObject()
                        while(reader.hasNext()){
                            val key=reader.nextName()
                            require(!result.has(key)){"JSON 对象包含重复字段"}
                            result.add(key,read(depth+1))
                        }
                        reader.endObject()
                        result
                    }
                    JsonToken.STRING -> JsonPrimitive(reader.nextString())
                    JsonToken.BOOLEAN -> JsonPrimitive(reader.nextBoolean())
                    JsonToken.NULL -> {reader.nextNull();JsonNull.INSTANCE}
                    JsonToken.NUMBER -> {
                        val number=reader.nextString()
                        require(number.length<=128){"JSON 数值过长"}
                        val exponent=number.indexOfFirst{it=='e'||it=='E'}
                        if(exponent>=0)require(number.substring(exponent+1).toIntOrNull()?.let{it in -1000..1000}==true){"JSON 指数超出限制"}
                        JsonPrimitive(com.google.gson.internal.LazilyParsedNumber(number))
                    }
                    else -> error("JSON 值格式无效")
                }
            }
            if(Thread.currentThread().isInterrupted)throw java.util.concurrent.CancellationException("JSON 已取消")
            read(1).also{require(reader.peek()==JsonToken.END_DOCUMENT&&(it.isJsonObject||it.isJsonArray))}
        }
    }catch(e:java.util.concurrent.CancellationException){throw e}
    catch(_:Exception){null}
}

internal fun selectInertData(root:Any,rule:StructuredSelection):List<Any> {
    val strings=when {
        root is JsonElement && rule.select.startsWith('$') ->
            Rules.dataPath(root,rule.select).asSequence().filter {
                it.isJsonPrimitive && it.asJsonPrimitive.isString
            }.map{it.asString}
        root is Element && !rule.select.startsWith('$') ->
            root.select(rule.select.removePrefix("@css:")).asSequence().mapNotNull { element ->
                if(rule.attribute.isNotBlank()) element.attr(rule.attribute).takeIf(String::isNotBlank)
                else if(element.normalName()=="script" &&
                    element.attr("type").trim().lowercase(java.util.Locale.ROOT) in setOf("application/json","application/ld+json"))
                    element.data()
                else null // Never inspect executable script source.
            }
        else -> emptySequence()
    }
    val result=ArrayList<Any>()
    var budget=4_000_000
    for(text in strings.take(32)) {
        if(text.length>budget)break
        budget-=text.length
        val data=boundedStrictJson(text) ?: continue
        result.addAll(Rules.dataPath(data,rule.path).take(4000-result.size))
        if(result.size>=4000)break
    }
    return result
}

internal fun applyStructuredSelection(root:Any,rule:StructuredSelection,list:Boolean,vars:Map<String,String>,pageUrl:String):List<Any> {
    val selected=if(rule.data)selectInertData(root,rule)
        else Rules.values(root,rule.select,list || rule.distinctBy.isNotBlank(),vars,pageUrl)
    val seen=mutableSetOf<String>()
    val filtered=if(rule.distinctBy.isBlank())selected else selected.filter {
        val key=Rules.value(it,rule.distinctBy,vars,pageUrl).take(4096)
        key.isBlank() || seen.add(key)
    }
    // @nodes preserves original node types, or values for ordinary value-mode selection.
    // If a distinctBy selector is used it is intentionally a node-list operation.
    val limited=(if(rule.reverse) filtered.asReversed() else filtered).take(rule.limit)
    return if(list)limited else limited.mapNotNull {
        when(it) {
            is JsonPrimitive -> it.asString.takeIf { v->v.isNotBlank() && v.length<=65536 }
            is JsonElement -> it.toString().takeIf { v->v.length<=65536 }
            is Element -> it.text().takeIf { v->v.isNotBlank() && v.length<=65536 }
            else -> it.toString().takeIf { v->v.isNotBlank() && v.length<=65536 }
        }
    }
}
