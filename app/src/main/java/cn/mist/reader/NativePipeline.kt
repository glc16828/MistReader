package cn.mist.reader

import com.google.gson.*
import org.jsoup.nodes.Element
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Base64
import java.util.concurrent.CancellationException
import java.util.zip.GZIPInputStream

/** A closed, bounded pipeline over data already supplied to the rule engine.
 * No JavaScript evaluation, code generation/loading, cookies, cryptographic helpers,
 * network requests, or Java/Android objects are exposed to imported rules. */
internal const val PIPELINE_PREFIX = "@pipe:"
private const val PIPE_LIMIT = 4000
private const val PIPE_TEXT_LIMIT = 2_000_000
private const val PIPE_STEP_LIMIT = 12
private const val PIPE_EVALUATION_LIMIT = 16_000

private fun pipeText(value:Any):String? = when(value) {
    is String -> value
    is JsonPrimitive -> value.asString
    is Element -> value.text()
    else -> null
}
private fun pipeCheckCancelled() {
    if(Thread.currentThread().isInterrupted)throw CancellationException("原生规则已取消")
}
private fun boundedUtf8(bytes:ByteArray):String {
    require(bytes.size<=PIPE_TEXT_LIMIT){"转换结果超出限制"}
    return Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
}

/** Parse only a complete literal JSON wrapper; no arbitrary JS object literals,
 * expressions, function bodies or trailing executable statements. */
internal fun decodePublicJsonLiteral(input:String,mode:String,name:String=""):JsonElement? {
    if(input.length>PIPE_TEXT_LIMIT)return null
    val value=input.trim().removePrefix("\uFEFF").trim()
    val payload=when(mode) {
        "json" -> value
        "jsonp" -> {
            val prefix=Regex("^"+Regex.escape(name)+"\\s*\\(\\s*").find(value) ?: return null
            val tail=value.substring(prefix.range.last+1).trimEnd().removeSuffix(";").trimEnd()
            if(!tail.endsWith(')'))return null
            tail.dropLast(1).trim()
        }
        "assignment" -> {
            // Optional declaration keyword is accepted only for the exact named variable.
            val start=Regex("^(?:(?:var|let|const)\\s+)?"+Regex.escape(name)+"\\s*=\\s*").find(value) ?: return null
            value.substring(start.range.last+1).trimEnd().removeSuffix(";").trim()
        }
        else -> return null
    }
    return boundedStrictJson(payload)
}

