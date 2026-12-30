package cn.mist.reader

import com.google.gson.JsonElement
import java.net.URLDecoder

/** Backups are portable reading data, never a dump of SharedPreferences or credentials. */
internal val portablePreferenceKeys = setOf(
    "dark","lens","immersive","awake","volume","showPage","gap","flip","mode","light","manual",
    "wifiOnly","autoBackup","updateFrequency","appearance_theme","appearance_quality",
    "appearance_palette","appearance_compact","appearance_search_merged","appearance_pure_black","reader.profile","reader.bookProfiles",
    "reader.scrolls","reader.ratios","cacheLimitMb","searchConcurrency","shelfSort",
    "interfaceHaptics","reduceMotionPreference",
    "resumeOnStartup","remindFavorite","readerAlwaysOn","readerShowStatusBar",ReaderBottomInfoKey501,"readerShowTime","readerShowPageNumber","readerAutoCrop","readerVolumePaging","readerSmartSwitch","smartSourceValidation"
)

private val credentialAssignment = Regex(
    """(?i)(?:^|[?&#,;\s{|"'])(?:authorization|auth|access[_-]?token|refresh[_-]?token|token|cookie|set-cookie|pass(?:word|wd)|session(?:id)?|secret|api[_-]?key|signature|sig|credential|jwt)\s*["']?\s*[:=]"""
)
private val userInfo = Regex("""(?i)https?://[^\s/?#]*@""")
private val bearer = Regex("""(?i)\b(?:bearer|basic)\s+[a-z0-9+/=_-]{8,}""")

/** Detect common literal credential forms even in percent-encoded rules/URL wrappers. */
internal fun portableText(value:String):Boolean {
    var text=value
    repeat(3) {
        if(credentialAssignment.containsMatchIn(text)||userInfo.containsMatchIn(text)||bearer.containsMatchIn(text))return false
        text=runCatching{URLDecoder.decode(text,"UTF-8")}.getOrDefault(text)
    }
    return true
}

/** Native exports and backups use the same declaration list and value validation.
 * Keep a small set of older metadata names, and resolve old paging aliases into
 * the canonical declaration rather than retaining shadowed executable text. */
private val backupOnlySourceFields=setOf(
    "sourceImportFormat","checkKeyWord","sourceTestKeyword","ruleTestKeyword","testKeyword"
)
private val legacyPagingFields=setOf("ruleChapterUrlNext","ruleContentUrlNext")

private data class PortableProviderResult(val provider:Provider?=null,val issue:String?=null)
private fun portableProviderResult(p:Provider):PortableProviderResult {
    fun skip(reason:String)=PortableProviderResult(issue=reason)
    if(isRetiredPlugin(p))return skip("旧插件规则不可备份")
    val filtered=p.rules.filterKeys{key->
        key !in legacyPagingFields &&
            (key in portableRuleFields || key in backupOnlySourceFields || portableDiscoveryRule.matches(key))
    }.toMutableMap()
    // Explicit modern declarations win; adopt only a validated declarative alias.
    for(key in listOf("ruleChapterNextUrl","ruleContentNextUrl")) {
        if(filtered[key].isNullOrBlank()) p[key].takeIf(String::isNotBlank)?.let { filtered[key]=it }
    }
    if(filtered.values.any{ !portableText(it) || it.contains("@header:",ignoreCase=true) || !safeDeclaration(it) })
        return skip("含敏感、外部脚本或不可移植声明")
    if(!portableText(p.id))return skip("图源标识含敏感信息")
    val normalized=if(filtered==p.rules)p else p.copy(rules=filtered)
    val copy=if(normalized.id==p.id)normalized else normalized.copy(stableId=p.id.takeIf { normalized.validStableSourceId(it) })
    if(copy.name.isBlank() || copy.host.isBlank() || copy.id!=p.id)return skip("图源标识不完整")

    // Older backups could retain the render mode but silently omit the required
    // hydration declarations. Do not restore these as apparently usable entries.
    if(copy["rulePageRender"].trim()==HYDRATION_DOM_MODE && hydrationDomRuleIssue(copy)!=null)
        return skip("公开 JSON 装载规则缺项或无效，请从原始图源重新导入")
    if(copy.searchUsable!=p.searchUsable || copy.discoveryUsable!=p.discoveryUsable ||
        copy.catalogUsable!=p.catalogUsable || copy.readUsable!=p.readUsable)
        return skip("备份字段变化影响可用能力，请从原始图源重新导入")
    return PortableProviderResult(copy)
}

