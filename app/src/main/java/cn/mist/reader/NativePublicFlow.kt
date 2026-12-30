package cn.mist.reader

import com.google.gson.JsonObject
import com.google.gson.JsonElement
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.net.URLDecoder
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit

/** Rules are declarations for ordinary public responses only. This file contains
 * no independent HTTP client, script interpreter, credential/code execution,
 * arbitrary method or headers. The Network layer supplies guarded HTTPS GETs. */
private val publicFlowKey=Regex("rule(?:Search|Chapter|Content|Recommend|Recommendation|Rank|Ranking|Category|Classification|Update|Latest|Find|Discover|Discovery|Explore)(?:Paging|RequestSteps)")
internal fun isPublicFlowJsonField(key:String,value:JsonElement):Boolean = publicFlowKey.matches(key)&&
    (key.endsWith("Paging")&&value.isJsonObject||key.endsWith("RequestSteps")&&value.isJsonArray)
private val publicFlowName=Regex("[A-Za-z_][A-Za-z0-9_]{0,31}")
private val publicFlowInteger=Regex("[0-9]{1,7}")
private const val PUBLIC_READ_STEP_LIMIT=5
private val publicCursor=Regex("[A-Za-z0-9._~-]{1,96}")
private val publicPagingKeys=setOf("page","p","pageno","pageindex","pagenum","currentpage","offset","start","cursor","after","nextcursor")
private val sensitiveSelectorPart=Regex("(?i)(?:^|[^a-z0-9_])(?:authorization|cookie|password|passwd|sessionid|access[_-]?token|refresh[_-]?token|api[_-]?key|auth[_-]?token|token|secret|signature|sig|jwt)(?:$|[^a-z0-9_])")
private val publicSensitiveKeys=setOf("auth","authorization","cookie","cookie2","credential","credentials",
    "password","passwd","session","sessionid","secret","apikey","accesskey","accesstoken","refreshtoken",
    "token","signature","sig","jwt","login","authkey","authtoken","ticket")
internal fun sensitivePipelineKey(raw:String):Boolean {
    val key=raw.lowercase().filter(Char::isLetterOrDigit)
    return key in publicSensitiveKeys || key.endsWith("token") || key.endsWith("signature") || key.endsWith("password")
}
private fun safePublicQuery(url:String):Boolean {
    val parsed=url.toHttpUrlOrNull() ?: return false
    if(parsed.username.isNotEmpty()||parsed.password.isNotEmpty()||parsed.fragment!=null)return false
    return parsed.queryParameterNames.none { raw->
        var key=raw
        (0..2).any {
            val bad=sensitivePipelineKey(key)
            key=runCatching{URLDecoder.decode(key,"UTF-8")}.getOrDefault(key)
            bad
        }
    }
}
/** Validated template output may be a plain scalar or a public path. It must not
 * produce credentialed URL or executable markup. HTTP scope for chained fetches
 * is checked separately against the actual source origin. */
internal fun safePipelineGeneratedValue(value:String):Boolean {
    if(value.isBlank()||value.length>65536||value.any(Char::isISOControl)||Provider.unsafe.containsMatchIn(value)||
        value.contains("{{")||value.contains("}}")||value.contains("@get:",true))return false
    if(value.contains("://")||value.startsWith('/')||value.contains('?')) {
        val url=absolute("https://fixture.invalid/",value)
        if(url.isBlank()||!safePublicQuery(url))return false
        // Newly generated network paths use HTTPS. Plain relative paths inherit
        // the known origin when consumed, not the placeholder origin here.
        if(!url.startsWith("https://"))return false
    }
    return true
}

private fun publicFlowString(obj:JsonObject,key:String,required:Boolean=true):String {
    val item=obj.get(key) ?: if(required)error("缺少公开流程字段：$key")else return ""
    require(item.isJsonPrimitive&&item.asJsonPrimitive.isString){"公开流程字段必须是字符串"}
    return item.asString.also{
        require(it.length in 1..4096&&!it.any(Char::isISOControl)&&!Provider.unsafe.containsMatchIn(it)&&
            !it.contains("@header:",true)&&!it.contains("@put:",true)&&!it.contains("@charset:",true)){"公开流程字段不安全"}
    }
}
private fun publicFlowSelector(obj:JsonObject,key:String,required:Boolean=true):String=publicFlowString(obj,key,required).also {
    if(it.isNotBlank()){require(!sensitiveSelectorPart.containsMatchIn(it)){"公开流程选择器涉及凭据字段"};validateSelection(it)}
}
private fun publicFlowCheck(deadline:Long) {
    if(Thread.currentThread().isInterrupted)throw CancellationException("公开数据流程已取消")
    if(System.nanoTime()>deadline)throw IOException("公开数据流程超时")
}

