package cn.mist.reader

import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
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
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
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

private val paletteIds=listOf(PaletteCover,PaletteDefault)
private val paletteNames=listOf("封面取色","简约黑白")

@Composable
private fun SettingsGroup(title:String?=null,content:@Composable ColumnScope.()->Unit){
    Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
        if(title!=null)Text(title,fontSize=13.sp,fontWeight=FontWeight.Medium,color=mute,
            modifier=Modifier.padding(start=12.dp,top=5.dp))
        Glass(Modifier.fillMaxWidth(),radius=24.dp,panel=true){
            Column(Modifier.fillMaxWidth().padding(horizontal=10.dp),content=content)
        }
    }
}

@Composable
private fun SettingsDivider(){
    HorizontalDivider(Modifier.padding(start=45.dp,end=8.dp),
        color=MaterialTheme.colorScheme.outlineVariant.copy(alpha=.42f))
}

@Composable
private fun SettingsIcon(icon:ImageVector){
    Icon(icon,null,tint=accent,modifier=Modifier.size(22.dp))
}

@Composable
internal fun SettingsRow(title:String,icon:ImageVector,value:String?=null,sub:String?=null,
    enabled:Boolean=true,dropdown:Boolean=false,modifier:Modifier=Modifier,click:()->Unit){
    val view=LocalView.current
    val feedback=FeedbackEnabled.current
    Row(modifier.fillMaxWidth().heightIn(min=56.dp)
        .clip(RoundedCornerShape(14.dp)).clickable(enabled=enabled){haptic(view,feedback);click()}
        .padding(horizontal=8.dp,vertical=7.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(11.dp)){
        SettingsIcon(icon)
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)){
            Text(title,fontSize=16.sp,fontWeight=FontWeight.Medium,
                color=if(enabled)MaterialTheme.colorScheme.onSurface else mute)
            if(sub!=null)Text(sub,fontSize=12.sp,color=mute,lineHeight=16.sp)
        }
        if(value!=null)Text(value,fontSize=13.sp,color=mute,maxLines=1,overflow=TextOverflow.Ellipsis,
            modifier=Modifier.widthIn(max=124.dp))
        if(enabled)Icon(if(dropdown)Icons.Rounded.ExpandMore else Icons.Rounded.ChevronRight,null,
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
            if(it!=checked)haptic(view,feedback)
            change(it)
        })
        .padding(horizontal=8.dp,vertical=7.dp),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(11.dp)){
        SettingsIcon(icon)
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)){
            Text(title,fontSize=16.sp,fontWeight=FontWeight.Medium,color=if(enabled)MaterialTheme.colorScheme.onSurface else mute)
            if(sub!=null)Text(sub,fontSize=12.sp,color=mute,lineHeight=16.sp)
        }
        LiquidSwitch(checked,change,enabled=enabled,interactive=false,sharedInteraction=interaction)
    }
}

@Composable
private fun ChoiceRow(title:String,icon:ImageVector,options:List<String>,selected:Int,
                      sub:String?=null,optionIcons:List<ImageVector>?=null,choose:(Int)->Unit){
    val menu=LocalGlassMenu.current
    val confirm=rememberHaptic(MistHaptic.Confirm)
    var anchor by remember{mutableStateOf(Rect.Zero)}
    var open by remember{mutableStateOf(false)}
    val latestChoose by rememberUpdatedState(choose)
    val preview=LocalNavigationPreview.current
    SettingsRow(title,icon,options.getOrNull(selected),sub,dropdown=true,
        modifier=Modifier.onGloballyPositioned{anchor=it.boundsInRoot()}){
        if(!preview){
            if(menu!=null&&anchor.width>0f&&anchor.height>0f)menu.show(anchor,title,
                options.mapIndexed{index,label->
                    GlassMenuAction(label,optionIcons?.getOrNull(index)?:icon,selected=index==selected){
                        latestChoose(index)
                    }
                },compact=true,tag="settings-choice-menu")
            else open=true
        }
    }
    // Reader panels own a separate bounded overlay. A compact centered choice
    // instead of another half-screen bottom sheet preserves parent scroll state.
    if(open&&!preview)Panel(title,{open=false},centered=true){
        options.forEachIndexed{index,label->
            if(index>0)SettingsDivider()
            Row(Modifier.fillMaxWidth().heightIn(min=44.dp).clip(RoundedCornerShape(13.dp)).clickable{
                open=false
                if(index!=selected)confirm()
                latestChoose(index)
            }.padding(horizontal=8.dp,vertical=9.dp),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(10.dp)){
                val ink=MaterialTheme.colorScheme.onSurface
                optionIcons?.getOrNull(index)?.let{Icon(it,null,modifier=Modifier.size(18.dp),tint=ink)}
                Text(label,Modifier.weight(1f),fontSize=14.sp,fontWeight=FontWeight.Medium)
                if(index==selected)Icon(Icons.Rounded.Check,"当前选择",tint=ink,modifier=Modifier.size(17.dp))
            }
        }
    }
}

