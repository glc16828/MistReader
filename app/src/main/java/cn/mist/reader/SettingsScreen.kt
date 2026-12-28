package cn.mist.reader

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val ProjectUrl = "https://github.com/glc16828/MistReader"

private data class SettingsDestination(
    val key:String,
    val title:String,
    val icon:ImageVector,
)

private val settingsDestinations = listOf(
    SettingsDestination("appearance","外观与动效",Icons.Rounded.Palette),
    SettingsDestination("reading","阅读设置",Icons.Rounded.AutoStories),
    SettingsDestination("shelf","收藏与历史",Icons.Rounded.Bookmarks),
    SettingsDestination("storage","下载与缓存",Icons.Rounded.Download),
    SettingsDestination("privacy","备份与隐私",Icons.Rounded.Shield),
    SettingsDestination("about","关于雾漫",Icons.Rounded.Info),
)

@Composable
private fun SettingsGroup(title:String?=null,content:@Composable ColumnScope.()->Unit){
    Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
        if(title!=null)Text(title,fontSize=13.sp,fontWeight=FontWeight.SemiBold,color=mute,
            modifier=Modifier.padding(start=9.dp,top=6.dp,bottom=1.dp))
        Glass(Modifier.fillMaxWidth(),radius=23.dp,panel=true){
            Column(Modifier.fillMaxWidth().padding(8.dp),
                verticalArrangement=Arrangement.spacedBy(6.dp),content=content)
        }
    }
}

/** A quiet, accessible 52dp row, no hero/banner and no separate heavy optical panel for each item. */
@Composable
private fun SettingsRow(title:String,icon:ImageVector,sub:String?=null,click:()->Unit){
    Row(Modifier.fillMaxWidth().heightIn(min=52.dp)
        .clip(RoundedCornerShape(14.dp)).clickable(onClick=click)
        .padding(horizontal=10.dp,vertical=8.dp),
        verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(13.dp)){
        Box(Modifier.size(34.dp).clip(RoundedCornerShape(11.dp))
            .background(accent.copy(alpha=.095f)),contentAlignment=Alignment.Center){
            Icon(icon,null,tint=accent,modifier=Modifier.size(20.dp))
        }
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)){
            Text(title,fontSize=16.sp,fontWeight=FontWeight.Medium)
            if(sub!=null)Text(sub,fontSize=12.sp,color=mute,lineHeight=17.sp)
        }
        Icon(Icons.Rounded.ChevronRight,null,tint=mute.copy(alpha=.64f),modifier=Modifier.size(19.dp))
    }
}

private data class SettingPalette(val title:String,val swatch:Color)
private val settingPalettes = listOf(
    SettingPalette("暖雾", Color(0xffa33b4d)),
    SettingPalette("静蓝", Color(0xff3a63b7)),
    SettingPalette("松绿", Color(0xff477d65)),
    SettingPalette("烟紫", Color(0xff7154b4)),
    SettingPalette("杏茶", Color(0xff925621)),
    SettingPalette("雾青", Color(0xff216f77)),
    SettingPalette("玫瑰", Color(0xff9b476b)),
    SettingPalette("墨黑", Color(0xff242424)),
)

@Composable
private fun PalettePicker(selected:Int,choose:(Int)->Unit){
    Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
        settingPalettes.chunked(4).forEachIndexed { row, palettes ->
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                palettes.forEachIndexed { column, palette ->
                    val index=row*4+column
                    val active=selected==index
                    Column(Modifier.weight(1f).clip(RoundedCornerShape(14.dp))
                        .background(if(active)accent.copy(alpha=.095f)else Color.Transparent)
                        .selectable(selected=active,role=Role.RadioButton,onClick={choose(index)})
                        .padding(vertical=8.dp),
                        verticalArrangement=Arrangement.spacedBy(5.dp),horizontalAlignment=Alignment.CenterHorizontally){
                        Box(Modifier.size(34.dp).border(1.dp,
                            if(active)accent else if(index==7)mute.copy(alpha=.42f) else Color.Transparent,CircleShape)
                            .padding(3.dp).clip(CircleShape).background(palette.swatch),
                            contentAlignment=Alignment.Center){
                            if(active)Icon(Icons.Rounded.Check,null,tint=Color.White,modifier=Modifier.size(17.dp))
                        }
                        Text(palette.title,fontSize=12.sp,color=if(active)accent else mute,maxLines=1,
                            fontWeight=if(active)FontWeight.SemiBold else FontWeight.Normal)
                    }
                }
                repeat(4-palettes.size){Spacer(Modifier.weight(1f))}
            }
        }
    }
}