internal data class PublicReadStep(val select:String,val bind:Map<String,String>)
internal data class PublicReadResponse(val node:Any,val address:String,val variables:Map<String,String>)

/** Ordered links must be explicit selectors or declared templates with a
 * response-derived field. A constant URL is not a response link. */
internal fun parsePublicReadSteps(raw:String):List<PublicReadStep> {
    require(raw.length in 1..4096){"公开请求步骤过长"}
    val rows=boundedStrictJson(raw)?.takeIf{it.isJsonArray}?.asJsonArray ?: error("公开请求步骤必须是严格 JSON 数组")
    require(rows.size() in 1..PUBLIC_READ_STEP_LIMIT){"公开请求最多五步（含变量绑定）"}
    return rows.map { row->
        val obj=row.takeIf{it.isJsonObject}?.asJsonObject ?: error("公开请求步骤必须是对象")
        require(obj.keySet().all{it in setOf("select","bind")}&&(obj.has("select")||obj.has("bind"))){"公开请求步骤包含未知字段"}
        val select=publicFlowSelector(obj,"select",false)
        if(select.startsWith("http",true)){
            require(select.contains("@get:{",true)||select.contains("{\$")){"必须来自公开响应的链接或数据模板"}
        }
        val bind=obj.get("bind")?.let{ rawBind->
            val map=rawBind.takeIf{it.isJsonObject}?.asJsonObject ?: error("公开变量必须是对象")
            require(map.size() in 1..8&&map.keySet().all{publicFlowName.matches(it)&&!sensitivePipelineKey(it)}){"公开变量名无效"}
            map.keySet().associateWith{publicFlowSelector(map,it)}
        }.orEmpty()
        PublicReadStep(select,bind)
    }
}

internal fun guardedFlowAddress(origin:String,raw:String):String? =
    samePublicPipelineUrl(origin,raw)?.takeIf(::safePublicQuery)

/** Read-only, same-origin resolver. Each selected step must produce exactly one
 * link, all responses remain within the original HTTPS origin. Reject loops,
 * login/paid states, multiple or absent URLs and incomplete chains. */
internal fun runPublicReadSteps(first:Pair<Any,String>,origin:String,steps:List<PublicReadStep>,
    inherited:Map<String,String> = emptyMap(),fetch:(String,String)->Pair<Any,String>):PublicReadResponse {
    require(steps.size in 1..PUBLIC_READ_STEP_LIMIT)
    var current=first
    val variables=inherited.filterKeys{publicFlowName.matches(it)&&!sensitivePipelineKey(it)}.filterValues{it.length<=512}.toMutableMap()
    val firstAddress=guardedFlowAddress(origin,first.second) ?: throw IOException("公开请求必须为同源 HTTPS")
    val seen=hashSetOf(firstAddress)
    val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(45)
    for((stepIndex,step) in steps.withIndex()){
        publicFlowCheck(deadline)
        val (node,address)=current
        guardedFlowAddress(origin,address) ?: throw IOException("公开请求必须为同源 HTTPS")
        detectSourcePageRestriction(node)?.let{throw SourceAccessException(it)}
        for((name,selector) in step.bind){
            val values=Rules.values(node,selector,false,variables,address).map{it.toString()}.distinct()
            require(values.size==1){"公开变量需要唯一有效值"}
            val value=values.single()
            require(value.isNotBlank()&&value.length<=512&&!value.any(Char::isISOControl)&&safePipelineGeneratedValue(value)){"公开变量未解析或不安全"}
            require(name in variables||variables.size<16){"公开变量数量超出限制"}
            variables[name]=value
        }
        // A binding-only stage can extract values from the final response without
        // synthesizing another request. It still consumes one of the bounded stages.
        if(step.select.isBlank()){
            SourceNetworkTrace.publicFlow(stepIndex+1,step.bind.size,false)
            continue
        }
        val candidates=Rules.values(node,step.select,false,variables,address).map{it.toString()}.distinct()
        require(candidates.size==1){"公开请求需要唯一有效链接"}
        val next=guardedFlowAddress(origin,absolute(address,candidates.single())) ?: throw IOException("公开请求地址无效或不安全")
        if(next in seen)throw IOException("公开请求循环")
        current=fetch(next,address)
        val final=guardedFlowAddress(origin,current.second) ?: throw IOException("公开请求返回其他站点")
        if(final in seen)throw IOException("公开请求重定向循环")
        seen+=next
        seen+=final
        detectSourcePageRestriction(current.first)?.let{throw SourceAccessException(it)}
        SourceNetworkTrace.publicFlow(stepIndex+1,step.bind.size,true)
        publicFlowCheck(deadline)
    }
    return PublicReadResponse(current.first,current.second,variables.toMap())
}