/** Shared global reading preferences used by the settings page and reader sheet.
 * The single live ReaderProfile is also the quick-control state. */
@Composable
internal fun ReadingSettings43(l:Library) {
    val state=readerState(l)
    val profile=state.profile
    Column(verticalArrangement=Arrangement.spacedBy(14.dp)){
        SettingsGroup("阅读界面"){
            ChoiceRow("阅读方式",Icons.Outlined.MenuBook,
                listOf("上下滚动","左→右翻页","右→左翻页"),readerModeChoice(profile.mode)){ choice->
                if(readerModeChoice(state.profile.mode)!=choice)
                    changeReaderProfile(l){it.copy(mode=readerModeFromChoice(choice))}
            }
            SettingsDivider()
            ChoiceRow("阅读背景",Icons.Outlined.InvertColors,
                listOf("自动","纯黑","纯白"),when(profile.background){0->1;1->2;else->0}){
                changeReaderProfile(l){p->p.copy(background=when(it){1->0;2->1;else->2})}
            }
            SettingsDivider()
            ChoiceRow("屏幕方向",Icons.Outlined.ScreenRotation,
                listOf("跟随系统","固定竖屏","固定横屏"),profile.orientation){
                changeReaderProfile(l){p->p.copy(orientation=it)}
            }
        }
        SettingsGroup("阅读习惯"){
            SettingsToggle("返回时提示收藏",Icons.Outlined.BookmarkAdd,l.remindFavorite,"未收藏的作品仅提醒一次",
                change={l.changeReadingPreference("remindFavorite",it)})
            SettingsDivider()
            SettingsToggle("自动跳转最近阅读",Icons.Outlined.PlayArrow,l.resumeOnStartup,
                "冷启动时继续上一次阅读",
                change={l.changeReadingPreference("resumeOnStartup",it)})
        }
        SettingsGroup("阅读显示"){
            SettingsToggle("显示状态栏",Icons.Outlined.ViewDay,l.readerShowStatusBar,
                change={l.changeReadingPreference("readerShowStatusBar",it)})
            if(!l.readerShowStatusBar){
                SettingsDivider()
                SettingsToggle("展示底部信息",Icons.Outlined.Info,l.readerShowBottomInfo,
                    "时间、电量和本话页数",change={l.changeReadingPreference(ReaderBottomInfoKey501,it)})
            }
            SettingsDivider()
            SettingsToggle("智能去白边",Icons.Outlined.Crop,l.readerAutoCrop,
                "自动去除纯色页边，保留漫画内容",change={l.changeReadingPreference("readerAutoCrop",it)})
            SettingsDivider()
            SettingsToggle("保持屏幕常亮",Icons.Outlined.LightMode,l.readerAlwaysOn,
                "关闭时跟随系统休眠",change={l.changeReadingPreference("readerAlwaysOn",it)})
        }
        SettingsGroup("阅读辅助"){
            SettingsToggle("音量键翻页",Icons.Outlined.VolumeUp,l.readerVolumePaging,
                change={l.changeReadingPreference("readerVolumePaging",it)})
        }
    }
}

