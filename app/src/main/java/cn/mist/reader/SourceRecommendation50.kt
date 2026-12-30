package cn.mist.reader

import com.google.gson.JsonParser
import com.google.gson.JsonObject

/** A feed sample is evidence of a real declared discovery category, not proof of
 * catalogue, page decoding, or entire-site access. Record only counts/fingerprint. */
internal data class SourceRecommendationEvidence50(
    val fingerprint:String,val checkedAt:Long,val availableCount:Int,val defaultCount:Int=0,val defaultCheckedAt:Long=0L
)

internal const val SOURCE_RECOMMENDATION_MAX_AGE_50=30L*24*60*60*1000
private const val MAX_EVIDENCE_ROWS=12_000

internal fun freshRecommendationTime50(at:Long,now:Long):Boolean=
    at>0L&&now>=at&&now-at<=SOURCE_RECOMMENDATION_MAX_AGE_50

internal fun recommendationHealthProof50(p:Provider,h:SourceHealth?,now:Long,defaultDisplay:Boolean=false,fingerprint:String=effectiveSourceFingerprint(p.rules)):Boolean {
    if(h==null||h.fingerprint!=fingerprint)return false
    // Reading attempts can carry forward the old discovery labels in stages.
    // Only a genuine discovery attempt supplies a timestamp; don't extend it
    // every time another chapter is read or a cached picture is decoded.
    val last=h.attempts.asReversed().firstOrNull{a->a.stages.any{it.label=="发现"}}
    fun valid(stages:List<SourceHealthStage>)=stages.any{stage->
        if(stage.label!="发现"||stage.outcome!="通过")false
        else if(!defaultDisplay)true
        else {
            val count=Regex("默认可展示 ([0-9]+)").find(stage.detail)?.groupValues?.get(1)?.toIntOrNull()
            // Legacy successful probe used its old default display filter.
            count==null||count>0
        }
    }
    return if(last!=null)freshRecommendationTime50(last.time,now)&&valid(last.stages)
    else h.attempts.isEmpty()&&freshRecommendationTime50(h.checkedAt,now)&&valid(h.stages)
}

internal fun recommendationEvidence50(p:Provider,h:SourceHealth?,evidence:SourceRecommendationEvidence50?,now:Long,fingerprint:String=effectiveSourceFingerprint(p.rules)):Boolean =
    p.discoveryUsable&&(
        recommendationHealthProof50(p,h,now,fingerprint=fingerprint)||
            evidence?.let{it.fingerprint==fingerprint&&
                freshRecommendationTime50(it.checkedAt,now)&&it.availableCount>0}==true
    )

internal fun defaultRecommendationEvidence50(p:Provider,h:SourceHealth?,evidence:SourceRecommendationEvidence50?,now:Long,fingerprint:String=effectiveSourceFingerprint(p.rules)):Boolean =
    p.active&&p.discoveryUsable&&p.readUsable&&homeSafeSource(p)&&(
        recommendationHealthProof50(p,h,now,defaultDisplay=true,fingerprint=fingerprint)||
            evidence?.let{it.fingerprint==fingerprint&&
                freshRecommendationTime50(it.defaultCheckedAt,now)&&it.defaultCount>0}==true
    )

internal fun validatedRecommendationEvidence50(raw:String?,now:Long):Map<String,SourceRecommendationEvidence50> = runCatching {
    if(raw.isNullOrBlank()||raw.length>3_000_000)return@runCatching emptyMap()
    val tree=JsonParser.parseString(raw)
    if(!tree.isJsonObject)return@runCatching emptyMap()
    tree.asJsonObject.entrySet().take(MAX_EVIDENCE_ROWS).mapNotNull{(id,element)->runCatching {
        val o=element.asJsonObject
        val fp=o.get("fingerprint").asString
        val time=o.get("checkedAt").asLong
        val count=o.get("availableCount").asInt
        val defaultCount=o.get("defaultCount")?.asInt ?: 0
        val defaultAt=o.get("defaultCheckedAt")?.asLong ?: 0L
        if(id.isNotBlank()&&id.length<=1024&&fp.matches(Regex("[0-9a-f]{64}"))&&
            count in 1..4000&&defaultCount in 0..count&&freshRecommendationTime50(time,now))id to SourceRecommendationEvidence50(fp,time,count,defaultCount,defaultAt.takeIf{freshRecommendationTime50(it,now)}?:0L)
        else null
    }.getOrNull()}.toMap()
}.getOrDefault(emptyMap())

/** Explicit names survive minified APKs and avoid persisting an unbounded map. */
internal fun encodeRecommendationEvidence50(values:Map<String,SourceRecommendationEvidence50>):String {
    val out=JsonObject()
    var chars=2
    for((id,value) in values.entries.sortedByDescending{it.value.checkedAt}.take(MAX_EVIDENCE_ROWS)){
        if(id.isBlank()||id.length>1024)continue
        val node=JsonObject().apply{
            addProperty("fingerprint",value.fingerprint)
            addProperty("checkedAt",value.checkedAt)
            addProperty("availableCount",value.availableCount)
            addProperty("defaultCount",value.defaultCount)
            addProperty("defaultCheckedAt",value.defaultCheckedAt)
        }
        val estimated=com.google.gson.Gson().toJson(id).length+node.toString().length+2
        if(chars+estimated>2_900_000)break
        out.add(id,node);chars+=estimated
    }
    return out.toString()
}
