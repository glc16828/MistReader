package cn.mist.reader

import android.content.Intent
import android.net.Uri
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

private data class SettingsDestination(val key:String,val title:String,val icon:ImageVector)
private val settingsDestinations=listOf(
    SettingsDestination("appearance","外观与导航",Icons.Rounded.Palette),
    SettingsDestination("shelf","收藏与记录",Icons.Rounded.Bookmarks),
    SettingsDestination("storage","存储空间",Icons.Rounded.Storage),
    SettingsDestination("privacy","备份与恢复",Icons.Rounded.Shield),
    SettingsDestination("about","关于雾漫",Icons.Rounded.Info),
)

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
    Row(Modifier.fillMaxWidth().heightIn(min=56.dp)
        .clip(RoundedCornerShape(14.dp)).clickable(enabled=enabled){view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);click()}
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
private fun SettingsToggle(title:String,icon:ImageVector,checked:Boolean,sub:String?=null,change:(Boolean)->Unit){
    val interaction=remember{MutableInteractionSource()}
    val view=LocalView.current
    Row(Modifier.fillMaxWidth().heightIn(min=56.dp).clip(RoundedCornerShape(14.dp))
        .toggleable(checked,interactionSource=interaction,indication=null,role=Role.Switch,onValueChange={
            if(it!=checked)view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            change(it)
        })
        .padding(horizontal=8.dp,vertical=9.dp),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(13.dp)){
        SettingsIcon(icon)
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)){
            Text(title,fontSize=15.sp,fontWeight=FontWeight.Medium)
            if(sub!=null)Text(sub,fontSize=11.sp,color=mute,lineHeight=15.sp)
        }
        LiquidSwitch(checked,change,interactive=false,sharedInteraction=interaction)
    }
}

@Composable
private fun ChoiceRow(title:String,icon:ImageVector,options:List<String>,selected:Int,
                      sub:String?=null,colors:List<Color>?=null,choose:(Int)->Unit){
    val view=LocalView.current
    var open by remember{mutableStateOf(false)}
    Box {
        SettingsRow(title,icon,options.getOrNull(selected),sub,dropdown=true){open=true}
        DropdownMenu(expanded=open,onDismissRequest={open=false}) {
            options.forEachIndexed{index,label->
                val color=colors?.getOrNull(index)
                DropdownMenuItem(text={
                    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
                        if(color!=null&&color!=Color.Unspecified)Box(Modifier.size(18.dp).clip(RoundedCornerShape(6.dp)).background(color))
                        Text(label)
                    }
                },onClick={open=false;if(index!=selected){view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);choose(index)}},
                    trailingIcon={if(index==selected)Icon(Icons.Rounded.Check,"当前选择",tint=accent,modifier=Modifier.size(18.dp))})
            }
        }
    }
}

private val paletteIds=listOf(PaletteMonet,PaletteCover)+(0..7).toList()
private val paletteNames=listOf("跟随系统 · 莫奈","封面取色","暖雾","静蓝","松绿","烟紫","杏茶","雾青","玫瑰","墨黑")
private val paletteColors=listOf(Color.Unspecified,Color.Unspecified,Color(0xffa33b4d),Color(0xff3a63b7),Color(0xff477d65),Color(0xff7154b4),
    Color(0xff925621),Color(0xff216f77),Color(0xff9b476b),Color(0xff242424))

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
        SettingsDivider()
        SettingsToggle("仅 Wi-Fi 下载",Icons.Rounded.Wifi,l.wifiOnly,change=l::changeWifiOnly)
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
    SettingsNote("清理临时缓存不会删除已下载章节、本地导入、收藏或阅读记录。")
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
    Column(Modifier.fillMaxWidth().padding(top=10.dp,bottom=13.dp),horizontalAlignment=Alignment.CenterHorizontally,
        verticalArrangement=Arrangement.spacedBy(6.dp)){
        if(icon!=null)Image(icon,"雾漫图标",Modifier.size(62.dp))
        else Icon(Icons.Rounded.AutoStories,null,tint=accent,modifier=Modifier.size(56.dp))
        Text("雾漫",fontSize=25.sp,fontWeight=FontWeight.Bold)
        Text("版本 $version",fontSize=13.sp,color=mute)
        
    }
}