/** Structured pagination modifies a declared ordinary query parameter on the
 * already-observed HTTPS resource. No guessed endpoints, signatures, offsets,
 * new request types or unrelated parameters. */
internal data class PublicPaging(
    val mode:String,val parameter:String,val currentRule:String="",val totalRule:String="",
    val first:Int=1,val nextRule:String="",val hasMoreRule:String="",val pageSizeRule:String="",val itemTotalRule:String=""
) {
    private fun scalar(node:Any,rule:String,vars:Map<String,String>,address:String):String {
        val values=Rules.values(node,rule,false,vars,address).map{it.toString()}.distinct()
        require(values.size<=1){"结构化分页字段存在多个不同值"}
        return values.singleOrNull().orEmpty()
    }
    private fun count(node:Any,rule:String,label:String,vars:Map<String,String>,address:String):Int =
        scalar(node,rule,vars,address).let{
            require(publicFlowInteger.matches(it)){"结构化分页缺少有效$label"}
            it.toInt()
        }
    internal fun declaredTotal(node:Any,address:String,vars:Map<String,String>):Int? =
        if(mode=="page"||mode=="offset")count(node,totalRule,"总数量",vars,address)else null
    internal data class OffsetEvidence(val offset:Int,val total:Int,val size:Int) {
        val expectedCount:Int get()=minOf(size,total-offset)
    }
    internal fun offsetEvidence(node:Any,address:String,vars:Map<String,String>):OffsetEvidence? {
        if(mode!="offset")return null
        val offset=count(node,currentRule,"当前偏移",vars,address)
        val total=count(node,totalRule,"总条数",vars,address)
        val size=count(node,pageSizeRule,"页大小",vars,address)
        require(offset in 0..total&&total<=1_000_000&&size in 1..4000){"公开偏移分页字段无效"}
        return OffsetEvidence(offset,total,size)
    }
    internal data class PageCountEvidence(val current:Int,val pages:Int,val items:Int,val size:Int,val first:Int){
        val expectedCount:Int get()=minOf(size,(items.toLong()-(current-first).toLong()*size).coerceAtLeast(0L).toInt())
    }
    internal fun pageCountEvidence(node:Any,address:String,vars:Map<String,String>):PageCountEvidence? {
        if(mode!="page"||itemTotalRule.isBlank())return null
        val current=count(node,currentRule,"当前页",vars,address)
        val pages=count(node,totalRule,"总页数",vars,address)
        val items=count(node,itemTotalRule,"总条数",vars,address)
        val size=count(node,pageSizeRule,"页大小",vars,address)
        require(size in 1..4000&&items in 0..1_000_000){"公开页码条数超出限制"}
        val calculated=(items.toLong()+size-1L)/size
        require(pages.toLong()==calculated || items==0&&pages==1){"公开总页数和总条数不一致"}
        require(current>=first&& (if(pages==0)current==first else current.toLong()<first.toLong()+pages)){"公开页码超出范围"}
        return PageCountEvidence(current,pages,items,size,first)
    }
    fun next(node:Any,address:String,origin:String,vars:Map<String,String>):String? {
        val safe=guardedFlowAddress(origin,address)?.toHttpUrlOrNull() ?: throw IOException("结构化分页必须为同源 HTTPS")
        fun scalar(rule:String):String=scalar(node,rule,vars,address)
        val previous=safe.queryParameterValues(parameter)
        require(previous.size<=1){"结构化分页参数重复"}
        fun number(rule:String,label:String)=count(node,rule,label,vars,address)
        val next=when(mode) {
            "page" -> {
                val current=number(currentRule,"当前页")
                val total=number(totalRule,"总页数")
                pageCountEvidence(node,address,vars)
                require(current>=first&&total<=1_000_000){"结构化分页数值无效"}
                // A first empty page is legitimate; no further request.
                require(previous.singleOrNull()==current.toString()){"当前页参数与公开响应不一致"}
                if(total==0&&current==first)return null
                val last=first.toLong()+total-1
                require(current<=last){"当前页超过总页数"}
                if(current.toLong()==last)return null
                (current+1).toString()
            }
            "offset" -> {
                val (offset,total,size)=requireNotNull(offsetEvidence(node,address,vars))
                require(previous.singleOrNull()==offset.toString()){"偏移分页与当前公开响应不一致"}
                val following=offset.toLong()+size
                if(following>=total)return null
                following.toString()
            }
            "cursor" -> {
                if(hasMoreRule.isNotBlank()){
                    when(scalar(hasMoreRule)){"false","0"->return null;"true","1"->Unit;else->error("游标分页缺少有效继续标识")}
                }
                val value=scalar(nextRule)
                if(value.isBlank()){
                    if(hasMoreRule.isNotBlank())error("游标分页缺少下一游标")
                    return null
                }
                require(publicCursor.matches(value)){"游标格式无效或超出限制"}
                value
            }
            else -> error("未知结构化分页模式")
        }
        require(previous.singleOrNull()!=next){"结构化分页游标重复，目录或画页尚未完整"}
        val builder=safe.newBuilder().query(null)
        var replaced=false
        for(i in 0 until safe.querySize) {
            val name=safe.queryParameterName(i)
            if(name==parameter){builder.addQueryParameter(name,next);replaced=true}
            else builder.addQueryParameter(name,safe.queryParameterValue(i))
        }
        if(!replaced)builder.addQueryParameter(parameter,next)
        return builder.build().toString().let{guardedFlowAddress(origin,it)}
            ?: throw IOException("结构化分页地址无效")
    }
}