@Composable
private fun SourceSettings(l:Library){
    Column(verticalArrangement=Arrangement.spacedBy(14.dp)){
        SettingsGroup {
            SettingsToggle("智能校验",Icons.Outlined.FactCheck,l.smartSourceValidation,
                "导入新增图源后自动后台校验",change=l::changeSmartSourceValidation)
            SettingsDivider()
            SettingsToggle("智能换源",Icons.Outlined.SwapHoriz,l.readerSmartSwitch,
                "整话加载失败时查找已确认的同作品同章节",
                change={l.changeReadingPreference("readerSmartSwitch",it)})
        }
    }
}

@Composable
private fun AppearanceSettings(l:Library) {
    val look=l.host.appearance
    Column(verticalArrangement=Arrangement.spacedBy(14.dp)){
        SettingsGroup("主题"){
            val selected=when(look.theme){1->0;2->2;else->if(l.dark)2 else 1}
            ChoiceRow("主题模式",Icons.Outlined.DarkMode,listOf("跟随系统","浅色","深色"),selected,
                optionIcons=listOf(Icons.Outlined.SettingsBrightness,Icons.Outlined.LightMode,Icons.Outlined.DarkMode)){
                when(it){
                    0->look.selectTheme(1)
                    else->{look.selectTheme(0);l.dark=it==2;l.toggle("dark",l.dark)}
                }
            }
            SettingsDivider()
            SettingsToggle("纯黑背景",Icons.Outlined.InvertColors,look.pureBlack,
                "仅在深色模式下生效",change=look::selectPureBlack)
            SettingsDivider()
            ChoiceRow("主题色",Icons.Outlined.Palette,paletteNames,paletteIds.indexOf(look.palette).coerceAtLeast(0),
                optionIcons=listOf(Icons.Outlined.Palette,Icons.Outlined.InvertColors)){look.selectPalette(paletteIds[it])}
            SettingsDivider()
            LauncherIconChoice(l)
        }
        SettingsGroup("界面"){
            SettingsToggle("触感反馈",Icons.Outlined.Vibration,l.touch,change=l::changeInterfaceHaptics)
            SettingsDivider()
            SettingsToggle("玻璃效果",Icons.Outlined.BlurOn,look.quality!=2){look.selectQuality(if(it)0 else 2);l.lens=it;l.toggle("lens",it)}
            SettingsDivider()
            SettingsToggle("合并导航栏",Icons.Outlined.Search,look.mergedSearch,"将搜索并入底部导航",change=look::selectMergedSearch)
            SettingsDivider()
            SettingsToggle("固定导航栏",Icons.Outlined.ViewDay,!look.compactDock,"关闭后随滑动收起"){look.selectCompact(!it)}
            SettingsDivider()
            SettingsToggle("减弱动态效果",Icons.Outlined.SlowMotionVideo,l.reduceMotionPreference,"同时尊重系统无障碍设置",change=l::changeReduceMotion)
        }
    }
}

