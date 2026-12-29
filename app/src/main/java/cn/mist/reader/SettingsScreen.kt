package cn.mist.reader

import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.compose.ui.graphics.toArgb
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import android.view.HapticFeedbackConstants
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val ProjectUrl = "https://github.com/glc16828/MistReader"

private val paletteIds=listOf(PaletteDefault,PaletteCover,PaletteCustom)
private val paletteNames=listOf("默认","封面取色","自定义颜色")

@Composable
private fun SettingsGroup(title:String?=null,content:@Composable ColumnScope.()->Unit){
    Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
        if(title!=null)Text(title,fontSize=12.sp,fontWeight=FontWeight.Medium,color=mute,
            modifier=Modifier.padding(start=12.dp,top=5.dp))
        Glass(Modifier.fillMaxWidth(),radius=23.dp,panel=true){
            Column(Modifier.fillMaxWidth().padding(horizontal=10.dp,vertical=3.dp),content=content)
        }
    }
}

@Composable
private fun SettingsDivider(){
    HorizontalDivider(Modifier.padding(start=48.dp,end=5.dp),
        color=MaterialTheme.colorScheme.outlineVariant.copy(alpha=.42f))
}

@Composable
private fun SettingsIcon(icon:ImageVector){
    Icon(icon,null,tint=accent,modifier=Modifier.size(23.dp))
}

@Composable
private fun SettingsRow(title:String,icon:ImageVector,value:String?=null,sub:String?=null,
    enabled:Boolean=true,dropdown:Boolean=false,click:()->Unit){
    val view=LocalView.current
    val feedback=FeedbackEnabled.current
    Row(Modifier.fillMaxWidth().heightIn(min=56.dp)
        .clip(RoundedCornerShape(14.dp)).clickable(enabled=enabled){if(feedback)view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);click()}
        .padding(horizontal=8.dp,vertical=9.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(13.dp)){
        SettingsIcon(icon)
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)){
            Text(title,fontSize=15.sp,fontWeight=FontWeight.Medium,
                color=if(enabled)MaterialTheme.colorScheme.onSurface else mute)
            if(sub!=null)Text(sub,fontSize=11.sp,color=mute,lineHeight=15.sp)
        }
        if(value!=null)Text(value,fontSize=13.sp,color=mute,maxLines=1,overflow=TextOverflow.Ellipsis,
            modifier=Modifier.widthIn(max=124.dp))
        Icon(if(dropdown)Icons.Rounded.ExpandMore else Icons.Rounded.ChevronRight,null,
            tint=mute.copy(alpha=.78f),modifier=Modifier.size(18.dp))
    }
}

@Composable
private fun SettingsToggle(title:String,icon:ImageVector,checked:Boolean,sub:String?=null,
                           enabled:Boolean=true,change:(Boolean)->Unit){
    val interaction=remember{MutableInteractionSource()}
    val view=LocalView.current
    val feedback=FeedbackEnabled.current
    Row(Modifier.fillMaxWidth().heightIn(min=56.dp).clip(RoundedCornerShape(14.dp))
        .toggleable(checked,enabled=enabled,interactionSource=interaction,indication=null,role=Role.Switch,onValueChange={
            if(feedback&&it!=checked)view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            change(it)
        })
        .padding(horizontal=8.dp,vertical=9.dp),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(13.dp)){
        SettingsIcon(icon)
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)){
            Text(title,fontSize=15.sp,fontWeight=FontWeight.Medium)
            if(sub!=null)Text(sub,fontSize=11.sp,color=mute,lineHeight=15.sp)
        }
        LiquidSwitch(checked,change,enabled=enabled,interactive=false,sharedInteraction=interaction)
    }
}

