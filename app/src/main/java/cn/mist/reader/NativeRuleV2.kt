package cn.mist.reader

import com.google.gson.JsonObject

/**
 * Native rule v2 is a versioned, closed set of data transformations.
 * It does not evaluate JavaScript, instantiate host objects, or call a network client.
 */
internal const val NATIVE_VALUE_PREFIX = "@native:"

internal data class NativeValueRule(
    val select: String, val op: String, val first: String="", val second: String="",
    val group: Int=1
) {
    fun apply(input: List<String>): List<String> {
        val result=ArrayList<String>()
        val pattern=if(op in setOf("capture","captureFirst","exclude")) safeRegex(first) else null
        for(value in input) {
            if(result.size>=4000)break
            when(op) {
                "capture","captureFirst" -> {
                    // Linear-time RE2/J, bounded input and result. Captures data, never code.
                    if(value.length>2_000_000)continue
                    val matcher=pattern!!.matcher(value)
                    while(result.size<4000 && matcher.find()) {
                        matcher.group(group)?.trim()?.takeIf{it.isNotBlank()&&it.length<=65536}?.let(result::add)
                        if(op=="captureFirst")break
                    }
                }
                "exclude" -> if(value.length<=65536 && !pattern!!.matcher(value).find())result.add(value)
                "affix" -> if(value.length<=65536-first.length-second.length)result.add(first+value+second)
                "replace","replaceFirst" -> if(value.length<=8192) {
                    // Bound expansion before replacing a potentially repeated literal.
                    if(value.length.toLong() + value.length.toLong()/first.length*second.length <=65536)
                        result.add(if(op=="replaceFirst")value.replaceFirst(first,second) else value.replace(first,second))
                }
                "trim" -> result.add(value.trim())
                "splitLines" -> value.lineSequence().take(4000-result.size).map(String::trim).filter(String::isNotBlank).forEach(result::add)
                "splitLiteral" -> if(value.length<=65536) value.splitToSequence(first).take(4000-result.size).map(String::trim).filter(String::isNotBlank).forEach(result::add)
            }
        }
        return result.filter{it.isNotBlank()&&it.length<=65536}
    }
}

internal fun parseNativeValueRule(rule:String):NativeValueRule {
    require(rule.startsWith(NATIVE_VALUE_PREFIX,true) && rule.length<=4096) { "原生转换规则无效" }
    val data=boundedStrictJson(rule.substring(NATIVE_VALUE_PREFIX.length)) ?: error("原生转换必须是严格 JSON")
    require(data.isJsonObject) { "原生转换必须是 JSON 对象" }
    val o=data.asJsonObject
    fun str(key:String,required:Boolean=true):String {
        val v=o.get(key)
        if(v==null && !required)return ""
        require(v?.isJsonPrimitive==true && v.asJsonPrimitive.isString) { "原生转换字段格式无效" }
        return v.asString.also{
            require(it.length<=1024 && it.none { c->c.isISOControl() } && !Provider.unsafe.containsMatchIn(it)) {
                "原生转换字段过长或不安全"
            }
        }
    }
    val select=str("select")
    val op=str("op")
    require(select.isNotBlank() && !select.contains(NATIVE_VALUE_PREFIX,true) &&
        !select.contains("@header:",true) && !select.contains("@charset:",true) && !select.contains("@put:",true)) {
        "原生转换仅支持单层数据选择器"
    }
    fun keys(vararg extra:String) {
        require(o.keySet()==setOf("select","op")+extra) { "原生转换包含未知字段" }
    }
    return when(op) {
        "affix" -> {
            keys("prefix","suffix")
            val prefix=str("prefix");val suffix=str("suffix")
            require(select!="@raw" && prefix.length+suffix.length<=1024 &&
                !(prefix+suffix).contains("{{") && !(prefix+suffix).contains("}}") &&
                !Regex("(?i)(?:cookie|authorization|password|passwd|access_token|sessionid|secret|api_key|token)\\s*=").containsMatchIn(prefix+suffix)) { "前后缀转换不安全" }
            NativeValueRule(select,op,prefix,suffix)
        }
        "replace","replaceFirst" -> {
            keys("from","to")
            val from=str("from");val to=str("to")
            require(select!="@raw" && from.isNotEmpty()) { "固定替换格式无效" }
            NativeValueRule(select,op,from,to)
        }
        "exclude" -> {
            keys("pattern")
            val pattern=str("pattern")
            require(select!="@raw")
            safeRegex(pattern)
            NativeValueRule(select,op,pattern)
        }
        "capture","captureFirst" -> {
            keys("pattern","group")
            val p=str("pattern")
            val value=o.get("group")
            require(value?.isJsonPrimitive==true && value.asJsonPrimitive.isNumber &&
                value.toString().matches(Regex("[0-9]{1,2}"))) { "捕获组格式无效" }
            val group=value.asInt
            require(group in 1..8 && group<=safeRegex(p).matcher("").groupCount()) { "捕获组不存在" }
            NativeValueRule(select,op,p,group=group)
        }
        "splitLiteral" -> {
            keys("delimiter");val delimiter=str("delimiter")
            require(select!="@raw" && delimiter.length in 1..4 && delimiter.none { it.isLetterOrDigit() || it.isWhitespace() }) { "只允许固定标点分隔符" }
            NativeValueRule(select,op,delimiter)
        }
        "trim","splitLines" -> {
            keys()
            require(select!="@raw")
            NativeValueRule(select,op)
        }
        else -> error("原生转换不支持该操作")
    }
}

