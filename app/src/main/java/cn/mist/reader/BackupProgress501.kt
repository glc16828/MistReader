package cn.mist.reader

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.security.MessageDigest

/** Preserve the on-disk v1 preference shape (SHA256 book+chapter key; no
 * new storage schema). A page and its offset are selected together from
 * the same snapshot, not independently by unrelated tables. */
internal fun backupScrollKey501(bookId:String,chapter:Chapter):String =
    MessageDigest.getInstance("SHA-256")
        .digest((bookId+'\u0000'+chapterKey(chapter)).toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 255) }

private data class BackupScrollPosition501(val key:String,val page:Int,val offset:Int)
private fun backupScrollRows501(raw:String?):LinkedHashMap<String,BackupScrollPosition501> {
    val rows=linkedMapOf<String,BackupScrollPosition501>()
    if(raw.isNullOrBlank())return rows
    val safe=safeReaderSetting("reader.scrolls",raw)?:return rows
    for(node in JsonParser.parseString(safe).asJsonArray){
        val obj=node.asJsonObject
        val key=obj.get("key").asString
        rows.putIfAbsent(key,BackupScrollPosition501(key,obj.get("page").asInt,obj.get("offset").asInt))
    }
    return rows
}
private fun backupScrollJson501(rows:Iterable<BackupScrollPosition501>):String {
    val array=JsonArray()
    rows.take(400).forEach { row->
        array.add(JsonObject().apply{
            addProperty("key",row.key);addProperty("page",row.page);addProperty("offset",row.offset)
        })
    }
    return array.toString()
}
private fun owner501(book:Book)=canonicalOwnedBook(book).let{it.sid to it.id}
private fun scrollKey501(spot:Spot)=backupScrollKey501(spot.book.id,spot.chapter)

/** Export only offsets that describe the actual portable progress entry.
 * Unowned histories and arbitrary hash rows do not travel in the backup. */
internal fun portableBackupScrolls501(raw:String,spots:List<Spot>,ownershipEvidence:List<Spot> = spots):String {
    val rows=backupScrollRows501(raw)
    val ambiguous=ownershipEvidence.groupBy(::scrollKey501).filterValues{group->group.map{owner501(it.book)}.distinct().size>1}.keys
    return backupScrollJson501(spots.sortedByDescending{it.time}.mapNotNull{spot->
        val key=scrollKey501(spot)
        rows[key]?.takeIf{key !in ambiguous && it.page==spot.page}
    }.distinctBy{it.key})
}

/** Local timestamp ties favor the local progress. Incoming offsets cannot
 * overwrite local-winning or unrelated books. If an incoming winning spot
 * has no exact offset for its page, remove the old row and resume at page top.
 * Legacy colliding id-only offsets are never imported for ambiguous owners. */
internal fun mergeRestoredScrolls501(localRaw:String?,incomingRaw:String?,local:List<Spot>,
                                    incoming:List<Spot>,merged:List<Spot>):String {
    val rows=backupScrollRows501(localRaw)
    val imported=backupScrollRows501(incomingRaw)
    val localByOwner=local.sortedByDescending{it.time}.associateByLastOwner501()
    val importedByOwner=incoming.sortedByDescending{it.time}.associateByLastOwner501()
    val ambiguous=(local+incoming+merged).groupBy(::scrollKey501)
        .filterValues{group->group.map{owner501(it.book)}.distinct().size>1}.keys
    for(spot in merged){
        val owner=owner501(spot.book)
        val before=localByOwner[owner]
        val candidate=importedByOwner[owner]?:continue
        if(before!=null && before.time>=candidate.time)continue
        if(candidate.time!=spot.time || chapterKey(candidate.chapter)!=chapterKey(spot.chapter) ||
            candidate.page!=spot.page)continue
        val key=scrollKey501(spot)
        if(key in ambiguous)continue
        rows.remove(key)
        imported[key]?.takeIf{it.page==spot.page}?.let{rows[key]=it}
    }
    // Keep actual merged resume positions before older unrelated chapter rows
    // when respecting the existing 400-entry cache bound.
    val first=merged.sortedByDescending{it.time}.mapNotNull { spot->
        rows[scrollKey501(spot)]?.takeIf{it.page==spot.page}
    }.distinctBy{it.key}
    val known=first.mapTo(hashSetOf()){it.key}
    return backupScrollJson501(first+rows.values.filter{it.key !in known})
}
private fun List<Spot>.associateByLastOwner501():Map<Pair<String,String>,Spot> = buildMap {
    for(spot in this@associateByLastOwner501)if(spot.total>0&&spot.page>=0&&chapterKey(spot.chapter).isNotBlank())
        putIfAbsent(owner501(spot.book),spot)
}
