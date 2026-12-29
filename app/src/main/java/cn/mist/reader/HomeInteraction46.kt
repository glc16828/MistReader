package cn.mist.reader

internal fun collectionResumeSpot(book:Book,history:List<Spot>,privateReading:Boolean,session:Spot?):Spot? {
    val candidates=if(privateReading)listOfNotNull(session) else history
    return candidates.asSequence().filter{it.book.id==book.id&&it.total>0&&it.page>=0&&chapterKey(it.chapter).isNotBlank()}.maxByOrNull{it.time}
}
internal fun detailChapterIndices(chapters:List<Chapter>,term:String,reverse:Boolean):List<Int>{
    val query=term.trim()
    return chapters.indices.filter{chapters[it].name.contains(query,true)}.let{if(reverse)it.asReversed()else it}
}

