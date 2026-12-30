@file:OptIn(coil.annotation.ExperimentalCoilApi::class)
package cn.mist.reader

import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

internal data class StorageBreakdown(
    val imageBytes:Long=0,
    val chapterBytes:Long=0,
    val downloadBytes:Long=0,
    val localBytes:Long=0,
) {
    val total:Long get()=imageBytes+chapterBytes+downloadBytes+localBytes
}

private fun folderBytes(root:File):Long = runCatching {
    val parent=root.canonicalFile
    if(!root.exists())0L else root.walkTopDown().onEnter {
        !java.nio.file.Files.isSymbolicLink(it.toPath()) && it.canonicalFile.toPath().startsWith(parent.toPath())
    }.filter{it.isFile && !java.nio.file.Files.isSymbolicLink(it.toPath())}.sumOf{it.length()}
}.getOrDefault(0L)

internal suspend fun storageBreakdown(l:Library):StorageBreakdown {
    // Snapshot Compose state on the calling UI thread. Only filesystem accounting runs off-main.
    val downloadFolders=(l.saved.map{it.folder}+l.queue.map{it.id}+l.pendingCacheCleanup501)
        .filter{it.matches(Regex("[a-f0-9-]{36}"))}.distinct()
    val localFolders=l.localCopies.map{it.id}.filter{it.matches(Regex("[0-9]+"))}.distinct()
    val files=l.files
    val cache=l.host.cacheDir
    return withContext(Dispatchers.IO) {
        StorageBreakdown(folderBytes(File(cache,"image_cache")),folderBytes(File(cache,"rolling_chapters")),
            downloadFolders.sumOf{folderBytes(File(files,it))},localFolders.sumOf{folderBytes(File(files,it))})
    }
}

internal enum class TemporaryCacheKind(val label:String) {
    Images("图片缓存"), Chapters("预读章节缓存")
}

/** Never delete filesDir, downloads, local imports, or provider storage. */
internal suspend fun clearTemporaryCache(l:Library,kind:TemporaryCacheKind) {
    when(kind) {
        TemporaryCacheKind.Images->{
            l.host.images.memoryCache?.clear()
            withContext(Dispatchers.IO){l.host.images.diskCache?.clear()}
        }
        TemporaryCacheKind.Chapters->rollingChapterCache(l).clear()
    }
}

/** Do not copy raw messages, source names, URLs, queries, reading records, or logcat. */
internal suspend fun safeDiagnosticReport(l:Library):String {
    val version=runCatching{l.host.packageManager.getPackageInfo(l.host.packageName,0).versionName}.getOrNull().orEmpty()
    val count=l.providers.size
    val enabled=l.providers.count{it.active}
    val checked=l.sourceInfo.values.map{it.status}
    val stages=listOf("搜索","发现","目录","画页","图片").associateWith { stage ->
        l.sourceInfo.values.count { it.status!="正常" && it.detail.contains("$stage：") }
    }
    val failures=l.lastImportDiagnostics?.rejectedCount ?: 0
    val done=l.sourceTestDone
    val total=l.sourceTestTotal
    val importReport=l.previewImportReport
    val file=l.host.diagnosticFile()
    return withContext(Dispatchers.IO) {
        buildString {
            appendLine("雾漫 · 本地诊断")
            appendLine("应用版本：${version.take(60)}")
            appendLine("Android API：${Build.VERSION.SDK_INT}")
            appendLine("图源总数：$count；启用：$enabled")
            appendLine("校验：正常 ${checked.count{it=="正常"}}；失败 ${checked.count{it=="失败"||it=="原生待适配"}}；其余或待确认 ${checked.count{it!="正常"&&it!="失败"&&it!="原生待适配"}}")
            appendLine("最近校验进度：$done/$total")
            appendLine("失败或待确认阶段："+stages.entries.joinToString(" · "){"${it.key} ${it.value}"})
            appendLine("最近导入过滤：$failures 项")
            if(importReport!=null)appendLine("当前导入预览：接受 ${importReport.accepted.size}；拒绝 ${importReport.rejected.size}")
            appendLine("本地异常（仅类型与项目代码位置）")
            val safeLines=runCatching {
                if(!file.isFile)emptyList() else file.bufferedReader(Charsets.UTF_8).useLines{lines->
                    lines.take(100).filter{ line->
                        line.length<=240 && (line.matches(Regex("[A-Za-z_][A-Za-z0-9_.$]*?(?:Exception|Error|Throwable)")) ||
                            line.matches(Regex("cn\\.mist\\.reader\\.[A-Za-z0-9_.$<>-]+:[0-9-]+")))
                    }.toList()
                }
            }.getOrDefault(emptyList())
            if(safeLines.isEmpty())appendLine("无记录") else safeLines.forEach{appendLine(it)}
        }
    }
}
