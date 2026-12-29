package cn.mist.reader

/** Stable source-owned identity for remote works. Existing local IDs remain untouched. */
internal fun ownedBookId(sid:String,url:String):String =
    "source48:"+stableRulesFingerprint(mapOf("sid" to sid,"url" to url))

internal fun canonicalOwnedBook(book:Book):Book {
    if(book.local || book.pages!=null || book.sid.isBlank() || book.url.isBlank())return book
    // Preserve opaque/non-native IDs. Only migrate the known 4.7 name+link format.
    if(book.id.startsWith("source48:") || book.id.endsWith("|"+book.url))
        return book.copy(id=ownedBookId(book.sid,book.url))
    return book
}

internal fun sameOwnedBook(a:Book,b:Book):Boolean =
    a.sid==b.sid && canonicalOwnedBook(a).id==canonicalOwnedBook(b).id

/** Only a single observed owner can inherit id-only legacy metadata. Ambiguous entries
 * stay in the original map and are never exposed to either newly separated source.
 * Unidentified remote records are retained as independent legacy records. */
internal fun uniquelyOwnedLegacyIds(books:List<Book>):Map<String,String> =
    books.groupBy{it.id}.mapNotNull{(old,rows)->
        val owners=rows.map(::canonicalOwnedBook).map{it.sid to it.id}.distinct()
        owners.singleOrNull()?.second?.takeIf{it!=old}?.let{old to it}
    }.toMap()

internal fun <T> migrateOwnedValues(values:Map<String,T>,aliases:Map<String,String>):Map<String,T>{
    val next=values.toMutableMap()
    aliases.forEach{(old,new)->if(next.containsKey(old)){
        if(!next.containsKey(new))next[new]=next.getValue(old)
        // Preserve disagreeing old metadata rather than silently overwrite it.
        if(next[old]==next[new])next.remove(old)
    }}
    return next
}

internal fun normalizeOwnedBackup(backup:ReaderBackup):ReaderBackup {
    val books=backup.shelf+backup.history.map{it.book}+backup.marks.map{it.book}
    val aliases=uniquelyOwnedLegacyIds(books)
    return backup.copy(shelf=backup.shelf.map(::canonicalOwnedBook),
        history=backup.history.map{it.copy(book=canonicalOwnedBook(it.book))},
        marks=backup.marks.map{it.copy(book=canonicalOwnedBook(it.book))},
        metadata=migrateOwnedValues(backup.metadata,aliases),
        settings=backup.settings.mapValues{(key,value)->
            if(key=="reader.scrolls"&&value.isJsonPrimitive&&value.asJsonPrimitive.isString)
                com.google.gson.JsonPrimitive(migratedOwnedScrolls(value.asString,aliases,backup.history+backup.marks))
            else value
        })
}
