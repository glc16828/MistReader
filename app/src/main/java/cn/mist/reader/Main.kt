package cn.mist.reader

import android.hardware.*
import android.os.*
import android.view.*
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.core.view.*
import androidx.lifecycle.lifecycleScope
import coil.ImageLoader
import coil.decode.*
import kotlin.math.*
import kotlinx.coroutines.flow.MutableSharedFlow

fun luxLevel(lux: Float) = (0.055f + ln(1f + lux.coerceAtLeast(0f)) * 0.106f).coerceIn(0.055f, 1f)

class Main : ComponentActivity() {
    lateinit var lib: Library
    val keys = MutableSharedFlow<Int>(extraBufferCapacity = 5)
    lateinit var images: ImageLoader

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        images =
            ImageLoader.Builder(this)
                .okHttpClient(Network.client)
                .components {
                    if (Build.VERSION.SDK_INT >= 28) add(ImageDecoderDecoder.Factory())
                    else add(GifDecoder.Factory())
                }
                .build()
        lib = Library(this, lifecycleScope)
        setContent {
            val d = lib.dark
            val colors =
                if (d)
                    darkColorScheme(
                        primary = Color(0xffff6683),
                        background = Color(0xff101116),
                        surface = Color(0xff202129),
                        surfaceVariant = Color(0xff292a33),
                        onSurfaceVariant = Color(0xffc0bfca),
                    )
                else
                    lightColorScheme(
                        primary = Color(0xffdf204b),
                        background = Color(0xfff8f8fb),
                        surface = Color.White,
                        surfaceVariant = Color(0xffededf2),
                        onSurfaceVariant = Color(0xff676774),
                    )
            MaterialTheme(colorScheme = colors) { Root(lib) }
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
        controller.isAppearanceLightStatusBars = !read && !lib.dark
        controller.isAppearanceLightNavigationBars = !read && !lib.dark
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

@Composable
fun SystemDisplay(l: Library) {
    val reader = l.screen == Screen.Reader
    LaunchedEffect(reader, l.immersive, l.dark, l.awake, l.sheet) { l.host.bars() }
    DisposableEffect(reader, l.light, l.manual) {
        val window = l.host.window
        fun set(level: Float) {
            window.attributes = window.attributes.apply { screenBrightness = level }
        }
        val sensors =
            l.host.getSystemService(android.content.Context.SENSOR_SERVICE) as SensorManager
        var previous = -1f
        val listener =
            object : SensorEventListener {
                override fun onAccuracyChanged(s: Sensor?, accuracy: Int) {}

                override fun onSensorChanged(e: SensorEvent) {
                    val target = luxLevel(e.values[0])
                    if (previous < 0 || abs(target - previous) > .025f) {
                        previous = if (previous < 0) target else previous * .73f + target * .27f
                        set(previous)
                    }
                }
            }
        set(if (reader && l.light == 2) l.manual else -1f)
        if (reader && l.light == 0) {
            val sensor = sensors.getDefaultSensor(Sensor.TYPE_LIGHT)
            if (
                sensor == null ||
                    !sensors.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL)
            )
                l.notify("未检测到光线传感器，已跟随系统亮度")
        }
        onDispose {
            sensors.unregisterListener(listener)
            set(-1f)
        }
    }
}
