package cn.mist.reader

import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.AdaptiveIconDrawable
import androidx.core.graphics.drawable.toBitmap
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Launcher's actual resolved icon, not only the file name in the manifest. */
@RunWith(AndroidJUnit4::class)
class FoxLauncher47DeviceTest {
    @Test fun activeLauncherKeepsNameAndUsesWarmAdaptiveFox(){
        val context=ApplicationProvider.getApplicationContext<android.content.Context>()
        val pm=context.packageManager
        val query=Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(context.packageName)
        @Suppress("DEPRECATION")
        val icons=pm.queryIntentActivities(query,0)
        assertEquals(1,icons.size)
        val launcher=icons.single()
        assertEquals("雾漫",launcher.loadLabel(pm).toString())
        val adaptive=launcher.loadIcon(pm)
        assertTrue("launcher should use the adaptive fox icon",adaptive is AdaptiveIconDrawable)
        val bitmap=adaptive.toBitmap(108,108)
        val pixels=(24..83 step 6).flatMap{y->(24..83 step 6).map{x->bitmap.getPixel(x,y)}}
        val warm=pixels.count{Color.red(it)-Color.blue(it)>15&&Color.red(it)>130}
        assertTrue("warm peach/cream fox palette should occupy the icon center",warm>pixels.size/2)
        val layer=BitmapFactory.decodeResource(context.resources,R.drawable.mist_fox_launcher)
        assertNotNull(layer)
        assertEquals(648,layer.width)
        assertEquals(648,layer.height)
    }
}
