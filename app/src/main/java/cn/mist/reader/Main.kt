@file:OptIn(coil.annotation.ExperimentalCoilApi::class)

package cn.mist.reader

import android.content.Context
import android.hardware.*
import android.net.ConnectivityManager
import android.os.*
import android.view.*
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.core.view.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import coil.ImageLoader
import coil.decode.*
import coil.disk.DiskCache
import kotlin.math.*
import java.io.File
import kotlinx.coroutines.flow.MutableSharedFlow

fun luxLevel(lux: Float) = (0.055f + ln(1f + lux.coerceAtLeast(0f)) * 0.106f).coerceIn(0.055f, 1f)

/** Only presentation preferences; reader and library use their existing persistence. */
class Appearance(context:Context) {
    private val prefs=context.getSharedPreferences("display",Context.MODE_PRIVATE)
    // 0 uses the existing dark flag, 1 follows system, 2 pure black.
    var theme by mutableIntStateOf(prefs.getInt("appearance_theme",0).coerceIn(0,2))
        private set
    // 0 = optical + blur, 1 = blur only, 2 = static tint.
    var quality by mutableIntStateOf(prefs.getInt("appearance_quality",0).coerceIn(0,2))
        private set
    var palette by mutableIntStateOf(prefs.getInt("appearance_palette",0).coerceIn(0,3))
        private set
    var compactDock by mutableStateOf(prefs.getBoolean("appearance_compact",true))
        private set
    fun selectTheme(v:Int) { theme=v.coerceIn(0,2);prefs.edit().putInt("appearance_theme",theme).apply() }
    fun selectQuality(v:Int) {quality=v.coerceIn(0,2);prefs.edit().putInt("appearance_quality",quality).apply()}
    fun selectPalette(v:Int) {palette=v.coerceIn(0,3);prefs.edit().putInt("appearance_palette",palette).apply()}
    fun selectCompact(v:Boolean){compactDock=v;prefs.edit().putBoolean("appearance_compact",v).apply()}
    fun reload(){
        theme=prefs.getInt("appearance_theme",0).coerceIn(0,2)
        quality=prefs.getInt("appearance_quality",0).coerceIn(0,2)
        palette=prefs.getInt("appearance_palette",0).coerceIn(0,3)
        compactDock=prefs.getBoolean("appearance_compact",true)
    }
    fun primary(dark:Boolean):Color = when(palette){
        1 -> if(dark) Color(0xff9fc5ff) else Color(0xff3a63b7)
        2 -> if(dark) Color(0xffb5cda5) else Color(0xff477d65)
        3 -> if(dark) Color(0xffcbb5ff) else Color(0xff7154b4)
        else -> if(dark) Color(0xffffa6a3) else Color(0xffa33b4d)
    }
}

class Main : ComponentActivity() {
    lateinit var lib: Library
    lateinit var appearance: Appearance
    val keys = MutableSharedFlow<Int>(extraBufferCapacity = 5)
    lateinit var images: ImageLoader
    private var displayDark=false

