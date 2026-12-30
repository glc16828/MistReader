package cn.mist.reader

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings as AndroidSettings
import androidx.core.content.FileProvider
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** The installer cannot read source exports, personal files, or general cache. */
class ReleaseFileProvider50:FileProvider()

private fun PackageInfo.releaseSigners50():Set<String> = signingInfo?.apkContentsSigners
    ?.map { releaseSha25650(it.toByteArray()) }?.toSet().orEmpty()

internal fun installedRelease50(context:Context):InstalledRelease50{
    val pm=context.packageManager
    val info=pm.getPackageInfo(context.packageName,
        PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()))
    return InstalledRelease50(info.packageName,info.versionName.orEmpty(),info.longVersionCode,info.releaseSigners50())
}

internal fun archiveRelease50(context:Context,file:File):ArchiveRelease50{
    val info=try{context.packageManager.getPackageArchiveInfo(file.absolutePath,
        PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()))}
        catch(_:RuntimeException){null}
        ?:throw ReleaseUpdateFailure50("安装包无法解析或签名无效")
    return ArchiveRelease50(info.packageName,info.versionName.orEmpty(),info.longVersionCode,info.releaseSigners50())
}

private data class ReadyUpdate50(val offer:ReleaseOffer50,val file:File)

/** Only an explicit click on '检查更新', '获取更新包', or '安装更新' can start an operation.
 * Foreground automatic metadata checks are managed separately by Library. Only manual action downloads or installs.
 * The cached APK is not part of a reader's chapter cache and not included in backups. */
@Composable
internal fun ReleaseUpdateEntry50(l:Library) {
    val scope=rememberCoroutineScope()
    val context=l.host
    val transport=remember{ReleaseTransport50()}
    var open by remember{mutableStateOf(false)}
    var busy by remember{mutableStateOf(false)}
    var operation by remember{mutableStateOf<Job?>(null)}
    var offer by remember{mutableStateOf<ReleaseOffer50?>(null)}
    var ready by remember{mutableStateOf<ReadyUpdate50?>(null)}
    var status by remember{mutableStateOf("")}
    var progress by remember{mutableIntStateOf(-1)}

    fun fail(e:Exception):String = when(e){
        is ReleaseUpdateFailure50->e.message?:"更新校验失败"
        else->"更新暂时无法完成，请检查网络、存储空间或安装权限后重试"
    }

    fun check(){
        if(busy)return
        status="正在检查正式发行版…";offer=null;ready=null;progress=-1;busy=true
        operation=scope.launch{
            try{
                val current=withContext(Dispatchers.IO){installedRelease50(context)}
                val found=transport.check(current)
                offer=found
                status=if(found==null)"当前已是最新正式版本" else "发现新版本 ${found.version}"
            }catch(e:CancellationException){throw e}
            catch(e:Exception){status=fail(e)}
            finally{busy=false;progress=-1}
        }
    }

    fun download(selected:ReleaseOffer50){
        if(busy)return
        busy=true;status="正在获取更新安装包…";progress=0;ready=null
        operation=scope.launch{
            var pending:File?=null
            var complete=false
            try{
                val file=withContext(Dispatchers.IO){
                    val dir=File(context.cacheDir,"app_updates")
                    if(!dir.isDirectory&&!dir.mkdirs())throw ReleaseUpdateFailure50("无法创建更新缓存")
                    val expiry=System.currentTimeMillis()-48*60*60*1000L
                    dir.listFiles()?.forEach{old->if(old.isFile&&old.name.startsWith("mist-update-")&&old.lastModified()<expiry)old.delete()}
                    if(dir.usableSpace<selected.bytes*2+8*1024*1024L)throw ReleaseUpdateFailure50("存储空间不足")
                    File.createTempFile("mist-update-",".apk",dir).also{pending=it}
                }
                // Set progress on the coroutine/UI scope, at most once per changed percentage.
                val latest=AtomicInteger(0)
                val progressJob=launch { while(isActive){progress=latest.get();delay(100)} }
                try{transport.download(selected,file){latest.set(it)}}finally{progressJob.cancel()}
                progress=-1;status="正在验证安装包签名及版本…"
                withContext(Dispatchers.IO){
                    val current=installedRelease50(context)
                    validateArchiveIdentity50(selected,current,archiveRelease50(context,file))
                }
                ready=ReadyUpdate50(selected,file);complete=true
                status="安装包已验证，等待你确认安装。覆盖安装会保留现有数据。"
            }catch(e:CancellationException){throw e}
            catch(e:Exception){status=fail(e)}
            finally{if(!complete)pending?.delete();busy=false;progress=-1}
        }
    }

    fun install(selected:ReadyUpdate50){
        if(busy)return
        busy=true;status="正在确认安装包…"
        operation=scope.launch {
            try{
                withContext(Dispatchers.IO){
                    val job=currentCoroutineContext()[Job]!!
                    recheckReleaseFile50(selected.file,selected.offer){job.isActive}
                    validateArchiveIdentity50(selected.offer,installedRelease50(context),archiveRelease50(context,selected.file))
                }
                if(!context.packageManager.canRequestPackageInstalls()){
                    status="请在系统设置中允许雾漫安装应用。授权后返回，再点击安装更新。"
                    context.startActivity(Intent(AndroidSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${context.packageName}")))
                }else{
                    val uri=FileProvider.getUriForFile(context,context.packageName+".app_updates",selected.file)
                    val intent=Intent(Intent.ACTION_INSTALL_PACKAGE).apply{
                        setDataAndType(uri,"application/vnd.android.package-archive")
                        clipData=ClipData.newRawUri("雾漫更新",uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(intent)
                    status="安装由系统确认；若取消，可以再次点击安装更新。"
                }
            }catch(e:CancellationException){throw e}
            catch(e:ReleaseUpdateFailure50){
                selected.file.delete();ready=null;status=fail(e)
            }catch(e:Exception){status=fail(e)}
            finally{busy=false}
        }
    }

    SettingsRow("检查更新",Icons.Outlined.SystemUpdate,value=if(busy)"处理中…" else l.automaticReleaseOffer502?.let{"新版本 ${it.version}"}){
        open=true
        if(!busy) {
            if(ready!=null){status="安装包已验证，等待你确认安装。"}
            else if(l.automaticReleaseOffer502!=null){
                offer=l.automaticReleaseOffer502
                status="发现新版本 ${offer?.version}"
            }else check()
        }
    }
    if(open)Panel("版本更新",{operation?.cancel();open=false},centered=true,showClose=false){
        Text(status,fontSize=14.sp)
        offer?.let{
            Text("正式版 ${it.version} · ${"%.1f".format(it.bytes/1048576.0)} MB",
                fontSize=12.sp,color=mute)
        }
        if(busy){
            if(progress>=0)LinearProgressIndicator(progress={progress/100f},modifier=Modifier.fillMaxWidth())
            else LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End,verticalAlignment=Alignment.CenterVertically){
            TextButton(onClick={haptic(l);operation?.cancel();open=false}){Text(if(busy)"取消" else "关闭")}
            if(!busy){
                val cached=ready
                val found=offer
                when{
                    cached!=null->TextButton(onClick={haptic(l);install(cached)}){Text("安装更新")}
                    found!=null->TextButton(onClick={haptic(l);download(found)}){Text("获取更新包")}
                    else->TextButton(onClick={haptic(l);check()}){Text("重新检查")}
                }
            }
        }
    }
}
