package cn.mist.reader

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Existing enabled IconClassic keeps its component identity (4.7 fox).
 * Avoid launcher duplicates and app restarts when changing the built-in art. */
internal enum class MistLauncherIcon(val title:String,val alias:String,val resource:Int){
    Page("雾兔","IconPage",R.mipmap.ic_launcher_page),
    Dawn("杏熊","IconDawn",R.mipmap.ic_launcher_dawn),
    Fox("雾狐","IconClassic",R.mipmap.ic_launcher),
    Cat("梦猫","IconCat",R.mipmap.ic_launcher_cat),
    Deer("森鹿","IconDeer",R.mipmap.ic_launcher_deer),
    Penguin("蓝企鹅","IconPenguin",R.mipmap.ic_launcher_penguin),
    Wolf("雾灰小狼","IconWolf",R.mipmap.ic_launcher_wolf),
    Seal("柔白小海豹","IconSeal",R.mipmap.ic_launcher_seal);
    fun component(context:Context)=ComponentName(context.packageName,"cn.mist.reader.$alias")
}
internal class LauncherIcon48(private val context:Context){
    private val pm=context.packageManager
    private val legacy=ComponentName(context.packageName,"cn.mist.reader.IconAnimal")
    private fun enabled(component:ComponentName,default:Boolean):Boolean=
        when(pm.getComponentEnabledSetting(component)){
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED->true
            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT->default
            else->false
        }
    private fun readCurrent()=MistLauncherIcon.entries.firstOrNull{enabled(it.component(context),it==MistLauncherIcon.Fox)}
        ?: MistLauncherIcon.Fox
    var current by mutableStateOf(readCurrent())
        private set
    init {
        // Older previews could leave the deprecated alias enabled. Repair only
        // invalid states; a valid user's selected alias remains unchanged.
        if(MistLauncherIcon.entries.count{enabled(it.component(context),it==MistLauncherIcon.Fox)}!=1 ||
            enabled(legacy,false)) select(current)
    }
    fun select(icon:MistLauncherIcon):Boolean {
        return runCatching {
            val options=MistLauncherIcon.entries.map { item->
                PackageManager.ComponentEnabledSetting(item.component(context),
                    if(item==icon)PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP)
            }+PackageManager.ComponentEnabledSetting(legacy,PackageManager.COMPONENT_ENABLED_STATE_DISABLED,PackageManager.DONT_KILL_APP)
            // API 33+ batch operation applies aliases together without an interim
            // period of zero or duplicate launcher entries. minSdk is 34.
            pm.setComponentEnabledSettings(options)
            current=readCurrent()
            current==icon&&MistLauncherIcon.entries.count{enabled(it.component(context),it==MistLauncherIcon.Fox)}==1&&
                !enabled(legacy,false)
        }.getOrDefault(false)
    }
}