@Composable
private fun ChoiceRow(title:String,icon:ImageVector,options:List<String>,selected:Int,
                      sub:String?=null,colors:List<Color>?=null,choose:(Int)->Unit){
    val view=LocalView.current
    val feedback=FeedbackEnabled.current
    var open by remember{mutableStateOf(false)}
    SettingsRow(title,icon,options.getOrNull(selected),sub,dropdown=true){open=true}
    if(open&&!LocalNavigationPreview.current)Panel(title,{open=false}){
        SettingsGroup {
            options.forEachIndexed{index,label->
                if(index>0)SettingsDivider()
                Row(Modifier.fillMaxWidth().heightIn(min=54.dp).clip(RoundedCornerShape(14.dp)).clickable{
                    open=false
                    if(feedback&&index!=selected)view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    choose(index)
                }.padding(horizontal=12.dp,vertical=9.dp),verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(10.dp)){
                    val color=colors?.getOrNull(index)
                    if(color!=null&&color!=Color.Unspecified)Box(Modifier.size(22.dp).clip(RoundedCornerShape(7.dp)).background(color))
                    Text(label,Modifier.weight(1f),fontSize=15.sp)
                    if(index==selected)Icon(Icons.Rounded.Check,"当前选择",tint=accent,modifier=Modifier.size(20.dp))
                }
            }
        }
    }
}

private fun colorHex(color:Int)="%06X".format(color and 0xffffff)

@Composable
private fun CustomAccentPanel(look:Appearance,close:()->Unit){
    var input by remember{mutableStateOf(colorHex(look.customColor))}
    val initial=remember{FloatArray(3).apply{android.graphics.Color.colorToHSV(look.customColor,this)}}
    var h by remember{mutableFloatStateOf(initial[0])}
    var s by remember{mutableFloatStateOf(initial[1])}
    var v by remember{mutableFloatStateOf(initial[2])}
    val view=LocalView.current
    val feedback=FeedbackEnabled.current
    fun update(hue:Float=h,sat:Float=s,value:Float=v){
        h=hue;s=sat;v=value
        input=colorHex(android.graphics.Color.HSVToColor(floatArrayOf(h,s,v)))
    }
    val parsed=parseCustomAccent(input)
    val preview=Color(parsed?:look.customColor)
    Panel("自定义颜色",close){
        Column(Modifier.fillMaxWidth().heightIn(max=480.dp).verticalScroll(rememberScrollState())){
        SettingsGroup{
            Column(Modifier.fillMaxWidth().padding(12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                Box(Modifier.fillMaxWidth().height(54.dp).clip(RoundedCornerShape(14.dp)).background(preview))
                OutlinedTextField(value=input,onValueChange={value->
                    if(value.length<=7){
                        input=value
                        parseCustomAccent(value)?.let{color->
                            val hsv=FloatArray(3);android.graphics.Color.colorToHSV(color,hsv)
                            h=hsv[0];s=hsv[1];v=hsv[2]
                        }
                    }
                },label={Text("HEX 颜色值")},prefix={Text("#")},singleLine=true,
                    isError=parsed==null,modifier=Modifier.fillMaxWidth())
                Text("色相",fontSize=12.sp,color=mute)
                Slider(h,{update(hue=it)},valueRange=0f..359.9f,onValueChangeFinished={if(feedback)view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)})
                Text("饱和度",fontSize=12.sp,color=mute)
                Slider(s,{update(sat=it)},onValueChangeFinished={if(feedback)view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)})
                Text("明度",fontSize=12.sp,color=mute)
                Slider(v,{update(value=it)},onValueChangeFinished={if(feedback)view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)})
                SettingsNote("应用会自动微调按钮和文字的亮度，保证浅色和深色模式中的对比度。")
                Button(onClick={parsed?.let{look.selectCustomColor(it);if(feedback)view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);close()}},
                    enabled=parsed!=null,modifier=Modifier.fillMaxWidth()){Text("应用颜色")}
            }
        }
        }
    }
}