internal fun parsePublicPaging(raw:String):PublicPaging {
    require(raw.length in 1..4096){"结构化分页规则过长"}
    val obj=boundedStrictJson(raw)?.takeIf{it.isJsonObject}?.asJsonObject ?: error("结构化分页必须为严格 JSON 对象")
    val mode=publicFlowString(obj,"mode")
    val param=publicFlowString(obj,"parameter")
    require(param.lowercase() in publicPagingKeys&&!sensitivePipelineKey(param)){"分页参数不是受支持的公开页码或游标字段"}
    return when(mode) {
        "page"->{
            require(obj.keySet().all{it in setOf("mode","parameter","currentRule","totalRule","first","pageSizeRule","itemTotalRule")}){"页码分页包含未知字段"}
            require(param.lowercase() !in setOf("cursor","after","nextcursor","offset","start")){"页码分页需使用页码字段"}
            val first=obj.get("first")?.let{require(it.isJsonPrimitive&&it.asJsonPrimitive.isNumber&&it.toString() in setOf("0","1"));it.asInt}?:1
            require(obj.has("pageSizeRule")==obj.has("itemTotalRule")){"页码条数验证需同时声明页大小和总条数"}
            PublicPaging(mode,param,publicFlowSelector(obj,"currentRule"),publicFlowSelector(obj,"totalRule"),first,
                pageSizeRule=publicFlowSelector(obj,"pageSizeRule",false),itemTotalRule=publicFlowSelector(obj,"itemTotalRule",false))
        }
        "offset"->{
            require(obj.keySet().all{it in setOf("mode","parameter","currentRule","totalRule","pageSizeRule")}){"偏移分页包含未知字段"}
            require(param.lowercase() in setOf("offset","start")){"偏移分页只能使用 offset 或 start"}
            PublicPaging(mode,param,publicFlowSelector(obj,"currentRule"),publicFlowSelector(obj,"totalRule"),
                first=0,pageSizeRule=publicFlowSelector(obj,"pageSizeRule"))
        }
        "cursor"->{
            require(obj.keySet().all{it in setOf("mode","parameter","nextRule","hasMoreRule")}){"游标分页包含未知字段"}
            require(param.lowercase() in setOf("cursor","after","nextcursor","offset","start")){"游标分页需使用游标字段"}
            PublicPaging(mode,param,nextRule=publicFlowSelector(obj,"nextRule"),hasMoreRule=publicFlowSelector(obj,"hasMoreRule",false))
        }
        else->error("结构化分页模式仅支持 page/cursor/offset")
    }
}

/** Strictly bounded traversal, preserving returned page order. A chapter
 * requires every returned page; do not silently claim completeness when the
 * server indicates more pages beyond the budget. */