internal data class PipelineStage(val op:String,val config:JsonObject,val nested:NativeValueRule?=null)
internal data class NativePipeline(val select:String,val mode:String,val stages:List<PipelineStage>) {
    fun apply(root:Any,list:Boolean,variables:Map<String,String>,pageUrl:String):List<Any> {
        var evaluations=0
        fun touch() {
            pipeCheckCancelled()
            require(++evaluations<=PIPE_EVALUATION_LIMIT){"原生规则运算超出限制"}
        }
        fun selectOne(node:Any,rule:String,mode:String):List<Any> {
            touch()
            return when(rule) {
                "@root" -> listOf(node)
                "@raw" -> listOfNotNull(Rules.pipelineRawText(node)).filter{it.length<=PIPE_TEXT_LIMIT}
                else -> Rules.values(node,rule,mode=="nodes",variables,pageUrl)
            }
        }
        fun value(node:Any,rule:String):String {
            touch()
            return if(rule=="@self")pipeText(node).orEmpty() else Rules.value(node,rule,variables,pageUrl)
        }
        // Elements are references to the already bounded document. String and JSON
        // output cannot grow unbounded during a chain of transforms.
        fun sizeOf(node:Any):Long=when(node) {
            is String -> node.length.toLong()
            is JsonElement -> node.toString().length.toLong()
            else -> 0L
        }
        fun bounded(input:List<Any>):List<Any> {
            require(input.size<=PIPE_LIMIT){"原生规则节点超出限制"}
            var chars=0L
            for(node in input) {
                pipeCheckCancelled()
                chars+=sizeOf(node)
                require(chars<=PIPE_TEXT_LIMIT){"原生规则数据超出限制"}
            }
            return input
        }
        fun mapBounded(input:List<Any>,block:(Any)->List<Any>):List<Any> {
            val result=ArrayList<Any>()
            var chars=0L
            for(node in input) {
                touch()
                val items=block(node)
                require(result.size+items.size<=PIPE_LIMIT){"原生规则节点超出限制"}
                for(item in items) {
                    chars+=sizeOf(item)
                    require(chars<=PIPE_TEXT_LIMIT){"原生规则数据超出限制"}
                    result.add(item)
                }
            }
            return result
        }
        var result=bounded(selectOne(root,select,mode))
        for(stage in stages) {
            pipeCheckCancelled()
            val c=stage.config
            fun str(k:String,otherwise:String="")=c.get(k)?.asString ?: otherwise
            fun count(k:String)=c.get(k).asInt
            result=when(stage.op) {
                "select" -> mapBounded(result){selectOne(it,str("rule"),str("mode","nodes"))}
                "scriptData" -> mapBounded(result){node->
                    // Treat the script element as text only. No interpreter ever sees it.
                    listOfNotNull((node as? Element)?.takeIf{it.normalName()=="script"}?.data())
                }
                "decodeJson" -> mapBounded(result){node->listOfNotNull(pipeText(node)?.let{decodePublicJsonLiteral(it,str("mode","json"),str("name"))})}
                "base64Utf8","gzipBase64Utf8" -> mapBounded(result){node->
                    val input=pipeText(node) ?: return@mapBounded emptyList()
                    require(input.length<=PIPE_TEXT_LIMIT){"编码内容超出限制"}
                    val bytes=Base64.getDecoder().decode(input)
                    val output=if(stage.op=="base64Utf8") bytes else {
                        GZIPInputStream(ByteArrayInputStream(bytes)).use { stream->
                            val out=ByteArrayOutputStream()
                            val buffer=ByteArray(8192)
                            while(true) {
                                pipeCheckCancelled()
                                val read=stream.read(buffer)
                                if(read<0)break
                                require(out.size()+read<=PIPE_TEXT_LIMIT){"解压内容超出限制"}
                                out.write(buffer,0,read)
                            }
                            out.toByteArray()
                        }
                    }
                    listOf(boundedUtf8(output))
                }
                "object" -> mapBounded(result){node->
                    val objectNode=JsonObject()
                    c.getAsJsonObject("fields").entrySet().forEach{(key,rule)->
                        val field=value(node,rule.asString)
                        require(field.length<=65536){"映射字段超出限制"}
                        objectNode.addProperty(key,field)
                    }
                    listOf(objectNode)
                }
                "filter" -> result.filter{node->
                    val actual=value(node,str("rule"))
                    val expected=str("value")
                    when(str("match")){
                        "nonEmpty"->actual.isNotBlank()
                        "equals"->actual==expected
                        "notEquals"->actual!=expected
                        "contains"->actual.contains(expected)
                        else->false
                    }
                }
                "distinct" -> {
                    val seen=HashSet<String>()
                    result.filter{node->
                        val key=value(node,str("rule"))
                        key.isBlank() || seen.add(key)
                    }
                }
                "sort" -> {
                    val keyed=result.map{it to value(it,str("rule"))}
                    val descending=c.get("descending")?.asBoolean==true
                    val numeric=str("type","text")=="number"
                    val decorated=keyed.map{(node,key)->Triple(node,key,
                        if(numeric && key.length<=64 && key.matches(Regex("-?[0-9]{1,32}(?:\\.[0-9]{1,16})?")))key.toBigDecimalOrNull() else null)}
                    decorated.sortedWith { left,right->
                        if(numeric)when{
                            left.third==null && right.third==null -> 0
                            left.third==null -> 1
                            right.third==null -> -1
                            else -> if(descending) right.third!!.compareTo(left.third) else left.third!!.compareTo(right.third)
                        }else if(descending)right.second.compareTo(left.second) else left.second.compareTo(right.second)
                    }.map{it.first}
                }
                "reverse" -> result.asReversed()
                "take" -> result.take(count("count"))
                "drop" -> result.drop(count("count"))
                "join" -> {
                    val parts=result.mapNotNull(::pipeText)
                    val delimiter=str("delimiter")
                    require(parts.sumOf{it.length.toLong()} + (parts.size-1).coerceAtLeast(0).toLong()*delimiter.length<=65536){"连接结果超出限制"}
                    listOf(parts.joinToString(delimiter))
                }
                "urlEncode" -> mapBounded(result){node->listOfNotNull(pipeText(node)?.takeIf{it.length<=65536}?.let{
                    URLEncoder.encode(it,"UTF-8").replace("+","%20")
                })}
                "transform" -> {
                    val op=requireNotNull(stage.nested)
                    mapBounded(result){node->
                        pipeText(node)?.let { op.apply(listOf(it)) }.orEmpty()
                    }
                }
                else -> error("未知原生步骤")
            }
            bounded(result)
        }
        return if(list)result else result.mapNotNull { node->
            pipeText(node)?.trim()?.takeIf{it.isNotBlank() && it.length<=65536}
        }
    }
}