/** Shared global reading preferences used by the main settings page and the reader's Settings panel. */
@Composable
internal fun ReadingSettings43(l:Library) {
    SettingsGroup {
        SettingsToggle("退出阅读时提醒收藏",Icons.Rounded.BookmarkAdd,l.remindFavorite,"未收藏的作品仅提醒一次",
            change={l.changeReadingPreference("remindFavorite",it)})
        SettingsDivider()
        SettingsToggle("显示状态栏",Icons.Rounded.ViewDay,l.readerShowStatusBar,change={l.changeReadingPreference("readerShowStatusBar",it)})
        SettingsDivider()
        SettingsToggle("自动裁边",Icons.Rounded.Crop,l.readerAutoCrop,"自动去除纯色页边，保留漫画内容",
            change={l.changeReadingPreference("readerAutoCrop",it)})
        SettingsDivider()
        SettingsToggle("智能换源",Icons.Rounded.SwapHoriz,l.readerSmartSwitch,
            "整话加载失败时尝试已确认的同作品同章节；无痕和离线阅读时不自动查找",
            change={l.changeReadingPreference("readerSmartSwitch",it)})
        SettingsDivider()
        SettingsToggle("启动时继续阅读",Icons.Rounded.PlayArrow,l.resumeOnStartup,"冷启动时打开最近可续读章节；无痕模式暂停",
            change={l.changeReadingPreference("resumeOnStartup",it)})
        SettingsDivider()
        SettingsToggle("阅读时保持屏幕常亮",Icons.Rounded.LightMode,l.readerAlwaysOn,"关闭时跟随系统休眠",
            change={l.changeReadingPreference("readerAlwaysOn",it)})
        SettingsDivider()
        SettingsToggle("无痕阅读",Icons.Rounded.VisibilityOff,l.incognito,"不保存本次阅读历史及临时章节缓存",change=l::changeIncognito)
        SettingsDivider()
        SettingsToggle("音量键翻页",Icons.Rounded.VolumeUp,l.readerVolumePaging,change={l.changeReadingPreference("readerVolumePaging",it)})
    }
}

@Composable
private fun SettingsNote(text:String){
    Text(text,color=mute,fontSize=12.sp,lineHeight=17.sp,modifier=Modifier.padding(horizontal=12.dp))
}

private fun openProjectPage(l:Library,url:String){
    runCatching{l.host.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))}
        .onFailure{l.notify("没有可打开链接的浏览器")}
}

private fun bytesText(l:Library,n:Long)=android.text.format.Formatter.formatFileSize(l.host,n)

@Composable
private fun StorageSettings(l:Library){
    val scope=rememberCoroutineScope()
    var storage by remember{mutableStateOf<StorageBreakdown?>(null)}
    var refresh by remember{mutableIntStateOf(0)}
    var clearing by remember{mutableStateOf(false)}
    var confirm by remember{mutableStateOf<TemporaryCacheKind?>(null)}
    LaunchedEffect(refresh,l.saved.map{it.folder},l.queue.map{it.id},l.localCopies.map{it.id}){
        storage=storageBreakdown(l)
    }
    val data=storage
    if(data!=null) {
        Column(Modifier.fillMaxWidth().padding(horizontal=12.dp,vertical=8.dp),verticalArrangement=Arrangement.spacedBy(9.dp)){
            Text("漫画与缓存",color=mute,fontSize=13.sp)
            Text(bytesText(l,data.total),fontSize=31.sp,fontWeight=FontWeight.Bold,letterSpacing=(-.8).sp)
            val pieces=listOf(data.imageBytes to accent,data.chapterBytes to MaterialTheme.colorScheme.tertiary,
                data.downloadBytes to Color(0xff7597bf),data.localBytes to Color(0xff81a48a))
            Row(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(5.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),horizontalArrangement=Arrangement.spacedBy(2.dp)){
                if(data.total>0)pieces.filter{it.first>0}.forEach{(size,color)->
                    Box(Modifier.weight(size.toFloat()/data.total.toFloat()).fillMaxHeight().background(color))
                }
            }
        }
    }
    SettingsGroup("存储"){
        SettingsRow("离线下载",Icons.Rounded.Download,data?.let{bytesText(l,it.downloadBytes)},
            "已保存 ${l.saved.size} 个章节"){l.go(Screen.Downloads)}
        SettingsDivider()
        SettingsRow("本地漫画",Icons.Rounded.Folder,data?.let{bytesText(l,it.localBytes)},"查看已导入的本地副本"){l.sheet="local-library"}
    }
    SettingsGroup("临时缓存"){
        val limits=listOf(64,128,256,512,1024,2048)
        ChoiceRow("缓存容量",Icons.Rounded.Storage,limits.map{"$it MB"},limits.indexOf(l.cacheLimitMb).coerceAtLeast(0),"重启应用后生效"){
            l.changeCacheLimitMb(limits[it])
        }
        SettingsDivider()
        SettingsRow("清理图片缓存",Icons.Rounded.CleaningServices,data?.let{bytesText(l,it.imageBytes)},enabled=!clearing){
            confirm=TemporaryCacheKind.Images
        }
        SettingsDivider()
        SettingsRow("清理预读章节",Icons.Rounded.DeleteSweep,data?.let{bytesText(l,it.chapterBytes)},enabled=!clearing){
            confirm=TemporaryCacheKind.Chapters
        }
        SettingsDivider()
        SettingsRow("刷新空间统计",Icons.Rounded.Refresh,enabled=!clearing){refresh++}
    }
    SettingsNote("临时图片和预读章节按容量自动清理；离线下载永久保留。仅 Wi-Fi 下载在离线下载页设置。")
    val target=confirm
    if(target!=null)AlertDialog(onDismissRequest={confirm=null},title={Text("清理${target.label}")},
        text={Text("仅清理这一类可重新获取的临时缓存。下载及本地漫画会保留。")},
        confirmButton={TextButton(onClick={
            confirm=null;clearing=true
            scope.launch{
                try{clearTemporaryCache(l,target);refresh++;l.notify("已清理${target.label}")}
                catch(e:CancellationException){throw e}
                catch(_:Exception){l.notify("清理未完成，请重试")}
                finally{clearing=false}
            }
        }){Text("清理")}},dismissButton={TextButton(onClick={confirm=null}){Text("取消")}})
}

