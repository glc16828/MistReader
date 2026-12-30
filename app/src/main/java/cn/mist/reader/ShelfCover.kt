@file:OptIn(coil.annotation.ExperimentalCoilApi::class)

package cn.mist.reader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.AtomicFile
import androidx.compose.runtime.*
import java.io.File
import java.util.UUID
import java.util.WeakHashMap
import kotlinx.coroutines.*

/** Covers selected by the user are private app files, never editable URL rules or backup paths. */
private const val CoverPreference = "shelfCoverOverrides"

private class ShelfCoverState(l:Library) {
    var files by mutableStateOf(decodeValue<Map<String,String>>(l.prefs.getString(CoverPreference,"{}"),emptyMap())
        .filterValues{it.matches(Regex("[0-9a-f-]{36}\\.jpg"))})
}
private val coverStates = WeakHashMap<Library,ShelfCoverState>()
private fun covers(l:Library) = coverStates.getOrPut(l){ShelfCoverState(l)}
private fun coverDirectory(l:Library) = l.files.resolve("shelf-covers")

internal fun reloadOwnedCovers(l:Library){
    coverStates.remove(l)
    savedCoverStates49.remove(l)
}

/** Return only file names minted by us, and ignore missing files gracefully. */
internal fun customCoverFile(l:Library,bookId:String): File? =
    covers(l).files[bookId]?.let{coverDirectory(l).resolve(it)}?.takeIf{it.isFile}

/** Separate generations let a replacement immediately invalidate its Coil cache key. Max decoded side 1200px. */
internal fun changeShelfCover(l:Library,book:Book,uri:Uri) {
    l.scope.launch{
        var created:File?=null
        try {
            require(uri.scheme=="content"){ "照片地址不可用" }
            val name=UUID.randomUUID().toString()+".jpg"
            created=coverDirectory(l).resolve(name)
            withContext(Dispatchers.IO){
                val resolver=l.host.contentResolver
                val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
                requireNotNull(resolver.openInputStream(uri)).use{BitmapFactory.decodeStream(it,null,bounds)}
                require(bounds.outWidth in 1..100_000 && bounds.outHeight in 1..100_000){"图片格式不可用"}
                var sample=1
                while(maxOf(bounds.outWidth,bounds.outHeight)/sample>1200)sample*=2
                val bitmap=requireNotNull(resolver.openInputStream(uri)).use {
                    requireNotNull(BitmapFactory.decodeStream(it,null,BitmapFactory.Options().apply{inSampleSize=sample}))
                }
                try{
                    val dir=coverDirectory(l)
                    require(dir.isDirectory||dir.mkdirs()){"存储空间不可用"}
                    val file=dir.resolve(name)
                    val atomic=AtomicFile(file)
                    val out=atomic.startWrite()
                    try{
                        require(bitmap.compress(Bitmap.CompressFormat.JPEG,88,out)){"图片保存失败"}
                        atomic.finishWrite(out)
                    }catch(t:Throwable){atomic.failWrite(out);throw t}
                }finally{bitmap.recycle()}
            }
            if(l.shelf.none{it.id==book.id})return@launch
            val state=covers(l)
            val old=state.files[book.id]
            val next=state.files+(book.id to name)
            // Commit the mapping before deleting an old chosen image.
            if(!l.prefs.edit().putString(CoverPreference,gson.toJson(next)).commit())error("设置保存失败")
            state.files=next
            created=null
            old?.takeUnless{it in next.values}?.let{withContext(Dispatchers.IO){coverDirectory(l).resolve(it).delete()}}
            l.notify("封面已更换")
        }catch(e:CancellationException){throw e}
        catch(_:Exception){l.notify("无法保存封面，请选择有效图片")}
        finally{
            created?.let{file->withContext(NonCancellable+Dispatchers.IO){file.delete()}}
        }
    }
}

