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
    "resumeOnStartup","remindFavorite","readerAlwaysOn","readerShowStatusBar","readerShowTime","readerShowPageNumber","readerAutoCrop","readerVolumePaging","readerSmartSwitch","smartSourceValidation"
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

private val ruleFields = setOf(
    "bookSourceName","bookSourceUrl","sourceName","sourceUrl","bookSourceType","sourceType","sourceImportFormat",
    "bookSourceGroup","sourceRemark","checkKeyWord","sourceTestKeyword","ruleTestKeyword","testKeyword","httpUserAgent","ruleSearchQueryMode","ruleSearchIndexPages",
    "ruleSearchUrl","searchUrl","ruleSearchMethod","ruleSearchBody","ruleSearchContentType","ruleSearchList",
    "ruleSearchBookList","searchList","ruleSearchName","ruleSearchBookName","searchName","ruleSearchNoteUrl",
    "ruleSearchBookUrl","ruleSearchDetailUrl","searchBookUrl","ruleSearchCoverUrl","ruleSearchBookCoverUrl","searchCoverUrl",
    "ruleSearchAuthor","ruleSearchBookAuthor","searchAuthor","ruleChapterUrl","ruleIntroduce","ruleChapterList",
    "ruleCatalogList","chapterList","ruleChapterName","ruleCatalogName","chapterName","ruleContentUrl","ruleChapterLink",
    "ruleChapterContentUrl","chapterLink","ruleBookContent","rulePageList","ruleImageList","bookContent",
    "ruleChapterNextUrl","ruleContentNextUrl","ruleBookContentDecoder","ruleImageResolve","ruleSearchNextUrl","rulePageRender","ruleChapterPaging","ruleContentPaging","ruleSearchPaging","ruleSearchRequestSteps","ruleChapterRequestSteps","ruleContentRequestSteps","bookSourceDisplayName","sourceDisplayGroup","sourceDisplayRemark","sourceDisplayPinned","bookSourceComment","recommendUrl","rankUrl","categoryUrl","updateUrl",
    "exploreUrl","findUrl","discoverUrl","discoveryUrl"
)
private val publicFeedField = Regex("""rule(?:Recommend|Recommendation|Rank|Ranking|Category|Classification|Update|Latest|Find|Discover|Discovery|Explore)(?:Url|NextUrl|Paging|RequestSteps|List|BookList|Name|BookName|BookTitle|NoteUrl|BookUrl|DetailUrl|InfoUrl|BookNoteUrl|BookDetailUrl|CoverUrl|Cover|BookCoverUrl|Author|BookAuthor)?""")

/** Unknown storage fields never cross the export boundary. An inline header or credential
 * in a retained rule excludes that provider rather than creating a subtly broken source. */
private fun portableProvider(p:Provider):Provider? {
    if(isRetiredPlugin(p))return null
    // Resolve legacy paging only through the engine's declarative validation. An
    // explicitly supplied modern rule wins, and unsupported legacy scripts are ignored.
    val filtered=p.rules.filterKeys{ it in ruleFields || publicFeedField.matches(it) }.toMutableMap()
    for(key in listOf("ruleChapterNextUrl","ruleContentNextUrl")) {
        if(filtered[key].isNullOrBlank()) p[key].takeIf(String::isNotBlank)?.let { filtered[key]=it }
    }
    if(filtered.values.any{ !portableText(it) || it.contains("@header:",ignoreCase=true) || Provider.unsafe.containsMatchIn(it) })return null
    if(!portableText(p.id))return null
    val normalized=p.copy(rules=filtered)
    val copy=if(normalized.id==p.id)normalized else normalized.copy(stableId=p.id.takeIf { normalized.validStableSourceId(it) })
    if(copy.name.isBlank() || copy.host.isBlank() || copy.id!=p.id)return null
    return copy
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
    values.filter{(k,v)->k in portablePreferenceKeys && v.isJsonPrimitive && (!v.asJsonPrimitive.isString || portableText(v.asString))}
        .mapNotNull{(k,v)->
            if(k.startsWith("reader.")) {
                if(!v.asJsonPrimitive.isString)null else safeReaderSetting(k,v.asString)?.let{k to com.google.gson.JsonPrimitive(it)}
            } else if(v.asJsonPrimitive.isString)null else k to v
        }.toMap()

internal fun portableBackup(backup:ReaderBackup):ReaderBackup {
    val shelf=backup.shelf.mapNotNull(::portableBook)
    val ids=shelf.mapTo(hashSetOf()){it.id}
    val metadata=backup.metadata.filterKeys{it in ids}.mapValues{(_,m)->
        val read=m.read.filter(::portableText).toSet()
        val known=m.known.filter(::portableText).toSet()
        val seen=m.seen.filter(::portableText).toSet()+known
        val updates=m.updates.filter(::portableText).toSet().intersect(seen)-read
        m.copy(read=read,known=known,seen=seen,updates=updates,chapterCount=known.size,unread=(known-read).size)
    }
    return backup.copy(
        providers=backup.providers.mapNotNull(::portableProvider),
        shelf=shelf,history=compactReadingSpots50(backup.history.mapNotNull(::portableSpot),shelf),marks=backup.marks.mapNotNull(::portableSpot),
        metadata=metadata,settings=portableSettings(backup.settings)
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
) {
    companion object {
        fun of(raw:ReaderBackup):BackupPreview {
            val clean=portableBackup(raw)
            val omitted=raw.providers.size-clean.providers.size+raw.shelf.size-clean.shelf.size+
                raw.history.size-clean.history.size+raw.marks.size-clean.marks.size
            return BackupPreview(clean,clean.providers.size,clean.shelf.size,clean.history.size,clean.marks.size,clean.settings.size,omitted)
        }
    }
}
