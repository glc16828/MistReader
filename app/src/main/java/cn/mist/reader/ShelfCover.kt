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