internal fun resetShelfCover(l:Library,bookId:String) {
    val state=covers(l)
    val old=state.files[bookId]?:return
    val next=state.files-bookId
    if(!l.prefs.edit().putString(CoverPreference,gson.toJson(next)).commit()){
        l.notify("封面设置保存失败")
        return
    }
    state.files=next
    if(old !in next.values)l.scope.launch(Dispatchers.IO){coverDirectory(l).resolve(old).delete()}
    l.notify("已恢复原封面")
}

/** An ordinary favorite carries a small private copy of its last decoded cover.
 * Source deletion/disable does not invalidate that file. Custom overrides still
 * have priority, and neither an incognito request nor a default icon is copied. */
private const val SavedCoverPreference49 = "shelfSavedCovers49"
private class SavedCoverState49(l:Library) {
    var files by mutableStateOf(decodeValue<Map<String,String>>(
        l.prefs.getString(SavedCoverPreference49,"{}"),emptyMap())
        .filterValues{it.matches(Regex("[0-9a-f-]{36}\\.jpg"))})
    val loading=mutableSetOf<String>()
}
private val savedCoverStates49=WeakHashMap<Library,SavedCoverState49>()
private fun savedCovers49(l:Library)=savedCoverStates49.getOrPut(l){SavedCoverState49(l)}
private fun savedCoverDirectory49(l:Library)=l.files.resolve("favorite-covers")
internal fun savedFavoriteCover49(l:Library,bookId:String):File?=
    savedCovers49(l).files[bookId]?.let{savedCoverDirectory49(l).resolve(it)}?.takeIf{it.isFile}

internal fun favoriteCoverToDisplay49(l:Library,book:Book):File?=
    customCoverFile(l,book.id) ?: savedFavoriteCover49(l,book.id)

internal fun rememberDecodedFavoriteCover49(l:Library,book:Book,drawable:android.graphics.drawable.Drawable) {
    if(l.incognito||book.sid.isBlank()||!book.cover.startsWith("/img?")||
        l.shelf.none{sameOwnedBook(it,book)}||savedFavoriteCover49(l,book.id)!=null)return
    val state=savedCovers49(l)
    if(!state.loading.add(book.id))return
    l.scope.launch {
        try {
            saveDecodedFavoriteCover49(l,book,drawable,state)
        }finally{state.loading.remove(book.id)}
    }
}