private fun nativeRule(select:String,op:String,vararg fields:Pair<String,String>):String =
    NATIVE_VALUE_PREFIX+JsonObject().apply{
        addProperty("select",select)
        addProperty("op",op)
        fields.forEach{(key,value)->if(key=="group")addProperty(key,value.toInt())else addProperty(key,value)}
    }.toString()

/**
 * Compatibility compiler: matches entire small idioms, never script fragments.
 * These idioms describe pure transformations of data already downloaded by the user.
 * Complex code remains unsupported, never executed or guessed.
 */
private val jsonRootAlias=Regex("""(?is)^@js:\s*JSON\.parse\(\s*result\s*\)\s*;?$""")
private val lowercaseRootAlias=Regex("""(?is)^<js>\s*JSON\.parse\(\s*result\s*\)\s*;?\s*</js>$""")
private val parsedFieldAlias=Regex("""(?is)^(.{1,1024}?)@js:\s*JSON\.parse\(\s*result\s*\)\s*;?$""")
private val reverseNodesAlias=Regex("""(?is)^(.{1,1024}?)@js:\s*result\.reverse\(\s*\)\s*;?$""")
private val sliceNodesAlias=Regex("""(?is)^(.{1,1024}?)@js:\s*result\.slice\(\s*0\s*,\s*([1-9][0-9]{0,3})\s*\)\s*;?$""")
private fun structuredAlias(prefix:String,select:String,vararg args:Pair<String,Any>):String =
    prefix+JsonObject().apply {
        addProperty("select",select)
        for ((key,value) in args) when(value) {
            is String -> addProperty(key,value)
            is Boolean -> addProperty(key,value)
            is Number -> addProperty(key,value)
        }
    }.toString()