@Composable
private fun AboutBrand(l:Library){
    val version=remember{runCatching{l.host.packageManager.getPackageInfo(l.host.packageName,0).versionName}.getOrNull().orEmpty()}
    val icon=remember{runCatching{l.host.packageManager.getApplicationIcon(l.host.applicationInfo).toBitmap(144,144).asImageBitmap()}.getOrNull()}
    Column(Modifier.fillMaxWidth().padding(top=4.dp,bottom=4.dp),horizontalAlignment=Alignment.CenterHorizontally,
        verticalArrangement=Arrangement.spacedBy(6.dp)){
        if(icon!=null)Image(icon,"雾漫图标",Modifier.size(48.dp))
        else Icon(Icons.Rounded.AutoStories,null,tint=accent,modifier=Modifier.size(56.dp))
        Text("雾漫",fontSize=21.sp,fontWeight=FontWeight.Bold)
        Text("版本 $version",fontSize=13.sp,color=mute)
        
    }
}

@Composable
fun Settings(l:Library){
    val look=l.host.appearance
    val scope=rememberCoroutineScope()
    var section by rememberSaveable{mutableStateOf("")}
    var customColorOpen by remember{mutableStateOf(false)}
    BackHandler(!LocalNavigationPreview.current&&l.screen==Screen.Settings&&section.isNotEmpty()){section=""}
    var preview by remember{mutableStateOf<BackupPreview?>(null)}
    var opening by remember{mutableStateOf(false)}
    var backupError by remember{mutableStateOf(false)}
    fun inspectBackup(uri:Uri?){
        if(opening||l.importing||l.sourcesSaving)return
        opening=true
        scope.launch {
            try{val value=l.previewBackup(uri);if(section=="backup")preview=value}
            catch(e:CancellationException){throw e}
            catch(_:Exception){if(section=="backup")backupError=true}
            finally{opening=false}
        }
    }
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")){it?.let(l::exportBackup)}
    val restore=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){it?.let(::inspectBackup)}
    val backupTree=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()){it?.let(l::changeBackupFolder)}
    var sourceRecordsOpen by remember{mutableStateOf(false)}
    var diagnosticBusy by remember{mutableStateOf(false)}
    val diagnostic=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")){uri->
        if(uri!=null){
            diagnosticBusy=true
            scope.launch{
                try{
                    val report=safeDiagnosticReport(l)
                    withContext(Dispatchers.IO){
                        requireNotNull(l.host.contentResolver.openOutputStream(uri,"wt")).use{it.write(report.toByteArray(Charsets.UTF_8))}
                    }
                    l.notify("脱敏诊断已导出")
                }catch(e:CancellationException){throw e}
                catch(_:Exception){l.notify("诊断导出失败")}
                finally{diagnosticBusy=false}
            }
        }
    }
    LaunchedEffect(section){if(section!="backup")preview=null}
    Column(Modifier.fillMaxSize()){
        if(section.isEmpty()) Header(l,"设置")
        else {
            Row(inset.fillMaxWidth().padding(top=9.dp,bottom=6.dp),verticalAlignment=Alignment.CenterVertically){
                Bubble(Icons.Rounded.ArrowBack,"返回设置"){section=""}
            }
            Text(if(section=="storage")"存储空间" else if(section=="backup")"备份与恢复" else "设置",
                modifier=inset.fillMaxWidth().padding(top=6.dp,bottom=13.dp),
                fontSize=32.sp,fontWeight=FontWeight.Bold,letterSpacing=(-.9).sp)
        }
        val pageScroll=key(section){rememberScrollState()}
        Column(Modifier.weight(1f).verticalScroll(pageScroll).then(inset).padding(bottom=112.dp),
            verticalArrangement=Arrangement.spacedBy(14.dp)){
            when(section){
                ""->{
                    SettingsGroup("主题"){
                        val selected=when(look.theme){1->0;2->3;else->if(l.dark)2 else 1}
                        ChoiceRow("主题模式",Icons.Rounded.DarkMode,listOf("跟随系统","浅色","深色","纯黑"),selected){
                            when(it){
                                0->look.selectTheme(1)
                                3->look.selectTheme(2)
                                else->{look.selectTheme(0);l.dark=it==2;l.toggle("dark",l.dark)}
                            }
                        }
                        SettingsDivider()
                        ChoiceRow("主题色",Icons.Rounded.Palette,paletteNames,paletteIds.indexOf(look.palette),
                            colors=listOf(if(l.dark)Color(0xffe4e4e4) else Color(0xff242424),Color.Unspecified,Color(look.customColor))){
                            if(paletteIds[it]==PaletteCustom)customColorOpen=true else look.selectPalette(paletteIds[it])
                        }
                    }
                    SettingsGroup("界面"){
                        SettingsToggle("触感反馈",Icons.Rounded.Vibration,l.touch,change=l::changeInterfaceHaptics)
                        SettingsDivider()
                        SettingsToggle("玻璃效果",Icons.Rounded.BlurOn,look.quality!=2){look.selectQuality(if(it)0 else 2);l.lens=it;l.toggle("lens",it)}
                        SettingsDivider()
                        SettingsToggle("合并导航栏",Icons.Rounded.Search,look.mergedSearch,"将搜索并入底部导航",change=look::selectMergedSearch)
                        SettingsDivider()
                        SettingsToggle("固定导航栏",Icons.Rounded.ViewDay,!look.compactDock,"关闭后随滑动收起"){look.selectCompact(!it)}
                        SettingsDivider()
                        SettingsToggle("减弱动态效果",Icons.Rounded.SlowMotionVideo,l.reduceMotionPreference,"同时尊重系统无障碍设置",change=l::changeReduceMotion)
                    }
                    Text("阅读",fontSize=12.sp,fontWeight=FontWeight.Medium,color=mute,modifier=Modifier.padding(start=12.dp,top=5.dp))
                    ReadingSettings43(l)
                    SettingsGroup {
                        SettingsRow("存储空间",Icons.Rounded.Storage,sub="下载 · 临时缓存 · 本地漫画"){section="storage"}
                    }
                    SettingsGroup {
                        SettingsRow("备份与恢复",Icons.Rounded.Shield,sub="管理备份位置和记录"){section="backup"}
                    }
                    SettingsGroup {
                        SettingsRow("图源与诊断",Icons.Rounded.FactCheck,sub="导入与校验记录"){sourceRecordsOpen=true}
                    }
                    AboutBrand(l)
                    SettingsGroup("关于雾漫"){
                        SettingsRow("检查更新",Icons.Rounded.SystemUpdate){openProjectPage(l,"$ProjectUrl/releases")}
                        SettingsDivider()
                        SettingsRow("项目地址",Icons.Rounded.Code,"GitHub"){openProjectPage(l,ProjectUrl)}
                        SettingsDivider()
                        SettingsRow("开源许可",Icons.Rounded.Description,"GPL-3.0"){openProjectPage(l,"$ProjectUrl/blob/main/LICENSE")}
                        SettingsDivider()
                        SettingsRow("导出诊断报告",Icons.Rounded.BugReport,if(diagnosticBusy)"导出中…" else null,
                            enabled=!diagnosticBusy){diagnostic.launch("雾漫诊断.txt")}
                    }
                    SettingsNote("诊断仅保存在本机，不包含网址、作品名、搜索词或登录信息。")
                }
                "storage"->StorageSettings(l)
                "backup"->{
                    SettingsGroup("备份"){
                        val folderLabel=if(l.backupFolder.isBlank())"未选择" else runCatching{
                            DocumentsContract.getTreeDocumentId(Uri.parse(l.backupFolder)).substringAfter(':').ifBlank{"已授权文件夹"}
                        }.getOrDefault("已授权文件夹")
                        SettingsRow("备份位置",Icons.Rounded.FolderOpen,folderLabel,
                            if(l.backupFolder.isBlank())"未选择时手动导出可指定文件" else "已授权文件夹，可重新选择"){backupTree.launch(null)}
                        if(l.backupFolder.isNotBlank()){
                            SettingsDivider()
                            SettingsRow("恢复默认备份位置",Icons.Rounded.RestartAlt,"本机保存"){l.useDefaultBackupFolder()}
                        }
                        SettingsDivider()
                        SettingsToggle("自动备份",Icons.Rounded.CloudOff,l.autoBackup,"默认仅在本机保存；可使用指定文件夹",change=l::changeAutoBackup)
                        SettingsDivider()
                        SettingsRow("导出备份",Icons.Rounded.Save,sub="收藏、历史、公开图源及设置"){
                            if(l.backupFolder.isBlank())export.launch("雾漫备份.json") else l.exportBackupToFolder()
                        }
                        SettingsDivider()
                        SettingsRow("从文件恢复",Icons.Rounded.Restore,if(opening)"读取中…" else null,enabled=!opening&&!l.importing&&!l.sourcesSaving){restore.launch(arrayOf("application/json","*/*"))}
                        SettingsDivider()
                        SettingsRow("恢复本机自动备份",Icons.Rounded.History,enabled=!opening&&!l.importing&&!l.sourcesSaving){inspectBackup(null)}
                    }
                    SettingsNote(if(l.lastBackupAt>0L)"最近备份："+java.text.DateFormat.getDateTimeInstance().format(java.util.Date(l.lastBackupAt)) else "尚未创建备份")
                    SettingsNote("备份不含账号凭据、请求头、临时变量、漫画文件或下载内容。请妥善保存文件。")
                }
                else->LaunchedEffect(section){section=""}
            }
        }
    }
    if(sourceRecordsOpen&&!LocalNavigationPreview.current) SourceRecordsPanel(l){sourceRecordsOpen=false}
    if(customColorOpen&&!LocalNavigationPreview.current)CustomAccentPanel(look){customColorOpen=false}
    val report=preview
    if(report!=null)AlertDialog(onDismissRequest={preview=null},title={Text("备份恢复预览")},
        text={Column(verticalArrangement=Arrangement.spacedBy(7.dp)){
            Text("图源 ${report.sources} · 收藏 ${report.books}")
            Text("历史 ${report.history} · 书签 ${report.bookmarks}")
            Text("设置 ${report.settings} 项")
            if(report.skipped>0)Text("不安全或不可移植记录 ${report.skipped} 项已跳过。",color=mute)
            Text("仅合并现有数据，保留本地作品与下载；备份中的有效偏好会更新本机设置。",fontSize=13.sp,color=mute)
        }},confirmButton={TextButton(enabled=!l.importing&&!l.sourcesSaving,onClick={preview=null;l.restorePreviewedBackup(report)}){Text("确认恢复")}},
        dismissButton={TextButton(onClick={preview=null}){Text("取消")}})
    if(backupError)AlertDialog(onDismissRequest={backupError=false},title={Text("无法读取备份")},
        text={Text("文件不存在、格式不受支持或数据不完整。未修改本机记录。")},
        confirmButton={TextButton(onClick={backupError=false}){Text("知道了")}})
}