    // Local crash receipt deliberately excludes messages, URLs, provider data and
    // user content; only exception types and our own stack locations are kept.
    fun diagnosticFile() = File(filesDir,"last-crash.txt")
    private fun installDiagnostics() {
        val previous=Thread.getDefaultUncaughtExceptionHandler()
        if(previous is MistCrashHandler)return
        Thread.setDefaultUncaughtExceptionHandler(MistCrashHandler(diagnosticFile(),previous))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        installDiagnostics()
        appearance=Appearance(this)
        val appContext=applicationContext
        configureNat64Prefix {
            val manager=appContext.getSystemService(ConnectivityManager::class.java)
            val prefix=manager?.let { cm -> cm.activeNetwork?.let { cm.getLinkProperties(it)?.nat64Prefix } }
            prefix?.takeIf { it.prefixLength==96 && it.address.address.size==16 }
                ?.address?.address?.copyOfRange(0,12)
        }
        images =
            ImageLoader.Builder(this)
                .okHttpClient(Network.client)
                .diskCache {
                    val mb=getSharedPreferences("display",Context.MODE_PRIVATE).getInt("cacheLimitMb",256).coerceIn(64,2048)
                    DiskCache.Builder().directory(cacheDir.resolve("image_cache")).maxSizeBytes(mb.toLong()*1024L*1024L).build()
                }
                .components {
                    if (Build.VERSION.SDK_INT >= 28) add(ImageDecoderDecoder.Factory())
                    else add(GifDecoder.Factory())
                }
                .build()
        lib = Library(this, lifecycleScope)
        setContent {
            val d=when(appearance.theme){1->isSystemInDarkTheme();2->true;else->lib.dark}
            val pure=appearance.theme==2
            val colors =
                if (d)
                    darkColorScheme(
                        primary = appearance.primary(true),
                        onPrimary = Color(0xff1d131b),
                        background = if(pure) Color.Black else Color(0xff111014),
                        surface = if(pure) Color(0xff131214) else Color(0xff222026),
                        surfaceVariant = if(pure) Color(0xff242126) else Color(0xff343038),
                        onSurface = Color(0xfff4eef2),
                        onBackground = Color(0xfff4eef2),
                        onSurfaceVariant = Color(0xffc3bbc4),
                        outline=Color(0xff726970),
                    )
                else
                    lightColorScheme(
                        primary = appearance.primary(false),
                        onPrimary = Color.White,
                        background = Color(0xfff8f6f4),
                        surface = Color(0xfffffdfb),
                        surfaceVariant = Color(0xffeee9e7),
                        onSurface = Color(0xff211d22),
                        onBackground=Color(0xff211d22),
                        onSurfaceVariant = Color(0xff6c626a),
                        outline=Color(0xffa3969b),
                    )
            SideEffect {
                if(displayDark!=d) {displayDark=d;bars()}
                if(appearance.theme!=0 && lib.dark!=d) lib.dark=d
            }
            CompositionLocalProvider(ReduceMotion provides lib.reduce) { MaterialTheme(colorScheme = colors) { Root(lib) } }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (
            ::lib.isInitialized &&
                lib.screen == Screen.Reader &&
                lib.volume &&
                lib.sheet.isEmpty() &&
                event.keyCode in listOf(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN)
        ) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0)
                keys.tryEmit(if (event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) 1 else -1)
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    fun bars() {
        val read = lib.screen == Screen.Reader
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.isAppearanceLightStatusBars = !read && !displayDark
        controller.isAppearanceLightNavigationBars = !read && !displayDark
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (read && lib.immersive) controller.hide(WindowInsetsCompat.Type.systemBars())
        else controller.show(WindowInsetsCompat.Type.systemBars())
        if (Build.VERSION.SDK_INT >= 28)
            window.attributes =
                window.attributes.apply {
                    layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30) 3 else 1
                }
        if (read && lib.awake) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onWindowFocusChanged(focused: Boolean) {
        super.onWindowFocusChanged(focused)
        if (focused && ::lib.isInitialized) bars()
    }

    override fun onDestroy() {
        if (::images.isInitialized) images.shutdown()
        super.onDestroy()
    }
}

private class MistCrashHandler(val file:File,val previous:Thread.UncaughtExceptionHandler?) : Thread.UncaughtExceptionHandler {
    override fun uncaughtException(thread:Thread,error:Throwable){
        runCatching{
            val text=buildString {
                append("MistReader · ").append(System.currentTimeMillis()).append('\n')
                var cause:Throwable?=error
                repeat(5){
                    val e=cause?:return@repeat
                    append(e.javaClass.name).append('\n')
                    e.stackTrace.filter{it.className.startsWith("cn.mist.reader.")}.take(24).forEach{
                        append(it.className).append('.').append(it.methodName).append(':').append(it.lineNumber).append('\n')
                    }
                    cause=e.cause?.takeIf{it!==e}
                }
            }
            file.writeText(text)
        }
        previous?.uncaughtException(thread,error)
    }
}

@Composable
fun SystemDisplay(l: Library) {
    val reader = l.screen == Screen.Reader
    LaunchedEffect(reader,l.immersive,l.dark,l.awake,l.sheet) { l.host.bars() }
    DisposableEffect(reader,l.light,l.manual) {
        val window=l.host.window
        fun set(level:Float) {
            window.attributes=window.attributes.apply {screenBrightness=level}
        }
        val sensors=l.host.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        var previous=-1f
        var registered=false
        var warned=false
        val listener=object:SensorEventListener {
            override fun onAccuracyChanged(s:Sensor?,accuracy:Int){}
            override fun onSensorChanged(e:SensorEvent) {
                if(!registered || e.values.isEmpty())return
                val target=luxLevel(e.values[0])
                if(previous<0 || abs(target-previous)>.025f) {
                    previous=if(previous<0)target else previous*.73f+target*.27f
                    set(previous)
                }
            }
        }
        fun stop() {
            registered=false
            sensors?.unregisterListener(listener)
            previous=-1f
            set(-1f)
        }
        fun start() {
            stop()
            if(!reader)return
            if(l.light==2) set(l.manual)
            if(l.light==0) {
                val sensor=sensors?.getDefaultSensor(Sensor.TYPE_LIGHT)
                registered=sensor!=null && (sensors?.registerListener(listener,sensor,SensorManager.SENSOR_DELAY_NORMAL)==true)
                if(!registered && !warned) {warned=true;l.notify("未检测到光线传感器，已跟随系统亮度")}
            }
        }
        val observer=LifecycleEventObserver{_,event->
            when(event){Lifecycle.Event.ON_RESUME->start();Lifecycle.Event.ON_PAUSE,Lifecycle.Event.ON_STOP->stop();else->Unit}
        }
        l.host.lifecycle.addObserver(observer)
        onDispose {l.host.lifecycle.removeObserver(observer);stop()}
    }
}