private fun portableBook(b:Book):Book? {
    if(!safeBookForBackup(b) || listOf(b.id,b.sid,b.url,b.comicId).any{!portableText(it)})return null
    // Runtime maps can contain service-specific transient values. Keep the stable comic ID only.
    return b.copy(requestHeaders=null,variables=null,
        cover=b.cover.takeIf{portableText(it) && !it.contains("headers=",ignoreCase=true)}.orEmpty())
}
private fun portableSpot(s:Spot):Spot? {
    val b=portableBook(s.book)?:return null
    if(!portableText(s.chapter.url))return null
    return s.copy(book=b,chapter=s.chapter.copy(requestHeaders=null,variables=null))
}

internal fun portableSettings(values:Map<String,JsonElement>):Map<String,JsonElement> =
    normalizeReaderBottomInfoBackup501(values).filter{(k,v)->k in portablePreferenceKeys && v.isJsonPrimitive && (!v.asJsonPrimitive.isString || portableText(v.asString))}
        .mapNotNull{(k,v)->
            if(k.startsWith("reader.")) {
                if(!v.asJsonPrimitive.isString)null else safeReaderSetting(k,v.asString)?.let{k to com.google.gson.JsonPrimitive(it)}
            } else if(v.asJsonPrimitive.isString)null else k to v
        }.toMap()

/** Restore cache-owned remote progress only when ownership exists on this device.
 * No local paths or cached image files are ever included as portable content. */
internal fun portableBackup(backup:ReaderBackup,retained:List<Book> = emptyList()):ReaderBackup =
    portableBackupWithProviders501(backup,retained,backup.providers.mapNotNull{portableProviderResult(it).provider})

private fun portableBackupWithProviders501(backup:ReaderBackup,retained:List<Book>,providers:List<Provider>):ReaderBackup {
    val shelf=backup.shelf.mapNotNull(::portableBook)
    val retainedPublic=retained.mapNotNull(::portableBook)
    val spots=compactReadingSpots50(backup.history.mapNotNull(::portableSpot),shelf+retainedPublic)
    val ids=(shelf+retainedPublic).mapTo(hashSetOf()){it.id}
    val metadata=backup.metadata.filterKeys{it in ids}.mapValues{(_,m)->
        val read=m.read.filter(::portableText).toSet()
        val known=m.known.filter(::portableText).toSet()
        val seen=m.seen.filter(::portableText).toSet()+known
        val updates=m.updates.filter(::portableText).toSet().intersect(seen)-read
        m.copy(read=read,known=known,seen=seen,updates=updates,chapterCount=known.size,unread=(known-read).size)
    }
    val settings=portableSettings(backup.settings).toMutableMap()
    settings["reader.scrolls"]?.takeIf{it.isJsonPrimitive && it.asJsonPrimitive.isString}?.let {
        settings["reader.scrolls"]=com.google.gson.JsonPrimitive(portableBackupScrolls501(it.asString,spots,backup.history))
    }
    return backup.copy(
        providers=providers,
        shelf=shelf,history=spots,marks=backup.marks.mapNotNull(::portableSpot),
        metadata=metadata,settings=settings
    )
}

internal data class BackupPreview(
    val backup:ReaderBackup,
    val sources:Int,
    val books:Int,
    val history:Int,
    val bookmarks:Int,
    val settings:Int,
    val skipped:Int,
    val sourceIssues:List<String> = emptyList(),
    val skippedProgress:Int = 0,
) {
    val coverage:String get() = "图源 $sources · 收藏 $books · 阅读进度 $history · 书签 $bookmarks · 设置 $settings 项"+
        if(skipped>0)"；跳过 $skipped 项" else ""
    companion object {
        fun of(raw:ReaderBackup,retained:List<Book> = emptyList()):BackupPreview {
            val results=raw.providers.map{it to portableProviderResult(it)}
            val clean=portableBackupWithProviders501(raw,retained,results.mapNotNull{it.second.provider})
            val omitted=raw.providers.size-clean.providers.size+raw.shelf.size-clean.shelf.size+
                raw.history.size-clean.history.size+raw.marks.size-clean.marks.size
            val issues=results.mapNotNull { (p,result)->
                result.issue?.let { reason->
                    val name=auditText(p.name,80).takeIf { portableText(it) && it.isNotBlank() } ?: "未命名图源"
                    "$name：$reason"
                }
            }
            return BackupPreview(clean,clean.providers.size,clean.shelf.size,clean.history.size,
                clean.marks.size,clean.settings.size,omitted,issues,
                (raw.history.size-clean.history.size).coerceAtLeast(0))
        }
    }
}
