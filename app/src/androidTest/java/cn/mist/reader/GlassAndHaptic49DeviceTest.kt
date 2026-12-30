package cn.mist.reader

import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.FrameMetrics
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise the actual optical renderer on Android, not a screenshot mock-up. */
@RunWith(AndroidJUnit4::class)
class GlassAndHaptic49DeviceTest {
    @get:Rule val ui=createAndroidComposeRule<ComponentActivity>()

    private fun imageDistance(a:ImageBitmap,b:ImageBitmap):Float {
        assertEquals(a.width,b.width);assertEquals(a.height,b.height)
        val x=a.toPixelMap();val y=b.toPixelMap()
        var sum=0f
        var count=0
        for(row in 2 until a.height-2 step 5)for(col in 2 until a.width-2 step 5){
            val p=x[col,row];val q=y[col,row]
            sum+=abs(p.red-q.red)+abs(p.green-q.green)+abs(p.blue-q.blue)
            count+=3
        }
        return (sum/count.coerceAtLeast(1)).coerceIn(0f,1f)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun stationaryAndMovingGlassKeepTheSameMaterialInLightAndDark() {
        var dark by mutableStateOf(false)
        var motion by mutableStateOf(false)
        var quality by mutableIntStateOf(0)
        ui.setContent {
            MaterialTheme(colorScheme=if(dark)darkColorScheme()else lightColorScheme()) {
                LayeredScene49(quality,true,true,motion,Unit,
                    body={
                        Canvas(Modifier.fillMaxSize()) {
                            val colors=listOf(Color(0xff2267bc),Color(0xfff9d459),Color(0xff7b2036),Color(0xff1a866d))
                            val step=(size.width/13f).coerceAtLeast(1f)
                            repeat(14){i->drawRect(colors[i%colors.size],Offset(i*step,0f),Size(step+1f,size.height))}
                        }
                    },overlay={
                        Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center) {
                            Glass(Modifier.size(228.dp,64.dp).testTag("glass49-fixture")) {}
                        }
                    })
            }
        }
        fun glass()=ui.onNodeWithTag("glass49-fixture").captureToImage()
        for(useDark in listOf(false,true)){
            ui.runOnIdle{dark=useDark;motion=false;quality=0}
            val still=glass()
            ui.runOnIdle{motion=true}
            val moving=glass()
            val delta=imageDistance(still,moving)
            assertTrue("moving glass should retain optical appearance; delta=$delta",delta<.035f)
            ui.runOnIdle{quality=2}
            val tintOnly=glass()
            val tintDelta=imageDistance(still,tintOnly)
            Log.i("Mist49Glass", "dark=$useDark motionRGBDelta=$delta staticTintRGBDelta=$tintDelta")
            // A real hardware path should visibly distinguish refraction/blur
            // from the explicitly selected low-energy tint-only material.
            if(ui.activity.window.decorView.isHardwareAccelerated)assertTrue("tint-only fallback not distinguished",tintDelta>.008f)
        }
    }

    @Test fun actualButtonsAndSwitchUseOneFeedbackAndRespectLiveToggle(){
        val events=mutableListOf<Int>()
        val recordingView=ui.runOnIdle{
            object:View(ui.activity){
                override fun performHapticFeedback(feedbackConstant:Int):Boolean{
                    events+=feedbackConstant
                    return true
                }
            }
        }
        var enabled by mutableStateOf(true)
        var checked by mutableStateOf(false)
        var clickCount=0
        ui.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalView provides recordingView, FeedbackEnabled provides enabled,ReduceMotion provides true){
                    val confirm=rememberHaptic(MistHaptic.Confirm)
                    val warning=rememberHaptic(MistHaptic.Warning)
                    Column {
                        Tool(Icons.Rounded.Check,"轻触") { clickCount++ }
                        Tool(Icons.Rounded.Check,"确认",feedback=false) { confirm();clickCount++ }
                        Tool(Icons.Rounded.Check,"警示",feedback=false) { warning();clickCount++ }
                        LiquidSwitch(checked,{checked=it})
                    }
                }
            }
        }
        ui.onNodeWithContentDescription("轻触").performClick()
        ui.onNodeWithContentDescription("确认").performClick()
        ui.onNodeWithContentDescription("警示").performClick()
        ui.onNode(SemanticsMatcher.expectValue(SemanticsProperties.Role,Role.Switch)).performClick()
        ui.runOnIdle {
            assertEquals(listOf(HapticFeedbackConstants.CLOCK_TICK,HapticFeedbackConstants.CONFIRM,
                HapticFeedbackConstants.REJECT,HapticFeedbackConstants.CLOCK_TICK),events)
            assertEquals(3,clickCount)
            assertTrue(checked)
            // A programmatic appearance change and preference disable do not
            // emit feedback; already-installed callbacks observe the latest toggle.
            checked=false
            enabled=false
        }
        ui.onNodeWithContentDescription("轻触").performClick()
        ui.onNodeWithContentDescription("确认").performClick()
        ui.onNodeWithContentDescription("警示").performClick()
        ui.onNode(SemanticsMatcher.expectValue(SemanticsProperties.Role,Role.Switch)).performClick()
        ui.runOnIdle {
            assertEquals(4,events.size)
            assertEquals(6,clickCount)
            assertTrue(checked)
        }
    }
}

