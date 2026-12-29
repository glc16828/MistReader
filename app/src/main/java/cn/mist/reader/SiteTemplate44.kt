package cn.mist.reader

import com.google.gson.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.io.IOException

/** Conservative public HTML template recognition. Only observed links/attributes,
 * no script execution, hidden endpoints, login, or access-control circumvention.
 * A candidate is a structural match, NOT decoded reader content or authorization. */
internal data class SiteTemplateResult(val candidate:Provider?=null,val reason:String)
private val templateCards=listOf("article.comic","article.manga",".comic-card",".manga-card",
    ".comic-list .comic-item",".manga-list .manga-item","[data-comic-id]","[data-manga-id]")
private val templateNames=listOf("h2","h3",".comic-title",".manga-title",".title")
private val templateChapters=listOf(".chapter-list a[href]","#chapter-list a[href]",
    ".chapters a[href]","[data-chapter-list] a[href]",".chapter-items a[href]")
private val templatePages=listOf(".comic-reader img",".manga-reader img",".reader-content img",
    "#reader-content img",".chapter-images img","#chapter-images img","[data-reader-pages] img")

internal fun samePublicStructureUrl(origin:String,raw:String):String? {
    val base=origin.toHttpUrlOrNull() ?: return null
    val url=raw.toHttpUrlOrNull() ?: return null
    if(!base.isHttps || !url.isHttps || url.host!=base.host||url.port!=base.port ||
        url.username.isNotBlank()||url.password.isNotBlank()||url.query!=null||url.fragment!=null)return null
    return publicSourceWebsite(Provider(mapOf("bookSourceUrl" to url.toString())))
}