private suspend fun saveDecodedFavoriteCover49(l:Library,book:Book,drawable:android.graphics.drawable.Drawable,
        state:SavedCoverState49) {
    // Coil supplies an immutable bitmap for allowHardware(false). Drawing arbitrary
    // drawables on IO is unsafe; successful bitmap covers alone are persisted.
    val source=(drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap ?: return
    if(source.width<16||source.height<16||source.isRecycled)return
    val name=UUID.randomUUID().toString()+".jpg"
    val target=savedCoverDirectory49(l).resolve(name)
    var committed=false
    try {
        withContext(Dispatchers.IO) {
            val scale=(480.0/maxOf(source.width,source.height)).coerceAtMost(1.0)
            val width=(source.width*scale).toInt().coerceAtLeast(1)
            val height=(source.height*scale).toInt().coerceAtLeast(1)
            val bitmap=Bitmap.createScaledBitmap(source,width,height,true)
            try{
                val dir=savedCoverDirectory49(l)
                require(dir.isDirectory||dir.mkdirs())
                val atomic=AtomicFile(target)
                val out=atomic.startWrite()
                try{
                    require(bitmap.compress(Bitmap.CompressFormat.JPEG,84,out))
                    atomic.finishWrite(out)
                }catch(t:Throwable){atomic.failWrite(out);throw t}
            }finally{if(bitmap!==source)bitmap.recycle()}
        }
        if(l.incognito || l.shelf.none{sameOwnedBook(it,book)} || savedFavoriteCover49(l,book.id)!=null)return
        // Limit the number of automatically captured covers. Never remove a
        // current favorite's committed file to make space for another.
        if(state.files.size>=2000 && book.id !in state.files)return
        val next=state.files+(book.id to name)
        if(!l.prefs.edit().putString(SavedCoverPreference49,gson.toJson(next)).commit())return
        state.files=next
        committed=true
    }catch(e:CancellationException){throw e}
    catch(_:Exception){ /* unavailable cover never blocks a favorite */ }
    catch(_:OutOfMemoryError){ /* animated/oversized bitmap not worth persisting */ }
    finally{
        if(!committed)withContext(NonCancellable+Dispatchers.IO){target.delete()}
    }
}

/** A favorite can be created from a direct reader/exit action where its cover
 * isn't mounted. Fetch this small cover only for the explicit favorite action,
 * never automatically from a removed provider, and never in private mode. */
internal fun captureFavoriteCover49(l:Library,book:Book) {
    if(l.incognito||book.sid.isBlank()||!book.cover.startsWith("/img?")||
        l.providers.none{it.id==book.sid&&it.active}||savedFavoriteCover49(l,book.id)!=null ||
        customCoverFile(l,book.id)!=null)return
    val state=savedCovers49(l)
    if(!state.loading.add(book.id))return
    l.scope.launch {
        try {
            if(l.incognito||l.providers.none{it.id==book.sid&&it.active})return@launch
            val result=withTimeoutOrNull(8_000L){
                l.host.images.execute(request(l,book.cover,allowRollingCache=false).newBuilder()
                    .size(480).allowHardware(false).build())
            }
            if(result is coil.request.SuccessResult && !l.incognito)
                saveDecodedFavoriteCover49(l,book,result.drawable,state)
        }catch(e:CancellationException){throw e}
        catch(_:Exception){ }
        finally{state.loading.remove(book.id)}
    }
}

/** Copy references, not file contents, so an older source-owned cover remains
 * accessible to history and downloads. A conflicting target custom cover wins;
 * the original user-edited file is never deleted. */
internal fun rebindFavoriteCovers49(l:Library,original:Book,target:Book) {
    if(l.incognito || original.id==target.id)return
    val custom=covers(l)
    val saved=savedCovers49(l)
    val oldCustom=custom.files[original.id]?.takeIf{customCoverFile(l,original.id)!=null}
    val oldSaved=saved.files[original.id]?.takeIf{savedFavoriteCover49(l,original.id)!=null}
    val customNext=if(oldCustom!=null&&customCoverFile(l,target.id)==null)
        custom.files+(target.id to oldCustom) else custom.files
    val savedNext=if(oldSaved!=null&&savedFavoriteCover49(l,target.id)==null)
        saved.files+(target.id to oldSaved) else saved.files
    if(l.prefs.edit().putString(CoverPreference,gson.toJson(customNext))
            .putString(SavedCoverPreference49,gson.toJson(savedNext)).commit()){
        custom.files=customNext;saved.files=savedNext
    }
}


/** Upgrade fallback for a pre-4.9 favorite that already lost its source.
 * Read the exact old Coil entry, never an HTTP request. A missing/evicted
 * image remains a placeholder until the user finds an equivalent source. */
internal fun recoverCachedFavoriteCover49(l:Library,book:Book) {
    if(l.incognito||book.sid.isBlank()||!book.cover.startsWith("/img?")||
        l.shelf.none{sameOwnedBook(it,book)}||favoriteCoverToDisplay49(l,book)!=null)return
    val state=savedCovers49(l)
    if(!state.loading.add(book.id))return
    l.scope.launch {
        try{
            val request=request(l,book.cover,allowRollingCache=false)
            val key=request.diskCacheKey ?: request.data.takeIf{it is String}?.toString() ?: return@launch
            val bitmap=withContext(Dispatchers.IO){
                l.host.images.diskCache?.openSnapshot(key)?.use{snapshot->
                    val file=snapshot.data.toFile()
                    if(!file.isFile||file.length() !in 1..12_000_000L)return@use null
                    val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
                    BitmapFactory.decodeFile(file.path,bounds)
                    if(bounds.outWidth !in 16..100_000||bounds.outHeight !in 16..100_000)return@use null
                    var sample=1
                    while(maxOf(bounds.outWidth,bounds.outHeight)/sample>960)sample*=2
                    BitmapFactory.decodeFile(file.path,BitmapFactory.Options().apply{inSampleSize=sample})
                }
            }?:return@launch
            try{
                if(!l.incognito)saveDecodedFavoriteCover49(l,book,
                    android.graphics.drawable.BitmapDrawable(l.host.resources,bitmap),state)
            }finally{bitmap.recycle()}
        }catch(e:CancellationException){throw e}
        catch(_:Exception){ /* old cache may already have been evicted */ }
        catch(_:OutOfMemoryError){ }
        finally{state.loading.remove(book.id)}
    }
}

/** Only the explicit selected picture is persisted. Search candidates cannot
 * mutate ownership, source rules, chapter progress or the source's own cover. */
internal suspend fun changeShelfCoverFromSource50(l:Library,book:Book,candidate:Book):Boolean {
    val provider=l.providers.firstOrNull{it.id==candidate.sid&&it.active&&it.searchUsable}
        ?:run{l.notify("图源已更改，请重新搜索封面");return false}
    fun stillCurrent()=l.shelf.any{sameOwnedBook(it,book)}&&l.providers.any{
        it.id==provider.id&&it.active&&it.searchUsable&&it.rules==provider.rules
    }
    if(!stillCurrent()||coverMatchRank50(book,candidate)>=3||!candidate.cover.startsWith("/img?"))return false
    val name=UUID.randomUUID().toString()+".jpg"
    val target=coverDirectory(l).resolve(name)
    var committed=false
    try{
        // Do not accept the fallback app icon as an actual cover.
        Network.imageRequest(candidate.cover)
        val result=withTimeoutOrNull(12_000L){
            l.host.images.execute(request(l,candidate.cover,allowRollingCache=false).newBuilder()
                .size(900).allowHardware(false).build())
        } as? coil.request.SuccessResult ?: error("封面图片加载失败")
        val bitmap=(result.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
            ?: error("封面图片格式不可用")
        require(bitmap.width>=16&&bitmap.height>=16&&!bitmap.isRecycled)
        withContext(Dispatchers.IO){
            require(target.parentFile?.let{it.isDirectory||it.mkdirs()}==true)
            val scale=(900.0/maxOf(bitmap.width,bitmap.height)).coerceAtMost(1.0)
            val image=Bitmap.createScaledBitmap(bitmap,(bitmap.width*scale).toInt().coerceAtLeast(1),
                (bitmap.height*scale).toInt().coerceAtLeast(1),true)
            try{
                val atomic=AtomicFile(target)
                val stream=atomic.startWrite()
                try{
                    require(image.compress(Bitmap.CompressFormat.JPEG,88,stream))
                    atomic.finishWrite(stream)
                }catch(t:Throwable){atomic.failWrite(stream);throw t}
            }finally{if(image!==bitmap)image.recycle()}
        }
        if(!stillCurrent()){l.notify("作品或图源已更改，请重新选择");return false}
        val state=covers(l)
        val old=state.files[book.id]
        val next=state.files+(book.id to name)
        if(!l.prefs.edit().putString(CoverPreference,gson.toJson(next)).commit())error("设置保存失败")
        state.files=next
        committed=true
        old?.takeUnless{it in next.values}?.let{withContext(Dispatchers.IO){coverDirectory(l).resolve(it).delete()}}
        l.notify("封面已更换")
        return true
    }catch(e:CancellationException){throw e}
    catch(_:Exception){l.notify("封面加载或保存失败，请选择其他封面");return false}
    catch(_:OutOfMemoryError){l.notify("封面图片过大，请选择其他封面");return false}
    finally{if(!committed)withContext(NonCancellable+Dispatchers.IO){target.delete()}}
}