@Composable
fun Settings(l:Library){
    val look=l.host.appearance
    val scope=rememberCoroutineScope()
    var section by rememberSaveable{mutableStateOf("")}
    BackHandler(!LocalNavigationPreview.current&&l.screen==Screen.Settings&&section.isNotEmpty()){section=""}
    var preview by remember{mutableStateOf<BackupPreview?>(null)}
    var opening by remember{mutableStateOf(false)}
    var backupError by remember{mutableStateOf(false)}
    fun inspectBackup(uri:Uri?){
        if(opening||l.importing||l.sourcesSaving)return
        opening=true
        scope.launch {
            try{val value=l.previewBackup(uri);if(section=="privacy")preview=value}
            catch(e:CancellationException){throw e}
            catch(_:Exception){if(section=="privacy")backupError=true}
            finally{opening=false}
        }
    }
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")){it?.let(l::exportBackup)}
    val restore=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){it?.let(::inspectBackup)}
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
    LaunchedEffect(section){if(section=="reading")section="";if(section!="privacy")preview=null}
    Column(Modifier.fillMaxSize()){
        if(section.isEmpty()) Header(l,"设置")
        else {
            Row(inset.fillMaxWidth().padding(top=9.dp,bottom=6.dp),verticalAlignment=Alignment.CenterVertically){
                Bubble(Icons.Rounded.ArrowBack,"返回设置"){section=""}
            }
            Text(settingsDestinations.firstOrNull{it.key==section}?.title.orEmpty(),
                modifier=inset.fillMaxWidth().padding(top=6.dp,bottom=13.dp),
                fontSize=32.sp,fontWeight=FontWeight.Bold,letterSpacing=(-.9).sp)
        }
        val pageScroll=key(section){rememberScrollState()}
        Column(Modifier.weight(1f).verticalScroll(pageScroll).then(inset).padding(bottom=112.dp),
            verticalArrangement=Arrangement.spacedBy(14.dp)){
            when(section){
                ""->{
                    SettingsGroup("偏好"){
                        settingsDestinations.take(2).forEachIndexed{index,dest->
                            if(index>0)SettingsDivider()
                            SettingsRow(dest.title,dest.icon){section=dest.key}
                        }
                    }
                    SettingsGroup("数据管理"){
                        settingsDestinations.drop(2).dropLast(1).forEachIndexed{index,dest->
                            if(index>0)SettingsDivider()
                            SettingsRow(dest.title,dest.icon){section=dest.key}
                        }
                    }
                    AboutBrand(l)
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly){
                        TextButton(onClick={openProjectPage(l,"$ProjectUrl/releases")}){Text("检查更新",fontSize=12.sp)}
                        TextButton(onClick={openProjectPage(l,ProjectUrl)}){Text("项目地址",fontSize=12.sp)}
                        TextButton(onClick={openProjectPage(l,"$ProjectUrl/blob/main/LICENSE")}){Text("开源许可",fontSize=12.sp)}
                    }
                    TextButton(onClick={diagnostic.launch("雾漫诊断.txt")},enabled=!diagnosticBusy,
                        modifier=Modifier.align(Alignment.CenterHorizontally)){
                        Text(if(diagnosticBusy)"导出中…" else "导出诊断报告",fontSize=12.sp)
                    }
                }
                "appearance"->{
                    SettingsGroup("主题"){
                        val selected=when(look.theme){1->0;2->3;else->if(l.dark)2 else 1}
                        ChoiceRow("外观模式",Icons.Rounded.DarkMode,listOf("跟随系统","浅色","深色","纯黑"),selected){
                            when(it){
                                0->look.selectTheme(1)
                                3->look.selectTheme(2)
                                else->{look.selectTheme(0);l.dark=it==2;l.toggle("dark",l.dark)}
                            }
                        }
                        SettingsDivider()
                        ChoiceRow("主题色",Icons.Rounded.Palette,paletteNames,paletteIds.indexOf(look.palette),
                            sub="封面取色仅作用于作品详情与阅读器",colors=paletteColors){look.selectPalette(paletteIds[it])}
                    }
                    SettingsGroup("底部导航"){
                        SettingsToggle("固定底部导航",Icons.Rounded.ViewDay,!look.compactDock,"关闭后随滑动收起"){look.selectCompact(!it)}
                        SettingsDivider()
                        SettingsToggle("合并搜索按钮",Icons.Rounded.Search,look.mergedSearch,"将搜索并入 Dock",look::selectMergedSearch)
                    }
                    SettingsGroup("视觉效果"){
                        val glassMode=if(look.quality==0&&!l.lens)1 else look.quality
                        ChoiceRow("玻璃效果",Icons.Rounded.BlurOn,listOf("完整光学","轻量模糊","静态半透"),glassMode){
                            look.selectQuality(it);l.lens=it==0;l.toggle("lens",l.lens)
                        }
                    }
                    SettingsNote("触感反馈和减少动态效果遵循系统设置。")
                }
                "shelf"->{
                    SettingsGroup{
                        ChoiceRow("收藏排序",Icons.Rounded.Sort,listOf("最近收藏","最近阅读","漫画名称"),l.shelfSort){
                            l.changeShelfSort(it)
                        }
                        SettingsDivider()
                        val hours=listOf(0,24,72,168)
                        ChoiceRow("自动追更",Icons.Rounded.Update,listOf("手动","每天","每三天","每周"),hours.indexOf(l.updateFrequency).coerceAtLeast(0),"仅在 Wi-Fi 下分批检查"){
                            l.changeUpdateFrequency(hours[it])
                        }
                        SettingsDivider()
                        SettingsRow("阅读历史",Icons.Rounded.History){l.go(Screen.History)}
                    }
                }
                "storage"->StorageSettings(l)
                "privacy"->{
                    SettingsGroup("隐私"){
                        SettingsToggle("无痕阅读",Icons.Rounded.VisibilityOff,l.incognito,"不新增阅读历史或临时章节缓存",l::changeIncognito)
                    }
                    SettingsGroup("备份"){
                        SettingsToggle("自动本地备份",Icons.Rounded.CloudOff,l.autoBackup,"仅在本机保存",l::changeAutoBackup)
                        SettingsDivider()
                        SettingsRow("导出备份",Icons.Rounded.Save,sub="收藏、历史、公开图源及设置"){export.launch("雾漫备份.json")}
                        SettingsDivider()
                        SettingsRow("从文件恢复",Icons.Rounded.Restore,if(opening)"读取中…" else null,enabled=!opening&&!l.importing&&!l.sourcesSaving){restore.launch(arrayOf("application/json","*/*"))}
                        SettingsDivider()
                        SettingsRow("恢复自动备份",Icons.Rounded.History,enabled=!opening&&!l.importing&&!l.sourcesSaving){inspectBackup(null)}
                    }
                    SettingsNote("不包含账号凭据、请求头、临时变量、漫画文件或下载内容。包含可能涉及个人阅读习惯的收藏与历史，请妥善保存。无法安全导出的图源会跳过。")
                }
                "about"->{
                    AboutBrand(l)
                    SettingsGroup{
                        SettingsRow("检查更新",Icons.Rounded.SystemUpdate,sub="查看 GitHub 发行页面"){openProjectPage(l,"$ProjectUrl/releases")}
                        SettingsDivider()
                        SettingsRow("项目地址",Icons.Rounded.Code,"GitHub"){openProjectPage(l,ProjectUrl)}
                        SettingsDivider()
                        SettingsRow("开源许可",Icons.Rounded.Description,"GPL-3.0"){openProjectPage(l,"$ProjectUrl/blob/main/LICENSE")}
                        SettingsDivider()
                        SettingsRow("导出诊断报告",Icons.Rounded.BugReport,if(diagnosticBusy)"导出中…" else null,
                            "仅版本、校验计数及异常类型和代码位置",enabled=!diagnosticBusy){diagnostic.launch("雾漫诊断.txt")}
                    }
                    SettingsNote("诊断文件不会上传，且不包含图源名称、网址、漫画、搜索词、登录数据或请求内容。")
                }
                else->LaunchedEffect(section){section=""}
            }
        }
    }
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