private fun openProjectPage(l:Library,url:String){
    runCatching{
        l.host.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(url)))
    }.onFailure{l.notify("没有可打开链接的浏览器")}
}

@Composable
fun Settings(l: Library) {
    val look=l.host.appearance
    var section by rememberSaveable{mutableStateOf("")}
    BackHandler(!LocalNavigationPreview.current&&l.screen==Screen.Settings&&section.isNotEmpty()){section=""}
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")){it?.let(l::exportBackup)}
    val restore=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){it?.let(l::restoreBackup)}
    var restoreConfirm by remember{mutableStateOf(false)}
    var autoRestoreConfirm by remember{mutableStateOf(false)}
    val diagnostic=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")){uri->
        uri?.let{
            l.scope.launch{
                val result=runCatching{withContext(Dispatchers.IO){
                    val f=l.host.diagnosticFile()
                    require(f.isFile){"没有本地故障记录"}
                    requireNotNull(l.host.contentResolver.openOutputStream(it,"wt")).use { out ->
                        f.inputStream().use{input->input.copyTo(out)}
                    }
                }}
                l.notify(if(result.isSuccess)"故障记录已导出" else "没有可导出的故障记录")
            }
        }
    }
    Column(Modifier.fillMaxSize()) {
        if(section.isEmpty())Header(l,"设置")
        else Row(inset.fillMaxWidth().padding(vertical=10.dp),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(9.dp)){
            Bubble(Icons.Rounded.ArrowBack,"返回设置"){section=""}
            Text(settingsDestinations.firstOrNull{it.key==section}?.title.orEmpty(),
                fontSize=27.sp,fontWeight=FontWeight.Bold)
        }
        // A new settings section starts at its own scroll origin immediately.
        // Resetting the previous ScrollState in LaunchedEffect could display one frame
        // at the old offset while the shorter menu was already on screen.
        val pageScroll=key(section){rememberScrollState()}
        Column(Modifier.weight(1f).verticalScroll(pageScroll).then(inset).padding(bottom=112.dp),
            verticalArrangement=Arrangement.spacedBy(12.dp)){
            when(section){
                "" -> {
                    SettingsGroup {
                        settingsDestinations.take(3).forEach { dest ->
                            SettingsRow(dest.title,dest.icon){section=dest.key}
                        }
                    }
                    SettingsGroup {
                        settingsDestinations.drop(3).dropLast(1).forEach { dest ->
                            SettingsRow(dest.title,dest.icon){section=dest.key}
                        }
                    }
                    SettingsGroup{
                        val dest=settingsDestinations.last()
                        SettingsRow(dest.title,dest.icon){section=dest.key}
                    }
                }
                "appearance" -> {
                    SettingsGroup("主题"){
                        Small("模式")
                        val selectedTheme=when(look.theme){1->0;2->3;else->if(l.dark)2 else 1}
                        Filters(listOf("跟随系统","浅色","深色","纯黑"),selectedTheme){i->
                            when(i){
                                0->look.selectTheme(1)
                                3->look.selectTheme(2)
                                else->{look.selectTheme(0);l.dark=i==2;l.toggle("dark",l.dark)}
                            }
                        }
                        Small("主题色")
                        PalettePicker(look.palette){look.selectPalette(it)}
                    }
                    SettingsGroup("底部导航"){
                        Option("滑动时收起 Dock",look.compactDock,"向下浏览时显示正在阅读，反向滑动展开"){look.selectCompact(it)}
                        Small("搜索按钮样式")
                        Filters(listOf("独立圆钮","合并进 Dock"),if(look.mergedSearch)1 else 0){
                            look.selectMergedSearch(it==1)
                        }
                    }
                    SettingsGroup("效果"){
                        Small("玻璃")
                        val glassMode=if(look.quality==0&&!l.lens)1 else look.quality
                        Filters(listOf("完整光学","轻量模糊","静态半透"),glassMode){
                            look.selectQuality(it);l.lens=it==0;l.toggle("lens",l.lens)
                        }
                        Option("轻触反馈",l.touch){l.touch=it;l.toggle("touch",it)}
                        Option("减少动态效果",l.reduce,"关闭复杂动效"){l.reduce=it;l.toggle("reduce",it)}
                    }
                }
                "reading" -> {
                    SettingsGroup {
                        ReaderOptions(l)
                    }
                    SettingsGroup("阅读环境"){
                        Option("沉浸全屏",l.immersive){l.immersive=it;l.toggle("immersive",it)}
                        Option("阅读时保持常亮",l.awake){l.awake=it;l.toggle("awake",it)}
                    }
                }
                "shelf" -> {
                    SettingsGroup {
                        SettingsRow("阅读历史",Icons.Rounded.History){l.go(Screen.History)}
                        SettingsRow("检查漫画更新",Icons.Rounded.Refresh,if(l.updating)"检查中…" else null){
                            if(!l.updating)l.updateShelf()
                        }
                        Small("Wi-Fi 自动追更 · 分批检查")
                        val hours=listOf(0,24,72,168)
                        Filters(listOf("手动","每天","每三天","每周"),hours.indexOf(l.updateFrequency).coerceAtLeast(0)){
                            l.changeUpdateFrequency(hours[it])
                        }
                    }
                }
                "storage" -> {
                    SettingsGroup {
                        SettingsRow("离线下载",Icons.Rounded.Download,"已保存 ${l.saved.size} 个章节"){l.go(Screen.Downloads)}
                        Option("仅 Wi-Fi 下载",l.wifiOnly,"避免消耗移动数据",l::changeWifiOnly)
                        Small("图片缓存容量 · 重启生效")
                        val limits=listOf(64,128,256,512,1024,2048)
                        Filters(limits.map{"$it MB"},limits.indexOf(l.cacheLimitMb).coerceAtLeast(0)){
                            l.changeCacheLimitMb(limits[it])
                        }
                        SettingsRow("清理图片缓存",Icons.Rounded.CleaningServices,"保留下载章节与本地漫画"){l.sheet="cache"}
                    }
                }
                "privacy" -> {
                    SettingsGroup {
                        Option("隐私阅读模式",l.incognito,"不记录新的阅读历史",l::changeIncognito)
                        Option("自动本地备份",l.autoBackup,"保存图源、收藏及设置",l::changeAutoBackup)
                        SettingsRow("导出备份",Icons.Rounded.Save,"不包含漫画图片"){export.launch("雾漫备份.json")}
                        SettingsRow("恢复备份",Icons.Rounded.Restore){restoreConfirm=true}
                        SettingsRow("恢复自动备份",Icons.Rounded.History){autoRestoreConfirm=true}
                    }
                }
                "about" -> {
                    val version=remember{runCatching{l.host.packageManager.getPackageInfo(l.host.packageName,0).versionName}.getOrNull().orEmpty()}
                    SettingsGroup {
                        Row(Modifier.fillMaxWidth().padding(horizontal=10.dp,vertical=12.dp),
                            verticalAlignment=Alignment.CenterVertically,
                            horizontalArrangement=Arrangement.spacedBy(12.dp)){
                            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)){
                                Text("雾漫",fontSize=21.sp,fontWeight=FontWeight.Bold)
                                Text("开源漫画阅读器 · GPL-3.0",fontSize=12.sp,color=mute)
                            }
                            Text(version,fontSize=12.sp,color=mute)
                        }
                        SettingsRow("检查更新",Icons.Rounded.SystemUpdate,
                            "查看发行页面，正式发布后开放应用内更新"){
                            openProjectPage(l,"$ProjectUrl/releases")
                        }
                        SettingsRow("项目地址",Icons.Rounded.Code,"github.com/glc16828/MistReader"){
                            openProjectPage(l,ProjectUrl)
                        }
                        SettingsRow("开源许可",Icons.Rounded.Description,"GPL-3.0"){
                            openProjectPage(l,"$ProjectUrl/blob/main/LICENSE")
                        }
                        SettingsRow("导出故障记录",Icons.Rounded.BugReport,"仅包含异常类型与代码位置"){
                            if(l.host.diagnosticFile().isFile)diagnostic.launch("雾漫故障记录.txt")
                            else l.notify("目前没有可导出的故障记录")
                        }
                    }
                }
                // Older saved section values may be restored after an upgrade.
                else -> {
                    LaunchedEffect(section){section=""}
                }
            }
        }
    }
    if(restoreConfirm)AlertDialog(onDismissRequest={restoreConfirm=false},
        title={Text("恢复备份")},
        text={Text("将合并备份中的收藏、历史、书签、图源与设置。建议先导出当前数据。")},
        confirmButton={Link("选择备份"){restoreConfirm=false;restore.launch(arrayOf("application/json","*/*"))}},
        dismissButton={Link("取消"){restoreConfirm=false}})
    if(autoRestoreConfirm)AlertDialog(onDismissRequest={autoRestoreConfirm=false},
        title={Text("恢复自动备份")},text={Text("读取上次本机自动备份快照。建议先导出当前数据。")},
        confirmButton={Link("恢复"){autoRestoreConfirm=false;l.restoreAutomaticBackup()}},
        dismissButton={Link("取消"){autoRestoreConfirm=false}})
}
