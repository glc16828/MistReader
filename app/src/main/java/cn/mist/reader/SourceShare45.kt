package cn.mist.reader

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** The chooser is opened only by the user's share action. No automatic sharing
 * or internet upload. The provider exposes only the generated cache subfolder. */
internal suspend fun shareNativeSourcePack(context:Context, providers:List<Provider>,onReport:(NativeSourcePackExport)->Unit={}):Int {
    val result=withContext(Dispatchers.Default){exportNativeSourcePackReport(providers.map{it.copy(rules=it.rules.filterKeys{key->key !in localSourcePresentationKeys})})}
    onReport(result)
    if(result.exported==0)return 0
    val file=withContext(Dispatchers.IO){
        val dir=File(context.cacheDir,"source_share").apply{mkdirs()}
        // Keep files long enough for the receiving app to consume the URI.
        val deadline=System.currentTimeMillis()-48*60*60*1000L
        dir.listFiles()?.forEach{f->if(f.isFile&&f.lastModified()<deadline)f.delete()}
        File.createTempFile("mist-source-",".json",dir).apply { writeText(result.json,Charsets.UTF_8) }
    }
    val uri=FileProvider.getUriForFile(context,context.packageName+".source_share",file)
    val intent=Intent(Intent.ACTION_SEND).apply{
        type="application/json"
        putExtra(Intent.EXTRA_STREAM,uri)
        clipData=ClipData.newRawUri("雾漫画源",uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent,"分享所选图源").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    return result.exported
}
