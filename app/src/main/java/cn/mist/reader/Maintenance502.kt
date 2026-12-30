package cn.mist.reader

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.FileVisitResult
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.io.IOException

/** Old metadata has no per-chapter timestamp or explicit-unread tombstone.
 * Preserve local knowledge/explicit unread for every locally known chapter;
 * import incoming marks only for unknown chapters, and merge known/seen
 * independently of the winning timestamped viewport. */
internal fun mergeRestoredMetadata502(local:Map<String,BookMeta>,incoming:Map<String,BookMeta>):Map<String,BookMeta> {
    val output=(incoming+local).toMutableMap()
    for((id,remote) in incoming){
        val here=local[id]?:continue
        val known=here.known+remote.known
        val localEvidence=here.known+here.seen+here.read
        val read=here.read+(remote.read-localEvidence)
        output[id]=here.copy(categories=(here.categories+remote.categories).distinct(),
            known=known,seen=here.seen+remote.seen+known,read=read,
            chapterCount=known.size,unread=(known-read).size,
            updates=(here.updates+remote.updates).intersect(known)-read)
    }
    return output
}

internal fun validLocalCopyId502(id:String):Boolean=id.matches(Regex("[0-9]{1,20}"))
internal fun eraseLocalCopy502(root:File,id:String):Boolean=runCatching{
    if(!validLocalCopyId502(id))return@runCatching false
    val base=root.canonicalFile
    val dir=File(base,id)
    if(Files.isSymbolicLink(dir.toPath())||dir.canonicalFile.parentFile!=base)return@runCatching false
    if(!dir.exists())return@runCatching true
    if(!dir.isDirectory)return@runCatching false
    Files.walkFileTree(dir.toPath(),object:SimpleFileVisitor<Path>(){
        override fun visitFile(file:Path,attrs:BasicFileAttributes):FileVisitResult{
            Files.delete(file);return FileVisitResult.CONTINUE
        }
        override fun postVisitDirectory(dir:Path,exc:IOException?):FileVisitResult{
            if(exc!=null)throw exc
            Files.delete(dir);return FileVisitResult.CONTINUE
        }
    })
    !dir.exists()
}.getOrDefault(false)

internal fun commitLocalCopyIndex502(before:Map<String,String>,after:Map<String,String>,
    beforeJournal:Set<String>,afterJournal:Set<String>,write:(Map<String,String>,Set<String>)->Boolean):Boolean{
    val ok=runCatching{write(after,afterJournal)}.getOrDefault(false)
    if(!ok)runCatching{write(before,beforeJournal)}
    return ok
}

internal fun automaticCheckDue502(now:Long,last:Long):Boolean =
    now>0L && (last<=0L || last>now || now-last>=24L*60*60*1000)

/** Deterministic public-response fixture only; production always uses null and the bounded network path. */
internal data class SmartReaderFixture502(
    val search:(Provider,String)->List<Book>,
    val catalog:(Provider,Book)->Pair<Book,List<Chapter>>,
    val pages:(Provider,Book,Chapter)->List<String>,
    val image:(String)->ByteArray
)


internal data class CacheStamp502(val pageCount:Int,val metadataHash:Long)
/** File sizes/mtimes are cheap invalidation evidence, not decode proof.
 * Same-length same-mtime corruption still requires an explicit deep check. */
internal fun cacheFileStamp502(root:File,row:Saved):CacheStamp502 {
    val dir=readCacheDir501(root,row.folder)
    if(dir==null||!validCachePageCount501(row.count))return CacheStamp502(row.count,-1)
    var hash=dir.lastModified()
    for(index in 0 until row.count){
        val file=cachePageFile501(dir,index)
        hash=hash*31+(file?.lastModified()?:-1L)
        hash=hash*31+(file?.length()?:-1L)
    }
    return CacheStamp502(row.count,hash)
}