@Composable
private fun LauncherIconChoice(l:Library){
    val manager=l.host.launcherIcon
    val confirm=rememberHaptic(MistHaptic.Confirm)
    val warning=rememberHaptic(MistHaptic.Warning)
    var choosing by remember{mutableStateOf(false)}
    SettingsRow("应用图标",Icons.Outlined.Apps,manager.current.title){choosing=true}
    if(choosing&&!LocalNavigationPreview.current)Panel("应用图标",{choosing=false},centered=true){
        Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(12.dp)){
            MistLauncherIcon.entries.chunked(2).forEach{row->
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)){
                    row.forEach{item->
                        val selected=manager.current==item
                        val icon=remember(item){runCatching{l.host.getDrawable(item.resource)?.toBitmap(144,144)?.asImageBitmap()}.getOrNull()}
                        Glass(Modifier.weight(1f),radius=20.dp,panel=true){
                            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
                                .clickable{
                                    if(manager.select(item)){if(!selected)confirm();choosing=false;l.notify("已切换为${item.title}，桌面更新可能稍有延迟")}
                                    else {warning();l.notify("图标切换未完成，请重试")}
                                }.padding(12.dp),horizontalAlignment=Alignment.CenterHorizontally,
                                verticalArrangement=Arrangement.spacedBy(7.dp)){
                                if(icon!=null)Image(icon,item.title,Modifier.size(76.dp))
                                else Icon(Icons.Outlined.AutoStories,null,modifier=Modifier.size(76.dp))
                                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(4.dp)){
                                    Text(item.title,fontSize=15.sp,fontWeight=FontWeight.Medium)
                                    if(selected)Icon(Icons.Rounded.Check,"当前图标",tint=accent,modifier=Modifier.size(17.dp))
                                }
                            }
                        }
                    }
                }
            }
            SettingsNote("桌面图标由系统刷新，部分桌面可能稍有延迟。")
        }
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
    LaunchedEffect(refresh,l.saved.map{it.folder},l.queue.map{it.id},l.localCopies.map{it.id},l.pendingCacheCleanup501){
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
        SettingsRow("离线缓存",Icons.Outlined.Download,data?.let{bytesText(l,it.downloadBytes)},
            "已保存 ${l.saved.size} 个章节"){l.go(Screen.Downloads)}
        SettingsDivider()
        SettingsRow("本地漫画",Icons.Outlined.Folder,data?.let{bytesText(l,it.localBytes)},"查看已导入的本地副本"){l.sheet="local-library"}
    }
    SettingsGroup("临时缓存"){
        val limits=listOf(64,128,256,512,1024,2048)
        ChoiceRow("缓存容量",Icons.Outlined.Storage,limits.map{"$it MB"},limits.indexOf(l.cacheLimitMb).coerceAtLeast(0),"重启应用后生效"){
            l.changeCacheLimitMb(limits[it])
        }
        SettingsDivider()
        SettingsRow("清理图片缓存",Icons.Outlined.CleaningServices,data?.let{bytesText(l,it.imageBytes)},enabled=!clearing){
            confirm=TemporaryCacheKind.Images
        }
        SettingsDivider()
        SettingsRow("清理预读章节",Icons.Outlined.DeleteSweep,data?.let{bytesText(l,it.chapterBytes)},enabled=!clearing){
            confirm=TemporaryCacheKind.Chapters
        }
        SettingsDivider()
        SettingsRow("刷新空间统计",Icons.Outlined.Refresh,enabled=!clearing){refresh++}
    }
    SettingsNote("临时图片和预读章节按容量自动清理；离线缓存不会被临时清理删除。仅 Wi-Fi 缓存在离线缓存页设置。")
    val target=confirm
    if(target!=null)CenteredGlassDialog50("清理${target.label}",{confirm=null},showClose=false,footer={
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End){
            TextButton(onClick={haptic(l);confirm=null}){Text("取消")}
            TextButton(onClick={
                haptic(l,MistHaptic.Confirm)
                confirm=null;clearing=true
                scope.launch{
                    try{clearTemporaryCache(l,target);refresh++;l.notify("已清理${target.label}")}
                    catch(e:CancellationException){throw e}
                    catch(_:Exception){l.notify("清理未完成，请重试")}
                    finally{clearing=false}
                }
            }){Text("清理")}
        }
    }){
        Text("仅清理这一类可重新获取的临时缓存。主动缓存及本地漫画会保留。")
    }
}

@Composable
private fun AboutBrand(l:Library){
    val version=remember{runCatching{l.host.packageManager.getPackageInfo(l.host.packageName,0).versionName}.getOrNull().orEmpty()}
    val selectedIcon=l.host.launcherIcon.current
    val icon=remember(selectedIcon){runCatching{l.host.getDrawable(selectedIcon.resource)?.toBitmap(144,144)?.asImageBitmap()}.getOrNull()}
    Column(Modifier.fillMaxWidth().padding(top=20.dp,bottom=12.dp),horizontalAlignment=Alignment.CenterHorizontally,
        verticalArrangement=Arrangement.spacedBy(6.dp)){
        if(icon!=null)Image(icon,"雾漫图标",Modifier.size(76.dp))
        else Icon(Icons.Outlined.AutoStories,null,tint=accent,modifier=Modifier.size(76.dp))
        Text("雾漫",fontSize=24.sp,fontWeight=FontWeight.Bold)
        Text("版本 $version",fontSize=13.sp,color=mute)
    }
}