internal fun <T> publicStructuredPages(first:Pair<Any,String>,origin:String,paging:PublicPaging,limit:Int,
    vars:Map<String,String>,fetch:(String,String)->Pair<Any,String>,parse:(Any,String)->List<T>):List<T> {
    require(limit in 1..24)
    var current=first
    val seen=hashSetOf<String>()
    val out=mutableListOf<T>()
    var expectedParameter:String?=null
    var totalEvidence:Int?=null
    var itemTotalEvidence:Int?=null
    var pageSizeEvidence:Int?=null
    val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(55)
    repeat(limit){index->
        publicFlowCheck(deadline)
        val (node,address)=current
        val safe=guardedFlowAddress(origin,address) ?: throw IOException("分页返回其他站点")
        if(!seen.add(safe))throw IOException("结构化分页循环")
        if(index>0)require(safe.toHttpUrlOrNull()?.queryParameter(paging.parameter)==expectedParameter){"分页重定向改变了声明页码或游标"}
        detectSourcePageRestriction(node)?.let{throw SourceAccessException(it)}
        val total=paging.declaredTotal(node,address,vars)
        if(index==0)totalEvidence=total
        else require(totalEvidence==total){"公开分页总数量在读取期间发生变化"}
        val parsed=parse(node,address)
        val offset=paging.offsetEvidence(node,address,vars)
        if(offset!=null) {
            if(index==0)require(offset.offset==0){"完整目录或画页的偏移分页必须从零开始"}
            require(parsed.size==offset.expectedCount){"公开偏移分页条目数量不完整"}
        }
        val pageCount=paging.pageCountEvidence(node,address,vars)
        if(pageCount!=null){
            if(index==0){itemTotalEvidence=pageCount.items;pageSizeEvidence=pageCount.size}
            else require(itemTotalEvidence==pageCount.items&&pageSizeEvidence==pageCount.size){"公开总条数或页大小在读取期间变化"}
            require(parsed.size==pageCount.expectedCount){"公开页码分页条目数量不完整"}
        }
        if(index==0&&paging.mode=="page"){
            val start=safe.toHttpUrlOrNull()?.queryParameter(paging.parameter)
            require(start==paging.first.toString()){"完整目录或画页必须从声明的首页开始"}
        }
        require(out.size+parsed.size<=4000){"分页结果数量超出限制"}
        out+=parsed
        val next=paging.next(node,address,origin,vars)
        if(next==null){
            if(paging.mode=="offset")require(out.size==totalEvidence){"公开偏移分页结果尚未完整"}
            if(itemTotalEvidence!=null)require(out.size==itemTotalEvidence){"公开页码分页结果尚未完整"}
            return out
        }
        require(parsed.isNotEmpty()){"公开分页声明还有下一页，但本页未取得任何有效条目"}
        require(next !in seen){"结构化分页循环"}
        require(index<limit-1){"结构化分页超过上限，目录或画页尚未完整"}
        expectedParameter=next.toHttpUrlOrNull()?.queryParameter(paging.parameter)
        current=fetch(next,address)
    }
    return out
}
internal fun publicStructuredResponse(first:Pair<Any,String>,origin:String,paging:PublicPaging,page:Int,
    vars:Map<String,String>,fetch:(String,String)->Pair<Any,String>):Pair<Any,String>? {
    require(page in 1..10){"结构化分页超过上限"}
    var current=first
    val seen=hashSetOf<String>()
    var expectedParameter:String?=null
    var totalEvidence:Int?=null
    var itemTotalEvidence:Int?=null
    var pageSizeEvidence:Int?=null
    val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(45)
    repeat(page){index->
        publicFlowCheck(deadline)
        val (node,address)=current
        val safe=guardedFlowAddress(origin,address) ?: throw IOException("分页返回其他站点")
        require(seen.add(safe)){"结构化分页循环"}
        if(index>0)require(safe.toHttpUrlOrNull()?.queryParameter(paging.parameter)==expectedParameter){"分页重定向改变了声明页码或游标"}
        detectSourcePageRestriction(node)?.let{throw SourceAccessException(it)}
        val total=paging.declaredTotal(node,address,vars)
        val evidence=paging.pageCountEvidence(node,address,vars)
        if(index==0){
            totalEvidence=total;itemTotalEvidence=evidence?.items;pageSizeEvidence=evidence?.size
        }else require(totalEvidence==total&&itemTotalEvidence==evidence?.items&&pageSizeEvidence==evidence?.size){"公开分页数量在读取期间发生变化"}
        val following=paging.next(node,address,origin,vars)
        if(index==page-1)return current
        val next=following ?: return null
        require(next !in seen){"结构化分页循环"}
        expectedParameter=next.toHttpUrlOrNull()?.queryParameter(paging.parameter)
        current=fetch(next,address)
    }
    return null
}
