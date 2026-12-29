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
    @Test fun allFourLauncherChoicesAreExclusiveAndPersist(){
        val context=ApplicationProvider.getApplicationContext<android.content.Context>()
        val style=LauncherIcon48(context)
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
}