@Composable
fun Settings(l:Library,onSectionChange:(Boolean)->Unit={}){
    val scope=rememberCoroutineScope()
    var section by rememberSaveable{mutableStateOf("")}
    BackHandler(!LocalNavigationPreview.current&&l.screen==Screen.Settings&&section.isNotEmpty()){section=""}
    var preview by remember{mutableStateOf<BackupPreview?>(null)}
    var opening by remember{mutableStateOf(false)}
    var backupError by remember{mutableStateOf(false)}
    fun inspectBackup(uri:Uri?){
        if(opening||l.importing||l.sourcesSaving||l.shelfMutationBusy501)return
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
    val navigationPreview=LocalNavigationPreview.current
    LaunchedEffect(section,l.screen,navigationPreview){
        if(section!="backup")preview=null
        if(!navigationPreview&&l.screen==Screen.Settings)onSectionChange(section.isNotEmpty())
    }
    Column(Modifier.fillMaxSize()){
        if(section.isEmpty()) Header(l,"设置")
        else {
            val title=when(section){
                "appearance"->"外观设置"
                "reading"->"阅读设置"
                "sources"->"图源设置"
                "storage"->"存储空间"
                "backup"->"备份恢复"
                "about"->"关于雾漫"
                else->"设置"
            }
            Row(inset.fillMaxWidth().padding(top=13.dp,bottom=9.dp),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(12.dp)){
                Bubble(Icons.Rounded.ArrowBack,"返回设置"){section=""}
                Text(title,Modifier.weight(1f),fontSize=28.sp,fontWeight=FontWeight.Bold,letterSpacing=(-.7).sp,
                    maxLines=1,overflow=TextOverflow.Ellipsis)
            }
        }
        val pageScroll=key(section){rememberScrollState()}
        Column(Modifier.weight(1f).verticalScroll(pageScroll).padding(horizontal=20.dp)
            .padding(bottom=if(section.isEmpty())112.dp else 28.dp),
            verticalArrangement=Arrangement.spacedBy(14.dp)){
            when(section){
                ""->{
                    SettingsGroup {
                        SettingsRow("外观设置",Icons.Outlined.Palette){section="appearance"}
                        SettingsDivider()
                        SettingsRow("阅读设置",Icons.Outlined.MenuBook){section="reading"}
                        SettingsDivider()
                        SettingsRow("图源设置",Icons.Outlined.Layers){section="sources"}
                    }
                    SettingsGroup {
                        SettingsRow("存储空间",Icons.Outlined.Storage){section="storage"}
                        SettingsDivider()
                        SettingsRow("备份恢复",Icons.Outlined.Backup){section="backup"}
                    }
                    SettingsGroup {
                        SettingsRow("关于雾漫",Icons.Outlined.Info){section="about"}
                    }
                }
                "appearance"->AppearanceSettings(l)
                "reading"->ReadingSettings43(l)
                "sources"->SourceSettings(l)
                "about"->{
                    AboutBrand(l)
                    SettingsGroup {
                        ReleaseUpdateEntry50(l)
                        SettingsDivider()
                        SettingsToggle("自动检查更新",Icons.Outlined.SystemUpdate,l.automaticUpdate502,
                            "进入应用时最多每天一次，不自动下载"){l.changeAutomaticUpdate502(it)}
                        SettingsDivider()
                        SettingsRow("项目地址",Icons.Outlined.Code,"GitHub"){openProjectPage(l,ProjectUrl)}
                        SettingsDivider()
                        SettingsRow("开源许可",Icons.Outlined.Description,"GPL-3.0"){openProjectPage(l,"$ProjectUrl/blob/main/LICENSE")}
                    }
                    SettingsGroup {
                        SettingsRow("导出诊断报告",Icons.Outlined.BugReport,if(diagnosticBusy)"导出中…" else null,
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
                        SettingsRow("备份位置",Icons.Outlined.FolderOpen,folderLabel,
                            if(l.backupFolder.isBlank())"未选择时手动导出可指定文件" else "已授权文件夹，可重新选择"){backupTree.launch(null)}
                        if(l.backupFolder.isNotBlank()){
                            SettingsDivider()
                            SettingsRow("恢复默认备份位置",Icons.Outlined.RestartAlt,"本机保存"){l.useDefaultBackupFolder()}
                        }
                        SettingsDivider()
                        SettingsToggle("自动备份",Icons.Outlined.CloudOff,l.autoBackup,"默认仅在本机保存；可使用指定文件夹",change=l::changeAutoBackup)
                        SettingsDivider()
                        SettingsRow("导出备份",Icons.Outlined.Save,sub="收藏、阅读进度、公开图源及设置",enabled=!l.shelfMutationBusy501&&!l.importing){
                            if(l.backupFolder.isBlank())export.launch("雾漫备份.json") else l.exportBackupToFolder()
                        }
                        SettingsDivider()
                        SettingsRow("从文件恢复",Icons.Outlined.Restore,if(opening)"读取中…" else null,enabled=!opening&&!l.importing&&!l.sourcesSaving&&!l.shelfMutationBusy501){restore.launch(arrayOf("application/json","*/*"))}
                        SettingsDivider()
                        SettingsRow("恢复本机自动备份",Icons.Outlined.History,enabled=!opening&&!l.importing&&!l.sourcesSaving&&!l.shelfMutationBusy501){inspectBackup(null)}
                    }
                    SettingsNote(if(l.lastBackupAt>0L)"本机最近成功："+java.text.DateFormat.getDateTimeInstance().format(java.util.Date(l.lastBackupAt)) else "尚未记录本机成功备份")
                    SettingsNote(if(l.lastExternalBackupAt>0L)"外部最近成功："+java.text.DateFormat.getDateTimeInstance().format(java.util.Date(l.lastExternalBackupAt)) else "尚未记录外部成功备份")
                    if(l.backupFailure.isNotBlank())SettingsNote(l.backupFailure)
                    if(l.backupCoverage501.isNotBlank())SettingsNote(l.backupCoverage501)
                    SettingsNote("备份包含公开图源、收藏、书签、可移植设置及相关阅读进度。不含账号凭据、请求头、临时变量、本地漫画文件或缓存图片。仅缓存的进度需本机仍有对应缓存才会恢复；本地作品及其进度由本机保留，不随备份导出。请妥善保存原文件。")
                }
                else->LaunchedEffect(section){section=""}
            }
        }
    }
    val report=preview
    if(report!=null)CenteredGlassDialog50("备份恢复预览",{preview=null},footer={
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End){
            TextButton(onClick={haptic(l);preview=null}){Text("取消")}
            TextButton(enabled=!l.importing&&!l.sourcesSaving&&!l.shelfMutationBusy501,onClick={
                haptic(l,MistHaptic.Confirm);preview=null;l.restorePreviewedBackup(report)
            }){Text("确认恢复")}
        }
    },showClose=false){
        Text("图源 ${report.sources} · 收藏 ${report.books}")
        Text("阅读进度 ${report.history} · 书签 ${report.bookmarks}")
        Text("设置 ${report.settings} 项")
        if(report.skipped>0)Text("不安全、不可移植或无归属记录 ${report.skipped} 项已跳过。",color=mute)
        if(report.skippedProgress>0)Text("跳过阅读进度 ${report.skippedProgress} 项（例如对应缓存已不存在）。",color=mute)
        report.sourceIssues.take(20).forEach{Text(it,fontSize=13.sp,color=mute)}
        if(report.sourceIssues.size>20)Text("另有 ${report.sourceIssues.size-20} 项图源未满足备份条件。",fontSize=13.sp,color=mute)
        Text("仅合并现有数据，保留本地作品与主动缓存；按较新的记录恢复页码与页内位置。已有本地章节的已读/未读标记优先，补充新章节标记。有效偏好会更新本机设置。",fontSize=13.sp,color=mute)
    }
    if(backupError)CenteredGlassDialog50("无法读取备份",{backupError=false},footer={
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End){
            TextButton(onClick={haptic(l);backupError=false}){Text("知道了")}
        }
    },showClose=false){
        Text("文件不存在、格式不受支持或数据不完整。未修改本机记录。")
    }
}