internal fun parseNativePipeline(raw:String):NativePipeline {
    require(raw.startsWith(PIPELINE_PREFIX,true)&&raw.length<=4096){"原生流程格式无效"}
    val objectNode=boundedStrictJson(raw.substring(PIPELINE_PREFIX.length))
        ?.takeIf{it.isJsonObject}?.asJsonObject ?: error("原生流程必须为严格 JSON 对象")
    require(objectNode.keySet().all{it in setOf("select","mode","steps")}&&objectNode.has("select")&&objectNode.has("steps")){"原生流程包含未知字段"}
    fun string(o:JsonObject,key:String,default:String?=null):String {
        val v=o.get(key) ?: return default ?: error("缺少原生字段：$key")
        require(v.isJsonPrimitive && v.asJsonPrimitive.isString){"原生字段必须为字符串"}
        return v.asString.also{
            require(it.length<=1024&&!it.any(Char::isISOControl)&&!Provider.unsafe.containsMatchIn(it)&&
                listOf("@header:","@put:","@charset:",PIPELINE_PREFIX).none{marker->it.contains(marker,true)}){"原生字段过长或不安全"}
        }
    }
    fun mode(o:JsonObject):String=string(o,"mode","nodes").also{require(it in setOf("nodes","values")){"原生选择模式无效"}}
    fun selector(o:JsonObject,key:String,allowSelf:Boolean=false):String=string(o,key).also{
        require(it.isNotBlank()&&!it.startsWith("http",true)&&!it.contains("{{")&&!it.contains("}}")&&
            !it.startsWith(NATIVE_VALUE_PREFIX,true)&&!it.startsWith("@pageUrl",true)){"原生选择器无效"}
        if(!(it=="@root"||it=="@raw"||allowSelf&&it=="@self")){
            require(!it.startsWith("@self",true))
            validateSelection(it)
        }
    }
    val select=selector(objectNode,"select")
    val selectionMode=mode(objectNode)
    val stages=objectNode.get("steps").takeIf{it.isJsonArray}?.asJsonArray ?: error("原生 steps 必须为数组")
    require(stages.size() in 1..PIPE_STEP_LIMIT){"原生步骤数量超出限制"}
    return NativePipeline(select,selectionMode,stages.map{stage->
        require(stage.isJsonObject){"原生步骤必须为对象"}
        val c=stage.asJsonObject
        val op=string(c,"op")
        fun keys(required:Set<String> = emptySet(),optional:Set<String> = emptySet()) {
            require(c.keySet().containsAll(required)&&c.keySet().all{it=="op"||it in required||it in optional}){"原生步骤字段不完整或包含未知字段"}
        }
        var nested:NativeValueRule?=null
        when(op) {
            "select" -> {keys(setOf("rule"),setOf("mode"));selector(c,"rule");mode(c)}
            "scriptData","base64Utf8","gzipBase64Utf8","reverse","urlEncode" -> keys()
            "decodeJson" -> {
                keys(emptySet(),setOf("mode","name"))
                val kind=string(c,"mode","json")
                require(kind in setOf("json","assignment","jsonp")){"仅支持公开 JSON 数据包装"}
                if(kind=="json")require(!c.has("name"))
                else require(string(c,"name").matches(Regex("[A-Za-z_$][A-Za-z0-9_$]{0,63}(?:\\.[A-Za-z_$][A-Za-z0-9_$]{0,63}){0,4}"))){"公开 JSON 名称无效"}
            }
            "object" -> {
                keys(setOf("fields"))
                val fields=c.get("fields").takeIf{it.isJsonObject}?.asJsonObject ?: error("映射字段必须为对象")
                require(fields.size() in 1..12&&fields.keySet().all{it.matches(Regex("[A-Za-z_][A-Za-z0-9_]{0,63}"))}){"映射字段无效"}
                fields.keySet().forEach{selector(fields,it,true)}
            }
            "filter" -> {
                keys(setOf("rule","match"),setOf("value"))
                selector(c,"rule",true)
                val match=string(c,"match")
                require(match in setOf("nonEmpty","equals","notEquals","contains")){"过滤条件无效"}
                if(match=="nonEmpty")require(!c.has("value"))else string(c,"value")
            }
            "distinct" -> {keys(setOf("rule"));selector(c,"rule",true)}
            "sort" -> {
                keys(setOf("rule"),setOf("type","descending"));selector(c,"rule",true)
                require(string(c,"type","text") in setOf("text","number"))
                c.get("descending")?.let{require(it.isJsonPrimitive&&it.asJsonPrimitive.isBoolean)}
            }
            "take","drop" -> {
                keys(setOf("count"));val n=c.get("count")
                require(n.isJsonPrimitive&&n.asJsonPrimitive.isNumber&&n.toString().matches(Regex("[0-9]{1,4}"))&&n.asInt in 0..PIPE_LIMIT)
            }
            "join" -> {keys(setOf("delimiter"));require(string(c,"delimiter").length<=32)}
            "transform" -> {
                keys(setOf("rule"))
                val rule=c.get("rule").takeIf{it.isJsonObject}?.asJsonObject?.deepCopy() ?: error("转换步骤必须包含原生转换对象")
                require(!rule.has("select"))
                rule.addProperty("select","@self")
                nested=parseNativeValueRule(NATIVE_VALUE_PREFIX+rule.toString())
            }
            else -> error("原生流程不支持该步骤：$op")
        }
        PipelineStage(op,c,nested)
    })
}
