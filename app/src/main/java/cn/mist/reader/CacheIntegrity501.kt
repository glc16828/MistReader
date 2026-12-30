package cn.mist.reader

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import kotlinx.coroutines.CompletableDeferred

internal const val OFFLINE_CACHE_PAGE_LIMIT=2000

internal fun validCacheFolder501(folder:String):Boolean=
    folder.matches(Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))

/** Old completed records didn't retain their ordered page addresses. Don't assume
 * an unchanged count proves that their pages still match today's catalogue. */
internal fun cacheAddressFingerprint501(addresses:List<String>):String {
    val digest=MessageDigest.getInstance("SHA-256")
    addresses.forEach { address->
        val bytes=address.toByteArray(Charsets.UTF_8)
        digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array())
        digest.update(bytes)
    }
    return digest.digest().joinToString(""){"%02x".format(it.toInt() and 255)}
}

internal fun validCachePageCount501(count:Int):Boolean=count in 1..OFFLINE_CACHE_PAGE_LIMIT

/** Only UUID-owned, direct children of the private files directory are writable.
 * Refuse symlinks even if they currently point inside that directory. */
internal fun ownedCacheDir501(root:File,folder:String):File?=runCatching{
    if(!validCacheFolder501(folder))return@runCatching null
    val base=root.canonicalFile
    val dir=File(base,folder)
    dir.takeIf{!Files.isSymbolicLink(it.toPath()) && it.canonicalFile.parentFile==base &&
        it.canonicalFile.name==folder}
}.getOrNull()

/** Legacy caches may have a safe non-UUID directory. Reading such an
 * explicitly indexed child is supported; destructive operations stay UUID-only. */
internal fun readCacheDir501(root:File,folder:String):File?=runCatching{
    if(folder.isBlank()||folder=="."||folder==".."||folder.length>160||
        folder.contains('/')||folder.contains('\\'))return@runCatching null
    val base=root.canonicalFile
    val dir=File(base,folder)
    dir.takeIf{!Files.isSymbolicLink(it.toPath()) && it.canonicalFile.parentFile==base &&
        it.canonicalFile.name==folder}
}.getOrNull()

internal fun cachePageFile501(dir:File,index:Int):File?=runCatching{
    if(index !in 0 until OFFLINE_CACHE_PAGE_LIMIT)return@runCatching null
    val file=File(dir,index.toString())
    file.takeIf{!Files.isSymbolicLink(it.toPath()) && it.canonicalFile.parentFile==dir.canonicalFile &&
        it.isFile && it.length()>0}
}.getOrNull()

internal fun checkedCachedPages501(dir:File,count:Int,valid:(File)->Boolean={true}):Set<Int> {
    if(!validCachePageCount501(count) || !dir.isDirectory || Files.isSymbolicLink(dir.toPath()))return emptySet()
    return (0 until count).filterTo(linkedSetOf()){index->
        val page=cachePageFile501(dir,index)
        page!=null && valid(page)
    }
}

/** Prove completeness before replacing a damaged record. Copy only matching
 * known-address files; keep original folders untouched until index commit. */
internal fun cacheMayReusePages501(old:Saved,addresses:List<String>):Boolean =
    validCachePageCount501(addresses.size) && old.count==addresses.size &&
        old.pageAddressFingerprint!=null && old.pageAddressFingerprint==cacheAddressFingerprint501(addresses)

/** Preserve original files. Refill only missing validated pages in the new
 * staging directory after exact-address identity was checked by the caller.
 * A decode failure must be fetched again rather than re-copied. */
internal fun copyReusableCachePages501(old:File,staging:File,count:Int,available:MutableSet<Int>,
    knownFailed:Set<Int>,valid:(File)->Boolean,checkActive:()->Unit={}){
    if(!validCachePageCount501(count)||old.canonicalFile==staging.canonicalFile)return
    for(j in 0 until count){
        checkActive()
        if(j in available||j in knownFailed)continue
        val file=cachePageFile501(old,j)?.takeIf(valid)?:continue
        val tmp=File.createTempFile("reuse-$j-",".part",staging)
        try{
            file.copyTo(tmp,overwrite=true)
            if(valid(tmp)&&tmp.renameTo(File(staging,"$j")))available+=j
        }finally{tmp.delete()}
    }
}

/** Do not traverse symlink directories or arbitrary paths while cleaning. */
internal fun eraseOwnedCacheFolder501(root:File,folder:String):Boolean = runCatching{
    val dir=ownedCacheDir501(root,folder)?:return@runCatching false
    if(!dir.exists())return@runCatching true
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

internal data class CacheIndexSnapshot501(
    val shelf:List<Book>,
    val retained:List<Book>,
    val saved:List<Saved>,
    val queue:List<DownloadTask>,
    val pendingCleanup:Set<String>
)

/** Every relevant key is written in one editor. Some preference implementations
 * mutate their in-memory values even if the disk write fails; restore them too.
 * A false outcome never grants permission to delete physical files. */
internal fun commitCacheIndex501(before:CacheIndexSnapshot501,after:CacheIndexSnapshot501,
    write:(CacheIndexSnapshot501)->Boolean):Boolean {
    val ok=runCatching{write(after)}.getOrDefault(false)
    if(!ok)runCatching{write(before)}
    return ok
}

internal fun cacheCleanupCandidates501(snapshot:CacheIndexSnapshot501,folders:Collection<String>):Set<String> =
    folders.filterTo(linkedSetOf()){folder->validCacheFolder501(folder)&&
        snapshot.saved.none{it.folder==folder}&&snapshot.queue.none{it.id==folder}}

internal fun resumePausedCacheTasks501(queue:List<DownloadTask>):List<DownloadTask> =
    queue.map{if(it.status=="已暂停")it.copy(status="等待",error="") else it}

/** Main-thread process gate for one atomic shelf/index mutation. A newly
 * recreated Activity waits before reloading preference indexes, so its startup
 * writer cannot resurrect a just-deleted row from an earlier snapshot. */
internal object ShelfIndexCoordinator501 {
    var active:CompletableDeferred<Unit>?=null
        private set
    fun begin():CompletableDeferred<Unit>? {
        if(active!=null)return null
        return CompletableDeferred<Unit>().also{active=it}
    }
    fun finish(token:CompletableDeferred<Unit>){
        if(active===token)active=null
        token.complete(Unit)
    }
}
