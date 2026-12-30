package cn.mist.reader

import java.util.Locale
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal enum class AiSourceKind50 { Website, RuleLink, RulePayload, UnknownLink, Invalid }
enum class AiSourceProfile50 { Short, Advanced }

internal fun detectAiSourceKind50(raw:String):AiSourceKind50 {
    val input=raw.trim().removePrefix("\uFEFF").trim()
    if(input.isBlank()||input.length>65_536)return AiSourceKind50.Invalid
    if(input.startsWith("{")||input.startsWith("["))return AiSourceKind50.RulePayload
    val address=safeSubscriptionAddress(input)?:return AiSourceKind50.Invalid
    val url=address.toHttpUrlOrNull()?:return AiSourceKind50.Invalid
    val path=url.encodedPath.lowercase(Locale.ROOT)
    if(path.endsWith(".json")||path.endsWith(".txt")||path.endsWith(".zip")||
        path.contains("/tuyuan/")||path.contains("/tuyuans/")||path.contains("/sources/")
        ||url.queryParameter("format")?.equals("json",true)==true)return AiSourceKind50.RuleLink
    if(path=="/"&&url.querySize==0)return AiSourceKind50.Website
    // A non-root URL may point at a chapter, website index, or rules endpoint;
    // do not fetch it to classify it or guess the user's intention.
    return AiSourceKind50.UnknownLink
}

internal fun aiSourcePromptFromInput50(raw:String,kind:AiSourceKind50,profile:AiSourceProfile50,
    description:String="",feedback:String=""):String {
    val input=raw.trim().removePrefix("\uFEFF").trim()
    require(input.isNotBlank()&&input.length<=65_536)
    require(detectAiSourceKind50(input)!=AiSourceKind50.Invalid)
    return when(kind){
        AiSourceKind50.Website->{
            require(detectAiSourceKind50(input)!=AiSourceKind50.RulePayload)
            nativeSourceAiPrompt(input,description,profile=profile,diagnosticFeedback=feedback)
        }
        AiSourceKind50.RuleLink->{
            require(detectAiSourceKind50(input)!=AiSourceKind50.RulePayload)
            nativeSourceAiPrompt(siteDescription=description,profile=profile,referenceLink=input,diagnosticFeedback=feedback)
        }
        AiSourceKind50.RulePayload->nativeSourceAiPrompt(siteDescription=description,originalRules=input,
            profile=profile,diagnosticFeedback=feedback)
        else->error("请选择输入类型")
    }
}

/** Do not put raw URLs, source IDs, names, query keywords or diagnostic bodies
 * into the AI feedback. The exported diagnostic file remains a separate user action. */
internal fun aiDiagnosticSummary50(h:SourceHealth?):String {
    if(h==null)return ""
    return h.stages.takeLast(16).joinToString("；"){stage->
        val label=stage.label.takeIf{it in setOf("搜索","发现","目录","画页","图片","样本","校验","阅读")} ?: "未知阶段"
        val outcome=stage.outcome.takeIf{it in setOf("通过","未确认","失败","跳过","重试","部分","需要授权","预览","暂不可达")} ?: "未确认"
        "$label：$outcome"
    }
}