private val literalAffix=Regex("""(?s)^(.{1,2048}?)\s*@js:\s*(?:(["'])([^"'\\\r\n]{0,512})\2\s*\+\s*)?result(?:\s*\+\s*(["'])([^"'\\\r\n]{0,512})\4)?\s*;?$""",RegexOption.IGNORE_CASE)
private val literalReplace=Regex("""(?is)^(.{1,2048}?)\s*@js:\s*result\.replace\(\s*(["'])([^"'\\\r\n]{1,160})\2\s*,\s*(["'])([^"'\\\r\n]{0,512})\4\s*\)\s*;?$""")
// A bare literal substring predicate is not a script execution primitive.
private val exclusionAlias=Regex("""(?s)^(.{1,2048}?)\s*@js:\s*/([A-Za-z0-9_-]{1,24})/(i?)\.test\(\s*result\s*\)\s*\?\s*''\s*:\s*result\s*;?$""",RegexOption.IGNORE_CASE)
private val trimAlias=Regex("""(?is)^(.{1,2048}?)\s*@js:\s*result\.trim\(\s*\)\s*;?$""")
// Legacy image markup generators are unnecessary in MistReader: it consumes the selected URLs directly.
private val imageMapAlias=Regex("""(?is)^(.{1,2048}?)\s*@js:\s*(?:list\s*=\s*)?result\.split\(\s*(['"])\\n\2\s*\)\s*(?:;\s*list\s*)?\.map\(\s*x\s*=>\s*'<img src=\\?"'\s*\+\s*x\s*\+\s*'\\?">'\s*\)\.join\(\s*(['"])\\n\3\s*\)\s*;?$""")
private val imageLoopAlias=Regex("""(?is)^(.{1,2048}?)\s*@js:\s*list\s*=\s*result\.split\(\s*(['"])\\n\2\s*\)\s*;\s*html\s*=\s*''\s*;\s*for\s*\(\s*i\s+in\s+list\s*\)\s*\{\s*html\s*\+=\s*'<img src="'\s*\+\s*list\[i\]\s*\+\s*'">\\n'\s*;?\s*\}\s*html\s*;?$""")
private val captureLoopAlias=Regex("""(?is)^@js:\s*var\s+s\s*=\s*String\(result\)\s*;\s*var\s+re\s*=\s*/([^\r\n]{1,160})/g\s*;\s*var\s+m\s*;\s*var\s+out\s*=\s*\[\]\s*;\s*while\s*\(\s*\(m\s*=\s*re\.exec\(s\)\)\s*!==\s*null\s*\)\s*\{\s*out\.push\(m\[([1-8])\]\)\s*;?\s*\}\s*out\s*;?$""")
private val captureFirstAlias=Regex("""(?s)^(.{1,1024}?)\s*@js:\s*(?:result|String\(result\))\.match\(/([^/\r\n]{1,160})/\)\[([1-8])\]\s*;?$""",RegexOption.IGNORE_CASE)
private val splitLiteralAlias=Regex("""(?s)^(.{1,1024}?)\s*@js:\s*result\.split\(\s*(['"])([^'"\\\r\n]{1,4})\2\s*\)\s*;?$""",RegexOption.IGNORE_CASE)
private val nativeMetadataMarker=Regex("(?i)@(header|charset|put):")

/** Move only a complete leading object header to the standard trailing position.
 * A missing delimiter or incomplete object is not normalized. */
internal fun normalizeLeadingHeaders(input:String):String {
    var value=input.trim()
    val moved=mutableListOf<String>()
    while(value.startsWith("@header:",true) && moved.size<4) {
        val start=8+value.substring(8).takeWhile{it.isWhitespace()}.length
        if(value.getOrNull(start)!='{')return input
        var quote:Char?=null;var depth=0;var end=-1;var index=start
        while(index<value.length && index-start<=4096) {
            val c=value[index]
            if(c=='\\' && quote!=null) {index+=2;continue}
            if(quote!=null) {if(c==quote)quote=null}
            else when(c) {
                '\'', '"'->quote=c
                '{'->depth++
                '}'->{depth--;if(depth==0){end=index;break}}
            }
            index++
        }
        if(end<0)return input
        moved+=value.substring(0,end+1)
        value=value.substring(end+1).trimStart()
    }
    if(moved.isEmpty()||value.isBlank())return input
    return value+moved.joinToString("")
}

