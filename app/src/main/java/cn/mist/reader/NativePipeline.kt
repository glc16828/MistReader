package cn.mist.reader

import com.google.gson.*
import org.jsoup.nodes.Element
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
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
private const val PIPE_STEP_LIMIT = 18
private const val PIPE_EVALUATION_LIMIT = 24_000

private fun pipeText(value:Any):String? {
    checkSelectedPageAccess(value)
    return when(value) {
        is String -> value
        is JsonPrimitive -> value.asString
        is Element -> value.text()
        else -> null
    }
}
private fun pipeCheckCancelled() {
    if(Thread.currentThread().isInterrupted)throw CancellationException("原生规则已取消")
}
private fun strictPercentDecode(input:String):String {
    val out=StringBuilder(input.length)
    var i=0
    while(i<input.length) {
        pipeCheckCancelled()
        if(input[i]!='%'){out.append(input[i++]);continue}
        val bytes=ByteArrayOutputStream()
        while(i<input.length&&input[i]=='%'){
            require(i+2<input.length){"URL 百分号编码不完整"}
            fun hex(c:Char):Int=when(c){in '0'..'9'->c-'0';in 'a'..'f'->c-'a'+10;in 'A'..'F'->c-'A'+10;else->error("URL 百分号编码无效")}
            val byte=hex(input[i+1])*16+hex(input[i+2])
            require(byte in 0..255){"URL 百分号编码无效"}
            bytes.write(byte);i+=3
        }
        out.append(boundedUtf8(bytes.toByteArray()))
    }
    return out.toString()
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

private const val PIPE_SEQUENCE_LIMIT=1000
private val pipeInteger=Regex("[0-9]{1,9}")
private val pipeFieldName=Regex("[A-Za-z_][A-Za-z0-9_]{0,31}")
private val pipeMappingName=Regex("[A-Za-z_][A-Za-z0-9_]{0,63}")
private val pipePlaceholder=Regex("\\{([A-Za-z_][A-Za-z0-9_]{0,31})(?::pad([1-8]))?\\}")
internal sealed interface PipeField {
    data class Select(val rule:String,val capture:com.google.re2j.Pattern?=null,val group:Int=1):PipeField
    data class Literal(val value:String):PipeField
    data class Variable(val name:String):PipeField
    data class Choose(val rule:String,val match:String,val expected:String,val yes:PipeField,val no:PipeField):PipeField
}
internal data class PipelineStage(val op:String,val config:JsonObject,val nested:NativeValueRule?=null,
    val fields:Map<String,PipeField> = emptyMap(), val parentFields:Map<String,PipeField> = emptyMap())
internal data class NativePipeline(val select:String,val mode:String,val stages:List<PipelineStage>) {
    fun apply(root:Any,list:Boolean,variables:Map<String,String>,pageUrl:String,strict:Boolean=false):List<Any> {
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
                else -> Rules.values(node,rule,mode=="nodes",variables,pageUrl,strict)
            }
        }
        fun value(node:Any,rule:String):String {
            touch()
            return when(rule) {
                "@self" -> pipeText(node).orEmpty()
                "@raw" -> Rules.pipelineRawText(node).orEmpty()
                else -> Rules.value(node,rule,variables,pageUrl)
            }
        }
        fun matches(actual:String,match:String,expected:String):Boolean=when(match){
            "nonEmpty"->actual.isNotBlank()
            "empty"->actual.isBlank()
            "equals"->actual==expected
            "notEquals"->actual!=expected
            "contains"->actual.contains(expected)
            else->false
        }
        fun field(node:Any,spec:PipeField):String {
            return when(spec){
                is PipeField.Select -> {
                    val raw=value(node,spec.rule)
                    if(spec.capture==null)raw else {
                        require(raw.length<=PIPE_TEXT_LIMIT){"映射原始文本超出限制"}
                        val matcher=spec.capture.matcher(raw)
                        if(matcher.find())matcher.group(spec.group).orEmpty() else ""
                    }
                }
                is PipeField.Literal -> {touch();spec.value}
                is PipeField.Variable -> {touch();variables[spec.name].orEmpty()}
                is PipeField.Choose -> field(node,if(matches(value(node,spec.rule),spec.match,spec.expected))spec.yes else spec.no)
            }
        }
        fun integer(text:String,label:String):Int {
            require(pipeInteger.matches(text)){"$label 必须是公开非负整数"}
            return text.toInt()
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
        for((stageIndex,stage) in stages.withIndex()) {
            val inputCount=result.size
            try {
            pipeCheckCancelled()
            val c=stage.config
            fun str(k:String,otherwise:String="")=c.get(k)?.asString ?: otherwise
            fun count(k:String)=c.get(k).asInt
            result=when(stage.op) {
                "select" -> mapBounded(result){node->
                    selectOne(node,str("rule"),str("mode","nodes")).also{
                        if(strict)require(it.isNotEmpty()){"原生流程必要子选择器没有结果"}
                    }
                }
                "scriptData" -> mapBounded(result){node->
                    // Treat the script element as text only. No interpreter ever sees it.
                    listOfNotNull((node as? Element)?.takeIf{it.normalName()=="script"}?.data()).also{
                        if(strict)require(it.isNotEmpty()){"原生流程没有匹配公开数据脚本"}
                    }
                }
                "decodeJson" -> mapBounded(result){node->
                    val json=pipeText(node)?.let{decodePublicJsonLiteral(it,str("mode","json"),str("name"))}
                    if(json!=null)detectSourcePageRestriction(json)?.let{throw SourceAccessException(it)}
                    else if(strict)error("公开 JSON 字面量无效")
                    listOfNotNull(json)
                }
                "parseHtml" -> {
                    require(result.size<=128){"HTML 片段数量超出限制"}
                    var totalNodes=0
                    var totalChars=0
                    mapBounded(result){node->
                    val text=pipeText(node) ?: if(strict)error("HTML 片段必须为文本")else return@mapBounded emptyList()
                    // Jsoup parses inert fragments; it never loads resources or executes scripts.
                    require(text.length<=250_000){"HTML 片段超出限制"}
                    totalChars+=text.length
                    require(totalChars<=PIPE_TEXT_LIMIT){"HTML 片段总大小超出限制"}
                    val doc=Jsoup.parseBodyFragment(text,pageUrl)
                    totalNodes+=doc.getAllElements().size
                    require(totalNodes<=4000){"HTML 片段节点超出限制"}
                    detectSourcePageRestriction(doc)?.let{throw SourceAccessException(it)}
                    // Discard active DOM content; no resource or script execution.
                    doc.select("script,style,iframe,object,embed,template,form").remove()
                    listOf(doc)
                    }
                }
                "decodeEntities","percentDecode","base64UrlUtf8","resolveUrl","imageCandidate" -> mapBounded(result){node->
                    if(stage.op=="imageCandidate") {
                        val attrs=c.getAsJsonArray("attributes").map{it.asString}
                        // Fail incomplete image lists rather than dropping a page silently.
                        listOf(requireNotNull(publicImageCandidate(node,attrs,pageUrl)){"图片节点没有安全公开地址"})
                    }else{
                        val input=pipeText(node) ?: if(strict)error("公开转换值不是文本")else return@mapBounded emptyList()
                        require(input.length<=65536){"转换文本超出限制"}
                        val output=when(stage.op){
                            "decodeEntities" -> Parser.unescapeEntities(input,false)
                            // Literal + is preserved; this is percent decoding, not form decoding.
                            "percentDecode" -> strictPercentDecode(input)
                            "base64UrlUtf8" -> boundedUtf8(Base64.getUrlDecoder().decode(input))
                            "resolveUrl" -> requireNotNull(resolvePublicDataUrl(input,pageUrl)){"不是安全的公开 HTTPS 链接"}
                            else->error("未知转换")
                        }
                        listOf(output)
                    }
                }
                "base64Utf8","gzipBase64Utf8" -> mapBounded(result){node->
                    val input=pipeText(node) ?: if(strict)error("公开转换值不是文本")else return@mapBounded emptyList()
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
                "flatten" -> {
                    var flattened=result
                    repeat(c.get("depth").asInt){
                        flattened=mapBounded(flattened){node->
                            if(node is JsonArray)node.toList().also{items->items.forEach{linkSelectedPageData(node,it)}} else listOf(node)
                        }
                    }
                    flattened
                }
                // Named object maps occur in public chapter indexes and picture manifests.
                // Preserve exact insertion order and key/value types, never synthesize keys.
                "entries" -> mapBounded(result){node->
                    val table=(node as? JsonObject) ?: error("entries 需要公开 JSON 对象")
                    require(table.size()<=PIPE_LIMIT){"对象条目超出限制"}
                    detectSourcePageRestriction(table)?.let{throw SourceAccessException(it)}
                    table.entrySet().map{(key,value)->
                        touch()
                        require(key.length in 1..256&&!key.any(Char::isISOControl)&&!sensitivePipelineKey(key)){"公开对象键无效或涉及凭据"}
                        JsonObject().apply{addProperty("key",key);add("value",value)}.also{entry->
                            linkSelectedPageData(table,value)
                            linkSelectedPageData(table,entry)
                        }
                    }
                }
                // Explicit hierarchy projection: evaluate child selector for each parent,
                // and attach the selected parent metadata without guessing chapter names.
                "children" -> mapBounded(result){parent->
                    val children=selectOne(parent,str("rule"),"nodes")
                    if(strict)require(children.isNotEmpty()){"目录分组没有匹配子项"}
                    val metadata=stage.parentFields.mapValues{(_,expr)->field(parent,expr)}
                    require(metadata.values.all{it.length<=65536}){"分组字段超出限制"}
                    mapBounded(children){child->
                        listOf(JsonObject().apply{
                            metadata.forEach{(key,v)->addProperty(key,v)}
                            stage.fields.forEach{(key,expr)->
                                val v=field(child,expr)
                                require(v.length<=65536){"子项字段超出限制"}
                                addProperty(key,v)
                            }
                        }.also{linkSelectedPageData(child,it)})
                    }
                }
                "jsonImageCandidate" -> mapBounded(result){node->
                    val fields=c.getAsJsonArray("fields").map{it.asString}
                    listOf(requireNotNull(publicJsonImageCandidate(node,fields,pageUrl)){"图片节点没有安全公开地址"})
                }
                "object" -> mapBounded(result){node->
                    val objectNode=JsonObject()
                    stage.fields.forEach{(key,rule)->
                        val v=field(node,rule)
                        require(v.length<=65536){"映射字段超出限制"}
                        objectNode.addProperty(key,v)
                    }
                    linkSelectedPageData(node,objectNode)
                    listOf(objectNode)
                }
                // Generate only a bounded explicit count from a public data node. Each
                // result retains the mapped scalar data; no network is performed.
                "sequence" -> mapBounded(result){node->
                    val source=(node as? JsonObject) ?: error("序列需要先映射公开对象")
                    require(!source.has("index")&&source.size() in 1..12&&source.entrySet().all{it.value.isJsonPrimitive}){"序列对象字段无效"}
                    val n=integer(value(node,str("countRule")),"序列数量")
                    require(n<=PIPE_SEQUENCE_LIMIT){"序列数量超出限制"}
                    val start=if(c.has("startRule"))integer(value(node,str("startRule")),"起始编号")
                        else c.get("start")?.asInt ?: 1
                    require(start.toLong()+n<=1_000_000_000L){"序列编号超出限制"}
                    // No speculative range: missing or invalid count fails; zero
                    // count produces no items. The caller supplies the visible
                    // public indexing convention explicitly.
                    List(n){i->
                        touch()
                        source.deepCopy().apply{addProperty("index",start+i)}.also{linkSelectedPageData(source,it)}
                    }
                }
                "template" -> mapBounded(result){node->
                    checkSelectedPageAccess(node)
                    val parts=stage.fields.mapValues{(_,expr)->field(node,expr)}
                    require(parts.values.all{it.length<=4096&&!it.any(Char::isISOControl)}){"模板字段超出限制"}
                    val output=pipePlaceholder.replace(str("pattern")){m->
                        val raw=parts.getValue(m.groupValues[1])
                        require(raw.isNotEmpty()){"模板字段不存在"}
                        val width=m.groupValues[2].toIntOrNull()
                        if(width==null)raw else integer(raw,"补零编号").toString().padStart(width,'0')
                    }
                    require(output.length<=65536&&safePipelineGeneratedValue(output)){"模板结果无效或含不安全地址"}
                    listOf(output)
                }
                "filter" -> result.filter{node->matches(selectedPageMetadata{value(node,str("rule"))},str("match"),str("value"))}
                "distinct" -> {
                    val seen=HashSet<String>()
                    result.filter{node->
                        val key=selectedPageMetadata{value(node,str("rule"))}
                        key.isBlank() || seen.add(key)
                    }
                }
                "sort" -> {
                    val keyed=result.map{node->node to selectedPageMetadata{value(node,str("rule"))}}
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
                    if(strict)require(parts.size==result.size){"原生连接值含非文本项"}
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
            SourceNetworkTrace.pipeline(stageIndex+1,stage.op,inputCount,result.size)
            }catch(e:CancellationException){throw e}
            catch(e:SourceAccessException){throw e}
            catch(e:Exception){
                SourceNetworkTrace.pipeline(stageIndex+1,stage.op,inputCount,-1)
                throw e
            }
        }
        if(list)return result
        val final=result.mapNotNull { node->
            pipeText(node)?.trim()?.takeIf{it.isNotBlank() && it.length<=65536}
        }
        if(strict)require(final.size==result.size){"原生流程输出存在空值或非标量"}
        return final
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
    fun matcher(obj:JsonObject):Pair<String,String> {
        val match=string(obj,"match")
        require(match in setOf("nonEmpty","empty","equals","notEquals","contains")){"过滤条件无效"}
        val expected=if(match in setOf("nonEmpty","empty")){
            require(!obj.has("value")); ""
        }else string(obj,"value")
        return match to expected
    }
    fun field(raw:JsonElement,depth:Int=0):PipeField {
        require(depth<=2){"映射条件层级超出限制"}
        if(raw.isJsonPrimitive&&raw.asJsonPrimitive.isString){
            val wrapper=JsonObject().apply{add("rule",raw)}
            return PipeField.Select(selector(wrapper,"rule",true))
        }
        val obj=raw.takeIf{it.isJsonObject}?.asJsonObject ?: error("映射字段必须是选择器或声明对象")
        return when {
            obj.has("literal") -> {
                require(obj.keySet()==setOf("literal"));PipeField.Literal(string(obj,"literal"))
            }
            obj.has("variable") -> {
                require(obj.keySet()==setOf("variable"))
                val name=string(obj,"variable");require(pipeFieldName.matches(name)&&!sensitivePipelineKey(name)){"变量名无效"}
                PipeField.Variable(name)
            }
            obj.has("when") -> {
                require(obj.keySet()==setOf("when","then","else"))
                val cond=obj.get("when").takeIf{it.isJsonObject}?.asJsonObject ?: error("条件必须是对象")
                require(cond.keySet().all{it in setOf("rule","match","value")}&&cond.has("rule")&&cond.has("match"))
                val (match,expected)=matcher(cond)
                PipeField.Choose(selector(cond,"rule",true),match,expected,field(obj.get("then"),depth+1),field(obj.get("else"),depth+1))
            }
            obj.has("capture") -> {
                require(obj.keySet()==setOf("rule","capture","group"))
                val compiled=safeRegex(string(obj,"capture"))
                val g=obj.get("group")
                require(g.isJsonPrimitive&&g.asJsonPrimitive.isNumber&&g.toString().matches(Regex("[1-8]"))&&g.asInt<=compiled.matcher("").groupCount()){"映射捕获组无效"}
                PipeField.Select(selector(obj,"rule",true),compiled,g.asInt)
            }
            else -> error("未知映射声明")
        }
    }
    fun fields(obj:JsonObject,max:Int,key:String="fields"):Map<String,PipeField> {
        val values=obj.get(key)?.takeIf{it.isJsonObject}?.asJsonObject ?: error("映射字段必须为对象")
        require(values.size() in 1..max&&values.keySet().all{pipeMappingName.matches(it)&&!sensitivePipelineKey(it)}){"映射字段无效"}
        return values.entrySet().associate{it.key to field(it.value)}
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
        var mapping:Map<String,PipeField> = emptyMap()
        var parentMapping:Map<String,PipeField> = emptyMap()
        when(op) {
            "select" -> {keys(setOf("rule"),setOf("mode"));selector(c,"rule");mode(c)}
            "scriptData","base64Utf8","gzipBase64Utf8","reverse","urlEncode",
            "parseHtml","decodeEntities","percentDecode","base64UrlUtf8","resolveUrl","entries" -> keys()
            "imageCandidate" -> {
                keys(setOf("attributes"))
                val attrs=c.get("attributes").takeIf{it.isJsonArray}?.asJsonArray ?: error("图片属性必须是数组")
                require(attrs.size() in 1..8 && attrs.all{it.isJsonPrimitive&&it.asJsonPrimitive.isString&&validImageCandidateAttribute(it.asString)} &&
                    attrs.map{it.asString}.distinct().size==attrs.size()){"图片属性不安全或重复"}
            }
            "jsonImageCandidate" -> {
                keys(setOf("fields"))
                val names=c.get("fields").takeIf{it.isJsonArray}?.asJsonArray ?: error("图片字段必须是数组")
                require(names.size() in 1..8&&names.all{it.isJsonPrimitive&&it.asJsonPrimitive.isString&&validJsonImageField(it.asString)}&&
                    names.map{it.asString}.distinct().size==names.size()){"图片字段不安全或重复"}
            }
            "children" -> {
                keys(setOf("rule","fields"),setOf("parentFields"))
                selector(c,"rule")
                mapping=fields(c,12)
                if(c.has("parentFields"))parentMapping=fields(c,8,"parentFields")
                require(mapping.keys.intersect(parentMapping.keys).isEmpty()&&mapping.size+parentMapping.size<=16){"父子字段不能重复或超限"}
            }
            "decodeJson" -> {
                keys(emptySet(),setOf("mode","name"))
                val kind=string(c,"mode","json")
                require(kind in setOf("json","assignment","jsonp")){"仅支持公开 JSON 数据包装"}
                if(kind=="json")require(!c.has("name"))
                else require(string(c,"name").matches(Regex("[A-Za-z_$][A-Za-z0-9_$]{0,63}(?:\\.[A-Za-z_$][A-Za-z0-9_$]{0,63}){0,4}"))){"公开 JSON 名称无效"}
            }
            "flatten" -> {
                keys(setOf("depth"))
                val depth=c.get("depth")
                require(depth.isJsonPrimitive&&depth.asJsonPrimitive.isNumber&&depth.toString().matches(Regex("[1-4]"))){"展开层级须为 1–4"}
            }
            "object" -> {keys(setOf("fields"));mapping=fields(c,12)}
            "sequence" -> {
                keys(setOf("countRule"),setOf("start","startRule"))
                selector(c,"countRule",true)
                require(!(c.has("start")&&c.has("startRule"))){"序列起始编号声明冲突"}
                c.get("start")?.let{require(it.isJsonPrimitive&&it.asJsonPrimitive.isNumber&&pipeInteger.matches(it.toString()))}
                if(c.has("startRule"))selector(c,"startRule",true)
            }
            "template" -> {
                keys(setOf("pattern","fields"));mapping=fields(c,8)
                val pattern=string(c,"pattern")
                val placeholders=pipePlaceholder.findAll(pattern).map{it.groupValues[1]}.toSet()
                require(placeholders.isNotEmpty()&&placeholders==mapping.keys&&pipePlaceholder.replace(pattern,"").none{it=='{'||it=='}'}){"模板占位字段无效"}
            }
            "filter" -> {keys(setOf("rule","match"),setOf("value"));selector(c,"rule",true);matcher(c)}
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
        PipelineStage(op,c,nested,mapping,parentMapping)
    })
}
