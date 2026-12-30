package cn.mist.reader

import android.content.Intent
import android.content.ComponentName
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BuiltInIcons48DeviceTest {
    @Test fun allEightLauncherChoicesAreExclusiveAndPersist(){
        val context=ApplicationProvider.getApplicationContext<android.content.Context>()
        val style=LauncherIcon48(context)
        assertEquals(8, MistLauncherIcon.entries.size)
        val initial=style.current
        try{
            for (icon in MistLauncherIcon.entries){
                assertTrue("switch ${icon.title}",style.select(icon))
                assertEquals(icon,LauncherIcon48(context).current)
                val query=Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(context.packageName)
                @Suppress("DEPRECATION")
                val result=context.packageManager.queryIntentActivities(query,0)
                assertEquals(1,result.size)
                assertEquals(icon.component(context),ComponentName(result.single().activityInfo.packageName,result.single().activityInfo.name))
                assertEquals("雾漫",result.single().loadLabel(context.packageManager).toString())
                assertTrue(result.single().loadIcon(context.packageManager) is android.graphics.drawable.AdaptiveIconDrawable)
            }
        }finally{assertTrue(style.select(initial))}
    }
    @Test fun duplicateLegacyAliasIsRepairedWithoutReplacingValidSelection(){
        val context=ApplicationProvider.getApplicationContext<android.content.Context>()
        val previous=LauncherIcon48(context).current
        val legacy=ComponentName(context.packageName,"cn.mist.reader.IconAnimal")
        val pm=context.packageManager
        try{
            assertTrue(LauncherIcon48(context).select(MistLauncherIcon.Cat))
            pm.setComponentEnabledSetting(legacy,
                android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                android.content.pm.PackageManager.DONT_KILL_APP)
            assertEquals(MistLauncherIcon.Cat,LauncherIcon48(context).current)
            assertEquals(android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                pm.getComponentEnabledSetting(legacy))
        }finally{assertTrue(LauncherIcon48(context).select(previous))}
    }
}
