package cn.mist.reader

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.nodes.Element

/**
 * Deterministic selection of an image URL already advertised by the public page.
 * No fabricated URLs, image download, decryption, JS, or browser state.
 * A source explicitly chooses the lazy-loading attributes in preference order.
 */
private val candidatesAttribute=Regex("[a-zA-Z][a-zA-Z0-9_-]{0,63}")
internal fun validImageCandidateAttribute(name:String):Boolean =
    candidatesAttribute.matches(name) && (name in setOf("src","srcset") ||
        name.startsWith("data-") && !sensitivePipelineKey(name.removePrefix("data-")) &&
            !Regex("(?i)token|signature|password|cookie|secret|auth|credential|session|api[_-]?key|access[_-]?key|ticket|jwt").containsMatchIn(name))

internal fun resolvePublicDataUrl(raw:String,pageUrl:String):String? {
    if(raw.length !in 1..8192 || raw.any(Char::isISOControl) || !safePipelineGeneratedValue(raw))return null
    val address=absolute(pageUrl,raw).takeIf(String::isNotBlank) ?: return null
    val parsed=address.toHttpUrlOrNull() ?: return null
    if(!parsed.isHttps || parsed.fragment!=null || !safePipelineGeneratedValue(address))return null
    return address
}

/** Common explicit srcset subset: bare URL, integer width, or decimal density.
 * Mixed descriptors, commas within URLs, data URIs, and duplicate densities
 * are ambiguous and rejected. Pick the highest stated quality within one set.
 */
private fun responsiveImage(raw:String,pageUrl:String):String? {
    if(raw.length !in 1..65536 || raw.contains("data:",true)||Regex(",\\S").containsMatchIn(raw))return null
    val chunks=raw.split(',')
    if(chunks.size !in 1..64)return null
    data class Candidate(val url:String,val type:Char,val quality:Double)
    val rows=chunks.map { chunk ->
        val parts=chunk.trim().split(Regex("\\s+"))
        if(parts.size !in 1..2)return null
        val url=resolvePublicDataUrl(parts[0],pageUrl) ?: return null
        val descriptor=parts.getOrNull(1).orEmpty()
        val (kind,quality)=when {
            descriptor.isEmpty()-> 'x' to 1.0
            descriptor.matches(Regex("[1-9][0-9]{0,4}w")) -> 'w' to descriptor.dropLast(1).toDouble()
            descriptor.matches(Regex("[0-9]{1,2}(?:\\.[0-9]{1,3})?x")) -> 'x' to descriptor.dropLast(1).toDouble()
            else->return null
        }
        if(quality<=0)return null
        Candidate(url,kind,quality)
    }
    if(rows.map{it.type}.distinct().size!=1 || rows.map{it.quality}.distinct().size!=rows.size)return null
    return rows.maxByOrNull{it.quality}?.url
}

internal fun publicImageCandidate(node:Any,attributes:List<String>,pageUrl:String):String? {
    val element=node as? Element ?: return null
    require(element.normalName() in setOf("img","source")){"图片候选必须从 img/source 节点提取"}
    for(attribute in attributes) {
        val raw=element.attr(attribute).trim()
        if(raw.isBlank())continue
        val candidate=if(attribute.endsWith("srcset",true))responsiveImage(raw,pageUrl)
            else resolvePublicDataUrl(raw,pageUrl)
        if(candidate!=null)return candidate
    }
    return null
}