internal fun compileNativeAlias(input:String):String {
    val normalized=normalizeLeadingHeaders(input)
    if(!normalized.contains("@js:",true) && !normalized.contains("<js>",true))return normalized
    val start=nativeMetadataMarker.find(normalized)?.range?.first ?: normalized.length
    val expression=normalized.substring(0,start).trim()
    val metadata=normalized.substring(start)
    fun checkedSelector(s:String)=s.trim().takeIf{it.isNotBlank() && !Provider.unsafe.containsMatchIn(it) && !it.startsWith(NATIVE_VALUE_PREFIX,true)}
    val converted=when {
        jsonRootAlias.matches(expression)||lowercaseRootAlias.matches(expression) -> "@json:$"
        else -> {
            val parsed=parsedFieldAlias.matchEntire(expression)
            val reversed=reverseNodesAlias.matchEntire(expression)
            val sliced=sliceNodesAlias.matchEntire(expression)
            val affix=literalAffix.matchEntire(expression)
            val replace=literalReplace.matchEntire(expression)
            val trim=trimAlias.matchEntire(expression)
            val exclude=exclusionAlias.matchEntire(expression)
            val imageMap=imageMapAlias.matchEntire(expression)
            val imageLoop=imageLoopAlias.matchEntire(expression)
            val capture=captureLoopAlias.matchEntire(expression)
            val firstCapture=captureFirstAlias.matchEntire(expression)
            val split=splitLiteralAlias.matchEntire(expression)
            when {
                // JSON.parse of an already selected JSON string is inert parsing, not code.
                parsed!=null -> checkedSelector(parsed.groupValues[1])?.takeIf { it.startsWith('$') }
                    ?.let { structuredAlias(DATA_RULE_PREFIX,it,"path" to "$") }
                reversed!=null -> checkedSelector(reversed.groupValues[1])
                    ?.let { structuredAlias(NODES_RULE_PREFIX,it,"reverse" to true) }
                sliced!=null -> checkedSelector(sliced.groupValues[1])?.takeIf { sliced.groupValues[2].toInt()<=4000 }
                    ?.let { structuredAlias(NODES_RULE_PREFIX,it,"limit" to sliced.groupValues[2].toInt()) }
                affix!=null -> checkedSelector(affix.groupValues[1])?.let {
                    val prefix=affix.groupValues[3];val suffix=affix.groupValues[5]
                    if(prefix.isBlank()&&suffix.isBlank())it else nativeRule(it,"affix","prefix" to prefix,"suffix" to suffix)
                }
                replace!=null -> checkedSelector(replace.groupValues[1])?.let { nativeRule(it,"replaceFirst","from" to replace.groupValues[3],"to" to replace.groupValues[5]) }
                trim!=null -> checkedSelector(trim.groupValues[1])?.let { nativeRule(it,"trim") }
                exclude!=null -> checkedSelector(exclude.groupValues[1])?.let {
                    val word=exclude.groupValues[2]
                    val pattern=if(exclude.groupValues[3].isEmpty())word else word.map{c->
                        if(c.isLetter())"[${c.lowercaseChar()}${c.uppercaseChar()}]" else c.toString()
                    }.joinToString("")
                    nativeRule(it,"exclude","pattern" to pattern)
                }
                imageMap!=null -> checkedSelector(imageMap.groupValues[1])?.let{nativeRule(it,"splitLines")}
                imageLoop!=null -> checkedSelector(imageLoop.groupValues[1])?.let{nativeRule(it,"splitLines")}
                firstCapture!=null -> checkedSelector(firstCapture.groupValues[1])?.let { nativeRule(it,"captureFirst","pattern" to firstCapture.groupValues[2],"group" to firstCapture.groupValues[3]) }
                split!=null -> checkedSelector(split.groupValues[1])?.let { nativeRule(it,"splitLiteral","delimiter" to split.groupValues[3]) }
                capture!=null -> nativeRule("@raw","capture","pattern" to capture.groupValues[1],"group" to capture.groupValues[2])
                else -> null
            }
        }
    } ?: return normalized
    if(converted.startsWith(NATIVE_VALUE_PREFIX,true) && runCatching{parseNativeValueRule(converted)}.isFailure)return normalized
    if(structuredRulePrefix(converted) && runCatching{parseStructuredSelection(converted)}.isFailure)return normalized
    return converted+metadata
}

/** Old flat URL@key=value request declarations are parsed only as explicit HTTPS search POST.
 * The existing searchRequest() then applies the same endpoint and payload allow-list.
 * Keep the original source ID unchanged; no request is issued during import. */
internal data class LegacySearchForm(val urlRule:String,val body:String)
internal fun legacySearchForm(input:String):LegacySearchForm? {
    val raw=normalizeLeadingHeaders(input)
    val marker=nativeMetadataMarker.find(raw)?.range?.first ?: raw.length
    val expression=raw.substring(0,marker).trim()
    val tail=raw.substring(marker)
    val split=Regex("(?i)@[a-z][a-z0-9_]{0,31}=").find(expression) ?:return null
    val url=expression.substring(0,split.range.first)
    val body=expression.substring(split.range.first+1)
    if(url.isBlank()||body.length !in 1..4096||Provider.unsafe.containsMatchIn(url)||
        Provider.unsafe.containsMatchIn(body)||body.contains('@'))return null
    if(!body.split('&').all{entry->entry.substringBefore('=').matches(Regex("[A-Za-z][A-Za-z0-9_]{0,31}"))&&'=' in entry})return null
    return LegacySearchForm(url+tail,body)
}