/** Real Root → shelf list → scroll collapses the Dock; report frame timing
 * from the hardware window for this test device. No emulator-specific FPS
 * threshold is used: it would make the gate unrelated to actual phones. */
@RunWith(AndroidJUnit4::class)
class DockMotion49DeviceTest {
    @get:Rule val ui=createAndroidComposeRule<Main>()

    @Test fun drawerRemainsInteractiveAfterRepeatedRealShelfScrolls(){
        ui.waitUntil(45_000){ui.activity.lib.ready}
        val host=ui.activity
        val oldShelf=ui.runOnIdle{host.lib.shelf}
        val oldCompact=ui.runOnIdle{host.appearance.compactDock}
        val oldMerged=ui.runOnIdle{host.appearance.mergedSearch}
        val oldQuality=ui.runOnIdle{host.appearance.quality}
        val oldLens=ui.runOnIdle{host.lib.lens}
        val samples=java.util.Collections.synchronizedList(mutableListOf<Long>())
        val metricThread=HandlerThread("Mist49-frame-metrics").apply{start()}
        val listener=Window.OnFrameMetricsAvailableListener{_,metrics,_->
            metrics.getMetric(FrameMetrics.TOTAL_DURATION).takeIf{it>0}?.let{samples+=it}
        }
        try{
            ui.runOnIdle {
                host.appearance.selectCompact(true)
                host.appearance.selectMergedSearch(false)
                host.appearance.selectQuality(0)
                host.lib.lens=true
                host.lib.shelf=(0 until 48).map{i->
                    stories.first().copy(id="glass-fixture-$i",title="玻璃滚动测试 $i",sid="",local=true)
                }
                host.lib.go(Screen.Shelf)
                host.window.addOnFrameMetricsAvailableListener(listener,Handler(metricThread.looper))
            }
            ui.onNodeWithText("玻璃滚动测试 0").assertIsDisplayed()
            repeat(3) {
                ui.onRoot().performTouchInput{
                    swipe(Offset(width*.5f,height*.72f),Offset(width*.5f,height*.25f),durationMillis=430)
                }
            }
            ui.onNodeWithContentDescription("搜索").assertIsDisplayed()
            ui.onNodeWithContentDescription("搜索").performClick()
            ui.waitUntil(15_000){host.lib.screen==Screen.Search}
        }finally{
            ui.runOnIdle {
                host.window.removeOnFrameMetricsAvailableListener(listener)
                host.lib.shelf=oldShelf
                host.appearance.selectCompact(oldCompact)
                host.appearance.selectMergedSearch(oldMerged)
                host.appearance.selectQuality(oldQuality)
                host.lib.lens=oldLens
                host.lib.go(Screen.Home)
            }
            metricThread.quitSafely()
            val times=synchronized(samples){samples.sorted()}
            if(times.isNotEmpty()){
                val median=times[times.size/2]/1_000_000.0
                val p95=times[((times.size-1)*.95).toInt()]/1_000_000.0
                Log.i("Mist49Glass","real shelf scroll frames=${times.size} medianMs=$median p95Ms=$p95")
            }else Log.i("Mist49Glass","frame metrics unavailable on this test window")
        }
    }
}