internal fun rebuildPublicSiteTemplate(target:NativeSiteRebuildTarget,authorized:Boolean,
    fetch:(String,Int)->NativeSiteFixtureResponse):SiteTemplateResult {
    if(!authorized)return SiteTemplateResult(reason="未确认公开网站结构访问")
    val site=samePublicStructureUrl(target.website,target.website)
        ?: return SiteTemplateResult(reason="仅支持不含凭据和查询参数的公开 HTTPS 站点")
    fun doc(raw:String):Document {
        if(Thread.currentThread().isInterrupted)throw java.util.concurrent.CancellationException("已取消网页分析")
        val input=samePublicStructureUrl(site,raw) ?: throw IOException("样本链接不在已确认站点")
        val response=fetch(input,512_000)
        val final=samePublicStructureUrl(site,response.finalUrl) ?: throw IOException("样本跳转到其他站点")
        require(response.body.length<=512_000){"样本过大"}
        val html=Jsoup.parse(response.body,final)
        // Explicit chapter restriction: stop here, never search for another endpoint.
        require(detectSourcePageRestriction(html)==null){"样本需要授权，未继续访问"}
        require(!html.title().contains("验证码")&&!html.title().contains("访问验证")&&
            !html.title().contains("Just a moment",true)){"样本需要访问验证"}
        html.select("script,iframe,object,embed,template").remove()
        return html
    }
    fun Element.verifiedLink():String? = samePublicStructureUrl(site,absUrl("href"))
    fun usableImage(el:Element,attribute:String):String? = absolute(el.baseUri(),el.attr(attribute)).takeIf {
        it.isNotBlank() && it.startsWith("https://") && publicSourceWebsite(Provider(mapOf("bookSourceUrl" to it)))!=null
    }
    return try {
        val home=doc(site)
        // Use observed repeated semantic cards. Ignore arbitrary navigation links, no inferred endpoint.
        data class Cards(val selector:String,val title:String,val image:String,val links:List<String>)
        val cards=templateCards.asSequence().mapNotNull{selector->
            val rows=home.select(selector).take(40)
            if(rows.size<2)return@mapNotNull null
            for(titleSelector in templateNames)for(attribute in listOf("data-src","src")) {
                val matches=rows.mapNotNull { row ->
                    val title=row.selectFirst(titleSelector)?.text().orEmpty()
                    val link=row.selectFirst("a[href]")?.verifiedLink()
                    val cover=row.selectFirst("img[$attribute]")?.let { usableImage(it,attribute) }
                    if(title.isBlank() || title.length>200 || link==null || cover==null || title in setOf("首页","登录","更多","下一页"))null else link
                }
                if(matches.size==rows.size && matches.distinct().size>=2)
                    return@mapNotNull Cards(selector,titleSelector,attribute,matches.distinct())
            }
            null
        }.firstOrNull() ?:return SiteTemplateResult(reason="主页未识别到可靠重复漫画卡片；请用 AI 制源提供公开结构")
        val work=doc(cards.links.first())
        val chapterSelector=templateChapters.firstOrNull { selector ->
            val hits=work.select(selector).take(100)
            val links=hits.mapNotNull { it.verifiedLink()?.takeIf{_->it.text().isNotBlank()} }
            links.size==hits.size && links.distinct().size>=2
        } ?:return SiteTemplateResult(reason="未识别到可靠章节列表；需明确目录选择器")
        val chapterUrl=work.select(chapterSelector).asSequence().mapNotNull { it.verifiedLink() }
            .firstOrNull() ?:return SiteTemplateResult(reason="目录无同站公开章节地址")
        val reader=doc(chapterUrl)
        var pageRule:String?=null
        for(selector in templatePages) {
            val nodes=reader.select(selector).take(200)
            if(nodes.isEmpty())continue
            for(attr in listOf("data-src","src")) {
                val urls=nodes.mapNotNull{usableImage(it,attr)}
                if(urls.size==nodes.size && urls.distinct().size>=2) {
                    pageRule="@css:$selector@$attr";break
                }
            }
            if(pageRule!=null)break
        }
        val rule=pageRule ?:return SiteTemplateResult(reason="未识别到两个不同的公开画页地址；单图或动态页需人工核对")
        val fields=linkedMapOf(
            "bookSourceName" to (target.name.trim().take(100).ifBlank{"网页重建候选"}),
            "bookSourceUrl" to site,"bookSourceType" to "comic",
            "sourceRemark" to "公开网页结构重建，样本地址已匹配，阅读需校验",
            "ruleRecommendUrl" to site,
            "ruleRecommendList" to "@css:${cards.selector}",
            "ruleRecommendName" to "@css:${cards.title}@text",
            "ruleRecommendNoteUrl" to "@css:a[href]@href",
            "ruleRecommendCoverUrl" to "@css:img[${cards.image}]@${cards.image}",
            "ruleChapterList" to "@css:$chapterSelector","ruleChapterName" to "text",
            "ruleContentUrl" to "href","ruleBookContent" to rule
        )
        val json=JsonObject().apply {addProperty("format","mist-source");addProperty("version",2)
            add("rules",JsonObject().apply {fields.forEach{(k,v)->addProperty(k,v)}})}.toString()
        val p=importSourceBatch(json).accepted.singleOrNull()?.takeIf{it.usable && it.discoveryUsable && it.readUsable}
            ?:return SiteTemplateResult(reason="识别到结构，但未通过原生声明式编译")
        // Recheck with the real parsing engine. No image request is made here.
        val feed=discoveryFeeds(p.copy(active=true)).singleOrNull()
            ?:return SiteTemplateResult(reason="重建推荐声明无法解析")
        val discovered=Network.discoveryBooks(p,feed,home,home.baseUri())
        val rawChapters=Rules.values(work,p["ruleChapterList"],true)
        val chapters=rawChapters.mapNotNull{
            samePublicStructureUrl(site,absolute(work.baseUri(),Rules.value(it,p.contentUrlRule)))
        }
        val rawPages=Rules.values(reader,p["ruleBookContent"])
        val pages=rawPages.mapNotNull{
            val url=absolute(reader.baseUri(),it.toString())
            url.takeIf{url.startsWith("https://") && publicSourceWebsite(Provider(mapOf("bookSourceUrl" to url)))!=null}
        }
        if(discovered.size<2||discovered.any{!homeSafeBook(it)||samePublicStructureUrl(site,it.url)==null}||
            chapters.size!=rawChapters.size||chapters.distinct().size<2||pages.size!=rawPages.size||pages.distinct().size<2)
            SiteTemplateResult(reason="模板候选与原生实际规则输出不一致")
        else SiteTemplateResult(p,"网页结构重建候选：推荐、目录、画页地址匹配，未下载图片，尚未确认阅读；未验证搜索")
    } catch(e:java.util.concurrent.CancellationException){throw e}
    catch(e:Exception){SiteTemplateResult(reason="网页重建未完成："+sourceDiagnostic(e.message))}
}

/** Replace only the exact original rejected slot; preserve pack total and existing variants. */
internal fun applyRebuiltSource(report:SourceImportBatch,target:NativeSiteRebuildTarget,result:SiteTemplateResult):SourceImportBatch {
    val slot=report.rejected.firstOrNull{it.index==target.index} ?: return report
    val candidate=result.candidate?.takeIf{it.usable}?.let{p->p.copy(rules=p.rules+mapOf(
        "sourceImportFormat" to "网页结构重建","sourceImportNote" to result.reason))}
    if(candidate==null)return report.copy(rejected=report.rejected.map{
        if(it.index==slot.index)it.copy(reason=(it.reason.take(100)+"；"+auditText(result.reason,110)).take(220))else it
    })
    val duplicate=report.accepted.any{it.remoteIdentity==candidate.remoteIdentity}
    return report.copy(accepted=if(duplicate)report.accepted else report.accepted+candidate,
        rejected=report.rejected.filterNot{it.index==slot.index},
        duplicateCount=report.duplicateCount+if(duplicate)1 else 0,
        itemIndices=if(duplicate)report.itemIndices else report.itemIndices+(candidate.id to slot.index))
}
